import { getAppSettings, getLatestSyncStatus } from './db.ts';
import type {
  HourlyPoint,
  SortBy,
  StatsRange,
  StatsResponse,
  TopAlbumStat,
  TopArtistStat,
  TopTrackStat,
  TrendPoint,
} from './types.ts';

const HOUR_MS = 3600 * 1000;
const WEEKDAY_LABELS = ['周一', '周二', '周三', '周四', '周五', '周六', '周日'];

export function computeRangeStartMs(
  range: StatsRange,
  timezoneOffsetHours: number,
  nowMs: number = Date.now(),
): number {
  if (range === 'all') return 0;

  const offsetMs = Math.round(timezoneOffsetHours * HOUR_MS);
  const localNow = new Date(nowMs + offsetMs);
  const year = localNow.getUTCFullYear();
  const month = localNow.getUTCMonth();
  const day = localNow.getUTCDate();

  if (range === 'week') {
    // Natural week starts on Monday 00:00:00 in the configured timezone
    const daysSinceMonday = (localNow.getUTCDay() + 6) % 7;
    return Date.UTC(year, month, day - daysSinceMonday, 0, 0, 0, 0) - offsetMs;
  }

  if (range === 'month') {
    return Date.UTC(year, month, 1, 0, 0, 0, 0) - offsetMs;
  }

  // range === 'year'
  return Date.UTC(year, 0, 1, 0, 0, 0, 0) - offsetMs;
}

function pad2(n: number): string {
  return n < 10 ? `0${n}` : `${n}`;
}

export function buildTrendSkeleton(
  range: StatsRange,
  timezoneOffsetHours: number,
  nowMs: number,
  rawBuckets: Map<string, { playCount: number; durationMs: number }>,
): TrendPoint[] {
  const offsetMs = Math.round(timezoneOffsetHours * HOUR_MS);
  const localNow = new Date(nowMs + offsetMs);
  const year = localNow.getUTCFullYear();
  const month = localNow.getUTCMonth();
  const day = localNow.getUTCDate();

  if (range === 'week') {
    const daysSinceMonday = (localNow.getUTCDay() + 6) % 7;
    const points: TrendPoint[] = [];
    for (let i = 0; i < 7; i++) {
      const d = new Date(Date.UTC(year, month, day - daysSinceMonday + i));
      const key = `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())}`;
      const bucket = rawBuckets.get(key);
      points.push({
        key,
        label: WEEKDAY_LABELS[i],
        playCount: bucket?.playCount ?? 0,
        durationMs: bucket?.durationMs ?? 0,
      });
    }
    return points;
  }

  if (range === 'month') {
    const daysInMonth = new Date(Date.UTC(year, month + 1, 0)).getUTCDate();
    const points: TrendPoint[] = [];
    for (let d = 1; d <= daysInMonth; d++) {
      const key = `${year}-${pad2(month + 1)}-${pad2(d)}`;
      const bucket = rawBuckets.get(key);
      points.push({
        key,
        label: `${d}日`,
        playCount: bucket?.playCount ?? 0,
        durationMs: bucket?.durationMs ?? 0,
      });
    }
    return points;
  }

  if (range === 'year') {
    const points: TrendPoint[] = [];
    for (let m = 1; m <= 12; m++) {
      const key = `${year}-${pad2(m)}`;
      const bucket = rawBuckets.get(key);
      points.push({
        key,
        label: `${m}月`,
        playCount: bucket?.playCount ?? 0,
        durationMs: bucket?.durationMs ?? 0,
      });
    }
    return points;
  }

  // range === 'all': sort existing month keys ascending (or show last 12 months if sparse/empty)
  const sortedKeys = Array.from(rawBuckets.keys()).sort();
  if (sortedKeys.length === 0) {
    const points: TrendPoint[] = [];
    for (let i = 5; i >= 0; i--) {
      const d = new Date(Date.UTC(year, month - i, 1));
      const key = `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}`;
      points.push({
        key,
        label: `${String(d.getUTCFullYear()).slice(-2)}/${pad2(d.getUTCMonth() + 1)}`,
        playCount: 0,
        durationMs: 0,
      });
    }
    return points;
  }

  // Fill continuous months between first and last month up to 24 recent months for clean chart rendering
  const limitedKeys = sortedKeys.slice(-24);
  return limitedKeys.map((key) => {
    const [y, m] = key.split('-');
    const bucket = rawBuckets.get(key);
    return {
      key,
      label: `${(y ?? '').slice(-2)}/${m ?? ''}`,
      playCount: bucket?.playCount ?? 0,
      durationMs: bucket?.durationMs ?? 0,
    };
  });
}

