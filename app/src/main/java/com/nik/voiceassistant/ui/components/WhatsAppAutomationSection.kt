package com.nik.voiceassistant.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.data.whatsapp.WhatsAppMatcherType
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyLog
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyMode
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyRule
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleLogic
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore
import com.nik.voiceassistant.data.whatsapp.WhatsAppTarget
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.service.MacroNotificationListener
import com.nik.voiceassistant.ui.theme.Spacing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Shared WhatsApp Auto-Reply Rules UI block used inside AutomationsTab (Unified Rules Hub)
 * and summarized inside SettingsTab.
 * - Personal chats ONLY by default (universal rule never touches groups).
 * - Multi-select contacts AND opt-in specific group rules.
 * - Default 0s cooldown so EVERY incoming message gets a natural context-aware reply.
 */
@Composable
fun WhatsAppAutomationManagerBlock(
    initiallyExpanded: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    LaunchedEffect(context) { WhatsAppRuleStore.ensureLoaded(context) }

    val masterEnabled by WhatsAppRuleStore.masterEnabled.collectAsState()
    val rules by WhatsAppRuleStore.rules.collectAsState()
    val seenGroups by WhatsAppRuleStore.seenGroups.collectAsState()
    val logs by WhatsAppRuleStore.logs.collectAsState()
    val notifAccessOk = remember(masterEnabled, rules.size) { MacroNotificationListener.isEnabled(context) }

    var expanded by remember { mutableStateOf(initiallyExpanded) }
    var showNewRule by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<WhatsAppReplyRule?>(null) }
    var showLogs by remember { mutableStateOf(false) }

    val waGreen = Color(0xFF22C55E)

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Chat,
                    contentDescription = null,
                    tint = waGreen,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(Spacing.s))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "WhatsApp Auto-Reply Rules",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${if (masterEnabled) "ON" else "OFF"} • ${rules.size} rule(s) • Personal only by default",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (masterEnabled) waGreen else scheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = masterEnabled,
                    onCheckedChange = { WhatsAppRuleStore.setMasterEnabled(context, it) }
                )
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = scheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    if (!notifAccessOk) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = scheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "Notification access is off. Turn it on so Shiv can read & reply to WhatsApp messages.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    }
                                ) {
                                    Text("Enable")
                                }
                            }
                        }
                    }

                    Button(
                        onClick = { showNewRule = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("New WhatsApp Rule")
                    }

                    if (rules.isEmpty()) {
                        Text(
                            "No WhatsApp rules yet. Create a Universal Personal Chat rule, a Multi-Contact rule, or an opt-in Specific Group rule. Groups are ignored by default.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            rules.forEach { rule ->
                                WhatsAppRuleCard(
                                    rule = rule,
                                    onToggle = { enabled ->
                                        WhatsAppRuleStore.toggleRule(context, rule.id, enabled)
                                    },
                                    onEdit = { editingRule = rule },
                                    onDelete = {
                                        WhatsAppRuleStore.deleteRule(context, rule.id)
                                    }
                                )
                            }
                        }
                    }

                    if (logs.isNotEmpty()) {
                        HorizontalDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showLogs = !showLogs },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                "Recent Auto-Replies (${logs.size})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { WhatsAppRuleStore.clearLogs(context) }) {
                                    Text("Clear")
                                }
                                Icon(
                                    if (showLogs) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                    contentDescription = null
                                )
                            }
                        }
                        AnimatedVisibility(visible = showLogs) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                logs.take(10).forEach { log ->
                                    WhatsAppLogRow(log)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewRule || editingRule != null) {
        WhatsAppRuleDialog(
            initial = editingRule,
            seenGroups = seenGroups,
            onDismiss = {
                showNewRule = false
                editingRule = null
            },
            onSave = { savedRule ->
                val stored = WhatsAppRuleStore.upsertRule(context, savedRule)
                showNewRule = false
                editingRule = null
                Toast.makeText(context, "Saved WhatsApp rule: ${stored.title}", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun WhatsAppRuleCard(
    rule: WhatsAppReplyRule,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val targetLabel = remember(rule) { WhatsAppRuleLogic.describeRuleTarget(rule) }
    val windowLabel = remember(rule) { WhatsAppRuleLogic.describeTimeWindow(rule) }
    val icon = when (rule.matcherType) {
        WhatsAppMatcherType.SPECIFIC_GROUPS -> Icons.Filled.Group
        WhatsAppMatcherType.SPECIFIC_CONTACTS -> Icons.Filled.Contacts
        WhatsAppMatcherType.ALL_PERSONAL -> Icons.Filled.Person
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = scheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = Color(0xFF22C55E), modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        rule.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "$targetLabel • $windowLabel • ${rule.replyMode.label} • ${if (rule.cooldownSeconds == 0) "Every msg" else "${rule.cooldownSeconds}s cd"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF22C55E)
                    )
                }
                Switch(checked = rule.enabled, onCheckedChange = onToggle)
            }
            Text(
                "\"${rule.customInstruction}\"",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.Edit, contentDescription = "Edit rule", modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete rule", modifier = Modifier.size(17.dp))
                }
            }
        }
    }
}

