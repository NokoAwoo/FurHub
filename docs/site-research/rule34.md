# Rule 34（rule34.xxx）recon（2026-12 实测）

- 站点：https://rule34.xxx ；API 主机：**https://api.rule34.xxx**（Gelbooru 风格 dapi）
- **必须带 user_id + api_key**：匿名 dapi 已被 CAPTCHA 关停（旧 `rule34.xxx/index.php?page=dapi` → 403 CAPTCHA HTML）。
  未带/带错凭据时 `api.rule34.xxx` 返回 **HTTP 200 + JSON 字符串**：
  `"Missing authentication. Go to api.rule34.xxx for more information"`（不是错误码，必须靠 body 判断）。
- 适配器写入范围：`core/src/main/kotlin/com/furhub/sites/Rule34Site.kt`
- 登录方式：APIKEY（`SiteAuth.username` = user_id，`SiteAuth.apiKey` = api_key；设置页「API Key」表单会把同样两个字段存进来）。
- 获取方式：rule34.xxx 登录 → Account → Options 页可见 user_id / API Key。

## 1. 已验证的端点（2026-12 本机实测）

| 端点 | 结果 |
|---|---|
| `GET https://api.rule34.xxx/autocomplete.php?q=wol` | **200**，公开无需 key，JSON 数组（下面有原始片段） |
| `GET https://api.rule34.xxx/index.php?page=dapi&s=post&q=index&json=1&limit=2&tags=wolf`（无 key） | 200 + `"Missing authentication. Go to api.rule34.xxx for more information"` |
| 同上 + `&user_id=1&api_key=fake`（假 key） | 同上（缺省/错误凭据都同一字符串） |
| `GET .../index.php?page=dapi&s=comment&q=index&post_id=1&json=1`（无 key） | 同上 |
| `GET .../index.php?page=dapi&s=tag&q=index&json=1&limit=5&name_pattern=wolf`（无 key） | 同上 |
| `GET https://rule34.xxx/index.php?page=dapi&s=post&q=index&json=1&limit=2&tags=wolf`（旧匿名主机） | **403** CAPTCHA HTML（已不可用） |

> 真实 key 不可得：**带鉴权的列表/单贴/评论响应字段按 Gelbooru 官方 schema 构造 fixtures**（见下），未做真实联调；
> tagSuggest 走公开 autocomplete，**已实测并保存真实响应**。

### 1.1 autocomplete（tagSuggest 数据源，公开）
```
GET https://api.rule34.xxx/autocomplete.php?q=<prefix>
```
原始片段（真实响应，fixture `rule34-autocomplete.json`）：
```json
[{"label":"wolf (318890)","value":"wolf"},
 {"label":"wolf_girl (48052)","value":"wolf_girl"},
 {"label":"wolf_o&#039;donnell (6417)","value":"wolf_o'donnell"}, ...]
```
- 实测 `q=w`（1 字符）、`q=wolf_`、`q=Wolf`、`q=furry` 均 200、各 10 条；`q=`（空）返回全站热门 tag 前 10。
- `label` 含 HTML entity（`&#039;`）与 `(作品数)`，`value` 是可用的 tag 名。适配器从 label 解析 count、对 name 解码 entity。
- Content-Type 是 `text/html` 但 body 是 JSON，不能按 content-type 判断。

## 2. 带 key 的 dapi（按官方/Gelbooru 文档 + 构造 fixtures）

```
GET https://api.rule34.xxx/index.php?page=dapi&s=post&q=index&json=1
    &limit=<1..1000>&pid=<page-1>&tags=<urlencoded>&user_id=<uid>&api_key=<key>
GET https://api.rule34.xxx/index.php?page=dapi&s=post&q=index&json=1&limit=1&id=<postId>&user_id=..&api_key=..
GET https://api.rule34.xxx/index.php?page=dapi&s=comment&q=index&post_id=<id>&json=1&user_id=..&api_key=..
```
- 响应是 **JSON 数组**（单贴也是长度 1 的数组；空结果 `[]`）。
- post 字段（Gelbooru schema，fixture `rule34-posts.json`）：
  `id, file_url, preview_url, sample_url, sample_width, sample_height, preview_width, preview_height,
   width, height, tags(空格分隔字符串), score, rating("explicit"|"questionable"|"safe"), source,
   hash, change, creator_id, created_at("yyyy-MM-dd HH:mm:ss", UTC), parent_id, status,
   has_notes, has_comments, file_size`
- 评论字段：`id, created_at, post_id, creator, creator_id, body, score, up, down, vote`。
- 排序 metatag（Gelbooru 系在 tags 参数里）：`sort:score:desc`（最高分）、`sort:updated:desc`（最近更新，防御式用于 NEW 搜索）。R34 没有「时间热度」，HOT 复用 `sort:score:desc`。
- 分级过滤 metatag：`rating:safe` / `rating:questionable` / `rating:explicit`。
- CDN：`https://us.rule34.xxx//images/...`、`/samples/...`、`/thumbnails/...`；实测公开可 GET（适配器仍统一走 `/img?s=rule34&u=..` 代理，未配置 Referer，注释说明）。

## 3. 站点映射

