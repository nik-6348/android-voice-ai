package com.nik.voiceassistant.audio

import android.content.Context
import android.util.Log
import com.nik.voiceassistant.security.EncryptedFileVault
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Locally records both sides of a Shiv-handled phone call into an encrypted 16 kHz, 16-bit mono WAV
 * file (`.wav.enc`, Keystore AES-256-GCM streaming) stored in private app storage (`filesDir/call_recordings/`).
 *
 * Each side is written to its own wall-clock-aligned 16 kHz PCM16 temp track so bursty AI TTS
 * chunks never stretch or chop the caller's real-time audio. On [stop], the two tracks are
 * auto-leveled (boosting quiet `VOICE_DOWNLINK` caller speech to match Shiv), mixed, and streamed
 * directly into the encrypted vault with zero plaintext WAV ever written to disk.
 */
object CallRecorder {
    private const val TAG = "CallRecorder"
    private const val DIR_NAME = "call_recordings"
    private const val SAMPLE_RATE = 16000
    private const val CHANNELS = 1
    private const val BITS_PER_SAMPLE = 16
    private const val BYTES_PER_SAMPLE = BITS_PER_SAMPLE / 8
    // Only insert silence padding when a track genuinely pauses (> 200 ms behind wall clock)
    private const val GAP_PAD_THRESHOLD_SAMPLES = (SAMPLE_RATE * 200L / 1000L) // 3200 samples
    private const val MAX_SINGLE_PAD_SAMPLES = SAMPLE_RATE * 60L // cap single silence pad at 60s
    private const val MIN_KEEP_SAMPLES = SAMPLE_RATE / 4 // drop recordings shorter than 250ms
    private const val TARGET_ACTIVE_RMS = 0.085
    private const val MAX_CALLER_GAIN = 8.0
    private const val MAX_SHIV_GAIN = 2.0

    data class RecordingResult(
        val filePath: String,
        val durationSec: Int
    )

    private val lock = Any()
    private var appContext: Context? = null
    private var outputFile: File? = null
    private var callerFile: File? = null
    private var shivFile: File? = null
    private var callerOut: BufferedOutputStream? = null
    private var shivOut: BufferedOutputStream? = null
    private var callerSamplesWritten: Long = 0L
    private var shivSamplesWritten: Long = 0L
    private var startedAtMs: Long = 0L
    private var carry24kCount = 0
    private val carry24k = IntArray(3)
    @Volatile private var recording: Boolean = false

    fun start(context: Context, sessionId: String): Boolean {
        synchronized(lock) {
            if (recording) stopLocked()
            val ctx = context.applicationContext
            appContext = ctx
            val dir = File(ctx.filesDir, DIR_NAME)
            if (!dir.exists()) dir.mkdirs()

            val safeId = sessionId.replace(Regex("[^a-zA-Z0-9_-]"), "").take(32).ifBlank {
                System.currentTimeMillis().toString()
            }
            val stamp = System.currentTimeMillis()
            val finalFile = File(dir, "call_${stamp}_$safeId.wav.enc")
            val cFile = File(dir, ".tmp_${stamp}_${safeId}_caller.pcm")
            val sFile = File(dir, ".tmp_${stamp}_${safeId}_shiv.pcm")
            return try {
                callerOut = BufferedOutputStream(FileOutputStream(cFile), 16384)
                shivOut = BufferedOutputStream(FileOutputStream(sFile), 16384)
                outputFile = finalFile
                callerFile = cFile
                shivFile = sFile
                callerSamplesWritten = 0L
                shivSamplesWritten = 0L
                carry24kCount = 0
                startedAtMs = stamp
                recording = true
                Log.i(TAG, "Call recording started (dual-track): ${finalFile.name}")
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start call recording: ${e.message}", e)
                cleanupTempFiles(cFile, sFile)
                outputFile = null
                callerFile = null
                shivFile = null
                callerOut = null
                shivOut = null
                false
            }
        }
    }

    fun isRecording(): Boolean = recording

