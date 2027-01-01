package com.nik.voiceassistant.shizuku

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuAutoStarterTest {

    @Test
    fun matchesShizukuStartAction_matchesExactStartAndRejectsOtherButtons() {
        assertTrue(ShizukuAutoStartPolicy.matchesShizukuStartAction("Start"))
        assertTrue(ShizukuAutoStartPolicy.matchesShizukuStartAction("▶ Start "))
        assertFalse(ShizukuAutoStartPolicy.matchesShizukuStartAction("Step-by-step guide"))
        assertFalse(ShizukuAutoStartPolicy.matchesShizukuStartAction("Pairing"))
        assertFalse(ShizukuAutoStartPolicy.matchesShizukuStartAction("Start via Wireless debugging"))
        assertFalse(ShizukuAutoStartPolicy.matchesShizukuStartAction("Start by connecting to a computer"))
        assertFalse(ShizukuAutoStartPolicy.matchesShizukuStartAction(null))
    }

    @Test
    fun isShizukuRunningBanner_detectsActiveStatus() {
        assertTrue(ShizukuAutoStartPolicy.isShizukuRunningBanner("Shizuku is running"))
        assertFalse(ShizukuAutoStartPolicy.isShizukuRunningBanner("Shizuku is not running"))
    }

    @Test
    fun shouldAttemptUiAutoStart_enforcesSafetyGuards() {
        assertTrue(
            ShizukuAutoStartPolicy.shouldAttemptUiAutoStart(
                enabled = true,
                shizukuInstalled = true,
                binderAlive = false,
                isUnlocked = true,
                wifiConnected = true,
                accessibilityConnected = true,
                idleCall = true,
                notInPayment = true,
                bootAlreadyHandled = false
            )
        )
        assertFalse(
            ShizukuAutoStartPolicy.shouldAttemptUiAutoStart(
                enabled = true, shizukuInstalled = true, binderAlive = true,
                isUnlocked = true, wifiConnected = true, accessibilityConnected = true,
                idleCall = true, notInPayment = true, bootAlreadyHandled = false
            )
        )
        assertFalse(
            ShizukuAutoStartPolicy.shouldAttemptUiAutoStart(
                enabled = true, shizukuInstalled = true, binderAlive = false,
                isUnlocked = false, wifiConnected = true, accessibilityConnected = true,
                idleCall = true, notInPayment = true, bootAlreadyHandled = false
            )
        )
        assertFalse(
            ShizukuAutoStartPolicy.shouldAttemptUiAutoStart(
                enabled = true, shizukuInstalled = true, binderAlive = false,
                isUnlocked = true, wifiConnected = true, accessibilityConnected = true,
                idleCall = false, notInPayment = true, bootAlreadyHandled = false
            )
        )
        assertFalse(
            ShizukuAutoStartPolicy.shouldAttemptUiAutoStart(
                enabled = true, shizukuInstalled = true, binderAlive = false,
                isUnlocked = true, wifiConnected = true, accessibilityConnected = true,
                idleCall = true, notInPayment = true, bootAlreadyHandled = true, forceManual = false
            )
        )
        assertTrue(
            ShizukuAutoStartPolicy.shouldAttemptUiAutoStart(
                enabled = true, shizukuInstalled = true, binderAlive = false,
                isUnlocked = true, wifiConnected = true, accessibilityConnected = true,
                idleCall = true, notInPayment = true, bootAlreadyHandled = true, forceManual = true
            )
        )
        assertFalse(
            ShizukuAutoStartPolicy.shouldAttemptUiAutoStart(
                enabled = true, shizukuInstalled = true, binderAlive = false,
                isUnlocked = true, wifiConnected = true, accessibilityConnected = true,
                idleCall = true, notInPayment = true, bootAlreadyHandled = false,
                attemptsThisBoot = 1, lastAttemptMs = 10_000L, nowMs = 15_000L
            )
        )
        assertTrue(
            ShizukuAutoStartPolicy.shouldAttemptUiAutoStart(
                enabled = true, shizukuInstalled = true, binderAlive = false,
                isUnlocked = true, wifiConnected = true, accessibilityConnected = true,
                idleCall = true, notInPayment = true, bootAlreadyHandled = false,
                attemptsThisBoot = 1, lastAttemptMs = 10_000L, nowMs = 40_000L
            )
        )
        assertFalse(
            ShizukuAutoStartPolicy.shouldAttemptUiAutoStart(
                enabled = true, shizukuInstalled = true, binderAlive = false,
                isUnlocked = true, wifiConnected = true, accessibilityConnected = true,
                idleCall = true, notInPayment = true, bootAlreadyHandled = false,
                attemptsThisBoot = ShizukuAutoStartPolicy.MAX_AUTO_ATTEMPTS_PER_BOOT,
                lastAttemptMs = 0L, nowMs = 100_000L
            )
        )
    }
}
