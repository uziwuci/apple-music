import { syncAppleMusic } from './appleMusic.ts';
import {
  deletePlayHistoryById,
  exportAllPlayHistory,
  getAppSettings,
  getRecentSyncLogs,
  maskToken,
  queryPlayHistory,
  setConfigValues,
} from './db.ts';
import { importPlayHistory } from './importer.ts';
import { getListeningStats } from './stats.ts';
import type { Env, SortBy, StatsRange } from './types.ts';

const ALLOWED_RANGES = new Set<StatsRange>(['week', 'month', 'year', 'all']);
const ALLOWED_SORTS = new Set<SortBy>(['plays', 'duration']);
const ALLOWED_LANGS = new Set(['ja', 'zh-Hans-CN', 'en-US', 'zh-Hant-TW', 'ko']);

const CORS_HEADERS: Record<string, string> = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET, POST, DELETE, OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type, X-API-Key',
};

function jsonResponse(data: unknown, status: number = 200, extraHeaders?: Record<string, string>): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      ...CORS_HEADERS,
      ...extraHeaders,
    },
  });
}

function timingSafeEqual(a: string, b: string): boolean {
  const encoder = new TextEncoder();
  const aBytes = encoder.encode(a);
  const bBytes = encoder.encode(b);
  const maxLen = Math.max(aBytes.length, bBytes.length);
  let diff = aBytes.length ^ bBytes.length;
  for (let i = 0; i < maxLen; i++) {
    diff |= (aBytes[i] ?? 0) ^ (bBytes[i] ?? 0);
  }
  return diff === 0;
}

function isAuthorized(request: Request, env: Env): boolean {
  const secret = (env.API_SECRET ?? '').trim();
  if (!secret) return false;
  const provided = (request.headers.get('X-API-Key') ?? '').trim();
  if (!provided) return false;
  return timingSafeEqual(provided, secret);
}

