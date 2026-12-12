// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.*
import com.furhub.site.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import java.util.concurrent.ConcurrentHashMap

/**
 * Pixiv 网页 ajax API 适配器（匿名 SFW 可用，cookie=PHPSESSID 解锁关注流/R18）。
 * recon 文档：docs/site-research/pixiv.md
 *
 * 要点：
 *  - 搜索 `/ajax/search/artworks/{word}` 必须有 word；
 *  - 全站排行榜 `/touch/ajax/ranking/illust` 是真实接口（18 条/页、只有 illustId+rank、**不支持 tag 过滤**），
 *    兽圈过滤时它每页只剩 ~1 条兽人作品 → HOT/TOP 旧实现「只出 1 张」的根因。
 *    现在 HOT/TOP 主路径 = 搜索（每页 36 条）+ 服务端 " ケモノ" AND 过滤（见 [hotFeed]）；
 *    榜单只作为搜索失败时的兜底。
 *  - 站内互动（收藏/点赞）走 `/ajax/illusts/bookmarks/{add,delete}` 与 `/ajax/illusts/like`，
 *    需要 Cookie（PHPSESSID）+ `x-csrf-token`（从作品页 HTML 的 init-config/Next.js 预加载状态取，见 [parseCsrfToken]）。
 *  - 多页图片 `/ajax/illust/{id}/pages`；评论接口不存在（404）→ comments 恒空（已知限制）。
 *  - 图片必须 Referer: https://www.pixiv.net/（由 Site.imageReferer 交给图片代理）。
 *  - 关注流 `/ajax/follow_latest/illust` 需 cookie：无 cookie 400，无效 cookie 401。
 *  - isGeneral=true：开启兽圈过滤（SiteEnv.furryOnly）时，搜索/发现流查询词追加 " ケモノ"（AND）。
 */
class PixivSite : Site {
    override val id = "pixiv"
    override val name = "Pixiv"
    override val color = "#0096FA"
    override val caps = cap(
        Capability.SEARCH, Capability.HOT, Capability.NEW, Capability.TOP,
        Capability.ARTIST, Capability.NOVEL, Capability.TAGS, Capability.FOLLOWING,
        Capability.FAVORITES, Capability.LOGIN_COOKIE,
    )
    override val loginModes = setOf("cookie")
    override val imageReferer = "https://www.pixiv.net/"
    override val requiresAuthForNsfw = true
    /** 通用站点（Pixiv 本身不是兽圈站）：开启兽圈过滤时查询词追加 ケモノ。 */
    override val isGeneral = true
    override val notes = "匿名可看 SFW；粘贴 PHPSESSID Cookie 解锁关注流与 R18。默认只搜兽圈内容（可在设置关闭）。"

    companion object {
        const val HOST = "www.pixiv.net"
        const val BASE = "https://www.pixiv.net"
        /** 匿名没有排行榜/通用最新接口，发现流用该种子词；ケモノ 是 pixiv 兽圈核心标签。 */
        const val DEFAULT_DISCOVER_WORD = "ケモノ"
        /** 兽圈过滤开启时追加的 AND 标签（pixiv 空格 = AND，实测 "wolf ケモノ" 均为兽人标签）。 */
        const val FURRY_TAG = "ケモノ"
        private const val MAX_ARTIST_PAGE = 100
        /** 每日排行榜（touch ajax）端点，2026-12 实测匿名可用；每页 18 个 {illustId, rank}。 */
        const val RANKING_API = "$BASE/touch/ajax/ranking/illust"
        /** 批量作品详情（touch ajax），一次最多 72 个 id 实测可用。 */
        const val DETAILS_MANY_API = "$BASE/touch/ajax/illust/details/many"
        /** 当前登录用户（cookie 有效时返回 userData.id）。 */
        const val SELF_API = "$BASE/ajax/user/self"
        /** 关注画师新作（旧版 web ajax，每页混排；body.thumbnails.illust 才是作品数组）。 */
        const val FOLLOW_LATEST_API = "$BASE/ajax/follow_latest/illust"
        /** 新版统一关注时间线（Next.js 页面在用，cursor 分页）。 */
        const val FOLLOW_UNIFIED_API = "$BASE/ajax/follow_latest"
        /** 关注用户列表：rest=show 公开关注 / rest=hide 悄悄关注。 */
        const val FOLLOW_USERS_API = "$BASE/ajax/user"
        /** 收藏（bookmarks）：rest=show 公开 / rest=hide 私有（悄悄收藏）。 */
        const val BOOKMARKS_API = "$BASE/ajax/user"
        /** 收藏（bookmark）写入：pixiv web 2026 真实端点（已用真实 JS/recon 核对）。 */
        const val BOOKMARK_ADD_API = "$BASE/ajax/illusts/bookmarks/add"
        const val BOOKMARK_DELETE_API = "$BASE/ajax/illusts/bookmarks/delete"
        /** 点赞（いいね）写入；官方帮助：每件作品每天只能赞一次、不能删除误点的赞 → unlike 不支持。 */
        const val LIKE_API = "$BASE/ajax/illusts/like"
        const val NEED_COOKIE_MSG =
            "Pixiv 关注流/收藏需要登录：请到 设置→站点账号→Pixiv 粘贴已登录浏览器的 Cookie（PHPSESSID=...）"
        const val NEED_COOKIE_INTERACT_MSG =
            "Pixiv 收藏/点赞需要登录：请到 设置→站点账号→Pixiv 粘贴已登录浏览器的 Cookie（PHPSESSID=...）"
        const val CSRF_FAILED_MSG =
            "Pixiv 安全校验失败（取不到 CSRF token 或 Cookie 已过期），请重新登录 Pixiv 后再试"
        const val WRITE_REJECTED_MSG = "Pixiv 互动请求被拒绝：Cookie 可能已过期或 CSRF token 失效，请重新登录 Pixiv 后再试"
        const val BAD_COOKIE_MSG = "Pixiv 登录已失效（Cookie 可能过期或未包含 PHPSESSID），请重新登录 Pixiv"
        const val NEED_SELF_MSG = "无法识别当前 Pixiv 账号（Cookie 可能不完整），请重新登录 Pixiv"
        /** 排行榜每页条数（每日/每周榜固定 18 条/页，最多 28 页）。 */
        private const val RANKING_PAGE_SIZE = 18
        private const val RANKING_MAX_PAGE = 28
        /** 关注流的兜底聚合最多合并多少个关注用户（公开+悄悄），避免一次打太多请求。 */
        private const val MAX_FOLLOW_USERS = 120
        /** 兜底聚合一次最多抓多少个画师的最近作品（每用户 1 个请求）。 */
        private const val MAX_FALLBACK_ARTISTS = 24
        /** 关注流/收藏接口每页上限。 */
        private const val BOOKMARK_PAGE_SIZE = 48

        /** 排行榜/批量详情没有服务端兽圈过滤，这里做标签后置判定（与 App 层保持同一语义）。 */
        internal val FURRY_MARKERS = setOf(
            "furry", "fur", "anthro", "anthropomorphic", "fursona", "fursuit", "scalie", "feral", "yiff",
            "kemono", "kemonomimi", "ケモノ", "けもの", "獣人", "獸人", "兽人", "ケモミミ", "獣耳", "兽耳",
            "オスケモ", "メスケモ", "pokemon", "pokémon", "digimon", "mlp", "my little pony", "sonic",
            "zootopia", "beastars", "animal crossing", "けものフレンズ", "kemono friends", "dragon", "canine",
            "feline", "equine", "scalies", "werewolf",
        )
    }

    private val userAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val jsonHeaders = mapOf(
        "User-Agent" to userAgent,
        "Accept" to "application/json, text/plain, */*",
        "Referer" to imageReferer!!,
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8,ja;q=0.7",
    )
    private val htmlHeaders = mapOf(
        "User-Agent" to userAgent,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Referer" to imageReferer!!,
        "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8,ja;q=0.7",
    )

    // ------------------------------------------------ 站内互动（收藏/点赞）
    /** 写接口最小间隔（pixiv 没有公开限流头，保守 800ms/次写）。 */
    private val writeGapMs = 800L
    /** CSRF token 与 Session（Cookie）绑定：会话内有效，缓存 30 分钟；换 Cookie 自动失效。 */
    private val csrfTtlMs = 30 * 60_000L
    private data class CsrfToken(val token: String, val at: Long)
    private val csrfCache = ConcurrentHashMap<String, CsrfToken>()
    private val selfUidCache = ConcurrentHashMap<String, String>()

    // ---------------------------------------------------------------- feed

