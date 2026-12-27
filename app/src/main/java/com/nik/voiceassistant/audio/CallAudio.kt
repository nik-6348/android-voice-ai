package com.nik.voiceassistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Manages audio focus and optional communication-mode routing during a conversation.
 *
 * By default (`callMode = false`), uses normal assistant/media audio (`MODE_NORMAL` +
 * `USAGE_ASSISTANT`) so Android never treats the phone like a voice call, stereo speakers and
 * Bluetooth A2DP work normally, and audio never gets stuck on the top earpiece speaker.
 *
 * When `callMode = true` (hands-free barge-in), puts the phone in `MODE_IN_COMMUNICATION`
 * for hardware AEC and always restores `MODE_NORMAL` for our PID on exit (even if a real
 * phone call temporarily took over the mode stack).
 */
class CallAudio(
    private val context: Context,
    // Another app took audio focus (an incoming phone call, or media playback like YouTube).
    // Boolean = permanent loss (false = transient loss). Called on the main thread.
    private val onFocusLost: (permanent: Boolean) -> Unit = {}
) {

    companion object {
        private const val TAG = "CallAudio"
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var focus: AudioFocusRequest? = null
    private var commListener: Any? = null
    @Volatile private var active = false
    @Volatile private var inCallMode = false

    /**
     * Idempotent. Returns false if audio focus was refused (e.g. a phone call is on).
     */
    @Synchronized
    fun enter(callMode: Boolean = false): Boolean {
        val am = audio ?: return false
        if (active && inCallMode == callMode) return true
        if (active) exit()
        try {
            // A phone call owns the audio mode and routing: don't take them over
            if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_RINGTONE) {
                Log.w(TAG, "Phone call in progress: not taking audio focus")
                return false
            }
            active = true
            inCallMode = callMode
            if (callMode) {
                com.nik.voiceassistant.watchdog.CrashWatchdog.markAudioModeModified(context, true)
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                routeToSpeakerUnlessHeadset(am)
            }
            val usage = if (callMode) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT
            val focusGain = if (callMode) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            val request = AudioFocusRequest.Builder(focusGain)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener({ change ->
                    Log.w(TAG, "Audio focus changed: $change")
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        if (active) onFocusLost(change == AudioManager.AUDIOFOCUS_LOSS)
                    }
                }, main)
                .build()
            focus = request
            if (am.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                Log.w(TAG, "Audio focus refused")
                if (callMode) exit() else {
                    active = false
                    focus = null
                }
                return false
            }
            if (callMode) {
                routeToSpeakerUnlessHeadset(am)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val listener = AudioManager.OnCommunicationDeviceChangedListener { dev ->
                        if (active && inCallMode && dev?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                            routeToSpeakerUnlessHeadset(am)
                        }
                    }
                    commListener = listener
                    am.addOnCommunicationDeviceChangedListener(context.mainExecutor, listener)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't set up audio: ${e.message}")
            if (callMode) exit()
            return false
        }
        return true
    }

    /** Idempotent: gives back focus and always releases our PID's communication routing/mode. */
    @Synchronized
    fun exit() {
        val am = audio ?: return
        if (!active && !inCallMode && am.mode != AudioManager.MODE_IN_COMMUNICATION) return
        val wasCallMode = inCallMode || am.mode == AudioManager.MODE_IN_COMMUNICATION
        active = false
        inCallMode = false
        try {
            focus?.let { am.abandonAudioFocusRequest(it) }
            focus = null
            if (wasCallMode) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (commListener as? AudioManager.OnCommunicationDeviceChangedListener)?.let {
                        runCatching { am.removeOnCommunicationDeviceChangedListener(it) }
                    }
                    commListener = null
                    am.clearCommunicationDevice()
                } else {
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = false
                }
                // Always reset our own PID's mode to MODE_NORMAL: AudioService tracks setMode per PID,
                // so even if a real phone call was active briefly, skipping this leaks MODE_IN_COMMUNICATION.
                am.mode = AudioManager.MODE_NORMAL
                com.nik.voiceassistant.watchdog.CrashWatchdog.markAudioModeModified(context, false)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't restore audio: ${e.message}")
        }
    }

    private fun routeToSpeakerUnlessHeadset(am: AudioManager) {
        val personal = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = am.availableCommunicationDevices
            val pick = devices.firstOrNull { it.type in personal } ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            pick?.let { am.setCommunicationDevice(it) }
        } else {
            val hasHeadset = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in personal }
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = !hasHeadset
        }
    }
}
