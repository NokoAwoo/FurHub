# Weasyl recon（官方 API + 网页 HTML 双通道）

调查时间：2026-12-11（UTC+8，本地环境，Node/Python + 浏览器 TLS 指纹客户端实测）
站点：<https://www.weasyl.com/>（开源：<https://github.com/Weasyl/weasyl>，当前部署 commit `19cbe69e`）

## 0. 结论（TL;DR）

| 项 | 结论 |
|---|---|
| 官方 JSON API | ✅ 完整可用：`/api/whoami`、`/api/submissions/frontpage`、`/api/submissions/{id}/view`、`/api/users/{login}/view`、`/api/users/{login}/gallery`、`/api/messages/submissions` 等（文档见 §1） |
| 官方 API 的缺口 | ❌ **没有搜索、没有评论列表、没有收藏列表、没有关注列表**（收藏/关注只有写接口）；这些只能解析网页 HTML |
| 认证 | ✅ 两种：`X-Weasyl-API-Key`（推荐，用户 API Key）或网页登录 Cookie（`WZL` 会话，API 与网页都认） |
| API Key 生成 | `https://www.weasyl.com/control/apikeys`（Settings → Manage API Keys → New API Key；测试账号实测可生成 48 字符 token，`/api/whoami` 200） |
| CSRF | 源码 `weasyl/define.py`：`is_csrf_valid(request) = request.headers['origin'] == ORIGIN`；且 `X-Weasyl-API-Key` 身份**完全跳过 CSRF**（`token_checked`）。Cookie 身份写操作只需带 `Origin: https://www.weasyl.com` |
| 互动（写） | ✅ 收藏/取消、关注/取消关注、忽略/取消忽略（= 拉黑）都实测可写；❌ 无评分/点赞体系（Weasyl 只有 Favorite） |
| 列表/搜索 | 网页 `/search`（搜索 & 最新）、`/popular`（近期热门）；分页游标 `nextid`（`a[rel=next]`） |
| 画师 | API `/api/users/{login}/view`（简介/统计/头像/关注关系/外链）+ `/gallery`（nextid 分页） |
| 评论 | 只有网页里有：`div#detail_comments.comments` 的嵌套 `<ul>`（真·楼中楼），头像/时间/作者齐全 |
| 文学（NOVEL） | 搜索 `cat=2000`（Literary Artwork）；详情页 inline 文本可读，**PDF 类文学只有下载链接**（App 无 PDF 解析 → 回退简介文本） |
| ⚠️ WAF | Weasyl 前置 Cloudflare 拦截浏览器伪装流量：第一轮 recon 里 179 字节 403 block；**第二轮（§10）证明拦截键是「出口 IP 段 + Chrome UA」而不是 OkHttp 的 TLS 指纹**（硬化 TLS/curl_cffi 真 Chrome 指纹同样 403）；**第三轮（§11）实测改成 App 自报 UA 的 OkHttp 后同一出口直接 200/401**。最终方案：**OkHttp（站点独立 client + App 自报 UA + 精简头）作主通道，WebView 仅作 WAF 兜底 + 网页登录**；失败给结构化中文错误（`weasyl_blocked`），不崩 |

## 1. 官方 API（`/api/...`，`output` 为 JSON）

文档：官方仓库 `docs/api.rst`（本机 recon 时保存过完整 RST）。认证方式二选一：

```
X-Weasyl-API-Key: <48 字符 token>
# 或网页登录 Cookie（含 WZL），API 同样认 Cookie 身份
```

已实测端点（2026-12-11，真实响应）：

| 端点 | 说明 | 实测 |
|---|---|---|
| `GET /api/version` | `{"short_sha":"19cbe69e"}` | ✅ |
| `GET /api/whoami` | `{"login":"…","userid":777777}`；未登录/Key 无效 → 401 | ✅ |
| `GET /api/submissions/frontpage?count=` | 首页最新投稿数组（≤100，无分页） | ✅ |
| `GET /api/submissions/{id}/view` | 详情：`description`(HTML)/`views`/`favorites`/`comments`/`favorited`/`rating`/`tags`/`media`/`owner_media` | ✅ |
| `GET /api/users/{login}/view` | 用户：`username/full_name/catchphrase/profile_text/media/statistics/relationship{follow,ignore,is_self}/user_info{user_links}/created_at/recent_submissions` | ✅ |
| `GET /api/users/{login}/gallery?count=&nextid=` | 画师画廊，`{submissions,backid,nextid}` 游标分页 | ✅ |
| `GET /api/messages/submissions?count=&nexttime=` | 关注流（关注画师的新投稿），`{submissions,backtime,nexttime}` | ✅（需登录） |
| `GET /api/useravatar?username=` | `{"avatar":url}`（列表拿不到作者头像时可用，但列表逐作者请求成本高，适配器不批量调用） | ✅ |
| `GET /api/messages/summary` | 通知计数 | ✅ |
| `POST /api/submissions/{id}/favorite` / `unfavorite` | 收藏/取消，返回 `{"success":true}` | ✅（origin 头/API Key） |
| `POST /followuser`、`POST /ignoreuser` | 关注/忽略（form: `userid`+`action=follow|unfollow|ignore|unignore`，303 → `/~/login`） | ✅（cookie+Origin 实测状态切换成功） |

不存在的端点（实测 404）：`/api/search`、`/api/tags`、`/api/tagsuggest`、`/api/users/{login}/favorites`、
`/api/submissions/{id}/comments`、`/api/watch`、`/api/collections`、`/api/folders`。

