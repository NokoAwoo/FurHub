# Inkbunny recon（官方 JSON API）

调查时间：2026-12-09（UTC+8）
API 文档：<https://wiki.inkbunny.net/wiki/API>（官方 wiki，`api_documentation.php`/`api_help.php` 已 404）
站点：`https://inkbunny.net/` 直连 200，无 WAF/CF 挑战。

## 0. 结论（TL;DR）

| 项 | 结论 |
|---|---|
| 官方 API | ✅ 可用、稳定，JSON 输出（`output_mode=json`） |
| 匿名访问 | ✅ **可用 guest 会话**：`api_login.php` 传 `username=guest&password=` → `{sid:"…",user_id:"0",ratingsmask:"101"}`，之后所有查询带 `sid` |
| 登录（账号密码） | ✅ `POST api_login.php` → `sid`；前提：用户在 Inkbunny 账号设置里打开 **Enable API Access**（https://inkbunny.net/account.php），如设了 Allowed IP Range 需包含手机 IP |
| 游客 R18 | 默认只能看 General；guest 会话可调 `api_userrating.php?tag[2]=yes&tag[3]=yes&tag[4]=yes&tag[5]=yes` 打开 Mature/Adult（**实测有效**，详情见 §4） |
| 搜索/最新/热门/详情/画师/小说/关注 | 全部可实现（映射见 §2） |
| 图片 CDN | `va.ib.metapix.net` 直连 **403**，必须带 `Referer: https://inkbunny.net/` → 200（已实测）；`imageReferer` 必须设置。私有文件 URL 需追加 `?sid=<API SID>` |
| 坑 | 时间格式 `2026-12-08 19:20:16.744025+00`（空格分隔）；description/writing 默认不返回需参数；`hidden` 投稿不要展示 |

## 1. 端点/参数（全部 `output_mode=json`，GET/POST 均可，官方推荐 POST）

| 端点 | 关键参数 | 说明 |
|---|---|---|
| `api_login.php` | `username`、`password`；guest 时 password 留空 | 返回 `{sid,user_id,ratingsmask}`；失败返回 `{error_code,error_message}` |
| `api_logout.php` | `sid` | 销毁会话（本 app 不强制调用） |
| `api_userrating.php` | `sid`、`tag[2]`=Nudity、`tag[3]`=Mild violence、`tag[4]`=Sexual themes、`tag[5]`=Strong violence，值 `yes/no` | **仅游客**可改；注册用户改只影响当前会话（不保存账号） |
| `api_search.php` | `sid`（必需）；`text`、`field_join_type`(or/and)、`string_join_type`(or/and/exact)、`keywords`(默认yes)、`title`、`description`、`type`(类型 id 逗号分隔)、`username`、`user_id`、`favs_user_id`、`unread_submissions`(yes)、`orderby`(create_datetime/views/total_sales/fav_datetime/…)、`dayslimit`、`count_limit`、`submissions_per_page`(≤100,默认30)、`page`、`scraps`、`random`、`get_rid`/`rid`(结果集翻页)、`keywords_list`(yes 时返回 top100 关键词) | 站内搜索 + **最新/热门/画师画廊/关注流/收藏**都靠它 |
| `api_submissions.php` | `sid`、`submission_ids`(逗号分隔，无空格)、`show_description=yes`、`show_writing=yes`、`show_writing_bbcode_parsed=yes`、`show_description_bbcode_parsed=yes` | 投稿详情（**复数**；`api_submission.php` 不存在，404） |
| `api_search_autosuggest.php` | `sid`、`keyword`、`ratingsmask`、`underscorespaces` | 标签联想：`{results:[{value,submissions_count,…}]}` |
| `api_username_autosuggest.php` | `sid`、`username` | 用户名联想 |
| `api_watchlist.php` | `sid`、`orderby`(alphabetical/create_datetime)、`limit` | 关注列表 `{results_count,watches:[{user_id,username}]}`；游客 200 但空 |
| `api_submissionfavingusers.php` | `sid`、`submission_id` | 收藏该投稿的用户 |