| 能力 | 实现 |
|---|---|
| SEARCH | tags="<query> [furry] [sort:score:desc]"（RELEVANCE/POPULAR/NEW 映射见代码） |
| HOT | tags="[tag] [furry] sort:score:desc"（R34 无时间热度） |
| NEW | tags="[tag] [furry]"（默认序） |
| TOP | 同 HOT |
| ARTIST | tag 搜索（先 `<name>`，空结果再试 `artist:<name>`） |
| TAGS | 公开 autocomplete.php |
| NOVEL | 不支持 |
| 登录 | APIKEY：username=user_id，apiKey=api_key；validate 用一次 limit=1 的 dapi 请求 |
| isGeneral | **true**（通用站点，配合 SiteEnv.furryOnly 兽圈过滤） |

兽圈过滤（SiteEnv.furryOnly=true，默认）：feed/search/artist 的 tags 追加 `furry`（AND），
用户 tag 拼成 `"<tag> furry"`；关闭开关则按原始查询（见 Lead 补充要求）。

## 4. 错误 / 坑

| 现象 | 处理 |
|---|---|
| 200 + `"Missing authentication..."` | 抛 `ApiException("rule34_need_key", "请到 设置→站点账号→ Rule 34 填入 user_id 与 API Key…")`；feed 返回结构化 Feed.error |
| 旧匿名 host 403 CAPTCHA | 不使用旧 host |
| 单贴 `&id=` 为空 | 防御式重试 `tags=id:<id>`，仍空 → `not_found` |
| 评论接口失败 | 容忍（PostDetail.comments 为空），不影响详情 |
| 时间格式非 ISO | 用 `yyyy-MM-dd HH:mm:ss`（UTC）解析，兜底 epoch/ISO |

## 5. fixtures

- `rule34-autocomplete.json`（**真实响应**）
- `rule34-posts.json` / `rule34-post-single.json`（Gelbooru schema 构造：2 图 + 1 视频）
- `rule34-comments.json`（3 条，含 HTML entity）
- `rule34-empty.json`（`[]`）
- `rule34-missing-auth.json`（真实无 key 响应字符串）

## 6. 站内互动结论（v1.2）：不支持

- rule34.xxx 的 dapi 是**只读** API，没有收藏/投票写接口；网页上的投票是登录会话下的表单 POST（`page=post&s=vote`，需要 PHPSESSID）。
- 本适配器只有 `user_id + api_key`（无网页会话 Cookie）→ **暂不支持站内点赞/投票**：
  - `actionState()` 返回 null（前端隐藏互动按钮）；
  - `interact()` 抛 `ApiException("unsupported", "Rule 34 暂不支持站内点赞/投票：官方 dapi 为只读，网页投票需要登录会话 Cookie")`。
- 仅使用本地收藏（App 端 `/api/favorites`）。

---

## 7. v2.4 修复：HOT/NEW/TOP 排序复核（2026-12，官方 cheatsheet 实测）

数据源：`rule34.xxx` 官方 Help → Cheat Sheet（主站对 node/curl 有 CAPTCHA，经 r.jina.ai 读取原文）：

> Sortable types: **id / score / user / height / width / parent / source / updated**，均可 asc/desc；
> 示例 `sort:updated:desc`、`sort:id:asc`、`sort:random`。**没有 created**。

修复前偏差：
- `NEW` 用了 `sort:updated:desc`（「最近更新」，不是「最新发布」）且 feed(NEW) 无排序参数（依赖默认）；
- `HOT/TOP` 用 `sort:score:desc`（正确，R34 无时间热度维度，HOT 与 TOP 同为最高分）。

修复后（`buildFeedTags` / `buildSearchTags`）：

| 模式 | tags 排序 |
|---|---|
| HOT | `sort:score:desc`（R34 无时间热度；最高分=热门） |
| TOP | `sort:score:desc` |
| NEW | **`sort:id:desc`**（id 单调递增=最新发布优先） |
| search NEW | **`sort:id:desc`**（不再用 updated） |
| search POPULAR | `sort:score:desc` |
| search RELEVANCE | 默认序 |

## 8. v2.4 收藏流结论：**暂不支持**（明确中文错误，不硬编）

官方 API 文档（https://api.rule34.xxx/）只提供 Posts / Comments / Tags / Autocomplete，
**没有收藏/关注接口**；收藏在 rule34.xxx 网页登录后查看，需要网页会话 Cookie，
而本适配器只有 `user_id + API Key`。因此：
- `feed(FAVORITES)` 返回 `Feed.error = "Rule 34 暂不支持收藏流：官方 API 未提供收藏接口（收藏需登录网页版 rule34.xxx 查看）"`；
- `caps` **不声明** FAVORITES（Native「我的→站点收藏」不会列出该站，避免点进去才发现不支持）；
- `feed(FOLLOWING)` 同样返回明确中文「暂不支持关注流」。

## 9. v2.4 画师页统计

`artist()` 在原有「先 name、空结果再 artist:name」逻辑上补：
- `Author.id = 实际命中的 tag`（便于后续动作/分享）；
- 统计 `本页作品` + `作品数`：用公开 `autocomplete.php?q=<tag>` 的 label 精确匹配取作品数（失败忽略）。
