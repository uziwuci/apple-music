package com.applemusicstats.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.applemusicstats.app.ui.AppleMusicStatsRoot
import com.applemusicstats.app.ui.theme.AppleMusicStatsTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as AppleMusicStatsApp
        setContent {
            AppleMusicStatsTheme {
                AppleMusicStatsRoot(
                    settingsRepository = app.settingsRepository,
                    apiClient = app.apiClient,
                    scrobbleRepository = app.scrobbleRepository,
                )
            }
        }
    }
}
