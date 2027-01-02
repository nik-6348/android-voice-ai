package com.nik.voiceassistant.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nik.voiceassistant.MainActivity
import com.nik.voiceassistant.R
import com.nik.voiceassistant.data.call.CallSummaryStore
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore
import com.nik.voiceassistant.security.EncryptedFileVault
import com.nik.voiceassistant.security.Redactor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

/**
 * Manages Shiv's Catch-Up state:
 * - Watermarks reviewed calls & WhatsApp threads so missed/swiped notifications are never lost
 * - Encrypted reminder store with AlarmManager exact/idle-safe alerts
 * - Single non-spammy rolling Catch-Up Summary notification updated as Shiv handles calls/WhatsApp
 */
object CatchUpStore {
    private const val TAG = "CatchUpStore"
    private const val PREFS_NAME = "voice_assistant_settings"
    private const val PREF_LAST_REVIEWED_MS = "catchup_last_reviewed_ms"
    private const val PREF_THREAD_REVIEWED_JSON = "catchup_thread_reviewed_json"
    private const val REMINDERS_FILE = "catchup_reminders.json.enc"
    private const val WA_TASKS_FILE = "catchup_wa_tasks.json.enc"
    private const val CHANNEL_CATCHUP = "shiv_catchup_rolling"
    private const val CHANNEL_REMINDER = "shiv_catchup_reminders"
    private const val NOTIF_ROLLING_ID = 4720
    private const val MAX_REMINDERS = 80
    private const val MAX_WA_TASKS = 80
    private val gson = Gson()

    const val ACTION_FIRE_REMINDER = "com.nik.voiceassistant.action.FIRE_CATCHUP_REMINDER"
    const val ACTION_REMINDER_DONE = "com.nik.voiceassistant.action.REMINDER_DONE"
    const val ACTION_REMINDER_SNOOZE = "com.nik.voiceassistant.action.REMINDER_SNOOZE"
    const val EXTRA_REMINDER_ID = "reminder_id"

    private val _lastReviewedMs = MutableStateFlow(0L)
    val lastReviewedMs: StateFlow<Long> = _lastReviewedMs.asStateFlow()

    private val _threadReviewedMap = MutableStateFlow<Map<String, Long>>(emptyMap())
    val threadReviewedMap: StateFlow<Map<String, Long>> = _threadReviewedMap.asStateFlow()

    private val _reminders = MutableStateFlow<List<CatchUpReminder>>(emptyList())
    val reminders: StateFlow<List<CatchUpReminder>> = _reminders.asStateFlow()

    private val _waTasks = MutableStateFlow<List<WhatsAppActionTask>>(emptyList())
    val waTasks: StateFlow<List<WhatsAppActionTask>> = _waTasks.asStateFlow()

    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    @Volatile private var loaded = false

    private fun reminderFile(context: Context): File =
        File(context.applicationContext.filesDir, REMINDERS_FILE)

