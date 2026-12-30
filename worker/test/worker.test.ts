import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';

import { parseAppleMusicCsv } from '../src/importer.ts';
import worker from '../src/index.ts';
import {
  ingestScrobbleEvents,
  parseScrobblePayload,
  upgradeItunesArtworkUrl,
} from '../src/scrobble.ts';
import { computeRangeStartMs } from '../src/stats.ts';
import type { Env } from '../src/types.ts';

/**
 * Lightweight D1Database adapter backed by Node 22 built-in SQLite for true SQL end-to-end tests.
 */
function createTestD1(legacyV1Only: boolean = false): D1Database {
  const sqlite = new DatabaseSync(':memory:');
  if (legacyV1Only) {
    // Simulates an existing v1.0.0 D1 database WITHOUT scrobble_dedup pre-created
    sqlite.exec(`
      CREATE TABLE play_history (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        track_id TEXT NOT NULL,
        track_name TEXT NOT NULL,
        artist_name TEXT NOT NULL,
        album_name TEXT,
        artwork_url TEXT,
        duration_ms INTEGER DEFAULT 0,
        genre TEXT,
        played_at INTEGER NOT NULL,
        source TEXT DEFAULT 'cron'
      );
      CREATE TABLE app_config (
        key TEXT PRIMARY KEY,
        value TEXT,
        updated_at INTEGER
      );
      INSERT OR IGNORE INTO app_config (key, value, updated_at) VALUES ('timezone_offset', '8', 0);
      CREATE TABLE sync_logs (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        synced_at INTEGER,
        trigger_type TEXT,
        status TEXT,
        http_code INTEGER,
        new_tracks_count INTEGER,
        message TEXT
      );
    `);
  } else {
    const schemaPath = path.resolve(import.meta.dirname, '../schema.sql');
    const schemaSql = fs.readFileSync(schemaPath, 'utf8');
    sqlite.exec(schemaSql);
  }

  const createStatement = (sql: string, boundValues: unknown[] = []): D1PreparedStatement => {
    const stmt: Partial<D1PreparedStatement> = {
      bind(...values: unknown[]) {
        return createStatement(sql, values);
      },
      async first<T = unknown>(colName?: string): Promise<T | null> {
        const prepared = sqlite.prepare(sql);
        const row = prepared.get(...(boundValues as never[])) as Record<string, unknown> | undefined;
        if (!row) return null;
        if (colName) return (row[colName] as T) ?? null;
        return row as T;
      },
      async all<T = unknown>(): Promise<D1Result<T>> {
        const prepared = sqlite.prepare(sql);
        const results = prepared.all(...(boundValues as never[])) as T[];
        return {
          results,
          success: true,
          meta: {
            duration: 0,
            size_after: 0,
            rows_read: results.length,
            rows_written: 0,
            last_row_id: 0,
            changed_db: false,
            changes: 0,
          },
        };
      },
      async run<T = unknown>(): Promise<D1Result<T>> {
        const prepared = sqlite.prepare(sql);
        const info = prepared.run(...(boundValues as never[]));
        return {
          results: [],
          success: true,
          meta: {
            duration: 0,
            size_after: 0,
            rows_read: 0,
            rows_written: Number(info.changes ?? 0),
            last_row_id: Number(info.lastInsertRowid ?? 0),
            changed_db: Number(info.changes ?? 0) > 0,
            changes: Number(info.changes ?? 0),
          },
        };
      },
    };
    return stmt as D1PreparedStatement;
  };

  const d1: Partial<D1Database> = {
    prepare(sql: string) {
      return createStatement(sql);
    },
    async batch<T = unknown>(statements: D1PreparedStatement[]): Promise<D1Result<T>[]> {
      const results: D1Result<T>[] = [];
      for (const s of statements) {
        results.push(await s.run<T>());
      }
      return results;
    },
  };

  return d1 as D1Database;
}

