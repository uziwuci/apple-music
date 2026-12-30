package com.applemusicstats.app.data.model

import kotlinx.serialization.Serializable

enum class StatsRange(val apiValue: String, val label: String) {
    WEEK("week", "本周"),
    MONTH("month", "本月"),
    YEAR("year", "今年"),
    ALL("all", "全部"),
}

enum class RankingSort(val apiValue: String, val label: String) {
    PLAYS("plays", "播放次数"),
    DURATION("duration", "听歌时长"),
}

enum class RankingTab(val label: String) {
    TRACKS("歌曲"),
    ARTISTS("歌手"),
    ALBUMS("专辑"),
}

@Serializable
data class StatsResponse(
    val range: String = "week",
    val sortBy: String = "plays",
    val timezoneOffset: Double = 8.0,
    val totalPlays: Int = 0,
    val totalDurationMs: Long = 0L,
    val uniqueTracks: Int = 0,
    val uniqueArtists: Int = 0,
    val topTracks: List<TopTrackStat> = emptyList(),
    val topArtists: List<TopArtistStat> = emptyList(),
    val topAlbums: List<TopAlbumStat> = emptyList(),
    val trend: List<TrendPoint> = emptyList(),
    val hourlyDistribution: List<HourlyPoint> = emptyList(),
    val syncStatus: SyncStatusSummary = SyncStatusSummary(),
)

@Serializable
data class TopTrackStat(
    val trackId: String = "",
    val trackName: String = "",
    val artistName: String = "",
    val albumName: String = "",
    val artworkUrl: String = "",
    val playCount: Int = 0,
    val totalDurationMs: Long = 0L,
)

@Serializable
data class TopArtistStat(
    val artistName: String = "",
    val artworkUrl: String = "",
    val playCount: Int = 0,
    val totalDurationMs: Long = 0L,
    val trackCount: Int = 0,
)

@Serializable
data class TopAlbumStat(
    val albumName: String = "",
    val artistName: String = "",
    val artworkUrl: String = "",
    val playCount: Int = 0,
    val totalDurationMs: Long = 0L,
    val trackCount: Int = 0,
)

@Serializable
data class TrendPoint(
    val key: String = "",
    val label: String = "",
    val playCount: Int = 0,
    val durationMs: Long = 0L,
)

@Serializable
data class HourlyPoint(
    val hour: Int = 0,
    val playCount: Int = 0,
    val durationMs: Long = 0L,
)

@Serializable
data class SyncStatusSummary(
    val lastSyncedAt: Long? = null,
    val tokenExpired: Boolean = false,
    val lastStatus: String? = null,
    val lastMessage: String? = null,
)

@Serializable
data class HistoryResponse(
    val items: List<PlayHistoryItem> = emptyList(),
    val page: Int = 1,
    val limit: Int = 30,
    val total: Int = 0,
    val hasMore: Boolean = false,
)

@Serializable
data class PlayHistoryItem(
    val id: Long = 0L,
    val trackId: String = "",
    val trackName: String = "",
    val artistName: String = "",
    val albumName: String = "",
    val artworkUrl: String = "",
    val durationMs: Long = 0L,
    val genre: String = "",
    val playedAt: Long = 0L,
    val source: String = "cron",
)

@Serializable
data class DeleteHistoryResponse(
    val ok: Boolean = false,
    val deleted: Boolean = false,
    val id: Long = 0L,
)

@Serializable
data class ConfigResponse(
    val hasDevToken: Boolean = false,
    val devTokenPreview: String? = null,
    val hasUserToken: Boolean = false,
    val userTokenPreview: String? = null,
    val apiLang: String = "ja",
    val timezoneOffset: Double = 8.0,
    val syncLogs: List<SyncLogItem> = emptyList(),
)

@Serializable
data class UpdateConfigRequest(
    val appleDevToken: String? = null,
    val appleUserToken: String? = null,
    val apiLang: String? = null,
    val timezoneOffset: Double? = null,
)

@Serializable
data class UpdateConfigResponse(
    val ok: Boolean = false,
    val hasDevToken: Boolean = false,
    val devTokenPreview: String? = null,
    val hasUserToken: Boolean = false,
    val userTokenPreview: String? = null,
    val apiLang: String = "ja",
    val timezoneOffset: Double = 8.0,
)

@Serializable
data class SyncLogItem(
    val id: Long = 0L,
    val syncedAt: Long = 0L,
    val triggerType: String = "",
    val status: String = "",
    val httpCode: Int = 0,
    val newTracksCount: Int = 0,
    val message: String = "",
)

@Serializable
data class SyncResponse(
    val ok: Boolean = false,
    val status: String = "",
    val httpCode: Int = 0,
    val newTracksCount: Int = 0,
    val latestTracks: List<String> = emptyList(),
    val message: String = "",
    val syncedAt: Long = 0L,
)

@Serializable
data class ImportResponse(
    val ok: Boolean = false,
    val format: String = "csv",
    val totalParsed: Int = 0,
    val importedCount: Int = 0,
    val skippedShortCount: Int = 0,
    val duplicateCount: Int = 0,
)

@Serializable
data class ApiErrorBody(
    val error: String = "",
)
