package com.nik.voiceassistant.service

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.security.Redactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Headless inline reply manager for messaging apps (WhatsApp, Telegram, Signal, Google Messages, Slack, etc.)
 * using Android's native Notification and RemoteInput architecture.
 *
 * ZERO-UI / Pure Background:
 * When a message arrives, its reply action is cached in memory. Replies are dispatched directly
 * through the app's PendingIntent. No app is launched, the screen is never turned on, and no
 * accessibility gestures or screen interaction are required.
 */
object DirectReplyManager {
    private const val TAG = "DirectReplyManager"
    private const val MAX_SESSIONS = 50
    private const val SESSION_TTL_MS = 30 * 60_000L // 30 minutes

    data class ReplySession(
        val notificationKey: String,
        val packageName: String,
        val appLabel: String,
        val sender: String,
        val snippet: String,
        val replyAction: NotificationCompat.Action?,
        val remoteInput: RemoteInput?,
        val timestamp: Long = System.currentTimeMillis()
    ) {
        val canReply: Boolean get() = replyAction != null && remoteInput != null
    }

    private val sessions = ConcurrentHashMap<String, ReplySession>()
    private val pendingRemovals = ConcurrentHashMap<String, Long>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Captures an incoming notification (and its inline RemoteInput reply action if present).
     */
    fun register(
        context: Context,
        sbn: StatusBarNotification,
        appLabel: String,
        sender: String,
        snippet: String,
        isLivePost: Boolean = true
    ) {
        val notification = sbn.notification ?: return
        if (sender.isBlank() && snippet.isBlank()) return
        // Skip persistent foreground-service / silent progress notifications unless they support reply
        val replyPair = findReplyAction(notification)
        val isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
        if (isOngoing && replyPair == null) return

        // Prune stale sessions if nearing capacity
        val now = System.currentTimeMillis()
        if (sessions.size >= MAX_SESSIONS) {
            sessions.entries.removeIf { now - it.value.timestamp > SESSION_TTL_MS }
            if (sessions.size >= MAX_SESSIONS * 2) {
                val oldest = sessions.entries.minByOrNull { it.value.timestamp }?.key
                if (oldest != null) sessions.remove(oldest)
            }
        }

        val existing = sessions[sbn.key]
        // Preserve previous non-null RemoteInput replyAction if WhatsApp updates the notification bundle without it
        val resolvedReplyAction = replyPair?.first ?: existing?.replyAction
        val resolvedRemoteInput = replyPair?.second ?: existing?.remoteInput
        val postTime = sbn.postTime.takeIf { it > 0L } ?: now
        // Live notification posts must never expire just because an ongoing chat notification kept an older postTime
        val resolvedTimestamp = if (isLivePost) maxOf(postTime, now) else postTime

        val session = ReplySession(
            notificationKey = sbn.key,
            packageName = sbn.packageName,
            appLabel = appLabel,
            sender = sender,
            snippet = snippet,
            replyAction = resolvedReplyAction,
            remoteInput = resolvedRemoteInput,
            timestamp = resolvedTimestamp
        )
        pendingRemovals.remove(sbn.key)
        sessions[sbn.key] = session
        Log.d(TAG, "Registered notification: app='$appLabel' pkg='${sbn.packageName}' sender='$sender' canReply=${session.canReply}")
    }

    /**
     * Removes an active session immediately when its notification is dismissed or cancelled.
     */
    fun unregister(key: String?) {
        if (!key.isNullOrBlank()) {
            pendingRemovals.remove(key)
            sessions.remove(key)
        }
    }

    /**
     * Schedules removal after [graceMs] unless a fresh notification update refreshes [key] first.
     * Prevents transient WhatsApp notification churn from breaking coalesced auto-replies.
     */
    fun scheduleUnregister(key: String?, graceMs: Long = 5_000L) {
        if (key.isNullOrBlank()) return
        if (graceMs <= 0L) {
            unregister(key)
            return
        }
        val scheduledAt = System.currentTimeMillis()
        pendingRemovals[key] = scheduledAt
        cleanupScope.launch {
            delay(graceMs)
            if (pendingRemovals[key] == scheduledAt) {
                pendingRemovals.remove(key)
                val current = sessions[key]
                if (current != null && current.timestamp <= scheduledAt) {
                    sessions.remove(key)
                }
            }
        }
    }

