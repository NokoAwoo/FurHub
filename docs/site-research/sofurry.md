# SoFurry recon（新版 React Router SPA 的内部 JSON API）

调查时间：2026-12-09（UTC+8）
站点：`https://www.sofurry.com` / `https://sofurry.com`（www 会 301 到 sofurry.com）
技术栈：**React Router v7 + Vite SSR**（`window.__reactRouterContext` 流式 loader data，`text/x-script` turbo-stream 格式）；gzip 后 HTML ~450KB。
结论：**内部 JSON 路由可用且不需要登录**——不是官方公开 API，但足以支撑 NEW/HOT/TOP/SEARCH/ARTIST/NOVEL 与详情；FOLLOWING 需登录 Cookie。**实现程度：partial（非官方接口，可能变）**。

## 0. 结论（TL;DR）

| 项 | 结论 |
|---|---|
| 公开 API 文档 | 旧站 `page/api` 已 404；新版无公开 API 文档（旧 wiki.sofurry.com API 属旧站，已过时） |
| 内部 JSON API | ✅ `https://sofurry.com/api/browse-proxy`、`/api/submission/{id}`、`/api/profile`、`/api/followers`、`/api/version` 等，匿名可访问，返回 `application/json` |
| 列表数据 | ✅ 100 条/页，含 id/title/description/thumbUrl/coverUrl/type/category/rating/isNsfw/publishedAt/author/authorAvatar/likes/views/contentCount/tags |
| 详情 | ✅ `/api/submission/{nanoid}`：`content[]`（多页，displayUrl 直链 + width/height）、tags、author 对象、likes/views、rating |
| 小说 | ✅ `category=writing` / `type=21|22` 投稿；详情 `content[]` 里 txt 的 `displayUrl` 是 **S3 预签名 URL（600s 过期）**，抓下来即全文；另有 `/api/submission-download/{id}` 返回 EPUB（~500KB） |
| 登录/关注 | ⚠️ 会话 Cookie 名 `_session`（HttpOnly、签名）；`/api/feed`、`/api/notifications` 匿名 401。网页登录是 OAuth/CSRF 流程，用现有 Http helper 无法可靠拿 Set-Cookie → **登录只支持 cookie 模式**（用户从浏览器复制 `_session`），FOLLOWING 属 best-effort |
| 图片 CDN | ✅ `cdn.sofurryfiles.com` 直连 200（webp/jpg），不需 Referer；可设 `imageReferer="https://sofurry.com/"` |
| 风险 | 非官方接口，路径/参数可能随站点改版变化；需防御式解析 + 失败文案 |

## 1. 发现的端点（匿名可用的实测结果）

| 端点 | 参数 | 实测 | 说明 |
|---|---|---|---|
| `GET /api/browse-proxy` | `page`(默认1)、`perPage`(默认100)、`q`、`category`(artwork/writing/music/photography/video/threedee)、`type`(11/12/13/19/21/22/29/31/32/39/41/42/49/59/61/79)、`sort_by`=`relevance`\|`popularity`\|`latest`\|`views`、`date_from`/`date_to`=`YYYY-MM-DD`、`view`、`following_only`、`exclude_blocked_users`、`exclude_suggestions`、`min_rating`/`max_rating`(实测无效，服务端未实现) | ✅ 200 | 列表主接口。响应 `{data:[…], meta:{total,perPage,currentPage,lastPage,from,to,includedSuggestions,featuredCount}, warnings:[]}`；total 上限 10000（lastPage≤100） |
| `GET /api/submission/{id}` | — | ✅ 200 | `{submission:{id,title,description,rating,category,type,publishedAt,views,likes,tags,coverUrl,thumbUrl,author{…},content[],folders[]}}` |
| `GET /api/profile` | `handle` | ✅ 200 | `{user:{id,handle,username,pronouns,headline,about(HTML),location,websiteUrl,avatarUrl?,followerCount,…}}` |
| `GET /api/followers` | `handle` | ✅ 200 | `{users:[{handle,username,avatarUrl,headline,followerCount}]}` |
| `GET /api/search-tags` | `q/query/search` | ✅ 200 但恒 `{"data":[]}`（未查清参数） | 不作 TAGS 能力 |
| `GET /api/search-users` | `q` | ⚠️ 匿名 401 | 需登录 |
| `GET /api/version` | — | ✅ `{"feVersion":"dev","beVersion":"1cff9d3c-beta"}` | 健康检查 |
| `GET /api/submission-download/{id}` | — | ✅ 小说返回 `application/epub+zip` | 不用于正文（EPUB 需解压） |
| `GET /api/submission-comment/{id}` | `rootId` 必填 | ⚠️ 400 `rootId is required` | 评论树接口，未细测；详情页暂不带评论 |
| `GET /api/feed` | — | ⚠️ 匿名 401 `{"data":[],"hasNextPage":false}` | 关注流；需 `_session` 登录 Cookie |
| `GET /api/notifications` | — | ⚠️ 匿名 401 `{"data":[],"unreadCount":0,"hasNextPage":false}` | 需登录 |
| 页面 SSR（`/browse`、`/popular`、`/s/{id}`、`/u/{handle}`） | — | ✅ 200 HTML | 作为 JSON API 失效时的兜底（Jsoup 可解析卡片/正文） |
| 路由 `.data`（`/browse.data` 等） | — | ✅ 200 `text/x-script`（turbo-stream） | 可用但需实现 turbo-stream 解码，不划算 |