test('upgradeItunesArtworkUrl upgrades 100x100bb to 600x600bb', () => {
  assert.equal(
    upgradeItunesArtworkUrl('https://is1-ssl.mzstatic.com/image/thumb/Music125/v4/xx/100x100bb.jpg'),
    'https://is1-ssl.mzstatic.com/image/thumb/Music125/v4/xx/600x600bb.jpg',
  );
});

test('parseScrobblePayload accepts both batch { events: [...] } and single-event payloads', () => {
  const batch = parseScrobblePayload({
    events: [
      {
        client_event_id: 'evt-1',
        track_name: '夜に駆ける',
        artist_name: 'YOASOBI',
        album_name: 'THE BOOK',
        duration_ms: 261000,
        played_ms: 150000,
        played_at: 1798600000000,
      },
    ],
  });
  assert.equal(batch.length, 1);
  assert.equal(batch[0].clientEventId, 'evt-1');
  assert.equal(batch[0].trackName, '夜に駆ける');

  const single = parseScrobblePayload({
    client_event_id: 'evt-2',
    track_name: 'Idol',
    artist_name: 'YOASOBI',
    played_at: 1798600300000,
  });
  assert.equal(single.length, 1);
  assert.equal(single[0].trackName, 'Idol');
});

test('ingestScrobbleEvents works on legacy v1 D1 without manual migration, enriches 600x600bb artwork, and deduplicates', async () => {
  const db = createTestD1(true); // legacy v1 schema ONLY!
  let itunesCalls = 0;

  const mockItunesFetch = async (input: RequestInfo | URL) => {
    itunesCalls++;
    const reqUrl = String(input);
    assert.ok(reqUrl.includes('itunes.apple.com/search'));
    assert.ok(reqUrl.includes('country=jp'));
    return new Response(
      JSON.stringify({
        resultCount: 1,
        results: [
          {
            trackId: 1491234567,
            collectionName: 'THE BOOK',
            artworkUrl100: 'https://is1-ssl.mzstatic.com/image/thumb/Music/100x100bb.jpg',
            primaryGenreName: 'J-Pop',
            trackTimeMillis: 261000,
          },
        ],
      }),
      { status: 200, headers: { 'Content-Type': 'application/json' } },
    );
  };

  const baseTs = 1_798_600_000_000;

  // 1. First scrobble -> fetches iTunes cover and writes play_history + sync_logs
  const res1 = await ingestScrobbleEvents(
    db,
    [
      {
        clientEventId: 'uuid-001',
        trackName: '夜に駆ける',
        artistName: 'YOASOBI',
        albumName: 'THE BOOK',
        durationMs: 261000,
        playedMs: 140000,
        playedAt: baseTs,
      },
    ],
    mockItunesFetch as typeof fetch,
    baseTs + 1000,
  );

  assert.equal(res1.ok, true);
  assert.equal(res1.insertedCount, 1);
  assert.equal(res1.duplicateCount, 0);
  assert.equal(itunesCalls, 1);

  // Verify 600x600bb artwork and source='scrobble'
  const row1 = await db
    .prepare('SELECT track_id, artwork_url, source FROM play_history LIMIT 1')
    .first<{ track_id: string; artwork_url: string; source: string }>();
  assert.equal(row1?.track_id, '1491234567');
  assert.equal(row1?.artwork_url, 'https://is1-ssl.mzstatic.com/image/thumb/Music/600x600bb.jpg');
  assert.equal(row1?.source, 'scrobble');

  // Verify sync_logs wrote trigger_type = 'scrobble'
  const logRow = await db
    .prepare('SELECT trigger_type, status, http_code, new_tracks_count, message FROM sync_logs ORDER BY id DESC LIMIT 1')
    .first<{
      trigger_type: string;
      status: string;
      http_code: number;
      new_tracks_count: number;
      message: string;
    }>();
  assert.equal(logRow?.trigger_type, 'scrobble');
  assert.equal(logRow?.status, 'success');
  assert.equal(logRow?.http_code, 200);
  assert.equal(logRow?.new_tracks_count, 1);
  assert.ok(logRow?.message.includes('夜に駆ける'));

  // 2. Retry with identical client_event_id -> deduped cleanly
  const res2 = await ingestScrobbleEvents(
    db,
    [
      {
        clientEventId: 'uuid-001',
        trackName: '夜に駆ける',
        artistName: 'YOASOBI',
        albumName: 'THE BOOK',
        durationMs: 261000,
        playedMs: 140000,
        playedAt: baseTs,
      },
    ],
    mockItunesFetch as typeof fetch,
  );
  assert.equal(res2.insertedCount, 0);
  assert.equal(res2.duplicateCount, 1);
  assert.equal(itunesCalls, 1);

  // 3. Different client_event_id within +/- 60s -> deduped by time window fallback
  const res3 = await ingestScrobbleEvents(
    db,
    [
      {
        clientEventId: 'uuid-002-near',
        trackName: '夜に駆ける',
        artistName: 'YOASOBI',
        albumName: 'THE BOOK',
        durationMs: 261000,
        playedMs: 140000,
        playedAt: baseTs + 30_000,
      },
    ],
    mockItunesFetch as typeof fetch,
  );
  assert.equal(res3.insertedCount, 0);
  assert.equal(res3.duplicateCount, 1);
  assert.equal(itunesCalls, 1);

  // 4. Repeat play 5 minutes later -> accepted & reuses local play_history artwork without calling iTunes again!
  const res4 = await ingestScrobbleEvents(
    db,
    [
      {
        clientEventId: 'uuid-003-repeat',
        trackName: '夜に駆ける',
        artistName: 'YOASOBI',
        albumName: 'THE BOOK',
        durationMs: 261000,
        playedMs: 200000,
        playedAt: baseTs + 300_000,
      },
    ],
    mockItunesFetch as typeof fetch,
  );
  assert.equal(res4.insertedCount, 1);
  assert.equal(res4.duplicateCount, 0);
  assert.equal(itunesCalls, 1); // Reused local cache!
});

