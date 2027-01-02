package com.nik.voiceassistant.data.call

import java.util.Calendar
import java.util.Locale
import java.util.UUID

enum class IncomingMatcherType(val key: String, val label: String) {
    NUMBER_OR_NAME("number_or_name", "Specific contact / number"),
    UNKNOWN_ONLY("unknown_only", "Unknown numbers only"),
    CONTACTS_ONLY("contacts_only", "Saved contacts only"),
    ALL("all", "All incoming calls");

    companion object {
        fun fromKey(key: String?): IncomingMatcherType =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: ALL
    }
}

data class CallContactTarget(
    val name: String = "",
    val number: String = ""
)

data class IncomingCallRule(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val enabled: Boolean = true,
    val matcherType: IncomingMatcherType = IncomingMatcherType.ALL,
    val contactFilter: String = "",
    val contactLabel: String = "",
    val contactTargets: List<CallContactTarget> = emptyList(),
    val startHour: Int? = null,
    val startMinute: Int? = null,
    val endHour: Int? = null,
    val endMinute: Int? = null,
    val autoAnswer: Boolean = false,
    val autoAnswerDelaySec: Int? = null,
    val customInstruction: String,
    val languageKey: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    /** Unified target list combining new multi-contact targets with legacy single-contact fields. */
    fun resolvedTargets(): List<CallContactTarget> {
        val list = contactTargets.orEmpty().filter { it.number.isNotBlank() || it.name.isNotBlank() }.toMutableList()
        if (contactFilter.isNotBlank() || contactLabel.isNotBlank()) {
            val fDigits = CallAutomationLogic.normalizeDigits(contactFilter)
            val alreadyPresent = list.any { t ->
                val tDigits = CallAutomationLogic.normalizeDigits(t.number)
                (fDigits.length >= 3 && tDigits == fDigits) ||
                    (contactLabel.isNotBlank() && t.name.equals(contactLabel, ignoreCase = true))
            }
            if (!alreadyPresent) {
                list.add(CallContactTarget(name = contactLabel.trim(), number = contactFilter.trim()))
            }
        }
        return list
    }
}

data class ScheduledOutgoingCall(
    val id: String = UUID.randomUUID().toString(),
    val contactName: String,
    val phoneNumber: String,
    val customInstruction: String,
    val languageKey: String = "hinglish",
    val triggerAtMs: Long,
    val repeatDays: Set<Int> = emptySet(), // Calendar.SUNDAY (1)..Calendar.SATURDAY (7); empty = one-time
    val enabled: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastRunAtMs: Long? = null,
    val lastStatus: String? = null
)

/**
 * Pure Kotlin matching, time-window, and scheduling logic for Incoming Call Rules and
 * Scheduled Outgoing AI Calls (100% JVM unit-tested).
 */
object CallAutomationLogic {