`/browse` 前端实际用的参数（从 Vite chunk `browse-8TUgMrY2.js` 提取）：`category`、`type`、`min_rating`/`max_rating`、`date_from`/`date_to`、`page`、`sort_by`、`view`、`q`、`following_only`、`exclude_blocked_users`、`exclude_suggestions`、`multi_content_only`。
`/popular` 前端参数：`period`（all/day/week/month/year…）、`date`、`category`、`adult_only`，渲染时 `sortBy:"views"`。

## 2. 本站能力 → 实现映射（Kotlin `SofurrySite`）

| Capability | 实现 |
|---|---|
| NEW | `GET /api/browse-proxy?sort_by=latest&page=&perPage=`（`sort_by=latest` 实测=按发布时间倒序） |
| HOT | `GET /api/browse-proxy?sort_by=popularity&date_from=<今天-窗口>&page=&perPage=`；DAY→1 天、WEEK→7 天、MONTH→30 天、ALL→不加 `date_from`（=综合热度 all time） |
| TOP | `GET /api/browse-proxy?sort_by=views&page=&perPage=`（全站浏览数最高，实测头部浏览数 3600 万量级） |
| SEARCH | `GET /api/browse-proxy?q=<q>&sort_by=<relevance|popularity|latest>&page=&perPage=`（q 支持标签/多词；实测 q=dragon 命中标题/标签/描述） |
| ARTIST | `GET /api/profile?handle=<name>`（bio/头像/followerCount）+ `GET /api/browse-proxy?q=@<name>&page=`（该画师作品，实测 `q=@WriterFluff` 返回 13 条） |
| NOVEL | 列表：`/api/browse-proxy?category=writing&sort_by=latest`（或 `type=21/22`）；详情：`/api/submission/{id}` → `content[]` 中文本文件（extension txt/rtf/md…）的 `displayUrl` 抓全文 |
| FOLLOWING | `GET /api/feed` + `Cookie: _session=<value>`；匿名 401 → `Feed(error="未登录 SoFurry 或 Cookie 已失效")`；返回结构未实测（需真实账号），按 `{data:[同列表结构], hasNextPage}` 防御式解析 |
| FAVORITES | 无接口发现 → 不暴露 |
| TAGS | `/api/search-tags` 恒空 → `emptyList()`，不暴露 TAGS |
| 登录 | `login()=null`；`loginModes=setOf("cookie")`；用户从浏览器复制 `_session` Cookie 值（或整段 `_session=…`）；`validate(auth)` = 带 Cookie 请求 `/api/feed`：200→true，401→false |
| requiresAuthForNsfw | false（匿名可看 R18 内容，站点有 SFW 开关/年龄确认；前端 blur 处理） |

## 3. 字段映射

