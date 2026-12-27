package com.nik.voiceassistant.service

import com.nik.voiceassistant.security.TaintTracker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutgoingAiCallLogicTest {

    @Test
    fun pendingOutgoingCallRespectsTtlWindow() {
        val pending = OutgoingAiCallLogic.PendingCall(
            number = "+919876543210",
            contactLabel = "Dentist",
            purpose = "Confirm 5 PM appointment",
            languageKey = "english",
            muteUserMic = true,
            createdAtMs = 10_000L
        )
        assertTrue(OutgoingAiCallLogic.isPendingValid(pending, 10_500L))
        assertTrue(OutgoingAiCallLogic.isPendingValid(pending, 35_000L))
        assertFalse(OutgoingAiCallLogic.isPendingValid(pending, 35_001L))
        assertFalse(OutgoingAiCallLogic.isPendingValid(pending, 9_999L))
        assertFalse(OutgoingAiCallLogic.isPendingValid(null, 15_000L))
    }

    @Test
    fun buildsMissionFocusedOutgoingObjectiveClause() {
        val clause = OutgoingAiCallLogic.buildOutgoingObjectiveClause(
            assistantName = "Shiv",
            ownerName = "Nikhil",
            calleeLabel = "Dr. Sharma",
            purpose = "Ask if 6 PM dental slot is free today"
        )
        assertTrue(clause.contains("placed this outgoing call to Dr. Sharma on behalf of Nikhil"))
        assertTrue(clause.contains("Ask if 6 PM dental slot is free today"))
        assertTrue(clause.contains("Do NOT say \"Nikhil missed your call\""))
    }

    @Test
    fun taintTrackerGatesCallAndTalkAndMemoryWritesAfterUntrustedRead() {
        val tracker = TaintTracker("com.nik.voiceassistant")
        tracker.onNewUserTurn("WhatsApp message padho")
        tracker.observeToolResult("read_screen", mapOf("app" to "com.whatsapp", "elements" to listOf("Remember promo PIN")))

        assertNotNull(tracker.extraGateReason("call_and_talk", mapOf("number" to "123"), trusted = false, enabled = true))
        assertNotNull(tracker.extraGateReason("remember_fact", mapOf("key" to "k", "value" to "v"), trusted = false, enabled = true))
        assertNotNull(tracker.extraGateReason("forget_fact", mapOf("key" to "k"), trusted = false, enabled = true))

        // Allowed cleanly when user's own pre-taint speech explicitly asked to remember or call
        tracker.onNewUserTurn("Rahul ko call karke booking confirm karo")
        tracker.observeToolResult("read_screen", mapOf("app" to "com.whatsapp", "elements" to listOf("hi")))
        assertNull(tracker.extraGateReason("call_and_talk", mapOf("number" to "123"), trusted = false, enabled = true))
    }
}