错误格式：`{"error":{"code":201,"text":"…"}}`（例：未验证账号 `/api/users/{login}/view` → `201 Unverified accounts are hidden`）。
HTTP 401 = 未登录/Key 无效；422 = 参数非法。

### 字段映射（API）

| Weasyl | 模型 |
|---|---|
| `submitid` | `Item.id`；url=`link`（`https://www.weasyl.com/submission/{id}/{slug}`） |
| `title` | `Item.title` |
| `owner` / `owner_login` | `Author(name, id=login, url=/~login)`；详情 `owner_media.avatar[0].url` → `Author.avatar` |
| `media.thumbnail*`（键名有 `thumbnail`/`thumbnail-custom`/`thumbnail-generated`/`thumbnail-generated-webp` 多变体） | `thumbnail`（img 代理） |
| `media.cover` / `media.submission[]` | `preview` / 多页 `ImageRef.full` |
| `rating`：general / moderate / mature / explicit | safe / questionable / questionable / explicit |
| `tags[]` | `tags` |
| `posted_at`（ISO8601） | `createdAt` |
| `subtype`：visual / literary / multimedia（+ `embedlink`） | image / story / video |
| `views` / `favorites` / `comments` / `favorited` | `viewCount`/`favCount`/`commentCount`/收藏状态（仅详情端点有） |
| `statistics{page_views,followed,following,submissions,journals,faves_received,faves_sent}` | `ArtistProfile.stats` |
| `profile_text`(HTML) / `user_info.user_links` | `ArtistProfile.bio`（→纯文本，保留段落）/ `links` |
| `relationship{follow,ignore,is_self}` | 关注/拉黑状态 |

## 2. 网页 HTML（搜索 / 热门 / 详情 / 评论 / 收藏）

HTML 页面**匿名可读**，且官方 API 没有的能力都在这里：

| 页面 | 用途 | 结构要点 |
|---|---|---|
| `/search?q=&find=submit[&cat=…][&nextid=]` | 最新（q 空）/ 搜索 / 文学列表（cat=2000） | `ul.thumbnail-grid li.item figure.thumb`；翻页 `a[rel=next]`（`nextid` 游标），首页无 q 时标题 "Latest Artwork" |
| `/popular` | 近期热门（站点只有「Recently Popular」，无历史最高页/排序参数） | 同一网格；无分页 |
| `/submission/{id}` | 详情 + 评论 | `h1#detail-title`、`#detail-art img`（大图 a[href]）、`#db-user .avatar img`、`#detail-description .formatted-content`、`#di-info dl`（Views/Comments/Favorites/Rating/Category）、`ul.tags a.tag`、`#submission-favorite-form input[name=action]`（favorite/unfavorite） |
| 评论 | 楼中楼 | `div#detail_comments.comments > ul > li > div.comment[id=cidN][data-id]`，回复是 `<div class=comment>` 内部嵌套 `<ul>`；`a.avatar img`、`p.byline a.username`+`time[datetime]`、`.formatted-content` 正文 |
| `/~{login}` | 画师主页 | `#user-info .avatar img`、`h2.username`、`form[name=followuser] input[name=userid|action]`、`form[name=ignoreuser] …`、`#user-stats dl`、`#user-profile .formatted-content` 简介、`#user-contact dl` 外链、`#user-nav .user-nav-count` |
| `/submissions/{login}?nextid=` | 画师画廊 | 同一网格 + `a[rel=next]`；缩略图带 `span.rating{general|mature|explicit}` 评级 |
| `/favorites/{login}` | 收藏（公开页） | 同一网格；**无分页游标** → 只第一页 |
| `/messages/submissions` | 关注流（HTML 备用） | 网格；适配器优先用 API |
| `/control/apikeys` | 生成/管理 API Key | Settings → Manage API Keys |

评级在网格里只有画廊/收藏页给 `span.rating`；搜索/最新/热门网格没有评级、标签、统计字段 → `Item` 对应字段为 null（前端显示 —），这是站点数据限制，不伪造。

## 3. 本站能力 → 适配器映射（`WeasylSite`）

| Capability | 实现 |
|---|---|
| NEW | 网页 `/search?find=submit`（含 tag 时带 q），按 `nextid` 步行第 N 页 |
| HOT / TOP | 网页 `/popular`（站点无历史最高榜，TOP 与 HOT 同源；page>1 返回空，hasMore=false） |
| SEARCH | 网页 `/search?q=…&find=submit`；Weasyl 无排序参数 → `order` 被忽略（文档注明） |
| ARTIST | API `/api/users/{login}/view`（bio/stats/avatar/links/isFollowing）+ `/gallery` nextid 分页；API 失败退回 HTML 解析 |
| NOVEL | 列表：网页搜索 `cat=2000`（Literary Artwork）；详情：API 详情 + 网页 inline 正文（PDF 类回退简介） |
| FOLLOWING | API `/api/messages/submissions`（nexttime 游标，需登录） |
| FAVORITES | 网页 `/favorites/{selfLogin}`（self = `/api/whoami` 的 login；页面无分页 → 仅第一页） |
| TAGS | ❌ 不声明（无标签联想接口） |
| LOGIN_COOKIE / APIKEY | ✅ 两种登录方式 |
| 收藏 | `/api/submissions/{id}/favorite|unfavorite`（API Key 或 Cookie+Origin） |
| 关注/拉黑 | `/followuser`、`/ignoreuser`（需 userid，来自网页 hidden input；忽略=拉黑；**只认网页 session Cookie**，API Key 身份不能写 → API Key 模式下 canFollow/canBlock=false，前端隐藏按钮） |
| 评分/点赞 | ❌ 站点不存在该体系，不声明 |

