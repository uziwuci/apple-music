package com.applemusicstats.app.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.applemusicstats.app.data.api.ApiClient
import com.applemusicstats.app.data.model.ConfigResponse
import com.applemusicstats.app.data.model.SyncLogItem
import com.applemusicstats.app.data.model.UpdateConfigRequest
import com.applemusicstats.app.data.prefs.ConnectionSettings
import com.applemusicstats.app.data.prefs.SettingsRepository
import com.applemusicstats.app.scrobble.ListeningStatusHolder
import com.applemusicstats.app.scrobble.LiveListeningState
import com.applemusicstats.app.scrobble.ScrobbleRepository
import com.applemusicstats.app.ui.components.SectionCard
import com.applemusicstats.app.ui.theme.AppIcons
import com.applemusicstats.app.ui.theme.SuccessGreen
import com.applemusicstats.app.ui.theme.WarningAmber
import com.applemusicstats.app.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SettingsUiState(
    val workerUrl: String = "",
    val apiSecret: String = "",
    val isTestingConnection: Boolean = false,
    val connectionMessage: String? = null,
    val connectionOk: Boolean? = null,
    val remoteConfig: ConfigResponse? = null,
    val selectedTimezoneOffset: Int = 8,
    val isSavingPrefs: Boolean = false,
    val isFlushingQueue: Boolean = false,
    val isExporting: Boolean = false,
    val isImporting: Boolean = false,
    val snackbarMessage: String? = null,
)

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val apiClient: ApiClient,
    private val scrobbleRepository: ScrobbleRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    val liveListeningState: StateFlow<LiveListeningState> = ListeningStatusHolder.liveState
    val pendingQueueCount: StateFlow<Int> = scrobbleRepository.pendingCountFlow
    val lastQueueError: StateFlow<String?> = scrobbleRepository.lastUploadErrorFlow

    init {
        viewModelScope.launch {
            val saved = settingsRepository.getConnectionSettings()
            _uiState.update {
                it.copy(
                    workerUrl = saved.workerUrl,
                    apiSecret = saved.apiSecret,
                )
            }
            if (saved.isConfigured) {
                loadRemoteConfig()
            }
        }
    }

    fun onWorkerUrlChange(value: String) {
        _uiState.update { it.copy(workerUrl = value) }
    }

    fun onApiSecretChange(value: String) {
        _uiState.update { it.copy(apiSecret = value) }
    }

    fun onTimezoneChanged(offset: Int) {
        _uiState.update { it.copy(selectedTimezoneOffset = offset.coerceIn(-12, 14)) }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun saveAndTestConnection(onConnected: () -> Unit) {
        val url = _uiState.value.workerUrl.trim().trimEnd('/')
        val secret = _uiState.value.apiSecret.trim()
        if (url.isBlank() || secret.isBlank()) {
            _uiState.update {
                it.copy(
                    connectionOk = false,
                    connectionMessage = "请完整填写 Worker 地址与 API_SECRET",
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isTestingConnection = true,
                    connectionMessage = null,
                    connectionOk = null,
                )
            }
            try {
                settingsRepository.saveConnectionSettings(url, secret)
                val config = apiClient.getConfig(ConnectionSettings(url, secret))
                _uiState.update {
                    it.copy(
                        workerUrl = url,
                        apiSecret = secret,
                        isTestingConnection = false,
                        connectionOk = true,
                        connectionMessage = "连接成功！已读取云端配置与最近 ${config.syncLogs.size} 条同步日志",
                        remoteConfig = config,
                        selectedTimezoneOffset = config.timezoneOffset.toInt(),
                    )
                }
                onConnected()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isTestingConnection = false,
                        connectionOk = false,
                        connectionMessage = e.localizedMessage ?: "连接测试失败",
                    )
                }
            }
        }
    }

    fun loadRemoteConfig() {
        viewModelScope.launch {
            try {
                val config = apiClient.getConfig()
                _uiState.update {
                    it.copy(
                        remoteConfig = config,
                        selectedTimezoneOffset = config.timezoneOffset.toInt(),
                        connectionOk = true,
                    )
                }
            } catch (_: Exception) {
                // Keep quiet on passive refresh; explicit button surfaces errors.
            }
        }
    }

    fun flushPendingQueue(onUploaded: () -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isFlushingQueue = true) }
            val result = scrobbleRepository.flushQueue()
            val refreshed = runCatching { apiClient.getConfig() }.getOrNull()
            _uiState.update {
                it.copy(
                    isFlushingQueue = false,
                    remoteConfig = refreshed ?: it.remoteConfig,
                    snackbarMessage = result.message,
                )
            }
            if (result.ok && result.uploadedCount > 0) {
                onUploaded()
            }
        }
    }

    fun savePreferences(onUpdated: () -> Unit) {
        val tz = _uiState.value.selectedTimezoneOffset.toDouble()
        viewModelScope.launch {
            _uiState.update { it.copy(isSavingPrefs = true) }
            try {
                apiClient.updateConfig(UpdateConfigRequest(timezoneOffset = tz))
                val refreshed = apiClient.getConfig()
                _uiState.update {
                    it.copy(
                        isSavingPrefs = false,
                        remoteConfig = refreshed,
                        snackbarMessage = "统计时区已更新为 ${Formatters.formatTimezoneLabel(tz)}",
                    )
                }
                onUpdated()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSavingPrefs = false,
                        snackbarMessage = e.localizedMessage ?: "保存时区失败",
                    )
                }
            }
        }
    }

    fun exportJsonToUri(context: Context, uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true) }
            try {
                val jsonPayload = apiClient.exportHistoryJson()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(jsonPayload.toByteArray(Charsets.UTF_8))
                    } ?: error("无法写入目标文件")
                }
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        snackbarMessage = "JSON 备份导出成功",
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        snackbarMessage = "导出失败：${e.localizedMessage ?: "未知错误"}",
                    )
                }
            }
        }
    }

    fun importFileFromUri(context: Context, uri: Uri, onImported: () -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true) }
            try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: error("无法读取所选文件")
                }
                val trimmed = text.trimStart()
                val isJson = trimmed.startsWith("{") || trimmed.startsWith("[")
                val result = apiClient.importData(text, isJson = isJson)
                _uiState.update {
                    it.copy(
                        isImporting = false,
                        snackbarMessage = "导入完成（${result.format.uppercase()}）：共解析 ${result.totalParsed} 条，新增 ${result.importedCount} 条，过滤跳过 ${result.skippedShortCount} 条，去重 ${result.duplicateCount} 条",
                    )
                }
                onImported()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isImporting = false,
                        snackbarMessage = "导入失败：${e.localizedMessage ?: "未知错误"}",
                    )
                }
            }
        }
    }

    companion object {
        fun factory(
            settingsRepository: SettingsRepository,
            apiClient: ApiClient,
            scrobbleRepository: ScrobbleRepository,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SettingsViewModel(settingsRepository, apiClient, scrobbleRepository) as T
            }
        }
    }
}

