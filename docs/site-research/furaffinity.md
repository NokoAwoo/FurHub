# FurAffinity recon（经 FAExport 第三方只读 API）

调查时间：2026-12-09（UTC+8，本地环境，node 24 / python3 + curl_cffi / OkHttp 未测）
数据源：FAExport `https://faexport.spangle.org.uk`（第三方只读 API，非官方）
站点：`www.furaffinity.net` 对服务器端请求有 Cloudflare 托管挑战，`curl_cffi` chrome TLS 指纹 + 浏览器头也是 403「Just a moment…」，**不能直连抓取**。

## 0. 结论（TL;DR）

| 项 | 结论 |
|---|---|
| FAExport `/docs` 静态页 | ✅ 200（文档完整） |
| FAExport 所有数据接口 | ❌ **当前全挂**：`browse.json` 502、`home/search/submission/user/gallery/status` 全 500 `unknown_http` |
| 故障原因 | FurAffinity 侧 Cloudflare 拦截 FAExport 抓取端（上游开源 issue #129，2026-05-26 起持续，维护者已放弃绕 CF，公共实例"best effort"） |
| FA 图片 CDN | ✅ `t.furaffinity.net` / `d.furaffinity.net` 直连 200（无需 Referer；本项目图片代理走 `/img` 即可） |
| 适配器策略 | 严格按 FAExport 文档实现；请求失败重试 1 次后返回 `Feed(error=...)`，不崩不挂；缓存 TTL 拉长；等上游恢复或用户自建实例即可用 |
| 需要用户 | 关注流/收藏需从浏览器复制 FA Cookie `a`、`b`（等价账号凭据，敏感） |

可恢复性参考（GitHub `Deer-Spangle/faexport` issue #129）：维护者 2026-06-15 回复「scraper is hitting a cloudflare challenge page… I've tried changing the IP address of my VPS… I've given up on [cloudflare bypass]」；2026-07/08 有用户反馈自建 FAExport 实例可用、另有 xfuraffinity 项目用「浏览器头 + 登录 Cookie」能过（我们本机 IP 实测仍被挑战，见 §9）。因此：**代码按文档实现是正确的长期方案**，只是公共实例现在不可用。

## 1. 端点清单（来自 `/docs` v2025.12.1，全部加 `.json` 后缀）

| 端点 | 参数 | 说明 |
|---|---|---|
| `GET /home.json` | `?sfw=1` 可选 | 首页聚合：`artwork/writing/music/crafts` 各一组（每组含 `id,title,thumbnail,link,name,profile,profile_name`） |
| `GET /browse.json` | `page`(默认1)、`perpage` **只能 24/48/72**、`rating`(general,mature,adult 逗号分隔) | 全站最新上传（数组，每项 `id,title,thumbnail,link,name,profile,profile_name`） |
| `GET /search.json` | `q`、`page`、`perpage`(24/48/72)、`order_by`=relevancy\|date\|popularity、`order_direction`=asc\|desc、`range`=1day\|3days\|7days\|30days\|90days\|1year\|3years\|5years\|all、`mode`=all\|any\|extended、`rating`、`type`=art,flash,photo,music,story,poetry、`full=1` | 站内搜索。**不加 full 只返回 id 数组**；加 `full=1` 才返回浏览列表项字段 |
| `GET /submission/{id}.json` | — | 详情：`title, description(HTML), description_body(纯文本), name, profile, profile_name, avatar, link, posted, posted_at, download, full, thumbnail, gallery, category, theme, species, gender, favorites, comments, views, resolution("WxH"), rating("General/Mature/Adult"), keywords[]`；非图片（story/music）`full`/`thumbnail`=null、`download` 指向文件；带 cookie 时多 `fav_status`,`fav_key` |
| `GET /submission/{id}/comments.json` | `?include_hidden=1` 可选 | 评论数组：`id,name,profile_name,avatar,posted,posted_at,text,reply_to,reply_level,is_deleted` |
| `GET /user/{name}.json` | — | 用户资料：`name,profile,avatar,full_name,artist_type,artist_profile,registered_at,pageviews,submissions,comments_received,comments_given,journals,favorites,artist_information{},contact_information[],watchers{},watching{},featured_submission{}` |
| `GET /user/{name}/gallery.json` | `?page=2&full=1` | 画廊 72 条/页，`full=1` 才有列表字段；同理 `/scraps.json`、`/favorites.json` |
| `GET /user/{name}/favorites.json` | `?full=1&next=<fav_id>`、`?prev=<fav_id>`、`?include_deleted=1` | 收藏**不能用 page 翻页**：`full=1` 时每项带 `fav_id`，用最后一项的 fav_id 传 `next`/`prev` |
| `GET /user/{name}/watching.json` | `?page=` | 被关注画师名字数组（默认前 200） |
| `GET /notifications/submissions.json` | `?from=<submission_id>`，**需 FA_COOKIE** | 关注流：`{current_user:{name,profile,profile_name}, new_submissions:[列表项]}`；翻页把上一页最后 id-1 传 from |
| `GET /notifications/others.json` | 需 FA_COOKIE | 其他通知：`current_user`、`notification_counts`、各类数组 |
| `GET /user/{name}/journals.json`、`/shouts.json`、`/commissions.json`、`/journal/{id}.json` | page / full | 期刊等（本 app 不用） |
| `GET /status.json` | — | FA 站点状态（上游此刻也 500） |

