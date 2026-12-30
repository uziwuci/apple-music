import { insertSyncLog } from './db.ts';
import type { ScrobbleEventInput, ScrobbleResponse } from './types.ts';

const DEDUP_WINDOW_MS = 60_000;
const ITUNES_TIMEOUT_MS = 2_000;

interface ItunesSearchResultItem {
  trackId?: number;
  collectionName?: string;
  artworkUrl100?: string;
  artworkUrl60?: string;
  primaryGenreName?: string;
  trackTimeMillis?: number;
}

interface ItunesSearchPayload {
  resultCount?: number;
  results?: ItunesSearchResultItem[];
}

interface TrackMetadataEnrichment {
  trackId: string;
  artworkUrl: string;
  albumName: string;
  genre: string;
  durationMs: number;
}

export function normalizeTrackKey(artistName: string, trackName: string): string {
  const normArtist = artistName.trim().toLowerCase().replace(/\s+/g, ' ');
  const normTrack = trackName.trim().toLowerCase().replace(/\s+/g, ' ');
  return `local:${normArtist}::${normTrack}`;
}

export function upgradeItunesArtworkUrl(rawUrl?: string | null): string {
  if (!rawUrl) return '';
  return rawUrl
    .trim()
    .replace(/100x100bb/gi, '600x600bb')
    .replace(/100x100/gi, '600x600')
    .replace(/60x60bb/gi, '600x600bb');
}

export function parseScrobblePayload(body: unknown): ScrobbleEventInput[] {
  if (!body || typeof body !== 'object') return [];
  const obj = body as Record<string, unknown>;

  const rawList: unknown[] = Array.isArray(obj.events)
    ? obj.events
    : Array.isArray(body)
      ? body
      : obj.track_name || obj.trackName
        ? [obj]
        : [];

  const events: ScrobbleEventInput[] = [];
  for (const item of rawList) {
    if (!item || typeof item !== 'object') continue;
    const rec = item as Record<string, unknown>;
    const trackName = String(rec.track_name ?? rec.trackName ?? '').trim();
    if (!trackName) continue;

    const artistName = String(rec.artist_name ?? rec.artistName ?? '').trim() || 'Unknown Artist';
    const albumName = String(rec.album_name ?? rec.albumName ?? '').trim();
    const clientEventId = String(rec.client_event_id ?? rec.clientEventId ?? '').trim();
    const durationMs = Math.max(0, Math.round(Number(rec.duration_ms ?? rec.durationMs ?? 0) || 0));
    const playedMs = Math.max(0, Math.round(Number(rec.played_ms ?? rec.playedMs ?? 0) || 0));
    const rawPlayedAt = Number(rec.played_at ?? rec.playedAt ?? 0);
    const playedAt =
      Number.isFinite(rawPlayedAt) && rawPlayedAt > 0 ? Math.round(rawPlayedAt) : Date.now();

    events.push({
      clientEventId,
      trackName,
      artistName,
      albumName,
      durationMs,
      playedMs,
      playedAt,
    });
  }

  return events;
}

/**
 * Ensures the lightweight idempotency table exists on existing D1 databases without requiring manual schema migration.
 */
async function ensureScrobbleDedupTable(db: D1Database): Promise<void> {
  await db
    .prepare(
      `CREATE TABLE IF NOT EXISTS scrobble_dedup (
         client_event_id TEXT PRIMARY KEY,
         played_at INTEGER NOT NULL,
         created_at INTEGER NOT NULL
       )`,
    )
    .run();
}

