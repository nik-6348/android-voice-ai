package com.nik.voiceassistant

import android.app.Application
import android.os.Build
import android.util.Log
import com.nik.voiceassistant.data.trace.AgentTrace
import com.nik.voiceassistant.security.AgentPolicy
import com.nik.voiceassistant.updater.OtaUpdateManager
import com.nik.voiceassistant.watchdog.CrashWatchdog

/**
 * Production Application entrypoint.
 * Installs the crash/audio-leak watchdog before any Activity, Receiver, or Service runs,
 * and skips heavy initialization inside Shizuku's UID-2000 `:call_audio_svc` child process.
 */
class ShivApplication : Application() {

    companion object {
        private const val TAG = "ShivApplication"
    }

    override fun onCreate() {
        super.onCreate()
        val procName = currentProcessName()
        if (procName.endsWith(":call_audio_svc")) {
            return
        }

        CrashWatchdog.install(this)
        AgentPolicy.init(this)
        AgentTrace.init(this)
        CrashWatchdog.recoverFromPreviousCrashOrAudioLeak(this)
        OtaUpdateManager.cleanupDeliveredApksIfUpdated(this)
        com.nik.voiceassistant.security.EncryptedFileVault.cleanupTempPlaybackFiles(this)
        com.nik.voiceassistant.service.DailyBriefManager.init(this)
        com.nik.voiceassistant.service.WhatsAppAutoReplyEngine.ensureNetworkWatcherRegistered(this)
        com.nik.voiceassistant.data.macro.MacroDispatch.ensureSessionReady = { ctx ->
            VoiceSession.get(ctx)
        }
        com.nik.voiceassistant.worker.ShivSyncWorker.schedule(this)

        Log.i(
            TAG,
            "Shiv initialized v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, sha=${BuildConfig.GIT_SHA})"
        )
    }

    private fun currentProcessName(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return getProcessName().orEmpty()
        }
        return runCatching {
            val at = Class.forName("android.app.ActivityThread")
            at.getMethod("currentProcessName").invoke(null) as? String
        }.getOrNull().orEmpty()
    }
}
