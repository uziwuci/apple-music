package com.applemusicstats.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.applemusicstats.app.data.api.ApiClient
import com.applemusicstats.app.data.prefs.SettingsRepository
import com.applemusicstats.app.scrobble.ListeningStatusHolder
import com.applemusicstats.app.scrobble.ScrobbleRepository
import com.applemusicstats.app.ui.history.HistoryScreen
import com.applemusicstats.app.ui.history.HistoryViewModel
import com.applemusicstats.app.ui.settings.SettingsScreen
import com.applemusicstats.app.ui.settings.SettingsViewModel
import com.applemusicstats.app.ui.stats.StatsScreen
import com.applemusicstats.app.ui.stats.StatsViewModel
import com.applemusicstats.app.ui.theme.AppIcons

private object Routes {
    const val STATS = "stats"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
}

private data class BottomTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

@Composable
fun AppleMusicStatsRoot(
    settingsRepository: SettingsRepository,
    apiClient: ApiClient,
    scrobbleRepository: ScrobbleRepository,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()

    val statsViewModel: StatsViewModel = viewModel(factory = StatsViewModel.factory(apiClient))
    val historyViewModel: HistoryViewModel = viewModel(factory = HistoryViewModel.factory(apiClient))
    val settingsViewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(settingsRepository, apiClient, scrobbleRepository),
    )

    var dataRefreshSignal by rememberSaveable { mutableIntStateOf(0) }
    val scrobbleSignal by ListeningStatusHolder.scrobbleSuccessSignal.collectAsStateWithLifecycle()

    LaunchedEffect(scrobbleSignal) {
        if (scrobbleSignal > 0) {
            dataRefreshSignal++
        }
    }

    val bottomTabs = listOf(
        BottomTab(Routes.STATS, "统计", AppIcons.BarChart),
        BottomTab(Routes.HISTORY, "记录", AppIcons.History),
        BottomTab(Routes.SETTINGS, "设置", Icons.Filled.Settings),
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp,
            ) {
                bottomTabs.forEach { tab ->
                    val selected = backStackEntry?.destination?.hierarchy?.any {
                        it.route == tab.route
                    } == true
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            navController.navigate(tab.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.label,
                            )
                        },
                        label = { Text(tab.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            NavHost(
                navController = navController,
                startDestination = Routes.STATS,
            ) {
                composable(Routes.STATS) {
                    StatsScreen(
                        viewModel = statsViewModel,
                        refreshSignal = dataRefreshSignal,
                        onNavigateToSettings = {
                            navController.navigate(Routes.SETTINGS) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                    )
                }

                composable(Routes.HISTORY) {
                    HistoryScreen(
                        viewModel = historyViewModel,
                        refreshSignal = dataRefreshSignal,
                        onNavigateToSettings = {
                            navController.navigate(Routes.SETTINGS) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                    )
                }

                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        viewModel = settingsViewModel,
                        refreshSignal = dataRefreshSignal,
                        onDataMutated = {
                            dataRefreshSignal++
                        },
                    )
                }
            }
        }
    }
}
