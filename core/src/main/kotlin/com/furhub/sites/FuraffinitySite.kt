// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.*
import com.furhub.site.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * FurAffinity 适配器：**直连 FA 网页 + Jsoup 解析**（不走已停摆的 FAExport）。
 *
 * 登录态由 App 的 WebLoginActivity 采集（用户点一次 Cloudflare 验证 / 登录）后写入：
 *  - SiteAuth.cookie = "a=...; b=...; cf_clearance=..."
 *  - SiteAuth.extra  = { ua, ch_ua, ch_mobile, ch_platform }
 * 请求必须复刻 WebView 的 UA + sec-ch-ua* 头，否则 CF 会给 challenge；缺失时抛
 * ApiException("fa_need_verify")，页面仍是 challenge 时抛 ApiException("fa_challenge")。
 *
 * 节奏：FA 明确要求不要过量 → 全局 throttle 1200ms；列表缓存 180s、详情/用户页 300s。
 */
class FuraffinitySite : Site {
    override val id = "furaffinity"
    override val name = "FurAffinity"
    override val color = "#3A6EA5"
    override val caps = cap(
        Capability.SEARCH, Capability.HOT, Capability.NEW, Capability.TOP,
        Capability.ARTIST, Capability.NOVEL, Capability.FOLLOWING, Capability.FAVORITES,
        Capability.LOGIN_COOKIE,
    )
    override val loginModes = setOf("cookie")
    override val imageReferer = "https://www.furaffinity.net/"
    override val requiresAuthForNsfw = false
    override val notes =
        "浏览/搜索/小说/详情无需登录（手机网络一般可直接访问，若遇 Cloudflare 验证再点『网页验证』）；" +
            "关注流与站点收藏需要登录：设置→站点账号→FurAffinity 点『网页验证/登录』并完成网页登录"

    // ------------------------------------------------------------------ Site API

