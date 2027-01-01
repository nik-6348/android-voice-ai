package com.nik.voiceassistant.ui.screens

import android.Manifest
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nik.voiceassistant.data.call.CallSummaryMeta
import com.nik.voiceassistant.data.call.CallSummaryStore
import com.nik.voiceassistant.data.context.CalendarContextProvider
import com.nik.voiceassistant.data.dialer.DialerContact
import com.nik.voiceassistant.data.dialer.GroupedRecentCall
import com.nik.voiceassistant.data.dialer.RecentCallLogEntry
import com.nik.voiceassistant.data.dialer.SimAccountOption
import com.nik.voiceassistant.data.dialer.T9DialerLogic
import com.nik.voiceassistant.data.dialer.TimelineEvent
import com.nik.voiceassistant.data.knowledge.KnowledgeBaseStore
import com.nik.voiceassistant.data.knowledge.KnowledgeEntry
import com.nik.voiceassistant.data.knowledge.KnowledgeEntryType
import com.nik.voiceassistant.data.knowledge.KnowledgeScope
import com.nik.voiceassistant.data.whatsapp.WhatsAppReplyLog
import com.nik.voiceassistant.data.whatsapp.WhatsAppRuleStore
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.service.DailyBriefManager
import com.nik.voiceassistant.service.WhatsAppAutoReplyEngine
import com.nik.voiceassistant.telecom.ShivDialerActivity
import com.nik.voiceassistant.telecom.TelecomRoleHelper
import com.nik.voiceassistant.tools.CallPlacer
import com.nik.voiceassistant.ui.PostCallSummaryActivity
import com.nik.voiceassistant.ui.components.Badge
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

// Clean, high-contrast Apple/Google matte tonal avatar accents (zero muddy neon rainbows)
private val AVATAR_ACCENTS = listOf(
    Color(0xFF38BDF8), // Sky Blue
    Color(0xFF34D399), // Mint Emerald
    Color(0xFF818CF8), // Soft Indigo
    Color(0xFFFBBF24), // Warm Amber
    Color(0xFFF472B6), // Coral Pink
    Color(0xFF2DD4BF)  // Teal
)

private val CANVAS_DARK = Color(0xFF0A0E17)
private val SURFACE_ELEVATED = Color(0xFF151C2C)
private val KEY_SURFACE = Color(0xFF1D2434)
private val IOS_GREEN = Color(0xFF34D399)
private val IOS_BLUE = Color(0xFF60A5FA)
private val IOS_RED = Color(0xFFFF6B6B)
private val TEXT_SECONDARY = Color(0xFFCBD5E1)
private val SUBTLE_BORDER = Color(0x24FFFFFF)

private data class PendingDeleteConfirm(
    val ids: List<String>,
    val title: String,
    val message: String,
    val successToast: String
)

private enum class DialerMainTab(val label: String) {
    RECENTS("Calls"),
    CONTACTS("Contacts")
}

