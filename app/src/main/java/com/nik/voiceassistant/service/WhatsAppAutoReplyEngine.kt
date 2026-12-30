package com.nik.voiceassistant.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.nik.voiceassistant.R
import com.nik.voiceassistant.SecurePrefs
import com.nik.voiceassistant.data.context.CalendarContextProvider
import com.nik.voiceassistant.data.knowledge.KnowledgeBaseStore
import com.nik.voiceassistant.data.knowledge.KnowledgeLogic
import com.nik.voiceassistant.data.knowledge.KnowledgeTrustTier
import com.nik.voiceassistant.data.whatsapp.WhatsAppMatcherType
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyLog
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyMode
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyRule
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleLogic
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore
import com.nik.voiceassistant.security.Redactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Multi-turn headless WhatsApp auto-reply engine.
 * - Personal-only by default (groups NEVER auto-reply unless an explicit SPECIFIC_GROUPS rule matches).
 * - Replies to EVERY new incoming message (per-message fingerprint dedupes notification re-posts without
 *   blocking follow-up messages in the same chat).
 * - Supports Auto-Send (RemoteInput) and Draft-First (approval notification with Send / Ignore).
 */
object WhatsAppAutoReplyEngine {
    private const val TAG = "WhatsAppAutoReply"
    private const val CHANNEL_ID = "whatsapp_auto_reply_channel"
    private const val NOTIF_DRAFT_BASE = 4600
    private const val MAX_REPLIES_PER_HOUR = 45
    private const val MAX_HISTORY_TURNS = 8
    private const val SENT_ECHO_WINDOW_MS = 30_000L
    private const val COALESCE_DELAY_MS = 1_500L
    private const val BURST_WINDOW_MS = 5 * 60_000L
    private const val BURST_MAX_IN_WINDOW = 6
    private const val BURST_PAUSE_MS = 15 * 60_000L

    const val ACTION_DRAFT_SEND = "com.nik.voiceassistant.wa.DRAFT_SEND"
    const val ACTION_DRAFT_IGNORE = "com.nik.voiceassistant.wa.DRAFT_IGNORE"
    const val EXTRA_DRAFT_ID = "draft_id"

    private data class CoalescedBatch(
        var notificationKey: String,
        val packageName: String,
        val chatTitle: String,
        var senderName: String,
        val isGroup: Boolean,
        val rule: WhatsAppReplyRule,
        val ownerName: String,
        val assistantName: String,
        val messages: MutableList<String> = mutableListOf()
    )

