# 更新日志 / Changelog

本项目的所有重要变更都记录在此。

格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

> 说明：本文件由项目内原有的交付说明整理而来，已移除其中的本机构建路径、设备与网络环境信息。

## [未发布 / Unreleased]

### 变更
- 开源发布准备：移除第三方代码（FAKit 参考源码）、移除从站点下载的受版权保护的小说 PDF 样例、清理测试快照中的第三方个人信息与签名 token。
- 移除开发环境相关的本机路径与网络信息，改为通用写法。
- 新增 `LICENSE`（GPL-3.0）、`.gitignore`、本 `CHANGELOG.md`。
- 为全部源文件添加 SPDX 版权与许可证声明。
- `README.md` 重写：补充英文简介、环境要求、站点来源表、许可证与依赖兼容性说明、免责声明。
- `gradle.properties` 移出仅适用于个别构建环境的 `android.aapt2FromMavenOverride`；`scripts/env.sh` 改为自动探测 SDK/JDK，并支持 `scripts/env.local.sh` 本机覆盖。

## [3.2.3] — 当前版本

`app2`（FurHub Native，`com.furhub.app`）`versionName = 3.2.3`、`versionCode = 41`；
`app`（WebView 版，`com.furhub`）`versionName = 1.2.1`、`versionCode = 4`。

> ⚠️ v2.4.0 – v3.2.2 之间的详细变更记录未随源码一同保留。如果你手上有对应记录，欢迎按下面的格式补进本文件。

## [2.3.0] — 2026-12-09 · 真机四轮反馈

- 作品详情页顶部浮层加状态栏 inset（返回 / 站点 / 全屏 / 保存 / 分享按钮不再被状态栏挡住）。
- 卡片站点徽章改为半透明毛玻璃（深色半透明 + 细白边），亮色插画上既美观又可读。
- e621「关注画师」：基于官方 artist tag subscriptions API 实现——画师页关注 / 取关（订阅 `xxx_(artist)` 标签）、关注流 `search:subscriptions`、订阅列表解析、错误中文映射；画师页改用官方 `artists/show_or_new.json` 展示简介 / 外链 / 别名 / 作品数。
- FA 适配器不再缓存 Cloudflare 挑战页（避免一次挑战导致后续请求持续失败），并保留可取消请求与 12–15s 聚合超时；画师 / 搜索错误卡给出可操作原因。
- 上一轮：搜索标签多选、SoFurry 登录根因修复（`sofurry_session`）、发现页单行控件等。

## [2.2.0] — 2026-12-09 · 真机三轮反馈

- 发现页控件行压缩为单行（不再出现「全部」掉行）；卡片站点徽章改实心深色（亮色插画上可读）；站点胶囊右端渐隐。
- 网络层：核心 HTTP 改为可取消协程请求（此前阻塞调用导致聚合搜索卡 30s+）；单站聚合超时 12s、详情 20s、画师 15s；搜索 / 画师页 UI 14–15s 看门狗 + 明确错误卡（去网页验证 / 重试 / 原站）。
- 搜索标签多选：已选标签 chips（× 移除、清空）、`-tag` 排除（红色删除线）、大家都在搜 / 最近搜索 / 标签联想点击加入标签、结果页标签增删自动重搜。
- SoFurry 登录根因：真正登录态是 `sofurry_session` + `XSRF-TOKEN`（`_session` 只是前端会话）；adapter 改用 apex host + 浏览器同款头，错误区分「Cookie 未生效」与「会话 SFW 模式」，401 消息附脱敏诊断行；网页登录合并 `www`/apex 多域名 Cookie。
- FA 画师页 / 搜索页增加超时与可操作错误态，不再无限骨架屏。

## [2.1.0] — 2026-12-09 · 真机二轮反馈

