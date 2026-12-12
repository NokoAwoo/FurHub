# Pixiv web ajax API recon（2026-12 实测，匿名）

- 站点：https://www.pixiv.net （ajax：`/ajax/*`）；图片：`https://i.pximg.net`
- 匿名可用（SFW），需要：
  - `User-Agent`：正常浏览器 UA（移动或桌面均可）
  - `Referer: https://www.pixiv.net/`
  - `Accept: application/json`
  - `Accept-Language: zh-CN,zh;q=0.9,ja;q=0.7`
- **图片必须带 Referer**：直接 GET i.pximg.net 无 Referer 失败（连接被断），带 `Referer: https://www.pixiv.net/` → 200 image/jpeg。App 侧靠 `Site.imageReferer`（stub 已配 `https://www.pixiv.net/`）。
- 登录：cookie `PHPSESSID=...`（用户在浏览器登录后粘贴）。**无 cookie 时**：搜索/详情/多页/用户/小说（SFW）全部可用；关注流、R18 不可用；评论相关接口……见下。
- 内容分级：匿名搜索/详情只返回 `xRestrict=0`（全年龄）；`mode=r18` 匿名也返回同一批 SFW 数据（本环境 mock 忽略 mode，真实站点不登录只回 SFW）。`requiresAuthForNsfw=true`。
- 限流：无 rate-limit 响应头；自限 350ms/请求、并发≤2。

## 1. 端点

### 1.1 作品搜索
```
GET https://www.pixiv.net/ajax/search/artworks/{urlencoded word}?word=<word>&p=<page>&mode=all&order=<date_d|date|popular_d>&type=all&lang=zh
```
- **路径里的 word 必须存在**；`word=` 空 → 400 `{"error":true,"message":"不正确的请求。","body":[]}`。
- 返回：
```json
{"error":false,"message":"","body":{
  "illustManga":{"data":[ ...36 items... ],"total":1014821,"lastPage":10,
                  "bookmarkRanges":[{"min":null,"max":null},{"min":10000,"max":null}, ...]},
  "suggestChips":[{"id":"sort-by-popular","label":"按热门度排序","score":0.9,"url":"...","isPremiumFeature":true}, ...],
  "popular":{"recent":[ ...5 items... ],"permanent":[ ...6 items... ]},
  "relatedTags":["貓","ネコ","ねこ","Cat", ...],
  "tagTranslation":{"貓":{"zh":"cat"},"ネコ":{"zh":"猫"}, ...},
  "zoneConfig":{},"extraData":{}}}
```
- 搜索项字段：`id, title, illustType(0=illust,1=manga,2=novel?), xRestrict, restrict, sl,
  url(square250缩略图), description(空), tags(字符串数组), userId, userName, pixivId,
  width, height, pageCount, isBookmarkable, bookmarkData, alt, titleCaptionTranslation,
  createDate(+09:00), updateDate, isUnlisted, isMasked, aiType, visibilityScope,
  profileImageUrl(头像), isOriginal, is_howto`
  - 搜索项**没有**点赞/收藏/浏览数（`bookmarkData` 匿名恒 null），详情接口里才有。
- 排序 `order`：
  - `date_d` = 最新（**NEW / 默认**）；`date` = 最旧（实测 id 139… 完全不同的老作品）
  - `popular_d` / `popular_male_d` / `popular_female_d` = 热门，但 **anonymous 会退化回 date_d**（实测返回同一批 id；响应 `suggestChips` 标注「按热门度排序」`isPremiumFeature:true`）。→ HOT/TOP 仍传 popular_d，真实登录后生效，失败时数据仍是新的，可接受。
- 分页：`p` 从 1 开始；mock 每页恒 36 条，`lastPage=10`（p>lastPage 仍返回数据，勿据此判空）。`hasMore` 用 `p < lastPage` 且 items 非空。
- 多词搜索可用：`word=wolf solo` → total 82（按 AND 处理）；日文/中文/`100%` 均可。
- `relatedTags`（字符串数组）+ `tagTranslation` 是**标签联想的唯一可用来源**（见 1.6）。

