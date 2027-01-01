package com.nik.voiceassistant.telecom

import android.telecom.Call
import com.nik.voiceassistant.service.CallHandoffController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallNotificationLogicTest {

    @Test
    fun `idle state stays hidden`() {
        val res = CallNotificationLogic.resolve(
            inCall = InCallCoordinator.UiState(),
            handoff = CallHandoffController.HandoffState()
        )
        assertFalse(res.visible)
        assertEquals(CallBannerMode.NONE, res.mode)
    }

    @Test
    fun `active cellular call enables chronometer and resolves name`() {
        val call = InCallCoordinator.ManagedCallSnapshot(
            id = "TC@1",
            displayName = "Maa",
            number = "+919876543210",
            state = Call.STATE_ACTIVE,
            isIncoming = false,
            connectedAtMs = 123456L,
            canHold = true,
            canMerge = false,
            isConference = false
        )
        val res = CallNotificationLogic.resolve(
            inCall = InCallCoordinator.UiState(calls = listOf(call)),
            handoff = CallHandoffController.HandoffState(phase = CallHandoffController.Phase.USER_CALL)
        )
        assertTrue(res.visible)
        assertTrue(res.isCellular)
        assertEquals(CallBannerMode.ACTIVE, res.mode)
        assertEquals("Maa", res.callerTitle)
        assertTrue(res.useChronometer)
        assertEquals(123456L, res.chronometerBaseMs)
    }

    @Test
    fun `incoming ringing call disables chronometer and shows auto-answer countdown`() {
        val call = InCallCoordinator.ManagedCallSnapshot(
            id = "TC@2",
            displayName = "",
            number = "9876500000",
            state = Call.STATE_RINGING,
            isIncoming = true,
            connectedAtMs = 0L,
            canHold = false,
            canMerge = false,
            isConference = false
        )
        val res = CallNotificationLogic.resolve(
            inCall = InCallCoordinator.UiState(calls = listOf(call)),
            handoff = CallHandoffController.HandoffState(
                phase = CallHandoffController.Phase.RINGING,
                autoAnswerRemainingSec = 7
            )
        )
        assertTrue(res.visible)
        assertEquals(CallBannerMode.INCOMING_RINGING, res.mode)
        assertEquals("9876500000", res.callerTitle)
        assertFalse(res.useChronometer)
        assertTrue(res.subtitle.contains("7s"))
    }

    @Test
    fun `voip shiv active call shows without cellular snapshot`() {
        val res = CallNotificationLogic.resolve(
            inCall = InCallCoordinator.UiState(),
            handoff = CallHandoffController.HandoffState(
                phase = CallHandoffController.Phase.SHIV_ACTIVE,
                callerName = "Rahul",
                isVoipCall = true,
                callStartedAtMs = 55555L
            )
        )
        assertTrue(res.visible)
        assertFalse(res.isCellular)
        assertEquals(CallBannerMode.ACTIVE, res.mode)
        assertEquals("Rahul", res.callerTitle)
        assertTrue(res.useChronometer)
        assertEquals(55555L, res.chronometerBaseMs)
    }
}
