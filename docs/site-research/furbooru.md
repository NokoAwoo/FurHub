# Furbooru（Philomena JSON API）recon（历史文档）

> ⚠️ 历史站点：本文件对应的 **furbooru.org（Philomena）已不再注册**。
> 2026-12 起 App 的「Furbooru」= **The Big ImageBoard（TBIB，tbib.org，Gelbooru 0.2）**，
> 见 `docs/site-research/tbib-furbooru.md`；`FurbooruSite.kt` 仅保留为历史代码，**未进 Registry**。


- 站点：https://furbooru.org ；图片 CDN：`https://furrycdn.org`（absolute URL，非相对路径）
- 数据源：Philomena 公开 JSON API v1（`/api/v1/json/*`），**匿名可用，无登录**（契约能力矩阵里 furbooru 无 LOGIN/FOLLOWING）
- 内容分级：全站只有 `safe` 与 `suggestive` 两种 rating 标签（实测 `q=explicit` / `q=questionable` total=0）；**`sfw` 参数在本环境无效果**（`sfw=0/1/省略` 返回完全相同的 total），NSFW 过滤在适配器里按 rating 标签客户端过滤。
- 限流：无 rate-limit 响应头；自限 350ms/请求、并发≤2。`per_page` 上限 **50**（>50 被静默截断为 50）。

## 1. 端点

### 1.1 搜索 / 列表
```
GET https://furbooru.org/api/v1/json/search/images?q=<query>&page=<1..>&per_page=<1..50>&sf=<sort>&sd=<asc|desc>&sfw=<0|1>
Headers: User-Agent: FurHub/1.0 (by furhub), Accept: application/json
```
返回：
```json
{"total":28438,"images":[{"id":628083,"tags":["safe","clothes","female","solo",...,"artist:comifur"],
 "aspect_ratio":"0.75","orig_size":827383,"processed":true,"width":1263,"height":1683,
 "spoilered":false,"comment_count":0,"source_url":"https://skeb.jp/@comifur/works/186",
 "created_at":"2026-12-08T13:26:17Z","duration":0.04,"format":"png","mime_type":"image/png",
 "first_seen_at":"...","duplicate_of":null,"deletion_reason":null,"thumbnails_generated":true,
 "tag_ids":[...],"upvotes":4,"animated":false,"score":3,"tag_count":31,
 "representations":{"full":"https://furrycdn.org/img/view/2026/12/8/628083.png",
   "small":".../small.png","thumb_tiny":"...","thumb_small":"...","thumb":"...",
   "medium":".../medium.png","large":".../full.png","tall":".../full.png"},
 "hidden_from_users":false,"orig_sha512_hash":"...","sha512_hash":"...","uploader_id":null,
 "view_url":"https://furrycdn.org/img/view/...__safe_artist-colon-comifur_....png",
 "hides":0,"wilson_score":0.311,"description":"","size":827383,"updated_at":"...",
 "uploader":null,"downvotes":0,"faves":4,"name":null}],
 "interactions":[]}
```
- `tags` 是**字符串数组**，含 rating 标签（`safe`/`suggestive`）、命名空间标签（`artist:comifur`、`character:xxx`、`species:wolf` 之类）和普通 tag。
- 排序 `sf`：`created_at`（最新/最旧）、`score`（最高赞）、`wilson_score`（热度，**HOT**）、`faves`、`comment_count`、`relevance`；`sd=asc|desc`。
- **搜索语法（本环境实测限制）**：
  - 普通单词/通配：`q=wolf` 可用；`q=wolf*` 前缀通配可用（total 变化）。
  - 时间范围（单过滤器）可用：`q=created_at.gte:2026-12-02`（+ sorting）→ 200、total 1572；`created_at.gt/gte/lt/lte` 均支持 RFC3339。
  - **多个 term 混排在本环境基本不可用**：`q=wolf created_at.gte:2026-12-02` → total 0；`q=wolf solo` → total 0；两个日期过滤器 → 400 `{"error":"expected a RFC3339 datetime fragment, like \`2019-01-01', or relative date, like \`3 days ago', starting at: ..."}`。
  - 结论：适配器对**无 tag 的 feed** 用单日期过滤器；**带 tag 的 feed** 只发 tag 查询（period 退化为全时段排序）；**搜索**如果多词查询返回 0，降级取第一个词重试一次（真实 Philomena 支持 AND，这是保底）。
- 分页：`total` 为全站命中数；`page` 超界返回 `{"total":N,"images":[],"interactions":[]}`；`hasMore = page*per_page < total`。
- `sfw` 实测无效；NSFW 过滤用 tag（`safe`/`suggestive`）。

### 1.2 作品详情
```
GET https://furbooru.org/api/v1/json/images/{id}
```
返回 `{"image":{...同上 image 对象...},"interactions":[]}`。
- **详情里不含 comments**（`image.comments == undefined`）；评论要单独查。
- 404 → `{"error":"Not found"}`。
- 站点页面 URL：`https://furbooru.org/images/{id}`。