    data class PendingDraft(
        val id: String,
        val notifId: Int,
        val notificationKey: String,
        val packageName: String,
        val chatTitle: String,
        val senderName: String,
        val isGroup: Boolean,
        val incomingText: String,
        val replyText: String,
        val ruleTitle: String,
        val createdAtMs: Long = System.currentTimeMillis()
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private val lastFingerprints = ConcurrentHashMap<String, Pair<String, Long>>()
    private val lastReplyTimeByChat = ConcurrentHashMap<String, Long>()
    private val chatHistory = ConcurrentHashMap<String, ArrayDeque<Pair<String, String>>>()
    private val recentSentByChat = ConcurrentHashMap<String, ArrayDeque<Pair<Long, String>>>()
    private val pendingDrafts = ConcurrentHashMap<String, PendingDraft>()
    private val _pendingDraftsFlow = MutableStateFlow<List<PendingDraft>>(emptyList())
    val pendingDraftsFlow: StateFlow<List<PendingDraft>> = _pendingDraftsFlow.asStateFlow()
    private val pendingBatches = ConcurrentHashMap<String, CoalescedBatch>()
    private val batchJobs = ConcurrentHashMap<String, Job>()
    private val chatBurstTimestamps = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val chatPausedUntil = ConcurrentHashMap<String, Long>()
    private val hourlySentTimes = ArrayDeque<Long>()

    fun onIncomingMessage(
        context: Context,
        notificationKey: String,
        packageName: String,
        chatTitle: String,
        senderName: String,
        messageText: String,
        isGroup: Boolean
    ) {
        val app = context.applicationContext
        WhatsAppRuleStore.ensureLoaded(app)

        val cleanChat = chatTitle.trim().ifBlank { senderName.trim() }
        val cleanSender = senderName.trim().ifBlank { cleanChat }
        val cleanMsg = messageText.trim()

        // Secondary fail-safe group guard (in case any upstream format leaked)
        val effectiveIsGroup = isGroup || WhatsAppRuleLogic.detectIsGroup(
            extraIsGroup = false,
            msIsGroup = false,
            conversationTitle = "",
            rawTitle = chatTitle,
            lastSenderName = senderName,
            distinctSenderCount = 0,
            rawText = messageText
        ) || (cleanSender.isNotBlank() && cleanChat.isNotBlank() &&
            !cleanChat.equals(cleanSender, ignoreCase = true))

        // Always remember seen WhatsApp groups (name only) so user can easily configure opt-in rules later
        if (effectiveIsGroup && cleanChat.isNotBlank() &&
            !cleanChat.equals("WhatsApp", ignoreCase = true) &&
            !cleanChat.equals("WhatsApp Business", ignoreCase = true)
        ) {
            WhatsAppRuleStore.recordSeenGroup(app, cleanChat)
        }

        if (!WhatsAppRuleStore.isMasterEnabled(app)) return
        if (cleanChat.isBlank() || cleanMsg.isBlank()) return
        // Skip generic app-level summary titles ("WhatsApp" / "WhatsApp Business")
        if (cleanChat.equals("WhatsApp", ignoreCase = true) ||
            cleanChat.equals("WhatsApp Business", ignoreCase = true)
        ) {
            return
        }

        // 1. Deduplicate identical re-posted notification within 5s (still allow real repeat messages later!)
        val now = System.currentTimeMillis()
        val chatKey = "$packageName:${cleanChat.lowercase()}"
        val fp = WhatsAppRuleLogic.buildMessageFingerprint(chatKey, cleanSender, cleanMsg)
        val prev = lastFingerprints.put(chatKey, fp to now)
        if (prev != null && prev.first == fp && (now - prev.second) < 5_000L) return

        // 2. Anti-loop: ignore our own sent reply echoed back by WhatsApp notification shade
        if (isRecentSelfEcho(chatKey, cleanMsg, now)) {
            Log.d(TAG, "Skipping self-echo in '$cleanChat'")
            return
        }

        // 3. Skip empty / media-only / OTP / bank messages
        val skipReason = WhatsAppRuleLogic.shouldSkipMessageText(cleanMsg)
        if (skipReason != null) {
            Log.d(TAG, "Skipping msg in '$cleanChat' ($skipReason)")
            return
        }

        // 4. Match highest-priority enabled rule (personal-only invariant enforced inside WhatsAppRuleLogic)
        val ownerName = CallHandoffController.getOwnerName(app)
        val assistantName = app.getSharedPreferences("voice_assistant_settings", Context.MODE_PRIVATE)
            .getString("assistant_name", "Shiv").orEmpty().ifBlank { "Shiv" }
        val matchedRule = WhatsAppRuleLogic.matchBestRule(
            rules = WhatsAppRuleStore.getRules(app),
            chatTitle = cleanChat,
            senderName = cleanSender,
            messageText = cleanMsg,
            isGroup = effectiveIsGroup,
            ownerName = ownerName,
            assistantName = assistantName,
            nowMs = now
        ) ?: return

        // 5. Per-chat burst anti-loop circuit breaker (stops bot-to-bot infinite ping-pong)
        val pausedUntil = chatPausedUntil[chatKey] ?: 0L
        if (now < pausedUntil) {
            Log.w(TAG, "Anti-loop pause active for '$cleanChat'")
            return
        }
        val burstQueue = chatBurstTimestamps.getOrPut(chatKey) { ArrayDeque() }
        val burstTripped = synchronized(burstQueue) {
            val cutoff = now - BURST_WINDOW_MS
            while (burstQueue.isNotEmpty() && burstQueue.first() < cutoff) burstQueue.removeFirst()
            KnowledgeLogic.isChatBurstExceeded(burstQueue.toList(), now, BURST_MAX_IN_WINDOW, BURST_WINDOW_MS)
        }
        if (burstTripped) {
            chatPausedUntil[chatKey] = now + BURST_PAUSE_MS
            Log.w(TAG, "Per-chat burst limit hit ($BURST_MAX_IN_WINDOW in 5m) — pausing auto-reply in '$cleanChat' for 15m")
            WhatsAppRuleStore.appendLog(
                app,
                WhatsAppReplyLog(
                    chatTitle = cleanChat,
                    sender = cleanSender,
                    isGroup = effectiveIsGroup,
                    incomingPreview = cleanMsg,
                    replyPreview = "Auto-paused 15m (anti-loop burst guard)",
                    ruleTitle = matchedRule.title,
                    status = "Paused"
                )
            )
            return
        }

        // 6. Per-chat cooldown (default 0s = reply to EVERY new message naturally)
        val lastAt = lastReplyTimeByChat[chatKey] ?: 0L
        if (!WhatsAppRuleLogic.isCooldownElapsed(lastAt, matchedRule.cooldownSeconds, now)) {
            Log.d(TAG, "Cooldown active for '$cleanChat' (${matchedRule.cooldownSeconds}s)")
            return
        }

        // 7. Coalesce rapid consecutive bubbles from the same chat over 1.5s into ONE smart reply
        val batch = pendingBatches.compute(chatKey) { _, existing ->
            (existing ?: CoalescedBatch(
                notificationKey = notificationKey,
                packageName = packageName,
                chatTitle = cleanChat,
                senderName = cleanSender,
                isGroup = effectiveIsGroup,
                rule = matchedRule,
                ownerName = ownerName,
                assistantName = assistantName
            )).apply {
                this.notificationKey = notificationKey
                this.senderName = cleanSender
                if (messages.size < 6) messages.add(cleanMsg)
            }
        } ?: return

        batchJobs[chatKey]?.cancel()
        batchJobs[chatKey] = scope.launch {
            delay(COALESCE_DELAY_MS)
            val ready = pendingBatches.remove(chatKey) ?: return@launch
            val flushNow = System.currentTimeMillis()
            if (!checkAndReserveHourlyQuota(flushNow)) {
                Log.w(TAG, "WhatsApp hourly auto-reply cap ($MAX_REPLIES_PER_HOUR) reached")
                return@launch
            }
            lastReplyTimeByChat[chatKey] = flushNow
            synchronized(burstQueue) { burstQueue.addLast(flushNow) }

            val combinedIncoming = ready.messages.joinToString("\n").trim()
            val trustTier = when (ready.rule.matcherType) {
                WhatsAppMatcherType.SPECIFIC_CONTACTS -> KnowledgeTrustTier.CLIENT_EXTERNAL
                WhatsAppMatcherType.ALL_PERSONAL -> KnowledgeTrustTier.CONTACT_EXTERNAL
                WhatsAppMatcherType.SPECIFIC_GROUPS -> KnowledgeTrustTier.PUBLIC_EXTERNAL
            }
            val kbContext = KnowledgeBaseStore.promptContextFor(
                context = app,
                query = "${ready.chatTitle} $combinedIncoming",
                tier = trustTier,
                limit = 3,
                maxChars = 650
            )
            val calContext = CalendarContextProvider.currentPromptContext(app)
            val gender = runCatching { com.nik.voiceassistant.VoiceSession.get(app).effectiveVoiceGender() }
                .getOrDefault(com.nik.voiceassistant.audio.VoicePersonaLogic.VoiceGender.FEMALE)
            val history = snapshotHistory(chatKey)
            val prompt = WhatsAppRuleLogic.buildReplyPrompt(
                rule = ready.rule,
                ownerName = ready.ownerName,
                assistantName = ready.assistantName,
                chatTitle = ready.chatTitle,
                senderName = ready.senderName,
                isGroup = ready.isGroup,
                recentTurns = history,
                latestMessage = Redactor.forModel(combinedIncoming),
                knowledgeContext = kbContext,
                calendarContext = calContext,
                voiceGender = gender
            )
            val reply = generateReplyText(app, prompt)?.trim()
                ?.removeSurrounding("\"")
                ?.removePrefix("Reply:")
                ?.trim()
                .orEmpty()

            if (reply.isBlank()) {
                Log.w(TAG, "Empty AI reply generated for '${ready.chatTitle}'")
                return@launch
            }

            if (ready.rule.replyMode == WhatsAppReplyMode.DRAFT_FIRST) {
                val draftId = java.util.UUID.randomUUID().toString()
                val notifId = NOTIF_DRAFT_BASE + (draftId.hashCode() and 0xFF)
                val draft = PendingDraft(
                    id = draftId,
                    notifId = notifId,
                    notificationKey = ready.notificationKey,
                    packageName = ready.packageName,
                    chatTitle = ready.chatTitle,
                    senderName = ready.senderName,
                    isGroup = ready.isGroup,
                    incomingText = combinedIncoming,
                    replyText = reply,
                    ruleTitle = ready.rule.title
                )
                pendingDrafts[draftId] = draft
                syncDraftsFlow()
                postDraftNotification(app, draft)
                WhatsAppRuleStore.appendLog(
                    app,
                    WhatsAppReplyLog(
                        chatTitle = ready.chatTitle,
                        sender = ready.senderName,
                        isGroup = ready.isGroup,
                        incomingPreview = combinedIncoming,
                        replyPreview = reply,
                        ruleTitle = ready.rule.title,
                        status = "Draft"
                    )
                )
                return@launch
            }

            // Auto-send headlessly via DirectReplyManager
            dispatchReplyAndRecord(
                context = app,
                notificationKey = ready.notificationKey,
                chatKey = chatKey,
                packageName = ready.packageName,
                chatTitle = ready.chatTitle,
                senderName = ready.senderName,
                isGroup = ready.isGroup,
                incomingText = combinedIncoming,
                replyText = reply,
                ruleTitle = ready.rule.title
            )
        }
    }

    private fun syncDraftsFlow() {
        _pendingDraftsFlow.value = pendingDrafts.values.sortedByDescending { it.createdAtMs }
    }

    fun sendEditedDraft(context: Context, draftId: String, editedReply: String): Boolean {
        val draft = pendingDrafts.remove(draftId) ?: return false
        syncDraftsFlow()
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(draft.notifId) }
        val finalReply = editedReply.trim().ifBlank { draft.replyText }
        val chatKey = "${draft.packageName}:${draft.chatTitle.lowercase()}"
        scope.launch {
            dispatchReplyAndRecord(
                context = context.applicationContext,
                notificationKey = draft.notificationKey,
                chatKey = chatKey,
                packageName = draft.packageName,
                chatTitle = draft.chatTitle,
                senderName = draft.senderName,
                isGroup = draft.isGroup,
                incomingText = draft.incomingText,
                replyText = finalReply,
                ruleTitle = draft.ruleTitle
            )
        }
        return true
    }