    /**
     * Finds the reply action from standard Notification actions, WearableExtender actions,
     * or native platform Notification.actions.
     */
    fun findReplyAction(notification: Notification): Pair<NotificationCompat.Action, RemoteInput>? {
        // 1. Direct NotificationCompat actions
        val count = NotificationCompat.getActionCount(notification)
        for (i in 0 until count) {
            val action = NotificationCompat.getAction(notification, i) ?: continue
            if (action.actionIntent == null) continue
            val remoteInputs = action.remoteInputs ?: continue
            for (ri in remoteInputs) {
                if (ri.allowFreeFormInput && ri.resultKey != null) {
                    return Pair(action, ri)
                }
            }
        }

        // 2. WearableExtender actions (WhatsApp, Signal and others frequently put wearable actions with RemoteInput)
        val wearableActions = NotificationCompat.WearableExtender(notification).actions
        for (action in wearableActions) {
            if (action.actionIntent == null) continue
            val remoteInputs = action.remoteInputs ?: continue
            for (ri in remoteInputs) {
                if (ri.allowFreeFormInput && ri.resultKey != null) {
                    return Pair(action, ri)
                }
            }
        }

        // 3. Native platform Notification.actions on API 24+ fallback
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && notification.actions != null) {
            for (act in notification.actions) {
                if (act.actionIntent == null) continue
                val inputs = act.remoteInputs ?: continue
                for (ri in inputs) {
                    if (ri.allowFreeFormInput && ri.resultKey != null) {
                        val compatRi = RemoteInput.Builder(ri.resultKey)
                            .setLabel(ri.label)
                            .setChoices(ri.choices)
                            .setAllowFreeFormInput(ri.allowFreeFormInput)
                            .build()
                        val compatAction = NotificationCompat.Action.Builder(
                            act.icon, act.title, act.actionIntent
                        ).addRemoteInput(compatRi).build()
                        return Pair(compatAction, compatRi)
                    }
                }
            }
        }