test('ingestScrobbleEvents does not block when iTunes Search fails or times out', async () => {
  const db = createTestD1(false);
  const failingFetch = async () => {
    throw new Error('network timeout');
  };

  const res = await ingestScrobbleEvents(
    db,
    [
      {
        clientEventId: 'uuid-offline-cover',
        trackName: 'Offline Track',
        artistName: 'Indie Artist',
        albumName: 'Demo',
        durationMs: 180000,
        playedMs: 120000,
        playedAt: 1_798_600_500_000,
      },
    ],
    failingFetch as typeof fetch,
  );

  assert.equal(res.ok, true);
  assert.equal(res.insertedCount, 1);
  const row = await db
    .prepare('SELECT track_name, artwork_url FROM play_history WHERE track_name = ?')
    .bind('Offline Track')
    .first<{ track_name: string; artwork_url: string | null }>();
  assert.equal(row?.track_name, 'Offline Track');
  assert.equal(row?.artwork_url, null);
});

test('computeRangeStartMs: natural week starts on Monday 00:00 in configured timezone', () => {
  const nowUtc = Date.UTC(2026, 11, 30, 3, 0, 0);
  const weekStart = computeRangeStartMs('week', 8, nowUtc);
  assert.equal(weekStart, Date.UTC(2026, 11, 27, 16, 0, 0));
  assert.equal(computeRangeStartMs('month', 8, nowUtc), Date.UTC(2026, 10, 30, 16, 0, 0));
});

test('parseAppleMusicCsv parses Daily Tracks CSV and filters short skips', () => {
  const csv = [
    'Country,Track Identifier,Media type,Date Played,Hours,Play Duration Milliseconds,End Reason Type,Source Type,Play Count,Skip Count,Ignore For Recommendations,Track Description',
    'Japan,12345,AUDIO,20261229,"14, 15",240000,NATURAL_END_OF_TRACK,IPHONE,1,0,false,"YOASOBI - 夜に駆ける"',
    'Japan,67890,AUDIO,20261229,16,5000,TRACK_SKIPPED_FORWARDS,IPHONE,0,1,false,"Skipped Artist - Short Skip"',
  ].join('\n');

  const parsed = parseAppleMusicCsv(csv, 8);
  assert.equal(parsed.totalParsed, 2);
  assert.equal(parsed.skippedShortCount, 1);
  assert.equal(parsed.candidates.length, 1);
});

