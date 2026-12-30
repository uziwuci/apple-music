package com.applemusicstats.app.ui.history

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.applemusicstats.app.data.api.ApiClient
import com.applemusicstats.app.data.api.ApiException
import com.applemusicstats.app.data.model.PlayHistoryItem
import com.applemusicstats.app.ui.components.SectionCard
import com.applemusicstats.app.ui.components.TrackArtwork
import com.applemusicstats.app.util.Formatters
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HistoryUiState(
    val query: String = "",
    val items: List<PlayHistoryItem> = emptyList(),
    val page: Int = 1,
    val total: Int = 0,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val error: String? = null,
    val isUnconfigured: Boolean = false,
    val feedbackMessage: String? = null,
)

class HistoryViewModel(
    private val apiClient: ApiClient,
) : ViewModel() {

    private val _uiState = MutableStateFlow(HistoryUiState())
    val uiState: StateFlow<HistoryUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null

    fun loadFirstPage(refresh: Boolean = false) {
        val query = _uiState.value.query
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = !refresh && it.items.isEmpty(),
                    isRefreshing = refresh,
                    error = null,
                )
            }
            try {
                val res = apiClient.getHistory(page = 1, limit = 30, query = query)
                _uiState.update {
                    it.copy(
                        items = res.items,
                        page = res.page,
                        total = res.total,
                        hasMore = res.hasMore,
                        isLoading = false,
                        isRefreshing = false,
                        error = null,
                        isUnconfigured = false,
                    )
                }
            } catch (e: ApiException) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        error = e.message,
                        isUnconfigured = e.isUnconfigured,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        error = e.localizedMessage ?: "加载播放记录失败",
                    )
                }
            }
        }
    }

    fun loadNextPage() {
        val current = _uiState.value
        if (current.isLoadingMore || current.isLoading || !current.hasMore) return
        val nextPage = current.page + 1

        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMore = true) }
            try {
                val res = apiClient.getHistory(page = nextPage, limit = 30, query = current.query)
                _uiState.update { state ->
                    val existingIds = state.items.mapTo(HashSet()) { it.id }
                    val merged = state.items + res.items.filter { it.id !in existingIds }
                    state.copy(
                        items = merged,
                        page = res.page,
                        total = res.total,
                        hasMore = res.hasMore,
                        isLoadingMore = false,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingMore = false,
                        feedbackMessage = e.localizedMessage ?: "加载更多失败",
                    )
                }
            }
        }
    }

    fun onQueryChanged(newQuery: String) {
        _uiState.update { it.copy(query = newQuery) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(350)
            loadFirstPage(refresh = true)
        }
    }

    fun submitSearchNow() {
        searchJob?.cancel()
        loadFirstPage(refresh = true)
    }

    fun deleteItem(item: PlayHistoryItem) {
        viewModelScope.launch {
            try {
                apiClient.deleteHistory(item.id)
                _uiState.update { state ->
                    state.copy(
                        items = state.items.filterNot { it.id == item.id },
                        total = (state.total - 1).coerceAtLeast(0),
                        feedbackMessage = "已删除《${item.trackName}》",
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(feedbackMessage = e.localizedMessage ?: "删除失败")
                }
            }
        }
    }

    fun clearFeedback() {
        _uiState.update { it.copy(feedbackMessage = null) }
    }

    companion object {
        fun factory(apiClient: ApiClient): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return HistoryViewModel(apiClient) as T
                }
            }
    }
}

private sealed interface HistoryListEntry {
    data class DateHeader(val title: String) : HistoryListEntry
    data class TrackRow(
        val item: PlayHistoryItem,
        val isFirstInGroup: Boolean,
        val isLastInGroup: Boolean,
    ) : HistoryListEntry
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    refreshSignal: Int,
    onNavigateToSettings: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    var pendingDelete by remember { mutableStateOf<PlayHistoryItem?>(null) }

    LaunchedEffect(refreshSignal) {
        viewModel.loadFirstPage(refresh = state.items.isNotEmpty())
    }

