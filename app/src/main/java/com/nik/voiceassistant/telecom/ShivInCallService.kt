@file:Suppress("DEPRECATION")

package com.nik.voiceassistant.telecom

import android.content.Intent
import android.os.IBinder
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService

/**
 * Full native Telecom `InCallService` (used ONLY when the user opts into setting Shiv as the
 * Default Phone app). Renders [ShivInCallActivity], handles DTMF/Hold/Merge/Bluetooth/Proximity,
 * and seamlessly hands any call to or from Shiv's AI voice session.
 */
class ShivInCallService : InCallService() {

    override fun onBind(intent: Intent?): IBinder? {
        InCallCoordinator.attachService(this)
        return super.onBind(intent)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        InCallCoordinator.attachService(null)
        return super.onUnbind(intent)
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        InCallCoordinator.onCallAdded(this, call)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        InCallCoordinator.onCallRemoved(this, call)
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        InCallCoordinator.onAudioStateChanged(this, audioState)
    }

    override fun onBringToForeground(showDialpad: Boolean) {
        super.onBringToForeground(showDialpad)
        InCallCoordinator.launchInCallScreen(this)
    }
}