- 发现页 / 搜索页视觉按旧 WebView 版还原：顶部品牌栏（App 图标 + 渐变字 + 本地服务点）、聚合 hero（站点数 / 收藏 / 历史统计卡）、带图标分段控件 + 时间 chips、站点胶囊、卡片错落入场；搜索页 hero + 大搜索框 + 「大家都在搜」（e621 热门标签）+「最近搜索」（本地持久化）+「搜索范围」站点卡。
- 关注流页面实现（hero + 站点胶囊 + 按站点聚合 + 未登录引导 / 去登录 + 错误卡 + 瀑布流 + 下拉刷新）。
- 「我的」页头像改为 App 图标。
- 修复网页验证 / Cookie 登录：点「完成」不再被误判为「已取消」（RESULT_OK 码修正）。
- 移除 Furbooru 站点（用户反馈不好用）；Rule 34 需手动启用 + API Key。
- 顶部 / 底部 insets 统一（`Scaffold contentWindowInsets=0`，页面只加一次 padding）。

## [2.0.0] — 2026-12-09 · 原生重构

- 架构：WebView → **Jetpack Compose 原生**（`app2` 模块，复用 `:core` 适配器 / 翻译；无本地 HTTP / JS）。列表原生回收、原生手势、原生视频。
- 全屏图片查看器：返回手势 / 返回键 / 下滑退出、双击双指缩放、保存原图。
- 原生视频播放器：内嵌 + 全屏（横屏沉浸、返回键退出）、进度拖动。
- 详情页：简介 HTML 内链站内跳转、FA 系列 FIRST / PREV / NEXT / END 按钮、简介 AI 翻译、站内互动（收藏 / e621 赞踩 / FA 关注）。
- FA 小说修复（列表只出文字类、正文回退）、FA 作者头像（`a.furaffinity.net` CDN 规则）、SoFurry Cookie 兼容与误报修复（NSFW 需在 SoFurry 网页关闭 SFW 后重新网页登录）。
- 原生「我的 / 设置 / 登录」：站点账号（网页登录 / 账号密码 / API Key / Cookie）、AI 厂商配置、主题 / 强调色、缓存清理、诊断。

## [1.2.0] — 2026-12-09 · 真机 17 项反馈

1. 图标：清理全部旧爪印残留；「我的」页双重图标修复；原生启动页（Android 12+ Splash）➕ Web boot splash 淡出过渡。
2. 性能：瀑布流默认缩略图、DOM / 图片回收（240 张上限）、`content-visibility`、去掉全屏噪点 / 卡片合成层、滚动中暂停解码 / 动画——实测连续滚动平均帧间隔 **32ms → 17ms（≈56fps）**。
3. 全屏 viewer（翻页 / 双击双指缩放 / 下滑退出 / 保存原图 / 高清原图）；返回列表保留滚动位置与筛选状态；视频内嵌播放（`/img` 支持 Range 206）。
4. 来源链接智能站内跳转；FA 系列 FIRST / PREV / NEXT / END 按钮 + 简介内链站内跳转；简介 AI 翻译。
5. 站内互动：e621 收藏 / 赞 / 踩 / 取消、FA 收藏 / 关注、SoFurry 点赞；Inkbunny / Pixiv / Rule 34 因上游限制不支持站内互动（本地收藏保留）。
6. 关注流分数为 null 时显示「—」不再显示 0；画师页重排（banner / 紧凑统计 / UUID 收敛 / bio 截断 / 关注状态）；作者头像缺失用渐变字母占位。
7. FA 小说修复（`type-story` / `type-poetry` 过滤、文字类判定、正文 `#c-submissionContent` / 下载兜底、总数 72+）；Inkbunny 登录错误提示（API Access / IP 设置引导）；SoFurry 网页登录 + 裸 `_session` 兼容。

## [1.1.0] — 2026-12-09

