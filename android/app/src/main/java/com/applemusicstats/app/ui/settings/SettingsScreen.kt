package com.applemusicstats.app.ui.settings

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebStorage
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.applemusicstats.app.data.api.ApiClient
import com.applemusicstats.app.data.model.ConfigResponse
import com.applemusicstats.app.data.model.SyncLogItem
import com.applemusicstats.app.data.model.SyncResponse
import com.applemusicstats.app.data.model.UpdateConfigRequest
import com.applemusicstats.app.data.prefs.ConnectionSettings
import com.applemusicstats.app.data.prefs.SettingsRepository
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
    val manualDevToken: String = "",
    val manualUserToken: String = "",
    val isSavingManualTokens: Boolean = false,
    val selectedLang: String = "ja",
    val selectedTimezoneOffset: Int = 8,
    val isSavingPrefs: Boolean = false,
    val isSyncingNow: Boolean = false,
    val lastSyncResult: SyncResponse? = null,
    val isExporting: Boolean = false,
    val isImporting: Boolean = false,
    val snackbarMessage: String? = null,
)

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val apiClient: ApiClient,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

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

    fun onManualDevTokenChange(value: String) {
        _uiState.update { it.copy(manualDevToken = value) }
    }

    fun onManualUserTokenChange(value: String) {
        _uiState.update { it.copy(manualUserToken = value) }
    }

    fun onLangSelected(lang: String) {
        _uiState.update { it.copy(selectedLang = lang) }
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
                        selectedLang = config.apiLang,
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
                        selectedLang = config.apiLang,
                        selectedTimezoneOffset = config.timezoneOffset.toInt(),
                        connectionOk = true,
                    )
                }
            } catch (_: Exception) {
                // Keep quiet on passive refresh; explicit button surfaces errors.
            }
        }
    }

    fun saveManualTokens(onUpdated: () -> Unit) {
        val devToken = _uiState.value.manualDevToken.trim()
        val userToken = _uiState.value.manualUserToken.trim()
        if (devToken.isBlank() && userToken.isBlank()) {
            _uiState.update { it.copy(snackbarMessage = "请至少输入一个 Token") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSavingManualTokens = true) }
            try {
                apiClient.updateConfig(
                    UpdateConfigRequest(
                        appleDevToken = devToken.ifBlank { null },
                        appleUserToken = userToken.ifBlank { null },
                    ),
                )
                val refreshed = apiClient.getConfig()
                _uiState.update {
                    it.copy(
                        isSavingManualTokens = false,
                        manualDevToken = "",
                        manualUserToken = "",
                        remoteConfig = refreshed,
                        snackbarMessage = "手动 Token 已上传到云端",
                    )
                }
                onUpdated()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSavingManualTokens = false,
                        snackbarMessage = e.localizedMessage ?: "上传 Token 失败",
                    )
                }
            }
        }
    }

    fun savePreferences(onUpdated: () -> Unit) {
        val lang = _uiState.value.selectedLang
        val tz = _uiState.value.selectedTimezoneOffset.toDouble()
        viewModelScope.launch {
            _uiState.update { it.copy(isSavingPrefs = true) }
            try {
                apiClient.updateConfig(
                    UpdateConfigRequest(
                        apiLang = lang,
                        timezoneOffset = tz,
                    ),
                )
                val refreshed = apiClient.getConfig()
                _uiState.update {
                    it.copy(
                        isSavingPrefs = false,
                        remoteConfig = refreshed,
                        snackbarMessage = "语言与时区偏好已更新",
                    )
                }
                onUpdated()
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSavingPrefs = false,
                        snackbarMessage = e.localizedMessage ?: "保存偏好失败",
                    )
                }
            }
        }
    }

    fun triggerSyncNow(onSynced: () -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingNow = true, lastSyncResult = null) }
            try {
                val syncRes = apiClient.triggerSync()
                val refreshedConfig = runCatching { apiClient.getConfig() }.getOrNull()
                _uiState.update {
                    it.copy(
                        isSyncingNow = false,
                        lastSyncResult = syncRes,
                        remoteConfig = refreshedConfig ?: it.remoteConfig,
                        snackbarMessage = syncRes.message,
                    )
                }
                if (syncRes.ok) {
                    onSynced()
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSyncingNow = false,
                        snackbarMessage = e.localizedMessage ?: "同步请求失败",
                    )
                }
            }
        }
    }

    fun clearWebViewCookies() {
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        }
        _uiState.update {
            it.copy(snackbarMessage = "已清除内置浏览器登录 Cookie 与缓存，下次打开需重新登录 Apple ID")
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
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SettingsViewModel(settingsRepository, apiClient) as T
            }
        }
    }
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    refreshSignal: Int,
    onOpenTokenWebView: () -> Unit,
    onDataMutated: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var secretVisible by remember { mutableStateOf(false) }
    var manualPasteExpanded by remember { mutableStateOf(false) }
    var logsExpanded by remember { mutableStateOf(true) }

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
                        text = "云端配置、Apple Music Token 与数据管理",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 1. 云端连接配置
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

            // 2. Apple Music Token 管理（核心功能）
            item {
                SectionCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Apple Music Token 管理",
                                style = MaterialTheme.typography.titleLarge,
                            )
                            val cfg = state.remoteConfig
                            val configured = cfg?.hasDevToken == true && cfg.hasUserToken
                            Surface(
                                color = if (configured) {
                                    SuccessGreen.copy(alpha = 0.15f)
                                } else {
                                    WarningAmber.copy(alpha = 0.16f)
                                },
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text(
                                    text = if (configured) "已配置" else "待提取",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (configured) SuccessGreen else WarningAmber,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }

                        state.remoteConfig?.let { cfg ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                        shape = RoundedCornerShape(12.dp),
                                    )
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Dev Token：${cfg.devTokenPreview ?: "未配置"}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    text = "User Token：${cfg.userTokenPreview ?: "未配置"}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }

                        Button(
                            onClick = onOpenTokenWebView,
                            enabled = state.workerUrl.isNotBlank() && state.apiSecret.isNotBlank(),
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp),
                        ) {
                            Icon(
                                imageVector = AppIcons.Key,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "一键登录并自动提取 Token",
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }

                        if (state.workerUrl.isBlank() || state.apiSecret.isBlank()) {
                            Text(
                                text = "请先保存上方的 Worker 地址和 API_SECRET 后再提取 Token。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier
                                    .clickable { manualPasteExpanded = !manualPasteExpanded }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "手动粘贴 Token（兜底）",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Icon(
                                    imageVector = if (manualPasteExpanded) {
                                        Icons.Filled.KeyboardArrowUp
                                    } else {
                                        Icons.Filled.KeyboardArrowDown
                                    },
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            TextButton(onClick = viewModel::clearWebViewCookies) {
                                Text(
                                    text = "清除登录 Cookie",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        AnimatedVisibility(visible = manualPasteExpanded) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedTextField(
                                    value = state.manualDevToken,
                                    onValueChange = viewModel::onManualDevTokenChange,
                                    label = { Text("Apple Developer Token (JWT)") },
                                    placeholder = { Text("不含或含 Bearer 前缀均可") },
                                    maxLines = 3,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = state.manualUserToken,
                                    onValueChange = viewModel::onManualUserTokenChange,
                                    label = { Text("Media-User-Token") },
                                    placeholder = { Text("从浏览器请求头中复制") },
                                    maxLines = 3,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedButton(
                                    onClick = { viewModel.saveManualTokens(onUpdated = onDataMutated) },
                                    enabled = !state.isSavingManualTokens,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (state.isSavingManualTokens) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                    }
                                    Text("上传手动 Token 到云端")
                                }
                            }
                        }
                    }
                }
            }

            // 3. 同步与偏好
            item {
                SectionCard {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "同步与偏好",
                            style = MaterialTheme.typography.titleLarge,
                        )

                        Text(
                            text = "曲目元数据语言 (api_lang)",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "ja" to "日本語 (ja)",
                                "zh-Hans-CN" to "简体中文",
                                "en-US" to "English",
                            ).forEach { (code, label) ->
                                val selected = state.selectedLang == code
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.onLangSelected(code) },
                                    label = { Text(label) },
                                    leadingIcon = if (selected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }

                        Text(
                            text = "统计时区偏移（自然周按周一 00:00 切分）",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(8, 9, 0, -8).forEach { preset ->
                                    FilterChip(
                                        selected = state.selectedTimezoneOffset == preset,
                                        onClick = { viewModel.onTimezoneChanged(preset) },
                                        label = { Text(Formatters.formatTimezoneLabel(preset.toDouble())) },
                                    )
                                }
                            }
                        }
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
                                text = "当前：${Formatters.formatTimezoneLabel(state.selectedTimezoneOffset.toDouble())}",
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

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = { viewModel.savePreferences(onUpdated = onDataMutated) },
                                enabled = !state.isSavingPrefs,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (state.isSavingPrefs) "保存中..." else "保存偏好")
                            }
                            Button(
                                onClick = { viewModel.triggerSyncNow(onSynced = onDataMutated) },
                                enabled = !state.isSyncingNow,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                if (state.isSyncingNow) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                } else {
                                    Icon(
                                        imageVector = AppIcons.Sync,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("立即同步")
                            }
                        }

                        state.lastSyncResult?.let { res ->
                            Surface(
                                color = if (res.ok) {
                                    SuccessGreen.copy(alpha = 0.14f)
                                } else {
                                    MaterialTheme.colorScheme.errorContainer
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = res.message,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    if (res.latestTracks.isNotEmpty()) {
                                        Text(
                                            text = "最新曲目：${res.latestTracks.joinToString(" / ")}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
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
                                        text = "暂无同步日志",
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
private fun SyncLogRow(log: SyncLogItem) {
    val (badgeLabel, badgeColor) = when (log.status) {
        "success" -> "成功" to SuccessGreen
        "token_expired" -> "Token过期" to MaterialTheme.colorScheme.error
        else -> "异常" to WarningAmber
    }
    val triggerText = if (log.triggerType == "cron") "定时" else "手动"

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