async function lookupLocalTrackMetadata(
  db: D1Database,
  trackName: string,
  artistName: string,
): Promise<TrackMetadataEnrichment | null> {
  const row = await db
    .prepare(
      `SELECT track_id, album_name, artwork_url, duration_ms, genre
       FROM play_history
       WHERE LOWER(TRIM(track_name)) = LOWER(TRIM(?))
         AND LOWER(TRIM(artist_name)) = LOWER(TRIM(?))
       ORDER BY
         CASE WHEN artwork_url IS NOT NULL AND TRIM(artwork_url) != '' THEN 0 ELSE 1 END,
         id DESC
       LIMIT 1`,
    )
    .bind(trackName, artistName)
    .first<{
      track_id: string;
      album_name: string | null;
      artwork_url: string | null;
      duration_ms: number | null;
      genre: string | null;
    }>();

  if (!row) return null;

  return {
    trackId: row.track_id,
    artworkUrl: (row.artwork_url ?? '').trim(),
    albumName: (row.album_name ?? '').trim(),
    genre: (row.genre ?? '').trim(),
    durationMs: Number(row.duration_ms ?? 0),
  };
}

export async function lookupItunesMetadata(
  trackName: string,
  artistName: string,
  fetchFn: typeof fetch = fetch,
  timeoutMs: number = ITUNES_TIMEOUT_MS,
): Promise<TrackMetadataEnrichment | null> {
  const term = `${trackName} ${artistName}`.trim();
  if (!term) return null;

  const url = `https://itunes.apple.com/search?term=${encodeURIComponent(term)}&entity=song&limit=1&country=jp`;
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);

  try {
    const response = await fetchFn(url, {
      method: 'GET',
      headers: {
        Accept: 'application/json',
        'User-Agent': 'AppleMusicStatsWorker/2.0',
      },
      signal: controller.signal,
    });
    if (!response.ok) return null;

    const payload = (await response.json()) as ItunesSearchPayload;
    const first = Array.isArray(payload?.results) ? payload.results[0] : undefined;
    if (!first) return null;

    const artworkUrl = upgradeItunesArtworkUrl(first.artworkUrl100 ?? first.artworkUrl60);
    return {
      trackId: first.trackId ? String(first.trackId) : normalizeTrackKey(artistName, trackName),
      artworkUrl,
      albumName: (first.collectionName ?? '').trim(),
      genre: (first.primaryGenreName ?? '').trim(),
      durationMs: Math.max(0, Math.round(Number(first.trackTimeMillis ?? 0) || 0)),
    };
  } catch {
    // Never fail or block scrobble ingestion when iTunes Search times out or fails
    return null;
  } finally {
    clearTimeout(timer);
  }
}

