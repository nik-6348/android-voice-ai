package com.nik.voiceassistant.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nik.voiceassistant.R
import com.nik.voiceassistant.TranscriptItem
import com.nik.voiceassistant.VoiceAssistantViewModel
import com.nik.voiceassistant.data.history.ConversationSession
import com.nik.voiceassistant.ui.components.Badge
import com.nik.voiceassistant.ui.components.ConfirmDialog
import com.nik.voiceassistant.ui.components.EmptyState
import com.nik.voiceassistant.ui.components.ScreenHeader
import com.nik.voiceassistant.ui.components.safeList
import com.nik.voiceassistant.ui.components.safeSender
import com.nik.voiceassistant.ui.components.safeString
import com.nik.voiceassistant.ui.components.safeText
import com.nik.voiceassistant.ui.components.transcriptKeys
import com.nik.voiceassistant.ui.theme.Spacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Sessions come from Gson: any field can be null at runtime, so they are read through these
private fun ConversationSession.safeTitle(fallback: String) = safeString(title).ifBlank { fallback }
private fun ConversationSession.safeMessages(): List<TranscriptItem> = safeList(messages)
private fun ConversationSession.safeId() = safeString(id)

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun HistoryTab(
    viewModel: VoiceAssistantViewModel,
    onNavigateToAssistant: () -> Unit
) {
    val historySessions by viewModel.historySessions.collectAsState()
    val currentSessionId by viewModel.currentSessionId.collectAsState()
    val assistantName by viewModel.assistantName.collectAsState()
    var activeSegment by rememberSaveable { mutableStateOf(0) } // 0 = Chats, 1 = WhatsApp Inbox, 2 = Traces
    var searchQuery by rememberSaveable { mutableStateOf("") }
    // Dialogs by session id, so they survive rotation
    var viewingId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDeleteAll by rememberSaveable { mutableStateOf(false) }
    val untitled = stringResource(R.string.history_untitled)

    val sessions = remember(historySessions) { historySessions.filter { it.safeId().isNotEmpty() }.distinctBy { it.safeId() } }
    val filtered = remember(sessions, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) sessions
        else sessions.filter { s ->
            s.safeTitle("").contains(q, ignoreCase = true) || s.safeMessages().any { it.safeText.contains(q, ignoreCase = true) }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = Spacing.m)) {
        if (activeSegment == 2) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = Spacing.s, bottom = Spacing.xs)) {
                listOf("Chats", "WhatsApp", "Traces").forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = activeSegment == idx,
                        onClick = { activeSegment = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, 3)
                    ) { Text(label, maxLines = 1) }
                }
            }
            Box(Modifier.weight(1f)) {
                ActivityTab(viewModel)
            }
            return
        }

        ScreenHeader(
            title = stringResource(R.string.history_title),
            subtitle = pluralStringResource(R.plurals.history_count, sessions.size, sessions.size)
        ) {
            if (activeSegment == 0 && sessions.isNotEmpty()) {
                IconButton(onClick = { confirmDeleteAll = true }) {
                    Icon(Icons.Outlined.DeleteSweep, contentDescription = stringResource(R.string.delete_all_conversations))
                }
            }
            FilledTonalButton(onClick = { viewModel.startNewChat(); onNavigateToAssistant() }) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(Spacing.xs))
                Text(stringResource(R.string.new_chat))
            }
        }

        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(bottom = Spacing.s)) {
            listOf("Chats", "WhatsApp", "Traces").forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = activeSegment == idx,
                    onClick = { activeSegment = idx },
                    shape = SegmentedButtonDefaults.itemShape(idx, 3)
                ) { Text(label, maxLines = 1) }
            }
        }

        if (activeSegment == 1) {
            WhatsAppInboxSection(modifier = Modifier.weight(1f))
            return
        }

        val context = androidx.compose.ui.platform.LocalContext.current
        val recordsVersion by com.nik.voiceassistant.data.call.CallSummaryStore.recordsVersion.collectAsState()
        val waLogs by com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore.logs.collectAsState()
        val callStats by androidx.compose.runtime.produceState(0 to 0L, recordsVersion) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore.ensureLoaded(context)
                val count = com.nik.voiceassistant.data.call.CallSummaryStore.getAll(context).size
                val bytes = com.nik.voiceassistant.data.call.CallSummaryStore.totalStorageBytes(context)
                value = count to bytes
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.s),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s)
        ) {
            Surface(
                onClick = {
                    context.startActivity(
                        android.content.Intent(context, com.nik.voiceassistant.ui.CallHistoryActivity::class.java)
                    )
                },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = androidx.compose.foundation.BorderStroke(
                    1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                ),
                modifier = Modifier.weight(1f)
            ) {
                Column(Modifier.padding(Spacing.s + 2.dp)) {
                    Text("Call Recordings", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "${callStats.first} calls · ${size(callStats.second)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            var showWaLogSheet by remember { mutableStateOf(false) }
            Surface(
                onClick = { showWaLogSheet = true },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = androidx.compose.foundation.BorderStroke(
                    1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                ),
                modifier = Modifier.weight(1f)
            ) {
                Column(Modifier.padding(Spacing.s + 2.dp)) {
                    Text("WhatsApp Replies", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
                    Text(
                        "${waLogs.size} auto-replies",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (showWaLogSheet) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { showWaLogSheet = false },
                    title = { Text("Recent WhatsApp Auto-Replies (${waLogs.size})") },
                    text = {
                        if (waLogs.isEmpty()) {
                            Text("No WhatsApp auto-replies yet.", style = MaterialTheme.typography.bodyMedium)
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                                verticalArrangement = Arrangement.spacedBy(Spacing.s)
                            ) {
                                items(waLogs.take(25), key = { it.id }) { log ->
                                    Column {
                                        Text(
                                            "${log.chatTitle} (${log.status}) · ${log.ruleTitle}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            "In: ${log.incomingPreview}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "Out: ${log.replyPreview}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        HorizontalDivider(Modifier.padding(top = Spacing.xs))
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showWaLogSheet = false }) { Text("Close") }
                    }
                )
            }
        }

        AnimatedVisibility(visible = sessions.isNotEmpty()) {
            AnalyticsTileRow(sessions = sessions)
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text(stringResource(R.string.history_search)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) IconButton(onClick = { searchQuery = "" }) {
                    Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.cd_clear_search))
                }
            },
            shape = CircleShape,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.s)
        )

        if (filtered.isEmpty()) {
            EmptyState(
                icon = Icons.Outlined.Forum,
                title = if (searchQuery.isNotBlank()) stringResource(R.string.history_no_match, searchQuery) else stringResource(R.string.history_empty_title),
                message = stringResource(R.string.history_empty_body),
                modifier = Modifier.weight(1f)
            ) {
                Button(onClick = { viewModel.startNewChat(); onNavigateToAssistant() }) { Text(stringResource(R.string.action_start_talking)) }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Spacing.s),
                contentPadding = PaddingValues(bottom = Spacing.l)
            ) {
                items(filtered, key = { it.safeId() }) { session ->
                    HistorySessionCard(
                        session = session,
                        title = session.safeTitle(untitled),
                        isActive = session.safeId() == currentSessionId,
                        onContinue = { viewModel.resumeChat(session.safeId()); onNavigateToAssistant() },
                        onViewTranscript = { viewingId = session.safeId() },
                        onDelete = { deleteId = session.safeId() }
                    )
                }
            }
        }
    }

    viewingId?.let { id ->
        val session = sessions.firstOrNull { it.safeId() == id }
        if (session != null) TranscriptViewerDialog(
            session = session,
            title = session.safeTitle(untitled),
            assistantName = assistantName,
            onDismiss = { viewingId = null },
            onResumeChat = {
                viewingId = null
                viewModel.resumeChat(id)
                onNavigateToAssistant()
            }
        )
    }

    deleteId?.let { id ->
        val title = sessions.firstOrNull { it.safeId() == id }?.safeTitle(untitled) ?: untitled
        ConfirmDialog(
            title = stringResource(R.string.history_delete_title),
            message = stringResource(R.string.history_delete_body, title),
            confirmLabel = stringResource(R.string.action_delete),
            dismissLabel = stringResource(R.string.action_cancel),
            icon = Icons.Outlined.DeleteOutline,
            onConfirm = { viewModel.deleteChat(id); deleteId = null },
            onDismiss = { deleteId = null }
        )
    }

    if (confirmDeleteAll) {
        ConfirmDialog(
            title = stringResource(R.string.delete_all_conversations_title),
            message = stringResource(R.string.delete_all_conversations_body),
            confirmLabel = stringResource(R.string.action_delete_all),
            dismissLabel = stringResource(R.string.action_cancel),
            icon = Icons.Outlined.DeleteSweep,
            onConfirm = { viewModel.clearAllHistory(); confirmDeleteAll = false },
            onDismiss = { confirmDeleteAll = false }
        )
    }
}

