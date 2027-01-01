package com.nik.voiceassistant.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nik.voiceassistant.MainActivity
import com.nik.voiceassistant.R
import com.nik.voiceassistant.VoiceSession
import com.nik.voiceassistant.data.call.CallSummaryRecord
import com.nik.voiceassistant.shizuku.ShizukuCallBridge
import com.nik.voiceassistant.ui.PostCallSummaryActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates the "Send to Shiv" call handoff lifecycle:
 * - Watches incoming/outgoing phone calls (RINGING / OFFHOOK / IDLE)
 * - Offers a floating "Send to Shiv" pill + notification actions
 * - Supports Away Mode (auto-answer ringing calls after N seconds)
 * - Supports Live Watch, Take Over, Resume, Whisper, and End Call
 * - Records call audio locally, generates AI Post-Call Summary (category, tags, action items),
 *   and opens PostCallSummaryActivity when a Shiv-handled call ends
 */
object CallHandoffController {
    private const val TAG = "CallHandoffCtrl"
    private const val PREFS_NAME = "voice_assistant_settings"
    private const val PREF_AWAY_MODE = "call_away_mode"
    private const val PREF_AUTO_ANSWER_SEC = "call_auto_answer_sec"
    private const val PREF_CALL_GREETING = "call_greeting_note"
    private const val PREF_OWNER_NAME = "call_owner_name"
    private const val PREF_MUTE_USER_MIC = "call_mute_user_mic"
    private const val PREF_SILENT_CALLER_VOL = "call_silent_caller_volume"
    private const val PREF_CALL_INITIAL_LANG = "call_initial_language"
    private const val PREF_CALL_AUTO_MATCH_LANG = "call_auto_match_language"
    private const val PREF_WAIT_FOR_HELLO = "call_wait_for_hello"
    private const val PREF_NEVER_SHARE_NUMBER = "call_never_share_number"
    private const val PREF_BLOCK_SENSITIVE_CALLS = "call_block_sensitive_calls"
    private const val PREF_AUTO_DISCONNECT = "call_auto_disconnect"
    private const val PREF_MAX_DURATION_MIN = "call_max_duration_min"
    private const val PREF_EXCLUDED_NUMBERS = "call_excluded_numbers"
    private const val PREF_EXCLUDED_LABELS = "call_excluded_labels"
    private const val PREF_RECORDING_RETENTION_DAYS = "call_recording_retention_days"
    private const val DEFAULT_OWNER_NAME = "Nikhil"

    private const val CHANNEL_CALL_HANDOFF = "call_handoff_channel"
    private const val NOTIF_CALL_ACTIVE = 4301
    private const val NOTIF_CALL_SUMMARY = 4302

    const val ACTION_SEND_TO_SHIV = "com.nik.voiceassistant.call.SEND_TO_SHIV"
    const val ACTION_TAKE_OVER = "com.nik.voiceassistant.call.TAKE_OVER"
    const val ACTION_RESUME_SHIV = "com.nik.voiceassistant.call.RESUME_SHIV"
    const val ACTION_END_CALL = "com.nik.voiceassistant.call.END_CALL"

    enum class Phase {
        IDLE,
        RINGING,
        USER_CALL,
        SHIV_ACTIVE,
        SHIV_PAUSED
    }

    enum class CallLanguage(val key: String, val label: String) {
        ENGLISH("english", "English"),
        HINDI("hindi", "Hindi"),
        HINGLISH("hinglish", "Hinglish");

        companion object {
            fun fromKey(key: String?): CallLanguage =
                entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: ENGLISH
        }
    }

