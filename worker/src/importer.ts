import { getAppSettings } from './db.ts';
import type { ImportResult } from './types.ts';

const MIN_VALID_PLAY_MS = 30_000;
const HOUR_MS = 3600 * 1000;

export interface ImportTrackCandidate {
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

export interface ParsedImportBatch {
  format: 'csv' | 'json';
  totalParsed: number;
  skippedShortCount: number;
  candidates: ImportTrackCandidate[];
}

/**
 * RFC 4180 CSV parser supporting UTF-8 BOM, CRLF/LF, quoted fields with commas, and escaped double quotes.
 */
export function parseCsv(text: string): string[][] {
  const cleaned = text.replace(/^\uFEFF/, '');
  const rows: string[][] = [];
  let row: string[] = [];
  let field = '';
  let inQuotes = false;

  for (let i = 0; i < cleaned.length; i++) {
    const ch = cleaned[i];
    if (inQuotes) {
      if (ch === '"') {
        if (cleaned[i + 1] === '"') {
          field += '"';
          i++;
        } else {
          inQuotes = false;
        }
      } else {
        field += ch;
      }
    } else {
      if (ch === '"') {
        inQuotes = true;
      } else if (ch === ',') {
        row.push(field);
        field = '';
      } else if (ch === '\r') {
        if (cleaned[i + 1] === '\n') {
          i++;
        }
        row.push(field);
        field = '';
        if (row.some((cell) => cell.trim() !== '')) {
          rows.push(row);
        }
        row = [];
      } else if (ch === '\n') {
        row.push(field);
        field = '';
        if (row.some((cell) => cell.trim() !== '')) {
          rows.push(row);
        }
        row = [];
      } else {
        field += ch;
      }
    }
  }

  row.push(field);
  if (row.some((cell) => cell.trim() !== '')) {
    rows.push(row);
  }

  return rows;
}

function splitArtistAndTrack(description: string): { artistName: string; trackName: string } {
  const trimmed = description.trim();
  const sepIndex = trimmed.indexOf(' - ');
  if (sepIndex > 0) {
    return {
      artistName: trimmed.slice(0, sepIndex).trim() || 'Unknown Artist',
      trackName: trimmed.slice(sepIndex + 3).trim() || trimmed,
    };
  }
  return {
    artistName: 'Unknown Artist',
    trackName: trimmed || 'Unknown Track',
  };
}

function parseDatePlayedMs(
  dateStr: string,
  hoursStr: string,
  timezoneOffsetHours: number,
): number | null {
  const digits = dateStr.replace(/[^0-9]/g, '');
  if (digits.length !== 8) return null;

  const year = Number(digits.slice(0, 4));
  const month = Number(digits.slice(4, 6));
  const day = Number(digits.slice(6, 8));
  if (!year || month < 1 || month > 12 || day < 1 || day > 31) return null;

  const hourMatch = hoursStr.match(/\d{1,2}/);
  const hour = hourMatch ? Math.max(0, Math.min(23, Number(hourMatch[0]))) : 12;
  const offsetMs = Math.round(timezoneOffsetHours * HOUR_MS);
  return Date.UTC(year, month - 1, day, hour, 0, 0, 0) - offsetMs;
}

function isShortSkip(playDurationMs: number, mediaDurationMs: number, playCount?: number, skipCount?: number): boolean {
  if (playCount !== undefined && playCount === 0 && (skipCount ?? 0) > 0) {
    return true;
  }
  if (playDurationMs <= 0) {
    return mediaDurationMs > 0;
  }
  if (playDurationMs >= MIN_VALID_PLAY_MS) {
    return false;
  }
  // Allow genuinely short tracks (e.g. 20s interlude) if played at least 50% through
  if (mediaDurationMs > 0 && playDurationMs >= mediaDurationMs * 0.5) {
    return false;
  }
  return true;
}

function parseJsonImport(parsed: unknown): ParsedImportBatch {
  const rawItems: unknown[] = Array.isArray(parsed)
    ? parsed
    : typeof parsed === 'object' && parsed !== null && Array.isArray((parsed as { tracks?: unknown[] }).tracks)
      ? (parsed as { tracks: unknown[] }).tracks
      : typeof parsed === 'object' && parsed !== null && Array.isArray((parsed as { items?: unknown[] }).items)
        ? (parsed as { items: unknown[] }).items
        : [];

  const candidates: ImportTrackCandidate[] = [];
  let totalParsed = 0;
  let skippedShortCount = 0;

  for (const item of rawItems) {
    if (!item || typeof item !== 'object') continue;
    const obj = item as Record<string, unknown>;
    const trackName = String(obj.trackName ?? obj.track_name ?? '').trim();
    const playedAt = Number(obj.playedAt ?? obj.played_at ?? 0);
    if (!trackName || !Number.isFinite(playedAt) || playedAt <= 0) continue;

    totalParsed++;
    const durationMs = Math.max(0, Math.round(Number(obj.durationMs ?? obj.duration_ms ?? 0) || 0));
    const artistName = String(obj.artistName ?? obj.artist_name ?? 'Unknown Artist').trim() || 'Unknown Artist';
    const trackId =
      String(obj.trackId ?? obj.track_id ?? '').trim() ||
      `import:${artistName.toLowerCase()}:${trackName.toLowerCase()}`;

    candidates.push({
      trackId,
      trackName,
      artistName,
      albumName: String(obj.albumName ?? obj.album_name ?? '').trim(),
      artworkUrl: String(obj.artworkUrl ?? obj.artwork_url ?? '').trim(),
      durationMs,
      genre: String(obj.genre ?? '').trim(),
      playedAt: Math.round(playedAt),
      source: String(obj.source ?? 'csv_import').trim() || 'csv_import',
    });
  }

  return {
    format: 'json',
    totalParsed,
    skippedShortCount,
    candidates,
  };
}

export function parseAppleMusicCsv(
  csvText: string,
  timezoneOffsetHours: number,
): ParsedImportBatch {
  const rows = parseCsv(csvText);
  if (rows.length < 2) {
    return { format: 'csv', totalParsed: 0, skippedShortCount: 0, candidates: [] };
  }

  const headerIndex = new Map<string, number>();
  rows[0].forEach((header, idx) => {
    headerIndex.set(header.trim().toLowerCase(), idx);
  });

  const getCell = (row: string[], ...possibleHeaders: string[]): string => {
    for (const h of possibleHeaders) {
      const idx = headerIndex.get(h.toLowerCase());
      if (idx !== undefined && idx < row.length) {
        return row[idx].trim();
      }
    }
    return '';
  };

  const candidates: ImportTrackCandidate[] = [];
  let totalParsed = 0;
  let skippedShortCount = 0;

  for (let r = 1; r < rows.length; r++) {
    const row = rows[r];
    if (!row || row.length === 0) continue;

    // Detect both "Apple Music - Play History Daily Tracks.csv" and "Apple Music Play Activity.csv"
    const trackDescription = getCell(row, 'Track Description', 'Track Reference');
    const explicitSongName = getCell(row, 'Song Name', 'Content Name', 'Track Name');
    const explicitArtistName = getCell(row, 'Artist Name');
    const albumName = getCell(row, 'Album Name', 'Container Name');
    const genre = getCell(row, 'Genre');
    const rawTrackId = getCell(row, 'Track Identifier', 'Apple Music Track Identifier');

    let trackName = explicitSongName;
    let artistName = explicitArtistName;

    if (!trackName && trackDescription) {
      const split = splitArtistAndTrack(trackDescription);
      trackName = split.trackName;
      if (!artistName) artistName = split.artistName;
    }

    if (!trackName) continue;
    if (!artistName) artistName = 'Unknown Artist';

    const playDurationMs = Math.max(
      0,
      Math.round(Number(getCell(row, 'Play Duration Milliseconds')) || 0),
    );
    const mediaDurationMs = Math.max(
      0,
      Math.round(Number(getCell(row, 'Media Duration In Milliseconds', 'Media duration in millis')) || 0),
    );
    const rawPlayCount = getCell(row, 'Play Count');
    const rawSkipCount = getCell(row, 'Skip Count');
    const playCount = rawPlayCount !== '' ? Math.max(0, parseInt(rawPlayCount, 10) || 0) : undefined;
    const skipCount = rawSkipCount !== '' ? Math.max(0, parseInt(rawSkipCount, 10) || 0) : undefined;

    // Timestamp resolution
    let basePlayedAt: number | null = null;
    const isoTimestamp = getCell(
      row,
      'Event End Timestamp',
      'Event Start Timestamp',
      'Event Received Timestamp',
    );
    if (isoTimestamp) {
      const parsedTs = Date.parse(isoTimestamp);
      if (Number.isFinite(parsedTs)) {
        basePlayedAt = parsedTs;
      }
    }

    if (basePlayedAt === null) {
      const datePlayed = getCell(row, 'Date Played');
      const hours = getCell(row, 'Hours');
      if (datePlayed) {
        basePlayedAt = parseDatePlayedMs(datePlayed, hours, timezoneOffsetHours);
      }
    }

    if (basePlayedAt === null) continue;

    totalParsed++;

    const endReason = getCell(row, 'End Reason Type').toUpperCase();
    const effectivePlayCount = playCount !== undefined ? playCount : 1;
    const perPlayDurationMs =
      effectivePlayCount > 1 && playDurationMs > 0
        ? Math.round(playDurationMs / effectivePlayCount)
        : playDurationMs;

    if (
      isShortSkip(perPlayDurationMs, mediaDurationMs, playCount, skipCount) ||
      (endReason.includes('SKIPPED') && perPlayDurationMs < MIN_VALID_PLAY_MS)
    ) {
      skippedShortCount++;
      continue;
    }

    const durationMs =
      mediaDurationMs > 0
        ? mediaDurationMs
        : perPlayDurationMs > 0
          ? perPlayDurationMs
          : 180_000;

    const trackId =
      rawTrackId || `csv:${artistName.toLowerCase()}:${trackName.toLowerCase()}`;

    // Daily Tracks CSV can aggregate multiple plays of the same track on the same day/hour
    const repeatCount = Math.max(1, Math.min(20, effectivePlayCount));
    for (let k = 0; k < repeatCount; k++) {
      candidates.push({
        trackId,
        trackName,
        artistName,
        albumName,
        artworkUrl: '',
        durationMs,
        genre,
        playedAt: basePlayedAt + k * 1000,
        source: 'csv_import',
      });
    }
  }

  return {
    format: 'csv',
    totalParsed,
    skippedShortCount,
    candidates,
  };
}

export function parseImportPayload(
  rawBody: string,
  contentType: string | null,
  timezoneOffsetHours: number,
): ParsedImportBatch {
  const trimmed = rawBody.trim();
  if (!trimmed) {
    return { format: 'csv', totalParsed: 0, skippedShortCount: 0, candidates: [] };
  }

  const looksJson =
    (contentType?.toLowerCase().includes('application/json') ?? false) ||
    trimmed.startsWith('{') ||
    trimmed.startsWith('[');

  if (looksJson) {
    const parsed = JSON.parse(trimmed) as unknown;
    // Allow JSON envelope `{ csv: "..." }` as a convenience for clients
    if (
      typeof parsed === 'object' &&
      parsed !== null &&
      typeof (parsed as { csv?: unknown }).csv === 'string'
    ) {
      return parseAppleMusicCsv((parsed as { csv: string }).csv, timezoneOffsetHours);
    }
    return parseJsonImport(parsed);
  }

  return parseAppleMusicCsv(trimmed, timezoneOffsetHours);
}

export async function importPlayHistory(
  db: D1Database,
  rawBody: string,
  contentType: string | null,
): Promise<ImportResult> {
  const settings = await getAppSettings(db);
  const batch = parseImportPayload(rawBody, contentType, settings.timezoneOffset);

  if (batch.candidates.length === 0) {
    return {
      ok: true,
      format: batch.format,
      totalParsed: batch.totalParsed,
      importedCount: 0,
      skippedShortCount: batch.skippedShortCount,
      duplicateCount: 0,
    };
  }

  // In-memory deduplication by (playedAt, trackName)
  const dedupedCandidates: ImportTrackCandidate[] = [];
  const seenKeys = new Set<string>();
  let duplicateCount = 0;

  for (const item of batch.candidates) {
    const key = `${item.playedAt}|${item.trackName}`;
    if (seenKeys.has(key)) {
      duplicateCount++;
      continue;
    }
    seenKeys.add(key);
    dedupedCandidates.push(item);
  }

  // Query existing rows within the imported time span to deduplicate against D1
  let minTs = dedupedCandidates[0].playedAt;
  let maxTs = dedupedCandidates[0].playedAt;
  for (const item of dedupedCandidates) {
    if (item.playedAt < minTs) minTs = item.playedAt;
    if (item.playedAt > maxTs) maxTs = item.playedAt;
  }

  const existingResult = await db
    .prepare(
      `SELECT played_at, track_name
       FROM play_history
       WHERE played_at >= ? AND played_at <= ?`,
    )
    .bind(minTs, maxTs)
    .all<{ played_at: number; track_name: string }>();

  const existingKeys = new Set<string>();
  for (const row of existingResult.results ?? []) {
    existingKeys.add(`${Number(row.played_at)}|${row.track_name}`);
  }

  const toInsert: ImportTrackCandidate[] = [];
  for (const item of dedupedCandidates) {
    const key = `${item.playedAt}|${item.trackName}`;
    if (existingKeys.has(key)) {
      duplicateCount++;
    } else {
      toInsert.push(item);
    }
  }

  // Batch insert in chunks of 50 to stay well within D1 limits
  const insertStmt = db.prepare(
    `INSERT INTO play_history (track_id, track_name, artist_name, album_name, artwork_url, duration_ms, genre, played_at, source)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
  );

  const CHUNK_SIZE = 50;
  for (let i = 0; i < toInsert.length; i += CHUNK_SIZE) {
    const chunk = toInsert.slice(i, i + CHUNK_SIZE);
    await db.batch(
      chunk.map((item) =>
        insertStmt.bind(
          item.trackId,
          item.trackName,
          item.artistName,
          item.albumName || null,
          item.artworkUrl || null,
          item.durationMs,
          item.genre || null,
          item.playedAt,
          item.source,
        ),
      ),
    );
  }

  return {
    ok: true,
    format: batch.format,
    totalParsed: batch.totalParsed,
    importedCount: toInsert.length,
    skippedShortCount: batch.skippedShortCount,
    duplicateCount,
  };
}