    LaunchedEffect(state.feedbackMessage) {
        val msg = state.feedbackMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearFeedback()
        }
    }

    // Group items by localized date header: 今天 / 昨天 / YYYY年M月D日
    val groupedEntries = remember(state.items) {
        val grouped = LinkedHashMap<String, MutableList<PlayHistoryItem>>()
        state.items.forEach { item ->
            val header = Formatters.formatDateGroupHeader(item.playedAt)
            grouped.getOrPut(header) { mutableListOf() }.add(item)
        }
        buildList {
            grouped.forEach { (header, groupItems) ->
                add(HistoryListEntry.DateHeader(header))
                groupItems.forEachIndexed { idx, item ->
                    add(
                        HistoryListEntry.TrackRow(
                            item = item,
                            isFirstInGroup = idx == 0,
                            isLastInGroup = idx == groupItems.lastIndex,
                        ),
                    )
                }
            }
        }
    }

    // Trigger pagination when scrolled close to end
    val shouldLoadMore by remember {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val totalItems = listState.layoutInfo.totalItemsCount
            totalItems > 0 && lastVisible >= totalItems - 5
        }
    }

    LaunchedEffect(shouldLoadMore, state.hasMore, state.isLoadingMore) {
        if (shouldLoadMore && state.hasMore && !state.isLoadingMore && !state.isLoading) {
            viewModel.loadNextPage()
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除此条记录？") },
            text = {
                Text("将从云端 D1 数据库永久删除《${target.trackName}》（${target.artistName}）在 ${Formatters.formatShortDateTime(target.playedAt)} 的播放记录。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteItem(target)
                        pendingDelete = null
                    },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("取消")
                }
            },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Top title + search box
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        text = "播放记录",
                        style = MaterialTheme.typography.headlineLarge,
                    )
                    if (state.total > 0) {
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                text = "共 ${state.total} 条",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = state.query,
                    onValueChange = viewModel::onQueryChanged,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜索歌名、歌手或专辑") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = "搜索",
                        )
                    },
                    trailingIcon = {
                        if (state.query.isNotEmpty()) {
                            IconButton(onClick = { viewModel.onQueryChanged("") }) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "清除搜索",
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            keyboardController?.hide()
                            viewModel.submitSearchNow()
                        },
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                )
            }

            PullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = { viewModel.loadFirstPage(refresh = true) },
                modifier = Modifier.weight(1f),
            ) {
                when {
                    state.isLoading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }

                    state.isUnconfigured -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            SectionCard {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = "尚未配置云端连接",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Button(
                                        onClick = onNavigateToSettings,
                                        shape = RoundedCornerShape(14.dp),
                                    ) {
                                        Text("前往设置")
                                    }
                                }
                            }
                        }
                    }

                    state.error != null && state.items.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            SectionCard {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = state.error.orEmpty(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    Button(
                                        onClick = { viewModel.loadFirstPage(refresh = true) },
                                        shape = RoundedCornerShape(14.dp),
                                    ) {
                                        Text("重试")
                                    }
                                }
                            }
                        }
                    }

                    groupedEntries.isEmpty() -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = if (state.query.isBlank()) "暂无播放记录，下拉刷新试试" else "没有找到匹配的曲目",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    else -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        ) {
                            itemsIndexed(
                                items = groupedEntries,
                                key = { _, entry ->
                                    when (entry) {
                                        is HistoryListEntry.DateHeader -> "hdr:${entry.title}"
                                        is HistoryListEntry.TrackRow -> "row:${entry.item.id}"
                                    }
                                },
                            ) { _, entry ->
                                when (entry) {
                                    is HistoryListEntry.DateHeader -> {
                                        Text(
                                            text = entry.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(top = 14.dp, bottom = 8.dp, start = 4.dp),
                                        )
                                    }

                                    is HistoryListEntry.TrackRow -> {
                                        HistoryTrackCardRow(
                                            entry = entry,
                                            onRequestDelete = { pendingDelete = entry.item },
                                        )
                                    }
                                }
                            }

                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 18.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    when {
                                        state.isLoadingMore -> {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(24.dp),
                                                strokeWidth = 2.5.dp,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }

                                        state.hasMore -> {
                                            TextButton(onClick = viewModel::loadNextPage) {
                                                Text("加载更多")
                                            }
                                        }

                                        else -> {
                                            Text(
                                                text = "已显示全部记录",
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
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryTrackCardRow(
    entry: HistoryListEntry.TrackRow,
    onRequestDelete: () -> Unit,
) {
    val item = entry.item
    var menuExpanded by remember { mutableStateOf(false) }

    val shape = RoundedCornerShape(
        topStart = if (entry.isFirstInGroup) 18.dp else 0.dp,
        topEnd = if (entry.isFirstInGroup) 18.dp else 0.dp,
        bottomStart = if (entry.isLastInGroup) 18.dp else 0.dp,
        bottomEnd = if (entry.isLastInGroup) 18.dp else 0.dp,
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .combinedClickable(
                onClick = {},
                onLongClick = onRequestDelete,
            ),
        color = MaterialTheme.colorScheme.surface,
        shape = shape,
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 11.dp, bottom = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrackArtwork(
                    url = item.artworkUrl,
                    contentDescription = item.trackName,
                    size = 48.dp,
                    cornerRadius = 11.dp,
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.trackName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = listOf(item.artistName, item.albumName)
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = Formatters.formatClockTime(item.playedAt),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = Formatters.formatTrackLength(item.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "更多操作",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("删除此条记录", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onRequestDelete()
                            },
                        )
                    }
                }
            }

            if (!entry.isLastInGroup) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = 74.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                )
            }
        }
    }
}
