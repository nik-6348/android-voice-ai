package com.nik.voiceassistant.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.nik.voiceassistant.VoiceAssistantViewModel

@Composable
fun WorkspaceTab(
    viewModel: VoiceAssistantViewModel,
    onOpenSettings: () -> Unit = {}
) {
    val pendingDial by viewModel.pendingDialNumber.collectAsState()
    ShivDialerExperience(
        standaloneMode = false,
        incomingDialNumber = pendingDial,
        openKeypadOnStart = pendingDial != null,
        onConsumedIncomingDial = { viewModel.consumeDialNumber() },
        onOpenSettings = onOpenSettings
    )
}