/**
 * Crisp Apple iOS + Google Phone Hybrid Dialer:
 * - Clean 2-tab floating dock (`Calls` · `Contacts` + separate Dialpad Orb) with zero overlap
 * - Horizontal Favorites speed-dial strip cleanly above Google-style Recents
 * - Bottom-anchored iPhone Keypad (flushes to bottom edge when open; multi-contact T9 matches above)
 * - Dedicated Full-Page Contact History screen (all previous call logs + AI summaries + WA replies)
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ShivDialerExperience(
    standaloneMode: Boolean,
    incomingDialNumber: String? = null,
    openKeypadOnStart: Boolean = false,
    onConsumedIncomingDial: () -> Unit = {},
    onOpenSettings: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current

    val toneGenerator = remember { runCatching { ToneGenerator(AudioManager.STREAM_DTMF, 55) }.getOrNull() }
    DisposableEffect(Unit) { onDispose { runCatching { toneGenerator?.release() } } }

    val dailyBrief by DailyBriefManager.latestBrief.collectAsState()
    val pendingDrafts by WhatsAppAutoReplyEngine.pendingDraftsFlow.collectAsState()
    val waLogs by WhatsAppRuleStore.logs.collectAsState()
    val recordsVersion by CallSummaryStore.recordsVersion.collectAsState()
    val handoffState by CallHandoffController.state.collectAsState()

    var activeTab by rememberSaveable { mutableStateOf(DialerMainTab.RECENTS) }
    var embeddedShowBrief by rememberSaveable { mutableStateOf(false) }
    var keypadOpen by rememberSaveable { mutableStateOf(false) }
    var dialInput by rememberSaveable { mutableStateOf("") }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var recentsFilter by rememberSaveable { mutableIntStateOf(0) } // 0=All, 1=Missed, 2=Incoming, 3=Outgoing, 4=Shiv AI
    var selectedSimIndex by rememberSaveable { mutableIntStateOf(0) }

    var isInitialLoading by remember { mutableStateOf(true) }
    var contacts by remember { mutableStateOf<List<DialerContact>>(emptyList()) }
    var recentLogs by remember { mutableStateOf<List<RecentCallLogEntry>>(emptyList()) }
    var callSummaries by remember { mutableStateOf<List<CallSummaryMeta>>(emptyList()) }
    var simAccounts by remember { mutableStateOf<List<SimAccountOption>>(emptyList()) }
    var hasCalendarPerm by remember { mutableStateOf(CalendarContextProvider.hasPermission(context)) }
    var calendarStatus by remember { mutableStateOf("") }
    var isDefaultDialer by remember { mutableStateOf(TelecomRoleHelper.isDefaultDialer(context)) }

    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedCallLogIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var contextSheetGroup by remember { mutableStateOf<GroupedRecentCall?>(null) }
    var confirmClearAllLogs by remember { mutableStateOf(false) }
    var pendingDeleteConfirm by remember { mutableStateOf<PendingDeleteConfirm?>(null) }
    var blockedNumbersOpen by remember { mutableStateOf(false) }
    var pendingWriteCallLogAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    var aiCallTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var aiGoalDraft by rememberSaveable { mutableStateOf(CALL_GOAL_PRESETS.first()) }
    // Opens full-page Contact History screen (not cramped popup!)
    var historyPageTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var editingDraft by remember { mutableStateOf<WhatsAppAutoReplyEngine.PendingDraft?>(null) }
    var editingDraftText by remember { mutableStateOf("") }

    fun reloadRecentLogsAsync() {
        scope.launch(Dispatchers.IO) {
            val r = T9DialerLogic.loadRecentCallLogs(context, limit = 300)
            withContext(Dispatchers.Main) { recentLogs = r }
        }
    }

    val writeCallLogLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingWriteCallLogAction
        pendingWriteCallLogAction = null
        if (granted) {
            action?.invoke()
        } else {
            Toast.makeText(context, "Allow Call Log modify permission to delete call history", Toast.LENGTH_SHORT).show()
        }
    }

    fun executeCallLogWrite(block: () -> Int, successMessage: String) {
        if (!T9DialerLogic.hasWriteCallLogPermission(context)) {
            pendingWriteCallLogAction = { executeCallLogWrite(block, successMessage) }
            writeCallLogLauncher.launch(Manifest.permission.WRITE_CALL_LOG)
            return
        }
        scope.launch(Dispatchers.IO) {
            val count = block()
            val r = T9DialerLogic.loadRecentCallLogs(context, limit = 300)
            withContext(Dispatchers.Main) {
                recentLogs = r
                if (count > 0) {
                    Toast.makeText(context, successMessage, Toast.LENGTH_SHORT).show()
                } else if (count < 0) {
                    Toast.makeText(context, "Write Call Log permission required", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun openEditBeforeCall(number: String) {
        historyPageTarget = null
        contextSheetGroup = null
        dialInput = number.trim()
        keypadOpen = true
    }

    fun copyNumberToClipboard(number: String) {
        if (number.isBlank()) return
        clipboard.setText(AnnotatedString(number))
        Toast.makeText(context, "Copied $number", Toast.LENGTH_SHORT).show()
    }

    val calendarPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCalendarPerm = granted
        if (granted) {
            scope.launch(Dispatchers.IO) {
                val txt = CalendarContextProvider.currentPromptContext(context)
                val b = DailyBriefManager.refreshInMemory(context)
                withContext(Dispatchers.Main) { calendarStatus = txt.ifBlank { b.nextCalendarLabel } }
            }
        }
    }

    LaunchedEffect(incomingDialNumber, openKeypadOnStart) {
        if (!incomingDialNumber.isNullOrBlank()) {
            dialInput = incomingDialNumber
            keypadOpen = true
            embeddedShowBrief = false
            onConsumedIncomingDial()
        } else if (openKeypadOnStart) {
            keypadOpen = true
            embeddedShowBrief = false
            onConsumedIncomingDial()
        }
    }

    fun reloadAllDialerDataAsync() {
        scope.launch(Dispatchers.IO) {
            WhatsAppRuleStore.ensureLoaded(context)
            DailyBriefManager.refreshInMemory(context)
            val c = T9DialerLogic.loadDeviceContacts(context)
            val r = T9DialerLogic.loadRecentCallLogs(context, limit = 300)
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
                isInitialLoading = false
            }
        }
    }

    LaunchedEffect(recordsVersion, Unit) {
        reloadAllDialerDataAsync()
    }

    // Refresh recent call logs immediately whenever returning from a call!
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                reloadAllDialerDataAsync()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Back button closes full-page History -> exits Multi-select -> closes Keypad cleanly
    BackHandler(enabled = historyPageTarget != null || multiSelectMode || keypadOpen) {
        when {
            historyPageTarget != null -> historyPageTarget = null
            multiSelectMode -> {
                multiSelectMode = false
                selectedCallLogIds = emptySet()
            }
            keypadOpen -> keypadOpen = false
        }
    }

    val chosenSim = simAccounts.getOrNull(selectedSimIndex)
    val t9Matches = remember(contacts, dialInput) {
        if (dialInput.isBlank()) emptyList() else T9DialerLogic.matchContacts(contacts, dialInput, limit = 60)
    }
    val searchedContacts = remember(contacts, searchQuery) {
        T9DialerLogic.matchContacts(contacts, searchQuery, limit = 250)
    }
    val aiNumberSet = remember(callSummaries) {
        callSummaries.mapNotNull { it.callerNumber?.let(T9DialerLogic::normalizeDigits)?.takeLast(7) }.toSet()
    }
    val filteredGroupedRecents = remember(recentLogs, searchQuery, recentsFilter, aiNumberSet) {
        val q = searchQuery.trim()
        val qDigits = T9DialerLogic.normalizeDigits(q)
        val filtered = recentLogs.filter { entry ->
            val passFilter = when (recentsFilter) {
                1 -> entry.type == CallLog.Calls.MISSED_TYPE || entry.type == CallLog.Calls.REJECTED_TYPE
                2 -> entry.type == CallLog.Calls.INCOMING_TYPE
                3 -> entry.type == CallLog.Calls.OUTGOING_TYPE
                4 -> {
                    val last7 = T9DialerLogic.normalizeDigits(entry.number).takeLast(7)
                    last7.isNotEmpty() && last7 in aiNumberSet
                }
                else -> true
            }
            val passSearch = q.isEmpty() ||
                entry.displayName.contains(q, ignoreCase = true) ||
                (qDigits.isNotEmpty() && T9DialerLogic.normalizeDigits(entry.number).contains(qDigits)) ||
                (qDigits.isNotEmpty() && T9DialerLogic.toT9Digits(entry.displayName).contains(qDigits))
            passFilter && passSearch
        }
        T9DialerLogic.groupRecentCalls(filtered)
    }
    val favoriteContacts = remember(contacts, recentLogs) {
        val starred = contacts.filter { it.starred }
        if (starred.isNotEmpty()) starred
        else {
            recentLogs.groupingBy { T9DialerLogic.normalizeDigits(it.number).takeLast(7) }
                .eachCount()
                .entries
                .sortedByDescending { it.value }
                .mapNotNull { e -> contacts.firstOrNull { it.normalizedDigits.takeLast(7) == e.key } }
                .take(10)
        }
    }

    fun playKeyTone(digit: String) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val tone = when (digit) {
            "0" -> ToneGenerator.TONE_DTMF_0; "1" -> ToneGenerator.TONE_DTMF_1
            "2" -> ToneGenerator.TONE_DTMF_2; "3" -> ToneGenerator.TONE_DTMF_3
            "4" -> ToneGenerator.TONE_DTMF_4; "5" -> ToneGenerator.TONE_DTMF_5
            "6" -> ToneGenerator.TONE_DTMF_6; "7" -> ToneGenerator.TONE_DTMF_7
            "8" -> ToneGenerator.TONE_DTMF_8; "9" -> ToneGenerator.TONE_DTMF_9
            "*" -> ToneGenerator.TONE_DTMF_S; "#" -> ToneGenerator.TONE_DTMF_P
            else -> -1
        }
        if (tone >= 0) runCatching { toneGenerator?.startTone(tone, 80) }
    }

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

    @Composable
    fun DialerBody(modifier: Modifier, listBottomPaddingDp: Int) {
        Column(modifier = modifier.fillMaxSize().background(CANVAS_DARK)) {
            if (embeddedShowBrief) {
                LazyColumn(
                    modifier = Modifier.weight(1f).padding(horizontal = Spacing.m),
                    verticalArrangement = Arrangement.spacedBy(Spacing.m),
                    contentPadding = PaddingValues(vertical = Spacing.s)
                ) {
                    if (pendingDrafts.isNotEmpty()) {
                        item {
                            PendingDraftsBanner(
                                drafts = pendingDrafts,
                                onEdit = { d -> editingDraft = d; editingDraftText = d.replyText },
                                onSend = { d -> WhatsAppAutoReplyEngine.sendEditedDraft(context, d.id, d.replyText) },
                                onDiscard = { d -> WhatsAppAutoReplyEngine.discardDraft(context, d.id) }
                            )
                        }
                    }
                    item {
                        DailyBriefCard(
                            brief = dailyBrief,
                            hasCalendarPerm = hasCalendarPerm,
                            calendarStatus = calendarStatus,
                            isDefaultDialer = isDefaultDialer,
                            onRefresh = { scope.launch(Dispatchers.IO) { DailyBriefManager.refreshInMemory(context) } },
                            onPostNotif = { DailyBriefManager.postNotificationNow(context) },
                            onRequestCalendar = { calendarPermLauncher.launch(Manifest.permission.READ_CALENDAR) },
                            onOpenSettings = onOpenSettings
                        )
                    }
                }
                return@Column
            }

            val dialKeyboardController = LocalSoftwareKeyboardController.current
            LaunchedEffect(keypadOpen) {
                if (keypadOpen) dialKeyboardController?.hide()
            }

            ActiveCallDialerBanner()

            if (!keypadOpen) {
                CleanSearchPillBar(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    simLabel = if (simAccounts.size > 1) chosenSim?.slotHint else null,
                    onCycleSim = { if (simAccounts.size > 1) selectedSimIndex = (selectedSimIndex + 1) % simAccounts.size },
                    showOpenStandalone = !standaloneMode,
                    onOpenStandalone = {
                        runCatching {
                            context.startActivity(
                                Intent(context, ShivDialerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    onEnterMultiSelect = {
                        activeTab = DialerMainTab.RECENTS
                        multiSelectMode = true
                        selectedCallLogIds = emptySet()
                    },
                    onRequestClearHistory = { confirmClearAllLogs = true },
                    blockedCount = handoffState.excludedNumbers.size,
                    onOpenBlockedList = { blockedNumbersOpen = true },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                AnimatedContent(
                    targetState = activeTab,
                    transitionSpec = { fadeIn(tween(120)) togetherWith fadeOut(tween(90)) },
                    modifier = Modifier.fillMaxSize(),
                    label = "dialer_tabs"
                ) { tab ->
                    when (tab) {
                        DialerMainTab.RECENTS -> {
                            val trimmedSearch = searchQuery.trim()
                            val searchDigits = T9DialerLogic.normalizeDigits(trimmedSearch)
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = listBottomPaddingDp.dp)
                            ) {
                                // Clean Horizontal Favorites Carousel at top of Recents
                                if (favoriteContacts.isNotEmpty() && trimmedSearch.isEmpty()) {
                                    item(key = "fav_carousel") {
                                        Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                                            Text(
                                                text = "Favorites",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = Color(0xFFF1F5F9),
                                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)
                                            )
                                            LazyRow(
                                                contentPadding = PaddingValues(horizontal = 16.dp),
                                                horizontalArrangement = Arrangement.spacedBy(16.dp)
                                            ) {
                                                items(favoriteContacts, key = { "fav_${it.id}_${it.normalizedDigits}" }) { fav ->
                                                    CrispFavoriteItem(
                                                        contact = fav,
                                                        onClick = { placeStandardCall(fav.phoneNumber) },
                                                        onLongClick = { historyPageTarget = fav.name to fav.phoneNumber }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // Multi-Select Delete Toolbar (Google Phone bulk management)
                                if (multiSelectMode) {
                                    item(key = "multi_select_bar") {
                                        Surface(
                                            shape = RoundedCornerShape(18.dp),
                                            color = Color(0xFF152033),
                                            border = BorderStroke(0.8.dp, IOS_BLUE.copy(alpha = 0.45f)),
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    "${selectedCallLogIds.size} selected",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = Color.White,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                TextButton(onClick = {
                                                    val allIds = filteredGroupedRecents.flatMap { it.entryIds }.toSet()
                                                    selectedCallLogIds = if (selectedCallLogIds.size >= allIds.size) emptySet() else allIds
                                                }) {
                                                    Text("All", color = IOS_BLUE)
                                                }
                                                TextButton(
                                                    enabled = selectedCallLogIds.isNotEmpty(),
                                                    onClick = {
                                                        val toDelete = selectedCallLogIds.toList()
                                                        pendingDeleteConfirm = PendingDeleteConfirm(
                                                            ids = toDelete,
                                                            title = "Delete ${toDelete.size} selected call(s)?",
                                                            message = "These entries will be removed from your phone's call log.",
                                                            successToast = "Deleted ${toDelete.size} call log(s)"
                                                        )
                                                    }
                                                ) {
                                                    Text("Delete", color = if (selectedCallLogIds.isNotEmpty()) IOS_RED else Color(0xFF64748B))
                                                }
                                                TextButton(onClick = {
                                                    multiSelectMode = false
                                                    selectedCallLogIds = emptySet()
                                                }) {
                                                    Text("Done", color = Color(0xFFCBD5E1))
                                                }
                                            }
                                        }
                                    }
                                }

                                // Clean Borderless Tonal Filter Pills (hidden during active search so Contacts + Recents jump straight to top)
                                if (trimmedSearch.isEmpty()) {
                                    item(key = "filter_row") {
                                        LazyRow(
                                            modifier = Modifier.fillMaxWidth(),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            val filters = listOf("All", "Missed", "Incoming", "Outgoing", "Shiv AI")
                                            items(filters.size) { idx ->
                                                val sel = recentsFilter == idx
                                                Surface(
                                                    onClick = { recentsFilter = idx },
                                                    shape = CircleShape,
                                                    color = if (sel) Color(0xFF1A2B45) else SURFACE_ELEVATED
                                                ) {
                                                    Text(
                                                        text = filters[idx],
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                                        color = if (sel) Color(0xFF60A5FA) else TEXT_SECONDARY,
                                                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                val hasAnyResults = if (trimmedSearch.isEmpty()) {
                                    filteredGroupedRecents.isNotEmpty()
                                } else {
                                    searchedContacts.isNotEmpty() || filteredGroupedRecents.isNotEmpty() || searchDigits.length >= 3
                                }

                                if (isInitialLoading && !hasAnyResults) {
                                    item {
                                        Box(
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 64.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CircularProgressIndicator(color = IOS_BLUE, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                                        }
                                    }
                                } else if (!hasAnyResults) {
                                    item {
                                        EmptyDialerState(
                                            title = if (trimmedSearch.isNotEmpty()) "No matching contacts or calls" else "No matching calls",
                                            body = if (trimmedSearch.isNotEmpty()) "Try another name, T9 digits, or phone number." else "Your recent calls & Shiv AI conversations appear here.",
                                            modifier = Modifier.padding(vertical = 48.dp)
                                        )
                                    }
                                } else {
                                    if (trimmedSearch.isNotEmpty() && searchDigits.length >= 3) {
                                        item(key = "search_direct_number") {
                                            Surface(
                                                shape = RoundedCornerShape(18.dp),
                                                color = SURFACE_ELEVATED,
                                                border = BorderStroke(0.8.dp, IOS_BLUE.copy(alpha = 0.35f)),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 14.dp, vertical = 5.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Icon(Icons.Filled.PersonAdd, null, tint = IOS_BLUE, modifier = Modifier.size(20.dp))
                                                    Spacer(Modifier.width(10.dp))
                                                    Column(Modifier.weight(1f)) {
                                                        Text("Call $trimmedSearch", style = MaterialTheme.typography.titleSmall, color = Color.White, fontWeight = FontWeight.SemiBold)
                                                        Text("Direct dial or Shiv AI", style = MaterialTheme.typography.labelSmall, color = TEXT_SECONDARY)
                                                    }
                                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        Surface(
                                                            onClick = { aiCallTarget = trimmedSearch to trimmedSearch },
                                                            shape = CircleShape,
                                                            color = Color(0xFF17263D),
                                                            border = BorderStroke(0.8.dp, IOS_BLUE.copy(alpha = 0.55f)),
                                                            modifier = Modifier.size(34.dp)
                                                        ) {
                                                            Box(contentAlignment = Alignment.Center) {
                                                                Icon(Icons.Filled.AutoAwesome, contentDescription = "Call via Shiv AI", tint = IOS_BLUE, modifier = Modifier.size(16.dp))
                                                            }
                                                        }
                                                        Surface(
                                                            onClick = { placeStandardCall(trimmedSearch) },
                                                            shape = CircleShape,
                                                            color = Color(0xFF152D20),
                                                            border = BorderStroke(0.8.dp, IOS_GREEN.copy(alpha = 0.55f)),
                                                            modifier = Modifier.size(34.dp)
                                                        ) {
                                                            Box(contentAlignment = Alignment.Center) {
                                                                Icon(Icons.Filled.Call, contentDescription = "Call", tint = IOS_GREEN, modifier = Modifier.size(16.dp))
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (trimmedSearch.isNotEmpty() && searchedContacts.isNotEmpty()) {
                                        item(key = "hdr_search_contacts") {
                                            Text(
                                                text = "Contacts (${searchedContacts.size})",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = IOS_BLUE,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(start = 18.dp, top = 10.dp, bottom = 6.dp)
                                            )
                                        }
                                        searchedContacts.take(25).forEach { c ->
                                            item(key = "scnt_${c.id}_${c.normalizedDigits}") {
                                                CrispContactRow(
                                                    contact = c,
                                                    onOpenHistoryPage = { historyPageTarget = c.name to c.phoneNumber },
                                                    onCall = { placeStandardCall(c.phoneNumber) },
                                                    onCallViaShiv = { aiCallTarget = c.name to c.phoneNumber }
                                                )
                                            }
                                        }
                                    }

                                    if (trimmedSearch.isNotEmpty() && filteredGroupedRecents.isNotEmpty()) {
                                        item(key = "hdr_search_recents") {
                                            Text(
                                                text = "Recent Calls (${filteredGroupedRecents.size})",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = TEXT_SECONDARY,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(start = 18.dp, top = 12.dp, bottom = 6.dp)
                                            )
                                        }
                                    }

                                    filteredGroupedRecents.forEachIndexed { index, group ->
                                        val prevBucket = filteredGroupedRecents.getOrNull(index - 1)?.dateBucket
                                        if (trimmedSearch.isEmpty() && group.dateBucket != prevBucket) {
                                            item(key = "hdr_${group.dateBucket}_$index") {
                                                Text(
                                                    text = group.dateBucket,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = TEXT_SECONDARY,
                                                    fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.padding(start = 18.dp, top = 14.dp, bottom = 6.dp)
                                                )
                                            }
                                        }
                                        val rowKey = "${group.latest.id}_${group.dateBucket}"
                                        val groupChecked = multiSelectMode && group.entryIds.all { it in selectedCallLogIds }
                                        item(key = rowKey) {
                                            CrispRecentCallRow(
                                                group = group,
                                                isAiHandled = T9DialerLogic.normalizeDigits(group.latest.number).takeLast(7) in aiNumberSet,
                                                multiSelectMode = multiSelectMode,
                                                checked = groupChecked,
                                                onToggleSelect = {
                                                    selectedCallLogIds = if (groupChecked) {
                                                        selectedCallLogIds - group.entryIds.toSet()
                                                    } else {
                                                        selectedCallLogIds + group.entryIds.toSet()
                                                    }
                                                },
                                                onOpenHistoryPage = { historyPageTarget = group.latest.displayName to group.latest.number },
                                                onLongPress = {
                                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    contextSheetGroup = group
                                                },
                                                onCall = { placeStandardCall(group.latest.number) },
                                                onCallViaShiv = { aiCallTarget = group.latest.displayName to group.latest.number }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        DialerMainTab.CONTACTS -> {
                            val contactQuery = searchQuery.trim()
                            if (searchedContacts.isEmpty()) {
                                EmptyDialerState(
                                    title = if (contactQuery.isNotEmpty()) "No matching contacts" else "No contacts found",
                                    body = if (contactQuery.isNotEmpty()) "Try another name, T9 digits, or phone number." else "Allow Contacts permission in Android Settings or adjust your search.",
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(top = 4.dp, bottom = listBottomPaddingDp.dp)
                                ) {
                                    searchedContacts.forEachIndexed { idx, c ->
                                        val letter = c.name.firstOrNull()?.uppercaseChar()?.let {
                                            if (it in 'A'..'Z') it.toString() else "#"
                                        } ?: "#"
                                        val prevLetter = searchedContacts.getOrNull(idx - 1)?.name?.firstOrNull()?.uppercaseChar()?.let {
                                            if (it in 'A'..'Z') it.toString() else "#"
                                        }
                                        if (letter != prevLetter && searchQuery.isBlank()) {
                                            item(key = "alpha_$letter") {
                                                Text(
                                                    text = letter,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = IOS_BLUE,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(start = 18.dp, top = 12.dp, bottom = 4.dp)
                                                )
                                            }
                                        }
                                        item(key = "cnt_${c.id}_${c.normalizedDigits}") {
                                            CrispContactRow(
                                                contact = c,
                                                onOpenHistoryPage = { historyPageTarget = c.name to c.phoneNumber },
                                                onCall = { placeStandardCall(c.phoneNumber) },
                                                onCallViaShiv = { aiCallTarget = c.name to c.phoneNumber }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Smooth Google-Dialer Slide-Up Keypad + T9 Suggestions Overlay
                androidx.compose.animation.AnimatedVisibility(
                    visible = keypadOpen,
                    enter = slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(180)),
                    exit = slideOutVertically(tween(180)) { it / 2 } + fadeOut(tween(140)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(CANVAS_DARK.copy(alpha = 0.98f))
                    ) {
                        // Top Suggestion List (tapping top strip or dragging handle hides smoothly)
                        Column(Modifier.weight(1f).fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = dialInput.isBlank()) { keypadOpen = false }
                                    .padding(horizontal = 18.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (dialInput.isNotBlank()) "Matching Contacts (${t9Matches.size})" else "Quick Dial • Tap to hide keypad",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Color(0xFF8E96A8)
                                )
                                if (dialInput.isNotBlank()) {
                                    Text(
                                        text = "+ Save Number",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = IOS_BLUE,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable {
                                                runCatching {
                                                    context.startActivity(
                                                        Intent(ContactsContract.Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("tel", dialInput, null))
                                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    )
                                                }
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            val shownList = if (dialInput.isNotBlank()) t9Matches else {
                                filteredGroupedRecents.take(20).map { group ->
                                    DialerContact(
                                        id = group.latest.id,
                                        name = group.latest.displayName,
                                        phoneNumber = group.latest.number,
                                        normalizedDigits = T9DialerLogic.normalizeDigits(group.latest.number),
                                        t9Signature = ""
                                    )
                                }
                            }
                            if (shownList.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .clickable { keypadOpen = false },
                                    contentAlignment = Alignment.Center
                                ) {
                                    EmptyDialerState(
                                        title = if (dialInput.isNotBlank()) "No matching contacts" else "Dial a number",
                                        body = if (dialInput.isNotBlank()) "Tap Call or Shiv AI below to dial $dialInput." else "Enter digits or tap anywhere above to hide keypad."
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp)
                                ) {
                                    items(shownList, key = { "match_${it.id}_${it.normalizedDigits}" }) { contact ->
                                        CrispMatchRow(
                                            contact = contact,
                                            onFill = { dialInput = contact.phoneNumber },
                                            onCall = { placeStandardCall(contact.phoneNumber) },
                                            onCallViaShiv = { aiCallTarget = contact.name to contact.phoneNumber }
                                        )
                                        HorizontalDivider(thickness = 0.5.dp, color = Color(0x12FFFFFF), modifier = Modifier.padding(start = 52.dp))
                                    }
                                }
                            }
                        }

                        CrispIphoneKeypadSheet(
                            dialInput = dialInput,
                            simLabel = if (simAccounts.size > 1) chosenSim?.slotHint else null,
                            onCycleSim = { if (simAccounts.size > 1) selectedSimIndex = (selectedSimIndex + 1) % simAccounts.size },
                            onTapKey = { d -> playKeyTone(d); dialInput += d },
                            onLongZero = { playKeyTone("0"); dialInput += "+" },
                            onBackspace = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                dialInput = dialInput.dropLast(1)
                            },
                            onClearAll = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                dialInput = ""
                            },
                            onAddContact = {
                                if (dialInput.isNotBlank()) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(ContactsContract.Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("tel", dialInput, null))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                            },
                            onCall = {
                                val target = dialInput.trim()
                                    .ifBlank { t9Matches.firstOrNull()?.phoneNumber.orEmpty() }
                                    .ifBlank { recentLogs.firstOrNull()?.number.orEmpty() }
                                if (target.isNotBlank()) placeStandardCall(target)
                                else Toast.makeText(context, "Enter a number first", Toast.LENGTH_SHORT).show()
                            },
                            onCallViaShiv = {
                                val target = dialInput.trim().ifBlank { t9Matches.firstOrNull()?.phoneNumber.orEmpty() }
                                if (target.isNotBlank()) {
                                    val lbl = contacts.firstOrNull { T9DialerLogic.lastDigitsMatch(it.phoneNumber, target) }?.name
                                        ?: t9Matches.firstOrNull()?.name
                                        ?: target
                                    aiCallTarget = lbl to target
                                } else {
                                    Toast.makeText(context, "Enter a number first", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onCollapse = { keypadOpen = false }
                        )
                    }
                }
            }
        }
    }

    val currentHistoryTarget = historyPageTarget
    if (currentHistoryTarget != null) {
        val (hName, hNumber) = currentHistoryTarget
        val resolvedHistoryName = remember(hName, hNumber, contacts, recentLogs) {
            contacts.firstOrNull { T9DialerLogic.lastDigitsMatch(it.phoneNumber, hNumber) }?.name
                ?: recentLogs.firstOrNull {
                    T9DialerLogic.lastDigitsMatch(it.number, hNumber) &&
                        !T9DialerLogic.isNumericLabel(it.displayName, it.number)
                }?.displayName
                ?: hName
        }
        ContactHistoryFullPage(
            name = resolvedHistoryName,
            number = hNumber,
            callSummaries = callSummaries,
            waLogs = waLogs,
            recentLogs = recentLogs,
            onCall = { placeStandardCall(hNumber) },
            onCallViaShiv = { aiCallTarget = resolvedHistoryName to hNumber },
            onEditBeforeCall = { openEditBeforeCall(hNumber) },
            onCopyNumber = { copyNumberToClipboard(hNumber) },
            onDeleteSingleLog = { logId ->
                pendingDeleteConfirm = PendingDeleteConfirm(
                    ids = listOf(logId),
                    title = "Delete this call log?",
                    message = "Remove this call entry from $resolvedHistoryName's history?",
                    successToast = "Deleted call entry"
                )
            },
            onClearContactHistory = {
                executeCallLogWrite(
                    block = { T9DialerLogic.deleteCallLogsForNumber(context, hNumber, recentLogs) },
                    successMessage = "Cleared history for $resolvedHistoryName"
                )
            },
            onBack = { historyPageTarget = null }
        )
    } else if (standaloneMode) {
        val missedCount = remember(recentLogs) {
            recentLogs.count { it.type == CallLog.Calls.MISSED_TYPE }
        }
        Box(Modifier.fillMaxSize().background(CANVAS_DARK)) {
            DialerBody(
                modifier = Modifier.fillMaxSize(),
                listBottomPaddingDp = if (keypadOpen) 0 else 94
            )

            // Crisp Bottom Scrim + Floating iOS Liquid Glass Dock (hidden automatically when Keypad is open!)
            AnimatedVisibility(
                visible = !keypadOpen,
                enter = fadeIn(tween(150)) + slideInVertically { it },
                exit = fadeOut(tween(120)) + slideOutVertically { it },
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xCC070A12), CANVAS_DARK)
                            )
                        )
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Capsule 2-Tab Pill (`Calls` + `Contacts`)
                        Surface(
                            shape = RoundedCornerShape(32.dp),
                            color = Color(0xFF141B29),
                            border = BorderStroke(0.8.dp, SUBTLE_BORDER),
                            modifier = Modifier.weight(1f).height(60.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize().padding(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                DialerMainTab.entries.forEach { tab ->
                                    val selected = activeTab == tab
                                    val (unSel, sel) = when (tab) {
                                        DialerMainTab.RECENTS -> Icons.Outlined.Schedule to Icons.Filled.Schedule
                                        DialerMainTab.CONTACTS -> Icons.Outlined.Contacts to Icons.Filled.Contacts
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxSize()
                                            .clip(RoundedCornerShape(28.dp))
                                            .background(if (selected) Color(0xFF212B3F) else Color.Transparent)
                                            .clickable { activeTab = tab },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                if (selected) sel else unSel,
                                                contentDescription = tab.label,
                                                tint = if (selected) IOS_BLUE else Color(0xFF94A3B8),
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = tab.label,
                                                fontSize = 13.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (selected) Color.White else Color(0xFF94A3B8),
                                                maxLines = 1
                                            )
                                            if (tab == DialerMainTab.RECENTS && missedCount > 0) {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = IOS_RED
                                                ) {
                                                    Text(
                                                        text = if (missedCount > 99) "99+" else "$missedCount",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color.White,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Detached Circular Keypad Glass Button
                        Surface(
                            onClick = { keypadOpen = true },
                            shape = CircleShape,
                            color = Color(0xFF182235),
                            border = BorderStroke(0.9.dp, Color(0x30FFFFFF)),
                            modifier = Modifier.size(60.dp)
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.Dialpad,
                                    contentDescription = "Open Keypad",
                                    tint = IOS_BLUE,
                                    modifier = Modifier.size(25.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    } else {
        // In-App Embedded Hub Mode
        Box(Modifier.fillMaxSize().background(CANVAS_DARK)) {
            Column(Modifier.fillMaxSize()) {
                if (!keypadOpen) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(DialerMainTab.entries) { tab ->
                            val sel = !embeddedShowBrief && activeTab == tab
                            Surface(
                                onClick = { embeddedShowBrief = false; activeTab = tab },
                                shape = CircleShape,
                                color = if (sel) Color(0xFF1A2B45) else SURFACE_ELEVATED
                            ) {
                                Text(
                                    tab.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (sel) IOS_BLUE else Color(0xFF94A3B8),
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp)
                                )
                            }
                        }
                        item {
                            Surface(
                                onClick = { keypadOpen = false; embeddedShowBrief = true },
                                shape = CircleShape,
                                color = if (embeddedShowBrief) Color(0xFF1A2B45) else SURFACE_ELEVATED
                            ) {
                                val badge = if (pendingDrafts.isNotEmpty()) " (${pendingDrafts.size})" else ""
                                Text(
                                    "Brief$badge",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (embeddedShowBrief) IOS_BLUE else Color(0xFF94A3B8),
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                }
                DialerBody(
                    modifier = Modifier.weight(1f),
                    listBottomPaddingDp = if (keypadOpen) 0 else 84
                )
            }

            if (!embeddedShowBrief && !keypadOpen) {
                Surface(
                    onClick = { keypadOpen = true },
                    shape = CircleShape,
                    color = IOS_BLUE,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 18.dp, bottom = 18.dp)
                        .size(58.dp)
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Dialpad, contentDescription = "Open Keypad", tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
    }

    // ---- Modals ----
    aiCallTarget?.let { (label, number) ->
        var isLiveListening by remember { mutableStateOf(false) }
        val speechRecognizer = remember(context) {
            runCatching {
                if (android.speech.SpeechRecognizer.isRecognitionAvailable(context)) {
                    android.speech.SpeechRecognizer.createSpeechRecognizer(context)
                } else null
            }.getOrNull()
        }
        val googleVoiceFallbackLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            isLiveListening = false
            val spoken = result.data
                ?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) aiGoalDraft = spoken
        }

        DisposableEffect(speechRecognizer) {
            speechRecognizer?.setRecognitionListener(object : android.speech.RecognitionListener {
                override fun onReadyForSpeech(params: android.os.Bundle?) { isLiveListening = true }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { isLiveListening = false }
                override fun onError(error: Int) { isLiveListening = false }
                override fun onResults(results: android.os.Bundle?) {
                    isLiveListening = false
                    val spoken = results?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (spoken.isNotEmpty()) aiGoalDraft = spoken
                }
                override fun onPartialResults(partialResults: android.os.Bundle?) {
                    val partial = partialResults?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotEmpty()) aiGoalDraft = partial
                }
                override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
            })
            onDispose {
                runCatching { speechRecognizer?.stopListening() }
                runCatching { speechRecognizer?.destroy() }
            }
        }

        AlertDialog(
            onDismissRequest = {
                runCatching { speechRecognizer?.stopListening() }
                aiCallTarget = null
            },
            title = { Text("Call $label via Shiv") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text(
                        "What should Shiv handle on this call ($number)?${chosenSim?.slotHint?.let { " • $it" }.orEmpty()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        CALL_GOAL_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = aiGoalDraft == preset,
                                onClick = { aiGoalDraft = preset },
                                label = { Text(preset, maxLines = 2) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = aiGoalDraft,
                        onValueChange = { aiGoalDraft = it },
                        label = {
                            Text(if (isLiveListening) "Listening live… speak now" else "Call Mission (Type or Google Voice)")
                        },
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    if (isLiveListening) {
                                        runCatching { speechRecognizer?.stopListening() }
                                        isLiveListening = false
                                    } else {
                                        val srIntent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                                            putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                                        }
                                        if (speechRecognizer != null) {
                                            isLiveListening = true
                                            runCatching { speechRecognizer.startListening(srIntent) }.onFailure {
                                                isLiveListening = false
                                                runCatching { googleVoiceFallbackLauncher.launch(srIntent) }
                                            }
                                        } else {
                                            runCatching { googleVoiceFallbackLauncher.launch(srIntent) }.onFailure {
                                                Toast.makeText(context, "Google Voice unavailable", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = if (isLiveListening) Icons.Filled.Stop else Icons.Filled.Mic,
                                    contentDescription = if (isLiveListening) "Stop voice input" else "Google Voice live input",
                                    tint = if (isLiveListening) IOS_RED else IOS_BLUE
                                )
                            }
                        },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    runCatching { speechRecognizer?.stopListening() }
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
                }) { Text("Dial with Shiv") }
            },
            dismissButton = {
                TextButton(onClick = {
                    runCatching { speechRecognizer?.stopListening() }
                    aiCallTarget = null
                }) { Text("Cancel") }
            }
        )
    }

    editingDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { editingDraft = null },
            title = { Text("Edit Draft -> ${draft.chatTitle}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    Text("Incoming: ${draft.incomingText.take(140)}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    OutlinedTextField(value = editingDraftText, onValueChange = { editingDraftText = it }, minLines = 3, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    WhatsAppAutoReplyEngine.sendEditedDraft(context, draft.id, editingDraftText)
                    editingDraft = null
                }) {
                    Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Send")
                }
            },
            dismissButton = { TextButton(onClick = { editingDraft = null }) { Text("Cancel") } }
        )
    }

    // Google Phone Long-Press Call Log Context Actions Dialog
    contextSheetGroup?.let { group ->
        val entry = group.latest
        val blockedNow = remember(entry.number, blockedNumbersOpen) {
            CallHandoffController.isNumberExcluded(entry.number) ||
                T9DialerLogic.isNumberBlockedOnDevice(context, entry.number)
        }
        val unsaved = entry.displayName == entry.number || entry.displayName.isBlank()
        AlertDialog(
            onDismissRequest = { contextSheetGroup = null },
            title = {
                Column {
                    Text(entry.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (entry.number.isNotBlank() && entry.number != entry.displayName) {
                        Text(entry.number, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ContextSheetRow(Icons.Filled.AutoAwesome, "Call via Shiv AI", IOS_BLUE) {
                        contextSheetGroup = null
                        aiCallTarget = entry.displayName to entry.number
                    }
                    ContextSheetRow(Icons.Outlined.Forum, "Message on WhatsApp", IOS_GREEN) {
                        contextSheetGroup = null
                        com.nik.voiceassistant.service.WhatsAppLauncher.openChat(context, entry.number)
                    }
                    ContextSheetRow(Icons.Outlined.ContentCopy, "Copy number") {
                        copyNumberToClipboard(entry.number)
                        contextSheetGroup = null
                    }
                    ContextSheetRow(Icons.Filled.Edit, "Edit number before call") {
                        openEditBeforeCall(entry.number)
                    }
                    if (unsaved) {
                        ContextSheetRow(Icons.Filled.PersonAdd, "Add to contacts") {
                            contextSheetGroup = null
                            runCatching {
                                context.startActivity(
                                    Intent(ContactsContract.Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("tel", entry.number, null))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    }
                    ContextSheetRow(Icons.Outlined.History, "View full contact history") {
                        contextSheetGroup = null
                        historyPageTarget = entry.displayName to entry.number
                    }
                    ContextSheetRow(Icons.Filled.DeleteSweep, "Select multiple calls") {
                        contextSheetGroup = null
                        multiSelectMode = true
                        selectedCallLogIds = group.entryIds.toSet()
                    }
                    ContextSheetRow(
                        icon = Icons.Filled.Block,
                        label = if (blockedNow) "Unblock / allow caller" else "Block & exclude from Shiv",
                        tint = if (blockedNow) IOS_GREEN else Color(0xFFF59E0B)
                    ) {
                        contextSheetGroup = null
                        if (blockedNow) {
                            CallHandoffController.removeExcludedNumber(entry.number)
                            T9DialerLogic.setNumberBlockedOnDevice(context, entry.number, false)
                            Toast.makeText(context, "Unblocked ${entry.displayName}", Toast.LENGTH_SHORT).show()
                        } else {
                            CallHandoffController.addExcludedNumber(entry.number, entry.displayName)
                            T9DialerLogic.setNumberBlockedOnDevice(context, entry.number, true)
                            Toast.makeText(context, "Blocked & excluded ${entry.displayName}", Toast.LENGTH_SHORT).show()
                        }
                    }
                    ContextSheetRow(
                        icon = Icons.Outlined.DeleteOutline,
                        label = if (group.count > 1) "Delete all ${group.count} calls" else "Delete call log",
                        tint = IOS_RED
                    ) {
                        contextSheetGroup = null
                        pendingDeleteConfirm = PendingDeleteConfirm(
                            ids = group.entryIds,
                            title = if (group.count > 1) "Delete ${group.count} calls with ${entry.displayName}?" else "Delete call log?",
                            message = "This will permanently remove the selected call log entry from your phone.",
                            successToast = if (group.count > 1) "Deleted ${group.count} calls" else "Deleted call log"
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { contextSheetGroup = null }) { Text("Close") }
            }
        )
    }

    pendingDeleteConfirm?.let { req ->
        AlertDialog(
            onDismissRequest = { pendingDeleteConfirm = null },
            title = { Text(req.title) },
            text = { Text(req.message) },
            confirmButton = {
                Button(onClick = {
                    pendingDeleteConfirm = null
                    multiSelectMode = false
                    selectedCallLogIds = emptySet()
                    executeCallLogWrite(
                        block = { T9DialerLogic.deleteCallLogsByIds(context, req.ids) },
                        successMessage = req.successToast
                    )
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteConfirm = null }) { Text("Cancel") }
            }
        )
    }

    if (confirmClearAllLogs) {
        AlertDialog(
            onDismissRequest = { confirmClearAllLogs = false },
            title = { Text("Clear all call history?") },
            text = { Text("This deletes all recent call entries from your phone's call log. AI summaries stay saved in Shiv History.") },
            confirmButton = {
                Button(onClick = {
                    confirmClearAllLogs = false
                    executeCallLogWrite(
                        block = { T9DialerLogic.clearAllCallLogs(context) },
                        successMessage = "Call history cleared"
                    )
                }) { Text("Clear All") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearAllLogs = false }) { Text("Cancel") }
            }
        )
    }

    if (blockedNumbersOpen) {
        val blockedList = handoffState.excludedNumbers.toList()
        AlertDialog(
            onDismissRequest = { blockedNumbersOpen = false },
            title = { Text("Blocked / Excluded Numbers") },
            text = {
                if (blockedList.isEmpty()) {
                    Text("No blocked or excluded numbers yet. Long-press any call to block.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        blockedList.forEach { num ->
                            val lbl = CallHandoffController.getExcludedDisplayLabel(num)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(lbl, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    if (lbl != num) Text(num, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                                }
                                TextButton(onClick = {
                                    CallHandoffController.removeExcludedNumber(num)
                                    T9DialerLogic.setNumberBlockedOnDevice(context, num, false)
                                }) { Text("Unblock") }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { blockedNumbersOpen = false }) { Text("Done") }
            }
        )
    }
}

@Composable
private fun ContextSheetRow(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = tint)
    }
}

@Composable
private fun CleanSearchPillBar(
    query: String,
    onQueryChange: (String) -> Unit,
    simLabel: String?,
    onCycleSim: () -> Unit,
    showOpenStandalone: Boolean,
    onOpenStandalone: () -> Unit,
    onEnterMultiSelect: () -> Unit,
    onRequestClearHistory: () -> Unit,
    blockedCount: Int,
    onOpenBlockedList: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Surface(
        shape = CircleShape,
        color = SURFACE_ELEVATED,
        border = BorderStroke(0.8.dp, SUBTLE_BORDER),
        modifier = modifier.fillMaxWidth().height(48.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = Color(0xFF94A3B8), modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                val keyboardController = LocalSoftwareKeyboardController.current
                if (query.isEmpty()) {
                    Text("Search contacts, name or number", style = MaterialTheme.typography.bodyMedium, color = Color(0xFF8E96A8))
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                    cursorBrush = SolidColor(IOS_BLUE),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear", tint = Color(0xFF94A3B8), modifier = Modifier.size(18.dp))
                }
            }
            if (simLabel != null) {
                Surface(
                    onClick = onCycleSim,
                    shape = CircleShape,
                    color = Color(0xFF1D283E),
                    modifier = Modifier.padding(start = 4.dp)
                ) {
                    Text(
                        simLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF38BDF8),
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }
            if (showOpenStandalone) {
                IconButton(onClick = onOpenStandalone, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open Phone App", tint = IOS_BLUE, modifier = Modifier.size(18.dp))
                }
            }
            Box {
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Call log options", tint = Color(0xFF94A3B8), modifier = Modifier.size(19.dp))
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Select multiple calls") },
                        leadingIcon = { Icon(Icons.Filled.DeleteSweep, null, modifier = Modifier.size(18.dp)) },
                        onClick = { menuExpanded = false; onEnterMultiSelect() }
                    )
                    DropdownMenuItem(
                        text = { Text("Clear all call history") },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = IOS_RED, modifier = Modifier.size(18.dp)) },
                        onClick = { menuExpanded = false; onRequestClearHistory() }
                    )
                    DropdownMenuItem(
                        text = { Text("Blocked numbers ($blockedCount)") },
                        leadingIcon = { Icon(Icons.Filled.Block, null, modifier = Modifier.size(18.dp)) },
                        onClick = { menuExpanded = false; onOpenBlockedList() }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CrispFavoriteItem(
    contact: DialerContact,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val accent = AVATAR_ACCENTS[kotlin.math.abs(contact.name.hashCode()) % AVATAR_ACCENTS.size]
    val firstName = contact.name.substringBefore(' ').take(10)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(62.dp)
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.18f))
                .border(1.dp, accent.copy(alpha = 0.4f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = contact.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = accent
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = firstName,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFFE2E8F0),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CrispMatchRow(
    contact: DialerContact,
    onFill: () -> Unit,
    onCall: () -> Unit,
    onCallViaShiv: () -> Unit
) {
    val accent = AVATAR_ACCENTS[kotlin.math.abs(contact.name.hashCode()) % AVATAR_ACCENTS.size]
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onFill() }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                contact.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = accent
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                contact.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                contact.phoneNumber,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF94A3B8),
                maxLines = 1
            )
        }
        IconButton(onClick = onCallViaShiv, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Filled.SupportAgent, contentDescription = "Shiv AI", tint = IOS_BLUE, modifier = Modifier.size(19.dp))
        }
        IconButton(onClick = onCall, modifier = Modifier.size(38.dp)) {
            Icon(Icons.Filled.Call, contentDescription = "Call", tint = IOS_GREEN, modifier = Modifier.size(20.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CrispRecentCallRow(
    group: GroupedRecentCall,
    isAiHandled: Boolean,
    multiSelectMode: Boolean,
    checked: Boolean,
    onToggleSelect: () -> Unit,
    onOpenHistoryPage: () -> Unit,
    onLongPress: () -> Unit,
    onCall: () -> Unit,
    onCallViaShiv: () -> Unit
) {
    val entry = group.latest
    val fmt = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }
    val (dirIcon, dirTint, dirLabel) = when (entry.type) {
        CallLog.Calls.OUTGOING_TYPE -> Triple(Icons.AutoMirrored.Filled.CallMade, IOS_BLUE, "Outgoing")
        CallLog.Calls.MISSED_TYPE -> Triple(Icons.AutoMirrored.Filled.CallMissed, IOS_RED, "Missed")
        CallLog.Calls.REJECTED_TYPE -> Triple(Icons.Filled.Block, Color(0xFFFBBF24), "Rejected")
        CallLog.Calls.BLOCKED_TYPE -> Triple(Icons.Filled.Block, IOS_RED, "Blocked")
        else -> Triple(Icons.AutoMirrored.Filled.CallReceived, IOS_GREEN, "Incoming")
    }
    val durSuffix = if (entry.durationSec > 0) " • ${T9DialerLogic.formatDurationShort(entry.durationSec)}" else ""
    val accent = AVATAR_ACCENTS[kotlin.math.abs(entry.displayName.hashCode()) % AVATAR_ACCENTS.size]

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SURFACE_ELEVATED,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.5.dp)
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(
                onClick = { if (multiSelectMode) onToggleSelect() else onOpenHistoryPage() },
                onLongClick = { if (!multiSelectMode) onLongPress() }
            )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (multiSelectMode) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = { onToggleSelect() },
                    modifier = Modifier.size(36.dp)
                )
                Spacer(Modifier.width(8.dp))
            } else {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        entry.displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "#",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                }
                Spacer(Modifier.width(13.dp))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = if (group.count > 1) "${entry.displayName} (${group.count})" else entry.displayName,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (entry.type == CallLog.Calls.MISSED_TYPE || entry.type == CallLog.Calls.BLOCKED_TYPE) IOS_RED else Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isAiHandled) {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = "Shiv AI", tint = IOS_BLUE, modifier = Modifier.size(14.dp))
                    }
                }
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Icon(dirIcon, contentDescription = null, tint = dirTint, modifier = Modifier.size(14.dp))
                    Text(
                        text = "$dirLabel • ${fmt.format(Date(entry.timestampMs))}$durSuffix",
                        fontSize = 13.sp,
                        color = TEXT_SECONDARY,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (!multiSelectMode) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        onClick = onCallViaShiv,
                        shape = CircleShape,
                        color = IOS_BLUE.copy(alpha = 0.14f),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.SupportAgent, contentDescription = "Call via Shiv AI", tint = IOS_BLUE, modifier = Modifier.size(19.dp))
                        }
                    }
                    Surface(
                        onClick = onCall,
                        shape = CircleShape,
                        color = IOS_GREEN.copy(alpha = 0.14f),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Call, contentDescription = "Call", tint = IOS_GREEN, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CrispContactRow(
    contact: DialerContact,
    onOpenHistoryPage: () -> Unit,
    onCall: () -> Unit,
    onCallViaShiv: () -> Unit
) {
    val accent = AVATAR_ACCENTS[kotlin.math.abs(contact.name.hashCode()) % AVATAR_ACCENTS.size]
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = SURFACE_ELEVATED,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.5.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable { onOpenHistoryPage() }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    contact.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = accent
                )
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text(contact.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(contact.phoneNumber, fontSize = 13.sp, color = TEXT_SECONDARY, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    onClick = onCallViaShiv,
                    shape = CircleShape,
                    color = IOS_BLUE.copy(alpha = 0.14f),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.SupportAgent, contentDescription = "Call via Shiv AI", tint = IOS_BLUE, modifier = Modifier.size(19.dp))
                    }
                }
                Surface(
                    onClick = onCall,
                    shape = CircleShape,
                    color = IOS_GREEN.copy(alpha = 0.14f),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Call, contentDescription = "Call", tint = IOS_GREEN, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CrispIphoneKeypadSheet(
    dialInput: String,
    simLabel: String?,
    onCycleSim: () -> Unit,
    onTapKey: (String) -> Unit,
    onLongZero: () -> Unit,
    onBackspace: () -> Unit,
    onClearAll: () -> Unit,
    onAddContact: () -> Unit,
    onCall: () -> Unit,
    onCallViaShiv: () -> Unit,
    onCollapse: () -> Unit
) {
    var dragAccumulated by remember { mutableStateOf(0f) }
    Surface(
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = Color(0xFF0E131E),
        border = BorderStroke(0.8.dp, SUBTLE_BORDER),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Drag Handle + Swipe-down-to-hide zone (Google Phone sheet gesture)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { dragAccumulated = 0f },
                            onVerticalDrag = { _, dragAmount ->
                                dragAccumulated += dragAmount
                                if (dragAccumulated > 72f) {
                                    dragAccumulated = -9999f
                                    onCollapse()
                                }
                            }
                        )
                    },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp, bottom = 6.dp)
                        .width(40.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color(0x40CBD5E1))
                )
                // Google Dialer Number Row: [Add Contact / SIM]   [Typed Digits]   [Backspace ⌫]
                Row(
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (dialInput.isNotBlank()) {
                        IconButton(onClick = onAddContact, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Filled.PersonAdd, contentDescription = "Add Contact", tint = IOS_BLUE, modifier = Modifier.size(21.dp))
                        }
                    } else if (simLabel != null) {
                        Surface(onClick = onCycleSim, shape = CircleShape, color = Color(0xFF1A2538)) {
                            Text(simLabel, style = MaterialTheme.typography.labelSmall, color = IOS_BLUE, modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp))
                        }
                    } else {
                        Spacer(Modifier.size(40.dp))
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            text = dialInput.ifBlank { " " },
                            style = TextStyle(
                                fontSize = if (dialInput.length > 13) 26.sp else 33.sp,
                                fontWeight = FontWeight.Normal,
                                color = Color.White,
                                letterSpacing = 1.2.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                    Box(modifier = Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                        if (dialInput.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .combinedClickable(onClick = onBackspace, onLongClick = onClearAll),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = "Delete", tint = Color(0xFFCBD5E1), modifier = Modifier.size(21.dp))
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // Clean iOS Dark Circular Keypad Keys (Crisp matte glass — zero muddy gradient glare!)
            val rows = listOf(
                listOf("1" to "", "2" to "ABC", "3" to "DEF"),
                listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
                listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
                listOf("*" to "", "0" to "+", "#" to "")
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                rows.forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        row.forEach { (digit, sub) ->
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .background(KEY_SURFACE)
                                    .border(0.7.dp, Color(0x1CFFFFFF), CircleShape)
                                    .combinedClickable(
                                        onClick = { onTapKey(digit) },
                                        onLongClick = { if (digit == "0") onLongZero() else onTapKey(digit) }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = digit,
                                        fontSize = if (digit == "*" || digit == "#") 26.sp else 30.sp,
                                        fontWeight = FontWeight.Normal,
                                        color = Color.White
                                    )
                                    if (sub.isNotEmpty()) {
                                        Text(
                                            text = sub,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = 1.6.sp,
                                            color = Color(0xFF94A3B8)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Google-Dialer Thumb Row: [Shiv AI Pill]   (Green Call FAB)   [Hide Keypad ⌄]
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Surface(
                    onClick = onCallViaShiv,
                    shape = CircleShape,
                    color = Color(0xFF172235),
                    border = BorderStroke(1.dp, IOS_BLUE.copy(alpha = 0.55f)),
                    modifier = Modifier.height(48.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = IOS_BLUE, modifier = Modifier.size(16.dp))
                        Text("Shiv AI", color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                    }
                }

                Box(
                    modifier = Modifier
                        .size(70.dp)
                        .clip(CircleShape)
                        .background(IOS_GREEN)
                        .clickable { onCall() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Call, contentDescription = "Call", tint = Color.White, modifier = Modifier.size(31.dp))
                }

                Surface(
                    onClick = onCollapse,
                    shape = CircleShape,
                    color = Color(0xFF182235),
                    border = BorderStroke(0.8.dp, SUBTLE_BORDER),
                    modifier = Modifier.height(48.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Hide Keypad", tint = Color(0xFFCBD5E1), modifier = Modifier.size(20.dp))
                        Text("Hide", color = Color(0xFFCBD5E1), fontWeight = FontWeight.Medium, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/**
 * Full-Screen Dedicated Contact History Page showing ALL previous call logs, AI call summaries
 * (with tap-to-play recording), WhatsApp auto-replies, and quick private notes!
 */
