package com.nik.voiceassistant.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Science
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nik.voiceassistant.data.call.CallAutomationLogic
import com.nik.voiceassistant.data.call.CallAutomationStore
import com.nik.voiceassistant.data.call.IncomingMatcherType
import com.nik.voiceassistant.data.knowledge.KnowledgeBaseStore
import com.nik.voiceassistant.data.knowledge.KnowledgeEntry
import com.nik.voiceassistant.data.knowledge.KnowledgeEntryType
import com.nik.voiceassistant.data.knowledge.KnowledgeScope
import com.nik.voiceassistant.data.knowledge.KnowledgeTrustTier
import com.nik.voiceassistant.data.whatsapp.WhatsAppMatcherType
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleLogic
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore
import com.nik.voiceassistant.ui.theme.NikTheme
import com.nik.voiceassistant.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Smoked-Glass Personal Knowledge Base manager + Interactive Rule Dry-Run Simulator.
 * Lets users configure scoped personal/business knowledge (Q&As, Docs, Profile, Person Notes)
 * and test Call / WhatsApp rule matching + KB retrieval offline without waiting for live traffic.
 */
@Composable
fun KnowledgeBaseManagerBlock(
    initiallyExpanded: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val entries by KnowledgeBaseStore.entries.collectAsState()
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    var editingEntry by remember { mutableStateOf<KnowledgeEntry?>(null) }
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var showSimulator by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            KnowledgeBaseStore.ensureLoaded(context)
            CallAutomationStore.ensureLoaded(context)
            WhatsAppRuleStore.ensureLoaded(context)
        }
    }

    val scheme = MaterialTheme.colorScheme
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, scheme.primary.copy(alpha = 0.25f)),
        colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerLow)
    ) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.MenuBook, contentDescription = null, tint = scheme.tertiary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(Spacing.s))
                Column(Modifier.weight(1f)) {
                    Text(
                        "Personal Knowledge Base (${entries.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        "Encrypted RAG used safely across Voice, Calls & WhatsApp.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { expanded = !expanded }) {
                    Icon(
                        if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = if (expanded) "Collapse" else "Expand"
                    )
                }
            }

            if (expanded) {
                // Quick action row: Add Knowledge + Rule Dry-Run Simulator
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FilledTonalButton(
                        onClick = { showCreateDialog = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add Knowledge", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { showSimulator = !showSimulator },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (showSimulator) "Hide Tester" else "Dry-Run Test", maxLines = 1)
                    }
                }

                // Quick-add starter packs if KB is empty or minimal
                if (entries.size < 3) {
                    Text(
                        "1-Tap Starter Templates:",
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                    ) {
                        listOf(
                            KnowledgeEntry(
                                title = "Work Schedule",
                                content = "Available Mon–Sat 10:00 AM to 7:00 PM IST. Best time for calls is after 5 PM.",
                                type = KnowledgeEntryType.PROFILE,
                                scope = KnowledgeScope.PUBLIC_CALLERS,
                                tags = "schedule, timing, available, free, call, meeting"
                            ),
                            KnowledgeEntry(
                                title = "Portfolio & Services",
                                content = "AI Voice Calling Agents, WhatsApp Automation, n8n/Full-Stack SaaS apps. Portfolio: https://nik6348.in",
                                type = KnowledgeEntryType.QA,
                                scope = KnowledgeScope.CLIENTS_BUSINESS,
                                tags = "portfolio, services, work, project, pricing, ai, website"
                            ),
                            KnowledgeEntry(
                                title = "Delivery Drop Rule",
                                content = "Please leave parcels with building security / reception and confirm on call before leaving.",
                                type = KnowledgeEntryType.QA,
                                scope = KnowledgeScope.PUBLIC_CALLERS,
                                tags = "delivery, amazon, flipkart, parcel, courier, gate"
                            )
                        ).forEach { template ->
                            FilterChip(
                                selected = false,
                                onClick = {
                                    KnowledgeBaseStore.upsert(context, template)
                                    Toast.makeText(context, "Added '${template.title}'", Toast.LENGTH_SHORT).show()
                                },
                                label = { Text("+ ${template.title}") }
                            )
                        }
                    }
                }

                if (showSimulator) {
                    RuleDryRunSimulatorCard()
                }

                if (entries.isEmpty()) {
                    Text(
                        "No knowledge entries yet. Add your schedule, delivery instructions, or Q&As so Shiv answers accurately instead of guessing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                } else {
                    entries.take(12).forEach { entry ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = scheme.surfaceContainer,
                            border = BorderStroke(0.8.dp, scheme.outlineVariant.copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(Spacing.s + 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            entry.title,
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Badge(
                                            text = entry.scope.label,
                                            container = if (entry.scope == KnowledgeScope.OWNER_ONLY) {
                                                scheme.errorContainer
                                            } else {
                                                scheme.primaryContainer
                                            },
                                            content = if (entry.scope == KnowledgeScope.OWNER_ONLY) {
                                                scheme.onErrorContainer
                                            } else {
                                                scheme.onPrimaryContainer
                                            }
                                        )
                                    }
                                    Text(
                                        entry.content,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(onClick = { editingEntry = entry }) {
                                    Icon(Icons.Filled.Edit, contentDescription = "Edit", modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { KnowledgeBaseStore.delete(context, entry.id) }) {
                                    Icon(
                                        Icons.Filled.DeleteOutline,
                                        contentDescription = "Delete",
                                        tint = scheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog || editingEntry != null) {
        KnowledgeEntryEditorDialog(
            initial = editingEntry,
            onDismiss = {
                showCreateDialog = false
                editingEntry = null
            },
            onSave = { entry ->
                KnowledgeBaseStore.upsert(context, entry).onSuccess {
                    Toast.makeText(context, "Saved '${it.title}'", Toast.LENGTH_SHORT).show()
                    showCreateDialog = false
                    editingEntry = null
                }.onFailure { err ->
                    Toast.makeText(context, err.message ?: "Could not save", Toast.LENGTH_LONG).show()
                }
            }
        )
    }
}

@Composable
private fun RuleDryRunSimulatorCard() {
    val context = LocalContext.current
    val waRules by WhatsAppRuleStore.rules.collectAsState()
    val callRules by CallAutomationStore.incomingRules.collectAsState()

    var channel by rememberSaveable { mutableStateOf("whatsapp") } // whatsapp | call
    var senderOrCaller by rememberSaveable { mutableStateOf("Rahul") }
    var numberInput by rememberSaveable { mutableStateOf("") }
    var sampleText by rememberSaveable { mutableStateOf("Bhai kal meeting ke liye free ho kya?") }
    var simulateGroup by rememberSaveable { mutableStateOf(false) }
    var isSavedContact by rememberSaveable { mutableStateOf(true) }

    val scheme = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerHigh),
        border = BorderStroke(1.dp, scheme.tertiary.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.Science, contentDescription = null, tint = scheme.tertiary, modifier = Modifier.size(18.dp))
                Text("Dry-Run Rule & Knowledge Simulator", style = MaterialTheme.typography.titleSmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                FilterChip(
                    selected = channel == "whatsapp",
                    onClick = { channel = "whatsapp" },
                    label = { Text("WhatsApp Msg") }
                )
                FilterChip(
                    selected = channel == "call",
                    onClick = { channel = "call" },
                    label = { Text("Incoming Call") }
                )
            }
            OutlinedTextField(
                value = senderOrCaller,
                onValueChange = { senderOrCaller = it },
                label = { Text(if (channel == "whatsapp") "Chat / Group Title" else "Caller Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (channel == "call") {
                OutlinedTextField(
                    value = numberInput,
                    onValueChange = { numberInput = it },
                    label = { Text("Caller Number (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            OutlinedTextField(
                value = sampleText,
                onValueChange = { sampleText = it },
                label = { Text(if (channel == "whatsapp") "Sample Incoming Message" else "Caller Topic / Question") },
                singleLine = false,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                if (channel == "whatsapp") {
                    FilterChip(
                        selected = simulateGroup,
                        onClick = { simulateGroup = !simulateGroup },
                        label = { Text(if (simulateGroup) "Group Chat: YES" else "Personal 1:1") }
                    )
                } else {
                    FilterChip(
                        selected = isSavedContact,
                        onClick = { isSavedContact = !isSavedContact },
                        label = { Text(if (isSavedContact) "Saved Contact" else "Unknown Number") }
                    )
                }
            }

            HorizontalDivider()

            // Live evaluation
            if (channel == "whatsapp") {
                val skip = WhatsAppRuleLogic.shouldSkipMessageText(sampleText)
                val matched = if (skip == null) {
                    WhatsAppRuleLogic.matchBestRule(
                        rules = waRules,
                        chatTitle = senderOrCaller.trim(),
                        senderName = senderOrCaller.trim(),
                        messageText = sampleText,
                        isGroup = simulateGroup
                    )
                } else null
                val tier = when (matched?.matcherType) {
                    WhatsAppMatcherType.SPECIFIC_CONTACTS -> KnowledgeTrustTier.CLIENT_EXTERNAL
                    WhatsAppMatcherType.ALL_PERSONAL -> KnowledgeTrustTier.CONTACT_EXTERNAL
                    else -> KnowledgeTrustTier.PUBLIC_EXTERNAL
                }
                val kbHits = KnowledgeBaseStore.search(context, "$senderOrCaller $sampleText", tier, limit = 3)

                Text(
                    text = when {
                        skip != null -> "Result: SKIPPED ($skip)"
                        matched == null && simulateGroup -> "Result: BLOCKED BY SAFETY GUARD (No opt-in group rule for '$senderOrCaller')"
                        matched == null -> "Result: NO RULE MATCHED (Enable a rule first)"
                        else -> "Matched Rule: '${matched.title}' (${matched.replyMode.label})"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (matched != null) NikTheme.extended.success else scheme.onSurfaceVariant
                )
                Text(
                    "KB Scope: $tier · Retrieved ${kbHits.size} snippet(s): " +
                        (kbHits.joinToString { it.title }.ifBlank { "None" }),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            } else {
                val matchedCall = CallAutomationLogic.matchBestIncomingRule(
                    rules = callRules,
                    number = numberInput.ifBlank { null },
                    contactName = if (isSavedContact) senderOrCaller.ifBlank { null } else null
                )
                val tier = if (matchedCall != null && matchedCall.matcherType == IncomingMatcherType.NUMBER_OR_NAME) {
                    KnowledgeTrustTier.CLIENT_EXTERNAL
                } else if (isSavedContact) {
                    KnowledgeTrustTier.CONTACT_EXTERNAL
                } else {
                    KnowledgeTrustTier.PUBLIC_EXTERNAL
                }
                val kbHits = KnowledgeBaseStore.search(context, "$senderOrCaller $sampleText", tier, limit = 3)

                Text(
                    text = if (matchedCall != null) {
                        "Matched Call Rule: '${matchedCall.title}' (autoAnswer=${matchedCall.autoAnswer})"
                    } else {
                        "Default Shiv Call Behavior (no custom rule matched)"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (matchedCall != null) NikTheme.extended.success else scheme.onSurfaceVariant
                )
                Text(
                    "KB Scope: $tier · Retrieved ${kbHits.size} snippet(s): " +
                        (kbHits.joinToString { it.title }.ifBlank { "None" }),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun KnowledgeEntryEditorDialog(
    initial: KnowledgeEntry?,
    onDismiss: () -> Unit,
    onSave: (KnowledgeEntry) -> Unit
) {
    var title by rememberSaveable { mutableStateOf(initial?.title.orEmpty()) }
    var content by rememberSaveable { mutableStateOf(initial?.content.orEmpty()) }
    var tags by rememberSaveable { mutableStateOf(initial?.tags.orEmpty()) }
    var typeKey by rememberSaveable { mutableStateOf(initial?.type?.key ?: KnowledgeEntryType.QA.key) }
    var scopeKey by rememberSaveable { mutableStateOf(initial?.scope?.key ?: KnowledgeScope.PUBLIC_CALLERS.key) }

    val selectedType = KnowledgeEntryType.fromKey(typeKey)
    val selectedScope = KnowledgeScope.fromKey(scopeKey)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add Knowledge Entry" else "Edit Knowledge Entry") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.s)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(120) },
                    label = { Text("Title (e.g. 'Office Timing' or 'Rates')") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Type", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    KnowledgeEntryType.entries.forEach { t ->
                        FilterChip(
                            selected = selectedType == t,
                            onClick = { typeKey = t.key },
                            label = { Text(t.label) }
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(14.dp))
                    Text("Privacy Scope (Who can hear/see this)", style = MaterialTheme.typography.labelMedium)
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    KnowledgeScope.entries.forEach { sc ->
                        FilterChip(
                            selected = selectedScope == sc,
                            onClick = { scopeKey = sc.key },
                            label = {
                                Text(
                                    "${sc.label} — ${sc.description}",
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it.take(4000) },
                    label = { Text("Knowledge Content / Exact Answer") },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it.take(200) },
                    label = { Text("Search keywords (optional, comma separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        (initial ?: KnowledgeEntry(title = "", content = "")).copy(
                            title = title,
                            content = content,
                            tags = tags,
                            type = selectedType,
                            scope = selectedScope
                        )
                    )
                },
                enabled = title.isNotBlank() && content.isNotBlank()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