    fun discardDraft(context: Context, draftId: String) {
        val draft = pendingDrafts.remove(draftId) ?: return
        syncDraftsFlow()
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(draft.notifId) }
    }

    internal fun handleDraftAction(context: Context, action: String, draftId: String) {
        val draft = pendingDrafts.remove(draftId) ?: return
        syncDraftsFlow()
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(draft.notifId)
        }
        if (action == ACTION_DRAFT_IGNORE) return
        if (action == ACTION_DRAFT_SEND) {
            val chatKey = "${draft.packageName}:${draft.chatTitle.lowercase()}"
            scope.launch {
                dispatchReplyAndRecord(
                    context = context.applicationContext,
                    notificationKey = draft.notificationKey,
                    chatKey = chatKey,
                    packageName = draft.packageName,
                    chatTitle = draft.chatTitle,
                    senderName = draft.senderName,
                    isGroup = draft.isGroup,
                    incomingText = draft.incomingText,
                    replyText = draft.replyText,
                    ruleTitle = draft.ruleTitle
                )
            }
        }
    }

    private fun dispatchReplyAndRecord(
        context: Context,
        notificationKey: String,
        chatKey: String,
        packageName: String,
        chatTitle: String,
        senderName: String,
        isGroup: Boolean,
        incomingText: String,
        replyText: String,
        ruleTitle: String
    ) {
        recordSentEcho(chatKey, replyText)
        val res = DirectReplyManager.reply(
            context = context,
            packageName = packageName,
            senderQuery = chatTitle,
            replyText = replyText,
            preferredNotificationKey = notificationKey
        )
        val ok = res["success"] == true
        if (ok) {
            appendHistoryTurn(chatKey, senderName, incomingText)
            appendHistoryTurn(chatKey, "Shiv", replyText)
            Log.i(TAG, "Auto-replied on WhatsApp to '$chatTitle' (rule='$ruleTitle')")
        } else {
            Log.w(TAG, "WhatsApp reply failed for '$chatTitle': ${res["error"]}")
        }
        WhatsAppRuleStore.appendLog(
            context,
            WhatsAppReplyLog(
                chatTitle = chatTitle,
                sender = senderName,
                isGroup = isGroup,
                incomingPreview = incomingText,
                replyPreview = replyText,
                ruleTitle = ruleTitle,
                status = if (ok) "Sent" else "Failed"
            )
        )
    }

    private fun generateReplyText(context: Context, prompt: String): String? {
        // 1. Prefer user's own LLM Gateway (default https://ai.nik6348.in/v1/chat/completions)
        val gatewayKey = SecurePrefs.secret(context, SecurePrefs.LLM_API_KEY)
        if (!gatewayKey.isNullOrBlank()) {
            val prefs = context.getSharedPreferences("voice_assistant_settings", Context.MODE_PRIVATE)
            val base = prefs.getString("llm_base_url", null)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.trimEnd('/')
                ?: "https://ai.nik6348.in"
            val gwUrl = "${base.substringBefore("/v1/").trimEnd('/')}/v1/chat/completions"
            val gwBody = JSONObject()
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
                .put("stream", false)
            val gwReq = Request.Builder()
                .url(gwUrl)
                .header("Authorization", "Bearer ${gatewayKey.trim()}")
                .post(gwBody.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val gwReply = runCatching {
                http.newCall(gwReq).execute().use { res ->
                    if (!res.isSuccessful) {
                        Log.w(TAG, "Gateway $gwUrl HTTP ${res.code}")
                        return@use null
                    }
                    JSONObject(res.body?.string().orEmpty())
                        .optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content")
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                }
            }.onFailure {
                Log.w(TAG, "Gateway call failed: ${it.message}")
            }.getOrNull()
            if (gwReply != null) return gwReply
        }

        // 2. Fallback: Gemini REST API with current Flash model IDs
        val geminiKey = SecurePrefs.secret(context, SecurePrefs.GEMINI_API_KEY)
        if (!geminiKey.isNullOrBlank()) {
            for (model in listOf("gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-2.5-flash")) {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
                val body = JSONObject().put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", prompt))
                        )
                    )
                ).put(
                    "generationConfig",
                    JSONObject().put("maxOutputTokens", 180)
                )
                val req = Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", geminiKey.trim())
                    .post(body.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                val text = runCatching {
                    http.newCall(req).execute().use { res ->
                        if (!res.isSuccessful) {
                            Log.w(TAG, "Gemini $model HTTP ${res.code}")
                            return@use null
                        }
                        val json = JSONObject(res.body?.string().orEmpty())
                        json.optJSONArray("candidates")
                            ?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")
                            ?.optJSONObject(0)
                            ?.optString("text")
                            ?.trim()
                            ?.takeIf { it.isNotBlank() }
                    }
                }.getOrNull()
                if (text != null) return text
            }
        }
        return null
    }

    private fun isRecentSelfEcho(chatKey: String, incomingText: String, nowMs: Long): Boolean {
        val q = recentSentByChat[chatKey] ?: return false
        synchronized(q) {
            while (q.isNotEmpty() && nowMs - q.first().first > SENT_ECHO_WINDOW_MS) {
                q.removeFirst()
            }
            return WhatsAppRuleLogic.isSelfEcho(incomingText, q.map { it.second })
        }
    }

    private fun recordSentEcho(chatKey: String, sentText: String) {
        val q = recentSentByChat.getOrPut(chatKey) { ArrayDeque() }
        val now = System.currentTimeMillis()
        synchronized(q) {
            q.addLast(now to sentText)
            while (q.size > 10) q.removeFirst()
        }
    }

    private fun snapshotHistory(chatKey: String): List<Pair<String, String>> {
        val q = chatHistory[chatKey] ?: return emptyList()
        return synchronized(q) { q.toList() }
    }

    private fun appendHistoryTurn(chatKey: String, who: String, text: String) {
        val q = chatHistory.getOrPut(chatKey) { ArrayDeque() }
        synchronized(q) {
            q.addLast(who to text.take(260))
            while (q.size > MAX_HISTORY_TURNS) q.removeFirst()
        }
    }

    private fun checkAndReserveHourlyQuota(nowMs: Long): Boolean = synchronized(hourlySentTimes) {
        val cutoff = nowMs - 60 * 60_000L
        while (hourlySentTimes.isNotEmpty() && hourlySentTimes.first() < cutoff) {
            hourlySentTimes.removeFirst()
        }
        if (hourlySentTimes.size >= MAX_REPLIES_PER_HOUR) return false
        hourlySentTimes.addLast(nowMs)
        true
    }

    private fun postDraftNotification(context: Context, draft: PendingDraft) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "WhatsApp Auto-Reply Drafts",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Approve or ignore Shiv's suggested WhatsApp replies."
                }
            )
        }
        val sendPi = PendingIntent.getBroadcast(
            context,
            draft.notifId * 2,
            Intent(context, WhatsAppDraftActionReceiver::class.java)
                .setAction(ACTION_DRAFT_SEND)
                .putExtra(EXTRA_DRAFT_ID, draft.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val ignorePi = PendingIntent.getBroadcast(
            context,
            draft.notifId * 2 + 1,
            Intent(context, WhatsAppDraftActionReceiver::class.java)
                .setAction(ACTION_DRAFT_IGNORE)
                .putExtra(EXTRA_DRAFT_ID, draft.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = "Draft Reply -> ${draft.chatTitle}"
        val body = "Msg: ${draft.incomingText.take(80)}\nReply: ${draft.replyText}"
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_nik)
            .setContentTitle(title)
            .setContentText(draft.replyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .addAction(0, "Send", sendPi)
            .addAction(0, "Ignore", ignorePi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        runCatching { nm.notify(draft.notifId, notif) }
    }
}

class WhatsAppDraftActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val draftId = intent.getStringExtra(WhatsAppAutoReplyEngine.EXTRA_DRAFT_ID) ?: return
        WhatsAppAutoReplyEngine.handleDraftAction(context, action, draftId)
    }
}
