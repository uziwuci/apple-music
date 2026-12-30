export interface Env {
  DB: D1Database;
  API_SECRET: string;
}

export type StatsRange = 'week' | 'month' | 'year' | 'all';
export type SortBy = 'plays' | 'duration';
export type SyncTriggerType = 'scrobble' | 'cron' | 'manual';
export type SyncStatusType = 'success' | 'error' | 'token_expired';

export interface PlayHistoryRow {
  id: number;
  track_id: string;
  track_name: string;
  artist_name: string;
  album_name: string | null;
  artwork_url: string | null;
  duration_ms: number;
  genre: string | null;
  played_at: number;
  source: string;
}

export interface PlayHistoryItem {
  id: number;
  trackId: string;
  trackName: string;
  artistName: string;
  albumName: string;
  artworkUrl: string;
  durationMs: number;
  genre: string;
  playedAt: number;
  source: string;
}

export interface SyncLogRow {
  id: number;
  synced_at: number;
  trigger_type: string;
  status: string;
  http_code: number;
  new_tracks_count: number;
  message: string | null;
}

export interface SyncLogItem {
  id: number;
  syncedAt: number;
  triggerType: string;
  status: string;
  httpCode: number;
  newTracksCount: number;
  message: string;
}

export interface AppSettings {
  appleDevToken: string;
  appleUserToken: string;
  apiLang: string;
  timezoneOffset: number;
  lastSnapshotIds: string[];
}

export interface ScrobbleEventInput {
  clientEventId: string;
  trackName: string;
  artistName: string;
  albumName: string;
  durationMs: number;
  playedMs: number;
  playedAt: number;
}

export interface ScrobbleResponse {
  ok: boolean;
  receivedCount: number;
  insertedCount: number;
  duplicateCount: number;
  skippedCount: number;
  latestTracks: string[];
  message: string;
}

export interface TopTrackStat {
  trackId: string;
  trackName: string;
  artistName: string;
  albumName: string;
  artworkUrl: string;
  playCount: number;
  totalDurationMs: number;
}

export interface TopArtistStat {
  artistName: string;
  artworkUrl: string;
  playCount: number;
  totalDurationMs: number;
  trackCount: number;
}

export interface TopAlbumStat {
  albumName: string;
  artistName: string;
  artworkUrl: string;
  playCount: number;
  totalDurationMs: number;
  trackCount: number;
}

export interface TrendPoint {
  key: string;
  label: string;
  playCount: number;
  durationMs: number;
}

export interface HourlyPoint {
  hour: number;
  playCount: number;
  durationMs: number;
}

export interface SyncStatusSummary {
  lastSyncedAt: number | null;
  tokenExpired: boolean;
  lastStatus: string | null;
  lastMessage: string | null;
}

export interface StatsResponse {
  range: StatsRange;
  sortBy: SortBy;
  timezoneOffset: number;
  totalPlays: number;
  totalDurationMs: number;
  uniqueTracks: number;
  uniqueArtists: number;
  topTracks: TopTrackStat[];
  topArtists: TopArtistStat[];
  topAlbums: TopAlbumStat[];
  trend: TrendPoint[];
  hourlyDistribution: HourlyPoint[];
  syncStatus: SyncStatusSummary;
}

export interface ImportResult {
  ok: boolean;
  format: 'csv' | 'json';
  totalParsed: number;
  importedCount: number;
  skippedShortCount: number;
  duplicateCount: number;
}
