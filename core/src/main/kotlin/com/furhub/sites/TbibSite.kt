// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.*
import com.furhub.site.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Furbooru = **The Big ImageBoard（TBIB，https://tbib.org/）** 适配器。
 * 站点引擎：Gelbooru 0.2（booru.org 托管），不是旧的 furbooru.org（Philomena，已下线/不再注册）。
 *
 * 2026-12 recon 结论（docs/site-research/tbib-furbooru.md）：
 *  - 浏览：匿名可看全部内容（NSFW 无需登录）；dapi 匿名可用，返回 **XML** 才是全字段
 *    （`file_url / sample_url / preview_url / rating / score / tags / created_at`）；
 *  - 登录：网页表单 `POST index.php?page=account&s=login&code=00`（字段 user/pass/submit），
 *    成功后 Set-Cookie 两个长期 Cookie：`user_id`（数字 id）+ `pass_hash`（登录令牌）。
 *    → 支持「账号密码登录」（本适配器自己 POST 表单拿 Cookie）与「粘贴 Cookie」两种；
 *    站点没有 API Key 体系，所以不声明 apikey。
 *  - 收藏：`public/addfav.php?id=<postId>` 添加（返回 1=已收藏 / 2=未登录 / 3=已添加）、
 *    `index.php?page=favorites&s=delete&id=<postId>` 取消；收藏列表在
 *    `index.php?page=favorites&s=view&id=<user_id>` HTML 页（含每帖 tags/rating/score JS 元数据）。
 *  - 投票：网页端 JS 端点是 `index.php?page=post&s=vote&id=..&type=up|down`，但实测（带登录 Cookie）
 *    返回空且 dapi score 不变 → 站点投票不可用/未开启；**不实现投票**（canVote=false）。
 *  - 评论：dapi 有 comment 子资源，但**站点前端已不展示评论**、且实测没有 limit 分页
 *    （某被刷屏帖一次返回 9.1 万条 spam）→ 适配器不读取评论（comments 恒空、commentCount=null），
 *    只保留 `has_comments` 布尔（详情解析内部可见）。
 *  - 画师：没有可用的画师实体页（artist 列表空、wiki 关闭）；画师 = tag（tag api `type=1` 为画师），
 *    作品列表用 dapi `tags=<tag>`，作品数用 tag api 的 count。
 *    dapi 列表 item 的 tags 是扁平字符串（无分类），因此**列表情境拿不到作者**（author=null）；
 *    详情页 HTML 的 tag 侧栏有 `tag-type-artist` class，可以精确解析画师。
 *  - 图片/缩略图：`https://tbib.org/images|samples|thumbnails/...` 公开可直连（只需 UA，无 Referer 要求）。
 */
class TbibSite : Site {
    override val id = "tbib"
    override val name = "Furbooru"
    override val color = "#006FFA"
    override val caps = cap(
        Capability.SEARCH, Capability.HOT, Capability.NEW, Capability.TOP,
        Capability.ARTIST, Capability.TAGS, Capability.FAVORITES,
        Capability.LOGIN_PASSWORD, Capability.LOGIN_COOKIE,
    )
    override val loginModes = setOf("password", "cookie")
    override val imageReferer = "https://tbib.org/"
    override val notes = "The Big ImageBoard（tbib.org，Gelbooru 0.2）。匿名可浏览全部内容；登录（账号密码或 Cookie）后可站内收藏，收藏列表可在「站点收藏」里浏览。"
    override val requiresAuthForNsfw = false
    /** 兽圈图片板本身，不需要通用站点的兽圈后置过滤。 */
    override val isGeneral = false

    companion object {
        const val HOST = "tbib.org"
        const val BASE = "https://tbib.org"
        const val DAPI = "$BASE/index.php?page=dapi"
        const val LOGIN_URL = "$BASE/index.php?page=account&s=login&code=00"
        const val ACCOUNT_URL = "$BASE/index.php?page=account&s=home"
        const val AUTOCOMPLETE = "$BASE/autocomplete.php"
        const val FAV_PAGE = "$BASE/index.php?page=favorites&s=view"
        /** dapi 实测 limit 支持到 1000；适配器限制在 200，避免单次响应过大。 */
        private const val MAX_LIMIT = 200
        private const val MAX_PAGE = 1000
        /** 详情页收藏页每页条数（实测 50 条/页，paginator 按 pid=50 递增；帖子列表页才是 42）。 */
        private const val FAV_PAGE_SIZE = 50
        private const val READ_GAP_MS = 400L
        const val NEED_LOGIN_MSG =
            "该操作需要登录 Furbooru（tbib.org）：请到 设置→站点账号→Furbooru 用账号密码登录，或粘贴浏览器 Cookie（user_id=...; pass_hash=...）"
    }

