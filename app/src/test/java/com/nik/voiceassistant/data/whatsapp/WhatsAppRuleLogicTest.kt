package com.nik.voiceassistant.data.whatsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class WhatsAppRuleLogicTest {

    private fun timeMs(hour: Int, minute: Int): Long = Calendar.getInstance().apply {
        set(Calendar.YEAR, 2026)
        set(Calendar.MONTH, Calendar.DECEMBER)
        set(Calendar.DAY_OF_MONTH, 30)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun allPersonal_matchesOneToOneAndNeverMatchesGroup() {
        val rule = WhatsAppReplyRule(
            title = "Default Personal",
            matcherType = WhatsAppMatcherType.ALL_PERSONAL,
            customInstruction = "Reply politely that I am busy."
        )

        assertTrue(
            WhatsAppRuleLogic.matchesRule(
                rule = rule,
                chatTitle = "Rahul Sharma",
                senderName = "Rahul Sharma",
                messageText = "Hey bro free?",
                isGroup = false,
                ownerName = "Nikhil",
                assistantName = "Shiv",
                hourOfDay = 12,
                minute = 0
            )
        )
        assertFalse(
            WhatsAppRuleLogic.matchesRule(
                rule = rule,
                chatTitle = "College Friends",
                senderName = "Rahul Sharma",
                messageText = "Hey bro free?",
                isGroup = true,
                ownerName = "Nikhil",
                assistantName = "Shiv",
                hourOfDay = 12,
                minute = 0
            )
        )
    }

    @Test
    fun specificContacts_matchesMultiTargetsByDigitsOrNameAndSkipsGroups() {
        val rule = WhatsAppReplyRule(
            title = "VIP Clients",
            matcherType = WhatsAppMatcherType.SPECIFIC_CONTACTS,
            targets = listOf(
                WhatsAppTarget(name = "Priya Verma", number = "+91 98765 43210"),
                WhatsAppTarget(name = "Amit Patel", number = "9123456789")
            ),
            customInstruction = "Share polite update."
        )

        // Match by name
        assertTrue(
            WhatsAppRuleLogic.matchesRule(
                rule, "Priya Verma", "Priya Verma", "Status?", false, "Nikhil", "Shiv", 11, 0
            )
        )
        // Match by phone digits (with country code formatting)
        assertTrue(
            WhatsAppRuleLogic.matchesRule(
                rule, "+919123456789", "+919123456789", "Hello", false, "Nikhil", "Shiv", 11, 0
            )
        )
        // Never match non-target contact
        assertFalse(
            WhatsAppRuleLogic.matchesRule(
                rule, "Random Person", "Random Person", "Hello", false, "Nikhil", "Shiv", 11, 0
            )
        )
        // Never match inside group even if sender matches
        assertFalse(
            WhatsAppRuleLogic.matchesRule(
                rule, "Project Group", "Priya Verma", "Hello", true, "Nikhil", "Shiv", 11, 0
            )
        )
    }

    @Test
    fun specificGroups_optInAndOnlyWhenMentioned() {
        val rule = WhatsAppReplyRule(
            title = "Dev Team Group",
            matcherType = WhatsAppMatcherType.SPECIFIC_GROUPS,
            targets = listOf(WhatsAppTarget(name = "Dev Team")),
            onlyWhenMentionedInGroup = true,
            customInstruction = "Reply concisely about deployment."
        )

        // Non-matching group
        assertFalse(
            WhatsAppRuleLogic.matchesRule(
                rule, "Family Group", "Mom", "@Nikhil hi", true, "Nikhil", "Shiv", 14, 0
            )
        )
        // Matching group but not mentioned
        assertFalse(
            WhatsAppRuleLogic.matchesRule(
                rule, "Dev Team", "Rohan", "Good morning everyone", true, "Nikhil", "Shiv", 14, 0
            )
        )
        // Matching group with owner name mention
        assertTrue(
            WhatsAppRuleLogic.matchesRule(
                rule, "Dev Team", "Rohan", "Hey Nikhil is build ready?", true, "Nikhil", "Shiv", 14, 0
            )
        )
        // Matching group with assistant name mention
        assertTrue(
            WhatsAppRuleLogic.matchesRule(
                rule, "Dev Team", "Rohan", "Shiv status please", true, "Nikhil", "Shiv", 14, 0
            )
        )
        // Matching group with @ mention
        assertTrue(
            WhatsAppRuleLogic.matchesRule(
                rule, "Dev Team", "Rohan", "@all check this", true, "Nikhil", "Shiv", 14, 0
            )
        )
        // Never match a 1:1 chat
        assertFalse(
            WhatsAppRuleLogic.matchesRule(
                rule, "Dev Team", "Dev Team", "Hey Nikhil", false, "Nikhil", "Shiv", 14, 0
            )
        )
    }

    @Test
    fun matchBestRule_prefersSpecificityThenKeywordThenTimeWindow() {
        val personal = WhatsAppReplyRule(
            id = "personal",
            title = "All Personal",
            matcherType = WhatsAppMatcherType.ALL_PERSONAL,
            customInstruction = "Generic reply",
            createdAtMs = 100L
        )
        val specific = WhatsAppReplyRule(
            id = "specific",
            title = "Rahul Rule",
            matcherType = WhatsAppMatcherType.SPECIFIC_CONTACTS,
            targets = listOf(WhatsAppTarget(name = "Rahul")),
            customInstruction = "Specific reply",
            createdAtMs = 10L
        )
        val specificKeyword = WhatsAppReplyRule(
            id = "specific_kw",
            title = "Rahul Urgent",
            matcherType = WhatsAppMatcherType.SPECIFIC_CONTACTS,
            targets = listOf(WhatsAppTarget(name = "Rahul")),
            keywordContains = "urgent",
            customInstruction = "Urgent reply",
            createdAtMs = 5L
        )
        val groupRule = WhatsAppReplyRule(
            id = "group",
            title = "Office Group",
            matcherType = WhatsAppMatcherType.SPECIFIC_GROUPS,
            targets = listOf(WhatsAppTarget(name = "Office")),
            customInstruction = "Group reply",
            createdAtMs = 1L
        )

        val now = timeMs(15, 0)
        // Specific beats All Personal
        assertEquals(
            "specific",
            WhatsAppRuleLogic.matchBestRule(
                listOf(personal, specific, specificKeyword, groupRule),
                chatTitle = "Rahul",
                senderName = "Rahul",
                messageText = "Kya haal hai?",
                isGroup = false,
                nowMs = now
            )?.id
        )
        // Specific + keyword beats Specific without keyword
        assertEquals(
            "specific_kw",
            WhatsAppRuleLogic.matchBestRule(
                listOf(personal, specific, specificKeyword, groupRule),
                chatTitle = "Rahul",
                senderName = "Rahul",
                messageText = "This is urgent bro",
                isGroup = false,
                nowMs = now
            )?.id
        )
        // Group rule fires only for matching group; personal never fires for groups
        assertEquals(
            "group",
            WhatsAppRuleLogic.matchBestRule(
                listOf(personal, specific, groupRule),
                chatTitle = "Office",
                senderName = "Rahul",
                messageText = "Meeting at 5",
                isGroup = true,
                nowMs = now
            )?.id
        )
        assertNull(
            WhatsAppRuleLogic.matchBestRule(
                listOf(personal, specific, groupRule),
                chatTitle = "Other Group",
                senderName = "Rahul",
                messageText = "Hello",
                isGroup = true,
                nowMs = now
            )
        )
    }

    @Test
    fun isInTimeWindow_handlesNormalAndOvernightRanges() {
        // Normal window 09:00 - 18:00
        assertTrue(WhatsAppRuleLogic.isInTimeWindow(9, 0, 18, 0, 9, 0))
        assertTrue(WhatsAppRuleLogic.isInTimeWindow(9, 0, 18, 0, 13, 30))
        assertTrue(WhatsAppRuleLogic.isInTimeWindow(9, 0, 18, 0, 18, 0))
        assertFalse(WhatsAppRuleLogic.isInTimeWindow(9, 0, 18, 0, 8, 59))
        assertFalse(WhatsAppRuleLogic.isInTimeWindow(9, 0, 18, 0, 18, 1))

        // Overnight window 23:00 - 07:00
        assertTrue(WhatsAppRuleLogic.isInTimeWindow(23, 0, 7, 0, 23, 30))
        assertTrue(WhatsAppRuleLogic.isInTimeWindow(23, 0, 7, 0, 2, 15))
        assertTrue(WhatsAppRuleLogic.isInTimeWindow(23, 0, 7, 0, 7, 0))
        assertFalse(WhatsAppRuleLogic.isInTimeWindow(23, 0, 7, 0, 12, 0))
        assertFalse(WhatsAppRuleLogic.isInTimeWindow(23, 0, 7, 0, 22, 59))

        // Always when null
        assertTrue(WhatsAppRuleLogic.isInTimeWindow(null, null, null, null, 3, 0))
    }

    @Test
    fun shouldSkipMessageText_filtersSensitiveMediaAndEmpty() {
        assertEquals("empty", WhatsAppRuleLogic.shouldSkipMessageText("   "))
        assertEquals("reaction_or_symbol", WhatsAppRuleLogic.shouldSkipMessageText("👍"))
        assertEquals("media_or_system", WhatsAppRuleLogic.shouldSkipMessageText("Photo"))
        assertEquals("media_or_system", WhatsAppRuleLogic.shouldSkipMessageText("Voice message"))
        assertEquals("media_or_system", WhatsAppRuleLogic.shouldSkipMessageText("This message was deleted"))
        assertEquals("sensitive_otp_or_bank", WhatsAppRuleLogic.shouldSkipMessageText("Your OTP is 492011"))
        assertEquals("sensitive_otp_or_bank", WhatsAppRuleLogic.shouldSkipMessageText("Share your UPI pin"))
        assertNull(WhatsAppRuleLogic.shouldSkipMessageText("Bhai kal milte hain?"))
        assertNull(WhatsAppRuleLogic.shouldSkipMessageText("5"))
    }

    @Test
    fun isCooldownElapsed_zeroAllowsEveryMessageAndPositiveEnforcesDelay() {
        val now = 100_000L
        assertTrue(WhatsAppRuleLogic.isCooldownElapsed(lastRepliedAtMs = 99_900L, cooldownSeconds = 0, nowMs = now))
        assertTrue(WhatsAppRuleLogic.isCooldownElapsed(lastRepliedAtMs = 0L, cooldownSeconds = 30, nowMs = now))
        assertFalse(WhatsAppRuleLogic.isCooldownElapsed(lastRepliedAtMs = 80_000L, cooldownSeconds = 30, nowMs = now))
        assertTrue(WhatsAppRuleLogic.isCooldownElapsed(lastRepliedAtMs = 70_000L, cooldownSeconds = 30, nowMs = now))
    }

    @Test
    fun isSelfEchoAndFingerprint_dedupExactButAllowFollowUps() {
        val sent = listOf("Sure, I'll check in 5 mins.")
        assertTrue(WhatsAppRuleLogic.isSelfEcho("sure, i'll check in 5 mins.", sent))
        assertFalse(WhatsAppRuleLogic.isSelfEcho("Okay thanks!", sent))

        val fp1 = WhatsAppRuleLogic.buildMessageFingerprint("rahul", "Rahul", "Hi")
        val fp1Dup = WhatsAppRuleLogic.buildMessageFingerprint("rahul", "rahul", " Hi ")
        val fp2 = WhatsAppRuleLogic.buildMessageFingerprint("rahul", "Rahul", "Are you free tomorrow?")
        assertEquals(fp1, fp1Dup)
        assertNotEquals(fp1, fp2)
    }

    @Test
    fun buildReplyPrompt_includesCustomInstructionHistoryAndSafetyGuardrails() {
        val rule = WhatsAppReplyRule(
            title = "Client Mode",
            languageKey = "hinglish",
            customInstruction = "Tell them demo call is at 6 PM."
        )
        val prompt = WhatsAppRuleLogic.buildReplyPrompt(
            rule = rule,
            ownerName = "Nikhil",
            assistantName = "Shiv",
            chatTitle = "Amit",
            senderName = "Amit",
            isGroup = false,
            recentTurns = listOf("Amit" to "Hi bro", "Shiv" to "Hi Amit!"),
            latestMessage = "Kab call karein?"
        )
        assertTrue(prompt.contains("Tell them demo call is at 6 PM."))
        assertTrue(prompt.contains("Hinglish"))
        assertTrue(prompt.contains("Hi Amit!"))
        assertTrue(prompt.contains("Kab call karein?"))
        assertNotNull(prompt)
    }

    @Test
    fun normalizeGatewayChatUrl_handlesBaseV1AndFullUrls() {
        assertEquals("https://ai.nik6348.in/v1/chat/completions", WhatsAppRuleLogic.normalizeGatewayChatUrl(null))
        assertEquals("https://ai.nik6348.in/v1/chat/completions", WhatsAppRuleLogic.normalizeGatewayChatUrl("https://ai.nik6348.in"))
        assertEquals("https://ai.nik6348.in/v1/chat/completions", WhatsAppRuleLogic.normalizeGatewayChatUrl("https://ai.nik6348.in/v1"))
        assertEquals("https://ai.nik6348.in/v1/chat/completions", WhatsAppRuleLogic.normalizeGatewayChatUrl("https://ai.nik6348.in/v1/chat/completions"))
    }

    @Test
    fun detectIsGroup_catchesAllWhatsAppGroupFormatsAndAllowsPersonalChats() {
        // Group via "GroupName (2 messages): Sender" even if flags are false
        assertTrue(
            WhatsAppRuleLogic.detectIsGroup(
                extraIsGroup = false,
                msIsGroup = false,
                conversationTitle = "",
                rawTitle = "SSS - Team (2 messages): Keshav Sir SSISM",
                lastSenderName = "Keshav Sir SSISM",
                distinctSenderCount = 1
            )
        )
        // Group via conversationTitle != lastSenderName
        assertTrue(
            WhatsAppRuleLogic.detectIsGroup(
                extraIsGroup = false,
                msIsGroup = false,
                conversationTitle = "SSS - Team",
                rawTitle = "SSS - Team",
                lastSenderName = "Keshav Sir SSISM",
                distinctSenderCount = 1
            )
        )
        // Group via 2+ distinct senders
        assertTrue(
            WhatsAppRuleLogic.detectIsGroup(
                extraIsGroup = false,
                msIsGroup = false,
                conversationTitle = "",
                rawTitle = "SSS - Team",
                lastSenderName = "Keshav Sir SSISM",
                distinctSenderCount = 2
            )
        )
        // Group via @g.us shortcutId
        assertTrue(
            WhatsAppRuleLogic.detectIsGroup(
                extraIsGroup = false,
                msIsGroup = false,
                conversationTitle = "",
                rawTitle = "SSS - Team",
                lastSenderName = "SSS - Team",
                distinctSenderCount = 1,
                shortcutId = "120363042123@g.us"
            )
        )
        // Group via "Group @ Sender"
        assertTrue(
            WhatsAppRuleLogic.detectIsGroup(
                extraIsGroup = false,
                msIsGroup = false,
                conversationTitle = "",
                rawTitle = "SSS - Team @ Keshav Sir SSISM",
                lastSenderName = "Keshav Sir SSISM",
                distinctSenderCount = 1
            )
        )
        // Group with "(3 messages): Sender" stays detected as group
        assertTrue(
            WhatsAppRuleLogic.detectIsGroup(
                extraIsGroup = false,
                msIsGroup = false,
                conversationTitle = "",
                rawTitle = "SSS - Team (3 messages): Keshav",
                lastSenderName = "Keshav",
                distinctSenderCount = 1
            )
        )
        // Normal 1:1 personal chat MUST stay false even when WhatsApp appends "(4 messages)"
        assertFalse(
            WhatsAppRuleLogic.detectIsGroup(
                extraIsGroup = false,
                msIsGroup = false,
                conversationTitle = "",
                rawTitle = "Rahul Sharma (4 messages)",
                lastSenderName = "Rahul Sharma",
                distinctSenderCount = 1,
                rawText = "Check karo bhai",
                shortcutId = "919876543210@s.whatsapp.net"
            )
        )
        // Normal 1:1 personal chat MUST stay false even without shortcutId when "(4 messages)" appears
        assertFalse(
            WhatsAppRuleLogic.detectIsGroup(
                extraIsGroup = false,
                msIsGroup = false,
                conversationTitle = "",
                rawTitle = "Rahul Sharma (4 messages)",
                lastSenderName = "Rahul Sharma",
                distinctSenderCount = 1,
                rawText = "Check karo bhai"
            )
        )
        // Normal 1:1 personal chat without "(N messages)" MUST stay false
        assertFalse(
            WhatsAppRuleLogic.detectIsGroup(
                extraIsGroup = false,
                msIsGroup = false,
                conversationTitle = "",
                rawTitle = "Rahul Sharma",
                lastSenderName = "Rahul Sharma",
                distinctSenderCount = 1,
                rawText = "Hey bro free?",
                shortcutId = "919876543210@s.whatsapp.net"
            )
        )
    }

    @Test
    fun isEligibleForCatchup_allowsRecentUnreadAndBlocksAlreadyRepliedOrStale() {
        val now = 1_000_000_000L
        assertTrue(
            WhatsAppRuleLogic.isEligibleForCatchup(
                postTimeMs = now - 5 * 60_000L,
                lastHandledPostTimeMs = now - 10 * 60_000L,
                nowMs = now
            )
        )
        assertFalse(
            WhatsAppRuleLogic.isEligibleForCatchup(
                postTimeMs = now - 5 * 60_000L,
                lastHandledPostTimeMs = now - 5 * 60_000L,
                nowMs = now
            )
        )
        assertFalse(
            WhatsAppRuleLogic.isEligibleForCatchup(
                postTimeMs = now - 35 * 60_000L,
                lastHandledPostTimeMs = 0L,
                nowMs = now
            )
        )
    }

    @Test
    fun nativeWhatsAppUri_normalizesPhoneDigitsAndAvoidsBrowser() {
        assertEquals("919713286914", WhatsAppRuleLogic.normalizeWhatsAppPhoneDigits("9713286914"))
        assertEquals("919713286914", WhatsAppRuleLogic.normalizeWhatsAppPhoneDigits("09713286914"))
        assertEquals("919713286914", WhatsAppRuleLogic.normalizeWhatsAppPhoneDigits("+91 97132-86914"))
        assertEquals(
            "whatsapp://send?phone=919713286914",
            WhatsAppRuleLogic.buildNativeWhatsAppUriString("9713286914")
        )
        assertEquals(
            "whatsapp://send?phone=919713286914&text=Hello+bro",
            WhatsAppRuleLogic.buildNativeWhatsAppUriString("+91 9713286914", "Hello bro")
        )
        assertNull(WhatsAppRuleLogic.buildNativeWhatsAppUriString("", ""))
    }

    @Test
    fun evaluateHourlyQuota_perChatCapIsolatesOneNoisyUserWithoutBlockingOtherChats() {
        val now = 4_000_000L
        val chatASent = List(30) { idx -> now - (idx + 1) * 30_000L }
        val globalSent = chatASent

        assertEquals(
            WhatsAppRuleLogic.WhatsAppQuotaDecision.CHAT_HOURLY_CAP,
            WhatsAppRuleLogic.evaluateHourlyQuota(
                chatSentTimesMs = chatASent,
                globalSentTimesMs = globalSent,
                nowMs = now
            )
        )
        assertEquals(
            WhatsAppRuleLogic.WhatsAppQuotaDecision.ALLOWED,
            WhatsAppRuleLogic.evaluateHourlyQuota(
                chatSentTimesMs = emptyList(),
                globalSentTimesMs = globalSent,
                nowMs = now
            )
        )
        val expiredChatASent = List(30) { now - 65 * 60_000L }
        assertEquals(
            WhatsAppRuleLogic.WhatsAppQuotaDecision.ALLOWED,
            WhatsAppRuleLogic.evaluateHourlyQuota(
                chatSentTimesMs = expiredChatASent,
                globalSentTimesMs = expiredChatASent,
                nowMs = now
            )
        )
        val runawayGlobal = List(180) { idx -> now - (idx + 1) * 10_000L }
        assertEquals(
            WhatsAppRuleLogic.WhatsAppQuotaDecision.GLOBAL_HOURLY_CAP,
            WhatsAppRuleLogic.evaluateHourlyQuota(
                chatSentTimesMs = emptyList(),
                globalSentTimesMs = runawayGlobal,
                nowMs = now
            )
        )
    }

    @Test
    fun buildReplyPrompt_defaultsToMasculineOwnerGrammarForWhatsAppText() {
        val rule = WhatsAppReplyRule(
            title = "Personal",
            languageKey = "hinglish",
            customInstruction = "Reply concisely."
        )
        val prompt = WhatsAppRuleLogic.buildReplyPrompt(
            rule = rule,
            ownerName = "Nikhil",
            assistantName = "Shiv",
            chatTitle = "Keshav",
            senderName = "Keshav",
            isGroup = false,
            recentTurns = emptyList(),
            latestMessage = "Bhai file bhej dena"
        )
        assertTrue(prompt.contains("kar dunga"))
        assertTrue(prompt.contains("check karta hu"))
        assertTrue(prompt.contains("replying as Nikhil"))
    }
}
