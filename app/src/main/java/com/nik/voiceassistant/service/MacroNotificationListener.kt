package com.nik.voiceassistant.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.nik.voiceassistant.VoiceSession
import com.nik.voiceassistant.data.macro.MacroDispatch
import com.nik.voiceassistant.data.macro.MacroEngine
import com.nik.voiceassistant.data.macro.Trigger
import com.nik.voiceassistant.security.Redactor

/**
 * Lets a macro trigger on a notification ("jab WhatsApp par Papa ka message aaye…"). The user turns
 * this on once in Settings > Notification access, same as any notification-reading app. Title and
 * text are only ever used in memory to decide whether a trigger matches; nothing here writes them to
 * disk or a log unredacted (NotificationReceived.describe(), what the saved trigger shows, never
 * includes the matched text itself — only the filter the user set up).
 */
class MacroNotificationListener : NotificationListenerService() {

    companion object {
        private const val TAG = "MacroNotifications"
        private val VOIP_CALL_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")
        @Volatile private var activeVoipNotifKey: String? = null
        @Volatile private var liveInstance: MacroNotificationListener? = null

        fun catchUpActiveWhatsApp() {
            val svc = liveInstance ?: return
            runCatching {
                val active = svc.activeNotifications ?: return
                for (sbn in active) {
                    if (sbn.packageName in VOIP_CALL_PACKAGES &&
                        DirectReplyManager.findReplyAction(sbn.notification) != null
                    ) {
                        svc.handle(sbn, triggerMacros = false, allowWhatsAppCatchUp = true)
                    }
                }
            }
        }

        fun refreshWhatsAppSessions() {
            val svc = liveInstance ?: return
            runCatching {
                val active = svc.activeNotifications ?: return
                for (sbn in active) {
                    if (sbn.packageName in VOIP_CALL_PACKAGES &&
                        (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                    ) {
                        val (rawTitle, rawText) = svc.extractDetails(sbn.notification)
                        val title = Redactor.forModel(rawTitle)
                        val text = Redactor.forModel(rawText)
                        if (title.isNotBlank() && text.isNotBlank()) {
                            DirectReplyManager.register(svc.applicationContext, sbn, "WhatsApp", title, text, isLivePost = false)
                        }
                    }
                }
            }
        }

        fun isNotificationActive(notificationKey: String): Boolean {
            val svc = liveInstance ?: return false
            return runCatching {
                svc.activeNotifications?.any { it.key == notificationKey } == true
            }.getOrDefault(false)
        }

        fun isEnabled(context: Context): Boolean {
            val me = ComponentName(context, MacroNotificationListener::class.java).flattenToString()
            return try {
                NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName) &&
                    Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
                        .split(':').any { it.equals(me, ignoreCase = true) }
            } catch (e: Exception) {
                false
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        liveInstance = this
        WhatsAppAutoReplyEngine.ensureNetworkWatcherRegistered(applicationContext)
        // Seed existing active notifications and safely catch up recent unread WhatsApp messages (<= 30m)
        try {
            val active = activeNotifications ?: return
            for (sbn in active) {
                runCatching {
                    val isWa = sbn.packageName in VOIP_CALL_PACKAGES
                    handle(sbn, triggerMacros = false, allowWhatsAppCatchUp = isWa)
                }
            }
            Log.i(TAG, "Notification listener connected; seeded ${active.size} active notifications")
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't seed active notifications: ${e.javaClass.simpleName}")
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        liveInstance = null
        Log.w(TAG, "Notification listener disconnected — requesting rebind")
        runCatching {
            requestRebind(ComponentName(this, MacroNotificationListener::class.java))
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        val wl = runCatching {
            getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Shiv:NotifPosted")
                ?.apply { setReferenceCounted(false); acquire(12_000L) }
        }.getOrNull()
        try {
            handle(n, triggerMacros = true, allowWhatsAppCatchUp = false)
        } catch (e: Exception) {
            // One odd notification (a malformed extras bundle on some OEM app) must not take the listener down
            Log.w(TAG, "Couldn't read a notification: ${e.javaClass.simpleName}")
        } finally {
            runCatching { if (wl?.isHeld == true) wl.release() }
        }
    }

    private fun handle(sbn: StatusBarNotification, triggerMacros: Boolean, allowWhatsAppCatchUp: Boolean = false) {
        if (sbn.packageName == packageName) return // never trigger on our own notifications
        val notification = sbn.notification ?: return
        val appLabel = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            sbn.packageName
        }

        val (rawTitle, rawText) = extractDetails(notification)
        val title = Redactor.forModel(rawTitle)
        val text = Redactor.forModel(rawText)

        // Detect WhatsApp / WhatsApp Business incoming or ongoing VoIP calls (even when OEM omits CATEGORY_CALL)
        val hasCallActions = notification.actions.orEmpty().any { act ->
            val t = act.title?.toString().orEmpty().lowercase()
            t.contains("answer") || t.contains("accept") || t.contains("decline") || t.contains("reject")
        }
        val looksLikeVoipCall = sbn.packageName in VOIP_CALL_PACKAGES && (
            notification.category == Notification.CATEGORY_CALL ||
                (notification.fullScreenIntent != null && hasCallActions)
            )
        if (looksLikeVoipCall) {
            val actions = notification.actions.orEmpty()
            val extras = notification.extras
            @Suppress("DEPRECATION")
            val callStyleAnswer = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                extras?.getParcelable(Notification.EXTRA_ANSWER_INTENT) as? android.app.PendingIntent
            } else null
            @Suppress("DEPRECATION")
            val callStyleDecline = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                (extras?.getParcelable(Notification.EXTRA_DECLINE_INTENT) as? android.app.PendingIntent)
                    ?: (extras?.getParcelable(Notification.EXTRA_HANG_UP_INTENT) as? android.app.PendingIntent)
            } else null
            val actionAnswer = actions.firstOrNull { act ->
                val t = act.title?.toString().orEmpty().lowercase()
                t.contains("answer") || t.contains("accept") || t.contains("pick")
            }?.actionIntent
            val actionEnd = actions.firstOrNull { act ->
                val t = act.title?.toString().orEmpty().lowercase()
                t.contains("decline") || t.contains("reject") || t.contains("hang") ||
                    t.contains("end") || t.contains("dismiss")
            }?.actionIntent
            val answerAction = callStyleAnswer ?: actionAnswer
            val endAction = callStyleDecline ?: actionEnd
            val lowerText = text.lowercase()
            val isIncoming = answerAction != null ||
                lowerText.contains("incoming") || lowerText.contains("ringing")
            val isMissed = lowerText.contains("missed")
            if (!isMissed) {
                activeVoipNotifKey = sbn.key
                CallHandoffController.onVoipCallNotification(
                    context = applicationContext,
                    pkg = sbn.packageName,
                    callerLabel = title.ifBlank { "WhatsApp call" },
                    isIncoming = isIncoming,
                    answerIntent = answerAction,
                    endIntent = endAction
                )
            }
            return
        }

        Log.i(TAG, "Notification received: pkg=${sbn.packageName} app='$appLabel' sender='$title' text='${text.take(60)}'")

        // Register with DirectReplyManager for list_recent_messages and headless background replies
        DirectReplyManager.register(applicationContext, sbn, appLabel, title, text, isLivePost = triggerMacros)

        // Route WhatsApp / WhatsApp Business messages into our multi-turn, group-aware auto-reply engine
        if ((triggerMacros || allowWhatsAppCatchUp) &&
            sbn.packageName in VOIP_CALL_PACKAGES &&
            (notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 &&
            title.isNotBlank() && text.isNotBlank()
        ) {
            val waMeta = extractWhatsAppMeta(notification, title, text)
            if (!waMeta.isSelfMessage) {
                WhatsAppAutoReplyEngine.onIncomingMessage(
                    context = applicationContext,
                    notificationKey = sbn.key,
                    packageName = sbn.packageName,
                    chatTitle = waMeta.chatTitle,
                    senderName = waMeta.senderName,
                    messageText = waMeta.messageText,
                    isGroup = waMeta.isGroup,
                    messagePostTimeMs = sbn.postTime,
                    isCatchUp = !triggerMacros && allowWhatsAppCatchUp
                )
            }
        }

        if (!triggerMacros) return

        if (title.isBlank() && text.isBlank()) {
            Log.d(TAG, "Notification has no text/title, skipping macro match: ${sbn.packageName}")
            return
        }

        val matches = MacroEngine.matching(applicationContext) { trigger ->
            trigger is Trigger.NotificationReceived && triggerMatches(trigger, sbn.packageName, appLabel, title, text)
        }
        Log.i(TAG, "Macro matches for '${sbn.packageName}': ${matches.size}")
        if (matches.isEmpty()) return
        val executor = VoiceSession.get(applicationContext).getToolExecutor()
        val triggerData = buildMap {
            put("app", appLabel)
            put("package", sbn.packageName)
            if (title.isNotBlank()) put("from", title)
            if (text.isNotBlank()) put("content", text)
        }
        for (macro in matches) {
            Log.i(TAG, "Firing macro '${macro.title}' (id=${macro.id}) for notification from ${sbn.packageName}")
            MacroDispatch.run(applicationContext, macro, executor, triggerData)
        }
    }

    /**
     * Extracts title and text reliably across standard notifications and MessagingStyle (WhatsApp, Telegram).
     */
    private fun extractDetails(notification: Notification): Pair<String, String> {
        val extras = notification.extras ?: return Pair("", "")
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
            ?: ""
        var text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: ""

        // For WhatsApp, Telegram, Google Messages (MessagingStyle)
        try {
            val messagingStyle = androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            if (messagingStyle != null) {
                if (title.isBlank()) {
                    title = messagingStyle.conversationTitle?.toString()
                        ?: messagingStyle.user.name?.toString()
                        ?: ""
                }
                val lastMsg = messagingStyle.messages.lastOrNull()
                if (lastMsg != null) {
                    if (text.isBlank()) {
                        text = lastMsg.text?.toString().orEmpty()
                    }
                    if (title.isBlank()) {
                        title = lastMsg.person?.name?.toString().orEmpty()
                    }
                }
            }
        } catch (_: Exception) {}

        // Fallback for summary notifications with text lines
        if (text.isBlank()) {
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (!lines.isNullOrEmpty()) {
                text = lines.lastOrNull()?.toString().orEmpty()
            }
        }

        if (title.isBlank()) {
            title = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()
        }

        return Pair(title.trim(), text.trim())
    }

    private data class WhatsAppMeta(
        val chatTitle: String,
        val senderName: String,
        val messageText: String,
        val isGroup: Boolean,
        val isSelfMessage: Boolean
    )

    private fun extractWhatsAppMeta(notification: Notification, fallbackTitle: String, fallbackText: String): WhatsAppMeta {
        val extras = notification.extras
        val extraIsGroup = extras?.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) == true
        var msIsGroup = false
        var convTitle = ""
        var lastSender = ""
        var selfName = ""
        var distinctSenders = 0
        var chatTitle = fallbackTitle
        var senderName = fallbackTitle
        var messageText = fallbackText
        var isSelf = false
        val shortcutId = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            notification.shortcutId.orEmpty()
        } else ""

        try {
            val ms = androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            if (ms != null) {
                msIsGroup = ms.isGroupConversation
                convTitle = ms.conversationTitle?.toString()?.trim().orEmpty()
                selfName = ms.user.name?.toString()?.trim().orEmpty()
                if (convTitle.isNotEmpty()) {
                    chatTitle = convTitle
                }
                val senderSet = ms.messages.mapNotNull { msg ->
                    msg.person?.name?.toString()?.trim()?.takeIf { n ->
                        n.isNotEmpty() && (selfName.isBlank() || !n.equals(selfName, ignoreCase = true))
                    }
                }.map { it.lowercase() }.toSet()
                distinctSenders = senderSet.size

                val last = ms.messages.lastOrNull()
                if (last != null) {
                    val personName = last.person?.name?.toString()?.trim().orEmpty()
                    lastSender = personName
                    if (personName.isNotEmpty()) {
                        senderName = personName
                        if (selfName.isNotEmpty() && personName.equals(selfName, ignoreCase = true)) {
                            isSelf = true
                        }
                    } else if (selfName.isNotEmpty() && last.person == null &&
                        ms.messages.size > 1 && ms.messages.any { it.person != null }
                    ) {
                        isSelf = true
                    }
                    val lastText = last.text?.toString()?.trim().orEmpty()
                    if (lastText.isNotEmpty()) messageText = lastText
                }
            }
        } catch (_: Exception) {}

        val isGroup = com.nik.voiceassistant.data.whatsapp.WhatsAppRuleLogic.detectIsGroup(
            extraIsGroup = extraIsGroup,
            msIsGroup = msIsGroup,
            conversationTitle = convTitle,
            rawTitle = fallbackTitle,
            lastSenderName = lastSender,
            distinctSenderCount = distinctSenders,
            selfName = selfName,
            rawText = fallbackText,
            shortcutId = shortcutId
        )

        val countSuffix = Regex("""\s*\(\d+\s+messages?\)\s*$""", RegexOption.IGNORE_CASE)
        if (isGroup) {
            when {
                convTitle.isNotBlank() -> {
                    chatTitle = convTitle.replace(countSuffix, "").trim()
                }
                fallbackTitle.contains(": ") -> {
                    chatTitle = fallbackTitle.substringBefore(": ").replace(countSuffix, "").trim()
                    if (lastSender.isBlank()) senderName = fallbackTitle.substringAfter(": ").trim()
                }
                fallbackTitle.contains(" @ ") -> {
                    chatTitle = fallbackTitle.substringBefore(" @ ").replace(countSuffix, "").trim()
                    if (lastSender.isBlank()) senderName = fallbackTitle.substringAfter(" @ ").trim()
                }
                else -> {
                    chatTitle = chatTitle.replace(countSuffix, "").trim()
                }
            }
        } else {
            chatTitle = chatTitle.replace(countSuffix, "").trim()
        }

        return WhatsAppMeta(
            chatTitle = chatTitle.ifBlank { fallbackTitle },
            senderName = senderName.ifBlank { chatTitle },
            messageText = messageText.ifBlank { fallbackText },
            isGroup = isGroup,
            isSelfMessage = isSelf
        )
    }