    private val htmlHeaders = mapOf(
        "User-Agent" to Http.UA,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
        "Referer" to "$BASE/",
    )
    private val xmlHeaders = mapOf(
        "User-Agent" to Http.UA,
        "Accept" to "application/xml, text/xml, */*",
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
        "Referer" to "$BASE/",
    )

    // ---------------------------------------------------------------- feed

    override suspend fun feed(
        mode: FeedMode,
        period: Period,
        tag: String?,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
    ): Feed {
        val p = page.coerceIn(1, MAX_PAGE)
        val lim = limit.coerceIn(1, MAX_LIMIT)
        return when (mode) {
            FeedMode.FAVORITES -> favoritesFeed(p, lim, auth, nsfw)
            FeedMode.FOLLOWING -> Feed(site = id, page = p, error = "Furbooru（TBIB）没有关注功能，暂不支持关注流")
            else -> {
                val t = tag?.trim()?.takeIf { it.isNotEmpty() }?.let(::normalizeTag)
                val order = when (mode) {
                    FeedMode.HOT, FeedMode.TOP -> "sort:score:desc" // 站点无时间热度维度：最高分=热门/最高赞
                    else -> null // 默认排序 = id desc（最新发布）
                }
                try {
                    fetchPostFeed(buildTagQuery(t, order, nsfw), p, lim, auth)
                } catch (e: Exception) {
                    Feed(site = id, page = p, error = friendlyError(e))
                }
            }
        }
    }

    /** 组装 dapi tags 参数：用户 tag + 排序 meta + 分级过滤（内部可见，便于单测）。 */
    internal fun buildTagQuery(tag: String?, order: String?, nsfw: Boolean): String {
        val parts = mutableListOf<String>()
        tag?.takeIf { it.isNotEmpty() }?.let { parts += it }
        order?.takeIf { it.isNotEmpty() }?.let { parts += it }
        if (!nsfw) parts += "rating:safe"
        return parts.joinToString(" ")
    }

    // -------------------------------------------------------------- search

