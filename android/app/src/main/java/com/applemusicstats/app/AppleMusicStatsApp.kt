package com.applemusicstats.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.applemusicstats.app.data.api.ApiClient
import com.applemusicstats.app.data.prefs.SettingsRepository
import com.applemusicstats.app.scrobble.PendingScrobbleStore
import com.applemusicstats.app.scrobble.ScrobbleRepository

class AppleMusicStatsApp : Application(), ImageLoaderFactory {

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var apiClient: ApiClient
        private set

    lateinit var pendingScrobbleStore: PendingScrobbleStore
        private set

    lateinit var scrobbleRepository: ScrobbleRepository
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(this)
        apiClient = ApiClient(settingsRepository)
        pendingScrobbleStore = PendingScrobbleStore(this)
        scrobbleRepository = ScrobbleRepository(
            context = this,
            store = pendingScrobbleStore,
            apiClient = apiClient,
        )
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("artwork_cache"))
                    .maxSizeBytes(50L * 1024 * 1024)
                    .build()
            }
            .respectCacheHeaders(false)
            .crossfade(true)
            .build()
    }
}
