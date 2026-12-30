import { getAppSettings, insertSyncLog, setConfigValues } from './db.ts';
import type { Env, ParsedTrack, SyncResult, SyncTriggerType } from './types.ts';

const APPLE_RECENT_TRACKS_BASE =
  'https://amp-api.music.apple.com/v1/me/recent/played/tracks?limit=10';

const BROWSER_USER_AGENT =
  'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

interface AppleMusicApiTrack {
  id?: string;
  attributes?: {
    name?: string;
    artistName?: string;
    albumName?: string;
    durationInMillis?: number;
    genreNames?: string[];
    artwork?: {
      url?: string;
    };
  };
}

interface AppleMusicApiResponse {
  data?: AppleMusicApiTrack[];
}

export interface TrackToInsert extends ParsedTrack {
  playedAt: number;
}

export interface SnapshotDiffResult {
  isBaselineInit: boolean;
  newTracksToInsert: TrackToInsert[];
  updatedSnapshotIds: string[];
}

export function normalizeArtworkUrl(rawUrl?: string | null): string {
  if (!rawUrl) return '';
  return rawUrl
    .replace(/\{w\}x\{h\}/gi, '300x300')
    .replace(/\{w\}/gi, '300')
    .replace(/\{h\}/gi, '300')
    .trim();
}

export function extractPrimaryGenre(genreNames?: string[] | null): string {
  if (!Array.isArray(genreNames) || genreNames.length === 0) return '';
  const specific = genreNames.find((g) => g && g.toLowerCase() !== 'music' && g !== '音乐' && g !== 'ミュージック');
  return (specific ?? genreNames[0] ?? '').trim();
}

export function parseAppleMusicTracks(payload: AppleMusicApiResponse): ParsedTrack[] {
  const items = Array.isArray(payload?.data) ? payload.data : [];
  const parsed: ParsedTrack[] = [];

  for (const item of items) {
    const id = (item.id ?? '').trim();
    const attrs = item.attributes;
    if (!id || !attrs) continue;

    parsed.push({
      trackId: id,
      trackName: (attrs.name ?? 'Unknown Track').trim(),
      artistName: (attrs.artistName ?? 'Unknown Artist').trim(),
      albumName: (attrs.albumName ?? '').trim(),
      artworkUrl: normalizeArtworkUrl(attrs.artwork?.url),
      durationMs: Math.max(0, Math.round(Number(attrs.durationInMillis ?? 0) || 0)),
      genre: extractPrimaryGenre(attrs.genreNames),
    });
  }

  return parsed;
}

/**
 * Snapshot diffing & anti-reentry algorithm:
 * 1. Baseline init protection: if previous snapshot is empty, record baseline only without writing history.
 * 2. Fast-path skip: if top 2 track IDs match previous snapshot, skip immediately.
 * 3. Anchor lookup: search for index `k` matching `prevIds[0]`, strongly preferring `k+1 === prevIds[1]`
 *    to prevent false truncation when replaying an older song.
 *    Also handles replaying `prevIds[0]` after other new tracks (`current[0] === prev[0]` while `current[1] !== prev[1]`).
 * 4. Emit `0 .. k-1` in chronological order (`k-1` down to `0`) with timestamps walked backwards by duration (min 1s).
 */
