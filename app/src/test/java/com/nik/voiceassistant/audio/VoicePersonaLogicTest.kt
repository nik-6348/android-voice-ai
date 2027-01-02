package com.nik.voiceassistant.audio

import com.nik.voiceassistant.data.whatsapp.WhatsAppMatcherType
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyMode
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyRule
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePersonaLogicTest {

    @Test
    fun resolveGender_detectsFolaAndZephyrAsFemaleAndPuckAsMale() {
        assertEquals(VoicePersonaLogic.VoiceGender.FEMALE, VoicePersonaLogic.resolveGender("Fola"))
        assertEquals(VoicePersonaLogic.VoiceGender.FEMALE, VoicePersonaLogic.resolveGender("Aoede"))
        assertEquals(VoicePersonaLogic.VoiceGender.FEMALE, VoicePersonaLogic.resolveGender("Zephyr"))
        assertEquals(VoicePersonaLogic.VoiceGender.MALE, VoicePersonaLogic.resolveGender("Puck"))
        assertEquals(VoicePersonaLogic.VoiceGender.MALE, VoicePersonaLogic.resolveGender("Charon"))
    }

    @Test
    fun resolveGender_honorsMetadataAndManualOverride() {
        assertEquals(
            VoicePersonaLogic.VoiceGender.FEMALE,
            VoicePersonaLogic.resolveGender("CustomVoice123", voiceMeta = "Female • Indian")
        )
        assertEquals(
            VoicePersonaLogic.VoiceGender.MALE,
            VoicePersonaLogic.resolveGender("Fola", override = VoicePersonaLogic.GenderOverride.MALE)
        )
    }

    @Test
    fun callAndWhatsAppPrompts_useFeminineHinglishAndSkipOldAssistantPhrase() {
        val clause = VoicePersonaLogic.buildModernCallIdentityClause(
            assistantName = "Shiv",
            ownerName = "Nikhil",
            callerLabel = "Rahul",
            numberPart = "",
            isIncoming = true,
            isAutonomousOutgoing = false,
            gender = VoicePersonaLogic.VoiceGender.FEMALE
        )
        assertTrue(clause.contains("bol rahi hoon"))
        assertTrue(clause.contains("FEMALE VOICE ACTIVE"))
        assertTrue(clause.contains("20-year-old young Indian"))
        assertTrue(clause.contains("LANGUAGE MIRRORING (STRICT)"))
        assertTrue(clause.contains("pure English"))
        assertTrue(clause.contains("Ohh"))
        assertTrue(clause.contains("Uh-huh"))
        assertTrue(clause.contains("Haan ji"))
        assertTrue(clause.contains("Sorry, ek baar phir se bata sakte hain?"))

        val farewell = VoicePersonaLogic.callWrapUpFarewellExamples("Nikhil", VoicePersonaLogic.VoiceGender.FEMALE)
        assertTrue(farewell.contains("bata dungi"))
        assertTrue(farewell.contains("rakhti hoon"))
        assertFalse(farewell.contains("bata dunga"))

        val rule = WhatsAppReplyRule(
            title = "Personal",
            matcherType = WhatsAppMatcherType.ALL_PERSONAL,
            replyMode = WhatsAppReplyMode.AUTO_SEND,
            languageKey = "hinglish",
            customInstruction = "Reply naturally"
        )
        val waPrompt = WhatsAppRuleLogic.buildReplyPrompt(
            rule = rule,
            ownerName = "Nikhil",
            assistantName = "Shiv",
            chatTitle = "Rahul",
            senderName = "Rahul",
            isGroup = false,
            recentTurns = emptyList(),
            latestMessage = "Hello",
            voiceGender = VoicePersonaLogic.VoiceGender.FEMALE
        )
        assertTrue(waPrompt.contains("kar rahi hoon"))
        assertFalse(waPrompt.contains("assistant to"))

        val whisper = VoicePersonaLogic.buildWhisperDirectivePrompt(
            assistantName = "Shiv",
            ownerName = "Nikhil",
            gender = VoicePersonaLogic.VoiceGender.FEMALE,
            instruction = "isko bolo main kal 5 baje aaunga"
        )
        assertTrue(whisper.contains("NEVER repeat or quote these words verbatim"))
        assertTrue(whisper.contains("translate first-person"))
        assertTrue(whisper.contains("Nikhil"))

        val dateCtx = VoicePersonaLogic.formatCurrentDateTimeContext(
            nowMs = 1_798_900_000_000L,
            timeZone = java.util.TimeZone.getTimeZone("Asia/Kolkata")
        )
        assertTrue(dateCtx.startsWith("CURRENT LOCAL DATE & TIME:"))
        assertTrue(dateCtx.contains("2027"))
    }
}