    /** Appends caller PCM16 mono 16 kHz bytes. Safe to call from any thread. */
    fun appendCallerPcm16k(pcm: ByteArray, length: Int = pcm.size) {
        if (!recording || length < 2) return
        val alignedLen = length and 1.inv()
        if (alignedLen <= 0) return
        synchronized(lock) {
            if (!recording) return
            val out = callerOut ?: return
            val elapsedSamples = elapsedTargetSamples()
            val gap = elapsedSamples - callerSamplesWritten
            if (gap > GAP_PAD_THRESHOLD_SAMPLES) {
                writeSilence(out, min(gap, MAX_SINGLE_PAD_SAMPLES).toInt())
                callerSamplesWritten += min(gap, MAX_SINGLE_PAD_SAMPLES)
            }
            runCatching {
                out.write(pcm, 0, alignedLen)
                callerSamplesWritten += (alignedLen / 2)
            }.onFailure {
                Log.w(TAG, "Caller write failed: ${it.message}")
            }
        }
    }

    /** Appends Shiv PCM16 mono 24 kHz bytes, resampled cleanly to 16 kHz with carry-over. */
    fun appendAssistantPcm24k(pcm: ByteArray, length: Int = pcm.size) {
        if (!recording || length < 2) return
        val inSamples = length / 2
        if (inSamples <= 0) return
        synchronized(lock) {
            if (!recording) return
            val out = shivOut ?: return
            val elapsedSamples = elapsedTargetSamples()
            val gap = elapsedSamples - shivSamplesWritten
            if (gap > GAP_PAD_THRESHOLD_SAMPLES) {
                writeSilence(out, min(gap, MAX_SINGLE_PAD_SAMPLES).toInt())
                shivSamplesWritten += min(gap, MAX_SINGLE_PAD_SAMPLES)
                carry24kCount = 0
            }

            // Resample 24 kHz -> 16 kHz (3 input samples -> 2 output samples) without dropping tail samples
            val maxOutSamples = ((inSamples + carry24kCount) / 3) * 2
            if (maxOutSamples <= 0) {
                var i = 0
                while (i < inSamples && carry24kCount < 3) {
                    carry24k[carry24kCount++] = readPcmSample(pcm, i)
                    i++
                }
                return
            }

            val outBytes = ByteArray(maxOutSamples * 2)
            var outIdx = 0
            var inIdx = 0

            while (true) {
                val s0: Int
                val s1: Int
                val s2: Int
                when (carry24kCount) {
                    0 -> {
                        if (inIdx + 2 >= inSamples) break
                        s0 = readPcmSample(pcm, inIdx)
                        s1 = readPcmSample(pcm, inIdx + 1)
                        s2 = readPcmSample(pcm, inIdx + 2)
                        inIdx += 3
                    }
                    1 -> {
                        if (inIdx + 1 >= inSamples) break
                        s0 = carry24k[0]
                        s1 = readPcmSample(pcm, inIdx)
                        s2 = readPcmSample(pcm, inIdx + 1)
                        carry24kCount = 0
                        inIdx += 2
                    }
                    2 -> {
                        if (inIdx >= inSamples) break
                        s0 = carry24k[0]
                        s1 = carry24k[1]
                        s2 = readPcmSample(pcm, inIdx)
                        carry24kCount = 0
                        inIdx += 1
                    }
                    else -> {
                        carry24kCount = 0
                        continue
                    }
                }
                writeShortToBytes(outBytes, outIdx * 2, s0.toShort())
                writeShortToBytes(outBytes, (outIdx + 1) * 2, ((s1 + s2) / 2).toShort())
                outIdx += 2
            }

            // Save leftover 1-2 input samples for next chunk
            carry24kCount = 0
            while (inIdx < inSamples && carry24kCount < 3) {
                carry24k[carry24kCount++] = readPcmSample(pcm, inIdx)
                inIdx++
            }

            if (outIdx > 0) {
                runCatching {
                    out.write(outBytes, 0, outIdx * 2)
                    shivSamplesWritten += outIdx
                }.onFailure {
                    Log.w(TAG, "Shiv write failed: ${it.message}")
                }
            }
        }
    }

    /** Stops recording, auto-levels both tracks, mixes them into a WAV, and returns file + duration. */
    fun stop(): RecordingResult? {
        synchronized(lock) {
            return stopLocked()
        }
    }

