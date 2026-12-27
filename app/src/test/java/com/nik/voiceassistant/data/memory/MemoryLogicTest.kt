package com.nik.voiceassistant.data.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryLogicTest {

    @Test
    fun rejectsSensitiveSecretsBeforePersisting() {
        assertTrue(MemoryLogic.containsSensitiveSecret("UPI PIN", "123456"))
        assertTrue(MemoryLogic.containsSensitiveSecret("Bank OTP", "482910"))
        assertTrue(MemoryLogic.containsSensitiveSecret("OpenAI Key", "sk-proj-abcdef1234567890"))
        assertTrue(MemoryLogic.containsSensitiveSecret("Card", "4532 1122 3344 5566"))
        assertFalse(MemoryLogic.containsSensitiveSecret("Favorite Coffee", "Iced Americano less sugar"))
        assertFalse(MemoryLogic.containsSensitiveSecret("Sister Phone Note", "Call Riya after 7 PM"))
    }

    @Test
    fun upsertsUpdatesExistingKeyAndCapsTotalFacts() {
        var facts = emptyList<MemoryFact>()
        val first = MemoryLogic.upsertFact(facts, "Coffee Preference", "Black coffee", "preference", nowMs = 1000L)
        facts = first.first
        val second = MemoryLogic.upsertFact(facts, "  coffee   preference ", "Cold brew", "preference", nowMs = 2000L)
        facts = second.first

        assertEquals(1, facts.size)
        assertEquals(first.second.id, second.second.id)
        assertEquals("Cold brew", facts.first().value)

        // Enforce cap eviction of oldest entry
        for (i in 1..5) {
            facts = MemoryLogic.upsertFact(facts, "Key $i", "Val $i", nowMs = 3000L + i, maxFacts = 3).first
        }
        assertEquals(3, facts.size)
        assertEquals("Key 5", facts.first().key)
    }

    @Test
    fun searchesAndFormatsPromptWithinCharBudget() {
        val sample = listOf(
            MemoryFact("1", "Preferred Airline", "IndiGo window seat", "preference", 100L),
            MemoryFact("2", "Gym Time", "6:30 AM daily", "routine", 200L),
            MemoryFact("3", "Home City", "Bangalore HSR Layout", "profile", 300L)
        )
        val matches = MemoryLogic.searchFacts(sample, "window indigo", limit = 5)
        assertEquals(1, matches.size)
        assertEquals("Preferred Airline", matches.first().key)

        val removed = MemoryLogic.removeFact(sample, "Gym Time")
        assertNotNull(removed.second)
        assertEquals(2, removed.first.size)
        assertNull(MemoryLogic.removeFact(sample, "nonexistent").second)

        val summary = MemoryLogic.formatPromptContext(sample, maxChars = 60)
        assertTrue(summary.length <= 60)
        assertTrue(summary.contains("Home City"))
    }
}
