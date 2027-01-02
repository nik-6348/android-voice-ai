package com.nik.voiceassistant.service

import com.nik.voiceassistant.data.call.CallActionItem
import com.nik.voiceassistant.data.call.CallSummaryMeta
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchUpLogicTest {

    @Test
    fun `groupWhatsAppThreads groups messages per contact, detects attention, and counts unreviewed`() {
        val logs = listOf(
            WhatsAppReplyLog(
                id = "1",
                chatTitle = "Sanjog",
                sender = "Sanjog",
                isGroup = false,
                incomingPreview = "Bhai kal urgent meeting kitne baje hai?",
                replyPreview = "Nikhil abhi busy hain, main check karke batati hoon",
                ruleTitle = "Personal",
                status = "Sent",
                timestampMs = 2_000L
            ),
            WhatsAppReplyLog(
                id = "2",
                chatTitle = "Sanjog",
                sender = "Sanjog",
                isGroup = false,
                incomingPreview = "Hii",
                replyPreview = "Haanji batao",
                ruleTitle = "Personal",
                status = "Sent",
                timestampMs = 900L
            ),
            WhatsAppReplyLog(
                id = "3",
                chatTitle = "Mom",
                sender = "Mom",
                isGroup = false,
                incomingPreview = "Khaana kha liya?",
                replyPreview = "Haan abhi kaam kar rahe hain",
                ruleTitle = "Family",
                status = "Sent",
                timestampMs = 1_500L
            )
        )

        val threads = CatchUpLogic.groupWhatsAppThreads(logs, lastReviewedAtMs = 1_000L)
        assertEquals(2, threads.size)

        val sanjog = threads.first { it.chatTitle == "Sanjog" }
        assertEquals(2, sanjog.totalTurns)
        assertEquals(1, sanjog.unreviewedCount)
        assertTrue(sanjog.needsAttention)
        assertEquals(900L, sanjog.turns.first().timestampMs)
        assertEquals(2_000L, sanjog.turns.last().timestampMs)

        val mom = threads.first { it.chatTitle == "Mom" }
        assertEquals(1, mom.totalTurns)
        assertEquals(1, mom.unreviewedCount)
        assertFalse(mom.needsAttention)
    }

    @Test
    fun `buildSnapshot summarizes unreviewed calls, whatsapp, tasks, and spoken digest`() {
        val calls = listOf(
            CallSummaryMeta(
                id = "c1",
                callerLabel = "Rahul Client",
                callerNumber = "+919876543210",
                endedAt = 5_000L,
                durationSec = 42,
                category = "Work",
                summarySnippet = "Asked for voice agent quote and 5 PM callback",
                openActionCount = 1,
                totalActionCount = 1
            )
        )
        val openTasks = CatchUpLogic.collectOpenCallTasks(calls) {
            listOf(
                CallActionItem(id = "a1", text = "Call back Rahul Client at 5 PM", done = false),
                CallActionItem(id = "a2", text = "Already done", done = true)
            )
        }
        val waLogs = listOf(
            WhatsAppReplyLog(
                id = "w1",
                chatTitle = "Sanjog",
                sender = "Sanjog",
                isGroup = false,
                incomingPreview = "Call me back please",
                replyPreview = "Nikhil aapko call karenge",
                ruleTitle = "Personal",
                status = "Sent",
                timestampMs = 6_000L
            )
        )
        val reminders = listOf(
            CatchUpReminder(
                id = "r1",
                title = "Send invoice",
                detail = "Rahul Client",
                triggerAtMs = 4_000L,
                done = false
            )
        )

        val snap = CatchUpLogic.buildSnapshot(
            callsMeta = calls,
            waLogs = waLogs,
            openTasks = openTasks,
            reminders = reminders,
            lastReviewedAtMs = 1_000L,
            nowMs = 7_000L
        )

        assertEquals(1, snap.unreviewedCalls.size)
        assertEquals(1, snap.unreviewedWaThreads.size)
        assertEquals(1, snap.openCallTasks.size)
        assertEquals(1, snap.activeReminders.size)
        assertEquals(3, snap.attentionCount) // 1 call w/ action + 1 urgent WA + 1 due reminder
        assertTrue(snap.headline.contains("Rahul Client"))
        assertTrue(snap.headline.contains("Sanjog"))

        val spoken = CatchUpLogic.formatSpokenDigest(snap)
        assertTrue(spoken.contains("Rahul Client"))
        assertTrue(spoken.contains("Call back Rahul Client at 5 PM"))
        assertTrue(spoken.contains("Send invoice"))
    }

    @Test
    fun `extractFallbackWhatsAppTasks creates open whatsapp action items and skips completed ones`() {
        val tasks = CatchUpLogic.extractFallbackWhatsAppTasks(
            chatKey = "com.whatsapp:rohit",
            chatTitle = "Rohit",
            text = "Bhai wo invoice PDF bhej do aur 6 baje call karna",
            nowMs = 10_000L
        )
        assertTrue(tasks.size >= 2)
        assertTrue(tasks.any { it.text.contains("Call back Rohit") })
        assertTrue(tasks.any { it.text.contains("Send / share") })

        val withOneDone = tasks.mapIndexed { idx, t -> if (idx == 0) t.copy(done = true) else t }
        val openRefs = CatchUpLogic.collectOpenWhatsAppTasks(withOneDone)
        assertEquals(tasks.size - 1, openRefs.size)
        assertTrue(openRefs.all { it.source == "whatsapp" && it.callerLabel == "Rohit" })
    }
}