| SoFurry 字段 | 模型 |
|---|---|
| `id`（nanoid，如 `e3QaVkQn`） | `Item.id`；url=`https://sofurry.com/s/<id>` |
| `title` | `Item.title` |
| `description`（列表里纯文本） | `Item.excerpt`（截断 300） |
| `thumbUrl` / `coverUrl` | `thumbnail`（img 代理）/ `preview`（cover 优先，回退 thumb） |
| `type`（`artwork`/`story`/`music`/…列表字段是字符串；详情 `type` 是具体类型如 `drawing`/`book`）、`category` | 详情 `category=="writing"` 或 type∈{short_story,book,…} → `kind="story"`；music→`video/music` 按 mimetype 推断 |
| `rating` 数字：0=General、10=Mature、20=Adult（从 `BrowseResults` chunk 的徽章逻辑 `r===10 → Mature`、`r>=20 → Adult` 推得；列表实测常见 0） | `rating`：0→safe、10→questionable、≥20→explicit；缺失/`isNsfw==true` 且无从判断时用 questionable |
| `isNsfw`（布尔） | 仅兜底（详情里可能是 null） |
| `publishedAt` (`2026-12-08T20:00:55.000000Z` 或 `…+00:00`) | `createdAt`（`Instant.parse` / `OffsetDateTime.parse` 都能吃；微秒 6 位 OK） |
| `author`（列表=handle 字符串；详情=`{handle,username,avatarUrl,headerUrl,verified,commissionsOpen,noAiDataset,isFollowing}`） | `Author(name=username ?: handle, id=handle, url=https://sofurry.com/u/<handle>, avatar=img(avatarUrl))` |
| `authorName`（列表有，可选） | 显示名 |
| `authorAvatar`（列表） | avatar |
| `likes` | `favCount` |
| `views` | `viewCount` |
| `contentCount`（列表）/`content.length`（详情） | `pageCount` |
| `tags[]`（字符串数组） | `tags` |
| `content[]`（详情） | 多页：`ImageRef(full=displayUrl, sample=displayUrl, width=meta.width, height=meta.height, thumbnail=item.thumbUrl)`；文本文件不进 images |
| `content[].meta.wordCount` | 小说字数（可忽略） |
| `description`（详情，纯文本/bbcode） | `PostDetail.descriptionText`；HTML 化可简单转义换行 |
| `folders[]`（`{id,name,prev:{id,title,thumbUrl},next}`） | 可映射 `NovelDetail.chapters`（本适配器暂留空，详情已带前后篇） |
| 小说正文 | 抓文本文件 `displayUrl`，纯文本按 `\n\n` 段落；`NovelDetail(content=…, cover=img(coverUrl?:thumbUrl), tags, createdAt=publishedAt, url)` |

`displayUrl` 性质：
- 图片：`https://cdn.sofurryfiles.com/submissions/contents/display/…`（公开 CDN，实测 200，可直接进 `/img`）
- 文本：`https://s3.sofurryfiles.com/sfx-source/…?X-Amz-Signature=…&X-Amz-Expires=600`（**预签名 600 秒过期**）→ 拿到详情后立刻抓；失败则重新取详情再抓一次。

## 4. 分页

`meta.perPage`（默认 100）/`currentPage`/`lastPage`（≤100）/`total`（上限 10000）。`hasMore = currentPage < lastPage`。
limit 由 API 层给 6..60，适配器传 `perPage=max(limit,12)`（可不按 100 取，减少流量）。列表 API 接受任意 perPage 实测（默认 100）。

## 5. 登录（Cookie）

- 浏览器登录后 Cookie 里 `_session`（HttpOnly）是 SSR session（含 csrfToken / frontpageRoll 等签名 JSON，`Max-Age=2592000`）。
- 本 app 采用 cookie 模式：用户从浏览器 DevTools → Network → 任一请求的 `Cookie` 头里复制 `_session=...`（只需这一条）。
- 适配器把 `auth.cookie` 原样作为 `Cookie` 头带给 `web` 与 `api` 请求；`/api/feed`、`/api/notifications` 需要它。
- 密码登录（/login、/fe/auth/login）是 OAuth/CSRF+Set-Cookie 流程，现有 `Http` 不暴露响应头，无法安全实现 → 不支持。
- 注意 `_session` 等同登录凭据，提示用户勿外泄。

## 6. 限流 / 缓存 / 错误

