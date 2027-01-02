package com.nik.voiceassistant.service

import com.nik.voiceassistant.data.call.CallActionItem
import com.nik.voiceassistant.data.call.CallSummaryMeta
import com.nik.voiceassistant.data.call.CallSummaryStore
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyLog
import java.util.Locale
import java.util.UUID

data class WhatsAppThreadSummary(
    val key: String,
    val chatTitle: String,
    val packageName: String,
    val isGroup: Boolean,
    val ruleTitle: String,
    val latestTimestampMs: Long,
    val totalTurns: Int,
    val unreviewedCount: Int,
    val latestStatus: String,
    val needsAttention: Boolean,
    val attentionReason: String,
    val oneLineSummary: String,
    val turns: List<WhatsAppReplyLog>
)

data class PendingCallTaskRef(
    val callId: String,
    val callerLabel: String,
    val callerNumber: String?,
    val callEndedAtMs: Long,
    val item: CallActionItem,
    val source: String = "call"
)

data class WhatsAppActionTask(
    val id: String = UUID.randomUUID().toString(),
    val chatKey: String,
    val chatTitle: String,
    val text: String,
    val dedupeKey: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    val done: Boolean = false
)

data class CatchUpReminder(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val detail: String = "",
    val targetLabel: String = "",
    val phoneNumber: String? = null,
    val sourceCallId: String? = null,
    val triggerAtMs: Long,
    val done: Boolean = false,
    val fired: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class CatchUpSnapshot(
    val unreviewedCalls: List<CallSummaryMeta>,
    val waThreads: List<WhatsAppThreadSummary>,
    val unreviewedWaThreads: List<WhatsAppThreadSummary>,
    val unreviewedWaTurnsCount: Int,
    val openCallTasks: List<PendingCallTaskRef>,
    val activeReminders: List<CatchUpReminder>,
    val attentionCount: Int,
    val headline: String,
    val totalPendingCount: Int
)

/**
 * Pure Kotlin grouping, attention detection, and digest builder for Shiv's Catch-Up Hub.
 * Turns flat WhatsApp reply logs + call summaries + action items into person-wise threads
 * and spoken/visual briefings (100% JVM unit tested).
 */
object CatchUpLogic {

    private val ATTENTION_REGEX = Regex(
        """(?i)\b(urgent|emergency|asap|call\s*me|call\s*back|callback|baat\s*kar|otp|payment|pay|invoice|meeting|schedule|confirm|price|quote|zaroori|zaruri|important|help|issue|problem|baje|kal|today|tomorrow)\b|₹|\$"""
    )

    fun threadKey(log: WhatsAppReplyLog): String =
        "${log.chatTitle.trim().lowercase(Locale.ENGLISH)}#${if (log.isGroup) "g" else "p"}"

    fun groupWhatsAppThreads(
        logs: List<WhatsAppReplyLog>,
        lastReviewedAtMs: Long,
        perThreadReviewedMap: Map<String, Long> = emptyMap()
    ): List<WhatsAppThreadSummary> {
        if (logs.isEmpty()) return emptyList()
        return logs
            .groupBy { threadKey(it) }
            .map { (key, rawList) ->
                val sortedDesc = rawList.sortedByDescending { it.timestampMs }
                val latest = sortedDesc.first()
                val threshold = maxOf(lastReviewedAtMs, perThreadReviewedMap[key] ?: 0L)
                val unreviewed = sortedDesc.count { it.timestampMs > threshold }
                val turnsChrono = sortedDesc.asReversed()

                var attnReason = ""
                when {
                    latest.status.equals("Draft", ignoreCase = true) -> attnReason = "Draft awaiting approval"
                    latest.status.equals("Failed", ignoreCase = true) -> attnReason = "Reply failed — check chat"
                    latest.status.equals("Paused", ignoreCase = true) -> attnReason = "Auto-paused"
                }
                if (attnReason.isEmpty()) {
                    val urgentTurn = sortedDesc.firstOrNull {
                        ATTENTION_REGEX.containsMatchIn(it.incomingPreview) ||
                            ATTENTION_REGEX.containsMatchIn(it.replyPreview)
                    }
                    if (urgentTurn != null) {
                        val cue = ATTENTION_REGEX.find(urgentTurn.incomingPreview)?.value
                            ?: ATTENTION_REGEX.find(urgentTurn.replyPreview)?.value
                            ?: "Follow-up"
                        attnReason = "Mentions '${cue.trim()}'"
                    }
                }

                val summary = buildThreadOneLineSummary(turnsChrono)
                WhatsAppThreadSummary(
                    key = key,
                    chatTitle = latest.chatTitle.ifBlank { latest.sender.ifBlank { "WhatsApp Chat" } },
                    packageName = "com.whatsapp",
                    isGroup = latest.isGroup,
                    ruleTitle = latest.ruleTitle,
                    latestTimestampMs = latest.timestampMs,
                    totalTurns = turnsChrono.size,
                    unreviewedCount = unreviewed,
                    latestStatus = latest.status,
                    needsAttention = attnReason.isNotEmpty(),
                    attentionReason = attnReason,
                    oneLineSummary = summary,
                    turns = turnsChrono
                )
            }
            .sortedWith(
                compareByDescending<WhatsAppThreadSummary> { it.unreviewedCount > 0 }
                    .thenByDescending { it.needsAttention }
                    .thenByDescending { it.latestTimestampMs }
            )
    }

    internal fun buildThreadOneLineSummary(turnsChrono: List<WhatsAppReplyLog>): String {
        if (turnsChrono.isEmpty()) return ""
        val latest = turnsChrono.last()
        val incoming = latest.incomingPreview.replace('\n', ' ').trim().take(72)
        val outgoing = latest.replyPreview.replace('\n', ' ').trim().take(80)
        return when {
            incoming.isNotBlank() && outgoing.isNotBlank() ->
                "Asked: \"$incoming\" → Shiv: \"$outgoing\""
            incoming.isNotBlank() -> "Message: \"$incoming\""
            else -> outgoing
        }
    }

    fun collectOpenCallTasks(
        callsMeta: List<CallSummaryMeta>,
        loadFullRecord: (String) -> List<CallActionItem>
    ): List<PendingCallTaskRef> {
        val out = mutableListOf<PendingCallTaskRef>()
        for (meta in callsMeta) {
            if (meta.openActionCount <= 0) continue
            val items = loadFullRecord(meta.id)
            for (item in items) {
                if (!item.done && item.text.isNotBlank()) {
                    out.add(
                        PendingCallTaskRef(
                            callId = meta.id,
                            callerLabel = meta.callerLabel,
                            callerNumber = meta.callerNumber,
                            callEndedAtMs = meta.endedAt,
                            item = item
                        )
                    )
                }
            }
        }
        return out.sortedByDescending { it.callEndedAtMs }
    }

    fun buildWhatsAppTaskDedupeKey(chatKey: String, text: String): String =
        "${chatKey.trim().lowercase(Locale.ENGLISH)}|${text.trim().lowercase(Locale.ENGLISH).take(90)}"

    fun extractFallbackWhatsAppTasks(
        chatKey: String,
        chatTitle: String,
        text: String,
        nowMs: Long = System.currentTimeMillis()
    ): List<WhatsAppActionTask> {
        val label = chatTitle.trim().ifBlank { "WhatsApp" }
        return com.nik.voiceassistant.data.call.CallSummaryGenerator
            .extractActionItemsFromText(label, text, isWhatsApp = true)
            .map { taskText ->
                WhatsAppActionTask(
                    chatKey = chatKey,
                    chatTitle = label,
                    text = taskText,
                    dedupeKey = buildWhatsAppTaskDedupeKey(chatKey, taskText),
                    createdAtMs = nowMs,
                    done = false
                )
            }
    }

    fun collectOpenWhatsAppTasks(tasks: List<WhatsAppActionTask>): List<PendingCallTaskRef> =
        tasks
            .filter { !it.done && it.text.isNotBlank() }
            .sortedByDescending { it.createdAtMs }
            .map { t ->
                PendingCallTaskRef(
                    callId = "wa:${t.chatKey}",
                    callerLabel = t.chatTitle,
                    callerNumber = null,
                    callEndedAtMs = t.createdAtMs,
                    item = CallActionItem(id = t.id, text = t.text, done = false),
                    source = "whatsapp"
                )
            }

    fun buildSnapshot(
        callsMeta: List<CallSummaryMeta>,
        waLogs: List<WhatsAppReplyLog>,
        openTasks: List<PendingCallTaskRef>,
        reminders: List<CatchUpReminder>,
        lastReviewedAtMs: Long,
        perThreadReviewedMap: Map<String, Long> = emptyMap(),
        nowMs: Long = System.currentTimeMillis()
    ): CatchUpSnapshot {
        val unreviewedCalls = callsMeta.filter { it.endedAt > lastReviewedAtMs }
        val threads = groupWhatsAppThreads(waLogs, lastReviewedAtMs, perThreadReviewedMap)
        val unreviewedWaThreads = threads.filter { it.unreviewedCount > 0 }
        val unreviewedWaTurns = unreviewedWaThreads.sumOf { it.unreviewedCount }
        val activeReminders = reminders
            .filter { !it.done }
            .sortedBy { it.triggerAtMs }
        val dueRemindersCount = activeReminders.count { it.triggerAtMs <= nowMs }
        val attnCalls = unreviewedCalls.count {
            it.category.equals("Urgent", ignoreCase = true) || it.openActionCount > 0
        }
        val attnWa = unreviewedWaThreads.count { it.needsAttention }
        val attentionCount = attnCalls + attnWa + dueRemindersCount

        val headline = buildHeadline(
            unreviewedCalls = unreviewedCalls,
            unreviewedWaThreads = unreviewedWaThreads,
            openTasks = openTasks,
            activeReminders = activeReminders
        )
        val totalPending = unreviewedCalls.size + unreviewedWaThreads.size + openTasks.size + activeReminders.size

        return CatchUpSnapshot(
            unreviewedCalls = unreviewedCalls,
            waThreads = threads,
            unreviewedWaThreads = unreviewedWaThreads,
            unreviewedWaTurnsCount = unreviewedWaTurns,
            openCallTasks = openTasks,
            activeReminders = activeReminders,
            attentionCount = attentionCount,
            headline = headline,
            totalPendingCount = totalPending
        )
    }

    internal fun buildHeadline(
        unreviewedCalls: List<CallSummaryMeta>,
        unreviewedWaThreads: List<WhatsAppThreadSummary>,
        openTasks: List<PendingCallTaskRef>,
        activeReminders: List<CatchUpReminder>
    ): String {
        val parts = buildList {
            if (unreviewedCalls.isNotEmpty()) {
                val topCaller = unreviewedCalls.first().callerLabel
                add(
                    if (unreviewedCalls.size == 1) "Call from $topCaller"
                    else "${unreviewedCalls.size} calls ($topCaller +${unreviewedCalls.size - 1})"
                )
            }
            if (unreviewedWaThreads.isNotEmpty()) {
                val topChat = unreviewedWaThreads.first().chatTitle
                add(
                    if (unreviewedWaThreads.size == 1) "WA: $topChat"
                    else "${unreviewedWaThreads.size} WA chats ($topChat +${unreviewedWaThreads.size - 1})"
                )
            }
            if (openTasks.isNotEmpty()) add("${openTasks.size} pending task(s)")
            if (activeReminders.isNotEmpty()) add("${activeReminders.size} reminder(s)")
        }
        return if (parts.isEmpty()) "All caught up — no unread calls, chats, or pending tasks."
        else parts.joinToString(" • ")
    }

    fun formatSpokenDigest(snapshot: CatchUpSnapshot, maxItems: Int = 5): String = buildString {
        if (snapshot.totalPendingCount == 0 && snapshot.waThreads.isEmpty()) {
            append("Sab clear hai! Koi unread call summary, WhatsApp auto-reply, ya pending task nahi hai.")
            return@buildString
        }
        append("Shiv Catch-Up Digest:\n")
        if (snapshot.unreviewedCalls.isNotEmpty()) {
            append("Calls handled (${snapshot.unreviewedCalls.size}):\n")
            snapshot.unreviewedCalls.take(maxItems).forEach { c ->
                val snip = c.summarySnippet.ifBlank { "${c.category} call (${c.durationSec}s)" }
                append("- ${c.callerLabel}: $snip\n")
            }
        }
        val waList = if (snapshot.unreviewedWaThreads.isNotEmpty()) snapshot.unreviewedWaThreads else snapshot.waThreads.take(3)
        if (waList.isNotEmpty()) {
            append("WhatsApp conversations (${waList.size}):\n")
            waList.take(maxItems).forEach { w ->
                val attn = if (w.needsAttention) " [Needs Attention: ${w.attentionReason}]" else ""
                append("- ${w.chatTitle} (${w.totalTurns} msgs)$attn: ${w.oneLineSummary}\n")
            }
        }
        if (snapshot.openCallTasks.isNotEmpty()) {
            append("Open follow-up tasks (${snapshot.openCallTasks.size}):\n")
            snapshot.openCallTasks.take(maxItems).forEach { t ->
                val tag = if (t.source == "whatsapp") "WA: ${t.callerLabel}" else t.callerLabel
                append("- [$tag] ${t.item.text}\n")
            }
        }
        if (snapshot.activeReminders.isNotEmpty()) {
            append("Active reminders (${snapshot.activeReminders.size}):\n")
            snapshot.activeReminders.take(maxItems).forEach { r ->
                append("- ${r.title}${if (r.detail.isNotBlank()) ": ${r.detail}" else ""}\n")
            }
        }
    }.trim()
}