    /**
     * 发现/搜索流。
     *  - HOT/TOP：**搜索 + 服务端兽圈过滤**（见 [hotFeed]）。真实排行榜 `touch/ajax/ranking/illust`
     *    是全站榜（18 条/页、无 tag 过滤），兽圈过滤开启时过滤后每页只剩 ~1 条，是「热门只出 1 张」的根因；
     *    排行榜仅作为搜索失败时的兜底。
     *  - NEW：search `order=date_d`（发布时间倒序），客户端再按 createdAt 倒序兜底；
     *  - FAVORITES：bookmarks（公开 rest=show + 悄悄 rest=hide 合并，最新收藏优先）；
     *  - FOLLOWING：关注画师新作（公开关注 + 悄悄关注不区分），见 [followingFeed]。
     */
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
        val lim = limit.coerceIn(6, 60)
        return when (mode) {
            FeedMode.FAVORITES -> bookmarksFeed(p, lim, auth, nsfw)
            FeedMode.FOLLOWING -> followingFeed(p, lim, auth, nsfw)
            FeedMode.HOT, FeedMode.TOP -> hotFeed(period, tag, p, lim, auth, nsfw)
            FeedMode.NEW -> newFeed(period, tag, p, lim, auth, nsfw)
        }
    }

    /** NEW：发布时间倒序。pixiv 搜索无日期参数，period 用客户端 createdAt 过滤（近似）。 */
    private suspend fun newFeed(period: Period, tag: String?, page: Int, limit: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        val word = withFurryFilter(tag)
        return try {
            var feed = fetchSearchFeed(word, "date_d", page, limit, auth, nsfw)
            feed = feed.copy(items = feed.items.sortedByDescending { it.createdAt ?: 0L })
            if (period != Period.ALL) {
                val cutoff = periodCutoff(period)
                if (cutoff != null) {
                    val filtered = feed.items.filter { (it.createdAt ?: Long.MAX_VALUE) >= cutoff }
                    if (filtered.isNotEmpty()) feed = feed.copy(items = filtered)
                }
            }
            feed
        } catch (e: Exception) {
            Feed(site = id, page = page, error = friendlyError(e))
        }
    }

    // ---------------------------------------------------------- 排行榜（HOT/TOP）

    /** Period → 排行榜 mode（pixiv 排行榜：daily/weekly/monthly/rookie/original/male/female）。 */
    internal fun rankingMode(period: Period): String = when (period) {
        Period.DAY -> "daily"
        Period.WEEK -> "weekly"
        Period.MONTH -> "monthly"
        Period.ALL -> "daily"
    }

    /**
     * HOT/TOP 主路径（2026-12 root cause 修复）：
     *
     * 旧实现用全站排行榜 `touch/ajax/ranking/illust`（真实接口，18 条/页，只有 illustId+rank，**没有 tag 参数**，
     * 传 tag/word 会被忽略）。该榜是全站热度榜，实测 179 条里只有 4 条兽人作品（≈2%），
     * 客户端再按兽圈标签过滤后每页只剩 ~1 条 → 用户看到「热门/榜单只有 1 张，而且未必是兽人」。
     *
     * 新主路径：`/ajax/search/artworks/ケモノ?...&order=popular_d`（pixiv 空格=AND，服务端过滤）：
     *  - 每页 36 条，全部是兽圈标签作品；order=popular_d 在登录/高级会员下是「按热门度排序」，
     *    匿名会被 pixiv 退化成 date_d（真实响应与 date_d 完全一致，recon 已记录）——数量与兽圈对齐优先；
     *  - 第 1 页把搜索响应里 `body.popular.recent/permanent`（该标签的真·热门作品）提到最前；
     *  - 搜索为空/失败 → 退回全站榜单 + 标签后置过滤（量少但不空白）。
     */
    private suspend fun hotFeed(
        period: Period,
        tag: String?,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
    ): Feed {
        val word = withFurryFilter(tag)
        try {
            val raw = fetchSearchRaw(word, "popular_d", page, auth, nsfw)
            var feed = parseSearchFeed(raw, page, limit, nsfw)
            if (page <= 1) feed = feed.copy(items = prependPopular(raw, feed.items, tag, nsfw))
            feed = feed.copy(items = enrichCounts(filterItems(feed.items, tag, nsfw).take(limit), auth))
            if (feed.items.isNotEmpty()) return feed
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // 走榜单兜底
        }
        return try {
            rankingFallback(period, tag, page, limit, auth, nsfw)
        } catch (e: Exception) {
            Feed(site = id, page = page, error = friendlyError(e))
        }
    }

    /** 把搜索响应 `body.popular.recent/permanent`（该标签的真·热门作品）提到列表最前（第 1 页用）。 */
    private fun prependPopular(raw: String, items: List<Item>, tag: String?, nsfw: Boolean): List<Item> {
        val popular = runCatching { parsePopularItems(raw) }.getOrDefault(emptyList())
        if (popular.isEmpty()) return items
        val visible = filterItems(popular, tag, nsfw)
        val seen = items.mapTo(HashSet()) { it.id }
        return visible.filter { seen.add(it.id) } + items
    }

    /** 解析搜索响应里的 popular 区块（内部可见，便于单测）。 */
    internal fun parsePopularItems(raw: String): List<Item> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return emptyList()
        val body = root["body"] as? JsonObject ?: return emptyList()
        val popular = body["popular"] as? JsonObject ?: return emptyList()
        val out = ArrayList<Item>()
        for (key in listOf("recent", "permanent")) {
            val arr = popular[key] as? JsonArray ?: continue
            arr.mapNotNullTo(out) { (it as? JsonObject)?.let(::parseWorkItem) }
        }
        return out.distinctBy { it.id }
    }

    /** 全站榜单兜底（搜索不可用时）：抓榜单 id → 批量详情 → 标签后置过滤（可能很少）。 */
    private suspend fun rankingFallback(
        period: Period,
        tag: String?,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
    ): Feed {
        val p = page.coerceIn(1, RANKING_MAX_PAGE)
        val mode = rankingMode(period)
        val needFilter = tag != null || !nsfw || SiteEnv.furryOnly
        val pagesPerUi = if (needFilter) 4 else 1
        val firstRankPage = (p - 1) * pagesPerUi + 1
        val ids = LinkedHashSet<String>()
        for (rp in firstRankPage..RANKING_MAX_PAGE) {
            if (ids.size >= limit && ids.isNotEmpty()) break
            if (rp - firstRankPage >= pagesPerUi) break
            val pageIds = fetchRankingIds(mode, rp, auth)
            if (pageIds.isEmpty()) break
            ids += pageIds
        }
        if (ids.isEmpty()) return Feed(site = id, page = p, items = emptyList(), hasMore = false)
        val items = enrichCounts(filterItems(fetchDetailsMany(ids.toList(), auth), tag, nsfw).take(limit), auth)
        val hasMore = firstRankPage + pagesPerUi - 1 < RANKING_MAX_PAGE
        return Feed(
            site = id,
            items = items.take(limit),
            page = p,
            hasMore = hasMore,
            total = RANKING_MAX_PAGE * RANKING_PAGE_SIZE,
        )
    }

    private suspend fun fetchRankingIds(mode: String, rankPage: Int, auth: SiteAuth?): List<String> {
        val url = "$RANKING_API?mode=$mode&type=illust&page=$rankPage&lang=zh"
        return parseRankingIds(fetch(url, auth, ttl = 300_000))
    }

    internal fun parseRankingIds(raw: String): List<String> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return emptyList()
        val body = root["body"] as? JsonObject ?: return emptyList()
        val arr = body["ranking"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            (el as? JsonObject)?.str("illustId") ?: (el as? JsonPrimitive)?.contentOrNull
        }.filter { it.isNotBlank() }
    }

    private suspend fun fetchDetailsMany(ids: List<String>, auth: SiteAuth?): List<Item> {
        if (ids.isEmpty()) return emptyList()
        val out = ArrayList<Item>(ids.size)
        for (chunk in ids.chunked(60)) {
            val url = buildString {
                append(DETAILS_MANY_API).append('?')
                chunk.forEachIndexed { i, id ->
                    if (i > 0) append('&')
                    append("illust_ids%5B%5D=").append(Http.enc(id))
                }
            }
            val raw = fetch(url, auth, ttl = 300_000)
            val parsed = parseDetailsManyItems(raw).associateBy { it.id }
            for (id in chunk) parsed[id]?.let { out += it }
        }
        return out
    }

    internal fun parseDetailsManyItems(raw: String): List<Item> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return emptyList()
        val body = root["body"] as? JsonObject ?: return emptyList()
        val arr = body["illust_details"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { (it as? JsonObject)?.let(::parseTouchDetailItem) }
    }

    /** 排行榜批量详情条目（snake_case，数值也可能被序列化成字符串）。 */
    internal fun parseTouchDetailItem(o: JsonObject): Item? {
        val wid = o.str("id") ?: return null
        val userId = o.str("user_id") ?: o.obj("author_details")?.str("user_id")
        val name = o.obj("author_details")?.str("user_name") ?: o.str("user_name")
        val authorDetails = o.obj("author_details")
        val tags = (o["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: parseTagList(o["tags"])
        val thumb = o.str("url_s") ?: o.str("url_sm") ?: o.str("url")
        val preview = o.str("url") ?: o.str("url_sm")
        val width = o.str("width")?.toIntOrNull()
        val height = o.str("height")?.toIntOrNull()
        val xRestrict = o.str("x_restrict")?.toIntOrNull()
        val sl = o.str("sl")?.toIntOrNull()
        val type = o.str("type")?.toIntOrNull() ?: 0
        return Item(
            site = id,
            id = wid,
            url = "$BASE/artworks/$wid",
            title = o.str("title"),
            author = name?.let {
                Author(
                    name = it,
                    id = userId,
                    url = userId?.let { uid -> "$BASE/users/$uid" },
                    // 该接口通常没有头像（用户资料接口才有），有就填：尽量让预览卡有画师头像
                    avatar = img(
                        id,
                        o.str("profile_image_url") ?: o.str("profileImageUrl")
                            ?: authorDetails?.str("profile_image_url") ?: authorDetails?.str("profileImageUrl"),
                    ),
                )
            },
            thumbnail = img(id, thumb),
            preview = img(id, preview),
            width = width,
            height = height,
            rating = ratingOf(xRestrict, sl),
            tags = tags.filter { it.isNotBlank() },
            // 排行榜详情接口实测不返回计数（只有 /ajax/illust/{id} 详情才有）；有字段就填，没有保持 null
            score = o.int("like_count") ?: o.int("likeCount"),
            favCount = o.int("bookmark_count") ?: o.int("bookmarkCount")
                ?: (o["bookmarkData"] as? JsonObject)?.int("count"),
            commentCount = o.int("comment_count") ?: o.int("commentCount"),
            viewCount = o.int("view_count") ?: o.int("viewCount"),
            pageCount = o.str("page_count")?.toIntOrNull()?.coerceAtLeast(1) ?: 1,
            createdAt = o.str("upload_timestamp")?.toLongOrNull()?.let { if (it < 10_000_000_000L) it * 1000 else it }
                ?: epochOf(o.str("create_date")),
            kind = if (type == 2) "video" else "image",
            excerpt = o.str("comment")?.let { htmlToText(it) }?.take(240)?.takeIf { it.isNotBlank() },
        )
    }

    /** tag 过滤（多个词=AND，全部标签含关键词即可）+ NSFW/兽圈过滤。 */
    private fun filterItems(items: List<Item>, tag: String?, nsfw: Boolean): List<Item> {
        var out = items
        if (tag != null) {
            val tokens = tag.split(Regex("\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
            if (tokens.isNotEmpty()) {
                out = out.filter { item ->
                    tokens.all { tok -> item.tags.any { it.contains(tok, ignoreCase = true) } }
                }
            }
        }
        if (!nsfw) out = out.filter { !ratingIsNsfw(it.rating) }
        if (SiteEnv.furryOnly) out = out.filter { looksFurry(it.tags) }
        return out
    }

    /** 兽圈标签判定（排行榜无法服务端过滤，只能按标签后置过滤；App 层还有一层同规则过滤）。 */
    internal fun looksFurry(tags: List<String>): Boolean {
        if (tags.isEmpty()) return false
        return tags.any { raw ->
            val t = raw.replace('_', ' ').lowercase()
            FURRY_MARKERS.any { m -> t == m || t.contains(m) }
        }
    }

    /**
     * 组装实际搜索词：
     *  - 无关键词时用兽圈种子词 ケモノ；
     *  - SiteEnv.furryOnly 开启时追加 " ケモノ"（已含 ケモノ/獣人 则去重，避免重复 AND）。
     */
    internal fun withFurryFilter(base: String?): String {
        val q = base?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_DISCOVER_WORD
        if (!SiteEnv.furryOnly) return q
        if (q.contains("ケモノ") || q.contains("獣人")) return q
        return "$q $FURRY_TAG"
    }

    /** 列表计数补齐条数：一页只补最前面这些（并发请求，详情接口缓存 300s，翻页/回看命中缓存）。 */
    internal val COUNT_ENRICH_LIMIT = 12

    /** 详情接口返回的 4 个计数（列表 item 自身没有这些字段）。 */
    internal data class DetailCounts(
        val bookmarkCount: Int?,
        val likeCount: Int?,
        val commentCount: Int?,
        val viewCount: Int?,
    ) {
        fun isEmpty(): Boolean = bookmarkCount == null && likeCount == null && commentCount == null && viewCount == null
    }

    /**
     * 列表 ♡ 收藏数/赞数补齐（2026-12 真实响应复核）：
     *  - 搜索 `/ajax/search/artworks/<word>`、关注流 `/ajax/follow_latest/illust`、收藏 `/ajax/user/<uid>/illusts/bookmarks`、
     *    排行榜批量详情 `/touch/ajax/illust/details/many`、画师主页 `/profile/top` 的 item 结构**都没有**
     *    bookmarkCount / likeCount / viewCount / commentCount（匿名与登录都一样，只有 bookmarkData 表示「自己是否收藏」）；
     *  - 只有作品详情 `GET /ajax/illust/{id}?lang=zh` 返回：`bookmarkCount`（收藏数 ♡）/ `likeCount`（赞数）/
     *    `commentCount` / `viewCount`；
     *  - 策略：对每页「最前面、缺计数的」最多 [COUNT_ENRICH_LIMIT] 条并发补详情，失败的单条保持 null（前端显示 —）；
     *    详情接口走 Http 300s 缓存（与详情页 post() 同 URL 命中同一缓存），翻页/回看不会重复请求。
     */
    private suspend fun enrichCounts(items: List<Item>, auth: SiteAuth?): List<Item> {
        if (items.isEmpty()) return items
        val targets = items.filter { it.favCount == null && it.score == null }.take(COUNT_ENRICH_LIMIT)
        if (targets.isEmpty()) return items
        val counts = coroutineScope {
            targets.map { item ->
                async { runCatching { fetchDetailCounts(item.id, auth) }.getOrNull() }
            }.awaitAll()
        }
        val byId = HashMap<String, DetailCounts>()
        targets.forEachIndexed { i, item -> counts.getOrNull(i)?.let { byId[item.id] = it } }
        return applyDetailCounts(items, byId)
    }

    /** 把详情计数合并进列表 item（纯函数，便于单测）。 */
    internal fun applyDetailCounts(items: List<Item>, countsById: Map<String, DetailCounts>): List<Item> {
        if (countsById.isEmpty()) return items
        return items.map { item ->
            val c = countsById[item.id] ?: return@map item
            item.copy(
                favCount = c.bookmarkCount ?: item.favCount,
                score = c.likeCount ?: item.score,
                commentCount = c.commentCount ?: item.commentCount,
                viewCount = c.viewCount ?: item.viewCount,
            )
        }
    }

    /** 解析 `/ajax/illust/{id}` 的 4 个计数（内部可见，便于单测）。 */
    internal fun parseDetailCounts(raw: String): DetailCounts? {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        if (root.bool("error") == true) return null
        val b = (root["body"] as? JsonObject) ?: return null
        val counts = DetailCounts(
            bookmarkCount = b.int("bookmarkCount"),
            likeCount = b.int("likeCount"),
            commentCount = b.int("commentCount"),
            viewCount = b.int("viewCount"),
        )
        return counts.takeIf { !it.isEmpty() }
    }

    /** 取单件作品详情计数：**不走** Http.throttle（并发补齐，避免 12 条串行 4s+）；失败返回 null。 */
    private suspend fun fetchDetailCounts(id: String, auth: SiteAuth?): DetailCounts? {
        val cookie = auth?.cookie?.trim()?.takeIf { it.isNotBlank() }
        val raw = Http.textCached("$BASE/ajax/illust/$id?lang=zh", jsonHeaders, ttlMs = 300_000, cookie = cookie)
        return parseDetailCounts(raw)
    }

    // ------------------------------------------------------ 站内互动（v3 启用）

    /**
     * 互动状态（2026-12 真实接口）：
     *  - `GET /ajax/illust/{id}?lang=zh`（带 Cookie 时）返回 `likeData`（是否已赞）/`likeCount`、
     *    `bookmarkData`（已收藏时 `{id, private}`）/`bookmarkCount`；
     *  - 与 App UI 约定一致：canLike 站点的「已赞」状态映射在 [ActionState.faved] 上（详情页 ♥ 用），
     *    收藏数放 favoriteCount，点赞数放 likeCount；
     *  - canFav / canLike 恒为 true（按钮常显）：未登录/未带 Cookie 时状态未知，
     *    点按由 [interact] 给出「请先登录」中文提示；页面本身的收藏/点赞数由 post() 的 item 字段展示。
     *
     * 注意：无 Cookie 时**不发网络请求**（避免详情页多打一次匿名请求；UI 只需按钮可见）。
     */
    override suspend fun actionState(id: String, auth: SiteAuth?): ActionState? {
        val iid = extractId(id) ?: return null
        val cookie = auth?.cookie?.trim()
        if (cookie.isNullOrBlank()) return basicActionState(iid)
        return try {
            fetchActionState(iid, auth, ttl = 20_000)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            basicActionState(iid)
        }
    }

    private fun basicActionState(iid: String): ActionState = ActionState(
        site = id,
        id = iid,
        canFav = true,
        canLike = true,
    )

    /** 带 Cookie 拉详情并解析互动状态（失败抛异常，由调用方兜底）。 */
    private suspend fun fetchActionState(iid: String, auth: SiteAuth?, ttl: Long): ActionState {
        val raw = fetch("$BASE/ajax/illust/$iid?lang=zh", auth, ttl = ttl)
        return parseActionState(raw) ?: basicActionState(iid)
    }

    /** 解析 `/ajax/illust/{id}` 的互动状态（内部可见，便于离线单测；真实响应字段见 docs/site-research/pixiv.md）。 */
    internal fun parseActionState(detailJson: String): ActionState? {
        val root = runCatching { Json.parseToJsonElement(detailJson) }.getOrNull() as? JsonObject ?: return null
        val b = root["body"] as? JsonObject ?: return null
        val wid = b.str("illustId") ?: b.str("id") ?: return null
        val bookmark = b["bookmarkData"] as? JsonObject
        val likeCount = b.int("likeCount")
        return ActionState(
            site = id,
            id = wid,
            // UI 约定：canLike 站点的「已赞」用 faved 表示（Pixiv 的 likeData）
            faved = b.bool("likeData"),
            likeCount = likeCount,
            score = likeCount,
            favoriteCount = b.int("bookmarkCount"),
            canFav = true,
            canLike = true,
        )
    }

    /** 从作品详情响应里取 bookmark id（取消收藏需要）；未收藏/未登录返回 null。 */
    internal fun parseBookmarkId(detailJson: String): String? {
        val root = runCatching { Json.parseToJsonElement(detailJson) }.getOrNull() as? JsonObject ?: return null
        val b = root["body"] as? JsonObject ?: return null
        val bookmark = b["bookmarkData"] as? JsonObject ?: return null
        return bookmark.str("id") ?: bookmark.long("id")?.toString()
    }

    /**
     * 站内互动（真实端点，见 PixivSite 类注释）：
     *  - fav_add：`POST /ajax/illusts/bookmarks/add`，JSON `{illust_id, restrict:0, comment:"", tags:[]}`
     *    （restrict=0 = 公开收藏；`+!!r` 在 pixiv web 里就是 0/1）；
     *  - fav_remove：`POST /ajax/illusts/bookmarks/delete`，form `bookmark_id=<详情接口 bookmarkData.id>`；
     *  - like：`POST /ajax/illusts/like`，JSON `{illust_id}`；
     *  - unlike：**官方不支持**（帮助中心：每件作品每天只能点一次赞，且不能删除误点的赞）→ 明确中文错误；
     *  - 写接口统一需要 `PHPSESSID` Cookie + `x-csrf-token`（从作品页 HTML 的会话 token 取）+ Referer。
     */
    override suspend fun interact(id: String, action: String, auth: SiteAuth?): ActionState? {
        val iid = extractId(id) ?: throw ApiException("bad_id", "无效的 Pixiv 作品 id")
        if (action == "unlike") {
            throw ApiException(
                "unsupported",
                "Pixiv 的「赞」无法取消：官方限制每件作品每天只能点一次赞，且不能删除误点的赞。收藏可以随时取消。",
            )
        }
        if (action !in setOf("fav_add", "fav_remove", "like")) {
            throw ApiException("unsupported", "Pixiv 不支持该操作：$action")
        }
        val cookie = auth?.cookie?.trim()
        if (cookie.isNullOrBlank()) throw ApiException("unauthorized", NEED_COOKIE_INTERACT_MSG)
        try {
            when (action) {
                "fav_add" -> {
                    val csrf = requireCsrf(iid, auth)
                    writeJson(
                        BOOKMARK_ADD_API,
                        """{"illust_id":"$iid","restrict":0,"comment":"","tags":[]}""",
                        csrf,
                        auth,
                    )
                }
                "fav_remove" -> {
                    val detail = fetchNoCache("$BASE/ajax/illust/$iid?lang=zh", auth)
                    val bookmarkId = parseBookmarkId(detail)
                        ?: throw ApiException("not_bookmarked", "该作品当前未收藏（可能已在网页端取消），请刷新后再试")
                    val csrf = requireCsrf(iid, auth)
                    writeForm(BOOKMARK_DELETE_API, mapOf("bookmark_id" to bookmarkId), csrf, auth)
                }
                "like" -> {
                    val csrf = requireCsrf(iid, auth)
                    writeJson(LIKE_API, """{"illust_id":"$iid"}""", csrf, auth)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ApiException) {
            throw mapWriteError(e)
        } catch (e: Exception) {
            throw ApiException("action_failed", "Pixiv 互动失败：${e.message ?: "网络错误"}")
        }
        // 写成功后重新拉一次最新状态（绕过 Http TTL 缓存，保证 UI 拿到刚改完的值）
        return try {
            val raw = fetchNoCache("$BASE/ajax/illust/$iid?lang=zh", auth)
            parseActionState(raw) ?: basicActionState(iid)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            basicActionState(iid)
        }
    }

    /** ApiException → 中文可读错误（尤其区分 Cookie 失效 / CSRF 失效）。 */
    private fun mapWriteError(e: ApiException): ApiException = when (e.code) {
        "http_401", "http_403", "unauthorized" -> ApiException("unauthorized", BAD_COOKIE_MSG)
        "http_400", "csrf_failed" -> ApiException("csrf_failed", CSRF_FAILED_MSG)
        "http_429" -> ApiException("rate_limited", "Pixiv 操作过于频繁，请稍后再试")
        "not_bookmarked", "unsupported", "bad_id" -> e
        else -> ApiException("action_failed", e.message ?: WRITE_REJECTED_MSG)
    }

    private suspend fun requireCsrf(iid: String, auth: SiteAuth?): String {
        val cookie = auth?.cookie?.trim().orEmpty()
        val token = try {
            csrfToken(iid, cookie, auth)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return token ?: throw ApiException("csrf_failed", CSRF_FAILED_MSG)
    }

    /**
     * 取写接口需要的 CSRF token（与 PHPSESSID 会话绑定）。
     * 来源（真实页面，任取其一即可）：
     *  1. `auth.extra["csrf_token"]`（高级用法：用户/调试可显式提供）；
     *  2. Cookie 里若已带 `ccsrf_token`/`csrf_token` 直接用；
     *  3. 作品页 HTML：
     *     - touch 版 `<meta id="init-config" content='{"pixiv.context.postKey":"<token>"}'>`；
     *     - 桌面版 `__NEXT_DATA__` → `props.pageProps.serverSerializedPreloadedState` → `api.token`；
     *  会话级 token 缓存 30 分钟，避免每次写操作都抓页面。
     */
    private suspend fun csrfToken(iid: String, cookie: String, auth: SiteAuth?): String? {
        if (cookie.isBlank()) return null
        auth?.extra?.get("csrf_token")?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        cookieCsrfToken(cookie)?.let { return it }
        csrfCache[cookie]?.let { if (System.currentTimeMillis() - it.at < csrfTtlMs) return it.token }
        Http.throttle(HOST, 350)
        val html = Http.text("$BASE/artworks/$iid", htmlHeaders, cookie = cookie)
        val token = parseCsrfToken(html) ?: return null
        csrfCache[cookie] = CsrfToken(token, System.currentTimeMillis())
        return token
    }

    /** Cookie 字符串里可能直接带 CSRF（浏览器导出/高级用户手动加），省一次 HTML 抓取。 */
    private fun cookieCsrfToken(cookie: String): String? = Regex(
        """(?:^|;\s*)(?:ccsrf_token|csrf_token)=([A-Za-z0-9_-]{16,})""",
    ).find(cookie)?.groupValues?.getOrNull(1)

    /**
     * 解析 Pixiv HTML 里的 CSRF token（真实页面两种结构，内部可见便于离线单测）：
     *  - touch 版：`<meta id="init-config" name="init-config" content='{"pixiv.context.postKey":"..."}'>`；
     *  - 桌面版：`<script id="__NEXT_DATA__">{...pageProps.serverSerializedPreloadedState...api.token}</script>`。
     */
    internal fun parseCsrfToken(html: String): String? {
        if (html.isBlank()) return null
        parseTouchInitConfigToken(html)?.let { return it }
        parseNextDataToken(html)?.let { return it }
        // 兜底正则（页面结构再变也能命中）
        Regex("\"token\"\\s*:\\s*\"([A-Za-z0-9_-]{16,})\"").find(html)?.let { return it.groupValues[1] }
        Regex("\"postKey\"\\s*:\\s*\"([A-Za-z0-9_-]{16,})\"").find(html)?.let { return it.groupValues[1] }
        return null
    }

    /** touch 版作品页：`<meta id="init-config" ... content='{"pixiv.context.postKey":"<token>"}'>`。 */
    private fun parseTouchInitConfigToken(html: String): String? = runCatching {
        val m = Regex("""name="init-config"[^>]*content='([^']*)'""").find(html) ?: return@runCatching null
        val cfg = Json.parseToJsonElement(m.groupValues[1]) as? JsonObject ?: return@runCatching null
        val token = cfg.str("pixiv.context.postKey")
            ?: cfg.str("pixiv.context.token")
            ?: cfg.str("postKey")
        token?.takeIf { it.length >= 16 }
    }.getOrNull()

    /** 桌面版作品页：`__NEXT_DATA__` → pageProps.serverSerializedPreloadedState → api.token。 */
    private fun parseNextDataToken(html: String): String? = runCatching {
        val m = Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(html) ?: return@runCatching null
        val root = Json.parseToJsonElement(m.groupValues[1]) as? JsonObject ?: return@runCatching null
        val pageProps = root.obj("props")?.obj("pageProps") ?: return@runCatching null
        val stateEl = pageProps["serverSerializedPreloadedState"] ?: return@runCatching null
        val state = when (stateEl) {
            is JsonObject -> stateEl
            is JsonPrimitive -> Json.parseToJsonElement(stateEl.contentOrNull ?: "") as? JsonObject
            else -> null
        } ?: return@runCatching null
        state.obj("api")?.str("token")?.takeIf { it.length >= 16 }
    }.getOrNull()

    private suspend fun writeJson(url: String, json: String, csrf: String, auth: SiteAuth?): String {
        Http.throttle(HOST, writeGapMs)
        val raw = Http.postJson(url, json, writeHeaders(csrf, auth), cookieOf(auth))
        return ensureWriteOk(raw)
    }

    private suspend fun writeForm(url: String, form: Map<String, String>, csrf: String, auth: SiteAuth?): String {
        Http.throttle(HOST, writeGapMs)
        val raw = Http.postForm(url, form, writeHeaders(csrf, auth), cookieOf(auth))
        return ensureWriteOk(raw)
    }

    private fun writeHeaders(csrf: String, auth: SiteAuth?): Map<String, String> = jsonHeaders + buildMap {
        put("x-csrf-token", csrf)
        put("x-pixiv-next", "1")
        put("Referer", "$BASE/")
    }

    private fun cookieOf(auth: SiteAuth?): String? = auth?.cookie?.trim()?.takeIf { it.isNotBlank() }

    /** pixiv 写接口 HTTP 200 也可能带 `{"error":true,"message":..}`：统一转中文异常。 */
    private fun ensureWriteOk(raw: String): String {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return raw
        if (root.bool("error") == true) {
            val msg = root.str("message").orEmpty()
            throw ApiException("pixiv_error", translateWriteMessage(msg))
        }
        return raw
    }

    private fun translateWriteMessage(msg: String): String = when {
        msg.contains("ログイン") || msg.contains("登录") -> BAD_COOKIE_MSG
        msg.contains("不正なリクエスト") || msg.contains("不正确的请求") -> CSRF_FAILED_MSG
        msg.isBlank() -> WRITE_REJECTED_MSG
        else -> "Pixiv 操作失败：$msg"
    }

    /** 绕过 Http TTL 缓存直接请求（互动后状态刷新 / 取 bookmark id 用）。 */
    private suspend fun fetchNoCache(url: String, auth: SiteAuth?): String {
        Http.throttle(HOST, 350)
        val cookie = cookieOf(auth)
        return Http.text(url, jsonHeaders, cookie = cookie)
    }

    private fun periodCutoff(period: Period): Long? {
        val days = when (period) {
            Period.DAY -> 1L
            Period.WEEK -> 7L
            Period.MONTH -> 30L
            Period.ALL -> return null
        }
        return System.currentTimeMillis() - days * 24 * 3600 * 1000L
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
        if (query.trim().isEmpty()) return Feed(site = id, page = page, error = "请输入搜索关键词")
        val word = withFurryFilter(query)
        val p = page.coerceIn(1, 1000)
        val lim = limit.coerceIn(6, 60)
        val sort = when (order) {
            SearchOrder.NEW -> "date_d"
            SearchOrder.POPULAR -> "popular_d"
            SearchOrder.RELEVANCE -> "date_d" // 匿名无 relevance 排序
        }
        return try {
            fetchSearchFeed(word, sort, p, lim, auth, nsfw)
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
    }

    private suspend fun fetchSearchFeed(
        word: String,
        order: String,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
    ): Feed {
        val raw = fetchSearchRaw(word, order, page, auth, nsfw)
        val feed = parseSearchFeed(raw, page, limit, nsfw)
        return feed.copy(items = enrichCounts(feed.items, auth))
    }

    /** 只发搜索请求、返回原始 JSON（HOT 路径要自己解析 popular 区块，不走 fetchSearchFeed 的计数补齐）。 */
    private suspend fun fetchSearchRaw(
        word: String,
        order: String,
        page: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
    ): String {
        val mode = if (nsfw) "all" else "safe"
        val url = buildString {
            append(BASE).append("/ajax/search/artworks/").append(encPath(word))
            append("?word=").append(Http.enc(word))
            append("&p=").append(page)
            append("&mode=").append(mode)
            append("&order=").append(order)
            append("&type=all&lang=zh")
        }
        return fetch(url, auth, ttl = if (page == 1) 120_000 else 60_000)
    }

    // ---------------------------------------------------------------- post

    override suspend fun post(id: String, auth: SiteAuth?): PostDetail {
        val iid = extractId(id) ?: throw ApiException("bad_id", "无效的 Pixiv 作品 id")
        val detailJson = try {
            fetch("$BASE/ajax/illust/$iid?lang=zh", auth, ttl = 120_000)
        } catch (e: Exception) {
            throw ApiException("post_failed", friendlyError(e))
        }
        val pagesJson = runCatching {
            fetch("$BASE/ajax/illust/$iid/pages?lang=zh", auth, ttl = 120_000)
        }.getOrNull()
        var detail = parsePostDetail(detailJson, pagesJson)
        // 作者头像：详情接口一般不带头像，用用户资料接口补（TTL 缓存，同一作者只请求一次）
        val author = detail.item.author
        val uid = author?.id
        if (author?.avatar == null && !uid.isNullOrBlank()) {
            val avatar = resolveUserAvatar(uid, auth)
            if (avatar != null) {
                detail = detail.copy(item = detail.item.copy(author = author.copy(avatar = avatar)))
            }
        }
        return detail
    }

    /** 用户头像：/ajax/user/{uid}?full=1 的 imageBig/image（i.pximg，需 Referer 由图片代理补）。 */
    private suspend fun resolveUserAvatar(uid: String, auth: SiteAuth?): String? = runCatching {
        val raw = fetch("$BASE/ajax/user/$uid?full=1&lang=zh", auth, ttl = 300_000)
        val root = Json.parseToJsonElement(raw) as? JsonObject ?: return@runCatching null
        val body = root["body"] as? JsonObject ?: return@runCatching null
        img(id, body.str("imageBig") ?: body.str("image"))
    }.getOrNull()

    // -------------------------------------------------------------- artist

    /**
     * name 可以是纯数字 uid，也可以是用户名（用一次搜索反查 uid）。
     * 画师分页：page 1 用 /profile/top（最多 24 个完整作品对象）；
     * page>1 用 /profile/all 的 id 列表分片后逐个 /ajax/illust/{id} 补详情（慢，最多 16 个）。
     */
    override suspend fun artist(name: String, page: Int, auth: SiteAuth?): ArtistProfile {
        val raw = name.trim()
        if (raw.isEmpty()) throw ApiException("bad_artist", "缺少画师名")
        val uid = resolveUid(raw, auth)
        val p = page.coerceIn(1, MAX_ARTIST_PAGE)
        val userJson = try {
            fetch("$BASE/ajax/user/$uid?full=1&lang=zh", auth, ttl = 300_000)
        } catch (e: Exception) {
            throw ApiException("artist_not_found", friendlyError(e))
        }
        val allJson = runCatching { fetch("$BASE/ajax/user/$uid/profile/all?lang=zh", auth, ttl = 300_000) }.getOrNull()
        val topJson = if (p == 1) {
            runCatching { fetch("$BASE/ajax/user/$uid/profile/top?lang=zh", auth, ttl = 120_000) }.getOrNull()
        } else null
        val profile = parseArtistProfile(uid, userJson, topJson, allJson)
        // 画师主页 page1 用 /profile/top（列表 item 无计数）→ 补详情计数，保持列表 ♡ 与详情页一致
        if (p == 1) return profile.copy(feed = profile.feed?.let { f -> f.copy(items = enrichCounts(f.items, auth)) })

        // page > 1：从 profile/all 的 id 列表切片，逐个取详情
        val allIds = parseAllWorkIds(allJson)
        val perPage = 24
        val from = (p - 1) * perPage
        if (allIds.isEmpty() || from >= allIds.size) {
            return profile.copy(feed = Feed(site = id, page = p, items = emptyList(), hasMore = false, total = allIds.size))
        }
        val slice = allIds.sortedByDescending { it.toLongOrNull() ?: 0L }
            .drop(from)
            .take(perPage.coerceAtMost(16))
        val items = ArrayList<Item>(slice.size)
        for (wid in slice) {
            runCatching {
                val rawDetail = fetch("$BASE/ajax/illust/$wid?lang=zh", auth, ttl = 300_000)
                parseWorkFromDetail(rawDetail)
            }.getOrNull()?.let { items += it }
        }
        val hasMore = from + items.size < allIds.size
        return profile.copy(
            feed = Feed(site = id, page = p, items = items, hasMore = hasMore, total = allIds.size),
        )
    }

    private suspend fun resolveUid(name: String, auth: SiteAuth?): String {
        if (name.all { it.isDigit() } && name.length in 1..12) return name
        // 用户名 → 搜索反查作者 uid
        val searchJson = runCatching {
            val url = buildString {
                append(BASE).append("/ajax/search/artworks/").append(encPath(name))
                append("?word=").append(Http.enc(name)).append("&p=1&mode=all&order=date_d&type=all&lang=zh")
            }
            fetch(url, auth, ttl = 300_000)
        }.getOrNull()
        val first = parseSearchFeed(searchJson ?: "", 1, 1).items.firstOrNull()
        val uid = first?.author?.id
        if (uid.isNullOrBlank()) throw ApiException("artist_not_found", "未找到 Pixiv 画师「$name」，请确认 uid 或名字")
        return uid
    }

    // -------------------------------------------------------------- novels

    override suspend fun novels(query: String?, page: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        val word = query?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_DISCOVER_WORD
        val p = page.coerceIn(1, 1000)
        return try {
            val url = buildString {
                append(BASE).append("/ajax/search/novels/").append(encPath(word))
                append("?word=").append(Http.enc(word)).append("&p=").append(p)
                append("&mode=all&order=date_d&lang=zh")
            }
            parseNovelFeed(fetch(url, auth, ttl = 120_000), p, 24, nsfw)
        } catch (e: Exception) {
            Feed(site = id, page = p, error = friendlyError(e))
        }
    }

    override suspend fun novel(id: String, auth: SiteAuth?): NovelDetail {
        val nid = extractId(id) ?: throw ApiException("bad_id", "无效的 Pixiv 小说 id")
        val raw = try {
            fetch("$BASE/ajax/novel/$nid?lang=zh", auth, ttl = 120_000)
        } catch (e: Exception) {
            throw ApiException("post_failed", friendlyError(e))
        }
        return parseNovelDetail(raw)
    }

    // ---------------------------------------------------------- tagSuggest

    /** Pixiv 没有公开 autocomplete；用一次搜索的 relatedTags 降级，结果缓存。 */
    override suspend fun tagSuggest(q: String): List<TagSuggestion> {
        val query = q.trim()
        if (query.isEmpty()) return emptyList()
        return try {
            val url = buildString {
                append(BASE).append("/ajax/search/artworks/").append(encPath(query))
                append("?word=").append(Http.enc(query)).append("&p=1&mode=safe&order=date_d&type=all&lang=zh")
            }
            parseTagSuggest(fetch(url, null, ttl = 180_000), query)
        } catch (_: Exception) {
            emptyList()
        }
    }

    // ---------------------------------------------------------------- auth

    /** Pixiv 只支持 Cookie 登录（走 /api/auth/cookie），这里不支持账号密码。 */
    override suspend fun login(username: String, password: String): SiteAuth? = null

    override suspend fun validate(auth: SiteAuth): Boolean {
        if (auth.cookie.isNullOrBlank()) return false
        return try {
            val raw = Http.text(
                "$BASE/ajax/follow_latest/illust?p=1&lang=zh",
                jsonHeaders,
                cookie = auth.cookie!!.trim(),
            )
            val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return false
            root.bool("error") != true
        } catch (_: Exception) {
            false
        }
    }

    // ------------------------------------------------------------ following

    /**
     * 关注流（root cause 修复，2026-12）：
     *  - 旧实现解析 `body.illusts`，但 `/ajax/follow_latest/illust` 的真实响应是
     *    `body.thumbnails.illust`（作品数组）+ `body.page.{ids,isLastPage}`，所以关注流**永远为空**；
     *  - `mode=all|safe` 只控制 R18 可见性，不做「公开/悄悄关注」区分：pixiv 的悄悄关注只隐藏
     *    「你关注了谁」，不隐藏对方新作，因此关注画师新作流本身 = 公开+悄悄全量；
     *  - 为避免接口变更/只有悄悄关注时漏数据，主数据源为空时退回「公开关注(rest=show) + 悄悄关注(rest=hide)
     *    全量合并 → 各画师最近作品 → 按发布时间倒序分页」的聚合兜底。
     */
    private suspend fun followingFeed(page: Int, limit: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        val cookie = auth?.cookie?.trim()
        if (cookie.isNullOrBlank()) return Feed(site = id, page = page, error = NEED_COOKIE_MSG)
        val mode = if (nsfw) "all" else "safe"
        // 主数据源 1：旧版关注画师新作接口（body.thumbnails.illust）
        val stream = try {
            val raw = fetch("$FOLLOW_LATEST_API?mode=$mode&p=$page&lang=zh", auth, ttl = 60_000)
            parseFollowingStream(raw, page, limit, nsfw)
        } catch (e: ApiException) {
            if (e.code == "http_400" || e.code == "http_401" || e.code == "http_403") {
                return Feed(site = id, page = page, error = BAD_COOKIE_MSG)
            }
            null
        } catch (e: Exception) {
            null
        }
        if (stream != null && (stream.items.isNotEmpty() || page > 1)) {
            return stream.copy(items = enrichCounts(stream.items, auth))
        }
        // 主数据源 2：新版统一关注时间线（Next.js 在用，cursor 分页；防御式解析）
        val unified = runCatching {
            val raw = fetch("$FOLLOW_UNIFIED_API?mode=$mode&sensitive=${if (nsfw) "true" else "false"}&lang=zh", auth, ttl = 60_000)
            parseUnifiedFollowing(raw, page, limit, nsfw)
        }.getOrNull()
        if (unified != null && unified.items.isNotEmpty()) {
            return unified.copy(items = enrichCounts(unified.items, auth))
        }
        // 兜底：公开关注 + 悄悄关注 全量合并（公开/悄悄不区分），按发布时间倒序分页
        return try {
            followingFallback(page, limit, auth, nsfw)
        } catch (e: ApiException) {
            Feed(site = id, page = page, error = friendlyError(e))
        } catch (e: Exception) {
            Feed(site = id, page = page, error = friendlyError(e))
        }
    }

    /**
     * 解析 `/ajax/follow_latest/illust` 真实响应：
     * `{error:false, body:{page:{ids:[], isLastPage:false}, thumbnails:{illust:[...]}, users:[...]}}`。
     * 兼容旧的 `body.illusts` 数组/对象形态（防御式）。
     */
    internal fun parseFollowingStream(raw: String, page: Int, limit: Int, nsfw: Boolean): Feed {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return Feed(site = id, page = page)
        val body = root["body"] as? JsonObject ?: return Feed(site = id, page = page)
        var arr = (body["thumbnails"] as? JsonObject)?.get("illust") as? JsonArray
        if (arr == null) arr = body["illusts"] as? JsonArray
        if (arr == null) arr = (body["illusts"] as? JsonObject)?.values?.toList()?.let(::JsonArray)
        var items = arr?.mapNotNull { (it as? JsonObject)?.let(::parseWorkItem) } ?: emptyList()
        if (!nsfw) items = items.filter { !ratingIsNsfw(it.rating) }
        items = items.sortedByDescending { it.createdAt ?: 0L }
        val pageObj = body["page"] as? JsonObject
        val total = pageObj?.int("total") ?: body.int("total")
        val isLastPage = pageObj?.bool("isLastPage")
        val idsSize = (pageObj?.get("ids") as? JsonArray)?.size
        val hasMore = when {
            isLastPage != null -> !isLastPage
            idsSize != null -> idsSize >= limit
            total != null -> page * limit < total
            else -> items.size >= limit
        }
        return Feed(site = id, items = items, page = page, hasMore = hasMore, total = total)
    }

    /** 旧名兼容（既有测试/调用使用）：等价于 [parseFollowingStream]。 */
    internal fun parseFollowing(raw: String, page: Int, limit: Int, nsfw: Boolean): Feed =
        parseFollowingStream(raw, page, limit, nsfw)

    /**
     * 解析新版 `/ajax/follow_latest` 统一时间线：`{body:{contents:[{kind, thumbnails:[...]}], next_cursor, next_cursor_valid}}`。
     * 只取 kind 为作品内容（thumbnails 里有作品对象）的条目；无法识别时返回空（不影响兜底）。
     */
    internal fun parseUnifiedFollowing(raw: String, page: Int, limit: Int, nsfw: Boolean): Feed {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return Feed(site = id, page = page)
        val body = root["body"] as? JsonObject ?: return Feed(site = id, page = page)
        val contents = body["contents"] as? JsonArray ?: return Feed(site = id, page = page)
        val items = ArrayList<Item>()
        for (el in contents) {
            val content = el as? JsonObject ?: continue
            val thumbs = content["thumbnails"]
            val art = when (thumbs) {
                is JsonArray -> thumbs.firstOrNull() as? JsonObject
                is JsonObject -> thumbs
                else -> content
            } ?: continue
            parseWorkItem(art)?.let { items += it }
        }
        var visible = items.sortedByDescending { it.createdAt ?: 0L }
        if (!nsfw) visible = visible.filter { !ratingIsNsfw(it.rating) }
        val nextCursor = body["next_cursor"]
        val hasMore = nextCursor != null && nextCursor !is JsonNull
        return Feed(site = id, items = visible, page = page, hasMore = hasMore)
    }

    /**
     * 关注流兜底聚合：公开关注(rest=show) + 悄悄关注(rest=hide) 全量合并，
     * 取每个画师最近作品，按发布时间倒序，再按 page/limit 分页。
     * （只在主数据源失败/为空时触发，正常路径 1 个请求即可。）
     */
    private suspend fun followingFallback(page: Int, limit: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        val uid = selfUid(auth) ?: return Feed(site = id, page = page, error = NEED_SELF_MSG)
        val userIds = fetchFollowingUserIds(uid, auth, MAX_FOLLOW_USERS)
        if (userIds.isEmpty()) {
            return Feed(site = id, page = page, items = emptyList(), hasMore = false, total = 0)
        }
        val toFetch = userIds.take(MAX_FALLBACK_ARTISTS)
        val all = ArrayList<Item>()
        for (userId in toFetch) {
            runCatching {
                val raw = fetch("$BASE/ajax/user/$userId/profile/top?lang=zh", auth, ttl = 300_000)
                parseTopWorks(raw)
            }.getOrDefault(emptyList()).forEach { all += it }
        }
        var items = all.distinctBy { it.id }.sortedByDescending { it.createdAt ?: 0L }
        if (!nsfw) items = items.filter { !ratingIsNsfw(it.rating) }
        val from = (page - 1) * limit
        val slice = items.drop(from).take(limit)
        return Feed(
            site = id,
            items = slice,
            page = page,
            hasMore = from + slice.size < items.size,
            total = items.size.takeIf { it > 0 },
        )
    }

    /** 当前登录用户 uid（cookie 有效时 `/ajax/user/self` 返回 userData.id；无效时 userData=null）。 */
    private suspend fun selfUid(auth: SiteAuth?, ttl: Long = 300_000): String? = runCatching {
        parseSelfUid(fetch("$SELF_API?lang=zh", auth, ttl))
    }.getOrNull()

    internal fun parseSelfUid(raw: String): String? {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        val userData = (root["userData"] as? JsonObject)
            ?: ((root["body"] as? JsonObject)?.get("userData") as? JsonObject)
            ?: (root["body"] as? JsonObject)
            ?: return null
        return userData.str("id") ?: userData.str("userId")
    }

    /** 公开关注(rest=show) + 悄悄关注(rest=hide) 的用户 id 全量合并（限制 MAX_FOLLOW_USERS 防过量请求）。 */
    private suspend fun fetchFollowingUserIds(uid: String, auth: SiteAuth?, max: Int): List<String> {
        val out = LinkedHashSet<String>()
        for (rest in listOf("show", "hide")) {
            var offset = 0
            while (offset < max) {
                val raw = try {
                    fetch("$FOLLOW_USERS_API/$uid/following?offset=$offset&limit=100&rest=$rest&lang=zh", auth, ttl = 300_000)
                } catch (_: Exception) {
                    break // 悄悄关注读取失败（cookie 权限不足）时不影响公开关注
                }
                val ids = parseFollowingUserIds(raw)
                if (ids.isEmpty()) break
                out += ids
                if (ids.size < 100) break
                offset += 100
            }
            if (out.size >= max) break
        }
        return out.take(max)
    }

    internal fun parseFollowingUserIds(raw: String): List<String> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return emptyList()
        val body = root["body"] as? JsonObject ?: return emptyList()
        val users = body["users"] as? JsonArray ?: return emptyList()
        return users.mapNotNull { el ->
            val u = el as? JsonObject ?: return@mapNotNull null
            u.str("userId") ?: u.str("id")
        }.filter { it.isNotBlank() }
    }

    // ------------------------------------------------------------ favorites

    /**
     * 收藏流（bookmarks）：公开(rest=show) + 私有/悄悄(rest=hide) 合并、最新收藏优先。
     * 分页：bookmarks 接口是 offset 分页；为了跨两个 rest 流正确合并排序，
     * 第 page 页会抓两份流的 offset 0..page*limit，合并后按 bookmarkData.id 倒序（收藏时间单调递增）切片。
     */
    private suspend fun bookmarksFeed(page: Int, limit: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        val cookie = auth?.cookie?.trim()
        if (cookie.isNullOrBlank()) return Feed(site = id, page = page, error = NEED_COOKIE_MSG)
        return try {
            val uid = selfUid(auth) ?: return Feed(site = id, page = page, error = NEED_SELF_MSG)
            val lim = limit.coerceIn(6, BOOKMARK_PAGE_SIZE)
            val showRaws = ArrayList<String>()
            val hideRaws = ArrayList<String>()
            for (p in 1..page) {
                val offset = (p - 1) * lim
                showRaws += fetchBookmarkPage(uid, "show", offset, lim, auth)
                hideRaws += fetchBookmarkPage(uid, "hide", offset, lim, auth)
            }
            val feed = parseBookmarksFeed(showRaws, hideRaws, page, lim, nsfw)
            feed.copy(items = enrichCounts(feed.items, auth))
        } catch (e: ApiException) {
            if (e.code == "http_400" || e.code == "http_401" || e.code == "http_403") {
                Feed(site = id, page = page, error = BAD_COOKIE_MSG)
            } else {
                Feed(site = id, page = page, error = friendlyError(e))
            }
        } catch (e: Exception) {
            Feed(site = id, page = page, error = friendlyError(e))
        }
    }

    private suspend fun fetchBookmarkPage(uid: String, rest: String, offset: Int, limit: Int, auth: SiteAuth?): String =
        fetch("$BOOKMARKS_API/$uid/illusts/bookmarks?tag=&offset=$offset&limit=$limit&rest=$rest&lang=zh", auth, ttl = 120_000)

    /**
     * 合并公开+私有收藏：`{body:{works:[...], total:n}}`。
     * works 项含 `bookmarkData:{id, private}`，bookmark id 随收藏时间递增 → 倒序=最新收藏优先。
     * 同一 offset 两流合并后按 bookmark id 倒序切片，isMore 用两流 total 之和判断。
     */
    internal fun parseBookmarksFeed(showRaws: List<String>, hideRaws: List<String>, page: Int, limit: Int, nsfw: Boolean): Feed {
        val raw = ArrayList<Pair<JsonObject, Long>>()
        var total = 0L
        var totalKnown = true
        for (r in showRaws + hideRaws) {
            val root = runCatching { Json.parseToJsonElement(r) }.getOrNull() as? JsonObject ?: continue
            val body = root["body"] as? JsonObject ?: continue
            body.int("total")?.let { total += it.toLong() } ?: run { totalKnown = false }
            val works = body["works"] as? JsonArray ?: continue
            for (el in works) {
                val o = el as? JsonObject ?: continue
                val bookmarkId = o.obj("bookmarkData")?.str("id")?.toLongOrNull() ?: 0L
                raw += o to bookmarkId
            }
        }
        val ordered = raw.distinctBy { it.first.str("id") ?: "" }.sortedByDescending { it.second }
        var items = ordered.mapNotNull { parseWorkItem(it.first) }
        if (!nsfw) items = items.filter { !ratingIsNsfw(it.rating) }
        val from = (page - 1) * limit
        val slice = items.drop(from).take(limit)
        val mergedTotal = if (totalKnown && total > 0) total.toInt() else null
        val hasMore = if (mergedTotal != null) {
            from + slice.size < mergedTotal
        } else {
            items.size > from + slice.size && raw.size >= page * limit * 2
        }
        return Feed(site = id, items = slice, page = page, hasMore = hasMore, total = mergedTotal)
    }

    // --------------------------------------------------------------- HTTP

    private suspend fun fetch(url: String, auth: SiteAuth?, ttl: Long): String {
        Http.throttle(HOST, 350)
        val cookie = auth?.cookie?.trim()?.takeIf { it.isNotBlank() }
        val raw = Http.textCached(url, jsonHeaders, ttlMs = ttl, cookie = cookie)
        // pixiv ajax 的 HTTP 200 也可能带 {"error":true,...}
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull()
        if (root is JsonObject && root.bool("error") == true) {
            val msg = root.str("message") ?: "Pixiv 接口返回错误"
            throw ApiException("pixiv_error", msg)
        }
        return raw
    }

    private fun friendlyError(e: Exception): String {
        if (e is ApiException) {
            return when (e.code) {
                "http_400" -> "Pixiv 请求参数有误（匿名接口可能需要 Cookie 登录）"
                "http_401", "http_403" -> "Pixiv Cookie 已失效或权限不足，请在设置中重新登录"
                "http_404" -> "Pixiv 资源不存在，或该接口需要登录"
                "http_429" -> "Pixiv 请求过于频繁，请稍后再试"
                "http_5xx" -> "Pixiv 服务器错误，请稍后再试"
                "pixiv_error" -> e.message ?: "Pixiv 接口错误"
                "post_failed", "bad_id", "bad_artist", "artist_not_found" -> e.message ?: "请求失败"
                else -> "Pixiv 请求失败：${e.message ?: "网络错误"}"
            }
        }
        return "Pixiv 请求失败：${e.message ?: "网络错误"}"
    }

    private fun extractId(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        t.toLongOrNull()?.let { return it.toString() }
        val m = Regex("""(?:id=|artworks/|illust/|novel/)(\d{1,12})""").find(t)
        if (m != null) return m.groupValues[1]
        return Regex("""(\d{1,12})""").find(t)?.groupValues?.getOrNull(1)
    }

    private fun encPath(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    // ------------------------------------------------------------ parsing

    internal fun parseSearchFeed(raw: String, page: Int, limit: Int, nsfw: Boolean = true): Feed {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: return Feed(site = id, page = page, error = "Pixiv 搜索数据解析失败")
        val body = root["body"] as? JsonObject ?: return Feed(site = id, page = page, items = emptyList())
        val illustManga = body["illustManga"] as? JsonObject
        val arr = illustManga?.get("data") as? JsonArray
        var items = arr?.mapNotNull { (it as? JsonObject)?.let(::parseWorkItem) } ?: emptyList()
        if (!nsfw) items = items.filter { !ratingIsNsfw(it.rating) }
        val total = illustManga?.int("total")
        val lastPage = illustManga?.int("lastPage")
        val hasMore = items.isNotEmpty() && (lastPage?.let { page < it } ?: (items.size >= limit))
        return Feed(site = id, items = items, page = page, hasMore = hasMore, total = total)
    }

    internal fun parseWorkItem(o: JsonObject): Item? {
        val wid = o.str("id") ?: o.str("illustId") ?: return null
        val title = o.str("title") ?: o.str("illustTitle")
        val tags = o["tags"].let { t ->
            when (t) {
                is JsonArray -> t.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                is JsonObject -> (t["tags"] as? JsonArray)?.mapNotNull { el ->
                    ((el as? JsonObject)?.get("tag") as? JsonPrimitive)?.contentOrNull
                } ?: emptyList()
                else -> emptyList()
            }
        }
        val userId = o.str("userId")
        val userName = o.str("userName")
        val author = userName?.let {
            Author(
                name = it,
                id = userId,
                url = userId?.let { uid -> "$BASE/users/$uid" },
                // 搜索/关注流 item 自带 profileImageUrl（i.pximg，图片代理补 Referer），预览卡能直接显示画师头像
                avatar = img(id, o.str("profileImageUrl") ?: o.str("profile_image_url")),
            )
        }
        val thumbUrl = o.str("url") ?: o.obj("urls")?.str("thumb")
        val regular = o.obj("urls")?.str("regular")
        val xRestrict = o.int("xRestrict")
        val sl = o.int("sl")
        val pageCount = o.int("pageCount") ?: 1
        val illustType = o.int("illustType") ?: 0
        return Item(
            site = id,
            id = wid,
            url = "$BASE/artworks/$wid",
            title = title,
            author = author,
            thumbnail = img(id, thumbUrl),
            preview = img(id, regular ?: thumbUrl),
            width = o.int("width"),
            height = o.int("height"),
            rating = ratingOf(xRestrict, sl),
            tags = tags.filter { it.isNotBlank() },
            score = o.int("likeCount") ?: o.int("like_count"),
            favCount = o.int("bookmarkCount") ?: o.int("bookmark_count")
                ?: (o["bookmarkData"] as? JsonObject)?.int("count")
                ?: (o["bookmarkData"] as? JsonObject)?.int("bookmarkCount"),
            commentCount = o.int("commentCount") ?: o.int("comment_count"),
            viewCount = o.int("viewCount") ?: o.int("view_count"),
            pageCount = pageCount.coerceAtLeast(1),
            createdAt = epochOf(o.str("createDate") ?: o.str("uploadDate")),
            kind = if (illustType == 2) "story" else "image",
            excerpt = null,
        )
    }

    /** page>1 时用详情接口补作品条目（字段与搜索项同构，tags 为对象）。 */
    internal fun parseWorkFromDetail(raw: String): Item? {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        val body = (root["body"] as? JsonObject) ?: return null
        return parseWorkItem(body)
    }

    internal fun parsePostDetail(detailJson: String, pagesJson: String?): PostDetail {
        val root = runCatching { Json.parseToJsonElement(detailJson) }.getOrNull() as? JsonObject
            ?: throw ApiException("parse_failed", "Pixiv 作品数据解析失败")
        val b = root["body"] as? JsonObject ?: throw ApiException("parse_failed", "Pixiv 作品数据为空")
        val wid = b.str("illustId") ?: b.str("id") ?: throw ApiException("parse_failed", "Pixiv 作品缺少 id")
        val title = b.str("illustTitle") ?: b.str("title")
        val tags = parseTagList(b["tags"])
        val urls = b.obj("urls")
        val thumb = urls?.str("thumb") ?: urls?.str("small")
        val previewUrl = urls?.str("regular") ?: urls?.str("small")
        val pageCount = b.int("pageCount") ?: 1
        val xRestrict = b.int("xRestrict")
        val sl = b.int("sl")
        val userId = b.str("userId")
        val author = b.str("userName")?.let {
            Author(
                name = it,
                id = userId,
                url = userId?.let { uid -> "$BASE/users/$uid" },
                avatar = img(id, b.str("profileImageUrl") ?: b.str("profileImage")), // 详情通常无头像字段，post() 里再补
            )
        }
        val item = Item(
            site = id,
            id = wid,
            url = "$BASE/artworks/$wid",
            title = title,
            author = author,
            thumbnail = img(id, thumb),
            preview = img(id, previewUrl),
            width = b.int("width"),
            height = b.int("height"),
            rating = ratingOf(xRestrict, sl),
            tags = tags,
            score = b.int("likeCount"),
            favCount = b.int("bookmarkCount"),
            commentCount = b.int("commentCount"),
            viewCount = b.int("viewCount"),
            pageCount = pageCount.coerceAtLeast(1),
            createdAt = epochOf(b.str("createDate") ?: b.str("uploadDate")),
            kind = "image",
            excerpt = null,
        )
        val description = htmlToText(b.str("description") ?: b.str("illustComment"))
        val pages = parsePages(pagesJson)
        val images = if (pages.isNotEmpty()) {
            pages
        } else if (urls != null) {
            listOf(ImageRef(thumbnail = item.thumbnail, sample = item.preview, full = img(id, urls.str("original") ?: urls.str("regular")) ?: ""))
                .filter { it.full.isNotBlank() }
        } else emptyList()
        return PostDetail(
            item = item,
            descriptionHtml = if (description.isBlank()) null else escapeHtml(description).replace("\n", "<br>"),
            descriptionText = description.takeIf { it.isNotBlank() },
            images = images,
            sources = emptyList(),
            comments = emptyList(), // 评论 ajax 端点不存在（404），v1 已知限制
            novel = null,
        )
    }

    internal fun parsePages(pagesJson: String?): List<ImageRef> {
        if (pagesJson.isNullOrBlank()) return emptyList()
        val root = runCatching { Json.parseToJsonElement(pagesJson) }.getOrNull() as? JsonObject ?: return emptyList()
        val arr = root["body"] as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val urls = o.obj("urls") ?: return@mapNotNull null
            val fullRaw = urls.str("original") ?: urls.str("regular") ?: return@mapNotNull null
            ImageRef(
                thumbnail = img(id, urls.str("thumb_mini") ?: urls.str("small")),
                sample = img(id, urls.str("small") ?: urls.str("regular")),
                full = img(id, fullRaw) ?: fullRaw,
                width = o.int("width"),
                height = o.int("height"),
            )
        }
    }

    internal fun parseArtistProfile(uid: String, userJson: String, topJson: String?, allJson: String?): ArtistProfile {
        val userRoot = runCatching { Json.parseToJsonElement(userJson) }.getOrNull() as? JsonObject
        val u = userRoot?.get("body") as? JsonObject ?: JsonObject(emptyMap())
        val name = u.str("name") ?: "Pixiv 用户 $uid"
        val bio = decodeEntities(u.str("comment") ?: u.str("commentHtml")?.let { stripTags(it) }).trim()
        val avatarRaw = u.str("imageBig") ?: u.str("image")
        val following = u.int("following")
        val stats = LinkedHashMap<String, String>()
        following?.let { stats["关注"] = it.toString() }
        (u.int("follower") ?: u.int("followers"))?.let { stats["粉丝"] = it.toString() }

        val allIds = parseAllWorkIds(allJson)
        if (allIds.isNotEmpty()) stats["作品数"] = allIds.size.toString()
        parseAllNovelIds(allJson).takeIf { it.isNotEmpty() }?.let { stats["小说数"] = it.size.toString() }

        val items = parseTopWorks(topJson)
        val total = allIds.size.takeIf { it > 0 } ?: items.size
        val feed = Feed(
            site = id,
            items = items,
            page = 1,
            hasMore = total > items.size,
            total = total,
        )
        val links = buildList {
            add(NamedLink("Pixiv 主页", "$BASE/users/$uid"))
            u.str("webpage")?.takeIf { it.isNotBlank() }?.let { add(NamedLink("个人网站", it)) }
        }
        return ArtistProfile(
            site = id,
            author = Author(name = name, id = uid, url = "$BASE/users/$uid", avatar = img(id, avatarRaw)),
            bio = bio.takeIf { it.isNotBlank() },
            stats = stats,
            feed = feed,
            links = links,
        )
    }

    private fun parseTopWorks(topJson: String?): List<Item> {
        if (topJson.isNullOrBlank()) return emptyList()
        val root = runCatching { Json.parseToJsonElement(topJson) }.getOrNull() as? JsonObject ?: return emptyList()
        val body = root["body"] as? JsonObject ?: return emptyList()
        val out = ArrayList<Item>()
        for (key in listOf("illusts", "manga", "novels")) {
            val v = body[key] as? JsonObject ?: continue
            for (el in v.values) {
                (el as? JsonObject)?.let { o -> parseWorkItem(o)?.let { out += it } }
            }
        }
        return out
    }

    internal fun parseAllWorkIds(allJson: String?): List<String> {
        if (allJson.isNullOrBlank()) return emptyList()
        val root = runCatching { Json.parseToJsonElement(allJson) }.getOrNull() as? JsonObject ?: return emptyList()
        val body = root["body"] as? JsonObject ?: return emptyList()
        val ids = LinkedHashSet<String>()
        for (key in listOf("illusts", "manga")) {
            when (val v = body[key]) {
                is JsonObject -> ids += v.keys
                is JsonArray -> v.mapNotNullTo(ids) { (it as? JsonPrimitive)?.contentOrNull }
                else -> Unit
            }
        }
        return ids.toList()
    }

    /** /profile/all 里的全部小说 id（对象 key 或数组）。 */
    internal fun parseAllNovelIds(allJson: String?): List<String> {
        if (allJson.isNullOrBlank()) return emptyList()
        val root = runCatching { Json.parseToJsonElement(allJson) }.getOrNull() as? JsonObject ?: return emptyList()
        val body = root["body"] as? JsonObject ?: return emptyList()
        return when (val v = body["novels"]) {
            is JsonObject -> v.keys.toList()
            is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            else -> emptyList()
        }
    }

    internal fun parseNovelFeed(raw: String, page: Int, limit: Int, nsfw: Boolean): Feed {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: return Feed(site = id, page = page, error = "Pixiv 小说数据解析失败")
        val body = root["body"] as? JsonObject ?: return Feed(site = id, page = page, items = emptyList())
        val novel = body["novel"] as? JsonObject
        val arr = novel?.get("data") as? JsonArray
        var items = arr?.mapNotNull { (it as? JsonObject)?.let(::parseNovelItem) } ?: emptyList()
        if (!nsfw) items = items.filter { !ratingIsNsfw(it.rating) }
        val total = novel?.int("total")
        val lastPage = novel?.int("lastPage")
        val hasMore = items.isNotEmpty() && (lastPage?.let { page < it } ?: (items.size >= limit))
        return Feed(site = id, items = items, page = page, hasMore = hasMore, total = total)
    }

    internal fun parseNovelItem(o: JsonObject): Item? {
        val nid = o.str("id") ?: return null
        val title = o.str("title") ?: return null
        val tags = parseTagList(o["tags"])
        val userId = o.str("userId")
        val author = o.str("userName")?.let {
            Author(
                name = it,
                id = userId,
                url = userId?.let { uid -> "$BASE/users/$uid" },
                avatar = img(id, o.str("profileImageUrl")),
            )
        }
        return Item(
            site = id,
            id = nid,
            url = "$BASE/novel/show.php?id=$nid",
            title = title,
            author = author,
            thumbnail = img(id, o.str("url")),
            preview = img(id, o.str("url")),
            width = null,
            height = null,
            rating = ratingOf(o.int("xRestrict"), null),
            tags = tags,
            score = o.int("likeCount"),
            favCount = o.int("bookmarkCount"),
            commentCount = null,
            viewCount = null,
            pageCount = 1,
            createdAt = epochOf(o.str("createDate") ?: o.str("updateDate")),
            kind = "story",
            excerpt = htmlToText(o.str("description")).take(240).takeIf { it.isNotBlank() },
        )
    }

    internal fun parseNovelDetail(raw: String): NovelDetail {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
            ?: throw ApiException("parse_failed", "Pixiv 小说数据解析失败")
        val b = root["body"] as? JsonObject ?: throw ApiException("parse_failed", "Pixiv 小说数据为空")
        val nid = b.str("id") ?: throw ApiException("parse_failed", "Pixiv 小说缺少 id")
        val title = b.str("title") ?: "无题"
        val userId = b.str("userId")
        val author = b.str("userName")?.let {
            Author(name = it, id = userId, url = userId?.let { uid -> "$BASE/users/$uid" })
        }
        val tags = parseTagList(b["tags"])
        val content = normalizeParagraphs(b.str("content").orEmpty())
        return NovelDetail(
            site = id,
            id = nid,
            title = title,
            author = author,
            cover = img(id, b.str("coverUrl")),
            content = content,
            tags = tags,
            createdAt = epochOf(b.str("createDate") ?: b.str("uploadDate")),
            url = "$BASE/novel/show.php?id=$nid",
            chapters = emptyList(),
        )
    }

    internal fun parseTagSuggest(raw: String, query: String): List<TagSuggestion> {
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return emptyList()
        val body = root["body"] as? JsonObject ?: return emptyList()
        val related = body["relatedTags"] as? JsonArray ?: return emptyList()
        val q = query.lowercase()
        return related.mapNotNull { el ->
            val name = (el as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (name.lowercase() == q) null else TagSuggestion(name = name, count = null)
        }.distinctBy { it.name }.take(10)
    }

    /** 详情/小说里的 tags 是 {tags:[{tag:...}]} 对象；搜索里是字符串数组。 */
    internal fun parseTagList(el: JsonElement?): List<String> = when (el) {
        is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonObject -> (el["tags"] as? JsonArray)?.mapNotNull { item ->
            ((item as? JsonObject)?.get("tag") as? JsonPrimitive)?.contentOrNull
        } ?: emptyList()
        else -> emptyList()
    }.filter { it.isNotBlank() }

    internal fun normalizeParagraphs(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.replace("\r\n", "\n")
            .split("\n")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
    }

    internal fun ratingOf(xRestrict: Int?, sl: Int?): String? {
        return when {
            xRestrict != null && xRestrict >= 1 -> "explicit"
            sl != null && sl >= 4 -> "questionable"
            xRestrict == 0 -> "safe"
            sl != null && sl >= 2 -> "safe"
            else -> null
        }
    }

    /** pixiv 的 description 可能含原始 HTML（如 <br />），先剥标签/解实体再展示。 */
    internal fun htmlToText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return try {
            Jsoup.parse(raw).body().wholeText().trim()
        } catch (_: Exception) {
            decodeEntities(raw).trim()
        }
    }

    internal fun decodeEntities(s: String?): String {
        if (s.isNullOrBlank()) return ""
        var t = s
            .replace("&#44;", ",")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
        t = Regex("""&#(\d+);""").replace(t) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        t = Regex("""&#x([0-9a-fA-F]+);""").replace(t) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        return t
    }

    internal fun escapeHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    internal fun stripTags(s: String): String = s.replace(Regex("<[^>]+>"), "")

    // -------------------------------------------------------- json utils

    private fun JsonObject.obj(key: String): JsonObject? = (get(key) as? JsonObject)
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
    private fun JsonObject.bool(key: String): Boolean? {
        val v = get(key)
        if (v is JsonNull) return null
        return (v as? JsonPrimitive)?.booleanOrNull
    }
}