- 非官方接口：`throttle("sofurry.com", 500ms)`；列表 TTL 120s、详情 180s、profile 300s。
- HTTP 400/401/403 带 JSON `{error}` 或空列表 → 转 `ApiException`；解析失败（HTML 返回）→ `ApiException("sofurry_format", "SoFurry 接口返回异常（可能改版）")`。
- 每个 feed/search 用 try-catch → 失败返回 `Feed(error=...)`，不崩。

## 7. 坑

1. `www.sofurry.com` 301 到 `sofurry.com`，用后者减少一跳。
2. ID 是大小写敏感的 nanoid；URL 里不能 lower-case。
3. `sort_by=popular` 不是合法值（会被忽略，结果=默认 latest）；正确值：`relevance`、`popularity`、`latest`、`views`。
4. `min_rating`/`max_rating`/`adult_only`/`following_only` 经 `browse-proxy` 传参实测无效（被忽略）；R18 过滤交给前端/API 层（`showNsfw`）+ `rating` 字段。
5. 文本 S3 URL 600s 过期；图片 CDN URL 无过期。
6. 列表里 `author` 是字符串，详情里是对象——解析器两套类型。
7. `publishedAt` 微秒 6 位+`Z`/`+00:00` 混合，用 `Instant.parse` 失败再 `OffsetDateTime.parse`（现有 `epochOf` 已覆盖）。
8. 页面 SSR 也可用（Jsoup 兜底），但内部 JSON API 更省流量。
9. 站点有 Cloudflare 前置（robots.txt 可见 CF 管理段），但实测无挑战/无 403；保持 UA/Referer 礼貌即可。

## 8. fixtures 来源（`docs/site-research/fixtures/`）

| 文件 | 来源 |
|---|---|
| `sofurry_browse.json` | **真实响应**（`/api/browse-proxy?sort_by=latest`，截取 3 条 + 完整 meta） |
| `sofurry_search.json` | 真实（`?q=dragon`） |
| `sofurry_popular.json` | 真实（`?sort_by=popularity`） |
| `sofurry_top_views.json` | 真实（`?sort_by=views`，头部 3000 万浏览） |
| `sofurry_novel_feed.json` | 真实（`?type=21`，writing） |
| `sofurry_submission_art.json` | 真实（`/api/submission/e3QaVkQn`，图片 content） |
| `sofurry_submission_story.json` | 真实（`/api/submission/nAMW4jNn`，文本 content + 预签名 URL） |
| `sofurry_profile.json` / `sofurry_followers.json` | 真实（`/api/profile`、`/api/followers`） |
| `sofurry_tags_empty.json` | 真实（`/api/search-tags` 返回空） |

相关：路由 manifest `/assets/manifest-1423b22e.js`（可枚举全部页面/API 路由）、`/api/version` 健康检查。

## 9. v1.2 增强（2026-12-09 真机反馈后）

### 9.1 网页登录 Cookie 兼容（裸 `_session` 值）
原生 WebLoginActivity 抓到的是 `_session` 的**裸值**（HttpOnly，用户/原生侧只有 value，没有 `_session=` 前缀）。适配器统一在发请求前调用 `SfParse.normalizeCookie()`：
- 裸值（如 `eyJjc3Jm...%3D.sig`）→ 自动补成 `_session=<value>`；
- 已是 `_session=...` 或完整 Cookie 头（含 `;`，多 cookie）→ 原样使用；
- `validate()`、`/api/feed`、详情、小说正文下载都用同一套归一化。
（`_session` 内含 csrfToken，补前缀后既可用于读接口，也用于点赞写接口的 CSRF 提取。）

### 9.2 点赞：已实现（依据站点自身前端代码 + 匿名请求实测）
- 接口：`POST /api/submission-like/{id}`，请求体 `{}`，需要 `X-CSRF-Token` + 登录 Cookie。
- 响应：`{liked: boolean, likes: number}`，**toggle 语义**（同一接口点赞/取消），前端可据此刷新。
- CSRF：从 `_session` cookie 的 base64 JSON 里取 `csrfToken`（`SfParse.csrfToken()`，自动 URL-decode/补 padding；页面 `<meta name="csrf-token">` 同值）。
- 匿名实测证据（2026-12-09）：
  - 无 CSRF → `403 CSRF validation failed`
  - 带 CSRF、无登录 → `401 Unauthenticated`（`This resource requires authentication...`）
  - 源码依据：站点前端 chunk `submission._id-*.js` 中 `D.post('/api/submission-like/'+id, {})`，成功后用返回的 `liked/likes` 更新 UI。
