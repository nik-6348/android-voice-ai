package com.nik.voiceassistant.updater

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import com.nik.voiceassistant.data.trace.AgentTrace

/**
 * Receives `PackageInstaller.Session` commit callbacks when installing a verified OTA update
 * without Shizuku (standard Android user-approved install session).
 */
class OtaInstallReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "OtaInstallReceiver"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        intent ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching {
                        context.startActivity(confirmIntent)
                        OtaUpdateManager.onSystemPromptShown()
                    }.onFailure {
                        OtaUpdateManager.onInstallResult(false, "Couldn't open install confirmation: ${it.message}")
                    }
                } else {
                    OtaUpdateManager.onInstallResult(false, "System install confirmation missing")
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                Log.i(TAG, "OTA PackageInstaller completed successfully")
                AgentTrace.log(AgentTrace.Kind.SESSION, "OTA update installed successfully")
                OtaUpdateManager.onInstallResult(true, "Update installed successfully")
            }

            else -> {
                Log.w(TAG, "OTA PackageInstaller failed ($status): $message")
                AgentTrace.log(AgentTrace.Kind.WARNING, "OTA install failed ($status): $message")
                OtaUpdateManager.onInstallResult(
                    false,
                    if (status == PackageInstaller.STATUS_FAILURE_ABORTED) "Update cancelled"
                    else "Install failed ($status): ${message.ifBlank { "unknown error" }}"
                )
            }
        }
    }
}
