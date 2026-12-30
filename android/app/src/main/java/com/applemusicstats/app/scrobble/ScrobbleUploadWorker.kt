package com.applemusicstats.app.scrobble

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.applemusicstats.app.AppleMusicStatsApp

/**
 * WorkManager background worker that automatically flushes queued offline scrobbles once network returns.
 */
class ScrobbleUploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? AppleMusicStatsApp ?: return Result.failure()
        val outcome = app.scrobbleRepository.flushQueue()
        return if (outcome.ok || outcome.remainingCount == 0) {
            Result.success()
        } else {
            Result.retry()
        }
    }
}