- 适配器：`actionState(id)` 只读详情 JSON 的 `isLiked/likes`（ttl=0 保证实时）→ `ActionState(faved=isLiked, likeCount=likes, canLike=<已登录>)`；`interact(id, like/unlike)` = 若状态已一致直接返回，否则 POST toggle 再用响应 `liked/likes` 回填；401/403 转中文「登录已失效，请重新网页登录」。
- **真机待验证一次**：点赞/取消后详情页计数是否与返回一致（接口按站点自身前端实现，未用真实账号端到端跑过）。

### 9.3 视频 kind
- 详情 `content[]` 中出现 mp4/webm/mov/m4v/swf/avi/mkv → `Item.kind="video"`，该文件同时放进 `ImageRef.full`（`/img` 支持 Range，前端 `<video>` 直接播）。
- **gif 仍按 image**（`<video>` 不支持 gif；`<img>` 可自动播放动图）。
- 列表没有文件信息，只能按 category/type 判断（video/animation）；不保证列表能识别所有视频投稿。

### 9.4 关注（follow）写接口：未实现
详情 JSON 有 `author.isFollowing`，站点前端会 `POST/DELETE /api/follow {handle, private}`；但 artist 级 actionState/interact 需要区分「画师 handle vs 投稿 nanoid」，而前端画师页的 id 约定尚未与站点适配器对齐；本期未实现（`canFollow=false`），不瞎发请求。

### 9.5 已知限制 / 真机待验证
1. 点赞写接口是站点内部 API（无公开文档），已按站点前端源码实现，真机点一次确认。
2. 关注写接口未实现（见 9.4）。
3. 内部 API 改版风险：所有解析防错，失败给结构化中文提示。

### 9.6 单测/fixtures
`SofurryParseTest` 新增：`normalizeCookie`（裸值/完整头/多 cookie/含 base64 padding）、`csrfToken`（合成 base64 JSON cookie）、`likeState`、`submissionId`、视频 kind；fixtures 无新增（点赞接口未在测试中发真实请求）。

## 10. v1.2.1 修复：网页登录后仍无 NSFW / 误报「Cookie 失效」

### 10.1 实测调查（2026-12-09，真实请求）
1. **匿名 API 确实拿不到 R18**：`/api/browse-proxy` 带不带匿名 `_session` cookie，`sort_by=latest|views` 连续 5 页共 500 条，`rating` 全部为 `0`、`isNsfw` 全部 `false`、`warnings=[]`。说明 R18 过滤是**服务端按会话 SFW 模式**做的（站点 UI 有 `sfwMode` root 数据 + `POST /api/toggle-sfw` 开关），不是客户端过滤。
2. **查询参数无法绕过**：`sfw=0`、`sfw=false`、`include_nsfw=true`、`nsfw=true`、`max_rating=20` 实测全部被忽略（结果与默认一致）。
3. **toggle-sfw 不能由适配器安全调用**：`POST /api/toggle-sfw` 需要与 `_session` 绑定的 CSRF；匿名 probe 拿到 `403 CSRF validation failed`（页面 meta csrf + cookie 内 csrf 都试过），且该接口会改动站点会话/账号的 SFW 偏好。结论：**不代用户翻转站点 SFW 开关**，改为引导用户操作。
4. 推论（与用户现象吻合）：网页登录后如果拿到的是**登录前的匿名/失效 `_session`**，会出现「NSFW 全被服务端滤掉（rating 恒 0）」+ `/api/feed` 401 → 旧 `validate()` 判 false → App 提示「Cookie 已过期」。

### 10.2 修复（`SofurrySite` / `SfParse`）
1. `normalizeCookie` 增强（网页登录常见格式全兼容）：
   - 去掉 `Cookie:` 前缀；完整 Cookie 串按 `;` 拆分 trim 后重组；保留 `_session`；单条 `name=value` 原样；裸 `_session` 值（含 base64/URL 编码形态）自动补 `_session=`。
   - 单测覆盖 8 种采集格式（含 `Cookie: _session=…`、多 cookie、裸 base64）。
