// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.*
import com.furhub.site.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Weasyl 适配器（2026-12 真机网络 recon，见 docs/site-research/weasyl.md）。
 *
 * Weasyl 有两套可用数据源：
 *  1. **官方 JSON API**（`https://www.weasyl.com/api/...`，认证头 `X-Weasyl-API-Key`）：
 *     /api/whoami、/api/submissions/frontpage、/api/submissions/{id}/view、
 *     /api/users/{login}/view、/api/users/{login}/gallery、/api/messages/submissions 等。
 *     API 也接受网页登录 Cookie 认证；`X-Weasyl-API-Key` 还会绕过 CSRF 校验（源码 token_checked）。
 *  2. **网页 HTML**（匿名可读）：/search（搜索/最新）、/popular（近期热门）、/submission/{id}
 *     （详情 + 评论楼中楼）、/~{login}（画师简介/统计/关注按钮）、/submissions/{login}（画廊）、
 *     /favorites/{login}（收藏）。官方 API 没有 search / comments 接口，只能解析 HTML。
 *
 * 认证：
 *  - **API Key**（推荐）：用户登录 weasyl.com 在 Account Settings → Manage API Keys 生成，
 *    适配器所有 API 请求带 `X-Weasyl-API-Key`；收藏/关注/忽略等写操作靠 API 身份绕过 CSRF。
 *  - **Cookie**：App 内 WebView 登录 weasyl.com 后抓 Cookie（含 `WZL` 会话）；API 与网页都认。
 *  - 无密码登录接口：Weasyl 的 /login 需要网页会话 + CSRF(Origin) 且 Set-Cookie 无法由 :core 的
 *    Http 采集，所以不声明 LOGIN_PASSWORD。
 *
 * ⚠️ 网络现实（recon 结论，2026-12 两轮 + UA 策略修订）：Weasyl 前置 Cloudflare 会拦截
 * datacenter/代理出口的「浏览器伪装流量」——Chrome UA 直接返回 179 字节 403 block，
 * TLS/HTTP2 指纹硬化到 Chrome 也没用（见 docs/site-research/weasyl.md §10）。
 * 实测同一出口下 **App 自报的非浏览器 UA** 能正常 200/401（§11），所以 OkHttp 通道改用
 * App 自报 UA + 精简请求头，并提升为**主通道**；WebView（真实 Chrome 引擎）只在 OkHttp 被
 * WAF 拦/失败时兜底，同时继续服务「网页登录抓 Cookie」。所有请求失败时给结构化中文错误，不崩。
 *
 * 节奏/缓存：Weasyl 对爬取敏感 → 全局 throttle 700ms；列表 120s、详情/画师 300s 缓存。
 */