test('End-to-end Worker API v2.0.0: auth, scrobble, stats, history, export, import, delete', async () => {
  const db = createTestD1(false);
  const env: Env = { DB: db, API_SECRET: 'super-secret-test-key' };
  const ctx = { waitUntil() {}, passThroughOnException() {} } as unknown as ExecutionContext;

  const toIncoming = (req: Request) =>
    req as unknown as Request<unknown, IncomingRequestCfProperties>;

  const authedReq = (pathname: string, init?: RequestInit) =>
    toIncoming(
      new Request(`https://worker.example${pathname}`, {
        ...init,
        headers: {
          'X-API-Key': 'super-secret-test-key',
          ...(init?.headers ?? {}),
        },
      }),
    );

  // 1. Auth rejection on /api/scrobble & /api/stats
  const unauthScrobble = await worker.fetch!(
    toIncoming(
      new Request('https://worker.example/api/scrobble', {
        method: 'POST',
        body: JSON.stringify({ events: [] }),
      }),
    ),
    env,
    ctx,
  );
  assert.equal(unauthScrobble.status, 401);

  // 2. Directly verify stats/history/export/import with seeded scrobble data
  const now = Date.now();
  await ingestScrobbleEvents(
    db,
    [
      {
        clientEventId: 'e2e-1',
        trackName: 'KICK BACK',
        artistName: 'Kenshi Yonezu',
        albumName: 'LOST CORNER',
        durationMs: 193000,
        playedMs: 160000,
        playedAt: now - 5_000,
      },
    ],
    (async () => new Response('fail', { status: 500 })) as typeof fetch,
    now,
  );

  const statsRes = await worker.fetch!(authedReq('/api/stats?range=week'), env, ctx);
  assert.equal(statsRes.status, 200);
  const statsJson = (await statsRes.json()) as {
    totalPlays: number;
    totalDurationMs: number;
    topTracks: Array<{ trackName: string }>;
    syncStatus: { tokenExpired: boolean };
  };
  assert.equal(statsJson.totalPlays, 1);
  assert.equal(statsJson.totalDurationMs, 193000);
  assert.equal(statsJson.topTracks[0].trackName, 'KICK BACK');
  assert.equal(statsJson.syncStatus.tokenExpired, false);

  const histRes = await worker.fetch!(authedReq('/api/history?page=1&limit=30&q=Yonezu'), env, ctx);
  const histJson = (await histRes.json()) as { items: Array<{ id: number }>; total: number };
  assert.equal(histJson.total, 1);
  const insertedId = histJson.items[0].id;

  const exportRes = await worker.fetch!(authedReq('/api/export'), env, ctx);
  const exportText = await exportRes.text();
  const reimportRes = await worker.fetch!(
    authedReq('/api/import-csv', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: exportText,
    }),
    env,
    ctx,
  );
  const reimportJson = (await reimportRes.json()) as { importedCount: number; duplicateCount: number };
  assert.equal(reimportJson.importedCount, 0);
  assert.equal(reimportJson.duplicateCount, 1);

  const delRes = await worker.fetch!(authedReq(`/api/history/${insertedId}`, { method: 'DELETE' }), env, ctx);
  assert.equal(delRes.status, 200);

  // Verify config returns scrobble sync log
  const cfgRes = await worker.fetch!(authedReq('/api/config'), env, ctx);
  const cfgJson = (await cfgRes.json()) as { mode: string; syncLogs: Array<{ triggerType: string }> };
  assert.equal(cfgJson.mode, 'scrobble');
  assert.equal(cfgJson.syncLogs[0].triggerType, 'scrobble');
});
