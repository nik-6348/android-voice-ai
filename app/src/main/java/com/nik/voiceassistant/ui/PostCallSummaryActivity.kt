package com.nik.voiceassistant.ui

import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import java.net.URLEncoder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nik.voiceassistant.TranscriptItem
import com.nik.voiceassistant.VoiceSession
import com.nik.voiceassistant.data.call.CallSummaryRecord
import com.nik.voiceassistant.data.call.CallSummaryStore
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.service.CallHandoffController.Phase
import com.nik.voiceassistant.ui.theme.NikVoiceTheme
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dual-mode full-screen call experience:
 * - Live mode ([EXTRA_LIVE_MODE]): clean full-screen live call transcript & controls (no Hear button).
 *   Automatically transitions to Post-Call AI Summary mode when the call ends.
 * - Summary mode ([EXTRA_SUMMARY_ID]): displays AI summary, category/tags, action items checklist,
 *   local call recording audio playback, and full transcript.
 */
class PostCallSummaryActivity : FragmentActivity() {

    companion object {
        const val EXTRA_SUMMARY_ID = "extra_summary_id"
        const val EXTRA_LIVE_MODE = "extra_live_mode"

        private val LIVE_GREEN = Color(0xFF22C55E)
        private val PAUSED_AMBER = Color(0xFFF59E0B)
        private val END_RED = Color(0xFFEF4444)
    }