        return null
    }

    /**
     * Pure validation logic (no Android runtime required, unit-testable).
     */
    fun validate(replyText: String): String? {
        if (replyText.trim().isEmpty()) return "Reply message cannot be empty"
        return null
    }

    /**
     * Sends a reply to an incoming conversation headlessly without opening any UI.
     * [packageName]: optional app filter (e.g. "com.whatsapp" or "whatsapp" or "Messages")
     * [senderQuery]: optional contact/sender name filter (e.g. "Papa" or "Rahul")
     * [replyText]: the text to reply
     */
    fun reply(
        context: Context,
        packageName: String?,
        senderQuery: String?,
        replyText: String,
        preferredNotificationKey: String? = null
    ): Map<String, Any?> {
        val validationError = validate(replyText)
        if (validationError != null) {
            return mapOf("success" to false, "error" to validationError)
        }
        val cleanReply = replyText.trim()

        val now = System.currentTimeMillis()
        val activeList = sessions.values
            .filter { it.canReply && now - it.timestamp <= SESSION_TTL_MS }
            .sortedByDescending { it.timestamp }

        if (activeList.isEmpty()) {
            return mapOf(
                "success" to false,
                "error" to "No active incoming messages available to reply to. The notification might have been cleared or expired."
            )
        }

        val target = preferredNotificationKey
            ?.takeIf { it.isNotBlank() }
            ?.let { key -> activeList.firstOrNull { it.notificationKey == key } }
            ?: activeList.firstOrNull { session ->
                val matchPkg = packageName.isNullOrBlank() ||
                    session.packageName.contains(packageName, ignoreCase = true) ||
                    session.appLabel.contains(packageName, ignoreCase = true)
                val matchSender = senderQuery.isNullOrBlank() ||
                    session.sender.contains(senderQuery, ignoreCase = true)
                matchPkg && matchSender
            }
            ?: return mapOf(
            "success" to false,
            "error" to "No matching incoming message found for ${listOfNotNull(packageName, senderQuery).joinToString(", ")}. Available senders: ${activeList.map { it.sender }.distinct().joinToString()}"
        )

        val action = target.replyAction
        val ri = target.remoteInput
        val pendingIntent = action?.actionIntent ?: return mapOf(
            "success" to false,
            "error" to "Reply action does not have a valid PendingIntent"
        )
        if (ri == null) {
            return mapOf(
                "success" to false,
                "error" to "This notification does not support direct inline reply"
            )
        }

        return try {
            val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            val bundle = Bundle()
            bundle.putCharSequence(ri.resultKey, cleanReply)
            RemoteInput.addResultsToIntent(arrayOf(ri), intent, bundle)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val opts = android.app.ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                    .toBundle()
                pendingIntent.send(context, 0, intent, null, null, null, opts)
            } else {
                pendingIntent.send(context, 0, intent)
            }
            Log.i(TAG, "Direct reply dispatched headlessly to '${target.sender}' on ${target.appLabel}")
            mapOf(
                "success" to true,
                "app" to target.appLabel,
                "sender" to target.sender,
                "method" to "headless_remote_input",
                "message" to "Reply sent headlessly to ${target.sender} on ${target.appLabel}: \"$cleanReply\""
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send direct reply to ${target.sender}: ${e.message}", e)
            mapOf(
                "success" to false,
                "error" to "Failed to send reply to ${target.sender}: ${e.message}"
            )
        }
    }

    /**
     * Lists active notification sessions (optionally filtered to those captured in memory).
     */
    fun listActiveReplyable(): List<Map<String, String>> {
        val now = System.currentTimeMillis()
        return sessions.values
            .filter { now - it.timestamp <= SESSION_TTL_MS }
            .sortedByDescending { it.timestamp }
            .map {
                mapOf(
                    "sender" to it.sender,
                    "app" to it.appLabel,
                    "package" to it.packageName,
                    "snippet" to it.snippet.take(200),
                    "can_reply" to it.canReply.toString(),
                    "source" to "notification",
                    "received_seconds_ago" to ((now - it.timestamp) / 1000).coerceAtLeast(0L).toString()
                )
            }
    }

    /**
     * Lists recent incoming messages from active notifications plus recent SMS inbox messages
     * (when READ_SMS is granted), sorted newest first.
     */
    fun listRecentMessages(context: Context): List<Map<String, String>> {
        val now = System.currentTimeMillis()
        val combined = mutableListOf<Pair<Long, Map<String, String>>>()

        for (s in sessions.values) {
            if (now - s.timestamp > SESSION_TTL_MS) continue
            combined.add(
                s.timestamp to mapOf(
                    "sender" to s.sender,
                    "app" to s.appLabel,
                    "package" to s.packageName,
                    "snippet" to s.snippet.take(200),
                    "can_reply" to s.canReply.toString(),
                    "source" to "notification",
                    "received_seconds_ago" to ((now - s.timestamp) / 1000).coerceAtLeast(0L).toString()
                )
            )
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED) {
            val cutoff = now - 24 * 60 * 60_000L
            runCatching {
                context.contentResolver.query(
                    Telephony.Sms.Inbox.CONTENT_URI,
                    arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                    "${Telephony.Sms.DATE} >= ?",
                    arrayOf(cutoff.toString()),
                    "${Telephony.Sms.DATE} DESC"
                )?.use { c ->
                    val addrIdx = c.getColumnIndex(Telephony.Sms.ADDRESS)
                    val bodyIdx = c.getColumnIndex(Telephony.Sms.BODY)
                    val dateIdx = c.getColumnIndex(Telephony.Sms.DATE)
                    var count = 0
                    while (c.moveToNext() && count < 10) {
                        val addr = c.getString(addrIdx).orEmpty().trim()
                        val body = Redactor.forModel(c.getString(bodyIdx).orEmpty().trim())
                        val ts = c.getLong(dateIdx)
                        if (addr.isNotBlank() || body.isNotBlank()) {
                            combined.add(
                                ts to mapOf(
                                    "sender" to addr.ifBlank { "SMS" },
                                    "app" to "SMS",
                                    "package" to "sms",
                                    "snippet" to body.take(200),
                                    "can_reply" to "false",
                                    "source" to "sms_inbox",
                                    "received_seconds_ago" to ((now - ts) / 1000).coerceAtLeast(0L).toString()
                                )
                            )
                            count++
                        }
                    }
                }
            }.onFailure {
                Log.w(TAG, "Couldn't read SMS inbox: ${it.javaClass.simpleName}")
            }
        }

        return combined.sortedByDescending { it.first }.take(25).map { it.second }
    }
}
