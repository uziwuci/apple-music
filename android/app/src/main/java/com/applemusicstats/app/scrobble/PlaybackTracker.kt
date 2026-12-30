package com.applemusicstats.app.scrobble

import com.applemusicstats.app.data.model.ScrobbleEvent
import java.util.UUID

data class TrackMetadataSnapshot(
    val trackName: String,
    val artistName: String,
    val albumName: String = "",
    val durationMs: Long = 0L,
) {
    val isValid: Boolean get() = trackName.isNotBlank()

    fun normalizedIdentity(): String {
        return "${trackName.trim().lowercase()}||${artistName.trim().lowercase()}"
    }
}

data class PlaybackStateSnapshot(
    val isPlaying: Boolean,
    val positionMs: Long = -1L,
    val playbackSpeed: Float = 1f,
)

data class LiveListeningState(
    val isServiceConnected: Boolean = false,
    val trackName: String = "",
    val artistName: String = "",
    val albumName: String = "",
    val durationMs: Long = 0L,
    val accumulatedPlayedMs: Long = 0L,
    val thresholdMs: Long = 30_000L,
    val isPlaying: Boolean = false,
    val hasScrobbledCurrent: Boolean = false,
    val lastScrobbledTitle: String? = null,
    val lastScrobbledAtMs: Long? = null,
) {
    val hasActiveTrack: Boolean get() = trackName.isNotBlank()

    val triggerProgress: Float
        get() {
            if (!hasActiveTrack) return 0f
            if (hasScrobbledCurrent) return 1f
            if (thresholdMs <= 0L) return 0f
            return (accumulatedPlayedMs.toFloat() / thresholdMs.toFloat()).coerceIn(0f, 1f)
        }
}

/**
 * Pure, deterministic state machine tracking Apple Music playback duration, scrobble thresholds,
 * single-track repeat resets, and track-switch finalization.
 */
