-- Apple Music Personal Listening Stats - Cloudflare D1 Schema

CREATE TABLE IF NOT EXISTS play_history (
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

CREATE INDEX IF NOT EXISTS idx_play_history_played_at ON play_history (played_at DESC);
CREATE INDEX IF NOT EXISTS idx_play_history_track_id ON play_history (track_id);
CREATE INDEX IF NOT EXISTS idx_play_history_artist_name ON play_history (artist_name);
CREATE INDEX IF NOT EXISTS idx_play_history_dedup ON play_history (played_at, track_name);

CREATE TABLE IF NOT EXISTS app_config (
  key TEXT PRIMARY KEY,
  value TEXT,
  updated_at INTEGER
);

-- Default configuration values (safe to re-run)
INSERT OR IGNORE INTO app_config (key, value, updated_at) VALUES ('api_lang', 'ja', 0);
INSERT OR IGNORE INTO app_config (key, value, updated_at) VALUES ('timezone_offset', '8', 0);

CREATE TABLE IF NOT EXISTS sync_logs (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  synced_at INTEGER,
  trigger_type TEXT,
  status TEXT,
  http_code INTEGER,
  new_tracks_count INTEGER,
  message TEXT
);

CREATE INDEX IF NOT EXISTS idx_sync_logs_synced_at ON sync_logs (synced_at DESC);

-- v2.0.0 本地推送幂等去重表（Worker 运行时亦会自动建表，无需手动迁移旧库）
CREATE TABLE IF NOT EXISTS scrobble_dedup (
  client_event_id TEXT PRIMARY KEY,
  played_at INTEGER NOT NULL,
  created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_scrobble_dedup_played_at ON scrobble_dedup (played_at DESC);