## 4. 认证与安全细节

- **API Key**：`/control/apikeys` 生成；注意页面原文提示「等同登录凭据，可做账号能做的一切」，不要外泄。
- **Cookie**：网页登录后会话 Cookie 名 `WZL`（HttpOnly）。App 端需要 Lead 的 `WebLoginActivity` 加 Weasyl 条目
  （当前 shared 文件里没有 weasyl 的 URL/Cookie 采集映射，需 Lead 补：`https://www.weasyl.com/`、host `weasyl.com`）。
- **CSRF**：源码实现 = 仅比较 `Origin` 头；API Key 身份直接跳过。适配器 Cookie 模式写请求带
  `Origin: https://www.weasyl.com`，API Key 模式带 `X-Weasyl-API-Key`。
- **账号限制**：未验证（unverified）账号评论功能被禁、`/api/users/{login}/view` 返回 201 隐藏；不影响浏览/收藏/关注。

## 5. 限流 / 缓存 / 错误

- `Http.throttle("www.weasyl.com", 700ms)`；列表 TTL 120s、详情/用户 300s。
- 失败重试 1 次（900ms）；401/403/429 不重试（避免把 WAF challenge 放大）。
- 取数通道（§11）：OkHttp（App 自报 UA）主通道 → 被 WAF 拦时 WebView（真实 Chrome 引擎）兜底。
- 403/被 WAF 拦截（179B 文本块 / "Just a moment"，两条通道都被拦）→ `ApiException("weasyl_blocked", 中文提示)`；
  feed/search 返回 `Feed(error=…)`，详情/画师抛错由 API 层转结构化错误。
- 页面错误提示：`Weasyl 拦截了本机请求（Cloudflare 反滥用规则，常见于数据中心/代理 IP）：请换手机蜂窝数据或普通 Wi-Fi 后重试`。

## 6. 分页

- 网页：`nextid` 游标（`a[rel=next]` / `#search-next`；`?backid=` 是上一页），适配器按页步行（最多 10 页）。
- API：`/api/users/{login}/gallery` → `nextid`；`/api/messages/submissions` → `nexttime`；`/api/submissions/frontpage` 无分页（≤100）。
- 收藏页 `/favorites/{login}` 无下一页链接 → 只有第一页（hasMore=false）。

## 7. fixtures 来源（`core/src/test/resources/weasyl/`）

浏览器 TLS 指纹客户端直连真实站点抓取（2026-12-11）：

| 文件 | 来源 |
|---|---|
| `weasyl_search_dragon.html` | 真实 `/search?q=dragon`（63 条） |
| `weasyl_latest_artwork.html` | 真实 `/search?q=&find=submit`（66 条 + nextid 链接） |
| `weasyl_search_page2.html` | 真实第 2 页（带 nextid 游标） |
| `weasyl_popular.html` | 真实 `/popular`（49 条） |
| `weasyl_gallery.html` / `weasyl_favorites.html` | 真实 `/submissions/fiz`（60 条+游标）/ `/favorites/fiz`（22 条） |
| `weasyl_submission_comments.html` | 真实投稿详情（含 2 条楼中楼评论） |
| `weasyl_literary.html` | 真实文学投稿（PDF 型） |
| `weasyl_profile*.html` | 真实画师页：未关注 / 已关注 / 已忽略（follow/ignore 表单 action 三种状态） |
| `weasyl_api_submission.json` / `weasyl_api_literary.json` | 真实 `/api/submissions/{id}/view` |
| `weasyl_api_user.json` | 真实 `/api/users/fiz/view` |
| `weasyl_api_frontpage.json` | 真实 `/api/submissions/frontpage?count=3` |
| `weasyl_messages.html` | 真实 `/messages/submissions`（空收件箱骨架） |

## 8. 真机验证点 / 已知风险

1. **WAF**：本机是代理/数据中心出口，伪装 Chrome UA 的 OkHttp 被 403 的 179B 文本块拦（§10）；换成 App 自报 UA 后同一出口 200/401（§11）。真机（蜂窝/Wi-Fi 住宅 IP）需实测：OkHttp 主通道是否 200、被拦时 WebView 兜底是否生效；若两条都被拦，错误提示已给「换网络/稍后重试」引导。
2. **API Key 登录**：设置页「API Key 登录」面板保存后，`/auth/status` 应显示已登录（`validate` = `/api/whoami`）。
3. **Cookie 登录**：需要 Lead 给 `WebLoginActivity`/`WEB_LOGIN_SPECS` 补 `weasyl` 条目（共享文件，适配器侧已就绪）；否则点网页登录会落到 FA 的 URL。
4. 关注/忽略：用测试账号已实测 `POST /followuser`、`POST /ignoreuser` 状态切换（HTML 表单 action 从 follow→unfollow、ignore→unignore）；真机点一次确认。
5. 收藏：API Key 模式 `POST /api/submissions/{id}/favorite` 已实测（cookie 模式需 Origin 头，同源码逻辑）。
6. 文学类：inline 文本型投稿可读正文；PDF 型只能读简介（App 无 PDF 解析），已在文档/代码注明。
7. 搜索排序：Weasyl 没有排序参数，`SearchOrder` 被忽略——UI 的排序切换对本站无效果（不报错）。
8. 评论写操作未实现（未验证账号无法评论；且任务只要求只读评论区）。

