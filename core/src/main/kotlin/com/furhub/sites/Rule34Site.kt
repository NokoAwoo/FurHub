// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.*
import com.furhub.site.*
import kotlinx.serialization.json.*
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Rule 34（rule34.xxx）适配器 —— Gelbooru 风格 dapi，**必须带 user_id + api_key**。
 * 官方文档：https://api.rule34.xxx/（匿名 dapi 已被 CAPTCHA 拦截，无 key 时返回 200 + "Missing authentication..." 字符串）
 *
 * recon 文档：docs/site-research/rule34.md
 *  - 列表：GET /index.php?page=dapi&s=post&q=index&json=1&limit=<1..1000>&pid=<page-1>&tags=<...>&user_id=..&api_key=..
 *  - 单贴：同上 + &id=<postId>（空结果时防御式重试 tags=id:<id>）
 *  - 评论：GET /index.php?page=dapi&s=comment&q=index&post_id=<id>&json=1
 *  - 标签提示：GET /autocomplete.php?q=<prefix>（公开、无需 key，返回 [{label:"wolf (318890)",value:"wolf"}]）
 *
 * 兽圈过滤：isGeneral=true；当 SiteEnv.furryOnly 开启时，查询 tags 里追加兽圈强标签 "furry"（AND），
 * 避免人类内容混入（R34 内容只打 anthro 不打 furry 的会漏，v1 保守取 furry 单标签；Gelbooru 的 OR 语法未验证不用）。
 */
class Rule34Site : Site {
    override val id = "rule34"
    override val name = "Rule 34"
    override val color = "#C0392B"
    override val caps = cap(
        Capability.SEARCH, Capability.HOT, Capability.NEW, Capability.TOP,
        Capability.ARTIST, Capability.TAGS, Capability.APIKEY,
    )
    override val loginModes = setOf("apikey")
    override val isGeneral = true
    override val requiresAuthForNsfw = true
    override val notes = "需要 rule34.xxx 的 user_id + API Key（网站 Account → Options）"

    companion object {
        const val HOST = "api.rule34.xxx"
        const val BASE = "https://api.rule34.xxx"
        const val SITE_PAGE = "https://rule34.xxx"
        const val NEED_KEY_MSG =
            "请到 设置→站点账号→ Rule 34 填入 user_id 与 API Key（网站 Account → Options 获取）"
        const val FURRY_TAG = "furry"
        private const val MAX_LIMIT = 100
    }

    private val jsonHeaders = mapOf("Accept" to "application/json, text/plain, */*")
    private val createdFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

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
        val p = page.coerceIn(1, 1000)
        val lim = limit.coerceIn(1, MAX_LIMIT)
        if (mode == FeedMode.FOLLOWING) {
            return Feed(site = id, page = p, error = "Rule 34 暂不支持关注流：官方 dapi 没有关注/收藏接口（网页的「我的收藏」需要登录网页会话）")
        }
        if (mode == FeedMode.FAVORITES) {
            // 明确「暂不支持」而不是硬编：官方 dapi（api.rule34.xxx）文档只提供 Posts/Comments/Tags/Autocomplete，
            // 没有收藏接口；收藏只能在 rule34.xxx 网页登录后查看（需要网页 PHPSESSID，适配器只有 user_id+API Key）。
            return Feed(
                site = id,
                page = p,
                error = "Rule 34 暂不支持收藏流：官方 API 未提供收藏接口（收藏需登录网页版 rule34.xxx 查看）",
            )
        }
        if (credentials(auth) == null) return Feed(site = id, page = p, error = NEED_KEY_MSG)
        return try {
            val tags = buildFeedTags(mode, tag, nsfw)
            fetchPostFeed(tags, p, lim, auth)
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
    }