错误格式：`{error_type, error, url?}`，HTTP 400/401/403/404/429/500/502/503。
`error_type`：`fa_cloudflare`(503 上游被 CF 拦)、`fa_slowdown`(429)、`fa_not_found`、`fa_no_user`、`fa_login`/`fa_login_cookie`(401)、`fa_guest_access`/`fa_content_filter`(403)、`unknown_http`(500，本次故障形态)、`fa_status`(502=FA 返回非 200)。
**当前故障实测样例（2026-12-09 04:03 UTC+8）**：
```json
// GET /browse.json?page=1&perpage=24  → 502
{"error_type":"unknown_http","error":"FAExport received an unexpected status code when fetching data from FurAffinity","url":"..."}
// GET /home.json、/search.json、/submission/4483888.json、/user/fender.json、/user/fender/gallery.json、/status.json → 500
{"error_type":"unknown_http","error":"FAExport received an unexpected status code when fetching data from FurAffinity"}
// GET /notifications/submissions.json（无 cookie）→ 401
{"error_type":"fa_login_cookie","error":"No Cookie provided","url":"..."}
```
失败重试结论：间隔 45s 再请求仍 500（不是瞬时抖动），文档端点本身 200。

## 2. 本站能力 → 实现映射（Kotlin `FuraffinitySite`）

| Capability | 实现 |
|---|---|
| NEW | `GET /browse.json?page=&perpage=&rating=`（带 tag 时改为 `search.json?q=<tag>&order_by=date`） |
| HOT | `GET /search.json?q=*&order_by=popularity&order_direction=desc&range=<1day/7days/30days/all>&full=1`（`q=*` 为 FA 通配，上游恢复后需实测确认） |
| TOP | `GET /search.json?q=*&order_by=popularity&range=all&full=1` |
| SEARCH | `search.json`：RELEVANCE→`relevancy`，NEW→`date`，POPULAR→`popularity`；`mode=all`、`range=all`、`full=1`；`nsfw=false` 时 `rating=general`，否则 `general,mature,adult` |
| ARTIST | `/user/{name}.json` + `/user/{name}/gallery.json?page=&full=1` |
| NOVEL | 列表：`search.json?type=story&full=1`（`novels(q)` 的 q 为空用 `*`，非空用关键词）；详情 `novel(id)`：`/submission/{id}.json` → 优先下载 `download` 的 `.txt` 全文（`d.furaffinity.net` 直连 200，已验证），失败回退 `description_body` |
| FOLLOWING | `/notifications/submissions.json` + `FA_COOKIE` 头；无 cookie / 401 → `Feed(error="未登录 FurAffinity 或 Cookie 已失效，请复制浏览器 Cookie a/b 登录")`；page 无法优雅翻页，仅 page=1，`hasMore=false` |
| FAVORITES | 不列入 caps；如调用且已登录：`/user/{me}/favorites.json?full=1`（`me` 从 `/notifications/others.json` 的 `current_user.profile_name` 取，TTL 缓存 10 分钟） |
| TAGS | FA 无标签建议接口 → `emptyList()`，不暴露 TAGS |
| 登录 | 仅 Cookie：`login()=null`，`loginModes=setOf("cookie")`；`validate(auth)` = 带 FA_COOKIE 请求 `/notifications/submissions.json`，401→false，其他异常→true |

