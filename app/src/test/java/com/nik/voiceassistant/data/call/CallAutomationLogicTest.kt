package com.nik.voiceassistant.data.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class CallAutomationLogicTest {

    private fun timeAt(year: Int, month1Based: Int, day: Int, hour: Int, minute: Int): Long =
        CallAutomationLogic.computeOneShotTriggerMs(year, month1Based, day, hour, minute)

    @Test
    fun `specific caller rule beats unknown and all rules regardless of list order`() {
        val allRule = IncomingCallRule(
            id = "all",
            title = "General Busy",
            matcherType = IncomingMatcherType.ALL,
            customInstruction = "Tell them Nikhil is busy",
            createdAtMs = 300L
        )
        val contactsRule = IncomingCallRule(
            id = "contacts",
            title = "Contacts",
            matcherType = IncomingMatcherType.CONTACTS_ONLY,
            customInstruction = "Say I'll call back soon",
            createdAtMs = 400L
        )
        val momRule = IncomingCallRule(
            id = "mom",
            title = "Mom VIP",
            matcherType = IncomingMatcherType.NUMBER_OR_NAME,
            contactFilter = "+919876543210",
            contactLabel = "Mom",
            customInstruction = "Tell Mom I'm driving safely and will call in 15 mins",
            createdAtMs = 100L
        )

        val now = timeAt(2026, 12, 28, 14, 0)
        val matched = CallAutomationLogic.matchBestIncomingRule(
            rules = listOf(allRule, contactsRule, momRule),
            number = "09876543210",
            contactName = "Mom",
            nowMs = now
        )
        assertNotNull(matched)
        assertEquals("mom", matched?.id)
    }

    @Test
    fun `unknown rule matches unsaved numbers and skips saved contacts`() {
        val unknownRule = IncomingCallRule(
            id = "unk",
            title = "Unknown Filter",
            matcherType = IncomingMatcherType.UNKNOWN_ONLY,
            customInstruction = "Ask purpose and name before disturbing Nikhil"
        )
        val now = timeAt(2026, 12, 28, 11, 0)

        assertEquals(
            "unk",
            CallAutomationLogic.matchBestIncomingRule(listOf(unknownRule), "+911122334455", null, now)?.id
        )
        assertNull(
            CallAutomationLogic.matchBestIncomingRule(listOf(unknownRule), "+911122334455", "Rahul", now)
        )
    }

    @Test
    fun `overnight time window matches late night and early morning cleanly`() {
        val nightRule = IncomingCallRule(
            id = "night",
            title = "Night Mode",
            matcherType = IncomingMatcherType.ALL,
            startHour = 23,
            startMinute = 0,
            endHour = 7,
            endMinute = 0,
            customInstruction = "Say Nikhil is sleeping"
        )

        assertNotNull(
            CallAutomationLogic.matchBestIncomingRule(
                listOf(nightRule),
                "+919999999999",
                null,
                timeAt(2026, 12, 28, 23, 30)
            )
        )
        assertNotNull(
            CallAutomationLogic.matchBestIncomingRule(
                listOf(nightRule),
                "+919999999999",
                null,
                timeAt(2026, 12, 29, 6, 45)
            )
        )
        assertNull(
            CallAutomationLogic.matchBestIncomingRule(
                listOf(nightRule),
                "+919999999999",
                null,
                timeAt(2026, 12, 28, 15, 0)
            )
        )
    }

    @Test
    fun `disabled rule never matches even when caller and time match`() {
        val disabled = IncomingCallRule(
            id = "off",
            title = "Off Rule",
            enabled = false,
            matcherType = IncomingMatcherType.ALL,
            customInstruction = "Disabled"
        )
        assertNull(
            CallAutomationLogic.matchBestIncomingRule(
                listOf(disabled),
                "+919876543210",
                "Test",
                timeAt(2026, 12, 28, 12, 0)
            )
        )
    }

    @Test
    fun `nextRepeatOccurrenceMs advances to next matching weekday when today passed`() {
        // 2026-12-28 is a Monday (Calendar.MONDAY = 2)
        val mondayEvening = timeAt(2026, 12, 28, 18, 0)
        val nextMs = CallAutomationLogic.nextRepeatOccurrenceMs(
            hour = 9,
            minute = 30,
            repeatDays = setOf(Calendar.MONDAY, Calendar.WEDNESDAY),
            afterMs = mondayEvening
        )
        val cal = Calendar.getInstance().apply { timeInMillis = nextMs }
        assertEquals(Calendar.WEDNESDAY, cal.get(Calendar.DAY_OF_WEEK))
        assertEquals(30, cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, cal.get(Calendar.MINUTE))
        assertTrue(nextMs > mondayEvening)
    }

    @Test
    fun `buildIncomingRulePromptClause wraps custom instruction and ignores blank`() {
        val rule = IncomingCallRule(
            title = "Delivery Rule",
            customInstruction = "Leave parcel with security guard"
        )
        val clause = CallAutomationLogic.buildIncomingRulePromptClause(rule)
        assertTrue(clause.contains("Delivery Rule"))
        assertTrue(clause.contains("Leave parcel with security guard"))

        val blankRule = rule.copy(customInstruction = "   ")
        assertFalse(CallAutomationLogic.buildIncomingRulePromptClause(blankRule).isNotBlank())
    }

    @Test
    fun `shouldAutoAnswerIncoming never auto-answers when excluded or rule forbids`() {
        val ruleNoAuto = IncomingCallRule(title = "Manual Rule", autoAnswer = false, customInstruction = "Hi")
        val ruleAuto = IncomingCallRule(title = "Auto Rule", autoAnswer = true, customInstruction = "Hi")

        // Excluded always wins even if awayMode or auto rule matches
        assertFalse(CallAutomationLogic.shouldAutoAnswerIncoming(excluded = true, awayMode = true, matchedRule = ruleAuto))
        // Rule with autoAnswer=false suppresses auto-answer even when awayMode is true
        assertFalse(CallAutomationLogic.shouldAutoAnswerIncoming(excluded = false, awayMode = true, matchedRule = ruleNoAuto))
        // Default off: awayMode false and no rule -> false
        assertFalse(CallAutomationLogic.shouldAutoAnswerIncoming(excluded = false, awayMode = false, matchedRule = null))
        // Rule with autoAnswer=true enables auto-answer
        assertTrue(CallAutomationLogic.shouldAutoAnswerIncoming(excluded = false, awayMode = false, matchedRule = ruleAuto))
    }

    @Test
    fun `shouldTreatCallAsVoip never misclassifies active cellular call during MODE_IN_COMMUNICATION`() {
        // Telephony OFFHOOK(2) or RINGING(1) with MODE_IN_COMMUNICATION(3) and no VoIP notif -> NOT VoIP
        assertFalse(CallAutomationLogic.shouldTreatCallAsVoip(hasExplicitVoipNotification = false, telephonyCallState = 2, audioMode = 3))
        assertFalse(CallAutomationLogic.shouldTreatCallAsVoip(hasExplicitVoipNotification = false, telephonyCallState = 1, audioMode = 3))
        // Telephony IDLE(0) + MODE_IN_COMMUNICATION(3) -> VoIP
        assertTrue(CallAutomationLogic.shouldTreatCallAsVoip(hasExplicitVoipNotification = false, telephonyCallState = 0, audioMode = 3))
        // Explicit WhatsApp notification always VoIP
        assertTrue(CallAutomationLogic.shouldTreatCallAsVoip(hasExplicitVoipNotification = true, telephonyCallState = 2, audioMode = 2))
    }

    @Test
    fun `shouldMutePhysicalMic unmutes when direct downlink unavailable or call paused`() {
        assertTrue(CallAutomationLogic.shouldMutePhysicalMic(muteUserMicPref = true, callHandoffPaused = false, directDownlinkActive = true))
        assertFalse(CallAutomationLogic.shouldMutePhysicalMic(muteUserMicPref = true, callHandoffPaused = false, directDownlinkActive = false))
        assertFalse(CallAutomationLogic.shouldMutePhysicalMic(muteUserMicPref = true, callHandoffPaused = true, directDownlinkActive = true))
    }

    @Test
    fun `multi-contact rule matches any attached number or name and formats summary`() {
        val familyRule = IncomingCallRule(
            id = "fam",
            title = "Family Rule",
            matcherType = IncomingMatcherType.NUMBER_OR_NAME,
            contactTargets = listOf(
                CallContactTarget(name = "Mom", number = "+91 98765 00001"),
                CallContactTarget(name = "Dad", number = "+91 98765 00002"),
                CallContactTarget(name = "Brother", number = "+91 98765 00003")
            ),
            customInstruction = "Tell them I am in office and will call back at 7 PM"
        )
        val now = timeAt(2026, 12, 29, 15, 0)

        assertEquals("fam", CallAutomationLogic.matchBestIncomingRule(listOf(familyRule), "+91 98765 00002", null, now)?.id)
        assertEquals("fam", CallAutomationLogic.matchBestIncomingRule(listOf(familyRule), null, "Brother", now)?.id)
        assertNull(CallAutomationLogic.matchBestIncomingRule(listOf(familyRule), "+911111122222", "Stranger", now))
        assertEquals("Mom +2 more", CallAutomationLogic.describeRuleMatcher(familyRule))
    }

    @Test
    fun `auto disconnect matches Devanagari, female Hinglish, and English farewells with negative guard`() {
        assertTrue(CallAutomationLogic.shouldDisconnectOnAssistantText("ठीक है, मैं कॉल रखती हूँ, बाय!", callerSignaledBye = false, callWrapUpTriggered = false))
        assertTrue(CallAutomationLogic.shouldDisconnectOnAssistantText("Theek hai, main yeh message Nikhil ko de dungi. Ab rakhti hoon!", callerSignaledBye = false, callWrapUpTriggered = false))
        assertTrue(CallAutomationLogic.shouldDisconnectOnAssistantText("Chaliye main call rakh rahi hoon, take care!", callerSignaledBye = false, callWrapUpTriggered = false))
        assertTrue(CallAutomationLogic.shouldDisconnectOnAssistantText("Okay, bye!", callerSignaledBye = false, callWrapUpTriggered = false))
        // Negative phrases must NOT disconnect
        assertFalse(CallAutomationLogic.shouldDisconnectOnAssistantText("Ek second rukiye, call mat rakhna.", callerSignaledBye = false, callWrapUpTriggered = false))
        assertFalse(CallAutomationLogic.shouldDisconnectOnAssistantText("कॉल मत रखिए, मैं पूछ रही हूँ", callerSignaledBye = true, callWrapUpTriggered = false))
        // Caller farewell in Devanagari + Hinglish
        assertTrue(CallAutomationLogic.isCallerFarewell("ठीक है रख रहा हूँ बाय"))
        assertTrue(CallAutomationLogic.isCallerFarewell("ok theek hai baad mein baat karte hain"))
    }

    @Test
    fun `raw whisper PCM boost and adaptive VAD handle quiet unprocessed call mic levels`() {
        // Quiet raw speech peaking at 300 (typical UNPROCESSED/HOTWORD raw ADC)
        val quiet = ByteArray(4) { idx ->
            when (idx) {
                0 -> (300 and 0xFF).toByte()
                1 -> ((300 shr 8) and 0xFF).toByte()
                2 -> ((-150) and 0xFF).toByte()
                else -> (((-150) shr 8) and 0xFF).toByte()
            }
        }
        val (boosted, peak) = CallAutomationLogic.normalizeRawMicPcmForStt(quiet)
        assertEquals(300, peak)
        val boostedPeak = kotlin.math.abs(((boosted[0].toInt() and 0xFF) or (boosted[1].toInt() shl 8)).toShort().toInt())
        assertTrue(boostedPeak >= 15_000)

        assertTrue(CallAutomationLogic.isAdaptiveSpeechChunk(chunkRmsScaled = 120.0, chunkPeak = 350, baselineRmsScaled = 45.0, baselinePeak = 130))
        assertFalse(CallAutomationLogic.isAdaptiveSpeechChunk(chunkRmsScaled = 30.0, chunkPeak = 90, baselineRmsScaled = 45.0, baselinePeak = 130))
    }

    @Test
    fun `classifySensitiveCallCue distinguishes verification code readout from OTP asks`() {
        val readoutEn = CallAutomationLogic.classifySensitiveCallCue("Your verification code is 492011")
        assertNotNull(readoutEn)
        assertEquals(CallAutomationLogic.SensitiveCallKind.VERIFICATION_CODE_READOUT, readoutEn?.kind)

        val readoutHi = CallAutomationLogic.classifySensitiveCallCue("Aapka OTP hai 834921")
        assertNotNull(readoutHi)
        assertEquals(CallAutomationLogic.SensitiveCallKind.VERIFICATION_CODE_READOUT, readoutHi?.kind)

        val askOtp = CallAutomationLogic.classifySensitiveCallCue("Sir apna OTP bata dijiye KYC ke liye")
        assertNotNull(askOtp)
        assertEquals(CallAutomationLogic.SensitiveCallKind.OTP_OR_SECRET_REQUEST, askOtp?.kind)

        val askPin = CallAutomationLogic.classifySensitiveCallCue("Please share your UPI PIN to verify")
        assertNotNull(askPin)
        assertEquals(CallAutomationLogic.SensitiveCallKind.OTP_OR_SECRET_REQUEST, askPin?.kind)

        assertNull(CallAutomationLogic.classifySensitiveCallCue("Hey Nikhil, kal 5 baje milte hain"))
    }
}
