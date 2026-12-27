package com.nik.voiceassistant.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class UiEventWaiterTest {

    @Test
    fun awaitSettleWakesEarlyWhenSignalFiresAndStabilizes() {
        val waiter = UiEventWaiter()
        val t0 = System.currentTimeMillis()
        thread {
            Thread.sleep(25)
            waiter.signalUiEvent()
        }
        val saw = waiter.awaitSettle(
            sinceMs = t0,
            firstEventTimeoutMs = 250L,
            quietWindowMs = 30L,
            maxWaitMs = 400L
        )
        val elapsed = System.currentTimeMillis() - t0
        assertTrue(saw)
        assertTrue("Expected early settle <200ms, got ${elapsed}ms", elapsed < 200L)
    }

    @Test
    fun awaitSettleReturnsFalseAfterTimeoutWithoutEvents() {
        val waiter = UiEventWaiter()
        val saw = waiter.awaitSettle(
            sinceMs = System.currentTimeMillis() + 1000L,
            firstEventTimeoutMs = 40L,
            quietWindowMs = 20L,
            maxWaitMs = 120L
        )
        assertFalse(saw)
    }

    @Test
    fun awaitNextEventUnblocksImmediatelyOnSignal() {
        val waiter = UiEventWaiter()
        val since = System.currentTimeMillis()
        val t0 = since
        thread {
            Thread.sleep(20)
            waiter.signalUiEvent(since + 5)
        }
        val got = waiter.awaitNextEvent(since, 400L)
        val elapsed = System.currentTimeMillis() - t0
        assertTrue(got)
        assertTrue("Expected <200ms wake, took ${elapsed}ms", elapsed < 200L)
    }
}
