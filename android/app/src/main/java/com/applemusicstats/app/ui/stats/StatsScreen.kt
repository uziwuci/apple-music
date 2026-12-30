package com.applemusicstats.app.ui.stats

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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.applemusicstats.app.data.api.ApiClient
import com.applemusicstats.app.data.api.ApiException
import com.applemusicstats.app.data.model.RankingSort
import com.applemusicstats.app.data.model.RankingTab
import com.applemusicstats.app.data.model.StatsRange
import com.applemusicstats.app.data.model.StatsResponse
import com.applemusicstats.app.data.model.TopAlbumStat
import com.applemusicstats.app.data.model.TopArtistStat
import com.applemusicstats.app.data.model.TopTrackStat
import com.applemusicstats.app.ui.components.HourlyDistributionChart
import com.applemusicstats.app.ui.components.MetricCard
import com.applemusicstats.app.ui.components.RankBadge
import com.applemusicstats.app.ui.components.SectionCard
import com.applemusicstats.app.ui.components.TokenExpiredBanner
import com.applemusicstats.app.ui.components.TrackArtwork
import com.applemusicstats.app.ui.components.TrendBarChart
import com.applemusicstats.app.util.Formatters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class StatsUiState(
    val range: StatsRange = StatsRange.WEEK,
    val rankingTab: RankingTab = RankingTab.TRACKS,
    val rankingSort: RankingSort = RankingSort.PLAYS,
    val stats: StatsResponse? = null,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val isUnconfigured: Boolean = false,
)

