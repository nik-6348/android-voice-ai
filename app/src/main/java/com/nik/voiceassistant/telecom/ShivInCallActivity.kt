@file:Suppress("DEPRECATION")

package com.nik.voiceassistant.telecom

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.telecom.Call
import android.telecom.CallAudioState
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.ui.PostCallSummaryActivity
import com.nik.voiceassistant.ui.theme.NikVoiceTheme
import kotlinx.coroutines.delay

/**
 * Full-screen Smoked Obsidian Glass native Phone Dialer In-Call UI when Shiv is `ROLE_DIALER`.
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
}

@Composable
private fun ShivInCallScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val ui by InCallCoordinator.uiState.collectAsState()
    val handoff by CallHandoffController.state.collectAsState()
    val primary = ui.primaryCall

    var showKeypad by remember { mutableStateOf(false) }
    var dtmfInput by remember { mutableStateOf("") }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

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
        Box(
            Modifier.fillMaxSize().background(Color(0xFF070B14)),
            contentAlignment = Alignment.Center
        ) {
            Text("Call ended", style = MaterialTheme.typography.titleMedium, color = Color(0xFF9AA7BD))
        }
        return
    }

    val shivActive = handoff.phase == CallHandoffController.Phase.SHIV_ACTIVE
    val elapsedSec = if (primary.connectedAtMs > 0L) ((nowMs - primary.connectedAtMs) / 1000L).coerceAtLeast(0L) else 0L
    val timerText = if (primary.state == Call.STATE_ACTIVE && elapsedSec > 0L) {
        "%02d:%02d".format(elapsedSec / 60, elapsedSec % 60)
    } else primary.stateLabel

    val initials = primary.displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "#"
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF070B14), Color(0xFF0D1424), Color(0xFF070B14))
                )
            )
            .systemBarsPadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Multi-call banner if another call is on hold
        if (ui.calls.size > 1) {
            val secondary = ui.calls.firstOrNull { it.id != primary.id }
            if (secondary != null) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF141D31),
                    border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "${secondary.displayName} • ${secondary.stateLabel}",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color(0xFFCBD5E1),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = { InCallCoordinator.swapCalls() }) {
                            Icon(Icons.AutoMirrored.Filled.CallSplit, null, Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Swap")
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        // Caller Badge + Status
        Surface(
            shape = CircleShape,
            color = if (shivActive) Color(0xFF00E5FF).copy(alpha = 0.16f) else Color(0xFF172136),
            border = BorderStroke(
                1.dp,
                if (shivActive) Color(0xFF00E5FF).copy(alpha = 0.6f) else Color(0x33FFFFFF)
            )
        ) {
            Text(
                text = if (shivActive) "SHIV AI HANDLING CALL • $timerText" else timerText.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = if (shivActive) Color(0xFF00E5FF) else Color(0xFFCBD5E1),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }

        Spacer(Modifier.height(22.dp))

        // Smoked Glass Avatar Ring
        Box(
            modifier = Modifier
                .size(104.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF00E5FF).copy(alpha = 0.28f), Color(0xFF6366F1).copy(alpha = 0.25f))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initials,
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFF8FAFC)
            )
        }

        Spacer(Modifier.height(16.dp))

        Text(
            text = primary.displayName,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = Color(0xFFF8FAFC),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (primary.number.isNotBlank() && primary.number != primary.displayName) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = primary.number,
                style = MaterialTheme.typography.bodyLarge,
                color = Color(0xFF94A3B8)
            )
        }

        Spacer(Modifier.weight(1f))

        if (primary.state == Call.STATE_RINGING) {
            // Native 3-Action Incoming Screen: Answer • Screen with Shiv • Decline
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularAction(
                    icon = Icons.Filled.CallEnd,
                    label = "Decline",
                    container = Color(0xFFEF4444),
                    onClick = { InCallCoordinator.rejectPrimary() }
                )
                CircularAction(
                    icon = Icons.Filled.SupportAgent,
                    label = "Screen w/ Shiv",
                    container = Color(0xFF00B8D4),
                    onClick = { InCallCoordinator.sendToShiv(context) }
                )
                CircularAction(
                    icon = Icons.Filled.Call,
                    label = "Answer",
                    container = Color(0xFF22C55E),
                    onClick = { InCallCoordinator.answerPrimary() }
                )
            }
        } else {
            // Shiv AI Handoff / Live Monitor Strip
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (shivActive) {
                    Button(
                        onClick = { CallHandoffController.takeOver() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B), contentColor = Color(0xFF0B101C)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.PhoneInTalk, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Take Over")
                    }
                    OutlinedButton(
                        onClick = {
                            context.startActivity(
                                Intent(context, PostCallSummaryActivity::class.java).apply {
                                    putExtra(PostCallSummaryActivity.EXTRA_LIVE_MODE, true)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                }
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Live Transcript")
                    }
                } else {
                    Button(
                        onClick = { InCallCoordinator.sendToShiv(context) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF), contentColor = Color(0xFF06131E)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.SupportAgent, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Hand over to Shiv", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (showKeypad) {
                if (dtmfInput.isNotEmpty()) {
                    Text(
                        dtmfInput,
                        style = MaterialTheme.typography.titleLarge,
                        color = Color(0xFF00E5FF),
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
                DtmfPad { ch ->
                    dtmfInput += ch
                    InCallCoordinator.sendDtmf(ch)
                }
                Spacer(Modifier.height(12.dp))
            } else {
                val routeIcon = when (ui.audioRoute) {
                    CallAudioState.ROUTE_BLUETOOTH -> Icons.Filled.BluetoothAudio
                    CallAudioState.ROUTE_SPEAKER -> Icons.Filled.VolumeUp
                    else -> Icons.Filled.VolumeUp
                }
                val routeLabel = when (ui.audioRoute) {
                    CallAudioState.ROUTE_BLUETOOTH -> "Bluetooth"
                    CallAudioState.ROUTE_SPEAKER -> "Speaker"
                    else -> "Earpiece"
                }
                val routeSelected = ui.audioRoute != CallAudioState.ROUTE_EARPIECE

                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        InCallTileButton(
                            icon = if (ui.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                            label = if (ui.muted) "Muted" else "Mute",
                            selected = ui.muted,
                            onClick = { InCallCoordinator.toggleMute() }
                        )
                        InCallTileButton(
                            icon = Icons.Filled.Dialpad,
                            label = "Keypad",
                            selected = showKeypad,
                            onClick = { showKeypad = !showKeypad }
                        )
                        InCallTileButton(
                            icon = routeIcon,
                            label = routeLabel,
                            selected = routeSelected,
                            onClick = { InCallCoordinator.cycleAudioRoute() }
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        InCallTileButton(
                            icon = if (primary.state == Call.STATE_HOLDING) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            label = if (primary.state == Call.STATE_HOLDING) "Resume" else "Hold",
                            selected = primary.state == Call.STATE_HOLDING,
                            onClick = { InCallCoordinator.toggleHold(primary.id) }
                        )
                        if (ui.calls.size > 1) {
                            InCallTileButton(
                                icon = Icons.Filled.CallMerge,
                                label = "Merge",
                                selected = false,
                                onClick = { InCallCoordinator.mergeCalls() }
                            )
                        } else {
                            InCallTileButton(
                                icon = Icons.Filled.Add,
                                label = "Add Call",
                                selected = false,
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
                Spacer(Modifier.height(22.dp))
            }

            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showKeypad) {
                    OutlinedButton(onClick = { showKeypad = false }) { Text("Hide Pad") }
                }
                CircularAction(
                    icon = Icons.Filled.CallEnd,
                    label = "End",
                    container = Color(0xFFEF4444),
                    onClick = { InCallCoordinator.disconnect(primary.id) }
                )
            }
        }
    }
}

@Composable
private fun CircularAction(
    icon: ImageVector,
    label: String,
    container: Color,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = container,
            modifier = Modifier.size(68.dp)
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(30.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = Color(0xFFE2E8F0))
    }
}

@Composable
private fun InCallTileButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = if (selected) Color(0xFF00E5FF) else Color(0xFF151E32),
            border = BorderStroke(1.dp, if (selected) Color(0xFF00E5FF) else Color(0x28FFFFFF)),
            modifier = Modifier.size(62.dp)
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    icon,
                    contentDescription = label,
                    tint = if (selected) Color(0xFF06131E) else Color(0xFFF1F5F9),
                    modifier = Modifier.size(26.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color(0xFFCBD5E1))
    }
}

@Composable
private fun DtmfPad(onDigit: (Char) -> Unit) {
    val rows = listOf(
        listOf('1', '2', '3'),
        listOf('4', '5', '6'),
        listOf('7', '8', '9'),
        listOf('*', '0', '#')
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                row.forEach { ch ->
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF151E32),
                        modifier = Modifier
                            .size(60.dp)
                            .clip(CircleShape)
                            .clickable { onDigit(ch) }
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                ch.toString(),
                                style = MaterialTheme.typography.titleLarge,
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}