class PlaybackTracker(
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    companion object {
        const val MAX_THRESHOLD_MS = 240_000L
        const val FALLBACK_THRESHOLD_MS = 30_000L
        const val REPEAT_HEAD_WINDOW_MS = 10_000L

        fun computeThresholdMs(durationMs: Long): Long {
            return if (durationMs > 0L) {
                minOf(durationMs / 2L, MAX_THRESHOLD_MS).coerceAtLeast(1_000L)
            } else {
                FALLBACK_THRESHOLD_MS
            }
        }
    }

    private var currentTrack: TrackMetadataSnapshot? = null
    private var isPlaying: Boolean = false
    private var accumulatedPlayedMs: Long = 0L
    private var lastPlayStartRealtimeMs: Long = 0L
    private var startedWallTimeMs: Long = 0L
    private var hasScrobbledCurrent: Boolean = false

    private var lastKnownPositionMs: Long = 0L
    private var lastPositionRealtimeMs: Long = 0L
    private var playbackSpeed: Float = 1f
    private var maxObservedPositionMs: Long = 0L

    private var lastScrobbledTitle: String? = null
    private var lastScrobbledAtMs: Long? = null

    fun isCurrentlyPlaying(): Boolean = isPlaying && currentTrack != null

    fun onMetadataChanged(
        metadata: TrackMetadataSnapshot?,
        nowRealtimeMs: Long,
        nowWallMs: Long,
    ): List<ScrobbleEvent> {
        val emitted = mutableListOf<ScrobbleEvent>()
        flushElapsed(nowRealtimeMs)

        if (metadata == null || !metadata.isValid) {
            return emitted
        }

        val active = currentTrack
        if (active != null && active.normalizedIdentity() == metadata.normalizedIdentity()) {
            // Same track: enrich album/duration metadata if newly populated
            val updatedDuration = if (metadata.durationMs > 0L) metadata.durationMs else active.durationMs
            val updatedAlbum = metadata.albumName.ifBlank { active.albumName }
            currentTrack = active.copy(
                albumName = updatedAlbum,
                durationMs = updatedDuration,
            )
            maybeEmitCurrent(nowWallMs)?.let { emitted.add(it) }
            return emitted
        }

        // Track switch: submit previous track if it already met threshold and wasn't reported yet; else discard
        maybeEmitCurrent(nowWallMs)?.let { emitted.add(it) }

        // Start tracking the new song
        currentTrack = metadata
        accumulatedPlayedMs = 0L
        hasScrobbledCurrent = false
        startedWallTimeMs = nowWallMs
        lastKnownPositionMs = 0L
        lastPositionRealtimeMs = nowRealtimeMs
        maxObservedPositionMs = 0L
        lastPlayStartRealtimeMs = nowRealtimeMs
        return emitted
    }

    fun onPlaybackStateChanged(
        state: PlaybackStateSnapshot,
        nowRealtimeMs: Long,
        nowWallMs: Long,
    ): List<ScrobbleEvent> {
        val emitted = mutableListOf<ScrobbleEvent>()
        flushElapsed(nowRealtimeMs)

        val track = currentTrack
        val reportedPos = state.positionMs

        if (track != null && reportedPos >= 0L) {
            // Detect single-track repeat: already scrobbled, previously crossed > 50%, now back to < 10s
            val wasInSecondHalf = if (track.durationMs > 0L) {
                maxObservedPositionMs > track.durationMs / 2L
            } else {
                maxObservedPositionMs >= FALLBACK_THRESHOLD_MS
            }

            if (hasScrobbledCurrent && wasInSecondHalf && reportedPos < REPEAT_HEAD_WINDOW_MS) {
                accumulatedPlayedMs = 0L
                hasScrobbledCurrent = false
                startedWallTimeMs = nowWallMs
                maxObservedPositionMs = reportedPos
            } else if (reportedPos > maxObservedPositionMs) {
                maxObservedPositionMs = reportedPos
            }

            lastKnownPositionMs = reportedPos
            lastPositionRealtimeMs = nowRealtimeMs
        }

        playbackSpeed = if (state.playbackSpeed > 0f) state.playbackSpeed else 1f
        isPlaying = state.isPlaying
        lastPlayStartRealtimeMs = nowRealtimeMs

        maybeEmitCurrent(nowWallMs)?.let { emitted.add(it) }
        return emitted
    }

    fun onTick(
        nowRealtimeMs: Long,
        nowWallMs: Long,
    ): List<ScrobbleEvent> {
        if (!isPlaying || currentTrack == null) return emptyList()
        val emitted = mutableListOf<ScrobbleEvent>()
        flushElapsed(nowRealtimeMs)
        maybeEmitCurrent(nowWallMs)?.let { emitted.add(it) }
        return emitted
    }

    fun onSessionEnded(
        nowRealtimeMs: Long,
        nowWallMs: Long,
    ): List<ScrobbleEvent> {
        val emitted = mutableListOf<ScrobbleEvent>()
        flushElapsed(nowRealtimeMs)
        maybeEmitCurrent(nowWallMs)?.let { emitted.add(it) }

        currentTrack = null
        isPlaying = false
        accumulatedPlayedMs = 0L
        hasScrobbledCurrent = false
        lastKnownPositionMs = 0L
        maxObservedPositionMs = 0L
        return emitted
    }

    fun snapshot(isServiceConnected: Boolean): LiveListeningState {
        val track = currentTrack
        val duration = track?.durationMs ?: 0L
        return LiveListeningState(
            isServiceConnected = isServiceConnected,
            trackName = track?.trackName.orEmpty(),
            artistName = track?.artistName.orEmpty(),
            albumName = track?.albumName.orEmpty(),
            durationMs = duration,
            accumulatedPlayedMs = accumulatedPlayedMs,
            thresholdMs = computeThresholdMs(duration),
            isPlaying = isPlaying,
            hasScrobbledCurrent = hasScrobbledCurrent,
            lastScrobbledTitle = lastScrobbledTitle,
            lastScrobbledAtMs = lastScrobbledAtMs,
        )
    }

    private fun flushElapsed(nowRealtimeMs: Long) {
        if (!isPlaying || currentTrack == null) {
            lastPlayStartRealtimeMs = nowRealtimeMs
            return
        }
        val delta = (nowRealtimeMs - lastPlayStartRealtimeMs).coerceAtLeast(0L)
        if (delta > 0L) {
            accumulatedPlayedMs += delta
            // Advance estimated playback position so repeat detection works even without frequent position callbacks
            val posDelta = (delta * playbackSpeed).toLong().coerceAtLeast(0L)
            val estimatedPos = lastKnownPositionMs + posDelta
            val trackDuration = currentTrack?.durationMs ?: 0L
            val clampedPos = if (trackDuration > 0L) {
                estimatedPos.coerceAtMost(trackDuration)
            } else {
                estimatedPos
            }
            lastKnownPositionMs = clampedPos
            lastPositionRealtimeMs = nowRealtimeMs
            if (clampedPos > maxObservedPositionMs) {
                maxObservedPositionMs = clampedPos
            }
        }
        lastPlayStartRealtimeMs = nowRealtimeMs
    }

    private fun maybeEmitCurrent(nowWallMs: Long): ScrobbleEvent? {
        val track = currentTrack ?: return null
        if (hasScrobbledCurrent) return null

        val thresholdMs = computeThresholdMs(track.durationMs)
        if (accumulatedPlayedMs < thresholdMs) return null

        hasScrobbledCurrent = true
        val playedAt = if (startedWallTimeMs > 0L) startedWallTimeMs else nowWallMs
        lastScrobbledTitle = "${track.trackName} - ${track.artistName}"
        lastScrobbledAtMs = nowWallMs

        return ScrobbleEvent(
            clientEventId = idGenerator(),
            trackName = track.trackName,
            artistName = track.artistName.ifBlank { "Unknown Artist" },
            albumName = track.albumName,
            durationMs = track.durationMs,
            playedMs = accumulatedPlayedMs,
            playedAt = playedAt,
        )
    }
}
