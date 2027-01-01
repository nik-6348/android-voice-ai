package com.nik.voiceassistant.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.nik.voiceassistant.MainActivity
import com.nik.voiceassistant.R
import com.nik.voiceassistant.data.call.CallAutomationStore
import com.nik.voiceassistant.data.call.CallSummaryMeta
import com.nik.voiceassistant.data.call.CallSummaryStore
import com.nik.voiceassistant.data.context.CalendarContextProvider
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class DailyBrief(
    val generatedAtMs: Long,
    val title: String,
    val callsHandledToday: Int,
    val openActionItemsCount: Int,
    val whatsappRepliesToday: Int,
    val scheduledCallsUpcoming: Int,
    val nextCalendarLabel: String = "",
    val highlights: List<String> = emptyList()
)

/**
 * Generates Shiv's Morning (9 AM) & Evening (8 PM) Daily Brief summarizing calls, open action items,
 * WhatsApp auto-replies, upcoming scheduled AI calls, and live calendar agenda.
 */
object DailyBriefManager {
    private const val TAG = "DailyBriefManager"
    private const val PREFS_NAME = "voice_assistant_settings"
    private const val PREF_BRIEF_ENABLED = "daily_brief_enabled"
    private const val PREF_LAST_POSTED_SLOT = "daily_brief_last_slot"
    private const val CHANNEL_ID = "shiv_daily_brief"
    private const val NOTIF_ID = 4701
    const val ACTION_POST_DAILY_BRIEF = "com.nik.voiceassistant.action.POST_DAILY_BRIEF"

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _latestBrief = MutableStateFlow<DailyBrief?>(null)
    val latestBrief: StateFlow<DailyBrief?> = _latestBrief.asStateFlow()