export async function ingestScrobbleEvents(
  db: D1Database,
  events: ScrobbleEventInput[],
  fetchFn: typeof fetch = fetch,
  nowMs: number = Date.now(),
): Promise<ScrobbleResponse> {
  if (events.length === 0) {
    return {
      ok: true,
      receivedCount: 0,
      insertedCount: 0,
      duplicateCount: 0,
      skippedCount: 0,
      latestTracks: [],
      message: '未收到有效播放事件',
    };
  }

  await ensureScrobbleDedupTable(db);

  // Sort chronologically so consecutive repeats and latestTracks order are deterministic
  const sortedEvents = [...events].sort((a, b) => a.playedAt - b.playedAt);

  const metadataCache = new Map<string, TrackMetadataEnrichment>();
  const insertedTracks: string[] = [];
  let insertedCount = 0;
  let duplicateCount = 0;
  let skippedCount = 0;

  for (const event of sortedEvents) {
    if (!event.trackName) {
      skippedCount++;
      continue;
    }

    // 1. Primary idempotency check: client_event_id
    if (event.clientEventId) {
      const seenEvent = await db
        .prepare('SELECT 1 AS hit FROM scrobble_dedup WHERE client_event_id = ? LIMIT 1')
        .bind(event.clientEventId)
        .first<{ hit: number }>();

      if (seenEvent) {
        duplicateCount++;
        continue;
      }
    }

    // 2. Secondary idempotency check: same song (track_name + artist_name) within +/- 60s
    const nearby = await db
      .prepare(
        `SELECT id
         FROM play_history
         WHERE LOWER(TRIM(track_name)) = LOWER(TRIM(?))
           AND LOWER(TRIM(artist_name)) = LOWER(TRIM(?))
           AND played_at >= ?
           AND played_at <= ?
         LIMIT 1`,
      )
      .bind(
        event.trackName,
        event.artistName,
        event.playedAt - DEDUP_WINDOW_MS,
        event.playedAt + DEDUP_WINDOW_MS,
      )
      .first<{ id: number }>();

    if (nearby) {
      if (event.clientEventId) {
        await db
          .prepare(
            `INSERT OR IGNORE INTO scrobble_dedup (client_event_id, played_at, created_at)
             VALUES (?, ?, ?)`,
          )
          .bind(event.clientEventId, event.playedAt, nowMs)
          .run();
      }
      duplicateCount++;
      continue;
    }

    // 3. Lightweight artwork & metadata enrichment (local play_history first -> iTunes Search API 2s fallback)
    const cacheKey = normalizeTrackKey(event.artistName, event.trackName);
    let enriched = metadataCache.get(cacheKey);
    if (!enriched) {
      const localMeta = await lookupLocalTrackMetadata(db, event.trackName, event.artistName);
      if (localMeta && localMeta.artworkUrl) {
        enriched = localMeta;
      } else {
        const itunesMeta = await lookupItunesMetadata(event.trackName, event.artistName, fetchFn);
        enriched = {
          trackId: localMeta?.trackId || itunesMeta?.trackId || cacheKey,
          artworkUrl: itunesMeta?.artworkUrl || localMeta?.artworkUrl || '',
          albumName: localMeta?.albumName || itunesMeta?.albumName || '',
          genre: localMeta?.genre || itunesMeta?.genre || '',
          durationMs: localMeta?.durationMs || itunesMeta?.durationMs || 0,
        };
      }
      metadataCache.set(cacheKey, enriched);
    }

    const finalTrackId = enriched.trackId || cacheKey;
    const finalAlbum = event.albumName || enriched.albumName || '';
    const finalArtwork = enriched.artworkUrl || '';
    const finalDurationMs =
      event.durationMs > 0
        ? event.durationMs
        : enriched.durationMs > 0
          ? enriched.durationMs
          : event.playedMs;
    const finalGenre = enriched.genre || '';

    const statements: D1PreparedStatement[] = [
      db
        .prepare(
          `INSERT INTO play_history (track_id, track_name, artist_name, album_name, artwork_url, duration_ms, genre, played_at, source)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        )
        .bind(
          finalTrackId,
          event.trackName,
          event.artistName,
          finalAlbum || null,
          finalArtwork || null,
          finalDurationMs,
          finalGenre || null,
          event.playedAt,
          'scrobble',
        ),
    ];

    if (event.clientEventId) {
      statements.push(
        db
          .prepare(
            `INSERT OR IGNORE INTO scrobble_dedup (client_event_id, played_at, created_at)
             VALUES (?, ?, ?)`,
          )
          .bind(event.clientEventId, event.playedAt, nowMs),
      );
    }

    await db.batch(statements);
    insertedCount++;
    insertedTracks.push(event.trackName);
  }

  const latestTracks = insertedTracks.slice(-3).reverse();
  const message =
    insertedCount > 0
      ? `本地推送入库 ${insertedCount} 首：${latestTracks.join(' / ')}`
      : `收到 ${events.length} 条记录，均已去重跳过`;

  if (insertedCount > 0) {
    await insertSyncLog(db, {
      syncedAt: nowMs,
      triggerType: 'scrobble',
      status: 'success',
      httpCode: 200,
      newTracksCount: insertedCount,
      message,
    });
  }

  return {
    ok: true,
    receivedCount: events.length,
    insertedCount,
    duplicateCount,
    skippedCount,
    latestTracks,
    message,
  };
}
