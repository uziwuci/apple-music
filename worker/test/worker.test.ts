import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import test from 'node:test';

import {
  computeNewTracks,
  normalizeArtworkUrl,
  parseAppleMusicTracks,
  syncAppleMusic,
} from '../src/appleMusic.ts';
import { parseAppleMusicCsv } from '../src/importer.ts';
import worker from '../src/index.ts';
import { computeRangeStartMs } from '../src/stats.ts';
import type { Env, ParsedTrack } from '../src/types.ts';

/**
 * Lightweight D1Database adapter backed by Node 22 built-in SQLite for true SQL end-to-end tests.
 */
function createTestD1(): D1Database {
  const sqlite = new DatabaseSync(':memory:');
  const schemaPath = path.resolve(import.meta.dirname, '../schema.sql');
  const schemaSql = fs.readFileSync(schemaPath, 'utf8');
  sqlite.exec(schemaSql);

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

function makeTrack(id: string, durationMs: number = 200_000): ParsedTrack {
  return {
    trackId: id,
    trackName: `Track ${id}`,
    artistName: `Artist ${id}`,
    albumName: `Album ${id}`,
    artworkUrl: `https://example.com/${id}/300x300bb.jpg`,
    durationMs,
    genre: 'Pop',
  };
}

test('normalizeArtworkUrl replaces {w}x{h} with 300x300', () => {
  assert.equal(
    normalizeArtworkUrl('https://is1-ssl.mzstatic.com/image/thumb/Music/{w}x{h}bb.jpg'),
    'https://is1-ssl.mzstatic.com/image/thumb/Music/300x300bb.jpg',
  );
});

test('computeNewTracks: first sync initializes baseline without inserting history', () => {
  const tracks = [makeTrack('t1'), makeTrack('t2'), makeTrack('t3')];
  const diff = computeNewTracks(tracks, [], 1_700_000_000_000);
  assert.equal(diff.isBaselineInit, true);
  assert.equal(diff.newTracksToInsert.length, 0);
  assert.deepEqual(diff.updatedSnapshotIds, ['t1', 't2', 't3']);
});

test('computeNewTracks: fast skips when leading 2 IDs match', () => {
  const tracks = [makeTrack('t1'), makeTrack('t2'), makeTrack('t3')];
  const diff = computeNewTracks(tracks, ['t1', 't2', 't9'], 1_700_000_000_000);
  assert.equal(diff.isBaselineInit, false);
  assert.equal(diff.newTracksToInsert.length, 0);
});

test('computeNewTracks: inserts k-1..0 chronologically with duration-adjusted timestamps', () => {
  const now = 1_700_000_500_000;
  const tracks = [
    makeTrack('new2', 180_000),
    makeTrack('new1', 210_000),
    makeTrack('old1', 190_000),
    makeTrack('old2', 200_000),
  ];
  const diff = computeNewTracks(tracks, ['old1', 'old2', 'old3'], now);
  assert.equal(diff.newTracksToInsert.length, 2);
  // Chronological order: new1 first, then new2
  assert.equal(diff.newTracksToInsert[0].trackId, 'new1');
  assert.equal(diff.newTracksToInsert[1].trackId, 'new2');
  assert.equal(diff.newTracksToInsert[1].playedAt, now);
  assert.equal(diff.newTracksToInsert[0].playedAt, now - 180_000);
});

test('computeNewTracks: strong 2-item match prevents premature stop on replayed old1', () => {
  // User previously had [old1, old2, old3].
  // Then played [newA], then replayed [old1], then played [newB] -> wait: in a list where old1 could appear twice or shift:
  // If old1 appears at index 1 without old2 after it, and (old1, old2) appears at index 3:
  const tracks = [
    makeTrack('newC'),
    makeTrack('old1'),
    makeTrack('newA'),
    makeTrack('old1'),
    makeTrack('old2'),
  ];
  const diff = computeNewTracks(tracks, ['old1', 'old2'], 1_700_000_500_000);
  assert.equal(diff.newTracksToInsert.length, 3);
  assert.deepEqual(
    diff.newTracksToInsert.map((t) => t.trackId),
    ['newA', 'old1', 'newC'],
  );
});

test('computeRangeStartMs: natural week starts on Monday 00:00 in configured timezone', () => {
  // 2026-12-30 03:00 UTC is 2026-12-30 11:00 UTC+8 (Wednesday).
  // Monday of that week in UTC+8 is 2026-12-28 00:00 UTC+8 = 2026-12-27 16:00 UTC.
  const nowUtc = Date.UTC(2026, 11, 30, 3, 0, 0);
  const weekStart = computeRangeStartMs('week', 8, nowUtc);
  assert.equal(weekStart, Date.UTC(2026, 11, 27, 16, 0, 0));

  // Sunday 2027-01-03 15:00 UTC is Sunday 23:00 UTC+8 -> still Monday 2026-12-28 00:00 UTC+8
  const sundayLateUtc8 = Date.UTC(2027, 0, 3, 15, 0, 0);
  assert.equal(computeRangeStartMs('week', 8, sundayLateUtc8), Date.UTC(2026, 11, 27, 16, 0, 0));

  // Month start in UTC+8 for Dec 2026 -> 2026-11-30 16:00 UTC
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
  assert.equal(parsed.candidates[0].artistName, 'YOASOBI');
  assert.equal(parsed.candidates[0].trackName, '夜に駆ける');
  assert.equal(parsed.candidates[0].trackId, '12345');
});

test('End-to-end Worker API: auth, config, sync, stats, history, export, import, log pruning', async () => {
  const db = createTestD1();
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

  // 1. Auth rejection on missing/wrong API key
  const unauthRes = await worker.fetch!(
    toIncoming(new Request('https://worker.example/api/stats')),
    env,
    ctx,
  );
  assert.equal(unauthRes.status, 401);

  // 2. Save config
  const configPost = await worker.fetch!(
    authedReq('/api/config', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        appleDevToken: 'Bearer eyJhbGciOiJFUzI1NiJ9.dev_token_sample_123456',
        appleUserToken: 'user_token_sample_abcdef123456',
        apiLang: 'ja',
        timezoneOffset: 8,
      }),
    }),
    env,
    ctx,
  );
  assert.equal(configPost.status, 200);
  const configJson = (await configPost.json()) as Record<string, unknown>;
  assert.equal(configJson.hasDevToken, true);
  assert.equal(configJson.hasUserToken, true);
  // Ensure tokens are masked, never plaintext
  assert.ok(!String(configJson.devTokenPreview).includes('dev_token_sample'));
  assert.ok(!String(configJson.userTokenPreview).includes('user_token_sample'));

  // 3. Sync lifecycle: baseline init -> incremental insert -> token expired
  const mockFetchBaseline = async (input: RequestInfo | URL, init?: RequestInit) => {
    const reqUrl = String(input);
    assert.ok(reqUrl.includes('limit=10'));
    assert.ok(reqUrl.includes('l=ja'));
    const headers = init?.headers as Record<string, string>;
    assert.equal(headers.Origin, 'https://music.apple.com');
    assert.equal(headers.Referer, 'https://music.apple.com/');
    assert.ok(headers.Authorization.startsWith('Bearer eyJhbG'));
    return new Response(
      JSON.stringify({
        data: [
          {
            id: 'a1',
            attributes: {
              name: 'Baseline Song 1',
              artistName: 'Artist A',
              albumName: 'Album A',
              durationInMillis: 210000,
              genreNames: ['J-Pop', 'Music'],
              artwork: { url: 'https://img.example/{w}x{h}bb.jpg' },
            },
          },
          {
            id: 'a2',
            attributes: {
              name: 'Baseline Song 2',
              artistName: 'Artist B',
              albumName: 'Album B',
              durationInMillis: 180000,
              genreNames: ['Pop'],
              artwork: { url: 'https://img.example/{w}x{h}bb.jpg' },
            },
          },
        ],
      }),
      { status: 200, headers: { 'Content-Type': 'application/json' } },
    );
  };

  const now = Date.now();
  const r1 = await syncAppleMusic(env, 'manual', mockFetchBaseline as typeof fetch, now - 600_000);
  assert.equal(r1.ok, true);
  assert.equal(r1.newTracksCount, 0); // Baseline protection!

  const mockFetchIncremental = async () =>
    new Response(
      JSON.stringify({
        data: [
          {
            id: 'n1',
            attributes: {
              name: 'New Hit Song',
              artistName: 'Kenshi Yonezu',
              albumName: 'LOST CORNER',
              durationInMillis: 245000,
              genreNames: ['J-Pop'],
              artwork: { url: 'https://img.example/n1/{w}x{h}bb.jpg' },
            },
          },
          {
            id: 'a1',
            attributes: { name: 'Baseline Song 1', artistName: 'Artist A', durationInMillis: 210000 },
          },
          {
            id: 'a2',
            attributes: { name: 'Baseline Song 2', artistName: 'Artist B', durationInMillis: 180000 },
          },
        ],
      }),
      { status: 200, headers: { 'Content-Type': 'application/json' } },
    );

  const r2 = await syncAppleMusic(env, 'cron', mockFetchIncremental as typeof fetch, now);
  assert.equal(r2.ok, true);
  assert.equal(r2.newTracksCount, 1);
  assert.deepEqual(r2.latestTracks, ['New Hit Song', 'Baseline Song 1', 'Baseline Song 2']);

  // 4. Stats endpoint reflects the new track
  const statsRes = await worker.fetch!(authedReq('/api/stats?range=week'), env, ctx);
  assert.equal(statsRes.status, 200);
  const statsJson = (await statsRes.json()) as {
    totalPlays: number;
    totalDurationMs: number;
    topTracks: Array<{ trackName: string; artworkUrl: string }>;
    hourlyDistribution: unknown[];
    trend: unknown[];
    syncStatus: { tokenExpired: boolean };
  };
  assert.equal(statsJson.totalPlays, 1);
  assert.equal(statsJson.totalDurationMs, 245000);
  assert.equal(statsJson.topTracks[0].trackName, 'New Hit Song');
  assert.equal(statsJson.topTracks[0].artworkUrl, 'https://img.example/n1/300x300bb.jpg');
  assert.equal(statsJson.hourlyDistribution.length, 24);
  assert.equal(statsJson.trend.length, 7);
  assert.equal(statsJson.syncStatus.tokenExpired, false);

  // 5. History search, export, import deduplication, and delete
  const histRes = await worker.fetch!(authedReq('/api/history?page=1&limit=30&q=Yonezu'), env, ctx);
  const histJson = (await histRes.json()) as { items: Array<{ id: number; trackName: string }>; total: number };
  assert.equal(histJson.total, 1);
  const insertedId = histJson.items[0].id;

  const exportRes = await worker.fetch!(authedReq('/api/export'), env, ctx);
  const exportText = await exportRes.text();
  // Re-importing the exact same backup should report 1 duplicate and 0 newly imported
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

  // 6. Token expiration detection (HTTP 401)
  const mockFetch401 = async () => new Response('Unauthorized', { status: 401 });
  const r3 = await syncAppleMusic(env, 'cron', mockFetch401 as typeof fetch, now + 60_000);
  assert.equal(r3.ok, false);
  assert.equal(r3.status, 'token_expired');

  const statsAfter401 = await (
    await worker.fetch!(authedReq('/api/stats?range=all'), env, ctx)
  ).json() as { syncStatus: { tokenExpired: boolean } };
  assert.equal(statsAfter401.syncStatus.tokenExpired, true);

  // 7. Verify sync_logs retention strictly caps at 50 rows
  for (let i = 0; i < 55; i++) {
    await syncAppleMusic(env, 'cron', mockFetch401 as typeof fetch, now + 100_000 + i * 1000);
  }
  const logCountRow = await db.prepare('SELECT COUNT(*) AS cnt FROM sync_logs').first<{ cnt: number }>();
  assert.equal(logCountRow?.cnt, 50);
});

test('parseAppleMusicTracks handles missing optional fields gracefully', () => {
  const tracks = parseAppleMusicTracks({
    data: [
      {
        id: '100',
        attributes: {
          name: 'Minimal Song',
          artistName: 'Minimal Artist',
        },
      },
    ],
  });
  assert.equal(tracks.length, 1);
  assert.equal(tracks[0].durationMs, 0);
  assert.equal(tracks[0].albumName, '');
  assert.equal(tracks[0].artworkUrl, '');
});
