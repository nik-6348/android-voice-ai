package com.nik.voiceassistant.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.nik.voiceassistant.service.PaymentGuard
import com.nik.voiceassistant.service.PhoneAgentService
import com.nik.voiceassistant.service.VoiceAssistantService

/**
 * Automatically restores the VoiceAssistantService after device reboot or package update
 * if the user has enabled Wake Word detection in settings.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"
        private val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val isBootOrReplace = action in BOOT_ACTIONS
        val isUnlock = action == Intent.ACTION_USER_UNLOCKED
        // Exported for the system's boot/unlock broadcasts: anything else is ignored
        if (!isBootOrReplace && !isUnlock) return
        Log.i(TAG, "Received system event: $action")

        // On first user unlock after reboot (with Wi-Fi ready), wake Shizuku automatically without needing a PC
        com.nik.voiceassistant.shizuku.ShizukuAutoStarter.onBootOrUnlock(context, action)

        if (!isBootOrReplace) return

        // Screen control switched off for a payment app before the reboot comes back on
        PaymentGuard.restore(context)

        if (com.nik.voiceassistant.watchdog.CrashWatchdog.isInSafeMode(context)) {
            Log.w(TAG, "Safe Mode is active after repeated crashes — skipping background auto-start until cleared")
            return
        }

        // AlarmManager clears every armed alarm on reboot: re-arm every Scheduled, Condition macro & Scheduled AI call
        com.nik.voiceassistant.service.ScheduledTriggerMonitor.rescheduleAll(context)
        com.nik.voiceassistant.service.ConditionPollingEngine.rescheduleAll(context)
        com.nik.voiceassistant.service.CallAutomationScheduler.rescheduleAll(context)

        val prefs = context.getSharedPreferences("voice_assistant_settings", Context.MODE_PRIVATE)
        val isWakeWordEnabled = prefs.getBoolean("wake_word", false)

        if (isWakeWordEnabled) {
            Log.i(TAG, "Wake word is enabled, restoring background listening service...")
            if (PhoneAgentService.isEnabled(context) && PhoneAgentService.instance != null) {
                PhoneAgentService.instance?.bringUpListening()
            } else {
                VoiceAssistantService.startListening(context)
            }
        }
    }
}
