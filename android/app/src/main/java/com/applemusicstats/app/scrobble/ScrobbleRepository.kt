package com.applemusicstats.app.scrobble

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.applemusicstats.app.data.api.ApiClient
import com.applemusicstats.app.data.model.ScrobbleEvent
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class FlushQueueResult(
    val ok: Boolean,
    val uploadedCount: Int = 0,
    val duplicateCount: Int = 0,
    val remainingCount: Int = 0,
    val message: String = "",
)

class ScrobbleRepository(
    private val context: Context,
    private val store: PendingScrobbleStore,
    private val apiClient: ApiClient,
) {
    companion object {
        private const val WORK_NAME = "apple_music_scrobble_retry_upload"
        private const val BATCH_SIZE = 40
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val uploadMutex = Mutex()

    val pendingCountFlow: StateFlow<Int> = store.pendingCount
    val lastUploadErrorFlow: StateFlow<String?> = store.lastError

    /**
     * Persists a qualified scrobble immediately and launches an async upload attempt.
     * Falls back to WorkManager (NetworkType.CONNECTED) automatically if offline or upload fails.
     */
    fun enqueueAndUploadAsync(event: ScrobbleEvent) {
        scope.launch {
            store.enqueue(event)
            val result = flushQueue()
            if (!result.ok && result.remainingCount > 0) {
                scheduleRetryWork()
            }
        }
    }

    suspend fun flushQueue(): FlushQueueResult {
        return uploadMutex.withLock {
            var totalInserted = 0
            var totalDuplicates = 0

            while (true) {
                val batch = store.peekBatch(BATCH_SIZE)
                if (batch.isEmpty()) {
                    store.setLastError(null)
                    val msg = when {
                        totalInserted > 0 -> "已成功上传 $totalInserted 条听歌记录"
                        totalDuplicates > 0 -> "队列已清空（$totalDuplicates 条重复记录已自动跳过）"
                        else -> "本地待上传队列为空"
                    }
                    if (totalInserted > 0) {
                        ListeningStatusHolder.notifyScrobbleUploaded()
                    }
                    return@withLock FlushQueueResult(
                        ok = true,
                        uploadedCount = totalInserted,
                        duplicateCount = totalDuplicates,
                        remainingCount = 0,
                        message = msg,
                    )
                }

                try {
                    val response = apiClient.scrobbleEvents(batch)
                    if (!response.ok) {
                        val err = response.message.ifBlank { "云端返回失败状态" }
                        store.setLastError(err)
                        scheduleRetryWork()
                        return@withLock FlushQueueResult(
                            ok = false,
                            uploadedCount = totalInserted,
                            duplicateCount = totalDuplicates,
                            remainingCount = store.count(),
                            message = err,
                        )
                    }

                    totalInserted += response.insertedCount
                    totalDuplicates += response.duplicateCount
                    val ackedIds = batch.mapTo(HashSet()) { it.clientEventId }
                    store.removeByIds(ackedIds)
                    store.setLastError(null)
                } catch (e: Exception) {
                    val err = e.localizedMessage ?: "网络不可用，已保留在本地队列等待自动补传"
                    store.setLastError(err)
                    scheduleRetryWork()
                    return@withLock FlushQueueResult(
                        ok = false,
                        uploadedCount = totalInserted,
                        duplicateCount = totalDuplicates,
                        remainingCount = store.count(),
                        message = err,
                    )
                }
            }
            @Suppress("UNREACHABLE_CODE")
            FlushQueueResult(ok = true)
        }
    }

    fun scheduleRetryWork() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<ScrobbleUploadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }
}