### 1.2 作品详情
```
GET https://www.pixiv.net/ajax/illust/{id}?lang=zh
```
```json
{"error":false,"message":"","body":{
 "illustId":"153013166","illustTitle":"...","illustComment":"...","id":"...","title":"...",
 "description":"...","illustType":0,"createDate":"2026-12-08T19:22:00+00:00","uploadDate":"...",
 "restrict":0,"xRestrict":0,"sl":2,
 "urls":{"mini":"...","thumb":"...","small":"...","regular":"...","original":".../_p0.jpg"},
 "tags":{"authorId":"...","isLocked":false,"writable":false,
         "tags":[{"tag":"Fox","locked":true,"deletable":false,"userId":"...","userName":"..."}]},
 "alt":"...","userId":"88854453","userName":"Belphagore","userAccount":"user_hygj4857",
 "userIllusts":{"135266442":null,...},"likeData":false,
 "width":864,"height":1152,"pageCount":10,"bookmarkCount":0,"likeCount":0,"commentCount":0,
 "responseCount":0,"viewCount":8,"bookStyle":0,"isHowto":false,"isOriginal":true,
 "imageResponseOutData":[],"imageResponseData":[],"imageResponseCount":0,
 "seriesNavData":null,"isBookmarkable":true,"bookmarkData":null,"aiType":2,
 "isUnlisted":false,"commentOff":false, ...}}
```
- 404 → `{"error":true,"message":"","body":[]}`（HTTP 404）。
- `tags` 在**详情/小说里是对象**（`body.tags.tags[].tag`），在**搜索结果里是字符串数组**，解析要分开。
- `description` 是已 HTML 转义文本（`&#44;` → 逗号、`&quot;` → 引号），做一次 HTML entity 解码；`illustComment` 与 description 基本同源。
- 统计：`viewCount / likeCount / bookmarkCount / commentCount / responseCount`。
- 多页作品：`pageCount>1`，每页图走 1.3。

### 1.3 多页图片
```
GET https://www.pixiv.net/ajax/illust/{id}/pages?lang=zh
```
```json
{"error":false,"message":"","body":[
 {"urls":{"thumb_mini":"https://i.pximg.net/c/128x128/..._p0_square1200.jpg",
          "small":"..._p0_master1200.jpg","regular":"..._p0_master1200.jpg",
          "original":"https://i.pximg.net/img-original/img/2026/12/09/04/22/52/153013166_p0.jpg"},
  "width":864,"height":1152}, ... 共 pageCount 项 ...]}
```
- 兼容：单页作品也返回长度 1 的数组。
- 原始图 URL 里 `_p{n}` 与数组下标一致。

### 1.4 排行榜 / 发现流（匿名不可用，已确认）
尝试并失败：
- `GET /ajax/illust/ranking?mode=day&page=1` → **404** `{"error":true,"message":"无法找到您所请求的页面","body":[]}`（带 date/不带 date 都 404）
- `GET /ajax/top/illust?mode=day&lang=zh` → **400** `{"error":true,"message":"不正确的请求。","body":[]}`（manga/novel/各种参数组合均 400）
- `GET /ranking.php?mode=daily&content=illust&format=json&p=1` → 200 但返回 **HTML 外壳**（17KB，无可解析数据、无 `__INITIAL_STATE__`），不可用
- `/ajax/ranking/*`、`/ajax/discover/*`、`/ajax/recommend/*` → 404

→ **HOT/TOP/NEW 的降级方案**：搜索接口 + 默认种子词。适配器定义 `DEFAULT_DISCOVER_WORD = "ケモノ"`
（兽圈站点/Pixiv 的兽人标签；匿名发现流 + 兽圈过滤优化，见 §6）：
- HOT：`search?word=furry&order=popular_d`（匿名退化为最新；登录后为热门）
- NEW：`search?word=furry&order=date_d`（+ 客户端按 createDate 过滤 period）
- TOP：`search?word=furry&order=popular_d`（同上）；period=all 时全时段
- 有 tag 参数时：`word=<tag>`（用户点击的 tag 直接作为搜索词），排序同上。
- period：pixiv 搜索无日期参数 → **客户端按 createDate 过滤**；过滤后条数变少时 hasMore 仍按 lastPage 保守判断（宁可多翻一页）。文档中标注该近似。