    data class HandoffState(
        val phase: Phase = Phase.IDLE,
        val callerNumber: String? = null,
        val callerName: String? = null,
        val isIncoming: Boolean = false,
        val isVoipCall: Boolean = false,
        val callStartedAtMs: Long = 0L,
        val autoAnswerRemainingSec: Int = 0,
        val muteUserMic: Boolean = true,
        val silentCallerVolume: Boolean = true,
        val callerVolumeMutedNow: Boolean = false,
        val activeRuleTitle: String = "",
        val awayMode: Boolean = false,
        val autoAnswerDelaySec: Int = 12,
        val ownerName: String = DEFAULT_OWNER_NAME,
        val initialLanguage: CallLanguage = CallLanguage.ENGLISH,
        val autoMatchLanguage: Boolean = true,
        val waitForCallerHello: Boolean = true,
        val neverShareNumber: Boolean = true,
        val blockSensitiveCalls: Boolean = true,
        val autoDisconnect: Boolean = true,
        val maxCallDurationMin: Int = 5,
        val excludedNumbers: Set<String> = emptySet(),
        val excludedLabels: Map<String, String> = emptyMap(),
        val recordingRetentionDays: Int = 30,
        val sensitiveWarning: String = "",
        val statusNote: String = ""
    ) {
        val callerLabel: String
            get() = when {
                !callerName.isNullOrBlank() -> callerName
                !callerNumber.isNullOrBlank() -> callerNumber
                isIncoming -> "Incoming call"
                else -> "Active call"
            }

        val inCall: Boolean get() = phase != Phase.IDLE
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(HandoffState())
    val state: StateFlow<HandoffState> = _state.asStateFlow()

    private val _fullScreenVisible = MutableStateFlow(false)
    val fullScreenVisible: StateFlow<Boolean> = _fullScreenVisible.asStateFlow()

    fun setFullScreenVisible(visible: Boolean) {
        _fullScreenVisible.value = visible
    }

    @Volatile private var appContext: Context? = null
    @Volatile private var initialized = false
    @Volatile private var shivHandledThisCall = false
    @Volatile private var answeringNow = false
    @Volatile private var pendingOutgoingAiCall: OutgoingAiCallLogic.PendingCall? = null
    @Volatile private var voipAnswerIntent: PendingIntent? = null
    @Volatile private var voipEndIntent: PendingIntent? = null
    @Volatile private var voipPackage: String? = null
    @Volatile private var activeMatchedRule: com.nik.voiceassistant.data.call.IncomingCallRule? = null
    @Volatile private var pendingPostAttachWhisper: String? = null
    private var autoAnswerJob: Job? = null

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (initialized) return
        initialized = true
        createNotificationChannel(app)
        com.nik.voiceassistant.telecom.CallNotificationHelper.init(app)
        ShizukuCallBridge.init(app)
        com.nik.voiceassistant.data.call.CallAutomationStore.ensureLoaded(app)
        CallAutomationScheduler.rescheduleAll(app)

        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _state.value = _state.value.copy(
            awayMode = prefs.getBoolean(PREF_AWAY_MODE, false),
            autoAnswerDelaySec = prefs.getInt(PREF_AUTO_ANSWER_SEC, 12).coerceIn(3, 45),
            muteUserMic = prefs.getBoolean(PREF_MUTE_USER_MIC, true),
            silentCallerVolume = prefs.getBoolean(PREF_SILENT_CALLER_VOL, true),
            ownerName = prefs.getString(PREF_OWNER_NAME, DEFAULT_OWNER_NAME)?.ifBlank { DEFAULT_OWNER_NAME } ?: DEFAULT_OWNER_NAME,
            initialLanguage = CallLanguage.fromKey(prefs.getString(PREF_CALL_INITIAL_LANG, CallLanguage.ENGLISH.key)),
            autoMatchLanguage = prefs.getBoolean(PREF_CALL_AUTO_MATCH_LANG, true),
            waitForCallerHello = prefs.getBoolean(PREF_WAIT_FOR_HELLO, true),
            neverShareNumber = prefs.getBoolean(PREF_NEVER_SHARE_NUMBER, true),
            blockSensitiveCalls = prefs.getBoolean(PREF_BLOCK_SENSITIVE_CALLS, true),
            autoDisconnect = prefs.getBoolean(PREF_AUTO_DISCONNECT, true),
            maxCallDurationMin = prefs.getInt(PREF_MAX_DURATION_MIN, 5).coerceIn(1, 30),
            excludedNumbers = prefs.getStringSet(PREF_EXCLUDED_NUMBERS, emptySet())?.toSet() ?: emptySet(),
            excludedLabels = loadExcludedLabels(prefs),
            recordingRetentionDays = prefs.getInt(PREF_RECORDING_RETENTION_DAYS, 30).coerceAtLeast(0)
        )

        val retention = _state.value.recordingRetentionDays
        if (retention > 0) {
            scope.launch(Dispatchers.IO) {
                com.nik.voiceassistant.data.call.CallSummaryStore.pruneOlderThan(app, retention)
            }
        }

        CallTriggerMonitor.onCallStateChanged = { callState, number, contactName ->
            onTelephonyStateChanged(app, callState, number, contactName)
        }
        CallTriggerMonitor.start(app)
        Log.i(TAG, "CallHandoffController initialized (awayMode=${_state.value.awayMode})")
    }

