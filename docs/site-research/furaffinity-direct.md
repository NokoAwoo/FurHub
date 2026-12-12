# FurAffinity 直连方案（替代已失效的 FAExport）

## 背景 / 结论
- FAExport 公共实例的抓取端被 FA 的 Cloudflare 拦死（上游 issue #129，2026-05 起，无恢复 ETA），**不要依赖它**。
- FA 官网对 datacenter/服务器请求一律 CF challenge。但 **真机上 App 的 WebView 可以过 CF**（用户点一次「Verify you are human」），之后：
  - WebView 里生成 `a`/`b` 登录 cookie 与 `cf_clearance`（绑定 IP + **逐字节匹配的 WebView UA** + Chromium client hints）；
  - 原生 HTTP 客户端（OkHttp）带上同样的 Cookie + UA + `sec-ch-ua*` 头，就能像登录用户一样请求 FA 页面（这是开源 App Ceylo/FurAffinityApp 的做法，已被 FA 官方默许，前提是**请求不能过量**）。
- 所以 v1 的 FA 实现 = **App 内 WebView 网页验证（取 cookie/UA/hints）+ OkHttp 直连 FA HTML + Jsoup 解析**。
- 我们的 App 有完整 WebView，且用户手机上的浏览器本来就能访问 FA，可行。

## 登录态结构（Lead 在 :app 侧实现采集）
`SiteAuth`（config.auth["furaffinity"]）：
```json
{
  "cookie": "a=...; b=...; cf_clearance=...",
  "displayName": "用户名或 网页验证",
  "extra": {
    "ua": "<WebView navigator.userAgent 原文>",
    "ch_ua": "<navigator.userAgentData.brands 拼成的 sec-ch-ua 值>",
    "ch_mobile": "?1 或 ?0",
    "ch_platform": "\"Android\" 之类带引号原值"
  }
}
```
- 缺 `cookie` 或 `extra.ua` → 抛 `ApiException("fa_need_verify", "请先到 设置 → 站点账号 → FurAffinity 点『网页验证/登录』")`。
- 请求头必须包含：`User-Agent: extra.ua`、`Cookie: auth.cookie`、`sec-ch-ua: extra.ch_ua`、`sec-ch-ua-mobile: extra.ch_mobile`、`sec-ch-ua-platform: extra.ch_platform`、`Accept: text/html,application/xhtml+xml,...`、`Accept-Language: en-US,en;q=0.9`。
- 响应仍是 CF 挑战或 403 → `ApiException("fa_challenge", "FurAffinity 验证已过期，请重新点『网页验证』")`。
- 检测：HTML `<title>` 含 "Just a moment" 或含 `cf-chl` / `challenge-platform`。

## 请求节奏（FA 明确要求不要过量）
- 每个请求间隔 ≥1200ms（Http.throttle("www.furaffinity.net", 1200)），TTL 缓存：列表 180s、详情 300s、用户页 300s。
- 单页 perpage 用 72（FA 上限）。

## URL / 参数
- 最新：`GET https://www.furaffinity.net/search/?q=&order-by=date&order-direction=desc&range=<range>&mode=extended&page=N&perpage=72`
  （`FASearchPage`：无查询词时站点显示 recent uploads，`#search-results.query-not-provided` 标记）
- 搜索：`/search/?q=<urlencoded>&order-by=relevancy|date|popularity&order-direction=desc&range=<range>&rating-general=1&rating-mature=1&rating-adult=1&mode=extended&page=N&perpage=72`
- 最高赞：搜索 `order-by=popularity`（q 可为空/`*`，实测由你确认）
- period → `range`：day=1day, week=7days, month=30days, all=all（还有 3days/90days/1year/3years/5years）
- 关注流：`GET /msg/submissions/`（登录后）= 关注画师新作；分页链接在页面 `div.aligncenter a`（Prev/Next）
- 作品详情：`GET /view/{id}/`
- 画师页：`GET /user/{name}/`
- 画师作品：`GET /gallery/{name}/`（还有 `/scraps/{name}/`、`/favorites/{name}/`）
- 缩略图 / 头像 / 大图域名：`t.furaffinity.net`、`a.furaffinity.net`、`d.furaffinity.net`（这些 CDN 直连可用，图片代理记得带 UA/Referer=https://www.furaffinity.net/；URL 以 `//` 开头时补 `https:`）