### 1.5 用户 / 画师页
```
GET /ajax/user/{uid}?full=1&lang=zh
GET /ajax/user/{uid}/profile/top?lang=zh
GET /ajax/user/{uid}/profile/all?lang=zh
GET /ajax/user/{uid}/profile/illusts?type=illust&offset=0&limit=24&lang=zh   # 本环境 400，勿用
```
- `/ajax/user/{uid}?full=1` → `{body:{userId, name, pixivId, image(50px头像), imageBig, premium,
  isFollowed, isMypixiv, isBlocking, background, following, mypixivCount, followedBack,
  comment(=bio 简介文本), commentHtml, webpage, social, region, age, birthDay, gender, job,
  workspace, official, group, ...}}`
  - 匿名 `partial:0` 但 `comment` bio 可读；`following=4` 是 TA 关注的人数。
  - 头像/背景都是 i.pximg.net。
- `/profile/top` → `{body:{illusts:{<id>:<搜索项同构对象>}, manga:{}, novels:{}, collections:[],
  requestPostWorks:[], requestPlans:[], zoneConfig:{}, extraData:{}}}` —— 实测最多 24 部 illusts（首页作品墙）。
- `/profile/all` → `{body:{illusts:{"<id>":null,...}, manga:[...], novels:[], mangaSeries:[], novelSeries:[],
  collections:[], bookmarkCount:{public:{illust:N,...},private:{...}}, ...}}` —— 全部作品 id 列表（可统计总数）。
- **`/profile/illusts` 在本环境恒 400**（未实现/需登录）；画师页分页方案：
  - page 1：`/profile/top` 的 illusts+manga（最多 ~24 个完整对象）
  - page>1：`/profile/all` 取 id 列表切片 → 逐个 `/ajax/illust/{id}` 补详情（受并发≤2 + 350ms 限流，page>1 会慢，limit 建议 ≤24；代码里对 slice 长度做上限）
- 画师页 URL：`https://www.pixiv.net/users/{uid}`。

### 1.6 标签联想
- `/ajax/search/autocomplete*`、`/ajax/search/autocompleteV2` → **404**（本环境不存在）。
- 降级：调用一次搜索（`word=<q>`），取 `body.relatedTags`（字符串数组）+ `body.tagTranslation[tag].zh` 作为联想结果；count 用 `popular` 无法给出 → 只返回 name（TagSuggestion.count=null）。缓存 TTL 180s 避免每次输入都打搜索。

### 1.7 评论（本环境不可用）
- `/ajax/illust/{id}/comments?limit=10&lang=zh` → 404；带 `offset` 也 404。`/ajax/novel/{id}/comments` 同样不存在。
- 详情里只有 `commentCount`。→ `PostDetail.comments` 返回空列表（真实站点需登录 cookie + 正式评论接口，v1 标注为已知限制）。**测试时断言 comments 为空**。

### 1.8 关注流（需 cookie）
```
GET https://www.pixiv.net/ajax/follow_latest/illust?p=1&lang=zh
Cookie: PHPSESSID=...
```
- 无 cookie → **400** `{"error":true,"message":"不正确的请求。","body":[]}`
- 假 cookie → **401** `{"error":true,"message":"出现了未知错误","body":[]}`
- 真 cookie 预期返回 `{error:false, body:{illusts:[...], page:{...}}}`（本环境无凭据，未验证实际字段；适配器按 `body.illusts`/`body.page` 防御解析，字段与搜索项同构）。
- `validate(auth)` 用它做校验：带 cookie 请求一次，200→有效，401/400→无效（也兼容异常→false）。
- 登录方式：Cookie（PHPSESSID）。

### 1.9 小说
```
GET /ajax/search/novels/{word}?word=<word>&p=<page>&mode=all&order=date_d&lang=zh
GET /ajax/novel/{id}?lang=zh
```
- 搜索返回 `{error:false, body:{novel:{data:[...],total,lastPage,bookmarkRanges}, popular, relatedTags, tagTranslation,...}}`
- 小说搜索项字段：`id, title, genre, xRestrict, restrict, url(封面 CDN 大图), tags(字符串数组),
  userId, userName, pixivId, profileImageUrl, textCount, wordCount, readingTime, useWordCount,
  description, isBookmarkable, bookmarkData, bookmarkCount, isOriginal, marker,
  titleCaptionTranslation, createDate, updateDate, isMasked, aiType,
  seriesId, seriesTitle, seriesContentOrder, isUnlisted, visibilityScope, language`