class StatsViewModel(
    private val apiClient: ApiClient,
) : ViewModel() {

    private val _uiState = MutableStateFlow(StatsUiState())
    val uiState: StateFlow<StatsUiState> = _uiState.asStateFlow()

    fun loadStats(refresh: Boolean = false) {
        val current = _uiState.value
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = !refresh && it.stats == null,
                    isRefreshing = refresh,
                    error = null,
                )
            }
            try {
                val response = apiClient.getStats(
                    range = current.range,
                    sort = current.rankingSort,
                )
                _uiState.update {
                    it.copy(
                        stats = response,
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
                        error = e.localizedMessage ?: "加载统计失败",
                    )
                }
            }
        }
    }

    fun selectRange(range: StatsRange) {
        if (_uiState.value.range == range) return
        _uiState.update { it.copy(range = range) }
        loadStats(refresh = true)
    }

    fun selectRankingTab(tab: RankingTab) {
        _uiState.update { it.copy(rankingTab = tab) }
    }

    fun selectRankingSort(sort: RankingSort) {
        if (_uiState.value.rankingSort == sort) return
        _uiState.update { it.copy(rankingSort = sort) }
        loadStats(refresh = true)
    }

    companion object {
        fun factory(apiClient: ApiClient): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return StatsViewModel(apiClient) as T
                }
            }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    viewModel: StatsViewModel,
    refreshSignal: Int,
    onNavigateToSettings: () -> Unit,
    onOpenTokenWebView: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(refreshSignal) {
        viewModel.loadStats(refresh = state.stats != null)
    }

    PullToRefreshBox(
        isRefreshing = state.isRefreshing,
        onRefresh = { viewModel.loadStats(refresh = true) },
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                StatsHeader(
                    lastSyncedAt = state.stats?.syncStatus?.lastSyncedAt,
                )
            }

            if (state.stats?.syncStatus?.tokenExpired == true) {
                item {
                    TokenExpiredBanner(onRenewClick = onOpenTokenWebView)
                }
            }

            item {
                RangeSelectorPills(
                    selected = state.range,
                    onSelect = viewModel::selectRange,
                )
            }

            when {
                state.isLoading -> {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 72.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }

                state.isUnconfigured -> {
                    item {
                        SectionCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "尚未连接云端 Worker",
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                Text(
                                    text = "请先在「设置」页填写你的 Cloudflare Worker 地址与 API_SECRET，并一键提取 Apple Music Token。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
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

                state.error != null && state.stats == null -> {
                    item {
                        SectionCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "无法获取统计数据",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = state.error.orEmpty(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { viewModel.loadStats(refresh = true) },
                                        shape = RoundedCornerShape(14.dp),
                                    ) {
                                        Text("重试")
                                    }
                                    TextButton(onClick = onNavigateToSettings) {
                                        Text("检查配置")
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    val stats = state.stats
                    if (stats != null) {
                        if (state.error != null) {
                            item {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = state.error.orEmpty(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    )
                                }
                            }
                        }

                        // 2x2 核心指标卡片
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    MetricCard(
                                        title = "总听歌时长",
                                        value = Formatters.formatTotalDuration(stats.totalDurationMs),
                                        subtitle = "预估累计播放时长",
                                        accent = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    MetricCard(
                                        title = "有效播次",
                                        value = "${stats.totalPlays}",
                                        subtitle = "次完整/增量记录",
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    MetricCard(
                                        title = "不同曲目",
                                        value = "${stats.uniqueTracks}",
                                        subtitle = "首独立歌曲",
                                        modifier = Modifier.weight(1f),
                                    )
                                    MetricCard(
                                        title = "不同歌手",
                                        value = "${stats.uniqueArtists}",
                                        subtitle = "位音乐人",
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        // 听歌趋势图
                        item {
                            SectionCard {
                                TrendBarChart(points = stats.trend)
                            }
                        }

                        // 24 小时活跃分布图
                        item {
                            SectionCard {
                                HourlyDistributionChart(points = stats.hourlyDistribution)
                            }
                        }

                        // 排行榜卡片
                        item {
                            RankingsCard(
                                stats = stats,
                                selectedTab = state.rankingTab,
                                selectedSort = state.rankingSort,
                                onSelectTab = viewModel::selectRankingTab,
                                onSelectSort = viewModel::selectRankingSort,
                            )
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun StatsHeader(
    lastSyncedAt: Long?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        Column {
            Text(
                text = "听歌统计",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = "Apple Music 个人数据看板",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(
                text = if (lastSyncedAt != null) {
                    "同步 ${Formatters.formatShortDateTime(lastSyncedAt)}"
                } else {
                    "待同步"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun RangeSelectorPills(
    selected: StatsRange,
    onSelect: (StatsRange) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            StatsRange.entries.forEach { range ->
                val isSelected = range == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0f),
                        )
                        .clickable { onSelect(range) }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = range.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RankingsCard(
    stats: StatsResponse,
    selectedTab: RankingTab,
    selectedSort: RankingSort,
    onSelectTab: (RankingTab) -> Unit,
    onSelectSort: (RankingSort) -> Unit,
) {
    SectionCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "排行榜",
                    style = MaterialTheme.typography.titleLarge,
                )
                // 排序方式切换：播放次数 / 听歌时长
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        RankingSort.entries.forEach { sort ->
                            val active = sort == selectedSort
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(
                                        if (active) MaterialTheme.colorScheme.surface
                                        else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                                    )
                                    .clickable { onSelectSort(sort) }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = sort.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 歌曲 / 歌手 / 专辑 切换标签
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(3.dp),
                ) {
                    RankingTab.entries.forEach { tab ->
                        val active = tab == selectedTab
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(11.dp))
                                .background(
                                    if (active) MaterialTheme.colorScheme.surface
                                    else MaterialTheme.colorScheme.surface.copy(alpha = 0f),
                                )
                                .clickable { onSelectTab(tab) }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (active) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            when (selectedTab) {
                RankingTab.TRACKS -> {
                    val items = if (selectedSort == RankingSort.DURATION) {
                        stats.topTracks.sortedByDescending { it.totalDurationMs }
                    } else {
                        stats.topTracks.sortedByDescending { it.playCount }
                    }
                    if (items.isEmpty()) {
                        EmptyRankingPlaceholder()
                    } else {
                        items.forEachIndexed { index, track ->
                            TrackRankRow(
                                rank = index + 1,
                                track = track,
                                sortBy = selectedSort,
                            )
                            if (index < items.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 94.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                )
                            }
                        }
                    }
                }

                RankingTab.ARTISTS -> {
                    val items = if (selectedSort == RankingSort.DURATION) {
                        stats.topArtists.sortedByDescending { it.totalDurationMs }
                    } else {
                        stats.topArtists.sortedByDescending { it.playCount }
                    }
                    if (items.isEmpty()) {
                        EmptyRankingPlaceholder()
                    } else {
                        items.forEachIndexed { index, artist ->
                            ArtistRankRow(
                                rank = index + 1,
                                artist = artist,
                                sortBy = selectedSort,
                            )
                            if (index < items.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 94.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                )
                            }
                        }
                    }
                }

                RankingTab.ALBUMS -> {
                    val items = if (selectedSort == RankingSort.DURATION) {
                        stats.topAlbums.sortedByDescending { it.totalDurationMs }
                    } else {
                        stats.topAlbums.sortedByDescending { it.playCount }
                    }
                    if (items.isEmpty()) {
                        EmptyRankingPlaceholder()
                    } else {
                        items.forEachIndexed { index, album ->
                            AlbumRankRow(
                                rank = index + 1,
                                album = album,
                                sortBy = selectedSort,
                            )
                            if (index < items.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 94.dp),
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

@Composable
private fun EmptyRankingPlaceholder() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "该时间范围内暂无听歌记录",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TrackRankRow(
    rank: Int,
    track: TopTrackStat,
    sortBy: RankingSort,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RankBadge(rank = rank)
        Spacer(modifier = Modifier.width(10.dp))
        TrackArtwork(
            url = track.artworkUrl,
            contentDescription = track.trackName,
            size = 48.dp,
            cornerRadius = 11.dp,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.trackName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOf(track.artistName, track.albumName)
                    .filter { it.isNotBlank() }
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        RankingMetricColumn(
            playCount = track.playCount,
            durationMs = track.totalDurationMs,
            sortBy = sortBy,
        )
    }
}

@Composable
private fun ArtistRankRow(
    rank: Int,
    artist: TopArtistStat,
    sortBy: RankingSort,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RankBadge(rank = rank)
        Spacer(modifier = Modifier.width(10.dp))
        TrackArtwork(
            url = artist.artworkUrl,
            contentDescription = artist.artistName,
            size = 48.dp,
            circular = true,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist.artistName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${artist.trackCount} 首不同曲目",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        RankingMetricColumn(
            playCount = artist.playCount,
            durationMs = artist.totalDurationMs,
            sortBy = sortBy,
        )
    }
}

@Composable
private fun AlbumRankRow(
    rank: Int,
    album: TopAlbumStat,
    sortBy: RankingSort,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RankBadge(rank = rank)
        Spacer(modifier = Modifier.width(10.dp))
        TrackArtwork(
            url = album.artworkUrl,
            contentDescription = album.albumName,
            size = 48.dp,
            cornerRadius = 11.dp,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = album.albumName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${album.artistName} · ${album.trackCount} 首",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        RankingMetricColumn(
            playCount = album.playCount,
            durationMs = album.totalDurationMs,
            sortBy = sortBy,
        )
    }
}

@Composable
private fun RankingMetricColumn(
    playCount: Int,
    durationMs: Long,
    sortBy: RankingSort,
) {
    val primaryText = if (sortBy == RankingSort.DURATION) {
        Formatters.formatCompactDuration(durationMs)
    } else {
        "$playCount 次"
    }
    val secondaryText = if (sortBy == RankingSort.DURATION) {
        "$playCount 次"
    } else {
        Formatters.formatCompactDuration(durationMs)
    }

    Column(horizontalAlignment = Alignment.End) {
        Text(
            text = primaryText,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = secondaryText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