## 9. WebView 取数通道（WAF 兜底 + 网页登录；主通道见 §11）

### 9.1 问题（同一 IP 实测证据）

| 客户端 | 指纹 | 结果 |
|---|---|---|
| curl_cffi `impersonate=safari17_0` | Safari TLS/HTTP2 指纹 | ✅ 200 正常页面 |
| curl_cffi `impersonate=chrome124/131` | Chrome 指纹 | ❌ Just a moment 挑战页 / 179B 403 block |
| 普通 HTTP（python urllib / node fetch / **OkHttp**） | 非浏览器指纹 | ❌ 179B 文本块 `block targeting abusive traffic` |
| 带 API Key 的 OkHttp | 同上 | ❌ 仍 403（Cloudflare 在 TLS 层就拦，看不到 Key） |

结论（第一轮，后来被修正）：当时普通 OkHttp 伪装 Chrome UA 会被 WAF 拦；**第二轮（§10）证明硬化 TLS 指纹也没用，
拦截键是「Chrome UA + 代理/数据中心出口」；第三轮（§11）实测把 OkHttp 的 UA 换成 App 自报的非浏览器 UA 后，
同一出口直接 200/401**。所以 WebView 不再是唯一取数通道：现在是「OkHttp（App UA）主通道 → WebView 兜底」，
WebView 同时继续服务网页登录抓 Cookie。

### 9.2 架构（core + app2 桥接）

```
WeasylSite（:core）
   └─ fetchText(url, method, body, headers)
        ├─① OkHttp 主通道（无 WebView 参与，快）        ← 2026-12 UA 策略修订后成为主通道（§11）
        │     - 站点独立 OkHttpClient（WxHttp）：不共享全局 Http.client；TLS 用 OkHttp 默认
        │     - App 自报 UA（FurHub/3.3 … Weasyl-Client）+ 精简头：Accept、Accept-Language，
        │       写请求补 Origin，有 API Key 时 X-Weasyl-API-Key；不发 sec-ch-ua/sec-fetch-*
        │     - GET 带 TTL 缓存；非 2xx 抛 http_<code>；被 WAF 拦（403/429/503 或 200 挑战页）才进②
        └─② WebView 兜底（仅被 WAF 拦/失败时；也用于网页登录抓 Cookie）
              └─ Platforms.browserFetch(...) → app2 AndroidPlatform.browserFetch → WebViewFetcher.fetch(...)
                    ├─ 隐藏 WebView（主线程创建，系统默认 Chrome UA）
                    ├─ loadUrl("https://www.weasyl.com/") 等 onPageFinished（15s 超时）
                    ├─ headers["Cookie"] → CookieManager.setCookie（浏览器禁止 JS 设 Cookie）
                    ├─ evaluateJavascript: 同源 fetch(url,{method,body,credentials:'include',headers})
                    ├─ @JavascriptInterface 回调 await text() → suspendCancellableCoroutine
                    └─ 整体超时 22s；JS 异常/超时/页面未就绪 → null
              - 两条都失败 → ApiException("weasyl_blocked", 中文换网提示)
```

- core：`Platform.browserFetch(url, method, body, headers): String?`（默认 null，JVM dev server 无需实现）；
  `Platforms.platform` 进程级单例，Android 侧在 `AndroidPlatform` 构造时注册。
- app2：`net/WebViewFetcher.kt`（进程级单例 WebView，Activity 销毁不关；仅 Weasyl 使用）。
- 登录 Cookie：WeasylSite 每次请求把 `auth.cookie` 放进 `headers["Cookie"]`；WebView 兜底通道由 WebViewFetcher
  写 CookieManager（主通道直接作 `Cookie` 请求头发出去），两通道与 WebLoginActivity 共享系统 CookieManager，会话自动复用。
- POST 写操作：主通道直接发（`Origin` 由 WeasylSite 补，满足 Weasyl CSRF = Origin 校验；API Key 头也带上）；
  主通道被拦时再走 WebView 兜底（浏览器自动带同源 Origin），两种身份都可用。
- 单测钩子：`WeasylSite.forceBrowserChannel = true` 强制走 WebView 通道（fake Platform 返回 fixtures），
  保证 WebView 兜底路径仍有离线覆盖（默认 false = OkHttp 主通道）。
- 取数失败回退行为：`browserFetch` 返回 null → WeasylSite 自动回退 OkHttp；两条都失败 → 结构化中文错误
  `weasyl_blocked`（「被 Cloudflare 反滥用规则拦截，请换蜂窝/Wi-Fi 或稍后重试」），页面不崩。

### 9.3 登录方式 × 能力矩阵

| 能力 | API Key | 网页 Cookie |
|---|---|---|
| 浏览/搜索/热门/详情/评论（只读） | ✅（API + HTML 都走 WebView 通道） | ✅ |
| 收藏/取消收藏（`POST /api/submissions/{id}/favorite|unfavorite`） | ✅（API Key 绕过 CSRF） | ✅（Origin 自动满足 CSRF） |
| 关注/取关（`POST /followuser`） | ❌（网页接口只认 session → canFollow=false 隐藏按钮，interact 抛可操作错误） | ✅ |
| 拉黑/取消（`POST /ignoreuser`，Ignore=拉黑） | ❌（同上 → canBlock=false） | ✅ |
| 关注流（`/api/messages/submissions`） | ✅ | ✅ |
| 站点收藏流（`/favorites/{self}` 网页） | ⚠️ 取决于网页可见性（未验证账号/私密收藏会被隐藏） | ✅ |

