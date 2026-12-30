import type {
  AppSettings,
  PlayHistoryItem,
  PlayHistoryRow,
  SyncLogItem,
  SyncLogRow,
  SyncStatusSummary,
  SyncStatusType,
  SyncTriggerType,
} from './types.ts';

export const DEFAULT_API_LANG = 'ja';
export const DEFAULT_TIMEZONE_OFFSET = 8;
export const SYNC_LOGS_RETENTION = 50;

export function maskToken(token: string): string | null {
  const trimmed = token.trim();
  if (!trimmed) return null;
  if (trimmed.length <= 12) {
    return `${trimmed.slice(0, 2)}***${trimmed.slice(-2)}`;
  }
  return `${trimmed.slice(0, 6)}...${trimmed.slice(-4)}`;
}

export function mapPlayHistoryRow(row: PlayHistoryRow): PlayHistoryItem {
  return {
    id: row.id,
    trackId: row.track_id,
    trackName: row.track_name,
    artistName: row.artist_name,
    albumName: row.album_name ?? '',
    artworkUrl: row.artwork_url ?? '',
    durationMs: Number(row.duration_ms ?? 0),
    genre: row.genre ?? '',
    playedAt: Number(row.played_at),
    source: row.source ?? 'cron',
  };
}

export function mapSyncLogRow(row: SyncLogRow): SyncLogItem {
  return {
    id: row.id,
    syncedAt: Number(row.synced_at),
    triggerType: row.trigger_type,
    status: row.status,
    httpCode: Number(row.http_code ?? 0),
    newTracksCount: Number(row.new_tracks_count ?? 0),
    message: row.message ?? '',
  };
}

export async function getConfigMap(db: D1Database): Promise<Record<string, string>> {
  const result = await db
    .prepare('SELECT key, value FROM app_config')
    .all<{ key: string; value: string | null }>();
  const map: Record<string, string> = {};
  for (const row of result.results ?? []) {
    if (row.value !== null && row.value !== undefined) {
      map[row.key] = row.value;
    }
  }
  return map;
}

export async function getAppSettings(db: D1Database): Promise<AppSettings> {
  const map = await getConfigMap(db);
  const parsedTz = Number(map.timezone_offset);
  const timezoneOffset =
    Number.isFinite(parsedTz) && parsedTz >= -12 && parsedTz <= 14
      ? parsedTz
      : DEFAULT_TIMEZONE_OFFSET;

  let lastSnapshotIds: string[] = [];
  if (map.last_snapshot_ids) {
    try {
      const parsed = JSON.parse(map.last_snapshot_ids);
      if (Array.isArray(parsed)) {
        lastSnapshotIds = parsed.filter((id): id is string => typeof id === 'string' && id.length > 0);
      }
    } catch {
      lastSnapshotIds = [];
    }
  }

  return {
    appleDevToken: (map.apple_dev_token ?? '').trim(),
    appleUserToken: (map.apple_user_token ?? '').trim(),
    apiLang: (map.api_lang ?? DEFAULT_API_LANG).trim() || DEFAULT_API_LANG,
    timezoneOffset,
    lastSnapshotIds,
  };
}

export async function setConfigValues(
  db: D1Database,
  entries: Record<string, string>,
  nowMs: number = Date.now(),
): Promise<void> {
  const keys = Object.keys(entries);
  if (keys.length === 0) return;

  const stmt = db.prepare(
    `INSERT INTO app_config (key, value, updated_at)
     VALUES (?, ?, ?)
     ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at`,
  );

  await db.batch(keys.map((key) => stmt.bind(key, entries[key], nowMs)));
}

export async function insertSyncLog(
  db: D1Database,
  entry: {
    syncedAt: number;
    triggerType: SyncTriggerType;
    status: SyncStatusType;
    httpCode: number;
    newTracksCount: number;
    message: string;
  },
): Promise<void> {
  await db.batch([
    db
      .prepare(
        `INSERT INTO sync_logs (synced_at, trigger_type, status, http_code, new_tracks_count, message)
         VALUES (?, ?, ?, ?, ?, ?)`,
      )
      .bind(
        entry.syncedAt,
        entry.triggerType,
        entry.status,
        entry.httpCode,
        entry.newTracksCount,
        entry.message,
      ),
    db
      .prepare(
        `DELETE FROM sync_logs
         WHERE id NOT IN (SELECT id FROM sync_logs ORDER BY id DESC LIMIT ?)`,
      )
      .bind(SYNC_LOGS_RETENTION),
  ]);
}