错误：`{error_code, error_message}`，`error_code=1` 无 sid / `2` 无效或过期 sid；HTTP 200 包错误码（需按 body 判断）。

## 2. 本站能力 → 实现映射（Kotlin `InkbunnySite`）

| Capability | 实现 |
|---|---|
| NEW | `api_search.php?orderby=create_datetime&submissions_per_page=<limit>&page=` |
| HOT | `orderby=views` + `dayslimit`（DAY→1、WEEK→7、MONTH→30、ALL→不加）；= 近期最多浏览 |
| TOP（未列入 caps，可留） | `orderby=views`（全时段最高浏览） |
| SEARCH | `text=<q>&orderby=<create_datetime|views>&count_limit`；无"相关度"排序 → RELEVANCE 退化为 `create_datetime`（文档已标注）；`nsfw=false` 时依赖会话 rating（游客默认只 G） |
| ARTIST | `api_search.php?username=<name>&page=&submissions_per_page=`（画廊）+ 公共主页 HTML（Jsoup）取 bio/统计/头像：`https://inkbunny.net/<username>`（游客可访问，134KB 实测）；HTML 失败则 bio 为空 |
| NOVEL | 列表：`api_search.php?type=12`（Writing - Document）`orderby=create_datetime`；详情：`api_submissions.php?submission_ids=&show_writing=yes&show_writing_bbcode_parsed=yes` → `writing`（BBCode 原文）/`writing_bbcode_parsed`(HTML) 取正文；`description` 取简介 |
| FOLLOWING | 需登录 sid：`api_search.php?unread_submissions=yes&orderby=unread_datetime&submissions_per_page=&page=`（= 关注画师的新投稿，即 FA 的 notifications/submissions 等价）；无登录 → `Feed(error=…)` |
| FAVORITES（未列入 caps） | 需登录且有 user_id：`api_search.php?favs_user_id=<uid>&orderby=fav_datetime` |
| TAGS | `api_search_autosuggest.php?keyword=<q>&ratingsmask=11111` → `TagSuggestion(name=value, count=submissions_count)` |
| 登录 | `login(username,password)` = POST `api_login.php` → `SiteAuth(username, extra={sid,userId,ratingsmask}, displayName=username)`；`loginModes=setOf("password")`；`requiresAuthForNsfw=true`（游客默认看不到 R18，需登录或在游客会话开 rating；且 artist 可 block guest） |
| validate | `api_watchlist.php?sid=&limit=1`：HTTP 200 且无 `error_code` → 有效；`error_code=2` → false |

每站实现里的 **会话获取顺序**：
1. `auth.extra["sid"]` 存在且请求未报 sid 失效 → 直接用；
2. 否则 `auth==null` 时用进程内缓存的 **guest sid**（懒加载，TTL ~45 分钟）；
3. 登录用户 sid 失效 → 抛 `ApiException("login_expired", "Inkbunny 会话已过期，请重新登录")`（不自动用 guest 顶替，避免收藏/关注混淆）。

## 3. 字段映射

