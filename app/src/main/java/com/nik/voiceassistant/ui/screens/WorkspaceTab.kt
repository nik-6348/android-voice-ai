package com.nik.voiceassistant.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.CallLog
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.nik.voiceassistant.VoiceAssistantViewModel
import com.nik.voiceassistant.data.call.CallSummaryMeta
import com.nik.voiceassistant.data.call.CallSummaryStore
import com.nik.voiceassistant.data.context.CalendarContextProvider
import com.nik.voiceassistant.data.dialer.DialerContact
import com.nik.voiceassistant.data.dialer.RecentCallLogEntry
import com.nik.voiceassistant.data.dialer.SimAccountOption
import com.nik.voiceassistant.data.dialer.T9DialerLogic
import com.nik.voiceassistant.data.dialer.TimelineEvent
import com.nik.voiceassistant.data.knowledge.KnowledgeBaseStore
import com.nik.voiceassistant.data.knowledge.KnowledgeEntryType
import com.nik.voiceassistant.data.knowledge.KnowledgeScope
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.service.DailyBriefManager
import com.nik.voiceassistant.service.WhatsAppAutoReplyEngine
import com.nik.voiceassistant.telecom.TelecomRoleHelper
import com.nik.voiceassistant.tools.CallPlacer
import com.nik.voiceassistant.ui.PostCallSummaryActivity
import com.nik.voiceassistant.ui.components.Badge
import com.nik.voiceassistant.ui.components.ScreenHeader
import com.nik.voiceassistant.ui.components.SectionCard
import com.nik.voiceassistant.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val CALL_GOAL_PRESETS = listOf(
    "Confirm meeting timing and availability",
    "Ask for quick status / payment update",
    "Handle delivery / courier instructions at gate",
    "Politely find out reason and take detailed message"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkspaceTab(
    viewModel: VoiceAssistantViewModel,
    onOpenSettings: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme

    val pendingDialNumber by viewModel.pendingDialNumber.collectAsState()
    val dailyBrief by DailyBriefManager.latestBrief.collectAsState()
    val pendingDrafts by WhatsAppAutoReplyEngine.pendingDraftsFlow.collectAsState()
    val waLogs by WhatsAppRuleStore.logs.collectAsState()
    val recordsVersion by CallSummaryStore.recordsVersion.collectAsState()

    var dialInput by rememberSaveable { mutableStateOf("") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showDialpad by rememberSaveable { mutableStateOf(true) }
    var selectedSection by rememberSaveable { mutableIntStateOf(0) } // 0 = Recents, 1 = Contacts, 2 = Brief
    var selectedSimIndex by rememberSaveable { mutableIntStateOf(0) }

    var contacts by remember { mutableStateOf<List<DialerContact>>(emptyList()) }
    var recentLogs by remember { mutableStateOf<List<RecentCallLogEntry>>(emptyList()) }
    var callSummaries by remember { mutableStateOf<List<CallSummaryMeta>>(emptyList()) }
    var simAccounts by remember { mutableStateOf<List<SimAccountOption>>(emptyList()) }
    var hasCalendarPerm by remember { mutableStateOf(CalendarContextProvider.hasPermission(context)) }
    var calendarStatus by remember { mutableStateOf("") }
    var isDefaultDialer by remember { mutableStateOf(TelecomRoleHelper.isDefaultDialer(context)) }

    var aiCallTarget by remember { mutableStateOf<Pair<String, String>?>(null) } // label to number
    var aiGoalDraft by rememberSaveable { mutableStateOf(CALL_GOAL_PRESETS.first()) }
    var selectedTimelineTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var editingDraft by remember { mutableStateOf<WhatsAppAutoReplyEngine.PendingDraft?>(null) }
    var editingDraftText by remember { mutableStateOf("") }

    val calendarPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCalendarPerm = granted
        if (granted) {
            scope.launch(Dispatchers.IO) {
                val txt = CalendarContextProvider.currentPromptContext(context)
                val b = DailyBriefManager.refreshInMemory(context)
                withContext(Dispatchers.Main) {
                    calendarStatus = txt.ifBlank { b.nextCalendarLabel }
                }
            }
        }
    }

    LaunchedEffect(pendingDialNumber) {
        val incoming = pendingDialNumber ?: return@LaunchedEffect
        if (incoming.isNotBlank()) {
            dialInput = incoming
            showDialpad = true
        }
        viewModel.consumeDialNumber()
    }

    LaunchedEffect(recordsVersion, Unit) {
        withContext(Dispatchers.IO) {
            WhatsAppRuleStore.ensureLoaded(context)
            DailyBriefManager.refreshInMemory(context)
            val c = T9DialerLogic.loadDeviceContacts(context)
            val r = T9DialerLogic.loadRecentCallLogs(context)
            val s = CallSummaryStore.getAllMetadata(context)
            val sims = T9DialerLogic.listSimAccounts(context)
            val cal = CalendarContextProvider.currentPromptContext(context)
            val dialer = TelecomRoleHelper.isDefaultDialer(context)
            withContext(Dispatchers.Main) {
                contacts = c
                recentLogs = r
                callSummaries = s
                simAccounts = sims
                calendarStatus = cal
                isDefaultDialer = dialer
                hasCalendarPerm = CalendarContextProvider.hasPermission(context)
            }
        }
    }

    val activeQuery = if (dialInput.isNotBlank()) dialInput else searchQuery
    val matchedContacts = remember(contacts, activeQuery) {
        T9DialerLogic.matchContacts(contacts, activeQuery, limit = 60)
    }
    val filteredRecents = remember(recentLogs, activeQuery) {
        if (activeQuery.isBlank()) recentLogs
        else recentLogs.filter {
            it.displayName.contains(activeQuery, ignoreCase = true) ||
                T9DialerLogic.normalizeDigits(it.number).contains(T9DialerLogic.normalizeDigits(activeQuery)) ||
                T9DialerLogic.toT9Digits(it.displayName).contains(T9DialerLogic.normalizeDigits(activeQuery))
        }
    }
    val chosenSim = simAccounts.getOrNull(selectedSimIndex)

    fun placeStandardCall(number: String, speaker: Boolean = false) {
        val clean = number.trim()
        if (clean.isBlank()) return
        scope.launch(Dispatchers.IO) {
            val res = CallPlacer.place(context, clean, speaker = speaker, phoneAccountHandle = chosenSim?.handle)
            if (!res.success && !res.error.isNullOrBlank()) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, res.error, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = Spacing.m)) {
        ScreenHeader(
            title = "Phone & Hub",
            subtitle = if (isDefaultDialer) "Default Phone active • T9 + Shiv AI" else "T9 AI Dialer & Contact Workspace"
        ) {
            IconButton(onClick = { showDialpad = !showDialpad }) {
                Icon(
                    Icons.Filled.Dialpad,
                    contentDescription = "Toggle Dialpad",
                    tint = if (showDialpad) scheme.primary else scheme.onSurfaceVariant
                )
            }
        }

        // Pending WhatsApp Drafts Edit-Before-Send Banner
        AnimatedVisibility(visible = pendingDrafts.isNotEmpty()) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = scheme.tertiaryContainer.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, scheme.tertiary.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.s)
            ) {
                Column(Modifier.padding(Spacing.s + 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${pendingDrafts.size} WhatsApp Draft(s) waiting approval",
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.tertiary
                    )
                    pendingDrafts.take(2).forEach { draft ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(draft.chatTitle, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(draft.replyText, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(
                                onClick = {
                                    editingDraft = draft
                                    editingDraftText = draft.replyText
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Filled.Edit, contentDescription = "Edit Draft", modifier = Modifier.size(18.dp))
                            }
                            FilledTonalButton(
                                onClick = { WhatsAppAutoReplyEngine.sendEditedDraft(context, draft.id, draft.replyText) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("Send", style = MaterialTheme.typography.labelSmall)
                            }
                            IconButton(
                                onClick = { WhatsAppAutoReplyEngine.discardDraft(context, draft.id) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = "Discard", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }

        // Section Filter + Live Calendar Chip
        Row(
            Modifier.fillMaxWidth().padding(bottom = Spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("Recents", "Contacts (${contacts.size})", "Daily Brief").forEachIndexed { idx, label ->
                FilterChip(
                    selected = selectedSection == idx,
                    onClick = { selectedSection = idx },
                    label = { Text(label, maxLines = 1) }
                )
            }
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search contacts, T9 digits, or numbers…") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Filled.Clear, contentDescription = "Clear")
                    }
                }
            },
            shape = CircleShape,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.xs)
        )

        // Main Scrollable Workspace Content
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            contentPadding = PaddingValues(bottom = Spacing.s)
        ) {
            when (selectedSection) {
                0 -> {
                    if (filteredRecents.isEmpty()) {
                        item {
                            EmptyWorkspaceHint(
                                text = "No recent calls yet. Dial a number below or tap Contacts.",
                                modifier = Modifier.padding(vertical = Spacing.l)
                            )
                        }
                    } else {
                        items(filteredRecents, key = { it.id }) { entry ->
                            RecentCallRow(
                                entry = entry,
                                onOpenTimeline = { selectedTimelineTarget = entry.displayName to entry.number },
                                onCall = { placeStandardCall(entry.number) },
                                onCallViaShiv = { aiCallTarget = entry.displayName to entry.number }
                            )
                        }
                    }
                }
                1 -> {
                    if (matchedContacts.isEmpty()) {
                        item {
                            EmptyWorkspaceHint(
                                text = "No matching contacts for \"$activeQuery\".",
                                modifier = Modifier.padding(vertical = Spacing.l)
                            )
                        }
                    } else {
                        items(matchedContacts, key = { "${it.id}_${it.normalizedDigits}" }) { c ->
                            ContactRow(
                                contact = c,
                                onOpenTimeline = { selectedTimelineTarget = c.name to c.phoneNumber },
                                onCall = { placeStandardCall(c.phoneNumber) },
                                onCallViaShiv = { aiCallTarget = c.name to c.phoneNumber }
                            )
                        }
                    }
                }
                else -> {
                    item {
                        DailyBriefCard(
                            brief = dailyBrief,
                            hasCalendarPerm = hasCalendarPerm,
                            calendarStatus = calendarStatus,
                            isDefaultDialer = isDefaultDialer,
                            onRefresh = {
                                scope.launch(Dispatchers.IO) {
                                    DailyBriefManager.refreshInMemory(context)
                                }
                            },
                            onPostNotif = { DailyBriefManager.postNotificationNow(context) },
                            onRequestCalendar = { calendarPermLauncher.launch(Manifest.permission.READ_CALENDAR) },
                            onOpenSettings = onOpenSettings
                        )
                    }
                }
            }
        }

        // Foldable T9 Smart Dialpad
        AnimatedVisibility(visible = showDialpad) {
            Surface(
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = scheme.surfaceContainerLow,
                border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.08f)),
                modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs, bottom = Spacing.xs)
            ) {
                Column(Modifier.padding(horizontal = Spacing.s, vertical = Spacing.s)) {
                    // Display typed digits + T9 best match + backspace
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = dialInput.ifBlank { "Dial number or T9 name…" },
                                style = MaterialTheme.typography.titleLarge,
                                color = if (dialInput.isBlank()) scheme.onSurfaceVariant else scheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val topHint = if (dialInput.isNotBlank()) matchedContacts.firstOrNull() else null
                            if (topHint != null) {
                                Text(
                                    text = "${topHint.name} (${topHint.phoneNumber})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clickable {
                                        dialInput = topHint.phoneNumber
                                    }
                                )
                            }
                        }
                        if (simAccounts.size > 1) {
                            FilterChip(
                                selected = true,
                                onClick = { selectedSimIndex = (selectedSimIndex + 1) % simAccounts.size },
                                label = { Text(chosenSim?.slotHint ?: "SIM", maxLines = 1) },
                                modifier = Modifier.padding(end = 4.dp)
                            )
                        }
                        if (dialInput.isNotEmpty()) {
                            IconButton(
                                onClick = { dialInput = dialInput.dropLast(1) },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = "Backspace")
                            }
                        }
                    }

                    Spacer(Modifier.height(4.dp))
                    T9PadGrid(onKey = { d -> dialInput += d })
                    Spacer(Modifier.height(8.dp))

                    val effectiveTarget = dialInput.trim().ifBlank { matchedContacts.firstOrNull()?.phoneNumber.orEmpty() }
                    val effectiveLabel = matchedContacts.firstOrNull()?.name ?: effectiveTarget
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                    ) {
                        Button(
                            onClick = {
                                if (effectiveTarget.isNotBlank()) placeStandardCall(effectiveTarget)
                                else Toast.makeText(context, "Enter a number first", Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF22C55E),
                                contentColor = Color(0xFF041309)
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Call")
                        }
                        Button(
                            onClick = {
                                if (effectiveTarget.isNotBlank()) {
                                    aiCallTarget = effectiveLabel to effectiveTarget
                                } else {
                                    Toast.makeText(context, "Enter a number first", Toast.LENGTH_SHORT).show()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = scheme.primary,
                                contentColor = scheme.onPrimary
                            ),
                            modifier = Modifier.weight(1.3f)
                        ) {
                            Icon(Icons.Filled.SupportAgent, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Call via Shiv")
                        }
                    }
                }
            }
        }
    }

    // Dialog 1: Call via Shiv Goal Selector
    aiCallTarget?.let { (label, number) ->
        AlertDialog(
            onDismissRequest = { aiCallTarget = null },
            title = { Text("Call $label via Shiv") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(
                        "Pick what Shiv should accomplish on this call ($number):",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CALL_GOAL_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = aiGoalDraft == preset,
                                onClick = { aiGoalDraft = preset },
                                label = { Text(preset.take(28), maxLines = 1) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = aiGoalDraft,
                        onValueChange = { aiGoalDraft = it },
                        label = { Text("Shiv's Call Mission") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val targetNum = number
                    val goal = aiGoalDraft
                    aiCallTarget = null
                    scope.launch(Dispatchers.IO) {
                        val res = CallHandoffController.startOutgoingAiCall(
                            context = context,
                            number = targetNum,
                            contactLabel = label,
                            purpose = goal,
                            phoneAccountHandle = chosenSim?.handle
                        )
                        if (!res.success) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, res.error ?: "Could not place AI call", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }) {
                    Text("Dial with Shiv")
                }
            },
            dismissButton = {
                TextButton(onClick = { aiCallTarget = null }) { Text("Cancel") }
            }
        )
    }

    // Dialog 2: 1-Click Edit-Before-Send WhatsApp Draft
    editingDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { editingDraft = null },
            title = { Text("Edit Draft -> ${draft.chatTitle}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(
                        "Incoming: ${draft.incomingText.take(140)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = editingDraftText,
                        onValueChange = { editingDraftText = it },
                        label = { Text("Your reply") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    WhatsAppAutoReplyEngine.sendEditedDraft(context, draft.id, editingDraftText)
                    editingDraft = null
                    Toast.makeText(context, "Sent WhatsApp reply", Toast.LENGTH_SHORT).show()
                }) {
                    Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Send Reply")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingDraft = null }) { Text("Cancel") }
            }
        )
    }

    // Dialog 3: Unified Contact Timeline (Calls + Summaries + WhatsApp + Notes)
    selectedTimelineTarget?.let { (name, number) ->
        val events = remember(name, number, callSummaries, waLogs, recentLogs) {
            T9DialerLogic.buildUnifiedTimeline(
                contactName = name,
                contactNumber = number,
                callSummaries = callSummaries,
                waLogs = waLogs,
                recentLogs = recentLogs
            )
        }
        var noteDraft by remember { mutableStateOf("") }
        val fmt = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }

        AlertDialog(
            onDismissRequest = { selectedTimelineTarget = null },
            title = {
                Column {
                    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (number.isNotBlank() && number != name) {
                        Text(number, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        FilledTonalButton(
                            onClick = {
                                selectedTimelineTarget = null
                                placeStandardCall(number)
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Filled.Call, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Call", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = {
                                selectedTimelineTarget = null
                                aiCallTarget = name to number
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Filled.SupportAgent, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Shiv AI", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = {
                                val digits = number.filter { it.isDigit() }
                                if (digits.isNotBlank()) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits"))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp)
                        ) {
                            Text("WA", maxLines = 1)
                        }
                    }

                    // Quick Add Contact Note into Scoped Knowledge Base
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = noteDraft,
                            onValueChange = { noteDraft = it },
                            placeholder = { Text("Add private/client note…") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            enabled = noteDraft.isNotBlank(),
                            onClick = {
                                val res = KnowledgeBaseStore.upsert(
                                    context = context,
                                    entry = com.nik.voiceassistant.data.knowledge.KnowledgeEntry(
                                        title = "Contact: $name",
                                        content = noteDraft.trim(),
                                        type = KnowledgeEntryType.CONTACT_NOTE,
                                        scope = KnowledgeScope.OWNER_ONLY,
                                        tags = "$name, $number"
                                    )
                                )
                                if (res.isSuccess) {
                                    noteDraft = ""
                                    Toast.makeText(context, "Saved note to Knowledge Base", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, res.exceptionOrNull()?.message ?: "Blocked", Toast.LENGTH_SHORT).show()
                                }
                            }
                        ) {
                            Text("Save")
                        }
                    }

                    HorizontalDivider()
                    if (events.isEmpty()) {
                        Text("No prior calls or WhatsApp auto-replies with $name.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(events.take(30)) { ev ->
                                when (ev) {
                                    is TimelineEvent.CallSummaryEvent -> {
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = scheme.surfaceContainerHigh,
                                            modifier = Modifier.fillMaxWidth().clickable {
                                                context.startActivity(
                                                    Intent(context, PostCallSummaryActivity::class.java).apply {
                                                        putExtra(PostCallSummaryActivity.EXTRA_SUMMARY_ID, ev.meta.id)
                                                    }
                                                )
                                            }
                                        ) {
                                            Column(Modifier.padding(10.dp)) {
                                                Text(
                                                    "AI Call Summary (${ev.meta.category}) • ${fmt.format(Date(ev.timestampMs))}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = scheme.primary
                                                )
                                                Text(
                                                    ev.meta.summarySnippet.ifBlank { "Tap to open call transcript & recording" },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                    is TimelineEvent.WhatsAppEvent -> {
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = scheme.surfaceContainerLow,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(Modifier.padding(10.dp)) {
                                                Text(
                                                    "WhatsApp (${ev.log.status}) • ${fmt.format(Date(ev.timestampMs))}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = scheme.tertiary
                                                )
                                                Text("In: ${ev.log.incomingPreview}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text("Out: ${ev.log.replyPreview}", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                    }
                                    is TimelineEvent.PhoneLogEvent -> {
                                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Outlined.History, null, Modifier.size(14.dp), tint = scheme.onSurfaceVariant)
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                "Phone Call (${ev.log.durationSec}s) • ${fmt.format(Date(ev.timestampMs))}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = scheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedTimelineTarget = null }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun DailyBriefCard(
    brief: com.nik.voiceassistant.service.DailyBrief?,
    hasCalendarPerm: Boolean,
    calendarStatus: String,
    isDefaultDialer: Boolean,
    onRefresh: () -> Unit,
    onPostNotif: () -> Unit,
    onRequestCalendar: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    SectionCard(
        title = brief?.title ?: "Shiv Daily Brief",
        icon = Icons.Filled.AutoAwesome,
        subtitle = "Morning & Evening digest + live calendar awareness"
    ) {
        if (brief != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Badge("${brief.callsHandledToday} Calls")
                Badge("${brief.openActionItemsCount} Tasks")
                Badge("${brief.whatsappRepliesToday} WA")
                if (brief.scheduledCallsUpcoming > 0) Badge("${brief.scheduledCallsUpcoming} Sched")
            }
            Spacer(Modifier.height(Spacing.s))
            brief.highlights.forEach { line ->
                Text("• $line", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp))
            }
        }
        Spacer(Modifier.height(Spacing.s))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            if (!hasCalendarPerm) {
                FilledTonalButton(onClick = onRequestCalendar, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.CalendarToday, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Connect Calendar", maxLines = 1)
                }
            } else {
                OutlinedButton(onClick = onRefresh, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.EventAvailable, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(calendarStatus.ifBlank { "Calendar Active" }.take(22), maxLines = 1)
                }
            }
            FilledTonalButton(onClick = onPostNotif) {
                Text("Send Digest")
            }
        }
        if (!isDefaultDialer) {
            Spacer(Modifier.height(Spacing.xs))
            TextButton(onClick = onOpenSettings) {
                Text("Set Shiv as Default Phone App (InCallService) in Settings ->")
            }
        }
    }
}

@Composable
private fun RecentCallRow(
    entry: RecentCallLogEntry,
    onOpenTimeline: () -> Unit,
    onCall: () -> Unit,
    onCallViaShiv: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val fmt = remember { SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()) }
    val (icon, tint) = when (entry.type) {
        CallLog.Calls.OUTGOING_TYPE -> Icons.AutoMirrored.Filled.CallMade to Color(0xFF00E5FF)
        CallLog.Calls.MISSED_TYPE -> Icons.AutoMirrored.Filled.CallMissed to Color(0xFFEF4444)
        else -> Icons.AutoMirrored.Filled.CallReceived to Color(0xFF22C55E)
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = scheme.surfaceContainerLow,
        border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.06f)),
        modifier = Modifier.fillMaxWidth().clickable { onOpenTimeline() }
    ) {
        Row(Modifier.padding(horizontal = Spacing.s + 2.dp, vertical = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Spacing.s))
            Column(Modifier.weight(1f)) {
                Text(entry.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${entry.number} • ${fmt.format(Date(entry.timestampMs))}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1)
            }
            IconButton(onClick = onCall, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Call, contentDescription = "Call", tint = Color(0xFF22C55E), modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onCallViaShiv, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.SupportAgent, contentDescription = "Call via Shiv", tint = scheme.primary, modifier = Modifier.size(19.dp))
            }
        }
    }
}

@Composable
private fun ContactRow(
    contact: DialerContact,
    onOpenTimeline: () -> Unit,
    onCall: () -> Unit,
    onCallViaShiv: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = scheme.surfaceContainerLow,
        border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.06f)),
        modifier = Modifier.fillMaxWidth().clickable { onOpenTimeline() }
    ) {
        Row(Modifier.padding(horizontal = Spacing.s + 2.dp, vertical = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(scheme.primary.copy(alpha = 0.25f), scheme.tertiary.copy(alpha = 0.22f)))),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    contact.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                    style = MaterialTheme.typography.labelLarge,
                    color = scheme.primary,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.width(Spacing.s))
            Column(Modifier.weight(1f)) {
                Text(contact.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(contact.phoneNumber, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1)
            }
            IconButton(onClick = onCall, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Call, contentDescription = "Call", tint = Color(0xFF22C55E), modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onCallViaShiv, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.SupportAgent, contentDescription = "Call via Shiv", tint = scheme.primary, modifier = Modifier.size(19.dp))
            }
        }
    }
}

@Composable
private fun T9PadGrid(onKey: (String) -> Unit) {
    val keys = listOf(
        listOf("1" to "", "2" to "ABC", "3" to "DEF"),
        listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
        listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
        listOf("*" to "", "0" to "+", "#" to "")
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        keys.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (digit, letters) ->
                    Surface(
                        onClick = { onKey(digit) },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.weight(1f).height(46.dp)
                    ) {
                        Column(
                            Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(digit, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (letters.isNotEmpty()) {
                                Text(letters, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyWorkspaceHint(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