    /**
     * A trigger with no app filter would fire on every notification from every app, so it needs at
     * least a package or a visible app name to narrow it down; title/text are optional extra filters.
     */
    private fun triggerMatches(t: Trigger.NotificationReceived, pkg: String, appLabel: String, title: String, text: String): Boolean {
        if (t.packageName.isNullOrBlank() && t.appLabel.isNullOrBlank()) return false
        t.packageName?.takeIf { it.isNotBlank() }?.let { if (!it.equals(pkg, ignoreCase = true) && !pkg.contains(it, ignoreCase = true)) return false }
        t.appLabel?.takeIf { it.isNotBlank() }?.let { if (!appLabel.contains(it, ignoreCase = true)) return false }
        t.titleContains?.takeIf { it.isNotBlank() }?.let { if (!title.contains(it, ignoreCase = true)) return false }
        t.textContains?.takeIf { it.isNotBlank() }?.let { if (!text.contains(it, ignoreCase = true)) return false }
        return true
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        DirectReplyManager.scheduleUnregister(n.key)
        if (n.packageName in VOIP_CALL_PACKAGES) {
            WhatsAppAutoReplyEngine.onNotificationCleared(n.key)
        }
        if (n.key == activeVoipNotifKey && n.packageName in VOIP_CALL_PACKAGES) {
            activeVoipNotifKey = null
            CallHandoffController.onVoipCallEnded(applicationContext, n.packageName)
        }
    }
}
