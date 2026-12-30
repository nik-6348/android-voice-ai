package com.nik.voiceassistant.worker

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nik.voiceassistant.data.call.CallSummaryStore
import com.nik.voiceassistant.data.history.ConversationHistoryManager
import com.nik.voiceassistant.service.CallHandoffController
import com.nik.voiceassistant.service.DailyBriefManager
import com.nik.voiceassistant.updater.OtaUpdateManager
import java.util.concurrent.TimeUnit

/**
 * Periodic WorkManager maintenance task (every 6 hours):
 * - Runs silent OTA update check (0-click install via Shizuku if enabled)
 * - Prunes old call recordings & chat histories per user retention policy
 * - Checks if a Daily Brief window has arrived without firing yet
 */
class ShivSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return runCatching {
            val ctx = applicationContext
            CallHandoffController.init(ctx)
            val retention = CallHandoffController.state.value.recordingRetentionDays
            if (retention > 0) {
                CallSummaryStore.pruneOlderThan(ctx, retention)
            }
            ConversationHistoryManager.prune(ctx, days = 90)
            DailyBriefManager.checkWindowAndPostIfDue(ctx)
            OtaUpdateManager.autoCheckIfDue(ctx, minIntervalMs = 4 * 60 * 60_000L)
            Result.success()
        }.getOrElse { e ->
            Log.w(TAG, "ShivSyncWorker run warning: ${e.message}")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "ShivSyncWorker"
        private const val WORK_NAME = "shiv_periodic_sync"

        fun schedule(context: Context) {
            runCatching {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = PeriodicWorkRequestBuilder<ShivSyncWorker>(6, TimeUnit.HOURS)
                    .setConstraints(constraints)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    req
                )
            }.onFailure {
                Log.w(TAG, "Failed to schedule WorkManager sync: ${it.message}")
            }
        }
    }
}