2. `validate()` **不再把 `/api/feed` 401 当 Cookie 失效**：改为请求匿名也 200 的 `/api/browse-proxy?perPage=1`，只校验「接口可达 + Cookie 可发送」；网络异常也返回 true（避免误报）。登录是否真正生效交给关注/点赞这类硬要求功能的报错，提示语已改为「未登录或 Cookie 未生效，请重新网页登录；若仍看不到 R18 先关闭 SFW」。
3. 站点 `notes`（设置页展示）增加引导：**先在 SoFurry 网页关闭 SFW 开关，再做『网页登录』**，否则新会话默认 SFW 模式会让 API 只返回 rating=0。
4. 适配器本身不做 NSFW 过滤：`rating 0/10/20 → safe/questionable/explicit` 原样映射，`showNsfw=false` 由 AppCore 统一过滤（`showNsfw=true` 时不会二次拦截）。

### 10.3 真机待验证 / 需要的信息
- 关掉站点 SFW 后在 WebView 重新登录，确认 NSFW 能刷出、`/api/feed` 不再 401。
- 若仍异常，需要 WebLoginActivity 采集到的 cookie **格式特征**（脱敏：是否含 `_session=`、是否多 cookie、值是否被 URL-decode、是否含 `cf_clearance` 等），以便定位服务端 HMAC 不认的原因；无需提供真实值。
- toggle-sfw 的 CSRF 绑定细节未完全摸清（站点发两个同名 `_session` Set-Cookie 的怪癖），未纳入自动逻辑。

## 11. v1.2.2 深挖：网页登录后关注流 401 / 仍无 NSFW

### 11.1 Host 结论（已确定，改用 apex 直连）
- 实测 `https://www.sofurry.com/api/...` 会 **301 → http://sofurry.com → 301 → https://sofurry.com**（两跳且先降级 http）。OkHttp 跟随 301 时会把 POST 降级为 GET → 点赞会 400；GET 也会多两跳、且 Origin/Referer 与最终 host 不一致。
- 因此 adapter 统一 `BASE = https://sofurry.com`（apex 直连 200、无重定向），写接口必须如此；文档/注释已写明原因。
- **Cookie 与 host 无关**：WebLoginActivity 会把 www/apex/api 多个 URL 的 Cookie 按名去重合并成一整串，adapter 是手动把该串放进 `Cookie` 请求头（不依赖 CookieManager 域名匹配），所以「采集 host=www、请求 host=apex」不会丢 Cookie；关键是串里要有 `sofurry_session`。OkHttp 跟随重定向时也会保留自定义 Cookie 头，但本 adapter 已避开 www 重定向链。

### 11.2 认证 Cookie 机制（已确定机制，未确定真机值）
- `https://sofurry.com/login` 是 legacy Laravel 表单（POST `/login`，带 `_token`），页面 Set-Cookie：`XSRF-TOKEN` + **`sofurry_session`**（Laravel 加密 session = 真正的登录态）。
- SPA 的 `_session` 是 React Router 会话 cookie，只带 `csrfToken` / `frontpageRoll`，**不是登录凭据**。所以 adapter 必须发送**完整 Cookie 串**（含 `sofurry_session`）；normalizeCookie 已保证多 cookie 原样、`Cookie:` 前缀剥离、裸值补 `_session=`。
- `/api/feed` 401 = 服务端未识别登录态（串里没有有效 `sofurry_session` / 已过期 / WebView 登录未真正完成）。无真实账号无法再确认具体断点，需要真机诊断（11.5）。

### 11.3 SFW / NSFW 判定（只读，不替用户改设置）
- SFW 是服务端**会话级**开关；匿名 API 实测 500 条 rating 全 0，`sfw/include_nsfw/nsfw/max_rating` 参数均无效。
- `GET /api/toggle-sfw` 是 action-only 路由（访问会回首页），**没有只读状态接口**。adapter 用两个只读信号：
  1. `_session` payload 若含 `sfwMode` 字段 → 直接读；
  2. 否则取公共列表样本（latest 60）：出现 R18 → 非 SFW；≥20 条且全 SFW → 很可能 SFW 模式。