    fun normalizeDigits(raw: String?): String {
        val digits = raw.orEmpty().filter { it.isDigit() }
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    fun hasActiveTimeWindow(rule: IncomingCallRule): Boolean =
        rule.startHour != null && rule.endHour != null

    fun isInTimeWindow(
        startHour: Int?,
        startMinute: Int?,
        endHour: Int?,
        endMinute: Int?,
        hourOfDay: Int,
        minute: Int
    ): Boolean {
        if (startHour == null || endHour == null) return true
        val sh = startHour.coerceIn(0, 23)
        val sm = (startMinute ?: 0).coerceIn(0, 59)
        val eh = endHour.coerceIn(0, 23)
        val em = (endMinute ?: 0).coerceIn(0, 59)
        val cur = hourOfDay.coerceIn(0, 23) * 60 + minute.coerceIn(0, 59)
        val start = sh * 60 + sm
        val end = eh * 60 + em
        return if (start <= end) {
            cur in start..end
        } else {
            // Overnight window, e.g. 23:00 -> 07:00
            cur >= start || cur <= end
        }
    }

    fun ruleMatchesCaller(
        rule: IncomingCallRule,
        number: String?,
        contactName: String?,
        hourOfDay: Int,
        minute: Int
    ): Boolean {
        if (!rule.enabled) return false
        if (!isInTimeWindow(rule.startHour, rule.startMinute, rule.endHour, rule.endMinute, hourOfDay, minute)) {
            return false
        }
        return when (rule.matcherType) {
            IncomingMatcherType.ALL -> true
            IncomingMatcherType.UNKNOWN_ONLY -> contactName.isNullOrBlank()
            IncomingMatcherType.CONTACTS_ONLY -> !contactName.isNullOrBlank()
            IncomingMatcherType.NUMBER_OR_NAME -> {
                val targets = rule.resolvedTargets()
                if (targets.isEmpty()) return false
                val callerDigits = normalizeDigits(number)
                val callerName = contactName?.trim().orEmpty()
                targets.any { target ->
                    val filterDigits = normalizeDigits(target.number)
                    val digitMatch = filterDigits.length >= 3 && callerDigits.isNotEmpty() &&
                        (callerDigits == filterDigits || callerDigits.endsWith(filterDigits) || filterDigits.endsWith(callerDigits))
                    val targetName = target.name.trim()
                    val fallbackText = target.number.trim().takeIf { normalizeDigits(it).length < 3 }.orEmpty()
                    val nameMatch = callerName.isNotEmpty() && (
                        (targetName.isNotEmpty() && (
                            callerName.equals(targetName, ignoreCase = true) ||
                                callerName.contains(targetName, ignoreCase = true) ||
                                targetName.contains(callerName, ignoreCase = true)
                            )) ||
                            (fallbackText.isNotEmpty() && callerName.contains(fallbackText, ignoreCase = true))
                        )
                    digitMatch || nameMatch
                }
            }
        }
    }

    /**
     * Picks the highest-priority enabled rule matching this caller & time:
     * specific contact/number rules beat Unknown/Contacts-only rules, which beat ALL rules.
     * Ties prefer newer rules.
     */
    fun matchBestIncomingRule(
        rules: List<IncomingCallRule>,
        number: String?,
        contactName: String?,
        nowMs: Long = System.currentTimeMillis()
    ): IncomingCallRule? {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val minute = cal.get(Calendar.MINUTE)
        return rules
            .asSequence()
            .filter { ruleMatchesCaller(it, number, contactName, hour, minute) }
            .sortedWith(
                compareByDescending<IncomingCallRule> { specificityRank(it) }
                    .thenByDescending { hasActiveTimeWindow(it) }
                    .thenByDescending { it.createdAtMs }
            )
            .firstOrNull()
    }

    private fun specificityRank(rule: IncomingCallRule): Int = when (rule.matcherType) {
        IncomingMatcherType.NUMBER_OR_NAME -> 4
        IncomingMatcherType.UNKNOWN_ONLY -> 3
        IncomingMatcherType.CONTACTS_ONLY -> 2
        IncomingMatcherType.ALL -> 1
    }

    fun buildIncomingRulePromptClause(rule: IncomingCallRule?): String {
        if (rule == null) return ""
        val custom = rule.customInstruction.trim()
        if (custom.isEmpty()) return ""
        return "HIGH-PRIORITY CUSTOM CALL RULE (\"${rule.title}\") — THIS OVERRIDES DEFAULT CALL BEHAVIOR: $custom"
    }

    fun describeTimeWindow(rule: IncomingCallRule): String {
        val sh = rule.startHour ?: return "Always"
        val eh = rule.endHour ?: return "Always"
        val sm = rule.startMinute ?: 0
        val em = rule.endMinute ?: 0
        return String.format(Locale.US, "%02d:%02d–%02d:%02d", sh, sm, eh, em)
    }

    fun describeRuleMatcher(rule: IncomingCallRule): String = when (rule.matcherType) {
        IncomingMatcherType.NUMBER_OR_NAME -> {
            val targets = rule.resolvedTargets()
            when {
                targets.isEmpty() -> "Specific caller"
                targets.size == 1 -> targets.first().let { it.name.ifBlank { it.number } }
                targets.size == 2 -> targets.joinToString(", ") { it.name.ifBlank { it.number } }
                else -> "${targets.first().let { it.name.ifBlank { it.number } }} +${targets.size - 1} more"
            }
        }
        IncomingMatcherType.UNKNOWN_ONLY -> "Unknown numbers"
        IncomingMatcherType.CONTACTS_ONLY -> "Saved contacts"
        IncomingMatcherType.ALL -> "All calls"
    }

    fun nextRepeatOccurrenceMs(
        hour: Int,
        minute: Int,
        repeatDays: Set<Int>,
        afterMs: Long = System.currentTimeMillis()
    ): Long {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val base = Calendar.getInstance().apply { timeInMillis = afterMs }
        for (addDays in 0..7) {
            val cand = (base.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, addDays)
                set(Calendar.HOUR_OF_DAY, h)
                set(Calendar.MINUTE, m)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (cand.timeInMillis <= afterMs) continue
            if (repeatDays.isEmpty() || cand.get(Calendar.DAY_OF_WEEK) in repeatDays) {
                return cand.timeInMillis
            }
        }
        return (base.clone() as Calendar).apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, h)
            set(Calendar.MINUTE, m)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    fun computeOneShotTriggerMs(
        year: Int,
        monthOneBased: Int,
        dayOfMonth: Int,
        hour: Int,
        minute: Int
    ): Long = Calendar.getInstance().apply {
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, (monthOneBased - 1).coerceIn(0, 11))
        set(Calendar.DAY_OF_MONTH, dayOfMonth.coerceIn(1, 31))
        set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
        set(Calendar.MINUTE, minute.coerceIn(0, 59))
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun describeRepeatDays(days: Set<Int>): String {
        if (days.isEmpty()) return "One-time"
        if (days.size == 7) return "Every day"
        val names = listOf("", "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
        return days.filter { it in 1..7 }.sorted().joinToString(", ") { names[it] }
    }

    /**
     * Strict incoming auto-answer guard:
     * - Excluded numbers NEVER auto-answer.
     * - If an explicit IncomingCallRule matches, obey THAT rule's `autoAnswer` toggle.
     * - Otherwise only auto-answer when global `awayMode` is ON.
     */
    fun shouldAutoAnswerIncoming(
        excluded: Boolean,
        awayMode: Boolean,
        matchedRule: IncomingCallRule?
    ): Boolean {
        if (excluded) return false
        return matchedRule?.autoAnswer ?: awayMode
    }

    /**
     * Prevents active cellular calls from being misclassified as VoIP AudioPolicy calls simply
     * because AudioManager briefly reported MODE_IN_COMMUNICATION(3).
     */
    fun shouldTreatCallAsVoip(
        hasExplicitVoipNotification: Boolean,
        telephonyCallState: Int,
        audioMode: Int
    ): Boolean {
        if (hasExplicitVoipNotification) return true
        // CALL_STATE_IDLE == 0; while cellular telephony is RINGING(1) or OFFHOOK(2), never treat as VoIP
        if (telephonyCallState != 0) return false
        return audioMode == 3 // AudioManager.MODE_IN_COMMUNICATION
    }

    /**
     * Only mute the physical handset mic when direct call RX downlink (VOICE_DOWNLINK / VOICE_CALL /
     * VoIP AudioPolicy) is actively capturing caller speech; otherwise muting silences local AudioRecord.
     */
    fun shouldMutePhysicalMic(
        muteUserMicPref: Boolean,
        callHandoffPaused: Boolean,
        directDownlinkActive: Boolean
    ): Boolean = muteUserMicPref && !callHandoffPaused && directDownlinkActive

    private val NEGATIVE_FAREWELL_GUARD = Regex(
        """(mat\s+rakh|mat\s+kaat|nahi\s+rakh|don'?t\s+hang\s+up|do\s+not\s+hang\s+up|नहीं\s+रख|मत\s+रख|मत\s+काट)""",
        RegexOption.IGNORE_CASE
    )

    private val CALLER_BYE_ROMAN = Regex(
        """\b(bye|goodbye|bye\s*bye|see\s+you|take\s+care|have\s+a\s+(good|nice|great)\s+day|hang\s+up|disconnect|cut\s+(the\s+)?call|end\s+(the\s+)?call|that'?s\s+all|nothing\s+else|i'?ll\s+hang\s+up|alvida|rakhta\s+hoon|rakhta\s+hun|rakhti\s+hoon|rakhti\s+hun|rakh\s+raha|rakh\s+rahi|call\s+rakh|phone\s+rakh|baad\s+mein\s+baat|baad\s+me\s+baat|kuch\s+nahi|bas\s+itna|aur\s+kuch\s+nahi|chalo\s+bye|chalo\s+theek|chalta\s+hoon|chalti\s+hoon|ok\s+bye|okay\s+bye|thanks?\s+bye|thank\s+you\s+bye|good\s+night)\b""",
        RegexOption.IGNORE_CASE
    )

    private val CALLER_BYE_HINDI_SUBSTRINGS = listOf(
        "बाय", "गुडबाय", "अलविदा", "रखता हूँ", "रखता हूं", "रखती हूँ", "रखती हूं",
        "रख रहा", "रख रही", "कॉल रख", "फोन रख", "बाद में बात", "कुछ नहीं",
        "और कुछ नहीं", "बस इतना", "चलो ठीक", "चलता हूँ", "चलती हूँ", "गुड नाइट",
        "ठीक है रख", "ओके बाय"
    )

    private val STRONG_ASSISTANT_BYE_ROMAN = Regex(
        """\b(goodbye|bye\s*bye|(?:ok|okay|theek\s+hai|thik\s+hai|chalo|chaliye|thanks?|thank\s+you|alright|shukriya|dhanyavaad|namaste),?\s+bye|have\s+a\s+(?:good|nice|great|wonderful)\s+day|good\s+night|alvida|call\s+rakh(?:ta|ti|\s+raha|\s+rahi)|phone\s+rakh(?:ta|ti|\s+raha|\s+rahi)|rakh(?:ta|ti|\s+raha|\s+rahi)\s+(?:hoon|hun|hu)|call\s+cut\s+kar|phone\s+cut\s+kar|disconnect(?:ing)?\s+(?:the\s+)?call|ending\s+(?:the\s+)?call|hanging\s+up)\b|\bbye\s*[!.]*$""",
        RegexOption.IGNORE_CASE
    )

    private val STRONG_ASSISTANT_BYE_HINDI_SUBSTRINGS = listOf(
        "कॉल रख", "फोन रख", "कॉल काट", "फोन काट", "डिस्कनेक्ट कर",
        "रखती हूँ", "रखती हूं", "रखता हूँ", "रखता हूं", "रख रही हूँ", "रख रही हूं",
        "रख रहा हूँ", "रख रहा हूं", "बाय", "गुडबाय", "अलविदा", "शुभ रात्रि",
        "आपका दिन शुभ", "हैव अ गुड डे"
    )

    private val MUTUAL_ASSISTANT_BYE_ROMAN = Regex(
        """\b(bye|goodbye|bye\s*bye|take\s+care|have\s+a\s+(?:good|nice|great|wonderful)\s+day|good\s+night|alvida|namaste|dhanyavaad|shukriya|baad\s+mein\s+baat|baad\s+me\s+baat|rakhta|rakhti|rakh\s+raha|rakh\s+rahi|disconnect|ending\s+the\s+call)\b""",
        RegexOption.IGNORE_CASE
    )

    private val MUTUAL_ASSISTANT_BYE_HINDI_SUBSTRINGS = listOf(
        "नमस्ते", "धन्यवाद", "शुक्रिया", "टेक केयर", "बाद में बात", "बोल दूँगी", "बोल दूंगा", "बता दूँगी", "बता दूंगा"
    )

    fun isCallerFarewell(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty() || NEGATIVE_FAREWELL_GUARD.containsMatchIn(clean)) return false
        return CALLER_BYE_ROMAN.containsMatchIn(clean) ||
            CALLER_BYE_HINDI_SUBSTRINGS.any { clean.contains(it) }
    }

    fun shouldDisconnectOnAssistantText(
        text: String,
        callerSignaledBye: Boolean,
        callWrapUpTriggered: Boolean
    ): Boolean {
        val clean = text.trim()
        if (clean.isEmpty() || NEGATIVE_FAREWELL_GUARD.containsMatchIn(clean)) return false
        val strong = STRONG_ASSISTANT_BYE_ROMAN.containsMatchIn(clean) ||
            STRONG_ASSISTANT_BYE_HINDI_SUBSTRINGS.any { clean.contains(it) }
        if (strong) return true
        if (!callerSignaledBye && !callWrapUpTriggered) return false
        return MUTUAL_ASSISTANT_BYE_ROMAN.containsMatchIn(clean) ||
            MUTUAL_ASSISTANT_BYE_HINDI_SUBSTRINGS.any { clean.contains(it) }
    }

    /**
     * Normalizes low-gain raw 16-bit mono PCM (such as UNPROCESSED(9) or HOTWORD(1999) during
     * hardware-muted cellular calls) toward an audible ~18,000 peak for Gemini Flash STT.
     */
    fun normalizeRawMicPcmForStt(pcm: ByteArray): Pair<ByteArray, Int> {
        if (pcm.size < 4) return pcm to 0
        var peak = 0
        var i = 0
        while (i + 1 < pcm.size) {
            val s = kotlin.math.abs(((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort().toInt())
            if (s > peak) peak = s
            i += 2
        }
        if (peak !in 25..12_000) return pcm to peak
        val gain = (18_000f / peak.toFloat()).coerceIn(1f, 60f)
        val out = ByteArray(pcm.size)
        i = 0
        while (i + 1 < pcm.size) {
            val s = ((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort().toInt()
            val scaled = (s * gain).toInt().coerceIn(-32767, 32767)
            out[i] = (scaled and 0xFF).toByte()
            out[i + 1] = ((scaled shr 8) and 0xFF).toByte()
            i += 2
        }
        return out to peak
    }

    fun isAdaptiveSpeechChunk(
        chunkRmsScaled: Double,
        chunkPeak: Int,
        baselineRmsScaled: Double,
        baselinePeak: Int
    ): Boolean {
        val rmsGate = maxOf(42.0, baselineRmsScaled * 1.9)
        val peakGate = maxOf(140, (baselinePeak * 1.9).toInt())
        return chunkRmsScaled > rmsGate || chunkPeak >= peakGate
    }

    enum class SensitiveCallKind {
        VERIFICATION_CODE_READOUT,
        OTP_OR_SECRET_REQUEST
    }

    data class SensitiveCallMatch(
        val kind: SensitiveCallKind,
        val keyword: String
    )

    private val SENSITIVE_CALL_REGEX = Regex(
        """\b(otp|one[\s-]?time[\s-]?password|verification\s+code|security\s+code|cvv|mpin|upi\s+pin|atm\s+pin|debit\s+card|credit\s+card|card\s+number|bank\s+account|net\s*banking|ifsc|aadhaar|aadhar|pan\s+card|kyc|passcode|password|banking\s+verification|fraud\s+department|rbi|cyber\s+crime)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SENSITIVE_CALL_HINDI_SUBSTRINGS = listOf(
        "ओटीपी", "वेरिफिकेशन कोड", "सिक्योरिटी कोड", "यूपीआई पिन", "पिन नंबर", "बैंक अकाउंट"
    )

    private val VERIFICATION_READOUT_REGEX = Regex(
        """(?i)(?:\b(?:your|aapka|the)\s+(?:otp|one[\s-]?time\s*password|verification\s+code|security\s+code|passcode)\s+(?:is|hai|:)|\b(?:otp|verification\s+code|security\s+code|passcode)\s+(?:is|hai|:)\s*\d|\bpress\s+\d\b.*\b(?:code|otp|verification)\b|(?:ओटीपी|कोड)\s*(?:है|:))"""
    )

    private val VERIFICATION_ASK_GUARD_REGEX = Regex(
        """(?i)\b(batao|bataiye|bata\s*do|bata\s*dijiye|tell|share|give|provide|send|enter|read|kya\s+hai|what\s+is)\b"""
    )

    /**
     * Classifies sensitive call speech without unmuting the owner's mic:
     * - VERIFICATION_CODE_READOUT: automated/IVR verification code readout -> end call immediately
     * - OTP_OR_SECRET_REQUEST: caller asking for OTP/PIN/KYC/bank info -> politely refuse & end call
     */
    fun classifySensitiveCallCue(text: String): SensitiveCallMatch? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val matchedKeyword = SENSITIVE_CALL_REGEX.find(clean)?.value
            ?: SENSITIVE_CALL_HINDI_SUBSTRINGS.firstOrNull { clean.contains(it) }
            ?: return null

        val lower = clean.lowercase(Locale.ENGLISH)
        val hasCodeDigits = Regex("""\b\d[\d\s-]{2,7}\d\b""").containsMatchIn(lower)
        val isCodePhrase = lower.contains("verification code") ||
            lower.contains("one-time password") ||
            lower.contains("one time password") ||
            lower.contains("security code") ||
            lower.contains("otp") ||
            clean.contains("ओटीपी") ||
            clean.contains("वेरिफिकेशन कोड")
        val looksLikeReadout = VERIFICATION_READOUT_REGEX.containsMatchIn(clean) ||
            (isCodePhrase && hasCodeDigits && !VERIFICATION_ASK_GUARD_REGEX.containsMatchIn(clean))

        return SensitiveCallMatch(
            kind = if (looksLikeReadout) SensitiveCallKind.VERIFICATION_CODE_READOUT else SensitiveCallKind.OTP_OR_SECRET_REQUEST,
            keyword = matchedKeyword
        )
    }
}