async function handleApiRequest(request: Request, env: Env, url: URL): Promise<Response> {
  if (!isAuthorized(request, env)) {
    return jsonResponse({ error: 'Unauthorized: invalid or missing X-API-Key' }, 401);
  }

  const { pathname } = url;
  const method = request.method.toUpperCase();

  // GET /api/stats?range=week|month|year|all&sort=plays|duration
  if (method === 'GET' && pathname === '/api/stats') {
    const rawRange = (url.searchParams.get('range') ?? 'week') as StatsRange;
    const range: StatsRange = ALLOWED_RANGES.has(rawRange) ? rawRange : 'week';
    const rawSort = (url.searchParams.get('sort') ?? 'plays') as SortBy;
    const sortBy: SortBy = ALLOWED_SORTS.has(rawSort) ? rawSort : 'plays';
    const stats = await getListeningStats(env.DB, range, sortBy);
    return jsonResponse(stats);
  }

  // GET /api/history?page=1&limit=30&q=keyword
  if (method === 'GET' && pathname === '/api/history') {
    const page = Number(url.searchParams.get('page') ?? '1');
    const limit = Number(url.searchParams.get('limit') ?? '30');
    const query = url.searchParams.get('q') ?? '';
    const history = await queryPlayHistory(env.DB, { page, limit, query });
    return jsonResponse(history);
  }

  // DELETE /api/history/:id
  const deleteMatch = pathname.match(/^\/api\/history\/(\d+)$/);
  if (method === 'DELETE' && deleteMatch) {
    const id = Number(deleteMatch[1]);
    if (!Number.isInteger(id) || id <= 0) {
      return jsonResponse({ error: 'Invalid history record id' }, 400);
    }
    const deleted = await deletePlayHistoryById(env.DB, id);
    if (!deleted) {
      return jsonResponse({ error: 'Record not found' }, 404);
    }
    return jsonResponse({ ok: true, deleted: true, id });
  }

  // GET /api/config
  if (method === 'GET' && pathname === '/api/config') {
    const [settings, syncLogs] = await Promise.all([
      getAppSettings(env.DB),
      getRecentSyncLogs(env.DB, 20),
    ]);
    return jsonResponse({
      hasDevToken: settings.appleDevToken.length > 0,
      devTokenPreview: maskToken(settings.appleDevToken),
      hasUserToken: settings.appleUserToken.length > 0,
      userTokenPreview: maskToken(settings.appleUserToken),
      apiLang: settings.apiLang,
      timezoneOffset: settings.timezoneOffset,
      syncLogs,
    });
  }

  // POST /api/config
  if (method === 'POST' && pathname === '/api/config') {
    let body: Record<string, unknown>;
    try {
      body = (await request.json()) as Record<string, unknown>;
    } catch {
      return jsonResponse({ error: 'Invalid JSON body' }, 400);
    }

    const updates: Record<string, string> = {};

    const rawDevToken = body.appleDevToken ?? body.apple_dev_token;
    if (typeof rawDevToken === 'string' && rawDevToken.trim().length > 0) {
      updates.apple_dev_token = rawDevToken.replace(/^Bearer\s+/i, '').trim();
    }

    const rawUserToken = body.appleUserToken ?? body.apple_user_token;
    if (typeof rawUserToken === 'string' && rawUserToken.trim().length > 0) {
      updates.apple_user_token = rawUserToken.trim();
    }

    const rawLang = body.apiLang ?? body.api_lang;
    if (typeof rawLang === 'string' && rawLang.trim().length > 0) {
      const lang = rawLang.trim();
      if (!ALLOWED_LANGS.has(lang)) {
        return jsonResponse(
          { error: `Unsupported api_lang "${lang}". Supported: ${Array.from(ALLOWED_LANGS).join(', ')}` },
          400,
        );
      }
      updates.api_lang = lang;
    }

    const rawTz = body.timezoneOffset ?? body.timezone_offset;
    if (rawTz !== undefined && rawTz !== null && rawTz !== '') {
      const tz = Number(rawTz);
      if (!Number.isFinite(tz) || tz < -12 || tz > 14) {
        return jsonResponse({ error: 'timezone_offset must be between -12 and 14' }, 400);
      }
      updates.timezone_offset = String(tz);
    }

    await setConfigValues(env.DB, updates);
    const updatedSettings = await getAppSettings(env.DB);
    return jsonResponse({
      ok: true,
      hasDevToken: updatedSettings.appleDevToken.length > 0,
      devTokenPreview: maskToken(updatedSettings.appleDevToken),
      hasUserToken: updatedSettings.appleUserToken.length > 0,
      userTokenPreview: maskToken(updatedSettings.appleUserToken),
      apiLang: updatedSettings.apiLang,
      timezoneOffset: updatedSettings.timezoneOffset,
    });
  }

  // POST /api/sync
  if (method === 'POST' && pathname === '/api/sync') {
    const result = await syncAppleMusic(env, 'manual');
    return jsonResponse(result, 200);
  }

  // GET /api/export
  if (method === 'GET' && pathname === '/api/export') {
    const tracks = await exportAllPlayHistory(env.DB);
    return jsonResponse(
      {
        version: 1,
        exportedAt: Date.now(),
        count: tracks.length,
        tracks,
      },
      200,
      {
        'Content-Disposition': 'attachment; filename="apple-music-history-backup.json"',
      },
    );
  }

  // POST /api/import-csv
  if (method === 'POST' && pathname === '/api/import-csv') {
    const rawBody = await request.text();
    if (!rawBody.trim()) {
      return jsonResponse({ error: 'Empty request body' }, 400);
    }
    try {
      const result = await importPlayHistory(env.DB, rawBody, request.headers.get('Content-Type'));
      return jsonResponse(result);
    } catch (err) {
      return jsonResponse(
        { error: `导入解析失败: ${err instanceof Error ? err.message : String(err)}` },
        400,
      );
    }
  }

  return jsonResponse({ error: 'Not Found' }, 404);
}

const worker: ExportedHandler<Env> = {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method.toUpperCase() === 'OPTIONS') {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    if (url.pathname === '/' || url.pathname === '/health') {
      return jsonResponse({ service: 'apple-music-stats-worker', status: 'ok' });
    }

    if (url.pathname.startsWith('/api/')) {
      try {
        return await handleApiRequest(request, env, url);
      } catch (err) {
        console.error('API request failed:', err);
        return jsonResponse(
          { error: err instanceof Error ? err.message : 'Internal Server Error' },
          500,
        );
      }
    }

    return jsonResponse({ error: 'Not Found' }, 404);
  },

  async scheduled(_controller: ScheduledController, env: Env, ctx: ExecutionContext): Promise<void> {
    ctx.waitUntil(
      syncAppleMusic(env, 'cron').catch((err) => {
        console.error('Scheduled sync failed:', err);
      }),
    );
  },
};

export default worker;
