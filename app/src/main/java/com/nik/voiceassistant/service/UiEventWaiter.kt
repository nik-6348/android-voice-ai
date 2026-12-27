package com.nik.voiceassistant.service

/**
 * Pure JVM signal-driven settle waiter for Accessibility UI events.
 * Replaces blind fixed Thread.sleep loops: wakes immediately once an OS window/content
 * event fires and stabilizes for a brief debounce quiet window.
 */
class UiEventWaiter(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Object()
    @Volatile var lastUiEventAtMs: Long = 0L
        private set

    fun signalUiEvent(atMs: Long = clockMs()) {
        synchronized(lock) {
            if (atMs > lastUiEventAtMs) lastUiEventAtMs = atMs
            lock.notifyAll()
        }
    }

    /**
     * Waits for an accessibility event at/after [sinceMs], or until [firstEventTimeoutMs] passes.
     * Once an event arrives, waits briefly until no new events arrive for [quietWindowMs] (capped at [maxWaitMs]),
     * so snappy transitions finish in ~45–90ms instead of sleeping fixed 220–670ms.
     */
    fun awaitSettle(
        sinceMs: Long,
        firstEventTimeoutMs: Long = 160L,
        quietWindowMs: Long = 45L,
        maxWaitMs: Long = 280L
    ): Boolean {
        val start = clockMs()
        val deadline = start + maxWaitMs
        val firstDeadline = minOf(deadline, start + firstEventTimeoutMs)
        var sawEvent = lastUiEventAtMs >= sinceMs

        synchronized(lock) {
            while (!sawEvent) {
                val now = clockMs()
                val remaining = firstDeadline - now
                if (remaining <= 0L) return false
                lock.wait(remaining)
                sawEvent = lastUiEventAtMs >= sinceMs
            }

            while (true) {
                val now = clockMs()
                if (now >= deadline) break
                val quietElapsed = now - lastUiEventAtMs
                val neededQuiet = quietWindowMs - quietElapsed
                if (neededQuiet <= 0L) break
                val step = minOf(neededQuiet, deadline - now)
                if (step <= 0L) break
                lock.wait(step)
            }
        }
        return true
    }

    /**
     * Waits up to [maxWaitMs] for at least one new UI event strictly newer than [sinceMs].
     */
    fun awaitNextEvent(sinceMs: Long, maxWaitMs: Long): Boolean {
        if (lastUiEventAtMs >= sinceMs) return true
        val deadline = clockMs() + maxWaitMs
        synchronized(lock) {
            while (lastUiEventAtMs < sinceMs) {
                val remaining = deadline - clockMs()
                if (remaining <= 0L) return false
                lock.wait(remaining)
            }
            return true
        }
    }
}