@Composable
private fun WhatsAppLogRow(log: WhatsAppReplyLog) {
    val scheme = MaterialTheme.colorScheme
    val timeStr = remember(log.timestampMs) {
        SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(log.timestampMs))
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = scheme.surfaceContainerHighest.copy(alpha = 0.65f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "${log.chatTitle}${if (log.isGroup) " (Group)" else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${log.status} • $timeStr",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
            }
            Text(
                "In: ${log.incomingPreview}",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "Out: ${log.replyPreview}",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WhatsAppRuleDialog(
    initial: WhatsAppReplyRule?,
    seenGroups: List<String>,
    onDismiss: () -> Unit,
    onSave: (WhatsAppReplyRule) -> Unit
) {
    val context = LocalContext.current
    var title by remember { mutableStateOf(initial?.title.orEmpty()) }
    var matcherType by remember { mutableStateOf(initial?.matcherType ?: WhatsAppMatcherType.ALL_PERSONAL) }
    var targets by remember { mutableStateOf(initial?.targets.orEmpty()) }
    var manualTarget by remember { mutableStateOf("") }
    var keyword by remember { mutableStateOf(initial?.keywordContains.orEmpty()) }
    var onlyMentioned by remember { mutableStateOf(initial?.onlyWhenMentionedInGroup ?: false) }
    var useTimeWindow by remember { mutableStateOf(initial?.startHour != null && initial.endHour != null) }
    var startHour by remember { mutableStateOf(String.format(Locale.US, "%02d", initial?.startHour ?: 23)) }
    var startMin by remember { mutableStateOf(String.format(Locale.US, "%02d", initial?.startMinute ?: 0)) }
    var endHour by remember { mutableStateOf(String.format(Locale.US, "%02d", initial?.endHour ?: 7)) }
    var endMin by remember { mutableStateOf(String.format(Locale.US, "%02d", initial?.endMinute ?: 0)) }
    var replyMode by remember { mutableStateOf(initial?.replyMode ?: WhatsAppReplyMode.AUTO_SEND) }
    var cooldownSec by remember { mutableStateOf(initial?.cooldownSeconds ?: 0) }
    var languageKey by remember { mutableStateOf(initial?.languageKey ?: "auto") }
    var instruction by remember { mutableStateOf(initial?.customInstruction.orEmpty()) }
    var showMultiPicker by remember { mutableStateOf(false) }

    val contactsPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) showMultiPicker = true
        else Toast.makeText(context, "Allow Contacts permission to pick contacts", Toast.LENGTH_SHORT).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New WhatsApp Rule" else "Edit WhatsApp Rule") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.s)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Rule title") },
                    placeholder = { Text("e.g. Personal Chats / Office Group / Family") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Who should Shiv reply to?", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    WhatsAppMatcherType.entries.forEach { m ->
                        FilterChip(
                            selected = matcherType == m,
                            onClick = { matcherType = m },
                            label = { Text(m.label) }
                        )
                    }
                }

                when (matcherType) {
                    WhatsAppMatcherType.ALL_PERSONAL -> {
                        Text(
                            "Replies to all 1:1 personal WhatsApp chats. Group chats are strictly ignored.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    WhatsAppMatcherType.SPECIFIC_CONTACTS -> {
                        OutlinedButton(
                            onClick = {
                                val ok = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                                if (ok) showMultiPicker = true else contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Filled.Contacts, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (targets.isEmpty()) "Pick Contacts (Multi-Select)" else "Edit Contacts (${targets.size})")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            OutlinedTextField(
                                value = manualTarget,
                                onValueChange = { manualTarget = it },
                                label = { Text("Or add contact name/number") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                enabled = manualTarget.isNotBlank(),
                                onClick = {
                                    val raw = manualTarget.trim()
                                    val isNum = raw.count(Char::isDigit) >= 3
                                    val t = WhatsAppTarget(name = if (isNum) "" else raw, number = if (isNum) raw else "")
                                    if (targets.none { it == t }) targets = targets + t
                                    manualTarget = ""
                                }
                            ) { Text("+ Add") }
                        }
                        if (targets.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                targets.forEach { t ->
                                    FilterChip(
                                        selected = true,
                                        onClick = { targets = targets.filterNot { it == t } },
                                        label = { Text("${t.name.ifBlank { t.number }} ×") }
                                    )
                                }
                            }
                        }
                    }
                    WhatsAppMatcherType.SPECIFIC_GROUPS -> {
                        Text(
                            "Opt-in only: Shiv will reply ONLY inside the exact groups listed below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (seenGroups.isNotEmpty()) {
                            Text("Recently seen groups (tap to toggle):", style = MaterialTheme.typography.labelSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                seenGroups.take(12).forEach { gName ->
                                    val selected = targets.any { it.name.equals(gName, ignoreCase = true) }
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            targets = if (selected) {
                                                targets.filterNot { it.name.equals(gName, ignoreCase = true) }
                                            } else {
                                                targets + WhatsAppTarget(name = gName)
                                            }
                                        },
                                        label = { Text(gName) }
                                    )
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            OutlinedTextField(
                                value = manualTarget,
                                onValueChange = { manualTarget = it },
                                label = { Text("Add group name") },
                                placeholder = { Text("e.g. Office Team") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                enabled = manualTarget.isNotBlank(),
                                onClick = {
                                    val raw = manualTarget.trim()
                                    if (targets.none { it.name.equals(raw, ignoreCase = true) }) {
                                        targets = targets + WhatsAppTarget(name = raw)
                                    }
                                    manualTarget = ""
                                }
                            ) { Text("+ Add") }
                        }
                        if (targets.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                targets.forEach { t ->
                                    FilterChip(
                                        selected = true,
                                        onClick = { targets = targets.filterNot { it == t } },
                                        label = { Text("${t.name} ×") }
                                    )
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Only when @mentioned or name used", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            Switch(checked = onlyMentioned, onCheckedChange = { onlyMentioned = it })
                        }
                    }
                }

                Text("Reply mode", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    WhatsAppReplyMode.entries.forEach { mode ->
                        FilterChip(
                            selected = replyMode == mode,
                            onClick = { replyMode = mode },
                            label = { Text(mode.label) }
                        )
                    }
                }

                Text("Reply frequency (per chat cooldown)", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0 to "Every msg", 10 to "10s", 30 to "30s", 120 to "2m", 300 to "5m").forEach { (sec, label) ->
                        FilterChip(
                            selected = cooldownSec == sec,
                            onClick = { cooldownSec = sec },
                            label = { Text(label) }
                        )
                    }
                }

                Text("Language", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("auto" to "Auto", "hinglish" to "Hinglish", "hindi" to "Hindi", "english" to "English").forEach { (k, label) ->
                        FilterChip(
                            selected = languageKey == k,
                            onClick = { languageKey = k },
                            label = { Text(label) }
                        )
                    }
                }

                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = { Text("Optional keyword filter") },
                    placeholder = { Text("Leave blank for all messages") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Active hours only", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(checked = useTimeWindow, onCheckedChange = { useTimeWindow = it })
                }
                if (useTimeWindow) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = startHour, onValueChange = { startHour = it.filter(Char::isDigit).take(2) },
                            label = { Text("From H") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true, modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = startMin, onValueChange = { startMin = it.filter(Char::isDigit).take(2) },
                            label = { Text("M") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true, modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = endHour, onValueChange = { endHour = it.filter(Char::isDigit).take(2) },
                            label = { Text("To H") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true, modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = endMin, onValueChange = { endMin = it.filter(Char::isDigit).take(2) },
                            label = { Text("M") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true, modifier = Modifier.weight(1f)
                        )
                    }
                }

                OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    label = { Text("Custom instruction for Shiv") },
                    placeholder = { Text("e.g. Reply politely that I'm busy and ask if urgent") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "In Meeting" to "Say Nikhil is busy in a meeting and will reply soon. Ask if it is urgent.",
                        "Driving" to "Reply briefly that Nikhil is driving right now and will message once parked.",
                        "Chat Normally" to "Reply naturally, concisely, and helpfully like a smart personal assistant on Nikhil's behalf.",
                        "Night Mode" to "Politely say Nikhil is sleeping right now and will check the message in the morning."
                    ).forEach { (presetLabel, presetText) ->
                        FilterChip(
                            selected = instruction == presetText,
                            onClick = {
                                instruction = presetText
                                if (title.isBlank()) title = presetLabel
                            },
                            label = { Text(presetLabel) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            val needsTargets = matcherType != WhatsAppMatcherType.ALL_PERSONAL && targets.isEmpty() && manualTarget.isBlank()
            Button(
                enabled = title.isNotBlank() && instruction.isNotBlank() && !needsTargets,
                onClick = {
                    val finalTargets = buildList {
                        addAll(targets)
                        if (manualTarget.isNotBlank()) {
                            val raw = manualTarget.trim()
                            val isNum = matcherType == WhatsAppMatcherType.SPECIFIC_CONTACTS && raw.count(Char::isDigit) >= 3
                            add(WhatsAppTarget(name = if (isNum) "" else raw, number = if (isNum) raw else ""))
                        }
                    }
                    onSave(
                        WhatsAppReplyRule(
                            id = initial?.id ?: UUID.randomUUID().toString(),
                            title = title.trim(),
                            enabled = true,
                            matcherType = matcherType,
                            targets = finalTargets,
                            keywordContains = keyword.trim(),
                            onlyWhenMentionedInGroup = onlyMentioned,
                            startHour = if (useTimeWindow) startHour.toIntOrNull()?.coerceIn(0, 23) else null,
                            startMinute = if (useTimeWindow) startMin.toIntOrNull()?.coerceIn(0, 59) ?: 0 else null,
                            endHour = if (useTimeWindow) endHour.toIntOrNull()?.coerceIn(0, 23) else null,
                            endMinute = if (useTimeWindow) endMin.toIntOrNull()?.coerceIn(0, 59) ?: 0 else null,
                            replyMode = replyMode,
                            cooldownSeconds = cooldownSec,
                            languageKey = languageKey,
                            customInstruction = instruction.trim(),
                            createdAtMs = initial?.createdAtMs ?: System.currentTimeMillis()
                        )
                    )
                }
            ) {
                Text("Save Rule")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )

    if (showMultiPicker) {
        val initNums = targets.mapNotNull { it.number.takeIf(String::isNotBlank) }.toSet()
        val initLabels = targets
            .filter { it.number.isNotBlank() && it.name.isNotBlank() }
            .associate { CallHandoffController.normalizePhoneKey(it.number) to it.name }
        ContactMultiSelectDialog(
            initialExcludedNumbers = initNums,
            initialExcludedLabels = initLabels,
            onDismiss = { showMultiPicker = false },
            onConfirm = { picked ->
                targets = picked.map { (num, name) -> WhatsAppTarget(name = name, number = num) }
                if (title.isBlank() && picked.size == 1) {
                    title = "${picked.first().second.ifBlank { picked.first().first }} WA Rule"
                }
                showMultiPicker = false
            }
        )
    }
}
