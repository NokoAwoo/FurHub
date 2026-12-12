// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.*
import com.furhub.site.*
import kotlinx.serialization.json.*

/**
 * Furbooru（Philomena JSON API）适配器。
 * recon 文档：docs/site-research/furbooru.md
 *
 * 要点：
 *  - 匿名只读，无登录体系（URL 不带 auth）
 *  - `GET /api/v1/json/search/images` → {total, images[], interactions[]}，per_page 上限 50
 *  - 排序 sf=created_at|score|wilson_score|faves|comment_count|relevance
 *  - 本环境限制：q 里「标签 + created_at.gte:」混排会返回 0；日期过滤器单独成查询才生效。
 *    因此无 tag 的 feed 用日期过滤器；带 tag 的 feed 只发标签（period 退化为全时段排序）。
 *  - 多词 q 本环境基本返回 0 → search 降级取首词重试一次（真实 Philomena 支持 AND）。
 *  - 全站只有 safe / suggestive 两种分级，sfw 参数实测无效 → 适配器按 rating 客户端过滤。
 */
class FurbooruSite : Site {
    override val id = "furbooru"
    override val name = "Furbooru"
    override val color = "#7A4FBF"
    override val caps = cap(
        Capability.SEARCH, Capability.HOT, Capability.NEW, Capability.TOP,
        Capability.ARTIST, Capability.TAGS,
    )
    override val imageReferer = "https://furbooru.org/"
    override val notes = "Philomena API，匿名可浏览。内容分级仅 safe / suggestive。"
    override val requiresAuthForNsfw = false

    companion object {
        const val HOST = "furbooru.org"
        const val BASE = "https://furbooru.org"
        const val API = "$BASE/api/v1/json"
        private const val MAX_PER_PAGE = 50
    }

    private val jsonHeaders = mapOf("Accept" to "application/json")
    private val ratingTags = setOf("safe", "suggestive", "questionable", "explicit")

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
        val perPage = limit.coerceIn(6, MAX_PER_PAGE)
        val t = tag?.trim()?.takeIf { it.isNotEmpty() }?.let(::normalizeTag)
        if (mode == FeedMode.FOLLOWING || mode == FeedMode.FAVORITES) {
            return Feed(site = id, page = p, error = "Furbooru 不支持${if (mode == FeedMode.FOLLOWING) "关注流" else "收藏流"}（无账号体系）")
        }
        return try {
            val sort = when (mode) {
                FeedMode.HOT -> "wilson_score"
                FeedMode.TOP -> "score"
                else -> "created_at"
            }
            val q = buildQuery(tag = t, period = period)
            fetchImageFeed(q, p, perPage, sort, nsfw)
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
    }

    /** 组装 Philomena 搜索 q（内部可见，便于单测）。 */
    internal fun buildQuery(tag: String?, period: Period): String {
        val t = tag?.trim()?.takeIf { it.isNotEmpty() }
        if (t != null) {
            // 本环境标签与日期过滤器不能混排：带标签时退化为全时段排序
            return normalizeTag(t)
        }
        dateFrom(period)?.let { return "created_at.gte:$it" }
        return "*"
    }

    private fun dateFrom(period: Period): String? {
        if (period == Period.ALL) return null
        val now = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
        val days = when (period) {
            Period.DAY -> 1L
            Period.WEEK -> 7L
            Period.MONTH -> 30L
            Period.ALL -> return null
        }
        return now.minusDays(days).toString()
    }

