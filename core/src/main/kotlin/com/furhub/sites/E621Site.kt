// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.*
import com.furhub.site.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.util.Base64
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * e621 官方 JSON API 适配器。
 * recon 文档：docs/site-research/e621.md
 *
 * 注意（2026-12 实测，新版 API）：
 *  - `GET /posts.json` 返回**裸 JSON 数组**（旧文档说 {posts:[...]}，已变）
 *  - `GET /posts/{id}.json` 返回**裸 post 对象**
 *  - post.tags 是**扁平字符串数组**（无分类），文件在 files.{original,preview,sample}
 *  - 必须带可识别 UA，否则 403；limit<=320，page<=750（越界 410）
 */
class E621Site : Site {
    override val id = "e621"
    override val name = "e621"
    override val color = "#1B4D3E"
    override val caps = cap(
        Capability.SEARCH, Capability.HOT, Capability.NEW, Capability.TOP,
        Capability.ARTIST, Capability.TAGS, Capability.APIKEY, Capability.FOLLOWING, Capability.FAVORITES,
    )
    override val loginModes = setOf("apikey")
    override val notes = "匿名可浏览；填 用户名 + API Key 后可收藏/投票、关注画师（标签订阅）与查看关注流。必须带描述性 UA。"

    companion object {
        const val HOST = "e621.net"
        const val BASE = "https://e621.net"
        const val API_UA = "FurHub/1.0 (by furhub)"
        private const val MAX_LIMIT = 320
        private const val MAX_PAGE = 750
        /** e621 官方限流：硬限 2 req/s，建议持续 ≤1 req/s；读请求 550ms、写操作 1000ms 间隔。 */
        private const val READ_GAP_MS = 550L
        private const val WRITE_GAP_MS = 1000L
        const val NEED_API_KEY_MSG =
            "请先到 设置→站点账号→e621 填写 用户名 + API Key（并确保账号 Account → My profile 已开启 API Access）"

        /**
         * 评论上限：/comments.json 单页最多 320 条（2026-12 实测 limit=320 可返回 320 条）。
         * 楼中楼的父评论可能在更早的评论里，一次多拿一些能显著提高「引用→父评论」的命中率
         * （实测某 296 条评论的帖子：limit=100 只能匹配 14/39 条引用，limit=320 可匹配 68/82）。
         */
        private const val COMMENT_LIMIT = 320

        /** 批量头像请求的 chunk 大小（users.json?search[id]=a,b,c 与 posts.json?tags=id:a,b,c 实测 100 个 id 可用）。 */
        private const val AVATAR_BATCH = 100
        /** 详情页一次最多解析多少个用户的头像（上传者 + 评论者），避免极端帖子打太多请求。 */
        private const val MAX_DETAIL_AVATAR_USERS = 150
        /** 列表页一次最多解析多少个上传者的头像（批量 2 请求 + 内存缓存）。 */
        private const val MAX_LIST_AVATAR_USERS = 40
        /** 列表头像补齐的时间预算：超时就放弃，绝不拖慢列表主体。 */
        private const val LIST_AVATAR_BUDGET_MS = 4_500L
        private const val DETAIL_AVATAR_BUDGET_MS = 5_000L

        /** 评论正文里的引用块（e621 回复 = 引用对方评论）：`[quote]"name":/users/123 said: ...[/quote]`。 */
        private val QUOTE_BLOCK_RE = Regex(
            """\[quote\]\s*(?:"|&quot;)?([^"\]]*?)(?:"|&quot;)?\s*:?\s*/users/(\d+)\s+said:\s*\n?(.*?)\[/quote\]""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        private val QUOTE_STRIP_RE = Regex("""\[quote\].*?\[/quote\]""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        /** 楼中楼最大层级（防止脏数据造成无限递归；UI 也只展示到 3 层）。 */
        private const val MAX_COMMENT_DEPTH = 10
    }

    // -------------------------------------------------- 头像缓存（进程内）
    // 头像 post 的 preview URL 只由文件 md5 决定，永不变；用户 → 头像 post id 也很少变。
    // 缓存让「同一批评论者/上传者」的第二次详情/列表加载不再重复请求（e621 限流严格）。
    private val userAvatarIdCache = ConcurrentHashMap<Long, Long>()
    private val userAvatarMissing = Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())
    private val avatarPostCache = ConcurrentHashMap<Long, String>()
    private val avatarPostMissing = Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())

    private val jsonHeaders = mapOf(
        "User-Agent" to API_UA,
        "Accept" to "application/json",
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
        return try {
            when (mode) {
                FeedMode.FAVORITES -> favoritesFeed(p, lim, auth, nsfw)
                FeedMode.FOLLOWING -> subscriptionsFeed(p, lim, auth, nsfw)
                else -> {
                    val q = buildFeedQuery(mode, period, tag, nsfw)
                    fetchFeed(q, p, lim, auth)
                }
            }
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
    }

    /** 组装 /posts.json 的 tags 参数（内部可见，便于单测）。 */
    internal fun buildFeedQuery(mode: FeedMode, period: Period, tag: String?, nsfw: Boolean): String {
        val parts = mutableListOf<String>()
        when (mode) {
            FeedMode.HOT -> parts += "order:hotness"
            FeedMode.TOP -> parts += "order:score"
            FeedMode.NEW -> parts += "order:date"
            FeedMode.FOLLOWING, FeedMode.FAVORITES -> Unit
        }
        tag?.trim()?.takeIf { it.isNotEmpty() }?.let { t ->
            // 用户可能直接点画师 tag / 带 rating: 的标签，原样拼接（空格=AND）
            if (t != "-") parts += normalizeUserQuery(t)
        }
        dateRange(period)?.let { (from, to) -> parts += "date:$from..$to" }
        if (!nsfw) parts += "rating:s"
        return parts.joinToString(" ")
    }

    private fun dateRange(period: Period): Pair<String, String>? {
        if (period == Period.ALL) return null
        val now = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
        val days = when (period) {
            Period.DAY -> 1L
            Period.WEEK -> 7L
            Period.MONTH -> 30L
            Period.ALL -> return null
        }
        return now.minusDays(days).toString() to now.toString()
    }

    /**
     * /posts.json 列表 URL。
     * 关键修复（2026-12 实测）：必须带 `mode=extended`，否则 post.tags 只是扁平字符串数组，
     * 无法区分画师标签；extended 模式下 tags 是 `{general, artist, copyright, character, species...}`
     * 分类对象，详情页/列表才能用 `tags.artist` 精确定位画师（root cause 见 artist() 注释）。
     */
    internal fun buildPostsUrl(query: String, page: Int, limit: Int): String = buildString {
        append(BASE).append("/posts.json?tags=").append(Http.enc(query))
        append("&limit=").append(limit).append("&page=").append(page)
        append("&mode=extended")
    }

    private suspend fun fetchFeed(query: String, page: Int, limit: Int, auth: SiteAuth?): Feed {
        val body = fetch(buildPostsUrl(query, page, limit), auth, ttl = 120_000)
        var items = parsePosts(body)
        // 列表作者头像：uploader_id → 批量用户/头像 post（2 个批量请求，命中进程内缓存后 0 请求；失败静默忽略）
        items = enrichListAvatars(items, body, auth)
        val hasMore = items.size >= limit && page < MAX_PAGE
        return Feed(site = id, items = items, page = page, hasMore = hasMore)
    }

    /**
     * 列表补作者头像（尽力而为）：
     *  - post JSON 里有 `uploader_id`（数字），批量 users.json 拿 avatar_id，再批量 posts.json 拿 preview；
     *  - 作者卡当前展示的是画师 tag 名（没有头像字段），这里用上传者头像兜底（与详情页作者卡策略一致）；
     *  - 有 4.5s 时间预算 + 进程内缓存，超时/失败直接返回原始 items，绝不影响列表主体。
     */
    private suspend fun enrichListAvatars(items: List<Item>, rawJson: String, auth: SiteAuth?): List<Item> {
        if (items.isEmpty()) return items
        if (items.none { it.author != null && it.author?.avatar == null }) return items
        return try {
            val uploaderByPost = parseUploaderIdsByPost(rawJson)
            if (uploaderByPost.isEmpty()) return items
            val uploaderIds = items.asSequence()
                .filter { it.author != null && it.author?.avatar == null }
                .mapNotNull { uploaderByPost[it.id] }
                .distinct()
                .take(MAX_LIST_AVATAR_USERS)
                .toList()
            if (uploaderIds.isEmpty()) return items
            val avatars = withTimeoutOrNull(LIST_AVATAR_BUDGET_MS) { resolveUserAvatars(uploaderIds, auth) }
                ?: return items
            applyUploaderAvatars(items, uploaderByPost, avatars)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            items
        }
    }

    /** 纯函数：把 uploader 头像写进列表条目（内部可见，便于离线单测）。 */
    internal fun applyUploaderAvatars(
        items: List<Item>,
        uploaderByPost: Map<String, Long>,
        avatarByUser: Map<Long, String>,
    ): List<Item> {
        if (avatarByUser.isEmpty() || uploaderByPost.isEmpty()) return items
        return items.map { item ->
            val uploader = uploaderByPost[item.id] ?: return@map item
            val avatar = avatarByUser[uploader] ?: return@map item
            val author = item.author ?: return@map item
            if (author.avatar != null) item else item.copy(author = author.copy(avatar = avatar))
        }
    }

    /** 列表原始 JSON 里每篇 post 的 uploader 数字 id（`{postId: uploaderId}`），用于批量补头像。 */
    internal fun parseUploaderIdsByPost(raw: String): Map<String, Long> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyMap()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["posts"] as? JsonArray) ?: (root["favorites"] as? JsonArray) ?: return emptyMap()
            else -> return emptyMap()
        }
        val out = LinkedHashMap<String, Long>()
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            val pid = o.long("id")?.toString() ?: continue
            val uploader = o.long("uploader_id") ?: o.str("uploader_id")?.toLongOrNull() ?: continue
            if (uploader > 0) out[pid] = uploader
        }
        return out
    }

    /**
     * 收藏流：GET /favorites.json（返回当前认证用户的收藏，新版 API 支持 limit/page/mode）。
     * 排序为站点默认（最近收藏在前，官方 API 未提供排序参数）；`nsfw=false` 时客户端过滤掉非 safe 分级。
     * 无凭据返回结构化中文引导；凭据失效 401 转为「API Key 无效」提示。
     */
    private suspend fun favoritesFeed(page: Int, limit: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        if (!hasApiKey(auth)) {
            return Feed(site = id, page = page, error = "查看 e621 收藏需要在设置中填写 用户名 + API Key（${NEED_API_KEY_MSG.removePrefix("请先到 ")})")
        }
        return try {
            var body = fetch("$BASE/favorites.json?limit=$limit&page=$page&mode=extended", auth, ttl = 60_000)
            var items = runCatching { parsePosts(body) }.getOrDefault(emptyList())
            if (items.isEmpty() && body.startsWith("{")) {
                // 个别部署可能不接受 mode=extended：退回 basic（画师名会退化为 uploader，仅兜底）
                body = fetch("$BASE/favorites.json?limit=$limit&page=$page", auth, ttl = 60_000)
                items = parsePosts(body)
            }
            items = enrichListAvatars(items, body, auth)
            val total = items.size
            val visible = if (nsfw) items else items.filter { it.rating == null || it.rating == "safe" }
            Feed(site = id, page = page, items = visible, hasMore = total >= limit)
        } catch (e: ApiException) {
            if (e.code == "http_401") Feed(site = id, page = page, error = "e621 登录凭据无效（API Key 可能已失效），请在设置中重新填写")
            else Feed(site = id, page = page, error = friendlyError(e))
        } catch (e: Exception) {
            Feed(site = id, page = page, error = friendlyError(e))
        }
    }

    // ------------------------------------------------------ 关注流/标签订阅

    /**
     * 关注流：e621 的「关注画师」= artist tag 订阅，帖子支持 `search:subscriptions` 元标签：
     * `GET /posts.json?tags=search:subscriptions order:date&limit&page`（需 Basic auth）。
     * 实测匿名该元标签返回 200 + 空数组；带无效凭据 401。
     */
    private suspend fun subscriptionsFeed(page: Int, limit: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        if (!hasApiKey(auth)) return Feed(site = id, page = page, error = NEED_API_KEY_MSG)
        return try {
            val body = fetch(buildPostsUrl(buildSubscriptionsQuery(nsfw), page, limit), auth, ttl = 120_000)
            var items = parsePosts(body)
            items = enrichListAvatars(items, body, auth)
            Feed(site = id, items = items, page = page, hasMore = items.size >= limit && page < MAX_PAGE)
        } catch (e: Exception) {
            Feed(site = id, page = page, error = friendlyError(e))
        }
    }

    internal data class TagSubscription(val id: String, val tagName: String)

    /** 解析 GET /tag_subscriptions.json（OpenAPI：数组，字段 tag_name；防御式兼容 name/tag）。 */
    internal fun parseSubscriptions(raw: String): List<TagSubscription> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["tag_subscriptions"] as? JsonArray)
                ?: (root["subscriptions"] as? JsonArray)
                ?: JsonArray(emptyList())
            else -> return emptyList()
        }
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val name = o.str("tag_name") ?: o.str("name") ?: o.str("tag") ?: return@mapNotNull null
            val id = o.long("id")?.toString() ?: return@mapNotNull null
            TagSubscription(id = id, tagName = name)
        }
    }

    /** 关注候选标签：`wolfblade` → `wolfblade_(artist)`，失败再退 `wolfblade`；已带后缀则原样。 */
    internal fun followCandidates(raw: String): List<String> {
        var s = raw.trim()
        if (s.isEmpty()) return emptyList()
        if (s.contains("tags=")) {
            s = s.substringAfter("tags=").substringBefore('&')
            s = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
        } else if (s.contains("/")) {
            s = s.substringAfterLast('/').trim()
        }
        if (s.startsWith("artist:", ignoreCase = true)) s = s.substringAfter(':').trim()
        s = s.replace(' ', '_').lowercase()
        if (s.isEmpty()) return emptyList()
        if (s.endsWith("_(artist)")) return listOf(s)
        return listOf("${s}_(artist)", s)
    }

    /** 纯数字 / posts URL → 作品；其它 → 画师名（用于 actionState 分流，与 FA 一致）。 */
    internal fun isPostRef(raw: String): Boolean {
        val t = raw.trim()
        if (t.isEmpty()) return false
        if (t.all { it.isDigit() }) return true
        return t.contains("/posts/") || t.contains("post_id=") || t.contains("?id=") || t.contains("&id=")
    }

    /** 查订阅列表中是否已有该画师（候选 tag_name 任一命中，忽略大小写）。 */
    internal fun matchSubscription(subs: List<TagSubscription>, artistName: String): TagSubscription? {
        val candidates = followCandidates(artistName)
        if (candidates.isEmpty()) return null
        return subs.firstOrNull { sub -> candidates.any { it.equals(sub.tagName, ignoreCase = true) } }
    }

    /** 关注流查询 tags（`search:subscriptions` 元标签 + 最新排序）。 */
    internal fun buildSubscriptionsQuery(nsfw: Boolean): String {
        var tags = "search:subscriptions order:date"
        if (!nsfw) tags += " rating:s"
        return tags
    }

    private suspend fun fetchSubscriptions(auth: SiteAuth?, ttl: Long): List<TagSubscription> {
        val raw = fetch("$BASE/tag_subscriptions.json", auth, ttl = ttl)
        return parseSubscriptions(raw)
    }

    /** 画师关注状态（未登录返回 null → 前端隐藏并引导登录）。 */
    private suspend fun artistFollowState(artistName: String, auth: SiteAuth?, ttl: Long): ActionState? {
        if (!hasApiKey(auth)) return null
        val candidates = followCandidates(artistName)
        if (candidates.isEmpty()) return null
        val subs = try {
            fetchSubscriptions(auth, ttl)
        } catch (e: Exception) {
            throw ApiException("action_state_failed", friendlyError(e))
        }
        val following = matchSubscription(subs, artistName) != null
        return ActionState(
            site = id,
            id = artistName,
            following = following,
            canFav = false,
            canVote = false,
            canVoteDown = false,
            canFollow = true,
            canLike = false,
        )
    }

    internal data class SubscribeOutcome(val addedTags: List<String>, val skipped: List<Pair<String, String>>)

    /** 解析 POST /tag_subscriptions.json 响应：`{added:[TagSubscription], skipped:[{name,reason}]}`。 */
    internal fun parseSubscribeOutcome(raw: String): SubscribeOutcome {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: return SubscribeOutcome(emptyList(), emptyList())
        val added = (root["added"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            o.str("tag_name") ?: o.str("name") ?: o.str("tag")
        } ?: emptyList()
        val skipped = (root["skipped"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val n = o.str("name") ?: return@mapNotNull null
            n to (o.str("reason") ?: "")
        } ?: emptyList()
        return SubscribeOutcome(added, skipped)
    }

    private fun translateSkipReason(reason: String?): String = when {
        reason == null -> "未知原因"
        reason.contains("does not exist", ignoreCase = true) -> "该画师标签不存在（可能不是 e621 上的画师）"
        reason.contains("already subscribed", ignoreCase = true) -> "已经关注过了"
        reason.contains("over the limit", ignoreCase = true) -> "订阅标签数已达上限（500）"
        reason.contains("too many tags", ignoreCase = true) -> "一次提交的标签过多"
        else -> reason
    }

    private suspend fun createSubscription(tag: String, auth: SiteAuth?): SubscribeOutcome {
        Http.throttle(HOST, WRITE_GAP_MS)
        val raw = Http.postForm("$BASE/tag_subscriptions.json", mapOf("tag_name" to tag), authHeaders(auth))
        return parseSubscribeOutcome(raw)
    }

    /** follow/unfollow：订阅/退订 artist tag（官方 tag_subscriptions API），返回最新关注状态。 */
    private suspend fun interactFollow(artistName: String, action: String, auth: SiteAuth?): ActionState? {
        if (!hasApiKey(auth)) throw ApiException("unauthorized", NEED_API_KEY_MSG)
        val candidates = followCandidates(artistName)
        if (candidates.isEmpty()) throw ApiException("bad_artist", "缺少画师名")

        if (action == "unfollow") {
            val subs = try {
                fetchSubscriptions(auth, ttl = 0)
            } catch (e: Exception) {
                throw ApiException("action_failed", friendlyError(e))
            }
            val match = matchSubscription(subs, artistName)
            if (match != null) {
                try {
                    Http.throttle(HOST, WRITE_GAP_MS)
                    deleteRequest("$BASE/tag_subscriptions/${match.id}.json", authHeaders(auth))
                } catch (e: Exception) {
                    throw ApiException("action_failed", friendlyError(e))
                }
            }
            return artistFollowState(artistName, auth, ttl = 0)
        }

        // follow：已订阅直接返回
        val subs = try {
            fetchSubscriptions(auth, ttl = 0)
        } catch (e: Exception) {
            throw ApiException("action_failed", friendlyError(e))
        }
        if (matchSubscription(subs, artistName) != null) {
            return artistFollowState(artistName, auth, ttl = 0)
        }
        var lastReason: String? = null
        for (tag in candidates) {
            val outcome = try {
                createSubscription(tag, auth)
            } catch (e: ApiException) {
                if (e.code == "http_401") throw ApiException("unauthorized", NEED_API_KEY_MSG)
                throw ApiException("action_failed", friendlyError(e))
            } catch (e: Exception) {
                throw ApiException("action_failed", friendlyError(e))
            }
            if (outcome.addedTags.isNotEmpty()) return artistFollowState(artistName, auth, ttl = 0)
            val reason = outcome.skipped.firstOrNull { it.first.equals(tag, ignoreCase = true) }?.second
                ?: outcome.skipped.firstOrNull()?.second
            lastReason = reason
            if (reason != null && reason.contains("already subscribed", ignoreCase = true)) {
                return artistFollowState(artistName, auth, ttl = 0)
            }
            // 标签不存在 → 尝试下一个候选（无 _(artist) 后缀）；其它原因直接失败
            if (reason == null || !reason.contains("does not exist", ignoreCase = true)) break
        }
        throw ApiException("follow_failed", "关注失败：${translateSkipReason(lastReason)}")
    }

    // -------------------------------------------------------------- search

    override suspend fun search(
        query: String,
        order: SearchOrder,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
        timeRange: LongRange?): Feed {
        val q0 = query.trim()
        if (q0.isEmpty()) return Feed(site = id, page = page, error = "请输入搜索关键词")
        val p = page.coerceIn(1, MAX_PAGE)
        val lim = limit.coerceIn(1, MAX_LIMIT)
        return try {
            val parts = mutableListOf(normalizeUserQuery(q0))
            when (order) {
                SearchOrder.NEW -> parts += "order:date"
                SearchOrder.POPULAR -> parts += "order:score"
                SearchOrder.RELEVANCE -> Unit // e621 无 relevance，默认最新
            }
            if (!nsfw) parts += "rating:s"
            fetchFeed(parts.joinToString(" "), p, lim, auth)
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
    }

    // ---------------------------------------------------------------- post

    override suspend fun post(id: String, auth: SiteAuth?): PostDetail {
        val pid = extractPostId(id)
            ?: throw ApiException("bad_id", "无效的 e621 作品 id")
        val postJson = try {
            fetch("$BASE/posts/$pid.json?mode=extended", auth, ttl = 15_000) // 15s：互动后重开详情能较快看到新状态；extended 才有画师分类
        } catch (e: Exception) {
            throw ApiException("post_failed", friendlyError(e))
        }
        // 评论失败不影响详情主体；limit=320 尽量把父评论一起取回来（楼中楼解析用）
        val commentsJson = runCatching {
            fetch("$BASE/comments.json?search%5Bpost_id%5D=$pid&limit=$COMMENT_LIMIT", auth, ttl = 120_000)
        }.getOrNull()
        var detail = parsePostDetail(postJson, commentsJson)
        // 头像：uploader + 全部评论者，用「一次批量 users.json + 一次批量 posts.json」解析
        // （原来是每个用户 2 个请求，评论多时会把详情页拖到 30s+）。
        // 注意不能从 item.author.id 推断 uploader（author.id 是画师 tag 名，不是 uploader 数字 id）。
        detail = enrichDetailAvatars(detail, postJson, auth)
        return detail
    }

    /** 详情头像补齐：uploader 头像给作品作者卡，评论者头像给每条评论（都走批量接口 + 进程内缓存）。 */
    private suspend fun enrichDetailAvatars(detail: PostDetail, postJson: String, auth: SiteAuth?): PostDetail {
        val uploaderId = parseUploaderId(postJson)?.toLongOrNull()
        val commenterIds = detail.comments.mapNotNull { it.author?.id?.toLongOrNull() }
        val userIds = (listOfNotNull(uploaderId) + commenterIds).distinct()
        if (userIds.isEmpty()) return detail
        val avatars = runCatching {
            withTimeoutOrNull(DETAIL_AVATAR_BUDGET_MS) {
                resolveUserAvatars(userIds.take(MAX_DETAIL_AVATAR_USERS), auth)
            }
        }.getOrNull() ?: return detail
        if (avatars.isEmpty()) return detail

        var item = detail.item
        val author = item.author
        val uploaderAvatar = uploaderId?.let { avatars[it] }
        if (author != null && author.avatar == null && uploaderAvatar != null) {
            item = item.copy(author = author.copy(avatar = uploaderAvatar))
        }
        val comments = if (commenterIds.isEmpty()) {
            detail.comments
        } else {
            detail.comments.map { c ->
                val avatar = c.author?.id?.toLongOrNull()?.let { avatars[it] } ?: return@map c
                c.copy(author = c.author?.copy(avatar = avatar))
            }
        }
        return detail.copy(item = item, comments = comments)
    }

    /** 详情原始 JSON 里的 uploader_id（数字字符串）。 */
    internal fun parseUploaderId(postJson: String): String? {
        val root = runCatching { Json.parseToJsonElement(postJson) }.getOrNull() ?: return null
        val o = (root as? JsonObject)?.let { (it["post"] as? JsonObject) ?: it } ?: return null
        val id = o.long("uploader_id") ?: o.str("uploader_id")?.toLongOrNull()
        return id?.takeIf { it > 0 }?.toString()
    }

    // --------------------------------------------------------- 站内互动

    /**
     * e621 站内互动状态：**未登录也返回公开 stats**（is_favorited=false / vote=0 / fav_count / score.total），
     * canFav/canVote/canVoteDown 恒为 true → 前端按钮始终可见，未登录点按时由 interact 给出登录引导。
     * stats 字段：is_favorited / vote / fav_count / score.total（需最新数据，不走缓存）。
     */
    override suspend fun actionState(id: String, auth: SiteAuth?): ActionState? {
        val rawId = id.trim()
        // 非作品 id → 画师名（关注状态）；纯数字/作品 URL → 作品收藏/投票状态（与 FA 适配器一致）
        if (!isPostRef(rawId)) return artistFollowState(rawId, auth, ttl = 30_000)
        val pid = extractPostId(rawId) ?: return null
        val raw = try {
            fetchPostForState(pid, auth, ttl = 20_000)
        } catch (e: Exception) {
            throw ApiException("action_state_failed", friendlyError(e))
        }
        return parseActionState(raw, pid)
    }

    /**
     * 登录时带 Basic auth 取真实 is_favorited/vote；凭据失效(401)时退回公开状态（按钮仍可见）。
     * ttl=20s 时与详情页的 posts/{id}.json 共用缓存（同 URL+headers），避免详情页重复请求。
     */
    private suspend fun fetchPostForState(pid: String, auth: SiteAuth?, ttl: Long): String {
        val useAuth = if (hasApiKey(auth)) auth else null
        return try {
            fetch("$BASE/posts/$pid.json?mode=extended", useAuth, ttl = ttl)
        } catch (e: ApiException) {
            if (useAuth != null && e.code == "http_401") {
                fetch("$BASE/posts/$pid.json?mode=extended", null, ttl = ttl)
            } else throw e
        }
    }

    /**
     * 执行站内互动并返回最新状态。
     *  - fav_add: POST /favorites.json (form post_id)
     *  - fav_remove: DELETE /favorites/{post_id}.json
     *  - vote_up/down/unvote: POST /posts/{post_id}/votes.json (form score=1/-1/0)
     * 官方文档：https://e621.net/help/api（Vote / Favorites 章节）
     */
    override suspend fun interact(id: String, action: String, auth: SiteAuth?): ActionState? {
        val rawId = id.trim()
        if (action == "follow" || action == "unfollow") return interactFollow(rawId, action, auth)
        if (!isPostRef(rawId)) throw ApiException("unsupported", "e621 的「$action」只支持作品 id，关注画师请用 follow/unfollow")
        val pid = extractPostId(rawId) ?: throw ApiException("bad_id", "无效的 e621 作品 id")
        if (!hasApiKey(auth)) {
            throw ApiException("unauthorized", NEED_API_KEY_MSG)
        }
        val call = buildActionCall(action, pid)
        try {
            executeActionCall(call, auth)
        } catch (e: Exception) {
            if (action == "unvote") {
                // 官方文档：重复投同一票 = 取消投票；部分版本不接受 score=0，这里兜底用「重复当前票」取消
                val current = runCatching { actionState(pid, auth)?.vote }.getOrNull() ?: 0
                if (current != 0) {
                    try {
                        executeActionCall(ActionCall("POST", "$BASE/posts/$pid/votes.json", mapOf("score" to current.toString())), auth)
                    } catch (e2: Exception) {
                        throw ApiException("action_failed", friendlyError(e2))
                    }
                } else {
                    throw ApiException("action_failed", friendlyError(e))
                }
            } else {
                throw ApiException("action_failed", friendlyError(e))
            }
        }
        // 操作后重新拉取最新状态（绕过 Http 缓存，确保拿到刚改完的值）
        val fresh = try {
            fetchNoCache("$BASE/posts/$pid.json?mode=extended", auth)
        } catch (e: ApiException) {
            if (e.code == "http_401") fetchNoCache("$BASE/posts/$pid.json?mode=extended", null)
            else throw ApiException("action_state_failed", friendlyError(e))
        } catch (e: Exception) {
            throw ApiException("action_state_failed", friendlyError(e))
        }
        return parseActionState(fresh, pid)
    }

    private suspend fun executeActionCall(call: ActionCall, auth: SiteAuth?) {
        Http.throttle(HOST, WRITE_GAP_MS)
        when (call.method) {
            "DELETE" -> deleteRequest(call.url, authHeaders(auth))
            else -> Http.postForm(call.url, call.form, authHeaders(auth))
        }
    }

    /** 互动请求参数（内部可见，便于单测）。 */
    internal data class ActionCall(val method: String, val url: String, val form: Map<String, String> = emptyMap())

    internal fun buildActionCall(action: String, pid: String): ActionCall = when (action) {
        "fav_add" -> ActionCall("POST", "$BASE/favorites.json", mapOf("post_id" to pid))
        "fav_remove" -> ActionCall("DELETE", "$BASE/favorites/$pid.json")
        "vote_up" -> ActionCall("POST", "$BASE/posts/$pid/votes.json", mapOf("score" to "1"))
        "vote_down" -> ActionCall("POST", "$BASE/posts/$pid/votes.json", mapOf("score" to "-1"))
        "unvote" -> ActionCall("POST", "$BASE/posts/$pid/votes.json", mapOf("score" to "0"))
        else -> throw ApiException("unsupported", "e621 不支持该操作：$action")
    }

    internal fun parseActionState(postJson: String, id: String): ActionState {
        val root = runCatching { Json.parseToJsonElement(postJson) }.getOrNull()
        val o = when (root) {
            is JsonObject -> (root["post"] as? JsonObject) ?: root
            else -> null
        } ?: throw ApiException("parse_failed", "e621 互动状态解析失败")
        val stats = o.obj("stats")
        return ActionState(
            site = this.id,
            id = id,
            faved = stats?.bool("is_favorited"),
            vote = stats?.int("vote"),
            favoriteCount = stats?.int("fav_count"),
            score = stats?.obj("score")?.int("total") ?: stats?.int("score"),
            canFav = true,
            canVote = true,
            canVoteDown = true,
            canFollow = false,
            canLike = false,
        )
    }

    private fun hasApiKey(auth: SiteAuth?): Boolean =
        !auth?.username.isNullOrBlank() && !auth?.apiKey.isNullOrBlank()

    /** 绕过 TTL 缓存直接请求（互动后的状态刷新用）。 */
    private suspend fun fetchNoCache(url: String, auth: SiteAuth?): String {
        Http.throttle(HOST, READ_GAP_MS)
        return Http.text(url, authHeaders(auth))
    }

    private suspend fun deleteRequest(url: String, headers: Map<String, String>): String =
        withContext(Dispatchers.IO) {
            val req = Http.buildRequest(url, headers, method = "DELETE")
            val (code, body) = Http.executeRaw(req)
            if (code !in 200..299) throw ApiException("http_$code", "HTTP $code: ${body.take(200)}")
            body
        }

    // ------------------------------------------------------------ 头像（批量）

    /**
     * e621 头像机制（2026-12 实测）：`user.avatar_id` 是「头像 post」的数字 id（e621ng `User belongs_to :avatar, class Post`），
     * 该 post 的 `files.preview.jpg/webp` 就是头像图。
     *
     * 单用户头像要 2 个请求（用户 + 头像 post），评论帖 90+ 个作者时就是 180+ 请求（e621 限流 550ms/请求 → 100s+）。
     * 因此这里改成批量：
     *  1. `GET /users.json?search[id]=1,2,3`（实测一次 100 个 id 可用）→ 用户 → avatar_id
     *  2. `GET /posts.json?tags=id:1,2,3`（实测逗号列表可用）→ 头像 post → preview
     * 并加进程内缓存：头像 post 的 preview URL 由文件 md5 决定，永不变；用户→头像 id 也很少变。
     */
    internal suspend fun resolveUserAvatars(userIds: Collection<Long>, auth: SiteAuth?): Map<Long, String> {
        val wanted = userIds.mapNotNull { uid -> uid.takeIf { it > 0 } }.distinct()
        if (wanted.isEmpty()) return emptyMap()

        val unknownUsers = wanted.filter { !userAvatarIdCache.containsKey(it) && it !in userAvatarMissing }
        for (chunk in unknownUsers.chunked(AVATAR_BATCH)) {
            val raw = fetch(
                "$BASE/users.json?search%5Bid%5D=${chunk.joinToString(",")}&limit=${chunk.size}",
                auth,
                ttl = 600_000,
            )
            val parsed = parseUsersAvatarIds(raw)
            parsed.forEach { (uid, avatarId) ->
                if (avatarId != null) userAvatarIdCache[uid] = avatarId else userAvatarMissing.add(uid)
            }
            // 请求了但响应里没有（被删号/隐藏）：标记缺失，避免每次列表都重问
            chunk.forEach { uid -> if (!parsed.containsKey(uid)) userAvatarMissing.add(uid) }
        }

        val avatarPosts = wanted.mapNotNull { userAvatarIdCache[it] }.distinct()
        val unknownPosts = avatarPosts.filter { !avatarPostCache.containsKey(it) && it !in avatarPostMissing }
        for (chunk in unknownPosts.chunked(AVATAR_BATCH)) {
            val raw = fetch(
                "$BASE/posts.json?tags=id%3A${chunk.joinToString(",")}&limit=${chunk.size}",
                auth,
                ttl = 600_000,
            )
            val parsed = parseAvatarPostPreviews(raw)
            avatarPostCache.putAll(parsed)
            chunk.forEach { pid -> if (!parsed.containsKey(pid)) avatarPostMissing.add(pid) }
        }

        val out = LinkedHashMap<Long, String>()
        for (uid in wanted) {
            val preview = userAvatarIdCache[uid]?.let { avatarPostCache[it] } ?: continue
            img(id, preview)?.let { out[uid] = it }
        }
        // 防御式防止无限增长（头像 post preview 很小，正常不会到上限）
        if (userAvatarIdCache.size > 4096) userAvatarIdCache.clear()
        if (avatarPostCache.size > 4096) avatarPostCache.clear()
        return out
    }

    /** 解析 `GET /users.json?search[id]=...`：`[{id, avatar_id, ...}]` → `{userId: avatarPostId?}`（内部可见，便于单测）。 */
    internal fun parseUsersAvatarIds(raw: String): Map<Long, Long?> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyMap()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["users"] as? JsonArray) ?: return emptyMap()
            else -> return emptyMap()
        }
        val out = LinkedHashMap<Long, Long?>()
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            val uid = o.long("id") ?: continue
            val avatar = o["avatar_id"]?.let { v ->
                if (v is JsonNull) null else (v as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
            }
            out[uid] = avatar?.takeIf { it > 0 }
        }
        return out
    }

    /** 解析 `GET /posts.json?tags=id:...`：`[{id, files.preview...}]` → `{avatarPostId: previewUrl}`（内部可见，便于单测）。 */
    internal fun parseAvatarPostPreviews(raw: String): Map<Long, String> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyMap()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["posts"] as? JsonArray) ?: return emptyMap()
            else -> return emptyMap()
        }
        val out = LinkedHashMap<Long, String>()
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            val pid = o.long("id") ?: continue
            previewUrlOf(o)?.let { out[pid] = it }
        }
        return out
    }

    /** 单用户头像（画师页等单点场景）：走同一套批量接口与缓存。 */
    private suspend fun resolveUploaderAvatar(uid: String, auth: SiteAuth?): String? {
        val id = uid.toLongOrNull() ?: return null
        return runCatching { resolveUserAvatars(listOf(id), auth)[id] }.getOrNull()
    }

    /** 兼容旧测试：单用户 JSON 里的 avatar_id（= 头像 post id）。 */
    internal fun parseUserAvatarId(userJson: String): Long? {
        val root = runCatching { Json.parseToJsonElement(userJson) }.getOrNull() as? JsonObject ?: return null
        val user = (root["user"] as? JsonObject) ?: root
        val v = user["avatar_id"]
        if (v is JsonNull) return null
        val n = (v as? JsonPrimitive)?.longOrNull ?: (v as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
        return n?.takeIf { it > 0 }
    }

    /** 兼容旧测试：单篇 post JSON 的 preview 地址（头像/缩略图共用）。 */
    internal fun parsePostPreviewUrl(postJson: String): String? {
        val root = runCatching { Json.parseToJsonElement(postJson) }.getOrNull()
        val o = when (root) {
            is JsonObject -> (root["post"] as? JsonObject) ?: root
            else -> return null
        }
        return previewUrlOf(o)
    }

    private fun previewUrlOf(o: JsonObject): String? {
        val files = o.obj("files") ?: return null
        return firstNonBlank(
            files.obj("preview")?.str("jpg"),
            files.obj("preview")?.str("webp"),
            files.obj("sample")?.str("jpg"),
            files.obj("sample")?.str("webp"),
            files.obj("original")?.str("url"),
        )
    }

    // -------------------------------------------------------------- artist

    /**
     * 画师页。
     *
     * 2026-12 root cause 修复：e621 的画师产品页仍是「画师 tag 的作品流 + 画师实体资料」两部分，
     * 没有「画师作品」专用 API。
     *  - 作品流：必须用 posts 标签搜索（artists/show_or_new.json 只返回资料，不返回作品）；
     *  - 规范 tag：/artists/show_or_new.json?name=<name> 的 `name` 就是该画师的规范 tag 名，
     *    实测（wolfblade）该站当前画家 tag **没有** 旧式 `_(artist)` 后缀；
     *  - 因此候选 tag 依次尝试 规范名 / 用户输入 / 旧式 `name_(artist)`，取第一个有作品的；
     *  - 排序：posts 默认 id desc = 最新发布优先（画师页作品流按最新排），分页 limit=30/page。
     */
    override suspend fun artist(name: String, page: Int, auth: SiteAuth?): ArtistProfile {
        val input = normalizeArtistTag(name)
        if (input.isEmpty()) throw ApiException("bad_artist", "缺少画师名")
        val p = page.coerceIn(1, MAX_PAGE)
        val bare = input.removeSuffix("_(artist)")

        // 1) 画师实体（官方 artists/show_or_new.json，实测公开；404 时返回 null）
        val record = fetchArtistRecord(bare, auth)
            ?: if (input != bare) fetchArtistRecord(input, auth) else null
        val canonical = record?.name?.trim()?.takeIf { it.isNotEmpty() } ?: bare

        // 2) 作品流：按候选 tag 搜索，取第一个有结果的（无作品时保留最后一次/规范 tag 的空 feed）
        val candidates = linkedSetOf(canonical, input, "${bare}_(artist)").filter { it.isNotBlank() }
        var feed: Feed? = null
        var feedTag = candidates.firstOrNull() ?: bare
        var firstErr: String? = null
        for (candidate in candidates) {
            val f = try {
                fetchFeed(candidate, p, 30, auth)
            } catch (e: Exception) {
                firstErr = firstErr ?: friendlyError(e)
                continue
            }
            if (f.error != null && f.items.isEmpty()) {
                firstErr = firstErr ?: f.error
                continue
            }
            if (feed == null) {
                feed = f
                feedTag = candidate
            }
            if (f.items.isNotEmpty() || p > 1) {
                feed = f
                feedTag = candidate
                break
            }
        }
        val resultFeed = feed ?: Feed(site = id, page = p, error = firstErr ?: "画师作品加载失败")
        if (resultFeed.error != null && resultFeed.items.isEmpty()) {
            throw ApiException("artist_failed", resultFeed.error ?: "画师作品加载失败")
        }

        // 3) 简介：artist.notes（与 wiki 同源）优先，失败退回 wiki（旧式后缀也试一次）
        var bio = record?.notes?.let { cleanWikiBio(it) }
        if (bio == null) {
            val wikiTitles = listOf(feedTag, canonical, "${bare}_(artist)").distinct()
            for (title in wikiTitles) {
                val wiki = runCatching {
                    fetch("$BASE/wiki_pages/show_or_new?title=${Http.enc(title)}", auth, ttl = 300_000)
                }.getOrNull()
                bio = wiki?.let { parseWikiBody(it) }
                if (bio != null) break
            }
        }

        // 4) 统计：tags.json 精确 tag 的 post_count（作品数）；别名/团体来自 Artist 记录。
        val stats = LinkedHashMap<String, String>()
        for (t in listOf(feedTag, canonical, bare).distinct()) {
            runCatching {
                val raw = fetch("$BASE/tags.json?search%5Bname_matches%5D=${Http.enc(t)}&limit=5", auth, ttl = 300_000)
                val obj = Json.parseToJsonElement(raw).let { e ->
                    (e as? JsonObject)?.get("tags") as? JsonArray ?: (e as? JsonArray)
                }
                obj?.mapNotNull { it as? JsonObject }
                    ?.firstOrNull { it.str("name")?.equals(t, ignoreCase = true) == true }
                    ?.int("post_count")?.let { stats.putIfAbsent("作品数", it.toString()) }
            }
            if (stats.containsKey("作品数")) break
        }
        record?.otherNames?.takeIf { it.isNotEmpty() }?.let { stats["别名"] = it.joinToString(" / ") }
        record?.groupName?.takeIf { it.isNotBlank() }?.let { stats["团体"] = it }

        // 5) 画师头像：artist.linked_user_id → 用户头像（avatar_id 是头像 post），缓存 300s
        val avatar = record?.linkedUserId?.toString()?.let { runCatching { resolveUploaderAvatar(it, auth) }.getOrNull() }
        val displayName = record?.name?.let { artistDisplayName(it) } ?: artistDisplayName(bare)
        val author = Author(
            name = displayName,
            id = feedTag,
            url = "$BASE/posts?tags=${Http.enc(feedTag)}",
            avatar = avatar,
        )
        val links = mutableListOf(NamedLink("e621 标签页", "$BASE/posts?tags=${Http.enc(feedTag)}"))
        record?.urls?.forEach { links += it }
        links += NamedLink("e621 Wiki", "$BASE/wiki_pages/show_or_new?title=${Http.enc(feedTag)}")

        // 首屏确实是空 + 既无画师实体也无简介 → 明确「未找到画师」，避免前端只显示一张空白资料卡。
        if (p == 1 && resultFeed.items.isEmpty() && resultFeed.error == null && record == null && bio == null) {
            throw ApiException(
                "artist_not_found",
                "未找到 e621 画师「$bare」：该名字可能不是画师标签，可试试「${bare}_(artist)」或到搜索页按标签查找",
            )
        }
        return ArtistProfile(
            site = id,
            author = author,
            bio = bio,
            stats = stats,
            feed = resultFeed,
            links = links,
        )
    }

    /** GET /artists/show_or_new.json?name= 解析画师实体；404/解析失败返回 null。 */
    private suspend fun fetchArtistRecord(name: String, auth: SiteAuth?): ArtistRecord? = runCatching {
        fetch("$BASE/artists/show_or_new.json?name=${Http.enc(name)}", auth, ttl = 300_000)
    }.getOrNull()?.let { runCatching { parseArtistRecord(it) }.getOrNull() }

    /** 画师作品流的候选 tag：规范名 / 用户输入 / 旧式 `_(artist)` 后缀（内部可见，便于单测）。 */
    internal fun artistTagCandidates(name: String): List<String> {
        val input = normalizeArtistTag(name)
        if (input.isEmpty()) return emptyList()
        val bare = input.removeSuffix("_(artist)")
        // 站点标签本身是小写；候选统一小写（用户输入 Foo Bar → foo_bar）
        return listOf(bare, input, "${bare}_(artist)").distinct().map { it.lowercase() }
    }

    /** 画师 tag 展示名：去掉旧式 `_(artist)` 后缀。 */
    internal fun artistDisplayName(tag: String): String = tag.trim().removeSuffix("_(artist)").ifEmpty { tag.trim() }

    /** 官方 Artist 记录（/artists/show_or_new.json）。 */
    internal data class ArtistRecord(
        val id: Long?,
        val name: String,
        val otherNames: List<String>,
        val groupName: String,
        val linkedUserId: Long?,
        val notes: String?,
        val urls: List<NamedLink>,
    )

    internal fun parseArtistRecord(raw: String): ArtistRecord? {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        val o = (root["artist"] as? JsonObject) ?: root
        val name = o.str("name") ?: return null
        val urls = o.arr("urls")?.mapNotNull { el ->
            val u = el as? JsonObject ?: return@mapNotNull null
            if (u.bool("is_active") == false) return@mapNotNull null
            val url = u.str("normalized_url") ?: u.str("url") ?: return@mapNotNull null
            NamedLink(title = linkTitle(url), url = url)
        } ?: emptyList()
        return ArtistRecord(
            id = o.long("id"),
            name = name,
            otherNames = o.arr("other_names")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
            groupName = o.str("group_name") ?: "",
            linkedUserId = o.long("linked_user_id"),
            notes = o.str("notes"),
            urls = urls,
        )
    }

    private fun linkTitle(url: String): String = try {
        java.net.URI(url).host?.removePrefix("www.") ?: "链接"
    } catch (_: Exception) {
        "链接"
    }

    // ---------------------------------------------------------- tagSuggest

    override suspend fun tagSuggest(q: String): List<TagSuggestion> {
        val query = q.trim()
        // 服务端对 <3 字符的 autocomplete 直接 400，本地先短路
        if (query.length < 3) return emptyList()
        return try {
            Http.throttle(HOST, READ_GAP_MS)
            val raw = Http.textCached(
                "$BASE/tags/autocomplete.json?search%5Bname_matches%5D=${Http.enc(query)}&limit=10",
                jsonHeaders, ttlMs = 300_000,
            )
            val list = parseTagsSuggest(raw)
            if (list.isNotEmpty()) list else fallbackTagSuggest(query)
        } catch (_: Exception) {
            runCatching { fallbackTagSuggest(query) }.getOrDefault(emptyList())
        }
    }

    private suspend fun fallbackTagSuggest(query: String): List<TagSuggestion> {
        Http.throttle(HOST, READ_GAP_MS)
        val raw = Http.textCached(
            "$BASE/tags.json?search%5Bname_matches%5D=${Http.enc(query)}*&limit=10",
            jsonHeaders, ttlMs = 300_000,
        )
        return parseTagsSuggest(raw)
    }

    // ---------------------------------------------------------------- auth

    /** e621：username + API key（password 参数承载 API Key）。用一次只读请求校验。 */
    override suspend fun login(username: String, password: String): SiteAuth? {
        val user = username.trim()
        val key = password.trim()
        if (user.isEmpty() || key.isEmpty()) throw ApiException("credential_required", "请填写 e621 用户名和 API Key")
        val probe = SiteAuth(username = user, apiKey = key)
        val ok = probeAuth(probe)
        if (!ok) throw ApiException("unauthorized", "e621 API Key 校验失败，请确认用户名与 API Key（e621 → 设置 → Applications）")
        return probe.copy(displayName = user)
    }

    override suspend fun validate(auth: SiteAuth): Boolean = probeAuth(auth)

    private suspend fun probeAuth(auth: SiteAuth): Boolean {
        val headers = authHeaders(auth)
        if (!headers.containsKey("Authorization")) return false
        return try {
            Http.throttle(HOST, READ_GAP_MS)
            Http.text("$BASE/posts.json?limit=1", headers)
            true
        } catch (e: ApiException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    internal fun authHeaders(auth: SiteAuth?): Map<String, String> {
        val u = auth?.username?.trim()
        val k = auth?.apiKey?.trim()
        if (u.isNullOrEmpty() || k.isNullOrEmpty()) return jsonHeaders
        val token = Base64.getEncoder().encodeToString("$u:$k".toByteArray(Charsets.UTF_8))
        return jsonHeaders + ("Authorization" to "Basic $token")
    }

    // --------------------------------------------------------------- HTTP

    /**
     * 网络请求：e621 首次连接偶发 15s connect timeout（实测），
     * 对「超时/连接失败/5xx」退避 800ms 重试一次；HTTP 4xx 不重试。
     */
    private suspend fun fetch(url: String, auth: SiteAuth?, ttl: Long): String {
        var attempt = 0
        while (true) {
            Http.throttle(HOST, READ_GAP_MS)
            try {
                return Http.textCached(url, authHeaders(auth), ttlMs = ttl)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: ApiException) {
                val retryable = e.code == "http_429" || e.code == "http_500" ||
                    e.code == "http_502" || e.code == "http_503" || e.code == "http_504"
                if (attempt == 0 && retryable) {
                    attempt++
                    kotlinx.coroutines.delay(800)
                    continue
                }
                throw e
            } catch (e: Exception) {
                if (attempt == 0) {
                    attempt++
                    kotlinx.coroutines.delay(800)
                    continue
                }
                throw e
            }
        }
    }

    private fun friendlyError(e: Exception): String {
        if (e is ApiException) {
            return when (e.code) {
                "http_401" -> "e621 登录凭据无效（API Key 可能已失效），请重新登录"
                "http_403" -> "e621 拒绝访问（UA 被拦截或触发限流），请稍后再试"
                "http_404" -> "e621 作品不存在或已被删除"
                "http_410" -> "e621 搜索范围过大或超出分页上限（page≤750/limit≤320），请缩小范围"
                "http_429" -> "e621 请求过于频繁，请稍后再试"
                "http_5xx" -> "e621 服务器错误，请稍后再试"
                "post_failed", "artist_failed", "bad_id", "bad_artist", "unauthorized" -> e.message ?: "请求失败"
                else -> "e621 请求失败：${e.message ?: "网络错误"}"
            }
        }
        return "e621 请求失败：${e.message ?: "网络错误"}"
    }

    private fun extractPostId(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        t.toLongOrNull()?.let { return it.toString() }
        return Regex("""(?:posts/)?(\d{1,12})(?:[/?#].*)?$""").find(t)?.groupValues?.getOrNull(1)
    }

    private fun normalizeUserQuery(q: String): String {
        // 去掉用户误粘贴的前后空白、把 artist: 前缀（e621 无此 metatag）转成普通 tag
        var s = q.trim()
        if (s.startsWith("artist:", ignoreCase = true)) s = s.substringAfter(':').trim()
        return s
    }

    internal fun normalizeArtistTag(name: String): String {
        var s = name.trim()
        if (s.isEmpty()) return s
        // 支持粘贴画师标签页 URL（.../posts?tags=wolfblade）；注意不要破坏 `foo_(artist)` 里的下划线。
        if (s.contains("tags=")) {
            s = s.substringAfter("tags=").substringBefore('&').trim()
            s = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
            // 粘贴的搜索串可能带 ` order:date` 之类的排序后缀：取第一个 token
            s = s.substringBefore(' ').trim()
        } else if (s.contains("://") || s.contains("/")) {
            s = s.substringAfterLast('/').trim().substringBefore('?').substringBefore('#')
        }
        if (s.startsWith("artist:", ignoreCase = true)) s = s.substringAfter(':').trim()
        s = s.replace(' ', '_')
        return s
    }

    // ------------------------------------------------------------ parsing

    internal fun parsePosts(raw: String): List<Item> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["posts"] as? JsonArray)
                ?: (root["favorites"] as? JsonArray)
                ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return arr.mapNotNull { (it as? JsonObject)?.let(::parsePost) }
    }

    /**
     * 解析 post.tags，返回 (扁平标签列表, 画师标签列表)。
     *  - `mode=basic`（旧默认）：tags 是字符串数组，无法区分分类，只能按 `_(artist)` 后缀启发；
     *  - `mode=extended`（本适配器现用）：tags 是分类对象
     *    `{general, artist, contributor, copyright, character, species, invalid, meta, lore}`，
     *    画师标签精确取自 tags.artist。
     */
    internal fun parsePostTags(el: JsonElement?): Pair<List<String>, List<String>> {
        if (el is JsonArray) {
            val all = el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { t -> t.isNotBlank() } }
            return all to all.filter { it.endsWith("_(artist)") }
        }
        if (el is JsonObject) {
            val all = ArrayList<String>()
            val artists = ArrayList<String>()
            // artist 放最前，方便前端/作者卡直接取到；其余沿用 e621 的分类顺序。
            for (key in listOf("artist", "contributor", "copyright", "character", "species", "general", "meta", "invalid", "lore")) {
                val arr = el[key] as? JsonArray ?: continue
                val list = arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { t -> t.isNotBlank() } }
                if (key == "artist") artists += list
                all += list
            }
            return all to artists
        }
        return emptyList<String>() to emptyList()
    }

    internal fun parsePost(o: JsonObject): Item {
        val files = o.obj("files")
        val meta = files?.obj("meta")
        val video = files?.obj("video")
        val ext = meta?.str("ext")?.lowercase()
        val isVideo = (meta?.get("duration") != null && meta["duration"] !is JsonNull) ||
            video?.bool("has") == true || ext in setOf("webm", "mp4", "mov", "gif")
        val original = files?.obj("original")
        val preview = files?.obj("preview")
        val sample = files?.obj("sample")
        // 视频优先 mp4 variants（WebView 兼容性更好）；图片优先原图
        val mp4Url = video?.obj("variants")?.obj("mp4")?.str("url")
        val videoOriginalUrl = video?.obj("original")?.str("url")
        val originalUrl = original?.str("url")
        val full = if (isVideo) {
            firstNonBlank(
                mp4Url, videoOriginalUrl, originalUrl,
                sample?.str("jpg"), sample?.str("webp"),
                preview?.str("jpg"), preview?.str("webp"),
            )
        } else {
            firstNonBlank(
                originalUrl,
                sample?.str("jpg"), sample?.str("webp"),
                preview?.str("jpg"), preview?.str("webp"),
            )
        }
        val thumb = firstNonBlank(preview?.str("jpg"), preview?.str("webp"), sample?.str("jpg"))
        val previewUrl = firstNonBlank(sample?.str("jpg"), sample?.str("webp"), preview?.str("jpg"), preview?.str("webp"))
        val (tags, artistTags) = parsePostTags(o["tags"])
        val stats = o.obj("stats")
        val idNum = o.long("id")?.toString() ?: ""
        val uploader = o.str("uploader_name")
        val uploaderId = o.long("uploader_id")?.toString()
        // 画师优先用 extended 模式的 tags.artist（精确）；basic 模式只能靠旧式 `_(artist)` 后缀启发。
        val artistTag = artistTags.firstOrNull() ?: tags.firstOrNull { it.endsWith("_(artist)") }
        val author = if (artistTag != null) {
            Author(
                name = artistDisplayName(artistTag),
                id = artistTag,
                url = "$BASE/posts?tags=${Http.enc(artistTag)}",
            )
        } else uploader?.let {
            Author(name = it, id = uploaderId, url = uploaderId?.let { uid -> "$BASE/users/$uid" })
        }
        val width = firstInt(original?.int("width"), preview?.int("width"), sample?.int("width"))
        val height = firstInt(original?.int("height"), preview?.int("height"), sample?.int("height"))
        return Item(
            site = id,
            id = idNum,
            url = "$BASE/posts/$idNum",
            title = null,
            author = author,
            thumbnail = img(id, thumb),
            preview = img(id, previewUrl),
            width = width,
            height = height,
            rating = normRating(o.str("rating")),
            tags = tags,
            score = stats?.obj("score")?.int("total") ?: o.int("score"),
            favCount = stats?.int("fav_count") ?: o.int("fav_count"),
            commentCount = stats?.int("comment_count") ?: o.int("comment_count"),
            viewCount = null,
            pageCount = 1,
            createdAt = epochOf(o.str("created_at")),
            kind = if (isVideo) "video" else "image",
            excerpt = null,
        )
    }

    internal fun parsePostDetail(postJson: String, commentsJson: String?): PostDetail {
        val root = runCatching { Json.parseToJsonElement(postJson) }.getOrNull()
        val o = when (root) {
            is JsonObject -> (root["post"] as? JsonObject) ?: root
            else -> null
        } ?: throw ApiException("parse_failed", "e621 作品数据解析失败")
        val item = parsePost(o)
        val files = o.obj("files")
        val meta = files?.obj("meta")
        val original = files?.obj("original")
        val preview = files?.obj("preview")
        val sample = files?.obj("sample")
        val video = files?.obj("video")
        val isVideoPost = item.kind == "video"
        val mp4Url2 = video?.obj("variants")?.obj("mp4")?.str("url")
        val videoOriginalUrl2 = video?.obj("original")?.str("url")
        val originalUrl2 = original?.str("url")
        val fullRaw = if (isVideoPost) {
            firstNonBlank(
                mp4Url2, videoOriginalUrl2, originalUrl2,
                sample?.str("jpg"), sample?.str("webp"),
                preview?.str("jpg"),
            )
        } else {
            firstNonBlank(
                originalUrl2,
                sample?.str("jpg"), sample?.str("webp"),
                preview?.str("jpg"),
            )
        }
        val images = if (fullRaw != null) {
            listOf(
                ImageRef(
                    thumbnail = img(id, firstNonBlank(preview?.str("jpg"), preview?.str("webp"))),
                    sample = img(id, firstNonBlank(sample?.str("webp"), sample?.str("jpg"), preview?.str("webp"), preview?.str("jpg"))),
                    full = img(id, fullRaw) ?: fullRaw,
                    width = firstInt(original?.int("width"), preview?.int("width")),
                    height = firstInt(original?.int("height"), preview?.int("height")),
                ),
            )
        } else emptyList()

        val description = o.str("description").orEmpty()
        val sources = o.arr("sources")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.filter { it.isNotBlank() } ?: emptyList()
        val comments = commentsJson?.let { runCatching { parseComments(it) }.getOrNull() } ?: emptyList()
        // 统计兜底：stats.comment_count 缺失时用实际拉到的评论数（详情页至少不会显示「—」）
        val itemWithComments = if (item.commentCount == null && comments.isNotEmpty()) {
            item.copy(commentCount = comments.size)
        } else item
        return PostDetail(
            item = itemWithComments,
            descriptionHtml = if (description.isBlank()) null else dtextToHtml(description),
            descriptionText = if (description.isBlank()) null else dtextToText(description),
            images = images,
            sources = sources,
            comments = comments,
            novel = null,
        )
    }

    /**
     * 解析 e621 评论并重建楼中楼关系。
     *
     * 2026-12 真实 API（`/comments.json?search[post_id]=..&limit=320`）字段里**没有** parent_id / reply_to：
     * 顶层字段只有 id/created_at/post_id/creator_id/body/score/updater_id/...（已用真实响应核对）。
     * e621 的「回复」在正文里以引用块表达：`[quote]"name":/users/123 said: ...[/quote]`，
     * 因此这里按引用块反推父评论：
     *  1) 若站点未来新增显式字段（parent_id / reply_to_id / reply_to / parent.id）优先用；
     *  2) 否则解析第一个引用块得到「被引用者 id + 被引用文本」，在同一作者、时间更早的评论里
     *     找正文与被引用文本匹配的那条；
     *  3) depth = 父评论 depth + 1（顶层 0），父评论不在本页/已删除/自引用时按顶层 0 处理，环路有保护。
     *
     * likeCount：e621 评论用 score（赞-踩）表达互动，正分映射到 likeCount；0/负分不填（避免 UI 上满屏 0 心）。
     */
    internal fun parseComments(raw: String): List<Comment> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["comments"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        val raws = arr.mapNotNull { el -> (el as? JsonObject)?.let(::parseRawComment) }
        if (raws.isEmpty()) return emptyList()

        val byId = raws.associateBy { it.id }
        val byCreator = raws.filter { it.creatorId != null }.groupBy { it.creatorId!! }
        val sortedByDate = raws.sortedBy { it.createdAt ?: Long.MAX_VALUE }

        // 1) 父评论 id：显式字段优先，其次用引用块反推
        val parentOf = HashMap<String, String>(raws.size * 2)
        for (r in sortedByDate) {
            val parent = r.explicitParentId
                ?.takeIf { it != r.id && byId.containsKey(it) }
                ?: findQuotedParent(r, byCreator)
            if (parent != null) parentOf[r.id] = parent
        }

        // 2) depth：自顶向下迭代解析（带环路保护 + 层级上限）
        val depthOf = HashMap<String, Int>(raws.size * 2)
        fun depth(id: String): Int {
            depthOf[id]?.let { return it }
            var cur = id
            var d = 0
            val seen = HashSet<String>(4)
            while (d < MAX_COMMENT_DEPTH) {
                if (!seen.add(cur)) break
                val parent = parentOf[cur] ?: break
                val known = depthOf[parent]
                if (known != null) {
                    d = known + 1
                    break
                }
                cur = parent
                d++
            }
            val result = d.coerceIn(0, MAX_COMMENT_DEPTH)
            depthOf[id] = result
            return result
        }

        return raws.map { r ->
            Comment(
                id = r.id,
                author = Author(
                    name = r.creatorName ?: "匿名",
                    id = r.creatorId?.toString(),
                    url = r.creatorId?.let { "$BASE/users/$it" },
                ),
                text = decodeEntities(r.body),
                createdAt = r.createdAt,
                parentId = parentOf[r.id],
                depth = depth(r.id),
                likeCount = r.score?.takeIf { it > 0 },
            )
        }.sortedBy { it.createdAt ?: Long.MAX_VALUE }
    }

    private data class RawComment(
        val id: String,
        val creatorId: Long?,
        val creatorName: String?,
        val body: String,
        val createdAt: Long?,
        val score: Int?,
        val explicitParentId: String?,
    )

    private fun parseRawComment(c: JsonObject): RawComment? {
        val body = c.str("body") ?: c.str("text") ?: return null
        val cid = c.long("id")?.toString() ?: return null
        return RawComment(
            id = cid,
            creatorId = c.long("creator_id"),
            creatorName = c.str("creator_name") ?: c.str("author"),
            body = body,
            createdAt = epochOf(c.str("created_at")),
            score = c.int("score"),
            explicitParentId = explicitParentId(c),
        )
    }

    /** 防御式读取显式父评论字段（当前真实 API 没有，但保留以兼容站点演进）。 */
    private fun explicitParentId(c: JsonObject): String? {
        for (key in listOf("parent_id", "parentId", "reply_to_id", "replyToId", "reply_to", "replyTo", "parent")) {
            val v = c[key] ?: continue
            if (v is JsonNull) continue
            val id = when (v) {
                is JsonObject -> v.long("id") ?: v.str("id")?.toLongOrNull()
                is JsonPrimitive -> v.longOrNull ?: v.contentOrNull?.toLongOrNull()
                else -> null
            }
            if (id != null && id > 0) return id.toString()
        }
        return null
    }

    /** 用评论正文的引用块反推父评论 id（同一作者 + 文本匹配 + 时间更早）。 */
    private fun findQuotedParent(r: RawComment, byCreator: Map<Long, List<RawComment>>): String? {
        if (!r.body.contains("[quote]", ignoreCase = true)) return null
        val m = QUOTE_BLOCK_RE.find(r.body) ?: return null
        val quotedCreatorId = m.groupValues[2].toLongOrNull() ?: return null
        val quotedText = normalizeForQuoteMatch(m.groupValues[3])
        if (quotedText.length < 6) return null
        val candidates = byCreator[quotedCreatorId] ?: return null
        val replyTime = r.createdAt
        return candidates.asSequence()
            .filter { it.id != r.id }
            .filter { replyTime == null || it.createdAt == null || it.createdAt <= replyTime }
            .sortedByDescending { it.createdAt ?: 0L }
            .firstOrNull { p ->
                val parentText = normalizeForQuoteMatch(p.body)
                if (parentText.isEmpty()) return@firstOrNull false
                val snippet = quotedText.take(60)
                parentText.startsWith(snippet) ||
                    parentText.contains(snippet) ||
                    (parentText.length >= 20 && quotedText.contains(parentText.take(40)))
            }
            ?.id
    }

    /** 引用文本归一化：去掉嵌套引用块、HTML 实体、空白差异、结尾省略号。 */
    private fun normalizeForQuoteMatch(body: String): String =
        decodeEntities(QUOTE_STRIP_RE.replace(body, " "))
            .replace(Regex("""\s+"""), " ")
            .trim()
            .lowercase()
            .removeSuffix("...")
            .trim()

    internal fun parseTagsSuggest(raw: String): List<TagSuggestion> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["tags"] as? JsonArray) ?: JsonArray(emptyList())
            else -> return emptyList()
        }
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val n = o.str("name") ?: return@mapNotNull null
            TagSuggestion(name = n, count = o.int("post_count") ?: o.int("images") ?: o.int("count"))
        }
    }

    internal fun parseWikiBody(raw: String): String? {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        val body = (root["body"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (body.isBlank() || body == "null") return null
        return cleanWikiBio(body)
    }

    /** wiki dtext → 干净的画师简介：去掉 [thumb] 块、`thumb #123` / `#12345` 伪链接碎片，压缩空行并限长。 */
    internal fun cleanWikiBio(raw: String): String? {
        var t = raw.replace(Regex("""\[thumb][\s\S]*?\[/thumb]""", RegexOption.IGNORE_CASE), " ")
        t = dtextToText(t)
        t = t.replace(Regex("""(?i)\bthumb\s*#?\d+\b"""), " ")
        t = t.replace(Regex("""(?<![\w#])#\d{4,}\b"""), " ")
        t = t.replace(Regex("""[ \t]{2,}"""), " ")
        t = t.replace(Regex("""\n{3,}"""), "\n\n")
        t = t.trim()
        if (t.isBlank()) return null
        if (t.length <= 1200) return t
        val cut = t.take(1200)
        val atPara = cut.lastIndexOf("\n\n")
        val body = if (atPara > 200) cut.substring(0, atPara) else cut
        return body.trimEnd() + "…"
    }

    // ------------------------------------------------------- dtext / text

    /** e621 dtext → 纯文本（粗略，够前端展示）。 */
    internal fun dtextToText(raw: String): String {
        var t = raw.replace("\r\n", "\n")
        t = t.replace(Regex("""\[\[([^\]|]+)\|?([^\]]*)\]\]""")) { m ->
            val title = m.groupValues[1].trim()
            val label = m.groupValues[2].trim()
            if (label.isNotEmpty()) "$label ($title)" else title
        }
        t = t.replace(Regex("""\[url=([^\]]+)](.*?)\[/url]""", RegexOption.IGNORE_CASE)) { m ->
            "${m.groupValues[2].trim()} (${m.groupValues[1].trim()})"
        }
        t = t.replace(Regex("""\[/?(?:b|i|u|s|sup|sub|spoiler|quote|code|url|wiki|user|post|pool|thumb|color)[^\]]*]""", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("""\[/?[a-zA-Z][^\]]*]"""), "") // 其余 dtext 标签（section/center/expand/...）
        t = t.replace(Regex("""(?m)^h[1-6]\.\s*"""), "")
        t = t.replace(Regex("""(?m)^\*\s+"""), "• ")
        t = t.replace(Regex("""\*\*(.+?)\*\*"""), "$1")
        t = decodeEntities(t)
        return t.trim()
    }

    internal fun dtextToHtml(raw: String): String {
        val text = dtextToText(raw)
        return text.split("\n").joinToString("<br>") { escapeHtml(it) }
    }

    internal fun decodeEntities(s: String): String =
        s.replace("&#44;", ",")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")

    internal fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    // -------------------------------------------------------- json utils

    private fun JsonObject.obj(key: String): JsonObject? = (get(key) as? JsonObject)
    private fun JsonObject.arr(key: String): JsonArray? = (get(key) as? JsonArray)
    private fun JsonObject.str(key: String): String? {
        val v = get(key)
        if (v is JsonNull) return null
        return (v as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
    }
    private fun JsonObject.int(key: String): Int? {
        val v = get(key)
        if (v is JsonNull) return null
        return (v as? JsonPrimitive)?.intOrNull
    }
    private fun JsonObject.long(key: String): Long? {
        val v = get(key)
        if (v is JsonNull) return null
        return (v as? JsonPrimitive)?.longOrNull
    }
    private fun JsonObject.bool(key: String): Boolean? {
        val v = get(key)
        if (v is JsonNull) return null
        return (v as? JsonPrimitive)?.booleanOrNull
    }

    private fun <T> firstNonBlank(vararg values: T?): T? = values.firstOrNull { it != null }
    private fun firstInt(vararg values: Int?): Int? = values.firstOrNull { it != null }
}