    fun setAwayMode(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_AWAY_MODE, enabled).apply()
        _state.value = _state.value.copy(awayMode = enabled)
        if (!enabled) cancelAutoAnswer()
    }

    fun setAutoAnswerDelaySec(seconds: Int) {
        val ctx = appContext ?: return
        val clamped = seconds.coerceIn(3, 45)
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(PREF_AUTO_ANSWER_SEC, clamped).apply()
        _state.value = _state.value.copy(autoAnswerDelaySec = clamped)
    }

    fun setCallGreetingNote(note: String) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(PREF_CALL_GREETING, note.trim()).apply()
    }

    fun getCallGreetingNote(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PREF_CALL_GREETING, "").orEmpty()
    }

    fun setOwnerName(name: String) {
        val ctx = appContext ?: return
        val clean = name.trim().take(32)
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(PREF_OWNER_NAME, clean).apply()
        _state.value = _state.value.copy(ownerName = clean.ifBlank { DEFAULT_OWNER_NAME })
    }

    fun getOwnerName(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(PREF_OWNER_NAME, DEFAULT_OWNER_NAME)?.ifBlank { DEFAULT_OWNER_NAME } ?: DEFAULT_OWNER_NAME
    }

    fun setMuteUserMic(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_MUTE_USER_MIC, enabled).apply()
        _state.value = _state.value.copy(muteUserMic = enabled)
        if (_state.value.phase == Phase.SHIV_ACTIVE) {
            // Explicit user toggle during active call MUST always apply immediately
            VoiceSession.get(ctx).setCallUserMicMuted(enabled, forceApply = true)
        }
    }

    fun toggleMuteUserMic() = setMuteUserMic(!_state.value.muteUserMic)

    fun setSilentCallerVolume(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_SILENT_CALLER_VOL, enabled).apply()
        _state.value = _state.value.copy(silentCallerVolume = enabled)
        if (_state.value.phase == Phase.SHIV_ACTIVE) {
            VoiceSession.get(ctx).setCallCallerVolumeSilent(enabled)
            _state.value = _state.value.copy(callerVolumeMutedNow = enabled)
        }
    }

    fun toggleSilentCallerVolumeNow() {
        val ctx = appContext ?: return
        if (_state.value.phase != Phase.SHIV_ACTIVE) return
        val next = !_state.value.callerVolumeMutedNow
        VoiceSession.get(ctx).setCallCallerVolumeSilent(next)
        _state.value = _state.value.copy(callerVolumeMutedNow = next)
    }

    fun setCallerVolumeMutedNow(muted: Boolean) {
        _state.value = _state.value.copy(callerVolumeMutedNow = muted)
    }

    fun setInitialLanguage(language: CallLanguage) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(PREF_CALL_INITIAL_LANG, language.key).apply()
        _state.value = _state.value.copy(initialLanguage = language)
    }

    fun setAutoMatchLanguage(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_CALL_AUTO_MATCH_LANG, enabled).apply()
        _state.value = _state.value.copy(autoMatchLanguage = enabled)
    }

    fun setWaitForCallerHello(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_WAIT_FOR_HELLO, enabled).apply()
        _state.value = _state.value.copy(waitForCallerHello = enabled)
    }

    fun setNeverShareNumber(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_NEVER_SHARE_NUMBER, enabled).apply()
        _state.value = _state.value.copy(neverShareNumber = enabled)
    }

    fun setBlockSensitiveCalls(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_BLOCK_SENSITIVE_CALLS, enabled).apply()
        _state.value = _state.value.copy(blockSensitiveCalls = enabled)
    }

    fun setAutoDisconnect(enabled: Boolean) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_AUTO_DISCONNECT, enabled).apply()
        _state.value = _state.value.copy(autoDisconnect = enabled)
    }

    fun setMaxCallDurationMin(minutes: Int) {
        val ctx = appContext ?: return
        val clamped = minutes.coerceIn(1, 30)
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(PREF_MAX_DURATION_MIN, clamped).apply()
        _state.value = _state.value.copy(maxCallDurationMin = clamped)
    }

    fun normalizePhoneKey(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    fun isNumberExcluded(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val key = normalizePhoneKey(raw)
        if (key.isEmpty()) return false
        return _state.value.excludedNumbers.any { saved ->
            val savedKey = normalizePhoneKey(saved)
            savedKey.isNotEmpty() && (savedKey == key || key.endsWith(savedKey) || savedKey.endsWith(key))
        }
    }

    private fun loadExcludedLabels(prefs: android.content.SharedPreferences): Map<String, String> {
        val raw = prefs.getString(PREF_EXCLUDED_LABELS, null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = org.json.JSONObject(raw)
            buildMap {
                obj.keys().forEach { k ->
                    val v = obj.optString(k).trim()
                    if (v.isNotEmpty()) put(k, v)
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun saveExcludedLabels(prefs: android.content.SharedPreferences, labels: Map<String, String>) {
        val obj = org.json.JSONObject()
        labels.forEach { (k, v) -> obj.put(k, v) }
        prefs.edit().putString(PREF_EXCLUDED_LABELS, obj.toString()).apply()
    }

    fun getExcludedDisplayLabel(rawNumber: String): String {
        val key = normalizePhoneKey(rawNumber)
        return _state.value.excludedLabels[key]?.takeIf { it.isNotBlank() } ?: rawNumber
    }

    /** Replaces/updates excluded list from multi-select contacts (list of phoneNumber to displayName). */
    fun setExcludedContacts(entries: List<Pair<String, String>>) {
        val ctx = appContext ?: return
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val nums = mutableSetOf<String>()
        val labels = mutableMapOf<String, String>()
        for ((num, name) in entries) {
            val cleanNum = num.trim()
            val key = normalizePhoneKey(cleanNum)
            if (key.length < 3) continue
            if (nums.none { normalizePhoneKey(it) == key }) {
                nums.add(cleanNum)
            }
            if (name.isNotBlank()) {
                labels[key] = name.trim()
            }
        }
        prefs.edit().putStringSet(PREF_EXCLUDED_NUMBERS, nums).apply()
        saveExcludedLabels(prefs, labels)
        _state.value = _state.value.copy(excludedNumbers = nums, excludedLabels = labels)
    }

    fun addExcludedNumber(raw: String, label: String = ""): Boolean {
        val ctx = appContext ?: return false
        val cleaned = raw.trim()
        val key = normalizePhoneKey(cleaned)
        if (key.length < 3) return false
        val current = _state.value.excludedNumbers
        val nextNums = if (current.any { normalizePhoneKey(it) == key }) current else current + cleaned
        val nextLabels = if (label.isNotBlank()) {
            _state.value.excludedLabels + (key to label.trim())
        } else {
            _state.value.excludedLabels
        }
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putStringSet(PREF_EXCLUDED_NUMBERS, nextNums).apply()
        saveExcludedLabels(prefs, nextLabels)
        _state.value = _state.value.copy(excludedNumbers = nextNums, excludedLabels = nextLabels)
        return true
    }

    fun removeExcludedNumber(raw: String) {
        val ctx = appContext ?: return
        val targetKey = normalizePhoneKey(raw)
        val updated = _state.value.excludedNumbers.filterNot {
            it == raw || (targetKey.isNotEmpty() && normalizePhoneKey(it) == targetKey)
        }.toSet()
        val updatedLabels = _state.value.excludedLabels.filterKeys { it != targetKey }
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putStringSet(PREF_EXCLUDED_NUMBERS, updated).apply()
        saveExcludedLabels(prefs, updatedLabels)
        _state.value = _state.value.copy(excludedNumbers = updated, excludedLabels = updatedLabels)
    }

    fun setRecordingRetentionDays(days: Int) {
        val ctx = appContext ?: return
        val safe = days.coerceAtLeast(0)
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(PREF_RECORDING_RETENTION_DAYS, safe).apply()
        _state.value = _state.value.copy(recordingRetentionDays = safe)
        if (safe > 0) {
            scope.launch(Dispatchers.IO) {
                com.nik.voiceassistant.data.call.CallSummaryStore.pruneOlderThan(ctx, safe)
            }
        }
    }

    fun updateStatusNote(note: String) {
        val cur = _state.value
        if (!cur.inCall) return
        _state.value = cur.copy(statusNote = note)
        appContext?.let { updateNotification(it) }
    }

    fun reportSensitiveCallWarning(message: String) {
        val cur = _state.value
        if (!cur.inCall) return
        val nextPhase = if (cur.phase == Phase.SHIV_ACTIVE) Phase.SHIV_PAUSED else cur.phase
        _state.value = cur.copy(
            phase = nextPhase,
            sensitiveWarning = message,
            statusNote = "Sensitive call — Shiv paused"
        )
        appContext?.let { updateNotification(it) }
    }

    fun openLiveFullScreen(context: Context) {
        val usingNativeDialerScreen = !_state.value.isVoipCall &&
            com.nik.voiceassistant.telecom.InCallCoordinator.uiState.value.calls.isNotEmpty()
        if (usingNativeDialerScreen) {
            // Inline Shiv AI drawer lives directly inside ShivInCallActivity — never interrupt with a second page.
            com.nik.voiceassistant.telecom.InCallCoordinator.launchInCallScreen(context)
            return
        }
        runCatching {
            context.startActivity(
                Intent(context, PostCallSummaryActivity::class.java)
                    .putExtra(PostCallSummaryActivity.EXTRA_LIVE_MODE, true)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
            )
        }.onFailure { Log.w(TAG, "Failed to open live full-screen call view: ${it.message}") }
    }

    fun openSummary(context: Context, summaryId: String) {
        runCatching {
            context.startActivity(
                Intent(context, PostCallSummaryActivity::class.java)
                    .putExtra(PostCallSummaryActivity.EXTRA_SUMMARY_ID, summaryId)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
            )
        }.onFailure { Log.w(TAG, "Failed to open post-call summary: ${it.message}") }
    }

    fun handleNotificationAction(context: Context, action: String) {
        init(context)
        when (action) {
            ACTION_SEND_TO_SHIV -> sendToShiv()
            ACTION_TAKE_OVER -> takeOver()
            ACTION_RESUME_SHIV -> resumeShiv()
            ACTION_END_CALL -> endCall()
        }
    }

    private fun onTelephonyStateChanged(
        context: Context,
        callState: Int,
        number: String?,
        contactName: String?
    ) {
        when (callState) {
            TelephonyManager.CALL_STATE_RINGING -> {
                val cur = _state.value
                val alreadyRinging = cur.phase == Phase.RINGING
                if (!alreadyRinging) {
                    shivHandledThisCall = false
                    activeMatchedRule = null
                }
                val effectiveNumber = number ?: cur.callerNumber
                val nonNumericCandidate = contactName?.takeIf {
                    !com.nik.voiceassistant.data.dialer.T9DialerLogic.isNumericLabel(it, effectiveNumber)
                }
                val resolvedLive = nonNumericCandidate
                    ?: effectiveNumber?.let { com.nik.voiceassistant.data.dialer.T9DialerLogic.resolveContactName(context, it) }
                val effectiveName = resolvedLive ?: cur.callerName?.takeIf {
                    !com.nik.voiceassistant.data.dialer.T9DialerLogic.isNumericLabel(it, effectiveNumber)
                }
                val excluded = isNumberExcluded(effectiveNumber)
                val matchedRule = if (!excluded) {
                    com.nik.voiceassistant.data.call.CallAutomationStore.findMatchingIncomingRule(
                        context,
                        effectiveNumber,
                        effectiveName
                    )
                } else null
                activeMatchedRule = matchedRule
                val shouldAutoAnswer = com.nik.voiceassistant.data.call.CallAutomationLogic.shouldAutoAnswerIncoming(
                    excluded = excluded,
                    awayMode = cur.awayMode,
                    matchedRule = matchedRule
                )
                val delaySec = (matchedRule?.autoAnswerDelaySec ?: cur.autoAnswerDelaySec).coerceIn(3, 45)
                _state.value = cur.copy(
                    phase = Phase.RINGING,
                    callerNumber = effectiveNumber,
                    callerName = effectiveName,
                    isIncoming = true,
                    statusNote = when {
                        excluded -> "Excluded from AI"
                        matchedRule != null && matchedRule.autoAnswer ->
                            "Rule: ${matchedRule.title} (${delaySec}s)"
                        matchedRule != null -> "Rule ready: ${matchedRule.title}"
                        alreadyRinging -> cur.statusNote
                        cur.awayMode -> "Auto-answer in ${delaySec}s"
                        else -> "Tap Send to Shiv"
                    }
                )
                Log.i(
                    TAG,
                    "CALL_STATE_RINGING (${_state.value.callerLabel}, away=${cur.awayMode}, excluded=$excluded, rule=${matchedRule?.title}, repeat=$alreadyRinging)"
                )
                updateNotification(context)
                if (excluded || !shouldAutoAnswer) {
                    cancelAutoAnswer()
                } else if (autoAnswerJob == null) {
                    startAutoAnswerCountdown(delaySec, ruleTitle = matchedRule?.title)
                }
            }

            TelephonyManager.CALL_STATE_OFFHOOK -> {
                cancelAutoAnswer()
                val cur = _state.value
                val amMode = runCatching { context.getSystemService(android.media.AudioManager::class.java)?.mode }.getOrNull() ?: 0
                val detectedVoip = com.nik.voiceassistant.data.call.CallAutomationLogic.shouldTreatCallAsVoip(
                    hasExplicitVoipNotification = cur.isVoipCall && voipPackage != null,
                    telephonyCallState = TelephonyManager.CALL_STATE_OFFHOOK,
                    audioMode = amMode
                )
                val pendingOut = pendingOutgoingAiCall?.takeIf {
                    if (!OutgoingAiCallLogic.isPendingValid(it, System.currentTimeMillis())) return@takeIf false
                    val dialedDigits = number.orEmpty().filter { c -> c.isDigit() }
                    val targetDigits = it.number.filter { c -> c.isDigit() }
                    // Only attach to the EXACT scheduled outgoing number if Android reports a number
                    dialedDigits.isEmpty() || targetDigits.isEmpty() ||
                        dialedDigits.takeLast(7) == targetDigits.takeLast(7)
                }
                if (pendingOut != null && cur.phase != Phase.SHIV_ACTIVE) {
                    pendingOutgoingAiCall = null
                    shivHandledThisCall = true
                    val lang = CallLanguage.fromKey(pendingOut.languageKey)
                    _state.value = cur.copy(
                        phase = Phase.SHIV_ACTIVE,
                        callerNumber = number ?: cur.callerNumber ?: pendingOut.number,
                        callerName = contactName ?: cur.callerName ?: pendingOut.contactLabel,
                        isIncoming = false,
                        isVoipCall = detectedVoip,
                        callStartedAtMs = System.currentTimeMillis(),
                        autoAnswerRemainingSec = 0,
                        statusNote = "Connecting Shiv (outgoing AI call)…"
                    )
                    updateNotification(context)
                    Log.i(TAG, "CALL_STATE_OFFHOOK -> auto-attaching Shiv to outgoing AI call (${pendingOut.contactLabel})")
                    scope.launch {
                        val session = VoiceSession.get(context)
                        ShizukuCallBridge.ensureBound(2500L)
                        delay(700L)
                        if (_state.value.phase != Phase.SHIV_ACTIVE) return@launch
                        session.setCallLocalMonitor(false)
                        openLiveFullScreen(context)
                        session.startCallHandoffSession(
                            callerLabel = _state.value.callerLabel,
                            callerNumber = _state.value.callerNumber,
                            isIncoming = false,
                            ownerName = getOwnerName(context),
                            ownerNote = pendingOut.purpose,
                            muteUserMic = pendingOut.muteUserMic,
                            initialLanguage = lang,
                            autoMatchLanguage = _state.value.autoMatchLanguage,
                            waitForCallerHello = true,
                            neverShareNumber = _state.value.neverShareNumber,
                            blockSensitiveCalls = _state.value.blockSensitiveCalls,
                            autoDisconnect = _state.value.autoDisconnect,
                            maxCallDurationMin = _state.value.maxCallDurationMin,
                            isVoipCall = _state.value.isVoipCall,
                            outgoingPurpose = pendingOut.purpose
                        )
                        _state.value = _state.value.copy(statusNote = "Shiv is talking (outgoing)")
                        updateNotification(context)
                    }
                    return
                }
                val nextPhase = when {
                    answeringNow || cur.phase == Phase.SHIV_ACTIVE -> Phase.SHIV_ACTIVE
                    cur.phase == Phase.SHIV_PAUSED -> Phase.SHIV_PAUSED
                    else -> Phase.USER_CALL
                }
                val offhookNumber = number ?: cur.callerNumber
                val offhookContact = contactName?.takeIf {
                    !com.nik.voiceassistant.data.dialer.T9DialerLogic.isNumericLabel(it, offhookNumber)
                } ?: offhookNumber?.let { com.nik.voiceassistant.data.dialer.T9DialerLogic.resolveContactName(context, it) }
                val resolvedOffhookName = offhookContact ?: cur.callerName?.takeIf {
                    !com.nik.voiceassistant.data.dialer.T9DialerLogic.isNumericLabel(it, offhookNumber)
                }
                _state.value = cur.copy(
                    phase = nextPhase,
                    callerNumber = offhookNumber,
                    callerName = resolvedOffhookName,
                    isVoipCall = detectedVoip,
                    autoAnswerRemainingSec = 0,
                    statusNote = if (nextPhase == Phase.SHIV_ACTIVE) "Shiv is handling the call" else "Ready to send to Shiv"
                )
                Log.i(TAG, "CALL_STATE_OFFHOOK -> $nextPhase (voip=$detectedVoip, amMode=$amMode)")
                updateNotification(context)
            }

            TelephonyManager.CALL_STATE_IDLE -> {
                val prev = _state.value
                // Never let cellular CALL_STATE_IDLE wipe an active or ringing WhatsApp VoIP call!
                if (prev.isVoipCall && prev.phase != Phase.IDLE) {
                    Log.i(TAG, "Ignoring cellular CALL_STATE_IDLE while VoIP call is active (phase=${prev.phase})")
                    return
                }
                cancelAutoAnswer()
                pendingOutgoingAiCall = null
                answeringNow = false
                val wasShiv = shivHandledThisCall || prev.phase == Phase.SHIV_ACTIVE || prev.phase == Phase.SHIV_PAUSED
                val session = VoiceSession.get(context)
                if (wasShiv) {
                    val record = session.finishCallHandoffAndSummarize(
                        callerLabel = prev.callerLabel,
                        callerNumber = prev.callerNumber,
                        isIncoming = prev.isIncoming,
                        onSummaryReady = { updated ->
                            postSummaryNotification(context, updated)
                        }
                    )
                    postSummaryNotification(context, record)
                    openSummary(context, record.id)
                }
                shivHandledThisCall = false
                activeMatchedRule = null
                pendingPostAttachWhisper = null
                voipPackage = null
                voipAnswerIntent = null
                voipEndIntent = null
                _state.value = prev.copy(
                    phase = Phase.IDLE,
                    callerNumber = null,
                    callerName = null,
                    isIncoming = false,
                    isVoipCall = false,
                    callerVolumeMutedNow = false,
                    activeRuleTitle = "",
                    callStartedAtMs = 0L,
                    autoAnswerRemainingSec = 0,
                    sensitiveWarning = "",
                    statusNote = ""
                )
                cancelCallNotification(context)
                Log.i(TAG, "CALL_STATE_IDLE (wasShiv=$wasShiv)")
            }
        }
    }

    private fun startAutoAnswerCountdown(
        delaySec: Int = _state.value.autoAnswerDelaySec,
        ruleTitle: String? = null
    ) {
        cancelAutoAnswer()
        val total = delaySec.coerceIn(3, 45)
        autoAnswerJob = scope.launch {
            for (rem in total downTo 1) {
                if (!isActive || _state.value.phase != Phase.RINGING) return@launch
                if (ruleTitle == null && !_state.value.awayMode && activeMatchedRule?.autoAnswer != true) return@launch
                _state.value = _state.value.copy(
                    autoAnswerRemainingSec = rem,
                    statusNote = if (!ruleTitle.isNullOrBlank()) "$ruleTitle • ${rem}s" else "Shiv answers in ${rem}s"
                )
                delay(1000L)
            }
            if (_state.value.phase == Phase.RINGING && (_state.value.awayMode || activeMatchedRule?.autoAnswer == true)) {
                Log.i(TAG, "Auto-answer countdown reached 0 (rule=$ruleTitle) — sending ringing call to Shiv")
                sendToShiv()
            }
        }
    }

    private fun cancelAutoAnswer() {
        autoAnswerJob?.cancel()
        autoAnswerJob = null
    }

    fun onVoipCallNotification(
        context: Context,
        pkg: String,
        callerLabel: String,
        isIncoming: Boolean,
        answerIntent: PendingIntent?,
        endIntent: PendingIntent?
    ) {
        init(context)
        val cur = _state.value
        // Don't interrupt an active cellular call with a VoIP notification
        if (cur.inCall && !cur.isVoipCall) return

        voipPackage = pkg
        if (answerIntent != null) voipAnswerIntent = answerIntent
        if (endIntent != null) voipEndIntent = endIntent

        val appTag = if (pkg == "com.whatsapp.w4b") "WA Business" else "WhatsApp"
        val displayCaller = if (callerLabel.contains("WhatsApp", ignoreCase = true)) callerLabel else "$callerLabel ($appTag)"

        if (isIncoming && cur.phase != Phase.SHIV_ACTIVE && cur.phase != Phase.SHIV_PAUSED) {
            val alreadyRinging = cur.phase == Phase.RINGING && cur.isVoipCall
            if (!alreadyRinging) shivHandledThisCall = false
            val matchedRule = com.nik.voiceassistant.data.call.CallAutomationStore.findMatchingIncomingRule(
                context,
                null,
                displayCaller
            )
            activeMatchedRule = matchedRule
            val shouldAutoAnswer = com.nik.voiceassistant.data.call.CallAutomationLogic.shouldAutoAnswerIncoming(
                excluded = false,
                awayMode = cur.awayMode,
                matchedRule = matchedRule
            )
            val delaySec = (matchedRule?.autoAnswerDelaySec ?: cur.autoAnswerDelaySec).coerceIn(3, 45)
            _state.value = cur.copy(
                phase = Phase.RINGING,
                callerName = displayCaller,
                callerNumber = null,
                isIncoming = true,
                isVoipCall = true,
                statusNote = when {
                    matchedRule != null && matchedRule.autoAnswer -> "Rule: ${matchedRule.title} (${delaySec}s)"
                    matchedRule != null -> "Rule ready: ${matchedRule.title}"
                    cur.awayMode && !alreadyRinging -> "Auto-answer in ${delaySec}s"
                    else -> "Tap Send to Shiv"
                }
            )
            Log.i(TAG, "VoIP RINGING: $displayCaller (away=${cur.awayMode}, rule=${matchedRule?.title}, repeat=$alreadyRinging, hasAnswerPi=${voipAnswerIntent != null})")
            updateNotification(context)
            if (shouldAutoAnswer && autoAnswerJob == null) startAutoAnswerCountdown(delaySec, matchedRule?.title)
        } else if (!isIncoming && cur.phase == Phase.IDLE) {
            shivHandledThisCall = false
            _state.value = cur.copy(
                phase = Phase.USER_CALL,
                callerName = displayCaller,
                callerNumber = null,
                isIncoming = false,
                isVoipCall = true,
                statusNote = "Ready to send to Shiv"
            )
            Log.i(TAG, "VoIP USER_CALL: $displayCaller")
        } else if (cur.isVoipCall && cur.callerName.isNullOrBlank()) {
            _state.value = cur.copy(callerName = displayCaller)
        }
    }

    fun onVoipCallEnded(context: Context, pkg: String) {
        init(context)
        val cur = _state.value
        if (!cur.isVoipCall || (voipPackage != null && voipPackage != pkg)) return
        cancelAutoAnswer()
        answeringNow = false
        val wasShiv = shivHandledThisCall || cur.phase == Phase.SHIV_ACTIVE || cur.phase == Phase.SHIV_PAUSED
        val session = VoiceSession.get(context)
        if (wasShiv) {
            val record = session.finishCallHandoffAndSummarize(
                callerLabel = cur.callerLabel,
                callerNumber = null,
                isIncoming = cur.isIncoming,
                onSummaryReady = { updated -> postSummaryNotification(context, updated) }
            )
            postSummaryNotification(context, record)
            openSummary(context, record.id)
        }
        shivHandledThisCall = false
        activeMatchedRule = null
        pendingPostAttachWhisper = null
        voipAnswerIntent = null
        voipEndIntent = null
        voipPackage = null
        _state.value = cur.copy(
            phase = Phase.IDLE,
            callerNumber = null,
            callerName = null,
            isIncoming = false,
            isVoipCall = false,
            callStartedAtMs = 0L,
            autoAnswerRemainingSec = 0,
            sensitiveWarning = "",
            statusNote = ""
        )
        Log.i(TAG, "VoIP CALL ENDED (wasShiv=$wasShiv)")
    }

    /**
     * Initiates an autonomous outgoing phone call where Shiv speaks with the recipient on the owner's
     * behalf once the call goes OFFHOOK. Keeps existing incoming/user call flows untouched.
     */
    fun startOutgoingAiCall(
        context: Context,
        number: String,
        contactLabel: String?,
        purpose: String,
        languageKey: String? = null,
        phoneAccountHandle: android.telecom.PhoneAccountHandle? = null
    ): com.nik.voiceassistant.tools.CallPlacer.Result {
        init(context)
        val cleanPurpose = OutgoingAiCallLogic.normalizePurpose(purpose)
        if (cleanPurpose.isEmpty()) {
            return com.nik.voiceassistant.tools.CallPlacer.Result(
                success = false,
                error = "Provide a clear purpose for the outgoing AI call."
            )
        }
        val lang = languageKey?.let { CallLanguage.fromKey(it) } ?: _state.value.initialLanguage
        val cleanNum = number.trim()
        val label = contactLabel?.trim()?.takeIf {
            !com.nik.voiceassistant.data.dialer.T9DialerLogic.isNumericLabel(it, cleanNum)
        } ?: com.nik.voiceassistant.data.dialer.T9DialerLogic.resolveContactName(context, cleanNum)
            ?: cleanNum
        pendingOutgoingAiCall = OutgoingAiCallLogic.PendingCall(
            number = number.trim(),
            contactLabel = label,
            purpose = cleanPurpose,
            languageKey = lang.key,
            muteUserMic = _state.value.muteUserMic,
            createdAtMs = System.currentTimeMillis()
        )
        _state.value = _state.value.copy(
            callerNumber = number.trim(),
            callerName = label,
            isIncoming = false
        )
        scope.launch(Dispatchers.IO) { ShizukuCallBridge.ensureBound(2000L) }
        val res = com.nik.voiceassistant.tools.CallPlacer.place(
            context,
            number,
            speaker = false,
            phoneAccountHandle = phoneAccountHandle
        )
        if (!res.success) {
            pendingOutgoingAiCall = null
        }
        return res
    }

    /**
     * Keeps active Telecom/InCallService caller number & saved contact name synced with
     * [CallHandoffController] so VoLTE/outgoing calls on API 31+ never display raw numbers or "Caller".
     */
    fun updateResolvedCallerIdentity(context: Context, number: String?, contactName: String?) {
        val cur = _state.value
        if (cur.phase == Phase.IDLE) return
        val nextNum = number?.trim()?.takeIf { it.isNotBlank() } ?: cur.callerNumber
        val nextName = contactName?.trim()?.takeIf {
            !com.nik.voiceassistant.data.dialer.T9DialerLogic.isNumericLabel(it, nextNum)
        } ?: cur.callerName
        if (nextNum == cur.callerNumber && nextName == cur.callerName) return
        _state.value = cur.copy(callerNumber = nextNum, callerName = nextName)
        updateNotification(context)
    }

    fun sendToShiv(context: Context) {
        init(context)
        sendToShiv()
    }

    /** Sends the ringing or active call straight to Shiv (answers first if ringing). */
    fun sendToShiv() {
        val ctx = appContext ?: return
        cancelAutoAnswer()
        val cur = _state.value
        if (cur.phase == Phase.SHIV_PAUSED) {
            resumeShiv()
            return
        }
        val session = VoiceSession.get(ctx)
        scope.launch {
            shivHandledThisCall = true
            val isVoip = cur.isVoipCall
            if (cur.phase == Phase.RINGING) {
                answeringNow = true
                _state.value = cur.copy(
                    phase = Phase.SHIV_ACTIVE,
                    autoAnswerRemainingSec = 0,
                    statusNote = "Answering for you…"
                )
                updateNotification(ctx)
                ShizukuCallBridge.ensureBound(2000L)
                val answered = if (isVoip) {
                    val piSent = sendBackgroundAllowedPendingIntent(ctx, voipAnswerIntent)
                    if (piSent) true else answerCallBestEffort(ctx)
                } else {
                    answerCallBestEffort(ctx)
                }
                Log.i(TAG, "sendToShiv answer (voip=$isVoip) -> $answered")
                // Give telephony / WhatsApp audio path a short window to enter IN_CALL / IN_COMMUNICATION
                delay(if (answered) 1200L else 600L)
            } else {
                _state.value = cur.copy(
                    phase = Phase.SHIV_ACTIVE,
                    autoAnswerRemainingSec = 0,
                    statusNote = "Connecting Shiv…"
                )
                updateNotification(ctx)
            }

            val matchedRule = activeMatchedRule ?: com.nik.voiceassistant.data.call.CallAutomationStore.findMatchingIncomingRule(
                ctx,
                _state.value.callerNumber,
                _state.value.callerName
            )
            val effectiveLanguage = matchedRule?.languageKey
                ?.takeIf { it.isNotBlank() }
                ?.let { CallLanguage.fromKey(it) }
                ?: _state.value.initialLanguage
            val customRuleClause = com.nik.voiceassistant.data.call.CallAutomationLogic.buildIncomingRulePromptClause(matchedRule)

            session.setCallLocalMonitor(false)
            // Always start every Shiv call with user's configured default mute & silent caller volume
            // so any temporary in-call change never leaks into subsequent calls.
            val defaultMuteMic = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_MUTE_USER_MIC, true)
            val defaultSilentVol = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_SILENT_CALLER_VOL, true)
            _state.value = _state.value.copy(
                callStartedAtMs = System.currentTimeMillis(),
                activeRuleTitle = matchedRule?.title.orEmpty(),
                muteUserMic = defaultMuteMic,
                silentCallerVolume = defaultSilentVol,
                callerVolumeMutedNow = defaultSilentVol
            )
            openLiveFullScreen(ctx)
            session.startCallHandoffSession(
                callerLabel = _state.value.callerLabel,
                callerNumber = _state.value.callerNumber,
                isIncoming = _state.value.isIncoming,
                ownerName = getOwnerName(ctx),
                ownerNote = getCallGreetingNote(ctx),
                muteUserMic = _state.value.muteUserMic,
                silentCallerVolume = _state.value.silentCallerVolume,
                initialLanguage = effectiveLanguage,
                autoMatchLanguage = _state.value.autoMatchLanguage,
                waitForCallerHello = _state.value.waitForCallerHello,
                neverShareNumber = _state.value.neverShareNumber,
                blockSensitiveCalls = _state.value.blockSensitiveCalls,
                autoDisconnect = _state.value.autoDisconnect,
                maxCallDurationMin = _state.value.maxCallDurationMin,
                isVoipCall = isVoip,
                customRuleInstruction = customRuleClause
            )
            _state.value = _state.value.copy(
                statusNote = if (matchedRule != null) "Rule: ${matchedRule.title}" else "Shiv is talking"
            )
            updateNotification(ctx)
            val queuedWhisper = pendingPostAttachWhisper?.takeIf { it.isNotBlank() }
            pendingPostAttachWhisper = null
            if (queuedWhisper != null) {
                delay(250L)
                session.whisperInCall(queuedWhisper)
            }
        }
    }

    /** Hands the call to Shiv (if not already active) and delivers a custom instruction right after attach. */
    fun sendToShivWithWhisper(context: Context, instruction: String) {
        val clean = instruction.trim()
        if (clean.isEmpty()) return
        init(context)
        when (_state.value.phase) {
            Phase.SHIV_ACTIVE -> whisperToShiv(clean)
            Phase.SHIV_PAUSED -> whisperToShiv(clean)
            Phase.RINGING, Phase.USER_CALL -> {
                pendingPostAttachWhisper = clean
                sendToShiv(context)
            }
            Phase.IDLE -> Unit
        }
    }

    /** Pauses Shiv's voice, restores mic & call volume, and returns to the native phone call screen. */
    fun takeOver() {
        val ctx = appContext ?: return
        if (_state.value.phase != Phase.SHIV_ACTIVE) return
        VoiceSession.get(ctx).pauseCallHandoff()
        _state.value = _state.value.copy(
            phase = Phase.SHIV_PAUSED,
            callerVolumeMutedNow = false,
            statusNote = "You are live on the call"
        )
        updateNotification(ctx)
        // Return user straight back to Android's real in-call dialer screen so it's unmistakable they're talking
        if (!_state.value.isVoipCall) {
            runCatching {
                val tm = ctx.getSystemService(TelecomManager::class.java)
                tm?.showInCallScreen(false)
            }
        }
    }

    /** Hands the active call back to Shiv after Take Over. */
    fun resumeShiv() {
        val ctx = appContext ?: return
        if (_state.value.phase != Phase.SHIV_PAUSED) return
        VoiceSession.get(ctx).resumeCallHandoff(_state.value.muteUserMic)
        _state.value = _state.value.copy(
            phase = Phase.SHIV_ACTIVE,
            callerVolumeMutedNow = _state.value.silentCallerVolume,
            sensitiveWarning = "",
            statusNote = if (_state.value.activeRuleTitle.isNotBlank()) "Rule: ${_state.value.activeRuleTitle}" else "Shiv is talking again"
        )
        updateNotification(ctx)
    }

    /** Send a silent instruction to Shiv (caller doesn't see this; Shiv speaks what you ask). */
    fun whisperToShiv(instruction: String) {
        val ctx = appContext ?: return
        val clean = instruction.trim()
        if (clean.isEmpty()) return
        if (_state.value.phase == Phase.SHIV_PAUSED) resumeShiv()
        VoiceSession.get(ctx).whisperInCall(clean)
    }

    /** Ends the active/ringing cellular or WhatsApp VoIP call. */
    fun endCall() {
        val ctx = appContext ?: return
        cancelAutoAnswer()
        if (_state.value.isVoipCall) {
            val sent = sendBackgroundAllowedPendingIntent(ctx, voipEndIntent)
            Log.i(TAG, "endCall (VoIP) -> $sent")
            val pkg = voipPackage ?: "com.whatsapp"
            onVoipCallEnded(ctx, pkg)
            return
        }
        val hasInCall = com.nik.voiceassistant.telecom.InCallCoordinator.uiState.value.calls.isNotEmpty()
        if (hasInCall) {
            com.nik.voiceassistant.telecom.InCallCoordinator.disconnect()
        }
        scope.launch(Dispatchers.IO) {
            val ok = hasInCall || ShizukuCallBridge.endCall() || endCallViaTelecom(ctx)
            Log.i(TAG, "endCall -> $ok (inCall=$hasInCall)")
            if (!ok) {
                VoiceSession.get(ctx).finishCallHandoffSession()
            }
        }
    }

    /**
     * Fires a PendingIntent with Android 14+ BAL opt-in so WhatsApp Answer / Decline actions are
     * never silently dropped by background activity start restrictions.
     */
    private fun sendBackgroundAllowedPendingIntent(context: Context, pi: PendingIntent?): Boolean {
        if (pi == null) return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val opts = android.app.ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                    .toBundle()
                pi.send(context, 0, null, null, null, null, opts)
            } else {
                pi.send()
            }
            true
        }.onFailure {
            Log.w(TAG, "PendingIntent.send failed: ${it.message}")
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    private suspend fun answerCallBestEffort(context: Context): Boolean =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            if (ShizukuCallBridge.isReady() && ShizukuCallBridge.acceptRingingCall()) {
                return@withContext true
            }
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED) {
                return@withContext runCatching {
                    val tm = context.getSystemService(TelecomManager::class.java)
                    @Suppress("DEPRECATION")
                    tm?.acceptRingingCall()
                    tm != null
                }.getOrDefault(false)
            }
            false
        }

    @SuppressLint("MissingPermission")
    private fun endCallViaTelecom(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return runCatching {
            val tm = context.getSystemService(TelecomManager::class.java)
            @Suppress("DEPRECATION")
            tm?.endCall() == true
        }.getOrDefault(false)
    }

    // ---- Notifications ----

    private fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_CALL_HANDOFF,
                    "Call Handoff (Shiv)",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Send to Shiv / Take Over controls during phone calls and post-call summaries."
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setShowBadge(false)
                }
            )
        }
    }

    private fun actionPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
        val intent = Intent(context, CallHandoffActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context, reqCode, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun updateNotification(context: Context) {
        com.nik.voiceassistant.telecom.CallNotificationHelper.syncNow(context)
    }

    private fun cancelCallNotification(context: Context) {
        com.nik.voiceassistant.telecom.CallNotificationHelper.cancel(context)
    }

    private fun postSummaryNotification(context: Context, record: CallSummaryRecord) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val openSummaryIntent = Intent(context, PostCallSummaryActivity::class.java)
            .putExtra(PostCallSummaryActivity.EXTRA_SUMMARY_ID, record.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        val openPi = PendingIntent.getActivity(
            context, 4399, openSummaryIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val body = buildString {
            append(if (record.isGenerating) "Generating AI summary…" else record.summary.ifBlank { "Call completed." })
            if (record.actionItems.isNotEmpty()) {
                append("\nAction items: ")
                append(record.actionItems.joinToString(" • ") { it.text })
            }
        }
        val title = if (record.category.isNotBlank() && record.category != "General") {
            "${record.category} • ${record.callerLabel}"
        } else {
            "Call summary • ${record.callerLabel}"
        }
        val notif = NotificationCompat.Builder(context, CHANNEL_CALL_HANDOFF)
            .setSmallIcon(R.drawable.ic_stat_nik)
            .setContentTitle(title)
            .setContentText(body.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { nm.notify(NOTIF_CALL_SUMMARY, notif) }
    }
}