    override suspend fun search(
        query: String,
        order: SearchOrder,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
        timeRange: LongRange?,
    ): Feed {
        val q = normalizeTag(query)
        if (q.isEmpty()) return Feed(site = id, page = page, error = "请输入搜索关键词")
        val p = page.coerceIn(1, MAX_PAGE)
        val lim = limit.coerceIn(1, MAX_LIMIT)
        val orderTag = searchOrderTag(order)
        return try {
            var feed = fetchPostFeed(buildTagQuery(q, orderTag, nsfw), p, lim, auth)
            // dapi 没有日期过滤 meta-tag：时间范围用客户端 createdAt 过滤（近似，hasMore 保守）
            if (timeRange != null) {
                val filtered = feed.items.filter { it.createdAt?.let { t -> t in timeRange } == true }
                if (filtered.isNotEmpty()) feed = feed.copy(items = filtered)
            }
            feed
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
    }

    private suspend fun fetchPostFeed(tags: String, page: Int, limit: Int, auth: SiteAuth?): Feed {
        val params = linkedMapOf(
            "s" to "post",
            "q" to "index",
            "limit" to limit.toString(),
            "pid" to (page - 1).toString(),
        )
        if (tags.isNotBlank()) params["tags"] = tags
        val raw = dapi(params, auth, ttl = 120_000)
        val parsed = parsePosts(raw)
        val hasMore = parsed.size >= limit
        return Feed(site = id, items = parsed, page = page, hasMore = hasMore, total = parsePostCount(raw).takeIf { page == 1 })
    }

    // ---------------------------------------------------------------- post

    override suspend fun post(id: String, auth: SiteAuth?): PostDetail {
        val pid = extractPostId(id) ?: throw ApiException("bad_id", "无效的 Furbooru 作品 id")
        val raw = try {
            dapi(linkedMapOf("s" to "post", "q" to "index", "id" to pid), auth, ttl = 60_000)
        } catch (e: Exception) {
            throw ApiException("post_failed", friendlyError(e))
        }
        val item = parsePosts(raw).firstOrNull() ?: throw ApiException("not_found", "Furbooru 作品不存在或已被删除")
        // 画师：列表 item 的 tags 无分类，只有详情页 HTML 的 tag 侧栏有 tag-type-artist
        val artistTags = runCatching {
            val html = http("$BASE/index.php?page=post&s=view&id=$pid", auth, ttl = 120_000)
            parseArtistTags(html)
        }.getOrDefault(emptyList())
        val artist = artistTags.firstOrNull()
        val withAuthor = if (artist != null) {
            item.copy(
                author = Author(
                    name = artist,
                    id = artist,
                    url = "$BASE/index.php?page=post&s=list&tags=${Http.enc(artist)}",
                ),
            )
        } else item
        // 评论：站点 dapi 无 limit/分页且前端不展示评论（spam 洪水），不读取 → comments 恒空。
        // commentCount 站点不提供（只有 has_comments 布尔），保持 null。
        val finalItem = withAuthor
        val fullUrl = parsePostFileUrl(raw)
        val images = if (fullUrl != null) {
            listOf(
                ImageRef(
                    thumbnail = finalItem.thumbnail,
                    sample = finalItem.preview,
                    full = img(this.id, fullUrl) ?: fullUrl,
                    width = finalItem.width,
                    height = finalItem.height,
                ),
            )
        } else emptyList()
        return PostDetail(
            item = finalItem,
            descriptionHtml = null,
            descriptionText = null,
            images = images,
            sources = parseSources(raw),
            comments = emptyList(),
            novel = null,
        )
    }

    // -------------------------------------------------------------- artist

    override suspend fun artist(name: String, page: Int, auth: SiteAuth?): ArtistProfile {
        val tag = normalizeArtist(name)
        if (tag.isEmpty()) throw ApiException("bad_artist", "缺少画师名")
        val p = page.coerceIn(1, MAX_PAGE)
        // tag api 给出类型（1=artist）与作品数；画的 tag 不存在时返回空
        val tagInfo = runCatching { fetchTagInfo(tag, auth) }.getOrNull()
            ?: throw ApiException("artist_not_found", "未找到 Furbooru 标签「$tag」（可能不是画师或标签名不同）")
        if (!tagInfo.found) {
            throw ApiException("artist_not_found", "未找到 Furbooru 标签「$tag」（可能不是画师或标签名不同）")
        }
        val feed = try {
            fetchPostFeed(tag, p, 30, auth)
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
        if (feed.items.isEmpty() && feed.error != null) throw ApiException("artist_failed", feed.error ?: "画师作品加载失败")
        val tagUrl = "$BASE/index.php?page=post&s=list&tags=${Http.enc(tag)}"
        val stats = LinkedHashMap<String, String>()
        tagInfo.count?.let { stats["作品数"] = it.toString() }
        stats["标签类型"] = if (tagInfo.type == 1) "画师" else "通用标签"
        return ArtistProfile(
            site = id,
            author = Author(name = tag, id = tag, url = tagUrl),
            bio = null,
            stats = stats,
            feed = feed,
            links = listOf(NamedLink("Furbooru 标签页", tagUrl)),
        )
    }

    // ---------------------------------------------------------- tagSuggest

    override suspend fun tagSuggest(q: String): List<TagSuggestion> {
        val query = q.trim()
        if (query.isEmpty()) return emptyList()
        return try {
            Http.throttle(HOST, READ_GAP_MS)
            val raw = Http.textCached(
                "$AUTOCOMPLETE?q=${Http.enc(query)}",
                xmlHeaders + ("Accept" to "application/json, text/html, */*"),
                ttlMs = 300_000,
            )
            parseTagSuggest(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    internal fun parseTagSuggest(raw: String): List<TagSuggestion> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonArray ?: return emptyList()
        return root.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val value = o.str("value") ?: return@mapNotNull null
            val label = o.str("label")
            val count = label?.let { l -> Regex("""\((\d+)\)\s*$""").find(l)?.groupValues?.getOrNull(1)?.toIntOrNull() }
            TagSuggestion(name = decodeHtml(value), count = count)
        }.filter { it.name.isNotBlank() }
    }

    // ---------------------------------------------------------------- auth

    /**
     * 账号密码登录：POST 网页登录表单，捕获 `user_id` / `pass_hash` Cookie 后持久化。
     * 站点没有 API Key 体系；Cookie 有效期很长（pass_hash 是登录令牌），登录后可站内收藏。
     */
    override suspend fun login(username: String, password: String): SiteAuth? {
        val user = username.trim()
        val pass = password
        if (user.isEmpty() || pass.isEmpty()) throw ApiException("credential_required", "请填写 Furbooru（tbib.org）用户名和密码")
        val form = mapOf("user" to user, "pass" to pass, "submit" to "Log in")
        val cookie = try {
            postLogin(form)
        } catch (e: Exception) {
            throw ApiException("network", "登录请求失败：${e.message ?: "网络错误"}")
        }
        if (cookie.isNullOrBlank()) {
            throw ApiException("unauthorized", "Furbooru 登录失败：用户名或密码错误（或站点登录验证码开启），请重试")
        }
        val auth = SiteAuth(username = user, cookie = cookie, displayName = user)
        if (!validate(auth)) {
            throw ApiException("unauthorized", "Furbooru 登录失败：用户名或密码错误，请重试")
        }
        return auth
    }

    override suspend fun validate(auth: SiteAuth): Boolean {
        val cookie = authCookie(auth) ?: return false
        return try {
            val html = Http.text(ACCOUNT_URL, htmlHeaders, cookie)
            isLoggedInHtml(html)
        } catch (_: Exception) {
            false
        }
    }

    /** 网页登录 POST：不跟随重定向，捕获 Set-Cookie（user_id + pass_hash）。 */
    private suspend fun postLogin(form: Map<String, String>): String? = withContext(Dispatchers.IO) {
        val client = Http.client.newBuilder().followRedirects(false).build()
        val body = form.entries.joinToString("&") { (k, v) -> Http.enc(k) + "=" + Http.enc(v) }
        val headers = htmlHeaders + mapOf(
            "Content-Type" to "application/x-www-form-urlencoded",
            "Referer" to LOGIN_URL,
        )
        val req = Http.buildRequest(LOGIN_URL, headers, method = "POST", body = body.toRequestBody())
        client.newCall(req).execute().use { resp ->
            val cookies = resp.headers.values("Set-Cookie")
                .mapNotNull { it.substringBefore(';').trim().takeIf { c -> c.contains('=') } }
                .distinct()
            val pair = cookies.joinToString("; ")
            if (pair.contains("user_id=") && pair.contains("pass_hash=")) pair else null
        }
    }

    // ------------------------------------------------------------ favorites

    /**
     * 站内收藏流：`index.php?page=favorites&s=view&id=<user_id>&pid=<page-1>`（HTML 页）。
     * 需要登录 Cookie；每帖数据在页面内嵌 JS `posts[<id>] = {'tags':'..','rating':'..','score':n,'user':'..'}`，
     * 缩略图在 `<img src=".../thumbnails/...">`，无收藏数/浏览数（站点不提供）。
     */
    private suspend fun favoritesFeed(page: Int, limit: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        val cookie = authCookie(auth)
            ?: return Feed(site = id, page = page, error = NEED_LOGIN_MSG)
        val uid = parseUidFromCookie(cookie)
            ?: return Feed(site = id, page = page, error = "Furbooru 登录 Cookie 不完整（缺少 user_id），请重新登录")
        return try {
            val p = page.coerceIn(1, MAX_PAGE)
            val html = http("$FAV_PAGE&id=$uid&pid=${(p - 1) * FAV_PAGE_SIZE}", auth, ttl = 60_000)
            parseFavoritesPage(html, p, limit, nsfw)
        } catch (e: Exception) {
            Feed(site = id, page = page, error = friendlyError(e))
        }
    }

    internal fun parseFavoritesPage(html: String, page: Int, limit: Int, nsfw: Boolean): Feed {
        val doc = runCatching { Jsoup.parse(html) }.getOrNull()
            ?: return Feed(site = id, page = page, error = "Furbooru 收藏页解析失败")
        // 每帖元数据（tags/rating/score/user）
        val meta = LinkedHashMap<String, FavMeta>()
        for (m in PAGE_POSTS_REGEX.findAll(html)) {
            val pid = m.groupValues[1]
            val tags = java.net.URLDecoder.decode(m.groupValues[2], "UTF-8")
                .split(Regex("\\s+")).filter { it.isNotBlank() }
            val rating = mapRating(m.groupValues[3])
            val score = m.groupValues[4].toIntOrNull()
            val user = runCatching { java.net.URLDecoder.decode(m.groupValues[5], "UTF-8") }.getOrNull()
            meta[pid] = FavMeta(tags, rating, score, user)
        }
        // 缩略图 id → url（收藏页的 <img> 没有直接 post 链接，id 在缩略图 URL 的 ?<postId> 查询串里）
        val thumbs = LinkedHashMap<String, String>()
        for (m in IMG_SRC_REGEX.findAll(html)) {
            val src = m.groupValues[1]
            if (src.isBlank()) continue
            val pid = Regex("""\?(\d+)""").find(src)?.groupValues?.getOrNull(1) ?: continue
            thumbs.putIfAbsent(pid, absoluteUrl(src))
        }
        var items = meta.mapNotNull { (pid, mm) ->
            val thumb = thumbs[pid] ?: return@mapNotNull null
            Item(
                site = id,
                id = pid,
                url = "$BASE/index.php?page=post&s=view&id=$pid",
                title = null,
                // 收藏页 JS 元数据带上传者昵称（可能为 Anonymous），预览卡可显示作者名
                author = mm.user?.takeIf { it.isNotBlank() }?.let { Author(name = it) },
                thumbnail = img(id, thumb),
                preview = img(id, thumb),
                width = null,
                height = null,
                rating = mm.rating,
                tags = mm.tags,
                score = mm.score,
                favCount = null,
                commentCount = null,
                viewCount = null,
                pageCount = 1,
                createdAt = null,
                kind = "image",
                excerpt = null,
            )
        }
        if (!nsfw) items = items.filter { !ratingIsNsfw(it.rating) }
        // 本页满 50 条，或页面出现下一页 paginator 链接 → 认为还有更多
        val hasMore = meta.size >= FAV_PAGE_SIZE || doc.selectFirst("#paginator a[href*=pid]") != null
        return Feed(site = id, items = items.take(limit), page = page, hasMore = hasMore)
    }

    private data class FavMeta(val tags: List<String>, val rating: String?, val score: Int?, val user: String?)

    // ------------------------------------------------------------ 站内互动

    /**
     * 互动状态（只读、低成本）：
     *  - 未登录：**不发网络请求**，直接返回 canFav=true（按钮常显，点按由 [interact] 给中文登录引导）；
     *  - 已登录：只读「我的收藏」第 1 页（HTML，50 条）判断收藏状态：
     *      命中 → faved=true；本页未满且没命中 → faved=false；本页满且没命中 → faved=null（未知，不误判）；
     *  - 站点投票功能不可用（见类注释）→ canVote/canVoteDown=false；没有关注/点赞概念。
     *
     * 说明：不在这里查 dapi 分数（详情页 item.score 已有，UI 会优先用 item.score），
     * 避免每次打开详情都多打一次 dapi 请求（站点慢时 2 个串行请求会拖到 10s+）。
     */
    override suspend fun actionState(id: String, auth: SiteAuth?): ActionState? {
        val pid = extractPostId(id) ?: return null
        val cookie = authCookie(auth)
            ?: return ActionState(site = this.id, id = pid, canFav = true)
        val faved = runCatching { favoriteState(pid, cookie) }.getOrNull()
        return ActionState(
            site = this.id,
            id = pid,
            faved = faved,
            favoriteCount = null,
            canFav = true,
            canVote = false,
            canVoteDown = false,
            canFollow = false,
            canLike = false,
        )
    }

    /**
     * 收藏状态（内部可见，便于离线单测）：收藏页第 1 页。
     * 返回 true=已收藏 / false=确定没收藏 / null=不确定（第 1 页已满 50 条且没命中）。
     */
    internal suspend fun favoriteState(pid: String, cookie: String): Boolean? {
        val uid = parseUidFromCookie(cookie) ?: return null
        // 不用 Http 缓存：互动返回后要拿到最新收藏页
        Http.throttle(HOST, READ_GAP_MS)
        val html = Http.text("$FAV_PAGE&id=$uid&pid=0", htmlHeaders, cookie)
        return parseFavoriteState(html, pid)
    }

    internal fun parseFavoriteState(html: String, pid: String): Boolean? {
        if (html.isBlank()) return null // 页面没拿到 → 未知，不误判
        val ids = parsedFavoriteIds(html)
        if (ids.contains(pid)) return true
        return if (ids.size >= FAV_PAGE_SIZE) null else false
    }

    /** 收藏页里的收藏 post id（按页面顺序）；解析失败返回空。 */
    internal fun parsedFavoriteIds(html: String): List<String> {
        if (html.isBlank()) return emptyList()
        val ids = LinkedHashSet<String>()
        PAGE_POSTS_REGEX.findAll(html).forEach { ids += it.groupValues[1] }
        if (ids.isEmpty()) {
            // 兼容收藏页结构变化：从缩略图 URL 的 ?<postId> 兜底
            IMG_SRC_REGEX.findAll(html).forEach { m ->
                Regex("""\?(\d+)""").find(m.groupValues[1])?.groupValues?.getOrNull(1)?.let { ids += it }
            }
        }
        return ids.toList()
    }

    /**
     * 站内互动：
     *  - fav_add：`GET /public/addfav.php?id=<postId>`（1=已在收藏 / 2=未登录 / 3=添加成功）；
     *  - fav_remove：`GET /index.php?page=favorites&s=delete&id=<postId>`；
     *  - 其余（投票/关注/点赞）站点不可用 → 明确中文错误。
     * 成功后直接返回新状态（不再二次请求站点；收藏页缓存 TTL 也足够短）。
     */
    override suspend fun interact(id: String, action: String, auth: SiteAuth?): ActionState? {
        val pid = extractPostId(id) ?: throw ApiException("bad_id", "无效的 Furbooru 作品 id")
        val cookie = authCookie(auth) ?: throw ApiException("unauthorized", NEED_LOGIN_MSG)
        Http.throttle(HOST, READ_GAP_MS)
        val faved: Boolean = when (action) {
            "fav_add" -> {
                val raw = Http.text("$BASE/public/addfav.php?id=$pid", htmlHeaders, cookie).trim()
                if (raw.contains("2")) throw ApiException("unauthorized", NEED_LOGIN_MSG)
                true
            }
            "fav_remove" -> {
                val html = Http.text("$BASE/index.php?page=favorites&s=delete&id=$pid", htmlHeaders, cookie)
                if (html.contains("You are not logged in", ignoreCase = true)) {
                    throw ApiException("unauthorized", NEED_LOGIN_MSG)
                }
                false
            }
            "vote_up", "vote_down", "unvote", "like", "unlike", "follow", "unfollow" ->
                throw ApiException(
                    "unsupported",
                    "Furbooru 暂不支持该操作：站点投票未开启，也没有关注/点赞功能（收藏可用）",
                )
            else -> throw ApiException("unsupported", "Furbooru 不支持该操作：$action")
        }
        return ActionState(
            site = this.id,
            id = pid,
            faved = faved,
            favoriteCount = null,
            canFav = true,
            canVote = false,
            canVoteDown = false,
            canFollow = false,
            canLike = false,
        )
    }

    // --------------------------------------------------------------- HTTP

    private suspend fun dapi(params: Map<String, String>, auth: SiteAuth?, ttl: Long): String {
        val url = buildString {
            append(DAPI)
            for ((k, v) in params) append('&').append(k).append('=').append(Http.enc(v))
        }
        return http(url, auth, ttl)
    }

    private suspend fun http(url: String, auth: SiteAuth?, ttl: Long): String {
        Http.throttle(HOST, READ_GAP_MS)
        val cookie = authCookie(auth)
        val accepts = if (url.contains("page=dapi") || url.contains("page=comment")) xmlHeaders else htmlHeaders
        return Http.textCached(url, accepts, ttlMs = ttl, cookie = cookie)
    }

    // ------------------------------------------------------------ parsing

    private fun xml(raw: String): Document = Jsoup.parse(raw, "", Parser.xmlParser())

    internal fun parsePosts(raw: String): List<Item> =
        runCatching { xml(raw).select("post").mapNotNull(::parsePostElement) }.getOrDefault(emptyList())

    private fun parsePostElement(el: org.jsoup.nodes.Element): Item? {
        val pid = el.attr("id").takeIf { it.isNotBlank() } ?: return null
        val fileUrl = el.attr("file_url").ifBlank { null }
        val sampleUrl = el.attr("sample_url").ifBlank { null }
        val previewUrl = el.attr("preview_url").ifBlank { null }
        val ext = fileUrl?.substringBefore('?')?.substringAfterLast('.', "")?.lowercase().orEmpty()
        val isVideo = ext in setOf("mp4", "webm", "mov")
        val createdAt = parseCreatedAt(el.attr("created_at"))
            ?: el.attr("change").toLongOrNull()?.let { it * 1000 }
        return Item(
            site = id,
            id = pid,
            url = "$BASE/index.php?page=post&s=view&id=$pid",
            title = null,
            author = null, // 列表 tags 无分类，作者只能在详情页解析
            thumbnail = img(id, previewUrl ?: sampleUrl ?: fileUrl),
            preview = img(id, sampleUrl ?: previewUrl ?: fileUrl),
            width = el.attr("width").toIntOrNull(),
            height = el.attr("height").toIntOrNull(),
            rating = mapRating(el.attr("rating")),
            tags = el.attr("tags").split(Regex("\\s+")).filter { it.isNotBlank() },
            score = el.attr("score").toIntOrNull(),
            favCount = null,
            commentCount = null,
            viewCount = null,
            pageCount = 1,
            createdAt = createdAt,
            kind = if (isVideo) "video" else "image",
            excerpt = null,
        )
    }

    private fun parsePostCount(raw: String): Int? =
        runCatching { xml(raw).selectFirst("posts")?.attr("count")?.toIntOrNull() }.getOrNull()

    internal fun parseHasComments(raw: String): Boolean =
        runCatching { xml(raw).selectFirst("post")?.attr("has_comments") == "true" }.getOrDefault(false)

    internal fun parsePostFileUrl(raw: String): String? =
        runCatching { xml(raw).selectFirst("post")?.attr("file_url")?.ifBlank { null } }.getOrNull()

    internal fun parseSources(raw: String): List<String> =
        runCatching {
            xml(raw).selectFirst("post")?.attr("source").orEmpty()
                .split(Regex("\\s+"))
                .map { it.trim() }
                .filter { it.startsWith("http") }
                .distinct()
        }.getOrDefault(emptyList())

    /** 详情页 HTML tag 侧栏里的画师标签（`tag-type-artist` class）；没有则空。 */
    internal fun parseArtistTags(html: String): List<String> {
        val doc = runCatching { Jsoup.parse(html) }.getOrNull() ?: return emptyList()
        return doc.select("#tag-sidebar li.tag-type-artist a, li.tag-type-artist a")
            .mapNotNull { a -> a.text().trim().takeIf { it.isNotBlank() } }
            .distinct()
    }

    internal data class TagInfo(val name: String, val type: Int?, val count: Int?, val found: Boolean)

    internal fun parseTagInfo(raw: String): TagInfo? {
        val el = runCatching { xml(raw).selectFirst("tag") }.getOrNull() ?: return null
        val name = el.attr("name").takeIf { it.isNotBlank() } ?: return null
        return TagInfo(
            name = name,
            type = el.attr("type").toIntOrNull(),
            count = el.attr("count").toIntOrNull(),
            found = true,
        )
    }

    private suspend fun fetchTagInfo(name: String, auth: SiteAuth?): TagInfo {
        Http.throttle(HOST, READ_GAP_MS)
        val raw = Http.textCached(
            "$DAPI&s=tag&q=index&name=${Http.enc(name)}&limit=10",
            xmlHeaders,
            ttlMs = 300_000,
            cookie = authCookie(auth),
        )
        return parseTagInfo(raw) ?: TagInfo(name, null, null, found = false)
    }

    // ------------------------------------------------------------ helpers

    internal fun normalizeTag(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("#")) s = s.substring(1)
        if (s.startsWith("http", ignoreCase = true)) {
            Regex("""[?&]tags=([^&]+)""").find(s)?.let { m ->
                s = runCatching { java.net.URLDecoder.decode(m.groupValues[1], "UTF-8") }
                    .getOrDefault(m.groupValues[1])
            }
            s = s.replace('+', ' ').trim()
        }
        return s
    }

    internal fun normalizeArtist(raw: String): String {
        var s = normalizeTag(raw)
        if (s.startsWith("artist:", ignoreCase = true)) s = s.substringAfter(':').trim()
        s = s.substringAfterLast('/').trim().replace(' ', '_')
        return s
    }

    internal fun extractPostId(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        t.toLongOrNull()?.let { return it.toString() }
        Regex("""[?&]id=(\d{1,12})""").find(t)?.let { return it.groupValues[1] }
        return Regex("""(\d{1,12})""").find(t)?.groupValues?.getOrNull(1)
    }

    internal fun mapRating(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        "s", "safe", "general" -> "safe"
        "q", "questionable" -> "questionable"
        "e", "explicit", "adult" -> "explicit"
        null, "" -> null
        else -> normRating(raw)
    }

    private fun parseCreatedAt(raw: String): Long? {
        if (raw.isBlank()) return null
        return try {
            val fmt = SimpleDateFormat("EEE MMM dd HH:mm:ss Z yyyy", Locale.ENGLISH)
            fmt.parse(raw)?.time
        } catch (_: Exception) {
            epochOf(raw)
        }
    }

    private fun absoluteUrl(src: String): String = when {
        src.startsWith("//") -> "https:$src"
        src.startsWith("http") -> src
        src.startsWith("/") -> "$BASE$src"
        else -> "$BASE/$src"
    }

    internal fun decodeHtml(s: String): String = Jsoup.parse(s).text()

    private fun authCookie(auth: SiteAuth?): String? =
        auth?.let { it.cookie ?: it.extra["cookie"] }?.trim()?.takeIf { it.isNotBlank() }

    internal fun parseUidFromCookie(cookie: String): String? =
        Regex("""(?:^|;\s*)user_id=(\d+)""").find(cookie)?.groupValues?.getOrNull(1)

    internal fun isLoggedInHtml(html: String): Boolean {
        val t = html.lowercase()
        if (t.contains("you are not logged in")) return false
        return t.contains("logout") || t.contains("you have mail")
    }

    private fun friendlyError(e: Exception): String {
        if (e is ApiException) {
            return when (e.code) {
                "network" -> "Furbooru 网络请求失败：${e.message ?: "请检查网络"}"
                "http_403" -> "Furbooru 拒绝访问（可能触发站点风控），请稍后再试"
                "http_429" -> "Furbooru 请求过于频繁，请稍后再试"
                "http_5xx" -> "Furbooru 服务器错误，请稍后再试"
                else -> e.message ?: "Furbooru 请求失败"
            }
        }
        return "Furbooru 请求失败：${e.message ?: "网络错误"}"
    }

    /** Gelbooru 0.2 没有 relevance 排序：RELEVANCE 用默认（最新），POPULAR 用 score，NEW 用默认。 */
    internal fun searchOrderTag(order: SearchOrder): String? = when (order) {
        SearchOrder.POPULAR -> "sort:score:desc"
        SearchOrder.NEW, SearchOrder.RELEVANCE -> null
    }

    private val IMG_SRC_REGEX = Regex("""<img[^>]+src="([^"]+)"""")

    // 收藏页内嵌 JS：posts[<id>] = {'tags':'a%20b'.split(/ /g), 'rating':'Questionable', 'score':0, 'user':'Anonymous'}
    private val PAGE_POSTS_REGEX = Regex(
        """posts\[(\d+)\]\s*=\s*\{'tags':'([^']*)'(?:\.split\([^)]*\))?,\s*'rating':'([^']*)',\s*'score':(-?\d+),\s*'user':'([^']*)'\}""",
    )

    // ------------------------------------------------------- json/xml utils

    private fun JsonObject.str(key: String): String? {
        val v = get(key)
        if (v is JsonNull) return null
        return (v as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
    }
}
