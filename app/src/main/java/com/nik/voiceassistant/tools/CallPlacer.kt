package com.nik.voiceassistant.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.service.PhoneAgentService

/**
 * Places phone calls for the `make_call` tool and scheduled/outgoing AI calls.
 * Uses TelecomManager.placeCall when possible so background/scheduled alarms can dial reliably,
 * with ACTION_CALL / ACTION_DIAL fallbacks.
 */
object CallPlacer {

    data class Result(
        val success: Boolean,
        val calling: String? = null,
        val speaker: Boolean = false,
        val error: String? = null
    )

    @SuppressLint("MissingPermission")
    fun place(
        context: Context,
        number: String?,
        speaker: Boolean,
        phoneAccountHandle: PhoneAccountHandle? = null
    ): Result {
        if (number.isNullOrBlank()) {
            return Result(success = false, error = "Give a phone number (use find_contact for a name)")
        }
        val clean = number.replace(Regex("[\\s()-]"), "")
        val tel = Uri.fromParts("tel", clean, null)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            // Without the permission the dialer can only be opened with the number filled in
            context.startActivity(Intent(Intent.ACTION_DIAL, tel).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return Result(
                success = false,
                error = "Phone call permission is off, so only the dialer opened; tap its Call button, and tell the user to allow Phone calls for Nik's voice"
            )
        }

        // TelecomManager.placeCall works cleanly even when triggered from background AlarmManager receivers
        val placedViaTelecom = runCatching {
            val tm = context.getSystemService(TelecomManager::class.java) ?: return@runCatching false
            val extras = Bundle().apply {
                if (phoneAccountHandle != null) {
                    putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, phoneAccountHandle)
                }
            }
            tm.placeCall(tel, extras)
            true
        }.getOrDefault(false)

        if (!placedViaTelecom) {
            context.startActivity(Intent(Intent.ACTION_CALL, tel).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        var onSpeaker = false
        if (speaker) {
            Thread.sleep(2500) // let the call screen come up
            // The in-call screen's own Speaker button is what the dialer respects; the audio route is the fallback
            onSpeaker = PhoneAgentService.instance?.switchOn(listOf("Speaker", "Speakerphone", "स्पीकर")) == true
            if (!onSpeaker) {
                val audio = context.getSystemService(AudioManager::class.java)
                @Suppress("DEPRECATION")
                runCatching { audio?.isSpeakerphoneOn = true; onSpeaker = audio?.isSpeakerphoneOn == true }
            }
        }
        return Result(success = true, calling = number, speaker = onSpeaker)
    }
}