export function computeNewTracks(
  currentTracks: ParsedTrack[],
  prevIds: string[],
  nowMs: number,
): SnapshotDiffResult {
  const currentIds = currentTracks.map((t) => t.trackId);

  if (currentTracks.length === 0) {
    return {
      isBaselineInit: false,
      newTracksToInsert: [],
      updatedSnapshotIds: prevIds,
    };
  }

  // First initialization protection
  if (prevIds.length === 0) {
    return {
      isBaselineInit: true,
      newTracksToInsert: [],
      updatedSnapshotIds: currentIds,
    };
  }

  // Fast skip when leading 2 IDs (or single ID when prev has 1 item) are unchanged
  if (
    (prevIds.length >= 2 &&
      currentIds.length >= 2 &&
      currentIds[0] === prevIds[0] &&
      currentIds[1] === prevIds[1]) ||
    (prevIds.length === 1 && currentIds[0] === prevIds[0])
  ) {
    return {
      isBaselineInit: false,
      newTracksToInsert: [],
      updatedSnapshotIds: currentIds,
    };
  }

  let matchIndex = -1;

  // Pass 1: Strong 2-element anchor match (prevIds[0], prevIds[1])
  if (prevIds.length >= 2) {
    for (let i = 0; i < currentIds.length - 1; i++) {
      if (currentIds[i] === prevIds[0] && currentIds[i + 1] === prevIds[1]) {
        matchIndex = i;
        break;
      }
    }
  }

  // Pass 2: Handle replay of prevIds[0] after new songs:
  // e.g. prev=[A, B, C], user plays X then replays A -> current=[A, X, B, C]
  if (
    matchIndex === -1 &&
    prevIds.length >= 2 &&
    currentIds[0] === prevIds[0] &&
    currentIds[1] !== prevIds[1]
  ) {
    for (let j = 2; j < currentIds.length; j++) {
      const matchesSecond = currentIds[j] === prevIds[1];
      const matchesThird =
        prevIds.length < 3 || j + 1 >= currentIds.length || currentIds[j + 1] === prevIds[2];
      if (matchesSecond && matchesThird) {
        matchIndex = j;
        break;
      }
    }
    // If prevIds[1] wasn't found shifted down, avoid duplicating A
    if (matchIndex === -1) {
      matchIndex = 0;
    }
  }

  // Pass 3: Single-element fallback anchor match on prevIds[0]
  if (matchIndex === -1) {
    for (let i = 0; i < currentIds.length; i++) {
      if (currentIds[i] === prevIds[0]) {
        matchIndex = i;
        break;
      }
    }
  }

  // Pass 4: prevIds[0] was pushed past the 10-track window -> all current tracks are new
  const newCount = matchIndex === -1 ? currentTracks.length : matchIndex;
  if (newCount === 0) {
    return {
      isBaselineInit: false,
      newTracksToInsert: [],
      updatedSnapshotIds: currentIds,
    };
  }

  // Walk timestamps backwards from `nowMs` (index 0 is most recent, index newCount-1 is earliest)
  const timestamps: number[] = new Array(newCount);
  timestamps[0] = nowMs;
  for (let i = 1; i < newCount; i++) {
    const newerTrackDuration = currentTracks[i - 1].durationMs;
    const stepMs = newerTrackDuration > 1000 ? newerTrackDuration : 1000;
    timestamps[i] = timestamps[i - 1] - stepMs;
  }

  // Emit in chronological order: from k-1 down to 0
  const newTracksToInsert: TrackToInsert[] = [];
  for (let i = newCount - 1; i >= 0; i--) {
    newTracksToInsert.push({
      ...currentTracks[i],
      playedAt: timestamps[i],
    });
  }

  return {
    isBaselineInit: false,
    newTracksToInsert,
    updatedSnapshotIds: currentIds,
  };
}