- 小说详情 `body` 关键字段：`{id, title, content(纯文本，含 \n，**全文**), coverUrl,
  tags(对象，同 illust 详情), createDate, uploadDate, userId, userName, xRestrict, restrict,
  pageCount, viewCount, likeCount, bookmarkCount, commentCount, wordCount, textCount?,
  description(HTML 转义), seriesNavData(独立作品为 null), language, genre, isBungei,
  userNovels, ...}` —— 实测 `content` 长度 ≈ 搜索项 `textCount`（全文，可匿名读 SFW）。
- `content` 是原文纯文本（\n 换行）；适配器统一规整成段落间 `\n\n`。
- `seriesNavData` 结构（有系列时）：`{seriesId, seriesTitle, isWatched, isNotifying, seriesType,
  prev:{id,title,no}, next:{id,title,no}, ...}` → 只能拿到相邻章节，不足以列全部 chapters；v1 把 `chapters` 留空，系列信息放 `tags` 之外不展示。
- 小说 URL：`https://www.pixiv.net/novel/show.php?id={id}`；封面来自 `coverUrl`（i.pximg 需 Referer）。
- 小说列表 feed：`/api/novels` 没有 tag 时会用到 `word`：适配器用 `DEFAULT_DISCOVER_WORD`（furry），有 q 用 q。

## 2. 站点能力映射

| 能力 | 实现 |
|---|---|
| SEARCH | `/ajax/search/artworks/{q}`，order=RELEVANCE→popular_d?（无 relevance；用 date_d 保底）NEW→date_d，POPULAR→popular_d |
| HOT | 搜索 `word=furry` / tag，`order=popular_d`（匿名≈最新，登录后为热门） |
| NEW | 搜索 `order=date_d` + 客户端按 createDate 过滤 period |
| TOP | 搜索 `order=popular_d`（登录后生效）+ period=all |
| ARTIST | `/ajax/user/{uid}?full=1`（bio）+ `/profile/top` 首页 + `/profile/all` 分页补详情 |
| NOVEL | `/ajax/search/novels/*` + `/ajax/novel/{id}` |
| TAGS | relatedTags 降级 |
| FOLLOWING | `/ajax/follow_latest/illust`（需 PHPSESSID） |
| 登录 | LOGIN_COOKIE（PHPSESSID） |

**artist 参数**：`ArtistProfile.author.name` 展示用 name，`author.id` 存 uid（字符串）；App 的 `/api/artist?site=pixiv&name=` 传进来的可能是 uid，也可能是用户名。适配器约定：**纯数字 → 当 uid 直接取**；非数字 → 先走一次搜索 `word=<name>` 找同 user 的 uid（取第一个作者），找不到返回结构化错误。文档里注明前端应优先传 uid。

## 3. rating 映射

| 字段 | 映射 |
|---|---|
| `xRestrict==0 && sl<=2` | safe |
| `xRestrict==0 && sl>2` | questionable |
| `xRestrict==1` | explicit |
| `xRestrict==2` | explicit（R-18G） |

（匿名下实测仅能看到 0/2；`mode=r18` 匿名无效。）

## 4. 错误码 / 坑

| 现象 | 原因 |
|---|---|
| 400 `{"error":true,"message":"不正确的请求。","body":[]}` | 缺 word / 关注流未登录 / 未实现端点参数不对 |
| 401 `{"error":true,"message":"出现了未知错误","body":[]}` | cookie 无效（关注流） |
| 404 `{"error":true,"message":"无法找到您所请求的页面","body":[]}` | 端点不存在（ranking/autocomplete/comments） |
| 200 `{"error":true,...}` | 业务错误也要判断 `error` 字段（不仅是 HTTP 状态） |
| 图片 403/连接断 | 缺 Referer |

其他坑：
- mock 忽略 `mode`/`type`/`sfw` 参数（total 不变），但真实站点不是；参数照发。
- `illustType`：0=插画，1=漫画（都可多页），2/小说走小说接口。
- 详情 tags 是对象；搜索/排行 item tags 是数组。
- 时间：搜索项 `createDate` 带 `+09:00`，详情 `createDate` 带 `+00:00`，都是 RFC3339，`Instant.parse` 可解析。
- 描述含 HTML entity（`&#44;`, `&quot;`, `&amp;`），需解码。
- `lastPage` 在 mock 恒 10、每页恒 36 条；不要把 lastPage 当权威总页数（真实站点会变）。
- 匿名 R18 拿不到；cookie 失效时关注流 401，适配器要给出「Cookie 已过期」中文提示。

