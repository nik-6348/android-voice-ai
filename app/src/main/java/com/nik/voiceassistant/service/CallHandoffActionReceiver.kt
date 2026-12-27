package com.nik.voiceassistant.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Handles notification action taps for Send to Shiv, Take Over, Resume Shiv, Hear Shiv, and End Call.
 */
class CallHandoffActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        CallHandoffController.handleNotificationAction(context, action)
    }
}
