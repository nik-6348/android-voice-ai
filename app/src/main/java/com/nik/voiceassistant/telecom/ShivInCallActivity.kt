@file:Suppress("DEPRECATION")

package com.nik.voiceassistant.telecom

import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.telecom.Call
import android.telecom.CallAudioState
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.nik.voiceassistant.TranscriptItem
import com.nik.voiceassistant.VoiceSession
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.ui.theme.NikVoiceTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val CALL_BG = Color(0xFF070B14)
private val GLASS_SURFACE = Color(0xFF101726)
private val GLASS_KEY = Color(0xFF172133)
private val GLASS_BORDER = Color(0x22FFFFFF)
private val SHIV_CYAN = Color(0xFF38BDF8)
private val SHIV_GREEN = Color(0xFF22C55E)
private val SHIV_AMBER = Color(0xFFF59E0B)
private val CALL_RED = Color(0xFFEF4444)

private val QUICK_WHISPERS = listOf(
    "5 min mein call" to "Tell the caller politely that Nikhil will call them back in 5 minutes.",
    "Message le lo" to "Ask for their name and short message, then confirm you will pass it on.",
    "Gate pe rakh do" to "Tell them to leave the delivery at the gate with security.",
    "Urgent?" to "Ask if this is urgent right now or if it can wait until later.",
    "Bye bol do" to "Politely wrap up the call right now and say goodbye."
)

/**
 * Single-Screen Unified In-Call & Inline Shiv AI Experience:
 * - No jumping to a separate full-screen Live Activity during native calls!
 * - Tapping "Shiv AI" (or auto-answer / outgoing AI call) opens the inline frosted Shiv AI workspace
 *   right in the upper canvas of this same dialing/in-call screen:
 *   • Live Caller ↔ Shiv transcript with smart auto-scroll
 *   • Custom whisper instruction composer + 1-tap quick chips
 *   • Caller audio monitor toggle + 1-tap Take Over / Resume / Handover right in place
 */
class ShivInCallActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
        setContent {
            NikVoiceTheme {
                ShivInCallScreen(onClose = { finish() })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        CallHandoffController.setFullScreenVisible(true)
    }

    override fun onPause() {
        CallHandoffController.setFullScreenVisible(false)
        super.onPause()
    }
}

