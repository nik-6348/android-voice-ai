package com.nik.voiceassistant.watchdog

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.telephony.TelephonyManager
import android.util.Log
import com.google.gson.GsonBuilder
import com.nik.voiceassistant.BuildConfig
import com.nik.voiceassistant.audio.CallRecorder
import com.nik.voiceassistant.data.trace.AgentTrace
import com.nik.voiceassistant.security.Redactor
import com.nik.voiceassistant.service.PaymentGuard
import com.nik.voiceassistant.shizuku.ShizukuCallBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class CrashReport(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val timeFormatted: String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
    val versionName: String = BuildConfig.VERSION_NAME,
    val versionCode: Int = BuildConfig.VERSION_CODE,
    val gitSha: String = BuildConfig.GIT_SHA,
    val device: String = "${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})",
    val threadName: String,
    val exceptionType: String,
    val message: String,
    val audioModeAtCrash: Int,
    val stackTrace: String
)

/**
 * Production Crash & Audio-State Watchdog:
 * 1. Captures uncaught exceptions, redacts sensitive strings (OTPs, cards, PINs), and persists up to
 *    [MAX_REPORTS] structured crash reports locally under `filesDir/crashes/`.
 * 2. Performs synchronous emergency hardware teardown (<150ms) so `AudioManager.mode` is never stuck
 *    in `MODE_IN_COMMUNICATION`, speakerphone isn't left hijacked, and Shizuku streams don't leak.
 * 3. Trips Safe Mode if [SAFE_MODE_THRESHOLD] crashes occur within [SAFE_MODE_WINDOW_MS] (60s),
 *    pausing background auto-start loops until cleared in Settings or resolved via OTA update.
 */
object CrashWatchdog {
    private const val TAG = "CrashWatchdog"
    private const val PREFS = "shiv_crash_watchdog"
    private const val DIR_NAME = "crashes"
    private const val KEY_SAFE_MODE = "safe_mode_active"
    private const val KEY_RECENT_TIMESTAMPS = "recent_crash_timestamps"
    private const val KEY_DIRTY_AUDIO_SESSION = "audio_session_dirty"
    private const val KEY_LAST_CRASH_SUMMARY = "last_crash_summary"

    const val MAX_REPORTS = 20
    const val SAFE_MODE_THRESHOLD = 3
    const val SAFE_MODE_WINDOW_MS = 60_000L

    private val gson = GsonBuilder().setPrettyPrinting().create()
    @Volatile private var installed = false

    private val _safeMode = MutableStateFlow(false)
    val safeMode: StateFlow<Boolean> = _safeMode.asStateFlow()

