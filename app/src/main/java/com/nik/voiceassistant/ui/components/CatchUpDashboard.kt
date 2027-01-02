package com.nik.voiceassistant.ui.components

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.AlarmAdd
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MarkChatRead
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nik.voiceassistant.data.call.CallSummaryMeta
import com.nik.voiceassistant.data.call.CallSummaryStore
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore
import com.nik.voiceassistant.service.CatchUpReminder
import com.nik.voiceassistant.service.CatchUpSnapshot
import com.nik.voiceassistant.service.CatchUpStore
import com.nik.voiceassistant.service.PendingCallTaskRef
import com.nik.voiceassistant.service.WhatsAppAutoReplyEngine
import com.nik.voiceassistant.service.WhatsAppThreadSummary
import com.nik.voiceassistant.ui.PostCallSummaryActivity
import com.nik.voiceassistant.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val GLASS_BG_TOP = Color(0xFF0E1729)
private val GLASS_BG_BOTTOM = Color(0xFF090F1D)
private val GLASS_CARD_SURFACE = Color(0xFF121C30)
private val CYAN_ACCENT = Color(0xFF22D3EE)
private val EMERALD_ACCENT = Color(0xFF34D399)
private val AMBER_ACCENT = Color(0xFFFBBF24)
private val ROSE_ACCENT = Color(0xFFFB7185)

@Composable
fun rememberCatchUpSnapshot(): CatchUpSnapshot {
    val context = LocalContext.current
    val version by CatchUpStore.version.collectAsState()
    val recordsVersion by CallSummaryStore.recordsVersion.collectAsState()
    val waLogs by WhatsAppRuleStore.logs.collectAsState()
    val reminders by CatchUpStore.reminders.collectAsState()
    val initial = remember {
        CatchUpSnapshot(
            unreviewedCalls = emptyList(),
            waThreads = emptyList(),
            unreviewedWaThreads = emptyList(),
            unreviewedWaTurnsCount = 0,
            openCallTasks = emptyList(),
            activeReminders = emptyList(),
            attentionCount = 0,
            headline = "",
            totalPendingCount = 0
        )
    }
    val state by produceState(initial, version, recordsVersion, waLogs, reminders) {
        value = withContext(Dispatchers.IO) {
            CatchUpStore.buildLiveSnapshot(context)
        }
    }
    return state
}

