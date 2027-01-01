package com.nik.voiceassistant.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.R
import com.nik.voiceassistant.SecurePrefs
import com.nik.voiceassistant.VoiceAssistantViewModel
import com.nik.voiceassistant.VoiceSession
import com.nik.voiceassistant.audio.VoicePreviewPlayer
import com.nik.voiceassistant.data.trace.AgentTrace
import com.nik.voiceassistant.data.trace.Tracer
import com.nik.voiceassistant.security.AgentPolicy
import com.nik.voiceassistant.service.MacroNotificationListener
import com.nik.voiceassistant.service.PaymentGuard
import com.nik.voiceassistant.service.WebhookServer
import com.nik.voiceassistant.shizuku.CallAudioInjectionService
import com.nik.voiceassistant.shizuku.ShizukuCallBridge
import com.nik.voiceassistant.BuildConfig
import com.nik.voiceassistant.updater.OtaUpdateManager
import com.nik.voiceassistant.watchdog.CrashWatchdog
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material.icons.outlined.Webhook
import androidx.compose.material.icons.outlined.ContentCopy
import com.nik.voiceassistant.ui.components.Badge
import com.nik.voiceassistant.ui.components.ConfirmDialog
import com.nik.voiceassistant.ui.components.RadioRow
import com.nik.voiceassistant.ui.components.ScreenHeader
import com.nik.voiceassistant.ui.components.SectionCard
import com.nik.voiceassistant.ui.components.SwitchRow
import com.nik.voiceassistant.ui.components.rememberResumeCount
import com.nik.voiceassistant.ui.theme.NikTheme
import com.nik.voiceassistant.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings, in sections: the assistant itself, the AI model, connection & keys, safety & privacy,
 * screen unlock, payment apps and system permissions. Switches apply at once; the model, voice and
 * connection form is applied with "Save" (a bar appears when something changed) and keeps the
 * user's edits when saving fails, with a message saying what to fix.
 */