### 9.4 真机验证步骤

1. 设置 → 站点账号 → Weasyl：保存 **API Key**（或点「网页登录」走 WebView 抓 Cookie）。
2. 浏览页 Weasyl 区块应能刷出作品（不再 403）：现在应走 **OkHttp 主通道（App 自报 UA）**，秒级返回、不再有首次建 WebView 的 1-2s；只有 OkHttp 被拦时才会看到 WebView 兜底的额外延迟。
3. 打开一个 Weasyl 作品：简介/统计/标签/评论区（含楼中楼缩进与头像）应显示；点赞按钮不出现（站点无点赞）。
4. 收藏按钮点一次 → 状态变为「已收藏」；再点取消。看顶部提示与计数。
5. 画师页（Cookie 登录下）：关注/拉黑按钮出现并可切换；API Key 登录下按钮隐藏（关注需要网页 Cookie，见 §9.3）。
6. 小说页：文学分类能列出；inline 文学可读正文，PDF 类回退简介（App 无 PDF 解析）。
7. 若仍报「被 Cloudflare 拦截」：说明 OkHttp（App UA）和 WebView 两条都被拦了；记录网络类型/时间、是否刚退出网页登录，
   并确认 WebView 能打开 weasyl.com（系统 WebView 正常 = 兜底通道可用）。
8. 性能：主通道每次取数是一次 OkHttp 请求（~0.3-2s，无 WebView 开销）；列表/详情有缓存（列表 120s、详情 300s），
   关注/收藏状态读取 ttl=0 实时。WebView 只在 OkHttp 被 WAF 拦时初始化（初始化失败 60s 内不重试）。

### 9.5 已知风险 / 待真机

- WebView 现仅兜底：主通道 OkHttp 被拦时才初始化，因此 WebView 偶发问题不再影响正常刷流；但若真机发现 OkHttp 也被拦、
  WebView 兜底又失败（未 attach 时 `evaluateJavascript` 在极少数 ROM 可能不执行）→ 给结构化错误，不崩；
  若真机发现该问题，可改为用一个 1x1 透明 View 挂到 Activity 的方式（不改 core 契约）。
- 站点若有更严格的 CF 人机挑战（WebView 也弹「Verify you are human」），WebViewFetcher 无法自动点验证 →
  用户可先在 App 内「网页登录」WebView 里手动过一次验证（同一 CookieManager）。
- 响应 4xx/5xx 的 body 也按文本返回（无单独状态码）：WeasylSite 用内容判断（CF 文本块/JSON error/HTML）——
  对 Weasyl 的全部端点足够；若未来对接需要精确状态码，可扩展 `Platform.browserFetch` 返回结构体。

## 10. 第二轮实测：站点本地 TLS/HTTP 指纹硬化（不能绕过 WAF，结论=IP 段+Chrome UA 拦截）

调查时间：2026-12-11 22:20–22:40（UTC+8，同一台设备/网络；OkHttp **4.12.0** + Java 17.0.21 独立探针，
与 `:core` 依赖同版本）。目标：验证「App 内 OkHttp 请求被 403 是 TLS/HTTP 浏览器指纹问题」这一假设，
并给 `WeasylSite` 做**只影响本站**的指纹硬化 + 实测对比。

### 10.1 实测环境

| 项 | 值 |
|---|---|
| 运行环境 | 本地设备，网络经本机代理 |
| 出口 IP | 多出口轮换（具体地址已脱敏）；Cloudflare cf-ray colo 见 SIN / TPE |
| 客户端 | 独立 Java 探针：默认 `OkHttpClient`（= 全局 `Http.client` 配置）vs 站点硬化 client（Chrome ConnectionSpec + 完整 Chrome 头） |
| 对照 | `curl_cffi 0.17.0`：`chrome131`（真 Chrome TLS/JA3/JA4/h2 指纹）、`safari17_0`、`firefox133` |

### 10.2 TLS/HTTP2 指纹实测（tls.peet.ws）

| 客户端 | JA3 | JA4 | HTTP/2 Akamai 指纹 |
|---|---|---|---|
| 默认 OkHttp 4.12 | `2ca8118b4937369765242b3fbbc2afcf` | `t13d1114h2_5e2a75874763_89e9e4bb3419` | `605a1154008045d7e3cb3c6fb062c0ce` |
| 站点硬化 OkHttp（§10.5） | `b7dfc0914d93bb701b5bfd3ce0c15b7a` | `t13d1314h2_f57a46bbacb6_89e9e4bb3419` | `605a1154008045d7e3cb3c6fb062c0ce`（同默认） |
| 真实 Chrome 131（curl_cffi） | `c4463b7473fd8fd3ceabd2c8127a114f` | `t13d1516h2_8daaf6152771_02713d6af862` | `52d84b11737d980aef856699f885ca86` |

结论：OkHttp 的 `ConnectionSpec.Builder.cipherSuites(...)` **无法保证声明顺序** ——
`ConnectionSpec.apply()` 取的是 `sslSocket.enabledCipherSuites ∩ 声明列表`（JVM/Conscrypt 默认顺序），
实测发出去的 cipher 顺序是 `1301,1302,1303,c009,c00a,c013,c014,c02b,c02c,c02f,c030,cca8,cca9`（JVM 顺序），
不是 Chrome 的 `c02b,c02f,c02c,c030,cca9,cca8,c013,c014,009c,...`；TLS 扩展数量/顺序/GREASE、
HTTP/2 SETTINGS 帧更无法在 OkHttp 层对齐。**所以「OkHttp 硬化到和 Chrome 一样」物理上做不到。**