## 6. 兽圈过滤（isGeneral = true，配合 SiteEnv.furryOnly）

Pixiv 本身是通用站点，`PixivSite.isGeneral = true`。默认 `SiteEnv.furryOnly = true` 时：
- 发现流无 tag：种子词 `ケモノ`；
- `search()` / `feed(tag)` 实际查询词 = `"<查询词> ケモノ"`（pixiv 空格 = AND），已含 `ケモノ` 或 `獣人` 时不重复追加；
- 关闭开关（`SiteEnv.furryOnly=false`）时按用户原始查询，种子词仍是 `ケモノ`。
- 实测：`wolf ケモノ` → total 3075，首页 36/36 条 tags 均含兽圈标签；种子词 `ケモノ` → total 400230。
- 后端 AppCore 还有一层统一的 `looksFurry` 后置过滤（按 tags），查询侧追加是质量优化，两层配合。

## 5. fixtures

- `pixiv-search.json`（fox 搜索，36 项，含 popular/relatedTags/tagTranslation）
- `pixiv-detail.json`（多页作品详情 body）
- `pixiv-pages.json`（10 页图）
- `pixiv-user.json`（?full=1，含 comment bio）、`pixiv-user-top.json`、`pixiv-user-all.json`
- `pixiv-novel-search.json`、`pixiv-novel-detail.json`
- `pixiv-follow-error.json`（未登录关注流错误）

## 7. v1.2 关注流分数 / 作者头像 / 站内互动结论

### 7.1 搜索/关注流 item 本身没有点赞/收藏数
对照开源前端 PixivFE 的字段定义（core/artwork.go `ArtworkItem`）与实测响应：
- 搜索 / `/ajax/follow_latest/illust` 的 item：`id, title, illustType, xRestrict, sl, url, description, tags, userId, userName, pixivId, width, height, pageCount, bookmarkData, createDate, profileImageUrl, ...` —— **不含** `bookmarkCount / likeCount / viewCount / commentCount`。
- 只有作品详情 `/ajax/illust/{id}` 才有 `bookmarkCount / likeCount / commentCount / viewCount`。
- 适配器处理：
  1) `parseWorkItem` 兼容 camelCase / snake_case / `bookmarkData.count` 三种写法（有就填，没有保持 null，不填 0）；
  2) 用一次批量接口 `GET /touch/ajax/illust/details/many?illust_ids[]=..` 尝试补齐（TTL 60s）；mock 实测该接口无计数字段，首次探测失败后进程内不再重复请求（避免每页浪费一次请求）；
  3) 搜索卡片计数因此可能为 null → 前端显示「—」（符合 v1.2 前端约定）。详情页计数完整。
- 关注流 URL 已加 `mode=all|safe`（`/ajax/follow_latest/illust?mode=..&p=..`）。

### 7.2 作者头像
- 搜索 / 关注流 item 的 `profileImageUrl` 已填 `author.avatar`（i.pximg，图片代理带 Referer）。
- 详情接口一般不带作者头像 → `post()` 里额外请求 `/ajax/user/{uid}?full=1` 取 `imageBig/image` 补 `author.avatar`（TTL 300s，同一作者只请求一次；实测成功）。

### 7.3 站内互动（收藏/点赞）结论：~~不启用~~（已由 §8.5 v3 重做，保留本段作为历史记录）
对照 PixivFE `server/routes/actions.go`（当前 pixiv web ajax 的真实端点）：
- 收藏：`POST https://www.pixiv.net/ajax/illusts/bookmarks/add`，JSON body `{illust_id, restrict, comment, tags}`；
- 取消收藏：`POST https://www.pixiv.net/ajax/illusts/bookmarks/delete`，form `bookmark_id=..`；
- 点赞：`POST https://www.pixiv.net/ajax/illusts/like`，JSON `{illust_id}`；
- 三者都需要 `PHPSESSID` + **CSRF token**（`ccsrf_token`，请求头），且需要真实登录态才能验证；本环境无法验证成功路径，按约定**不启用**（`actionState` 返回 null，前端隐藏互动按钮，仅保留本地收藏），避免瞎猜请求造成账号异常。
- 用户粘贴的 cookie 只要求 PHPSESSID 时无法提供 ccsrf_token，因此 v1.2 不做 Pixiv 站内互动写入。
- **v3（2026-12）已推翻该结论**：CSRF token 可从作品页 HTML / Cookie 取得，收藏/点赞写入已实现，详见 §8.5。