    private val _latestCrash = MutableStateFlow<CrashReport?>(null)
    val latestCrash: StateFlow<CrashReport?> = _latestCrash.asStateFlow()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun crashDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME).also { if (!it.exists()) it.mkdirs() }

    fun install(context: Context) {
        if (installed) return
        val appCtx = context.applicationContext
        synchronized(this) {
            if (installed) return
            installed = true
            _safeMode.value = prefs(appCtx).getBoolean(KEY_SAFE_MODE, false)
            _latestCrash.value = getAllReports(appCtx).firstOrNull()

            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching { handleUncaughtException(appCtx, thread, throwable) }
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    fun isInSafeMode(context: Context): Boolean {
        val active = prefs(context).getBoolean(KEY_SAFE_MODE, false)
        _safeMode.value = active
        return active
    }

    fun clearSafeMode(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_SAFE_MODE, false)
            .remove(KEY_RECENT_TIMESTAMPS)
            .apply()
        _safeMode.value = false
        AgentTrace.log(AgentTrace.Kind.SESSION, "Safe Mode cleared by user")
    }

    /** Marks when Shiv alters AudioManager mode so an OS kill (LMK/force-stop) can be healed on next boot. */
    fun markAudioModeModified(context: Context, modified: Boolean) {
        prefs(context).edit().putBoolean(KEY_DIRTY_AUDIO_SESSION, modified).apply()
    }

    /**
     * Runs once at clean process startup:
     * - Restores `AudioManager.MODE_NORMAL` if a previous process crashed or was killed while holding
     *   `MODE_IN_COMMUNICATION` and no cellular call is active right now.
     * - Logs any recent crash into `AgentTrace` so it shows up in the Activity tab.
     */
    fun recoverFromPreviousCrashOrAudioLeak(context: Context) {
        val appCtx = context.applicationContext
        val p = prefs(appCtx)
        _safeMode.value = p.getBoolean(KEY_SAFE_MODE, false)

        p.getString(KEY_LAST_CRASH_SUMMARY, null)?.let { summary ->
            p.edit().remove(KEY_LAST_CRASH_SUMMARY).apply()
            AgentTrace.log(
                AgentTrace.Kind.ERROR,
                "Recovered from previous crash: $summary${if (_safeMode.value) " [SAFE MODE ACTIVE]" else ""}"
            )
        }

        val wasDirty = p.getBoolean(KEY_DIRTY_AUDIO_SESSION, false)
        val am = appCtx.getSystemService(AudioManager::class.java)
        if (am != null && !isPhoneCallActive(appCtx)) {
            val mode = am.mode
            if (mode == AudioManager.MODE_IN_COMMUNICATION || (wasDirty && mode != AudioManager.MODE_NORMAL)) {
                runCatching {
                    clearSpeakerRouting(am)
                    am.mode = AudioManager.MODE_NORMAL
                }
                AgentTrace.log(AgentTrace.Kind.WARNING, "Watchdog healed leaked AudioManager mode ($mode -> MODE_NORMAL)")
            }
        }
        if (wasDirty) {
            p.edit().putBoolean(KEY_DIRTY_AUDIO_SESSION, false).apply()
        }
    }

    private fun clearSpeakerRouting(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = false
        }
    }

    private fun handleUncaughtException(context: Context, thread: Thread, throwable: Throwable) {
        val now = System.currentTimeMillis()
        val am = context.getSystemService(AudioManager::class.java)
        val currentAudioMode = am?.mode ?: AudioManager.MODE_NORMAL

        // 1. Emergency synchronous hardware teardown (<150ms)
        runCatching { ShizukuCallBridge.stopCallStreams() }
        runCatching { ShizukuCallBridge.stopVoipStreams() }
        runCatching { if (CallRecorder.isRecording()) CallRecorder.stop() }
        runCatching {
            if (am != null && !isPhoneCallActive(context) && am.mode != AudioManager.MODE_NORMAL) {
                clearSpeakerRouting(am)
                am.mode = AudioManager.MODE_NORMAL
            }
        }
        runCatching { PaymentGuard.resume(context) }

        // 2. Track crash frequency for Crash-Loop Safe Mode (3 crashes within 60s)
        val p = prefs(context)
        val recent = p.getString(KEY_RECENT_TIMESTAMPS, "")
            .orEmpty()
            .split(",")
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { now - it <= SAFE_MODE_WINDOW_MS } + now

        val tripSafeMode = recent.size >= SAFE_MODE_THRESHOLD
        val cleanMsg = Redactor.forStorage(throwable.message.orEmpty().take(240))
        val exType = throwable.javaClass.name

        p.edit()
            .putString(KEY_RECENT_TIMESTAMPS, recent.takeLast(10).joinToString(","))
            .putBoolean(KEY_SAFE_MODE, tripSafeMode || p.getBoolean(KEY_SAFE_MODE, false))
            .putBoolean(KEY_DIRTY_AUDIO_SESSION, false)
            .putString(KEY_LAST_CRASH_SUMMARY, "$exType on ${thread.name}: ${cleanMsg.ifBlank { "(no message)" }}")
            .commit() // synchronous commit before process dies

        // 3. Persist redacted structured CrashReport JSON
        val stackLines = buildString {
            appendLine("$exType: $cleanMsg")
            throwable.stackTrace.take(25).forEach { frame ->
                appendLine("    at $frame")
            }
            throwable.cause?.let { cause ->
                appendLine("Caused by: ${cause.javaClass.name}: ${Redactor.forStorage(cause.message.orEmpty().take(200))}")
                cause.stackTrace.take(12).forEach { frame ->
                    appendLine("    at $frame")
                }
            }
        }

        val report = CrashReport(
            timestamp = now,
            threadName = thread.name,
            exceptionType = exType,
            message = cleanMsg,
            audioModeAtCrash = currentAudioMode,
            stackTrace = Redactor.forStorage(stackLines)
        )

        runCatching {
            val dir = crashDir(context)
            File(dir, "crash_${now}_${report.id.take(8)}.json").writeText(gson.toJson(report))
            pruneReports(dir)
        }.onFailure {
            Log.e(TAG, "Failed writing crash report: ${it.message}")
        }
    }

    fun getAllReports(context: Context): List<CrashReport> {
        val files = crashDir(context).listFiles { _, name -> name.endsWith(".json") }.orEmpty()
        return files.mapNotNull { f ->
            runCatching { gson.fromJson(f.readText(), CrashReport::class.java) }.getOrNull()
        }.sortedByDescending { it.timestamp }
    }

    fun clearReports(context: Context) {
        crashDir(context).listFiles()?.forEach { runCatching { it.delete() } }
        _latestCrash.value = null
    }

    fun formatReportForClipboard(report: CrashReport): String = buildString {
        appendLine("Shiv Crash Report (${report.timeFormatted})")
        appendLine("Version: ${report.versionName} (${report.versionCode}) [${report.gitSha}]")
        appendLine("Device: ${report.device} | Thread: ${report.threadName} | AudioMode: ${report.audioModeAtCrash}")
        appendLine("---")
        append(report.stackTrace.trim())
    }

    private fun pruneReports(dir: File) {
        val sorted = dir.listFiles { _, name -> name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        if (sorted.size > MAX_REPORTS) {
            sorted.drop(MAX_REPORTS).forEach { runCatching { it.delete() } }
        }
    }

    @Suppress("DEPRECATION")
    private fun isPhoneCallActive(context: Context): Boolean = runCatching {
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return@runCatching false
        tm.callState != TelephonyManager.CALL_STATE_IDLE
    }.getOrDefault(false)
}
