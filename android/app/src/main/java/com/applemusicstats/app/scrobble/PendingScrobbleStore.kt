package com.applemusicstats.app.scrobble

import android.content.Context
import com.applemusicstats.app.data.model.ScrobbleEvent
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Atomic file-backed persistent queue for offline scrobbles.
 */
class PendingScrobbleStore(context: Context) {

    private val queueFile = File(context.filesDir, "pending_scrobbles_v2.json")
    private val tempFile = File(context.filesDir, "pending_scrobbles_v2.json.tmp")
    private val mutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _pendingCount = MutableStateFlow(readEventsUnsafe().size)
    val pendingCount: StateFlow<Int> = _pendingCount.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    suspend fun enqueue(event: ScrobbleEvent) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = readEventsUnsafe().toMutableList()
            if (current.none { it.clientEventId == event.clientEventId }) {
                current.add(event)
                writeEventsUnsafe(current)
            }
            _pendingCount.value = current.size
        }
    }

    suspend fun peekBatch(limit: Int = 50): List<ScrobbleEvent> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val all = readEventsUnsafe()
            _pendingCount.value = all.size
            all.take(limit)
        }
    }

    suspend fun removeByIds(ids: Set<String>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val remaining = readEventsUnsafe().filterNot { it.clientEventId in ids }
            writeEventsUnsafe(remaining)
            _pendingCount.value = remaining.size
            remaining.size
        }
    }

    suspend fun count(): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val size = readEventsUnsafe().size
            _pendingCount.value = size
            size
        }
    }

    fun setLastError(error: String?) {
        _lastError.value = error
    }

    private fun readEventsUnsafe(): List<ScrobbleEvent> {
        if (!queueFile.exists()) return emptyList()
        return runCatching {
            val raw = queueFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) emptyList() else json.decodeFromString<List<ScrobbleEvent>>(raw)
        }.getOrElse { emptyList() }
    }

    private fun writeEventsUnsafe(events: List<ScrobbleEvent>) {
        val serialized = json.encodeToString(events)
        tempFile.writeText(serialized, Charsets.UTF_8)
        if (!tempFile.renameTo(queueFile)) {
            queueFile.writeText(serialized, Charsets.UTF_8)
            tempFile.delete()
        }
    }
}