    /**
     * 组装列表查询 tags（内部可见，便于单测）。
     *
     * 排序依据（rule34.xxx 官方 Help → Cheat Sheet，2026-12 经 r.jina.ai 读取 api.rule34.xxx 文档页核实）：
     *  - 可排序字段：id / score / user / height / width / parent / source / updated（asc|desc），没有 created；
     *  - HOT/TOP：R34 没有「时间热度」指标 → 用 `sort:score:desc`（最高分=热门/最佳）；
     *  - NEW：`sort:id:desc`（id 单调递增 = 最新发布优先；旧实现用 `sort:updated:desc` 是「最近更新」语义，已修正）；
     *  - 分级：Gelbooru 风格 `rating:safe`（开源/未验证分级 meta 仍按官方 cheatsheet）。
     */
    internal fun buildFeedTags(mode: FeedMode, tag: String?, nsfw: Boolean): String {
        val parts = mutableListOf<String>()
        tag?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += normalizeTag(it) }
        // 兽圈过滤：NEW/TOP/HOT 基础值都为 furry（与用户 tag 空格=AND）
        if (furryOnly()) parts += FURRY_TAG
        when (mode) {
            FeedMode.HOT, FeedMode.TOP -> parts += "sort:score:desc" // R34 无时间热度，HOT/TOP 同为最高分
            FeedMode.NEW -> parts += "sort:id:desc"                  // 最新发布优先
            else -> Unit
        }
        if (!nsfw) parts += "rating:safe" // Gelbooru 风格 meta-tag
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
        timeRange: LongRange?): Feed {
        val q = query.trim()
        if (q.isEmpty()) return Feed(site = id, page = page, error = "请输入搜索关键词")
        val p = page.coerceIn(1, 1000)
        val lim = limit.coerceIn(1, MAX_LIMIT)
        if (credentials(auth) == null) return Feed(site = id, page = p, error = NEED_KEY_MSG)
        return try {
            val tags = buildSearchTags(q, order, nsfw)
            fetchPostFeed(tags, p, lim, auth)
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
    }

    internal fun buildSearchTags(query: String, order: SearchOrder, nsfw: Boolean): String {
        val parts = mutableListOf(normalizeTag(query))
        if (furryOnly()) parts += FURRY_TAG
        when (order) {
            SearchOrder.POPULAR -> parts += "sort:score:desc" // 最高分
            SearchOrder.NEW -> parts += "sort:id:desc" // 最新发布（R34 可排序字段没有 created，id 递增即发布时间）
            SearchOrder.RELEVANCE -> Unit
        }
        if (!nsfw) parts += "rating:safe"
        return parts.joinToString(" ")
    }

    private suspend fun fetchPostFeed(tags: String, page: Int, limit: Int, auth: SiteAuth?): Feed {
        val params = linkedMapOf(
            "s" to "post",
            "q" to "index",
            "json" to "1",
            "limit" to limit.toString(),
            "pid" to (page - 1).toString(),
        )
        if (tags.isNotBlank()) params["tags"] = tags
        val raw = fetchDapi(params, auth, ttl = 120_000)
        val items = parsePosts(raw)
        return Feed(site = id, items = items, page = page, hasMore = items.size >= limit)
    }

    // ---------------------------------------------------------------- post

    override suspend fun post(id: String, auth: SiteAuth?): PostDetail {
        val pid = extractPostId(id) ?: throw ApiException("bad_id", "无效的 Rule 34 作品 id")
        if (credentials(auth) == null) throw ApiException("rule34_need_key", NEED_KEY_MSG)
        val postsJson = try {
            fetchDapi(
                linkedMapOf("s" to "post", "q" to "index", "json" to "1", "limit" to "1", "id" to pid),
                auth, ttl = 120_000,
            )
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw ApiException("post_failed", friendlyError(e))
        }
        var posts = parsePosts(postsJson)
        if (posts.isEmpty()) {
            // 防御式：部分 Gelbooru 实例单贴用 &id= 拿不到，退回 tags=id:xxx
            posts = runCatching {
                val retry = fetchDapi(
                    linkedMapOf("s" to "post", "q" to "index", "json" to "1", "limit" to "1", "tags" to "id:$pid"),
                    auth, ttl = 120_000,
                )
                parsePosts(retry)
            }.getOrDefault(emptyList())
        }
        val postObj = firstPostObject(postsJson) ?: throw ApiException("not_found", "Rule 34 作品不存在或已被删除")
        val commentsJson = runCatching {
            fetchDapi(
                linkedMapOf("s" to "comment", "q" to "index", "json" to "1", "post_id" to pid),
                auth, ttl = 60_000,
            )
        }.getOrNull()
        return parsePostDetailFromObject(postObj, commentsJson)
    }

    // -------------------------------------------------------------- artist

    override suspend fun artist(name: String, page: Int, auth: SiteAuth?): ArtistProfile {
        val artistName = normalizeArtist(name)
        if (artistName.isEmpty()) throw ApiException("bad_artist", "缺少画师名")
        if (credentials(auth) == null) throw ApiException("rule34_need_key", NEED_KEY_MSG)
        val p = page.coerceIn(1, 1000)
        // Gelbooru 系画师就是普通 tag；防御式先按 name、空结果再试 artist:<name>
        suspend fun tryFeed(tag: String): Feed {
            val parts = mutableListOf(tag)
            if (furryOnly()) parts += FURRY_TAG
            return try {
                fetchPostFeed(parts.joinToString(" "), p, 30, auth)
            } catch (e: Exception) {
                Feed(site = id, page = p, error = friendlyError(e))
            }
        }
        var feed = tryFeed(artistName)
        var usedTag = artistName
        if (feed.items.isEmpty()) {
            val alt = tryFeed("artist:$artistName")
            if (alt.items.isNotEmpty() || alt.error == null) {
                feed = alt
                usedTag = "artist:$artistName"
            }
        }
        if (feed.items.isEmpty() && feed.error != null) {
            throw ApiException("artist_failed", feed.error ?: "画师作品加载失败")
        }
        if (feed.items.isEmpty()) {
            throw ApiException("artist_not_found", "未找到 Rule 34 画师「$artistName」（可能没有作品或标签名不同）")
        }
        val tagUrl = "$SITE_PAGE/index.php?page=post&s=list&tags=${Http.enc(usedTag)}"
        val stats = LinkedHashMap<String, String>()
        stats["本页作品"] = feed.items.size.toString()
        // 标签作品数：公开 autocomplete（label 里带作品数）能查到精确 tag 时补上，失败不影响画师页
        runCatching { tagSuggest(usedTag) }.getOrDefault(emptyList()).let { tags ->
            findTagCount(tags, usedTag)?.let { stats["作品数"] = it.toString() }
        }
        return ArtistProfile(
            site = id,
            author = Author(name = artistName, id = usedTag, url = tagUrl),
            bio = null,
            stats = stats,
            feed = feed,
            links = listOf(NamedLink("Rule 34 标签页", tagUrl)),
        )
    }

    // -------------------------------------------------------------- 互动

    /**
     * v1.2 结论：rule34.xxx 的 dapi 只读，网页投票需要登录会话（PHPSESSID）再 POST
     * `page=post&s=vote`；本适配器只有 user_id + API Key（无会话）→ **暂不支持站内点赞/投票**。
     * actionState 返回 null（前端隐藏互动按钮），interact 给出明确中文说明。
     */
    override suspend fun actionState(id: String, auth: SiteAuth?): ActionState? = null

    override suspend fun interact(id: String, action: String, auth: SiteAuth?): ActionState? =
        throw ApiException("unsupported", "Rule 34 暂不支持站内点赞/投票：官方 dapi 为只读，网页投票需要登录会话 Cookie")

    // ---------------------------------------------------------- tagSuggest

    /** 公开 autocomplete 端点（无需 key），label 里形如 "wolf (318890)"。 */
    override suspend fun tagSuggest(q: String): List<TagSuggestion> {
        val query = q.trim()
        if (query.isEmpty()) return emptyList()
        return try {
            Http.throttle(HOST, 350)
            val raw = Http.textCached(
                "$BASE/autocomplete.php?q=${Http.enc(query)}",
                jsonHeaders, ttlMs = 300_000,
            )
            parseTagSuggest(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    // ---------------------------------------------------------------- auth

    /** rule34：username 存 user_id、password 存 api_key（后端 apikey 表单约定）。 */
    override suspend fun login(username: String, password: String): SiteAuth? {
        val uid = username.trim()
        val key = password.trim()
        if (uid.isEmpty() || key.isEmpty()) {
            throw ApiException("credential_required", "请填写 rule34.xxx 的 user_id 与 API Key")
        }
        val probe = SiteAuth(username = uid, apiKey = key)
        if (!probeAuth(probe)) {
            throw ApiException("unauthorized", "Rule 34 API Key 校验失败，请确认 user_id 与 API Key（网站 Account → Options）")
        }
        return probe.copy(displayName = "R34:$uid")
    }

    override suspend fun validate(auth: SiteAuth): Boolean = probeAuth(auth)

    private suspend fun probeAuth(auth: SiteAuth): Boolean {
        if (credentials(auth) == null) return false
        return try {
            val raw = fetchDapi(
                linkedMapOf("s" to "post", "q" to "index", "json" to "1", "limit" to "1"),
                auth, ttl = 0,
            )
            !isMissingAuth(raw)
        } catch (_: Exception) {
            false
        }
    }

    // --------------------------------------------------------------- HTTP

    private fun furryOnly(): Boolean = try {
        SiteEnv.furryOnly
    } catch (_: Throwable) {
        true // 开关未就绪时保守开启兽圈过滤
    }

    private fun credentials(auth: SiteAuth?): Pair<String, String>? {
        val uid = auth?.username?.trim()
        val key = auth?.apiKey?.trim()
        if (uid.isNullOrEmpty() || key.isNullOrEmpty()) return null
        return uid to key
    }

    private fun dapiUrl(params: Map<String, String>, auth: SiteAuth?): String {
        val sb = StringBuilder(BASE).append("/index.php?page=dapi")
        for ((k, v) in params) sb.append('&').append(k).append('=').append(Http.enc(v))
        credentials(auth)?.let { (uid, key) ->
            sb.append("&user_id=").append(Http.enc(uid))
            sb.append("&api_key=").append(Http.enc(key))
        }
        return sb.toString()
    }

    private suspend fun fetchDapi(params: Map<String, String>, auth: SiteAuth?, ttl: Long): String {
        Http.throttle(HOST, 350)
        val url = dapiUrl(params, auth)
        val body = if (ttl <= 0) Http.text(url, jsonHeaders) else Http.textCached(url, jsonHeaders, ttlMs = ttl)
        if (isMissingAuth(body)) throw ApiException("rule34_need_key", NEED_KEY_MSG)
        return body
    }

    internal fun isMissingAuth(raw: String): Boolean {
        val t = raw.trim()
        return t.contains("Missing authentication", ignoreCase = true) ||
            (t.startsWith("{") && t.contains("authentication", ignoreCase = true))
    }

    private fun friendlyError(e: Exception): String {
        if (e is ApiException) {
            return when (e.code) {
                "rule34_need_key" -> NEED_KEY_MSG
                "http_403" -> "Rule 34 拒绝访问（匿名 dapi 已被 CAPTCHA 拦截，请配置 API Key）"
                "http_401" -> "Rule 34 API Key 无效，请在设置中重新填写"
                "http_404" -> "Rule 34 接口不存在或作品已删除"
                "http_429" -> "Rule 34 请求过于频繁，请稍后再试"
                "http_5xx" -> "Rule 34 服务器错误，请稍后再试"
                "post_failed", "bad_id", "bad_artist", "artist_not_found", "artist_failed",
                "not_found", "unauthorized", "credential_required" -> e.message ?: "请求失败"
                else -> "Rule 34 请求失败：${e.message ?: "网络错误"}"
            }
        }
        return "Rule 34 请求失败：${e.message ?: "网络错误"}"
    }

    private fun extractPostId(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        t.toLongOrNull()?.let { return it.toString() }
        Regex("""(?:id=|posts/|post/)(\d{1,12})""").find(t)?.let { return it.groupValues[1] }
        return Regex("""(\d{1,12})""").find(t)?.groupValues?.getOrNull(1)
    }

    internal fun normalizeTag(tag: String): String {
        var s = tag.trim()
        if (s.startsWith("#")) s = s.substring(1)
        return s.replace('_', '_').trim() // 保留 r34 的下划线标签风格
    }

    internal fun normalizeArtist(name: String): String {
        var s = name.trim()
        if (s.startsWith("http", ignoreCase = true)) {
            // 支持粘贴 rule34 标签页 URL：...&tags=wolf
            Regex("""[?&]tags=([^&]+)""").find(s)?.let { m ->
                s = runCatching { java.net.URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrDefault(m.groupValues[1])
            }
            s = s.replace('+', ' ').trim()
        }
        if (s.startsWith("artist:", ignoreCase = true)) s = s.substringAfter(':').trim()
        s = s.substringAfterLast('/').trim()
        if (s.startsWith("id=")) s = s.substringAfter('=').trim()
        return s.trim()
    }

    // ------------------------------------------------------------ parsing

    internal fun parsePosts(raw: String): List<Item> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["post"] as? JsonArray) ?: JsonArray(emptyList())
            else -> return emptyList()
        }
        return arr.mapNotNull { (it as? JsonObject)?.let(::parsePost) }
    }

    internal fun parsePost(o: JsonObject): Item? {
        val idNum = o.str("id") ?: o.long("id")?.toString() ?: return null
        val tags = o.str("tags")?.split(Regex("\\s+"))?.filter { it.isNotBlank() } ?: emptyList()
        val fileRaw = o.str("file_url")
        val ext = fileRaw?.substringBefore('?')?.substringAfterLast('.', "")?.lowercase()
        val isVideo = ext in setOf("mp4", "webm", "mov")
        return Item(
            site = id,
            id = idNum,
            url = "$SITE_PAGE/index.php?page=post&s=view&id=$idNum",
            title = null,
            author = null,
            thumbnail = img(id, o.str("preview_url")),
            preview = img(id, o.str("sample_url") ?: o.str("preview_url")),
            width = o.int("width"),
            height = o.int("height"),
            rating = mapRating(o.str("rating")),
            tags = tags,
            score = o.int("score"),
            favCount = null,
            commentCount = o.int("comment_count"),
            viewCount = null,
            pageCount = 1,
            createdAt = parseCreatedAt(o.str("created_at") ?: o.str("change")),
            kind = if (isVideo) "video" else "image",
            excerpt = null,
        )
    }

    internal fun parsePostDetail(postsJson: String, commentsJson: String?): PostDetail {
        val obj = firstPostObject(postsJson) ?: throw ApiException("not_found", "Rule 34 作品不存在或已被删除")
        return parsePostDetailFromObject(obj, commentsJson)
    }

    private fun firstPostObject(raw: String): JsonObject? {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return null
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["post"] as? JsonArray) ?: return null
            else -> return null
        }
        return arr.firstOrNull() as? JsonObject
    }

    private fun parsePostDetailFromObject(o: JsonObject, commentsJson: String?): PostDetail {
        val item = parsePost(o) ?: throw ApiException("parse_failed", "Rule 34 作品数据解析失败")
        val fileUrl = o.str("file_url")
        val sample = o.str("sample_url")
        val preview = o.str("preview_url")
        val images = if (fileUrl != null || sample != null) {
            listOf(
                ImageRef(
                    thumbnail = img(id, preview),
                    sample = img(id, sample ?: preview),
                    full = img(id, fileUrl ?: sample) ?: (fileUrl ?: sample)!!,
                    width = o.int("width"),
                    height = o.int("height"),
                ),
            )
        } else emptyList()
        val sources = buildList {
            o.str("source")?.split(Regex("\\s+"))?.forEach { s ->
                if (s.startsWith("http")) add(s)
            }
        }.distinct()
        val comments = commentsJson?.let { runCatching { parseComments(it) }.getOrNull() } ?: emptyList()
        return PostDetail(
            item = item,
            descriptionHtml = null,
            descriptionText = o.str("description")?.takeIf { it.isNotBlank() },
            images = images,
            sources = sources,
            comments = comments,
            novel = null,
        )
    }

    internal fun parseComments(raw: String): List<Comment> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val arr: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["comment"] as? JsonArray) ?: JsonArray(emptyList())
            else -> return emptyList()
        }
        return arr.mapNotNull { el ->
            val c = el as? JsonObject ?: return@mapNotNull null
            val cid = c.str("id") ?: c.long("id")?.toString() ?: return@mapNotNull null
            val body = c.str("body") ?: return@mapNotNull null
            val creator = c.str("creator") ?: c.str("creator_name")
            Comment(
                id = cid,
                author = creator?.let {
                    Author(
                        name = it,
                        id = c.str("creator_id") ?: c.long("creator_id")?.toString(),
                        url = null,
                    )
                },
                text = decodeEntities(body),
                createdAt = parseCreatedAt(c.str("created_at")),
            )
        }.sortedBy { it.createdAt ?: Long.MAX_VALUE }
    }

    /** 在 autocomplete 结果里找精确 tag（忽略大小写/下划线/空格差异）的作品数。 */
    internal fun findTagCount(tags: List<TagSuggestion>, name: String): Int? {
        val target = name.trim().lowercase().replace(' ', '_')
        if (target.isEmpty()) return null
        return tags.firstOrNull {
            it.name.trim().lowercase().replace(' ', '_') == target && it.count != null
        }?.count
    }

    /** autocomplete.php 返回 [{"label":"wolf (318890)","value":"wolf"},...]。 */
    internal fun parseTagSuggest(raw: String): List<TagSuggestion> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonArray ?: return emptyList()
        return root.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val value = o.str("value")
            val label = o.str("label")
            val name = (value ?: label?.substringBefore(" (")?.trim())?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val count = label?.let { l ->
                Regex("""\((\d+)\)\s*$""").find(l)?.groupValues?.getOrNull(1)?.toIntOrNull()
            }
            TagSuggestion(name = decodeEntities(name), count = count)
        }
    }

    internal fun mapRating(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        "explicit" -> "explicit"
        "questionable", "questionable/suggestive" -> "questionable"
        "safe", "general" -> "safe"
        "sensitive", "mature" -> "questionable"
        null, "" -> null
        else -> normRating(raw)
    }

    /** Gelbooru 风格 "2024-01-01 12:34:56"（UTC）→ epoch millis；也兼容 ISO / epoch。 */
    internal fun parseCreatedAt(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val t = raw.trim()
        t.toLongOrNull()?.let { return if (it < 10_000_000_000L) it * 1000 else it }
        return try {
            LocalDateTime.parse(t, createdFmt).toInstant(ZoneOffset.UTC).toEpochMilli()
        } catch (_: Exception) {
            epochOf(t)
        }
    }

    internal fun decodeEntities(s: String): String =
        s.replace("&#039;", "'")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
}