private fun isNotificationListenerEnabled(context: Context): Boolean {
    return NotificationManagerCompat
        .getEnabledListenerPackages(context)
        .contains(context.packageName)
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(PowerManager::class.java) ?: return false
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun openNotificationListenerSettings(context: Context) {
    val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

@SuppressLint("BatteryLife")
private fun openBatteryOptimizationSettings(context: Context) {
    val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val openedDirect = runCatching { context.startActivity(directIntent) }.isSuccess
    if (!openedDirect) {
        val listIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openedList = runCatching { context.startActivity(listIntent) }.isSuccess
        if (!openedList) {
            val detailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(detailsIntent) }
        }
    }
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    refreshSignal: Int,
    onDataMutated: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val liveState by viewModel.liveListeningState.collectAsStateWithLifecycle()
    val pendingCount by viewModel.pendingQueueCount.collectAsStateWithLifecycle()
    val lastQueueError by viewModel.lastQueueError.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    var secretVisible by remember { mutableStateOf(false) }
    var logsExpanded by remember { mutableStateOf(true) }
    var notificationEnabled by remember { mutableStateOf(isNotificationListenerEnabled(context)) }
    var batteryIgnored by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }

    // Re-check system permissions immediately whenever returning from system Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationEnabled = isNotificationListenerEnabled(context)
                batteryIgnored = isIgnoringBatteryOptimizations(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(refreshSignal) {
        if (state.workerUrl.isNotBlank() && state.apiSecret.isNotBlank()) {
            viewModel.loadRemoteConfig()
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            viewModel.exportJsonToUri(context, uri)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.importFileFromUri(context, uri, onImported = onDataMutated)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(modifier = Modifier.padding(top = 4.dp)) {
                    Text(
                        text = "设置",
                        style = MaterialTheme.typography.headlineLarge,
                    )
                    Text(
                        text = "本地媒体会话监听、云端推送与数据管理（v2.0.0）",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 1. 本地监听状态卡片（v2.0.0 核心，取代旧版 Token 管理）
            item {
                LocalListeningStatusCard(
                    notificationEnabled = notificationEnabled,
                    batteryIgnored = batteryIgnored,
                    liveState = liveState,
                    pendingCount = pendingCount,
                    lastQueueError = lastQueueError,
                    isFlushing = state.isFlushingQueue,
                    onOpenNotificationSettings = { openNotificationListenerSettings(context) },
                    onOpenBatterySettings = { openBatteryOptimizationSettings(context) },
                    onFlushQueue = { viewModel.flushPendingQueue(onUploaded = onDataMutated) },
                )
            }

            // 2. 云端连接配置
            item {
                SectionCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "云端连接配置",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        OutlinedTextField(
                            value = state.workerUrl,
                            onValueChange = viewModel::onWorkerUrlChange,
                            label = { Text("Cloudflare Worker 地址") },
                            placeholder = { Text("https://apple-music-stats-worker.xxx.workers.dev") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = state.apiSecret,
                            onValueChange = viewModel::onApiSecretChange,
                            label = { Text("API_SECRET (X-API-Key)") },
                            placeholder = { Text("输入你在 Worker 配置的密钥") },
                            singleLine = true,
                            visualTransformation = if (secretVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(onClick = { secretVisible = !secretVisible }) {
                                    Icon(
                                        imageVector = Icons.Filled.Lock,
                                        contentDescription = if (secretVisible) "隐藏密钥" else "显示密钥",
                                        tint = if (secretVisible) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Button(
                            onClick = { viewModel.saveAndTestConnection(onConnected = onDataMutated) },
                            enabled = !state.isTestingConnection,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (state.isTestingConnection) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text("保存并测试连接")
                        }

                        state.connectionMessage?.let { msg ->
                            val isOk = state.connectionOk == true
                            Surface(
                                color = if (isOk) {
                                    SuccessGreen.copy(alpha = 0.14f)
                                } else {
                                    MaterialTheme.colorScheme.errorContainer
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isOk) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    },
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 3. 统计时区偏好
            item {
                SectionCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "统计时区偏好",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            text = "用于自然周（周一 00:00 起算）及 24 小时活跃分布统计",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(8, 9, 0, -8).forEach { preset ->
                                FilterChip(
                                    selected = state.selectedTimezoneOffset == preset,
                                    onClick = { viewModel.onTimezoneChanged(preset) },
                                    label = { Text(Formatters.formatTimezoneLabel(preset.toDouble())) },
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { viewModel.onTimezoneChanged(state.selectedTimezoneOffset - 1) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Text("-1h")
                                }
                                Text(
                                    text = Formatters.formatTimezoneLabel(state.selectedTimezoneOffset.toDouble()),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                OutlinedButton(
                                    onClick = { viewModel.onTimezoneChanged(state.selectedTimezoneOffset + 1) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                ) {
                                    Text("+1h")
                                }
                            }
                            OutlinedButton(
                                onClick = { viewModel.savePreferences(onUpdated = onDataMutated) },
                                enabled = !state.isSavingPrefs,
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text(if (state.isSavingPrefs) "保存中..." else "保存时区")
                            }
                        }
                    }
                }
            }

            // 4. 数据工具
            item {
                SectionCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "数据工具",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            text = "支持导出完整听歌记录 JSON 备份，或导入苹果隐私官网导出的 Apple Music - Play History Daily Tracks.csv（以及本系统导出的 JSON 备份）。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { exportLauncher.launch("apple-music-history-backup.json") },
                                enabled = !state.isExporting,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = AppIcons.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (state.isExporting) "导出中..." else "导出 JSON")
                            }
                            OutlinedButton(
                                onClick = {
                                    importLauncher.launch(
                                        arrayOf(
                                            "text/csv",
                                            "text/comma-separated-values",
                                            "text/plain",
                                            "application/json",
                                            "*/*",
                                        ),
                                    )
                                },
                                enabled = !state.isImporting,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = AppIcons.UploadFile,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (state.isImporting) "导入中..." else "导入 CSV/JSON")
                            }
                        }
                    }
                }
            }

            // 5. 最近 20 条云端同步日志
            item {
                val logs = state.remoteConfig?.syncLogs.orEmpty()
                SectionCard {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { logsExpanded = !logsExpanded },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "云端同步日志（最近 ${logs.size} 条）",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { viewModel.loadRemoteConfig() },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = "刷新日志",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Icon(
                                    imageVector = if (logsExpanded) {
                                        Icons.Filled.KeyboardArrowUp
                                    } else {
                                        Icons.Filled.KeyboardArrowDown
                                    },
                                    contentDescription = null,
                                )
                            }
                        }

                        AnimatedVisibility(visible = logsExpanded) {
                            Column(modifier = Modifier.padding(top = 8.dp)) {
                                if (logs.isEmpty()) {
                                    Text(
                                        text = "暂无云端推送日志，播放 Apple Music 达标后将自动记录",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 12.dp),
                                    )
                                } else {
                                    logs.forEachIndexed { idx, log ->
                                        SyncLogRow(log = log)
                                        if (idx < logs.lastIndex) {
                                            HorizontalDivider(
                                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun LocalListeningStatusCard(
    notificationEnabled: Boolean,
    batteryIgnored: Boolean,
    liveState: LiveListeningState,
    pendingCount: Int,
    lastQueueError: String?,
    isFlushing: Boolean,
    onOpenNotificationSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onFlushQueue: () -> Unit,
) {
    SectionCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "本地监听状态",
                    style = MaterialTheme.typography.titleLarge,
                )
                val ready = notificationEnabled && liveState.isServiceConnected
                Surface(
                    color = if (ready) SuccessGreen.copy(alpha = 0.16f) else WarningAmber.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        text = when {
                            ready -> "监听运行中"
                            notificationEnabled -> "等待系统绑定"
                            else -> "未授权"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (ready) SuccessGreen else WarningAmber,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }

            // 权限行 1：通知使用权
            PermissionStatusRow(
                title = "通知使用权（监听 Apple Music 媒体会话）",
                subtitle = if (notificationEnabled) {
                    "已授权，仅监听 com.apple.android.music"
                } else {
                    "未开启，点击前往系统设置勾选「乐迹统计」"
                },
                enabled = notificationEnabled,
                actionLabel = if (notificationEnabled) "查看" else "去开启",
                onClick = onOpenNotificationSettings,
            )

            // 权限行 2：电池优化 / 后台保活
            PermissionStatusRow(
                title = "电池优化 / 后台运行权限",
                subtitle = if (batteryIgnored) {
                    "已忽略电池优化，息屏听歌稳定计时"
                } else {
                    "建议设为「无限制」，避免系统杀后台断记"
                },
                enabled = batteryIgnored,
                actionLabel = if (batteryIgnored) "已优化" else "去设置",
                onClick = onOpenBatterySettings,
            )

            // 实时监听预览卡片
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(16.dp),
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        liveState.isPlaying -> SuccessGreen
                                        liveState.hasActiveTrack -> WarningAmber
                                        else -> MaterialTheme.colorScheme.outline
                                    },
                                ),
                        )
                        Text(
                            text = "实时监听预览",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (liveState.hasActiveTrack) {
                        val badgeText = when {
                            liveState.hasScrobbledCurrent -> "本次已上报 ✓"
                            liveState.isPlaying -> "播放计时中"
                            else -> "已暂停"
                        }
                        val badgeColor = when {
                            liveState.hasScrobbledCurrent -> SuccessGreen
                            liveState.isPlaying -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeColor,
                        )
                    }
                }

                if (liveState.hasActiveTrack) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = liveState.trackName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = listOf(liveState.artistName, liveState.albumName)
                                .filter { it.isNotBlank() }
                                .joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    val playedSec = liveState.accumulatedPlayedMs / 1000L
                    val thresholdSec = (liveState.thresholdMs / 1000L).coerceAtLeast(1L)
                    val totalText = if (liveState.durationMs > 0L) {
                        "（全曲 ${Formatters.formatTrackLength(liveState.durationMs)}）"
                    } else {
                        "（未知总时长，30s 触发）"
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "已累计 ${playedSec}s / 触发阈值 ${thresholdSec}s",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = totalText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    LinearProgressIndicator(
                        progress = { liveState.triggerProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = if (liveState.hasScrobbledCurrent) {
                            SuccessGreen
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        trackColor = MaterialTheme.colorScheme.outlineVariant,
                    )
                } else {
                    Text(
                        text = if (notificationEnabled) {
                            "正在等待 Apple Music 播放信号… 打开 Apple Music 播放任意歌曲后，此处会实时显示歌名与累计秒数。"
                        } else {
                            "请先开启上方「通知使用权」，开启后播放 Apple Music 即可自动记录并推送至云端。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                liveState.lastScrobbledTitle?.let { recentTitle ->
                    Text(
                        text = "最近触发：$recentTitle（${Formatters.formatShortDateTime(liveState.lastScrobbledAtMs)}）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // 本地离线队列与手动补传
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "待上传离线队列：$pendingCount 条",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = lastQueueError
                            ?: if (pendingCount > 0) "联网后将由 WorkManager 自动补传" else "所有记录均已同步至云端",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (lastQueueError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Button(
                    onClick = onFlushQueue,
                    enabled = !isFlushing,
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    if (isFlushing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            imageVector = AppIcons.CloudUpload,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("立即补传队列")
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(if (enabled) SuccessGreen else MaterialTheme.colorScheme.error),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = onClick,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = actionLabel,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun SyncLogRow(log: SyncLogItem) {
    val (badgeLabel, badgeColor) = when (log.status) {
        "success" -> "成功" to SuccessGreen
        "token_expired" -> "旧版Token过期" to MaterialTheme.colorScheme.error
        else -> "异常" to WarningAmber
    }
    val triggerText = when (log.triggerType) {
        "scrobble" -> "本地推送"
        "cron" -> "定时"
        "manual" -> "手动"
        else -> log.triggerType.ifBlank { "同步" }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    color = badgeColor.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Text(
                    text = "$triggerText · HTTP ${log.httpCode} · +${log.newTracksCount} 首",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = Formatters.formatShortDateTime(log.syncedAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (log.message.isNotBlank()) {
            Text(
                text = log.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
