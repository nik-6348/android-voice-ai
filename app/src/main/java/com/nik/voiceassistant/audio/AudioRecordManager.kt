package com.nik.voiceassistant.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Handles continuous 16kHz 16-bit Mono PCM audio recording from the device microphone.
 * Designed for Gemini Live full-duplex real-time audio pipeline.
 */
class AudioRecordManager(
    private val onAudioChunkReady: (ByteArray) -> Unit,
    private val onAmplitudeChanged: ((Float) -> Unit)? = null,
    // The mic couldn't start, or died mid-conversation (resources are already released by then).
    // Called on the caller's thread for start failures, on the recording (IO) thread for read errors
    private val onError: (String) -> Unit = {},
    private val context: Context? = null,
    private val onMicSilenced: ((sourceName: String) -> Unit)? = null
) {
    companion object {
        private const val TAG = "AudioRecordManager"
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        // 512 samples * 2 bytes = 1024 bytes per chunk (approx. 32ms frames)
        const val CHUNK_SIZE_BYTES = 1024

        // Noise gate (16-bit RMS units): open above max(floor * GATE_RATIO, GATE_MIN_RMS),
        // stay open GATE_HOLD_MS after the last loud chunk so word endings aren't clipped
        private const val GATE_RATIO = 2.0
        private const val GATE_MIN_RMS = 120.0
        private const val GATE_HOLD_MS = 600L

        // In-call acoustic coupling uses VOICE_RECOGNITION which on OEMs (e.g. Motorola) can
        // arrive very quiet (peak ~178 / RMS ~40-80); apply software gain and a lower gate.
        private const val IN_CALL_GAIN = 6.0f
        private const val IN_CALL_GATE_MIN_RMS = 35.0
        private const val IN_CALL_GATE_RATIO = 1.4
        private const val IN_CALL_GATE_HOLD_MS = 900L
    }

    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null
    private val isRecording = AtomicBoolean(false)
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null

    // Noise gate state: background level learned from quiet chunks, gate open until this time
    private var noiseFloor = 0.0
    private var openUntil = 0L
    private var previousChunk: ByteArray? = null
    private val ringPool = PcmRingPool(CHUNK_SIZE_BYTES, slotCount = 48)
    private var activeSource: Int = MediaRecorder.AudioSource.VOICE_RECOGNITION
    private var silenceReported = false
    @Volatile private var inCallCouplingMode = false

    fun sourceLabel(source: Int): String = when (source) {
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        MediaRecorder.AudioSource.MIC -> "MIC"
        MediaRecorder.AudioSource.DEFAULT -> "DEFAULT"
        else -> "SOURCE_$source"
    }

    /** Returns true if the mic is recording now (also when it already was); on false, onError was called. */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun startRecording(
        coroutineScope: CoroutineScope,
        useCommunicationSource: Boolean = false,
        audioSourceOverride: Int? = null,
        inCallCoupling: Boolean = false
    ): Boolean {
        if (isRecording.get()) {
            Log.w(TAG, "Recording is already active")
            return true
        }
        inCallCouplingMode = inCallCoupling

        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT
        )
        val bufferSize = maxOf(minBufferSize, CHUNK_SIZE_BYTES * 4)

        try {
            val primarySource = audioSourceOverride ?: if (inCallCoupling) {
                // During cellular calls, VOICE_RECOGNITION is often the only un-silenced source
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            } else if (useCommunicationSource) {
                MediaRecorder.AudioSource.VOICE_COMMUNICATION
            } else {
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            }
            val candidates = listOf(
                primarySource,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            ).distinct()

            var record: AudioRecord? = null
            var chosenSource = primarySource
            for (src in candidates) {
                val attempt = runCatching {
                    AudioRecord(src, SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT, bufferSize)
                }.getOrNull()
                if (attempt != null && attempt.state == AudioRecord.STATE_INITIALIZED) {
                    record = attempt
                    chosenSource = src
                    break
                } else {
                    Log.w(TAG, "AudioSource ${sourceLabel(src)} failed to initialize")
                    runCatching { attempt?.release() }
                }
            }
            audioRecord = record
            activeSource = chosenSource
            silenceReported = false

            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) {
                return fail("AudioRecord initialization failed")
            }

            // On top of the VOICE_COMMUNICATION source's own processing, where the phone offers them.
            // Skip during in-call coupling so faint caller audio isn't suppressed by SW NS/AEC.
            if (!inCallCoupling) {
                record.audioSessionId.let { sid ->
                    if (NoiseSuppressor.isAvailable()) noiseSuppressor = NoiseSuppressor.create(sid)?.apply { enabled = true }
                    if (AcousticEchoCanceler.isAvailable()) echoCanceler = AcousticEchoCanceler.create(sid)?.apply { enabled = true }
                }
            } else {
                Log.i(TAG, "In-call coupling: skipping SW NoiseSuppressor/AEC and enabling ${IN_CALL_GAIN}x PCM gain")
            }
            noiseFloor = 0.0
            openUntil = 0L
            previousChunk = null

            record.startRecording()
            // e.g. another app holds the mic exclusively
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                return fail("AudioRecord did not start recording (${sourceLabel(chosenSource)})")
            }
            isRecording.set(true)
            Log.i(TAG, "AudioRecord started at $SAMPLE_RATE Hz, source=${sourceLabel(chosenSource)}, inCallCoupling=$inCallCoupling, bufferSize: $bufferSize")

            val sessionId = record.audioSessionId
            recordingJob = coroutineScope.launch(Dispatchers.IO) {
                val audioBuffer = ByteArray(CHUNK_SIZE_BYTES)
                val startedAt = System.currentTimeMillis()
                var lastLevelLogAt = startedAt
                var maxRawPeak = 0
                var maxRawRms = 0.0
                var nonZeroSeen = false
                var silenceChecked = false

                while (isActive && isRecording.get()) {
                    val bytesRead = record.read(audioBuffer, 0, CHUNK_SIZE_BYTES)
                    if (bytesRead > 0) {
                        val rawCopy = ringPool.copyChunk(audioBuffer, 0, bytesRead)
                        val rawLevel = calculateRms(rawCopy, bytesRead)
                        if (rawLevel > 0f) nonZeroSeen = true
                        val chunkCopy = if (inCallCoupling) applyGainInPlace(rawCopy, bytesRead, IN_CALL_GAIN) else rawCopy
                        val level = if (inCallCoupling) calculateRms(chunkCopy, bytesRead) else rawLevel
                        if (inCallCoupling) {
                            val peak = calculatePeak(rawCopy, bytesRead)
                            if (peak > maxRawPeak) maxRawPeak = peak
                            val rawRms16 = rawLevel * 32768.0
                            if (rawRms16 > maxRawRms) maxRawRms = rawRms16
                            val now = System.currentTimeMillis()
                            if (now - lastLevelLogAt >= 2000L) {
                                lastLevelLogAt = now
                                val silenced = isSessionSilenced(sessionId)
                                Log.i(
                                    TAG,
                                    "In-call mic level: source=${sourceLabel(chosenSource)}, osSilenced=$silenced, " +
                                        "rawRms=${"%.1f".format(maxRawRms)}, peak=$maxRawPeak, " +
                                        "gainedRms=${"%.1f".format(level * 32768.0)}, gateOpen=${now < openUntil}"
                                )
                                maxRawPeak = 0
                                maxRawRms = 0.0
                            }
                        }
                        if (!silenceChecked && System.currentTimeMillis() - startedAt >= 1500L) {
                            silenceChecked = true
                            val osSilenced = isSessionSilenced(sessionId)
                            if (osSilenced || !nonZeroSeen) {
                                Log.w(TAG, "Mic check after 1.5s: source=${sourceLabel(chosenSource)}, osSilenced=$osSilenced, nonZeroSeen=$nonZeroSeen")
                                if ((osSilenced || !nonZeroSeen) && chosenSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
                                    // Auto-fallback to VOICE_RECOGNITION when VOICE_COMMUNICATION is silenced by OEM/call
                                    Log.i(TAG, "Falling back from VOICE_COMMUNICATION to VOICE_RECOGNITION")
                                    if (closeAfterError(record)) {
                                        startRecording(coroutineScope, useCommunicationSource = false, audioSourceOverride = MediaRecorder.AudioSource.VOICE_RECOGNITION, inCallCoupling = inCallCoupling)
                                    }
                                    break
                                } else if ((osSilenced || !nonZeroSeen) && chosenSource == MediaRecorder.AudioSource.VOICE_RECOGNITION && audioSourceOverride != MediaRecorder.AudioSource.MIC) {
                                    // Auto-fallback to MIC if VOICE_RECOGNITION is silenced by OEM/call
                                    Log.i(TAG, "Falling back from VOICE_RECOGNITION to MIC")
                                    if (closeAfterError(record)) {
                                        startRecording(coroutineScope, useCommunicationSource = false, audioSourceOverride = MediaRecorder.AudioSource.MIC, inCallCoupling = inCallCoupling)
                                    }
                                    break
                                } else if (osSilenced && !silenceReported) {
                                    silenceReported = true
                                    onMicSilenced?.invoke(sourceLabel(chosenSource))
                                }
                            }
                        }
                        for (out in gate(chunkCopy, level * 32768.0)) onAudioChunkReady(out)

                        // Normalized RMS amplitude for visualization [0.0 .. 1.0]
                        onAmplitudeChanged?.invoke(level)
                    } else if (bytesRead < 0) {
                        // Not after stopRecording(): that clears isRecording first. Free the dead mic and
                        // say so, instead of leaving a conversation that silently hears nothing
                        if (closeAfterError(record)) {
                            Log.e(TAG, "AudioRecord read error: $bytesRead")
                            onError("Microphone stopped working (error $bytesRead)")
                        }
                        break
                    }
                }
            }
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording: ${e.message}", e)
            return fail("Failed to start recording: ${e.message}")
        }
    }

    private fun isSessionSilenced(sessionId: Int): Boolean {
        val ctx = context ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val am = ctx.getSystemService(AudioManager::class.java) ?: return false
        return runCatching {
            am.activeRecordingConfigurations.any { it.clientAudioSessionId == sessionId && it.isClientSilenced }
        }.getOrDefault(false)
    }

    private fun fail(message: String): Boolean {
        Log.e(TAG, message)
        release()
        onError(message)
        return false
    }

    /** Releases [record] if it is still the live one; false if it was already stopped (or replaced). */
    @Synchronized
    private fun closeAfterError(record: AudioRecord): Boolean {
        if (audioRecord !== record || !isRecording.compareAndSet(true, false)) return false
        recordingJob = null
        runCatching { record.stop() }
        release()
        return true
    }

    @Synchronized
    fun stopRecording() {
        if (!isRecording.compareAndSet(true, false)) return
        Log.i(TAG, "Stopping audio recording")

        recordingJob?.cancel()
        recordingJob = null

        try {
            audioRecord?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping audioRecord: ${e.message}")
        }
        release()
    }

    fun isRecordingActive(): Boolean = isRecording.get()

    /**
     * Noise gate: steady background noise (fan, AC, traffic) goes out as silence, so the voice
     * model's speech detection only fires on speech. Silence instead of nothing keeps the stream
     * continuous. Opening also sends the chunk before it, so the first syllable isn't cut.
     */
    private fun gate(chunk: ByteArray, rms: Double): List<ByteArray> {
        val now = System.currentTimeMillis()
        val ratio = if (inCallCouplingMode) IN_CALL_GATE_RATIO else GATE_RATIO
        val minRms = if (inCallCouplingMode) IN_CALL_GATE_MIN_RMS else GATE_MIN_RMS
        val holdMs = if (inCallCouplingMode) IN_CALL_GATE_HOLD_MS else GATE_HOLD_MS
        val threshold = maxOf(noiseFloor * ratio, minRms)
        val wasOpen = now < openUntil
        if (rms > threshold) {
            openUntil = now + holdMs
        } else {
            // Learn the floor from quiet chunks only: quickly down, slowly up (~10 s)
            noiseFloor = when {
                noiseFloor == 0.0 -> rms
                rms < noiseFloor -> noiseFloor * 0.8 + rms * 0.2
                else -> noiseFloor * 0.997 + rms * 0.003
            }
        }
        val previous = previousChunk
        previousChunk = chunk
        return when {
            now < openUntil && !wasOpen && previous != null -> listOf(previous, chunk)
            now < openUntil -> listOf(chunk)
            else -> listOf(if (chunk.size == CHUNK_SIZE_BYTES) ringPool.silenceFrame() else ByteArray(chunk.size))
        }
    }

    private fun applyGainInPlace(pcm: ByteArray, length: Int, gain: Float): ByteArray {
        val out = ringPool.nextSlot().let { if (length == it.size) it else ByteArray(length) }
        var i = 0
        while (i + 1 < length) {
            val s = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort()
            val scaled = (s * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = (scaled and 0xFF).toByte()
            out[i + 1] = ((scaled shr 8) and 0xFF).toByte()
            i += 2
        }
        return out
    }

    private fun calculatePeak(buffer: ByteArray, length: Int): Int {
        var maxPeak = 0
        var i = 0
        while (i + 1 < length) {
            val s = ((buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)).toShort().toInt()
            val abs = if (s < 0) -s else s
            if (abs > maxPeak) maxPeak = abs
            i += 2
        }
        return maxPeak
    }

    private fun release() {
        noiseSuppressor?.release()
        echoCanceler?.release()
        noiseSuppressor = null
        echoCanceler = null
        try {
            audioRecord?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing audioRecord: ${e.message}")
        } finally {
            audioRecord = null
            isRecording.set(false)
        }
    }

    private fun calculateRms(buffer: ByteArray, length: Int): Float {
        var sum = 0.0
        val numSamples = length / 2
        if (numSamples == 0) return 0f

        var i = 0
        while (i < length) {
            val sample = (buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)
            val shortSample = sample.toShort()
            sum += shortSample * shortSample
            i += 2
        }

        val rms = sqrt(sum / numSamples)
        // Normalize 16-bit PCM range (0..32767) into ~ 0.0f..1.0f
        return (rms / 32768.0).toFloat().coerceIn(0f, 1f)
    }
}
