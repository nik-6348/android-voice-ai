package com.nik.voiceassistant.data.call

import com.google.gson.JsonParser
import com.nik.voiceassistant.TranscriptItem

/**
 * Pure JVM post-call summary & entity extraction helper extracted from VoiceSession.
 * Handles AI JSON prompt construction/parsing, local keyword-based fallback summaries,
 * and clickable/highlightable entity detection (dates/times, money amounts, phone numbers, risks).
 */
object CallSummaryGenerator {

    data class ParsedCallSummary(
        val summary: String,
        val category: String,
        val tags: List<String>,
        val actionItems: List<CallActionItem>
    )

    enum class EntityType {
        AMOUNT,
        DATE_TIME,
        PHONE,
        RISK
    }

    data class EntitySpan(
        val start: Int,
        val endExclusive: Int,
        val value: String,
        val type: EntityType
    )

    private val AMOUNT_REGEX = Regex(
        """(?i)(?:₹|rs\.?|inr|\$|usd|eur)\s*\d[\d,]*(?:\.\d{1,2})?|\b\d[\d,]*(?:\.\d{1,2})?\s*(?:rupees|rs|inr|lakhs?|crores?|dollars)\b"""
    )
    private val DATE_TIME_REGEX = Regex(
        """(?i)\b(?:today|tomorrow|yesterday|aaj|kal|parso|monday|tuesday|wednesday|thursday|friday|saturday|sunday|\d{1,2}:\d{2}\s*(?:am|pm)?|\d{1,2}\s*(?:am|pm)|\d{1,2}[/-]\d{1,2}(?:[/-]\d{2,4})?)\b"""
    )
    private val PHONE_REGEX = Regex("""(?:\+?\d[\d\s-]{8,14}\d)""")
    private val RISK_REGEX = Regex("""(?i)\b(?:otp|pin|cvv|kyc|password|passcode|urgent|blocked|suspend(?:ed)?|police|arrest|penalty|verify immediately)\b""")

    fun buildAiSummaryPrompt(
        callerLabel: String,
        callerNumber: String?,
        isIncoming: Boolean,
        durationSec: Int,
        transcript: List<TranscriptItem>
    ): String {
        val convo = transcript.joinToString("\n") { item ->
            val who = if (item.sender == "user") "Caller" else "Shiv"
            "$who: ${item.text}"
        }.take(6000)
        val dir = if (isIncoming) "Incoming" else "Outgoing"
        val numberPart = if (!callerNumber.isNullOrBlank()) " ($callerNumber)" else ""
        return """
            Analyze this phone or WhatsApp call handled by an AI assistant (often in English, Hindi, or Hinglish) and return ONLY valid JSON with no markdown fences:
            {
              "summary": "Concise 2-3 sentence summary of why they called, key info shared, and outcome.",
              "category": "Exactly one of: Work, Personal, Delivery, Bank / Finance, Spam, Support, Urgent, Follow-up, General",
              "tags": ["2 to 4 short tags (1-2 words each)"],
              "action_items": ["Specific actionable follow-up tasks for the owner (callbacks, documents/links/photos to send, meetings/times, payments, promises made by Shiv), or empty array if none"]
            }

            Call: $dir call with $callerLabel$numberPart (${durationSec}s)
            Transcript:
            $convo
        """.trimIndent()
    }

