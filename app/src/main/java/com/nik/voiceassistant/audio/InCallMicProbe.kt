package com.nik.voiceassistant.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.service.PhoneAgentService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Diagnostic probe to verify on a target device (e.g. Moto Edge 50 Fusion) whether third-party
 * AudioRecord capture + AudioTrack(USAGE_ASSISTANT) playback work during a live cellular call.
 */
object InCallMicProbe {
    private const val TAG = "InCallMicProbe"
    private const val SAMPLE_RATE = 16000
    private const val TEST_DURATION_MS = 850L

    data class SourceCheck(
        val label: String,
        val initOk: Boolean,
        val recordingOk: Boolean,
        val clientSilenced: Boolean?,
        val bytesRead: Int,
        val nonZeroSamples: Int,
        val peakSample: Int,
        val rmsNormalized: Float,
        val note: String
    ) {
        val usable: Boolean
            get() = initOk && recordingOk && clientSilenced != true && nonZeroSamples > 0 && peakSample > 0
    }

    data class ProbeReport(
        val audioMode: String,
        val callState: String,
        val accessibilityConnected: Boolean,
        val speakerEnabledBefore: Boolean,
        val speakerEnabledAfter: Boolean,
        val checks: List<SourceCheck>,
        val playbackWriteOk: Boolean,
        val summary: String,
        val rawReport: String
    )

