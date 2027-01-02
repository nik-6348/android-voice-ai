package com.nik.voiceassistant.data.call

import com.nik.voiceassistant.TranscriptItem
import com.nik.voiceassistant.audio.PcmRingPool
import com.nik.voiceassistant.data.call.CallSummaryGenerator.EntityType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CallSummaryAndPoolTest {

    @Test
    fun extractEntities_detectsMoneyDatesPhonesAndRisksWithoutOverlap() {
        val sample = "URGENT: Send ₹25,000 by tomorrow 4:30 PM on +91 9876543210 or verify OTP immediately."
        val spans = CallSummaryGenerator.extractEntities(sample)
        val types = spans.map { it.type }.toSet()

        assertTrue(types.contains(EntityType.RISK))
        assertTrue(types.contains(EntityType.AMOUNT))
        assertTrue(types.contains(EntityType.DATE_TIME))
        assertTrue(types.contains(EntityType.PHONE))

        // Verify strictly non-overlapping sorted spans
        for (i in 1 until spans.size) {
            assertTrue(spans[i].start >= spans[i - 1].endExclusive)
        }
    }

    @Test
    fun parseAiSummaryJson_handlesMarkdownWrappedJson() {
        val raw = """
            ```json
            {
              "summary": "Client confirmed website quote for tomorrow.",
              "category": "Work",
              "tags": ["Client", "Quote"],
              "action_items": ["Send proposal PDF", "Call back at 5 PM"]
            }
            ```
        """.trimIndent()
        val parsed = CallSummaryGenerator.parseAiSummaryJson(raw)
        assertNotNull(parsed)
        assertEquals("Work", parsed?.category)
        assertEquals(2, parsed?.tags?.size)
        assertEquals(2, parsed?.actionItems?.size)
    }

    @Test
    fun fallbackSummary_classifiesDeliveryCallsAccurately() {
        val fallback = CallSummaryGenerator.buildLocalFallbackSummary(
            callerLabel = "Amazon Courier",
            transcript = listOf(
                TranscriptItem(sender = "user", text = "Parcel delivery at gate, please call back")
            )
        )
        assertEquals("Delivery", fallback.category)
        assertTrue(fallback.actionItems.any { it.text.contains("Call back") })
    }

    @Test
    fun pcmRingPool_reusesFixedSlotsAndImmutableSilence() {
        val pool = PcmRingPool(chunkSizeBytes = 1024, slotCount = 4)
        val s1 = pool.silenceFrame()
        val s2 = pool.silenceFrame()
        assertSame(s1, s2)

        val first = pool.nextSlot()
        pool.nextSlot()
        pool.nextSlot()
        pool.nextSlot()
        val wrapped = pool.nextSlot()
        assertSame(first, wrapped)
    }

    @Test
    fun extractActionItems_handlesHinglishWhatsAppAndCallRequests() {
        val callItems = CallSummaryGenerator.extractActionItemsFromText(
            contactLabel = "Amit Client",
            text = "Bhai kal 5 baje meeting rakhna aur quotation PDF bhej dena, payment ₹5000 UPI se bhejni hai",
            isWhatsApp = false
        )
        assertTrue(callItems.any { it.contains("Send / share") })
        assertTrue(callItems.any { it.contains("payment") })
        assertTrue(callItems.any { it.contains("schedule / meeting") })

        val camelRaw = """{"summary":"Call done","category":"Work","tags":["Work"],"actionItems":["Call back Rahul"]}"""
        val parsed = CallSummaryGenerator.parseAiSummaryJson(camelRaw)
        assertNotNull(parsed)
        assertEquals(1, parsed?.actionItems?.size)
        assertEquals("Call back Rahul", parsed?.actionItems?.firstOrNull()?.text)
    }
}