## 3. 字段映射

| FAExport | Item/其他 |
|---|---|
| `id` | `Item.id` |
| `link` | `Item.url` |
| `title` | `Item.title` |
| `name`/`profile`/`profile_name` | `Author(name=name ?: profile_name, url=profile)` |
| `thumbnail` | `thumbnail = img("furaffinity", thumbnail)`，同时作 `preview` |
| `rating`("General"/"Mature"/"Adult") | `normRating()`：general→safe / mature→questionable / adult→explicit |
| `keywords[]` / `description_body` | `tags` / `excerpt`(截断 500) |
| `posted_at` | `epochOf()`（ISO `Z`） |
| `favorites` / `comments` / `views`（字符串） | `favCount` / `commentCount` / `viewCount` |
| `resolution` "1146x707" | `width`,`height` |
| `download`/`full`/`thumbnail`（详情） | `ImageRef(full=download ?: full, sample=full, thumbnail=img(thumbnail))` |
| `description`(HTML) / `description_body`(纯文本) | `PostDetail.descriptionHtml` / `descriptionText` |
| `category` 含 "Writing" 或 `type_name` 含 story 或 `full==null && download` | `kind="story"` |
| `artist_profile`(HTML) | `ArtistProfile.bio`（去标签） |
| `artist_information` / `account_type`,`registered_at`,`pageviews`,`submissions`,`favorites`,`watchers`,`watching` | `ArtistProfile.stats`（string map） |
| `contact_information[{title,name,link}]` | `ArtistProfile.links` |
| `current_user.profile_name` | 已登录用户名（通知/收藏用） |

## 4. 分页 / hasMore

- `browse/search/gallery`：page 从 1 起，perpage 24/48/72；`hasMore = items.size >= perpage`（FA 偶尔少几条）。
- `notifications/submissions`：不能 page，用 `from=<lastId-1>`；本适配器 page>1 返回同 page1 并 `hasMore=false`（文档已注明限制）。
- `favorites`：`next=<fav_id>`，本适配器只取第一页（72 条）。
- limit 6..60 由 API 层 clamp；适配器内部把 limit 向上取 24/48/72 中最小可容纳值。

## 5. 登录（Cookie）

- 浏览器 F12 → Application → Cookies → `www.furaffinity.net`，取 `a`、`b` 两个值；拼成 `a=...; b=...` 存 `SiteAuth.cookie`。
- 每个请求加请求头：`FA_COOKIE: a=...; b=...`（FAExport 专门约定，不能当普通 `Cookie` 头）。
- Cookie 失效 → 401 `fa_login`/`fa_login_cookie` → 提示用户重新复制（登出会立即失效，建议隐私窗口操作）。
- 也可用 HTTP Basic（用户 `ab`、密码 `"a值;b值"`）访问 RSS；本 app 不用。
- 无 cookie 时公开端点可用（browse/search/submission/user 均游客可访问，R18 内容 FA 对游客可见，需前端 blur）。

## 6. 小说（story）