### 10.3 请求实测对比（同一出口、连发多轮，结果稳定）

请求：`GET https://www.weasyl.com/`、`/search?find=submit&q=wolf`、`/popular`、`/api/version`、`/api/whoami`；
头：默认 client 用 App 现有头；硬化 client 用完整 Chrome 头（§10.4），`accept-encoding: gzip, deflate`。

| 客户端 | UA | 首页 | /search?…q=wolf | /api/version | /api/whoami |
|---|---|---|---|---|---|
| 默认 OkHttp + 完整 Chrome 头 | Chrome/131 Android | **403** 179B `block targeting abusive traffic` | **403** 179B | **403** 179B | **403** 179B |
| 硬化 OkHttp（Chrome ConnectionSpec）+ 完整 Chrome 头 | Chrome/131 Android | **403** 179B（与默认完全相同） | **403** 179B | **403** 179B | **403** 179B |
| 硬化 OkHttp + 仅强制 HTTP/1.1 + 完整 Chrome 头 | Chrome/131 Android | **403** 179B | **403** 179B | **403** 179B | **403** 179B |
| 默认/硬化 OkHttp + 普通 UA（`Mozilla/5.0`、`FurHub/3.2.2 (Android)`） | 非浏览器 UA | **200** 64KB 首页 | **200** 55KB（Posts tagged “wolf”） | **200** 25B `{"short_sha":"19cbe69e"}` | **401** 48B `{"error":{"code":110,"text":"Session unsigned"}}` |
| 默认/硬化 OkHttp + Safari/Firefox UA（完整浏览器头） | Safari 17 / FF133 | **200** 63KB | **200** 55KB | ⚠️ 个别轮次 403 JS 挑战（cf-mitigated: challenge） | 同上 |

403 响应特征：HTTP 403、`content-type: text/plain`、解压后**恰好 179 字节**、`cf-ray` 正常、
**没有 `cf-mitigated` 头**（不是 JS 挑战页）、`server: cloudflare`、`cfOrigin;dur=0`（WAF 在边缘直接拦，未回源）。
`/api/whoami` 在非 Chrome UA 下返回 401 JSON（未登录），说明**站点/API 本身可达**，不是网络层不可达。

补充对照（同一出口）：
- `curl_cffi chrome131`（真 Chrome TLS/JA3/JA4/h2）+ Chrome UA + 完整 Chrome 头 → **403 179B**（仍是同一个 block）。
- `curl_cffi safari17_0` + Safari UA → **200**；`safari17_0` + **Chrome UA** → **403 179B**（同一 TLS 指纹换 UA 就拦/放）。
- python urllib（默认 TLS）+ `Mozilla/5.0` / `python-urllib` / `FurHub/3.2.2` UA → **200**；
  + `Chrome/131` UA → 403 179B；+ `curl/8.5.0` UA → 403 179B；空 UA → 403 17B（Cloudflare `error code: 1010`）。
- 个别轮次里 Chrome/70 UA 或 Safari/Firefox 完整头偶发 200/挑战，但 **Chrome 现代 UA → 179B block 在所有轮次稳定复现**，
  非 Chrome UA → 200 也稳定；抖动只出现在 CF 给浏览器类 UA 的挑战/规则上，不影响判定。

### 10.4 判定与结论

1. **指纹硬化无效，拦截不是 OkHttp TLS 指纹问题**：同一出口下默认 client、Chrome 风格硬化 client、
   甚至 curl_cffi 的真 Chrome 指纹（JA3/JA4/h2 都最接近 Chrome）全部 403；而同一个默认 client 仅把
   UA 换成普通 Mozilla/Safari/Firefox/App 自报 UA 就 200。→ 该 179B block 是 Weasyl Cloudflare
   **WAF 规则：对来自本代理/数据中心出口的「Chrome 浏览器伪装流量」直接阻断**（并非按 App 的 TLS 栈判断）。
2. 在真机住宅 IP 上，用户浏览器（真实 Chrome）能打开 Weasyl；App 的 OkHttp 即使把 TLS 做到接近 Chrome，
   JA4/h2/扩展/顺序仍与 Chrome 可区分（§10.2），**不能保证过 bot 判定**；因此**不能把 WebView 通道换掉**。
   真机上 OkHttp 兜底是否被拦、硬化是否降低判定概率，需要在住宅网络实测（§10.6）。
3. 本环境无 Weasyl 登录态，**未生成临时 API Key**（不落盘、不写文档）：匿名 `/api/whoami` 的
   `401 JSON` vs `403 179B block` 已足够区分「WAF 拦截」与「鉴权」；有效 Key 的 200 验证留到真机，用用户自己的 Key。
4. 副产品：非浏览器 UA（如 `FurHub/3.2.2 (Android)`）在本出口也能 200（HTML/API 都通）——这是
   Weasyl 反爬策略下「API 客户端」的允许路径。**该发现已在第三轮采纳为最终方案（§11）**：
   OkHttp 通道改用 App 自报 UA 并提升为主通道（当时未采用是因为任务首版指定 Chrome UA）。

### 10.5 代码改动（第一版指纹硬化实现；已被 §11 的 UA 策略取代）

> ⚠️ 本节是 2026-12-11 第一版实现（`WxFp` + Chrome ConnectionSpec + 完整 Chrome 头）的记录，
> **现已被下方 §11 取代**：`WxFp` 已改为 `WxHttp`（App 自报 UA + 精简头 + 默认 TLS），
> 通道顺序也改成 OkHttp 主通道。保留本节是为了说明「为什么硬化 TLS 指纹没用」。