    private fun stopLocked(): RecordingResult? {
        if (!recording) return null
        recording = false

        val cOut = callerOut
        val sOut = shivOut
        callerOut = null
        shivOut = null
        runCatching { cOut?.flush(); cOut?.close() }
        runCatching { sOut?.flush(); sOut?.close() }

        val finalFile = outputFile
        val cFile = callerFile
        val sFile = shivFile
        outputFile = null
        callerFile = null
        shivFile = null

        val cSamples = callerSamplesWritten
        val sSamples = shivSamplesWritten
        callerSamplesWritten = 0L
        shivSamplesWritten = 0L
        carry24kCount = 0

        val totalSamples = maxOf(cSamples, sSamples)
        if (finalFile == null || cFile == null || sFile == null || totalSamples < MIN_KEEP_SAMPLES) {
            Log.i(TAG, "Discarding tiny call recording (caller=$cSamples, shiv=$sSamples)")
            cleanupTempFiles(cFile, sFile)
            finalFile?.let { runCatching { it.delete() } }
            return null
        }

        return try {
            val callerActiveRms = measureActiveRms(cFile)
            val shivActiveRms = measureActiveRms(sFile)
            val callerGain = if (callerActiveRms > 0.002) {
                val target = maxOf(TARGET_ACTIVE_RMS, if (shivActiveRms > 0.01) shivActiveRms * 0.95 else TARGET_ACTIVE_RMS)
                (target / callerActiveRms).coerceIn(1.0, MAX_CALLER_GAIN)
            } else {
                1.0
            }
            val shivGain = if (shivActiveRms > 0.01) {
                (TARGET_ACTIVE_RMS / shivActiveRms).coerceIn(0.75, MAX_SHIV_GAIN)
            } else {
                1.0
            }

            mixTracksToWav(cFile, sFile, finalFile, totalSamples, callerGain, shivGain)
            val durationSec = ((totalSamples.toDouble() / SAMPLE_RATE.toDouble()) + 0.5).toInt()
                .coerceAtLeast(1)
            Log.i(
                TAG,
                "Call recording saved: ${finalFile.name} (${durationSec}s, ${finalFile.length()}B) " +
                    "callerSamples=$cSamples rms=${"%.4f".format(callerActiveRms)} gain=${"%.2f".format(callerGain)}x | " +
                    "shivSamples=$sSamples rms=${"%.4f".format(shivActiveRms)} gain=${"%.2f".format(shivGain)}x"
            )
            RecordingResult(finalFile.absolutePath, durationSec)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to mix call recording: ${e.message}", e)
            runCatching { finalFile.delete() }
            null
        } finally {
            cleanupTempFiles(cFile, sFile)
        }
    }

