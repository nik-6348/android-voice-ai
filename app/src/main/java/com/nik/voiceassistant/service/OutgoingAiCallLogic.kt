package com.nik.voiceassistant.service

/**
 * Pure Kotlin helpers for validating pending autonomous outgoing AI calls and generating
 * the outgoing-call objective prompt without touching incoming call handoff behavior.
 */
object OutgoingAiCallLogic {

    const val PENDING_TTL_MS = 25_000L

    data class PendingCall(
        val number: String,
        val contactLabel: String,
        val purpose: String,
        val languageKey: String,
        val muteUserMic: Boolean,
        val createdAtMs: Long
    )

    fun isPendingValid(pending: PendingCall?, nowMs: Long): Boolean {
        if (pending == null) return false
        val age = nowMs - pending.createdAtMs
        return age in 0L..PENDING_TTL_MS
    }

    fun normalizePurpose(raw: String?): String =
        raw?.trim()?.replace(Regex("""\s+"""), " ")?.take(320).orEmpty()

    fun buildOutgoingObjectiveClause(
        assistantName: String,
        ownerName: String,
        calleeLabel: String,
        purpose: String
    ): String {
        val cleanOwner = ownerName.trim().ifBlank { "Nikhil" }
        val cleanPurpose = normalizePurpose(purpose)
        return buildString {
            append("OUTGOING CALL PURPOSE: You ($assistantName) placed this outgoing call to $calleeLabel on behalf of $cleanOwner.")
            if (cleanPurpose.isNotEmpty()) {
                append(" Your clear mission on this call: \"$cleanPurpose\".")
            }
            append(" Do NOT say \"$cleanOwner missed your call\" or treat this as an incoming call.")
            append(" Once the person answers and responds to your hello, introduce yourself briefly as $assistantName, $cleanOwner's AI assistant, clearly accomplish the mission above, confirm any answer/time/detail accurately, and wrap up politely with a clear goodbye when done.")
        }
    }
}
