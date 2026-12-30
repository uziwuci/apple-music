# Apple Music 个人听歌统计（v2.0.0 · 本地媒体会话监听 + Cloudflare Worker & D1）

一套零成本、无需 Apple Music Token、隐私完全自控的 Apple Music 个人听歌统计方案，采用单仓库（Monorepo）结构：

- `worker/`：单个 Cloudflare Worker（对外 JSON REST API）+ Cloudflare D1（SQLite）数据库，**不再依赖 Apple Music Token 或 Cron 定时抓取**。
- `android/`：原生 Android 客户端（Kotlin + Jetpack Compose + Material 3），通过 `NotificationListenerService` + `MediaSessionManager` 精准监听本机 Apple Music（`com.apple.android.music`）真实播放进度，离线持久化队列 + `WorkManager` 自动补传至你的 Worker & D1。

---

## v2.0.0 核心特性

1. **零 Token 永久免续期**：彻底移除 Apple Music WebView 抓包与云端 Cron，升级后直接复用现有 D1 数据库（`play_history`、`app_config`、`sync_logs`），**无需手动删库或手动迁移表结构**。
2. **精准播放计时与单曲循环**：
   - 仅监听 Apple Music（`com.apple.android.music`）的 `MediaSession` 元数据与播放状态。
   - 仅在 `STATE_PLAYING` 时累计播放毫秒数，暂停即停表。
   - 累计播放 `>= 曲目总时长 50%` 或 `>= 240 秒` 触发有效播放（拿不到总时长时默认 `>= 30 秒` 触发）。
   - 单曲循环自动识别：曲目上报后若进度从后半段（`> 50%`）回到开头（`< 10 秒`），自动重置累计计时和标记继续计数。
3. **本地离线队列 + 自动补传**：达标记录立即写入本地磁盘队列并异步调用 `POST /api/scrobble`；断网或失败时由 `WorkManager`（约束 `NetworkType.CONNECTED`）在恢复网络后自动补传，设置页支持一键手动补传。
4. **幂等防重 + 600×600 高清封面自动补全**：
   - 服务端优先按 `client_event_id` 去重，其次校验同一首歌在 `played_at` 前后 60 秒内是否已入库。
   - 封面优先复用本地 `play_history` 同歌名+歌手记录；若无则以 2 秒超时调用公开免鉴权 iTunes Search API（`country=jp`）并将 `artworkUrl100` 替换为 `600x600bb`；超时或失败直接空封面入库，绝不阻塞上报。

---

## 目录结构

```text
apple-music-stats/
├── worker/                         # Cloudflare Worker + D1 后端
│   ├── schema.sql                  # D1 数据库表结构（兼容 v1.0.0 旧库）
│   ├── wrangler.toml               # Worker 与 D1 绑定配置（Cron 已停用）
│   ├── src/
│   │   ├── index.ts                # REST API 路由与 X-API-Key 鉴权
│   │   ├── scrobble.ts             # POST /api/scrobble 幂等入库与 iTunes 封面补全
│   │   ├── stats.ts                # 时区自然周/月/年/全部统计、趋势与 24h 分布
│   │   ├── importer.ts             # 苹果隐私 CSV / JSON 备份解析与去重
│   │   ├── db.ts                   # D1 查询、配置与 sync_logs 50 条自动清理
│   │   └── types.ts
│   └── test/worker.test.ts         # 覆盖旧库零迁移兼容、幂等防重、封面兜底等测试
├── android/                        # 原生 Android 客户端
│   └── app/src/main/java/com/applemusicstats/app/
│       ├── scrobble/               # AppleMusicListenerService、PlaybackTracker、离线队列、WorkManager
│       ├── data/                   # API 模型、OkHttp3 客户端、DataStore Preferences
│       └── ui/                     # 统计（手绘 Canvas 图表）/ 记录 / 设置（本地监听实时预览）
└── .github/workflows/build-apk.yml # 自动测试 Worker + Android 单测、编译签名 APK 并发布 Release
```

---

## 一、部署 / 升级云端 Cloudflare Worker

### 从 v1.0.0 升级到 v2.0.0

保留你现有的 D1 数据库与 `API_SECRET`，直接拉取代码并重新部署 Worker 即可（`wrangler.toml` 中已注释掉 `[triggers] crons`，且 `POST /api/scrobble` 运行时会自动建去重辅助表，无需手工迁移）：

```bash
cd worker
npm install
npm run typecheck
npm test
npm run deploy
```

### 全新部署

```bash
cd worker
npm install
npx wrangler login
# 若尚未创建 D1，请创建后填入 wrangler.toml 的 database_name / database_id
npm run db:init:remote
npx wrangler secret put API_SECRET
npm run deploy
```

---

## 二、安装与配置 Android 客户端（v2.0.0）

1. 在 GitHub 仓库的 **Releases** 页面下载已签名的 `apple-music-stats-v2.0.0-release.apk` 并安装（也可通过 GitHub Actions Artifacts 或本地 `./gradlew assembleRelease` 获取）。
2. 打开 **乐迹统计 → 设置**：
   - 在 **「云端连接配置」** 填入你的 Cloudflare Worker 地址与 `API_SECRET`，点击 **「保存并测试连接」**。
   - 在 **「本地监听状态」** 卡片中：
     1. 点击 **「通知使用权」→ 去开启**，在系统设置里勾选「乐迹统计」。
     2. 点击 **「电池优化 / 后台运行权限」→ 去设置**，建议设为无限制防止息屏杀后台。
3. 打开手机上的 Apple Music 播放任意歌曲，切回「设置」页即可在 **实时监听预览** 中看到当前歌名、歌手、累计播放秒数与触发进度条；达标后自动推送到云端并可在下方 **云端同步日志** 与 **统计 / 记录** 页查看。

---

## 三、Worker API 接口一览

所有 `/api/*` 请求均需携带 Header：`X-API-Key: <API_SECRET>`。

| 方法与路径 | 说明 |
| --- | --- |
| `POST /api/scrobble` | 单条或批量上报播放事件（`{ "events": [{ client_event_id, track_name, artist_name, album_name, duration_ms, played_ms, played_at }] }`），幂等防重 + 自动补全 600×600 封面并写 `sync_logs` |
| `GET /api/stats?range=week\|month\|year\|all&sort=plays\|duration` | 按 `timezone_offset`（自然周从周一 00:00 起算）返回汇总指标、Top 20 歌曲、Top 15 歌手、Top 15 专辑、趋势序列、24 小时时段分布及同步状态 |
| `GET /api/history?page=1&limit=30&q=关键词` | 分页返回播放流水，支持按歌名/歌手/专辑模糊搜索 |
| `DELETE /api/history/:id` | 删除单条误记记录 |
| `GET /api/config` / `POST /api/config` | 读取配置及最近 20 条云端日志 / 更新统计时区偏移 |
| `GET /api/export` | 导出完整 `play_history` JSON 备份 |
| `POST /api/import-csv` | 导入苹果隐私 CSV 或本系统导出的 JSON 备份（自动过滤短跳过并去重） |
