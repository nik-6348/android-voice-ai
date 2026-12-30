package com.nik.voiceassistant.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nik.voiceassistant.shizuku.ShizukuCallBridge
import com.nik.voiceassistant.updater.OtaUpdateManager
import kotlinx.coroutines.launch
import com.nik.voiceassistant.R
import com.nik.voiceassistant.VoiceAssistantViewModel
import com.nik.voiceassistant.ui.screens.AssistantLiveTab
import com.nik.voiceassistant.ui.screens.AutomationsTab
import com.nik.voiceassistant.ui.screens.HistoryTab
import com.nik.voiceassistant.ui.screens.SettingsTab
import com.nik.voiceassistant.ui.screens.WorkspaceTab

enum class NavTab(@StringRes val title: Int, val icon: ImageVector, val selectedIcon: ImageVector) {
    ASSISTANT(R.string.tab_assistant, Icons.Outlined.Mic, Icons.Filled.Mic),
    PHONE(R.string.tab_phone, Icons.Outlined.Phone, Icons.Filled.Phone),
    AUTOMATIONS(R.string.tab_automations, Icons.Outlined.Bolt, Icons.Filled.Bolt),
    HISTORY(R.string.tab_history, Icons.Outlined.History, Icons.Filled.History),
    SETTINGS(R.string.tab_settings, Icons.Outlined.Settings, Icons.Filled.Settings)
}

@Composable
fun VoiceAssistantScreen(viewModel: VoiceAssistantViewModel) {
    // Starts on Settings until a key is set; kept across rotation
    var selectedTab by rememberSaveable {
        mutableStateOf(if (!viewModel.hasCredentials()) NavTab.SETTINGS else NavTab.ASSISTANT)
    }
    // Each tab keeps its own saved state (scroll, search, unsaved settings) while another is shown
    val tabStates = rememberSaveableStateHolder()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val otaPhase by OtaUpdateManager.phase.collectAsState()
    val dismissedVer by OtaUpdateManager.dismissedVersion.collectAsState()
    val shizukuState by ShizukuCallBridge.state.collectAsState()
    val callState by com.nik.voiceassistant.service.CallHandoffController.state.collectAsState()
    val waEnabled by com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore.masterEnabled.collectAsState()
    val pendingDial by viewModel.pendingDialNumber.collectAsState()

    LaunchedEffect(pendingDial) {
        if (pendingDial != null) {
            selectedTab = NavTab.PHONE
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            Column {
                androidx.compose.material3.HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                )
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 0.dp,
                    windowInsets = WindowInsets(0)
                ) {
                    NavTab.values().forEach { tab ->
                        val selected = tab == selectedTab
                        val showDot = tab == NavTab.AUTOMATIONS && (callState.awayMode || waEnabled)
                        NavigationBarItem(
                            selected = selected,
                            onClick = { selectedTab = tab },
                            icon = {
                                androidx.compose.material3.BadgedBox(
                                    badge = {
                                        if (showDot) {
                                            androidx.compose.material3.Badge(
                                                containerColor = MaterialTheme.colorScheme.tertiary
                                            )
                                        }
                                    }
                                ) {
                                    Icon(if (selected) tab.selectedIcon else tab.icon, contentDescription = null)
                                }
                            },
                            label = { Text(stringResource(tab.title), maxLines = 1) }
                        )
                    }
                }
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OtaBanner(
                phase = otaPhase,
                dismissedVersion = dismissedVer,
                shizukuReady = shizukuState.serviceBound,
                onUpdateClick = { rel, isReinstall ->
                    scope.launch {
                        OtaUpdateManager.downloadVerifyAndInstall(
                            context = context,
                            release = rel,
                            allowReinstallOrSameVersion = isReinstall
                        )
                    }
                },
                onDismiss = { version -> OtaUpdateManager.dismissBannerFor(version) }
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(100)) },
                    label = "tab"
                ) { target ->
                    tabStates.SaveableStateProvider(target.name) {
                        when (target) {
                            NavTab.ASSISTANT -> AssistantLiveTab(
                                viewModel = viewModel,
                                onNavigateToSettings = { selectedTab = NavTab.SETTINGS },
                                onNavigateToAutomations = { selectedTab = NavTab.AUTOMATIONS },
                                onNavigateToPhone = { selectedTab = NavTab.PHONE }
                            )
                            NavTab.PHONE -> WorkspaceTab(
                                viewModel = viewModel,
                                onOpenSettings = { selectedTab = NavTab.SETTINGS }
                            )
                            NavTab.AUTOMATIONS -> AutomationsTab(viewModel)
                            NavTab.HISTORY -> HistoryTab(viewModel, onNavigateToAssistant = { selectedTab = NavTab.ASSISTANT })
                            NavTab.SETTINGS -> SettingsTab(
                                viewModel = viewModel,
                                onNavigateToAutomations = { selectedTab = NavTab.AUTOMATIONS }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OtaBanner(
    phase: OtaUpdateManager.Phase,
    dismissedVersion: String?,
    shizukuReady: Boolean,
    onUpdateClick: (com.nik.voiceassistant.updater.OtaReleaseInfo, Boolean) -> Unit,
    onDismiss: (String) -> Unit
) {
    val visible = when (phase) {
        is OtaUpdateManager.Phase.UpdateAvailable -> phase.release.versionName != dismissedVersion
        is OtaUpdateManager.Phase.Downloading,
        is OtaUpdateManager.Phase.Verifying,
        is OtaUpdateManager.Phase.Installing,
        is OtaUpdateManager.Phase.AwaitingUserConfirmation -> true
        else -> false
    }
    if (!visible) return

    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            when (phase) {
                is OtaUpdateManager.Phase.UpdateAvailable -> {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Shiv v${phase.release.versionName} ready",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                if (shizukuReady) "1-tap silent Shizuku install" else "1-tap verified install",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Button(onClick = { onUpdateClick(phase.release, phase.isReinstall) }) {
                            Text("Update")
                        }
                        IconButton(onClick = { onDismiss(phase.release.versionName) }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Dismiss", modifier = Modifier.size(18.dp))
                        }
                    }
                }
                is OtaUpdateManager.Phase.Downloading -> {
                    Text(
                        "Downloading v${phase.release.versionName} (${phase.progressPercent}%)…",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Spacer(Modifier.size(4.dp))
                    LinearProgressIndicator(
                        progress = { (phase.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                is OtaUpdateManager.Phase.Verifying -> {
                    Text("Verifying SHA-256 & release signature…", style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.size(4.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                is OtaUpdateManager.Phase.Installing -> {
                    Text(
                        if (phase.viaShizuku) "Installing silently via Shizuku…" else "Installing update…",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Spacer(Modifier.size(4.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                is OtaUpdateManager.Phase.AwaitingUserConfirmation -> {
                    Text("Tap Install on Android prompt to finish update.", style = MaterialTheme.typography.labelMedium)
                }
                else -> {}
            }
        }
    }
}