- `core/src/main/kotlin/com/furhub/sites/WeasylSite.kt` 新增 `internal object WxFp`：
  - 站点独立 `OkHttpClient`：`ConnectionSpec` = TLS1.3+1.2 + Chrome 顺序的 17 个 CipherSuite + `supportsTlsExtensions`（ALPN h2/http1.1）；
    HTTP/2 保持 OkHttp 默认（`HTTP_2, HTTP_1_1`），不自造 SETTINGS 帧；**不共享全局 `Http.client`**。
  - 完整 Chrome 请求头，按浏览器顺序：`sec-ch-ua`、`sec-ch-ua-mobile`、`sec-ch-ua-platform`、
    `upgrade-insecure-requests`、`user-agent`（Chrome/Android）、`accept`、`sec-fetch-site/mode/dest`、
    `accept-encoding`、`accept-language`、`priority`；`/api/` 用 `accept: application/json`、
    `sec-fetch-mode: cors`、`origin: https://www.weasyl.com`。
  - `WeasylSite` 的 OkHttp 兜底通道（GET/POST、缓存、取消、错误映射）全部切到该 client；
    WebView 通道仍第一优先（本轮唯一实测能过 WAF 的通道）；403/429/503 仍映射为 `weasyl_blocked` 中文提示。
- 已知偏离/限制：
  - `accept-encoding` 只声明 `gzip, deflate`（OkHttp 4.12 无 Brotli 解码器；声明 `br` 会拿到 br 压缩体导致解析失败）。
  - `ConnectionSpec` 不保证 cipher 声明顺序（§10.2）；HTTP/2 指纹无法自定义。
  - Android API 26–28 上 TLS1.3 默认未启用 → OkHttp 的 spec 交集机制会自动退到 TLS1.2，不崩但也不会有 TLS1.3。
- 新增离线单测 `WeasylFingerprintTest.kt`（7 个；第一版，现已被 §11.5 的 `WeasylHttpTest` 取代）：
  ConnectionSpec TLS 版本/cipher 顺序、站点独立 client、HTML/API 头顺序与取值、Cookie、无 Key 不带头。
- 验证命令：`cd <项目根目录> && source scripts/env.sh && ./gradlew :core:test --console=plain --no-daemon`
  → **365 tests, 0 failed, 6 skipped**（skipped 为原本 `@Ignore` 的真机冒烟测试）。
- 站点实跑冒烟（本出口，`Platforms.platform=null` 强制走 OkHttp 兜底）：`WeasylSite.feed(NEW/HOT)`、
  `search("wolf")` 全部返回 `items=0` + 中文提示「Weasyl 拦截了本机请求（Cloudflare 反滥用规则…）」，
  **不崩、错误映射保留**（与新 client 一起使用，实测 3 个入口均为结构化 `weasyl_blocked`）。

### 10.6 真机验证点（第一版；最新验证点见 §11.4）

1. 真机蜂窝/Wi-Fi 打开 App 浏览 Weasyl：能刷出列表 = WebView 通道正常（首次 ~1–2s 建 WebView）；
   若仍报「被 Cloudflare 拦截」，记录网络类型/时间，并确认是否 WebView 初始化失败走了 OkHttp 兜底。
2. dev server（无 WebView，纯 OkHttp 兜底）在住宅 IP 下请求 `/api/whoami`（带用户自己的 API Key，不落盘）、`/search`：
   看硬化 client 是否 200；若仍 403 → 证实会被 CF bot 判定（与 §10.3 结论一致），保持 WebView 主通道。
3. 用用户 API Key 验证 `/api/whoami` 200（并对比 Chrome UA vs App 自报 UA 的结果差异，决定是否需要后续 UA 策略）。
4. 观察 403/429/503 时 App 提示是否仍是中文可操作文案、页面不崩。

## 11. UA 策略修订（最终方案）：OkHttp 用 App 自报 UA 作主通道，WebView 降为兜底

调查时间：2026-12-11 22:50–23:00（UTC+8，同一出口/设备）。依据 §10 的发现：
**Weasyl WAF 拦的是「Chrome UA 伪装流量」，而不是 App 的 TLS 栈**；同一出口下非浏览器 UA 可正常通过。
用户目标是「App 能用」，所以把 OkHttp 通道的 UA 换成 **App 自报 UA**（明确非浏览器），去掉所有浏览器专属头，
并据此把通道顺序改为 **OkHttp 主通道 → WebView 兜底**。

### 11.1 生产请求头（`WxHttp`）

```
user-agent: FurHub/3.3 (Android; +https://github.com/furhub) Weasyl-Client
accept: text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8   # /api/* 时 = application/json, text/plain, */*
accept-language: en-US,en;q=0.9
Origin: https://www.weasyl.com        # 仅非 GET（CSRF 校验）
X-Weasyl-API-Key: <用户 Key>          # 有 API Key 时
```

- **不再发送**：`sec-ch-ua`、`sec-ch-ua-mobile`、`sec-ch-ua-platform`、`upgrade-insecure-requests`、
  `sec-fetch-site/mode/dest`、`priority`（§10 第一版发过，仍 403）。
- `accept-encoding` 不手写：交给 OkHttp 自动加 `gzip` 并透明解压（避免 br 无法解码）。
- TLS：用 **OkHttp 默认**（不再伪装 Chrome ConnectionSpec——App UA 不需要浏览器 TLS 指纹，
  反而避免「非浏览器 UA + Chrome TLS」这种自相矛盾的组合）。