@Composable
private fun ContactHistoryFullPage(
    name: String,
    number: String,
    callSummaries: List<CallSummaryMeta>,
    waLogs: List<WhatsAppReplyLog>,
    recentLogs: List<RecentCallLogEntry>,
    onCall: () -> Unit,
    onCallViaShiv: () -> Unit,
    onEditBeforeCall: () -> Unit,
    onCopyNumber: () -> Unit,
    onDeleteSingleLog: (String) -> Unit,
    onClearContactHistory: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val accent = AVATAR_ACCENTS[kotlin.math.abs(name.hashCode()) % AVATAR_ACCENTS.size]
    val events = remember(name, number, callSummaries, waLogs, recentLogs) {
        T9DialerLogic.buildUnifiedTimeline(name, number, callSummaries, waLogs, recentLogs)
    }
    var noteDraft by remember { mutableStateOf("") }
    var menuExpanded by remember { mutableStateOf(false) }
    var confirmClearContact by remember { mutableStateOf(false) }
    var blockedState by remember(number) {
        mutableStateOf(
            CallHandoffController.isNumberExcluded(number) ||
                T9DialerLogic.isNumberBlockedOnDevice(context, number)
        )
    }
    val fmt = remember { SimpleDateFormat("dd MMM yyyy, h:mm a", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CANVAS_DARK)
    ) {
        // Top Header Bar with Google Phone actions (Edit before call, Copy, Clear history, Block)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text(
                "Contact History",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onEditBeforeCall) {
                Icon(Icons.Filled.Edit, contentDescription = "Edit number before call", tint = Color(0xFFCBD5E1))
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More options", tint = Color.White)
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text("Copy number") },
                        leadingIcon = { Icon(Icons.Outlined.ContentCopy, null, modifier = Modifier.size(18.dp)) },
                        onClick = { menuExpanded = false; onCopyNumber() }
                    )
                    DropdownMenuItem(
                        text = { Text("Add / edit in Contacts") },
                        leadingIcon = { Icon(Icons.Filled.PersonAdd, null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            runCatching {
                                context.startActivity(
                                    Intent(ContactsContract.Intents.SHOW_OR_CREATE_CONTACT, Uri.fromParts("tel", number, null))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(if (blockedState) "Unblock caller" else "Block & exclude caller") },
                        leadingIcon = { Icon(Icons.Filled.Block, null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            val next = !blockedState
                            if (next) {
                                CallHandoffController.addExcludedNumber(number, name)
                                T9DialerLogic.setNumberBlockedOnDevice(context, number, true)
                                Toast.makeText(context, "Blocked & excluded $name", Toast.LENGTH_SHORT).show()
                            } else {
                                CallHandoffController.removeExcludedNumber(number)
                                T9DialerLogic.setNumberBlockedOnDevice(context, number, false)
                                Toast.makeText(context, "Unblocked $name", Toast.LENGTH_SHORT).show()
                            }
                            blockedState = next
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Clear call history for $name") },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = IOS_RED, modifier = Modifier.size(18.dp)) },
                        onClick = { menuExpanded = false; confirmClearContact = true }
                    )
                }
            }
        }

        if (confirmClearContact) {
            AlertDialog(
                onDismissRequest = { confirmClearContact = false },
                title = { Text("Delete call logs for $name?") },
                text = { Text("This removes all device call logs matching $number.") },
                confirmButton = {
                    Button(onClick = { confirmClearContact = false; onClearContactHistory() }) { Text("Delete") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmClearContact = false }) { Text("Cancel") }
                }
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Contact Poster Header + Google Phone 4-Circle Tonal Action Bar
            item {
                var showNoteDialog by remember { mutableStateOf(false) }
                if (showNoteDialog) {
                    AlertDialog(
                        onDismissRequest = { showNoteDialog = false },
                        title = { Text("Add private note for $name") },
                        text = {
                            OutlinedTextField(
                                value = noteDraft,
                                onValueChange = { noteDraft = it },
                                label = { Text("Client / relationship note") },
                                minLines = 2,
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth()
                            )
                        },
                        confirmButton = {
                            Button(
                                enabled = noteDraft.isNotBlank(),
                                onClick = {
                                    val res = KnowledgeBaseStore.upsert(
                                        context = context,
                                        entry = KnowledgeEntry(
                                            title = "Contact: $name",
                                            content = noteDraft.trim(),
                                            type = KnowledgeEntryType.CONTACT_NOTE,
                                            scope = KnowledgeScope.OWNER_ONLY,
                                            tags = "$name, $number"
                                        )
                                    )
                                    if (res.isSuccess) {
                                        noteDraft = ""
                                        showNoteDialog = false
                                        Toast.makeText(context, "Saved note to Knowledge Base", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, res.exceptionOrNull()?.message ?: "Blocked", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) { Text("Save") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showNoteDialog = false }) { Text("Cancel") }
                        }
                    )
                }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(accent.copy(alpha = 0.22f))
                            .border(1.2.dp, accent.copy(alpha = 0.45f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            name.firstOrNull()?.uppercaseChar()?.toString() ?: "?",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = accent
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(name, fontSize = 24.sp, color = Color.White, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    if (number.isNotBlank() && number != name) {
                        Spacer(Modifier.height(2.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onCopyNumber() }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(number, fontSize = 14.sp, color = TEXT_SECONDARY)
                            Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy number", tint = TEXT_SECONDARY, modifier = Modifier.size(14.dp))
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    // 4 Uniform Google Phone Circular Action Buttons (zero mismatched pills!)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        HistoryCircleAction(Icons.Filled.Call, "Call", IOS_GREEN, onCall)
                        HistoryCircleAction(Icons.Filled.SupportAgent, "Shiv AI", IOS_BLUE, onCallViaShiv)
                        HistoryCircleAction(Icons.Outlined.Forum, "WhatsApp", Color(0xFF2DD4BF)) {
                            com.nik.voiceassistant.service.WhatsAppLauncher.openChat(context, number)
                        }
                        HistoryCircleAction(Icons.Filled.Edit, "Note", Color(0xFFA78BFA)) { showNoteDialog = true }
                    }
                }
            }

            item {
                Text(
                    text = "Call & AI History (${events.size})",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TEXT_SECONDARY,
                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                )
            }

            if (events.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = SURFACE_ELEVATED,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "No previous calls or WhatsApp auto-replies with $name.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TEXT_SECONDARY,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(events) { ev ->
                    when (ev) {
                        is TimelineEvent.CallSummaryEvent -> {
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = Color(0xFF162238),
                                border = BorderStroke(0.8.dp, IOS_BLUE.copy(alpha = 0.38f)),
                                modifier = Modifier.fillMaxWidth().clickable {
                                    context.startActivity(
                                        Intent(context, PostCallSummaryActivity::class.java)
                                            .putExtra(PostCallSummaryActivity.EXTRA_SUMMARY_ID, ev.meta.id)
                                    )
                                }
                            ) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Icon(Icons.Filled.AutoAwesome, null, tint = IOS_BLUE, modifier = Modifier.size(15.dp))
                                            Text("Shiv AI • ${ev.meta.category}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF93C5FD))
                                        }
                                        if (ev.meta.hasRecording) Badge("Audio")
                                    }
                                    Text(fmt.format(Date(ev.timestampMs)), fontSize = 12.sp, color = TEXT_SECONDARY)
                                    Text(
                                        text = ev.meta.summarySnippet.ifBlank { "Tap to view full call transcript & audio recording" },
                                        fontSize = 14.sp,
                                        lineHeight = 19.sp,
                                        color = Color(0xFFF8FAFC),
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        is TimelineEvent.WhatsAppEvent -> {
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = SURFACE_ELEVATED,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("WhatsApp (${ev.log.status}) • ${fmt.format(Date(ev.timestampMs))}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = IOS_GREEN)
                                    Text("In: ${ev.log.incomingPreview}", fontSize = 13.sp, color = TEXT_SECONDARY, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("Out: ${ev.log.replyPreview}", fontSize = 14.sp, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        is TimelineEvent.PhoneLogEvent -> {
                            val (icon, tint, label) = when (ev.log.type) {
                                CallLog.Calls.OUTGOING_TYPE -> Triple(Icons.AutoMirrored.Filled.CallMade, IOS_BLUE, "Outgoing Call")
                                CallLog.Calls.MISSED_TYPE -> Triple(Icons.AutoMirrored.Filled.CallMissed, IOS_RED, "Missed Call")
                                CallLog.Calls.REJECTED_TYPE -> Triple(Icons.Filled.Block, Color(0xFFFBBF24), "Rejected Call")
                                CallLog.Calls.BLOCKED_TYPE -> Triple(Icons.Filled.Block, IOS_RED, "Blocked Call")
                                else -> Triple(Icons.AutoMirrored.Filled.CallReceived, IOS_GREEN, "Incoming Call")
                            }
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = SURFACE_ELEVATED,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 11.dp, bottom = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(icon, null, Modifier.size(18.dp), tint = tint)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White)
                                        Text(
                                            "${fmt.format(Date(ev.timestampMs))} • ${T9DialerLogic.formatDurationShort(ev.log.durationSec)}",
                                            fontSize = 12.5.sp,
                                            color = TEXT_SECONDARY
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDeleteSingleLog(ev.log.id) },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete call entry", tint = TEXT_SECONDARY, modifier = Modifier.size(19.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryCircleAction(
    icon: ImageVector,
    label: String,
    accent: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(50.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.16f))
                .border(0.9.dp, accent.copy(alpha = 0.4f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = label, tint = accent, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White)
    }
}

@Composable
private fun PendingDraftsBanner(
    drafts: List<WhatsAppAutoReplyEngine.PendingDraft>,
    onEdit: (WhatsAppAutoReplyEngine.PendingDraft) -> Unit,
    onSend: (WhatsAppAutoReplyEngine.PendingDraft) -> Unit,
    onDiscard: (WhatsAppAutoReplyEngine.PendingDraft) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.large,
        color = scheme.tertiaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, scheme.tertiary.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(Spacing.s + 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${drafts.size} WhatsApp Draft(s) waiting", style = MaterialTheme.typography.labelLarge, color = scheme.tertiary)
            drafts.take(3).forEach { draft ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(draft.chatTitle, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(draft.replyText, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { onEdit(draft) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.Edit, contentDescription = "Edit", modifier = Modifier.size(17.dp))
                    }
                    FilledTonalButton(onClick = { onSend(draft) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                        Text("Send", style = MaterialTheme.typography.labelSmall)
                    }
                    IconButton(onClick = { onDiscard(draft) }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Discard", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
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
            FilledTonalButton(onClick = onPostNotif) { Text("Send Digest") }
        }
        if (!isDefaultDialer) {
            Spacer(Modifier.height(Spacing.xs))
            TextButton(onClick = onOpenSettings) {
                Text("Set Shiv Phone as Default Dialer in Settings ->")
            }
        }
    }
}

@Composable
private fun EmptyDialerState(title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8), textAlign = TextAlign.Center)
    }
}