    fun init(context: Context) {
        val app = context.applicationContext
        _enabled.value = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_BRIEF_ENABLED, true)
        refreshInMemory(app)
        if (_enabled.value) scheduleNext(app)
    }

    fun setEnabled(context: Context, on: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_BRIEF_ENABLED, on).apply()
        _enabled.value = on
        if (on) scheduleNext(app) else cancelSchedule(app)
    }

    fun refreshInMemory(context: Context, nowMs: Long = System.currentTimeMillis()): DailyBrief {
        val app = context.applicationContext
        WhatsAppRuleStore.ensureLoaded(app)
        CallAutomationStore.ensureLoaded(app)

        val startOfDay = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val calls = CallSummaryStore.getAllMetadata(app)
        val todayCalls = calls.filter { it.endedAt >= startOfDay }
        val openActions = calls.sumOf { it.openActionCount }
        val waToday = WhatsAppRuleStore.logs.value.count { it.timestampMs >= startOfDay && it.status == "Sent" }
        val upcomingScheduled = CallAutomationStore.getScheduledCalls(app)
            .filter { it.enabled && it.triggerAtMs >= nowMs }
            .sortedBy { it.triggerAtMs }
        val cal = CalendarContextProvider.readSnapshot(app, nowMs)
        val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        val calLabel = when {
            cal.activeEvent != null -> "Now: ${cal.activeEvent.title} (until ${timeFmt.format(Date(cal.activeEvent.endMs))})"
            cal.nextEvent != null -> "Next: ${cal.nextEvent.title} at ${timeFmt.format(Date(cal.nextEvent.startMs))}"
            else -> ""
        }

        val hour = Calendar.getInstance().apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY)
        val greeting = when {
            hour < 12 -> "Morning Brief"
            hour < 17 -> "Midday Brief"
            else -> "Evening Wrap-up"
        }

        val highlights = buildDailyHighlights(todayCalls, openActions, waToday, upcomingScheduled.size, calLabel)
        val brief = DailyBrief(
            generatedAtMs = nowMs,
            title = "Shiv $greeting",
            callsHandledToday = todayCalls.size,
            openActionItemsCount = openActions,
            whatsappRepliesToday = waToday,
            scheduledCallsUpcoming = upcomingScheduled.size,
            nextCalendarLabel = calLabel,
            highlights = highlights
        )
        _latestBrief.value = brief
        return brief
    }

    internal fun buildDailyHighlights(
        todayCalls: List<CallSummaryMeta>,
        openActions: Int,
        waToday: Int,
        upcomingScheduled: Int,
        calLabel: String
    ): List<String> = buildList {
        if (todayCalls.isNotEmpty()) {
            val urgent = todayCalls.count { it.category.equals("Urgent", true) || it.category.equals("Work", true) }
            val extra = if (urgent > 0) " ($urgent Work/Urgent)" else ""
            add("Handled ${todayCalls.size} call(s) today$extra")
        }
        if (openActions > 0) {
            add("$openActions pending follow-up action item(s) waiting")
        }
        if (waToday > 0) {
            add("Sent $waToday WhatsApp auto-reply message(s) today")
        }
        if (upcomingScheduled > 0) {
            add("$upcomingScheduled scheduled AI call(s) armed")
        }
        if (calLabel.isNotBlank()) {
            add(calLabel)
        }
        if (isEmpty()) {
            add("All clear — no missed follow-ups or pending tasks right now.")
        }
    }

    fun postNotificationNow(context: Context): DailyBrief {
        val app = context.applicationContext
        val brief = refreshInMemory(app)
        val nm = app.getSystemService(NotificationManager::class.java) ?: return brief
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Shiv Daily Brief", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply {
                        description = "Morning & evening digests of calls, tasks, and WhatsApp activity."
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
            )
        }
        val pi = PendingIntent.getActivity(
            app,
            4702,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val summaryLine = brief.highlights.joinToString(" • ")
        val notif = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_nik)
            .setContentTitle(brief.title)
            .setContentText(summaryLine)
            .setStyle(NotificationCompat.BigTextStyle().bigText(brief.highlights.joinToString("\n• ", prefix = "• ")))
            .setContentIntent(pi)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIF_ID, notif) }
        return brief
    }

    fun checkWindowAndPostIfDue(context: Context, nowMs: Long = System.currentTimeMillis()) {
        if (!_enabled.value) return
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val slot = when (hour) {
            in 8..10 -> "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.DAY_OF_YEAR)}-AM"
            in 19..21 -> "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.DAY_OF_YEAR)}-PM"
            else -> return
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(PREF_LAST_POSTED_SLOT, null) == slot) return
        prefs.edit().putString(PREF_LAST_POSTED_SLOT, slot).apply()
        postNotificationNow(context)
    }

    fun scheduleNext(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val next = computeNextBriefMillis(nowMs)
        val pi = briefPendingIntent(app)
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
        }.onFailure {
            Log.w(TAG, "Failed scheduling daily brief alarm: ${it.message}")
        }
    }

    fun cancelSchedule(context: Context) {
        val app = context.applicationContext
        runCatching { app.getSystemService(AlarmManager::class.java)?.cancel(briefPendingIntent(app)) }
    }

    internal fun computeNextBriefMillis(nowMs: Long): Long {
        val morning = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 9)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (morning.timeInMillis > nowMs + 60_000L) return morning.timeInMillis
        val evening = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 20)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (evening.timeInMillis > nowMs + 60_000L) return evening.timeInMillis
        morning.add(Calendar.DAY_OF_YEAR, 1)
        return morning.timeInMillis
    }

    private fun briefPendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            4703,
            Intent(context, DailyBriefReceiver::class.java).setAction(ACTION_POST_DAILY_BRIEF),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}

class DailyBriefReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        DailyBriefManager.init(context)
        if (DailyBriefManager.enabled.value) {
            DailyBriefManager.checkWindowAndPostIfDue(context)
            DailyBriefManager.scheduleNext(context)
        }
    }
}
