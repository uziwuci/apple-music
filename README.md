# Apple Music 个人听歌统计（Monorepo）

一套零成本、隐私可控、极简轻量的 Apple Music 个人听歌统计系统，采用单仓库结构：

- `worker/`：单个 Cloudflare Worker（同时承载 `*/10 * * * *` Cron 定时抓取任务 + 对外 JSON REST API）+ Cloudflare D1（SQLite）数据库，无需 Cloudflare Pages。
- `android/`：原生 Android 客户端（Kotlin + Jetpack Compose + Material 3），**仅声明 `INTERNET` 权限**，零后台驻留、零通知监听，支持手绘 Canvas 统计图表与内置 WebView 一键提取上传 Apple Music Token。

---

## 目录结构

```text
apple-music-stats/
├── worker/                         # Cloudflare Worker + D1 后端
│   ├── schema.sql                  # D1 数据库表结构与索引
│   ├── wrangler.toml               # Worker 与 Cron / D1 绑定配置
│   ├── package.json
│   ├── tsconfig.json
│   ├── src/
│   │   ├── index.ts                # fetch (API + X-API-Key 鉴权) & scheduled (Cron)
│   │   ├── appleMusic.ts           # 最近播放抓取、Token 失效检测、快照防重入算法
│   │   ├── stats.ts                # 时区自然周/月/年/全部统计、趋势与 24h 分布
│   │   ├── importer.ts             # 苹果隐私 CSV / JSON 备份解析、跳过过滤与去重
│   │   ├── db.ts                   # D1 查询、配置读写、sync_logs 50 条自动清理
│   │   └── types.ts
│   └── test/
│       └── worker.test.ts          # 覆盖真实 SQLite Schema 的单元与端到端测试
├── android/                        # 原生 Android 客户端
│   ├── app/
│   │   ├── build.gradle.kts        # minSdk 26 / targetSdk 35 / Release R8 混淆压缩
│   │   ├── proguard-rules.pro      # 保留 Kotlinx Serialization 与 @JavascriptInterface
│   │   └── src/main/
│   │       ├── AndroidManifest.xml # 仅申请 android.permission.INTERNET
│   │       └── java/com/applemusicstats/app/
│   │           ├── data/           # API 模型、OkHttp3 客户端、DataStore Preferences
│   │           └── ui/             # 统计 / 记录 / 设置 / 内置 WebView Token 提取器
│   └── gradlew
└── .github/workflows/build-apk.yml # 推送代码自动检查 Worker 并编译产出 APK
```

---

## 一、部署云端 Cloudflare Worker + D1

### 前置准备

- 安装 Node.js 20+（推荐 Node 22）
- 拥有一个免费的 Cloudflare 账号

### 1. 安装依赖并登录 Wrangler

```bash
cd worker
npm install
npx wrangler login
```

### 2. 创建 D1 数据库并初始化表结构

创建数据库：

```bash
npx wrangler d1 create apple-music-stats-db
```

命令会输出类似如下内容：

```toml
[[d1_databases]]
binding = "DB"
database_name = "apple-music-stats-db"
database_id = "xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx"
```

将输出的 `database_id` 填入 `worker/wrangler.toml` 中的 `REPLACE_WITH_YOUR_D1_DATABASE_ID`。

执行远端建表脚本（创建 `play_history`、`app_config`、`sync_logs` 及索引）：

```bash
npm run db:init:remote
```

> 本地开发调试可执行 `npm run db:init:local` 初始化本地 D1。

### 3. 配置安全访问密钥 `API_SECRET`

所有 `/api/*` 接口均通过请求头 `X-API-Key` 校验此密钥，**请勿将密钥硬编码进代码或 `wrangler.toml`**。执行以下命令安全写入 Cloudflare Secret（建议使用至少 24 位随机字符串）：

```bash
npx wrangler secret put API_SECRET
```

### 4. 部署 Worker

```bash
npm run typecheck
npm test
npm run deploy
```

部署成功后，终端会输出 Worker 的公网地址，例如：

```text
https://apple-music-stats-worker.<your-subdomain>.workers.dev
```

