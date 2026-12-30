package com.applemusicstats.app.scrobble

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Shared in-process state bridge between AppleMusicListenerService and Compose UI screens.
 */
object ListeningStatusHolder {
    private val _liveState = MutableStateFlow(LiveListeningState())
    val liveState: StateFlow<LiveListeningState> = _liveState.asStateFlow()

    private val _scrobbleSuccessSignal = MutableStateFlow(0)
    val scrobbleSuccessSignal: StateFlow<Int> = _scrobbleSuccessSignal.asStateFlow()

    fun updateState(state: LiveListeningState) {
        _liveState.value = state
    }

    fun updateServiceConnected(connected: Boolean) {
        _liveState.update { it.copy(isServiceConnected = connected) }
    }

    fun notifyScrobbleUploaded() {
        _scrobbleSuccessSignal.update { it + 1 }
    }
}