| Inkbunny 字段 | 模型 |
|---|---|
| `submission_id` | `Item.id`；url=`https://inkbunny.net/s/<id>` |
| `title` | `Item.title` |
| `username`/`user_id`/`user_icon_url_medium` | `Author(name=username, id=user_id, avatar=img(…), url=https://inkbunny.net/<username>)` |
| `thumbnail_url_medium[_noncustom]` / `thumbnail_url_large` | `thumbnail`（优先 noncustom 的 medium，回退 medium/large） |
| `file_url_preview` / `file_url_screen` | `preview` 预备用（列表不用） |
| `pagecount`（字符串）/`contentCount` 无 | `Item.pageCount` |
| `create_datetime` (`2026-12-08 19:20:16.744025+00`) | `createdAt`（空格→`T` 后 `OffsetDateTime.parse`；helper `epochOf` 需先替换，否则失败） |
| `rating_id`/`rating_name` 0=General、1=Mature、2=Adult | `rating`：0→safe、1→questionable、2→explicit（`normRating` 字符串 0/1/2 已支持） |
| `keywords[].keyword_name` | `tags` |
| `favorites_count`/`views` | `favCount`/`viewCount`；`pagecount` |
| `submission_type_id`/`type_name` 12="Writing - Document"（另有 13 等） | `kind="story"` iff type=12（或 mimetype 以 text/ 开头） |
| `mimetype` text/* | story |
| `hidden`="t" | **跳过（不展示）**，游客可能看到 blocked 条目的占位 |
| `guest_block`="t" | 游客会话下可能仍返回，建议 `kind/thumbnail` 照常但 detail 可能 403 → 抛结构化错误 |
| `files[]` | 详情 `ImageRef[]`：`full=file_url_full`、`sample=file_url_screen`、`thumbnail=thumbnail_url_large`、`width=full_size_x`、`height=full_size_y`；多文件=多页 |
| `description`/`description_bbcode_parsed` | `descriptionText` / `descriptionHtml` |
| `writing`（BBCode 原文）/`writing_bbcode_parsed`（HTML） | `NovelDetail.content`（去 BBCode 变纯文本，段落 `\n\n`）/`descriptionHtml` |
| `files[]` 中非图片文件（txt/rtf/pdf） | 不进 `images`，进 `sources`/novel 正文 |
| `pools` | `NovelDetail.chapters` 可留空 |

**多页/文件**：一个 submission 可有多个 files（comic/多图），`files[]` 顺序 = `submission_file_order`。

## 4. 游客 R18 实测

```
GET api_login.php?username=guest&password=&output_mode=json
→ {"sid":"uTai…","user_id":"0","ratingsmask":"101"}
GET api_userrating.php?output_mode=json&sid=…&tag[2]=yes&tag[3]=yes&tag[4]=yes
→ {"sid":"…"}
GET api_search.php?...&text=dragon&orderby=views&count_limit=5
→ 返回 rating_id=2（Adult）条目，证明游客会话可被程序打开 Mature/Adult（artist 仍可 block guest）
```
`ratingsmask` 是二进制串，位序：General（必须 1）/ Mature-Nudity / Mature-Violence / Sexual-Themes / Strong-Violence。游客默认 `101`（只 G + mild violence）。
适配器策略：请求带 `nsfw=true` 且当前是 guest sid 时调用一次 `api_userrating` 全开；已登录用户不改其账号设置（尊重用户自己的 ratings，R18 由用户站点设置决定）。

## 5. 分页

- `api_search`：`submissions_per_page` ≤100（默认 30）；`page` 从 1；响应 `results_count_all`、`results_count_thispage`、`pages_count`、`page`。
- `hasMore = page < pages_count`（或本页满页）。
- 可用 `get_rid=yes` 拿结果集 ID 以 `rid` 翻页（更快、结果稳定）；本 app 无状态翻页，直接用 `page` 最简单。
- 排序/过滤在每次请求重新跑。

## 6. 限流 / 缓存

- 官方未给速率；保持礼貌：`throttle("inkbunny.net", 450ms)`，单请求不并发。
- TTL：search/feed 120s、submission 300s、artist 300s、autosuggest 120s。
- sid 登录一次复用；guest sid 进程内缓存（45 分钟）；登录 sid 失效错误码 2 → 提示重登。

## 7. 图片

- 公共：`https://va.ib.metapix.net/files/…` / `thumbnails/…`、`usericons/…`；**必须** `Referer: https://inkbunny.net/`（无 Referer 403 已实测）。
- 私有：URL 含 `/private_files/`、`/private_thumbnails/` → 在 URL 追加 `?sid=<会话 sid>`（文档要求；注意不要对公共资源加）。
- `imageReferer = "https://inkbunny.net/"`。

## 8. fixtures 来源（`docs/site-research/fixtures/`）

| 文件 | 来源 |
|---|---|
| `inkbunny_login_guest.json` | **真实响应**（guest 登录） |
| `inkbunny_login_user.json` | 按文档字段构造（无真实账号） |
| `inkbunny_search.json` | **真实响应**（guest，text=dragon，5 条） |
| `inkbunny_search_story.json` | 真实（type=12） |
| `inkbunny_search_novel.json` | 真实（type=12 + 分页参数） |
| `inkbunny_submission_art.json` | **真实响应**（api_submissions，含 files/description） |
| `inkbunny_submission_story.json` | **真实响应**（api_submissions + show_writing，含 writing 全文，keywords 截断到 12） |
| `inkbunny_autosuggest.json` / `inkbunny_username_autosuggest.json` | 真实（results 截断 10/8 条） |
| `inkbunny_watchlist.json` | 按文档字段构造（游客 watchlist 为空） |

文档链接：<https://wiki.inkbunny.net/wiki/API>

## 9. v1.2 增强（2026-12-09 真机反馈后）

### 9.1 登录失败提示修复（真机 bug「没有返回sid」）
- Inkbunny 对**错误凭据 / 未开启 API Access / IP 不在允许范围**统一返回 HTTP 200 + `{"error_code":0,"error_message":"Invalid login. Username and password incorrect, login from this IP is not permitted for this account, or account does not have API Access enabled in account Settings"}`，**没有 sid**。
- 旧实现只看 `error_code != 0` 判错 → error_code=0 被当成功 → 报「没有返回sid」。
- 现在 `IbParse.parseLogin()` 以 **sid 是否存在**判断成功；无 sid 且 error_message 非空 → `ApiException("inkbunny_login", 中文提示)`，提示内容包含服务端原文 + 「请在 Inkbunny 账号设置开启 Enable API Access，并确认 Allowed IP Range 含当前网络 IP；检查用户名/密码」，设置页原样展示。
- fixture：`docs/site-research/fixtures/inkbunny_login_error.json`（2026-12-09 真实响应）；单测 `InkbunnyParseTest.login error response without sid raises actionable chinese error`。

### 9.2 收藏写操作：官方 API 不支持
逐一核对 wiki 的 `api_*` 列表（login/logout/userrating/search/submissions/submissionfavingusers/upload/progress/delsubmission/delfile/reorderfile/editsubmission/search_autosuggest/username_autosuggest/watchlist）：**没有收藏添加/取消接口**。
- `actionState(id)` 只读：`api_submissions.php` 的 `favorite`(t/f) + `favorites_count` → `ActionState(faved, favoriteCount, canFav=false)`。
- `interact()` 明确抛 `ApiException("inkbunny_unsupported", "Inkbunny 官方 API 不支持收藏/点赞写操作…请到网页端操作")`，前端 `canFav=false` 不显示按钮。

### 9.3 视频 kind
- 判定：`mimetype` video/*，或 `file_name`/`latest_file_name` 扩展名 ∈ {mp4, webm, mov, m4v, swf, avi, mkv} → `Item.kind="video"`。
- 详情：视频提交的 `files[]` 里视频原文件放进 `ImageRef.full`（`thumbnail` 用 thumbnail_url_large），配合 `/img` 的 Range 支持即可 `<video>` 播放。
- **gif 仍标记 image**（WebView `<video>` 不支持 gif；img 标签能自动播放动图），文档里注明该取舍。

### 9.4 分数
- `api_search` 的搜索结果**不含** views/favorites_count → 列表/关注流的 `viewCount/favCount/score` 保持 null（前端显示 —），不置 0。
- 详情 `api_submissions` 有 `views`/`favorites_count` 才填。

### 9.5 真机待验证
1. 收藏状态读取（`favorite`/`favorites_count`）需登录账号（游客会话恒 f/0）。
2. 视频投稿真实响应字段（不同 mimetype 组合）建议真机点开一个 mp4 投稿确认。
3. `api_search_autosuggest` 的 ratingsmask 行为（已传 11111 全开）。

### 9.6 单测/fixtures
`InkbunnyParseTest` 新增：视频 kind/文件、搜索不伪造分数、登录错误/成功/真实 guest fixture；fixtures 增 `inkbunny_login_error.json`、`inkbunny_submission_art.json`（视频字段可参考同结构的 files[]）。

## 10. v1.3 真机反馈修复（2026-12-10，真实 API 实测）

抓取环境：本地设备对 `inkbunny.net` 匿名 guest 会话直接请求（无需登录）。

### 10.1 缩略图太糊：API 有三档尺寸，之前用了最小档

`api_search.php` 真实响应（2026-12-10）每项同时返回三档缩略图（同一投稿 6259/…）：

| 字段 | 尺寸（`thumb_*_x/y`） | URL 形态 |
|---|---|---|
| `thumb_huge_*` / `thumb_huge_noncustom_*` | **215×300（长边 300px）** | `thumbnail_url_huge[_noncustom]` |
| `thumb_large_*` / `thumb_large_noncustom_*` | 143×200（长边 200px） | `thumbnail_url_large[_noncustom]` |
| `thumb_medium_*` / `thumb_medium_noncustom_*` | 86×120（长边 120px） | `thumbnail_url_medium[_noncustom]` |

- 根因：旧 `IbParse.thumbUrl()` 优先 `thumbnail_url_medium_noncustom` → 列表卡片用 86×120 的小图，真机「明显比其他站糊」。
- 修复：改为 **huge → large → medium**（custom 版优先，noncustom 兜底）；`thumbDim()` 同步返回所选档位尺寸；详情 `ImageRef.thumbnail` 也优先 huge。huge 单张约 10–25KB，列表流量可接受。
- 结论：这是**能修**的（API 提供更大图），不是站点限制。

### 10.2 列表 ♡ 收藏数：api_search 不返回，但可 1 次批量补

- `api_search.php` 返回字段清单（真实响应）：`submission_id/title/username/user_id/mimetype/file_url_*/thumbnail_url_*/thumb_*_*/pagecount/rating_id/rating_name/submission_type_id/type_name/public/hidden/scraps/friends_only/guest_block/deleted/create_datetime[_usertime]/last_file_update_datetime[*]`
  —— **没有** `favorites_count`/`likes`/`views`/`comments_count`（老实现保持 null 是对的）。
- 但 `api_submissions.php?submission_ids=<id1,id2,…>` **支持逗号分隔批量查询整页 id**，每条返回 `favorites_count / comments_count / views / favorite`（真实响应实测 5 个 id 一次全返回）。
- 修复：列表返回后追加 **1 次** `api_submissions.php?submission_ids=<整页 id>`（每页最多 120 个 id），把 `favorites_count→favCount`、`comments_count→commentCount`、`views→viewCount` 回填；请求失败保持 null（前端隐藏 ♡），不影响列表。
- 结论：**能修**（字段名 `favorites_count`、`comments_count`、`views`；批量接口 `api_submissions.php`）。

### 10.3 大图无法加载 / 画师头像空白（图片 URL 必须全部走 /img 代理）

实测（2026-12-10，同一 CDN、带/不带 Referer 对比）：

| URL | 无 Referer | 带 `Referer: https://inkbunny.net/` |
|---|---|---|
| `va.ib.metapix.net/files/screen/…jpg`（sample/大图） | **403** | 200 image/jpeg |
| `va.ib.metapix.net/files/full/…jpg` | 403 | 200 |
| `va.ib.metapix.net/thumbnails/large/…noncustom.jpg` | — | 200 |
| `va.ib.metapix.net/usericons/small/…jpg` | — | 200 |
| `va.ib.metapix.net/usericons/large/…jpg` | — | 200 |
| `va.ib.metapix.net/usericons/medium/…jpg` | — | **恒 404（5/5 个用户实测）** |