class WeasylSite : Site {
    override val id = "weasyl"
    override val name = "Weasyl"
    override val color = "#C0392B"
    override val caps = cap(
        Capability.SEARCH, Capability.HOT, Capability.NEW,
        Capability.ARTIST, Capability.NOVEL, Capability.FOLLOWING, Capability.FAVORITES,
        Capability.LOGIN_COOKIE, Capability.APIKEY,
    )
    override val loginModes = setOf("apikey", "cookie")
    override val imageReferer = "https://www.weasyl.com/"
    override val notes =
        "Weasyl 用官方 API（API Key 或网页登录 Cookie）+ 网页 HTML（搜索/评论/热门）。" +
            "API Key 在 weasyl.com → Settings → Manage API Keys 生成；App 内也支持网页登录抓 Cookie。" +
            "官方 API 没有搜索/评论/评分接口：搜索走网页、评论只读、评分体系不存在（无打分/点赞按钮）。" +
            "收藏需登录（API Key 即可）；关注/忽略（拉黑）需要网页登录 Cookie（API Key 无法调用网页关注接口）。" +
            "若提示「被 Cloudflare 反滥用规则拦截」，请换蜂窝/Wi-Fi 网络或稍后重试（数据中心/代理 IP 会被拦）。"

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
        when (mode) {
            FeedMode.NEW -> latestFeed(tag, page, auth)
            FeedMode.HOT, FeedMode.TOP -> popularFeed(page, auth)
            FeedMode.FOLLOWING -> followingFeed(page, auth)
            FeedMode.FAVORITES -> favoritesFeed(page, auth)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = friendly(e))
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "Weasyl 请求失败：${e.message ?: "网络错误"}")
    }

    override suspend fun search(
        query: String,
        order: SearchOrder,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
        timeRange: LongRange?,
    ): Feed = try {
        // Weasyl 的 /search 只有关键词 + 分类过滤，没有公开的排序参数（order-by 不存在）。
        htmlSearchFeed(query, page, auth, cat = null)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = friendly(e))
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "Weasyl 搜索失败：${e.message ?: "网络错误"}")
    }

    override suspend fun novels(query: String?, page: Int, auth: SiteAuth?, nsfw: Boolean): Feed = try {
        htmlSearchFeed(query?.trim().orEmpty(), page, auth, cat = CAT_LITERARY)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = friendly(e))
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "Weasyl 小说列表失败：${e.message ?: "网络错误"}")
    }

    override suspend fun novel(id: String, auth: SiteAuth?): NovelDetail {
        val sid = WxParse.submitId(id) ?: throw ApiException("weasyl_bad_id", "作品 id 不合法")
        val userDoc = try {
            fetchHtmlPage("$BASE/submission/$sid", auth, ttlMs = DETAIL_TTL)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val api = runCatching { apiSubmission(sid, auth) }.getOrNull()
        val userDocParsed = userDoc?.let { WxParse.parseSubmissionPage(it.doc) }
        if (api == null && userDocParsed == null) {
            throw ApiException(
                "weasyl_unreachable",
                "Weasyl 作品页无法访问（可能被 Cloudflare 拦截、作品已删除或网络异常）",
            )
        }
        val item = (api?.item ?: userDocParsed?.item ?: throw ApiException("weasyl_format", "Weasyl 作品解析失败"))
            .copy(site = this.id, id = sid, kind = "story")
        val content = userDocParsed?.literaryText?.takeIf { it.isNotBlank() }
            ?: api?.descriptionText?.takeIf { it.isNotBlank() }
            ?: userDocParsed?.descriptionText?.takeIf { it.isNotBlank() }
            ?: item.title.orEmpty()
        return NovelDetail(
            site = this.id,
            id = sid,
            title = item.title ?: "未命名作品",
            author = item.author,
            cover = item.thumbnail ?: item.preview,
            content = content,
            tags = item.tags,
            createdAt = item.createdAt,
            url = "$BASE/submission/$sid",
        )
    }

    override suspend fun post(id: String, auth: SiteAuth?): PostDetail {
        val sid = WxParse.submitId(id) ?: throw ApiException("weasyl_bad_id", "作品 id 不合法")
        val api = runCatching { apiSubmission(sid, auth) }.getOrNull()
        val userDoc = try {
            fetchHtmlPage("$BASE/submission/$sid", auth, ttlMs = DETAIL_TTL)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (api == null) throw e else null
        }
        val html = userDoc?.let { WxParse.parseSubmissionPage(it.doc) }
        if (api == null && html == null) {
            throw ApiException("weasyl_not_found", "找不到该 Weasyl 作品（或被 Cloudflare 拦截了本机请求）")
        }
        val item = (api?.item ?: html!!.item).let { base ->
            base.copy(
                site = this.id,
                id = sid,
                url = base.url.ifBlank { "$BASE/submission/$sid" },
                // 网页上的评论数 / 浏览量 / 收藏数通常是最新的；API 有 favorited 状态。
                commentCount = html?.commentCount ?: base.commentCount,
                viewCount = html?.viewCount ?: base.viewCount,
                favCount = html?.favCount ?: base.favCount,
                author = base.author ?: html?.item?.author,
            )
        }
        val descriptionHtml = api?.descriptionHtml?.takeIf { it.isNotBlank() }
            ?: html?.descriptionHtml?.takeIf { it.isNotBlank() }
        val descriptionText = api?.descriptionText?.takeIf { it.isNotBlank() }
            ?: html?.descriptionText?.takeIf { it.isNotBlank() }
        val comments = html?.comments ?: (api?.comments ?: emptyList())
        val novel = if (item.kind == "story") {
            val content = html?.literaryText?.takeIf { it.isNotBlank() }
                ?: descriptionText?.takeIf { it.isNotBlank() }
                ?: item.title.orEmpty()
            NovelDetail(
                site = this.id,
                id = sid,
                title = item.title ?: "未命名作品",
                author = item.author,
                cover = item.thumbnail ?: item.preview,
                content = content,
                tags = item.tags,
                createdAt = item.createdAt,
                url = item.url,
            )
        } else {
            null
        }
        return PostDetail(
            item = item.copy(
                commentCount = if (comments.isNotEmpty()) comments.size else item.commentCount,
                author = item.author ?: Author(name = html?.item?.author?.name ?: "Weasyl"),
            ),
            descriptionHtml = descriptionHtml,
            descriptionText = descriptionText,
            images = api?.images ?: html?.images ?: emptyList(),
            sources = api?.sources ?: html?.sources ?: emptyList(),
            comments = comments,
            novel = novel,
        )
    }

    override suspend fun artist(name: String, page: Int, auth: SiteAuth?): ArtistProfile {
        val login = WxParse.loginName(name) ?: throw ApiException("bad_request", "缺少画师名")
        val encoded = Http.enc(login)
        // 画师资料：官方 API 最全（简介 HTML/统计/头像/关注关系/外链）；失败再退回网页解析。
        val apiUser = runCatching { apiUser(login, auth) }.getOrNull()
        val htmlProfile = if (apiUser == null) {
            runCatching { WxParse.parseProfilePage(fetchHtmlPage("$BASE/~$encoded", auth, USER_TTL).doc) }.getOrNull()
        } else {
            null
        }
        if (apiUser == null && htmlProfile == null) {
            throw ApiException(
                "weasyl_not_found",
                "找不到该 Weasyl 用户（或被 Cloudflare 拦截了本机请求）",
            )
        }
        val displayName = apiUser?.displayName ?: htmlProfile?.displayName ?: login
        val avatar = apiUser?.avatarUrl ?: htmlProfile?.avatarUrl
        val author = Author(
            name = displayName,
            id = apiUser?.loginName ?: htmlProfile?.loginName ?: login,
            url = "$BASE/~$encoded",
            avatar = img(this.id, avatar),
        )
        val items = fetchGallery(login, page, auth)
        val hasMore = items.second
        return ArtistProfile(
            site = this.id,
            author = author,
            bio = (apiUser?.bio ?: htmlProfile?.bio)?.takeIf { it.isNotBlank() },
            stats = apiUser?.stats ?: htmlProfile?.stats ?: emptyMap(),
            isFollowing = apiUser?.isFollowing ?: htmlProfile?.isFollowing,
            feed = Feed(site = this.id, items = items.first, page = page, hasMore = hasMore),
            links = apiUser?.links ?: htmlProfile?.links ?: emptyList(),
        )
    }

    override suspend fun tagSuggest(q: String): List<TagSuggestion> = emptyList()

    /** API Key 登录：App 的「API Key 登录」面板把 API Key 放在 password 参数里。 */
    override suspend fun login(username: String, password: String): SiteAuth? {
        val key = password.trim()
        if (key.isBlank()) return null
        val auth = SiteAuth(
            username = username.trim().ifBlank { null },
            apiKey = key,
            displayName = username.trim().ifBlank { "API Key" },
        )
        // 校验一次；网络/被 WAF 拦截时不阻断保存（手机网络下通常可用），仅 401 判定 key 无效。
        return try {
            val who = apiWhoami(auth)
            auth.copy(
                username = who.first ?: auth.username,
                displayName = who.first ?: auth.displayName,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.code == "http_401" || e.code == "weasyl_login" || e.code.contains("unauthorized", true)) {
                throw ApiException(
                    "weasyl_login",
                    "Weasyl API Key 无效：请在 weasyl.com → Account Settings → Manage API Keys 生成后重试",
                )
            }
            auth
        } catch (_: Exception) {
            auth
        }
    }

    override suspend fun validate(auth: SiteAuth): Boolean = try {
        if (auth.cookie.isNullOrBlank() && auth.apiKey.isNullOrBlank()) {
            false
        } else {
            apiWhoami(auth) != (null to null)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        e.code != "http_401" && e.code != "weasyl_login"
    } catch (_: Exception) {
        // 网络/被 WAF 拦截不应把已保存的凭据判死
        true
    }

    // ------------------------------------------------------------------ 站内互动
    //
    // 收藏（POST /api/submissions/{id}/favorite|unfavorite，返回 {"success":true}）：
    //   API Key 身份自动绕过 CSRF；Cookie 身份需要 `Origin: https://www.weasyl.com` 头
    //   （源码 weasyl/define.py: is_csrf_valid = request.headers['origin'] == ORIGIN）。
    // 关注/忽略（POST /followuser、/ignoreuser，form: userid + action=follow|unfollow|ignore|unignore）：
    //   同样 token_checked；需要用户的数字 userid（网页画师页 hidden input userid 提供）。
    // 没有「评分/点赞」体系（Weasyl 只有 favorite），所以不声明 vote/like。

    override suspend fun actionState(id: String, auth: SiteAuth?): ActionState? = try {
        val sid = WxParse.submitId(id)
        if (sid != null) {
            submissionActionState(sid, auth)
        } else {
            val login = WxParse.loginName(id) ?: return null
            artistActionState(login, auth)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    override suspend fun interact(id: String, action: String, auth: SiteAuth?): ActionState? {
        val sid = WxParse.submitId(id)
        return if (sid != null) {
            interactSubmission(sid, action, auth)
        } else {
            val login = WxParse.loginName(id) ?: throw ApiException("weasyl_bad_id", "画师名不合法")
            interactArtist(login, action, auth)
        }
    }

    private suspend fun submissionActionState(sid: String, auth: SiteAuth?): ActionState? {
        // ttl=0：收藏状态必须实时（互动后立刻刷新）
        val sub = runCatching { apiSubmissionJson(sid, auth, 0L) }.getOrNull()
        if (sub != null) {
            return ActionState(
                site = this.id,
                id = sid,
                faved = sub.bool("favorited"),
                favoriteCount = sub.int("favorites"),
                canFav = hasAuth(auth),
            )
        }
        val page = runCatching { WxParse.parseSubmissionPage(fetchHtmlPage("$BASE/submission/$sid", auth, 0L).doc) }.getOrNull()
            ?: return null
        return ActionState(
            site = this.id,
            id = sid,
            faved = page.faved,
            favoriteCount = page.favCount,
            canFav = hasAuth(auth) && page.hasFavoriteForm,
        )
    }

    private suspend fun interactSubmission(sid: String, action: String, auth: SiteAuth?): ActionState {
        requireAuth(auth, "收藏")
        val wantFav = when (action) {
            "fav_add", "like" -> true
            "fav_remove", "unlike" -> false
            else -> throw ApiException("unsupported", "Weasyl 不支持操作：$action")
        }
        val current = submissionActionState(sid, auth)
        if (current?.faved == wantFav) return current
        val path = if (wantFav) "favorite" else "unfavorite"
        try {
            postApi("$BASE/api/submissions/$sid/$path", auth)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            throw friendlyWriteError(e, auth)
        }
        return submissionActionState(sid, auth)
            ?: ActionState(site = this.id, id = sid, faved = wantFav, canFav = true)
    }

    private suspend fun artistActionState(login: String, auth: SiteAuth?): ActionState? {
        val cookieAuth = !auth?.cookie.isNullOrBlank()
        if (!cookieAuth && !auth?.apiKey.isNullOrBlank()) {
            // 纯 API Key 身份：网页 HTML 会被当成匿名（关注状态恒为未关注）→ 用 API relationship 读状态；
            // 但 Weasyl 的 follow/ignore 网页接口只认网页会话（login_required 检查 session userid），
            // API Key 身份无法写 → canFollow/canBlock=false（前端隐藏按钮），收藏/取消仍走 API。
            val apiUser = runCatching { apiUser(login, auth, 0L) }.getOrNull() ?: return null
            return ActionState(
                site = this.id,
                id = login,
                following = apiUser.isFollowing,
                canFollow = false,
                blocked = apiUser.isBlocked,
                canBlock = false,
            )
        }
        // Cookie / 匿名：网页画师页的 follow/ignore 表单 action 是当前状态的最可靠来源
        val profile = WxParse.parseProfilePage(fetchHtmlPage("$BASE/~${Http.enc(login)}", auth, 0L).doc)
            ?: return null
        return ActionState(
            site = this.id,
            id = login,
            following = if (cookieAuth) profile.isFollowing else null,
            canFollow = cookieAuth && profile.userId != null && !profile.isSelf,
            blocked = if (cookieAuth) profile.isBlocked else null,
            canBlock = cookieAuth && profile.userId != null && !profile.isSelf,
        )
    }

    private suspend fun interactArtist(login: String, action: String, auth: SiteAuth?): ActionState {
        requireAuth(auth, "关注/拉黑")
        if (auth?.cookie.isNullOrBlank()) {
            // API Key 身份能读状态/收藏，但 /followuser /ignoreuser 只认网页会话（request.userid 来自 session）
            throw ApiException(
                "weasyl_cookie_required",
                "Weasyl 关注/拉黑需要网页登录 Cookie（API Key 只支持收藏等 API 操作）：" +
                    "请到 设置 → 站点账号 → Weasyl 点『网页登录』完成登录后再试",
            )
        }
        val wantFollow = when (action) {
            "follow" -> true
            "unfollow" -> false
            else -> null
        }
        val wantBlock = when (action) {
            "block" -> true
            "unblock" -> false
            else -> null
        }
        if (wantFollow == null && wantBlock == null) {
            throw ApiException("unsupported", "Weasyl 不支持操作：$action")
        }
        // userid 只在网页画师页的 hidden input 里（API user 对象没有 userid）
        val profile = WxParse.parseProfilePage(fetchHtmlPage("$BASE/~${Http.enc(login)}", auth, 0L).doc)
            ?: throw ApiException("weasyl_no_user", "找不到该 Weasyl 用户")
        val userId = profile.userId
            ?: throw ApiException("weasyl_no_user", "Weasyl 画师页没有 userId，无法关注/忽略（页面可能改版）")
        val formAction = when {
            wantFollow == true -> "follow"
            wantFollow == false -> "unfollow"
            wantBlock == true -> "ignore"
            else -> "unignore"
        }
        val url = if (wantFollow != null) "$BASE/followuser" else "$BASE/ignoreuser"
        try {
            postFormWeb(url, mapOf("userid" to userId, "action" to formAction), auth)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            throw friendlyWriteError(e, auth)
        }
        return artistActionState(login, auth)
            ?: ActionState(
                site = this.id,
                id = login,
                following = wantFollow,
                blocked = wantBlock,
                canFollow = true,
                canBlock = true,
            )
    }

    // ------------------------------------------------------------------ 订阅源

    /** NEW：网页「Latest Artwork」（/search?find=submit）按 nextid 游标翻页（官方 API frontpage 无分页）。 */
    private suspend fun latestFeed(tag: String?, page: Int, auth: SiteAuth?): Feed {
        val q = tag?.trim().orEmpty()
        return htmlSearchFeed(q, page, auth, cat = null)
    }

    /** HOT/TOP：网页「Recently Popular」（/popular）。Weasyl 只有近期热门页，没有「历史最高」页/参数。 */
    private suspend fun popularFeed(page: Int, auth: SiteAuth?): Feed {
        if (page > 1) return Feed(site = this.id, items = emptyList(), page = page, hasMore = false)
        val pageObj = fetchHtmlPage("$BASE/popular", auth, LIST_TTL)
        val items = WxParse.parseGrid(pageObj.doc, this.id)
        return Feed(site = this.id, items = items, page = page, hasMore = false)
    }

    /** 搜索/最新/小说共用的 HTML 列表：按 `a[rel=next]` 游标步行到第 N 页。 */
    private suspend fun htmlSearchFeed(query: String, page: Int, auth: SiteAuth?, cat: Int?): Feed {
        var url = WxParse.searchUrl(BASE, query, cat, null)
        var pageObj = fetchHtmlPage(url, auth, LIST_TTL)
        var steps = 1
        while (steps < page.coerceAtLeast(1) && steps < MAX_PAGE_WALK) {
            val next = WxParse.nextPageUrl(pageObj.doc, url) ?: break
            url = next
            pageObj = fetchHtmlPage(url, auth, LIST_TTL)
            steps++
        }
        val items = WxParse.parseGrid(pageObj.doc, this.id)
            .map { if (cat == CAT_LITERARY) it.copy(kind = "story") else it }
        val next = WxParse.nextPageUrl(pageObj.doc, url)
        return Feed(site = this.id, items = items, page = page, hasMore = next != null)
    }

    /**
     * 关注流：官方 API `/api/messages/submissions`（= 关注画师的新投稿通知），按 nexttime 游标翻页。
     * 需要登录；未登录给可操作提示。
     */
    private suspend fun followingFeed(page: Int, auth: SiteAuth?): Feed {
        requireAuth(auth, "关注流")
        var url = "$BASE/api/messages/submissions?count=100"
        var json = getJson(url, auth, LIST_TTL)
        var steps = 1
        while (steps < page.coerceAtLeast(1) && steps < MAX_PAGE_WALK) {
            val nextTime = WxParse.nextTime(json) ?: break
            url = "$BASE/api/messages/submissions?count=100&nexttime=$nextTime"
            json = getJson(url, auth, LIST_TTL)
            steps++
        }
        val items = WxParse.parseApiSubmissions(json, this.id)
        val nextTime = WxParse.nextTime(json)
        return Feed(site = this.id, items = items, page = page, hasMore = nextTime != null)
    }

    /** 收藏流：网页 `/favorites/{login}`（自己 = /api/whoami 的 login）。页面无游标分页 → 仅第一页。 */
    private suspend fun favoritesFeed(page: Int, auth: SiteAuth?): Feed {
        requireAuth(auth, "站点收藏")
        if (page > 1) return Feed(site = this.id, items = emptyList(), page = page, hasMore = false)
        val login = resolveSelfLogin(auth)
            ?: throw ApiException(
                "weasyl_login_required",
                "Weasyl 收藏需要登录：请在设置里保存 API Key，或网页登录后重试（无法识别当前账号）",
            )
        val pageObj = fetchHtmlPage("$BASE/favorites/${Http.enc(login)}", auth, LIST_TTL)
        val items = WxParse.parseGrid(pageObj.doc, this.id)
        return Feed(site = this.id, items = items, page = 1, hasMore = false)
    }

    /** 当前登录用户名：优先 /api/whoami（API Key/Cookie 都支持），缓存 5 分钟。 */
    @Volatile
    private var cachedWho: Triple<String, Long, String?>? = null

    private suspend fun resolveSelfLogin(auth: SiteAuth?): String? {
        val key = auth?.apiKey ?: auth?.cookie
        if (key.isNullOrBlank()) return null
        val cacheKey = key.hashCode().toString() + ":" + key.length
        cachedWho?.let { (k, at, login) ->
            if (k == cacheKey && System.currentTimeMillis() - at < WHO_TTL) return login
        }
        val login = try {
            apiWhoami(auth).first
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        cachedWho = Triple(cacheKey, System.currentTimeMillis(), login)
        return login
    }

    // ------------------------------------------------------------------ 官方 API
    //
    // API 列表项（/api/submissions/frontpage、/api/users/{login}/gallery、/api/messages/submissions）
    // 字段：submitid,title,rating,tags,posted_at,subtype,type,owner,owner_login,media,link
    // 详情（/api/submissions/{id}/view）额外：description,embedlink,folder*,views,favorites,comments,favorited,owner_media
    // 用户（/api/users/{login}/view）：username,full_name,catchphrase,profile_text,media,login_name,
    //   statistics,relationship{follow,ignore,is_self,...},user_info{user_links,...},created_at,recent_submissions

    private suspend fun getJson(url: String, auth: SiteAuth?, ttlMs: Long): JsonObject {
        val text = fetchText(url, auth, json = true, ttlMs = ttlMs)
        return try {
            AppJson.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            throw ApiException("weasyl_format", "Weasyl API 返回异常（可能被 Cloudflare 拦截或站点改版）")
        }
    }

    private suspend fun apiWhoami(auth: SiteAuth?): Pair<String?, String?> {
        val json = getJson("$BASE/api/whoami", auth, 0L)
        val login = json.str("login")
        // WebView/浏览器通道返回 401 时 body 仍是 JSON（{"error":...}），统一转成鉴权错误，
        // 避免把「Key 无效」误判为「站点不可达」。
        if (login.isNullOrBlank() && json["error"] != null) {
            throw ApiException("weasyl_login", "Weasyl 登录已失效或 API Key 无效")
        }
        return login to json.str("userid")
    }

    private suspend fun apiSubmissionJson(sid: String, auth: SiteAuth?, ttlMs: Long = DETAIL_TTL): JsonObject =
        getJson("$BASE/api/submissions/$sid/view", auth, ttlMs)

    private suspend fun apiSubmission(sid: String, auth: SiteAuth?): WxParse.ApiSubmission? {
        val json = runCatching { apiSubmissionJson(sid, auth, DETAIL_TTL) }.getOrNull() ?: return null
        return WxParse.parseApiSubmission(json, sid, this.id)
    }

    private suspend fun apiUser(login: String, auth: SiteAuth?, ttlMs: Long = USER_TTL): WxParse.ApiUser? {
        val json = runCatching { getJson("$BASE/api/users/${Http.enc(login)}/view", auth, ttlMs) }.getOrNull()
            ?: return null
        return WxParse.parseApiUser(json, login)
    }

    /** 画师画廊：官方 API 分页（nextid 游标），返回 (items, hasMore)。 */
    private suspend fun fetchGallery(login: String, page: Int, auth: SiteAuth?): Pair<List<Item>, Boolean> {
        var url = "$BASE/api/users/${Http.enc(login)}/gallery?count=$GALLERY_PAGE"
        var json = getJson(url, auth, LIST_TTL)
        var steps = 1
        while (steps < page.coerceAtLeast(1) && steps < MAX_PAGE_WALK) {
            val nextId = WxParse.nextId(json) ?: break
            url = "$BASE/api/users/${Http.enc(login)}/gallery?count=$GALLERY_PAGE&nextid=$nextId"
            json = getJson(url, auth, LIST_TTL)
            steps++
        }
        val items = WxParse.parseApiSubmissions(json, this.id)
        val hasMore = WxParse.nextId(json) != null
        return items to hasMore
    }

    /** 收藏/取消收藏：POST /api/submissions/{id}/favorite|unfavorite（无 body）。 */
    private suspend fun postApi(url: String, auth: SiteAuth?): String =
        fetchText(url, auth, method = "POST", json = true, ttlMs = 0L)

    /** 关注/忽略：POST /followuser|/ignoreuser，form body（userid + action）。 */
    private suspend fun postFormWeb(url: String, form: Map<String, String>, auth: SiteAuth?): String =
        fetchText(
            url,
            auth,
            method = "POST",
            body = form.entries.joinToString("&") { (k, v) -> Http.enc(k) + "=" + Http.enc(v) },
            json = false,
            ttlMs = 0L,
        )

    // ------------------------------------------------------------------ 网页 HTML

    private data class HtmlPage(val doc: Document, val url: String)

    private suspend fun fetchHtmlPage(url: String, auth: SiteAuth?, ttlMs: Long): HtmlPage {
        val text = fetchText(url, auth, json = false, ttlMs = ttlMs)
        if (WxParse.isBlocked(text)) {
            throw blockedError()
        }
        return HtmlPage(Jsoup.parse(text, url), url)
    }

    // ------------------------------------------------------------------ 统一取数通道
    //
    // 顺序（2026-12 UA 策略修订，见 docs/site-research/weasyl.md §11）：
    //   **OkHttp（App 自报 UA，不伪装浏览器）主通道 → WebView（真实 Chrome 引擎）兜底**。
    //  - OkHttp 伪装 Chrome UA 会被 Weasyl WAF 直接 403（179B text/plain）；换成 App 自报 UA +
    //    精简请求头后，同一出口实测 200/401（HTML/API 全通），本机网络可直连取数。
    //  - WebView 仅在 OkHttp 被 WAF 拦（403/429/503，或 200 但内容是 CF 挑战页）时兜底，
    //    同时继续服务「网页登录抓 Cookie」。
    //  - 站点本地 client（[WxHttp]）：不改全局 Http.client、不影响其它站点。

    private data class WebCacheEntry(val exp: Long, val value: String)

    /** OkHttp / WebView 两个通道共用的 GET 结果缓存（键含凭据指纹，避免串号；拦截内容不缓存）。 */
    private val webCache = java.util.concurrent.ConcurrentHashMap<String, WebCacheEntry>(64)

    /** 测试钩子：强制 WebView 优先（默认 false = OkHttp 主通道，WebView 仅兜底）。 */
    internal var forceBrowserChannel: Boolean = false

    private fun webCacheKey(url: String, auth: SiteAuth?): String =
        url + "|" + (auth?.apiKey?.hashCode() ?: 0) + "|" + (auth?.cookie?.hashCode() ?: 0)

    private suspend fun fetchText(
        url: String,
        auth: SiteAuth?,
        method: String = "GET",
        body: String? = null,
        json: Boolean,
        ttlMs: Long,
    ): String {
        val isGet = method == "GET"
        val cacheKey = if (isGet && ttlMs > 0) webCacheKey(url, auth) else null
        if (cacheKey != null) {
            webCache[cacheKey]?.let { if (it.exp > System.currentTimeMillis()) return it.value }
        }

        // App 自报 UA + 精简请求头（不伪装浏览器）；/api/* 用 JSON Accept；写请求自动带 Origin（Weasyl CSRF 校验）
        val headers = WxHttp.headers(api = json, auth = auth, write = !isGet)

        var lastError: ApiException? = null
        var text: String? = null

        if (forceBrowserChannel) {
            // 单测/调试：强制 WebView 通道（fake Platform 返回 fixtures，不发真实网络）
            text = browserFetchText(url, auth, method, body, headers)
            if (text != null && WxParse.isBlocked(text)) throw blockedError()
        } else {
            // 1) 主通道：OkHttp（App 自报 UA 不会命中「Chrome UA」WAF 规则）
            text = try {
                okhttpFetch(url, auth, method, body, headers)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                lastError = e
                null
            }
            if (text != null && WxParse.isBlocked(text)) {
                // 兜底情形：WAF 用 200 返回挑战/拦截页 → 当作拦截，交给 WebView 再试
                lastError = blockedError()
                text = null
            }
            if (text == null) {
                val e = lastError
                // 非 WAF 类错误（401/404/网络等）直接抛，不额外走 WebView 浪费一次请求
                if (e != null && !isWafBlock(e)) throw e
                // 2) 兜底：WebView（真实 Chrome 引擎；无平台/失败返回 null）
                val viaBrowser = browserFetchText(url, auth, method, body, headers)
                if (viaBrowser != null) {
                    if (WxParse.isBlocked(viaBrowser)) throw blockedError()
                    text = viaBrowser
                }
            }
            if (text == null) throw blockedError()
        }

        val result = text ?: throw blockedError()
        if (cacheKey != null && !WxParse.isBlocked(result)) {
            val now = System.currentTimeMillis()
            if (webCache.size > 512) webCache.entries.removeIf { it.value.exp < now }
            webCache[cacheKey] = WebCacheEntry(now + ttlMs, result)
        }
        return result
    }

    /** WAF 拦截类错误：可回退 WebView 再试；其它错误（401/404/网络等）不回退。 */
    private fun isWafBlock(e: ApiException?): Boolean =
        e != null &&
            (e.code == "http_403" || e.code == "http_429" || e.code == "http_503" || e.code == "weasyl_blocked")

    /** OkHttp 单次取数（GET/POST）；非 2xx 抛 http_<code>。 */
    private suspend fun okhttpFetch(
        url: String,
        auth: SiteAuth?,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): String = retryOnce(auth) {
        Http.throttle(HOST, 700)
        if (method == "GET") {
            WxHttp.execute(WxHttp.request(url, headers, cookie = cookieOf(auth)))
        } else {
            val formBody = (body ?: "").toRequestBody("application/x-www-form-urlencoded".toMediaType())
            val req = WxHttp.request(url, headers, method = method, body = formBody, cookie = cookieOf(auth))
            val (code, text) = WxHttp.executeRaw(req)
            if (code !in 200..299) throw ApiException("http_$code", "HTTP $code ${req.url}")
            text
        }
    }

    /** WebView 通道（真实 Chrome 引擎）；无平台/失败返回 null。Cookie 由 WebViewFetcher 写 CookieManager。 */
    private suspend fun browserFetchText(
        url: String,
        auth: SiteAuth?,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): String? {
        val browserHeaders = LinkedHashMap(headers)
        auth?.cookie?.takeIf { it.isNotBlank() }?.let { browserHeaders["Cookie"] = it }
        return try {
            Platforms.browserFetch(url, method, body, browserHeaders)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ 请求基础

    private fun hasAuth(auth: SiteAuth?): Boolean =
        auth != null && (!auth.cookie.isNullOrBlank() || !auth.apiKey.isNullOrBlank())

    private fun cookieOf(auth: SiteAuth?): String? = auth?.cookie?.takeIf { it.isNotBlank() }

    private fun requireAuth(auth: SiteAuth?, what: String) {
        if (!hasAuth(auth)) {
            throw ApiException(
                "weasyl_login_required",
                "Weasyl $what 需要登录：请在 设置 → 站点账号 → Weasyl 保存 API Key（weasyl.com → Settings → " +
                    "Manage API Keys 生成），或点网页登录后重试",
            )
        }
    }

    private fun friendly(e: ApiException): String = when {
        e.code == "http_403" || e.code == "http_429" || e.code == "weasyl_blocked" -> blockedMessage()
        e.code == "http_401" -> "Weasyl 登录已失效或 API Key 无效，请到设置里重新保存"
        else -> e.message ?: "Weasyl 请求失败"
    }

    private fun friendlyWriteError(e: ApiException, auth: SiteAuth?): Throwable {
        if (e.code == "http_403" && !hasAuth(auth)) {
            return ApiException("weasyl_login_required", "Weasyl 该操作需要登录：请先保存 API Key 或网页登录")
        }
        if (e.code == "http_401") {
            return ApiException(
                "weasyl_login_required",
                "Weasyl 登录已失效（HTTP 401）：请重新保存 API Key 或网页登录后再试",
            )
        }
        return when {
            e.code.startsWith("http_4") || e.code == "weasyl_blocked" -> {
                ApiException("weasyl_write_failed", "Weasyl 操作失败：${friendly(e)}")
            }
            else -> e
        }
    }

    private fun blockedError(): ApiException = ApiException("weasyl_blocked", blockedMessage())

    private fun blockedMessage(): String =
        "Weasyl 拦截了本机请求（Cloudflare 反滥用规则，常见于数据中心/代理 IP）：" +
            "请换手机蜂窝数据或普通 Wi-Fi 后重试；持续失败请稍后再试"

    private suspend fun retryOnce(auth: SiteAuth?, block: suspend () -> String): String = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        if (e.code == "http_401" || e.code == "http_403" || e.code == "http_429") throw e
        delay(900)
        block()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        delay(900)
        try {
            block()
        } catch (e2: CancellationException) {
            throw e2
        } catch (e2: Exception) {
            throw when (e2) {
                is ApiException -> e2
                else -> ApiException("weasyl_network", "Weasyl 网络请求失败：${e2.message ?: "连接异常"}")
            }
        }
    }

    companion object {
        /**
         * App 自报 UA（**明确非浏览器**）。站点主站与 **cdn.weasyl.com 图片 CDN** 共用同一套
         * Cloudflare WAF 规则：伪装 Chrome/Mozilla 的 UA（包括全局 `Http.UA`）一律 403，
         * 只有这种自报身份的 UA 才放行（2026-12 真机实测，见 docs/site-research/weasyl.md §11）。
         *
         * 公共常量：:core 的 ImageProxy 与 app2 的 native 图片加载都引用它，避免两处各写一份漂移。
         */
        const val USER_AGENT = "FurHub/3.3 (Android; +https://github.com/furhub) Weasyl-Client"

        internal const val BASE = "https://www.weasyl.com"
        private const val HOST = "www.weasyl.com"
        private const val LIST_TTL = 120_000L
        private const val DETAIL_TTL = 300_000L
        private const val USER_TTL = 300_000L
        private const val WHO_TTL = 300_000L
        private const val GALLERY_PAGE = 60
        private const val MAX_PAGE_WALK = 10
        /** 分类：2000 = Literary Artwork（Weasyl NOVEL 用）。 */
        internal const val CAT_LITERARY = 2000
    }
}

// ====================================================================== 站点本地 HTTP 通道（仅 Weasyl）

/**
 * Weasyl **站点本地** 的 OkHttp 通道：独立 client（不改全局 `Http.client`、不影响其它站点），
 * 请求头用 **App 自报 UA + 精简头**，不伪装浏览器。
 *
 * 背景（2026-12 实测，docs/site-research/weasyl.md §10–§11）：
 *  - Weasyl 前置 Cloudflare 对来自数据中心/代理出口的「Chrome 浏览器伪装流量」返回 179 字节
 *    `block targeting abusive traffic` 的 403；把 TLS/HTTP2 指纹硬化成 Chrome 也一样被拦（§10）。
 *  - 同一出口下，改成 **App 自报的非浏览器 UA**（`FurHub/3.3 …`）立刻 200：HTML 页面、
 *    `/api/version` 都通，`/api/whoami` 无 Key 返回 401 JSON —— WAF 放行「已表明身份的 API 客户端」（§11）。
 *  - 因此这里不再发 sec-ch-ua / sec-fetch-* / upgrade-insecure-requests / priority 等浏览器专属头，
 *    只保留 UA、Accept、Accept-Language（写请求由调用方加 Origin；有 API Key 时加 X-Weasyl-API-Key），
 *    避免再次命中「Chrome UA」规则。TLS 用 OkHttp 默认（App UA 不需要浏览器 TLS 指纹）。
 */
internal object WxHttp {
    /**
     * App 自报 UA：**明确非浏览器**（不声称 Chrome/Mozilla），带 App 名/版本/平台/联系方式，
     * 便于站点识别与联系。改动前请确认与 docs/site-research/weasyl.md §11 的实测结论一致。
     *
     * 与 [WeasylSite.USER_AGENT] 共用同一个常量（ImageProxy / app2 图片加载也引用它）：
     * cdn.weasyl.com 图片 CDN 同样会 403 浏览器 UA。
     */
    const val UA = WeasylSite.USER_AGENT

    /** 站点独立 client：不共享全局 Http.client；TLS/超时用 OkHttp 默认（与全局 client 配置一致）。 */
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * 精简请求头（不伪装浏览器）。
     * api=false：网页 HTML（Accept text/html）；api=true：`/api/…`（Accept JSON）。
     * write=true（非 GET）：补 `Origin`（Weasyl CSRF = Origin 校验；GET 不需要，避免多余的跨域信号）。
     */
    fun headers(api: Boolean, auth: SiteAuth?, write: Boolean = false): LinkedHashMap<String, String> =
        LinkedHashMap<String, String>().apply {
            put("user-agent", UA)
            put(
                "accept",
                if (api) {
                    "application/json, text/plain, */*"
                } else {
                    "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                },
            )
            put("accept-language", "en-US,en;q=0.9")
            if (write) put("Origin", WeasylSite.BASE)
            if (!auth?.apiKey.isNullOrBlank()) put("X-Weasyl-API-Key", auth.apiKey)
        }

    /** 组装请求（顺序保留）；Cookie 单独走头（OkHttp 不共享全局 CookieJar）。 */
    fun request(
        url: String,
        headers: Map<String, String>,
        method: String = "GET",
        body: RequestBody? = null,
        cookie: String? = null,
    ): Request {
        val b = Request.Builder().url(url)
        for ((k, v) in headers) b.header(k, v)
        if (!cookie.isNullOrBlank()) b.header("Cookie", cookie)
        return b.method(method, body).build()
    }

    /** 可取消执行（协程取消 → cancel OkHttp Call）；返回 2xx body 文本，非 2xx 抛 http_<code>。 */
    suspend fun execute(req: Request): String = suspendCancellableCoroutine { cont ->
        val call = client.newCall(req)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(c: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(ApiException("network", e.message ?: "网络错误"))
            }

            override fun onResponse(c: Call, response: Response) {
                try {
                    response.use { resp ->
                        val text = resp.body?.string() ?: ""
                        if (!resp.isSuccessful) {
                            cont.resumeWithException(
                                ApiException(
                                    "http_${resp.code}",
                                    "HTTP ${resp.code} ${req.url.host}${req.url.encodedPath}",
                                )
                            )
                        } else {
                            cont.resume(text)
                        }
                    }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }

    /** 可取消原始请求：返回 (状态码, body 文本)，不因非 2xx 抛错。 */
    suspend fun executeRaw(req: Request): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        val call = client.newCall(req)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(c: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(ApiException("network", e.message ?: "网络错误"))
            }

            override fun onResponse(c: Call, response: Response) {
                try {
                    response.use { cont.resume(it.code to (it.body?.string() ?: "")) }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }
}

// ====================================================================== 解析器

/**
 * Weasyl 解析器（独立 internal object 便于 fixtures 单测）。
 *
 * 实测页面结构（2026-12，见 docs/site-research/weasyl.md）：
 * - 列表：`ul.thumbnail-grid > li.item > figure.thumb`：
 *   `a.thumb-bounds[href=/~user/submissions/{id}/{slug}] > img`、
 *   `h6.title a` 标题、`p.byline a.username` 作者。
 * - 分页：`<a rel="next" href="...&nextid=...">` / `<a id="search-next">` / `#search-back`。
 * - 详情页：`h1#detail-title`、`#detail-art img`、`#db-user .avatar img`、
 *   `#detail-description .formatted-content`、`#di-info dl`（Views/Comments/Favorites/Rating/Category）、
 *   `ul.tags a.tag`、`#submission-favorite-form input[name=action]`（favorite/unfavorite）。
 * - 评论：`div#detail_comments.comments > ul > li > div.comment[id=cid{id}][data-id]`，
 *   回复是注释节点内部嵌套的 `<ul>` → 递归得 parentId/depth；头像 `a.avatar img`。
 * - 画师页：`#user-info .avatar img`、`h2.username`、`#user-id`、
 *   `form[name=followuser] input[name=action]`（follow/unfollow）、
 *   `form[name=ignoreuser] input[name=action]`（ignore/unignore）、`input[name=userid]`、
 *   `#user-stats dl`（Pageviews/Followers/...）、`#user-profile .formatted-content` 简介、
 *   `#user-contact dl` 外链、`#user-nav .user-nav-count`。
 */
internal object WxParse {
    // ---------------------------------------------------------------- 通用

    private val SUBMISSION_HREF = Regex("""/~([^/"'?]+)/submissions/(\d+)(?:/([^"'?#]*))?""")

    /** id 可能是 "2636502"、"https://www.weasyl.com/submission/2636502/slug" 或 "/submission/2636502"。 */
    fun submitId(raw: String?): String? {
        val v = raw?.trim()?.substringBefore('?')?.substringBefore('#') ?: return null
        if (v.isEmpty()) return null
        if (v.all { it.isDigit() }) return v.takeIf { it.length <= 12 }
        val m = Regex("""/submission/(\d{1,12})(?:/|$)""").find(v)
            ?: Regex("""/submissions/(\d{1,12})(?:/|$)""").find(v)
        return m?.groupValues?.get(1)
    }

    /** 画师名：接受 "fiz"、"/~fiz"、"~fiz"、"https://www.weasyl.com/~fiz"。 */
    fun loginName(raw: String?): String? {
        var v = raw?.trim().orEmpty()
        if (v.isEmpty()) return null
        val idx = v.indexOf("/~")
        if (idx >= 0) v = v.substring(idx + 2)
        v = v.trimStart('~').substringBefore('/').substringBefore('?').substringBefore('#').trim()
        if (v.isEmpty() || v.length > 40) return null
        if (!v.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) return null
        // 纯数字不是合法 login name（避免把投稿 id 当画师）
        if (v.all { it.isDigit() }) return null
        return v
    }

    fun absUrl(raw: String?): String? {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty()) return null
        return when {
            v.startsWith("//") -> "https:$v"
            v.startsWith("/") -> "https://www.weasyl.com$v"
            else -> v
        }
    }

    /** Cloudflare 反滥用文本块 / JS 挑战页（本机 recon 里遇到的两类拦截）。 */
    fun isBlocked(html: String): Boolean {
        if (html.isBlank()) return false
        return html.contains("block targeting abusive traffic") ||
            html.contains("Just a moment") ||
            html.contains("_cf_chl_opt") ||
            html.contains("id=\"challenge-error-text\"")
    }

    /** Weasyl 评级 → 统一值：general→safe / moderate·mature→questionable / explicit→explicit。 */
    fun rating(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        "general" -> "safe"
        "moderate", "mature" -> "questionable"
        "explicit" -> "explicit"
        else -> normRating(raw)
    }

    /** subtype + 文件名/embedlink → 统一 kind。 */
    fun kind(read: JsonObject? = null): String {
        val subtype = read?.str("subtype")?.lowercase()
        val embed = read?.str("embedlink")
        val fileName = read?.str("filename") ?: read?.str("file_name") ?: ""
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when {
            subtype == "literary" -> "story"
            subtype == "multimedia" || !embed.isNullOrBlank() -> if (isVideoExt(ext) || !embed.isNullOrBlank()) "video" else "image"
            ext in VIDEO_EXTS -> "video"
            else -> "image"
        }
    }

    private val VIDEO_EXTS = setOf("mp4", "webm", "mov", "m4v", "swf", "avi", "mkv")

    fun isVideoExt(ext: String): Boolean = ext.lowercase() in VIDEO_EXTS

    /**
     * API media 键名随版本变化（实测 2026-12 同页面会出现 "thumbnail-generated"/"thumbnail-generated-webp"/
     * "thumbnail-custom"/"thumbnail"），按优先级取第一个非空 URL。
     */
    fun mediaUrl(media: JsonObject?, vararg names: String): String? {
        if (media == null) return null
        for (name in names) {
            val arr = (media[name] as? JsonArray) ?: continue
            for (el in arr) {
                val obj = el as? JsonObject ?: continue
                obj.str("url")?.takeIf { it.isNotBlank() }?.let { return absUrl(it) }
            }
        }
        return null
    }

    /** 详情媒体链接数组（多图/多页：media["submission"] 每一项都是一页）。 */
    fun mediaUrls(media: JsonObject?, name: String): List<String> {
        val arr = (media?.get(name) as? JsonArray) ?: return emptyList()
        return arr.mapNotNull { (it as? JsonObject)?.str("url")?.let { u -> absUrl(u) } }
    }

    /** `posted_at`（ISO8601，可能带 +00:00）→ epoch millis。 */
    fun postedAt(raw: String?): Long? = when {
        raw.isNullOrBlank() -> null
        else -> epochOf(raw) ?: epochOf(raw.replace("+00:00", "Z"))
    }

    fun htmlToText(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var s = html
        s = Regex("(?is)<(script|style)[^>]*>.*?</\\1>").replace(s, " ")
        s = Regex("(?i)<br\\s*/?>").replace(s, "\n")
        s = Regex("(?i)</(p|div|li|tr|h[1-6]|blockquote|hr)>").replace(s, "\n\n")
        s = Regex("(?s)<[^>]+>").replace(s, "")
        s = org.jsoup.parser.Parser.unescapeEntities(s, false)
        s = s.replace('\u00a0', ' ')
        s = s.lines().joinToString("\n") { it.trim() }
        s = Regex("\n{3,}").replace(s, "\n\n")
        return s.trim()
    }

    // ---------------------------------------------------------------- 列表（HTML）

    /** 网页缩略图网格 → Item（无评分/标签/统计：网格不提供这些字段，前端显示 —）。 */
    fun parseGrid(doc: Document, site: String): List<Item> {
        val figures = doc.select("ul.thumbnail-grid li.item figure.thumb")
            .ifEmpty { doc.select("ul.thumbnail-grid li.item") }
            .ifEmpty { doc.select("li.item figure.thumb") }
        return figures.mapNotNull { fig -> parseGridFigure(fig, site) }
    }

    fun parseGridFigure(fig: Element, site: String): Item? {
        val link = fig.selectFirst("a.thumb-bounds")
            ?: fig.selectFirst("figcaption h6 a")
            ?: fig.selectFirst("h6 a")
            ?: fig.selectFirst("a[href*=/submissions/]")
            ?: return null
        val href = link.attr("href")
        val m = SUBMISSION_HREF.find(href) ?: return null
        val login = m.groupValues[1].ifBlank { null }
        val sid = m.groupValues[2]
        val img = fig.selectFirst("img")
        val thumb = absUrl(img?.attr("src"))
        val w = img?.attr("width")?.toIntOrNull()
        val h = img?.attr("height")?.toIntOrNull()
        // 画廊/收藏页会在缩略图上标注评级（span.rating general|mature|moderate|explicit）；搜索/首页没有
        val ratingToken = fig.selectFirst("span.rating")?.classNames()
            ?.firstOrNull { it in setOf("general", "moderate", "mature", "explicit") }
        val titleEl = fig.selectFirst("h6.title")
        val title = titleEl?.text()?.trim()?.ifBlank { null }
            ?: titleEl?.attr("title")?.trim()?.ifBlank { null }
        // 画师页 recent 网格没有 byline（thumb-no-byline），作者用链接里的 login
        val byline = fig.selectFirst("p.byline a.username")
        val authorName = byline?.text()?.trim()?.ifBlank { null } ?: login
        val authorLogin = byline?.attr("href")?.let { h2 ->
            Regex("""/~([^/"'?]+)""").find(h2)?.groupValues?.get(1)
        } ?: login
        if (title == null && thumb == null) return null
        return Item(
            site = site,
            id = sid,
            url = "https://www.weasyl.com/submission/$sid" + (m.groupValues[3].takeIf { it.isNotBlank() }?.let { "/$it" } ?: ""),
            title = title,
            author = authorName?.let {
                Author(
                    name = it,
                    id = authorLogin,
                    url = authorLogin?.let { l -> "https://www.weasyl.com/~$l" },
                )
            },
            thumbnail = img(site, thumb),
            preview = img(site, thumb),
            width = w?.takeIf { it > 0 },
            height = h?.takeIf { it > 0 },
            rating = rating(ratingToken),
            kind = "image",
        )
    }

    /** 下一页 URL：详情/列表页通用 `a[rel=next]`，搜索页还带 `#search-next`。 */
    fun nextPageUrl(doc: Document, currentUrl: String): String? {
        val candidates = listOf(
            "a[rel=next]",
            "#search-next",
            "nav#search-nav a[rel=next]",
            "nav.pages-layout-split a[rel=next]",
        )
        for (sel in candidates) {
            val a = doc.selectFirst(sel) ?: continue
            val href = a.attr("href").trim()
            if (href.isBlank()) continue
            return absUrl(href)
        }
        return null
    }

    // ---------------------------------------------------------------- 详情（HTML）

    class ParsedSubmissionPage(
        val item: Item,
        val descriptionHtml: String?,
        val descriptionText: String?,
        val images: List<ImageRef>,
        val sources: List<String>,
        val comments: List<Comment>,
        val literaryText: String?,
        val hasFavoriteForm: Boolean,
        val faved: Boolean?,
        val commentCount: Int?,
        val favCount: Int?,
        val viewCount: Int?,
    )

    fun parseSubmissionPage(doc: Document): ParsedSubmissionPage? {
        val titleEl = doc.selectFirst("h1#detail-title") ?: return null
        val authorA = titleEl.selectFirst("a.username")
        val authorLogin = authorA?.attr("href")?.let { h ->
            Regex("""/~([^/"'?]+)""").find(h)?.groupValues?.get(1)
        } ?: authorA?.text()?.trim()
        val authorDisplay = authorA?.text()?.trim()?.ifBlank { null }
        val avatars = doc.selectFirst("#db-user a.avatar img")?.attr("src")
            ?: doc.selectFirst("#db-user .avatar img")?.attr("src")
        val sid = submitId(doc.selectFirst("form#submission-favorite-form input[name=submitid]")?.attr("value"))
            ?: submitId(doc.selectFirst("link[rel=canonical]")?.attr("href"))
            ?: ""

        // 图片（视觉投稿）：#detail-art 里的大图链接 + 容器内多页缩略图
        val images = mutableListOf<ImageRef>()
        val sources = mutableListOf<String>()
        val detailArt = doc.selectFirst("#detail-art")
        val mainA = detailArt?.select("a[href]")?.firstOrNull { it.selectFirst("img") != null }
        val mainImg = detailArt?.selectFirst("img")
        val fullRaw = absUrl(mainA?.attr("href")) ?: absUrl(mainImg?.attr("src"))
        val thumbRaw = absUrl(mainImg?.attr("src"))
        val w = mainImg?.attr("width")?.toIntOrNull()?.takeIf { it > 0 }
        val h = mainImg?.attr("height")?.toIntOrNull()?.takeIf { it > 0 }
        if (fullRaw != null) {
            images.add(
                ImageRef(
                    thumbnail = img("weasyl", thumbRaw),
                    sample = img("weasyl", thumbRaw),
                    // cdn.weasyl.com 的 WAF 会 403 浏览器 UA：原图也必须走 /img 代理，
                    // 让代理补站点 UA/Referer，否则详情大图/查看器直连会加载失败。
                    full = img("weasyl", fullRaw) ?: fullRaw,
                    width = w,
                    height = h,
                )
            )
        }
        // 下载链接（非图片文件 → sources）
        for (a in doc.select("#detail-actions a[download], #detail-art-text a[href]")) {
            val href = absUrl(a.attr("href")) ?: continue
            if (href.startsWith("http") && sources.none { it == href } && (fullRaw == null || href != fullRaw)) {
                sources.add(href)
            }
        }
        // 文学类正文（inline text 投稿在 #detail-art-text 里；PDF 类只有下载链接）
        val literaryEl = doc.selectFirst("#detail-art-text .formatted-content")
            ?: doc.selectFirst("#detail-art-text")
        val literaryText = literaryEl?.let { el ->
            val text = htmlToText(el.html())
            // 只有「View PDF / Download」按钮时 htmlToText 会只剩按钮文案 → 不算正文
            text.takeIf { it.length >= 200 && !text.startsWith("View PDF") }
        }
        val descEl = doc.selectFirst("#detail-description .formatted-content")
        val descriptionHtml = descEl?.html()?.takeIf { it.isNotBlank() }
        val descriptionText = htmlToText(descriptionHtml).takeIf { it.isNotBlank() }

        // 统计：dl 里 Views/Comments/Favorites/Rating/Category
        val stats = HashMap<String, String>()
        for (dt in doc.select("#di-info dl dt")) {
            val key = dt.text().trim().trimEnd(':')
            val dd = dt.nextElementSibling() ?: continue
            if (dd.tagName() == "dd") stats[key] = dd.text().trim()
        }
        val viewCount = stats["Views"]?.replace(Regex("[^0-9]"), "")?.toIntOrNull()
        val commentCount = stats["Comments"]?.replace(Regex("[^0-9]"), "")?.toIntOrNull()
        val favCount = stats["Favorites"]?.replace(Regex("[^0-9]"), "")?.toIntOrNull()
        val ratingRaw = stats["Rating"]
        val categoryRaw = stats["Category"]
        val kind = when {
            categoryRaw?.contains("Literary", true) == true -> "story"
            categoryRaw?.contains("Multimedia", true) == true -> "video"
            else -> "image"
        }
        val tags = doc.select("ul.tags a.tag").mapNotNull { it.text().trim().ifBlank { null } }.distinct()
        val postedAt = doc.selectFirst("#db-user time[datetime]")?.attr("datetime")
        val favAction = doc.selectFirst("form#submission-favorite-form input[name=action]")?.attr("value")
        val hasFavoriteForm = doc.selectFirst("form#submission-favorite-form") != null
        val faved = when (favAction?.lowercase()) {
            "favorite" -> false
            "unfavorite" -> true
            else -> null
        }
        val comments = parseComments(doc)
        val item = Item(
            site = "weasyl",
            id = sid,
            url = if (sid.isBlank()) "" else "https://www.weasyl.com/submission/$sid",
            title = run {
                val own = titleEl.textNodes().joinToString(" ") { it.text().trim() }
                    .replace(Regex("""\s+"""), " ").trim()
                own.ifBlank { null }
            },
            author = authorDisplay?.let {
                Author(
                    name = it,
                    id = authorLogin,
                    url = authorLogin?.let { l -> "https://www.weasyl.com/~$l" },
                    avatar = img("weasyl", avatars),
                )
            },
            thumbnail = img("weasyl", thumbRaw),
            preview = img("weasyl", thumbRaw),
            width = w,
            height = h,
            rating = rating(ratingRaw),
            tags = tags,
            favCount = favCount,
            commentCount = commentCount,
            viewCount = viewCount,
            pageCount = images.size.coerceAtLeast(1),
            createdAt = postedAt(postedAt),
            kind = kind,
            excerpt = descriptionText?.take(500),
        )
        return ParsedSubmissionPage(
            item = item,
            descriptionHtml = descriptionHtml,
            descriptionText = descriptionText,
            images = images,
            sources = sources,
            comments = comments,
            literaryText = literaryText,
            hasFavoriteForm = hasFavoriteForm,
            faved = faved,
            commentCount = commentCount,
            favCount = favCount,
            viewCount = viewCount,
        )
    }

    /**
     * 评论楼中楼：`div#detail_comments.comments > ul > li > div.comment`，回复是嵌套 `<ul>`。
     * 递归展开成扁平列表（父评论先于子评论），parentId=父评论 id、depth 从 0 递增。
     */
    fun parseComments(doc: Document): List<Comment> {
        val root = doc.selectFirst("div#detail_comments.comments")
            ?: doc.selectFirst("div.comments")
            ?: return emptyList()
        val out = ArrayList<Comment>()
        val topUl = root.children().firstOrNull { it.tagName() == "ul" }
            ?: root.selectFirst("ul") ?: return emptyList()
        fun walk(ul: Element, parentId: String?, depth: Int) {
            for (li in ul.children().filter { it.tagName() == "li" }) {
                val c = li.children().firstOrNull { it.tagName() == "div" && it.hasClass("comment") }
                    ?: li.selectFirst("div.comment")
                if (c != null) {
                    val cid = c.attr("data-id").ifBlank { c.id().removePrefix("cid") }.takeIf { it.isNotBlank() }
                    val authorA = c.selectFirst("p.byline a.username") ?: c.selectFirst("a.avatar")
                    val display = c.selectFirst("p.byline a.username")?.text()?.trim()?.ifBlank { null }
                    val handle = (c.selectFirst("p.byline a.username")?.attr("href")
                        ?: c.selectFirst("a.avatar")?.attr("href"))?.let { href ->
                        Regex("""/~([^/"'?]+)""").find(href)?.groupValues?.get(1)
                    }
                    val avatar = absUrl(c.selectFirst("a.avatar img")?.attr("src"))
                    val text = htmlToText(c.selectFirst(".formatted-content")?.html())
                    val createdAt = postedAt(c.selectFirst("p.byline time[datetime]")?.attr("datetime"))
                    if (text.isNotBlank() || display != null) {
                        out.add(
                            Comment(
                                id = cid ?: "",
                                author = (display ?: handle)?.let {
                                    Author(
                                        name = it,
                                        id = handle,
                                        url = handle?.let { h -> "https://www.weasyl.com/~$h" },
                                        avatar = img("weasyl", avatar),
                                    )
                                },
                                text = text,
                                createdAt = createdAt,
                                parentId = parentId,
                                depth = depth,
                            )
                        )
                    }
                    val childUl = li.children().firstOrNull { it.tagName() == "ul" }
                    if (childUl != null) walk(childUl, cid, depth + 1)
                } else {
                    // 没有直接 comment 节点时继续向下找（嵌套结构容错）
                    for (child in li.children()) {
                        if (child.tagName() == "ul") walk(child, parentId, depth)
                    }
                }
            }
        }
        walk(topUl, null, 0)
        return out
    }

    // ---------------------------------------------------------------- 画师页（HTML）

    class ParsedProfile(
        val loginName: String,
        val displayName: String,
        val avatarUrl: String?,
        val userId: String?,
        val bio: String,
        val stats: Map<String, String>,
        val links: List<NamedLink>,
        val isFollowing: Boolean?,
        val isBlocked: Boolean?,
        val isSelf: Boolean,
    )

    fun parseProfilePage(doc: Document): ParsedProfile? {
        val nameEl = doc.selectFirst("h2.username") ?: doc.selectFirst("span.avatar a")
        val login = doc.selectFirst("#user-actions form[name=followuser] input[name=userid]")?.attr("value")
        val displayName = nameEl?.text()?.trim()?.ifBlank { null }
        val avatarHref = doc.selectFirst("#user-info span.avatar a")?.attr("href")
            ?: doc.selectFirst("#user-info .avatar a")?.attr("href")
        val canonical = doc.selectFirst("link[rel=canonical]")?.attr("href")
        val loginFinal = loginName(avatarHref) ?: loginName(canonical) ?: loginName(displayName) ?: return null
        val avatar = absUrl(doc.selectFirst("#user-info span.avatar img")?.attr("src"))
            ?: absUrl(doc.selectFirst("#user-info .avatar img")?.attr("src"))
        val userId = doc.selectFirst("#user-actions form[name=followuser] input[name=userid]")?.attr("value")
            ?: doc.selectFirst("form[name=followuser] input[name=userid]")?.attr("value")
            ?: doc.selectFirst("form[name=ignoreuser] input[name=userid]")?.attr("value")
        val bioHtml = doc.selectFirst("#user-profile .formatted-content")?.html()
            ?: doc.selectFirst("#user-profile")?.html()
        val bio = htmlToText(bioHtml)
        val stats = linkedMapOf<String, String>()
        for (dt in doc.select("#user-stats dl dt")) {
            val key = dt.text().replace(Regex("[^0-9]"), "")
            val dd = dt.nextElementSibling() ?: continue
            if (dd.tagName() == "dd" && key.isNotBlank()) {
                val label = dd.text().trim()
                if (label.isNotBlank()) stats[label] = key
            }
        }
        doc.selectFirst("#user-stats time[datetime]")?.attr("datetime")?.let { iso ->
            postedAt(iso)?.let { stats["加入"] = java.time.Instant.ofEpochMilli(it).toString().substring(0, 10) }
        }
        doc.selectFirst("#user-id h4")?.text()?.let { h4 ->
            val parts = h4.split("/").map { it.trim() }.filter { it.isNotBlank() }
            if (parts.size >= 3) {
                parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { stats["年龄"] = it }
                parts.getOrNull(2)?.takeIf { it.isNotBlank() }?.let { stats["性别"] = it }
                parts.getOrNull(3)?.takeIf { it.isNotBlank() }?.let { stats["位置"] = it }
            }
        }
        // 外链：#user-contact dl dt/dd（值可能是文本或 <a href>）
        val links = mutableListOf<NamedLink>()
        for (dt in doc.select("#user-contact dl dt")) {
            val label = dt.text().trim()
            val dd = dt.nextElementSibling() ?: continue
            if (dd.tagName() != "dd") continue
            val href = absUrl(dd.selectFirst("a[href]")?.attr("href"))
            val value = dd.selectFirst("a[href]")?.text()?.trim() ?: dd.text().trim()
            if (label.isNotBlank() && (href != null || value.isNotBlank())) {
                links.add(NamedLink(label, href ?: value))
            }
        }
        val followAction = doc.selectFirst("form[name=followuser] input[name=action]")?.attr("value")
        val ignoreAction = doc.selectFirst("form[name=ignoreuser] input[name=action]")?.attr("value")
        val isFollowing = when (followAction?.lowercase()) {
            "follow" -> false
            "unfollow" -> true
            else -> null
        }
        val isBlocked = when (ignoreAction?.lowercase()) {
            "ignore" -> false
            "unignore" -> true
            else -> null
        }
        val isSelf = doc.selectFirst("form[name=followuser]") == null && userId != null
        return ParsedProfile(
            loginName = loginFinal,
            displayName = displayName ?: loginFinal,
            avatarUrl = avatar,
            userId = userId,
            bio = bio,
            stats = stats,
            links = links.take(16),
            isFollowing = isFollowing,
            isBlocked = isBlocked,
            isSelf = isSelf,
        )
    }

    // ---------------------------------------------------------------- 官方 API JSON

    class ApiSubmission(
        val item: Item,
        val descriptionHtml: String?,
        val descriptionText: String?,
        val images: List<ImageRef>,
        val sources: List<String>,
        val comments: List<Comment>,
        val embedLink: String?,
    )

    /** 单个 submission JSON（/api/submissions/{id}/view）→ Item 等。 */
    fun parseApiSubmission(json: JsonObject, fallbackId: String, site: String): ApiSubmission? {
        val sid = json.int("submitid")?.toString() ?: json.str("submitid") ?: fallbackId
        if (sid.isBlank()) return null
        val media = json["media"] as? JsonObject
        val ownerMedia = json["owner_media"] as? JsonObject
        val owner = json.str("owner")?.trim()?.ifBlank { null }
        val ownerLogin = json.str("owner_login")?.trim()?.ifBlank { null }
        val link = json.str("link") ?: "https://www.weasyl.com/submission/$sid"
        val thumb = mediaUrl(
            media,
            "thumbnail-generated-webp", "thumbnail-generated", "thumbnail-custom",
            "thumbnail", "thumbnail-source", "cover",
        ) ?: mediaUrl(media, "submission")
        val preview = mediaUrl(media, "cover", "submission") ?: thumb
        val avatar = mediaUrl(ownerMedia, "avatar", "banner")
        val kind = kind(json)
        val tags = json.strList("tags")
        val descriptionHtml = json.str("description")?.takeIf { it.isNotBlank() }
        val descriptionText = htmlToText(descriptionHtml).takeIf { it.isNotBlank() }
        val embed = json.str("embedlink")?.takeIf { it.isNotBlank() }
        val images = mutableListOf<ImageRef>()
        val sources = mutableListOf<String>()
        // 注意：cdn.weasyl.com 对「浏览器 UA」直接 403（Cloudflare），所有要显示的媒体都必须走
        // img() 代理（/img?s=weasyl&u=…），由 ImageProxy / app2 ResolvedImage 统一补 App UA。
        // 只在「原站打开」里出现的 embedlink/下载链接保持裸 URL（交给浏览器/系统打开，不经图片代理）。
        if (kind == "video") {
            embed?.let { sources.add(it) }
            val direct = mediaUrls(media, "submission").firstOrNull()
            if (direct != null) {
                sources.add(direct)
                // 直链视频（mp4/webm）也放进 images：播放器首帧/取流都通过 /img 代理，
                // 直连 cdn.weasyl.com 会被 UA 规则 403（真机实测）。
                images.add(
                    ImageRef(
                        thumbnail = img(site, thumb),
                        sample = img(site, preview),
                        full = img(site, direct) ?: direct,
                    )
                )
            }
        } else {
            val submissionUrls = mediaUrls(media, "submission")
            if (submissionUrls.isEmpty()) {
                thumb?.let {
                    images.add(
                        ImageRef(
                            thumbnail = img(site, it),
                            sample = img(site, preview),
                            full = img(site, it) ?: it,
                        )
                    )
                }
            } else {
                for (u in submissionUrls) {
                    images.add(
                        ImageRef(
                            thumbnail = img(site, thumb),
                            sample = img(site, preview),
                            full = img(site, u) ?: u,
                        )
                    )
                }
            }
        }
        val item = Item(
            site = site,
            id = sid,
            url = link,
            title = json.str("title"),
            author = owner?.let {
                Author(
                    name = it,
                    id = ownerLogin,
                    url = ownerLogin?.let { l -> "https://www.weasyl.com/~$l" },
                    avatar = img(site, avatar),
                )
            },
            thumbnail = img(site, thumb),
            preview = img(site, preview),
            rating = rating(json.str("rating")),
            tags = tags,
            favCount = json.int("favorites"),
            commentCount = json.int("comments"),
            viewCount = json.int("views"),
            pageCount = images.size.coerceAtLeast(1),
            createdAt = postedAt(json.str("posted_at")),
            kind = kind,
            excerpt = descriptionText?.take(500),
        )
        return ApiSubmission(
            item = item,
            descriptionHtml = descriptionHtml,
            descriptionText = descriptionText,
            images = images,
            sources = sources,
            comments = emptyList(), // 官方 API 不返回评论，评论区由网页解析
            embedLink = embed,
        )
    }

    /** API 列表（frontpage/gallery/messages）→ List<Item>；兼容响应是数组或 {submissions:[...]}。 */
    fun parseApiSubmissions(json: Any?, site: String): List<Item> {
        val arr: List<JsonObject> = when (json) {
            is JsonArray -> json.mapNotNull { it as? JsonObject }
            is JsonObject -> (json["submissions"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
            else -> emptyList()
        }
        return arr.mapNotNull { parseApiListObject(it, site) }
    }

    fun parseApiListObject(json: JsonObject, site: String): Item? {
        val sid = json.int("submitid")?.toString() ?: json.str("submitid") ?: return null
        val owner = json.str("owner")?.trim()?.ifBlank { null }
        val ownerLogin = json.str("owner_login")?.trim()?.ifBlank { null }
        val media = json["media"] as? JsonObject
        val thumb = mediaUrl(
            media,
            "thumbnail-generated-webp", "thumbnail-generated", "thumbnail-custom",
            "thumbnail", "thumbnail-source", "cover",
        ) ?: mediaUrl(media, "submission")
        return Item(
            site = site,
            id = sid,
            url = json.str("link") ?: "https://www.weasyl.com/submission/$sid",
            title = json.str("title"),
            author = owner?.let {
                Author(
                    name = it,
                    id = ownerLogin,
                    url = ownerLogin?.let { l -> "https://www.weasyl.com/~$l" },
                )
            },
            thumbnail = img(site, thumb),
            preview = img(site, thumb),
            rating = rating(json.str("rating")),
            tags = json.strList("tags"),
            createdAt = postedAt(json.str("posted_at")),
            kind = kind(json),
        )
    }

    class ApiUser(
        val loginName: String,
        val userId: String?,
        val displayName: String,
        val avatarUrl: String?,
        val bannerUrl: String?,
        val bio: String,
        val stats: Map<String, String>,
        val links: List<NamedLink>,
        val isFollowing: Boolean?,
        val isBlocked: Boolean?,
        val isSelf: Boolean,
    )

    /** /api/users/{login}/view → 画师资料。 */
    fun parseApiUser(json: JsonObject, fallbackLogin: String): ApiUser {
        val login = json.str("login_name")?.takeIf { it.isNotBlank() } ?: fallbackLogin
        val display = json.str("username")?.takeIf { it.isNotBlank() } ?: login
        val media = json["media"] as? JsonObject
        val statistics = json["statistics"] as? JsonObject
        val relationship = json["relationship"] as? JsonObject
        val userInfo = json["user_info"] as? JsonObject
        val stats = linkedMapOf<String, String>()
        statistics?.let { s ->
            s.int("page_views")?.let { stats["浏览"] = it.toString() }
            s.int("followed")?.let { stats["关注者"] = it.toString() }
            s.int("following")?.let { stats["关注中"] = it.toString() }
            s.int("submissions")?.let { stats["作品数"] = it.toString() }
            s.int("journals")?.let { stats["日志"] = it.toString() }
            s.int("faves_received")?.let { stats["被收藏"] = it.toString() }
            s.int("faves_sent")?.let { stats["收藏数"] = it.toString() }
        }
        postedAt(json.str("created_at"))?.let {
            stats["加入"] = java.time.Instant.ofEpochMilli(it).toString().substring(0, 10)
        }
        json.str("catchphrase")?.takeIf { it.isNotBlank() }?.let { stats["签名"] = it.trim() }
        userInfo?.str("age")?.takeIf { it.isNotBlank() }?.let { stats["年龄"] = it }
        userInfo?.str("gender")?.takeIf { it.isNotBlank() }?.let { stats["性别"] = it }
        // 外链：user_info.user_links 是 {平台: [值...]}；值可能本身就是 URL，也可能只是用户名（只收 URL）
        val links = mutableListOf<NamedLink>()
        val userLinks = userInfo?.get("user_links") as? JsonObject
        if (userLinks != null) {
            for ((name, value) in userLinks) {
                val first = (value as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    ?.firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
                    ?: continue
                links.add(NamedLink(name, first))
            }
        }
        val following = relationship?.bool("follow")
        val blocked = relationship?.bool("ignore")
        val isSelf = relationship?.bool("is_self") ?: false
        return ApiUser(
            loginName = login,
            userId = json.str("userid") ?: json.str("user_id"),
            displayName = display,
            avatarUrl = mediaUrl(media, "avatar"),
            bannerUrl = mediaUrl(media, "banner"),
            bio = htmlToText(json.str("profile_text")),
            stats = stats,
            links = links.take(16),
            isFollowing = following,
            isBlocked = blocked,
            isSelf = isSelf,
        )
    }

    /** API 分页游标：gallery/frontpage 用 nextid/backid。 */
    fun nextId(json: JsonObject): String? = json.str("nextid")?.takeIf { it != "null" && it.isNotBlank() }

    /** messages/submissions 的 nexttime 游标（时间戳）。 */
    fun nextTime(json: JsonObject): String? =
        (json.int("nexttime")?.toString() ?: json.str("nexttime"))?.takeIf { it.isNotBlank() && it != "null" }

    // ---------------------------------------------------------------- URL

    /**
     * 搜索/最新/小说列表 URL。cat=2000 是 Literary Artwork（NOVEL）。
     * nextid/backid 是游标（由页面 rel=next 链接提供，不走手拼）。
     */
    fun searchUrl(base: String, q: String, cat: Int?, nextId: String?): String {
        val sb = StringBuilder(base).append("/search?")
        if (q.isNotBlank()) sb.append("q=").append(Http.enc(q)).append('&')
        sb.append("find=submit")
        if (cat != null) sb.append("&cat=").append(cat)
        if (nextId != null) sb.append("&nextid=").append(Http.enc(nextId))
        return sb.toString()
    }

    fun profileUrl(base: String, login: String): String = "$base/~${Http.enc(login)}"

    fun galleryUrl(base: String, login: String): String = "$base/submissions/${Http.enc(login)}"

    fun favoritesUrl(base: String, login: String): String = "$base/favorites/${Http.enc(login)}"

    fun submissionUrl(base: String, id: String): String = "$base/submission/${id.filter { it.isDigit() }}"
}