@Composable
fun HistorySessionCard(
    session: ConversationSession,
    title: String,
    isActive: Boolean,
    onContinue: () -> Unit,
    onViewTranscript: () -> Unit,
    onDelete: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val messages = session.safeMessages()
    val dateStr = remember(session.updatedAt) { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(session.updatedAt)) }
    val userMsgs = messages.count { it.safeSender == "user" }
    val lastMsg = messages.lastOrNull { it.safeSender == "user" || it.safeSender == "assistant" }?.safeText
        ?: stringResource(R.string.history_no_messages)

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = if (isActive) scheme.secondaryContainer else scheme.surfaceContainerLow),
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(onClickLabel = stringResource(R.string.action_view_transcript), onClick = onViewTranscript)
    ) {
        Column(Modifier.padding(start = Spacing.m, end = Spacing.s, top = Spacing.m, bottom = Spacing.s)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = Spacing.s)) {
                if (isActive) {
                    Badge(stringResource(R.string.history_current), container = scheme.primary, content = scheme.onPrimary)
                    Spacer(Modifier.width(Spacing.s))
                }
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(Spacing.s))
                Text(dateStr, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            }
            Spacer(Modifier.size(Spacing.xs))
            Text(
                lastMsg, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = Spacing.s)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pluralStringResource(R.plurals.history_requests, userMsgs, userMsgs) + " · " + pluralStringResource(R.plurals.history_messages, messages.size, messages.size),
                    style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDelete) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(R.string.cd_delete_conversation, title))
                }
                TextButton(onClick = onContinue) {
                    Icon(if (isActive) Icons.AutoMirrored.Filled.Chat else Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Spacing.xs))
                    Text(stringResource(if (isActive) R.string.history_open else R.string.history_resume))
                }
            }
        }
    }
}