## Jsoup 选择器（照抄 Ceylo 的 SwiftSoup 选择器，见 docs/site-research/ceylo/）
### 作品列表项（browse/search/gallery/submissions 通用结构）
- 条目：`figure`（搜索页：`section#gallery-search-results figure`；关注流：`div#messagecenter-submissions section figure`；gallery：`section` 内 figure）
- id：`figure` 的 `id` 属性 = `sid-<数字>`
- 缩略图：`figure b u a img[src]`（`src` 以 `//` 开头 → `https:` + src）；宽高 `data-width`/`data-height`
- 标题：`figcaption p a` 第 1 个的 text()；作者：第 2 个的 href 里 `/user/(.+)/`，显示名用 text()
- 评级：figure 的 class 含 `r-general`/`r-mature`/`r-adult`（Ceylo `Rating(submissionFigureClass:)`，见 Swift 源码）；blocked 内容（被挡 tag）在 `figure` 里有特殊结构，遇到解析不出就跳过。
### 作品详情（/view/{id}/）
- 根：`div#submission-main-content`
- 标题：`div.submission-title h2`；作者：`span.c-usernameBlockSimple a`（href 解析用户名）
- 图片：`div.submission-area img#submissionImg` 的 `data-preview-src`（预览）与 `data-fullview-src`（原图），都是 `//` 开头
- 描述：`div.submission-description-text`（含 HTML，转纯文本用 `descriptionText`，保留 HTML 用 `descriptionHtml`）
- 标签：`div.submission-tags div span.tags`，取 `data-tag-name`
- 统计：`div.submission-page-stats` 内 `div[title="Views"] div`、`div[title="Comments"] div`、`div[title="Favorites"] div` 的 text 数字
- 评级：`div[class*="c-contentRating"]` 的 class 里含 general/mature/adult
- 评论：`div.comments-list div#comments-submission div.comment_container`（作者/时间/内容，见 FASubmissionPage.swift 的 parse 部分）
- 下载（小说/高清）：`div.submission-content-inner div#submission-options a.button`，与 Ceylo `downloadNode` 一致；story 页正文也可从 `div#c-submissionContent` 取（fixture 里是 `id="c-submissionContent"` 的块）
### 画师页（/user/{name}/）
- 头像：`div#header a img` 的 src；名字：`div#site-content ... c-usernameBlock__displayName`（见 FAUserPage.swift）
- 简介：`FAUserPage.swift` 里 descriptionQuery；统计/关注按钮同理
### gallery 页
- 条目列表 + 文件夹 + 下一页 form action，见 FAUserGalleryLikePage.swift
### 小说（story）
- 详情页 `div.submission-area.submission-writing` 存在 = 文字类作品；正文在 `#c-submissionContent` 区域的 HTML；也提供下载 `.txt`（`d.furaffinity.net`）——优先页面内正文，解析不到再走下载链接。

## 测试 fixtures（已放到项目里）
`core/src/test/resources/fa-html/`（39 个真实 FA 页面 HTML，2025-12 抓取，包含：）
- `www.furaffinity.net_msg_submissions-firstpage.html`（关注流列表）
- `www.furaffinity.net_gallery_tiaamaito_.html`、`..._gallery_furrycount_.html`、`..._favorites_tiaamaito_.html`（画师作品列表）
- `www.furaffinity.net_view_49338772-nocomment.html`、`..._view_48519387-comments.html`、`..._view_65390484_story-text.html`（详情/评论/文字作品）
- `www.furaffinity.net_user_terriniss.html`（画师页）
- `www.furaffinity.net_loggedin.html`/`loggedout.html`、`..._msg_others-...` 等
单元测试直接用这些 HTML 断言解析结果（不要依赖实时网络）。

