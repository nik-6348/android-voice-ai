package com.nik.voiceassistant.telecom

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.telecom.TelecomManager
import com.nik.voiceassistant.data.call.IncomingCallRule

/**
 * Pure JVM decision engine for pre-ring Android CallScreeningService and Android Role queries
 * (`ROLE_DIALER` and `ROLE_CALL_SCREENING`).
 */
object CallScreeningLogic {

    enum class Action {
        ALLOW_RING,
        SILENCE_RING,
        DISALLOW_AND_REJECT
    }

    data class Decision(
        val action: Action,
        val skipNotification: Boolean = false,
        val skipCallLog: Boolean = false,
        val reason: String
    )

    private val SPAM_PREFIXES = listOf("+140", "140", "1800", "+91140")

    fun isTelemarketerPrefix(number: String?): Boolean {
        val clean = number.orEmpty().replace(Regex("[\\s()-]"), "")
        return SPAM_PREFIXES.any { clean.startsWith(it) }
    }

    fun evaluate(
        callerNumber: String?,
        contactKnown: Boolean,
        excluded: Boolean,
        awayMode: Boolean,
        silenceUnknownOnAway: Boolean,
        blockSpamPrefixes: Boolean,
        matchedRule: IncomingCallRule?
    ): Decision {
        if (excluded) {
            return Decision(Action.ALLOW_RING, reason = "Excluded VIP/allowlisted contact")
        }
        if (blockSpamPrefixes && !contactKnown && isTelemarketerPrefix(callerNumber)) {
            return Decision(
                action = Action.DISALLOW_AND_REJECT,
                skipNotification = true,
                skipCallLog = false,
                reason = "Blocked telemarketer prefix (${callerNumber.orEmpty()})"
            )
        }
        val ruleText = matchedRule?.customInstruction.orEmpty().lowercase()
        if (matchedRule != null && (ruleText.contains("reject") || ruleText.contains("block call"))) {
            return Decision(
                action = Action.DISALLOW_AND_REJECT,
                skipNotification = true,
                reason = "Blocked by rule: ${matchedRule.title}"
            )
        }
        if (awayMode && silenceUnknownOnAway && !contactKnown && matchedRule?.autoAnswer == true) {
            return Decision(
                action = Action.SILENCE_RING,
                reason = "Silencing ringtone while Away Mode hands call to Shiv"
            )
        }
        return Decision(Action.ALLOW_RING, reason = "Standard incoming ring")
    }
}

object TelecomRoleHelper {

    fun isDefaultDialer(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                return rm.isRoleHeld(RoleManager.ROLE_DIALER)
            }
        }
        val tm = context.getSystemService(TelecomManager::class.java)
        return tm?.defaultDialerPackage == context.packageName
    }

    fun isCallScreener(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val rm = context.getSystemService(RoleManager::class.java) ?: return false
        return rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    }

    fun buildDialerRoleIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                return rm.createRequestRoleIntent(RoleManager.ROLE_DIALER)
            }
        }
        @Suppress("DEPRECATION")
        return Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).apply {
            putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, context.packageName)
        }
    }

    fun buildScreeningRoleIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) {
                return rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
            }
        }
        return Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
    }
}