- 根因 1：`ImageRef.sample` 之前直接返回裸 `file_url_screen`，前端直连无 Referer → 403 → 「大图无法加载」；现在 `sample/thumbnail/full` 全部 `img("inkbunny", privateUrl(url, sid))`。
- 根因 2：列表/详情的缩略图字段取错（`files[]` 只有 `thumbnail_url_*_noncustom`，无 `thumbnail_url_large/medium`）→ thumbnail 为 null；现在按 noncustom 链取。
- 根因 3：头像用 `user_icon_url_medium`（CDN 404）→ 空白；现在优先 small（1.5KB）→ large → medium；列表响应本身没有 user icon 字段时返回 null，前端 AvatarFallback 渐变兜底。
- 私有文件（`/private_files/`、`/private_thumbnails/`）的 URL 继续追加 `?sid=<会话 sid>`（`IbParse.privateUrl`），已覆盖缩略图/预览/大图/头像。
- 结论：**能修**，根因是「裸 URL 直连（无 Referer）」+「字段名取错」+「medium 头像 404」。

### 10.4 HOT/NEW/createdAt/关注流/收藏流/NSFW 复核

| 项 | 实测结论 |
|---|---|
| NEW | `api_search.php?orderby=create_datetime` → 按上传时间严格倒序（2026-12-09 21:10:19→21:06:39→…） |
| HOT | `orderby=views&dayslimit=N`：7 天 total 1043（全站 12000+），首屏为 7 天内高浏览投稿；全时段 `orderby=views` 首屏是 2012-2014 年老投稿（真·历史最高浏览），证明排序生效 |
| TOP | 同上，`dayslimit=null` |
| createdAt | `create_datetime="2026-12-09 21:10:19.474704+00"`（UTC，`+00` 两位偏移）；`IbParse.timestamp()` 已把 `+00`/`+0000` 规范成 `+00:00` 后用 OffsetDateTime 解析（`java.time` 实测接受），毫秒值正确 |
| 关注流 | `unread_submissions=yes` + `orderby=unread_datetime`（wiki 明确该 orderby 仅能配 unread_submissions 用）；游客调用返回 200 空列表（不是错误），登录后返回未读列表；时间戳取 `create_datetime`（投稿上传时间）正确 |
| 收藏流 | `favs_user_id=<user_id>&orderby=fav_datetime`：wiki 参数有效；实测公开用户的收藏可匿名读取（返回 submissions+pages_count，翻页 page 参数有效）。本人收藏用登录 sid + 自己 user_id（登录响应 `user_id` 存储于 `SiteAuth.extra["userId"]`）；缺 user_id 时给中文「重新登录」提示 |
| NSFW | `api_userrating.php?tag[2..5]=yes` 实测有效：guest 会话调用后 30 条最新投稿里 12 条 Adult、2 条 Mature（调用前同一会话只返回 General+Mature）；文档说明对已登录会话同样只影响当前 sid。适配器 nsfw=true 时对 guest 与登录 sid 都调用一次，收藏/关注流因此能看到 R18 |
| caps | 已声明 `Capability.FAVORITES`（收藏流可用） |

### 10.5 新增真实 fixtures（core/src/test/resources/inkbunny/）

| 文件 | 来源 |
|---|---|
| `inkbunny_search_live2026.json` | 2026-12-10 `api_search?orderby=create_datetime`（含 huge/large/medium 三档缩略图字段） |
| `inkbunny_submissions_batch_live2026.json` | `api_submissions?submission_ids=a,b,c`（favorites_count/comments_count/views 批量统计） |