## Ceylo 参考源码（已下载）
`docs/site-research/ceylo/`（91 个 Swift 文件），重点：
- `FAKit__Sources__FAPages__FASubmissionsPage.swift`（列表解析）
- `FAKit__Sources__FAPages__FASubmissionPage.swift`（详情/评论/下载）
- `FAKit__Sources__FAPages__FASearchPage.swift`、`FASearchQuery.swift`（搜索/排序/range 参数）
- `FAKit__Sources__FAPages__FAUserPage.swift`、`FAUserGalleryLikePage.swift`
- `FAKit__Sources__FAPages__FAURLs.swift`（全部 URL）
- `FAKit__Sources__FAKit__Android__FAWebSession.swift`（他们 Android 端如何维护 WebView + UA + cookie，以及 challenge 回退——我们 v1 只做「验证→Cookie 重放」，不做 challenge 回退）
- `FAKit__Sources__FAKit__HTTPCookie+FA.swift`（cookie 概念：a/b + cf_clearance）

## 13. v1.3 真机反馈修复（2026-12-10，真实直连 + 存档交叉验证）

> 抓取环境：本地设备（常规家庭/移动网络）2026-12-09~10 对 `www.furaffinity.net`
> 直接请求，多数时段返回 200（无需 Cookie）；少部分时段被 Cloudflare 403 challenge。
> 关键结构另用 Internet Archive 存档交叉验证。新增真实页面 fixtures 见 §13.7。

### 13.1 小说列表：Browse → Readable Art → Story（用户指出的正确入口）

`GET https://www.furaffinity.net/browse/?cat=13&perpage=72&page=N`

| 实测项 | 结果 |
|---|---|
| Browse 分类参数 | `cat`：13=**Story**、14=Poetry、15=Prose（页面 select 实测）；`perpage` 可选 24/48/72 |
| 返回条目 | 72 条/页，`<figure id="sid-…" class="r-general t-text …">`，`data-tags` 含 `c_story` |
| 条目字段 | 标题/作者（`figcaption p a`）、缩略图 `//t.furaffinity.net/<sid>@200-<ts>.jpg`（`<ts>` 即上传时间戳，`createdAt=ts*1000`）、评级 class `r-*`、真实 tag（`data-tags` 去掉 `u_/c_/t_/s_/a_` 元标签） |
| 是否需登录 | **不需要**（游客 200，正文靠 document_viewer/下载，见 §13.3） |
| 翻页 | 表单内 `<input type="hidden" name="page" value="N+1">` + `<button>Next</button>`；请求越界会被钳到最后一页（实测 page=2000 → 999） |
| 多分类是否可合并 | 不行：`cat=13&cat=14` 只有最后一个生效（返回全 Poetry）；`cat[]=`/`cat=13,14` 被忽略（返回全部） |

关键词搜索（`novels(query)` 非空时）：`/search/?q=<q>&order-by=date&order-direction=desc&range=all&type-story=1&type-poetry=1&mode=extended&perpage=72`
实测 `q=dragon` 返回 72 条中 70 story + 2 poetry（过滤生效）。**q 为空时站点忽略 type/order（`#search-results.query-not-provided` + 显示 recent uploads）**，所以空查询绝不能走搜索 —— 旧实现「q=a 兜底」只保留为 browse 失败时的最后兜底。

### 13.2 发现页 HOT / NEW 依据

| 模式 | URL 依据 | 实测 |
|---|---|---|
| NEW | 无标签：`/browse/?perpage=72&page=N`（站点默认「最新上传」；id/时间戳严格递减）；带标签：`/search/?q=<tag>&order-by=date&order-direction=desc&range=all` | 2026-12-10 01:0x 抓取：首页首条 sid 67295476→67295475→67295474，缩略图时间戳递增 |
| HOT | `/search/?q=<tag 或默认 "art">&order-by=popularity&order-direction=desc&range=<1day/7days/30days/all>` | `q=dragon&order-by=popularity&range=all` 首屏是 2014-2021 的老作品（真·热度），与 `order-by=date` 完全不同；`range=1day` 时时间跨度 23 小时、顺序与最新不同 |
| TOP | 同上，`range=all` | 同上 |