@Composable
fun TranscriptViewerDialog(
    session: ConversationSession,
    title: String,
    assistantName: String,
    onDismiss: () -> Unit,
    onResumeChat: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    val messages = session.safeMessages()
    val keys = remember(messages) { transcriptKeys(messages) }
    val scheme = MaterialTheme.colorScheme

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.88f),
            shape = MaterialTheme.shapes.extraLarge,
            color = scheme.surfaceContainerHigh
        ) {
            Column(Modifier.padding(Spacing.m)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(pluralStringResource(R.plurals.history_messages, messages.size, messages.size), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.action_close)) }
                }
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text(stringResource(R.string.history_tab_chat)) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text(stringResource(R.string.history_tab_timeline)) }
                    )
                }
                Spacer(Modifier.size(Spacing.s))
                if (selectedTab == 0) {
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        itemsIndexed(messages, key = { i, _ -> keys.getOrElse(i) { "pos-$i" } }) { _, item ->
                            TranscriptBubble(item, assistantName)
                        }
                    }
                } else {
                    TimelineTab(messages = messages, modifier = Modifier.weight(1f))
                }
                HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        val fullText = messages.joinToString("\n\n") { "${it.safeSender.uppercase()}: ${it.safeText}" }
                        clipboard.setText(AnnotatedString(fullText))
                        copied = true
                    }) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text(stringResource(if (copied) R.string.copied_all else R.string.action_copy_all))
                    }
                    Box(Modifier.weight(1f))
                    Button(onClick = onResumeChat) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text(stringResource(R.string.history_continue))
                    }
                }
            }
        }
    }
}