    private fun waTasksFile(context: Context): File =
        File(context.applicationContext.filesDir, WA_TASKS_FILE)

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (loaded) return
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(PREF_LAST_REVIEWED_MS)) {
            // Initialize first-run watermark cleanly to 6 hours ago so recent activity appears immediately
            val initial = System.currentTimeMillis() - 6 * 3_600_000L
            prefs.edit().putLong(PREF_LAST_REVIEWED_MS, initial).apply()
            _lastReviewedMs.value = initial
        } else {
            _lastReviewedMs.value = prefs.getLong(PREF_LAST_REVIEWED_MS, 0L)
        }
        val rawMap = prefs.getString(PREF_THREAD_REVIEWED_JSON, null)
        _threadReviewedMap.value = parseThreadMap(rawMap)
        _reminders.value = loadReminders(app)
        _waTasks.value = loadWaTasks(app)
        loaded = true
    }

    private fun parseThreadMap(raw: String?): Map<String, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val json = JSONObject(raw)
            buildMap {
                json.keys().forEach { k -> put(k, json.optLong(k, 0L)) }
            }
        }.getOrDefault(emptyMap())
    }

    fun buildLiveSnapshot(context: Context): CatchUpSnapshot {
        val app = context.applicationContext
        ensureLoaded(app)
        WhatsAppRuleStore.ensureLoaded(app)
        backfillWaTasksFromRecentLogs(app, WhatsAppRuleStore.logs.value)
        val calls = CallSummaryStore.getAllMetadata(app)
        val callTasks = CatchUpLogic.collectOpenCallTasks(calls) { id ->
            CallSummaryStore.getById(app, id)?.actionItems.orEmpty()
        }
        val waTasks = CatchUpLogic.collectOpenWhatsAppTasks(_waTasks.value)
        val openTasks = (callTasks + waTasks).sortedByDescending { it.callEndedAtMs }
        return CatchUpLogic.buildSnapshot(
            callsMeta = calls,
            waLogs = WhatsAppRuleStore.logs.value,
            openTasks = openTasks,
            reminders = _reminders.value,
            lastReviewedAtMs = _lastReviewedMs.value,
            perThreadReviewedMap = _threadReviewedMap.value
        )
    }

    @Synchronized
    private fun backfillWaTasksFromRecentLogs(
        context: Context,
        logs: List<com.nik.voiceassistant.data.whatsapp.WhatsAppReplyLog>
    ) {
        if (logs.isEmpty()) return
        val existing = _waTasks.value.toMutableList()
        val seenKeys = existing.map { it.dedupeKey }.toMutableSet()
        var added = 0
        for (log in logs.take(25)) {
            if (log.isGroup || log.status.equals("Paused", ignoreCase = true)) continue
            val chatKey = "com.whatsapp:${log.chatTitle.trim().lowercase()}"
            val extracted = CatchUpLogic.extractFallbackWhatsAppTasks(
                chatKey = chatKey,
                chatTitle = log.chatTitle,
                text = log.incomingPreview,
                nowMs = log.timestampMs
            )
            for (item in extracted) {
                if (seenKeys.add(item.dedupeKey)) {
                    existing.add(item)
                    added++
                }
            }
        }
        if (added > 0) {
            val sorted = existing.sortedByDescending { it.createdAtMs }.take(MAX_WA_TASKS)
            _waTasks.value = sorted
            EncryptedFileVault.writeEncryptedText(context, waTasksFile(context), gson.toJson(sorted))
        }
    }

    @Synchronized
    fun captureWhatsAppActionItems(
        context: Context,
        chatKey: String,
        chatTitle: String,
        text: String,
        explicitTasks: List<String>? = null,
        timestampMs: Long = System.currentTimeMillis()
    ): Int {
        val app = context.applicationContext
        ensureLoaded(app)
        val items = if (!explicitTasks.isNullOrEmpty()) {
            explicitTasks.mapNotNull { raw ->
                val clean = Redactor.forStorage(raw.trim()).take(140)
                if (clean.isBlank()) null
                else WhatsAppActionTask(
                    chatKey = chatKey,
                    chatTitle = Redactor.forStorage(chatTitle.trim()).ifBlank { "WhatsApp" },
                    text = clean,
                    dedupeKey = CatchUpLogic.buildWhatsAppTaskDedupeKey(chatKey, clean),
                    createdAtMs = timestampMs,
                    done = false
                )
            }
        } else {
            CatchUpLogic.extractFallbackWhatsAppTasks(
                chatKey = chatKey,
                chatTitle = Redactor.forStorage(chatTitle.trim()).ifBlank { "WhatsApp" },
                text = Redactor.forStorage(text),
                nowMs = timestampMs
            )
        }
        if (items.isEmpty()) return 0

        val existing = _waTasks.value.toMutableList()
        val seenKeys = existing.map { it.dedupeKey }.toMutableSet()
        var added = 0
        for (item in items) {
            if (seenKeys.add(item.dedupeKey)) {
                existing.add(0, item)
                added++
            }
        }
        if (added > 0) {
            persistWaTasks(app, existing.take(MAX_WA_TASKS))
        }
        return added
    }

    @Synchronized
    fun markWaTaskDone(context: Context, id: String, done: Boolean = true) {
        val app = context.applicationContext
        ensureLoaded(app)
        val updated = _waTasks.value.map { if (it.id == id) it.copy(done = done) else it }
        persistWaTasks(app, updated)
    }

    @Synchronized
    fun markAllReviewed(context: Context) {
        val app = context.applicationContext
        ensureLoaded(app)
        val now = System.currentTimeMillis()
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(PREF_LAST_REVIEWED_MS, now)
            .remove(PREF_THREAD_REVIEWED_JSON)
            .apply()
        _lastReviewedMs.value = now
        _threadReviewedMap.value = emptyMap()
        _version.value = now
        runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ROLLING_ID) }
    }

    @Synchronized
    fun markThreadReviewed(context: Context, threadKey: String) {
        val app = context.applicationContext
        ensureLoaded(app)
        val now = System.currentTimeMillis()
        val updated = _threadReviewedMap.value.toMutableMap().apply {
            put(threadKey, now)
        }
        val json = JSONObject().apply {
            updated.forEach { (k, v) -> put(k, v) }
        }
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(PREF_THREAD_REVIEWED_JSON, json.toString()).apply()
        _threadReviewedMap.value = updated
        _version.value = now
    }

    fun notifyActivityChanged(context: Context, postRollingNotif: Boolean = true) {
        val app = context.applicationContext
        ensureLoaded(app)
        _version.value = System.currentTimeMillis()
        if (postRollingNotif) {
            postRollingSummaryNotification(app)
        }
    }

    /** Posts or quietly updates ONE rolling Catch-Up notification when calls/WA need review. */
    fun postRollingSummaryNotification(context: Context) {
        val app = context.applicationContext
        val snap = buildLiveSnapshot(app)
        val unreviewedTotal = snap.unreviewedCalls.size + snap.unreviewedWaThreads.size
        if (unreviewedTotal == 0) return

        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_CATCHUP,
                    "Shiv Catch-Up Digest",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Single rolling summary of Shiv's handled calls, WhatsApp threads, and open tasks."
                    setShowBadge(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        }
        val openPi = PendingIntent.getActivity(
            app,
            4721,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val lines = buildList {
            snap.unreviewedCalls.take(3).forEach { c ->
                add("Call • ${c.callerLabel}: ${c.summarySnippet.ifBlank { c.category }}")
            }
            snap.unreviewedWaThreads.take(3).forEach { w ->
                val flag = if (w.needsAttention) "[!] " else ""
                add("WA • $flag${w.chatTitle} (${w.unreviewedCount}): ${w.oneLineSummary}")
            }
            if (snap.openCallTasks.isNotEmpty()) {
                add("Tasks waiting: ${snap.openCallTasks.size} pending action item(s)")
            }
        }
        val title = "Shiv Catch-Up: ${snap.headline}"
        val inboxStyle = NotificationCompat.InboxStyle().setBigContentTitle(title)
        lines.forEach { inboxStyle.addLine(it) }

        val notif = NotificationCompat.Builder(app, CHANNEL_CATCHUP)
            .setSmallIcon(R.drawable.ic_stat_nik)
            .setContentTitle(title)
            .setContentText(lines.firstOrNull() ?: snap.headline)
            .setStyle(inboxStyle)
            .setContentIntent(openPi)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        runCatching { nm.notify(NOTIF_ROLLING_ID, notif) }
    }

    @Synchronized
    fun scheduleReminder(
        context: Context,
        title: String,
        detail: String = "",
        targetLabel: String = "",
        phoneNumber: String? = null,
        sourceCallId: String? = null,
        triggerAtMs: Long
    ): CatchUpReminder {
        val app = context.applicationContext
        ensureLoaded(app)
        val entry = CatchUpReminder(
            title = Redactor.forStorage(title.trim()).ifBlank { "Follow-up Reminder" },
            detail = Redactor.forStorage(detail.trim()),
            targetLabel = Redactor.forStorage(targetLabel.trim()),
            phoneNumber = phoneNumber?.trim()?.takeIf { it.isNotBlank() },
            sourceCallId = sourceCallId,
            triggerAtMs = triggerAtMs.coerceAtLeast(System.currentTimeMillis() + 10_000L)
        )
        val updated = (listOf(entry) + _reminders.value).take(MAX_REMINDERS)
        persistReminders(app, updated)
        armAlarm(app, entry)
        return entry
    }

    @Synchronized
    fun markReminderDone(context: Context, id: String, done: Boolean = true) {
        val app = context.applicationContext
        ensureLoaded(app)
        val updated = _reminders.value.map { if (it.id == id) it.copy(done = done) else it }
        persistReminders(app, updated)
        cancelAlarmAndNotif(app, id)
    }

    @Synchronized
    fun deleteReminder(context: Context, id: String) {
        val app = context.applicationContext
        ensureLoaded(app)
        val updated = _reminders.value.filterNot { it.id == id }
        persistReminders(app, updated)
        cancelAlarmAndNotif(app, id)
    }

    @Synchronized
    fun snoozeReminder(context: Context, id: String, addMinutes: Int = 15) {
        val app = context.applicationContext
        ensureLoaded(app)
        val nextMs = System.currentTimeMillis() + addMinutes.coerceIn(1, 1440) * 60_000L
        var target: CatchUpReminder? = null
        val updated = _reminders.value.map {
            if (it.id == id) {
                val r = it.copy(triggerAtMs = nextMs, fired = false, done = false)
                target = r
                r
            } else it
        }
        persistReminders(app, updated)
        cancelAlarmAndNotif(app, id)
        target?.let { armAlarm(app, it) }
    }

    internal fun onReminderAlarmFired(context: Context, reminderId: String) {
        val app = context.applicationContext
        ensureLoaded(app)
        val reminder = _reminders.value.firstOrNull { it.id == reminderId && !it.done } ?: return
        val updated = _reminders.value.map { if (it.id == reminderId) it.copy(fired = true) else it }
        persistReminders(app, updated)
        postReminderAlertNotification(app, reminder)
    }

    private fun postReminderAlertNotification(context: Context, r: CatchUpReminder) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_REMINDER,
                    "Shiv Action Reminders",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "High-priority callback and follow-up task reminders from Shiv."
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    enableVibration(true)
                }
            )
        }
        val reqBase = (r.id.hashCode() and 0x7FFF) + 10000
        val openPi = PendingIntent.getActivity(
            context,
            reqBase,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val donePi = PendingIntent.getBroadcast(
            context,
            reqBase + 1,
            Intent(context, CatchUpReminderReceiver::class.java)
                .setAction(ACTION_REMINDER_DONE)
                .putExtra(EXTRA_REMINDER_ID, r.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snoozePi = PendingIntent.getBroadcast(
            context,
            reqBase + 2,
            Intent(context, CatchUpReminderReceiver::class.java)
                .setAction(ACTION_REMINDER_SNOOZE)
                .putExtra(EXTRA_REMINDER_ID, r.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val body = buildString {
            if (r.targetLabel.isNotBlank()) append("${r.targetLabel} • ")
            append(r.detail.ifBlank { "Scheduled Shiv follow-up reminder" })
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_stat_nik)
            .setContentTitle("Reminder: ${r.title}")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openPi)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .addAction(0, "Mark Done", donePi)
            .addAction(0, "Snooze 15m", snoozePi)

        if (!r.phoneNumber.isNullOrBlank()) {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", r.phoneNumber, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val dialPi = PendingIntent.getActivity(
                context,
                reqBase + 3,
                dialIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Call", dialPi)
        }
        runCatching { nm.notify(notifIdForReminder(r.id), builder.build()) }
    }

    private fun notifIdForReminder(id: String): Int = 4800 + (id.hashCode() and 0x1FF)

    private fun armAlarm(context: Context, r: CatchUpReminder) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = reminderPendingIntent(context, r.id)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.triggerAtMs, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.triggerAtMs, pi)
            }
        }.onFailure {
            Log.w(TAG, "Failed scheduling reminder alarm: ${it.message}")
        }
    }

    private fun cancelAlarmAndNotif(context: Context, id: String) {
        runCatching { context.getSystemService(AlarmManager::class.java)?.cancel(reminderPendingIntent(context, id)) }
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(notifIdForReminder(id)) }
    }

    private fun reminderPendingIntent(context: Context, id: String): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            5000 + (id.hashCode() and 0x3FF),
            Intent(context, CatchUpReminderReceiver::class.java)
                .setAction(ACTION_FIRE_REMINDER)
                .putExtra(EXTRA_REMINDER_ID, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun loadReminders(context: Context): List<CatchUpReminder> {
        val f = reminderFile(context)
        if (!f.exists()) return emptyList()
        return runCatching {
            val raw = EncryptedFileVault.readText(context, f) ?: return emptyList()
            gson.fromJson<List<CatchUpReminder>>(raw, object : TypeToken<List<CatchUpReminder>>() {}.type)
                .orEmpty()
                .filterNotNull()
        }.getOrDefault(emptyList())
    }

    private fun persistReminders(context: Context, list: List<CatchUpReminder>) {
        _reminders.value = list
        _version.value = System.currentTimeMillis()
        EncryptedFileVault.writeEncryptedText(context, reminderFile(context), gson.toJson(list))
    }

    private fun loadWaTasks(context: Context): List<WhatsAppActionTask> {
        val f = waTasksFile(context)
        if (!f.exists()) return emptyList()
        return runCatching {
            val raw = EncryptedFileVault.readText(context, f) ?: return emptyList()
            gson.fromJson<List<WhatsAppActionTask>>(raw, object : TypeToken<List<WhatsAppActionTask>>() {}.type)
                .orEmpty()
                .filterNotNull()
        }.getOrDefault(emptyList())
    }

    private fun persistWaTasks(context: Context, list: List<WhatsAppActionTask>) {
        _waTasks.value = list
        _version.value = System.currentTimeMillis()
        EncryptedFileVault.writeEncryptedText(context, waTasksFile(context), gson.toJson(list))
    }
}

class CatchUpReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val id = intent?.getStringExtra(CatchUpStore.EXTRA_REMINDER_ID).orEmpty()
        if (id.isBlank()) return
        when (intent?.action) {
            CatchUpStore.ACTION_FIRE_REMINDER -> CatchUpStore.onReminderAlarmFired(context, id)
            CatchUpStore.ACTION_REMINDER_DONE -> CatchUpStore.markReminderDone(context, id, true)
            CatchUpStore.ACTION_REMINDER_SNOOZE -> CatchUpStore.snoozeReminder(context, id, 15)
        }
    }
}