---

## 8. v2.4 / v3 修复（2026-12 真机反馈复核）

### 8.1 列表 ♡ 收藏数缺失（root cause + 补齐策略）

复核了真实响应（匿名 + 有 Cookie 两种），结论：**列表类接口本身都不返回计数**：

| 端点 | item 结构 | 是否含 `bookmarkCount/likeCount/viewCount/commentCount` |
|---|---|---|
| `/ajax/search/artworks/<word>` | `ArtworkItem`（camelCase） | ❌（只有 `bookmarkData`，登录时表示「自己是否收藏」） |
| `/ajax/follow_latest/illust` → `body.thumbnails.illust` | 同上 | ❌ |
| `/ajax/user/<uid>/illusts/bookmarks` → `body.works` | 同上 | ❌ |
| `/ajax/user/<uid>/profile/top` | 同上 | ❌ |
| `/touch/ajax/illust/details/many` → `body.illust_details` | snake_case 精简详情 | ❌（实测无 bookmark_count/like_count/view_count；`comment` 是作品说明文字） |
| `/ajax/illust/<id>?lang=zh`（详情） | `Illust` | ✅ `bookmarkCount`(♡) / `likeCount`(赞) / `commentCount` / `viewCount` |

因此补齐策略：对每页**最前面、缺计数的**最多 12 条 item 并发请求详情（`enrichCounts`，Http TTL 300s，
与详情页 `post()` 同 URL 命中同一份缓存，翻页/回看不重复请求），失败单条保持 `null`（前端显示 —）。
字段映射：`Item.favCount = bookmarkCount`、`Item.score = likeCount`、`commentCount/viewCount` 同名。
所以「列表 ♡ 数 = 详情页收藏数 = actionState.favoriteCount」三者同源一致。
代价：列表页首次加载 +最多 12 个并发请求（已缓存 5 分钟），只补前 12 条（卡片一屏/首屏足够）。

### 8.2 作者头像（列表/详情）

- 搜索 / 关注流 / 收藏列表 item 自带 `profileImageUrl`（实测匿名非空，`https://i.pximg.net/user-profile/...`）
  → `Author.avatar = img("pixiv", profileImageUrl)`，图片代理已带 Referer。
- 榜单批量详情 `/touch/ajax/illust/details/many` **没有头像字段**（只有 `author_details.user_name/user_account`）
  → 该路径头像为 null，前端 `AvatarFallback` 渐变字母兜底（符合契约）。
- 详情页：`/ajax/illust/<id>` 也不带头像 → `post()` 用 `/ajax/user/<uid>?full=1` 的 `imageBig/image` 补
  （TTL 300s，同一作者只请求一次）。
- 画师页：`/ajax/user/<uid>?full=1` 的 `imageBig/image` 直接用。

### 8.3 HOT/TOP 复核：排行榜在兽圈过滤下不可用 → 换「标签搜索 + 热门排序」

实测（2026-12-10，匿名）：

| 数据 | 结果 |
|---|---|
| `/touch/ajax/ranking/illust?mode=daily&type=illust&page=N` | ✅ 真实接口，18 条/页，最多 28 页，只返回 `{illustId, rank}` |
| 榜单是否支持 tag/word 参数 | ❌ 参数被忽略，是全站榜 |
| daily 榜前 8 页（143 条）中兽圈标签作品 | **3 条（2.1%）** |
| weekly 榜前 8 页（140 条）中兽圈标签作品 | **2 条（1.4%）** |
| 榜单批量详情是否有计数/头像 | ❌ 均无 |
| `/ajax/search/artworks/ケモノ?order=popular_d` | ✅ 200，36 条/页，`body.popular.{recent,permanent}` 是该标签的真·热门作品 |
| 匿名 `order=popular_d` | ⚠️ 被 pixiv 退化成 `date_d`（**实测与 `date_d` 返回同一批 id/首条 153052064**，仅登录后才是真热门排序） |

结论：App 默认开启「只显示兽人内容」（`SiteEnv.furryOnly=true`）时，从全站榜里过滤兽圈作品每页只剩 ~1 条
（「热门只有 1 张」的根因）。**HOT/TOP 主路径改为**：

