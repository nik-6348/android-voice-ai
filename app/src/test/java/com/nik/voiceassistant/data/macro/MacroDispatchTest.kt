package com.nik.voiceassistant.data.macro

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class MacroDispatchTest {

    @Before
    fun setUp() {
        MacroDispatch.onAgentGoalRequested = null
        MacroDispatch.ensureSessionReady = null
        MacroDispatch.clearPendingGoalsForTest()
    }

    @After
    fun tearDown() {
        MacroDispatch.onAgentGoalRequested = null
        MacroDispatch.ensureSessionReady = null
        MacroDispatch.clearPendingGoalsForTest()
    }

    @Test
    fun `queues live macro goal when handler is null and drains once wired`() {
        MacroDispatch.askAi(null, "Check WhatsApp from Boss")
        MacroDispatch.askAi(null, "Send daily summary")
        assertEquals(2, MacroDispatch.pendingGoalCount())

        val received = mutableListOf<String>()
        MacroDispatch.onAgentGoalRequested = { received.add(it) }
        val drained = MacroDispatch.drainPendingGoals()

        assertEquals(2, drained)
        assertEquals(0, MacroDispatch.pendingGoalCount())
        assertEquals(listOf("Check WhatsApp from Boss", "Send daily summary"), received)
    }

    @Test
    fun `dispatches immediately when handler is already wired`() {
        val received = mutableListOf<String>()
        MacroDispatch.onAgentGoalRequested = { received.add(it) }

        MacroDispatch.askAi(null, "Turn on DND")

        assertEquals(0, MacroDispatch.pendingGoalCount())
        assertEquals(listOf("Turn on DND"), received)
    }
}
