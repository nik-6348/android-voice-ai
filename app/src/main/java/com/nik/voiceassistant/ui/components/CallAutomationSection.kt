package com.nik.voiceassistant.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.data.call.CallAutomationLogic
import com.nik.voiceassistant.data.call.CallAutomationStore
import com.nik.voiceassistant.data.call.IncomingCallRule
import com.nik.voiceassistant.data.call.IncomingMatcherType
import com.nik.voiceassistant.data.call.ScheduledOutgoingCall
import com.nik.voiceassistant.service.CallAutomationScheduler
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Shared Call Automation UI block used inside both AutomationsTab and SettingsTab:
 * 1) Scheduled Outgoing AI Calls (date/time/repeat + contact + custom instructions for Shiv)
 * 2) Incoming Call Rules (per-caller / unknown / time-window auto-answer + custom prompt)
 */
@Composable
fun CallAutomationManagerBlock(
    initiallyExpanded: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    LaunchedEffect(context) { CallAutomationStore.ensureLoaded(context) }

    val scheduledCalls by CallAutomationStore.scheduledCalls.collectAsState()
    val incomingRules by CallAutomationStore.incomingRules.collectAsState()

    var expanded by remember { mutableStateOf(initiallyExpanded) }
    var editingScheduled by remember { mutableStateOf<ScheduledOutgoingCall?>(null) }
    var showNewScheduled by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<IncomingCallRule?>(null) }
    var showNewRule by remember { mutableStateOf(false) }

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
                    Icons.Filled.Schedule,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(Spacing.s))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Call Automations & Scheduled Calls",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${scheduledCalls.size} scheduled calls • ${incomingRules.size} incoming rules",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant
                    )
                }
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = scheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    // Action buttons row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                    ) {
                        Button(
                            onClick = { showNewScheduled = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Schedule Call", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = { showNewRule = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Call Rule", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    // --- Scheduled Outgoing AI Calls ---
                    Text(
                        "Scheduled Outgoing AI Calls",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.primary
                    )
                    if (scheduledCalls.isEmpty()) {
                        Text(
                            "No scheduled AI calls yet. Tap 'Schedule Call' or ask Shiv by voice (e.g. \"Kal subah 10 baje Rahul ko call karke bolna...\").",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            scheduledCalls.forEach { call ->
                                ScheduledCallItemCard(
                                    call = call,
                                    onToggle = { enabled ->
                                        val updated = CallAutomationStore.toggleScheduledCall(context, call.id, enabled)
                                        if (updated != null) {
                                            if (enabled) CallAutomationScheduler.scheduleOne(context, updated)
                                            else CallAutomationScheduler.cancel(context, updated.id)
                                        }
                                    },
                                    onEdit = { editingScheduled = call },
                                    onDelete = {
                                        CallAutomationScheduler.cancel(context, call.id)
                                        CallAutomationStore.deleteScheduledCall(context, call.id)
                                    }
                                )
                            }
                        }
                    }

                    HorizontalDivider()

                    // --- Incoming Call Rules ---
                    Text(
                        "Incoming Call Rules (Custom Instructions)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.tertiary
                    )
                    if (incomingRules.isEmpty()) {
                        Text(
                            "No caller rules yet. Add rules for specific callers, unknown numbers, or night hours with custom prompts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            incomingRules.forEach { rule ->
                                IncomingCallRuleItemCard(
                                    rule = rule,
                                    onToggle = { enabled ->
                                        CallAutomationStore.toggleIncomingRule(context, rule.id, enabled)
                                    },
                                    onEdit = { editingRule = rule },
                                    onDelete = {
                                        CallAutomationStore.deleteIncomingRule(context, rule.id)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewScheduled || editingScheduled != null) {
        ScheduleCallDialog(
            initial = editingScheduled,
            onDismiss = {
                showNewScheduled = false
                editingScheduled = null
            },
            onSave = { savedCall ->
                val stored = CallAutomationStore.upsertScheduledCall(context, savedCall)
                CallAutomationScheduler.scheduleOne(context, stored)
                showNewScheduled = false
                editingScheduled = null
                Toast.makeText(context, "Scheduled AI call for ${stored.contactName}", Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (showNewRule || editingRule != null) {
        IncomingCallRuleDialog(
            initial = editingRule,
            onDismiss = {
                showNewRule = false
                editingRule = null
            },
            onSave = { savedRule ->
                val stored = CallAutomationStore.upsertIncomingRule(context, savedRule)
                showNewRule = false
                editingRule = null
                Toast.makeText(context, "Saved call rule: ${stored.title}", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun ScheduledCallItemCard(
    call: ScheduledOutgoingCall,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val whenLabel = remember(call.triggerAtMs) {
        SimpleDateFormat("EEE d MMM, hh:mm a", Locale.getDefault()).format(Date(call.triggerAtMs))
    }
    val repeatLabel = remember(call.repeatDays) {
        CallAutomationLogic.describeRepeatDays(call.repeatDays)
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
                Icon(Icons.Filled.CallMade, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${call.contactName} (${call.phoneNumber})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "$whenLabel • $repeatLabel • ${call.languageKey.replaceFirstChar { it.uppercase() }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.primary
                    )
                }
                Switch(checked = call.enabled, onCheckedChange = onToggle)
            }
            Text(
                "\"${call.customInstruction}\"",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    call.lastStatus ?: if (call.enabled) "Armed" else "Paused / completed",
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
                Row {
                    IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.Edit, contentDescription = "Edit scheduled call", modifier = Modifier.size(17.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete scheduled call", modifier = Modifier.size(17.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun IncomingCallRuleItemCard(
    rule: IncomingCallRule,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val matcherLabel = remember(rule) { CallAutomationLogic.describeRuleMatcher(rule) }
    val windowLabel = remember(rule) { CallAutomationLogic.describeTimeWindow(rule) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = scheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.CallReceived, contentDescription = null, tint = scheme.tertiary, modifier = Modifier.size(18.dp))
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
                        "$matcherLabel • $windowLabel • ${if (rule.autoAnswer) "Auto-answer${rule.autoAnswerDelaySec?.let { " (${it}s)" } ?: ""}" else "Manual Send"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.tertiary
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleCallDialog(
    initial: ScheduledOutgoingCall?,
    onDismiss: () -> Unit,
    onSave: (ScheduledOutgoingCall) -> Unit
) {
    val context = LocalContext.current
    val baseCal = remember(initial) {
        Calendar.getInstance().apply {
            if (initial != null && initial.triggerAtMs > 0L) timeInMillis = initial.triggerAtMs
            else add(Calendar.MINUTE, 15)
        }
    }
    var contactName by remember { mutableStateOf(initial?.contactName.orEmpty()) }
    var phoneNumber by remember { mutableStateOf(initial?.phoneNumber.orEmpty()) }
    var instruction by remember { mutableStateOf(initial?.customInstruction.orEmpty()) }
    var languageKey by remember { mutableStateOf(initial?.languageKey ?: "hinglish") }
    var yearStr by remember { mutableStateOf(baseCal.get(Calendar.YEAR).toString()) }
    var monthStr by remember { mutableStateOf((baseCal.get(Calendar.MONTH) + 1).toString()) }
    var dayStr by remember { mutableStateOf(baseCal.get(Calendar.DAY_OF_MONTH).toString()) }
    var hourStr by remember { mutableStateOf(String.format(Locale.US, "%02d", baseCal.get(Calendar.HOUR_OF_DAY))) }
    var minStr by remember { mutableStateOf(String.format(Locale.US, "%02d", baseCal.get(Calendar.MINUTE))) }
    var repeatDays by remember { mutableStateOf(initial?.repeatDays ?: emptySet()) }
    var showContactPicker by remember { mutableStateOf(false) }

    val contactsPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) showContactPicker = true
        else Toast.makeText(context, "Allow Contacts permission to pick contact", Toast.LENGTH_SHORT).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Schedule Outgoing AI Call" else "Edit Scheduled Call") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.s)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    OutlinedTextField(
                        value = contactName,
                        onValueChange = { contactName = it },
                        label = { Text("Contact name") },
                        placeholder = { Text("Rahul") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        val ok = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                        if (ok) showContactPicker = true else contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS)
                    }) {
                        Icon(Icons.Filled.Contacts, contentDescription = "Pick contact")
                    }
                }
                OutlinedTextField(
                    value = phoneNumber,
                    onValueChange = { phoneNumber = it },
                    label = { Text("Phone number") },
                    placeholder = { Text("+919876543210") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    label = { Text("Custom instruction for Shiv") },
                    placeholder = { Text("e.g. Kal 4 PM appointment confirm karke timing puchna") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "Confirm appointment" to "Confirm our scheduled appointment timing and let Nikhil know.",
                        "Ask callback" to "Politely say Nikhil will call back soon and ask if anything is urgent.",
                        "Order status" to "Ask for current delivery/order status and exact arrival time."
                    ).forEach { (chipLabel, template) ->
                        FilterChip(
                            selected = instruction == template,
                            onClick = { instruction = template },
                            label = { Text(chipLabel) }
                        )
                    }
                }

                Text("Quick time presets", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(10 to "In 10m", 30 to "In 30m", 60 to "In 1h", 24 * 60 to "Tomorrow").forEach { (mins, label) ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                val c = Calendar.getInstance().apply { add(Calendar.MINUTE, mins) }
                                yearStr = c.get(Calendar.YEAR).toString()
                                monthStr = (c.get(Calendar.MONTH) + 1).toString()
                                dayStr = c.get(Calendar.DAY_OF_MONTH).toString()
                                hourStr = String.format(Locale.US, "%02d", c.get(Calendar.HOUR_OF_DAY))
                                minStr = String.format(Locale.US, "%02d", c.get(Calendar.MINUTE))
                            },
                            label = { Text(label) }
                        )
                    }
                }

                if (repeatDays.isEmpty()) {
                    Text("Date (DD / MM / YYYY)", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = dayStr,
                            onValueChange = { dayStr = it.filter(Char::isDigit).take(2) },
                            label = { Text("Day") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = monthStr,
                            onValueChange = { monthStr = it.filter(Char::isDigit).take(2) },
                            label = { Text("Mon") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = yearStr,
                            onValueChange = { yearStr = it.filter(Char::isDigit).take(4) },
                            label = { Text("Year") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1.3f)
                        )
                    }
                }

                Text("Time (24-hour HH : MM)", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    OutlinedTextField(
                        value = hourStr,
                        onValueChange = { hourStr = it.filter(Char::isDigit).take(2) },
                        label = { Text("Hour (0-23)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = minStr,
                        onValueChange = { minStr = it.filter(Char::isDigit).take(2) },
                        label = { Text("Min (0-59)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Text("Repeat weekly (leave empty = one-time)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(
                        Calendar.MONDAY to "Mon",
                        Calendar.TUESDAY to "Tue",
                        Calendar.WEDNESDAY to "Wed",
                        Calendar.THURSDAY to "Thu",
                        Calendar.FRIDAY to "Fri",
                        Calendar.SATURDAY to "Sat",
                        Calendar.SUNDAY to "Sun"
                    ).forEach { (dayInt, label) ->
                        val active = dayInt in repeatDays
                        FilterChip(
                            selected = active,
                            onClick = {
                                repeatDays = if (active) repeatDays - dayInt else repeatDays + dayInt
                            },
                            label = { Text(label) }
                        )
                    }
                }

                Text("Call language", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("english" to "English", "hindi" to "Hindi", "hinglish" to "Hinglish").forEach { (k, label) ->
                        FilterChip(
                            selected = languageKey == k,
                            onClick = { languageKey = k },
                            label = { Text(label) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = phoneNumber.isNotBlank() && instruction.isNotBlank(),
                onClick = {
                    val h = hourStr.toIntOrNull()?.coerceIn(0, 23) ?: 9
                    val m = minStr.toIntOrNull()?.coerceIn(0, 59) ?: 0
                    val now = System.currentTimeMillis()
                    val triggerAtMs = if (repeatDays.isNotEmpty()) {
                        CallAutomationLogic.nextRepeatOccurrenceMs(h, m, repeatDays, afterMs = now)
                    } else {
                        val y = yearStr.toIntOrNull() ?: Calendar.getInstance().get(Calendar.YEAR)
                        val mo = monthStr.toIntOrNull()?.coerceIn(1, 12) ?: (Calendar.getInstance().get(Calendar.MONTH) + 1)
                        val d = dayStr.toIntOrNull()?.coerceIn(1, 31) ?: Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
                        val computed = CallAutomationLogic.computeOneShotTriggerMs(y, mo, d, h, m)
                        if (computed <= now) {
                            Toast.makeText(context, "Please choose a future date & time", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        computed
                    }
                    onSave(
                        ScheduledOutgoingCall(
                            id = initial?.id ?: UUID.randomUUID().toString(),
                            contactName = contactName.trim().ifBlank { phoneNumber.trim() },
                            phoneNumber = phoneNumber.trim(),
                            customInstruction = instruction.trim(),
                            languageKey = languageKey,
                            triggerAtMs = triggerAtMs,
                            repeatDays = repeatDays,
                            enabled = true,
                            createdAtMs = initial?.createdAtMs ?: now
                        )
                    )
                }
            ) {
                Text("Save & Schedule")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )

    if (showContactPicker) {
        SingleContactPickerDialog(
            onDismiss = { showContactPicker = false },
            onSelect = { picked ->
                contactName = picked.name
                phoneNumber = picked.number
                showContactPicker = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IncomingCallRuleDialog(
    initial: IncomingCallRule?,
    onDismiss: () -> Unit,
    onSave: (IncomingCallRule) -> Unit
) {
    val context = LocalContext.current
    var title by remember { mutableStateOf(initial?.title.orEmpty()) }
    var matcherType by remember { mutableStateOf(initial?.matcherType ?: IncomingMatcherType.NUMBER_OR_NAME) }
    var attachedTargets by remember {
        mutableStateOf(initial?.resolvedTargets().orEmpty())
    }
    var manualEntry by remember { mutableStateOf("") }
    var useTimeWindow by remember { mutableStateOf(initial?.startHour != null && initial.endHour != null) }
    var startHour by remember { mutableStateOf(String.format(Locale.US, "%02d", initial?.startHour ?: 23)) }
    var startMin by remember { mutableStateOf(String.format(Locale.US, "%02d", initial?.startMinute ?: 0)) }
    var endHour by remember { mutableStateOf(String.format(Locale.US, "%02d", initial?.endHour ?: 7)) }
    var endMin by remember { mutableStateOf(String.format(Locale.US, "%02d", initial?.endMinute ?: 0)) }
    var autoAnswer by remember { mutableStateOf(initial?.autoAnswer ?: false) }
    var delaySec by remember { mutableStateOf(initial?.autoAnswerDelaySec) }
    var languageKey by remember { mutableStateOf(initial?.languageKey) }
    var instruction by remember { mutableStateOf(initial?.customInstruction.orEmpty()) }
    var showMultiContactPicker by remember { mutableStateOf(false) }

    val contactsPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) showMultiContactPicker = true
        else Toast.makeText(context, "Allow Contacts permission to pick contacts", Toast.LENGTH_SHORT).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New Incoming Call Rule" else "Edit Call Rule") },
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
                    placeholder = { Text("e.g. Delivery / Family / Night Guard") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Who does this rule apply to?", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    IncomingMatcherType.entries.forEach { m ->
                        FilterChip(
                            selected = matcherType == m,
                            onClick = { matcherType = m },
                            label = { Text(m.label) }
                        )
                    }
                }

                if (matcherType == IncomingMatcherType.NUMBER_OR_NAME) {
                    OutlinedButton(
                        onClick = {
                            val ok = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                            if (ok) showMultiContactPicker = true else contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Contacts, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (attachedTargets.isEmpty()) "Pick Contacts (Multi-Select)"
                            else "Edit Contacts (${attachedTargets.size} selected)"
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        OutlinedTextField(
                            value = manualEntry,
                            onValueChange = { manualEntry = it },
                            label = { Text("Or add name / number manually") },
                            placeholder = { Text("Zomato or +9198...") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            enabled = manualEntry.isNotBlank(),
                            onClick = {
                                val raw = manualEntry.trim()
                                val hasDigits = raw.count(Char::isDigit) >= 3
                                val newTarget = com.nik.voiceassistant.data.call.CallContactTarget(
                                    name = if (hasDigits) "" else raw,
                                    number = raw
                                )
                                val exists = attachedTargets.any {
                                    it.number.equals(raw, ignoreCase = true) ||
                                        (it.name.isNotBlank() && it.name.equals(raw, ignoreCase = true))
                                }
                                if (!exists) attachedTargets = attachedTargets + newTarget
                                manualEntry = ""
                            }
                        ) {
                            Text("+ Add")
                        }
                    }
                    if (attachedTargets.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            attachedTargets.forEach { t ->
                                val chipLabel = t.name.ifBlank { t.number }
                                FilterChip(
                                    selected = true,
                                    onClick = {
                                        attachedTargets = attachedTargets.filterNot { it == t }
                                    },
                                    label = { Text("$chipLabel ×") }
                                )
                            }
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Active during specific hours only", style = MaterialTheme.typography.bodyMedium)
                        Text("Works overnight too (e.g. 23:00 to 07:00)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = useTimeWindow, onCheckedChange = { useTimeWindow = it })
                }

                if (useTimeWindow) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = startHour,
                            onValueChange = { startHour = it.filter(Char::isDigit).take(2) },
                            label = { Text("From H") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = startMin,
                            onValueChange = { startMin = it.filter(Char::isDigit).take(2) },
                            label = { Text("M") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = endHour,
                            onValueChange = { endHour = it.filter(Char::isDigit).take(2) },
                            label = { Text("To H") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = endMin,
                            onValueChange = { endMin = it.filter(Char::isDigit).take(2) },
                            label = { Text("M") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-answer matching calls", style = MaterialTheme.typography.bodyMedium)
                        Text("Shiv answers automatically without touching the screen", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = autoAnswer, onCheckedChange = { autoAnswer = it })
                }

                if (autoAnswer) {
                    Text("Answer delay", style = MaterialTheme.typography.labelMedium)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(null to "Default", 5 to "5s", 10 to "10s", 15 to "15s", 25 to "25s").forEach { (sec, label) ->
                            FilterChip(
                                selected = delaySec == sec,
                                onClick = { delaySec = sec },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                Text("Language override", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(null to "Default", "english" to "English", "hindi" to "Hindi", "hinglish" to "Hinglish").forEach { (k, label) ->
                        FilterChip(
                            selected = languageKey == k,
                            onClick = { languageKey = k },
                            label = { Text(label) }
                        )
                    }
                }

                OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    label = { Text("Custom instruction for Shiv") },
                    placeholder = { Text("e.g. Agar delivery wala ho toh bolo gate pe guard ko de de") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "Delivery Gate" to "Tell the delivery partner to leave the parcel at the gate with security and not wait.",
                        "In Meeting" to "Say Nikhil is currently in a meeting and will call back once free. Ask if it's urgent.",
                        "Driving" to "Politely say Nikhil is driving right now and will call back safely in 15 minutes.",
                        "Night Screen" to "Say Nikhil is sleeping right now. Only take a short message unless it is an emergency."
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
            val needFilter = matcherType == IncomingMatcherType.NUMBER_OR_NAME &&
                attachedTargets.isEmpty() && manualEntry.isBlank()
            Button(
                enabled = title.isNotBlank() && instruction.isNotBlank() && !needFilter,
                onClick = {
                    val finalTargets = buildList {
                        addAll(attachedTargets)
                        if (manualEntry.isNotBlank()) {
                            val raw = manualEntry.trim()
                            val hasDigits = raw.count(Char::isDigit) >= 3
                            add(
                                com.nik.voiceassistant.data.call.CallContactTarget(
                                    name = if (hasDigits) "" else raw,
                                    number = raw
                                )
                            )
                        }
                    }
                    onSave(
                        IncomingCallRule(
                            id = initial?.id ?: UUID.randomUUID().toString(),
                            title = title.trim(),
                            enabled = true,
                            matcherType = matcherType,
                            contactFilter = finalTargets.firstOrNull()?.number.orEmpty(),
                            contactLabel = finalTargets.firstOrNull()?.name.orEmpty(),
                            contactTargets = finalTargets,
                            startHour = if (useTimeWindow) startHour.toIntOrNull()?.coerceIn(0, 23) else null,
                            startMinute = if (useTimeWindow) startMin.toIntOrNull()?.coerceIn(0, 59) ?: 0 else null,
                            endHour = if (useTimeWindow) endHour.toIntOrNull()?.coerceIn(0, 23) else null,
                            endMinute = if (useTimeWindow) endMin.toIntOrNull()?.coerceIn(0, 59) ?: 0 else null,
                            autoAnswer = autoAnswer,
                            autoAnswerDelaySec = if (autoAnswer) delaySec else null,
                            customInstruction = instruction.trim(),
                            languageKey = languageKey,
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

    if (showMultiContactPicker) {
        val initNums = attachedTargets.mapNotNull { it.number.takeIf(String::isNotBlank) }.toSet()
        val initLabels = attachedTargets
            .filter { it.number.isNotBlank() && it.name.isNotBlank() }
            .associate { CallHandoffController.normalizePhoneKey(it.number) to it.name }
        ContactMultiSelectDialog(
            initialExcludedNumbers = initNums,
            initialExcludedLabels = initLabels,
            onDismiss = { showMultiContactPicker = false },
            onConfirm = { picked ->
                val manualOnly = attachedTargets.filter { it.number.count(Char::isDigit) < 3 }
                val pickedTargets = picked.map { (num, name) ->
                    com.nik.voiceassistant.data.call.CallContactTarget(name = name, number = num)
                }
                attachedTargets = (manualOnly + pickedTargets).distinctBy {
                    val d = CallAutomationLogic.normalizeDigits(it.number)
                    if (d.length >= 3) "num:$d" else "txt:${it.name.ifBlank { it.number }.lowercase()}"
                }
                if (title.isBlank() && pickedTargets.size == 1) {
                    title = "${pickedTargets.first().name.ifBlank { pickedTargets.first().number }} Rule"
                }
                showMultiContactPicker = false
            }
        )
    }
}

@Composable
private fun SingleContactPickerDialog(
    onDismiss: () -> Unit,
    onSelect: (PickableContact) -> Unit
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var loading by remember { mutableStateOf(true) }
    var contacts by remember { mutableStateOf<List<PickableContact>>(emptyList()) }
    var search by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        contacts = withContext(Dispatchers.IO) { queryPhoneContacts(context) }
        loading = false
    }

    val filtered = remember(contacts, search) {
        val q = search.trim()
        if (q.isEmpty()) contacts
        else contacts.filter {
            it.name.contains(q, ignoreCase = true) || it.number.contains(q, ignoreCase = true)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            shape = RoundedCornerShape(24.dp),
            color = scheme.surfaceContainerHigh,
            tonalElevation = 6.dp
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text("Pick Contact", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Search name or number…") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (search.isNotEmpty()) {
                            IconButton(onClick = { search = "" }) {
                                Icon(Icons.Filled.Clear, contentDescription = "Clear")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 360.dp)
                ) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.Center))
                        filtered.isEmpty() -> Text(
                            "No contacts found",
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center)
                        )
                        else -> LazyColumn {
                            items(filtered, key = { it.key }) { item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelect(item) }
                                        .padding(vertical = 10.dp, horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            item.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            item.number,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant
                                        )
                                    }
                                }
                                HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.35f))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
            }
        }
    }
}

private fun queryPhoneContacts(context: Context): List<PickableContact> {
    val map = linkedMapOf<String, PickableContact>()
    val projection = arrayOf(
        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
        ContactsContract.CommonDataKinds.Phone.NUMBER
    )
    runCatching {
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val rawName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty().trim() else ""
                val rawNum = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().trim() else ""
                val key = CallHandoffController.normalizePhoneKey(rawNum)
                if (key.length < 3) continue
                val existing = map[key]
                if (existing == null || (existing.name == existing.number && rawName.isNotBlank())) {
                    map[key] = PickableContact(key = key, name = rawName.ifBlank { rawNum }, number = rawNum)
                }
            }
        }
    }
    return map.values.sortedBy { it.name.lowercase() }
}