    override suspend fun feed(
        mode: FeedMode,
        period: Period,
        tag: String?,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
    ): Feed = try {
        val ratings = if (nsfw) RATINGS_ALL else RATINGS_SAFE
        when (mode) {
            // NEW / HOT / TOP 的 URL 依据（2026-12 真机直连实测，见 docs/site-research/furaffinity-direct.md §13）：
            //  - NEW（无标签）：/browse/?perpage=72&page=N 是站点自带的「最新上传」列表（按上传时间倒序），
            //    不需要关键词；带标签时走 /search/?q=<tag>&order-by=date。
            //  - HOT：FA 没有全站热门页；/search/ 在 q 为空时会被站点替换成 recent uploads 且忽略 order-by，
            //    所以用一个覆盖面最广的默认关键词（art，绝大多数投稿都有 digital art / traditional art 标签）
            //    触发 order-by=popularity 排序，再用 range 限定时段。带标签时直接用标签。
            //  - TOP：同上，range=all。
            FeedMode.NEW -> newestFeed(tag, page, ratings, auth, nsfw)
            FeedMode.HOT -> hotFeed(tag, period, page, auth, nsfw)
            FeedMode.TOP -> hotFeed(tag, Period.ALL, page, auth, nsfw)
            FeedMode.FOLLOWING -> followingFeed(page, auth)
            FeedMode.FAVORITES -> favoritesFeed(page, auth, nsfw)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = e.message ?: "请求失败")
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "FurAffinity 请求失败：${e.message ?: "网络错误"}")
    }

    override suspend fun search(
        query: String,
        order: SearchOrder,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
        timeRange: LongRange?): Feed = try {
        val orderBy = when (order) {
            SearchOrder.RELEVANCE -> "relevancy"
            SearchOrder.NEW -> "date"
            SearchOrder.POPULAR -> "popularity"
        }
        // 时间段：FA 服务端支持 range 预设 + range=manual&range_from/range_to（真实表单实测），
        // 不在本地按 createdAt 过滤（搜索结果本身不带发布时间）。
        val dr = FaParse.dateRangeFor(timeRange)
        searchFeed(query, orderBy, "desc", dr.range, page, auth, nsfw, dr.from, dr.to)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = e.message ?: "请求失败")
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "FurAffinity 搜索失败：${e.message ?: "网络错误"}")
    }

    override suspend fun post(id: String, auth: SiteAuth?): PostDetail {
        val sid = id.filter { it.isDigit() }.takeIf { it.isNotEmpty() }
            ?: throw ApiException("fa_bad_id", "作品 id 不合法")
        val html = getHtml("$BASE/view/$sid/", auth, DETAIL_TTL)
        detectPageError(html)
        val ps = FaParse.parseSubmission(Jsoup.parse(html, "$BASE/view/$sid/"))
            ?: throw ApiException("fa_format", "FurAffinity 页面结构无法解析（作品可能不存在或站点改版）")
        val detail = ps.toPostDetail(id)
        return if (ps.isStory) {
            val content = FaParse.readableNovelContent(ps, fetchStoryText(ps, auth))
            val novel = NovelDetail(
                site = this.id,
                id = sid,
                title = ps.title ?: "未命名作品",
                author = ps.author(),
                cover = img(this.id, ps.cover ?: ps.previewImage),
                content = content,
                tags = ps.tags,
                createdAt = ps.createdAt,
                url = "$BASE/view/$sid/",
            )
            detail.copy(novel = novel)
        } else {
            detail
        }
    }

    override suspend fun artist(name: String, page: Int, auth: SiteAuth?): ArtistProfile {
        val user = name.trim().trimStart('~', '!').trim()
        if (user.isEmpty()) throw ApiException("bad_request", "缺少画师名")
        val encoded = enc(user)
        val userHtml = getHtml("$BASE/user/$encoded/", auth, USER_TTL)
        detectPageError(userHtml)
        val userDoc = Jsoup.parse(userHtml, "$BASE/user/$encoded/")
        val profile = FaParse.parseUserPage(userDoc)
            ?: throw ApiException("fa_no_user", "找不到该用户或用户页无法解析")
        val galleryUrl = if (page <= 1) "$BASE/gallery/$encoded/" else "$BASE/gallery/$encoded/$page/"
        val galleryHtml = getHtml(galleryUrl, auth, LIST_TTL)
        detectPageError(galleryHtml)
        val galleryDoc = Jsoup.parse(galleryHtml, galleryUrl)
        val items = FaParse.parseGalleryFigures(galleryDoc, this.id)
        val hasNext = FaParse.galleryHasNext(galleryDoc) || items.size >= PAGE_SIZE
        return ArtistProfile(
            site = this.id,
            author = Author(
                name = profile.username.ifBlank { user },
                id = profile.username.ifBlank { user },
                url = "$BASE/user/$encoded/",
                avatar = img(this.id, profile.avatar ?: FaParse.cdnAvatar(profile.username.ifBlank { user })),
            ),
            bio = profile.bio.takeIf { it.isNotBlank() },
            stats = profile.stats,
            isFollowing = profile.isFollowing,
            feed = Feed(site = this.id, items = items, page = page, hasMore = hasNext),
            links = emptyList(),
        )
    }

    /**
     * 小说列表（2026-12 真机直连实测重写，见 docs/site-research/furaffinity-direct.md §13.1）。
     *
     * 用户指出 FA 的正确小说来源是 **Browse → Readable Art → Story**：
     *   `GET /browse/?cat=13&perpage=72&page=N`
     * 实测返回 72 条/页、figure class `t-text`、data-tags 含 `c_story`，条目带缩略图时间戳、
     * 标题、作者、评级、标签——即真正的小说流；不需要登录、不需要关键词、不受「空查询回退 recent uploads」影响。
     *
     * 带关键词时走搜索：`/search/?q=<q>&type-story=1&type-poetry=1&order-by=date`（实测 70 story + 2 poetry）。
     * 旧实现「q 为空 → search + q=a 兜底」只在 browse 请求失败/无条目时作为最后兜底保留。
     */
    override suspend fun novels(query: String?, page: Int, auth: SiteAuth?, nsfw: Boolean): Feed = try {
        val q = query?.trim().orEmpty()
        val ratings = if (nsfw) RATINGS_ALL else RATINGS_SAFE
        if (q.isEmpty()) {
            val browse = browseFeed(
                cat = CAT_STORY,
                page = page,
                ratings = ratings,
                auth = auth,
            )
            if (browse.items.isNotEmpty() || page > 1) {
                browse
            } else {
                // 兜底（非主路径）：browse 结构改版/被拦时退化为「搜索文字类 + q=a」。
                storySearchFeed("a", page, ratings, auth)
            }
        } else {
            storySearchFeed(q, page, ratings, auth)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = e.message ?: "请求失败")
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "FurAffinity 小说列表失败：${e.message ?: "网络错误"}")
    }

    override suspend fun novel(id: String, auth: SiteAuth?): NovelDetail {
        val sid = id.filter { it.isDigit() }.takeIf { it.isNotEmpty() }
            ?: throw ApiException("fa_bad_id", "小说 id 不合法")
        val html = getHtml("$BASE/view/$sid/", auth, DETAIL_TTL)
        detectPageError(html)
        val ps = FaParse.parseSubmission(Jsoup.parse(html, "$BASE/view/$sid/"))
            ?: throw ApiException("fa_format", "FurAffinity 页面结构无法解析（作品可能不存在或站点改版）")
        // 文字类判定已放宽（writing 区域 / #c-submissionContent / category·theme / 文档下载），
        // 正文提取失败时回退简介文本，避免用户从小说列表点进来只看到「不是文字类作品」。
        // 正文提取最多等 10s：线上 FA 的 document_viewer / 下载链路偶尔会走很多跳转，
        // 卡住时不要让阅读器一直骨架屏，超时就退回页面内可见文本/简介。
        val extracted = runCatching {
            kotlinx.coroutines.withTimeoutOrNull(10_000) { fetchStoryText(ps, auth) }
        }.getOrNull()
        // 文档（PDF/DOCX/RTF）自动解析失败时，仍返回简介但附明确提示，不让阅读器白屏/乱码。
        val docAttempted = !ps.documentUrl.isNullOrBlank() ||
            !ps.viewerIframeUrl.isNullOrBlank() ||
            !ps.uploadId.isNullOrBlank()
        val fallbackNote = if (extracted.isNullOrBlank() && ps.isStory && docAttempted) {
            "（提示：该作品正文以 PDF/DOCX 文档提供，自动解析失败，以下仅为作者简介。" +
                "请用右上角「在浏览器打开」查看完整正文。）\n\n"
        } else {
            ""
        }
        val parsed = FaParse.readableNovelContent(ps, extracted)
        val content = fallbackNote + parsed.ifBlank { ps.item.excerpt.orEmpty().takeIf { it.isNotBlank() } ?: parsed }
        // 注意：文字作品里内嵌插图/画廊是正常的，图片存在不能当成「不是文字类作品」；
        // 只有页面判定确实不是文字类（没有 story 信号）才报错。
        if (content.isBlank() && !ps.isStory && ps.images.isNotEmpty()) {
            throw ApiException("fa_not_novel", "该作品不是文字类作品（页面没有可提取的正文）")
        }
        return NovelDetail(
            site = this.id,
            id = sid,
            title = ps.title ?: "未命名作品",
            author = ps.author(),
            cover = img(this.id, ps.cover ?: ps.previewImage),
            content = content,
            tags = ps.tags,
            createdAt = ps.createdAt,
            url = "$BASE/view/$sid/",
        )
    }

    override suspend fun tagSuggest(q: String): List<TagSuggestion> = emptyList()

    override suspend fun login(username: String, password: String): SiteAuth? = null

    override suspend fun validate(auth: SiteAuth): Boolean = try {
        requireAuth(auth)
        val html = getHtml("$BASE/", auth, 60_000)
        !FaParse.isChallenge(html) && html.contains("furaffinity", ignoreCase = true)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    // ------------------------------------------------------------------ 站内互动
    //
    // FA 的互动都是「带 key 的 GET 链接」（浏览器里点一次即切换）：
    //  - 收藏：详情页 div#submission-options 里 href="/fav/{id}/?key=..."、文本 "+Fav"/"-Fav"
    //  - 关注：用户页 userpage-nav-interface-buttons 里 href="/watch/..."|"/unwatch/..."
    // actionState / interact 的 id：纯数字 = 投稿 id（收藏）；否则视为画师名（关注）。
    // 这些请求会带用户已采集的 Cookie，并且**不走 TTL 缓存**，保证操作后状态实时。

    override suspend fun actionState(id: String, auth: SiteAuth?): ActionState? = try {
        if (auth == null || auth.cookie.isNullOrBlank() || auth.extra["ua"].isNullOrBlank()) {
            null
        } else if (isNumericId(id)) {
            submissionActionState(id, auth)
        } else {
            artistActionState(id, auth)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override suspend fun interact(id: String, action: String, auth: SiteAuth?): ActionState? {
        requireAuth(auth)
        return if (isNumericId(id)) interactSubmission(id, action, auth) else interactArtist(id, action, auth)
    }

    private fun isNumericId(id: String): Boolean = id.isNotBlank() && id.all { it.isDigit() }

    private suspend fun submissionActionState(subId: String, auth: SiteAuth?): ActionState? {
        val sid = subId.filter { it.isDigit() }.ifBlank { return null }
        val html = getHtmlUncached("$BASE/view/$sid/", auth)
        val ps = FaParse.parseSubmission(Jsoup.parse(html, "$BASE/view/$sid/")) ?: return null
        return ActionState(
            site = this.id,
            id = sid,
            faved = ps.isFaved,
            favoriteCount = ps.item.favCount,
            canFav = ps.favButtonUrl != null,
        )
    }

    private suspend fun interactSubmission(subId: String, action: String, auth: SiteAuth?): ActionState {
        val sid = subId.filter { it.isDigit() }.ifBlank { throw ApiException("fa_bad_id", "作品 id 不合法") }
        val wantFav = when (action) {
            "fav_add", "like" -> true
            "fav_remove", "unlike" -> false
            else -> throw ApiException("unsupported", "FurAffinity 不支持操作：$action")
        }
        val html = getHtmlUncached("$BASE/view/$sid/", auth)
        val ps = FaParse.parseSubmission(Jsoup.parse(html, "$BASE/view/$sid/"))
            ?: throw ApiException("fa_format", "FurAffinity 作品页无法解析")
        val current = ActionState(
            site = this.id,
            id = sid,
            faved = ps.isFaved,
            favoriteCount = ps.item.favCount,
            canFav = ps.favButtonUrl != null,
        )
        if (ps.isFaved == wantFav) return current
        val favUrl = ps.favButtonUrl
            ?: throw ApiException("fa_no_action", "当前页面没有收藏按钮（请确认已登录 FurAffinity）")
        getHtmlUncached(favUrl, auth) // FA 收藏是带 key 的 GET，点一次即切换
        return submissionActionState(sid, auth) ?: current.copy(faved = wantFav)
    }

    private suspend fun artistActionState(name: String, auth: SiteAuth?): ActionState? {
        val user = name.trim().trimStart('~', '!').trim()
        if (user.isEmpty()) return null
        val html = getHtmlUncached("$BASE/user/${enc(user)}/", auth)
        val u = FaParse.parseUserPage(Jsoup.parse(html, "$BASE/user/${enc(user)}/")) ?: return null
        return ActionState(
            site = this.id,
            id = user,
            following = u.isFollowing,
            canFollow = u.watchUrl != null,
            blocked = u.isBlocked,
            canBlock = u.blockUrl != null,
        )
    }

    private suspend fun interactArtist(name: String, action: String, auth: SiteAuth?): ActionState {
        val user = name.trim().trimStart('~', '!').trim()
        if (user.isEmpty()) throw ApiException("bad_request", "缺少画师名")
        val pageUrl = "$BASE/user/${enc(user)}/"
        return when (action) {
            "follow", "unfollow" -> {
                val wantFollow = action == "follow"
                val html = getHtmlUncached(pageUrl, auth)
                val u = FaParse.parseUserPage(Jsoup.parse(html, pageUrl))
                    ?: throw ApiException("fa_no_user", "找不到该用户或用户页无法解析")
                val current = ActionState(
                    site = this.id, id = user, following = u.isFollowing,
                    canFollow = u.watchUrl != null, blocked = u.isBlocked, canBlock = u.blockUrl != null,
                )
                if (u.isFollowing == wantFollow) return current
                val watchUrl = u.watchUrl
                    ?: throw ApiException("fa_no_action", "当前页面没有关注按钮（请确认已登录 FurAffinity）")
                getHtmlUncached(watchUrl, auth) // /watch/ 或 /unwatch/ 带 key 的 GET
                artistActionState(user, auth) ?: current.copy(following = wantFollow)
            }
            // 网页用户页顶部的 Block / Unblock 按钮同样是「带 key 的 GET 链接」，点一次即切换状态。
            "block", "unblock" -> {
                val wantBlock = action == "block"
                val html = getHtmlUncached(pageUrl, auth)
                val u = FaParse.parseUserPage(Jsoup.parse(html, pageUrl))
                    ?: throw ApiException("fa_no_user", "找不到该用户或用户页无法解析")
                val current = ActionState(
                    site = this.id, id = user, following = u.isFollowing,
                    canFollow = u.watchUrl != null, blocked = u.isBlocked, canBlock = u.blockUrl != null,
                )
                if (u.isBlocked == wantBlock) return current
                val blockUrl = u.blockUrl
                    ?: throw ApiException(
                        "fa_no_action",
                        "当前页面没有拉黑按钮（FurAffinity 2026 版的 Block 按钮由网页脚本注入，静态页面里可能没有；" +
                            "也可能未登录或该功能仅对登录会员开放）",
                    )
                getHtmlUncached(blockUrl, auth) // /block/ 或 /unblock/ 带 key 的 GET
                artistActionState(user, auth) ?: current.copy(blocked = wantBlock)
            }
            else -> throw ApiException("unsupported", "FurAffinity 不支持操作：$action")
        }
    }

    // ------------------------------------------------------------------ HTTP
    //
    // 2026-12 真机直连实测：手机网络（住宅/移动 IP）访问 www.furaffinity.net 的
    // browse/search/view/user/favorites 页面**不需要登录 Cookie 也能 200**，
    // 因此「公开浏览」允许匿名请求（用浏览器 UA）；只有关注流/收藏流/站内互动
    // 才强制要求 WebLogin 采集的 Cookie + UA（CF 挑战时给中文引导）。

    private fun hasAuth(auth: SiteAuth?): Boolean =
        auth != null && !auth.cookie.isNullOrBlank()

    private fun requireAuth(auth: SiteAuth?) {
        if (!hasAuth(auth) || auth?.extra?.get("ua").isNullOrBlank()) {
            throw ApiException(
                "fa_need_verify",
                "该功能需要登录 FurAffinity：请先到 设置 → 站点账号 → FurAffinity 点『网页验证/登录』" +
                    "完成 Cloudflare 验证并在网页里登录后再点完成",
            )
        }
    }

    private fun headersFor(auth: SiteAuth?): Map<String, String> {
        val extra = auth?.extra
        val h = LinkedHashMap<String, String>()
        h["User-Agent"] = extra?.get("ua")?.takeIf { it.isNotBlank() } ?: ANON_UA
        h["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8"
        h["Accept-Language"] = "en-US,en;q=0.9"
        extra?.get("ch_ua")?.takeIf { it.isNotBlank() }?.let { h["sec-ch-ua"] = it }
        extra?.get("ch_mobile")?.takeIf { it.isNotBlank() }?.let { h["sec-ch-ua-mobile"] = it }
        extra?.get("ch_platform")?.takeIf { it.isNotBlank() }?.let { h["sec-ch-ua-platform"] = it }
        h["Referer"] = "$BASE/"
        return h
    }

    private suspend fun getHtml(url: String, auth: SiteAuth?, ttlMs: Long): String {
        val headers = headersFor(auth)
        val cookie = if (hasAuth(auth)) auth?.cookie else null
        return retryOnce(auth) {
            Http.throttle(HOST, 1200)
            htmlOrChallenge(url, auth) { Http.textCached(url, headers, ttlMs, cookie = cookie, cacheIf = { !FaParse.isChallenge(it) }) }
        }
    }

    /**
     * 读取 HTML 并在「非 2xx 时也被 CF 拦截」的情况下识别 challenge：
     * Http.text 对 403 会直接抛 ApiException，扔掉 body；这里补一次 raw 读取 body，
     * 若含挑战标记则转成可操作的中文错误（已登录 → fa_challenge；未登录 → fa_need_verify）。
     */
    private suspend fun htmlOrChallenge(
        url: String,
        auth: SiteAuth?,
        call: suspend () -> String,
    ): String = try {
        val html = call()
        if (FaParse.isChallenge(html)) throw challengeError(auth)
        html
    } catch (e: ApiException) {
        if (e.code == "http_403" || e.code == "http_503") {
            val body = try {
                rawBody(url, auth)
            } catch (_: Exception) {
                ""
            }
            if (FaParse.isChallenge(body)) throw challengeError(auth)
        }
        throw e
    }

    private fun challengeError(auth: SiteAuth?): ApiException = if (hasAuth(auth)) {
        ApiException("fa_challenge", "FurAffinity 验证已过期，请重新点『网页验证』")
    } else {
        ApiException(
            "fa_need_verify",
            "FurAffinity 要求人机验证：请到 设置 → 站点账号 → FurAffinity 点『网页验证』，过 Cloudflare 后点完成",
        )
    }

    /** 直接读响应 body（不因非 2xx 抛错），用于 challenge 判定。 */
    private suspend fun rawBody(url: String, auth: SiteAuth?): String = withContext(Dispatchers.IO) {
        val req = Http.buildRequest(url, headersFor(auth), cookie = if (hasAuth(auth)) auth?.cookie else null)
        Http.executeRaw(req).second
    }

    /** 不走 TTL 缓存（互动状态必须实时）；其余重试/CF 检测与 getHtml 一致。 */
    private suspend fun getHtmlUncached(url: String, auth: SiteAuth?): String {
        val headers = headersFor(auth)
        val html = retryOnce(auth) {
            Http.throttle(HOST, 1200)
            htmlOrChallenge(url, auth) { Http.text(url, headers, cookie = if (hasAuth(auth)) auth?.cookie else null) }
        }
        detectPageError(html)
        return html
    }

    private suspend fun retryOnce(auth: SiteAuth?, block: suspend () -> String): String = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        if (e.code == "fa_need_verify" || e.code == "fa_login_required" || e.code == "fa_challenge") throw e
        delay(1000)
        try {
            block()
        } catch (e2: CancellationException) {
            throw e2
        } catch (e2: Exception) {
            throw wrapNet(e2)
        }
    } catch (e: Exception) {
        delay(1000)
        try {
            block()
        } catch (e2: CancellationException) {
            throw e2
        } catch (e2: Exception) {
            throw wrapNet(e2)
        }
    }

    private fun wrapNet(e: Exception): ApiException = when (e) {
        is ApiException -> e
        else -> ApiException("fa_network", "FurAffinity 网络请求失败：${e.message ?: "连接异常"}")
    }

    private suspend fun fetchBytes(url: String, auth: SiteAuth?): ByteArray = withContext(Dispatchers.IO) {
        Http.throttle(HOST, 1200)
        val headers = headersFor(auth) + mapOf("Accept" to "*/*", "Referer" to "$BASE/")
        val req = Http.buildRequest(url, headers, cookie = if (hasAuth(auth)) auth?.cookie else null)
        val (code, bytes) = Http.executeBytes(req)
        if (code !in 200..299) throw ApiException("http_$code", "下载文件失败 HTTP $code")
        bytes
    }

    private suspend fun fetchText(url: String, auth: SiteAuth?): String {
        val headers = headersFor(auth) + mapOf("Accept" to "text/plain,*/*")
        Http.throttle(HOST, 1200)
        return Http.text(url, headers, cookie = if (hasAuth(auth)) auth?.cookie else null)
    }

    // ------------------------------------------------------------------ 内部流程

    /** NEW（无标签）：/browse/ 是站点「最新上传」列表（实测按上传时间倒序，72/页）。 */
    private suspend fun newestFeed(
        tag: String?,
        page: Int,
        ratings: Set<String>,
        auth: SiteAuth?,
        nsfw: Boolean,
    ): Feed {
        val q = tag?.trim().orEmpty()
        return if (q.isEmpty()) {
            browseFeed(cat = null, page = page, ratings = ratings, auth = auth)
        } else {
            searchFeed(q, "date", "desc", "all", page, auth, nsfw)
        }
    }

    /**
     * HOT/TOP：FA 没有全站热门页；空 q 的搜索会被站点替换成 recent uploads 并忽略 order-by（实测），
     * 所以无标签时用默认宽泛关键词 [HOT_DEFAULT_QUERY] 触发 order-by=popularity（见 docs §13.2）。
     */
    private suspend fun hotFeed(
        tag: String?,
        period: Period,
        page: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
    ): Feed = try {
        val q = tag?.trim()?.takeIf { it.isNotEmpty() } ?: HOT_DEFAULT_QUERY
        searchFeed(q, "popularity", "desc", range(period), page, auth, nsfw)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        throw e
    } catch (e: Exception) {
        throw ApiException("fa_hot", "FurAffinity 热门列表加载失败：${e.message ?: "网络错误"}")
    }

    /** 浏览列表：cat=null 为全部；cat=13 为 Story（小说主来源）。 */
    private suspend fun browseFeed(
        cat: Int?,
        page: Int,
        ratings: Set<String>,
        auth: SiteAuth?,
    ): Feed {
        val url = FaParse.browseUrl(BASE, cat, ratings, page, PAGE_SIZE)
        val html = getHtml(url, auth, LIST_TTL)
        detectPageError(html)
        val doc = Jsoup.parse(html, url)
        val items = FaParse.parseBrowseFigures(doc, this.id)
        return Feed(
            site = this.id,
            items = items,
            page = page,
            hasMore = FaParse.browseHasNext(doc, page),
        )
    }

    /** 小说关键词搜索：只保留文字类（story/poetry）。 */
    private suspend fun storySearchFeed(q: String, page: Int, ratings: Set<String>, auth: SiteAuth?): Feed {
        val url = FaParse.searchUrl(
            base = BASE,
            q = q,
            orderBy = "date",
            orderDirection = "desc",
            range = "all",
            ratings = ratings,
            types = setOf("story", "poetry"),
            page = page,
            perPage = PAGE_SIZE,
        )
        val html = getHtml(url, auth, LIST_TTL)
        detectPageError(html)
        val doc = Jsoup.parse(html, url)
        // 关键词查询实测能正确应用 type-story/type-poetry（dragon: 70 story + 2 poetry）；
        // 仍按 figure class 过滤一次，避免服务端忽略 type 时混入插画。
        val items = FaParse.parseSearchFigures(doc, this.id).filter { it.kind == "story" }
        val total = FaParse.parseSearchTotal(doc)
        return Feed(
            site = this.id,
            items = items.map { it.copy(kind = "story") },
            page = page,
            hasMore = FaParse.searchHasMore(doc, items.size, page, total),
            total = total,
        )
    }

    /**
     * 站点收藏：FA 的收藏页是 `/favorites/{username}/`（2026-12 实测：匿名可看任意公开用户、
     * 本人收藏需登录 Cookie），每页 48 条，翻页**不是 page 参数**，而是页面里的
     * `<form action="/favorites/{user}/{fav_id}/next">` 游标；按 Next 链步行到第 N 页。
     * 用户名：auth.username 为空时用登录态请求 `/controls/` 解析。
     */
    private suspend fun favoritesFeed(page: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        requireAuth(auth)
        val user = resolveUsername(auth)
            ?: throw ApiException(
                "fa_username_unknown",
                "已保存 FurAffinity 登录信息，但无法识别当前登录用户名（/controls/ 未返回登录态）。" +
                    "请到 设置 → 站点账号 → FurAffinity 重新点『网页验证/登录』，确认网页里已显示自己的用户名后再点完成。",
            )
        var url = FaParse.favoritesUrl(BASE, user)
        var html = getHtml(url, auth, LIST_TTL)
        detectPageError(html)
        var doc = Jsoup.parse(html, url)
        if (!FaParse.isLoggedInPage(doc)) {
            throw ApiException(
                "fa_login_required",
                "FurAffinity 登录已失效或未完成登录：请到 设置 → 站点账号 → FurAffinity 重新『网页验证/登录』后再试",
            )
        }
        var steps = 1
        while (steps < page && steps < MAX_FOLLOW_PAGES) {
            val next = FaParse.favoritesNextUrl(doc, url) ?: break
            url = next
            html = getHtml(url, auth, LIST_TTL)
            detectPageError(html)
            doc = Jsoup.parse(html, url)
            steps++
        }
        val all = FaParse.parseFavoritesFigures(doc, this.id)
        val items = if (nsfw) all else all.filter { it.rating == null || it.rating == "safe" }
        return Feed(
            site = this.id,
            items = items,
            page = page,
            hasMore = FaParse.favoritesNextUrl(doc, url) != null,
        )
    }

    /**
     * 解析当前登录用户名：优先 SiteAuth.username，其次 `/controls/` 页面。
     * 结果按 cookie 缓存，避免每次收藏翻页都多一次请求（FA 限速 1200ms）。
     */
    private suspend fun resolveUsername(auth: SiteAuth?): String? {
        val hint = sanitizeUsername(auth?.username)
        if (hint != null) return hint
        val cookie = auth?.cookie.orEmpty()
        cachedUsername?.let { (c, name) -> if (c == cookie) return name }
        val html = try {
            getHtml("$BASE/controls/", auth, USER_TTL)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val doc = Jsoup.parse(html, "$BASE/controls/")
        val name = FaParse.loggedInUsername(doc) ?: return null
        cachedUsername = cookie to name
        return name
    }

    private fun sanitizeUsername(raw: String?): String? {
        val v = raw?.trim()?.trimStart('~', '!')?.trim().orEmpty()
        if (v.isEmpty() || v.length > 40) return null
        if (!v.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) return null
        // WebLoginActivity 采集的 displayName 可能是「网页验证」这类占位文案
        if (v.any { it.code > 0x2E7F }) return null
        return v
    }

    private suspend fun searchFeed(
        q: String,
        orderBy: String,
        orderDirection: String,
        range: String,
        page: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
        rangeFrom: String? = null,
        rangeTo: String? = null,
    ): Feed {
        val ratings = if (nsfw) RATINGS_ALL else RATINGS_SAFE
        val url = FaParse.searchUrl(
            base = BASE,
            q = q,
            orderBy = orderBy,
            orderDirection = orderDirection,
            range = range,
            ratings = ratings,
            types = null,
            page = page,
            perPage = PAGE_SIZE,
            rangeFrom = rangeFrom,
            rangeTo = rangeTo,
        )
        val html = getHtml(url, auth, LIST_TTL)
        detectPageError(html)
        val doc = Jsoup.parse(html, url)
        val items = FaParse.parseSearchFigures(doc, this.id)
        val total = FaParse.parseSearchTotal(doc)
        return Feed(
            site = this.id,
            items = items,
            page = page,
            hasMore = FaParse.searchHasMore(doc, items.size, page, total),
            total = total,
        )
    }

    /** 关注流：/msg/submissions/ 的 Next 按钮是 cursor 链接（new~sid@72），无 page 参数，按 Next 链步行翻页。 */
    private suspend fun followingFeed(page: Int, auth: SiteAuth?): Feed {
        requireAuth(auth)
        var url = "$BASE/msg/submissions/"
        var html = getHtml(url, auth, LIST_TTL)
        detectPageError(html)
        var doc = Jsoup.parse(html, url)
        if (doc.body()?.attr("data-user-logged-in") != "1") {
            throw ApiException("fa_login_required", "FurAffinity 未登录（关注流需要登录 Cookie），请重新网页验证并登录")
        }
        var steps = 1
        while (steps < page && steps < MAX_FOLLOW_PAGES) {
            val next = FaParse.nextPageUrl(doc, url) ?: break
            url = next
            html = getHtml(url, auth, LIST_TTL)
            detectPageError(html)
            doc = Jsoup.parse(html, url)
            steps++
        }
        val items = FaParse.parseMessageFigures(doc, this.id)
        val next = FaParse.nextPageUrl(doc, url)
        return Feed(site = this.id, items = items, page = page, hasMore = next != null)
    }

    private fun detectPageError(html: String) {
        if (FaParse.isChallenge(html)) {
            throw ApiException("fa_challenge", "FurAffinity 验证已过期，请重新点『网页验证』")
        }
        val doc = Jsoup.parse(html)
        val msg = FaParse.systemMessage(doc)
        if (msg != null) throw ApiException("fa_system", msg)
    }

    /**
     * 小说正文提取链（2026-12 重新调查，见 docs/site-research/furaffinity-direct.md §14）：
     *
     * FA 的文字投稿正文不在 `/view/{id}/` 的 HTML 里直接渲染（游客页 `#c-submissionContent` 是空的），
     * 站点用 **document_viewer** 壳页渲染文档：`/route/document_viewer?upload_id=<id>`，
     * 壳页 JS 再 `fetch('//d.furaffinity.net/art/<user>/stories/<upload_id>/xxx.<ext>')`
     * 用 mammoth(DOCX) / RTFJS(RTF) / PDF.js(PDF) 渲染，纯 txt 也走同一套入口。
     * 因此正文来源按优先级：
     *  1) 页面内联文本（登录态/部分投稿直接渲染在 #c-submissionContent）；
     *  2) 页面里的正文 iframe(document_viewer) → 壳页 → 真实文档 URL → 按扩展名解析；
     *  3) 下载按钮/Document 链接 → 按扩展名解析（txt/docx/rtf/pdf，PDF 走内置极简抽取）；
     *  4) 由 data-fullview-src / 缩略图时间戳推出的 upload_id 直接请求 document_viewer；
     *  5) 简介文本兜底（调用方 readableNovelContent）。
     * 全链路每步失败都不抛（除协程取消），最终返回 "" 交给调用方兜底。
     */
    private suspend fun fetchStoryText(ps: FaParse.ParsedSubmission, auth: SiteAuth?): String {
        ps.inlineStoryText?.takeIf { it.isNotBlank() }?.let { return it }
        ps.viewerIframeUrl?.let { iframe ->
            runCatching { fetchViewerDocumentText(iframe, auth) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { return it }
        }
        ps.documentUrl?.let { docUrl ->
            runCatching { documentText(docUrl, auth) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { return it }
        }
        ps.uploadId?.let { id ->
            runCatching { fetchViewerDocumentText(FaParse.documentViewerUrl(BASE, id), auth) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return ""
    }

    /** document_viewer 壳页 → 真实文档 URL → 文档正文。 */
    private suspend fun fetchViewerDocumentText(viewerUrl: String, auth: SiteAuth?): String? {
        val headers = headersFor(auth) + mapOf("Accept" to "text/html,application/xhtml+xml,*/*")
        Http.throttle(HOST, 1200)
        val shell = Http.text(viewerUrl, headers, cookie = if (hasAuth(auth)) auth?.cookie else null)
        if (FaParse.isChallenge(shell)) throw challengeError(auth)
        val docUrl = FaParse.documentUrlFromViewer(shell) ?: return null
        return documentText(docUrl, auth).takeIf { it.isNotBlank() }
    }

    /** 按扩展名解析 FA 文档（txt/md/html/rtf/docx/pdf；未知类型按字节魔数嗅探）。 */
    private suspend fun documentText(docUrl: String, auth: SiteAuth?): String {
        val url = docUrl.trim()
        val ext = url.substringBefore('?').substringAfterLast('.', "").lowercase()
        val text: String = when (ext) {
            "txt", "text", "md", "markdown" -> {
                val raw = fetchText(url, auth)
                if (raw.contains('<') && raw.contains('>')) FaParse.htmlToText(raw) else raw
            }
            "html", "htm" -> FaParse.htmlToText(fetchText(url, auth))
            "rtf" -> FaParse.rtfToText(fetchText(url, auth))
            "docx" -> FaParse.docxText(fetchBytesRetry(url, auth))
            "pdf" -> FaParse.pdfText(fetchBytesRetry(url, auth))
            else -> {
                val bytes = fetchBytesRetry(url, auth)
                when {
                    FaParse.looksPdf(bytes) -> FaParse.pdfText(bytes)
                    FaParse.looksDocx(bytes) -> FaParse.docxText(bytes)
                    else -> bytes.toString(Charsets.UTF_8)
                }
            }
        }
        return FaParse.normalizeNovelText(text)
    }

    private suspend fun fetchBytesRetry(url: String, auth: SiteAuth?): ByteArray = try {
        fetchBytes(url, auth)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        delay(900)
        fetchBytes(url, auth)
    }

    private fun range(period: Period): String = when (period) {
        Period.DAY -> "1day"
        Period.WEEK -> "7days"
        Period.MONTH -> "30days"
        Period.ALL -> "all"
    }

    private fun enc(s: String): String = Http.enc(s)

    /** 收藏流用户名缓存：cookie → username（FA 限速 1200ms，避免每次翻页都请求 /controls/）。 */
    @Volatile
    private var cachedUsername: Pair<String, String>? = null

    companion object {
        private const val BASE = "https://www.furaffinity.net"
        private const val HOST = "www.furaffinity.net"
        private const val PAGE_SIZE = 72
        private const val LIST_TTL = 180_000L
        private const val DETAIL_TTL = 300_000L
        private const val USER_TTL = 300_000L
        private const val MAX_FOLLOW_PAGES = 5

        /** 未登录时使用的浏览器 UA（实测手机网络直接访问 FA 页面 200）。 */
        private const val ANON_UA =
            "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        /** Browse → Readable Art → Story 分类对应的 cat 参数（实测：13=Story 14=Poetry 15=Prose）。 */
        internal const val CAT_STORY = 13

        /**
         * HOT/TOP 无标签时的默认搜索词：FA 站点没有全站热门列表，空 q 会被替换成最新上传。
         * 用覆盖面最广的关键词（FA 投稿普遍带 digital art / traditional art 标签）触发 popularity 排序。
         */
        internal const val HOT_DEFAULT_QUERY = "art"

        private val RATINGS_ALL = setOf("general", "mature", "adult")
        private val RATINGS_SAFE = setOf("general")

        /** 仅测试/调试用：静态页面解析器。 */
        internal fun parser(): Class<*> = FaParse::class.java
    }
}

// ====================================================================== 解析器
//
// 独立为 internal object 便于 fixtures 单测；所有选择器对照 Ceylo/FurAffinityApp 的
// SwiftSoup 查询（docs/site-research/ceylo/）。

internal object FaParse {
    internal data class ParsedUser(
        val username: String,
        val displayName: String,
        val avatar: String?,
        val bio: String,
        val stats: Map<String, String>,
        val isFollowing: Boolean?,
        /** /watch/{user}/ 或 /unwatch/{user}/ 带 key 的绝对 URL；不可用时 null */
        val watchUrl: String? = null,
        /**
         * /block/{user}/?key=… 或 /unblock/{user}/?key=… 的绝对 URL（网页用户页上的「Block/Unblock」）。
         * 2025-12 fixture 里是 `#jsBlockUnblockButton`；2026 版该按钮由
         * `/themes/beta/js/widgets/user-nav-block-watch.js` 在浏览器里注入，静态 HTML 可能没有 →
         * 拿不到就返回 null（前端隐藏拉黑按钮，不硬编 URL）。
         */
        val blockUrl: String? = null,
        /** true=已拉黑（按钮是 /unblock/ 或 -Block/Unblock）；false=未拉黑；null=未知 */
        val isBlocked: Boolean? = null,
    )

    internal class ParsedSubmission(
        val item: Item,
        val descriptionHtml: String?,
        val descriptionText: String?,
        val images: List<ImageRef>,
        val sources: List<String>,
        val comments: List<Comment>,
        val isStory: Boolean,
        val storyInlineHtml: String?,
        val documentUrl: String?,
        val previewImage: String?,
        val tags: List<String>,
        val title: String?,
        val authorName: String?,
        val authorDisplay: String?,
        val createdAt: Long?,
        val cover: String?,
        /** 详情页收藏按钮 href（/fav/{id}/?key=... 的绝对 URL），未登录/无按钮时 null */
        val favButtonUrl: String? = null,
        /** true=已收藏（按钮文本 -Fav），false=未收藏（+Fav），null=未知 */
        val isFaved: Boolean? = null,
        val authorAvatar: String? = null,
        val category: String? = null,
        val theme: String? = null,
        /** 页面是否存在 #c-submissionContent 容器（文字作品页才有；即使内容为空也视为文字类信号） */
        val hasStoryContainer: Boolean = false,
        /** 页面内联正文（登录态/部分投稿直接渲染在 #c-submissionContent）；为空表示需走文档 */
        val inlineStoryText: String? = null,
        /** 正文 iframe：`/route/document_viewer?upload_id=...`（FA 用它在页面里渲染 txt/docx/rtf/pdf） */
        val viewerIframeUrl: String? = null,
        /** 文档 upload id（从 data-fullview-src / 下载链接路径里取），可用于 document_viewer 兜底 */
        val uploadId: String? = null,
    ) {
        fun author(): Author? = authorName?.let {
            Author(
                name = it,
                id = it,
                url = "https://www.furaffinity.net/user/$it/",
                avatar = authorAvatar?.let { a -> img("furaffinity", a) },
            )
        }

        fun toPostDetail(id: String): PostDetail = PostDetail(
            item = item.copy(
                id = id,
                url = "https://www.furaffinity.net/view/$id/",
                author = item.author?.copy(avatar = authorAvatar?.let { a -> img("furaffinity", a) }),
            ),
            descriptionHtml = descriptionHtml,
            descriptionText = descriptionText,
            images = images,
            sources = sources,
            comments = comments,
        )
    }

    // ---------------------------------------------------------------- 通用

    private val TS_IN_URL = Regex("""@\d+-(\d{9,11})""")

    /** FA BBCode 的「用户图标」链接：<a class="iconusername" href="/user/x"><img title="X"></a>。 */
    private val ICON_USER_LINK = Regex("""(?is)<a\b[^>]*class\s*=\s*["'][^"']*\biconusername\b[^"']*["'][^>]*>.*?</a>""")

    fun absUrl(raw: String?): String? {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty()) return null
        return when {
            v.startsWith("//") -> "https:$v"
            v.startsWith("/") -> "https://www.furaffinity.net$v"
            else -> v
        }
    }

    fun isChallenge(html: String): Boolean {
        if (html.isBlank()) return false
        return html.contains("Just a moment") ||
            html.contains("challenge-platform") ||
            html.contains("_cf_chl_opt") ||
            html.contains("cf-chl")
    }

    /** 系统消息/错误页（用户被禁用、用户不存在等）。 */
    fun systemMessage(doc: Document): String? {
        val notice = doc.selectFirst("section.notice-message")
        if (notice != null) {
            val title = notice.selectFirst("h2")?.text().orEmpty()
            if (title.contains("System Message")) {
                notice.select("a.button").remove()
                val text = notice.text().replace("System Message", "").trim()
                if (text.isNotBlank()) return text
            }
        }
        val header = doc.selectFirst("section > div.section-header")
        val headerText = header?.text().orEmpty()
        if (headerText.contains("System Error")) {
            val body = doc.selectFirst("section > div.section-body")?.text().orEmpty()
            val msg = body.ifBlank { "FurAffinity 系统错误" }
            return msg.replace(Regex("\\s+"), " ").trim()
        }
        return null
    }

    fun loggedInUser(doc: Document): String? = doc
        .selectFirst("div.mobile-navigation div.nav-ac-container article.nav-ac-content div.mobile-nav-content-container div.aligncenter h2 a")
        ?.attr("href")
        ?.let { usernameFromUserHref(it) }

    fun usernameFromUserHref(href: String?): String? {
        val h = href.orEmpty()
        val i = h.indexOf("/user/")
        if (i < 0) return null
        return h.substring(i + 6).trim('/').substringBefore('/').substringBefore('?').ifBlank { null }
    }

    fun htmlToText(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var s = html
        s = Regex("(?is)<(script|style)[^>]*>.*?</\\1>").replace(s, " ")
        s = Regex("(?i)<br\\s*/?>").replace(s, "\n")
        s = Regex("(?i)</(p|div|section|li|tr|h[1-6]|blockquote)>").replace(s, "\n\n")
        s = Regex("(?s)<[^>]+>").replace(s, "")
        s = Parser.unescapeEntities(s, false)
        s = s.replace('\u00a0', ' ')
        s = s.lines().joinToString("\n") { it.trim() }
        s = Regex("\n{3,}").replace(s, "\n\n")
        return s.trim()
    }

    fun rtfToText(raw: String): String {
        if (raw.isBlank()) return ""
        var s = raw.replace("\\par", "\n\n").replace("\\line", "\n")
        s = Regex("\\\\'[0-9a-fA-F]{2}").replace(s, " ")
        s = Regex("\\\\[a-zA-Z]+-?\\d* ?").replace(s, " ")
        s = s.replace("{", "").replace("}", "")
        s = s.replace(Regex("[ \\t]{2,}"), " ")
        s = s.lines().joinToString("\n") { it.trim() }
        s = Regex("\n{3,}").replace(s, "\n\n")
        return s.trim()
    }

    fun docxText(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val xml = zis.readBytes().toString(Charsets.UTF_8)
                    sb.append(xmlToPlain(xml))
                }
                entry = zis.nextEntry ?: break
            }
        }
        val text = sb.toString().trim()
        // 与 PDF 一样的质量校验：DOCX 解析出字形码/乱码时判失败（调用方回退简介）
        return if (looksGarbled(text)) "" else text
    }

    private fun xmlToPlain(xml: String): String {
        var s = Regex("(?i)</w:p>").replace(xml, "\n\n")
        s = Regex("(?i)<w:br\\s*/?>").replace(s, "\n")
        s = Regex("(?i)</w:tc>").replace(s, "\t")
        s = Regex("(?s)<[^>]+>").replace(s, "")
        s = Parser.unescapeEntities(s, false)
        s = s.lines().joinToString("\n") { it.trim() }
        s = Regex("\n{3,}").replace(s, "\n\n")
        return s.trim()
    }

    // ---------------------------------------------------------------- PDF（文本抽取 + 质量校验）
    //
    // FA 的文字作品允许上传 PDF，站点 document_viewer 用 PDF.js 渲染（服务端没有 HTML 版）。
    // 真机 MHT 存档 A（view/67300009 Baby Carrots 21）/ B（view/67295751 Blitzen's Bed）：
    // 两篇 Download 都是 .pdf，页面 #c-submissionContent 里是 `<iframe class="c-pdfViewer">`；
    // document_viewer 壳页把真实 PDF 地址放在 `<div id="file-url" data-file-url="//d.furaffinity.net/...pdf?v=...">`。
    // 这两篇 PDF 的字体是 **Type0 / Identity-H（双字节 CID）** + ToUnicode CMap：
    // 旧实现按「1 字节 code」解 ToUnicode → 映射全落空 → 退化成 latin1 字形码，
    // 阅读器里就是「21 TAAC D AAAFAAC D ...」字母汤（真机 bug 根因）。
    // 现在按 ToUnicode 的 codespacerange 判断 code 字节数（1/2 字节），字面量字符串也按双字节解；
    // 最后用 looksGarbled() 质量校验，垃圾结果返回 "" 让调用方回退，避免把字母汤塞进阅读器。

    fun looksPdf(bytes: ByteArray): Boolean =
        bytes.size >= 5 && String(bytes, 0, 5, Charsets.ISO_8859_1) == "%PDF-"

    fun looksDocx(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
            bytes[2] == 3.toByte() && bytes[3] == 4.toByte()

    /**
     * 抽取文本质量校验（PDF/DOCX 共用）：
     *  - 大量「单个大写字母 + 空格」token（字形码特征，如 "T A A C D A A A"）；
     *  - 字母里元音占比过低（<22%）；
     *  - 长文本几乎没有空格且命中不到常见英文词（二进制被当文本）。
     * 命中任意一条→判为失败（调用方回退简介/给明确提示），而不是把垃圾塞进阅读器。
     */
    fun looksGarbled(text: String?): Boolean {
        val t = text?.trim().orEmpty()
        if (t.length < 200) return false
        val tokens = t.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size >= 40) {
            val singleCaps = tokens.count { it.length == 1 && it[0].isUpperCase() }
            if (singleCaps.toDouble() / tokens.size > 0.35) return true
        }
        // 用户真机截图那种字形码：大量独立的 "D"/"A" 等大写单字母 token
        if (tokens.size >= 30) {
            val dTokens = tokens.count { it.equals("D", ignoreCase = true) }
            if (dTokens.toDouble() / tokens.size > 0.12) return true
        }
        val letters = t.count { it.isLetter() }
        if (letters < 120) return false
        val vowels = t.count { it.lowercaseChar() in "aeiouy" }
        if (vowels.toDouble() / letters < 0.22) return true
        val lower = " " + t.lowercase() + " "
        val common = listOf(
            " the ", " and ", " to ", " of ", " a ", " in ", " is ", " that ", " it ",
            " he ", " she ", " you ", " was ", " for ", " his ", " her ", " they ", " on ",
        )
        val hits = common.count { lower.contains(it) }
        // 字形码特征：几乎没有常见英文词，且大写字母比例异常高（正常英文 ~5-15%）
        val upper = t.count { it.isUpperCase() }
        if (hits < 2 && upper.toDouble() / letters > 0.5) return true
        if (hits < 2 && t.length > 800) {
            val spaces = t.count { it == ' ' }
            if (spaces.toDouble() / t.length < 0.10) return true
        }
        return false
    }

    fun pdfText(bytes: ByteArray): String = try {
        if (!looksPdf(bytes) || bytes.size < 64) {
            ""
        } else {
            val raw = bytes.toString(Charsets.ISO_8859_1)
            val objects = LinkedHashMap<Int, String>()
            for (m in Regex("(\\d+)\\s+\\d+\\s+obj\\b(.*?)endobj", RegexOption.DOT_MATCHES_ALL).findAll(raw)) {
                m.groupValues[1].toIntOrNull()?.let { objects[it] = m.groupValues[2] }
            }
            val streams = LinkedHashMap<Int, String>()
            for ((id, body) in objects) {
                val sm = Regex("stream\\r?\\n(.*?)\\r?\\n?endstream", RegexOption.DOT_MATCHES_ALL).find(body) ?: continue
                val dict = body.substringBefore("stream")
                val data = sm.groupValues[1].toByteArray(Charsets.ISO_8859_1)
                val decoded = if (dict.contains("/FlateDecode")) inflate(data) else data
                if (decoded != null) streams[id] = decoded.toString(Charsets.ISO_8859_1)
            }
            if (streams.isEmpty()) {
                ""
            } else {
                val cmaps = HashMap<Int, PdfCMap>()
                for ((id, text) in streams) {
                    if (text.contains("beginbfchar") || text.contains("beginbfrange")) {
                        parseCMap(text)?.let { cmaps[id] = it }
                    }
                }
                val fontCmaps = HashMap<Int, PdfCMap>()
                for ((fontObjId, body) in objects) {
                    val tuId = Regex("/ToUnicode\\s+(\\d+)\\s+0\\s+R").find(body)
                        ?.groupValues?.get(1)?.toIntOrNull() ?: continue
                    cmaps[tuId]?.let { fontCmaps[fontObjId] = it }
                }
                val fontToCmap = HashMap<String, PdfCMap>()
                for ((_, body) in objects) {
                    val dicts = ArrayList<String>(2)
                    Regex("/Font\\s+(\\d+)\\s+0\\s+R").find(body)
                        ?.groupValues?.get(1)?.toIntOrNull()?.let { refId ->
                            objects[refId]?.let { dicts.add(it) }
                        }
                    Regex("/Font\\s*<<(.*?)>>", RegexOption.DOT_MATCHES_ALL).find(body)
                        ?.groupValues?.get(1)?.let { dicts.add(it) }
                    for (dict in dicts) {
                        for (ref in Regex("/([A-Za-z0-9#_.-]+)\\s+(\\d+)\\s+0\\s+R").findAll(dict)) {
                            val cmap = fontCmaps[ref.groupValues[2].toIntOrNull() ?: continue] ?: continue
                            fontToCmap[ref.groupValues[1]] = cmap
                        }
                    }
                }
                if (fontToCmap.isEmpty()) {
                    ""
                } else {
                    val sb = StringBuilder()
                    for ((_, content) in streams) {
                        if (!content.contains("BT")) continue
                        val page = pdfStreamText(content, fontToCmap)
                        if (page.isNotBlank()) {
                            if (sb.isNotEmpty()) sb.append("\n\n")
                            sb.append(page)
                        }
                    }
                    val result = normalizeNovelText(sb.toString())
                    if (looksGarbled(result)) "" else result
                }
            }
        }
    } catch (_: Exception) {
        ""
    }

    /** ToUnicode CMap：code → Unicode，codeBytes 为 1（单字节编码）或 2（Identity-H CID）等。 */
    private data class PdfCMap(val map: Map<Int, String>, val codeBytes: Int)

    private fun inflate(data: ByteArray): ByteArray? = try {
        val inf = java.util.zip.Inflater()
        inf.setInput(data)
        val out = java.io.ByteArrayOutputStream(data.size * 3 + 64)
        val buf = ByteArray(16 * 1024)
        var guard = 0
        while (!inf.finished() && guard++ < 4096) {
            val n = inf.inflate(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        inf.end()
        out.toByteArray()
    } catch (_: Exception) {
        null
    }

    private fun parseCMap(text: String): PdfCMap? {
        val map = HashMap<Int, String>()
        var codeBytes = 0
        val codespace = Regex("begincodespacerange(.*?)endcodespacerange", RegexOption.DOT_MATCHES_ALL)
            .find(text)?.groupValues?.get(1).orEmpty()
        for (m in Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>").findAll(codespace)) {
            val len = m.groupValues[1].length / 2
            if (len in 1..4) codeBytes = maxOf(codeBytes, len)
        }
        for (block in Regex("beginbfchar(.*?)endbfchar", RegexOption.DOT_MATCHES_ALL).findAll(text)) {
            for (m in Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>").findAll(block.groupValues[1])) {
                val src = m.groupValues[1]
                if (codeBytes == 0) codeBytes = (src.length / 2).coerceIn(1, 4)
                val code = src.toIntOrNull(16) ?: continue
                map[code] = hexToUnicode(m.groupValues[2])
            }
        }
        for (block in Regex("beginbfrange(.*?)endbfrange", RegexOption.DOT_MATCHES_ALL).findAll(text)) {
            for (m in Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>")
                .findAll(block.groupValues[1])) {
                val srcLen = m.groupValues[1].length / 2
                if (codeBytes == 0) codeBytes = srcLen.coerceIn(1, 4)
                val lo = m.groupValues[1].toIntOrNull(16) ?: continue
                val hi = m.groupValues[2].toIntOrNull(16) ?: continue
                var dst = m.groupValues[3].toLongOrNull(16) ?: continue
                if (hi < lo || hi - lo > 1024) continue
                for (c in lo..hi) {
                    map[c] = hexToUnicode(String.format("%04X", dst))
                    dst++
                }
            }
        }
        return if (map.isEmpty()) null else PdfCMap(map, if (codeBytes == 0) 1 else codeBytes)
    }

    private fun hexToUnicode(hex: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i + 4 <= hex.length) {
            sb.append((hex.substring(i, i + 4).toIntOrNull(16) ?: 0).toChar())
            i += 4
        }
        return sb.toString()
    }

    private fun decodePdfHex(hex: String, cmap: PdfCMap?): String {
        val clean = hex.filter { !it.isWhitespace() }
        if (clean.isEmpty()) return ""
        val c = cmap
        if (c != null) {
            val step = c.codeBytes * 2
            val sb = StringBuilder()
            var mapped = 0
            var i = 0
            while (i + step <= clean.length) {
                val code = clean.substring(i, i + step).toIntOrNull(16) ?: break
                val s = c.map[code]
                if (s != null) {
                    sb.append(s)
                    mapped++
                } else {
                    sb.append(' ')
                }
                i += step
            }
            if (mapped > 0) return sb.toString()
        }
        val sb = StringBuilder()
        var i = 0
        while (i + 2 <= clean.length) {
            sb.append((clean.substring(i, i + 2).toIntOrNull(16) ?: 0).toChar())
            i += 2
        }
        return sb.toString()
    }

    /** PDF 字面量字符串 `(...)` → 原始字节（处理 \\n \\t \\( \\) \\\\ \\ooo 转义）。 */
    private fun pdfLiteralBytes(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\') {
                out.write(c.code and 0xFF)
                i++
                continue
            }
            i++
            if (i >= s.length) break
            when (val e = s[i]) {
                'n' -> out.write(0x0A)
                'r' -> out.write(0x0D)
                't' -> out.write(0x09)
                'b' -> out.write(0x08)
                'f' -> out.write(0x0C)
                '(' -> out.write(0x28)
                ')' -> out.write(0x29)
                '\\' -> out.write(0x5C)
                in '0'..'7' -> {
                    var oct = 0
                    var k = 0
                    while (k < 3 && i < s.length && s[i] in '0'..'7') {
                        oct = oct * 8 + (s[i] - '0')
                        i++
                        k++
                    }
                    out.write(oct and 0xFF)
                    continue
                }
                else -> out.write(e.code and 0xFF)
            }
            i++
        }
        return out.toByteArray()
    }

    private fun decodePdfLiteral(s: String, cmap: PdfCMap?): String {
        val bytes = pdfLiteralBytes(s)
        if (cmap != null && cmap.codeBytes > 1) {
            val step = cmap.codeBytes
            val sb = StringBuilder()
            var mapped = 0
            var i = 0
            while (i + step <= bytes.size) {
                var code = 0
                for (k in 0 until step) code = (code shl 8) or (bytes[i + k].toInt() and 0xFF)
                val v = cmap.map[code]
                if (v != null) {
                    sb.append(v)
                    mapped++
                } else {
                    sb.append(' ')
                }
                i += step
            }
            if (mapped > 0) return sb.toString()
        }
        return String(bytes, Charsets.ISO_8859_1)
    }

    /** 内容流 → 按基线合并同一行，行距明显变大视为段落。 */
    private fun pdfStreamText(content: String, fonts: Map<String, PdfCMap>): String {
        data class PdfLine(val y: Double, val text: String)
        val lines = ArrayList<PdfLine>()
        val tokenRe = Regex(
            "/([A-Za-z0-9#_.-]+)\\s+[-\\d.]+\\s+Tf" +
                "|(-?[\\d.]+)\\s+(-?[\\d.]+)\\s+(?:Td|TD)\\b" +
                "|<([0-9A-Fa-f\\s]+)>" +
                "|\\(((?:[^()\\\\]|\\\\.)*)\\)",
        )
        for (block in Regex("\\bBT\\b(.*?)\\bET\\b", RegexOption.DOT_MATCHES_ALL).findAll(content)) {
            val body = block.groupValues[1]
            var cmap: PdfCMap? = null
            var y = 0.0
            var lastY = 0.0
            val cur = StringBuilder()
            fun flush() {
                val t = cur.toString().trim()
                if (t.isNotEmpty()) lines.add(PdfLine(lastY, t))
                cur.setLength(0)
            }
            for (m in tokenRe.findAll(body)) {
                val font = m.groupValues[1]
                if (font.isNotEmpty()) {
                    cmap = fonts[font]
                    continue
                }
                if (m.groupValues[2].isNotEmpty()) {
                    val newY = m.groupValues[3].toDoubleOrNull() ?: y
                    if (newY != y) {
                        flush()
                        y = newY
                        lastY = newY
                    }
                    continue
                }
                val hex = m.groupValues[4]
                if (hex.isNotEmpty()) {
                    cur.append(decodePdfHex(hex, cmap))
                    lastY = y
                    continue
                }
                cur.append(decodePdfLiteral(m.groupValues[5], cmap))
                lastY = y
            }
            flush()
        }
        if (lines.isEmpty()) return ""
        val gaps = lines.zipWithNext().map { (a, b) -> kotlin.math.abs(a.y - b.y) }.filter { it > 0.1 }.sorted()
        val normalGap = if (gaps.isEmpty()) 0.0 else gaps[gaps.size / 2]
        val sb = StringBuilder()
        var prevY: Double? = null
        for (line in lines) {
            val p = prevY
            if (p == null) {
                sb.append(line.text)
            } else {
                val dy = kotlin.math.abs(line.y - p)
                when {
                    dy < 1.2 -> sb.append(' ').append(line.text)
                    normalGap > 0 && dy > normalGap * 1.6 -> sb.append("\n\n").append(line.text)
                    else -> sb.append(' ').append(line.text)
                }
            }
            prevY = line.y
        }
        return sb.toString()
    }

    /**
     * FA 的标签有两处来源：
     *  - 列表缩略图 `img[data-tags]`：空格分隔的「元标签 + 真实标签」串，元标签形如
     *    `u_<user>`（作者）、`c_story`（分类）、`t_fantasy`（主题）、`s_<species>`（物种）、`a_*`（其他元数据）；
     *  - 详情页 `div.submission-tags`：每个 `span.tags` 里 `<a class="tag-block" data-tag-name="digital">`
     *    （新版真实标签文本在旁边的 `<a href="/search/@keywords digital">digital</a>`）。
     * 用户真机截图曾显示只拿到 u_/c_/t_/s_ 元标签 → 统一走 [normalizeTags] 过滤。
     */
    private val META_TAG_PREFIX = Regex("^(?:u|c|t|s|a)_", RegexOption.IGNORE_CASE)

    fun isMetaTag(raw: String?): Boolean {
        val t = raw?.trim().orEmpty()
        return t.isEmpty() || META_TAG_PREFIX.containsMatchIn(t)
    }

    /** 标签规范化：可按空格/逗号分隔的多词串，实体解码、过滤元标签、保序去重、最多 40 个。 */
    fun normalizeTags(raws: List<String?>): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in raws) {
            val v = raw?.trim().orEmpty()
            if (v.isEmpty()) continue
            for (token in v.split(Regex("[\\s,]+"))) {
                val t = Parser.unescapeEntities(token, false).trim().replace('\u00a0', ' ')
                if (t.isEmpty() || isMetaTag(t)) continue
                if (t.length > 80) continue
                out.add(t)
                if (out.size >= 40) return out.toList()
            }
        }
        return out.toList()
    }

    fun tagsFromDataTags(dataTags: String?): List<String> = normalizeTags(listOf(dataTags))

    /** 详情页标签：优先 data-tag-name，再可见链接文本；容器缺失时回退页面上的 data-tags。 */
    fun parseSubmissionTags(main: Element): List<String> {
        val raws = mutableListOf<String?>()
        val containers = main.select("div.submission-tags span.tags")
        for (node in containers) {
            node.selectFirst("span.tag-block")?.attr("data-tag-name")?.let { raws.add(it) }
            node.selectFirst("a.tag-block")?.attr("data-tag-name")?.let { raws.add(it) }
            node.selectFirst("span.tag-invalid")?.text()?.let { raws.add(it) }
            // 2026 beta 真实标签：<span class="tags"><span><a data-tag-name=...></a><a href="/search/@keywords x">x</a></span></span>
            node.select("a[href*=/search/]").map { it.text() }.forEach { raws.add(it) }
            node.select("a.tag").map { it.text() }.forEach { raws.add(it) }
        }
        // 备用容器（部分投稿把 tags 渲染在别处）
        if (containers.isEmpty()) {
            main.select("div.submission-tags a[data-tag-name]").map { it.attr("data-tag-name") }.forEach { raws.add(it) }
            main.select("div.submission-tags a").map { it.text() }.forEach { raws.add(it) }
        }
        val tags = normalizeTags(raws)
        if (tags.isNotEmpty()) return tags
        // 最后回退：页面上的 data-tags（含元标签，normalizeTags 会滤掉）
        val dataTags = mutableListOf<String?>()
        for (el in main.select("#submissionImg, #c-submissionContent, #submissionContent, .blocked-content")) {
            dataTags.add(el.attr("data-tags"))
        }
        return normalizeTags(dataTags)
    }

    /** 列表/详情通用的正文内联文本（登录态下 FA 会把文字作品渲染进 #c-submissionContent）。 */
    fun inlineStoryText(main: Element): String? {
        val selectors = listOf(
            "div#c-submissionContent",
            "div#submissionContent",
            "#c-submissionContent",
            "#submissionContent",
            "div.submission-writing",
            "div.submission-area.submission-writing",
            "div[id*=submissionContent]",
        )
        for (sel in selectors) {
            val node = main.selectFirst(sel) ?: continue
            // 内联 iframe 是 document_viewer 壳（正文在 iframe 里），交给 viewer 流程
            if (node.selectFirst("iframe") != null) continue
            val clone = node.clone()
            clone.select("script, noscript, style, iframe").remove()
            val html = clone.html()
            val text = if (html.contains('<')) htmlToText(html) else clone.text()
            if (text.isNotBlank()) return normalizeNovelText(text)
        }
        return null
    }

    /** 正文 iframe（FA 用 `/route/document_viewer?upload_id=...` 渲染 txt/docx/rtf/pdf）。 */
    fun viewerIframeUrl(doc: Element): String? {
        val selectors = listOf(
            "#c-submissionContent iframe[src]",
            "#submissionContent iframe[src]",
            "div.submission-writing iframe[src]",
            "iframe[src*=document_viewer]",
        )
        for (sel in selectors) {
            val src = doc.selectFirst(sel)?.attr("src")?.trim().orEmpty()
            if (src.isEmpty()) continue
            // MHT 存档里 iframe src 会被替换成 cid:...（本地资源），真实页面是 /route/document_viewer?...
            if (src.startsWith("cid:", ignoreCase = true)) continue
            val abs = absUrl(src) ?: continue
            if (abs.startsWith("http://") || abs.startsWith("https://")) return abs
        }
        return null
    }

    /** 从 d.furaffinity.net 的 art/download URL 里取 upload id（/stories/<id>/ 段）。 */
    fun uploadIdFromUrl(url: String?): String? {
        val u = url?.trim().orEmpty()
        if (u.isEmpty()) return null
        Regex("/stories/(\\d{4,})/").find(u)?.groupValues?.get(1)?.let { return it }
        Regex("/stories/(\\d{4,})(?:[./])").find(u)?.groupValues?.get(1)?.let { return it }
        // 缩略图 t.furaffinity.net/<sid>@600-<upload_id>.jpg（文字作品的 @ 后数字即 upload id）
        Regex("@\\d+-(\\d{7,12})\\.").find(u)?.groupValues?.get(1)?.let { return it }
        return null
    }

    fun documentViewerUrl(base: String, uploadId: String): String =
        "$base/route/document_viewer?upload_id=${Http.enc(uploadId)}"

    /** document_viewer 壳页里用 fetch('//d.furaffinity.net/art/...') 拉真实文档，把该 URL 抽出来。 */
    fun documentUrlFromViewer(html: String): String? {
        if (html.isBlank()) return null
        val patterns = listOf(
            // PDF.js viewer 壳页：<div id="file-url" data-file-url="//d.furaffinity.net/art/.../x.pdf?v=...">
            Regex("data-file-url=\"([^\"]+)\"", RegexOption.IGNORE_CASE),
            Regex("fetch\\(\\s*['\"]([^'\"]*d\\.furaffinity\\.net/[^'\"]*)['\"]"),
            Regex("['\"](//d\\.furaffinity\\.net/[^'\"]+)['\"]", RegexOption.IGNORE_CASE),
            Regex("(https?://d\\.furaffinity\\.net/[^\"'\\)\\s]+)", RegexOption.IGNORE_CASE),
        )
        for (re in patterns) {
            re.find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return absUrl(it) }
        }
        return null
    }

    /** 详情页的下载/文档链接：文本以 Download 开头，或 href 含 /download/，或指向 txt/docx/rtf/pdf。 */
    fun parseDocumentUrl(main: Element): String? {
        val anchors = (main.select("div#submission-options a.button") +
            main.select("a[href*=/download/]") +
            main.select("a[href*=.txt], a[href*=.docx], a[href*=.rtf], a[href*=.pdf]"))
            .filter { it.attr("href").isNotBlank() }
        if (anchors.isEmpty()) return null
        val preferred = anchors.firstOrNull { it.text().trim().startsWith("Download", ignoreCase = true) }
            ?: anchors.firstOrNull { it.attr("href").contains("/download/", ignoreCase = true) }
            ?: anchors.firstOrNull { Regex("\\.(?:txt|docx?|rtf|pdf|md)(?:\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(it.attr("href")) }
            ?: return null
        return absUrl(preferred.attr("href"))?.takeIf { it.isNotBlank() }
    }

    /** 正文分段规范化：CRLF → LF、去 nbsp、行尾空白、连续空行压成两行。 */
    fun normalizeNovelText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var t = raw.replace("\r\n", "\n").replace('\r', '\n').replace('\u00a0', ' ')
        t = t.lines().joinToString("\n") { it.trimEnd() }
        t = t.trim()
        t = Regex("\\n{3,}").replace(t, "\n\n")
        return t
    }

    private fun createdAtFromThumb(url: String?): Long? {
        val ts = url?.let { TS_IN_URL.find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: return null
        return if (ts in 1..9_999_999_999L) ts * 1000 else ts
    }

    fun figureRating(fig: Element): String? {
        val token = fig.classNames().firstOrNull { it.startsWith("r-") } ?: return null
        return normRating(token.removePrefix("r-"))
    }

    private fun figureKind(fig: Element): String {
        val cls = fig.classNames()
        return when {
            cls.any { it == "t-text" || it == "t-story" || it == "t-writing" } -> "story"
            cls.any { it == "t-audio" || it == "t-music" } -> "music"
            cls.any { it == "t-flash" || it == "t-video" || it == "t-movie" } -> "video"
            else -> "image"
        }
    }

    // ---------------------------------------------------------------- 列表

    fun parseFigure(fig: Element, site: String): Item? {
        val sid = fig.id().removePrefix("sid-").toIntOrNull() ?: return null
        val imgEl = fig.selectFirst("figure b u a img")
            ?: fig.selectFirst("b u a img")
            ?: fig.selectFirst("figcaption p a img")
            ?: return null
        val thumb = absUrl(imgEl.attr("src"))
        val w = imgEl.attr("data-width").toFloatOrNull()?.toInt()
        val h = imgEl.attr("data-height").toFloatOrNull()?.toInt()
        val captionLinks = fig.select("figcaption p a")
        val title = captionLinks.getOrNull(0)?.text()?.trim()?.ifBlank { null }
        // 作者：figcaption 第二个链接（2025/2026 版）；收藏页 figure 还带 data-user="u-name"，
        // browse/search figure 的 class 里有 u-<name> → 都作为兜底（个别改版情况仍能拿到作者）。
        val authorFromLinks = captionLinks.getOrNull(1)
        val authorName = usernameFromUserHref(authorFromLinks?.attr("href"))
            ?: authorFromLinks?.text()?.trim()?.ifBlank { null }
            ?: figureAuthorFromClasses(fig)
        if (title == null && authorName == null) return null
        val display = authorFromLinks?.text()?.trim()?.ifBlank { null }
            ?: captionLinks.getOrNull(1)?.text()?.trim()?.ifBlank { null }
        val rating = figureRating(fig)
        val tags = tagsFromDataTags(imgEl.attr("data-tags"))
        val kind = figureKind(fig)
        return Item(
            site = site,
            id = sid.toString(),
            url = "https://www.furaffinity.net/view/$sid/",
            title = title,
            author = authorName?.let {
                Author(
                    name = display ?: it,
                    id = it,
                    url = "https://www.furaffinity.net/user/$it/",
                    // FA 头像有固定 CDN 规则（a.furaffinity.net/{user}.gif）：列表页本身没有头像节点，
                    // 用规则兜底，前端 AvatarFallback 才能在列表里显示画师头像。
                    avatar = cdnAvatar(it)?.let { a -> img(site, a) },
                )
            },
            thumbnail = img(site, thumb),
            preview = img(site, thumb),
            width = w,
            height = h,
            rating = rating,
            tags = tags,
            viewCount = null,
            createdAt = createdAtFromThumb(thumb),
            kind = kind,
        )
    }

    /** 列表 figure 里的作者兜底：data-user="u-name" / class 里的 u-name token。 */
    fun figureAuthorFromClasses(fig: Element): String? {
        fig.attr("data-user").trim()
            .removePrefix("u-").removePrefix("u_").ifBlank { null }
            ?.takeIf { it.length in 1..40 }?.let { return it }
        for (c in fig.classNames()) {
            if (!c.startsWith("u-") && !c.startsWith("u_")) continue
            val v = c.substring(2).replace('-', '_')
            if (v.isNotBlank() && v.length <= 40) return v
        }
        return null
    }

    fun parseSearchFigures(doc: Document, site: String): List<Item> =
        doc.select("section#gallery-search-results figure").mapNotNull { parseFigure(it, site) }

    fun parseMessageFigures(doc: Document, site: String): List<Item> {
        val selectors = listOf(
            "div#messagecenter-submissions section figure",
            "div#messages-comments-submission div#messagecenter-submissions section figure",
            "div#messagecenter-submissions figure",
        )
        for (sel in selectors) {
            val items = doc.select(sel).mapNotNull { parseFigure(it, site) }
            if (items.isNotEmpty()) return items
        }
        return emptyList()
    }

    fun parseGalleryFigures(doc: Document, site: String): List<Item> =
        doc.select("section.gallery-section div.section-body section figure").mapNotNull { parseFigure(it, site) }

    /** 站点收藏页（/favorites/{user}/）：容器是 section#gallery-favorites，加多级回退。 */
    fun parseFavoritesFigures(doc: Document, site: String): List<Item> {
        val selectors = listOf(
            "section#gallery-favorites figure",
            "section#gallery-favorites figure[id^=sid-]",
            "section.gallery-section figure[id^=sid-]",
            "figure[id^=sid-]",
        )
        for (sel in selectors) {
            val items = doc.select(sel).mapNotNull { parseFigure(it, site) }
            if (items.isNotEmpty()) return items
        }
        return emptyList()
    }

    /**
     * 浏览页（/browse/）：容器是 section#gallery-browse（2026-12 实测），条目结构与搜索页一致。
     * HOT/NEW 的 NEW 与小说列表都走这里。
     */
    fun parseBrowseFigures(doc: Document, site: String): List<Item> {
        val selectors = listOf(
            "section#gallery-browse figure",
            "section.gallery-section section figure[id^=sid-]",
            "section.gallery-section figure[id^=sid-]",
        )
        for (sel in selectors) {
            val items = doc.select(sel).mapNotNull { parseFigure(it, site) }
            if (items.isNotEmpty()) return items
        }
        return emptyList()
    }

    /**
     * 浏览页是否有下一页：browse 的翻页是 GET 表单里的 `<input type="hidden" name="page" value="N">`。
     * 实测第 1 页 Next=2、第 2 页 Next=3；请求越界时站点会把页面钳到最后一页（Next 不再大于当前页）。
     */
    fun browseHasNext(doc: Document, currentPage: Int): Boolean {
        for (form in doc.select("form")) {
            val hasNextButton = form.select("button").any { it.text().trim().startsWith("Next") }
            if (!hasNextButton) continue
            val target = form.select("input[name=page]").firstOrNull()
                ?.attr("value")?.toIntOrNull()
                ?: continue
            if (target > currentPage) return true
        }
        // 兜底：没有表单但页面满 72 条（站点改版时不至于提前截断）
        return false
    }

    /** 收藏页游标：`<form action="/favorites/{user}/{fav_id}/next">`，没有 Next 即到末尾。 */
    fun favoritesNextUrl(doc: Document, currentUrl: String): String? {
        for (form in doc.select("form")) {
            val hasNext = form.select("button").any { it.text().trim().startsWith("Next") }
            if (!hasNext) continue
            val action = form.attr("action").trim()
            if (action.isBlank()) continue
            val resolved = absUrl(action) ?: continue
            return resolved
        }
        // 部分版本收藏页可能用链接翻页
        for (a in doc.select("a")) {
            if (!a.text().trim().startsWith("Next")) continue
            val href = a.attr("href").trim()
            if (href.isBlank()) continue
            val resolved = absUrl(href) ?: continue
            return resolved
        }
        return null
    }

    fun favoritesUrl(base: String, username: String): String =
        "$base/favorites/${Http.enc(username.trim().trimStart('~', '!'))}/"

    /**
     * 浏览页 URL（2026-12 实测参数名：cat / atype / species / rating_general|mature|adult / perpage）。
     * cat: 13=Story 14=Poetry（小说列表用 13），null=全部（NEW 用）。
     */
    fun browseUrl(
        base: String,
        cat: Int?,
        ratings: Set<String>,
        page: Int,
        perPage: Int = 72,
    ): String {
        val sb = StringBuilder(base).append("/browse/?")
        if (cat != null) sb.append("cat=").append(cat).append('&')
        sb.append("rating_general=").append(if (ratings.contains("general")) 1 else 0)
        sb.append("&rating_mature=").append(if (ratings.contains("mature")) 1 else 0)
        sb.append("&rating_adult=").append(if (ratings.contains("adult")) 1 else 0)
        sb.append("&perpage=").append(if (perPage in setOf(24, 48, 72)) perPage else 72)
        sb.append("&page=").append(if (page < 1) 1 else page)
        return sb.toString()
    }

    /**
     * 解析当前登录用户名（用于收藏流）。按可靠性逐级回退：
     * 1) 移动端导航里 `/user/<name>/` 的 h2 链接（所有 beta 页面都有）；
     * 2) 头像 `img.loggedin_user_avatar` 的 alt；
     * 3) 页头（第一个 nav/header）里的 `/user/<name>/` 链接。
     * 未登录返回 null。
     */
    fun loggedInUsername(doc: Document): String? {
        loggedInUser(doc)?.let { return it }
        doc.selectFirst("img.loggedin_user_avatar")?.attr("alt")?.trim()?.ifBlank { null }?.let { return it }
        val nav = doc.selectFirst("div.mobile-navigation") ?: doc.selectFirst("nav") ?: doc.selectFirst("header")
        if (nav != null) {
            for (a in nav.select("a[href*=/user/]")) {
                usernameFromUserHref(a.attr("href"))?.let { return it }
            }
        }
        // 最后回退：整页唯一一个 /user/ 链接（登录页才有用户块）
        val names = doc.select("a[href*=/user/]")
            .mapNotNull { usernameFromUserHref(it.attr("href")) }
            .distinct()
        return names.singleOrNull()
    }

    /** 页面是否处于登录态（beta 主题所有页面 body 都带 data-user-logged-in="1"）。 */
    fun isLoggedInPage(doc: Document): Boolean =
        doc.body()?.attr("data-user-logged-in") == "1" ||
            doc.selectFirst("img.loggedin_user_avatar") != null ||
            loggedInUser(doc) != null

    fun galleryHasNext(doc: Document): Boolean =
        doc.select("div.gallery-navigation form").any { it.text().contains("Next", ignoreCase = true) }

    fun nextPageUrl(doc: Document, currentUrl: String): String? {
        val candidates = doc.select("a.button.more, div#messagecenter-new-submissions div.aligncenter a, div.aligncenter a")
        for (a in candidates) {
            val text = a.text()
            if (!text.startsWith("Next")) continue
            val href = a.attr("href")
            if (href.isBlank()) continue
            return when {
                href.startsWith("//") -> "https:$href"
                href.startsWith("http") -> href
                href.startsWith("/") -> "https://www.furaffinity.net$href"
                else -> currentUrl.substringBeforeLast('/') + "/" + href
            }
        }
        return null
    }

    // ---------------------------------------------------------------- 详情

    fun parseSubmission(doc: Document): ParsedSubmission? {
        val main = doc.selectFirst("div#submission-main-content") ?: return null
        val title = main.selectFirst("div.submission-title h2")?.text()?.trim()?.ifBlank { null }
        val authorLink = main.selectFirst("span.c-usernameBlockSimple a")
        val authorName = usernameFromUserHref(authorLink?.attr("href"))
        val authorDisplay = authorLink?.text()?.trim()?.ifBlank { null }
        // 详情页通常不渲染作者头像；若 username block 里有 img 就取（否则 null，前端有渐变兜底）
        val authorAvatar = absUrl(
            main.selectFirst("span.c-usernameBlockSimple a img")?.attr("src")
                ?: main.selectFirst("span.c-usernameBlock a img")?.attr("src")
                ?: main.selectFirst("span.c-usernameBlockSimple img.avatar")?.attr("src")
        ) ?: cdnAvatar(authorName)

        val statsEl = main.selectFirst("div.submission-page-stats")
        val viewCount = intOf(statsEl?.selectFirst("div[title=\"Views\"] div"))
        val commentCount = intOf(statsEl?.selectFirst("div[title=\"Comments\"] div"))
        val favoriteCount = intOf(statsEl?.selectFirst("div[title=\"Favorites\"] div"))
        val ratingEl = statsEl?.selectFirst("div[class*=\"c-contentRating\"]")
        val rating = when {
            ratingEl == null -> null
            ratingEl.classNames().any { it.contains("--general") } -> "safe"
            ratingEl.classNames().any { it.contains("--mature") } -> "questionable"
            ratingEl.classNames().any { it.contains("--adult") } -> "explicit"
            else -> normRating(ratingEl.text())
        }

        // 标签：容器里的真实 tag（a.tag-block/tag-invalid → 可见 <a> 文本），统一过滤 u_/c_/t_/s_/a_ 元标签。
        // 用户真机反馈过只拿到 data-tags 元标签 → 这里不再直接回传 data-tags 原文，全部经 normalizeTags。
        val tags = parseSubmissionTags(main)

        val descNode = main.selectFirst("div.submission-description-text")
        val descriptionHtml = descNode?.html()?.takeIf { it.isNotBlank() }
        val descriptionText = htmlToText(descriptionHtml).ifBlank { null }

        val category = contentStat(main, "Category")
        val theme = contentStat(main, "Theme")
        val submissionArea = main.selectFirst("div.submission-area")
        val isWritingArea = submissionArea?.classNames()?.contains("submission-writing") == true
        val isMusic = submissionArea?.classNames()?.contains("submission-music") == true
        val imgEl = main.selectFirst("div.submission-area img#submissionImg")
        val previewRaw = absUrl(imgEl?.attr("data-preview-src"))
        val fullRaw = absUrl(imgEl?.attr("data-fullview-src"))
        val storyInline = storyInlineHtml(main)
        val hasStoryContainer = main.selectFirst("div#c-submissionContent") != null ||
            main.selectFirst("#c-submissionContent") != null
        val audioUrl = absUrl(main.selectFirst("audio#c-musicPlayer_inner")?.attr("src"))

        // 下载/文档链接：新版 Download 按钮文本可能带后缀（如 “Download (.pdf)”），
        // 或位于 #submission-options 之外，因此按 href 含 /download/ 兜底扫描。
        val download = parseDocumentUrl(main)
        val downloadExt = download?.substringBefore('?')?.substringAfterLast('.', "")?.lowercase().orEmpty()

        // 文字类判定：writing 区域 / #c-submissionContent 存在 / Category·Theme 含 story·poetry / 下载文件是文档
        val isStory = isTextSubmission(isWritingArea, category, theme, download, hasStoryContainer)

        val resolution = contentStat(main, "Resolution")
        val wh = resolution?.let { Regex("(\\d+)\\s*x\\s*(\\d+)").find(it) }

        val images = mutableListOf<ImageRef>()
        val sources = mutableListOf<String>()
        val kind: String
        if (isStory) {
            kind = "story"
            previewRaw?.let { sources.add(0, it) }
        } else if (isMusic || audioUrl != null) {
            kind = "music"
            audioUrl?.let { sources.add(it) }
            download?.takeIf { it != audioUrl }?.let { sources.add(it) }
        } else {
            kind = "image"
            fullRaw?.let { full ->
                images.add(
                    ImageRef(
                        thumbnail = img("furaffinity", previewRaw),
                        sample = img("furaffinity", previewRaw),
                        full = if (full.startsWith("http")) full else "https:$full",
                        width = wh?.groupValues?.get(1)?.toIntOrNull(),
                        height = wh?.groupValues?.get(2)?.toIntOrNull(),
                    )
                )
            }
            download?.takeIf { download != fullRaw }?.let { sources.add(it) }
        }

        val fav = parseFavAction(main)
        val createdAt = popupTimestamp(main) ?: createdAtFromThumb(previewRaw)

        val comments = parseComments(doc)
        val item = Item(
            site = "furaffinity",
            id = submissionIdFromDoc(doc) ?: "",
            url = "",
            title = title,
            author = authorName?.let {
                Author(
                    name = authorDisplay ?: it,
                    id = it,
                    url = "https://www.furaffinity.net/user/$it/",
                    avatar = img("furaffinity", authorAvatar),
                )
            },
            thumbnail = img("furaffinity", previewRaw),
            preview = img("furaffinity", previewRaw),
            width = wh?.groupValues?.get(1)?.toIntOrNull(),
            height = wh?.groupValues?.get(2)?.toIntOrNull(),
            rating = rating,
            tags = tags,
            favCount = favoriteCount,
            commentCount = commentCount,
            viewCount = viewCount,
            pageCount = 1,
            createdAt = createdAt,
            kind = kind,
            excerpt = descriptionText?.take(500),
        )
        return ParsedSubmission(
            item = item,
            descriptionHtml = descriptionHtml,
            descriptionText = descriptionText,
            images = images,
            sources = sources,
            comments = comments,
            isStory = isStory,
            storyInlineHtml = storyInline,
            documentUrl = download,
            previewImage = previewRaw,
            tags = tags,
            title = title,
            authorName = authorName,
            authorDisplay = authorDisplay,
            createdAt = createdAt,
            cover = previewRaw,
            favButtonUrl = fav.first,
            isFaved = fav.second,
            authorAvatar = authorAvatar,
            category = category,
            theme = theme,
            hasStoryContainer = hasStoryContainer,
            inlineStoryText = if (isStory) inlineStoryText(main) else null,
            viewerIframeUrl = viewerIframeUrl(main),
            uploadId = uploadIdFromUrl(fullRaw) ?: uploadIdFromUrl(previewRaw) ?: uploadIdFromUrl(download),
        )
    }

    private val TEXT_EXTS = setOf("txt", "text", "md", "markdown", "docx", "rtf", "doc", "pdf")

    /**
     * FA 头像固定 CDN 规则（Ceylo FAURLs.avatarUrl）：https://a.furaffinity.net/{username}.gif
     * 实测 200 image/gif（不存在用户 404），详情页拿不到头像节点时用它兜底。
     */
    fun cdnAvatar(username: String?): String? {
        val u = username?.trim()?.lowercase()?.takeIf { name ->
            name.isNotEmpty() && name.length <= 40 &&
                name.all { c -> c.isLetterOrDigit() || c == '_' || c == '-' || c == '.' }
        } ?: return null
        return "https://a.furaffinity.net/$u.gif"
    }

    /** 单测可覆盖的文字类判定（不依赖 DOM）。 */
    fun isTextSubmission(
        isWritingArea: Boolean,
        category: String?,
        theme: String?,
        downloadUrl: String?,
        hasContentNode: Boolean,
    ): Boolean {
        if (isWritingArea || hasContentNode) return true
        val textCategory = listOfNotNull(category, theme).any {
            it.contains("story", ignoreCase = true) || it.contains("poetry", ignoreCase = true)
        }
        if (textCategory) return true
        val ext = downloadUrl?.substringBefore('?')?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return ext in TEXT_EXTS
    }

    /** 正文提取失败时仍返回可读内容：正文 → 简介 → 列表摘要 → 标题。 */
    fun readableNovelContent(ps: ParsedSubmission, extracted: String?): String =
        extracted?.takeIf { it.isNotBlank() }
            ?: ps.descriptionText?.takeIf { it.isNotBlank() }
            ?: ps.item.excerpt?.takeIf { it.isNotBlank() }
            ?: ps.title.orEmpty()

    /** 收藏按钮：div#submission-options 里文本 +Fav / -Fav，href 形如 /fav/{id}/?key=... */
    fun parseFavAction(main: Element): Pair<String?, Boolean?> {
        val options = main.select("div#submission-options a.button")
        if (options.isEmpty()) return null to null
        val btn = options.firstOrNull { it.text().trim() in setOf("+Fav", "-Fav", "Fav") }
            ?: options.firstOrNull { it.attr("href").contains("/fav/") }
            ?: return null to null
        val href = absUrl(btn.attr("href"))
        val text = btn.text().trim()
        val faved = when {
            text.startsWith("-") -> true
            text.startsWith("+") -> false
            else -> null
        }
        return href to faved
    }

    /** 文字作品正文容器（登录态下 FA 会把正文渲染进 #c-submissionContent；fixture 里为空 = 需走下载）。 */
    fun storyInlineHtml(main: Element): String? {
        val selectors = listOf(
            "div#c-submissionContent",
            "#c-submissionContent",
            "div.submission-writing div#c-submissionContent",
        )
        for (sel in selectors) {
            val node = main.selectFirst(sel) ?: continue
            val html = node.html()
            if (html.isNotBlank()) return html
            val text = node.text()
            if (text.isNotBlank()) return text
        }
        return null
    }

    /** 搜索结果总数：2025 版 "Displaying 1 - 72 of 1,234"；2026 版实测 "(1 - 72 of 21163), 0.694 sec."。 */
    fun parseSearchTotal(doc: Document): Int? {
        val text = doc.text()
        val patterns = listOf(
            Regex("(?i)\\(\\s*[\\d,]+\\s*[-–—]\\s*[\\d,]+\\s+of\\s+([\\d,]+)\\s*\\)"),
            Regex("(?:Displaying|Showing)\\s+[\\d,]+\\s*[-–—]\\s*[\\d,]+\\s+of\\s+([\\d,]+)", RegexOption.IGNORE_CASE),
            Regex("of\\s+([\\d,]+)\\s+results?", RegexOption.IGNORE_CASE),
        )
        for (re in patterns) {
            re.find(text)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()?.let { return it }
        }
        return null
    }

    /**
     * 是否有下一页。2026 版搜索页的分页是
     * `<button type="submit" name="page" value="N">Next</button>`（不是链接），
     * 所以先看「page 值大于当前页」的按钮/输入，再看旧版 Next 链接。
     */
    fun searchHasNext(doc: Document, currentPage: Int = 1): Boolean {
        for (el in doc.select("button[name=page], input[name=page]")) {
            val target = el.attr("value").toIntOrNull() ?: continue
            if (target > currentPage && el.text().trim().let { it.isEmpty() || it.startsWith("Next") }) return true
        }
        for (a in doc.select("a")) {
            val t = a.text().trim()
            if (!t.startsWith("Next")) continue
            val href = a.attr("href")
            if (href.contains("/search/") || href.contains("page=")) return true
        }
        return doc.select("form[action*=/search/]").any { it.text().contains("Next", ignoreCase = true) }
    }

    fun searchHasMore(doc: Document, size: Int, page: Int, total: Int?, perPage: Int = 72): Boolean =
        if (total != null) page * perPage < total else searchHasNext(doc, page) || size >= perPage

    private fun contentStat(main: Element, name: String): String? {
        val stats = main.selectFirst("div.submission-content-stats") ?: return null
        val spans = stats.children().filter { it.tagName() == "span" }
        if (spans.size < 2) return null
        val cats = spans[0].children().filter { it.tagName() == "span" }.map { it.text().trim() }
        val vals = spans[1].children().filter { it.tagName() == "span" }.map { it.text().trim() }
        if (cats.size != vals.size) return null
        val idx = cats.indexOfFirst { it.equals(name, ignoreCase = true) }
        return if (idx >= 0) vals.getOrNull(idx) else null
    }

    private fun popupTimestamp(main: Element): Long? {
        val el = main.selectFirst("span.popup_date") ?: return null
        el.attr("data-time").toLongOrNull()?.let { return if (it < 10_000_000_000L) it * 1000 else it }
        return null
    }

    private fun submissionIdFromDoc(doc: Document): String? {
        val canonical = doc.selectFirst("link[rel=canonical]")?.attr("href")
        if (!canonical.isNullOrBlank()) {
            Regex("/view/(\\d+)/?").find(canonical)?.groupValues?.get(1)?.let { return it }
        }
        return null
    }

    /**
     * 评论（含楼中楼）：FA 的回复层级不包裹 DOM，而是用 `.comment_container` 的
     * `style="width: N%"` 表示缩进（Ceylo `FAPageComment.parse`）：width 100% = 顶层，
     * 97% = 二级、94% = 三级…（每级 3%）。按文档顺序用一个「祖先栈」推出父评论：
     * 当前缩进 d 的父评论 = 之前最近的、缩进 < d 的评论（与 Ceylo 的建树算法一致）。
     * 头像：`div.avatar img`（2025/2026 版都有 `img.comment_useravatar`），拿不到时用
     * `a.furaffinity.net/{username}.gif` 规则兜底。点赞数：FA 评论没有点赞 → null。
     */
    fun parseComments(doc: Document): List<Comment> {
        val nodes = doc.select("div.comments-list div#comments-submission div.comment_container")
            .ifEmpty { doc.select("div#comments-submission div.comment_container") }
            .ifEmpty { doc.select("div.comment_container") }
        if (nodes.isEmpty()) return emptyList()
        val out = ArrayList<Comment>(nodes.size)
        // (depth, commentId) 祖先栈（严格递增 depth）
        val stack = ArrayDeque<Pair<Int, String>>()
        for (c in nodes) {
            val authorA = c.selectFirst("comment-username a.c-usernameBlock__displayName")
            val authorName = authorA?.text()?.trim()?.ifBlank { null }
            val username = usernameFromUserHref(authorA?.attr("href"))
            val cid = c.selectFirst("a[id^=cid:]")?.attr("id")?.removePrefix("cid:")
                ?: c.attr("data-timestamp").ifBlank { null }
            val text = c.selectFirst("comment-user-text")?.let { htmlToText(it.html()) }.orEmpty()
            val dateEl = c.selectFirst("comment-date span.popup_date")
            val createdAt = dateEl?.attr("data-time")?.toLongOrNull()?.let { if (it < 10_000_000_000L) it * 1000 else it }
            if (text.isBlank() && authorName == null && username == null) continue
            val depth = commentIndentation(c)
            while (stack.isNotEmpty() && stack.last().first >= depth) stack.removeLast()
            val parentId = stack.lastOrNull()?.second
            if (cid != null) stack.addLast(depth to cid)
            val avatarRaw = absUrl(
                c.selectFirst("div.avatar img")?.attr("src")
                    ?: c.selectFirst("img.comment_useravatar")?.attr("src"),
            ) ?: cdnAvatar(username ?: authorName)
            out.add(
                Comment(
                    id = cid ?: "",
                    author = (authorName ?: username)?.let {
                        Author(
                            name = it,
                            id = username,
                            url = username?.let { u -> "https://www.furaffinity.net/user/$u/" },
                            avatar = avatarRaw?.let { a -> img("furaffinity", a) },
                        )
                    },
                    text = text,
                    createdAt = createdAt,
                    parentId = parentId,
                    depth = depth,
                )
            )
        }
        return out
    }

    /** 由 `.comment_container` 的 `style="width: N%"` 求回复层级：每级缩进 3%（Ceylo 同一规则）。 */
    fun commentIndentation(node: Element): Int {
        val style = node.attr("style")
        val width = Regex("(?i)width\\s*:\\s*(\\d+(?:\\.\\d+)?)%").find(style)
            ?.groupValues?.get(1)?.toDoubleOrNull()
            ?: return 0
        if (width >= 100.0 || width <= 0.0) return 0
        return kotlin.math.round((100.0 - width) / 3.0).toInt().coerceIn(0, 30)
    }

    private fun intOf(el: Element?): Int? = el?.text()?.replace(Regex("[^0-9]"), "")?.toIntOrNull()

    // ---------------------------------------------------------------- 用户页

    fun parseUserPage(doc: Document): ParsedUser? {
        val header = doc.selectFirst("userpage-nav-header")
        val nameBlock = header?.selectFirst("username div.c-usernameBlock a.c-usernameBlock__displayName")
            ?: doc.selectFirst("div.c-usernameBlock a.c-usernameBlock__displayName")
        val username = usernameFromUserHref(nameBlock?.attr("href"))
        val displayName = nameBlock?.text()?.trim()?.ifBlank { null }
        if (username.isNullOrBlank() && displayName.isNullOrBlank()) return null
        val avatar = absUrl(
            header?.selectFirst("userpage-nav-avatar a img")?.attr("src")
                ?: header?.selectFirst("userpage-nav-avatar img")?.attr("src")
                ?: doc.selectFirst("span.c-usernameBlockSimple a img")?.attr("src")
                ?: doc.selectFirst("img.useravatar")?.attr("src")
                ?: doc.selectFirst("div#header a img")?.attr("src")
        )
        val bioHtml = selectProfileHtml(doc)
        val stats = linkedMapOf<String, String>()
        val userTitle = doc.selectFirst("span.user-title")?.text()?.trim().orEmpty()
        if (userTitle.isNotBlank()) {
            Regex("Registered:\\s*(.+)").find(userTitle)?.groupValues?.get(1)?.trim()
                ?.takeIf { it.isNotBlank() }?.let { stats["注册"] = it }
            userTitle.substringBefore("|").trim().takeIf { it.isNotBlank() }?.let { stats["身份"] = it }
        }
        // 只收有意义字段：关注者 / 关注中（View List (Watched by 2257) / (Watching 120)）
        for (a in doc.select("a")) {
            val t = a.text().trim()
            if (!t.contains("View List (")) continue
            Regex("\\(Watched by\\s+([\\d,]+)\\)").find(t)
                ?.groupValues?.get(1)?.replace(",", "")?.let { stats["关注者"] = it }
            Regex("\\(Watching\\s+([\\d,]+)\\)").find(t)
                ?.groupValues?.get(1)?.replace(",", "")?.let { stats["关注中"] = it }
        }
        val watchAnchor = doc
            .select("userpage-nav-interface-buttons a.button, userpage-nav-interface-buttons a")
            .firstOrNull {
                val href = it.attr("href")
                val t = it.text().trim()
                href.contains("/watch/") || href.contains("/unwatch/") ||
                    t.startsWith("+Watch") || t.startsWith("-Watch") ||
                    t.contains("Unwatch", ignoreCase = true) || t.startsWith("Watching")
            }
        val watchUrl = watchAnchor?.attr("href")?.takeIf { it.isNotBlank() }?.let { absUrl(it) }
        val isFollowing = watchAnchor?.let { a ->
            val href = a.attr("href")
            val t = a.text().trim()
            when {
                href.contains("/unwatch/") -> true
                href.contains("/watch/") -> false
                t.startsWith("-") -> true
                t.startsWith("+") -> false
                t.contains("Unwatch", ignoreCase = true) -> true
                t.startsWith("Watching") -> true
                else -> null
            }
        }
        // 拉黑按钮：2025 版是静态的 #jsBlockUnblockButton（/block/ 或 /unblock/ 带 key），
        // 2026 版可能由 user-nav-block-watch.js 注入 → 静态页没有就返回 null（不硬编 URL）。
        val blockAnchor = doc.select("userpage-nav-interface-buttons a, #jsBlockUnblockButton").firstOrNull { a ->
            val href = a.attr("href")
            val t = a.text().trim()
            a.id() == "jsBlockUnblockButton" ||
                href.contains("/block/") || href.contains("/unblock/") ||
                t.startsWith("+Block") || t.startsWith("-Block") ||
                t.equals("Block", ignoreCase = true) || t.equals("Unblock", ignoreCase = true)
        }
        val blockUrl = blockAnchor?.attr("href")?.takeIf { it.isNotBlank() }?.let { absUrl(it) }
        val isBlocked = blockAnchor?.let { a ->
            val href = a.attr("href")
            val t = a.text().trim()
            when {
                href.contains("/unblock/") -> true
                href.contains("/block/") -> false
                t.startsWith("-") -> true
                t.startsWith("+") -> false
                t.contains("Unblock", ignoreCase = true) -> true
                t.equals("Block", ignoreCase = true) -> false
                else -> null
            }
        }
        return ParsedUser(
            username = username ?: "",
            displayName = displayName ?: username ?: "",
            avatar = avatar,
            bio = profileHtmlToText(bioHtml),
            stats = stats,
            isFollowing = isFollowing,
            watchUrl = watchUrl,
            blockUrl = blockUrl,
            isBlocked = isBlocked,
        )
    }

    /**
     * 画师简介：取完整 HTML（可能有多段/折叠结构），交给 [profileHtmlToText] 转成保留段落换行的纯文本。
     * 2026-10 归档的真实 FA 用户页与 2025-12 fixture 结构一致（`div.userpage-profile`），
     * 但用户页可自定义、站点也会改版，所以按可靠性逐级回退，**多个 profile 容器时全部拼接**。
     */
    fun selectProfileHtml(doc: Document): String {
        val selectors = listOf(
            "div#page-userpage section.userpage-layout-profile div.userpage-layout-profile-container div.userpage-profile",
            "div#page-userpage section.userpage-layout-profile div.userpage-profile",
            "section.userpage-layout-profile div.userpage-profile",
            "div.userpage-profile",
            "div#page-userpage section.userpage-layout-profile div.userpage-layout-profile-container",
            "section.userpage-layout-profile",
        )
        for (sel in selectors) {
            val nodes = doc.select(sel).filter { it.html().isNotBlank() }
            if (nodes.isNotEmpty()) {
                // 同一容器只取一遍（更具体的选择器已命中时直接返回，避免父子重复拼接）
                return nodes.joinToString("\n") { it.html() }
            }
        }
        return ""
    }

    /**
     * 画师简介 HTML → 纯文本：保留段落（空行）与换行；把 `iconusername` 里的用户图标还原成 `~用户名`
     * （FA 简介里大量「好友/小号/赞助」是图片链接，纯 strip 标签会整段丢失 = 用户反馈的「简介不全」）。
     */
    fun profileHtmlToText(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var s = html
        // <a class="iconusername" href="/user/x"><img title="X"></a> → "~X"
        s = ICON_USER_LINK.replace(s) { m ->
            val block = m.value
            val name = Regex("""(?i)(?:title|alt)\s*=\s*["']([^"']{1,40})["']""").find(block)
                ?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
                ?: Regex("""/user/([^/"'#?]+)""").find(block)?.groupValues?.get(1)?.trim()
            if (name.isNullOrEmpty()) " " else " ~$name "
        }
        // 其他图片（徽章/装饰）：没有可读文字就丢弃；带短 title 的保留为文字，避免整段内容凭空消失
        s = Regex("""(?is)<img\b[^>]*>""").replace(s) { m ->
            val t = Regex("""(?i)(?:title|alt)\s*=\s*["']([^"']{1,40})["']""").find(m.value)
                ?.groupValues?.get(1)?.trim()
            if (t.isNullOrEmpty()) "" else " $t "
        }
        s = Regex("""(?i)<br\s*/?>""").replace(s, "\n")
        s = Regex("""(?i)<hr\b[^>]*>""").replace(s, "\n\n")
        s = Regex("""(?i)<li\b[^>]*>""").replace(s, "\n- ")
        s = Regex("""(?i)</(p|div|section|li|tr|h[1-6]|blockquote|table|ul|ol|pre)>""").replace(s, "\n\n")
        s = Regex("""(?i)</t[dh]>""").replace(s, "\n")
        s = Regex("(?s)<[^>]+>").replace(s, "")
        s = Parser.unescapeEntities(s, false)
        s = s.replace('\u00a0', ' ')
        s = s.lines().joinToString("\n") { it.trim() }
        s = Regex("[ \\t]{2,}").replace(s, " ")
        s = Regex("\n{3,}").replace(s, "\n\n")
        return s.trim()
    }

    // ---------------------------------------------------------------- URL 构造（单测）

    /** FA 搜索时间段参数（range 预设或 manual+起止日期）。 */
    data class FaDateRange(val range: String, val from: String? = null, val to: String? = null)

    /**
     * 把 UI 的 epoch 毫秒时间段映射成 FA 搜索参数（2026-12 真实表单证据，见 docs §13.8）：
     *  - `range` 单选：1day/3days/7days/30days/90days/1year/3years/5years/all、manual
     *  - 自定义：`range=manual&range_from=YYYY-MM-DD&range_to=YYYY-MM-DD`
     *
     * UI 语义：[timeRange].first = 本地当天零点，[timeRange].last = 结束日的次日零点（不含）。
     *  - 相对区间（结束=明天零点）：今天→1day、本周→7days、本月→30days、今年→1year（FA 无周/月预设，
     *    用官方最接近的 1day/7days/30days/1year 覆盖，服务端过滤，不做本地过滤）；
     *  - 其它（自定义绝对日期）→ manual + 起止日期（含首尾）；
     *  - null → all。
     */
    fun dateRangeFor(
        timeRange: LongRange?,
        nowMs: Long = System.currentTimeMillis(),
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): FaDateRange {
        if (timeRange == null) return FaDateRange("all")
        val startDate = java.time.Instant.ofEpochMilli(timeRange.first).atZone(zone).toLocalDate()
        val endExclusive = java.time.Instant.ofEpochMilli(timeRange.last).atZone(zone).toLocalDate()
        val lastDay = endExclusive.minusDays(1)
        if (lastDay.isBefore(startDate)) return FaDateRange("all") // 非法/空时间段：不本地过滤
        val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        if (endExclusive == today.plusDays(1)) {
            when (startDate) {
                today -> return FaDateRange("1day")
                today.with(java.time.DayOfWeek.MONDAY) -> return FaDateRange("7days")
                today.withDayOfMonth(1) -> return FaDateRange("30days")
                today.withDayOfYear(1) -> return FaDateRange("1year")
                else -> Unit
            }
        }
        return FaDateRange("manual", startDate.toString(), lastDay.toString())
    }

    fun searchUrl(
        base: String,
        q: String,
        orderBy: String,
        orderDirection: String,
        range: String,
        ratings: Set<String>,
        types: Set<String>?,
        page: Int,
        perPage: Int,
        rangeFrom: String? = null,
        rangeTo: String? = null,
    ): String {
        val sb = StringBuilder(base).append("/search/?q=").append(Http.enc(q))
        sb.append("&order-by=").append(orderBy)
        sb.append("&order-direction=").append(orderDirection)
        // 自定义日期：站点搜索表单实测有 range=manual + range_from/range_to（type=date，YYYY-MM-DD）
        if (!rangeFrom.isNullOrBlank() && !rangeTo.isNullOrBlank()) {
            sb.append("&range=manual")
            sb.append("&range_from=").append(Http.enc(rangeFrom))
            sb.append("&range_to=").append(Http.enc(rangeTo))
        } else {
            sb.append("&range=").append(range)
        }
        for (r in listOf("general", "mature", "adult")) {
            if (ratings.contains(r)) sb.append("&rating-").append(r).append("=1")
        }
        if (types != null) {
            for (t in listOf("art", "music", "flash", "story", "photo", "poetry")) {
                if (types.contains(t)) sb.append("&type-").append(t).append("=1")
            }
        }
        sb.append("&mode=extended&page=").append(if (page < 1) 1 else page)
        sb.append("&perpage=").append(perPage)
        return sb.toString()
    }

    fun galleryUrl(base: String, username: String, page: Int): String =
        if (page <= 1) "$base/gallery/${Http.enc(username)}/"
        else "$base/gallery/${Http.enc(username)}/$page/"

    fun submissionUrl(base: String, id: String): String = "$base/view/${id.filter { it.isDigit() }}/"
}