@Composable
private fun TimelineTab(
    messages: List<TranscriptItem>,
    modifier: Modifier = Modifier
) {
    val toolMessages = remember(messages) { messages.filter { it.safeSender == "tool" } }
    val scheme = MaterialTheme.colorScheme
    val cyanAccent = Color(0xFF00E5FF)

    if (toolMessages.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(Spacing.m),
            contentAlignment = Alignment.Center
        ) {
            EmptyState(
                icon = Icons.Outlined.Forum,
                title = stringResource(R.string.timeline_empty),
                message = ""
            )
        }
    } else {
        LazyColumn(
            modifier = modifier
                .fillMaxSize()
                .padding(vertical = Spacing.s),
            verticalArrangement = Arrangement.Top
        ) {
            itemsIndexed(toolMessages) { index, item ->
                val timeOffset = (index * 30).let { s ->
                    "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
                }
                val rawText = item.safeText
                val actionName = rawText.removePrefix("Executed ")
                    .substringBefore(":")
                    .replace('_', ' ')
                    .trim()
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
                val detailText = if (rawText.contains(":")) rawText.substringAfter(":").trim() else ""

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(24.dp)
                            .padding(top = 4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(cyanAccent)
                        )
                        if (index < toolMessages.size - 1) {
                            Canvas(
                                modifier = Modifier
                                    .width(2.dp)
                                    .heightIn(min = 28.dp)
                            ) {
                                drawLine(
                                    color = scheme.onSurfaceVariant.copy(alpha = 0.3f),
                                    start = androidx.compose.ui.geometry.Offset(size.width / 2f, 0f),
                                    end = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height),
                                    strokeWidth = 2.dp.toPx()
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(Spacing.s))

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = actionName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = stringResource(R.string.timeline_action_prefix, timeOffset),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant
                            )
                        }
                        if (detailText.isNotBlank()) {
                            Text(
                                text = detailText,
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalyticsTileRow(
    sessions: List<ConversationSession>,
    modifier: Modifier = Modifier
) {
    val allMessages = sessions.flatMap { it.safeMessages() }
    val totalActions = countActions(allMessages)
    val totalApps = countDistinctApps(allMessages)
    val cyanAccent = Color(0xFF00E5FF)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        AnalyticsTile(
            value = "${sessions.size}",
            label = stringResource(R.string.analytics_tasks),
            cyanAccent = cyanAccent,
            modifier = Modifier.weight(1f)
        )
        AnalyticsTile(
            value = "$totalApps",
            label = stringResource(R.string.analytics_apps),
            cyanAccent = cyanAccent,
            modifier = Modifier.weight(1f)
        )
        AnalyticsTile(
            value = "$totalActions",
            label = stringResource(R.string.analytics_actions),
            cyanAccent = cyanAccent,
            modifier = Modifier.weight(1f)
        )
        AnalyticsTile(
            value = "100%",
            label = stringResource(R.string.analytics_success),
            cyanAccent = cyanAccent,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun AnalyticsTile(
    value: String,
    label: String,
    cyanAccent: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                color = cyanAccent,
                textAlign = TextAlign.Center
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun WhatsAppInboxSection(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val logs by com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore.logs.collectAsState()
    val drafts by com.nik.voiceassistant.service.WhatsAppAutoReplyEngine.pendingDraftsFlow.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("All") }
    var editingDraft by remember { mutableStateOf<com.nik.voiceassistant.service.WhatsAppAutoReplyEngine.PendingDraft?>(null) }
    var editingReply by remember { mutableStateOf("") }
    val fmt = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }

    val filtered = remember(logs, query, filter) {
        val q = query.trim().lowercase()
        logs.filter { log ->
            val matchesFilter = when (filter) {
                "Sent" -> log.status.equals("Sent", ignoreCase = true)
                "Drafts" -> log.status.equals("Draft", ignoreCase = true)
                "Paused/Err" -> !log.status.equals("Sent", ignoreCase = true) && !log.status.equals("Draft", ignoreCase = true)
                else -> true
            }
            val matchesQuery = q.isEmpty() ||
                log.chatTitle.lowercase().contains(q) ||
                log.incomingPreview.lowercase().contains(q) ||
                log.replyPreview.lowercase().contains(q) ||
                log.ruleTitle.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search WhatsApp chats or replies…") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear")
                }
            },
            shape = CircleShape,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.xs)
        )
        Row(
            Modifier.fillMaxWidth().padding(bottom = Spacing.s),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            listOf("All", "Sent", "Drafts", "Paused/Err").forEach { tag ->
                FilterChip(
                    selected = filter == tag,
                    onClick = { filter = tag },
                    label = { Text(tag, maxLines = 1) }
                )
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Spacing.s),
            contentPadding = PaddingValues(bottom = Spacing.l)
        ) {
            if (drafts.isNotEmpty()) {
                items(drafts, key = { "draft_${it.id}" }) { draft ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = scheme.tertiaryContainer.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Pending Draft • ${draft.chatTitle}", style = MaterialTheme.typography.labelLarge, color = scheme.tertiary)
                            Text("In: ${draft.incomingText}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            Text("Out: ${draft.replyText}", style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                                FilledTonalButton(onClick = {
                                    editingDraft = draft
                                    editingReply = draft.replyText
                                }) {
                                    Icon(Icons.Filled.Edit, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Edit & Send")
                                }
                                TextButton(onClick = {
                                    com.nik.voiceassistant.service.WhatsAppAutoReplyEngine.discardDraft(context, draft.id)
                                }) { Text("Discard") }
                            }
                        }
                    }
                }
            }

            if (filtered.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Outlined.Forum,
                        title = "No WhatsApp auto-replies match",
                        message = "Incoming personal or opt-in group messages handled by Shiv appear here.",
                        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xl)
                    ) {}
                }
            } else {
                items(filtered, key = { it.id }) { log ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerLow),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    "${log.chatTitle}${if (log.isGroup) " (Group)" else ""}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = scheme.primary
                                )
                                Badge("${log.status} • ${fmt.format(Date(log.timestampMs))}")
                            }
                            Text("Rule: ${log.ruleTitle}", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                            Text("In: ${log.incomingPreview}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            Text("Out: ${log.replyPreview}", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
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
                    com.nik.voiceassistant.service.WhatsAppAutoReplyEngine.sendEditedDraft(context, draft.id, editingReply)
                    editingDraft = null
                }) { Text("Send Reply") }
            },
            dismissButton = {
                TextButton(onClick = { editingDraft = null }) { Text("Cancel") }
            }
        )
    }
}