export async function getListeningStats(
  db: D1Database,
  range: StatsRange,
  sortBy: SortBy = 'plays',
  nowMs: number = Date.now(),
): Promise<StatsResponse> {
  const settings = await getAppSettings(db);
  const startMs = computeRangeStartMs(range, settings.timezoneOffset, nowMs);
  const offsetMs = Math.round(settings.timezoneOffset * HOUR_MS);
  const orderClause =
    sortBy === 'duration'
      ? 'total_duration_ms DESC, play_count DESC'
      : 'play_count DESC, total_duration_ms DESC';

  const summaryRow = await db
    .prepare(
      `SELECT
         COUNT(*) AS total_plays,
         COALESCE(SUM(duration_ms), 0) AS total_duration_ms,
         COUNT(DISTINCT track_id) AS unique_tracks,
         COUNT(DISTINCT artist_name) AS unique_artists
       FROM play_history
       WHERE played_at >= ?`,
    )
    .bind(startMs)
    .first<{
      total_plays: number;
      total_duration_ms: number;
      unique_tracks: number;
      unique_artists: number;
    }>();

  const topTracksResult = await db
    .prepare(
      `SELECT
         track_id,
         MAX(track_name) AS track_name,
         MAX(artist_name) AS artist_name,
         MAX(COALESCE(album_name, '')) AS album_name,
         MAX(CASE WHEN artwork_url IS NOT NULL AND artwork_url != '' THEN artwork_url ELSE '' END) AS artwork_url,
         COUNT(*) AS play_count,
         COALESCE(SUM(duration_ms), 0) AS total_duration_ms
       FROM play_history
       WHERE played_at >= ?
       GROUP BY track_id
       ORDER BY ${orderClause}
       LIMIT 20`,
    )
    .bind(startMs)
    .all<{
      track_id: string;
      track_name: string;
      artist_name: string;
      album_name: string;
      artwork_url: string;
      play_count: number;
      total_duration_ms: number;
    }>();

  const topArtistsResult = await db
    .prepare(
      `SELECT
         artist_name,
         MAX(CASE WHEN artwork_url IS NOT NULL AND artwork_url != '' THEN artwork_url ELSE '' END) AS artwork_url,
         COUNT(*) AS play_count,
         COALESCE(SUM(duration_ms), 0) AS total_duration_ms,
         COUNT(DISTINCT track_id) AS track_count
       FROM play_history
       WHERE played_at >= ?
       GROUP BY artist_name
       ORDER BY ${orderClause}
       LIMIT 15`,
    )
    .bind(startMs)
    .all<{
      artist_name: string;
      artwork_url: string;
      play_count: number;
      total_duration_ms: number;
      track_count: number;
    }>();

  const topAlbumsResult = await db
    .prepare(
      `SELECT
         album_name,
         MAX(artist_name) AS artist_name,
         MAX(CASE WHEN artwork_url IS NOT NULL AND artwork_url != '' THEN artwork_url ELSE '' END) AS artwork_url,
         COUNT(*) AS play_count,
         COALESCE(SUM(duration_ms), 0) AS total_duration_ms,
         COUNT(DISTINCT track_id) AS track_count
       FROM play_history
       WHERE played_at >= ?
         AND album_name IS NOT NULL
         AND TRIM(album_name) != ''
       GROUP BY album_name, artist_name
       ORDER BY ${orderClause}
       LIMIT 15`,
    )
    .bind(startMs)
    .all<{
      album_name: string;
      artist_name: string;
      artwork_url: string;
      play_count: number;
      total_duration_ms: number;
      track_count: number;
    }>();

  const trendFormat = range === 'week' || range === 'month' ? '%Y-%m-%d' : '%Y-%m';
  const trendResult = await db
    .prepare(
      `SELECT
         strftime('${trendFormat}', (played_at + ?) / 1000, 'unixepoch') AS bucket_key,
         COUNT(*) AS play_count,
         COALESCE(SUM(duration_ms), 0) AS duration_ms
       FROM play_history
       WHERE played_at >= ?
       GROUP BY bucket_key
       ORDER BY bucket_key ASC`,
    )
    .bind(offsetMs, startMs)
    .all<{ bucket_key: string; play_count: number; duration_ms: number }>();

  const trendMap = new Map<string, { playCount: number; durationMs: number }>();
  for (const row of trendResult.results ?? []) {
    if (row.bucket_key) {
      trendMap.set(row.bucket_key, {
        playCount: Number(row.play_count ?? 0),
        durationMs: Number(row.duration_ms ?? 0),
      });
    }
  }
  const trend = buildTrendSkeleton(range, settings.timezoneOffset, nowMs, trendMap);

  const hourlyResult = await db
    .prepare(
      `SELECT
         CAST(strftime('%H', (played_at + ?) / 1000, 'unixepoch') AS INTEGER) AS hour_bucket,
         COUNT(*) AS play_count,
         COALESCE(SUM(duration_ms), 0) AS duration_ms
       FROM play_history
       WHERE played_at >= ?
       GROUP BY hour_bucket`,
    )
    .bind(offsetMs, startMs)
    .all<{ hour_bucket: number; play_count: number; duration_ms: number }>();

  const hourlyMap = new Map<number, { playCount: number; durationMs: number }>();
  for (const row of hourlyResult.results ?? []) {
    const h = Number(row.hour_bucket);
    if (Number.isInteger(h) && h >= 0 && h <= 23) {
      hourlyMap.set(h, {
        playCount: Number(row.play_count ?? 0),
        durationMs: Number(row.duration_ms ?? 0),
      });
    }
  }

  const hourlyDistribution: HourlyPoint[] = Array.from({ length: 24 }, (_, hour) => ({
    hour,
    playCount: hourlyMap.get(hour)?.playCount ?? 0,
    durationMs: hourlyMap.get(hour)?.durationMs ?? 0,
  }));

  const syncStatus = await getLatestSyncStatus(db);

  const topTracks: TopTrackStat[] = (topTracksResult.results ?? []).map((row) => ({
    trackId: row.track_id,
    trackName: row.track_name,
    artistName: row.artist_name,
    albumName: row.album_name ?? '',
    artworkUrl: row.artwork_url ?? '',
    playCount: Number(row.play_count ?? 0),
    totalDurationMs: Number(row.total_duration_ms ?? 0),
  }));

  const topArtists: TopArtistStat[] = (topArtistsResult.results ?? []).map((row) => ({
    artistName: row.artist_name,
    artworkUrl: row.artwork_url ?? '',
    playCount: Number(row.play_count ?? 0),
    totalDurationMs: Number(row.total_duration_ms ?? 0),
    trackCount: Number(row.track_count ?? 0),
  }));

  const topAlbums: TopAlbumStat[] = (topAlbumsResult.results ?? []).map((row) => ({
    albumName: row.album_name,
    artistName: row.artist_name,
    artworkUrl: row.artwork_url ?? '',
    playCount: Number(row.play_count ?? 0),
    totalDurationMs: Number(row.total_duration_ms ?? 0),
    trackCount: Number(row.track_count ?? 0),
  }));

  return {
    range,
    sortBy,
    timezoneOffset: settings.timezoneOffset,
    totalPlays: Number(summaryRow?.total_plays ?? 0),
    totalDurationMs: Number(summaryRow?.total_duration_ms ?? 0),
    uniqueTracks: Number(summaryRow?.unique_tracks ?? 0),
    uniqueArtists: Number(summaryRow?.unique_artists ?? 0),
    topTracks,
    topArtists,
    topAlbums,
    trend,
    hourlyDistribution,
    syncStatus,
  };
}