`wrangler.toml` 已内置 `[triggers] crons = ["*/10 * * * *"]`，部署后 Cloudflare 会每 10 分钟自动触发抓取。

---

## 二、获取 Android 安装包（APK）

### 方式 A：通过 GitHub Actions 自动编译（推荐）

1. 将本仓库推送到你的 GitHub 仓库（`main` 或 `master` 分支）。
2. 打开仓库的 **Actions** 页面，等待 **Build Android APK & Check Worker** 工作流运行完成。
3. 在该次运行的 **Artifacts** 区域下载：
   - `apple-music-stats-release-apk`（已开启 R8 代码混淆与资源压缩，体积小巧）
   - `apple-music-stats-debug-apk`（调试版本）

> 若希望 Release APK 使用你自己的正式签名密钥，可在 GitHub 仓库 Settings → Secrets 中添加 `ANDROID_KEYSTORE_BASE64`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`（未配置时默认使用 debug keystore 签名，可直接安装到手机）。

### 方式 B：本地编译 APK

需要安装 JDK 17+ 与 Android SDK（API 35）：

```bash
cd android
./gradlew assembleRelease
```

编译产物位于：

```text
android/app/build/outputs/apk/release/app-release.apk
```

---

## 三、首次使用指南

1. 在手机上安装并打开 **乐迹统计**，切换到 **「设置」** 页。
2. 在 **云端连接配置** 中填写：
   - **Cloudflare Worker 地址**：例如 `https://apple-music-stats-worker.xxx.workers.dev`
   - **API_SECRET**：你在第 3 步通过 `wrangler secret put API_SECRET` 设置的密钥
   点击 **「保存并测试连接」**。
3. 点击 **「一键登录并自动提取 Token」**：
   - 在内置网页中点击右上角登录你的 Apple ID（已完整支持 Apple ID OAuth 弹窗与二次验证）。
   - 登录完成后在页面上任意浏览或点击一首歌，App 会通过网络拦截与 JS Hook 双保险自动捕获 `apple_dev_token` 与 `apple_user_token`。
   - 顶部弹出绿色成功卡片后，点击 **「一键上传到云端并测试同步」**。
   - **首次初始化保护**：第一次同步仅记录当前最近播放列表作为基线快照，不会批量写入历史旧歌刷屏；之后每播放新歌，云端每 10 分钟（或手动点击「立即同步」）都会精准增量入库。
4. （可选）导入历史记录：
   - 前往 [privacy.apple.com](https://privacy.apple.com) 申请导出 Apple 媒体服务数据。
   - 解压后找到 `Apple Music - Play History Daily Tracks.csv`（也兼容 `Apple Music Play Activity.csv` 及本 App 导出的 JSON 备份）。
   - 在 App「设置 → 数据工具」点击 **「导入 CSV/JSON」** 即可自动过滤短跳过记录并去重入库。

---

## 四、Worker API 接口一览

所有 `/api/*` 请求均需携带 Header：`X-API-Key: <API_SECRET>`。

| 方法与路径 | 说明 |
| --- | --- |
| `GET /api/stats?range=week\|month\|year\|all&sort=plays\|duration` | 按配置的 `timezone_offset`（自然周从周一 00:00 起算）返回汇总指标、Top 20 歌曲、Top 15 歌手、Top 15 专辑、趋势序列、24 小时时段分布及同步状态 |
| `GET /api/history?page=1&limit=30&q=关键词` | 分页返回播放流水，支持按歌名/歌手/专辑模糊搜索 |
| `DELETE /api/history/:id` | 删除单条误记记录 |
| `GET /api/config` | 返回脱敏后的 Token 状态、`api_lang`、`timezone_offset` 及最近 20 条 `sync_logs` |
| `POST /api/config` | 更新 `appleDevToken`、`appleUserToken`、`apiLang`、`timezoneOffset` |
| `POST /api/sync` | 立即触发一次 Apple Music 抓取并返回新增条数与最新 3 首歌名 |
| `GET /api/export` | 导出完整 `play_history` JSON 备份 |
| `POST /api/import-csv` | 导入苹果隐私 CSV 或本系统导出的 JSON 备份（自动过滤短跳过并按时间戳+歌名去重） |