### 1.3 评论
```
GET https://furbooru.org/api/v1/json/search/comments?q=image_id:{id}&per_page=<..>&page=<..>
```
```json
{"total":33,"comments":[{"id":14088,"author":"Anonymous #3696","body":"...","updated_at":"...",
 "avatar":"/images/no_avatar.svg","created_at":"2021-08-09T23:02:09Z","user_id":null,
 "image_id":1243,"edit_reason":null,"edited_at":null}]}
```
- 默认按 created_at **desc**（新→旧）；`&sf=created_at&sd=asc` 实测不生效（仍 desc），适配器自己排序成升序给 UI。
- `avatar` 是站内相对路径（`/images/no_avatar.svg`）→ `/img` 代理时要拼 `https://furbooru.org`。
- `GET /api/v1/json/images/{id}/comments` → 404，不存在。

### 1.4 标签
```
GET https://furbooru.org/api/v1/json/search/tags?q=<q>*&per_page=10   # 联想（必须自己加 * 前缀通配）
GET https://furbooru.org/api/v1/json/tags/{slug}                       # 单个 tag
```
```json
{"total":1,"tags":[{"id":146,"name":"wolf","description":"Scientific name *Canis lupus*",
 "category":"species","aliases":["species-colon-wolf","wolves"],"namespace":null,"slug":"wolf",
 "images":46661,"name_in_namespace":"wolf","dnp_entries":[],"aliased_tag":null,
 "implied_by_tags":["winged+wolf","coywolf",...],"implied_tags":[],"short_description":"",
 "spoiler_image_uri":null}]}
```
- 联想实测：`q=wo*` → total 337；`q=wo` → 0；**必须追加 `*`**；`q=*` 返回热门 tag 列表（可作空查询兜底）。
- slug 规则：命名空间 tag `artist:comifur` → slug `artist-colon-comifur`（`:`→`-colon-`，空格→`+` 或 `-`）；单 tag 查询用 slug。
- tag 的 `images` = 作品数，可用于 TagSuggestion.count / ArtistProfile stats。

### 1.5 画师页
```
GET /api/v1/json/search/images?q=artist:<name>&per_page=..&page=..   # 作品流（实测 total=336）
GET /api/v1/json/tags/artist-colon-<name>                            # 简介 description + images 计数
```
- 实测 `q=artist:comifur` 正常返回该作者作品；`q=uploader:comifur` → 0（uploader 不是可搜 tag）。
- bio 用 tag.description（可能为空字符串）；stats 用 `{作品数: tags.images}`。
- `GET /api/v1/json/users/{id}` → **404**（本环境未开放该端点），不能用 uploader 资料页。

### 1.6 无登录 / 无小说
- 无 auth 体系（匿名只读），契约 `loginModes=[]` 正确。
- 无小说/文本作品端点（Philomena 是图片站），NOVEL 能力不声明。

## 2. 站点能力映射

| 能力 | 实现 |
|---|---|
| SEARCH | `/search/images?q=<q>&sf=relevance`；多词 0 结果时降级首词；`nsfw=false` 客户端过滤非 safe |
| HOT | `sf=wilson_score&sd=desc`；无 tag 时加 `q=created_at.gte:<period起点>` |
| NEW | `sf=created_at&sd=desc`；无 tag 时加日期过滤器 |
| TOP | `sf=score&sd=desc`；同上 |
| ARTIST | `q=artist:<name>` + `/tags/artist-colon-<slug>` 取 bio/计数 |
| TAGS | `/search/tags?q=<q>*&per_page=10` |
| NOVEL | 不支持 |
| 登录 | 无 |

period 语义：DAY=1 天、WEEK=7 天、MONTH=30 天、ALL=不加过滤器。**注意：只有无 tag 的 feed 能叠加日期过滤器**（本环境限制）。

## 3. 错误码 / 坑

| 现象 | 原因 |
|---|---|
| 404 `{"error":"Not found"}` | 资源不存在（含 `/users/{id}`、`/images/{id}/comments`） |
| 400 `{"error":"Expected a term."}` | q 语法错误（如空括号） |
| 200 `{"total":0,"images":[]}` | 无结果（多词混排的假阴性见上） |
| 400 RFC3339 datetime | 两个日期过滤器混用 |
| `per_page>50` | 静默截断为 50 |
| `sfw` 参数 | 无效果，别依赖 |

其他坑：
- `representations` 是绝对 URL（furrycdn.org），但代码仍兼容以 `/` 开头的相对路径（拼 https://furbooru.org）。
- 图片 CDN 需要 Referer/UA 吗？实测直接 GET `furrycdn.org/img/...` 200（App 代理默认带 UA 即可，无 Referer 需求）。
- `uploader` 是字符串名、`uploader_id` 数字（可能 null）；不要当对象解析。
- 详情 `interactions=[]` 匿名恒为空（登录用户 vote 状态），忽略。
- `duration` 对静态图是奇怪的 0.04（站方元数据），仅 `animated==true`/`format==webm|mp4|gif` 时用。

## 4. fixtures

- `furbooru-search.json`（q=wolf 列表响应）
- `furbooru-detail.json`（`{image,interactions}`）
- `furbooru-comments.json`（`{total,comments}`）
- `furbooru-tags.json`（tag 联想响应）、`furbooru-tag-wolf.json`（单 tag）

## 5. 站内互动（v1.2）

Furbooru 匿名只读、无登录体系 → 不支持站内收藏/投票：`actionState()` 恒为 null（前端隐藏按钮），仅本地收藏可用。
