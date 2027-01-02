package com.nik.voiceassistant.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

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
    private const val MAX_REPLIES_PER_CHAT_PER_HOUR = 30
    private const val MAX_GLOBAL_REPLIES_PER_HOUR = 180
    private const val MAX_HISTORY_TURNS = 14
    private const val SENT_ECHO_WINDOW_MS = 30_000L
    private const val COALESCE_DELAY_MS = 850L
    private const val MAX_BATCH_MESSAGES = 20
    private const val MAX_RECOMBINE_MESSAGES = 24
    private const val MAX_INFLIGHT_RECOMBINE = 3
    private const val BURST_WINDOW_MS = 2 * 60_000L
    private const val BURST_MAX_IN_WINDOW = 20
    private const val BURST_PAUSE_MS = 90_000L
    private const val MAX_CATCHUP_AGE_MS = 30 * 60_000L
    private const val MAX_OFFLINE_RETRIES = 2
    private const val PREFS_CATCHUP = "shiv_wa_catchup"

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
        var postTimeMs: Long = 0L,
        var retryCount: Int = 0,
        val messages: MutableList<String> = mutableListOf()
    )

    private data class OfflineQueuedBatch(
        val batch: CoalescedBatch,
        val queuedAtMs: Long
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
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
    // Snappy client for LLM proxy: fits Vercel cold start (~6s) + gemini-anon (~2-4s) cleanly without 40s+ hangs
    private val gatewayHttp = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(13, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
    private const val GATEWAY_COOLDOWN_MS = 60_000L
    @Volatile private var consecutiveGatewayFailures = 0
    @Volatile private var gatewayCooldownUntilMs = 0L

    private val lastFingerprints = ConcurrentHashMap<String, Pair<String, Long>>()
    private val lastReplyTimeByChat = ConcurrentHashMap<String, Long>()
    private val chatHistory = ConcurrentHashMap<String, ArrayDeque<Pair<String, String>>>()
    private val recentSentByChat = ConcurrentHashMap<String, ArrayDeque<Pair<Long, String>>>()
    private val pendingDrafts = ConcurrentHashMap<String, PendingDraft>()
    private val _pendingDraftsFlow = MutableStateFlow<List<PendingDraft>>(emptyList())
    val pendingDraftsFlow: StateFlow<List<PendingDraft>> = _pendingDraftsFlow.asStateFlow()
    private val pendingBatches = ConcurrentHashMap<String, CoalescedBatch>()
    private val pendingOffline = ConcurrentHashMap<String, OfflineQueuedBatch>()
    private val coalesceJobs = ConcurrentHashMap<String, Job>()
    private val chatMutexes = ConcurrentHashMap<String, Mutex>()
    private val chatEpochs = ConcurrentHashMap<String, AtomicLong>()

    private fun epochFor(chatKey: String): AtomicLong =
        chatEpochs.getOrPut(chatKey) { AtomicLong(0L) }
    private val chatBurstTimestamps = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val chatPausedUntil = ConcurrentHashMap<String, Long>()
    private val perChatHourlySentTimes = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val globalHourlySentTimes = ArrayDeque<Long>()
    @Volatile private var networkCallbackRegistered = false

    fun ensureNetworkWatcherRegistered(context: Context) {
        if (networkCallbackRegistered) return
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        synchronized(this) {
            if (networkCallbackRegistered) return
            runCatching {
                cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        scope.launch {
                            delay(800L)
                            flushOfflineAndCatchUp(app)
                        }
                    }
                })
                networkCallbackRegistered = true
                // Also flush offline/Doze-deferred replies when screen unlocks or Doze idle ends
                val wakeFilter = IntentFilter().apply {
                    addAction(Intent.ACTION_USER_PRESENT)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                    }
                }
                val wakeReceiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent?) {
                        scope.launch {
                            delay(600L)
                            flushOfflineAndCatchUp(app)
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    app.registerReceiver(wakeReceiver, wakeFilter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    app.registerReceiver(wakeReceiver, wakeFilter)
                }
                Log.w(TAG, "Registered network & lockscreen-wake watchers for WhatsApp auto-reply")
            }.onFailure {
                Log.w(TAG, "Failed registering network watcher: ${it.message}")
            }
        }
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun getLastHandledPostTime(context: Context, chatKey: String): Long =
        context.getSharedPreferences(PREFS_CATCHUP, Context.MODE_PRIVATE)
            .getLong("post_${chatKey.hashCode()}", 0L)

    private fun markHandledPostTime(context: Context, chatKey: String, postTimeMs: Long) {
        if (postTimeMs <= 0L) return
        val prefs = context.getSharedPreferences(PREFS_CATCHUP, Context.MODE_PRIVATE)
        val cur = prefs.getLong("post_${chatKey.hashCode()}", 0L)
        if (postTimeMs > cur) {
            prefs.edit().putLong("post_${chatKey.hashCode()}", postTimeMs).apply()
        }
    }

    fun onNotificationCleared(notificationKey: String?) {
        if (notificationKey.isNullOrBlank()) return
        // User read/opened the chat or cleared notification -> cancel queued unread retries for it
        val matchingBatches = pendingBatches.entries.filter { it.value.notificationKey == notificationKey }.map { it.key }
        matchingBatches.forEach { key ->
            pendingBatches.remove(key)
            coalesceJobs.remove(key)?.cancel()
        }
        val matchingOffline = pendingOffline.entries.filter { it.value.batch.notificationKey == notificationKey }.map { it.key }
        matchingOffline.forEach { pendingOffline.remove(it) }
    }

    private suspend fun flushOfflineAndCatchUp(app: Context) {
        if (!WhatsAppRuleStore.isMasterEnabled(app) || !isNetworkAvailable(app)) return
        val now = System.currentTimeMillis()
        val queued = pendingOffline.entries.map { it.key to it.value }
        for ((chatKey, item) in queued) {
            pendingOffline.remove(chatKey)
            if (now - item.queuedAtMs > MAX_CATCHUP_AGE_MS) continue
            // Guarantee we only reply if this unread notification is STILL sitting unread in the shade
            if (!MacroNotificationListener.isNotificationActive(item.batch.notificationKey)) continue
            processReadyBatch(app, chatKey, item.batch)
        }
        MacroNotificationListener.catchUpActiveWhatsApp()
    }

    fun onIncomingMessage(
        context: Context,
        notificationKey: String,
        packageName: String,
        chatTitle: String,
        senderName: String,
        messageText: String,
        isGroup: Boolean,
        messagePostTimeMs: Long = System.currentTimeMillis(),
        isCatchUp: Boolean = false
    ) {
        val app = context.applicationContext
        ensureNetworkWatcherRegistered(app)
        WhatsAppRuleStore.ensureLoaded(app)

        val countSuffix = Regex("""\s*\(\d+\s+messages?\)\s*$""", RegexOption.IGNORE_CASE)
        val cleanChat = chatTitle.replace(countSuffix, "").trim().ifBlank { senderName.trim() }
        val cleanSender = senderName.trim().ifBlank { cleanChat }
        val cleanMsg = messageText.trim()

        // Rely on upstream multi-signal group metadata (never misclassify personal "(N messages)" as group)
        val effectiveIsGroup = isGroup || WhatsAppRuleLogic.detectIsGroup(
            extraIsGroup = false,
            msIsGroup = false,
            conversationTitle = "",
            rawTitle = chatTitle,
            lastSenderName = senderName,
            distinctSenderCount = 0,
            rawText = messageText
        )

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
        if (isCatchUp && !WhatsAppRuleLogic.isEligibleForCatchup(messagePostTimeMs, getLastHandledPostTime(app, chatKey), now, MAX_CATCHUP_AGE_MS)) {
            return
        }
        val fp = WhatsAppRuleLogic.buildMessageFingerprint(chatKey, cleanSender, cleanMsg)
        val prev = lastFingerprints.put(chatKey, fp to now)
        if (prev != null && prev.first == fp && (now - prev.second) < 5_000L) return

        // 2. Anti-loop: ignore our own sent reply echoed back by WhatsApp notification shade
        if (isRecentSelfEcho(chatKey, cleanMsg, now)) {
            Log.w(TAG, "Skipping self-echo in '$cleanChat'")
            return
        }

        // 3. Skip empty / media-only / OTP / bank messages
        val skipReason = WhatsAppRuleLogic.shouldSkipMessageText(cleanMsg)
        if (skipReason != null) {
            Log.w(TAG, "Skipping msg in '$cleanChat' ($skipReason)")
            return
        }

        // Capture actionable personal-chat tasks even if auto-reply rules don't trigger later
        if (!effectiveIsGroup) {
            CatchUpStore.captureWhatsAppActionItems(
                context = app,
                chatKey = chatKey,
                chatTitle = cleanChat,
                text = cleanMsg,
                timestampMs = messagePostTimeMs.takeIf { it > 0L } ?: now
            )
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
            Log.w(TAG, "Per-chat burst limit hit ($BURST_MAX_IN_WINDOW in 2m) — pausing auto-reply in '$cleanChat' for 2m")
            WhatsAppRuleStore.appendLog(
                app,
                WhatsAppReplyLog(
                    chatTitle = cleanChat,
                    sender = cleanSender,
                    isGroup = effectiveIsGroup,
                    incomingPreview = cleanMsg,
                    replyPreview = "Auto-paused 2m (anti-loop burst guard)",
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

        // 7. Coalesce rapid bubbles cleanly: initial 850ms wait keeps single msgs instant, while
        //    chatEpochs catches any new bubbles sent WHILE AI is still thinking and re-combines them!
        epochFor(chatKey).incrementAndGet()
        val safePostMs = messagePostTimeMs.takeIf { it > 0L } ?: now
        pendingBatches.compute(chatKey) { _, existing ->
            (existing ?: CoalescedBatch(
                notificationKey = notificationKey,
                packageName = packageName,
                chatTitle = cleanChat,
                senderName = cleanSender,
                isGroup = effectiveIsGroup,
                rule = matchedRule,
                ownerName = ownerName,
                assistantName = assistantName,
                postTimeMs = safePostMs
            )).apply {
                this.notificationKey = notificationKey
                this.senderName = cleanSender
                this.postTimeMs = maxOf(this.postTimeMs, safePostMs)
                if (messages.size >= MAX_BATCH_MESSAGES) {
                    messages.removeAt(0)
                }
                messages.add(cleanMsg)
            }
        } ?: return

        // Hold a partial wake lock across the coalesce delay + network call so Android Doze
        // doesn't suspend the CPU while the phone is on Lock Screen!
        val wakeLock = runCatching {
            val pm = app.getSystemService(PowerManager::class.java)
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Shiv:WhatsAppAutoReply")?.apply {
                setReferenceCounted(false)
                acquire(60_000L)
            }
        }.getOrNull()

        // Cancel only the debounce timer; never cancel an already-running API call/reply!
        coalesceJobs[chatKey]?.cancel()
        coalesceJobs[chatKey] = scope.launch {
            try {
                delay(COALESCE_DELAY_MS)
                val chatMutex = chatMutexes.getOrPut(chatKey) { Mutex() }
                chatMutex.withLock {
                    // Remove inside the lock so any mid-reply recombinePass wins cleanly without spawning duplicate calls
                    val ready = pendingBatches.remove(chatKey) ?: return@withLock
                    when (evaluateHourlyQuotaForChat(chatKey, System.currentTimeMillis())) {
                        WhatsAppRuleLogic.WhatsAppQuotaDecision.CHAT_HOURLY_CAP -> {
                            Log.w(TAG, "Per-chat hourly cap ($MAX_REPLIES_PER_CHAT_PER_HOUR/hr) reached for '${ready.chatTitle}'")
                            WhatsAppRuleStore.appendLog(
                                app,
                                WhatsAppReplyLog(
                                    chatTitle = ready.chatTitle,
                                    sender = ready.senderName,
                                    isGroup = ready.isGroup,
                                    incomingPreview = ready.messages.joinToString("\n").trim(),
                                    replyPreview = "Skipped: this chat hit $MAX_REPLIES_PER_CHAT_PER_HOUR/hr limit (other chats stay active)",
                                    ruleTitle = ready.rule.title,
                                    status = "Paused"
                                )
                            )
                            return@withLock
                        }
                        WhatsAppRuleLogic.WhatsAppQuotaDecision.GLOBAL_HOURLY_CAP -> {
                            Log.w(TAG, "Global hourly safety cap ($MAX_GLOBAL_REPLIES_PER_HOUR/hr) reached")
                            WhatsAppRuleStore.appendLog(
                                app,
                                WhatsAppReplyLog(
                                    chatTitle = ready.chatTitle,
                                    sender = ready.senderName,
                                    isGroup = ready.isGroup,
                                    incomingPreview = ready.messages.joinToString("\n").trim(),
                                    replyPreview = "Skipped: global safety cap ($MAX_GLOBAL_REPLIES_PER_HOUR/hr) reached",
                                    ruleTitle = ready.rule.title,
                                    status = "Paused"
                                )
                            )
                            return@withLock
                        }
                        WhatsAppRuleLogic.WhatsAppQuotaDecision.ALLOWED -> Unit
                    }
                    processReadyBatch(app, chatKey, ready)
                }
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
            }
        }
    }

    private fun processReadyBatch(app: Context, chatKey: String, ready: CoalescedBatch) {
        val now = System.currentTimeMillis()
        if (!isNetworkAvailable(app)) {
            queueOfflineRetry(app, chatKey, ready, now, "Offline: queued to auto-reply when net returns", "Queued")
            return
        }

        // WhatsApp texts go out on owner's behalf, so use masculine texting grammar even though calls use female voice.
        val gender = com.nik.voiceassistant.audio.VoicePersonaLogic.VoiceGender.MALE
        var recombinePass = 0
        var reply = ""

        while (true) {
            val epochBefore = epochFor(chatKey).get()
            val combinedIncoming = ready.messages.joinToString("\n").trim()
        // Extract immediate Hinglish/English tasks & refine asynchronously via LLM without touching reply text
        CatchUpStore.captureWhatsAppActionItems(
            context = app,
            chatKey = chatKey,
            chatTitle = ready.chatTitle,
            text = combinedIncoming,
            timestampMs = ready.postTimeMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        )
        if (combinedIncoming.length >= 16) {
            val taskTime = ready.postTimeMs.takeIf { it > 0L } ?: System.currentTimeMillis()
            val taskChatTitle = ready.chatTitle
            scope.launch {
                extractWhatsAppTasksWithAi(app, chatKey, taskChatTitle, combinedIncoming, reply, taskTime)
            }
        }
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
            reply = generateReplyText(app, prompt)?.trim()
                ?.removeSurrounding("\"")
                ?.removePrefix("Reply:")
                ?.trim()
                .orEmpty()

            if (reply.isBlank()) {
                Log.w(TAG, "Empty AI reply generated for '${ready.chatTitle}' — queueing for retry")
                queueOfflineRetry(app, chatKey, ready, now, "No AI reply (retrying shortly)", "Failed")
                return
            }

            // If new bubbles arrived WHILE AI was generating the reply, merge them and regenerate 1 unified reply!
            val extraPending = pendingBatches.remove(chatKey)
            val epochChanged = epochFor(chatKey).get() != epochBefore
            if (extraPending != null && recombinePass < MAX_INFLIGHT_RECOMBINE) {
                coalesceJobs.remove(chatKey)?.cancel()
                ready.notificationKey = extraPending.notificationKey
                ready.senderName = extraPending.senderName
                ready.postTimeMs = maxOf(ready.postTimeMs, extraPending.postTimeMs)
                for (m in extraPending.messages) {
                    if (ready.messages.size >= MAX_RECOMBINE_MESSAGES) ready.messages.removeAt(0)
                    ready.messages.add(m)
                }
                recombinePass++
                Log.w(TAG, "Merged ${extraPending.messages.size} mid-reply message(s) for '${ready.chatTitle}' (pass=$recombinePass)")
                continue
            }
            if (epochChanged && extraPending == null && pendingBatches.containsKey(chatKey) && recombinePass < MAX_INFLIGHT_RECOMBINE) {
                val lateBatch = pendingBatches.remove(chatKey)
                if (lateBatch != null) {
                    coalesceJobs.remove(chatKey)?.cancel()
                    ready.notificationKey = lateBatch.notificationKey
                    ready.senderName = lateBatch.senderName
                    ready.postTimeMs = maxOf(ready.postTimeMs, lateBatch.postTimeMs)
                    for (m in lateBatch.messages) {
                        if (ready.messages.size >= MAX_RECOMBINE_MESSAGES) ready.messages.removeAt(0)
                        ready.messages.add(m)
                    }
                    recombinePass++
                    continue
                }
            }
            break
        }
        val combinedIncoming = ready.messages.joinToString("\n").trim()
        // Extract immediate Hinglish/English tasks & refine asynchronously via LLM without touching reply text
        CatchUpStore.captureWhatsAppActionItems(
            context = app,
            chatKey = chatKey,
            chatTitle = ready.chatTitle,
            text = combinedIncoming,
            timestampMs = ready.postTimeMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        )
        if (combinedIncoming.length >= 16) {
            val taskTime = ready.postTimeMs.takeIf { it > 0L } ?: System.currentTimeMillis()
            val taskChatTitle = ready.chatTitle
            scope.launch {
                extractWhatsAppTasksWithAi(app, chatKey, taskChatTitle, combinedIncoming, reply, taskTime)
            }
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
            markHandledPostTime(app, chatKey, ready.postTimeMs)
            recordSuccessfulReplyCounters(chatKey, System.currentTimeMillis())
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
            return
        }

        // Auto-send headlessly via DirectReplyManager
        val sentOk = dispatchReplyAndRecord(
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
        if (sentOk) {
            markHandledPostTime(app, chatKey, ready.postTimeMs)
            recordSuccessfulReplyCounters(chatKey, System.currentTimeMillis())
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

    private fun queueOfflineRetry(
        app: Context,
        chatKey: String,
        ready: CoalescedBatch,
        now: Long,
        note: String,
        status: String
    ) {
        if (ready.retryCount >= MAX_OFFLINE_RETRIES) {
            Log.w(TAG, "Max retries reached for '${ready.chatTitle}' ($note)")
            return
        }
        ready.retryCount += 1
        if (pendingOffline.size >= 25) {
            val oldestKey = pendingOffline.entries.minByOrNull { it.value.queuedAtMs }?.key
            if (oldestKey != null) pendingOffline.remove(oldestKey)
        }
        pendingOffline[chatKey] = OfflineQueuedBatch(ready, now)
        WhatsAppRuleStore.appendLog(
            app,
            WhatsAppReplyLog(
                chatTitle = ready.chatTitle,
                sender = ready.senderName,
                isGroup = ready.isGroup,
                incomingPreview = ready.messages.joinToString("\n").trim(),
                replyPreview = note,
                ruleTitle = ready.rule.title,
                status = status
            )
        )
        // Schedule automatic Doze wakeup retry in 4.5s even if ConnectivityManager didn't bounce
        scope.launch {
            val wl = runCatching {
                app.getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Shiv:WaRetry")
                    ?.apply { setReferenceCounted(false); acquire(25_000L) }
            }.getOrNull()
            try {
                delay(4_500L)
                flushOfflineAndCatchUp(app)
            } finally {
                runCatching { if (wl?.isHeld == true) wl.release() }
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
    ): Boolean {
        recordSentEcho(chatKey, replyText)
        var res = DirectReplyManager.reply(
            context = context,
            packageName = packageName,
            senderQuery = chatTitle,
            replyText = replyText,
            preferredNotificationKey = notificationKey
        )
        if (res["success"] != true) {
            // WhatsApp may refresh the notification key/action during lockscreen or coalesce window; refresh and retry once
            MacroNotificationListener.refreshWhatsAppSessions()
            res = DirectReplyManager.reply(
                context = context,
                packageName = packageName,
                senderQuery = chatTitle,
                replyText = replyText,
                preferredNotificationKey = null
            )
        }
        val ok = res["success"] == true
        if (ok) {
            appendHistoryTurn(chatKey, senderName, incomingText)
            appendHistoryTurn(chatKey, "Shiv", replyText)
            Log.w(TAG, "Auto-replied on WhatsApp to '$chatTitle' (rule='$ruleTitle')")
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
                replyPreview = if (ok) replyText else "Send failed: ${res["error"]?.toString()?.take(80) ?: "unknown"}",
                ruleTitle = ruleTitle,
                status = if (ok) "Sent" else "Failed"
            )
        )
        CatchUpStore.notifyActivityChanged(context, postRollingNotif = true)
        return ok
    }

    suspend fun testLlmGateway(context: Context): String = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val gatewayKey = SecurePrefs.secret(context, SecurePrefs.LLM_API_KEY)?.trim().orEmpty()
        if (gatewayKey.isBlank()) {
            return@withContext "LLM API Key empty hai — pehle LLM Key daal kar Save karein"
        }
        val prefs = context.getSharedPreferences("voice_assistant_settings", Context.MODE_PRIVATE)
        val gwUrl = WhatsAppRuleLogic.normalizeGatewayChatUrl(prefs.getString("llm_base_url", null))
        val body = JSONObject()
            .put("model", "gemini-anon")
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Reply with one word: ok")))
            .put("temperature", 0.1)
            .put("stream", false)
        val req = Request.Builder()
            .url(gwUrl)
            .header("Authorization", "Bearer $gatewayKey")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        runCatching {
            gatewayHttp.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    "Failed HTTP ${res.code} ($gwUrl): ${raw.take(120)}"
                } else {
                    val json = JSONObject(raw)
                    val used = json.optString("model").ifBlank { "gemini-anon" }
                    val reply = json
                        .optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content")
                        ?.trim()
                        .orEmpty()
                    "Connected • $used • HTTP ${res.code} ($gwUrl) • reply='${reply.ifBlank { "ok" }}'"
                }
            }
        }.getOrElse { e ->
            "Error ($gwUrl): ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    /** Shared LLM JSON helper (tries ai.nik6348.in proxy first, then Gemini REST) for post-call & WA tasks. */
    fun generateSummaryJsonText(context: Context, prompt: String): String? =
        generateReplyText(context, prompt, temperature = 0.2, maxTokens = 650)

    private fun extractWhatsAppTasksWithAi(
        context: Context,
        chatKey: String,
        chatTitle: String,
        incomingText: String,
        replyText: String,
        timestampMs: Long
    ) {
        val prompt = """
            Analyze this WhatsApp message exchange (English/Hindi/Hinglish) with "$chatTitle" and extract ONLY concrete action items for the phone owner (callbacks, documents/photos/links to send, meetings/times, payments/invoices, promises made in the reply).
            Return ONLY valid JSON with no markdown fences:
            {"action_items": ["short crisp task or empty array if casual chat with no task"]}

            Sender ($chatTitle): $incomingText
            Owner's reply (Shiv): $replyText
        """.trimIndent()
        val raw = generateSummaryJsonText(context, prompt) ?: return
        val parsed = runCatching {
            val cleaned = raw.replace(Regex("^```(?:json)?\\s*", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s*```$"), "").trim()
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            if (start < 0 || end <= start) return@runCatching emptyList<String>()
            val arr = JSONObject(cleaned.substring(start, end + 1)).optJSONArray("action_items") ?: return@runCatching emptyList<String>()
            buildList {
                for (i in 0 until minOf(arr.length(), 4)) {
                    val item = arr.optString(i).trim()
                    if (item.isNotBlank()) add(item)
                }
            }
        }.getOrDefault(emptyList())
        if (parsed.isNotEmpty()) {
            CatchUpStore.captureWhatsAppActionItems(
                context = context,
                chatKey = chatKey,
                chatTitle = chatTitle,
                text = incomingText,
                explicitTasks = parsed,
                timestampMs = timestampMs
            )
        }
    }

    private fun generateReplyText(
        context: Context,
        prompt: String,
        temperature: Double = 0.72,
        maxTokens: Int = 300
    ): String? {
        // 1. Prefer user's own LLM Gateway (default https://ai.nik6348.in/v1/chat/completions)
        //    Skip briefly for 60s after repeated failures so replies stay ~1s via Gemini instead of stalling 20s+.
        val gatewayKey = SecurePrefs.secret(context, SecurePrefs.LLM_API_KEY)?.trim().orEmpty()
        val nowMs = System.currentTimeMillis()
        if (gatewayKey.isNotBlank() && nowMs >= gatewayCooldownUntilMs) {
            val prefs = context.getSharedPreferences("voice_assistant_settings", Context.MODE_PRIVATE)
            val gwUrl = WhatsAppRuleLogic.normalizeGatewayChatUrl(prefs.getString("llm_base_url", null))
            val gwBody = JSONObject()
                .put("model", "gemini-anon")
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
                .put("temperature", temperature)
                .put("stream", false)
                .toString()
            for (attempt in 0..1) {
                val gwReq = Request.Builder()
                    .url(gwUrl)
                    .header("Authorization", "Bearer $gatewayKey")
                    .post(gwBody.toRequestBody("application/json".toMediaType()))
                    .build()
                var timedOut = false
                val gwReply = runCatching {
                    gatewayHttp.newCall(gwReq).execute().use { res ->
                        if (!res.isSuccessful) {
                            Log.w(TAG, "Gateway $gwUrl HTTP ${res.code} (attempt ${attempt + 1})")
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
                }.onFailure { e ->
                    timedOut = e is java.io.InterruptedIOException ||
                        e.message?.contains("timeout", ignoreCase = true) == true
                    Log.w(TAG, "Gateway call failed (attempt ${attempt + 1}): ${e.message}")
                }.getOrNull()
                if (gwReply != null) {
                    consecutiveGatewayFailures = 0
                    gatewayCooldownUntilMs = 0L
                    Log.w(TAG, "WhatsApp reply generated via LLM proxy: $gwUrl")
                    return gwReply
                }
                // On timeout, fall back to Gemini immediately instead of burning another 10s waiting.
                if (timedOut) break
                if (attempt == 0) Thread.sleep(250L)
            }
            consecutiveGatewayFailures += 1
            if (consecutiveGatewayFailures >= 2) {
                gatewayCooldownUntilMs = System.currentTimeMillis() + GATEWAY_COOLDOWN_MS
                Log.w(TAG, "Gateway failed $consecutiveGatewayFailures times — using Gemini direct for 60s")
            }
        } else if (gatewayKey.isBlank()) {
            Log.w(TAG, "LLM_API_KEY missing — WhatsApp reply falling back to Gemini REST")
        } else {
            Log.w(TAG, "Gateway in 60s cooldown — generating fast Gemini direct reply")
        }

        // 2. Fallback: Gemini REST API with working low-latency Flash models first
        val geminiKey = SecurePrefs.secret(context, SecurePrefs.GEMINI_API_KEY)
        if (!geminiKey.isNullOrBlank()) {
            for (model in listOf("gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash", "gemini-2.5-flash-lite")) {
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
                    JSONObject()
                        .put("maxOutputTokens", maxTokens)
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
                            ?.let { pArr ->
                                (0 until pArr.length()).mapNotNull { idx ->
                                    val p = pArr.optJSONObject(idx) ?: return@mapNotNull null
                                    if (p.optBoolean("thought", false)) null
                                    else p.optString("text").takeIf { it.isNotBlank() }
                                }.joinToString(" ")
                            }
                            ?.trim()
                            ?.takeIf { it.isNotBlank() }
                    }
                }.onFailure { e ->
                    Log.w(TAG, "Gemini $model failed: ${e.message}")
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

    private fun evaluateHourlyQuotaForChat(chatKey: String, nowMs: Long): WhatsAppRuleLogic.WhatsAppQuotaDecision {
        val cutoff = nowMs - 60 * 60_000L
        val chatQueue = perChatHourlySentTimes.getOrPut(chatKey) { ArrayDeque() }
        val chatSnapshot = synchronized(chatQueue) {
            while (chatQueue.isNotEmpty() && chatQueue.first() < cutoff) chatQueue.removeFirst()
            chatQueue.toList()
        }
        val globalSnapshot = synchronized(globalHourlySentTimes) {
            while (globalHourlySentTimes.isNotEmpty() && globalHourlySentTimes.first() < cutoff) globalHourlySentTimes.removeFirst()
            globalHourlySentTimes.toList()
        }
        return WhatsAppRuleLogic.evaluateHourlyQuota(
            chatSentTimesMs = chatSnapshot,
            globalSentTimesMs = globalSnapshot,
            nowMs = nowMs,
            maxPerChatPerHour = MAX_REPLIES_PER_CHAT_PER_HOUR,
            maxGlobalPerHour = MAX_GLOBAL_REPLIES_PER_HOUR
        )
    }

    private fun recordSuccessfulReplyCounters(chatKey: String, nowMs: Long) {
        lastReplyTimeByChat[chatKey] = nowMs
        val cutoff = nowMs - 60 * 60_000L
        val chatQueue = perChatHourlySentTimes.getOrPut(chatKey) { ArrayDeque() }
        synchronized(chatQueue) {
            while (chatQueue.isNotEmpty() && chatQueue.first() < cutoff) chatQueue.removeFirst()
            chatQueue.addLast(nowMs)
        }
        synchronized(globalHourlySentTimes) {
            while (globalHourlySentTimes.isNotEmpty() && globalHourlySentTimes.first() < cutoff) globalHourlySentTimes.removeFirst()
            globalHourlySentTimes.addLast(nowMs)
        }
        val burstQueue = chatBurstTimestamps.getOrPut(chatKey) { ArrayDeque() }
        synchronized(burstQueue) {
            val burstCutoff = nowMs - BURST_WINDOW_MS
            while (burstQueue.isNotEmpty() && burstQueue.first() < burstCutoff) burstQueue.removeFirst()
            burstQueue.addLast(nowMs)
        }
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
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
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
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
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
