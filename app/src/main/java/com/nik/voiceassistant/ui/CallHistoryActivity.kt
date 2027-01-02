package com.nik.voiceassistant.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nik.voiceassistant.data.call.CallSummaryRecord
import com.nik.voiceassistant.data.call.CallSummaryStore
import com.nik.voiceassistant.ui.theme.NikVoiceTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Unified manager for all Shiv-handled call recordings and AI summaries:
 * - Search by caller, number, summary, or tag
 * - Filter by AI category
 * - Multi-select & bulk delete, individual delete, or delete all
 * - Tap any call to open full AI summary, action items, audio player, and transcript
 */
class CallHistoryActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        var unlocked by mutableStateOf(!com.nik.voiceassistant.security.AgentPolicy.current.biometricLockSensitive)
        var lockMessage by mutableStateOf("Authenticate with fingerprint or PIN to view recorded calls and transcripts.")
        if (!unlocked) {
            setContent {
                NikVoiceTheme {
                    if (unlocked) {
                        CallHistoryScreen(onBack = { finish() })
                    } else {
                        Box(
                            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(24.dp)
                            ) {
                                Text(
                                    "Call Recordings Locked",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    lockMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(onClick = {
                                    com.nik.voiceassistant.security.BiometricGate.verify(
                                        activity = this@CallHistoryActivity,
                                        title = "Unlock Call Recordings",
                                        subtitle = "Required to access encrypted calls & transcripts",
                                        onAuthorized = { unlocked = true },
                                        onDenied = { msg ->
                                            lockMessage = msg
                                            Toast.makeText(this@CallHistoryActivity, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                }) {
                                    Text("Unlock")
                                }
                            }
                        }
                    }
                }
            }
            com.nik.voiceassistant.security.BiometricGate.verify(
                activity = this,
                title = "Unlock Call Recordings",
                subtitle = "Required to access encrypted calls & transcripts",
                onAuthorized = { unlocked = true },
                onDenied = { msg -> lockMessage = msg }
            )
            return
        }
        setContent {
            NikVoiceTheme {
                CallHistoryScreen(onBack = { finish() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CallHistoryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val version by CallSummaryStore.recordsVersion.collectAsState()

    val allRecords = remember(version) { CallSummaryStore.getAll(context) }
    val totalBytes = remember(version) { CallSummaryStore.totalStorageBytes(context) }

    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("All") }
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    var deleteTarget by remember { mutableStateOf<CallSummaryRecord?>(null) }
    var confirmDeleteAll by remember { mutableStateOf(false) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }

    val categories = remember(allRecords) {
        listOf("All") + allRecords.map { it.category.ifBlank { "General" } }.distinct().sorted()
    }

    val filtered = remember(allRecords, searchQuery, selectedCategory) {
        val q = searchQuery.trim()
        allRecords.filter { rec ->
            val catOk = selectedCategory == "All" || rec.category.equals(selectedCategory, ignoreCase = true)
            val queryOk = q.isEmpty() ||
                rec.callerLabel.contains(q, ignoreCase = true) ||
                rec.callerNumber.orEmpty().contains(q, ignoreCase = true) ||
                rec.summary.contains(q, ignoreCase = true) ||
                rec.category.contains(q, ignoreCase = true) ||
                rec.tags.any { it.contains(q, ignoreCase = true) }
            catOk && queryOk
        }
    }

    Scaffold(
        containerColor = scheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = scheme.surface),
                navigationIcon = {
                    IconButton(onClick = {
                        if (selectMode) {
                            selectMode = false
                            selectedIds = emptySet()
                        } else {
                            onBack()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = if (selectMode) "${selectedIds.size} selected" else "Call Recordings & Summaries",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${allRecords.size} calls • ${formatBytes(totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (allRecords.isNotEmpty()) {
                        if (selectMode) {
                            IconButton(onClick = {
                                selectedIds = if (selectedIds.size == filtered.size) {
                                    emptySet()
                                } else {
                                    filtered.map { it.id }.toSet()
                                }
                            }) {
                                Icon(Icons.Filled.SelectAll, contentDescription = "Select all")
                            }
                        } else {
                            IconButton(onClick = {
                                selectMode = true
                                selectedIds = emptySet()
                            }) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = "Select multiple")
                            }
                            IconButton(onClick = { confirmDeleteAll = true }) {
                                Icon(
                                    Icons.Filled.DeleteSweep,
                                    contentDescription = "Delete all",
                                    tint = scheme.error
                                )
                            }
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (selectMode && selectedIds.isNotEmpty()) {
                Surface(color = scheme.surfaceContainerLow, tonalElevation = 3.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(
                            onClick = { confirmDeleteSelected = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = scheme.error,
                                contentColor = scheme.onError
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                            shape = RoundedCornerShape(23.dp)
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Delete ${selectedIds.size} selected", fontWeight = FontWeight.Bold)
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
            if (allRecords.isNotEmpty()) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search caller, number, summary, tag…") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Clear, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )

                if (categories.size > 2) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        categories.forEach { cat ->
                            FilterChip(
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = cat },
                                label = { Text(cat) }
                            )
                        }
                    }
                }
            }

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Filled.GraphicEq,
                            contentDescription = null,
                            tint = scheme.onSurfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = if (allRecords.isEmpty()) "No call recordings yet" else "No matching calls",
                            style = MaterialTheme.typography.titleMedium,
                            color = scheme.onSurfaceVariant
                        )
                        Text(
                            text = if (allRecords.isEmpty()) {
                                "Calls handled by Shiv will appear here with AI summary, action items, and audio."
                            } else {
                                "Try a different search or category filter."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant.copy(alpha = 0.75f)
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filtered, key = { it.id }) { rec ->
                        val isSelected = selectedIds.contains(rec.id)
                        CallHistoryCard(
                            record = rec,
                            selectMode = selectMode,
                            selected = isSelected,
                            onClick = {
                                if (selectMode) {
                                    selectedIds = if (isSelected) selectedIds - rec.id else selectedIds + rec.id
                                } else {
                                    context.startActivity(
                                        Intent(context, PostCallSummaryActivity::class.java)
                                            .putExtra(PostCallSummaryActivity.EXTRA_SUMMARY_ID, rec.id)
                                    )
                                }
                            },
                            onDeleteClick = { deleteTarget = rec }
                        )
                    }
                }
            }
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete call?") },
            text = { Text("This deletes the AI summary, transcript, and audio recording for ${target.callerLabel}.") },
            confirmButton = {
                TextButton(onClick = {
                    CallSummaryStore.delete(context, target.id)
                    deleteTarget = null
                    Toast.makeText(context, "Deleted", Toast.LENGTH_SHORT).show()
                }) {
                    Text("Delete", color = scheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            }
        )
    }

    if (confirmDeleteSelected) {
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            title = { Text("Delete ${selectedIds.size} selected calls?") },
            text = { Text("Summaries, transcripts, and audio recordings for these calls will be permanently deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    val count = CallSummaryStore.deleteMany(context, selectedIds)
                    selectedIds = emptySet()
                    selectMode = false
                    confirmDeleteSelected = false
                    Toast.makeText(context, "Deleted $count call(s)", Toast.LENGTH_SHORT).show()
                }) {
                    Text("Delete", color = scheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSelected = false }) { Text("Cancel") }
            }
        )
    }

    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text("Delete ALL call recordings?") },
            text = { Text("This permanently deletes all ${allRecords.size} call summaries and ${formatBytes(totalBytes)} of recordings.") },
            confirmButton = {
                TextButton(onClick = {
                    CallSummaryStore.deleteAll(context)
                    confirmDeleteAll = false
                    Toast.makeText(context, "All call recordings deleted", Toast.LENGTH_SHORT).show()
                }) {
                    Text("Delete All", color = scheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun CallHistoryCard(
    record: CallSummaryRecord,
    selectMode: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val hasAudio = remember(record.recordingPath) {
        record.recordingPath?.let { File(it).exists() } == true
    }
    val dateLabel = remember(record.endedAt) {
        SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(record.endedAt))
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = if (selected) scheme.primaryContainer.copy(alpha = 0.45f) else scheme.surfaceContainerHigh,
        border = if (selected) BorderStroke(1.dp, scheme.primary) else null
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (selectMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onClick() },
                    modifier = Modifier.padding(top = 4.dp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(scheme.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (record.isIncoming) Icons.AutoMirrored.Filled.CallReceived
                        else Icons.AutoMirrored.Filled.CallMade,
                        contentDescription = null,
                        tint = scheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = record.callerLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = formatCallDuration(record.durationSec),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = scheme.secondaryContainer
                    ) {
                        Text(
                            text = record.category.ifBlank { "General" },
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = dateLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant
                    )
                    if (hasAudio) {
                        Icon(
                            Icons.Filled.GraphicEq,
                            contentDescription = "Has audio recording",
                            tint = scheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                if (record.summary.isNotBlank()) {
                    Text(
                        text = record.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (record.actionItems.isNotEmpty()) {
                    val pending = record.actionItems.count { !it.done }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Outlined.TaskAlt,
                            contentDescription = null,
                            tint = scheme.tertiary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = if (pending > 0) "$pending action item(s)" else "All action items done",
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.tertiary
                        )
                    }
                }
            }

            if (!selectMode) {
                IconButton(
                    onClick = onDeleteClick,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.Filled.DeleteOutline,
                        contentDescription = "Delete call",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

private fun formatCallDuration(totalSec: Int): String {
    val safe = totalSec.coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", safe / 60, safe % 60)
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}