```
GET /ajax/search/artworks/{ケモノ 或 tag ケモノ}?word=...&p=<page>&mode=<all|safe>&order=popular_d&type=all&lang=zh
```
- 服务端按 `ケモノ` AND 过滤（配合 App 的 furryOnly 开关，关闭时用原始 tag），每页 36 条 ≥ 30；
- page=1 时把响应 `body.popular.recent/permanent`（该标签的真·热门作品，匿名也返回）提到最前；
- 搜索失败/为空 → 退回全站榜 + 标签后置过滤（量少但不会整块空白）；
- 匿名无法拿到「兽圈热门」排序（pixiv 匿名限制），此时 popular_d≈date_d，已记录为已知限制；登录/高级会员后为真热门。

### 8.4 关注流（公开 + 悄悄关注）与收藏流

- `GET /ajax/follow_latest/illust?mode=<all|safe>&p=<n>`：真实作品数组在 **`body.thumbnails.illust`**
  （旧实现解析 `body.illusts` → 永远为空，root cause）。`body.page.{ids,isLastPage}` 用于 hasMore。
  - 公开关注 / 悄悄关注（非公開フォロー）：pixiv 的悄悄关注只隐藏「你关注了谁」，不影响新作流；
    该接口没有 rest/type 区分参数 → 一次拿到全部，无需分两次。主数据源失败/为空时的兜底聚合：
    `/ajax/user/<uid>/following?rest=show`（公开）+ `?rest=hide`（悄悄）全量合并 → 各画师 `/profile/top`
    → 按发布时间倒序分页（`followingFallback`）。
  - uid 来源：`/ajax/user/self?lang=zh`（cookie 有效时 `userData.id`；无效时 `userData=null`）。
- 收藏流：`/ajax/user/<uid>/illusts/bookmarks?tag=&offset=&limit=&rest=<show|hide>`；
  `rest=show` 公开收藏、`rest=hide` 悄悄收藏，两者**不区分全部合并**；works 项 `bookmarkData.id` 单调递增
  → 按它倒序 = 「最新收藏优先」，跨两个流合并后按 page/limit 切片。未登录返回明确中文引导。

### 8.5 站内互动（收藏 / 点赞）：v3 启用（需 Cookie，防御式）

2026-12 复核真实 pixiv web 前端（发布中的 Next.js/touch bundle）+ PixivFE：
- 写接口需要 `PHPSESSID` + 请求头 **`x-csrf-token`**（pixiv 前端 `internalFetch` 对 POST 统一加该头）。
- 端点：
  - 收藏 `POST /ajax/illusts/bookmarks/add`，JSON `{illust_id, restrict:0, comment:"", tags:[]}` → `{last_bookmark_id}`；
  - 取消收藏 `POST /ajax/illusts/bookmarks/delete`，form `bookmark_id=<详情 bookmarkData.id>`；
  - 点赞 `POST /ajax/illusts/like`，JSON `{illust_id}`；
  - **取消赞不支持**（pixiv 官方：每件作品每天只能赞一次、不能删除误点的赞）→ 返回明确中文错误。
- CSRF token 获取（按优先级，`parseCsrfToken`）：① `auth.extra["csrf_token"]`（高级用户可显式提供）；
  ② Cookie 里自带 `ccsrf_token`/`csrf_token`；③ 作品页 HTML：touch 版 `<meta id="init-config">` 的
  `pixiv.context.postKey` / 桌面版 `__NEXT_DATA__` 的 `api.token`；会话级缓存 30 分钟。
- 状态读取：`GET /ajax/illust/<id>` 的 `likeData`（已赞）/`bookmarkData`（已收藏）/计数；
  App UI 约定 canLike 站点的已赞状态映射在 `ActionState.faved`，`likeCount=likeCount`、`favoriteCount=bookmarkCount`。
- 未登录：按钮常显但点按给「请先登录 Pixiv」中文提示；写失败区分 Cookie 失效 / CSRF 失效 / 限流。
- **真机待验证点**（本环境无 Pixiv 账号 Cookie，成功路径无法联调）：收藏/取消收藏/点赞能否成功、
  CSRF token 从作品页 HTML 的解析是否命中当前线上结构、429 频率。