**为什么无标签 HOT 用默认关键词 `art`**：FA 站点没有全站热门页（`/popular/`、`/hot/`、`/top/` 全 404，导航也没有入口）；`/search/` 在 `q` 为空时被服务端替换成 recent uploads 并**忽略 order-by**（上面 `query-not-provided` 证据），`q=*`/`q=~`/`@keywords` 均 0 结果。因此 HOT/TOP 无标签时用覆盖面最广的关键词 `art`（FA 投稿普遍带 `digital art` / `traditional art` 关键词，实测 1day 能覆盖绝大多数热度作品）来激活 popularity 排序。带标签时用用户标签，语义不变。

### 13.3 小说正文：document_viewer + 下载文档（样例 67299242 修复）

游客页 `/view/{id}/` 的 `#c-submissionContent` 是**空 div**（正文不在 HTML 里）。FA 的实际渲染方式是：
`/route/document_viewer?upload_id=<id>` 壳页 → 壳页 JS `fetch('//d.furaffinity.net/art/<user>/stories/<upload_id>/<file>.<ext>')` → 用 mammoth(DOCX)/RTFJS(RTF)/PDF.js(PDF) 渲染（TXT 同入口）。存档证据（Internet Archive `furaffinity.net/route/document_viewer*`）：
- DOCX 壳页：`<title>DOCX Viewer</title>` + `fetch('//d.furaffinity.net/art/char89/stories/1364341963.…docx?v=1488278723')`
- RTF 壳页：`<title>RTF Viewer</title>` + `fetch('//d.furaffinity.net/art/wildeandprokofiev/stories/1366667487.…rtf?v=1488278723')`
- PDF 壳页：`<title>PDF.js viewer</title>`

**本适配器正文提取链（`FuraffinitySite.fetchStoryText`）**：
1. 页面内联正文（登录态/部分投稿会直接渲染在 `#c-submissionContent` / `#submissionContent` / `div.submission-writing`）；
2. 页面里的正文 iframe(`/route/document_viewer?upload_id=…`) → 壳页 → 抽取真实文档 URL → 按扩展名解析；
3. `#submission-options` 的 Download/Document 链接（文本以 Download 开头、或 href 含 `/download/`、或指向 txt/docx/rtf/pdf）→ 按扩展名解析：
   `txt/md` 直接读（若内容是 HTML 则转纯文本）、`docx` 解 ZIP 读 `word/document.xml`、`rtf` 去控制符、**`pdf` 走内置极简 PDF 抽取**；
4. 从 `data-fullview-src`/缩略图 `@600-<upload_id>` 推 `upload_id` → 直接请求 document_viewer；
5. 简介文本兜底。
6. 正文统一 `normalizeNovelText()`：CRLF→LF、`&nbsp;`→空格、行尾空白、3+ 空行压成 2，段落之间保留空行。

**PDF 抽取（`FaParse.pdfText`，不引第三方库）**：解析 PDF 对象 → FlateDecode 解压流 → 字体对象 `/ToUnicode` CMap（含资源字典 `/Font <ref>` 间接引用）→ 扫内容流 `BT/ET` 块内 `<hex>…TJ`/`Tj` 文本 → 按基线坐标补空格/分段。真实 FA 文字作品 PDF（fixture `live-2026-story-65394772.pdf`，102KB，样例 sid 65394772）实测可提取出正文（"Redfurythings by: Vixyy Fox…"）。失败返回 ""（回退简介），不抛异常。
> 样例 67299242 无法从本机直连抓取（CF 403；Internet Archive 无快照），但按上述链路覆盖：游客可拿 `data-fullview-src`→`upload_id`→document_viewer→真实文档（txt/docx/rtf/pdf），均有对应解析；真机回归时请点开该样例确认正文与分段。

### 13.4 站点收藏（feed FAVORITES）

