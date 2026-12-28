package com.nik.voiceassistant.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.nik.voiceassistant.R
import com.nik.voiceassistant.data.call.CallAutomationLogic
import com.nik.voiceassistant.data.call.CallAutomationStore
import java.util.Calendar

/**
 * Fires when a [ScheduledOutgoingCall] alarm triggers. Updates one-shot/recurring schedule state,
 * guards against overlapping calls, and launches Shiv's autonomous outgoing AI call.
 */
class ScheduledCallReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "ScheduledCallReceiver"
        private const val CHANNEL_ID = "call_handoff_channel"
        private const val NOTIF_BASE = 4450
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val callId = intent?.getStringExtra(CallAutomationScheduler.EXTRA_CALL_ID) ?: return
        val app = context.applicationContext
        val call = CallAutomationStore.getScheduledCallById(app, callId)
        if (call == null || !call.enabled) {
            Log.i(TAG, "Scheduled call $callId missing or disabled — skipping")
            return
        }

        CallHandoffController.init(app)
        val now = System.currentTimeMillis()

        // Reschedule recurring weekly calls immediately, or disable one-time calls
        val nextCallState = if (call.repeatDays.isEmpty()) {
            call.copy(enabled = false, lastRunAtMs = now)
        } else {
            val cal = Calendar.getInstance().apply { timeInMillis = call.triggerAtMs }
            val nextMs = CallAutomationLogic.nextRepeatOccurrenceMs(
                cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE),
                call.repeatDays,
                afterMs = now + 60_000L
            )
            call.copy(triggerAtMs = nextMs, lastRunAtMs = now)
        }

        if (CallHandoffController.state.value.inCall) {
            val skipped = nextCallState.copy(lastStatus = "Skipped (another call active)")
            CallAutomationStore.upsertScheduledCall(app, skipped)
            if (skipped.enabled) CallAutomationScheduler.scheduleOne(app, skipped)
            postNotice(
                app,
                "Scheduled call skipped",
                "Skipped calling ${call.contactName} because a phone call was already active."
            )
            return
        }

        val res = CallHandoffController.startOutgoingAiCall(
            context = app,
            number = call.phoneNumber,
            contactLabel = call.contactName,
            purpose = call.customInstruction,
            languageKey = call.languageKey
        )

        val status = if (res.success) "Dialed by Shiv" else "Failed: ${res.error ?: "Dial error"}"
        val updated = CallAutomationStore.upsertScheduledCall(app, nextCallState.copy(lastStatus = status))
        if (updated.enabled && updated.repeatDays.isNotEmpty()) {
            CallAutomationScheduler.scheduleOne(app, updated)
        }

        postNotice(
            app,
            if (res.success) "Scheduled AI Call • ${call.contactName}" else "Scheduled Call Failed",
            if (res.success) "Shiv is calling ${call.contactName}: \"${call.customInstruction.take(90)}\""
            else (res.error ?: "Could not place scheduled call to ${call.contactName}")
        )
    }

    private fun postNotice(context: Context, title: String, body: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Call Handoff (Shiv)",
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_nik)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { nm.notify(NOTIF_BASE + (title.hashCode() and 0xFF), notif) }
    }
}