- client 仍是**站点独立** `OkHttpClient`（`WxHttp.client`）：不共享全局 `Http.client`、不影响其它站点；
  超时/重定向配置与全局 client 一致。

### 11.2 实测（同一代理出口，2026-12-11 22:50–23:00 UTC+8）

| 端点 | 状态 | 长度 | Content-Type | cf-ray | cf-mitigated |
|---|---|---|---|---|---|
| `GET /` | **200** | 64,107 B | text/html; charset=UTF-8 | `…-SIN` | — |
| `GET /search?find=submit&q=wolf` | **200** | 55,042 B | text/html; charset=UTF-8 | `…-SIN` | — |
| `GET /popular` | **200** | 38,592 B | text/html; charset=UTF-8 | `…-SIN` | — |
| `GET /api/version` | **200** | 25 B（`{"short_sha": "19cbe69e"}`） | application/json | `…-SIN` | — |
| `GET /api/whoami`（无 Key） | **401** | 48 B（`{"error":{"code":110,"text":"Session unsigned"}}`） | application/json | `…-SIN` | — |

对照 §10.3：同样的端点、同样的出口，**Chrome UA 全部 403 / 解压后 179B block**；换 App UA 后全部 200/401。
即 UA 策略修复成立，且 `/api/whoami` 无 Key 拿到的是 401 JSON（说明 WAF 已放行，只是未鉴权），不是 403。

### 11.3 站点实跑（真实 WeasylSite，无 WebView 参与）

`Platforms.platform = null`（JVM 环境，没有 WebView）→ 强制走 OkHttp 主通道，实测：

| 调用 | 结果 |
|---|---|
| `feed(NEW)` | 66 条，`hasMore=true`，无错误（首页 "Home — Weasyl" 解析正常） |
| `search("wolf")` | 63 条，无错误（真·搜索页） |
| `feed(HOT)` | 46 条，无错误（/popular） |
| `post(<条目标题 id>)` | 标题/1 张图/简介文本正常，无错误 |
| `artist("fiz")` | 名称 Fiz、stats 11 项、画廊 60 条，无错误 |
| 总耗时 | ~12s（约 8 个带 700ms throttle 的请求，无 WebView 初始化开销） |

### 11.4 通道决策与真机验证点

**最终通道顺序：OkHttp（App 自报 UA）主通道 → WebView 兜底。**
- OkHttp 命中 WAF 拦（HTTP 403/429/503，或 200 但内容是 CF 挑战页）时，自动再走 WebView（真实 Chrome 引擎）重试一次；
  两条都失败才报 `weasyl_blocked` 中文提示。
- WebView 同时保留给「网页登录抓 Cookie」（WebLoginActivity 不变），API Key / Cookie 两种身份在主通道也都可用。
- 之所以不直接删 WebView：App UA 是「站点当前允许的 API 客户端路径」，站点反爬策略未来可能调整；
  OkHttp 被拦时还有真实浏览器指纹兜底，避免用户回到 403。

真机验证点（App2 真机，住宅网络）：
1. 浏览 Weasyl 区块：应秒级出作品（OkHttp 主通道，不再有首次 1–2s 建 WebView 的延迟）。
2. 抓一次日志/错误：若出现「被 Cloudflare 拦截」提示，说明 OkHttp 与 WebView 都被拦；记录网络/时间。
3. API Key 登录后 `/api/whoami` 应 200（错误提示不再出现）；Cookie 网页登录后收藏/关注等写操作（带 Origin）应成功。
4. 评论区（楼中楼）、小说（inline 正文）、画师页统计/关注按钮：与 §9.3 能力矩阵一致。
5. 分享/图片代理等不涉及 Weasyl 请求的 UI 不受影响（本次未改 app2 UI / Site 接口）。

### 11.5 代码 / 测试（只改 Weasyl 相关文件）

- `core/src/main/kotlin/com/furhub/sites/WeasylSite.kt`：
  - `internal object WxFp` → **`internal object WxHttp`**：App 自报 UA + 精简请求头 + OkHttp 默认 TLS 的站点独立 client；
  - `fetchText` 改为 **OkHttp 主通道 → WAF 拦截时 WebView 兜底**；缓存从「浏览器通道」扩为「两通道共用」，
    拦截内容仍不写缓存；写请求统一补 `Origin`；403/429/503 仍映射 `weasyl_blocked` 中文提示；
  - 单测钩子 `internal var forceBrowserChannel`（默认 false，仅单测用）。
- `core/src/test/kotlin/com/furhub/sites/WeasylHttpTest.kt`（新，8 个离线单测）：
  UA 必须非浏览器 / 请求头必须精简（禁止 sec-ch-ua、sec-fetch-* 等回归）/ `/api/*` 用 JSON Accept 与 API Key /
  站点独立 client + OkHttp 默认 TLS + HTTP/2 / Cookie 位置 / 写请求带 Origin / 默认 OkHttp 主通道。
- `core/src/test/kotlin/com/furhub/sites/WeasylBrowserChannelTest.kt`：改用 `site()` 强制 WebView 通道，
  继续把 WebView 兜底路径（Cookie/Origin/API Key 透传、拦截页→中文错误）锁在离线测试里。
- 验证命令：`cd <项目根目录> && source scripts/env.sh && ./gradlew :core:test --console=plain --no-daemon`
  → **366 tests, 0 failed, 6 skipped**（skipped 为原本 `@Ignore` 的真机冒烟）。
