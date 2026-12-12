# Furbooru = The Big ImageBoard（TBIB，tbib.org）recon（2026-12 实测）

> 注意：本文件指的是 **https://tbib.org/**（The Big ImageBoard，Gelbooru 0.2 引擎，booru.org 托管），
> **不是** 旧的 furbooru.org（Philomena，已不再注册；`FurbooruSite.kt` 保留仅作历史代码，未进 Registry）。
> 适配器：`core/src/main/kotlin/com/furhub/sites/TbibSite.kt`（id=`tbib`，UI 名 `Furbooru`）。

## 1. 站点 / 引擎

- 主页：https://tbib.org/ ，页面自述 “Serving 19,080,815 posts - Running Gelbooru 0.2”
- 图片板：furry/anthro 内容为主（也有少量其它二次元），SFW/NSFW 混合（rating: s/q/e）。
- 匿名即可浏览全部内容（不用登录解锁 R18），只有「收藏」等账号功能需要登录。

## 2. 登录（recon 结论：Cookie 会话，无 API Key）

- 登录页：`GET https://tbib.org/index.php?page=account&s=login&code=00`
  - 表单：`<form method="post" action="">`，字段 **`user` / `pass` / `submit=Log in`**（POST 到同一 URL）。
- 成功：**302 → `index.php?page=account&s=home`**，`Set-Cookie` 两个长期 Cookie：
  - `user_id=<数字>`（账号 id，收藏页 URL 需要）
  - `pass_hash=<令牌>`（登录凭据，等价于会话）
- 失败：302 回登录页（页面再次出现登录表单/You need an account），不写 Cookie。
- 之后所有请求 `Cookie: user_id=...; pass_hash=...`；实测可访问账号页/收藏页/加收藏。
- 登录态校验：`GET /index.php?page=account&s=home`，已登录页面包含 `Logout` / `You have mail`；
  未登录页面包含 `You are not logged in`。真实昵称可从 `?page=account&s=profile&id=<uid>` 页读到。
- **站点没有 API Key 体系**（Account → Options 只有黑名单/阈值等设置）→ 适配器不声明 apikey。
- 适配器 `loginModes = {"password", "cookie"}`：
  - `login(user, pass)` 自己 POST 登录表单（不跟随 302）拿 Cookie，持久化为
    `SiteAuth(cookie="user_id=..; pass_hash=..")`；
  - `validate(auth)` 用 account home 判定；
  - 也支持用户直接粘贴浏览器导出的 `user_id=..; pass_hash=..` Cookie（`cookie` 模式）。

## 3. API：dapi（Gelbooru 0.2）

`GET https://tbib.org/index.php?page=dapi&s=post&q=index&limit=<n>&pid=<page-1>&tags=<...>`

- 匿名可用（不需要 key/cookie）。
- **返回 XML 才是全字段**；`&json=1` 的 JSON 只有子集（没有 file/sample/preview_url，也没有 created_at）。
  适配器统一用 XML + Jsoup XML parser。
- `limit` 实测支持到 1000；适配器上限取 200（避免单次响应过大）。`pid` 0 基。
- `<posts count="全站匹配数" offset="..">`，`count` 用于 total。
- `<post>` 字段（真实响应）：
  `id, height, width, score, file_url, sample_url, sample_width, sample_height, preview_url,
   preview_width, preview_height, parent_id, rating("s|q|e"), tags("空格分隔"), change(unix 秒),
   md5, creator_id(上传者 user id), has_children, created_at("Fri Dec 11 13:31:43 +0100 2026"),
   status, source(空格分隔的多个 URL), has_notes, has_comments`。
  - **没有** bookmark/fav/comment/view 计数（score 之外无统计）；`has_comments` 只是布尔。
- 排序/过滤（tags 参数里，实测有效）：
  - 默认排序 = id desc（最新发布）；
  - `sort:score:desc` 最高分（实测 scores 13,11,11,11,10 递减）、`sort:score`、`sort:updated:desc`、`sort:random`；
  - `rating:safe` → 只返回 s 级（q/e 同用法）；`-rating:questionable` 排除；
  - 多 tag 空格 = AND（实测 `wolf solo` 结果同时含两 tag）；`-tag` 排除有效。
- 单贴：同 URL + `&id=<postId>`（返回 `<posts count="1">`）。
- 评论：`GET .../index.php?page=dapi&s=comment&q=index&post_id=<id>` → `<comments><comment
  created_at="2026-12-11 13:31" post_id=".." body="..(HTML entity)" creator="Anonymous" id=".." creator_id=".."/>`。
  - **坑：评论接口不支持 limit**（实测传 `limit` 无效）；某个被刷屏帖一次返回 **103MB / 9.1 万条**。
    适配器按 **256KB 截断读取**（够了就关连接），最多保留 100 条 → 不会 OOM。
- 标签 API：`GET .../index.php?page=dapi&s=tag&q=index&name=<tag>` →
  `<tag type="0|1|.." count="作品数" name=".." ambiguous="false" id=".."/>`；**type=1 = 画师**。
- 标签联想（公开、无需 key）：`GET https://tbib.org/autocomplete.php?q=<prefix>` →
  `[{"label":"wolf (439436)","value":"wolf"},...]`（label 带作品数，value 可能是 HTML entity）。
- 图片 CDN：`https://tbib.org/images|samples|thumbnails/<directory>/...`，**只需 UA，无需 Referer**，公开可直连
  （实测 thumbnail 200 image/jpeg；sample 200 / 321KB）。

## 4. 页面（HTML）里可用的信息