| 项 | 实测 |
|---|---|
| URL | 收藏列表 `GET /favorites/{username}/`（他人公开收藏匿名可看；本人收藏需登录 Cookie）；`/favorites/`（无用户名）→ 404 |
| 每页 | 48 条（`section#gallery-favorites figure`，figure 带 `data-user`/`data-fav-id`） |
| 翻页 | **不是 page 参数**（`?page=2`、`/2/` 均返回同一页）；页面里 `<form action="/favorites/{user}/{fav_id}/next">` 游标链，按 Next 步行到第 N 页（最多 5 页） |
| 用户名 | `auth.username` 为空（WebLogin 采集的 displayName 可能是「网页验证」）→ 带 Cookie 请求 `/controls/`，从移动端导航 `h2 a[href="/user/<name>/"]`、`img.loggedin_user_avatar[alt]`、页头 `/user/` 链接解析 |
| 未登录 | 返回中文引导（设置→站点账号→FurAffinity 网页验证/登录）；已登录但识别不到用户名也给明确中文提示 |
| caps | 已声明 `Capability.FAVORITES`（我的→站点收藏 才会列出 FA） |

### 13.5 标签解析错误（只拿到 u_/c_/t_/s_ 元标签）

FA 标签有两个来源：
- 列表缩略图 `img[data-tags]`：`u_<user> c_<category> t_<theme> s_<species> a_*` 元标签 + 真实标签（空格分隔），例如
  `u_weirdlyhotpepper c_story t_all s_unspecified_any male adventure isekai …`；
- 详情页 `div.submission-tags span.tags`：`<a class="tag-block" data-tag-name="digital">` + 可见 `<a href="/search/@keywords digital">digital</a>`。

修复：所有标签统一走 `FaParse.normalizeTags()` —— 实体解码、按空白/逗号拆分、过滤 `^(u|c|t|s|a)_` 元标签前缀（大小写不敏感）、保序去重、上限 40；详情优先 `data-tag-name`，其次可见 `a` 文本，容器缺失时回退 `#submissionImg/#c-submissionContent[data-tags]`。`PostDetail.item.tags` 与列表 `Item.tags` 都走同一套。

### 13.6 列表 ♡ 收藏数：FA 列表页确实不提供（证据）

- `live-2026-browse-story-p1.html` / `live-2026-search-story-q.html` / 2025 gallery / msg 关注流 fixtures：`favorites`/`Favorites`/`data-fav` 在**条目上出现 0 次**（页面里少量 "Favorites" 是侧栏/导航文案）。
- 缩略图 figure 上只有 `data-tags`、`data-width`、`data-height`；search figure 额外有 `data-weight-total/base/attrs/faplus`，实测值是**搜索相关度权重（时间戳量级，如 1796837300）**，不是收藏数。
- 页面内嵌 `<script id="js-submissionData">` 每项只有 `title/description/username/lower/avatar_mtime`，无统计。
- 收藏数只在**详情页**：`div.submission-page-stats div[title="Favorites"] div`（真实样例 #67293847：Views 22 / Favorites 0 / Comments 0），适配器已在 `post()/novel()` 解析。
→ 结论：FA 列表 `favCount/viewCount/commentCount` 保持 `null`（前端隐藏 ♡/—），不做假数据；详情页正常展示。

### 13.7 新增真实 fixtures（core/src/test/resources/fa-html/）

| 文件 | 来源 |
|---|---|
| `live-2026-browse-story-p1/p2.html` | 2026-12-10 真机直连 `/browse/?cat=13&perpage=72&page=1/2`（72 story/页） |
| `live-2026-search-story-q.html` | `q=dragon&type-story=1&type-poetry=1`（70 story+2 poetry，总数 "(1 - 72 of 21163)"） |
| `live-2026-view-story.html` | `/view/67293847/`（游客页：空 #c-submissionContent + 下载 .txt + 统计 22/0/0） |
| `live-2026-view-image.html` | `/view/67295470/`（图片详情/统计/标签） |
| `live-2026-favorites-user.html` | `/favorites/tiaamaito/`（48 条 + 游标 Next form） |
| `live-2026-controls-anon.html` | 未登录 `/controls/`（用户名校验必须返回 null） |
| `live-2026-document-viewer-docx/rtf.html` | Internet Archive 存档的 document_viewer 壳页 |
| `live-2026-story-65394772.pdf`、`live-2026-story-1796841860.txt` | 真实文字作品下载文件（PDF 抽取单测；TXT 参考） |