- 关注流错误区分：**401** → 「未登录/Cookie 未生效（服务端 401）」；**200 但空 + SFW 判定为真** → 「会话仍是 SFW 模式，请网页关 SFW 后重新网页登录」；普通空 → 正常空 Feed。
- `SiteInfo.notes` 与错误文案都已加入「先在网页关闭 SFW 再网页登录」的引导。

### 11.4 请求头（浏览器同款）
JSON API 请求头补齐：`Accept: application/json, text/plain, */*`、`Accept-Language: en-US,en;q=0.9`、`Referer: https://sofurry.com/`、**`Origin: https://sofurry.com`**、`X-Requested-With: XMLHttpRequest`、`Sec-Fetch-Dest/Mode/Site`。Origin 取 apex（与 BASE/最终 Host 一致；用 www 反而可能与 301 后 host 不符而触发 CSRF 校验失败）。

### 11.5 诊断（真机反馈用）
关注流/点赞的 401 错误消息现在附带**脱敏诊断**：
`诊断：长度 N，_session=有/无，sofurry_session=有/无，XSRF-TOKEN=有/无，cf_clearance=有/无，Cookie 名[...]`（只有 cookie 名，没有值）。
真机需要用户提供：
- SoFurry 关注页错误提示里的整行「诊断：…」；
- 网页登录时是否已在 SoFurry 页面看到自己的用户名/头像（确认登录完成再点「完成」）；
- 设置→诊断 中 SoFurry 账号的 cookie 是否存在、长度、是否含 `sofurry_session`（无需值）。

### 11.6 validate 行为
`validate()` 只判断：cookie 可归一化 + 含 SoFurry 关键 cookie 名（`_session`/`sofurry_session`/`XSRF-TOKEN`/`cf_clearance`）+ 公共接口可达；**不再用 `/api/feed` 401 判 Cookie 失效**（避免误报）。网络异常也返回 true（避免因网络抖动报「Cookie 过期」）。

### 11.7 未确定 / 待真机验证
1. 真实登录 Cookie 是否包含 `sofurry_session` 且被服务端接受（无账号无法端到端验证）。
2. 关闭 SFW 是否为账号级持久（重新登录的新会话是否仍关闭）。
3. `toggle-sfw` 的 CSRF 绑定细节（站点同时下发两个同名 `_session` 的怪癖）未纳入自动逻辑，不代用户改设置。

## 12. v1.3 真机反馈修复（2026-12-10，真实接口实测）

### 12.1 小说正文显示 HTML 源码（真实章节文件就是 HTML）

真机反馈：阅读器里正文是 `<p>&nbsp;…<a href=…>` 源码。实测（真实投稿 `n6JJx95n`「Three and One」/`1VYoylYn`）：

- 写作投稿的章节 `content[]` 的 `extension` 是 **`txt`**，但 `displayUrl` 下载回来的文件（S3，`text/html`）内容其实是富文本 HTML：
  `<p>\tIt was far too early for this. …</p><p>&nbsp;</p>…<a href=…>…</a>`
- `description` 字段同样可能是 HTML（如 `Three and One` 的简介含 `<br />`）。
- 根因：老 `fetchContentText()` 只按扩展名判断，`txt` 直接当纯文本返回；`descriptionText` 也原样透传。
- 修复（`SfParse.cleanContent/plainText/htmlToText`）：
  1. 抓回章节后 **sniff**：`looksLikeHtml()`（`<p>/<br>/<a>` 等标签或 `&nbsp;`）→ `htmlToText()` 去标签/实体解码/`</p>` 转空行/`<br>` 转换行/保留链接文字；
  2. 非 HTML 也去 BBCode 控制符（`[b]`/`[url=]`…）并实体解码；
  3. `NovelDetail.content` 在 `novelOf()` 里再清洗一次（双保险）并统一 `normalizePlainText`（CRLF、`&nbsp;`→空格、3+ 空行→2）；
  4. `PostDetail.descriptionText` 用纯文本、`descriptionHtml` 保留原始 HTML（有 HTML 时前端可富文本渲染）；列表 `excerpt` 也清洗。
- 单测：真实章节 HTML fixture `sofurry_chapter_html_live2026.html` → 清洗后不含 `<p`/`&nbsp;`/`<a href`，含正文关键句与段落空行。

### 12.2 HOT / NEW / createdAt 复核