- 列表：`/search.json?type=story&full=1`（可加 `order_by=date|popularity`）。
- 详情：FA 写作投稿非图片，`full`/`thumbnail`=null，`download` 指向 `.txt` 全文（如 `https://d.furaffinity.net/art/user/zt/timestamp.file.txt`）。实测 `d.furaffinity.net` 直连 200（图片/文件 CDN 都不需 Referer）。
- 实现：`download` 以 `.txt` 结尾 → `Http.text(download)` 拿全文（失败回退 `description_body`，再回退 `description` 去标签）；`NovelDetail(content=正文, cover=thumbnail, tags=keywords, createdAt=posted_at, url=link)`。
- 坑：`description_body` 在部分投稿里只是"作者备注"而非正文；以 `.txt` 下载为准。

## 7. 图片

- 缩略图：`https://t.furaffinity.net/{id}@200|300|400-{ts}.jpg`；原图：`https://d.furaffinity.net/art/...`。
- 实测手机环境直连（curl_cffi / node fetch）均 200，无 Referer 要求；`imageReferer = "https://www.furaffinity.net/"` 保险。
- 所有 URL 用 `img("furaffinity", raw)` 转 `/img?s=furaffinity&u=...`。

## 8. 限流 / 缓存 / 错误

- FAExport 上游 30s 缓存、禁止滥用（文档明说 limited hardware）；本适配器 `throttle("faexport.spangle.org.uk", 700ms)`。
- TTL：browse/search/home 180s（Lead 要求 ≥180s）、submission 300s、user 300s、comments 300s。
- 失败策略：每个请求重试 1 次（间隔 1s）仍失败 → `Feed(error="FurAffinity 数据源暂时被 Cloudflare 拦截，请稍后重试")`；`post()/artist()/novel()` 抛 `ApiException("fa_upstream_blocked", "…")`，由 API 层转结构化错误。
- OkHttp 超时：Http.client callTimeout=45s；FA 适配器请求不额外长等（Lead 要求 20s 内 → 用 cache+短超时无法单请求覆盖，重试 1 次最坏约 2×连接时长；必要时后续给 Http 加短超时重载）。

## 9. 备选方案调研（供 Lead 决策，未实现）

1. **自建 FAExport**：上游为 Ruby/Docker 项目，自建实例抓取正常（issue 里多位用户验证）；公共实例恢复时间未知。若 app 想要稳定 FA，长期建议在设置里允许覆盖 `baseUrl`（当前契约没有该字段）。
2. **xfuraffinity**（`github.com/FirraWoof/xfuraffinity`）：开源 TS 项目，仅用浏览器头 + 用户 `a`/`b` session Cookie 直连 FA；本机（代理/机房 IP）实测仍是 CF 挑战，**未验证成功**；其 test fixtures 有真实 FA 页面 HTML，说明在住宅 IP 上可行。移植到 OkHttp 的可行性未知（TLS 指纹/CF bot score）。
3. **RSSHub**：FA 路由依赖 FAExport 公共实例，同样已坏。
4. **直连 FA HTML**：本机 curl_cffi chrome 指纹 + 完整浏览器头仍 403 challenge；OkHttp 更不可能过 → 不实现。

## 10. fixtures 来源（`docs/site-research/fixtures/`）

| 文件 | 来源 |
|---|---|
| `faexport_browse.json` | **Wayback 真实存档**（2025-12-09 06:44 UTC，`web.archive.org/web/20251209064400id_/…/browse.json`），截取前 6 项 |
| `faexport_home.json` | **Wayback 真实存档**（2025-12-06 20:05 UTC），四类各截取 3 项 |
| `faexport_search.json` / `faexport_gallery.json` / `faexport_submission.json` / `faexport_submission_story.json` / `faexport_user.json` / `faexport_notifications.json` | **按官方 `/docs` 示例手工构建**（公共实例 500，无实时响应可取；字段名/类型严格照文档）。上游恢复后应替换为真实响应 |

相关链接：FAExport docs <https://faexport.spangle.org.uk/docs>、issue #129 <https://github.com/Deer-Spangle/faexport/issues/129>、xfuraffinity <https://github.com/FirraWoof/xfuraffinity>。

## 11. v1.2 适配器增强（2026-12-09 真机反馈后）