1. 修复发现页滚动时顶部 sticky 排序条 / 站点胶囊错位、卡片穿透问题（sticky top 计算 + 不透明背景兜底，兼容无 `backdrop-filter` 的 WebView）。
2. 修复登录态丢失：后端 `PUT /api/config` 保留 auth（auth 只能通过 `/api/auth/*` 修改）；前端新增 config/auth 刷新与切页静默同步，所有站点受益。
3. 新增 **Rule 34** 站点（`rule34.xxx`，Gelbooru dapi；需 `user_id` + API Key；默认仅兽人内容）。
4. 新增 **「只显示兽人内容」** 开关（默认开）：Pixiv 强制 `ケモノ`、Rule 34 强制 `furry`，后端统一兽圈标签后置过滤。
5. 更换 App 图标为手绘爪印图标（自适应图标 + 各密度 + Web 顶栏 logo / favicon）。
6. 站点侧小修：Furbooru 哈希 / 文件名标题 → 空；Pixiv 小说摘要去 HTML；e621 网络错误重试。

---

## 附录：验证记录

以下为开源前的历史验证结果，供参考（实际状态请以你自己环境的 `./gradlew :core:test` 为准）：

- `:core:test` 全绿（202 tests：站点 fixtures 解析 + AI 翻译三协议 / 容错 / 缓存 / 重试 + URL 工具等）。
- API 冒烟 `node scripts/smoke.mjs`：**29/29 PASS**（e621 / furbooru / pixiv / inkbunny / sofurry 真实站点数据；FA 正确返回「需网页验证」引导）。
- 前端 headless Chromium QA：全页面 console 0 error；发现 / 搜索 / 详情 / 画师 / 关注 / 小说 / 阅读器 / AI 翻译 / 设置 / 抽屉 / 浅色 / 错误态均通过。
- 真实联调：DeepSeek 翻译端到端跑通（7 批次请求、进度 36/132 段），搜索 207 条结果聚合、图片代理 e621 / pixiv / furbooru / FA CDN 均 200。

## 附录：已知限制

1. **FurAffinity 必须先在 App 内做一次网页验证**（设置 → 站点账号 →「FurAffinity 网页验证」，在弹出的真实 WebView 里点一次 Cloudflare「Verify you are human」，登录更佳）。`cf_clearance` 过期后需重新验证；FA 请求已做 1.2s 限速与缓存，避免触发站点风控。
2. SoFurry 使用站点内部非公开 JSON 接口（partial），站点改版可能失效，解析已做防御。
3. e621 新版 API 不返回作品标题（前端显示「无题作品」）；无原生「关注画师」概念，用收藏 / 标签订阅替代。
4. Weasyl 的 Cloudflare 按 TLS / HTTP 指纹拦截非浏览器客户端（OkHttp 直连 403，API Key 也无效），因此 App 内为 Weasyl 增加了**隐藏 WebView 取数通道**（真实 Chrome 指纹，`:core` 的 `Platform.browserFetch` + `app2` 的 `WebViewFetcher`），无 WebView / 取数失败时回退 OkHttp 并提示「换网络 / 稍后重试」。Furry Network 有 Cloudflare 挑战，未支持。
5. Pixiv 匿名仅 SFW，R18 / 关注流需网页登录导入 Cookie。
6. AI 翻译的可用性与内容策略取决于所选厂商（部分厂商对极端 NSFW 内容可能安全拦截）。
7. 图片保存走 APK 原生 bridge 到系统相册 `Pictures/FurHub/`。

## 排障

- App 内：设置 → 诊断（可复制）；或手机浏览器打开 `http://127.0.0.1:18760/api/debug/logs`（App 运行中）查看 console / 崩溃日志。
- 某站报错：该区块会显示错误文案 +「换站点 / 去网页验证」按钮；FA 验证过期会明确提示。
- 服务端 / 前端调试：`scripts/dev.sh` 起 JVM dev server（`http://127.0.0.1:8787/`），`node tools/mock-server.mjs` 起纯 mock 服务（`http://127.0.0.1:8788/`）。