export async function syncAppleMusic(
  env: Env,
  triggerType: SyncTriggerType,
  fetchFn: typeof fetch = fetch,
  nowMs: number = Date.now(),
): Promise<SyncResult> {
  const settings = await getAppSettings(env.DB);
  const devToken = settings.appleDevToken.replace(/^Bearer\s+/i, '').trim();
  const userToken = settings.appleUserToken.trim();

  if (!devToken || !userToken) {
    const message = '尚未配置 Apple Music Developer Token 或 Media-User-Token';
    await insertSyncLog(env.DB, {
      syncedAt: nowMs,
      triggerType,
      status: 'error',
      httpCode: 0,
      newTracksCount: 0,
      message,
    });
    return {
      ok: false,
      status: 'error',
      httpCode: 0,
      newTracksCount: 0,
      latestTracks: [],
      message,
      syncedAt: nowMs,
    };
  }

  const url = settings.apiLang
    ? `${APPLE_RECENT_TRACKS_BASE}&l=${encodeURIComponent(settings.apiLang)}`
    : APPLE_RECENT_TRACKS_BASE;

  let response: Response;
  try {
    response = await fetchFn(url, {
      method: 'GET',
      headers: {
        Authorization: `Bearer ${devToken}`,
        'Media-User-Token': userToken,
        Origin: 'https://music.apple.com',
        Referer: 'https://music.apple.com/',
        'User-Agent': BROWSER_USER_AGENT,
        Accept: 'application/json',
      },
    });
  } catch (err) {
    const errMsg = err instanceof Error ? err.message : String(err);
    const message = `网络请求失败: ${errMsg}`;
    await insertSyncLog(env.DB, {
      syncedAt: nowMs,
      triggerType,
      status: 'error',
      httpCode: 0,
      newTracksCount: 0,
      message,
    });
    return {
      ok: false,
      status: 'error',
      httpCode: 0,
      newTracksCount: 0,
      latestTracks: [],
      message,
      syncedAt: nowMs,
    };
  }

  if (response.status === 401 || response.status === 403) {
    const message = `Apple Music Token 已失效或权限不足 (HTTP ${response.status})，请在设置页重新提取`;
    await insertSyncLog(env.DB, {
      syncedAt: nowMs,
      triggerType,
      status: 'token_expired',
      httpCode: response.status,
      newTracksCount: 0,
      message,
    });
    return {
      ok: false,
      status: 'token_expired',
      httpCode: response.status,
      newTracksCount: 0,
      latestTracks: [],
      message,
      syncedAt: nowMs,
    };
  }

  if (!response.ok) {
    let detail = '';
    try {
      detail = (await response.text()).slice(0, 200);
    } catch {
      detail = '';
    }
    const message = `Apple Music API 返回异常 (HTTP ${response.status})${detail ? `: ${detail}` : ''}`;
    await insertSyncLog(env.DB, {
      syncedAt: nowMs,
      triggerType,
      status: 'error',
      httpCode: response.status,
      newTracksCount: 0,
      message,
    });
    return {
      ok: false,
      status: 'error',
      httpCode: response.status,
      newTracksCount: 0,
      latestTracks: [],
      message,
      syncedAt: nowMs,
    };
  }

  let payload: AppleMusicApiResponse;
  try {
    payload = (await response.json()) as AppleMusicApiResponse;
  } catch (err) {
    const message = `解析 Apple Music 响应 JSON 失败: ${err instanceof Error ? err.message : String(err)}`;
    await insertSyncLog(env.DB, {
      syncedAt: nowMs,
      triggerType,
      status: 'error',
      httpCode: response.status,
      newTracksCount: 0,
      message,
    });
    return {
      ok: false,
      status: 'error',
      httpCode: response.status,
      newTracksCount: 0,
      latestTracks: [],
      message,
      syncedAt: nowMs,
    };
  }

  const currentTracks = parseAppleMusicTracks(payload);
  const latestTracks = currentTracks.slice(0, 3).map((t) => t.trackName);
  const diff = computeNewTracks(currentTracks, settings.lastSnapshotIds, nowMs);

  if (diff.newTracksToInsert.length > 0) {
    const insertStmt = env.DB.prepare(
      `INSERT INTO play_history (track_id, track_name, artist_name, album_name, artwork_url, duration_ms, genre, played_at, source)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    );
    await env.DB.batch(
      diff.newTracksToInsert.map((track) =>
        insertStmt.bind(
          track.trackId,
          track.trackName,
          track.artistName,
          track.albumName || null,
          track.artworkUrl || null,
          track.durationMs,
          track.genre || null,
          track.playedAt,
          triggerType,
        ),
      ),
    );
  }

  if (diff.updatedSnapshotIds.length > 0) {
    await setConfigValues(
      env.DB,
      { last_snapshot_ids: JSON.stringify(diff.updatedSnapshotIds) },
      nowMs,
    );
  }

  let message: string;
  if (currentTracks.length === 0) {
    message = '同步完成：接口未返回最近播放曲目';
  } else if (diff.isBaselineInit) {
    message = `首次同步完成：已建立 ${currentTracks.length} 首曲目基线快照（不重复写入历史）`;
  } else if (diff.newTracksToInsert.length === 0) {
    message = '同步完成：暂无新增播放记录';
  } else {
    message = `同步完成：新增 ${diff.newTracksToInsert.length} 条播放记录`;
  }

  await insertSyncLog(env.DB, {
    syncedAt: nowMs,
    triggerType,
    status: 'success',
    httpCode: response.status,
    newTracksCount: diff.newTracksToInsert.length,
    message,
  });

  return {
    ok: true,
    status: 'success',
    httpCode: response.status,
    newTracksCount: diff.newTracksToInsert.length,
    latestTracks,
    message,
    syncedAt: nowMs,
  };
}