### 11.1 站内互动（收藏 / 关注）
FA 的互动都是「带 key 的 GET 链接」，浏览器里点一次即切换，不需要 POST/CSRF：
- 收藏：详情页 `div#submission-options a.button`，`href="/fav/{id}/?key=..."`，文本 `+Fav`（未收藏）/ `-Fav`（已收藏）。
- 关注：用户页 `userpage-nav-interface-buttons a.button`，`href="/watch/{user}/?key=..."` 或 `/unwatch/{user}/?key=...`，文本 `+Watch` / `-Watch`。
- `FuraffinitySite.actionState(id, auth)`：id 为纯数字 → 拆到投稿收藏状态（faved/favoriteCount）；否则视为画师名 → 关注状态（following/canFollow）。
- `interact(id, action, auth)`：`fav_add/fav_remove`、`follow/unfollow` → 带 Cookie（+UA/sec-ch-ua）GET 对应按钮 URL，然后**不走 TTL 缓存**重新解析页面拿新状态返回。互动请求仍受 1200ms 全局限速。
- 未采集 WebLogin（auth 缺失）→ actionState 返回 null、interact 抛 `fa_need_verify`；按钮不存在（未登录）→ `fa_no_action` 中文提示。
- 已解析但未在真机验证过「点收藏后 FA 返回的页面」是否仍带完整 stats；实现里 interaction 后重新拉详情页，失败则返回乐观状态。

### 11.2 画师页
- 头像：`userpage-nav-avatar a img` → `userpage-nav-avatar img` → `span.c-usernameBlockSimple a img` → `img.useravatar` → `div#header a img` 逐级回退；都没有则 null（前端渐变兜底）。
- `isFollowing`：优先按按钮 href（`/unwatch/` = 已关注、`/watch/` = 未关注），其次按文本 `-Watch`/`+Watch`/`Unwatch`/`Watching`。
- `stats` 只保留有意义字段：`注册`（Registered: …）、`身份`（user-title 前缀）、`关注者`（View List (Watched by N)）、`关注中`（View List (Watching N)）；不再出现 UUID/长 ID。
- 作品流仍用 `/gallery/{user}/{page}/`（72/页），`hasMore` 依据 gallery 的 Next 表单或满页判断。

### 11.3 小说（NOVEL）
- 列表只取文字内容类型：搜索 URL 固定带 `type-story=1&type-poetry=1`（对照 Ceylo `FASearchQuery.ContentType.rawValue`），不会再混入插画导致「该作品不是文字类作品」。
- 文字类判定（任一命中）：`div.submission-area.submission-writing` 存在 / `submission-content-stats` 的 Category 或 Theme 含 story·poetry / 下载文件扩展名为 txt·docx·rtf·doc·pdf·md。
- 正文提取顺序：`#c-submissionContent` 内 HTML → 纯文本（段落空行）；为空（fixture 里登录态也会为空，正文走下载）→ 下载按钮文件：`.txt` 直接读、`.docx` 解 ZIP 读 `word/document.xml`、`.rtf` 去控制符、其它回退 `descriptionText`。
- `Feed.total`：解析搜索页文案 `Displaying 1 - 72 of 1,234` / `... of 1234 results` → total；解析不到时 total=null，`hasMore` 依据 Next 链接/满页（前端显示 72+）。搜索与小说列表都已接上。

### 11.4 关注流分数
`/msg/submissions/` 页面本身没有分数/收藏数 → `Item.score/favCount/viewCount` 全部保持 **null**（前端显示 —），不会置 0。

