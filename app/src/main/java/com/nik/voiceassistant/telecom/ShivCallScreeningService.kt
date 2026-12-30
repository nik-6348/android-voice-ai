package com.nik.voiceassistant.telecom

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.CallScreeningService
import android.util.Log
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.data.call.CallAutomationStore
import com.nik.voiceassistant.service.CallHandoffController

/**
 * Android CallScreeningService that intercepts incoming cellular calls BEFORE the first ring:
 * - Blocks telemarketer `140`/`1800` spam prefixes when unknown
 * - Honors excluded VIPs / allowlist
 * - Optionally silences ringer before Away Mode hands off the call to Shiv
 */
class ShivCallScreeningService : CallScreeningService() {

    companion object {
        private const val TAG = "ShivCallScreening"
        private const val PREFS_NAME = "voice_assistant_settings"
        private const val PREF_BLOCK_SPAM = "screening_block_telemarketer"
        private const val PREF_SILENCE_AWAY = "screening_silence_unknown_away"

        fun isSpamShieldEnabled(context: android.content.Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .getBoolean(PREF_BLOCK_SPAM, true)

        fun setSpamShieldEnabled(context: android.content.Context, enabled: Boolean) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_BLOCK_SPAM, enabled).apply()
        }

        fun isSilenceUnknownAwayEnabled(context: android.content.Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .getBoolean(PREF_SILENCE_AWAY, false)

        fun setSilenceUnknownAwayEnabled(context: android.content.Context, enabled: Boolean) {
            context.applicationContext.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_SILENCE_AWAY, enabled).apply()
        }
    }

    override fun onScreenCall(callDetails: Call.Details) {
        val number = callDetails.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() }
        CallHandoffController.init(this)
        CallAutomationStore.ensureLoaded(this)

        val contactName = number?.let { lookupContactName(it) }
        val excluded = CallHandoffController.isNumberExcluded(number)
        val matchedRule = if (!excluded) {
            CallAutomationStore.findMatchingIncomingRule(this, number, contactName)
        } else null

        val decision = CallScreeningLogic.evaluate(
            callerNumber = number,
            contactKnown = !contactName.isNullOrBlank(),
            excluded = excluded,
            awayMode = CallHandoffController.state.value.awayMode,
            silenceUnknownOnAway = isSilenceUnknownAwayEnabled(this),
            blockSpamPrefixes = isSpamShieldEnabled(this),
            matchedRule = matchedRule
        )

        Log.i(TAG, "Screened call ${contactName ?: number ?: "private"} -> ${decision.action} (${decision.reason})")
        val builder = CallResponse.Builder()
        when (decision.action) {
            CallScreeningLogic.Action.ALLOW_RING -> {
                builder.setDisallowCall(false).setSilenceCall(false)
            }
            CallScreeningLogic.Action.SILENCE_RING -> {
                builder.setDisallowCall(false).setSilenceCall(true)
            }
            CallScreeningLogic.Action.DISALLOW_AND_REJECT -> {
                builder.setDisallowCall(true)
                    .setRejectCall(true)
                    .setSkipNotification(decision.skipNotification)
                    .setSkipCallLog(decision.skipCallLog)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Ensure CallResponse honors screening direction safely
        }
        respondToCall(callDetails, builder.build())
    }

    private fun lookupContactName(number: String): String? {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        return runCatching {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
    }
}