    @SuppressLint("MissingPermission")
    suspend fun run(context: Context, enableSpeakerDuringTest: Boolean = true): ProbeReport = withContext(Dispatchers.IO) {
        val am = context.getSystemService(AudioManager::class.java)
        val modeBefore = am?.mode ?: -1
        val modeStr = modeName(modeBefore)
        val callStateStr = readCallState(context)
        val accessibilityConnected = PhoneAgentService.instance != null
        val speakerBefore = isSpeakerActive(am)

        var speakerRestoredNeeded = false
        if (enableSpeakerDuringTest && am != null && !speakerBefore) {
            setSpeaker(am, true)
            speakerRestoredNeeded = true
            Thread.sleep(250)
        }
        val speakerAfter = isSpeakerActive(am)

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (speakerRestoredNeeded && am != null) setSpeaker(am, false)
            val msg = "RECORD_AUDIO permission not granted."
            return@withContext ProbeReport(
                audioMode = modeStr,
                callState = callStateStr,
                accessibilityConnected = accessibilityConnected,
                speakerEnabledBefore = speakerBefore,
                speakerEnabledAfter = speakerAfter,
                checks = emptyList(),
                playbackWriteOk = false,
                summary = msg,
                rawReport = msg
            )
        }

        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
            MediaRecorder.AudioSource.MIC to "MIC",
            MediaRecorder.AudioSource.VOICE_COMMUNICATION to "VOICE_COMMUNICATION",
            MediaRecorder.AudioSource.DEFAULT to "DEFAULT"
        )

        val checks = mutableListOf<SourceCheck>()
        for ((src, label) in sources) {
            checks += probeSource(context, am, src, label)
        }

        // Also test AudioTrack (USAGE_ASSISTANT) simultaneous tone + VOICE_RECOGNITION capture
        val playbackOk = testAssistantTonePlayback()

        if (speakerRestoredNeeded && am != null) {
            setSpeaker(am, false)
        }

        val usableSources = checks.filter { it.usable }.map { it.label }
        val inCallNow = modeBefore == AudioManager.MODE_IN_CALL || modeBefore == AudioManager.MODE_RINGTONE ||
            callStateStr != "IDLE"

        val summary = when {
            !inCallNow && usableSources.isNotEmpty() ->
                "Idle check OK (${usableSources.joinToString()}). Place/answer a real phone call and tap Run Test again during the call!"
            inCallNow && usableSources.isNotEmpty() ->
                "CALL MIC WORKS! Usable source(s): ${usableSources.joinToString()}. Playback(USAGE_ASSISTANT)=${if (playbackOk) "OK" else "FAIL"}"
            inCallNow && checks.any { it.clientSilenced == true } ->
                "BLOCKED BY OS/HAL (isClientSilenced=true during call). Moto firmware mutes non-system mic capture in MODE_IN_CALL."
            inCallNow ->
                "ALL-ZERO PCM IN CALL (RMS=0). OS/DSP zeroed mic frames during call."
            else ->
                "No usable mic source detected even when idle."
        }

        val sb = StringBuilder()
        sb.appendLine("=== In-Call Mic Probe ===")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("AudioMode: $modeStr | Telephony: $callStateStr")
        sb.appendLine("PhoneAgentService connected: $accessibilityConnected")
        sb.appendLine("Speaker before=$speakerBefore -> during=$speakerAfter")
        sb.appendLine("AudioTrack(USAGE_ASSISTANT) write: ${if (playbackOk) "OK" else "FAIL"}")
        sb.appendLine("--- Sources ---")
        checks.forEach { c ->
            sb.appendLine(
                "${c.label}: init=${c.initOk}, rec=${c.recordingOk}, silenced=${c.clientSilenced}, " +
                    "bytes=${c.bytesRead}, nonZero=${c.nonZeroSamples}, peak=${c.peakSample}, " +
                    "rms=${"%.4f".format(c.rmsNormalized)} -> ${c.note}"
            )
        }
        sb.appendLine("Summary: $summary")

        val report = sb.toString().trim()
        Log.i(TAG, "\n$report")
        ProbeReport(
            audioMode = modeStr,
            callState = callStateStr,
            accessibilityConnected = accessibilityConnected,
            speakerEnabledBefore = speakerBefore,
            speakerEnabledAfter = speakerAfter,
            checks = checks,
            playbackWriteOk = playbackOk,
            summary = summary,
            rawReport = report
        )
    }

    @SuppressLint("MissingPermission")
    private fun probeSource(context: Context, am: AudioManager?, source: Int, label: String): SourceCheck {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf, 4096)
        val record = try {
            AudioRecord(
                source,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (e: Exception) {
            return SourceCheck(label, false, false, null, 0, 0, 0, 0f, "ctor threw ${e.message}")
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            return SourceCheck(label, false, false, null, 0, 0, 0, 0f, "STATE_UNINITIALIZED")
        }

        return try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                return SourceCheck(label, true, false, null, 0, 0, 0, 0f, "startRecording did not enter RECORDING")
            }

            val buf = ByteArray(1024)
            val deadline = System.currentTimeMillis() + TEST_DURATION_MS
            var totalBytes = 0
            var nonZero = 0
            var peak = 0
            var sumSq = 0.0
            var sampleCount = 0
            var silenced: Boolean? = null

            while (System.currentTimeMillis() < deadline) {
                val n = record.read(buf, 0, buf.size)
                if (n < 0) {
                    return SourceCheck(label, true, false, silenced, totalBytes, nonZero, peak, 0f, "read error $n")
                }
                if (n > 0) {
                    totalBytes += n
                    var i = 0
                    while (i + 1 < n) {
                        val s = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
                        val a = abs(s)
                        if (s != 0) nonZero++
                        if (a > peak) peak = a
                        sumSq += s.toDouble() * s.toDouble()
                        sampleCount++
                        i += 2
                    }
                }
                if (silenced == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && am != null && totalBytes >= 4096) {
                    silenced = runCatching {
                        am.activeRecordingConfigurations
                            .firstOrNull { it.clientAudioSessionId == record.audioSessionId }
                            ?.isClientSilenced
                    }.getOrNull()
                }
            }

            if (silenced == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && am != null) {
                silenced = runCatching {
                    am.activeRecordingConfigurations
                        .firstOrNull { it.clientAudioSessionId == record.audioSessionId }
                        ?.isClientSilenced
                }.getOrNull()
            }

            val rms = if (sampleCount > 0) (sqrt(sumSq / sampleCount) / 32768.0).toFloat() else 0f
            val note = when {
                silenced == true -> "SILENCED BY OS"
                nonZero == 0 || peak == 0 -> "ALL-ZERO PCM"
                else -> "AUDIO CAPTURED"
            }
            SourceCheck(label, true, true, silenced, totalBytes, nonZero, peak, rms, note)
        } catch (e: Exception) {
            SourceCheck(label, true, false, null, 0, 0, 0, 0f, "exception ${e.message}")
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
        }
    }

    private fun testAssistantTonePlayback(): Boolean {
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufBytes = maxOf(minBuf, sampleRate / 5 * 2)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return false

        return try {
            // Very soft 440Hz beep (~120ms) so the user can hear if TTS speaker path also plays during call
            val samples = sampleRate / 8
            val pcm = ByteArray(samples * 2)
            for (i in 0 until samples) {
                val v = (sin(2.0 * Math.PI * 440.0 * i / sampleRate) * 1800.0).toInt().toShort().toInt()
                pcm[i * 2] = (v and 0xFF).toByte()
                pcm[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            track.play()
            val written = track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
            Thread.sleep(150)
            written > 0
        } catch (_: Exception) {
            false
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun isSpeakerActive(am: AudioManager?): Boolean {
        am ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (am.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return true
        }
        @Suppress("DEPRECATION")
        return am.isSpeakerphoneOn
    }

    private fun setSpeaker(am: AudioManager, on: Boolean) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (on) {
                    val spk = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (spk != null) am.setCommunicationDevice(spk)
                } else {
                    am.clearCommunicationDevice()
                }
            }
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = on
        }
    }

    private fun modeName(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> "MODE_NORMAL"
        AudioManager.MODE_RINGTONE -> "MODE_RINGTONE"
        AudioManager.MODE_IN_CALL -> "MODE_IN_CALL"
        AudioManager.MODE_IN_COMMUNICATION -> "MODE_IN_COMMUNICATION"
        AudioManager.MODE_CALL_SCREENING -> "MODE_CALL_SCREENING"
        else -> "MODE_$mode"
    }

    private fun readCallState(context: Context): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return "NO_READ_PHONE_STATE"
        }
        return runCatching {
            val tm = context.getSystemService(TelephonyManager::class.java)
            @Suppress("DEPRECATION")
            when (tm?.callState) {
                TelephonyManager.CALL_STATE_IDLE -> "IDLE"
                TelephonyManager.CALL_STATE_RINGING -> "RINGING"
                TelephonyManager.CALL_STATE_OFFHOOK -> "OFFHOOK"
                else -> "UNKNOWN"
            }
        }.getOrDefault("ERROR")
    }
}
