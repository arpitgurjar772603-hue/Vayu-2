package com.example.rl

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.VayuApplication
import kotlinx.coroutines.flow.first

/**
 * Daily background worker running RL replay consolidation and stale Q-value decay
 * only while charging and idle, honoring both `rlLearningEnabled` and
 * `rlNightlyReplayEnabled` and `rlPauseLearningUseOnly`.
 */
class RlNightlyConsolidationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VayuApplication ?: return Result.success()
        val settings = runCatching { app.settingsRepository.settingsFlow.first() }.getOrNull()
            ?: return Result.success()
        if (!settings.rlLearningEnabled || !settings.rlNightlyReplayEnabled || settings.rlPauseLearningUseOnly) {
            app.rlEngine.logEvent("RL_NIGHTLY skipped (disabled or paused)")
            return Result.success()
        }
        return runCatching {
            val replayed = app.rlEngine.runNightlyConsolidation(isChargingAndIdle = true)
            Log.i(TAG, "Nightly RL consolidation completed: replayed=$replayed")
            Result.success()
        }.getOrElse { e ->
            Log.w(TAG, "Nightly RL consolidation failed: ${e.message}")
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "vayu_rl_nightly_consolidation"
        private const val TAG = "RlNightlyWorker"
    }
}
