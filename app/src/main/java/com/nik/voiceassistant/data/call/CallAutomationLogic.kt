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
}