- 作品详情 `index.php?page=post&s=view&id=<id>`：
  - tag 侧栏 `<ul id="tag-sidebar">`，每个标签 li 带分类 class：`tag-type-artist` / `tag-type-general` …
    → **列表 dapi 的 tags 是扁平字符串（无分类），只有详情页能精确知道画师**；
  - `Statistics` 区块有 Id / Posted 时间 / Size / Source / Rating / Score；
  - 操作区 JS：`post_vote('<id>','up')`、`addFav('<id>')`（收藏加）。
- 收藏页 `index.php?page=favorites&s=view&id=<user_id>&pid=<page*42>`（需登录）：
  - 每帖缩略图 `<img src="//tbib.org/thumbnails//..jpg?<postId>">` + 页内 JS
    `posts[<id>] = {'tags':'a%20b'.split(/ /g), 'rating':'Questionable', 'score':0, 'user':'Anonymous'}`；
  - 删除收藏链接：`index.php?page=favorites&s=delete&id=<postId>`。
- 画师实体页/artist list 为空、wiki 页关闭（`?page=wiki` 返回首页）→ **画师只能按 tag 实现**。
- 站点主色：CSS 中 `#006FFA`（蓝）。

## 5. 站内互动（实测）

| 操作 | 端点 | 实测 |
|---|---|---|
| 加收藏 | `GET /public/addfav.php?id=<postId>` | 200，body：`3`=添加成功 / `1`=已收藏 / **`2`=未登录** |
| 取消收藏 | `GET /index.php?page=favorites&s=delete&id=<postId>` | 200，随后收藏页显示 “You have no favorites” |
| 投票 | `GET /index.php?page=post&s=vote&id=<postId>&type=up|down`（网页 JS 里就是这个） | **带登录 Cookie 也返回空、dapi score 不变** → 站点投票不可用/未开启，适配器不实现（canVote=false） |
| 关注 / 点赞 | 无 | 站点没有关注/点赞功能 |

→ `interact` 只实现 `fav_add / fav_remove`；`caps` 声明 `FAVORITES`（需登录），**不声明** FOLLOWING/APIKEY。

## 6. 适配器实现映射

| 能力 | 实现 |
|---|---|
| HOT | `tags=sort:score:desc`（站点无时间热度维度，最高分=热门） |
| TOP | 同 HOT（最高分） |
| NEW | dapi 默认序 = id desc（最新发布），不额外加 sort |
| SEARCH | tags=空格 AND；POPULAR→`sort:score:desc`；NEW/RELEVANCE→默认（站点无 relevance） |
| ARTIST | tag 搜索（`tags=<tag>`），作品数/标签类型来自 tag api（type=1 画师）；无 bio/关注数（站点没有） |
| TAGS | 公开 autocomplete.php，label 解析作品数 |
| FAVORITES | 登录后读收藏页 HTML（公开+私有收藏在 TBIB 只有一种），需 Cookie；未登录给中文引导 |
| POST | dapi XML 单贴 + 详情页 HTML 侧栏解析画师 + dapi 评论（截断读取）；单图/视频(webm/mp4)判定按扩展名 |
| 登录 | 账号密码（自 POST 表单抓 Cookie）/ 粘贴 Cookie；无 API Key |
| NSFW | `nsfw=false` 时 tags 追加 `rating:safe`（实测只回 safe） |

字段映射到 `Item`：`favCount/commentCount/viewCount` 站点列表接口都没有 → `null`（不硬编 0）；
`score`=dapi score；`favCount` 仅在详情收藏页无效力；详情 `commentCount`=实际解析到的评论条数；
`createdAt` 解析 `EEE MMM dd HH:mm:ss Z yyyy`（服务器 +0100），失败退回 `change*1000`。

**已知限制**：
1. 列表/搜索/画师页 item **没有作者**（dapi tags 无分类，逐条查 tag api 成本过高）；
   详情页可通过 tag 侧栏精确解析画师（作者头像站点没有 → 前端渐变占位兜底）。
2. 没有收藏数/浏览数；评论接口不支持分页/limit（按字节截断）。
3. 投票功能站点端不可用，未实现。
4. 站点没有关注/画师实体页/wiki，画师页只有标签作品流 + 作品数。

## 7. fixtures（全部真实响应，2026-12-11）

- `tbib-posts.xml`（dapi 列表 3 条，含 q 级/各字段）
- `tbib-post-single.xml`（`&id=6524142`，score=13、e 级、created_at 可校验）
- `tbib-comments.xml`（真实评论 2 条，含 HTML entity 还原）
- `tbib-tags.xml`（wolf=type0/count，norithics=type1）
- `tbib-autocomplete.json`（真实 autocomplete）
- `tbib-view.html`（真实详情页片段：`tag-sidebar` 的 artist class）
- `tbib-favorites.html`（真实收藏页，2 帖：rating/score/tags 元数据 + 缩略图 URL）
- `tbib-account-home.html`（真实登录后 account home 片段，用于登录态判定测试）

## 8. 真机验证点

- 账号密码登录能否成功（本环境已用真实账号 recon 验证过 POST/Set-Cookie/account home，但未在 App UI 里点过）；
  登录后「我的 → 站点收藏」应出现 Furbooru 并列出站内收藏；取消收藏后列表应减少。
- 详情页收藏按钮：未登录点按应有中文登录引导；登录后收藏/取消收藏应生效（对应站点收藏页变化）。
- 图片/缩略图加载（CDN 公开，但经 App 图片代理的 UA/缓存路径需真机确认）。
- 评论多/被刷屏的帖子（如 6165972）详情页只能显示前 100 条评论，且加载会稍慢（截断读取保护）。