    private var summaryIdState by mutableStateOf<String?>(null)
    private var liveModeState by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readIntent(intent)
        setContent {
            NikVoiceTheme {
                PostCallSummaryHost(
                    requestedSummaryId = summaryIdState,
                    requestedLiveMode = liveModeState,
                    onClose = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        CallHandoffController.setFullScreenVisible(true)
    }

    override fun onPause() {
        CallHandoffController.setFullScreenVisible(false)
        super.onPause()
    }

    private fun readIntent(intent: Intent?) {
        summaryIdState = intent?.getStringExtra(EXTRA_SUMMARY_ID)
        liveModeState = intent?.getBooleanExtra(EXTRA_LIVE_MODE, false) == true
    }
}

@Composable
private fun PostCallSummaryHost(
    requestedSummaryId: String?,
    requestedLiveMode: Boolean,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val session = remember(context) { VoiceSession.get(context) }
    val callState by CallHandoffController.state.collectAsState()
    val latestRecord by CallSummaryStore.latestRecord.collectAsState()
    val recordsVersion by CallSummaryStore.recordsVersion.collectAsState()

    val showLive = requestedLiveMode && callState.inCall && requestedSummaryId == null

    if (showLive) {
        LiveCallFullScreen(
            callState = callState,
            session = session,
            onClose = onClose
        )
    } else {
        val record = remember(requestedSummaryId, latestRecord, recordsVersion) {
            when {
                !requestedSummaryId.isNullOrBlank() -> {
                    latestRecord?.takeIf { it.id == requestedSummaryId }
                        ?: CallSummaryStore.getById(context, requestedSummaryId)
                }
                else -> latestRecord ?: CallSummaryStore.getAll(context).firstOrNull()
            }
        }
        PostCallSummaryScreen(
            record = record,
            onToggleActionItem = { itemId, done ->
                record?.let {
                    CallSummaryStore.updateActionItemDone(context, it.id, itemId, done)
                }
            },
            onDelete = {
                record?.let {
                    CallSummaryStore.delete(context, it.id)
                    Toast.makeText(context, "Call summary deleted", Toast.LENGTH_SHORT).show()
                }
                onClose()
            },
            onClose = onClose
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LiveCallFullScreen(
    callState: CallHandoffController.HandoffState,
    session: VoiceSession,
    onClose: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val transcripts by session.transcripts.collectAsState()
    val lines = remember(transcripts) {
        transcripts.filter { it.sender == "user" || it.sender == "assistant" }
    }
    val listState = rememberLazyListState()
    var whisperText by remember { mutableStateOf("") }
    var elapsedSec by remember { mutableIntStateOf(0) }

    val isActive = callState.phase == Phase.SHIV_ACTIVE
    val statusColor by animateColorAsState(
        targetValue = if (isActive) Color(0xFF22C55E) else Color(0xFFF59E0B),
        animationSpec = tween(250),
        label = "liveColor"
    )
    val infinite = rememberInfiniteTransition(label = "livePulse")
    val dotAlpha by infinite.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dotAlpha"
    )

    LaunchedEffect(callState.callStartedAtMs, callState.inCall) {
        while (callState.inCall) {
            val base = callState.callStartedAtMs
            elapsedSec = if (base > 0L) ((System.currentTimeMillis() - base) / 1000L).toInt().coerceAtLeast(0) else 0
            delay(1000L)
        }
    }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) {
            listState.animateScrollToItem(lines.lastIndex)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        containerColor = scheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = scheme.surface),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(statusColor.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (isActive) Icons.Filled.SupportAgent else Icons.Filled.Mic,
                                contentDescription = null,
                                tint = statusColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = callState.callerLabel,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .alpha(if (isActive) dotAlpha else 1f)
                                        .clip(CircleShape)
                                        .background(statusColor)
                                )
                                Text(
                                    text = "${if (isActive) "Shiv live" else "You're live"} • ${formatDuration(elapsedSec)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = statusColor
                                )
                            }
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Minimize to overlay")
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = scheme.surfaceContainerLow,
                tonalElevation = 3.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Quick 1-tap whisper chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            "5 min mein call" to "Tell the caller politely that Nikhil will call them back in 5 minutes.",
                            "Gate pe rakh do" to "Tell them to leave the delivery at the gate with the security guard.",
                            "Message le lo" to "Ask for their name and short message, then confirm you will pass it to Nikhil.",
                            "Urgent?" to "Ask if this is urgent right now or if it can wait until later.",
                            "Bye bol do" to "Politely wrap up the call right now, say thank you and goodbye."
                        ).forEach { (label, prompt) ->
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { CallHandoffController.whisperToShiv(prompt) },
                                shape = RoundedCornerShape(16.dp),
                                color = scheme.surfaceContainerHigh,
                                border = BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.6f))
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    // Whisper input
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(scheme.surfaceContainerLowest)
                            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            if (whisperText.isEmpty()) {
                                Text(
                                    text = "Whisper an instruction to Shiv…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurfaceVariant.copy(alpha = 0.7f)
                                )
                            }
                            BasicTextField(
                                value = whisperText,
                                onValueChange = { whisperText = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = scheme.onSurface),
                                cursorBrush = SolidColor(scheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = {
                                        val msg = whisperText.trim()
                                        if (msg.isNotEmpty()) {
                                            CallHandoffController.whisperToShiv(msg)
                                            whisperText = ""
                                        }
                                    }
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Surface(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .clickable {
                                    val msg = whisperText.trim()
                                    if (msg.isNotEmpty()) {
                                        CallHandoffController.whisperToShiv(msg)
                                        whisperText = ""
                                    }
                                },
                            shape = CircleShape,
                            color = if (whisperText.isNotBlank()) scheme.primary else scheme.surfaceContainerHighest
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send whisper",
                                    tint = if (whisperText.isNotBlank()) scheme.onPrimary else scheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    // Bottom controls: Take Over (restores mic+vol automatically) + End Call (mic auto-muted while Shiv talks)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {

                        Button(
                            onClick = {
                                if (isActive) {
                                    CallHandoffController.takeOver()
                                    // Immediately return user to the real phone call screen (overlay collapses to compact amber pill)
                                    onClose()
                                } else {
                                    CallHandoffController.resumeShiv()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(50.dp),
                            shape = RoundedCornerShape(25.dp)
                        ) {
                            Icon(
                                if (isActive) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = if (isActive) "Take Over (Talk)" else "Resume Shiv",
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Surface(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .clickable { CallHandoffController.endCall() },
                            shape = CircleShape,
                            color = Color(0xFFEF4444)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.CallEnd,
                                    contentDescription = "End call",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Live Status Pills (Rule + Mic Mute + Caller Volume Silent toggle)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (callState.activeRuleTitle.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = scheme.primaryContainer
                    ) {
                        Text(
                            text = "Rule: ${callState.activeRuleTitle}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                if (isActive) {
                    if (callState.muteUserMic) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFF22C55E).copy(alpha = 0.14f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    Icons.Filled.MicOff,
                                    contentDescription = null,
                                    tint = Color(0xFF22C55E),
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Mic Muted",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF22C55E)
                                )
                            }
                        }
                    }
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { CallHandoffController.toggleSilentCallerVolumeNow() },
                        shape = RoundedCornerShape(14.dp),
                        color = if (callState.callerVolumeMutedNow) Color(0xFF3B82F6).copy(alpha = 0.16f) else scheme.surfaceContainerHigh
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                if (callState.callerVolumeMutedNow) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                                contentDescription = null,
                                tint = if (callState.callerVolumeMutedNow) Color(0xFF3B82F6) else scheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = if (callState.callerVolumeMutedNow) "Caller Vol Silent" else "Caller Vol On",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (callState.callerVolumeMutedNow) Color(0xFF3B82F6) else scheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            AnimatedVisibility(visible = callState.sensitiveWarning.isNotBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = scheme.errorContainer,
                    border = BorderStroke(1.dp, scheme.error.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Filled.Warning, contentDescription = null, tint = scheme.onErrorContainer)
                        Text(
                            text = callState.sensitiveWarning,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onErrorContainer
                        )
                    }
                }
            }

            if (lines.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Filled.GraphicEq,
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = if (isActive) "Recording & listening for caller…" else "Paused — tap Resume Shiv to hand back",
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant
                        )
                        Text(
                            text = "AI summary & audio recording will appear automatically when the call ends.",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant.copy(alpha = 0.75f)
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(lines, key = { it.id }) { item ->
                        ChatBubble(item)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PostCallSummaryScreen(
    record: CallSummaryRecord?,
    onToggleActionItem: (String, Boolean) -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scheme = MaterialTheme.colorScheme

    Scaffold(
        containerColor = scheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = scheme.surface),
                title = {
                    Text(
                        text = "Post-Call Summary",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    if (record != null) {
                        IconButton(onClick = { shareSummary(context, record) }) {
                            Icon(Icons.Filled.Share, contentDescription = "Share summary")
                        }
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Close")
                    }
                }
            )
        },
        bottomBar = {
            Surface(color = scheme.surfaceContainerLow, tonalElevation = 2.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (record != null) {
                        OutlinedButton(
                            onClick = onDelete,
                            modifier = Modifier.height(46.dp),
                            shape = RoundedCornerShape(23.dp)
                        ) {
                            Icon(Icons.Filled.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Delete")
                        }
                    }
                    Button(
                        onClick = onClose,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(23.dp)
                    ) {
                        Text("Done", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) { padding ->
        if (record == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No call summary available yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant
                )
            }
            return@Scaffold
        }

        val dateText = remember(record.endedAt) {
            SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(record.endedAt))
        }
        var callbackActionText by remember { mutableStateOf<String?>(null) }
        var callbackMinutes by remember { mutableIntStateOf(30) }
        var waFollowUpActionText by remember { mutableStateOf<String?>(null) }
        var waFollowUpMessage by remember { mutableStateOf("") }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Caller Header Card
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = scheme.surfaceContainerHigh
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(scheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (record.isIncoming) Icons.AutoMirrored.Filled.CallReceived
                                else Icons.AutoMirrored.Filled.CallMade,
                                contentDescription = null,
                                tint = scheme.onPrimaryContainer,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = record.callerLabel,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!record.callerNumber.isNullOrBlank() && record.callerNumber != record.callerLabel) {
                                Text(
                                    text = record.callerNumber,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = "${if (record.isIncoming) "Incoming" else "Outgoing"} • $dateText",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = scheme.surfaceContainerLowest
                        ) {
                            Text(
                                text = formatDuration(record.durationSec),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            // Category & Tags
            item {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = scheme.primary
                    ) {
                        Text(
                            text = record.category.ifBlank { "General" },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = scheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                    record.tags.filter { !it.equals(record.category, ignoreCase = true) }.forEach { tag ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = scheme.secondaryContainer
                        ) {
                            Text(
                                text = "#$tag",
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            // AI Summary Card
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    color = scheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.25f))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = scheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "AI Summary",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                if (record.isGenerating) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp
                                    )
                                }
                            }
                            if (record.summary.isNotBlank()) {
                                IconButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(record.summary))
                                        Toast.makeText(context, "Summary copied", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.ContentCopy,
                                        contentDescription = "Copy summary",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = when {
                                record.isGenerating -> androidx.compose.ui.text.AnnotatedString("Analyzing call transcript with AI…")
                                record.summary.isNotBlank() -> com.nik.voiceassistant.ui.components.highlightEntities(record.summary)
                                else -> androidx.compose.ui.text.AnnotatedString("No summary generated for this call.")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 21.sp,
                            color = if (record.isGenerating) scheme.onSurfaceVariant else scheme.onSurface
                        )
                    }
                }
            }

            // Action Items Card
            if (record.actionItems.isNotEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = scheme.surfaceContainerHigh
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.TaskAlt,
                                    contentDescription = null,
                                    tint = scheme.tertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Action Items",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            record.actionItems.forEach { item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { onToggleActionItem(item.id, !item.done) }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = item.done,
                                        onCheckedChange = { checked -> onToggleActionItem(item.id, checked) }
                                    )
                                    Text(
                                        text = item.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (item.done) scheme.onSurfaceVariant else scheme.onSurface,
                                        textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (item.done) {
                                        Icon(
                                            Icons.Filled.CheckCircle,
                                            contentDescription = null,
                                            tint = scheme.tertiary,
                                            modifier = Modifier
                                                .padding(end = 4.dp)
                                                .size(16.dp)
                                        )
                                    }
                                    if (!record.callerNumber.isNullOrBlank()) {
                                        IconButton(
                                            onClick = {
                                                callbackActionText = item.text
                                                callbackMinutes = 30
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                Icons.Outlined.Schedule,
                                                contentDescription = "Schedule Callback",
                                                tint = scheme.primary,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                waFollowUpActionText = item.text
                                                waFollowUpMessage = "Hi ${record.callerLabel}, following up on our call: ${item.text}"
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                Icons.AutoMirrored.Filled.Send,
                                                contentDescription = "WhatsApp Follow-up",
                                                tint = Color(0xFF22C55E),
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Call Recording Audio Player
            item {
                CallRecordingPlayerCard(recordingPath = record.recordingPath)
            }

            // Full Transcript
            item {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Outlined.Forum,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Transcript (${record.transcript.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (record.transcript.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = scheme.surfaceContainer
                    ) {
                        Text(
                            text = "No speech was transcribed during this call.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(record.transcript, key = { it.id }) { line ->
                    ChatBubble(line)
                }
            }
        }

        // 1-Tap Schedule Callback Dialog
        callbackActionText?.let { task ->
            val num = record.callerNumber.orEmpty()
            AlertDialog(
                onDismissRequest = { callbackActionText = null },
                title = { Text("Schedule AI Callback") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Call ${record.callerLabel} ($num) with goal:\n\"$task\"",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(15 to "15m", 30 to "30m", 60 to "1h", 180 to "3h").forEach { (mins, label) ->
                                FilterChip(
                                    selected = callbackMinutes == mins,
                                    onClick = { callbackMinutes = mins },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        val targetMs = System.currentTimeMillis() + callbackMinutes * 60_000L
                        val saved = com.nik.voiceassistant.data.call.CallAutomationStore.upsertScheduledCall(
                            context,
                            com.nik.voiceassistant.data.call.ScheduledOutgoingCall(
                                contactName = record.callerLabel,
                                phoneNumber = num,
                                customInstruction = task,
                                triggerAtMs = targetMs,
                                enabled = true
                            )
                        )
                        com.nik.voiceassistant.service.CallAutomationScheduler.scheduleOne(context, saved)
                        callbackActionText = null
                        Toast.makeText(context, "Callback armed in $callbackMinutes min", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("Arm Callback")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { callbackActionText = null }) { Text("Cancel") }
                }
            )
        }

        // 1-Tap WhatsApp Follow-up Composer
        waFollowUpActionText?.let {
            val digits = record.callerNumber.orEmpty().filter { c -> c.isDigit() }
            AlertDialog(
                onDismissRequest = { waFollowUpActionText = null },
                title = { Text("WhatsApp Follow-up") },
                text = {
                    OutlinedTextField(
                        value = waFollowUpMessage,
                        onValueChange = { waFollowUpMessage = it },
                        label = { Text("Message to ${record.callerLabel}") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        val encoded = runCatching { URLEncoder.encode(waFollowUpMessage, "UTF-8") }.getOrDefault(waFollowUpMessage)
                        val url = if (digits.isNotBlank()) "https://wa.me/$digits?text=$encoded" else "https://wa.me/?text=$encoded"
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                        waFollowUpActionText = null
                    }) {
                        Text("Open WhatsApp")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { waFollowUpActionText = null }) { Text("Cancel") }
                }
            )
        }
    }
}

@Composable
private fun CallRecordingPlayerCard(recordingPath: String?) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val playback = remember(recordingPath) {
        com.nik.voiceassistant.security.EncryptedFileVault.prepareAudioForPlayback(context, recordingPath)
    }
    val file = playback?.file

    DisposableEffect(playback) {
        onDispose {
            if (playback?.isTemporary == true) {
                runCatching { playback.file.delete() }
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceContainerHigh
    ) {
        if (file == null) {
            val fileExistsOnDisk = remember(recordingPath) {
                !recordingPath.isNullOrBlank() && File(recordingPath).let { it.exists() && it.length() > 44L }
            }
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    Icons.Filled.GraphicEq,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = if (fileExistsOnDisk) {
                        "Call recording file exists but could not be decrypted (created by an older version)."
                    } else {
                        "No audio recording saved for this call."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
            return@Surface
        }

        var isPlaying by remember { mutableStateOf(false) }
        var positionMs by remember { mutableLongStateOf(0L) }
        var durationMs by remember { mutableLongStateOf(0L) }
        var speed by remember { mutableFloatStateOf(1f) }

        val player = remember(file.absolutePath) {
            runCatching {
                MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    prepare()
                    durationMs = duration.toLong().coerceAtLeast(1L)
                    setOnCompletionListener {
                        isPlaying = false
                        positionMs = 0L
                        runCatching { seekTo(0) }
                    }
                }
            }.getOrNull()
        }

        DisposableEffect(player) {
            onDispose {
                runCatching {
                    player?.stop()
                    player?.release()
                }
            }
        }

        LaunchedEffect(isPlaying, player) {
            while (isPlaying && player != null) {
                positionMs = runCatching { player.currentPosition.toLong() }.getOrDefault(positionMs)
                delay(150L)
            }
        }

        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Call Recording",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            speed = when (speed) {
                                1f -> 1.5f
                                1.5f -> 2f
                                else -> 1f
                            }
                            runCatching {
                                if (isPlaying) {
                                    player?.playbackParams = player?.playbackParams!!.setSpeed(speed)
                                }
                            }
                        },
                    shape = RoundedCornerShape(10.dp),
                    color = scheme.surfaceContainerHighest
                ) {
                    Text(
                        text = if (speed == 1f) "1×" else if (speed == 1.5f) "1.5×" else "2×",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .clickable {
                            val mp = player ?: return@clickable
                            runCatching {
                                if (isPlaying) {
                                    mp.pause()
                                    isPlaying = false
                                } else {
                                    mp.playbackParams = mp.playbackParams.setSpeed(speed)
                                    mp.start()
                                    isPlaying = true
                                }
                            }
                        },
                    shape = CircleShape,
                    color = scheme.primary
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = scheme.onPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Slider(
                        value = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f,
                        onValueChange = { frac ->
                            val target = (frac * durationMs).toLong()
                            positionMs = target
                            runCatching { player?.seekTo(target.toInt()) }
                        },
                        modifier = Modifier.height(24.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatDuration((positionMs / 1000L).toInt()),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant
                        )
                        Text(
                            text = formatDuration((durationMs / 1000L).toInt()),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(item: TranscriptItem) {
    val scheme = MaterialTheme.colorScheme
    val isCaller = item.sender == "user"
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isCaller) Alignment.Start else Alignment.End
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 300.dp),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isCaller) 4.dp else 16.dp,
                bottomEnd = if (isCaller) 16.dp else 4.dp
            ),
            color = if (isCaller) scheme.surfaceContainerHigh else scheme.primaryContainer
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isCaller) "Caller" else "Shiv",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isCaller) scheme.onSurfaceVariant else scheme.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                    Text(
                        text = item.timeFormatted,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = if (isCaller) scheme.onSurfaceVariant.copy(alpha = 0.65f) else scheme.onPrimaryContainer.copy(alpha = 0.6f)
                    )
                }
                Text(
                    text = com.nik.voiceassistant.ui.components.highlightEntities(item.text),
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 20.sp,
                    color = if (isCaller) scheme.onSurface else scheme.onPrimaryContainer
                )
            }
        }
    }
}

private fun formatDuration(totalSec: Int): String {
    val safe = totalSec.coerceAtLeast(0)
    val min = safe / 60
    val sec = safe % 60
    return String.format(Locale.US, "%d:%02d", min, sec)
}

private fun shareSummary(context: android.content.Context, record: CallSummaryRecord) {
    val text = buildString {
        appendLine("Call Summary • ${record.callerLabel} (${formatDuration(record.durationSec)})")
        appendLine("Category: ${record.category}")
        if (record.tags.isNotEmpty()) appendLine("Tags: ${record.tags.joinToString(", ")}")
        appendLine()
        appendLine(record.summary)
        if (record.actionItems.isNotEmpty()) {
            appendLine()
            appendLine("Action Items:")
            record.actionItems.forEach { appendLine("${if (it.done) "[x]" else "[ ]"} ${it.text}") }
        }
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Call Summary: ${record.callerLabel}")
        putExtra(Intent.EXTRA_TEXT, text)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Share Call Summary"))
    }
}