    fun parseAiSummaryJson(raw: String): ParsedCallSummary? {
        return try {
            val cleaned = raw
                .replace(Regex("^```(?:json)?\\s*", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s*```$"), "")
                .trim()
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val obj = JsonParser.parseString(cleaned.substring(start, end + 1)).asJsonObject
            val summary = obj.get("summary")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val category = obj.get("category")?.takeIf { !it.isJsonNull }?.asString?.trim()?.ifBlank { "General" } ?: "General"
            val tagsArr = obj.getAsJsonArray("tags")
            val tags = buildList {
                if (tagsArr != null) {
                    for (el in tagsArr) {
                        val t = el?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        if (t.isNotEmpty() && size < 5) add(t)
                    }
                }
            }
            val itemsArr = obj.getAsJsonArray("action_items") ?: obj.getAsJsonArray("actionItems")
            val actionItems = buildList {
                if (itemsArr != null) {
                    for (el in itemsArr) {
                        val txt = el?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
                        if (txt.isNotEmpty() && size < 8) add(CallActionItem(text = txt))
                    }
                }
            }
            if (summary.isBlank() && tags.isEmpty() && actionItems.isEmpty()) null
            else ParsedCallSummary(summary, category, tags, actionItems)
        } catch (_: Exception) {
            null
        }
    }

    fun buildLocalFallbackSummary(
        callerLabel: String,
        transcript: List<TranscriptItem>
    ): ParsedCallSummary {
        if (transcript.isEmpty()) {
            return ParsedCallSummary(
                summary = "Shiv connected to the call with $callerLabel, but no conversation was captured.",
                category = "General",
                tags = listOf("Brief"),
                actionItems = emptyList()
            )
        }
        val combined = transcript.joinToString(" ") { it.text }.lowercase()
        val category = when {
            Regex("otp|bank|kyc|card|upi|loan|account|cvv").containsMatchIn(combined) -> "Bank / Finance"
            Regex("delivery|order|courier|parcel|swiggy|zomato|amazon|flipkart|otp.*deliver|gate").containsMatchIn(combined) -> "Delivery"
            Regex("urgent|emergency|asap|immediately|important").containsMatchIn(combined) -> "Urgent"
            Regex("meeting|office|project|client|deadline|work|interview").containsMatchIn(combined) -> "Work"
            Regex("offer|credit card offer|spam|insurance|loan offer|telemarketer").containsMatchIn(combined) -> "Spam"
            Regex("support|service|ticket|complaint|issue|help").containsMatchIn(combined) -> "Support"
            Regex("call back|callback|later|message").containsMatchIn(combined) -> "Follow-up"
            else -> "General"
        }
        val tags = buildList {
            add(category)
            if (Regex("call back|callback|wapas call|baad mein").containsMatchIn(combined)) add("Callback")
            if (Regex("urgent|important|asap").containsMatchIn(combined)) add("Urgent")
            if (Regex("message|bata dena|bata dunga|note").containsMatchIn(combined)) add("Message")
        }.distinct().take(4)

        val callerLines = transcript.filter { it.sender == "user" }.map { it.text.trim() }.filter { it.isNotEmpty() }
        val summary = if (callerLines.isNotEmpty()) {
            "Call with $callerLabel. Caller said: \"${callerLines.take(2).joinToString(" / ").take(220)}\""
        } else {
            "Call with $callerLabel (${transcript.size} turns recorded)."
        }

        val actionItems = extractActionItemsFromText(
            contactLabel = callerLabel,
            text = transcript.joinToString("\n") { it.text },
            isWhatsApp = false
        ).map { CallActionItem(text = it) }
        return ParsedCallSummary(summary, category, tags, actionItems)
    }

    /**
     * Bilingual (English + Hindi/Hinglish) local extractor for actionable tasks from call
     * transcripts or WhatsApp messages when offline or before/alongside AI refinement.
     */
    fun extractActionItemsFromText(
        contactLabel: String,
        text: String,
        isWhatsApp: Boolean = false
    ): List<String> {
        val cleanText = text.replace('\n', ' ').trim()
        if (cleanText.isBlank()) return emptyList()
        val label = contactLabel.trim().ifBlank { "Contact" }
        val lower = cleanText.lowercase()
        val snippet = cleanText.take(64)
        val out = mutableListOf<String>()

        val asksCallback = Regex(
            """(?i)\b(call\s*back|callback|call\s*me|(?:call|phone|ring)\s*kar\w*|wapas\s*call|baat\s*kar\w*|baad\s*mein\s*call|call\s*later)\b"""
        ).containsMatchIn(lower)
        val asksSend = Regex(
            """(?i)\b(send|share|forward|bhej\w*|pdf|file|doc|document|photo|pic|image|location|link|details|number|quote|quotation|estimate|resume|cv)\b"""
        ).containsMatchIn(lower)
        val asksSchedule = Regex(
            """(?i)\b(meeting|meet|milna|milte|mil\w*|schedule|appointment|kal|parso|tomorrow|aaj\s*shaam|baje|\d{1,2}:\d{2}|\d{1,2}\s*(?:am|pm))\b"""
        ).containsMatchIn(lower)
        val asksPayment = Regex(
            """(?i)\b(pay|payment|upi|gpay|phonepe|paytm|paise|rupaye|rupees|rs\.?|inr|invoice|bill|transfer|amount|due)\b|₹"""
        ).containsMatchIn(lower)
        val asksMessageOrReview = Regex(
            """(?i)\b(bata\s*de\w*|bol\s*de\w*|pass\s*message|remind\w*|remember|check\s*kar\w*|confirm\w*|approv\w*|urgent|asap|zaroori|zaruri|zaroor)\b"""
        ).containsMatchIn(lower)

        if (asksCallback) {
            out.add("Call back $label ($snippet)")
        }
        if (asksSend) {
            out.add("Send / share requested info with $label ($snippet)")
        }
        if (asksPayment) {
            out.add("Check payment / invoice with $label ($snippet)")
        }
        if (asksSchedule) {
            out.add("Confirm schedule / meeting with $label ($snippet)")
        }
        if (asksMessageOrReview && out.isEmpty()) {
            out.add(if (isWhatsApp) "Follow up with $label: \"$snippet\"" else "Review message from $label: \"$snippet\"")
        }
        return out.distinct().take(4)
    }

    /**
     * Finds non-overlapping highlights in summaries/transcripts for Dates/Times, Money Amounts,
     * Phone Numbers, and Risk Warnings (OTP/KYC/Pin/Urgent scam cues).
     */
    fun extractEntities(text: String): List<EntitySpan> {
        if (text.isBlank()) return emptyList()
        val raw = mutableListOf<EntitySpan>()
        RISK_REGEX.findAll(text).forEach { m ->
            raw.add(EntitySpan(m.range.first, m.range.last + 1, m.value, EntityType.RISK))
        }
        AMOUNT_REGEX.findAll(text).forEach { m ->
            raw.add(EntitySpan(m.range.first, m.range.last + 1, m.value, EntityType.AMOUNT))
        }
        PHONE_REGEX.findAll(text).forEach { m ->
            val digits = m.value.count { it.isDigit() }
            if (digits in 9..14) {
                raw.add(EntitySpan(m.range.first, m.range.last + 1, m.value, EntityType.PHONE))
            }
        }
        DATE_TIME_REGEX.findAll(text).forEach { m ->
            raw.add(EntitySpan(m.range.first, m.range.last + 1, m.value, EntityType.DATE_TIME))
        }
        if (raw.isEmpty()) return emptyList()

        val sorted = raw.sortedWith(compareBy<EntitySpan> { it.start }.thenByDescending { it.endExclusive - it.start })
        val merged = mutableListOf<EntitySpan>()
        for (span in sorted) {
            val overlaps = merged.any { existing ->
                span.start < existing.endExclusive && span.endExclusive > existing.start
            }
            if (!overlaps) merged.add(span)
        }
        return merged
    }

    /** Encodes raw 16kHz 16-bit mono PCM bytes with a standard 44-byte RIFF/WAV header. */
    fun encodePcm16ToWav(pcm: ByteArray, sampleRate: Int = 16000, channels: Int = 1): ByteArray {
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        val totalDataLen = pcm.size + 36
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xFF).toByte(); header[5] = ((totalDataLen shr 8) and 0xFF).toByte()
        header[6] = ((totalDataLen shr 16) and 0xFF).toByte(); header[7] = ((totalDataLen shr 24) and 0xFF).toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[17] = 0; header[18] = 0; header[19] = 0
        header[20] = 1; header[21] = 0
        header[22] = channels.toByte(); header[23] = 0
        header[24] = (sampleRate and 0xFF).toByte(); header[25] = ((sampleRate shr 8) and 0xFF).toByte()
        header[26] = ((sampleRate shr 16) and 0xFF).toByte(); header[27] = ((sampleRate shr 24) and 0xFF).toByte()
        header[28] = (byteRate and 0xFF).toByte(); header[29] = ((byteRate shr 8) and 0xFF).toByte()
        header[30] = ((byteRate shr 16) and 0xFF).toByte(); header[31] = ((byteRate shr 24) and 0xFF).toByte()
        header[32] = blockAlign.toByte(); header[33] = 0
        header[34] = 16; header[35] = 0
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        header[40] = (pcm.size and 0xFF).toByte(); header[41] = ((pcm.size shr 8) and 0xFF).toByte()
        header[42] = ((pcm.size shr 16) and 0xFF).toByte(); header[43] = ((pcm.size shr 24) and 0xFF).toByte()
        return ByteArray(44 + pcm.size).also { out ->
            System.arraycopy(header, 0, out, 0, 44)
            System.arraycopy(pcm, 0, out, 44, pcm.size)
        }
    }
}