### 11.5 v1.2 已知限制 / 真机待验证
1. 收藏/关注的 GET 切换、互动后状态刷新需要真机（已采集 WebLogin 的账号）验证；解析器已用 fixture 覆盖 `+Fav`/`-Fav` 两种文本与 `/watch/`、`/unwatch/` 两种 href。
2. 详情页作者头像：当前 FA 详情 mock 结构没有 username 头像节点 → `author.avatar` 通常为 null（已做多选择器兜底）。
3. PDF/DOC 正文无法在无第三方库下解析，回退为简介文本；建议引导用户看原站。
4. 总数正则依赖 FA 搜索页文案，若改版会退化为 null + 满页 hasMore（功能不崩）。
5. fixtures 见 `docs/site-research/fixtures/faexport_*.json` 与 `core/src/test/resources/fa-html/`；本章改动对应单测在 `core/src/test/kotlin/com/furhub/sites/FuraffinityParseTest.kt`。

### 11.6 新增待真机确认项
- **空查询 + 内容类型过滤**：`novels()` 用 `q=`（空） + `type-story=1&type-poetry=1`。Ceylo `FASearchPage` 备注「空查询时站点会回退到 recent uploads」，若真机上该回退忽略 type 过滤（列表混入插画），可改为 `q=*` 或让 `novels(null)` 默认带一个站点认可的关键词。当前实现一旦 novel(id) 发现不是文字类会报「该作品不是文字类作品」而不是崩溃。

## 12. v1.2.1 修复（2026-12-09 真机第二轮反馈）

### 12.1 小说列表混入插画 / novel(id) 报「不是文字类作品」
根因：FA 搜索在 **q 为空**时会回退到 recent uploads（Ceylo `FASearchPage` 的 `#search-results.query-not-provided`），站点可能忽略 `type-story=1&type-poetry=1`，导致小说列表里出现插画；用户点进去后旧的 `novel()` 直接抛「该作品不是文字类作品」。
修复（`FuraffinitySite`）：
1. `novels()` 解析后**按 figure class 过滤**：只保留 `parseFigure` 判定 `kind=="story"`（`t-text`/`t-story`/`t-writing`）的条目。
2. 空查询且过滤后为空 → 用 `q=a`（常见字母，保证搜索真正执行而非 recent uploads 回退）+ 同样 type 过滤再请求一次，仍只留文字类；双重保险。
3. `novel(id)` 判定放宽为任一命中即文字类：`div.submission-area.submission-writing` 变体 / 页面存在任意 `#c-submissionContent`（含内容为空，fa 登录态下正文节点存在即文字作品）/ `submission-content-stats` 的 Category·Theme 含 story·poetry / 下载按钮扩展名 txt·doc·docx·rtf·md·pdf。
4. 正文提取失败时**不再抛「不是文字类作品」**：内容回退链为「正文 → 简介 `descriptionText` → 列表摘要 → 标题」；只有「没有任何可读文本且页面确实有图片」时才报明确错误。
5. 单测：新增合成 fixture `core/src/test/resources/fa-html/synthetic-search-mixed.html`（一条 `t-image` + 一条 `t-text`，figure 结构照抄真实 gallery fixture），覆盖「列表只留文字类」；`isTextSubmission` 判定表、`hasStoryContainer`、`readableNovelContent` 回退均有断言。

### 12.2 详情页作者头像为空
FA 头像有固定 CDN 规则（Ceylo `FAURLs.avatarUrl`）：`https://a.furaffinity.net/{username小写}.gif`。
- 实测（2026-12-09，本机）：`annetpeas.gif`/`terriniss.gif`/`fender.gif` → 200 image/gif；不存在的用户名 → 404。图片代理带 `Referer: https://www.furaffinity.net/` 可用。
- 修复：`FaParse.cdnAvatar(username)`；`parseSubmission` 在页面没有头像节点时用它兜底（`author.avatar` 仍走 `img()` 代理）；`artist()` 在用户页无头像时同样兜底。
- 单测：详情 fixture（无头像节点）断言 `item.author.avatar` 解码后包含 `a.furaffinity.net/annetpeas.gif`；`cdnAvatar` 大小写/非法输入用例。

### 12.3 未改动（按确认）
- FA 关注流 `score/favCount/viewCount` 继续为 null（页面无数据，前端显示 —）。
- FA 收藏/关注互动、SoFurry like、Inkbunny 登录提示逻辑本轮未改。
