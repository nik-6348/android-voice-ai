package com.nik.voiceassistant.shizuku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuModePolicyTest {

    @Test
    fun releasesToNormalNotPrevModeAfterRedirect() {
        val policy = ShizukuModePolicy()
        assertFalse(policy.modeLockHeld)

        // Acquire MODE_CALL_REDIRECT (5)
        policy.onModeRequested(5)
        assertTrue(policy.modeLockHeld)

        // Release MUST return MODE_NORMAL (0), never prevMode like MODE_IN_COMMUNICATION (3)
        assertEquals(ShizukuModePolicy.MODE_NORMAL, policy.releaseModeTarget())
        assertFalse(policy.modeLockHeld)

        // Second release without a new acquire is an idempotent no-op
        assertNull(policy.releaseModeTarget())
    }

    @Test
    fun forceReleaseClearsOnShutdownEvenWithoutTrackedAcquire() {
        val policy = ShizukuModePolicy()
        assertNull(policy.releaseModeTarget(force = false))
        assertEquals(ShizukuModePolicy.MODE_NORMAL, policy.releaseModeTarget(force = true))
        assertFalse(policy.modeLockHeld)
    }

    @Test
    fun requestingNormalDirectlyClearsLockState() {
        val policy = ShizukuModePolicy()
        policy.onModeRequested(6) // MODE_COMMUNICATION_REDIRECT
        assertTrue(policy.modeLockHeld)
        policy.onModeRequested(ShizukuModePolicy.MODE_NORMAL)
        assertFalse(policy.modeLockHeld)
    }
}