@Composable
private fun ShivInCallScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val ui by InCallCoordinator.uiState.collectAsState()
    val handoff by CallHandoffController.state.collectAsState()
    val transcripts by remember { VoiceSession.get(context).transcripts }.collectAsState()
    val primary = ui.primaryCall

    val toneGen = remember { runCatching { ToneGenerator(AudioManager.STREAM_DTMF, 50) }.getOrNull() }
    DisposableEffect(Unit) { onDispose { runCatching { toneGen?.release() } } }

    var showKeypad by remember { mutableStateOf(false) }
    var dtmfInput by remember { mutableStateOf("") }
    var whisperText by remember { mutableStateOf("") }
    var shivPanelExpanded by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val shivActive = handoff.phase == CallHandoffController.Phase.SHIV_ACTIVE
    val shivPaused = handoff.phase == CallHandoffController.Phase.SHIV_PAUSED
    val shivEngaged = shivActive || shivPaused

    // Automatically open inline upper panel when Shiv handles or pauses a call
    LaunchedEffect(handoff.phase) {
        if (handoff.phase == CallHandoffController.Phase.SHIV_ACTIVE ||
            handoff.phase == CallHandoffController.Phase.SHIV_PAUSED
        ) {
            shivPanelExpanded = true
            showKeypad = false
        }
    }

    LaunchedEffect(ui.calls.size) {
        if (ui.calls.isEmpty()) {
            delay(350L)
            if (InCallCoordinator.uiState.value.calls.isEmpty()) onClose()
        }
    }

    LaunchedEffect(primary?.id, primary?.state) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1000L)
        }
    }

    if (primary == null) {
        Box(Modifier.fillMaxSize().background(CALL_BG), contentAlignment = Alignment.Center) {
            Text("Call ended", style = MaterialTheme.typography.titleMedium, color = Color(0xFF94A3B8))
        }
        return
    }

    val ringing = primary.state == Call.STATE_RINGING
    val elapsedSec = if (primary.connectedAtMs > 0L) ((nowMs - primary.connectedAtMs) / 1000L).coerceAtLeast(0L) else 0L
    val timerText = if (primary.state == Call.STATE_ACTIVE && elapsedSec > 0L) {
        "%02d:%02d".format(elapsedSec / 60, elapsedSec % 60)
    } else primary.stateLabel

    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val pulseTransition = rememberInfiniteTransition(label = "ring_pulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (ringing || shivActive) 1.045f else 1f,
        animationSpec = infiniteRepeatable(tween(950, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )
    val auraColor by animateColorAsState(
        targetValue = when {
            shivActive -> SHIV_GREEN
            shivPaused -> SHIV_AMBER
            ringing -> SHIV_GREEN
            primary.state == Call.STATE_HOLDING -> SHIV_AMBER
            else -> SHIV_CYAN
        },
        label = "aura"
    )

    val initials = primary.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "#"
    val liveChatLines = remember(transcripts, shivPanelExpanded, shivEngaged) {
        if (!shivPanelExpanded && !shivEngaged) emptyList()
        else transcripts.filter {
            it.sender == "user" ||
                it.sender == "assistant" ||
                (it.sender == "system" && it.text.startsWith("Whisper", ignoreCase = true))
        }.takeLast(40)
    }

    fun submitWhisper(message: String) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (shivEngaged) {
            CallHandoffController.whisperToShiv(clean)
        } else {
            // If call hasn't been handed to Shiv yet, hand over & queue/speak the instruction
            CallHandoffController.sendToShivWithWhisper(context, clean)
        }
        whisperText = ""
    }

    val panelVisible = shivPanelExpanded && !showKeypad && !ringing

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        auraColor.copy(alpha = 0.14f),
                        Color(0xFF0A101D),
                        CALL_BG
                    )
                )
            )
            .systemBarsPadding()
            .imePadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Secondary held call swap pill
            if (ui.calls.size > 1) {
                val secondary = ui.calls.firstOrNull { it.id != primary.id }
                if (secondary != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = GLASS_SURFACE,
                        border = BorderStroke(0.8.dp, GLASS_BORDER),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${secondary.displayName} • ${secondary.stateLabel}",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color(0xFFE2E8F0),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = { InCallCoordinator.swapCalls() }) {
                                Icon(Icons.AutoMirrored.Filled.CallSplit, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Swap")
                            }
                        }
                    }
                }
            }

            // Adaptive Caller Header: full orb when idle, compact bar when Inline Shiv AI / Keypad is open
            AnimatedContent(
                targetState = panelVisible || showKeypad,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(150)) },
                label = "caller_header"
            ) { compactHeader ->
                if (compactHeader) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(auraColor.copy(alpha = 0.16f))
                                .border(1.2.dp, auraColor.copy(alpha = 0.55f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(initials, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = primary.displayName,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = buildString {
                                        when {
                                            shivActive -> append("Shiv Live")
                                            shivPaused -> append("You're Live")
                                            else -> append("HD Voice")
                                        }
                                        append(" • $timerText")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (shivEngaged) auraColor else Color(0xFF94A3B8)
                                )
                            }
                        }
                        if (panelVisible) {
                            Surface(
                                onClick = { shivPanelExpanded = false },
                                shape = CircleShape,
                                color = GLASS_KEY,
                                border = BorderStroke(0.8.dp, GLASS_BORDER)
                            ) {
                                Icon(
                                    Icons.Filled.KeyboardArrowUp,
                                    contentDescription = "Collapse Shiv panel",
                                    tint = Color(0xFFCBD5E1),
                                    modifier = Modifier.padding(6.dp).size(18.dp)
                                )
                            }
                        }
                    }
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(top = 18.dp, bottom = 8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(110.dp)
                                .scale(pulseScale)
                                .clip(CircleShape)
                                .background(auraColor.copy(alpha = 0.14f))
                                .border(1.5.dp, auraColor.copy(alpha = 0.55f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(initials, fontSize = 42.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = primary.displayName,
                            fontSize = 28.sp,
                            lineHeight = 32.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = buildString {
                                append("HD Voice • $timerText")
                                if (primary.number.isNotBlank() && primary.number != primary.displayName) {
                                    append(" • ${primary.number}")
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFF94A3B8)
                        )
                        if (shivEngaged && !ringing) {
                            Spacer(Modifier.height(10.dp))
                            Surface(
                                onClick = { shivPanelExpanded = true },
                                shape = CircleShape,
                                color = auraColor.copy(alpha = 0.14f),
                                border = BorderStroke(0.9.dp, auraColor.copy(alpha = 0.45f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Filled.AutoAwesome, null, tint = auraColor, modifier = Modifier.size(14.dp))
                                    Text(
                                        if (shivActive) "Show Shiv AI Live & Whisper" else "Open Shiv AI Controls",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // INLINE UPPER SHIV AI PANEL — Live transcript + custom message input + 1-tap handover right in this screen!
            AnimatedVisibility(
                visible = panelVisible,
                enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 8.dp)
            ) {
                InlineShivAiWorkspace(
                    shivActive = shivActive,
                    shivPaused = shivPaused,
                    callerVolumeMutedNow = handoff.callerVolumeMutedNow,
                    activeRuleTitle = handoff.activeRuleTitle,
                    statusNote = handoff.statusNote,
                    lines = liveChatLines,
                    whisperText = whisperText,
                    onWhisperTextChange = { whisperText = it },
                    onSendWhisper = { submitWhisper(whisperText) },
                    onQuickWhisper = { prompt -> submitWhisper(prompt) },
                    onToggleHearCaller = { CallHandoffController.toggleSilentCallerVolumeNow() },
                    onHandoverAction = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        when {
                            shivActive -> CallHandoffController.takeOver()
                            shivPaused -> CallHandoffController.resumeShiv()
                            else -> InCallCoordinator.sendToShiv(context)
                        }
                    }
                )
            }

            if (!panelVisible) {
                Spacer(Modifier.weight(1f))
            }

            // Bottom Action Area
            if (ringing) {
                Surface(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        shivPanelExpanded = true
                        InCallCoordinator.sendToShiv(context)
                    },
                    shape = CircleShape,
                    color = Color(0xFF0E2235),
                    border = BorderStroke(1.dp, SHIV_CYAN.copy(alpha = 0.55f)),
                    modifier = Modifier.padding(bottom = 24.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Filled.AutoAwesome, null, tint = SHIV_CYAN, modifier = Modifier.size(18.dp))
                        Text("Screen Call with Shiv AI", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    InCallCircleButton(
                        icon = Icons.Filled.CallEnd,
                        label = "Decline",
                        bgColor = CALL_RED,
                        sizeDp = 70,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            InCallCoordinator.rejectPrimary()
                        }
                    )
                    InCallCircleButton(
                        icon = Icons.Filled.Call,
                        label = "Answer",
                        bgColor = SHIV_GREEN,
                        sizeDp = 70,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            InCallCoordinator.answerPrimary()
                        }
                    )
                }
            } else {
                if (showKeypad) {
                    if (dtmfInput.isNotEmpty()) {
                        Text(
                            text = dtmfInput,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Medium,
                            color = SHIV_CYAN,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 10.dp)
                        )
                    }
                    InCallDtmfPad { ch ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        dtmfInput += ch
                        val tone = when (ch) {
                            '0' -> ToneGenerator.TONE_DTMF_0; '1' -> ToneGenerator.TONE_DTMF_1
                            '2' -> ToneGenerator.TONE_DTMF_2; '3' -> ToneGenerator.TONE_DTMF_3
                            '4' -> ToneGenerator.TONE_DTMF_4; '5' -> ToneGenerator.TONE_DTMF_5
                            '6' -> ToneGenerator.TONE_DTMF_6; '7' -> ToneGenerator.TONE_DTMF_7
                            '8' -> ToneGenerator.TONE_DTMF_8; '9' -> ToneGenerator.TONE_DTMF_9
                            '*' -> ToneGenerator.TONE_DTMF_S; '#' -> ToneGenerator.TONE_DTMF_P
                            else -> -1
                        }
                        if (tone >= 0) runCatching { toneGen?.startTone(tone, 80) }
                        InCallCoordinator.sendDtmf(ch)
                    }
                    Spacer(Modifier.height(14.dp))
                } else if (!imeVisible) {
                    // Collapse the 2x3 utility grid cleanly while typing a custom message so the keyboard never cramps!
                    val routeIcon = when (ui.audioRoute) {
                        CallAudioState.ROUTE_BLUETOOTH -> Icons.Filled.BluetoothAudio
                        else -> Icons.Filled.VolumeUp
                    }
                    val routeLabel = when (ui.audioRoute) {
                        CallAudioState.ROUTE_BLUETOOTH -> "Bluetooth"
                        CallAudioState.ROUTE_SPEAKER -> "Speaker"
                        else -> "Audio"
                    }
                    val routeSelected = ui.audioRoute != CallAudioState.ROUTE_EARPIECE
                    val compactTile = if (panelVisible) 58 else 66

                    Column(verticalArrangement = Arrangement.spacedBy(if (panelVisible) 12.dp else 16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            InCallGlassToggle(
                                icon = routeIcon,
                                label = routeLabel,
                                active = routeSelected,
                                sizeDp = compactTile,
                                onClick = { InCallCoordinator.cycleAudioRoute() }
                            )
                            InCallGlassToggle(
                                icon = Icons.Filled.Dialpad,
                                label = "Keypad",
                                active = false,
                                sizeDp = compactTile,
                                onClick = { showKeypad = true }
                            )
                            InCallGlassToggle(
                                icon = if (ui.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                                label = if (ui.muted) "Unmute" else "Mute",
                                active = ui.muted,
                                sizeDp = compactTile,
                                onClick = { InCallCoordinator.toggleMute() }
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            InCallGlassToggle(
                                icon = Icons.Filled.Add,
                                label = "Add Call",
                                active = false,
                                sizeDp = compactTile,
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                            )
                            InCallGlassToggle(
                                icon = if (primary.state == Call.STATE_HOLDING) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                label = if (primary.state == Call.STATE_HOLDING) "Resume" else "Hold",
                                active = primary.state == Call.STATE_HOLDING,
                                sizeDp = compactTile,
                                onClick = { InCallCoordinator.toggleHold(primary.id) }
                            )
                            if (ui.calls.size > 1) {
                                InCallGlassToggle(
                                    icon = Icons.Filled.CallMerge,
                                    label = "Merge",
                                    active = false,
                                    sizeDp = compactTile,
                                    onClick = { InCallCoordinator.mergeCalls() }
                                )
                            } else {
                                InCallGlassToggle(
                                    icon = Icons.Filled.AutoAwesome,
                                    label = "Shiv AI",
                                    active = shivActive || panelVisible,
                                    accentColor = if (shivPaused) SHIV_AMBER else SHIV_CYAN,
                                    sizeDp = compactTile,
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        if (!shivEngaged && !shivPanelExpanded) {
                                            // Expand panel right on this screen AND hand over call to Shiv!
                                            shivPanelExpanded = true
                                            InCallCoordinator.sendToShiv(context)
                                        } else {
                                            shivPanelExpanded = !shivPanelExpanded
                                        }
                                    }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(if (panelVisible) 14.dp else 22.dp))
                }

                if (!imeVisible) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        InCallCircleButton(
                            icon = Icons.Filled.CallEnd,
                            label = "",
                            bgColor = CALL_RED,
                            sizeDp = if (panelVisible) 62 else 70,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                InCallCoordinator.disconnect(primary.id)
                            }
                        )
                        if (showKeypad) {
                            TextButton(
                                onClick = { showKeypad = false },
                                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 12.dp)
                            ) {
                                Text("Hide", color = Color.White, fontSize = 16.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineShivAiWorkspace(
    shivActive: Boolean,
    shivPaused: Boolean,
    callerVolumeMutedNow: Boolean,
    activeRuleTitle: String,
    statusNote: String,
    lines: List<TranscriptItem>,
    whisperText: String,
    onWhisperTextChange: (String) -> Unit,
    onSendWhisper: () -> Unit,
    onQuickWhisper: (String) -> Unit,
    onToggleHearCaller: () -> Unit,
    onHandoverAction: () -> Unit
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val accent = when {
        shivActive -> SHIV_GREEN
        shivPaused -> SHIV_AMBER
        else -> SHIV_CYAN
    }
    val pulse = rememberInfiniteTransition(label = "panel_dot")
    val dotAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "dot"
    )

    val isAtBottom by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            layout.totalItemsCount == 0 || lastVisible >= layout.totalItemsCount - 2
        }
    }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty() && isAtBottom) {
            listState.animateScrollToItem(lines.lastIndex)
        }
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = GLASS_SURFACE,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxSize()
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
            // Top Status Row + Mute/Hear Caller toggle
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .alpha(if (shivActive) dotAlpha else 1f)
                        .clip(CircleShape)
                        .background(accent)
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = when {
                            shivActive -> "Shiv AI Live"
                            shivPaused -> "Paused • You are live"
                            else -> "Shiv AI Ready"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    val sub = activeRuleTitle.takeIf { it.isNotBlank() }?.let { "Rule: $it" }
                        ?: statusNote.takeIf { it.isNotBlank() }
                    if (!sub.isNullOrBlank()) {
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF94A3B8),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (shivActive) {
                    Surface(
                        onClick = onToggleHearCaller,
                        shape = CircleShape,
                        color = if (callerVolumeMutedNow) GLASS_KEY else Color(0x2622C55E),
                        border = BorderStroke(0.8.dp, if (callerVolumeMutedNow) GLASS_BORDER else SHIV_GREEN.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                if (callerVolumeMutedNow) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                                contentDescription = null,
                                tint = if (callerVolumeMutedNow) Color(0xFF94A3B8) else SHIV_GREEN,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (callerVolumeMutedNow) "Silent" else "Listening",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (callerVolumeMutedNow) Color(0xFFCBD5E1) else SHIV_GREEN
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Live Transcript Stream
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF090E19))
            ) {
                if (lines.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (shivActive) {
                                "Listening on the line… live Caller & Shiv messages will appear here."
                            } else {
                                "Type a custom instruction below or tap Handover — Shiv speaks seamlessly without leaving this screen."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF64748B),
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        items(lines, key = { it.id }) { line ->
                            when (line.sender) {
                                "system" -> {
                                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        Surface(
                                            shape = CircleShape,
                                            color = Color(0xFF172033)
                                        ) {
                                            Text(
                                                text = line.text.removePrefix("Whisper to Shiv: ").let { "Whisper: $it" },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color(0xFF93C5FD),
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                                else -> {
                                    val isCaller = line.sender == "user"
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = if (isCaller) Arrangement.Start else Arrangement.End
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = if (isCaller) Color(0xFF182236) else Color(0xFF0D2E3F),
                                            modifier = Modifier.widthIn(max = 260.dp)
                                        ) {
                                            Text(
                                                text = "${if (isCaller) "Caller" else "Shiv"}: ${line.text}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!isAtBottom) {
                        Surface(
                            onClick = {
                                coroutineScope.launch {
                                    if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
                                }
                            },
                            shape = CircleShape,
                            color = Color(0xFF1D4ED8),
                            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)
                        ) {
                            Text(
                                "Latest",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Quick 1-Tap Whisper Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                QUICK_WHISPERS.forEach { (label, prompt) ->
                    Surface(
                        onClick = { onQuickWhisper(prompt) },
                        shape = CircleShape,
                        color = GLASS_KEY,
                        border = BorderStroke(0.6.dp, GLASS_BORDER)
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFE2E8F0),
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Custom Message / Instruction Bar + Brief-Hold Private Gemini Live Voice Button
            val voiceContext = LocalContext.current
            val voiceSession = remember(voiceContext) { VoiceSession.get(voiceContext) }
            val privateLiveActive by voiceSession.privateLiveVoiceActive.collectAsState()
            val shizukuState by com.nik.voiceassistant.shizuku.ShizukuCallBridge.state.collectAsState()
            val canLiveWhisper = shivActive && shizukuState.serviceBound
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xFF090E19))
                    .border(
                        width = if (privateLiveActive) 1.2.dp else 0.8.dp,
                        color = if (privateLiveActive) SHIV_CYAN.copy(alpha = 0.85f) else GLASS_BORDER,
                        shape = RoundedCornerShape(22.dp)
                    )
                    .padding(start = 14.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.weight(1f)) {
                    if (whisperText.isEmpty() || privateLiveActive) {
                        Text(
                            text = when {
                                privateLiveActive -> "Shiv stalling → private listen active…"
                                shivActive || shivPaused -> "Tap mic to whisper or type…"
                                else -> "Type msg & send with Shiv AI…"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (privateLiveActive) SHIV_CYAN else Color(0xFF94A3B8)
                        )
                    }
                    if (!privateLiveActive) {
                        BasicTextField(
                            value = whisperText,
                            onValueChange = onWhisperTextChange,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = Color.White),
                            cursorBrush = SolidColor(SHIV_CYAN),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { onSendWhisper() }),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                if (canLiveWhisper || privateLiveActive) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        onClick = {
                            if (privateLiveActive) {
                                voiceSession.stopPrivateLiveVoiceInstruction()
                            } else {
                                voiceSession.startPrivateLiveVoiceInstruction { err ->
                                    Toast.makeText(voiceContext, err, Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        shape = CircleShape,
                        color = if (privateLiveActive) SHIV_CYAN.copy(alpha = 0.22f) else Color(0xFF13253B),
                        border = BorderStroke(0.8.dp, SHIV_CYAN.copy(alpha = 0.65f)),
                        modifier = Modifier.size(32.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (privateLiveActive) Icons.Filled.GraphicEq else Icons.Filled.Mic,
                                contentDescription = if (privateLiveActive) "Stop speaking & send to Shiv" else "Speak privately without Hold",
                                tint = SHIV_CYAN,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                Surface(
                    onClick = { if (whisperText.isNotBlank()) onSendWhisper() },
                    shape = CircleShape,
                    color = if (whisperText.isNotBlank()) SHIV_CYAN else GLASS_KEY,
                    modifier = Modifier.size(32.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send custom message",
                            tint = if (whisperText.isNotBlank()) Color(0xFF06101B) else Color(0xFF64748B),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Primary Seamless Handover Button (Take Over / Resume / Handover)
            Button(
                onClick = onHandoverAction,
                colors = ButtonDefaults.buttonColors(
                    containerColor = when {
                        shivActive -> SHIV_AMBER
                        shivPaused -> SHIV_GREEN
                        else -> SHIV_CYAN
                    },
                    contentColor = Color(0xFF06101B)
                ),
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth().height(44.dp)
            ) {
                Icon(
                    when {
                        shivActive -> Icons.Filled.PhoneInTalk
                        shivPaused -> Icons.Filled.PlayArrow
                        else -> Icons.Filled.AutoAwesome
                    },
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = when {
                        shivActive -> "Take Over Call Myself"
                        shivPaused -> "Hand Back to Shiv (Resume)"
                        else -> "Handover Call to Shiv AI"
                    },
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun InCallCircleButton(
    icon: ImageVector,
    label: String,
    bgColor: Color,
    sizeDp: Int,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
                .background(bgColor)
                .clickable { onClick() },
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size((sizeDp * 0.42f).dp))
        }
        if (label.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(label, style = MaterialTheme.typography.bodySmall, color = Color.White)
        }
    }
}

@Composable
private fun InCallGlassToggle(
    icon: ImageVector,
    label: String,
    active: Boolean,
    accentColor: Color = Color.White,
    sizeDp: Int = 66,
    onClick: () -> Unit
) {
    val activeBg = if (accentColor == Color.White) Color.White else accentColor
    val bgColor = if (active) activeBg else GLASS_KEY
    val iconTint = if (active) Color(0xFF070B14) else if (accentColor != Color.White) accentColor else Color.White
    val borderColor = if (active) activeBg else if (accentColor != Color.White) accentColor.copy(alpha = 0.5f) else GLASS_BORDER
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
                .background(bgColor)
                .border(0.9.dp, borderColor, CircleShape)
                .clickable { onClick() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = iconTint,
                modifier = Modifier.size((sizeDp * 0.40f).dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active && accentColor != Color.White) accentColor else Color(0xFFE2E8F0)
        )
    }
}

@Composable
private fun InCallDtmfPad(onDigit: (Char) -> Unit) {
    val rows = listOf(
        listOf('1' to "", '2' to "ABC", '3' to "DEF"),
        listOf('4' to "GHI", '5' to "JKL", '6' to "MNO"),
        listOf('7' to "PQRS", '8' to "TUV", '9' to "WXYZ"),
        listOf('*' to "", '0' to "+", '#' to "")
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                row.forEach { (ch, sub) ->
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(GLASS_KEY)
                            .border(0.8.dp, GLASS_BORDER, CircleShape)
                            .clickable { onDigit(ch) },
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(ch.toString(), fontSize = 25.sp, color = Color.White)
                            if (sub.isNotEmpty()) {
                                Text(sub, fontSize = 9.sp, letterSpacing = 1.4.sp, color = Color(0xFF94A3B8))
                            }
                        }
                    }
                }
            }
        }
    }
}
