package com.applemusicstats.app.scrobble

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.applemusicstats.app.AppleMusicStatsApp
import com.applemusicstats.app.data.model.ScrobbleEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * NotificationListenerService exclusively observing Apple Music (`com.apple.android.music`)
 * via MediaSessionManager + MediaController.Callback for accurate track metadata, duration,
 * real playback accumulation, and single-track repeat detection.
 */
class AppleMusicListenerService : NotificationListenerService() {

    companion object {
        const val APPLE_MUSIC_PACKAGE = "com.apple.android.music"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val tracker = PlaybackTracker()

    private var mediaSessionManager: MediaSessionManager? = null
    private var activeController: MediaController? = null
    private var tickerJob: Job? = null
    private var isConnected: Boolean = false

    private val listenerComponent: ComponentName by lazy {
        ComponentName(this, AppleMusicListenerService::class.java)
    }

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            mainHandler.post {
                rebindAppleMusicController(controllers.orEmpty())
            }
        }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            handleMetadata(metadata)
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            handlePlaybackState(state)
        }

        override fun onSessionDestroyed() {
            detachActiveController(endSession = true)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        ListeningStatusHolder.updateServiceConnected(true)
        attachMediaSessionManager()
    }

    override fun onListenerDisconnected() {
        isConnected = false
        detachMediaSessionManager(endSession = true)
        ListeningStatusHolder.updateServiceConnected(false)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Only act as a lightweight nudge if Apple Music posts/updates its media notification
        if (sbn?.packageName == APPLE_MUSIC_PACKAGE && isConnected && activeController == null) {
            mainHandler.post { refreshActiveSessions() }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn?.packageName == APPLE_MUSIC_PACKAGE && isConnected) {
            mainHandler.post { refreshActiveSessions() }
        }
    }

    override fun onDestroy() {
        isConnected = false
        detachMediaSessionManager(endSession = true)
        ListeningStatusHolder.updateServiceConnected(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun attachMediaSessionManager() {
        val manager = getSystemService(MediaSessionManager::class.java) ?: return
        mediaSessionManager = manager
        runCatching {
            manager.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        }
        runCatching {
            manager.addOnActiveSessionsChangedListener(
                sessionsChangedListener,
                listenerComponent,
                mainHandler,
            )
            refreshActiveSessions()
        }
    }

    private fun refreshActiveSessions() {
        val manager = mediaSessionManager ?: return
        val sessions = runCatching {
            manager.getActiveSessions(listenerComponent)
        }.getOrElse { emptyList() }
        rebindAppleMusicController(sessions)
    }

    private fun detachMediaSessionManager(endSession: Boolean) {
        runCatching {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        }
        mediaSessionManager = null
        detachActiveController(endSession = endSession)
    }

    private fun rebindAppleMusicController(controllers: List<MediaController>) {
        // Strictly filter for Apple Music package only
        val appleControllers = controllers.filter { it.packageName == APPLE_MUSIC_PACKAGE }
        val preferred = appleControllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: appleControllers.firstOrNull()

        if (preferred == null) {
            detachActiveController(endSession = true)
            return
        }

        if (activeController?.sessionToken == preferred.sessionToken) {
            // Same session token: ensure current metadata/state is synced
            if (!ListeningStatusHolder.liveState.value.hasActiveTrack) {
                seedFromController(preferred)
            }
            return
        }

        detachActiveController(endSession = false)
        activeController = preferred
        runCatching {
            preferred.registerCallback(controllerCallback, mainHandler)
        }
        seedFromController(preferred)
    }

    private fun seedFromController(controller: MediaController) {
        handleMetadata(controller.metadata)
        handlePlaybackState(controller.playbackState)
    }

    private fun detachActiveController(endSession: Boolean) {
        activeController?.let { controller ->
            runCatching { controller.unregisterCallback(controllerCallback) }
        }
        activeController = null

        if (endSession) {
            stopTicker()
            val emitted = tracker.onSessionEnded(
                nowRealtimeMs = SystemClock.elapsedRealtime(),
                nowWallMs = System.currentTimeMillis(),
            )
            dispatchScrobbles(emitted)
            publishLiveState()
        }
    }

    private fun handleMetadata(metadata: MediaMetadata?) {
        val snapshot = metadata?.toTrackSnapshot()
        val emitted = tracker.onMetadataChanged(
            metadata = snapshot,
            nowRealtimeMs = SystemClock.elapsedRealtime(),
            nowWallMs = System.currentTimeMillis(),
        )
        dispatchScrobbles(emitted)
        syncTickerState()
        publishLiveState()
    }

    private fun handlePlaybackState(state: PlaybackState?) {
        val isPlaying = state?.state == PlaybackState.STATE_PLAYING
        val positionMs = computeAccuratePositionMs(state)
        val speed = state?.playbackSpeed ?: 1f

        val emitted = tracker.onPlaybackStateChanged(
            state = PlaybackStateSnapshot(
                isPlaying = isPlaying,
                positionMs = positionMs,
                playbackSpeed = speed,
            ),
            nowRealtimeMs = SystemClock.elapsedRealtime(),
            nowWallMs = System.currentTimeMillis(),
        )
        dispatchScrobbles(emitted)
        syncTickerState()
        publishLiveState()
    }

    private fun computeAccuratePositionMs(state: PlaybackState?): Long {
        if (state == null) return -1L
        val basePos = state.position
        if (basePos < 0L) return -1L
        if (state.state != PlaybackState.STATE_PLAYING) return basePos
        val lastUpdate = state.lastPositionUpdateTime
        if (lastUpdate <= 0L) return basePos
        val elapsedSinceUpdate = (SystemClock.elapsedRealtime() - lastUpdate).coerceAtLeast(0L)
        val speed = if (state.playbackSpeed > 0f) state.playbackSpeed else 1f
        return basePos + (elapsedSinceUpdate * speed).toLong()
    }

    private fun syncTickerState() {
        if (tracker.isCurrentlyPlaying()) {
            if (tickerJob?.isActive != true) {
                tickerJob = serviceScope.launch {
                    while (isActive && tracker.isCurrentlyPlaying()) {
                        delay(1_000L)
                        val emitted = tracker.onTick(
                            nowRealtimeMs = SystemClock.elapsedRealtime(),
                            nowWallMs = System.currentTimeMillis(),
                        )
                        dispatchScrobbles(emitted)
                        publishLiveState()
                    }
                }
            }
        } else {
            stopTicker()
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun dispatchScrobbles(events: List<ScrobbleEvent>) {
        if (events.isEmpty()) return
        val app = application as? AppleMusicStatsApp ?: return
        events.forEach { event ->
            app.scrobbleRepository.enqueueAndUploadAsync(event)
        }
    }

    private fun publishLiveState() {
        ListeningStatusHolder.updateState(tracker.snapshot(isServiceConnected = isConnected))
    }

    private fun MediaMetadata.toTrackSnapshot(): TrackMetadataSnapshot? {
        val title = getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: return null
        if (title.isBlank()) return null

        val artist = getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: "Unknown Artist"

        val album = getString(MediaMetadata.METADATA_KEY_ALBUM)
            ?: getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION)
            ?: ""

        val duration = getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0L)
        return TrackMetadataSnapshot(
            trackName = title.trim(),
            artistName = artist.trim().ifBlank { "Unknown Artist" },
            albumName = album.trim(),
            durationMs = duration,
        )
    }
}
