package com.nik.voiceassistant.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.nik.voiceassistant.data.call.CallAutomationLogic
import com.nik.voiceassistant.data.call.CallAutomationStore
import com.nik.voiceassistant.data.call.ScheduledOutgoingCall
import java.util.Calendar
import java.util.Date

/**
 * Arms exact AlarmManager wakeups for [ScheduledOutgoingCall] entries so Shiv dials and talks at
 * the configured date/time (one-time or weekly recurring), surviving process death and reboots.
 */
object CallAutomationScheduler {
    private const val TAG = "CallAutomationSched"
    const val ACTION_FIRE_SCHEDULED_CALL = "com.nik.voiceassistant.action.FIRE_SCHEDULED_CALL"
    const val EXTRA_CALL_ID = "scheduled_call_id"

    fun rescheduleAll(context: Context) {
        val app = context.applicationContext
        runCatching {
            val now = System.currentTimeMillis()
            CallAutomationStore.getScheduledCalls(app)
                .filter { it.enabled }
                .forEach { call ->
                    if (call.repeatDays.isNotEmpty() && call.triggerAtMs <= now) {
                        val cal = Calendar.getInstance().apply { timeInMillis = call.triggerAtMs }
                        val nextMs = CallAutomationLogic.nextRepeatOccurrenceMs(
                            cal.get(Calendar.HOUR_OF_DAY),
                            cal.get(Calendar.MINUTE),
                            call.repeatDays,
                            afterMs = now
                        )
                        val updated = CallAutomationStore.upsertScheduledCall(app, call.copy(triggerAtMs = nextMs))
                        scheduleOne(app, updated)
                    } else if (call.triggerAtMs > now - 60_000L) {
                        scheduleOne(app, call)
                    }
                }
        }.onFailure {
            Log.w(TAG, "rescheduleAll failed: ${it.message}")
        }
    }

    fun scheduleOne(context: Context, call: ScheduledOutgoingCall) {
        if (!call.enabled) {
            cancel(context, call.id)
            return
        }
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val pi = pendingIntent(app, call.id)
        val triggerMs = maxOf(System.currentTimeMillis() + 1_000L, call.triggerAtMs)
        try {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMs, pi)
            }
            Log.i(TAG, "Scheduled outgoing AI call '${call.contactName}' at ${Date(triggerMs)} (exact=$canExact)")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule call ${call.id}: ${e.message}")
        }
    }

    fun cancel(context: Context, callId: String) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.cancel(pendingIntent(app, callId)) }
    }

    private fun pendingIntent(context: Context, callId: String): PendingIntent {
        val intent = Intent(context, ScheduledCallReceiver::class.java).apply {
            action = ACTION_FIRE_SCHEDULED_CALL
            putExtra(EXTRA_CALL_ID, callId)
        }
        return PendingIntent.getBroadcast(
            context,
            ("sched_call:$callId").hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