@Composable
fun HomeCatchUpCard(
    snapshot: CatchUpSnapshot,
    onOpenHub: () -> Unit,
    onSpeakBrief: () -> Unit,
    onMarkAllSeen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasPending = snapshot.totalPendingCount > 0
    val hasAnyHistory = snapshot.waThreads.isNotEmpty()
    if (!hasPending && !hasAnyHistory) return

    val cardBrush = Brush.verticalGradient(
        colors = listOf(
            if (snapshot.attentionCount > 0) Color(0xFF182038) else GLASS_BG_TOP,
            GLASS_BG_BOTTOM
        )
    )
    val borderBrush = Brush.linearGradient(
        colors = if (snapshot.attentionCount > 0) {
            listOf(AMBER_ACCENT.copy(alpha = 0.6f), CYAN_ACCENT.copy(alpha = 0.35f))
        } else {
            listOf(CYAN_ACCENT.copy(alpha = 0.55f), Color(0xFF6366F1).copy(alpha = 0.25f))
        }
    )

    if (!hasPending) {
        // Ultra-compact caught-up pill when everything has been reviewed, still giving 1-tap Catch-Up access
        Surface(
            onClick = onOpenHub,
            shape = RoundedCornerShape(18.dp),
            color = GLASS_CARD_SURFACE.copy(alpha = 0.85f),
            border = BorderStroke(0.8.dp, CYAN_ACCENT.copy(alpha = 0.28f)),
            modifier = modifier.fillMaxWidth().padding(horizontal = Spacing.m)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.CheckCircle, null, tint = EMERALD_ACCENT, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Caught up · ${snapshot.waThreads.size} WA digest thread(s) saved",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFFCBD5E1),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text("Open Hub", style = MaterialTheme.typography.labelMedium, color = CYAN_ACCENT, fontWeight = FontWeight.SemiBold)
            }
        }
        return
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.m)
            .clip(RoundedCornerShape(22.dp))
            .background(cardBrush)
            .border(1.dp, borderBrush, RoundedCornerShape(22.dp))
            .clickable(onClick = onOpenHub)
            .padding(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(if (snapshot.attentionCount > 0) AMBER_ACCENT else CYAN_ACCENT)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (snapshot.attentionCount > 0) "Shiv Catch-Up • ${snapshot.attentionCount} Needs Attention" else "While You Were Away",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onMarkAllSeen, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.Filled.DoneAll,
                        contentDescription = "Mark all reviewed",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CatchUpMetricTile(
                    value = "${snapshot.unreviewedCalls.size}",
                    label = "New Calls",
                    accent = CYAN_ACCENT,
                    modifier = Modifier.weight(1f)
                )
                CatchUpMetricTile(
                    value = "${snapshot.unreviewedWaThreads.size}",
                    label = "WA Chats",
                    accent = EMERALD_ACCENT,
                    modifier = Modifier.weight(1f)
                )
                CatchUpMetricTile(
                    value = "${snapshot.openCallTasks.size + snapshot.activeReminders.size}",
                    label = "Tasks & Alarms",
                    accent = if (snapshot.openCallTasks.isNotEmpty() || snapshot.activeReminders.isNotEmpty()) AMBER_ACCENT else Color(0xFF94A3B8),
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                snapshot.headline,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFCBD5E1),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenHub,
                    colors = ButtonDefaults.buttonColors(containerColor = CYAN_ACCENT, contentColor = Color(0xFF06101B)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.AutoAwesome, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Catch-Up Hub", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onSpeakBrief,
                    border = BorderStroke(1.dp, CYAN_ACCENT.copy(alpha = 0.5f)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Filled.VolumeUp, null, tint = CYAN_ACCENT, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Brief Me", color = Color.White, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun CatchUpMetricTile(
    value: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(0.6.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = accent)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8), maxLines = 1)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatchUpHubDialog(
    snapshot: CatchUpSnapshot,
    onDismiss: () -> Unit,
    onSpeakBrief: () -> Unit
) {
    val context = LocalContext.current
    var tabIndex by rememberSaveable { mutableStateOf(0) }
    var addReminderOpen by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.9f),
            shape = RoundedCornerShape(26.dp),
            color = GLASS_BG_BOTTOM,
            border = BorderStroke(1.dp, CYAN_ACCENT.copy(alpha = 0.35f))
        ) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Shiv Catch-Up Hub",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            snapshot.headline,
                            style = MaterialTheme.typography.bodySmall,
                            color = CYAN_ACCENT,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onSpeakBrief) {
                        Icon(Icons.Filled.VolumeUp, contentDescription = "Read aloud", tint = CYAN_ACCENT)
                    }
                    IconButton(onClick = {
                        CatchUpStore.markAllReviewed(context)
                        Toast.makeText(context, "Marked all calls & WhatsApp as caught up", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Filled.DoneAll, contentDescription = "Mark all seen", tint = EMERALD_ACCENT)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color(0xFF94A3B8))
                    }
                }

                Spacer(Modifier.height(10.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    val tabs = listOf(
                        "Overview",
                        "WhatsApp (${snapshot.waThreads.size})",
                        "Tasks (${snapshot.openCallTasks.size + snapshot.activeReminders.size})"
                    )
                    tabs.forEachIndexed { idx, label ->
                        SegmentedButton(
                            selected = tabIndex == idx,
                            onClick = { tabIndex = idx },
                            shape = SegmentedButtonDefaults.itemShape(idx, tabs.size)
                        ) { Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
                    }
                }
                Spacer(Modifier.height(12.dp))

                when (tabIndex) {
                    0 -> CatchUpOverviewFeed(snapshot = snapshot, modifier = Modifier.weight(1f))
                    1 -> WhatsAppDigestFeed(
                        threads = snapshot.waThreads,
                        onOpenReminderComposer = { addReminderOpen = true },
                        modifier = Modifier.weight(1f)
                    )
                    else -> TasksAndRemindersFeed(
                        openTasks = snapshot.openCallTasks,
                        reminders = snapshot.activeReminders,
                        onAddCustomReminder = { addReminderOpen = true },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (addReminderOpen) {
        QuickCustomReminderDialog(
            onDismiss = { addReminderOpen = false },
            onSave = { title, detail, triggerMs ->
                CatchUpStore.scheduleReminder(
                    context = context,
                    title = title,
                    detail = detail,
                    triggerAtMs = triggerMs
                )
                addReminderOpen = false
                Toast.makeText(context, "Reminder scheduled", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun CatchUpOverviewFeed(
    snapshot: CatchUpSnapshot,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val fmt = remember { SimpleDateFormat("dd MMM, h:mm a", Locale.getDefault()) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        if (snapshot.unreviewedCalls.isEmpty() && snapshot.unreviewedWaThreads.isEmpty() &&
            snapshot.openCallTasks.isEmpty() && snapshot.activeReminders.isEmpty()
        ) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 36.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Filled.CheckCircle, null, tint = EMERALD_ACCENT, modifier = Modifier.size(40.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("Everything Reviewed!", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Switch to the WhatsApp tab to inspect grouped conversations anytime.",
                        color = Color(0xFF94A3B8),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        if (snapshot.unreviewedCalls.isNotEmpty()) {
            item {
                Text(
                    "Unreviewed Calls (${snapshot.unreviewedCalls.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = CYAN_ACCENT
                )
            }
            items(snapshot.unreviewedCalls.take(8), key = { "call_${it.id}" }) { call ->
                CallCatchUpCard(
                    call = call,
                    formattedTime = fmt.format(Date(call.endedAt)),
                    onOpen = {
                        context.startActivity(
                            Intent(context, PostCallSummaryActivity::class.java)
                                .putExtra(PostCallSummaryActivity.EXTRA_SUMMARY_ID, call.id)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    },
                    onRemind15m = {
                        CatchUpStore.scheduleReminder(
                            context = context,
                            title = "Call back ${call.callerLabel}",
                            detail = call.summarySnippet.ifBlank { "${call.category} call follow-up" },
                            targetLabel = call.callerLabel,
                            phoneNumber = call.callerNumber,
                            sourceCallId = call.id,
                            triggerAtMs = System.currentTimeMillis() + 15 * 60_000L
                        )
                        Toast.makeText(context, "Reminder set for 15 min", Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }

        val highlightWa = if (snapshot.unreviewedWaThreads.isNotEmpty()) snapshot.unreviewedWaThreads else snapshot.waThreads.take(4)
        if (highlightWa.isNotEmpty()) {
            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    if (snapshot.unreviewedWaThreads.isNotEmpty()) "WhatsApp Summaries (${snapshot.unreviewedWaThreads.size} Unread)"
                    else "Recent WhatsApp Summaries",
                    style = MaterialTheme.typography.labelLarge,
                    color = EMERALD_ACCENT
                )
            }
            items(highlightWa, key = { "ov_wa_${it.key}" }) { thread ->
                WhatsAppThreadCard(thread = thread)
            }
        }

        if (snapshot.openCallTasks.isNotEmpty() || snapshot.activeReminders.isNotEmpty()) {
            item {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Pending Tasks & Alarms (${snapshot.openCallTasks.size + snapshot.activeReminders.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = AMBER_ACCENT
                )
            }
            items(snapshot.openCallTasks.take(5), key = { "ov_task_${it.callId}_${it.item.id}" }) { ref ->
                OpenTaskCard(ref = ref)
            }
            items(snapshot.activeReminders.take(5), key = { "ov_rem_${it.id}" }) { rem ->
                ReminderRowCard(reminder = rem)
            }
        }
    }
}

@Composable
private fun CallCatchUpCard(
    call: CallSummaryMeta,
    formattedTime: String,
    onOpen: () -> Unit,
    onRemind15m: () -> Unit
) {
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(16.dp),
        color = GLASS_CARD_SURFACE,
        border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.09f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Call, null, tint = CYAN_ACCENT, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(call.callerLabel, color = Color.White, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(formattedTime, color = Color(0xFF94A3B8), style = MaterialTheme.typography.labelSmall)
            }
            Text(
                call.summarySnippet.ifBlank { "${call.category} call • ${call.durationSec}s" },
                color = Color(0xFFCBD5E1),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (call.openActionCount > 0) {
                    Text("${call.openActionCount} task(s)", color = AMBER_ACCENT, style = MaterialTheme.typography.labelSmall)
                }
                Spacer(Modifier.weight(1f))
                AssistChip(
                    onClick = onRemind15m,
                    label = { Text("Remind 15m", style = MaterialTheme.typography.labelSmall) },
                    leadingIcon = { Icon(Icons.Filled.AlarmAdd, null, Modifier.size(14.dp)) },
                    colors = AssistChipDefaults.assistChipColors(labelColor = Color.White, leadingIconContentColor = AMBER_ACCENT)
                )
            }
        }
    }
}

@Composable
fun WhatsAppDigestFeed(
    threads: List<WhatsAppThreadSummary>,
    onOpenReminderComposer: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val drafts by WhatsAppAutoReplyEngine.pendingDraftsFlow.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("All") }
    var editingDraft by remember { mutableStateOf<WhatsAppAutoReplyEngine.PendingDraft?>(null) }
    var editingReply by remember { mutableStateOf("") }

    val filtered = remember(threads, query, filter) {
        val q = query.trim().lowercase()
        threads.filter { t ->
            val matchFilter = when (filter) {
                "Attention" -> t.needsAttention
                "Unreviewed" -> t.unreviewedCount > 0
                "Drafts" -> t.latestStatus.equals("Draft", ignoreCase = true)
                else -> true
            }
            val matchQuery = q.isEmpty() ||
                t.chatTitle.lowercase().contains(q) ||
                t.oneLineSummary.lowercase().contains(q) ||
                t.turns.any { it.incomingPreview.lowercase().contains(q) || it.replyPreview.lowercase().contains(q) }
            matchFilter && matchQuery
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search person, summary, or message…") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear")
                }
            },
            shape = CircleShape,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
        )
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("All", "Attention", "Unreviewed", "Drafts").forEach { tag ->
                FilterChip(
                    selected = filter == tag,
                    onClick = { filter = tag },
                    label = { Text(tag, maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            if (drafts.isNotEmpty()) {
                items(drafts, key = { "draft_${it.id}" }) { draft ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF102A2E),
                        border = BorderStroke(1.dp, EMERALD_ACCENT.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Pending Approval • ${draft.chatTitle}", style = MaterialTheme.typography.labelLarge, color = EMERALD_ACCENT)
                            Text("In: ${draft.incomingText}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1))
                            Text("Shiv Draft: ${draft.replyText}", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    editingDraft = draft
                                    editingReply = draft.replyText
                                }) {
                                    Icon(Icons.Filled.Edit, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Edit & Send")
                                }
                                TextButton(onClick = { WhatsAppAutoReplyEngine.discardDraft(context, draft.id) }) {
                                    Text("Discard")
                                }
                            }
                        }
                    }
                }
            }

            if (filtered.isEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 36.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Outlined.Forum, null, tint = Color(0xFF64748B), modifier = Modifier.size(38.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("No WhatsApp thread digests match", color = Color.White, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Messages Shiv handles are grouped here by contact with 1-line summaries.",
                            color = Color(0xFF94A3B8),
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (onOpenReminderComposer != null) {
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = onOpenReminderComposer) {
                                Text("Add Follow-up Reminder")
                            }
                        }
                    }
                }
            } else {
                items(filtered, key = { it.key }) { thread ->
                    WhatsAppThreadCard(thread = thread)
                }
            }
        }
    }

    editingDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { editingDraft = null },
            title = { Text("Edit Draft -> ${draft.chatTitle}") },
            text = {
                OutlinedTextField(
                    value = editingReply,
                    onValueChange = { editingReply = it },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    WhatsAppAutoReplyEngine.sendEditedDraft(context, draft.id, editingReply)
                    editingDraft = null
                }) { Text("Send Reply") }
            },
            dismissButton = {
                TextButton(onClick = { editingDraft = null }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WhatsAppThreadCard(thread: WhatsAppThreadSummary) {
    val context = LocalContext.current
    var expanded by rememberSaveable(thread.key) { mutableStateOf(false) }
    val fmt = remember { SimpleDateFormat("dd MMM, h:mm a", Locale.getDefault()) }
    val timeOnly = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }
    val borderColor = when {
        thread.needsAttention -> AMBER_ACCENT.copy(alpha = 0.55f)
        thread.unreviewedCount > 0 -> CYAN_ACCENT.copy(alpha = 0.45f)
        else -> Color.White.copy(alpha = 0.08f)
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = GLASS_CARD_SURFACE,
        border = BorderStroke(0.9.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable { expanded = !expanded }
    ) {
        Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(if (thread.needsAttention) AMBER_ACCENT.copy(alpha = 0.2f) else CYAN_ACCENT.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        thread.chatTitle.firstOrNull()?.uppercase() ?: "W",
                        color = if (thread.needsAttention) AMBER_ACCENT else CYAN_ACCENT,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "${thread.chatTitle}${if (thread.isGroup) " (Group)" else ""}",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (thread.unreviewedCount > 0) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(CYAN_ACCENT.copy(alpha = 0.2f))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text("${thread.unreviewedCount} new", color = CYAN_ACCENT, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Text(
                        "${thread.totalTurns} turn(s) • ${fmt.format(Date(thread.latestTimestampMs))} • ${thread.ruleTitle}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = "Expand thread",
                    tint = Color(0xFF94A3B8)
                )
            }

            if (thread.needsAttention) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = AMBER_ACCENT.copy(alpha = 0.14f)
                ) {
                    Text(
                        "Needs Attention: ${thread.attentionReason}",
                        color = AMBER_ACCENT,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                thread.oneLineSummary,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFE2E8F0),
                maxLines = if (expanded) 4 else 2,
                overflow = TextOverflow.Ellipsis
            )

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    thread.turns.takeLast(8).forEach { turn ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.04f))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                "${turn.sender.ifBlank { thread.chatTitle }} (${timeOnly.format(Date(turn.timestampMs))})",
                                style = MaterialTheme.typography.labelSmall,
                                color = CYAN_ACCENT
                            )
                            Text(turn.incomingPreview, style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBD5E1))
                            Text("Shiv: ${turn.replyPreview}", style = MaterialTheme.typography.bodySmall, color = EMERALD_ACCENT)
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AssistChip(
                            onClick = {
                                CatchUpStore.scheduleReminder(
                                    context = context,
                                    title = "Check WhatsApp: ${thread.chatTitle}",
                                    detail = thread.oneLineSummary,
                                    targetLabel = thread.chatTitle,
                                    triggerAtMs = System.currentTimeMillis() + 15 * 60_000L
                                )
                                Toast.makeText(context, "Reminder set (+15m)", Toast.LENGTH_SHORT).show()
                            },
                            label = { Text("Remind 15m", style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = { Icon(Icons.Filled.AlarmAdd, null, Modifier.size(14.dp)) }
                        )
                        AssistChip(
                            onClick = {
                                CatchUpStore.scheduleReminder(
                                    context = context,
                                    title = "Follow up ${thread.chatTitle}",
                                    detail = thread.oneLineSummary,
                                    targetLabel = thread.chatTitle,
                                    triggerAtMs = System.currentTimeMillis() + 60 * 60_000L
                                )
                                Toast.makeText(context, "Reminder set (+1h)", Toast.LENGTH_SHORT).show()
                            },
                            label = { Text("Remind 1h", style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = { Icon(Icons.Filled.Alarm, null, Modifier.size(14.dp)) }
                        )
                        if (thread.unreviewedCount > 0) {
                            AssistChip(
                                onClick = { CatchUpStore.markThreadReviewed(context, thread.key) },
                                label = { Text("Mark Seen", style = MaterialTheme.typography.labelSmall) },
                                leadingIcon = { Icon(Icons.Filled.MarkChatRead, null, Modifier.size(14.dp)) }
                            )
                        }
                        AssistChip(
                            onClick = {
                                val launch = context.packageManager.getLaunchIntentForPackage("com.whatsapp")
                                if (launch != null) {
                                    context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                } else {
                                    Toast.makeText(context, "WhatsApp not installed", Toast.LENGTH_SHORT).show()
                                }
                            },
                            label = { Text("Open WA", style = MaterialTheme.typography.labelSmall) },
                            leadingIcon = { Icon(Icons.Filled.OpenInNew, null, Modifier.size(14.dp)) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TasksAndRemindersFeed(
    openTasks: List<PendingCallTaskRef>,
    reminders: List<CatchUpReminder>,
    onAddCustomReminder: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Action Items & Reminders", style = MaterialTheme.typography.titleSmall, color = Color.White)
                Button(
                    onClick = onAddCustomReminder,
                    colors = ButtonDefaults.buttonColors(containerColor = CYAN_ACCENT, contentColor = Color(0xFF06101B)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Filled.AlarmAdd, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New Alarm", style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        if (openTasks.isEmpty() && reminders.isEmpty()) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Filled.TaskAlt, null, tint = EMERALD_ACCENT, modifier = Modifier.size(38.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("No Pending Tasks or Reminders", color = Color.White, style = MaterialTheme.typography.titleSmall)
                }
            }
        }

        if (openTasks.isNotEmpty()) {
            item {
                Text("Open Call & WhatsApp Tasks (${openTasks.size})", style = MaterialTheme.typography.labelMedium, color = AMBER_ACCENT)
            }
            items(openTasks, key = { "task_${it.source}_${it.callId}_${it.item.id}" }) { ref ->
                OpenTaskCard(ref = ref)
            }
        }

        if (reminders.isNotEmpty()) {
            item {
                Text("Scheduled Reminders (${reminders.size})", style = MaterialTheme.typography.labelMedium, color = CYAN_ACCENT)
            }
            items(reminders, key = { "rem_${it.id}" }) { rem ->
                ReminderRowCard(reminder = rem)
            }
        }
    }
}

@Composable
private fun OpenTaskCard(ref: PendingCallTaskRef) {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = GLASS_CARD_SURFACE,
        border = BorderStroke(0.7.dp, AMBER_ACCENT.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = false,
                    onCheckedChange = {
                        if (ref.source == "whatsapp") {
                            CatchUpStore.markWaTaskDone(context, ref.item.id, true)
                        } else {
                            CallSummaryStore.updateActionItemDone(context, ref.callId, ref.item.id, true)
                        }
                    }
                )
                Column(Modifier.weight(1f)) {
                    Text(ref.item.text, style = MaterialTheme.typography.bodySmall, color = Color.White)
                    Text(
                        if (ref.source == "whatsapp") "From WhatsApp • ${ref.callerLabel}" else "From call • ${ref.callerLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ref.source == "whatsapp") EMERALD_ACCENT else Color(0xFF94A3B8)
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = {
                        CatchUpStore.scheduleReminder(
                            context = context,
                            title = ref.item.text.take(60),
                            detail = "From ${ref.callerLabel}",
                            targetLabel = ref.callerLabel,
                            phoneNumber = ref.callerNumber,
                            sourceCallId = ref.callId,
                            triggerAtMs = System.currentTimeMillis() + 15 * 60_000L
                        )
                        Toast.makeText(context, "Alarm set for 15 min", Toast.LENGTH_SHORT).show()
                    },
                    label = { Text("+15m", style = MaterialTheme.typography.labelSmall) },
                    leadingIcon = { Icon(Icons.Filled.AlarmAdd, null, Modifier.size(14.dp)) }
                )
                AssistChip(
                    onClick = {
                        CatchUpStore.scheduleReminder(
                            context = context,
                            title = ref.item.text.take(60),
                            detail = "From ${ref.callerLabel}",
                            targetLabel = ref.callerLabel,
                            phoneNumber = ref.callerNumber,
                            sourceCallId = ref.callId,
                            triggerAtMs = System.currentTimeMillis() + 60 * 60_000L
                        )
                        Toast.makeText(context, "Alarm set for 1 hour", Toast.LENGTH_SHORT).show()
                    },
                    label = { Text("+1h", style = MaterialTheme.typography.labelSmall) },
                    leadingIcon = { Icon(Icons.Filled.Alarm, null, Modifier.size(14.dp)) }
                )
                if (!ref.callerNumber.isNullOrBlank()) {
                    AssistChip(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", ref.callerNumber, null))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        },
                        label = { Text("Dial", style = MaterialTheme.typography.labelSmall) },
                        leadingIcon = { Icon(Icons.Filled.Call, null, Modifier.size(14.dp)) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ReminderRowCard(reminder: CatchUpReminder) {
    val context = LocalContext.current
    val fmt = remember { SimpleDateFormat("dd MMM, h:mm a", Locale.getDefault()) }
    val isDue = reminder.triggerAtMs <= System.currentTimeMillis()
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = GLASS_CARD_SURFACE,
        border = BorderStroke(0.8.dp, if (isDue) ROSE_ACCENT.copy(alpha = 0.5f) else CYAN_ACCENT.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Filled.NotificationsActive,
                null,
                tint = if (isDue) ROSE_ACCENT else CYAN_ACCENT,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(reminder.title, color = Color.White, style = MaterialTheme.typography.titleSmall)
                if (reminder.detail.isNotBlank()) {
                    Text(reminder.detail, color = Color(0xFFCBD5E1), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                }
                Text(
                    if (isDue) "Due now (${fmt.format(Date(reminder.triggerAtMs))})" else fmt.format(Date(reminder.triggerAtMs)),
                    color = if (isDue) ROSE_ACCENT else CYAN_ACCENT,
                    style = MaterialTheme.typography.labelSmall
                )
            }
            IconButton(onClick = { CatchUpStore.snoozeReminder(context, reminder.id, 15) }) {
                Icon(Icons.Filled.Snooze, contentDescription = "Snooze 15m", tint = AMBER_ACCENT, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = { CatchUpStore.markReminderDone(context, reminder.id, true) }) {
                Icon(Icons.Filled.Check, contentDescription = "Done", tint = EMERALD_ACCENT, modifier = Modifier.size(19.dp))
            }
            IconButton(onClick = { CatchUpStore.deleteReminder(context, reminder.id) }) {
                Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete", tint = Color(0xFF94A3B8), modifier = Modifier.size(18.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickCustomReminderDialog(
    onDismiss: () -> Unit,
    onSave: (title: String, detail: String, triggerAtMs: Long) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf("") }
    var delayPreset by remember { mutableStateOf(30) } // minutes; -1 = Tomorrow 9 AM

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Schedule Follow-Up Reminder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Reminder title (e.g. Call Sanjog)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = detail,
                    onValueChange = { detail = it },
                    label = { Text("Notes / summary (optional)") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("When to remind:", style = MaterialTheme.typography.labelSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(15 to "15m", 30 to "30m", 60 to "1 hour", 180 to "3 hours", -1 to "Tom 9 AM").forEach { (mins, label) ->
                        FilterChip(
                            selected = delayPreset == mins,
                            onClick = { delayPreset = mins },
                            label = { Text(label) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trigger = if (delayPreset < 0) {
                        Calendar.getInstance().apply {
                            add(Calendar.DAY_OF_YEAR, 1)
                            set(Calendar.HOUR_OF_DAY, 9)
                            set(Calendar.MINUTE, 0)
                            set(Calendar.SECOND, 0)
                        }.timeInMillis
                    } else {
                        System.currentTimeMillis() + delayPreset * 60_000L
                    }
                    onSave(title, detail, trigger)
                }
            ) { Text("Set Alarm") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