@Composable
fun SettingsTab(
    viewModel: VoiceAssistantViewModel,
    onNavigateToAutomations: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val currentModel by viewModel.selectedModel.collectAsState()
    val currentVoice by viewModel.selectedVoice.collectAsState()
    val voiceGenderOverride by viewModel.voiceGenderOverride.collectAsState()
    val currentSearch by viewModel.isSearchEnabled.collectAsState()
    val currentThinking by viewModel.thinkingMode.collectAsState()
    val currentTools by viewModel.toolsEnabled.collectAsState()
    val currentMediaRes by viewModel.mediaResolution.collectAsState()
    val currentSpeed by viewModel.responseSpeed.collectAsState()
    val currentServerUrl by viewModel.serverUrl.collectAsState()
    val currentApiKey by viewModel.apiKey.collectAsState()
    val hasGeminiKey by viewModel.hasGeminiKey.collectAsState()
    val currentMode by viewModel.connectionMode.collectAsState()
    val currentLlmBase by viewModel.llmBaseUrl.collectAsState()
    val currentVision by viewModel.visionFrames.collectAsState()
    val models by viewModel.availableModels.collectAsState()
    val modelsLoading by viewModel.modelsLoading.collectAsState()
    val voices by viewModel.availableVoices.collectAsState()
    val voicesLoading by viewModel.voicesLoading.collectAsState()
    val voiceFilter by viewModel.voiceFilter.collectAsState()
    val isWakeWordEnabled by viewModel.isWakeWordEnabled.collectAsState()
    val assistantName by viewModel.assistantName.collectAsState()
    val autoSleep by viewModel.autoSleep.collectAsState()
    val autoMute by viewModel.autoMute.collectAsState()
    val fastActionMode by viewModel.fastActionMode.collectAsState()
    val callAudioMode by viewModel.callAudioMode.collectAsState()
    val allowAssistantDuringCalls by viewModel.allowAssistantDuringCalls.collectAsState()
    val screenUnderstanding by viewModel.screenUnderstanding.collectAsState()
    val silentAutomations by viewModel.silentAutomations.collectAsState()
    val policy by viewModel.policy.collectAsState()
    val isAgentEnabled by viewModel.isAgentEnabled.collectAsState()
    val otlpEndpoint by Tracer.otlpEndpoint.collectAsState()

    // The form applied with Save (kept across rotation and tab switches; keys are never saved)
    var model by rememberSaveable { mutableStateOf(currentModel) }
    var voice by rememberSaveable { mutableStateOf(currentVoice) }
    var searchEnabled by rememberSaveable { mutableStateOf(currentSearch) }
    var thinkingMode by rememberSaveable { mutableStateOf(currentThinking) }
    var toolsEnabled by rememberSaveable { mutableStateOf(currentTools) }
    var mediaResolution by rememberSaveable { mutableStateOf(currentMediaRes) }
    var responseSpeed by rememberSaveable { mutableStateOf(currentSpeed) }
    var voiceQuery by rememberSaveable { mutableStateOf("") }
    var showAllVoices by rememberSaveable { mutableStateOf(false) }
    var serverUrl by rememberSaveable { mutableStateOf(currentServerUrl) }
    var mode by rememberSaveable { mutableStateOf(currentMode) }
    var llmBase by rememberSaveable { mutableStateOf(currentLlmBase) }
    var vision by rememberSaveable { mutableStateOf(currentVision) }
    // Key fields start empty: a saved key is never shown again; typing a new one replaces it
    var geminiKey by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var showKeys by remember { mutableStateOf(false) }
    var saveError by rememberSaveable { mutableStateOf<VoiceSession.SaveResult?>(null) }
    var micProbeRunning by remember { mutableStateOf(false) }
    var micProbeReport by remember { mutableStateOf<com.nik.voiceassistant.audio.InCallMicProbe.ProbeReport?>(null) }
    val shizukuState by ShizukuCallBridge.state.collectAsState()
    val handoffState by com.nik.voiceassistant.service.CallHandoffController.state.collectAsState()
    val previewState by VoicePreviewPlayer.state.collectAsState()
    var previewLangName by rememberSaveable { mutableStateOf(VoicePreviewPlayer.PreviewLang.EN.name) }
    val previewLang = remember(previewLangName) {
        VoicePreviewPlayer.PreviewLang.entries.firstOrNull { it.name == previewLangName } ?: VoicePreviewPlayer.PreviewLang.EN
    }
    DisposableEffect(Unit) {
        onDispose { VoicePreviewPlayer.stop() }
    }
    val webhookEnabled by com.nik.voiceassistant.service.WebhookServer.enabled.collectAsState()
    val webhookRequireSecret by com.nik.voiceassistant.service.WebhookServer.requireSecret.collectAsState()
    val webhookRunning by com.nik.voiceassistant.service.WebhookServer.running.collectAsState()
    var securityUnlocked by remember {
        mutableStateOf(
            !AgentPolicy.current.biometricLockSensitive ||
                !com.nik.voiceassistant.security.BiometricGate.isDeviceSecured(context)
        )
    }

    fun withSecurityAuth(title: String, forcePrompt: Boolean = false, action: () -> Unit) {
        val act = context.findFragmentActivity()
        if (act == null || (!forcePrompt && securityUnlocked)) {
            action()
            return
        }
        com.nik.voiceassistant.security.BiometricGate.verify(
            activity = act,
            title = title,
            subtitle = "Confirm fingerprint or device PIN",
            forcePrompt = forcePrompt,
            onAuthorized = {
                securityUnlocked = true
                action()
            },
            onDenied = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
        )
    }
    var greetingNote by rememberSaveable {
        mutableStateOf(com.nik.voiceassistant.service.CallHandoffController.getCallGreetingNote(context))
    }
    var ownerName by rememberSaveable {
        mutableStateOf(com.nik.voiceassistant.service.CallHandoffController.getOwnerName(context))
    }
    var shizukuBusy by remember { mutableStateOf(false) }
    var selectedBeepStrategy by rememberSaveable { mutableStateOf(CallAudioInjectionService.STRATEGY_CALL_ASSISTANT_REDIRECT) }
    LaunchedEffect(Unit) {
        ShizukuCallBridge.init(context)
        ShizukuCallBridge.refreshState()
        com.nik.voiceassistant.service.WebhookServer.init(context)
    }

    val dirty = model != currentModel || voice != currentVoice || searchEnabled != currentSearch ||
        thinkingMode != currentThinking || toolsEnabled != currentTools ||
        mediaResolution != currentMediaRes || responseSpeed != currentSpeed ||
        serverUrl != currentServerUrl || mode != currentMode || llmBase != currentLlmBase || vision != currentVision ||
        geminiKey.isNotBlank() || apiKey.isNotBlank()

    // Dialogs (kept across rotation)
    var confirmClearHistory by rememberSaveable { mutableStateOf(false) }
    var confirmClearLogs by rememberSaveable { mutableStateOf(false) }
    var showAdbHelp by rememberSaveable { mutableStateOf(false) }

    val msgSaved = stringResource(R.string.settings_saved)
    val msgKeyNotStored = stringResource(R.string.save_key_not_stored)
    val msgBadServer = stringResource(R.string.save_invalid_server_url)
    val msgBadLlm = stringResource(R.string.save_invalid_llm_url)
    val msgBadKey = stringResource(R.string.save_invalid_key)
    val msgModels = stringResource(R.string.models_updated)
    val msgModelsFailed = stringResource(R.string.models_failed)

    fun save() {
        val result = viewModel.saveSettings(
            model, voice, searchEnabled, serverUrl, mode,
            geminiKey.ifBlank { null }, llmBase, apiKey.ifBlank { null }, vision,
            thinkingMode, toolsEnabled, mediaResolution, responseSpeed
        )
        saveError = result.takeUnless { it == VoiceSession.SaveResult.OK }
        if (result == VoiceSession.SaveResult.OK) {
            geminiKey = ""
            apiKey = ""
        }
        val message = when (result) {
            VoiceSession.SaveResult.OK -> msgSaved
            VoiceSession.SaveResult.KEY_NOT_STORED -> msgKeyNotStored
            VoiceSession.SaveResult.INVALID_SERVER_URL -> msgBadServer
            VoiceSession.SaveResult.INVALID_LLM_URL -> msgBadLlm
            VoiceSession.SaveResult.INVALID_KEY -> msgBadKey
        }
        scope.launch { snackbar.showSnackbar(message) }
    }

    fun discard() {
        model = currentModel; voice = currentVoice; searchEnabled = currentSearch; serverUrl = currentServerUrl
        thinkingMode = currentThinking; toolsEnabled = currentTools; mediaResolution = currentMediaRes; responseSpeed = currentSpeed
        mode = currentMode; llmBase = currentLlmBase; vision = currentVision; geminiKey = ""; apiKey = ""; saveError = null
    }

    // Permission rows are read again whenever the user comes back (e.g. from system settings)
    val resumes = rememberResumeCount()
    LaunchedEffect(resumes) {
        viewModel.refreshAgentStatus()
        withContext(Dispatchers.IO) {
            com.nik.voiceassistant.data.call.CallAutomationStore.ensureLoaded(context)
            com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore.ensureLoaded(context)
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.m, end = Spacing.m, bottom = if (dirty) 120.dp else Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.m)
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ScreenHeader(stringResource(R.string.settings_title), stringResource(R.string.settings_subtitle))
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        Badge("v${BuildConfig.VERSION_NAME}")
                        Badge(
                            "Gemini Direct",
                            container = MaterialTheme.colorScheme.primaryContainer,
                            content = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Badge(
                            if (shizukuState.serviceBound) "Shizuku HAL Ready" else "Shizuku Off",
                            container = if (shizukuState.serviceBound) NikTheme.extended.successContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            content = if (shizukuState.serviceBound) NikTheme.extended.onSuccessContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // ---- Assistant ----
            item(key = "assistant") {
                SectionCard(stringResource(R.string.section_assistant), Icons.Outlined.RecordVoiceOver) {
                    var nameInput by rememberSaveable { mutableStateOf(assistantName) }
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = {
                            nameInput = it.take(24)
                            if (it.isNotBlank()) viewModel.setAssistantName(it.trim().take(24))
                        },
                        label = { Text(stringResource(R.string.assistant_name)) },
                        supportingText = { Text(stringResource(R.string.assistant_name_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.size(Spacing.s))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${stringResource(R.string.assistant_voice)} (${voices.size})", style = MaterialTheme.typography.labelLarge)
                            Text("Selected: $voice", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (voicesLoading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else TextButton(onClick = {
                            viewModel.refreshLiveVoices(voiceFilter) { ok ->
                                scope.launch { snackbar.showSnackbar(if (ok) "Voices updated from Live API" else "Couldn't refresh voices") }
                            }
                        }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.models_refresh))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        listOf(
                            "named" to "Named",
                            "hi-IN" to "Hindi",
                            "en-IN" to "India (EN)"
                        ).forEach { (key, label) ->
                            FilterChip(
                                selected = voiceFilter == key,
                                onClick = {
                                    voiceQuery = ""
                                    showAllVoices = false
                                    viewModel.refreshLiveVoices(key)
                                },
                                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.weight(1f).heightIn(min = 40.dp)
                            )
                        }
                    }
                    if (voices.size > 9) {
                        Spacer(Modifier.size(Spacing.xs))
                        OutlinedTextField(
                            value = voiceQuery,
                            onValueChange = { voiceQuery = it },
                            label = { Text("Search voices") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(Modifier.size(Spacing.xs))
                    val filteredVoices = remember(voices, voiceQuery, voice) {
                        val q = voiceQuery.trim().lowercase()
                        val list = if (q.isEmpty()) voices else voices.filter {
                            it.id.lowercase().contains(q) || it.displayName.lowercase().contains(q) || it.meta.lowercase().contains(q)
                        }
                        if (list.any { it.id == voice }) list else listOf(com.nik.voiceassistant.VoiceOption(voice, voice)) + list
                    }
                    val visibleVoices = if (voiceQuery.isNotBlank() || showAllVoices || filteredVoices.size <= 12) {
                        filteredVoices
                    } else {
                        val top = filteredVoices.take(12)
                        if (top.any { it.id == voice }) top else (top.dropLast(1) + filteredVoices.first { it.id == voice })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        val detectedGender = remember(voice, voices, voiceGenderOverride) {
                            val meta = voices.firstOrNull { it.id.equals(voice, ignoreCase = true) }?.meta
                            com.nik.voiceassistant.audio.VoicePersonaLogic.resolveGender(
                                voiceId = voice,
                                voiceMeta = meta,
                                override = com.nik.voiceassistant.audio.VoicePersonaLogic.GenderOverride.fromKey(voiceGenderOverride)
                            )
                        }
                        Text(
                            "Speaking grammar (${detectedGender.label}):",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        com.nik.voiceassistant.audio.VoicePersonaLogic.GenderOverride.entries.forEach { opt ->
                            FilterChip(
                                selected = voiceGenderOverride.equals(opt.key, ignoreCase = true),
                                onClick = { viewModel.setVoiceGenderOverride(opt.key) },
                                label = { Text(opt.label, maxLines = 1) },
                                modifier = Modifier.heightIn(min = 34.dp)
                            )
                        }
                    }
                    Spacer(Modifier.size(Spacing.xs))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                    ) {
                        Text(
                            "Preview voice in:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        listOf(
                            VoicePreviewPlayer.PreviewLang.EN to "English",
                            VoicePreviewPlayer.PreviewLang.HI to "हिंदी"
                        ).forEach { (lang, label) ->
                            FilterChip(
                                selected = previewLang == lang,
                                onClick = { previewLangName = lang.name },
                                label = { Text(label, maxLines = 1) },
                                modifier = Modifier.heightIn(min = 36.dp)
                            )
                        }
                    }
                    Spacer(Modifier.size(Spacing.xs))
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        visibleVoices.forEach { v ->
                            val selected = voice == v.id
                            val isLoadingThis = previewState.isLoading(v.id, previewLang)
                            val isPlayingThis = previewState.isPlaying(v.id, previewLang)
                            val isLoadingEn = previewState.isLoading(v.id, VoicePreviewPlayer.PreviewLang.EN)
                            val isPlayingEn = previewState.isPlaying(v.id, VoicePreviewPlayer.PreviewLang.EN)
                            val isLoadingHi = previewState.isLoading(v.id, VoicePreviewPlayer.PreviewLang.HI)
                            val isPlayingHi = previewState.isPlaying(v.id, VoicePreviewPlayer.PreviewLang.HI)
                            Surface(
                                onClick = { voice = v.id },
                                shape = MaterialTheme.shapes.medium,
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                                tonalElevation = if (selected) 2.dp else 0.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = Spacing.s, end = Spacing.xs, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            v.displayName,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (v.meta.isNotBlank()) {
                                            Text(
                                                v.meta,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (selected) {
                                        TextButton(
                                            onClick = {
                                                previewLangName = VoicePreviewPlayer.PreviewLang.EN.name
                                                VoicePreviewPlayer.toggle(
                                                    context, v.id, VoicePreviewPlayer.PreviewLang.EN, model, assistantName, ownerName
                                                ) { err -> scope.launch { snackbar.showSnackbar(err) } }
                                            },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            if (isLoadingEn) {
                                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                            } else {
                                                Icon(
                                                    if (isPlayingEn) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                                                    contentDescription = "Preview in English",
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            Spacer(Modifier.width(2.dp))
                                            Text("EN", style = MaterialTheme.typography.labelSmall)
                                        }
                                        TextButton(
                                            onClick = {
                                                previewLangName = VoicePreviewPlayer.PreviewLang.HI.name
                                                VoicePreviewPlayer.toggle(
                                                    context, v.id, VoicePreviewPlayer.PreviewLang.HI, model, assistantName, ownerName
                                                ) { err -> scope.launch { snackbar.showSnackbar(err) } }
                                            },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            if (isLoadingHi) {
                                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                            } else {
                                                Icon(
                                                    if (isPlayingHi) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                                                    contentDescription = "Preview in Hindi",
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            Spacer(Modifier.width(2.dp))
                                            Text("HI", style = MaterialTheme.typography.labelSmall)
                                        }
                                    } else {
                                        IconButton(
                                            onClick = {
                                                VoicePreviewPlayer.toggle(
                                                    context, v.id, previewLang, model, assistantName, ownerName
                                                ) { err -> scope.launch { snackbar.showSnackbar(err) } }
                                            }
                                        ) {
                                            if (isLoadingThis) {
                                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                            } else {
                                                Icon(
                                                    if (isPlayingThis) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                                                    contentDescription = "Preview ${v.displayName} in ${previewLang.label}",
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (voiceQuery.isBlank() && filteredVoices.size > 12) {
                        TextButton(onClick = { showAllVoices = !showAllVoices }) {
                            Text(if (showAllVoices) "Show fewer voices" else "Show all ${filteredVoices.size} voices")
                        }
                    }
                }
            }

            // ---- Voice & Automation Behavior ----
            item(key = "behavior") {
                SectionCard("Voice & Performance", Icons.Outlined.Psychology) {
                    SwitchRow(
                        stringResource(R.string.wake_word_title, assistantName), isWakeWordEnabled, { viewModel.setWakeWordEnabled(it) },
                        description = stringResource(R.string.wake_word_desc)
                    )
                    SwitchRow(
                        stringResource(R.string.auto_start_title), policy.autoStartOnOpen,
                        { on -> viewModel.updatePolicy { it.copy(autoStartOnOpen = on) } },
                        description = stringResource(R.string.auto_start_desc)
                    )
                    SwitchRow(
                        stringResource(R.string.auto_sleep_title), autoSleep, { viewModel.setAutoSleep(it) },
                        description = stringResource(R.string.auto_sleep_desc)
                    )
                    SwitchRow(
                        stringResource(R.string.auto_mute_title), autoMute, { viewModel.setAutoMute(it) },
                        description = stringResource(R.string.auto_mute_desc, assistantName)
                    )
                    SwitchRow(
                        "Fast Action Mode", fastActionMode, { viewModel.setFastActionMode(it) },
                        description = "Act silently — no step-by-step narration while working; speaks only the final result. Actions also fire without waiting for speech to finish."
                    )
                    SwitchRow(
                        "Instant Fast-Path Router (0ms)",
                        policy.fastPathRouterEnabled,
                        { on -> viewModel.updatePolicy { it.copy(fastPathRouterEnabled = on) } },
                        description = "Runs instant local commands (flashlight, Wi-Fi, Bluetooth, dark mode, volume, media, open app, time) in <20ms with zero cloud delay."
                    )
                    SwitchRow(
                        "Voice call audio mode", callAudioMode, { viewModel.setCallAudioMode(it) },
                        description = "On (recommended): uses hardware echo cancellation so you can talk and interrupt anytime in real time, and routes to the main speaker."
                    )
                    SwitchRow(
                        "Allow assistant during phone calls (Beta)",
                        allowAssistantDuringCalls,
                        { viewModel.setAllowAssistantDuringCalls(it) },
                        description = "Experimental: keeps assistant active during a cellular call (uses Shizuku IN_CALL_MUSIC uplink when connected)."
                    )
                }
            }

            // ---- AI Call Handoff & Privacy ----
            item(key = "call_assistant") {
                SectionCard("Call Assistant & Privacy", Icons.Outlined.RecordVoiceOver) {
                    SwitchRow(
                        "Away Mode (auto-answer ringing calls)",
                        handoffState.awayMode,
                        { com.nik.voiceassistant.service.CallHandoffController.setAwayMode(it) },
                        description = "When you don't pick up, Shiv answers incoming calls automatically after the delay below and sends you a summary."
                    )
                    if (handoffState.awayMode) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                        ) {
                            Text(
                                "Auto-answer delay: ${handoffState.autoAnswerDelaySec}s",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            listOf(5, 10, 12, 20, 30).forEach { sec ->
                                FilterChip(
                                    selected = handoffState.autoAnswerDelaySec == sec,
                                    onClick = { com.nik.voiceassistant.service.CallHandoffController.setAutoAnswerDelaySec(sec) },
                                    label = { Text("${sec}s") }
                                )
                            }
                        }
                    }
                    SwitchRow(
                        "Auto-mute my mic when Shiv talks",
                        handoffState.muteUserMic,
                        { com.nik.voiceassistant.service.CallHandoffController.setMuteUserMic(it) },
                        description = "Recommended: mutes your phone mic (via AudioManager + Shizuku) while Shiv handles the call so room noise doesn't leak to the caller. Auto-unmutes when you tap Take Over."
                    )
                    SwitchRow(
                        "Silent caller volume while Shiv talks",
                        handoffState.silentCallerVolume,
                        { com.nik.voiceassistant.service.CallHandoffController.setSilentCallerVolume(it) },
                        description = "Lowers in-call earpiece/speaker volume to minimum while Shiv handles the call so nearby people can't hear the caller. Auto-restores when you take over or hang up."
                    )
                    Text(
                        "Initial call language",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Language Shiv uses to greet the caller first.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                    ) {
                        com.nik.voiceassistant.service.CallHandoffController.CallLanguage.entries.forEach { lang ->
                            FilterChip(
                                selected = handoffState.initialLanguage == lang,
                                onClick = { com.nik.voiceassistant.service.CallHandoffController.setInitialLanguage(lang) },
                                label = { Text(lang.label) }
                            )
                        }
                    }
                    SwitchRow(
                        "Auto-match caller's language",
                        handoffState.autoMatchLanguage,
                        { com.nik.voiceassistant.service.CallHandoffController.setAutoMatchLanguage(it) },
                        description = "Starts in ${handoffState.initialLanguage.label}, then smoothly switches between English, Hindi, and Hinglish to match whichever language the caller speaks."
                    )
                    SwitchRow(
                        "Say \"Hello?\" first & wait for caller",
                        handoffState.waitForCallerHello,
                        { com.nik.voiceassistant.service.CallHandoffController.setWaitForCallerHello(it) },
                        description = "On pickup, Shiv says only \"Hello?\" and waits for a reply (asks \"Can you hear me?\" once if silent) before introducing itself."
                    )
                    SwitchRow(
                        "Never share my phone number",
                        handoffState.neverShareNumber,
                        { com.nik.voiceassistant.service.CallHandoffController.setNeverShareNumber(it) },
                        description = "Hard privacy rule: Shiv never reveals, confirms, or repeats your phone number to any caller."
                    )
                    SwitchRow(
                        "Block bank / OTP / verification calls",
                        handoffState.blockSensitiveCalls,
                        { com.nik.voiceassistant.service.CallHandoffController.setBlockSensitiveCalls(it) },
                        description = "Recommended: auto-pauses Shiv and shows a warning alert if a caller mentions OTP, bank account, card, UPI PIN, KYC, or verification codes."
                    )
                    SwitchRow(
                        "Auto-disconnect when done or too long",
                        handoffState.autoDisconnect,
                        { com.nik.voiceassistant.service.CallHandoffController.setAutoDisconnect(it) },
                        description = "Shiv says a polite goodbye and hangs up automatically once the conversation ends (or when the max duration below is reached)."
                    )
                    if (handoffState.autoDisconnect) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                        ) {
                            Text(
                                "Max call time: ${handoffState.maxCallDurationMin} min",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            listOf(2, 3, 5, 10).forEach { min ->
                                FilterChip(
                                    selected = handoffState.maxCallDurationMin == min,
                                    onClick = { com.nik.voiceassistant.service.CallHandoffController.setMaxCallDurationMin(min) },
                                    label = { Text("${min}m") }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = ownerName,
                        onValueChange = {
                            ownerName = it.take(32)
                            com.nik.voiceassistant.service.CallHandoffController.setOwnerName(ownerName)
                        },
                        label = { Text("Your name (for Shiv's call greeting)") },
                        placeholder = { Text("Nikhil") },
                        supportingText = { Text("Shiv tells callers it is ${ownerName.ifBlank { "Nikhil" }}'s assistant.") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = greetingNote,
                        onValueChange = {
                            greetingNote = it
                            com.nik.voiceassistant.service.CallHandoffController.setCallGreetingNote(it)
                        },
                        label = { Text("Shiv call greeting note (optional)") },
                        placeholder = { Text("e.g. I'm in a meeting until 5 PM") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    Text("Call Recordings & History", style = MaterialTheme.typography.labelLarge)
                    val recordsVersion by com.nik.voiceassistant.data.call.CallSummaryStore.recordsVersion.collectAsState()
                    val callStats by produceState(0 to 0L, recordsVersion) {
                        withContext(Dispatchers.IO) {
                            val count = com.nik.voiceassistant.data.call.CallSummaryStore.getAll(context).size
                            val bytes = com.nik.voiceassistant.data.call.CallSummaryStore.totalStorageBytes(context)
                            value = count to bytes
                        }
                    }
                    val callCount = callStats.first
                    val storageBytes = callStats.second
                    val storageLabel = remember(storageBytes) {
                        when {
                            storageBytes < 1024L -> "$storageBytes B"
                            storageBytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", storageBytes / 1024.0)
                            else -> String.format(java.util.Locale.US, "%.1f MB", storageBytes / (1024.0 * 1024.0))
                        }
                    }
                    FilledTonalButton(
                        onClick = {
                            context.startActivity(
                                Intent(context, com.nik.voiceassistant.ui.CallHistoryActivity::class.java)
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Manage All Call Recordings ($callCount • $storageLabel)")
                    }
                    Text(
                        "Recording retention",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Automatically delete call recordings and AI summaries older than this.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                    ) {
                        listOf(7 to "7d", 30 to "30d", 90 to "90d", 0 to "Keep all").forEach { (days, label) ->
                            FilterChip(
                                selected = handoffState.recordingRetentionDays == days,
                                onClick = {
                                    com.nik.voiceassistant.service.CallHandoffController.setRecordingRetentionDays(days)
                                },
                                label = { Text(label) }
                            )
                        }
                    }
                    var showContactPicker by remember { mutableStateOf(false) }
                    val contactsPermLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission()
                    ) { granted ->
                        if (granted) {
                            showContactPicker = true
                        } else {
                            scope.launch { snackbar.showSnackbar("Allow Contacts permission to pick contacts") }
                        }
                    }
                    Text(
                        "Exclude contacts from AI auto-answer",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Away Mode will skip ringing calls from selected contacts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = {
                            val granted = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.READ_CONTACTS
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) showContactPicker = true
                            else contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (handoffState.excludedNumbers.isEmpty()) "Select Contacts to Exclude"
                            else "Edit Excluded Contacts (${handoffState.excludedNumbers.size})"
                        )
                    }
                    if (handoffState.excludedNumbers.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            handoffState.excludedNumbers.sortedBy {
                                com.nik.voiceassistant.service.CallHandoffController.getExcludedDisplayLabel(it).lowercase()
                            }.forEach { num ->
                                val label = com.nik.voiceassistant.service.CallHandoffController.getExcludedDisplayLabel(num)
                                FilterChip(
                                    selected = true,
                                    onClick = {
                                        com.nik.voiceassistant.service.CallHandoffController.removeExcludedNumber(num)
                                    },
                                    label = { Text("$label  ×") }
                                )
                            }
                        }
                    }
                    if (showContactPicker) {
                        com.nik.voiceassistant.ui.components.ContactMultiSelectDialog(
                            initialExcludedNumbers = handoffState.excludedNumbers,
                            initialExcludedLabels = handoffState.excludedLabels,
                            onDismiss = { showContactPicker = false },
                            onConfirm = { picked ->
                                com.nik.voiceassistant.service.CallHandoffController.setExcludedContacts(picked)
                                showContactPicker = false
                            }
                        )
                    }
                }
            }

            // ---- Native Phone Dialer, Pre-Ring Screening & Daily Brief ----
            item(key = "native_telecom_roles") {
                var roleRefreshTick by remember { mutableStateOf(0) }
                val roleLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) { roleRefreshTick++ }
                val isDialer = remember(roleRefreshTick) {
                    com.nik.voiceassistant.telecom.TelecomRoleHelper.isDefaultDialer(context)
                }
                val isScreener = remember(roleRefreshTick) {
                    com.nik.voiceassistant.telecom.TelecomRoleHelper.isCallScreener(context)
                }
                var spamShield by remember {
                    mutableStateOf(com.nik.voiceassistant.telecom.ShivCallScreeningService.isSpamShieldEnabled(context))
                }
                var silenceAway by remember {
                    mutableStateOf(com.nik.voiceassistant.telecom.ShivCallScreeningService.isSilenceUnknownAwayEnabled(context))
                }
                val briefEnabled by com.nik.voiceassistant.service.DailyBriefManager.enabled.collectAsState()

                SectionCard(
                    "Native Dialer, Call Screening & Daily Brief",
                    Icons.Outlined.Shield,
                    subtitle = "Opt-in default phone UI, pre-ring spam shield, and morning/evening digests."
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), modifier = Modifier.fillMaxWidth()) {
                        Badge(if (isDialer) "Default Phone: ON" else "Default Phone: Optional")
                        Badge(if (isScreener) "Call Screening: ON" else "Screener: Optional")
                    }
                    Spacer(Modifier.size(Spacing.s))
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = {
                                runCatching {
                                    roleLauncher.launch(com.nik.voiceassistant.telecom.TelecomRoleHelper.buildDialerRoleIntent(context))
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isDialer) "Phone App Active" else "Set Phone App", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = {
                                runCatching {
                                    roleLauncher.launch(com.nik.voiceassistant.telecom.TelecomRoleHelper.buildScreeningRoleIntent(context))
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isScreener) "Screener Active" else "Set Screener", maxLines = 1)
                        }
                    }
                    Spacer(Modifier.size(Spacing.s))
                    SwitchRow(
                        "Block telemarketer prefixes (140 / 1800)",
                        spamShield,
                        {
                            spamShield = it
                            com.nik.voiceassistant.telecom.ShivCallScreeningService.setSpamShieldEnabled(context, it)
                        },
                        description = "Pre-ring screening rejects unknown 140/1800 spam calls before your phone rings."
                    )
                    SwitchRow(
                        "Silence unknown callers when Away Mode is ON",
                        silenceAway,
                        {
                            silenceAway = it
                            com.nik.voiceassistant.telecom.ShivCallScreeningService.setSilenceUnknownAwayEnabled(context, it)
                        },
                        description = "Unknown callers matching an auto-answer rule are screened silently straight to Shiv."
                    )
                    SwitchRow(
                        "Morning & Evening Shiv Daily Brief (9 AM / 8 PM)",
                        briefEnabled,
                        { com.nik.voiceassistant.service.DailyBriefManager.setEnabled(context, it) },
                        description = "Summarizes today's Shiv calls, open action items, WhatsApp replies, and calendar events."
                    )
                }
            }

            // ---- Quick Call & WhatsApp Rules Hub (links straight to Automations Tab) ----
            item(key = "rules_hub") {
                val waEnabled by com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore.masterEnabled.collectAsState()
                val waRules by com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore.rules.collectAsState()
                val callRules by com.nik.voiceassistant.data.call.CallAutomationStore.incomingRules.collectAsState()
                val scheduledCalls by com.nik.voiceassistant.data.call.CallAutomationStore.scheduledCalls.collectAsState()
                SectionCard(
                    "Call & WhatsApp Rules",
                    Icons.Outlined.SystemUpdateAlt,
                    subtitle = "Configure per-caller rules, scheduled outgoing calls, personal WhatsApp auto-replies & opt-in groups."
                ) {
                    SwitchRow(
                        "WhatsApp Auto-Reply Bot",
                        waEnabled,
                        { com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore.setMasterEnabled(context, it) },
                        description = "Personal chats only by default; groups stay blocked unless you add an explicit group rule."
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Badge("${callRules.count { it.enabled }} Call Rules")
                        Badge("${scheduledCalls.count { it.enabled }} Scheduled")
                        Badge("${waRules.count { it.enabled }} WA Rules")
                    }
                    Spacer(Modifier.size(Spacing.s))
                    FilledTonalButton(
                        onClick = onNavigateToAutomations,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open Full Rules & Automations Hub")
                    }
                }
            }

            // ---- Shizuku Audio HAL & Probes (Collapsed by default for instant Settings load) ----
            item(key = "shizuku_probes") {
                var showShizukuDiagnostics by rememberSaveable { mutableStateOf(false) }
                SectionCard(
                    "Shizuku Audio HAL & Probes",
                    Icons.Outlined.Security,
                    subtitle = if (shizukuState.serviceBound) "UID 2000 shell connected — 24kHz call audio active" else "Not connected — tap to configure or run diagnostics"
                ) {
                    TextButton(
                        onClick = { showShizukuDiagnostics = !showShizukuDiagnostics },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) {
                        Text(if (showShizukuDiagnostics) "Hide Diagnostics & Probes" else "Show Diagnostics, HAL Probe & Webhook")
                    }
                    if (showShizukuDiagnostics) {
                        Spacer(Modifier.size(Spacing.xs))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (micProbeRunning) return@OutlinedButton
                                    micProbeRunning = true
                                    scope.launch {
                                        micProbeReport = viewModel.runInCallMicProbe()
                                        micProbeRunning = false
                                    }
                                },
                                enabled = !micProbeRunning,
                                modifier = Modifier.weight(1f)
                            ) {
                                if (micProbeRunning) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(Spacing.s))
                                    Text("Testing mic sources…")
                                } else {
                                    Text("Test In-Call Mic (Moto / Device Check)")
                                }
                            }
                        }
                        Text(
                            "Tip: Place or answer a phone call first, then tap this button during the call to verify if your device lets the app capture mic audio.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        micProbeReport?.let { report ->
                            Spacer(Modifier.size(Spacing.xs))
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            report.summary,
                                            style = MaterialTheme.typography.labelLarge,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(onClick = {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("InCallMicProbe", report.rawReport))
                                            scope.launch { snackbar.showSnackbar("Probe report copied") }
                                        }) {
                                            Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy report")
                                        }
                                    }
                                    SelectionContainer {
                                        Text(
                                            report.rawReport,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    Text("Shizuku Direct Call Audio (Non-Root Test)", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "Uses UID 2000 (com.android.shell) via Shizuku to test MODE_CALL_REDIRECT / USAGE_CALL_ASSISTANT uplink injection and bypass hardware AEC.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.size(Spacing.xs))
                    val shizukuStatusText = buildString {
                        append(if (shizukuState.installed) "App: Installed" else "App: Not installed")
                        append("  •  ")
                        append(if (shizukuState.binderAlive) "Running" else "Stopped")
                        append("  •  ")
                        append(if (shizukuState.permissionGranted) "Permitted" else "No perm")
                        append("  •  ")
                        append(if (shizukuState.serviceBound) "Shell Connected" else "Disconnected")
                    }
                    Text(
                        shizukuStatusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (shizukuState.serviceBound) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.size(Spacing.xs))
                    LaunchedEffect(shizukuState.serviceBound) {
                        com.nik.voiceassistant.shizuku.ShizukuAutoStarter.refreshSnapshot(context)
                    }
                    val autoStartState by com.nik.voiceassistant.shizuku.ShizukuAutoStarter.status.collectAsState()
                    SwitchRow(
                        title = "Auto-start Shizuku after reboot",
                        description = "Uses Wireless Debugging (${if (autoStartState.writeSecureGranted) "WRITE_SECURE_SETTINGS ready" else "connect Shizuku once to self-grant"}) to restart automatically without a PC.\n" +
                            "Note: Android OS blocks Wireless Debugging on pure Mobile Data — connect any Wi-Fi or 2nd-phone hotspot for 5s once per reboot; once started, Shizuku stays running on Mobile Data.\n" +
                            "Wi-Fi: ${if (autoStartState.wifiConnected) "Connected" else "Disconnected"} • Status: ${autoStartState.lastMessage}",
                        checked = autoStartState.enabled,
                        onCheckedChange = { com.nik.voiceassistant.shizuku.ShizukuAutoStarter.setEnabled(context, it) }
                    )
                    Spacer(Modifier.size(Spacing.xs))
                    OutlinedButton(
                        onClick = {
                            if (shizukuBusy) return@OutlinedButton
                            shizukuBusy = true
                            scope.launch {
                                val started = com.nik.voiceassistant.shizuku.ShizukuAutoStarter.triggerAutoStart(
                                    context = context,
                                    reason = "manual_settings",
                                    forceManual = true
                                )
                                shizukuBusy = false
                                snackbar.showSnackbar(
                                    if (started) "Shizuku auto-started & connected"
                                    else com.nik.voiceassistant.shizuku.ShizukuAutoStarter.status.value.lastMessage
                                )
                            }
                        },
                        enabled = !shizukuBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Auto-Start Shizuku Now (Wireless Debugging)")
                    }
                    Spacer(Modifier.size(Spacing.xs))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        OutlinedButton(
                            onClick = {
                                ShizukuCallBridge.refreshState()
                                if (!shizukuState.binderAlive) {
                                    context.packageManager.getLaunchIntentForPackage(ShizukuCallBridge.SHIZUKU_PKG)?.let {
                                        context.startActivity(it)
                                    } ?: scope.launch { snackbar.showSnackbar("Shizuku app is not installed") }
                                } else {
                                    ShizukuCallBridge.bindService()
                                }
                            },
                            enabled = !shizukuBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                when {
                                    !shizukuState.binderAlive -> "Open Shizuku"
                                    !shizukuState.permissionGranted -> "Grant & Connect"
                                    !shizukuState.serviceBound -> "Connect Shell"
                                    else -> "Reconnect"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                if (shizukuBusy) return@OutlinedButton
                                shizukuBusy = true
                                scope.launch {
                                    ShizukuCallBridge.runProbe()
                                    shizukuBusy = false
                                }
                            },
                            enabled = shizukuState.serviceBound && !shizukuBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Probe HAL", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            if (shizukuBusy) return@OutlinedButton
                            shizukuBusy = true
                            scope.launch {
                                ShizukuCallBridge.runVoipProbe()
                                shizukuBusy = false
                            }
                        },
                        enabled = shizukuState.serviceBound && !shizukuBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Probe WhatsApp / VoIP AudioPolicy (RX + TX)")
                    }
                    OutlinedButton(
                        onClick = {
                            if (shizukuBusy) return@OutlinedButton
                            shizukuBusy = true
                            scope.launch {
                                ShizukuCallBridge.runPrivateMicProbe()
                                val speechRes = com.nik.voiceassistant.VoiceSession.get(context).testNoHoldMutedSpeechCapture()
                                ShizukuCallBridge.appendProbeOutput(speechRes)
                                shizukuBusy = false
                            }
                        },
                        enabled = shizukuState.serviceBound && !shizukuBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Probe Private Mic Isolation (No Hold)")
                    }
                    Spacer(Modifier.size(Spacing.xs))
                    val beepStrategies = listOf(
                        CallAudioInjectionService.STRATEGY_CALL_ASSISTANT_REDIRECT to "Redirect+Asst",
                        CallAudioInjectionService.STRATEGY_CALL_ASSISTANT_DIRECT to "Direct Asst",
                        CallAudioInjectionService.STRATEGY_TELEPHONY_TX_COMM to "Voice→TX",
                        CallAudioInjectionService.STRATEGY_TELEPHONY_TX_ASSISTANT to "Asst→TX",
                        CallAudioInjectionService.STRATEGY_CALL_ASSISTANT_WITH_TX to "Redir+TX"
                    )
                    beepStrategies.chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            row.forEach { (id, label) ->
                                FilterChip(
                                    selected = selectedBeepStrategy == id,
                                    onClick = { selectedBeepStrategy = id },
                                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    modifier = Modifier.weight(1f).heightIn(min = 40.dp)
                                )
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    Spacer(Modifier.size(Spacing.xs))
                    Button(
                        onClick = {
                            if (shizukuBusy) return@Button
                            shizukuBusy = true
                            scope.launch {
                                val res = ShizukuCallBridge.playTestBeep(selectedBeepStrategy, freqHz = 660, durationMs = 3000)
                                shizukuBusy = false
                                snackbar.showSnackbar(res.take(120))
                            }
                        },
                        enabled = shizukuState.serviceBound && !shizukuBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (shizukuBusy) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(Spacing.s))
                            Text("Running Shizuku audio test…")
                        } else {
                            Text("Play 3s Test Beep to Caller")
                        }
                    }
                    if (shizukuState.lastOutput.isNotBlank()) {
                        Spacer(Modifier.size(Spacing.xs))
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("Shizuku Audio Output", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                    IconButton(onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("ShizukuCallAudio", shizukuState.lastOutput))
                                        scope.launch { snackbar.showSnackbar("Shizuku output copied") }
                                    }) {
                                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy output")
                                    }
                                }
                                SelectionContainer {
                                    Text(shizukuState.lastOutput, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    SwitchRow(
                        "Silent Automations", silentAutomations, { viewModel.setSilentAutomations(it) },
                        description = "Background automations (notifications, broadcasts, conditions) run without activating the mic or speaking a reply — they just act and finish quietly."
                    )
                    HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    Text("Local Webhook Server (Port ${com.nik.voiceassistant.service.WebhookServer.PORT})", style = MaterialTheme.typography.labelLarge)
                    Text(
                        when {
                            webhookRunning -> {
                                val ip = com.nik.voiceassistant.service.WebhookServer.localAddress(context)
                                if (ip != null) "Running on http://$ip:${com.nik.voiceassistant.service.WebhookServer.PORT}/webhook/<path>"
                                else "Running on port ${com.nik.voiceassistant.service.WebhookServer.PORT}"
                            }
                            webhookEnabled -> "Enabled — waiting for service start"
                            else -> "Disabled (recommended for security when not using LAN webhooks)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SwitchRow(
                        "Enable Webhook Server",
                        webhookEnabled,
                        { com.nik.voiceassistant.service.WebhookServer.setEnabled(context, it) },
                        description = "Allows devices on the same Wi-Fi/Tailscale network to trigger Webhook macros over local HTTP."
                    )
                    SwitchRow(
                        "Require secret token",
                        webhookRequireSecret,
                        { com.nik.voiceassistant.service.WebhookServer.setRequireSecret(context, it) },
                        description = "Rejects any webhook macro with a blank secret (403 Forbidden) to prevent unauthorized LAN triggers."
                    )
                    } // end showShizukuDiagnostics
                }
            }

            // ---- AI model & search ----
            item(key = "ai_model") {
                SectionCard(stringResource(R.string.section_model), Icons.Outlined.Psychology) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.model_live), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        if (modelsLoading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else TextButton(onClick = {
                            viewModel.refreshLiveModels { ok -> scope.launch { snackbar.showSnackbar(if (ok) msgModels else msgModelsFailed) } }
                        }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(Spacing.xs))
                            Text(stringResource(R.string.models_refresh))
                        }
                    }
                    models.forEach { opt ->
                        RadioRow(
                            title = opt.displayName,
                            selected = model == opt.id,
                            onSelect = { model = opt.id },
                            description = opt.description,
                            badge = opt.badge
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    Text("Thinking mode", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "Controls reasoning depth on Gemini 4 Live, 3.8 Thinking, and 2.5 (Auto = fastest).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.size(Spacing.xs))
                    val thinkingOptions = listOf(
                        "auto" to "Auto",
                        "off" to "Off",
                        "minimal" to "Minimal",
                        "low" to "Low",
                        "medium" to "Medium",
                        "high" to "High"
                    )
                    thinkingOptions.chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            row.forEach { (value, label) ->
                                FilterChip(
                                    selected = thinkingMode == value,
                                    onClick = { thinkingMode = value },
                                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                                )
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    Spacer(Modifier.size(Spacing.s))
                    Text("Voice response speed", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "Fast uses 400ms end-of-speech detection & rapid mic reopen for snappier turns.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.size(Spacing.xs))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        listOf(
                            VoiceSession.SPEED_FAST to "Fast",
                            VoiceSession.SPEED_BALANCED to "Balanced",
                            VoiceSession.SPEED_PATIENT to "Patient"
                        ).forEach { (value, label) ->
                            FilterChip(
                                selected = responseSpeed == value,
                                onClick = { responseSpeed = value },
                                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                            )
                        }
                    }
                    Spacer(Modifier.size(Spacing.s))
                    Text("Media resolution", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "Controls image detail & token speed on Gemini 4 Live / screen frames.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.size(Spacing.xs))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        listOf(
                            VoiceSession.MEDIA_LOW to "Low (Fast)",
                            VoiceSession.MEDIA_MEDIUM to "Medium",
                            VoiceSession.MEDIA_HIGH to "High"
                        ).forEach { (value, label) ->
                            FilterChip(
                                selected = mediaResolution == value,
                                onClick = { mediaResolution = value },
                                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                            )
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    SwitchRow(
                        "Device & agent tools", toolsEnabled, { toolsEnabled = it },
                        description = "Allow tapping, opening apps, reading the screen, and phone actions. Turn off for pure low-latency voice chat."
                    )
                    SwitchRow(
                        stringResource(R.string.search_title), searchEnabled, { searchEnabled = it },
                        description = stringResource(R.string.search_desc)
                    )
                    if (mode == VoiceSession.MODE_DIRECT && toolsEnabled) {
                        SwitchRow(
                            stringResource(R.string.vision_title), vision, { vision = it },
                            description = stringResource(R.string.vision_desc)
                        )
                        HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                        Text(stringResource(R.string.screen_understanding_title), style = MaterialTheme.typography.labelLarge)
                        Text(stringResource(R.string.screen_understanding_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.size(Spacing.xs))
                        RadioRow(
                            stringResource(R.string.screen_understanding_text_only),
                            selected = screenUnderstanding == com.nik.voiceassistant.tools.ScreenVerifier.MODE_TEXT_ONLY,
                            onSelect = { viewModel.setScreenUnderstanding(com.nik.voiceassistant.tools.ScreenVerifier.MODE_TEXT_ONLY) }
                        )
                        RadioRow(
                            stringResource(R.string.screen_understanding_smart),
                            selected = screenUnderstanding == com.nik.voiceassistant.tools.ScreenVerifier.MODE_SMART,
                            onSelect = { viewModel.setScreenUnderstanding(com.nik.voiceassistant.tools.ScreenVerifier.MODE_SMART) }
                        )
                        RadioRow(
                            stringResource(R.string.screen_understanding_every_action),
                            selected = screenUnderstanding == com.nik.voiceassistant.tools.ScreenVerifier.MODE_EVERY_ACTION,
                            onSelect = { viewModel.setScreenUnderstanding(com.nik.voiceassistant.tools.ScreenVerifier.MODE_EVERY_ACTION) }
                        )
                    }
                }
            }

            // ---- Connection & keys (Gemini Direct Voice + Text AI Gateway) ----
            item(key = "connection_keys") {
                SectionCard("Gemini Voice & AI Keys", Icons.Outlined.Cloud) {
                    Text(
                        "Gemini Voice runs directly via Google Gemini Live API using your encrypted Gemini API Key (ultra-low latency, no proxy server).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.size(Spacing.s))
                    SecretField(
                        value = geminiKey, onValueChange = { geminiKey = it; saveError = null }, label = stringResource(R.string.gemini_key),
                        saved = hasGeminiKey, visible = showKeys && securityUnlocked,
                        onToggleVisible = {
                            if (!showKeys && !securityUnlocked) {
                                withSecurityAuth("Reveal API Key") { showKeys = true }
                            } else {
                                showKeys = !showKeys
                            }
                        },
                        onClear = { withSecurityAuth("Clear Gemini API Key") { viewModel.clearKey(SecurePrefs.GEMINI_API_KEY) } },
                        error = saveError == VoiceSession.SaveResult.INVALID_KEY || saveError == VoiceSession.SaveResult.KEY_NOT_STORED
                    )
                    HorizontalDivider(Modifier.padding(vertical = Spacing.m))
                    Text("Text AI Gateway (WhatsApp Replies & Call Summaries)", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.size(Spacing.s))
                    OutlinedTextField(
                        value = llmBase, onValueChange = { llmBase = it; saveError = null },
                        label = { Text(stringResource(R.string.llm_base_url)) },
                        isError = saveError == VoiceSession.SaveResult.INVALID_LLM_URL,
                        supportingText = if (saveError == VoiceSession.SaveResult.INVALID_LLM_URL) {
                            { Text(msgBadLlm) }
                        } else null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.size(Spacing.s))
                    SecretField(
                        value = apiKey, onValueChange = { apiKey = it; saveError = null }, label = stringResource(R.string.llm_key),
                        saved = currentApiKey.isNotBlank(), visible = showKeys && securityUnlocked,
                        onToggleVisible = {
                            if (!showKeys && !securityUnlocked) {
                                withSecurityAuth("Reveal API Key") { showKeys = true }
                            } else {
                                showKeys = !showKeys
                            }
                        },
                        onClear = { withSecurityAuth("Clear LLM Gateway Key") { viewModel.clearKey(SecurePrefs.LLM_API_KEY) } },
                        error = saveError == VoiceSession.SaveResult.INVALID_KEY || saveError == VoiceSession.SaveResult.KEY_NOT_STORED
                    )
                    Spacer(Modifier.size(Spacing.xs))
                    var llmProxyTestMsg by remember { mutableStateOf<String?>(null) }
                    var llmProxyTesting by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                    ) {
                        Text(
                            text = if (currentApiKey.isNotBlank()) {
                                "WhatsApp replies active via ${com.nik.voiceassistant.data.whatsapp.WhatsAppRuleLogic.normalizeGatewayChatUrl(currentLlmBase)}"
                            } else {
                                "LLM Key missing — save LLM Key to route WhatsApp replies via ai.nik6348.in"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (currentApiKey.isNotBlank()) NikTheme.extended.success else MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                if (llmProxyTesting) return@OutlinedButton
                                llmProxyTesting = true
                                scope.launch {
                                    llmProxyTestMsg = com.nik.voiceassistant.service.WhatsAppAutoReplyEngine.testLlmGateway(context)
                                    llmProxyTesting = false
                                }
                            },
                            enabled = !llmProxyTesting
                        ) {
                            Text(if (llmProxyTesting) "Testing…" else "Test Proxy")
                        }
                    }
                    if (!llmProxyTestMsg.isNullOrBlank()) {
                        Spacer(Modifier.size(Spacing.xs))
                        Text(
                            llmProxyTestMsg!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.size(Spacing.s))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Lock, contentDescription = null, tint = NikTheme.extended.success, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(Spacing.s))
                        Text(stringResource(R.string.keys_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            // ---- Safety & privacy ----
            item {
                SectionCard(stringResource(R.string.section_safety), Icons.Outlined.Shield, subtitle = stringResource(R.string.safety_subtitle)) {
                    Text(stringResource(R.string.confirm_title), style = MaterialTheme.typography.labelLarge)
                    RadioRow(
                        stringResource(R.string.confirm_relaxed), policy.confirmLevel == AgentPolicy.ConfirmLevel.RELAXED,
                        {
                            withSecurityAuth("Lower Confirmation Level") {
                                viewModel.updatePolicy { it.copy(confirmLevel = AgentPolicy.ConfirmLevel.RELAXED) }
                            }
                        },
                        description = stringResource(R.string.confirm_relaxed_desc)
                    )
                    RadioRow(
                        stringResource(R.string.confirm_balanced), policy.confirmLevel == AgentPolicy.ConfirmLevel.BALANCED,
                        { viewModel.updatePolicy { it.copy(confirmLevel = AgentPolicy.ConfirmLevel.BALANCED) } },
                        description = stringResource(R.string.confirm_balanced_desc),
                        badge = stringResource(R.string.recommended)
                    )
                    RadioRow(
                        stringResource(R.string.confirm_strict), policy.confirmLevel == AgentPolicy.ConfirmLevel.STRICT,
                        { viewModel.updatePolicy { it.copy(confirmLevel = AgentPolicy.ConfirmLevel.STRICT) } },
                        description = stringResource(R.string.confirm_strict_desc)
                    )
                    HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    SwitchRow(
                        "Biometric lock for sensitive data",
                        policy.biometricLockSensitive,
                        { enable ->
                            if (enable) {
                                viewModel.updatePolicy { it.copy(biometricLockSensitive = true) }
                            } else {
                                withSecurityAuth("Disable Biometric Lock", forcePrompt = true) {
                                    viewModel.updatePolicy { it.copy(biometricLockSensitive = false) }
                                    securityUnlocked = true
                                }
                            }
                        },
                        description = "Require fingerprint or PIN to open Call Recordings, reveal/edit API keys, change lock PIN, or lower confirmation guard."
                    )
                    SwitchRow(
                        "Prompt-injection taint shield",
                        policy.taintGuardEnabled,
                        { on -> viewModel.updatePolicy { it.copy(taintGuardEnabled = on) } },
                        description = "Require your OK before calls, SMS, unlocks, or webhooks after AI reads third-party apps, notifications, or websites."
                    )
                    HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    SwitchRow(
                        stringResource(R.string.mask_title), policy.maskSensitiveScreen,
                        { on -> viewModel.updatePolicy { it.copy(maskSensitiveScreen = on) } },
                        description = stringResource(R.string.mask_desc)
                    )
                    HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    SwitchRow(
                        stringResource(R.string.save_history_title), policy.saveHistory,
                        { on -> viewModel.updatePolicy { it.copy(saveHistory = on) } },
                        description = stringResource(R.string.save_history_desc)
                    )
                    Text(stringResource(R.string.history_keep_for), style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.size(Spacing.s))
                    RetentionPicker(listOf(7, 30, 90, 0), policy.historyDays, { d -> viewModel.updatePolicy { it.copy(historyDays = d) } }, enabled = policy.saveHistory)
                    Spacer(Modifier.size(Spacing.s))
                    DangerButton(stringResource(R.string.delete_all_conversations), Icons.Outlined.DeleteForever) { confirmClearHistory = true }
                    HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    val memoryFactCount by com.nik.voiceassistant.data.memory.MemoryStore.factCount.collectAsState()
                    LaunchedEffect(resumes) {
                        com.nik.voiceassistant.data.memory.MemoryStore.refreshCount(context)
                    }
                    Text(
                        "Encrypted long-term AI memory: $memoryFactCount saved facts",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.size(Spacing.xs))
                    DangerButton("Clear AI Long-Term Memory", Icons.Outlined.DeleteForever) {
                        withSecurityAuth("Clear AI Memory") {
                            com.nik.voiceassistant.data.memory.MemoryStore.clearAll(context)
                            scope.launch { snackbar.showSnackbar("Cleared encrypted AI memory") }
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                    SwitchRow(
                        stringResource(R.string.save_logs_title), policy.saveActivityLogs,
                        { on -> viewModel.updatePolicy { it.copy(saveActivityLogs = on) } },
                        description = stringResource(R.string.save_logs_desc)
                    )
                    SwitchRow(
                        stringResource(R.string.log_screen_title), policy.logScreenContents,
                        { on -> viewModel.updatePolicy { it.copy(logScreenContents = on) } },
                        description = stringResource(R.string.log_screen_desc)
                    )
                    Text(stringResource(R.string.logs_keep_for), style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.size(Spacing.s))
                    RetentionPicker(listOf(1, 7, 30, 0), policy.logRetentionDays, { d -> viewModel.updatePolicy { it.copy(logRetentionDays = d) } }, enabled = policy.saveActivityLogs)
                    if (otlpEndpoint.isNotBlank()) {
                        Spacer(Modifier.size(Spacing.s))
                        Text(
                            stringResource(R.string.storage_exported_to, otlpEndpoint),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                    Spacer(Modifier.size(Spacing.s))
                    DangerButton(stringResource(R.string.delete_activity_logs), Icons.Outlined.Delete) { confirmClearLogs = true }
                }
            }

            // ---- Screen unlock ----
            item {
                UnlockSection(
                    viewModel = viewModel,
                    resumes = resumes,
                    securityUnlocked = securityUnlocked,
                    onRequireAuth = { title, action -> withSecurityAuth(title, action = action) },
                    onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } }
                )
            }

            // ---- Payment apps ----
            item { PaymentSection(context, resumes) { showAdbHelp = true } }

            // ---- Webhook server ----
            item { WebhookSection(context) }

            // ---- System permissions ----
            item {
                val overlayOk = remember(resumes) { Settings.canDrawOverlays(context) }
                val micOk = remember(resumes) { granted(context, Manifest.permission.RECORD_AUDIO) }
                val notifyOk = remember(resumes) {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || granted(context, Manifest.permission.POST_NOTIFICATIONS)
                }
                val notificationAccessOk = remember(resumes) { MacroNotificationListener.isEnabled(context) }
                val smsOk = remember(resumes) {
                    granted(context, Manifest.permission.READ_SMS) && granted(context, Manifest.permission.RECEIVE_SMS)
                }
                SectionCard(stringResource(R.string.section_permissions), Icons.Outlined.Security) {
                    PermissionRow(stringResource(R.string.perm_accessibility), stringResource(R.string.perm_accessibility_desc), isAgentEnabled) {
                        open(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    PermissionRow(
                        "Notification access",
                        "Required so Shiv can read incoming messages (WhatsApp, SMS, apps) and trigger message automations.",
                        notificationAccessOk
                    ) {
                        open(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                    PermissionRow(
                        "SMS access",
                        "Read incoming SMS messages and run SMS automations.",
                        smsOk
                    ) {
                        open(context, appDetails(context))
                    }
                    PermissionRow(stringResource(R.string.perm_overlay), stringResource(R.string.perm_overlay_desc), overlayOk) {
                        open(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                    }
                    PermissionRow(stringResource(R.string.perm_mic), stringResource(R.string.perm_mic_desc), micOk) {
                        open(context, appDetails(context))
                    }
                    PermissionRow(stringResource(R.string.perm_notifications), stringResource(R.string.perm_notifications_desc), notifyOk) {
                        open(context, appDetails(context))
                    }
                }
            }

            // ---- Production OTA Updates & Crash Watchdog ----
            item {
                ProductionSection(context, resumes) { msg ->
                    scope.launch { snackbar.showSnackbar(msg) }
                }
            }
        }

        // Unsaved changes: Save / Discard, above the snackbar
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            SnackbarHost(snackbar, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            AnimatedVisibility(dirty, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = 6.dp,
                    tonalElevation = 3.dp,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth().padding(Spacing.s)
                ) {
                    Row(Modifier.padding(start = Spacing.m, end = Spacing.s, top = Spacing.s, bottom = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.unsaved_changes), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = ::discard) { Text(stringResource(R.string.action_discard)) }
                        Spacer(Modifier.width(Spacing.xs))
                        Button(onClick = ::save) { Text(stringResource(R.string.action_save)) }
                    }
                }
            }
        }
    }

    if (confirmClearHistory) {
        ConfirmDialog(
            title = stringResource(R.string.delete_all_conversations_title),
            message = stringResource(R.string.delete_all_conversations_body),
            confirmLabel = stringResource(R.string.action_delete_all),
            dismissLabel = stringResource(R.string.action_cancel),
            icon = Icons.Outlined.DeleteForever,
            onConfirm = {
                confirmClearHistory = false
                viewModel.clearAllHistory()
                scope.launch { snackbar.showSnackbar(context.getString(R.string.conversations_deleted)) }
            },
            onDismiss = { confirmClearHistory = false }
        )
    }
    if (confirmClearLogs) {
        ConfirmDialog(
            title = stringResource(R.string.delete_activity_logs_title),
            message = stringResource(R.string.delete_activity_logs_body),
            confirmLabel = stringResource(R.string.action_delete_all),
            dismissLabel = stringResource(R.string.action_cancel),
            icon = Icons.Outlined.Delete,
            onConfirm = {
                confirmClearLogs = false
                AgentTrace.clearAll()
                scope.launch { snackbar.showSnackbar(context.getString(R.string.logs_deleted)) }
            },
            onDismiss = { confirmClearLogs = false }
        )
    }
    if (showAdbHelp) {
        val command = "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"
        AlertDialog(
            onDismissRequest = { showAdbHelp = false },
            title = { Text(stringResource(R.string.adb_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.adb_body))
                    Spacer(Modifier.size(Spacing.s))
                    Surface(color = NikTheme.extended.codeBackground, shape = MaterialTheme.shapes.small) {
                        SelectionContainer {
                            Text(command, color = NikTheme.extended.codeText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(Spacing.s))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("adb", command))
                    showAdbHelp = false
                }) { Text(stringResource(R.string.action_copy)) }
            },
            dismissButton = { TextButton(onClick = { showAdbHelp = false }) { Text(stringResource(R.string.action_close)) } }
        )
    }
}

@Composable
private fun UnlockSection(
    viewModel: VoiceAssistantViewModel,
    resumes: Int,
    securityUnlocked: Boolean,
    onRequireAuth: (String, () -> Unit) -> Unit,
    onMessage: (String) -> Unit
) {
    // Read again on resume: the app turns auto-unlock off by itself after failed unlocks
    var lockType by remember(resumes) { mutableStateOf(viewModel.lockType()) }
    var credentialSaved by remember(resumes, lockType) {
        mutableStateOf(if (lockType == SecurePrefs.LockType.PATTERN) viewModel.hasPattern() else viewModel.hasPin())
    }
    var autoUnlock by remember(resumes) { mutableStateOf(viewModel.isAutoUnlockEnabled()) }
    // Nothing saved yet: show the picker straight away. Already set up: show only the matching type,
    // a "Change" link reveals the other two instead of all three always competing for attention.
    var showTypePicker by remember(resumes) { mutableStateOf(!credentialSaved) }
    var pinInput by remember(lockType) { mutableStateOf("") }
    val pinSavedMsg = stringResource(R.string.pin_saved)
    val pinFailedMsg = stringResource(R.string.pin_failed)
    val passwordSavedMsg = stringResource(R.string.password_saved)
    val passwordFailedMsg = stringResource(R.string.password_failed)
    val patternSavedMsg = stringResource(R.string.pattern_saved)
    val patternFailedMsg = stringResource(R.string.pattern_failed)

    fun selectLockType(type: SecurePrefs.LockType) {
        lockType = type
        viewModel.setLockType(type)
    }

    SectionCard(stringResource(R.string.section_unlock), Icons.Outlined.LockOpen) {
        if (!securityUnlocked) {
            Text(
                "Biometric lock active — fingerprint or PIN required before changing Auto-Unlock or credentials.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = Spacing.xs)
            )
        }
        SwitchRow(
            stringResource(R.string.unlock_title), autoUnlock,
            { enable ->
                onRequireAuth(if (enable) "Enable Auto-Unlock" else "Disable Auto-Unlock") {
                    autoUnlock = enable
                    viewModel.setAutoUnlock(enable)
                }
            },
            description = stringResource(if (credentialSaved) R.string.unlock_desc else R.string.unlock_needs_pin),
            enabled = credentialSaved
        )
        if (autoUnlock) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.s)
            ) {
                Row(Modifier.padding(Spacing.m - 4.dp), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Outlined.WarningAmber, contentDescription = null)
                    Spacer(Modifier.width(Spacing.s))
                    Text(stringResource(R.string.unlock_warning), style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            Text(stringResource(R.string.unlock_off_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.size(Spacing.s))
        }

        if (showTypePicker) {
            Text(stringResource(R.string.lock_type_title), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.size(Spacing.xs))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                FilterChip(
                    selected = lockType == SecurePrefs.LockType.PIN, onClick = { selectLockType(SecurePrefs.LockType.PIN) },
                    label = { Text(stringResource(R.string.lock_type_pin)) }, modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = lockType == SecurePrefs.LockType.PASSWORD, onClick = { selectLockType(SecurePrefs.LockType.PASSWORD) },
                    label = { Text(stringResource(R.string.lock_type_password)) }, modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = lockType == SecurePrefs.LockType.PATTERN, onClick = { selectLockType(SecurePrefs.LockType.PATTERN) },
                    label = { Text(stringResource(R.string.lock_type_pattern)) }, modifier = Modifier.weight(1f)
                )
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.lock_type_title) + ": " + stringResource(
                        when (lockType) {
                            SecurePrefs.LockType.PIN -> R.string.lock_type_pin
                            SecurePrefs.LockType.PASSWORD -> R.string.lock_type_password
                            SecurePrefs.LockType.PATTERN -> R.string.lock_type_pattern
                        }
                    ),
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { showTypePicker = true }) { Text(stringResource(R.string.action_change)) }
            }
        }
        Spacer(Modifier.size(Spacing.s))

        when (lockType) {
            SecurePrefs.LockType.PIN -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.device_pin), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    if (credentialSaved) Badge(stringResource(R.string.pin_saved_badge), container = NikTheme.extended.successContainer, content = NikTheme.extended.onSuccessContainer)
                }
                Spacer(Modifier.size(Spacing.xs))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { if (it.all(Char::isDigit) && it.length <= 12) pinInput = it },
                        label = { Text(stringResource(if (credentialSaved) R.string.pin_replace else R.string.pin_enter)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(Spacing.s))
                    Button(
                        onClick = {
                            onRequireAuth("Save Device PIN") {
                                val ok = viewModel.savePin(pinInput)
                                pinInput = ""
                                credentialSaved = viewModel.hasPin()
                                if (ok) showTypePicker = false
                                onMessage(if (ok) pinSavedMsg else pinFailedMsg)
                            }
                        },
                        enabled = pinInput.length >= 4
                    ) { Text(stringResource(R.string.action_save)) }
                }
                Text(stringResource(R.string.pin_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
            }

            SecurePrefs.LockType.PASSWORD -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.device_password), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    if (credentialSaved) Badge(stringResource(R.string.pin_saved_badge), container = NikTheme.extended.successContainer, content = NikTheme.extended.onSuccessContainer)
                }
                Spacer(Modifier.size(Spacing.xs))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { if (it.length <= 64) pinInput = it },
                        label = { Text(stringResource(if (credentialSaved) R.string.password_replace else R.string.password_enter)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(Spacing.s))
                    Button(
                        onClick = {
                            onRequireAuth("Save Device Password") {
                                val ok = viewModel.savePin(pinInput)
                                pinInput = ""
                                credentialSaved = viewModel.hasPin()
                                if (ok) showTypePicker = false
                                onMessage(if (ok) passwordSavedMsg else passwordFailedMsg)
                            }
                        },
                        enabled = pinInput.isNotBlank()
                    ) { Text(stringResource(R.string.action_save)) }
                }
                Text(stringResource(R.string.password_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
            }

            SecurePrefs.LockType.PATTERN -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.device_pattern), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    if (credentialSaved) Badge(stringResource(R.string.pin_saved_badge), container = NikTheme.extended.successContainer, content = NikTheme.extended.onSuccessContainer)
                }
                Spacer(Modifier.size(Spacing.xs))
                Text(stringResource(R.string.pattern_draw_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(Spacing.s))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    com.nik.voiceassistant.ui.components.PatternPad(
                        onPatternComplete = { cells ->
                            onRequireAuth("Save Device Pattern") {
                                val ok = viewModel.savePattern(cells)
                                credentialSaved = viewModel.hasPattern()
                                if (ok) showTypePicker = false
                                onMessage(if (ok) patternSavedMsg else patternFailedMsg)
                            }
                        }
                    )
                }
                Spacer(Modifier.size(Spacing.s))
                OutlinedButton(
                    onClick = {
                        viewModel.savePattern(emptyList())
                        credentialSaved = viewModel.hasPattern()
                    },
                    enabled = credentialSaved,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.pattern_clear)) }
                Text(stringResource(R.string.pattern_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.xs))
            }
        }
    }
}

@Composable
private fun PaymentSection(context: Context, resumes: Int, onAdbHelp: () -> Unit) {
    var guardOn by remember(resumes) { mutableStateOf(PaymentGuard.isEnabled(context)) }
    val canToggle = remember(resumes) { PaymentGuard.canToggle(context) }
    val canWatch = remember(resumes) { PaymentGuard.canWatch(context) }
    // Looks through installed apps: off the main thread
    val apps by produceState<List<String>?>(null, resumes) {
        value = withContext(Dispatchers.IO) { runCatching { PaymentGuard.protectedAppNames(context) }.getOrDefault(emptyList()) }
    }
    SectionCard(stringResource(R.string.section_payments), Icons.Outlined.Payments) {
        SwitchRow(
            stringResource(R.string.payments_title), guardOn,
            { guardOn = it; PaymentGuard.setEnabled(context, it) },
            description = stringResource(R.string.payments_desc)
        )
        Text(
            apps?.let { stringResource(R.string.payments_found, it.joinToString(", ").ifEmpty { stringResource(R.string.none) }) }
                ?: stringResource(R.string.loading),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.size(Spacing.s))
        PermissionRow(stringResource(R.string.perm_usage), stringResource(R.string.perm_usage_desc), canWatch) {
            open(context, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        PermissionRow(stringResource(R.string.perm_secure_settings), stringResource(R.string.perm_secure_settings_desc), canToggle, onFix = onAdbHelp)
    }
}

/** A permission and whether it is granted; "Fix" opens the place to grant it. */
@Composable
private fun PermissionRow(name: String, description: String, granted: Boolean, onFix: () -> Unit) {
    val ext = NikTheme.extended
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = Spacing.xs).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (granted) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
            contentDescription = null,
            tint = if (granted) ext.success else ext.warning,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(Spacing.m))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Text(
                if (granted) stringResource(R.string.perm_granted) else description,
                style = MaterialTheme.typography.bodySmall,
                color = if (granted) ext.success else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!granted) TextButton(onClick = onFix) { Text(stringResource(R.string.action_fix)) }
    }
}

/** A key field: empty means "keep the saved key"; shows that one is saved without ever showing it. */
@Composable
private fun SecretField(
    value: String, onValueChange: (String) -> Unit, label: String, saved: Boolean,
    visible: Boolean, onToggleVisible: () -> Unit, onClear: () -> Unit, error: Boolean
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text(stringResource(if (saved) R.string.key_saved_placeholder else R.string.key_paste)) },
        supportingText = if (saved && value.isEmpty()) {
            { Text(stringResource(R.string.key_saved_note)) }
        } else null,
        isError = error,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            Row {
                IconButton(onClick = onToggleVisible) {
                    Icon(
                        if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = stringResource(if (visible) R.string.cd_hide_key else R.string.cd_show_key)
                    )
                }
                if (saved) IconButton(onClick = onClear) {
                    Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.cd_remove_key))
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true
    )
}

@Composable
private fun DangerButton(text: String, icon: ImageVector, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(Spacing.s))
        Text(text)
    }
}

@Composable
private fun WebhookSection(context: Context) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val ip = remember { WebhookServer.localAddress(context) }
    val port = WebhookServer.PORT

    SectionCard("Webhook Server", Icons.Outlined.Webhook) {
        if (ip == null) {
            Text(
                "Webhook server is running on port $port. Connect to Wi-Fi or Tailscale to see the URL.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            val baseUrl = "http://$ip:$port/webhook/"
            Text(
                "Hardened local server ready (HMAC-SHA256 + LAN/Tailscale IP allowlist + POST only). POST to:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.padding(top = 4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                SelectionContainer(Modifier.weight(1f)) {
                    Text(baseUrl, style = MaterialTheme.typography.bodyMedium)
                }
                IconButton(onClick = {
                    clipboard?.setPrimaryClip(ClipData.newPlainText("Webhook URL", baseUrl))
                }) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy URL")
                }
            }
            Text(
                "Use X-Timestamp + X-Signature (sha256=...) or X-Webhook-Token header. Query ?token= is blocked.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private tailrec fun Context.findFragmentActivity(): androidx.fragment.app.FragmentActivity? = when (this) {
    is androidx.fragment.app.FragmentActivity -> this
    is android.content.ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}

@Composable
private fun ProductionSection(
    context: Context,
    resumes: Int,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val otaPhase by OtaUpdateManager.phase.collectAsState()
    val shizukuState by ShizukuCallBridge.state.collectAsState()
    val inSafeMode by CrashWatchdog.safeMode.collectAsState()

    var otaEndpoint by rememberSaveable { mutableStateOf(OtaUpdateManager.getEndpointUrl(context)) }
    var ghTokenInput by remember { mutableStateOf("") }
    var ghTokenSaved by remember { mutableStateOf(false) }
    var showGhToken by remember { mutableStateOf(false) }

    var otlpTokenInput by remember { mutableStateOf("") }
    var otlpTokenSaved by remember { mutableStateOf(false) }
    var showOtlpToken by remember { mutableStateOf(false) }

    LaunchedEffect(resumes) {
        withContext(Dispatchers.IO) {
            val gh = OtaUpdateManager.hasGithubToken(context)
            val otlp = !SecurePrefs.secret(context, SecurePrefs.OTLP_AUTH_TOKEN).isNullOrBlank()
            withContext(Dispatchers.Main) {
                ghTokenSaved = gh
                otlpTokenSaved = otlp
            }
        }
    }

    val canInstallPackages by produceState(true, resumes) {
        value = withContext(Dispatchers.IO) {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()
        }
    }
    var crashReports by remember { mutableStateOf(emptyList<com.nik.voiceassistant.watchdog.CrashReport>()) }
    LaunchedEffect(resumes) {
        crashReports = withContext(Dispatchers.IO) { CrashWatchdog.getAllReports(context) }
    }

    SectionCard("Updates & Production Pipeline", Icons.Outlined.SystemUpdateAlt) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Build v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    "SHA ${BuildConfig.GIT_SHA} · ${BuildConfig.BUILD_TIME_UTC}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (shizukuState.serviceBound) {
                Badge(
                    "Shizuku Silent OTA",
                    container = NikTheme.extended.successContainer,
                    content = NikTheme.extended.onSuccessContainer
                )
            } else {
                Badge("Standard OTA")
            }
        }

        if (inSafeMode) {
            Spacer(Modifier.size(Spacing.s))
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(Spacing.m - 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.WarningAmber, contentDescription = null)
                        Spacer(Modifier.width(Spacing.s))
                        Text("Safe Mode Active (Crash-Loop Guard)", style = MaterialTheme.typography.titleSmall)
                    }
                    Spacer(Modifier.size(Spacing.xs))
                    Text(
                        "Background auto-start was paused after repeated crashes. Check for an OTA update or clear Safe Mode to resume.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.size(Spacing.s))
                    Button(
                        onClick = {
                            CrashWatchdog.clearSafeMode(context)
                            onMessage("Safe Mode cleared — background wake word restored")
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Exit Safe Mode")
                    }
                }
            }
        }

        Spacer(Modifier.size(Spacing.s))
        val customEndpoint = OtaUpdateManager.isCustomEndpointConfigured(context)
        Text(
            if (customEndpoint || ghTokenSaved) {
                "Custom OTA source active${if (ghTokenSaved) " (encrypted token saved)" else ""}."
            } else {
                "Automatic 1-click updates from public GitHub releases — no URL or token needed."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (!shizukuState.serviceBound && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !canInstallPackages) {
            Spacer(Modifier.size(Spacing.s))
            PermissionRow(
                "Install OTA updates",
                "Allow Shiv to install verified self-updates when Shizuku is not active.",
                granted = false
            ) {
                open(
                    context,
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                )
            }
        }

        var autoInstallSilent by remember { mutableStateOf(OtaUpdateManager.isAutoInstallEnabled(context)) }
        Spacer(Modifier.size(Spacing.s))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = Spacing.s)) {
                Text(
                    "Auto-update silently (0 clicks)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium
                )
                Text(
                    "Download, verify & install new releases automatically when Shizuku is active and no call is running.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            androidx.compose.material3.Switch(
                checked = autoInstallSilent,
                onCheckedChange = { enabled ->
                    autoInstallSilent = enabled
                    OtaUpdateManager.setAutoInstallEnabled(context, enabled)
                }
            )
        }

        Spacer(Modifier.size(Spacing.s))
        val busy = otaPhase is OtaUpdateManager.Phase.Checking ||
            otaPhase is OtaUpdateManager.Phase.Downloading ||
            otaPhase is OtaUpdateManager.Phase.Verifying ||
            otaPhase is OtaUpdateManager.Phase.Installing

        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Button(
                onClick = { scope.launch { OtaUpdateManager.checkAndUpdateOneClick(context) } },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(Spacing.s))
                } else {
                    Icon(Icons.Outlined.SystemUpdateAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Spacing.xs))
                }
                Text(if (shizukuState.serviceBound) "Update Now (1-Click)" else "Check & Update")
            }
            TextButton(
                onClick = { scope.launch { OtaUpdateManager.checkForUpdates(context) } },
                enabled = !busy
            ) {
                Text("Check")
            }
        }

        var showAdvancedOta by rememberSaveable { mutableStateOf(false) }
        TextButton(
            onClick = { showAdvancedOta = !showAdvancedOta },
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
        ) {
            Text(
                if (showAdvancedOta) "Hide Advanced OTA Source" else "Advanced OTA Source (Optional)",
                style = MaterialTheme.typography.labelMedium
            )
        }
        if (showAdvancedOta) {
            Spacer(Modifier.size(Spacing.xs))
            OutlinedTextField(
                value = otaEndpoint,
                onValueChange = {
                    otaEndpoint = it
                    OtaUpdateManager.setEndpointUrl(context, it)
                },
                label = { Text("OTA Release Endpoint / Manifest URL") },
                supportingText = {
                    Text("Supports GitHub Releases API (/releases/latest) or self-hosted update-manifest.json")
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.size(Spacing.s))
            SecretField(
                value = ghTokenInput,
                onValueChange = { ghTokenInput = it },
                label = "Private GitHub OTA Token (Optional)",
                saved = ghTokenSaved,
                visible = showGhToken,
                onToggleVisible = { showGhToken = !showGhToken },
                onClear = {
                    OtaUpdateManager.setGithubToken(context, null)
                    ghTokenSaved = false
                    ghTokenInput = ""
                    onMessage("Removed GitHub OTA token")
                },
                error = false
            )
            if (ghTokenInput.isNotBlank()) {
                Spacer(Modifier.size(Spacing.xs))
                FilledTonalButton(
                    onClick = {
                        val ok = OtaUpdateManager.setGithubToken(context, ghTokenInput)
                        if (ok) {
                            ghTokenInput = ""
                            ghTokenSaved = true
                            onMessage("GitHub OTA token encrypted & saved")
                        } else {
                            onMessage("Could not save token to secure store")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save OTA Token")
                }
            }
        }

        when (val p = otaPhase) {
            is OtaUpdateManager.Phase.Idle -> {}
            is OtaUpdateManager.Phase.Checking -> {
                Spacer(Modifier.size(Spacing.s))
                Text("Checking release manifest…", style = MaterialTheme.typography.bodySmall)
            }
            is OtaUpdateManager.Phase.UpToDate -> {
                Spacer(Modifier.size(Spacing.s))
                Text(
                    "Up to date (${p.checkedVersion})",
                    style = MaterialTheme.typography.bodySmall,
                    color = NikTheme.extended.success
                )
            }
            is OtaUpdateManager.Phase.UpdateAvailable -> {
                Spacer(Modifier.size(Spacing.s))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(Spacing.m - 4.dp)) {
                        Text(
                            "Update Ready: v${p.release.versionName}" +
                                (if (p.release.versionCode > 0) " (${p.release.versionCode})" else ""),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            "SHA-256: ${p.release.sha256.take(16)}… · Cert-Pinned",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (p.release.releaseNotes.isNotBlank()) {
                            Spacer(Modifier.size(Spacing.xs))
                            Text(
                                p.release.releaseNotes.trim(),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.size(Spacing.s))
                        Button(
                            onClick = {
                                scope.launch {
                                    OtaUpdateManager.downloadVerifyAndInstall(
                                        context = context,
                                        release = p.release,
                                        allowReinstallOrSameVersion = p.isReinstall
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (shizukuState.serviceBound) "Verify & Install Silently (Shizuku)"
                                else "Download, Verify & Update"
                            )
                        }
                    }
                }
            }
            is OtaUpdateManager.Phase.Downloading -> {
                Spacer(Modifier.size(Spacing.s))
                Text(
                    "Downloading v${p.release.versionName} (${p.progressPercent}%)…",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.size(Spacing.xs))
                LinearProgressIndicator(
                    progress = { (p.progressPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            is OtaUpdateManager.Phase.Verifying -> {
                Spacer(Modifier.size(Spacing.s))
                Text(
                    "Verifying SHA-256 digest & release signing certificate…",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.size(Spacing.xs))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            is OtaUpdateManager.Phase.Installing -> {
                Spacer(Modifier.size(Spacing.s))
                Text(
                    if (p.viaShizuku) "Staging silent install via Shizuku UID 2000…"
                    else "Staging Android PackageInstaller session…",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.size(Spacing.xs))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            is OtaUpdateManager.Phase.AwaitingUserConfirmation -> {
                Spacer(Modifier.size(Spacing.s))
                Text(
                    "Confirm update in the Android system dialog to complete installation.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            is OtaUpdateManager.Phase.Done -> {
                Spacer(Modifier.size(Spacing.s))
                Text(p.detail, style = MaterialTheme.typography.bodySmall, color = NikTheme.extended.success)
            }
            is OtaUpdateManager.Phase.Error -> {
                Spacer(Modifier.size(Spacing.s))
                Text(p.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }

        HorizontalDivider(Modifier.padding(vertical = Spacing.m))

        // Crash Watchdog & Authenticated OTLP Token
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.BugReport, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Spacing.s))
            Text("Crash & Audio Watchdog", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (crashReports.isEmpty()) {
                Badge(
                    "0 Crashes",
                    container = NikTheme.extended.successContainer,
                    content = NikTheme.extended.onSuccessContainer
                )
            } else {
                Badge("${crashReports.size} Recorded")
            }
        }

        val latest = crashReports.firstOrNull()
        if (latest != null) {
            Spacer(Modifier.size(Spacing.xs))
            Text(
                "Latest (${latest.timeFormatted}): ${latest.exceptionType.substringAfterLast('.')} — ${latest.message.ifBlank { "no message" }}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.size(Spacing.s))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("Shiv Crash Report", CrashWatchdog.formatReportForClipboard(latest))
                        )
                        onMessage("Redacted crash report copied")
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(Spacing.xs))
                    Text("Copy Crash")
                }
                OutlinedButton(
                    onClick = {
                        CrashWatchdog.clearReports(context)
                        crashReports = emptyList()
                        onMessage("Crash reports cleared")
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(Spacing.xs))
                    Text("Clear")
                }
            }
        } else {
            Spacer(Modifier.size(Spacing.xs))
            Text(
                "Audio-mode leak protection and redacted crash vault active.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.size(Spacing.m))
        SecretField(
            value = otlpTokenInput,
            onValueChange = { otlpTokenInput = it },
            label = "OTLP Collector Bearer Token (Optional)",
            saved = otlpTokenSaved,
            visible = showOtlpToken,
            onToggleVisible = { showOtlpToken = !showOtlpToken },
            onClear = {
                SecurePrefs.setSecret(context, SecurePrefs.OTLP_AUTH_TOKEN, null)
                otlpTokenSaved = false
                otlpTokenInput = ""
                onMessage("Removed OTLP token")
            },
            error = false
        )
        if (otlpTokenInput.isNotBlank()) {
            Spacer(Modifier.size(Spacing.xs))
            FilledTonalButton(
                onClick = {
                    val ok = SecurePrefs.setSecret(context, SecurePrefs.OTLP_AUTH_TOKEN, otlpTokenInput)
                    if (ok) {
                        otlpTokenInput = ""
                        otlpTokenSaved = true
                        onMessage("OTLP auth token encrypted & saved")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Save OTLP Token")
            }
        }
    }
}

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun appDetails(context: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

private fun open(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
}