| 模式 | 依据 | 实测 |
|---|---|---|
| NEW | `GET /api/browse-proxy?sort_by=latest` | 按 `publishedAt` 严格倒序（2026-12-09T20:27→20:19→20:16…） |
| HOT | **`sort_by=views` + `date_from=<今天-窗口>`** | 站点自己的 `/popular` 页默认近 3 天、按 views：用 `sort_by=views&date_from=今天-3天` 抓到的 id 序列与 `/popular` 页面**逐条吻合**（1QQYVkE1, nd4LvWqn, mW3GywJm…） |
| TOP | `sort_by=views`（全时段） | 首屏 36,996,836 / 10,654,007 / 6,170,888 浏览，严格递减 |
| 不用的排序 | `sort_by=popularity` | 排序语义不透明（likes 序列 19,0,3,3,9,1,8,28… 不单调；views 也不单调），与站点 /popular 页不一致 → 不再使用 |

`createdAt`：`publishedAt` 为 ISO（`2026-12-09T20:27:31.000000Z` 或 `…+00:00`），`epochOf()` 可解析，值正确。

### 12.3 NSFW 会话行为（R18 是服务端会话级过滤）

- 匿名会话（即使从首页拿到了 `_session` cookie）：连续 3 页 ×100 条最新投稿 `rating` 全部为 0、`isNsfw` 全 false → **匿名 API 拿不到 R18**。
- 关闭 SFW 的开关是服务端会话级（站点 UI `sfwMode` + `POST /api/toggle-sfw`，需要 CSRF 且会改用户会话偏好）→ 适配器不代用户翻转，保持 notes 里的引导：先网页关闭 SFW 再「网页登录」，否则关注流/收藏/列表只有 SFW。
- 适配器不做二次 NSFW 过滤（`rating 0/10/20 → safe/questionable/explicit`，`showNsfw=false` 由 AppCore 统一过滤）。

### 12.4 like 数解析（数值低是站点现状，不是解析错）

- 真实数据：`likes` 字段是站点新版「赞」的计数；36,996,836 浏览的 2015 年老作品 `likes=4`，页面 SSR 数据里同样是 `"views",36996836,"likes",4`。
- 新版点赞功能上线较晚，老作品天然很低 → 解析正确（`Item.favCount = likes`、`ActionState.likeCount = likes`），不要估算或置 null。
- 「收藏」语义：SoFurry 没有独立的 favorites，站点对应功能是个人主页的 **Likes（赞过）**；适配器把站点收藏流映射为「我赞过的作品」。

### 12.5 站点收藏流（feed FAVORITES）：可用

- 接口（2026-12 实测，公开用户匿名可读）：
  `GET /api/profile?handle=<handle>&tab=likes&page=<0 起>&per_page=24`
  → `{submissions:{data:[同 browse 列表项],page,hasNextPage}, availableTypes:[…]}`
- 登录用户自身 handle 解析（WebLogin 只存 cookie/占位 displayName）：`SiteAuth.username`/`extra["handle"]` → `_session` payload 里的 handle → 登录态接口 `/api/settings` JSON 递归找 handle → 带 Cookie 抓首页页头 `nav a[href^=/u/]`（匿名页头没有该链接）。
- 识别失败给明确中文「暂不支持自动读取 + 如何在网页查看」；401/403 转「重新网页登录」；caps 已声明 `Capability.FAVORITES`。
- 路由依据：站点前端 manifest（`/assets/manifest-*.js`）中 `features/profile/routes/profile.$handle.likes` → `/u/<handle>/likes`，客户端 chunk 请求 `/api/profile?handle=…&tab=likes&page=…&per_page=…`。

### 12.6 新增真实 fixtures（core/src/test/resources/sofurry/）

| 文件 | 来源 |
|---|---|
| `sofurry_profile_likes_live2026.json` | `/api/profile?handle=dekafox&tab=likes&page=0&per_page=8`（真实赞过列表 3 条） |
| `sofurry_submission_htmlchapters_live2026.json` | `/api/submission/n6JJx95n`（13 个 txt 章节 + HTML 简介） |
| `sofurry_chapter_html_live2026.html` | 上述投稿第一章真实内容（`text/html`，含 `<p>`/`&nbsp;`/`<a>`） |