export async function getRecentSyncLogs(db: D1Database, limit: number = 20): Promise<SyncLogItem[]> {
  const safeLimit = Math.max(1, Math.min(50, limit));
  const result = await db
    .prepare(
      `SELECT id, synced_at, trigger_type, status, http_code, new_tracks_count, message
       FROM sync_logs
       ORDER BY id DESC
       LIMIT ?`,
    )
    .bind(safeLimit)
    .all<SyncLogRow>();
  return (result.results ?? []).map(mapSyncLogRow);
}

export async function getLatestSyncStatus(db: D1Database): Promise<SyncStatusSummary> {
  const row = await db
    .prepare(
      `SELECT synced_at, status, message
       FROM sync_logs
       ORDER BY id DESC
       LIMIT 1`,
    )
    .first<{ synced_at: number; status: string; message: string | null }>();

  if (!row) {
    return {
      lastSyncedAt: null,
      tokenExpired: false,
      lastStatus: null,
      lastMessage: null,
    };
  }

  return {
    lastSyncedAt: Number(row.synced_at),
    tokenExpired: row.status === 'token_expired',
    lastStatus: row.status,
    lastMessage: row.message ?? '',
  };
}

export async function queryPlayHistory(
  db: D1Database,
  options: { page: number; limit: number; query: string },
): Promise<{
  items: PlayHistoryItem[];
  page: number;
  limit: number;
  total: number;
  hasMore: boolean;
}> {
  const page = Math.max(1, Math.floor(options.page) || 1);
  const limit = Math.max(1, Math.min(100, Math.floor(options.limit) || 30));
  const offset = (page - 1) * limit;
  const trimmedQuery = options.query.trim();

  if (trimmedQuery) {
    const likePattern = `%${trimmedQuery}%`;
    const countRow = await db
      .prepare(
        `SELECT COUNT(*) AS cnt
         FROM play_history
         WHERE track_name LIKE ? COLLATE NOCASE
            OR artist_name LIKE ? COLLATE NOCASE
            OR album_name LIKE ? COLLATE NOCASE`,
      )
      .bind(likePattern, likePattern, likePattern)
      .first<{ cnt: number }>();

    const rows = await db
      .prepare(
        `SELECT id, track_id, track_name, artist_name, album_name, artwork_url, duration_ms, genre, played_at, source
         FROM play_history
         WHERE track_name LIKE ? COLLATE NOCASE
            OR artist_name LIKE ? COLLATE NOCASE
            OR album_name LIKE ? COLLATE NOCASE
         ORDER BY played_at DESC, id DESC
         LIMIT ? OFFSET ?`,
      )
      .bind(likePattern, likePattern, likePattern, limit, offset)
      .all<PlayHistoryRow>();

    const total = Number(countRow?.cnt ?? 0);
    const items = (rows.results ?? []).map(mapPlayHistoryRow);
    return { items, page, limit, total, hasMore: offset + items.length < total };
  }

  const countRow = await db
    .prepare('SELECT COUNT(*) AS cnt FROM play_history')
    .first<{ cnt: number }>();

  const rows = await db
    .prepare(
      `SELECT id, track_id, track_name, artist_name, album_name, artwork_url, duration_ms, genre, played_at, source
       FROM play_history
       ORDER BY played_at DESC, id DESC
       LIMIT ? OFFSET ?`,
    )
    .bind(limit, offset)
    .all<PlayHistoryRow>();

  const total = Number(countRow?.cnt ?? 0);
  const items = (rows.results ?? []).map(mapPlayHistoryRow);
  return { items, page, limit, total, hasMore: offset + items.length < total };
}

export async function deletePlayHistoryById(db: D1Database, id: number): Promise<boolean> {
  const result = await db
    .prepare('DELETE FROM play_history WHERE id = ?')
    .bind(id)
    .run();
  return (result.meta?.changes ?? 0) > 0;
}

export async function exportAllPlayHistory(db: D1Database): Promise<PlayHistoryItem[]> {
  const rows = await db
    .prepare(
      `SELECT id, track_id, track_name, artist_name, album_name, artwork_url, duration_ms, genre, played_at, source
       FROM play_history
       ORDER BY played_at DESC, id DESC`,
    )
    .all<PlayHistoryRow>();
  return (rows.results ?? []).map(mapPlayHistoryRow);
}