    private suspend fun fetchImageFeed(
        q: String,
        page: Int,
        perPage: Int,
        sort: String,
        nsfw: Boolean,
    ): Feed {
        val url = buildString {
            append(API).append("/search/images?q=").append(Http.enc(q))
            append("&page=").append(page).append("&per_page=").append(perPage)
            append("&sf=").append(sort).append("&sd=desc")
            if (!nsfw) append("&sfw=1")
        }
        val body = fetch(url, ttl = 120_000)
        return parseImageList(body, page, perPage, nsfw)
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
        val perPage = limit.coerceIn(6, MAX_PER_PAGE)
        val sort = when (order) {
            SearchOrder.NEW -> "created_at"
            SearchOrder.POPULAR -> "score"
            SearchOrder.RELEVANCE -> "relevance"
        }
        return try {
            var feed = fetchImageFeed(q, p, perPage, sort, nsfw)
            // 本环境多词查询不支持 AND：0 结果时降级取首词重试一次
            if (feed.items.isEmpty() && q.contains(' ')) {
                val first = q.split(' ', '\u3000').firstOrNull { it.isNotBlank() }
                if (!first.isNullOrBlank() && first != q) {
                    feed = fetchImageFeed(first, p, perPage, sort, nsfw)
                }
            }
            feed
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
    }

    // ---------------------------------------------------------------- post

    override suspend fun post(id: String, auth: SiteAuth?): PostDetail {
        val iid = extractImageId(id) ?: throw ApiException("bad_id", "无效的 Furbooru 作品 id")
        val detailJson = try {
            fetch("$API/images/$iid", ttl = 120_000)
        } catch (e: Exception) {
            throw ApiException("post_failed", friendlyError(e))
        }
        val commentsJson = runCatching {
            fetch("$API/search/comments?q=${Http.enc("image_id:$iid")}&page=1&per_page=100", ttl = 60_000)
        }.getOrNull()
        return parseDetail(detailJson, commentsJson)
    }

    // -------------------------------------------------------------- artist

    override suspend fun artist(name: String, page: Int, auth: SiteAuth?): ArtistProfile {
        val raw = name.trim()
        if (raw.isEmpty()) throw ApiException("bad_artist", "缺少画师名")
        val artistName = normalizeArtist(raw)
        if (artistName.isEmpty()) throw ApiException("bad_artist", "缺少画师名")
        val p = page.coerceIn(1, 1000)
        val feed = try {
            fetchImageFeed("artist:$artistName", p, 24, "created_at", nsfw = true)
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
        // 标签页拿简介与作品数（失败可忽略）
        var bio: String? = null
        var tagImages: Int? = null
        val slugCandidates = listOf(
            "artist-colon-" + artistName.replace(' ', '+'),
            "artist-colon-" + artistName,
            artistName.replace(' ', '+'),
        ).distinct()
        for (slug in slugCandidates) {
            val tagJson = runCatching { fetch("$API/tags/${Http.enc(slug)}", ttl = 300_000) }.getOrNull() ?: continue
            val tagObj = parseTagObject(tagJson) ?: continue
            val desc = tagObj.str("description")
            if (!desc.isNullOrBlank()) bio = desc
            tagImages = tagObj.int("images")
            break
        }
        if (feed.items.isEmpty() && bio == null && tagImages == null) {
            throw ApiException("artist_not_found", "未找到 Furbooru 画师「$raw」，可能没有作品或名字拼写有误")
        }
        val searchUrl = "$BASE/search?q=${Http.enc("artist:$artistName")}"
        val stats = LinkedHashMap<String, String>()
        (tagImages ?: feed.total)?.let { stats["作品数"] = it.toString() }
        return ArtistProfile(
            site = id,
            author = Author(name = artistName, url = searchUrl),
            bio = bio,
            stats = stats,
            feed = feed,
            links = listOf(
                NamedLink("Furbooru 作品页", searchUrl),
                NamedLink("标签页", "$BASE/tags/artist-colon-" + artistName.replace(' ', '+')),
            ),
        )
    }

    /** Furbooru 无登录体系（匿名只读），不支持站内互动；前端隐藏按钮，仅本地收藏可用。 */
    override suspend fun actionState(id: String, auth: SiteAuth?): ActionState? = null

    // ---------------------------------------------------------- tagSuggest

    override suspend fun tagSuggest(q: String): List<TagSuggestion> {
        val query = q.trim()
        if (query.isEmpty()) return emptyList()
        val pattern = if (query.endsWith("*")) query else "$query*"
        return try {
            Http.throttle(HOST, 350)
            val raw = Http.textCached(
                "$API/search/tags?q=${Http.enc(pattern)}&per_page=10",
                jsonHeaders, ttlMs = 300_000,
            )
            parseTagSuggest(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    // --------------------------------------------------------------- HTTP

    private suspend fun fetch(url: String, ttl: Long): String {
        Http.throttle(HOST, 350)
        return Http.textCached(url, jsonHeaders, ttlMs = ttl)
    }

    private fun friendlyError(e: Exception): String {
        if (e is ApiException) {
            return when (e.code) {
                "http_404" -> "Furbooru 资源不存在或已被删除"
                "http_400" -> "Furbooru 搜索语法有误（本环境不支持多条件混排）"
                "http_403" -> "Furbooru 拒绝访问，请稍后再试"
                "http_429" -> "Furbooru 请求过于频繁，请稍后再试"
                "http_5xx" -> "Furbooru 服务器错误，请稍后再试"
                "post_failed", "bad_id", "bad_artist", "artist_not_found" -> e.message ?: "请求失败"
                else -> "Furbooru 请求失败：${e.message ?: "网络错误"}"
            }
        }
        return "Furbooru 请求失败：${e.message ?: "网络错误"}"
    }

    private fun extractImageId(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        t.toLongOrNull()?.let { return it.toString() }
        return Regex("""(?:images/)?(\d{1,12})(?:[/?#].*)?$""").find(t)?.groupValues?.getOrNull(1)
    }

    internal fun normalizeTag(tag: String): String {
        var s = tag.trim()
        if (s.startsWith("#")) s = s.substring(1)
        s = s.replace('_', ' ').replace('+', ' ')
        return s.trim()
    }

    internal fun normalizeArtist(name: String): String {
        var s = name.trim()
        if (s.startsWith("artist:", ignoreCase = true)) s = s.substringAfter(':').trim()
        s = s.substringAfterLast('/').trim()
        if (s.startsWith("artist-colon-")) s = s.removePrefix("artist-colon-")
        return s.replace('_', ' ').replace('+', ' ').trim()
    }

    // ------------------------------------------------------------ parsing

    internal fun parseImageList(raw: String, page: Int, perPage: Int, nsfw: Boolean): Feed {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: return Feed(site = id, page = page, error = "Furbooru 数据解析失败")
        val arr = root["images"] as? JsonArray
        val total = root.int("total")
        var items = arr?.mapNotNull { (it as? JsonObject)?.let(::parseImage) } ?: emptyList()
        if (!nsfw) items = items.filter { it.rating == "safe" }
        val hasMore = items.isNotEmpty() && (total?.let { page * perPage < it } ?: (items.size >= perPage))
        return Feed(site = id, items = items, page = page, hasMore = hasMore, total = total)
    }

    internal fun parseImage(o: JsonObject): Item {
        val reps = o.obj("representations")
        val tags = o.arr("tags")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.filter { it.isNotBlank() } ?: emptyList()
        val idNum = o.long("id")?.toString() ?: ""
        val artistTag = tags.firstOrNull { it.startsWith("artist:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }
        val uploader = o.str("uploader")
        val author = (artistTag ?: uploader)?.let {
            Author(
                name = it,
                url = if (artistTag != null) "$BASE/search?q=${Http.enc("artist:$it")}" else null,
            )
        }
        val format = o.str("format")?.lowercase()
        val animated = o.bool("animated") == true
        val isVideo = animated || format in setOf("webm", "mp4", "mov")
        val thumb = o.str("thumb") ?: reps?.str("thumb") ?: reps?.str("thumb_small")
        val preview = reps?.str("medium") ?: reps?.str("large") ?: reps?.str("full")
        val full = reps?.str("full") ?: reps?.str("large") ?: o.str("view_url")
        return Item(
            site = id,
            id = idNum,
            url = "$BASE/images/$idNum",
            title = sanitizeTitle(o.str("name")),
            author = author,
            thumbnail = img(id, thumb),
            preview = img(id, preview),
            width = o.int("width"),
            height = o.int("height"),
            rating = ratingOf(tags),
            tags = tags.filter { it.lowercase() !in ratingTags },
            score = o.int("score"),
            favCount = o.int("faves"),
            commentCount = o.int("comment_count"),
            viewCount = null,
            pageCount = 1,
            createdAt = epochOf(o.str("created_at")),
            kind = if (isVideo) "video" else "image",
            excerpt = null,
        )
    }

    internal fun parseDetail(detailJson: String, commentsJson: String?): PostDetail {
        val root = runCatching { Json.parseToJsonElement(detailJson) }.getOrNull()
        val imageObj = when {
            root is JsonObject && root["image"] is JsonObject -> root["image"] as JsonObject
            root is JsonObject && root.containsKey("id") -> root
            else -> null
        } ?: throw ApiException("post_failed", "Furbooru 作品不存在或已被删除")
        val item = parseImage(imageObj)
        val reps = imageObj.obj("representations")
        val full = reps?.str("full") ?: reps?.str("large") ?: item.preview ?: item.thumbnail
        val images = if (full != null) {
            listOf(
                ImageRef(
                    thumbnail = item.thumbnail,
                    sample = reps?.str("medium")?.let { img(id, it) } ?: item.preview,
                    full = img(id, full) ?: full,
                    width = item.width,
                    height = item.height,
                ),
            )
        } else emptyList()

        val description = imageObj.str("description").orEmpty()
        val sources = buildList {
            imageObj.arr("source_urls")?.forEach { el ->
                (el as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            imageObj.str("source_url")?.takeIf { it.isNotBlank() }?.let { add(it) }
        }.distinct()
        val comments = commentsJson?.let { runCatching { parseComments(it) }.getOrNull() } ?: emptyList()
        return PostDetail(
            item = item,
            descriptionHtml = if (description.isBlank()) null else escapeHtml(description).replace("\r\n", "\n").replace("\n", "<br>"),
            descriptionText = description.takeIf { it.isNotBlank() },
            images = images,
            sources = sources,
            comments = comments,
            novel = null,
        )
    }

    internal fun parseComments(raw: String): List<Comment> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return emptyList()
        val arr = root["comments"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val c = el as? JsonObject ?: return@mapNotNull null
            val cid = c.long("id")?.toString() ?: return@mapNotNull null
            val body = c.str("body") ?: return@mapNotNull null
            val avatar = c.str("avatar")?.let { if (it.startsWith("/")) "$BASE$it" else it }
            Comment(
                id = cid,
                author = Author(
                    name = c.str("author") ?: "匿名",
                    id = c.long("user_id")?.toString(),
                    avatar = img(id, avatar),
                ),
                text = body,
                createdAt = epochOf(c.str("created_at")),
            )
        }.sortedBy { it.createdAt ?: Long.MAX_VALUE }
    }

    internal fun parseTagSuggest(raw: String): List<TagSuggestion> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return emptyList()
        val arr = root["tags"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val n = o.str("name") ?: return@mapNotNull null
            TagSuggestion(name = n, count = o.int("images"))
        }
    }

    internal fun parseTagObject(raw: String): JsonObject? {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        return (root["tag"] as? JsonObject) ?: root
    }

    internal fun ratingOf(tags: List<String>): String? {
        val lower = tags.map { it.lowercase() }
        return when {
            lower.any { it == "explicit" } -> "explicit"
            lower.any { it == "questionable" || it == "suggestive" } -> "questionable"
            lower.any { it == "safe" } -> "safe"
            else -> null
        }
    }

    /** Philomena 的 image.name 有时为空、有时是上传内容哈希（如 bafkrei...），这类不应当标题。 */
    internal fun sanitizeTitle(raw: String?): String? {
        var t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        t = t.substringBefore('?').trim() // 去掉 "?name=orig" 之类的 URL 参数
        if (t.isEmpty()) return null
        // IPFS/base58/base32 等「无空格长串」视为内容哈希（bafkrei.../Qm... 等）
        if (t.length in 40..120 && t.none { it.isWhitespace() }) return null
        if (Regex("""^[0-9a-fA-F]{32,}$""").matches(t)) return null // md5/sha 十六进制
        // 原文件名（IMG_0458.jpeg / xxx.jpg 等）不当标题
        if (Regex("""(?i)\.(jpe?g|png|gif|webp|bmp|tiff?|avif|mp4|webm|mov)$""").containsMatchIn(t)) return null
        if (t.length > 60) return null
        return t
    }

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
}
