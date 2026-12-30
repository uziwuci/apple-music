package com.applemusicstats.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "apple_music_stats_prefs",
)

data class ConnectionSettings(
    val workerUrl: String = "",
    val apiSecret: String = "",
) {
    val isConfigured: Boolean
        get() = workerUrl.isNotBlank() && apiSecret.isNotBlank()

    fun normalizedBaseUrl(): String {
        val trimmed = workerUrl.trim().trimEnd('/')
        return when {
            trimmed.isEmpty() -> ""
            trimmed.startsWith("https://") || trimmed.startsWith("http://") -> trimmed
            else -> "https://$trimmed"
        }
    }
}

class SettingsRepository(private val context: Context) {

    private object Keys {
        val WORKER_URL = stringPreferencesKey("worker_url")
        val API_SECRET = stringPreferencesKey("api_secret")
    }

    val connectionSettingsFlow: Flow<ConnectionSettings> = context.dataStore.data.map { prefs ->
        ConnectionSettings(
            workerUrl = prefs[Keys.WORKER_URL].orEmpty(),
            apiSecret = prefs[Keys.API_SECRET].orEmpty(),
        )
    }

    suspend fun getConnectionSettings(): ConnectionSettings {
        return connectionSettingsFlow.first()
    }

    suspend fun saveConnectionSettings(workerUrl: String, apiSecret: String) {
        val normalizedUrl = workerUrl.trim().trimEnd('/')
        val normalizedSecret = apiSecret.trim()
        context.dataStore.edit { prefs ->
            prefs[Keys.WORKER_URL] = normalizedUrl
            prefs[Keys.API_SECRET] = normalizedSecret
        }
    }
}
