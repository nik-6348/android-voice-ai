package com.nik.voiceassistant.telecom

import com.nik.voiceassistant.data.call.CallSummaryMeta
import com.nik.voiceassistant.data.call.IncomingCallRule
import com.nik.voiceassistant.data.call.IncomingMatcherType
import com.nik.voiceassistant.data.context.CalendarContextProvider
import com.nik.voiceassistant.data.dialer.DialerContact
import com.nik.voiceassistant.data.dialer.RecentCallLogEntry
import com.nik.voiceassistant.data.dialer.T9DialerLogic
import com.nik.voiceassistant.data.dialer.TimelineEvent
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class T9DialerAndScreeningTest {

    @Test
    fun contactCallerId_normalizesIndiaFormatsAndRejectsNumericPlaceholders() {
        assertTrue(T9DialerLogic.isNumericLabel(null, "+919876543210"))
        assertTrue(T9DialerLogic.isNumericLabel("Unknown", "+919876543210"))
        assertTrue(T9DialerLogic.isNumericLabel("+91 98765-43210", "09876543210"))
        assertTrue(!T9DialerLogic.isNumericLabel("Rahul Sharma", "+919876543210"))

        val variants = T9DialerLogic.buildPhoneLookupCandidates("09876543210")
        assertTrue(variants.contains("09876543210"))
        assertTrue(variants.contains("9876543210"))
        assertTrue(variants.contains("+919876543210"))
    }

    @Test
    fun t9Matching_findsNameAndNumberInRankedOrder() {
        val contacts = listOf(
            DialerContact("1", "Rahul Sharma", "+91 9876543210", "919876543210", T9DialerLogic.toT9Digits("Rahul Sharma")),
            DialerContact("2", "Nikhil Gupta", "+91 9911223344", "919911223344", T9DialerLogic.toT9Digits("Nikhil Gupta")),
            DialerContact("3", "Mom", "+91 9811100000", "919811100000", T9DialerLogic.toT9Digits("Mom"))
        )

        // "645" -> MNO(6), GHI(4), JKL(5) -> matches "Nikhil" (645445...)
        val nikhilHits = T9DialerLogic.matchContacts(contacts, "645")
        assertEquals(listOf("Nikhil Gupta"), nikhilHits.map { it.name })

        // "666" -> MOM
        val momHits = T9DialerLogic.matchContacts(contacts, "666")
        assertEquals(listOf("Mom"), momHits.map { it.name })

        // Multi-word and formatted phone searches
        val fullNameHits = T9DialerLogic.matchContacts(
            listOf(DialerContact("4", "Rahul Kumar Sharma", "+91 98765 43210", "919876543210", T9DialerLogic.toT9Digits("Rahul Kumar Sharma"))),
            "rahul sharma"
        )
        assertEquals(listOf("Rahul Kumar Sharma"), fullNameHits.map { it.name })

        val formattedPhoneHits = T9DialerLogic.matchContacts(contacts, "98765 43210")
        assertEquals(listOf("Rahul Sharma"), formattedPhoneHits.map { it.name })
    }

    @Test
    fun unifiedTimeline_mergesAndSortsCallsAndWhatsAppByTime() {
        val calls = listOf(
            CallSummaryMeta(id = "c1", callerLabel = "Rahul", callerNumber = "+919876543210", endedAt = 2000L, summarySnippet = "Asked for invoice"),
            CallSummaryMeta(id = "c2", callerLabel = "Other", callerNumber = "+910000000000", endedAt = 5000L)
        )
        val wa = listOf(
            WhatsAppReplyLog(chatTitle = "Rahul", sender = "Rahul", isGroup = false, incomingPreview = "Hi", replyPreview = "Hello!", ruleTitle = "Client", status = "Sent", timestampMs = 4000L),
            WhatsAppReplyLog(chatTitle = "Random", sender = "Random", isGroup = false, incomingPreview = "Yo", replyPreview = "Hey", ruleTitle = "All", status = "Sent", timestampMs = 9000L)
        )

        val timeline = T9DialerLogic.buildUnifiedTimeline("Rahul", "9876543210", calls, wa, emptyList())
        assertEquals(2, timeline.size)
        assertTrue(timeline[0] is TimelineEvent.WhatsAppEvent)
        assertTrue(timeline[1] is TimelineEvent.CallSummaryEvent)
    }

    @Test
    fun callScreening_protectsExcludedVipAndBlocksTelemarketer() {
        val vip = CallScreeningLogic.evaluate(
            callerNumber = "1401234567",
            contactKnown = false,
            excluded = true,
            awayMode = true,
            silenceUnknownOnAway = true,
            blockSpamPrefixes = true,
            matchedRule = null
        )
        assertEquals(CallScreeningLogic.Action.ALLOW_RING, vip.action)

        val spam = CallScreeningLogic.evaluate(
            callerNumber = "+911409988776",
            contactKnown = false,
            excluded = false,
            awayMode = false,
            silenceUnknownOnAway = false,
            blockSpamPrefixes = true,
            matchedRule = null
        )
        assertEquals(CallScreeningLogic.Action.DISALLOW_AND_REJECT, spam.action)

        val awayUnknown = CallScreeningLogic.evaluate(
            callerNumber = "+919876500001",
            contactKnown = false,
            excluded = false,
            awayMode = true,
            silenceUnknownOnAway = true,
            blockSpamPrefixes = true,
            matchedRule = IncomingCallRule(
                title = "Unknown",
                matcherType = IncomingMatcherType.UNKNOWN_ONLY,
                autoAnswer = true,
                customInstruction = "Screen polite"
            )
        )
        assertEquals(CallScreeningLogic.Action.SILENCE_RING, awayUnknown.action)
    }

    @Test
    fun calendarFormatter_formatsOngoingAndUpcomingSafely() {
        val now = 1_700_000_000_000L
        val ongoing = CalendarContextProvider.AvailabilitySnapshot(
            hasPermission = true,
            activeEvent = CalendarContextProvider.CalendarEventSummary("Board Sync", now - 60_000L, now + 15 * 60_000L, true)
        )
        val txt = CalendarContextProvider.formatPromptContext(ongoing, now)
        assertTrue(txt.contains("Board Sync"))
        assertTrue(txt.contains("LIVE CALENDAR STATUS"))
    }

    @Test
    fun groupRecentCalls_collapsesConsecutiveSameNumberCalls() {
        val now = 1_700_000_000_000L
        val logs = listOf(
            RecentCallLogEntry("1", "Rahul", "+919876543210", 3, now - 1_000L, 0),
            RecentCallLogEntry("2", "Rahul", "9876543210", 3, now - 5_000L, 0),
            RecentCallLogEntry("3", "Mom", "+919811100000", 1, now - 10_000L, 42)
        )
        val grouped = T9DialerLogic.groupRecentCalls(logs, nowMs = now)
        assertEquals(2, grouped.size)
        assertEquals(2, grouped[0].count)
        assertEquals("Rahul", grouped[0].latest.displayName)
        assertEquals(1, grouped[1].count)
        assertEquals("Today", grouped[0].dateBucket)
    }
}