    private fun measureActiveRms(pcmFile: File): Double {
        if (!pcmFile.exists() || pcmFile.length() < 2L) return 0.0
        val buf = ByteArray(16384)
        var sumSq = 0.0
        var activeCount = 0L
        BufferedInputStream(FileInputStream(pcmFile), 16384).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 2) break
                val samples = n / 2
                var i = 0
                while (i < samples) {
                    val s = readPcmSample(buf, i)
                    if (abs(s) > 250) {
                        val norm = s / 32768.0
                        sumSq += norm * norm
                        activeCount++
                    }
                    i++
                }
            }
        }
        return if (activeCount > 0L) sqrt(sumSq / activeCount) else 0.0
    }

    private fun mixTracksToWav(
        callerFile: File,
        shivFile: File,
        outWav: File,
        totalSamples: Long,
        callerGain: Double,
        shivGain: Double
    ) {
        val dataBytes = totalSamples * BYTES_PER_SAMPLE
        val cBuf = ByteArray(8192)
        val sBuf = ByteArray(8192)
        val outBuf = ByteArray(8192)
        val ctx = appContext ?: throw IllegalStateException("CallRecorder missing context")

        val ok = EncryptedFileVault.writeEncryptedStream(ctx, outWav) { rawOut ->
            val out = BufferedOutputStream(rawOut, 16384)
            out.write(buildWavHeader(dataBytes))
            val cIn = if (callerFile.exists()) BufferedInputStream(FileInputStream(callerFile), 16384) else null
            val sIn = if (shivFile.exists()) BufferedInputStream(FileInputStream(shivFile), 16384) else null
            try {
                var remaining = totalSamples
                while (remaining > 0L) {
                    val chunkSamples = min(remaining, (outBuf.size / 2).toLong()).toInt()
                    val chunkBytes = chunkSamples * 2
                    val cRead = cIn?.let { readFullyOrEof(it, cBuf, chunkBytes) } ?: 0
                    val sRead = sIn?.let { readFullyOrEof(it, sBuf, chunkBytes) } ?: 0
                    val cAvail = cRead / 2
                    val sAvail = sRead / 2

                    for (i in 0 until chunkSamples) {
                        val c = if (i < cAvail) readPcmSample(cBuf, i) * callerGain else 0.0
                        val s = if (i < sAvail) readPcmSample(sBuf, i) * shivGain else 0.0
                        val mixed = softLimit((c + s) / 32768.0)
                        writeShortToBytes(outBuf, i * 2, mixed)
                    }
                    out.write(outBuf, 0, chunkBytes)
                    remaining -= chunkSamples
                }
                out.flush()
            } finally {
                runCatching { cIn?.close() }
                runCatching { sIn?.close() }
            }
        }
        if (!ok) {
            throw IllegalStateException("EncryptedFileVault failed to write ${outWav.name}")
        }
    }

    private fun readFullyOrEof(input: BufferedInputStream, buf: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val n = input.read(buf, total, length - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun softLimit(normalized: Double): Short {
        val clipped = when {
            normalized > 0.95 -> 0.95 + (normalized - 0.95) * 0.1
            normalized < -0.95 -> -0.95 + (normalized + 0.95) * 0.1
            else -> normalized
        }.coerceIn(-1.0, 1.0)
        return (clipped * Short.MAX_VALUE).toInt().toShort()
    }

    private fun elapsedTargetSamples(): Long {
        val elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
        return (elapsedMs * SAMPLE_RATE) / 1000L
    }

    private fun writeSilence(out: BufferedOutputStream, sampleCount: Int) {
        if (sampleCount <= 0) return
        val zeros = ByteArray(4096)
        var bytesLeft = sampleCount * 2
        while (bytesLeft > 0) {
            val toWrite = min(bytesLeft, zeros.size)
            runCatching { out.write(zeros, 0, toWrite) }.onFailure { return }
            bytesLeft -= toWrite
        }
    }

    private fun cleanupTempFiles(vararg files: File?) {
        files.forEach { f -> f?.let { runCatching { it.delete() } } }
    }

    private fun readPcmSample(pcm: ByteArray, sampleIndex: Int): Int {
        val lo = pcm[sampleIndex * 2].toInt() and 0xFF
        val hi = pcm[sampleIndex * 2 + 1].toInt()
        return ((hi shl 8) or lo).toShort().toInt()
    }

    private fun writeShortToBytes(arr: ByteArray, offset: Int, value: Short) {
        val v = value.toInt()
        arr[offset] = (v and 0xFF).toByte()
        arr[offset + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun buildWavHeader(dataBytes: Long): ByteArray {
        val totalDataLen = dataBytes + 36L
        val byteRate = SAMPLE_RATE * CHANNELS * BYTES_PER_SAMPLE
        val blockAlign = (CHANNELS * BYTES_PER_SAMPLE).toShort()
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        writeIntLE(header, 4, totalDataLen.toInt())
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        writeIntLE(header, 16, 16)
        writeShortLE(header, 20, 1)
        writeShortLE(header, 22, CHANNELS.toShort())
        writeIntLE(header, 24, SAMPLE_RATE)
        writeIntLE(header, 28, byteRate)
        writeShortLE(header, 32, blockAlign)
        writeShortLE(header, 34, BITS_PER_SAMPLE.toShort())
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        writeIntLE(header, 40, dataBytes.toInt())
        return header
    }

    private fun writeIntLE(arr: ByteArray, offset: Int, value: Int) {
        arr[offset] = (value and 0xFF).toByte()
        arr[offset + 1] = ((value shr 8) and 0xFF).toByte()
        arr[offset + 2] = ((value shr 16) and 0xFF).toByte()
        arr[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun writeShortLE(arr: ByteArray, offset: Int, value: Short) {
        val v = value.toInt()
        arr[offset] = (v and 0xFF).toByte()
        arr[offset + 1] = ((v shr 8) and 0xFF).toByte()
    }
}
