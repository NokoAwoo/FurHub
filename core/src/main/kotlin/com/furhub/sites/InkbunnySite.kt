// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.*
import com.furhub.site.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Inkbunny 适配器：官方 JSON API（https://wiki.inkbunny.net/wiki/API）。
 *
 * 会话：
 *  - 登录用户：`login(username,password)` → POST api_login.php → sid 存 `SiteAuth.extra["sid"]`；
 *    前提是用户在 Inkbunny 账号设置里打开 "Enable API Access"。
 *  - 未登录：自动使用 **guest 会话**（api_login.php username=guest，空密码），匿名可浏览；
 *    需要 NSFW 时对 guest 会话调用 api_userrating.php 打开 Mature/Adult（实测有效）。
 *
 * 图片：CDN `va.ib.metapix.net` 必须带 Referer https://inkbunny.net/（Site.imageReferer），
 * 私有文件 URL 需要追加 `?sid=`。
 */
class InkbunnySite : Site {
    override val id = "inkbunny"
    override val name = "Inkbunny"
    override val color = "#E0722A"
    override val caps = cap(
        Capability.SEARCH, Capability.HOT, Capability.NEW,
        Capability.ARTIST, Capability.NOVEL, Capability.FOLLOWING, Capability.FAVORITES,
        Capability.LOGIN_PASSWORD,
    )
    override val loginModes = setOf("password")
    override val imageReferer = "https://inkbunny.net/"
    override val requiresAuthForNsfw = true
    override val notes =
        "无需登录即可浏览（游客会话，打开 NSFW 时会话内自动放开 R18）；关注流/收藏流需登录，" +
            "且需在 Inkbunny 账号设置中开启 Enable API Access。" +
            "官方 API 没有关注/拉黑写接口（网页端 Watch/Ban 需要网页会话），App 内只显示关注状态，不支持关注/拉黑操作"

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
        withStats(
            when (mode) {
                FeedMode.NEW -> searchPage(
                text = tag,
                orderBy = "create_datetime",
                page = page,
                limit = limit,
                auth = auth,
                nsfw = nsfw,
            )
            FeedMode.HOT -> searchPage(
                text = tag,
                orderBy = "views",
                daysLimit = when (period) {
                    Period.DAY -> 1
                    Period.WEEK -> 7
                    Period.MONTH -> 30
                    Period.ALL -> null
                },
                page = page,
                limit = limit,
                auth = auth,
                nsfw = nsfw,
            )
                FeedMode.TOP -> searchPage(tag, "views", null, page, limit, auth, nsfw)
                FeedMode.FOLLOWING -> followingPage(page, limit, auth, nsfw)
                FeedMode.FAVORITES -> favoritesPage(page, limit, auth, nsfw)
            },
            auth = auth,
            nsfw = nsfw,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = e.message ?: "请求失败")
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "Inkbunny 请求失败：${e.message ?: "网络错误"}")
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
            // Inkbunny 没有相关度排序，退化为最新（见 docs/site-research/inkbunny.md）
            SearchOrder.RELEVANCE -> "create_datetime"
            SearchOrder.NEW -> "create_datetime"
            SearchOrder.POPULAR -> "views"
        }
        // 时间段：Inkbunny 只有相对 "最近 N 天上传" 的 dayslimit（无绝对日期参数），
        // 见 IbParse.daysLimitFor：相对区间换算为 dayslimit，自定义绝对日期不本地过滤、返回真实结果。
        withStats(searchPage(query, orderBy, IbParse.daysLimitFor(timeRange), page, limit, auth, nsfw), auth, nsfw)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = e.message ?: "请求失败")
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "Inkbunny 搜索失败：${e.message ?: "网络错误"}")
    }

    override suspend fun post(id: String, auth: SiteAuth?): PostDetail {
        val subId = id.filter { it.isDigit() }
        if (subId.isEmpty()) throw ApiException("inkbunny_bad_id", "作品 id 不合法")
        val json = apiGet(
            "$BASE/api_submissions.php",
            listOf(
                "submission_ids" to subId,
                "show_description" to "yes",
                "show_description_bbcode_parsed" to "yes",
                "show_writing" to "yes",
                "show_writing_bbcode_parsed" to "yes",
            ),
            auth = auth,
            nsfw = true,
            ttlMs = DETAIL_TTL,
        )
        val submissions = json.objArray("submissions")
        val sub = submissions.firstOrNull()
            ?: throw ApiException("inkbunny_not_found", "找不到该 Inkbunny 作品（可能已删除或对游客隐藏）")
        val detail = IbParse.parseSubmission(sub, sid = currentSession?.sid).first
        // 评论区（楼中楼）只有网页 HTML 里有：官方 API 不返回评论。
        // 仅当 API 说 comments_count > 0 才多抓一次页面（省流量/时间）；失败不影响详情。
        val commentCount = sub.str("comments_count")?.toIntOrNull() ?: 0
        if (commentCount <= 0) return detail
        val comments = try {
            val html = getPageHtml("$BASE/s/$subId", auth)
            IbParse.parsePageComments(Jsoup.parse(html, "$BASE/s/$subId"))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        return detail.copy(comments = comments)
    }

    override suspend fun artist(name: String, page: Int, auth: SiteAuth?): ArtistProfile {
        val user = name.trim().trimStart('~', '!').trim()
        if (user.isEmpty()) throw ApiException("bad_request", "缺少画师名")
        // 公共主页（游客可访问）→ bio / 统计 / 头像
        val profileHtml = try {
            Http.throttle(HOST, 450)
            Http.textCached("$BASE/${Http.enc(user)}", browserHeaders(), TTL_USER)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val parsed = profileHtml?.let { IbParse.parseProfilePage(Jsoup.parse(it), user) }
        val feedJson = apiGet(
            "$BASE/api_search.php",
            listOf(
                "username" to user,
                "orderby" to "create_datetime",
                "submissions_per_page" to "60",
                "page" to page.toString(),
            ),
            auth = auth,
            nsfw = true,
            ttlMs = TTL_LIST,
        )
        val items = IbParse.parseSearchItems(feedJson, nsfw = true, sid = currentSession?.sid)
        val pages = feedJson.str("pages_count")?.toIntOrNull() ?: 1
        // 已登录时用官方 api_watchlist 读关注状态（只读；写操作见 interact 的限制说明）。
        val following = followingState(user, auth)
        return ArtistProfile(
            site = this.id,
            author = Author(
                name = parsed?.displayName ?: user,
                id = parsed?.userId ?: user,
                url = "$BASE/$user",
                avatar = img(this.id, parsed?.avatarUrl),
            ),
            bio = parsed?.bio?.takeIf { it.isNotBlank() },
            stats = parsed?.stats ?: emptyMap(),
            isFollowing = following,
            feed = Feed(site = this.id, items = items, page = page, hasMore = page < pages),
            links = parsed?.links ?: emptyList(),
        )
    }

    override suspend fun novels(query: String?, page: Int, auth: SiteAuth?, nsfw: Boolean): Feed = try {
        withStats(
            searchPage(
                text = query,
                orderBy = "create_datetime",
                type = "12", // Writing - Document
                page = page,
                limit = 24,
                auth = auth,
                nsfw = nsfw,
            ),
            auth = auth,
            nsfw = nsfw,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = e.message ?: "请求失败")
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "Inkbunny 小说列表失败：${e.message ?: "网络错误"}")
    }

    override suspend fun novel(id: String, auth: SiteAuth?): NovelDetail {
        val subId = id.filter { it.isDigit() }
        if (subId.isEmpty()) throw ApiException("inkbunny_bad_id", "小说 id 不合法")
        val json = apiGet(
            "$BASE/api_submissions.php",
            listOf(
                "submission_ids" to subId,
                "show_description" to "yes",
                "show_description_bbcode_parsed" to "yes",
                "show_writing" to "yes",
                "show_writing_bbcode_parsed" to "yes",
            ),
            auth = auth,
            nsfw = true,
            ttlMs = DETAIL_TTL,
        )
        val sub = json.objArray("submissions").firstOrNull()
            ?: throw ApiException("inkbunny_not_found", "找不到该 Inkbunny 小说")
        return IbParse.parseSubmission(sub, sid = currentSession?.sid).second
            ?: throw ApiException("inkbunny_not_novel", "该作品不是文字类作品")
    }

    override suspend fun tagSuggest(q: String): List<TagSuggestion> = try {
        val json = apiGet(
            "$BASE/api_search_autosuggest.php",
            listOf("keyword" to q, "ratingsmask" to "11111"),
            auth = null,
            nsfw = true,
            ttlMs = TTL_TAGS,
        )
        IbParse.parseAutosuggest(json)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyList()
    }

    override suspend fun login(username: String, password: String): SiteAuth? {
        if (username.isBlank() || password.isBlank()) return null
        val body = withContext(Dispatchers.IO) {
            Http.postForm(
                "$BASE/api_login.php",
                mapOf("username" to username, "password" to password, "output_mode" to "json"),
                browserHeaders(),
            )
        }
        // 注意：Inkbunny 对错误凭据/未开 API Access 返回 error_code=0 + error_message 且无 sid，
        // 不能只用 error_code 判错（v1.1 真机「没有返回sid」的根因）。
        return IbParse.parseLogin(body, username)
    }

    override suspend fun validate(auth: SiteAuth): Boolean = try {
        val sid = auth.extra["sid"]
        if (sid.isNullOrBlank()) {
            false
        } else {
            apiGet("$BASE/api_watchlist.php", listOf("limit" to "1"), auth = auth, nsfw = false, ttlMs = 0)
            true
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        e.code != "login_expired"
    } catch (e: Exception) {
        true
    }

    // ------------------------------------------------------------------ 站内互动
    //
    // Inkbunny 官方 API（wiki 2026-09 版，已逐一核对 api_* 列表）只有只读：
    //  - 收藏：api_submissions.php 返回 favorite / favorites_count；**没有**收藏写接口。
    //  - 关注：api_watchlist.php 返回当前账号关注的用户列表（只读）；**没有**关注写接口。
    //  - 网页端确实有 Watch User / Ban User / Block Submissions（/watchlist_process.php、/ban_process.php
    //    等 PHP handler，2026-12 实测这些 handler 存在但登录校验后才有行为），它们依赖 **网页 Cookie 会话**
    //    （PHPSESSID），而 App 的 Inkbunny 登录是官方 API 的 sid，两者不通用，也没有公开参数文档 →
    //    不在 App 内「硬编」网页表单。因此 canFollow / canBlock 恒为 false（前端隐藏按钮），
    //    只提供 following / blocked 的**只读**状态。详见 docs/site-research/inkbunny.md §10。
    //
    // actionState 的 id 约定与 FA 一致：纯数字 = 投稿（收藏状态）；否则 = 画师用户名（关注状态）。

    override suspend fun actionState(id: String, auth: SiteAuth?): ActionState? = try {
        val subId = id.filter { it.isDigit() }
        if (subId.isEmpty()) {
            val user = id.trim().trimStart('~', '!').trim()
            if (user.isEmpty()) {
                null
            } else {
                ActionState(
                    site = this.id,
                    id = user,
                    following = followingState(user, auth),
                    canFollow = false,
                    canBlock = false,
                )
            }
        } else {
            val json = apiGet(
                "$BASE/api_submissions.php",
                listOf("submission_ids" to subId),
                auth = auth,
                nsfw = true,
                ttlMs = DETAIL_TTL,
            )
            val sub = json.objArray("submissions").firstOrNull()
            if (sub == null) {
                null
            } else {
                ActionState(
                    site = this.id,
                    id = subId,
                    faved = sub.str("favorite")?.let { it == "t" },
                    favoriteCount = sub.int("favorites_count"),
                    canFav = false,
                )
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override suspend fun interact(id: String, action: String, auth: SiteAuth?): ActionState? {
        if (!id.filter { it.isDigit() }.isEmpty()) {
            throw ApiException(
                "inkbunny_unsupported",
                "Inkbunny 官方 API 不支持收藏/点赞写操作（只能读取），请到 Inkbunny 网页端操作",
            )
        }
        throw ApiException(
            "inkbunny_unsupported",
            "Inkbunny 暂不支持在 App 内关注/拉黑：官方 API 没有关注/拉黑写接口，" +
                "网页端的 Watch User / Ban User / Block Submissions 需要网页登录会话（App 用 API sid 无法复用）。" +
                "请到 Inkbunny 网页端操作；如需请在设置里反馈。",
        )
    }

    /**
     * 只读关注状态：官方 `api_watchlist.php` 返回当前账号关注的用户（username/user_id）。
     * 未登录（游客会话）或请求失败 → null（不猜）。
     */
    private suspend fun followingState(username: String, auth: SiteAuth?): Boolean? {
        val user = username.trim().trimStart('~', '!').trim()
        if (user.isEmpty()) return null
        if (auth?.extra?.get("sid").isNullOrBlank()) return null
        val watches = watchlistUsernames(auth) ?: return null
        return watches.any { it.equals(user, ignoreCase = true) }
    }

    /** 关注列表缓存（sid → (时间, 小写用户名集合)）；API 无写入，TTL 内可安全复用。 */
    @Volatile
    private var watchCache: Triple<String, Long, Set<String>>? = null

    private suspend fun watchlistUsernames(auth: SiteAuth?): Set<String>? {
        val sid = auth?.extra?.get("sid")?.takeIf { it.isNotBlank() } ?: return null
        val now = System.currentTimeMillis()
        watchCache?.let { (cachedSid, at, names) ->
            if (cachedSid == sid && now - at < WATCH_TTL) return names
        }
        return try {
            val json = apiGet("$BASE/api_watchlist.php", emptyList(), auth, nsfw = false, ttlMs = 0)
            val names = json.objArray("watches")
                .mapNotNull { it.str("username")?.trim()?.lowercase()?.takeIf { n -> n.isNotEmpty() } }
                .toSet()
            watchCache = Triple(sid, now, names)
            names
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** 普通网页 HTML（评论/资料等 API 不提供的部分），带 TTL 缓存与重试。 */
    private suspend fun getPageHtml(url: String, auth: SiteAuth?): String = retryOnce {
        Http.throttle(HOST, 450)
        Http.textCached(url, browserHeaders() + ("Accept" to "text/html,application/xhtml+xml,*/*"), TTL_PAGE)
    }

    // ------------------------------------------------------------------ 列表统计补充

    /**
     * 给列表补收藏/评论/浏览数：api_search 本身不返回统计，额外发 1 次批量
     * `api_submissions.php?submission_ids=<整页 id>`（实测支持逗号分隔多个 id），
     * 失败时保持 null（前端隐藏 ♡，不影响列表）。
     */
    private suspend fun withStats(feed: Feed, auth: SiteAuth?, nsfw: Boolean): Feed {
        if (feed.items.isEmpty() || !feed.error.isNullOrBlank()) return feed
        val ids = feed.items.map { it.id }.filter { it.isNotBlank() }.distinct().take(MAX_STATS_IDS)
        if (ids.isEmpty()) return feed
        return try {
            val json = apiGet(
                "$BASE/api_submissions.php",
                listOf("submission_ids" to ids.joinToString(",")),
                auth = auth,
                nsfw = nsfw,
                ttlMs = TTL_LIST,
            )
            val stats = IbParse.parseStats(json)
            if (stats.isEmpty()) {
                feed
            } else {
                feed.copy(items = feed.items.map { item ->
                    val st = stats[item.id]
                    if (st == null) {
                        item
                    } else {
                        val avatar = st.iconUrl?.let { u ->
                            img("inkbunny", privateUrl(u, currentSession?.sid))
                        }
                        item.copy(
                            favCount = st.favCount ?: item.favCount,
                            commentCount = st.commentCount ?: item.commentCount,
                            viewCount = st.viewCount ?: item.viewCount,
                            author = when {
                                avatar == null -> item.author
                                item.author == null -> item.author
                                else -> item.author.copy(avatar = avatar)
                            },
                        )
                    }
                })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            feed
        }
    }

    // ------------------------------------------------------------------ 会话

    private data class Session(val sid: String, val guest: Boolean)

    @Volatile
    private var currentSession: Session? = null

    private val guestMutex = Mutex()

    @Volatile
    private var guestSession: Session? = null

    @Volatile
    private var guestAt = 0L

    /** 已在本会话上打开全部 rating 的 sid（游客/登录会话都用 api_userrating 放开 R18，仅当前会话生效）。 */
    @Volatile
    private var nsfwEnabledSid: String? = null

    private suspend fun session(auth: SiteAuth?, nsfw: Boolean): Session {
        val authSid = auth?.extra?.get("sid")?.takeIf { it.isNotBlank() }
        if (authSid != null) {
            val s = Session(authSid, guest = false)
            currentSession = s
            return s
        }
        val g = guestMutex.withLock {
            val now = System.currentTimeMillis()
            val cur = guestSession
            if (cur == null || now - guestAt > GUEST_TTL) {
                val sid = loginSid("guest", "")
                val s = Session(sid, guest = true)
                guestSession = s
                guestAt = now
                nsfwEnabledSid = null
                s
            } else {
                cur
            }
        }
        currentSession = g
        if (nsfw && nsfwEnabledSid != g.sid) enableSessionNsfw(g.sid)
        return g
    }

    private suspend fun loginSid(username: String, password: String): String {
        val body = retryOnce {
            Http.throttle(HOST, 450)
            Http.postForm(
                "$BASE/api_login.php",
                mapOf("username" to username, "password" to password, "output_mode" to "json"),
                browserHeaders(),
            )
        }
        val obj = IbParse.tryParse(body)
        return obj.str("sid") ?: throw ApiException("inkbunny_api", "Inkbunny 会话获取失败：${obj.str("error_message") ?: "无 sid"}")
    }

    /**
     * 打开当前会话的全部 rating（2026-12 实测：游客会话调用后 30 条最新投稿里出现 12 条 Adult）。
     * Inkbunny 官方文档说明该接口对已登录会话同样生效（只影响当前 sid，不写回账号设置），
     * 所以登录用户 nsfw=true 时也调用一次，收藏/关注流才能出现 R18。
     */
    private suspend fun enableSessionNsfw(sid: String) {
        try {
            Http.throttle(HOST, 450)
            Http.text(
                "$BASE/api_userrating.php?output_mode=json&sid=${Http.enc(sid)}" +
                    "&tag[2]=yes&tag[3]=yes&tag[4]=yes&tag[5]=yes",
                browserHeaders(),
            )
            nsfwEnabledSid = sid
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 打开 rating 失败不致命：仍可浏览 SFW
        }
    }

    // ------------------------------------------------------------------ 请求

    private suspend fun searchPage(
        text: String?,
        orderBy: String,
        daysLimit: Int? = null,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
        type: String? = null,
    ): Feed {
        val params = buildList {
            if (!text.isNullOrBlank()) add("text" to text)
            add("orderby" to orderBy)
            daysLimit?.let { add("dayslimit" to it.toString()) }
            type?.let { add("type" to it) }
            add("submissions_per_page" to limit.coerceIn(1, 100).toString())
            add("page" to page.coerceAtLeast(1).toString())
        }
        val json = apiGet("$BASE/api_search.php", params, auth, nsfw, TTL_LIST)
        val items = IbParse.parseSearchItems(json, nsfw = nsfw, sid = currentSession?.sid)
        val pages = json.str("pages_count")?.toIntOrNull() ?: 1
        return Feed(site = this.id, items = items, page = page, hasMore = page < pages)
    }

    private suspend fun followingPage(page: Int, limit: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        requireLogin(auth, "关注流")
        val json = apiGet(
            "$BASE/api_search.php",
            listOf(
                "unread_submissions" to "yes",
                "orderby" to "unread_datetime",
                "submissions_per_page" to limit.coerceIn(1, 100).toString(),
                "page" to page.coerceAtLeast(1).toString(),
            ),
            auth = auth,
            nsfw = nsfw,
            ttlMs = TTL_LIST,
        )
        val items = IbParse.parseSearchItems(json, nsfw = nsfw, sid = currentSession?.sid)
        val pages = json.str("pages_count")?.toIntOrNull() ?: 1
        return Feed(site = this.id, items = items, page = page, hasMore = page < pages)
    }

    /**
     * 收藏流：官方 api_search 的 `favs_user_id` + `orderby=fav_datetime`（2026-12 实测公开收藏可读：
     * 返回 submissions + pages_count，翻页用 page 参数；nsfw=true 时会话 rating 已放开，R18 收藏可见）。
     */
    private suspend fun favoritesPage(page: Int, limit: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        requireLogin(auth, "收藏")
        val uid = auth?.extra?.get("userId")?.takeIf { it.isNotBlank() }
            ?: throw ApiException(
                "inkbunny_login_required",
                "Inkbunny 收藏流需要当前账号的 User ID：请在 设置 → 站点账号 → Inkbunny 重新输入账号密码登录" +
                    "（账号设置需开启 Enable API Access）",
            )
        val json = apiGet(
            "$BASE/api_search.php",
            listOf(
                "favs_user_id" to uid,
                "orderby" to "fav_datetime",
                "submissions_per_page" to limit.coerceIn(1, 100).toString(),
                "page" to page.coerceAtLeast(1).toString(),
            ),
            auth = auth,
            nsfw = nsfw,
            ttlMs = TTL_LIST,
        )
        val items = IbParse.parseSearchItems(json, nsfw = nsfw, sid = currentSession?.sid)
        val pages = json.str("pages_count")?.toIntOrNull() ?: 1
        return Feed(site = this.id, items = items, page = page, hasMore = page < pages)
    }

    private fun requireLogin(auth: SiteAuth?, what: String) {
        if (auth == null || auth.extra["sid"].isNullOrBlank()) {
            throw ApiException(
                "inkbunny_login_required",
                "Inkbunny $what 需要登录：请到 设置 → 站点账号 → Inkbunny 输入账号密码（账号设置需开启 Enable API Access）",
            )
        }
    }

    private suspend fun apiGet(
        base: String,
        params: List<Pair<String, String>>,
        auth: SiteAuth?,
        nsfw: Boolean,
        ttlMs: Long,
    ): JsonObject {
        var sess = session(auth, nsfw)
        return try {
            apiGetOnce(base, params, sess, ttlMs)
        } catch (e: ApiException) {
            if (e.code == "login_expired" && sess.guest) {
                guestMutex.withLock {
                    if (guestSession?.sid == sess.sid) {
                        guestSession = null
                        guestAt = 0
                        nsfwEnabledSid = null
                    }
                }
                sess = session(auth, nsfw)
                apiGetOnce(base, params, sess, ttlMs)
            } else if (e.code == "login_expired") {
                throw ApiException("login_expired", "Inkbunny 会话已过期，请重新登录")
            } else {
                throw e
            }
        }
    }

    private suspend fun apiGetOnce(
        base: String,
        params: List<Pair<String, String>>,
        sess: Session,
        ttlMs: Long,
    ): JsonObject {
        val all = params + listOf("output_mode" to "json", "sid" to sess.sid)
        val url = base + "?" + all.joinToString("&") { (k, v) -> "${Http.enc(k)}=${Http.enc(v)}" }
        val text = retryOnce {
            Http.throttle(HOST, 450)
            if (ttlMs > 0) Http.textCached(url, browserHeaders(), ttlMs) else Http.text(url, browserHeaders())
        }
        val obj = IbParse.tryParse(text)
        val err = obj.str("error_code")
        if (err != null && err != "0") {
            val code = err.toIntOrNull() ?: -1
            val msg = obj.str("error_message") ?: "Inkbunny API 错误 $code"
            if (code == 2) throw ApiException("login_expired", "Inkbunny 会话已过期")
            throw ApiException("inkbunny_api", msg)
        }
        return obj
    }

    private suspend fun retryOnce(block: suspend () -> String): String = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        delay(1000)
        try {
            block()
        } catch (e2: CancellationException) {
            throw e2
        } catch (e2: Exception) {
            throw if (e2 is ApiException) e2 else ApiException("inkbunny_network", "Inkbunny 网络请求失败：${e2.message ?: "连接异常"}")
        }
    }

    private fun browserHeaders(): Map<String, String> = mapOf(
        "Accept" to "application/json, text/plain, */*",
        "Referer" to "$BASE/",
    )

    companion object {
        private const val BASE = "https://inkbunny.net"
        private const val HOST = "inkbunny.net"
        private const val TTL_LIST = 120_000L
        private const val DETAIL_TTL = 300_000L
        private const val TTL_USER = 300_000L
        private const val TTL_TAGS = 120_000L
        private const val TTL_PAGE = 300_000L
        private const val WATCH_TTL = 60_000L
        private const val GUEST_TTL = 45 * 60_000L

        /** 一次批量补统计最多传多少 id（服务端支持逗号分隔多个 submission_ids）。 */
        private const val MAX_STATS_IDS = 120
    }
}

// ====================================================================== 解析器

internal object IbParse {
    data class Profile(
        val userId: String?,
        val displayName: String,
        val avatarUrl: String?,
        val bio: String,
        val stats: Map<String, String>,
        val links: List<NamedLink> = emptyList(),
    )

    fun tryParse(text: String): JsonObject = try {
        AppJson.parseToJsonElement(text).jsonObject
    } catch (e: Exception) {
        throw ApiException("inkbunny_format", "Inkbunny 返回了无法解析的数据（可能被限流/改版）")
    }

    /**
     * 登录响应 → SiteAuth。
     * Inkbunny 在「用户名/密码错误」「IP 不在允许范围」「账号未开启 API Access」时都会返回
     * `{"error_code":0,"error_message":"Invalid login. ..."}`（error_code=0！）且没有 sid，
     * 因此必须按 sid 是否存在判断成功，并把 error_message 转成可操作的中文提示。
     */
    fun parseLogin(body: String, username: String): SiteAuth {
        val obj = tryParse(body)
        val sid = obj.str("sid")
        if (!sid.isNullOrBlank()) {
            val userId = obj.str("user_id")
            return SiteAuth(
                username = username,
                extra = buildMap {
                    put("sid", sid)
                    userId?.let { put("userId", it) }
                    obj.str("ratingsmask")?.let { put("ratingsmask", it) }
                },
                displayName = obj.str("username")?.takeIf { it.isNotBlank() } ?: username,
            )
        }
        val raw = obj.str("error_message")?.trim().orEmpty()
        if (raw.isNotBlank()) throw ApiException("inkbunny_login", loginErrorMessage(raw))
        val code = obj.str("error_code")
        throw ApiException(
            "inkbunny_login",
            "Inkbunny 登录失败：服务器未返回 sid" + (code?.let { "（error_code=$it）" } ?: ""),
        )
    }

    fun loginErrorMessage(raw: String): String {
        val msg = raw.trim().ifBlank { "未知错误" }
        val hint = when {
            msg.contains("API Access", ignoreCase = true) || msg.contains("Invalid login", ignoreCase = true) ->
                "请在 Inkbunny 账号设置（Account Settings）中开启 Enable API Access，" +
                    "并确认 Allowed IP Range 包含当前网络 IP；同时检查用户名/密码是否正确。"
            else -> ""
        }
        return if (hint.isBlank()) "Inkbunny 登录失败：$msg" else "Inkbunny 登录失败：$msg —— $hint"
    }

    /** 解析搜索/列表响应 → Feed.items。 */
    fun parseSearchItems(json: JsonObject, nsfw: Boolean, sid: String? = null): List<Item> {
        val arr = json.objArray("submissions")
        return arr.mapNotNull { s ->
            val id = s.str("submission_id") ?: return@mapNotNull null
            if (s.str("hidden") == "t") return@mapNotNull null
            val username = s.str("username").orEmpty()
            val rating = normRating(s.str("rating_id")) ?: normRating(s.str("rating_name"))
            val kind = kindOf(s)
            Item(
                site = "inkbunny",
                id = id,
                url = "https://inkbunny.net/s/$id",
                title = s.str("title"),
                author = username.ifBlank { null }?.let {
                    Author(
                        name = it,
                        id = s.str("user_id"),
                        url = "https://inkbunny.net/$it",
                        // 列表响应本身不带头像字段（api_search 无 user_icon_*）：有就代理，没有返回 null
                        // （前端 AvatarFallback 用首字母渐变兜底）。
                        avatar = iconUrl(s)?.let { u -> img("inkbunny", privateUrl(u, sid)) },
                    )
                },
                thumbnail = img("inkbunny", thumbUrl(s)?.let { u -> privateUrl(u, sid) }),
                preview = img("inkbunny", (s.str("file_url_screen") ?: s.str("file_url_preview"))?.let { u -> privateUrl(u, sid) }),
                width = thumbDim(s, "x"),
                height = thumbDim(s, "y"),
                rating = rating,
                tags = emptyList(),
                // api_search 实测（2026-12）不返回 views/favorites_count/comments_count → 保持 null（前端显示 —），
                // 统计字段由详情 api_submissions（post()/novel()）提供。
                favCount = s.str("favorites_count")?.toIntOrNull(),
                commentCount = s.str("comments_count")?.toIntOrNull(),
                viewCount = s.str("views")?.toIntOrNull(),
                pageCount = s.str("pagecount")?.toIntOrNull()?.coerceAtLeast(1) ?: 1,
                createdAt = timestamp(s.str("create_datetime")),
                kind = kind,
                excerpt = null,
            )
        }
    }

    /**
     * 用户头像 URL：2026-12 实测 `user_icon_url_medium` 在 CDN 上恒 404（small/large 正常），
     * 所以优先 small（100x100，流量小）→ large → medium。都没有返回 null（前端渐变兜底）。
     */
    fun iconUrl(s: JsonObject): String? =
        s.str("user_icon_url_small")?.takeIf { it.isNotBlank() }
            ?: s.str("user_icon_url_large")?.takeIf { it.isNotBlank() }
            ?: s.str("user_icon_url_medium")?.takeIf { it.isNotBlank() }

    /**
     * 时间段 → Inkbunny `dayslimit`（官方 api_search 只支持「最近 N 天上传」，没有 start/end 绝对日期参数）。
     * UI 语义：first=本地当天零点，last=结束日次日零点（不含）。
     *  - 只有「相对区间」（结束=本地明天零点）能换算：今天→1、本周→周一至今+1、本月→1 号至今+1、今年→1/1 至今+1；
     *  - 自定义绝对日期 api 无法表达 → 返回 null（不本地过滤，返回真实结果，前端会提示放宽）。
     * 实测（2026-12-11）：dayslimit=1/7/30 → results_count_all 139/1039/4990，按 create_datetime 过滤生效。
     */
    fun daysLimitFor(
        timeRange: LongRange?,
        nowMs: Long = System.currentTimeMillis(),
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): Int? {
        if (timeRange == null) return null
        val startDate = java.time.Instant.ofEpochMilli(timeRange.first).atZone(zone).toLocalDate()
        val endExclusive = java.time.Instant.ofEpochMilli(timeRange.last).atZone(zone).toLocalDate()
        val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        if (endExclusive.minusDays(1).isBefore(startDate)) return null
        // 只有相对区间才能用「最近 N 天」表达；自定义绝对日期返回 null（不支持，不本地过滤）
        if (endExclusive != today.plusDays(1)) return null
        val days = java.time.temporal.ChronoUnit.DAYS.between(startDate, today).toInt() + 1
        return days.coerceIn(1, 3650)
    }

    data class ListStats(
        val favCount: Int?,
        val commentCount: Int?,
        val viewCount: Int?,
        /** 画师头像（api_submissions 的 user_icon_url_*，列表用 small/large 都可用，medium 404） */
        val iconUrl: String? = null,
    )

    /**
     * 列表补充统计：api_search 不返回统计字段，但 `api_submissions.php?submission_ids=a,b,c`
     * （一次最多可传整页 id）会返回每个投稿的 `favorites_count / comments_count / views`
     * （2026-12 实测 5 个 id 一次请求全部返回）。用于列表卡片 ♡ 收藏数。
     */
    fun parseStats(json: JsonObject): Map<String, ListStats> {
        val out = HashMap<String, ListStats>()
        for (s in json.objArray("submissions")) {
            val id = s.str("submission_id") ?: continue
            out[id] = ListStats(
                favCount = s.str("favorites_count")?.toIntOrNull(),
                commentCount = s.str("comments_count")?.toIntOrNull(),
                viewCount = s.str("views")?.toIntOrNull(),
                iconUrl = iconUrl(s),
            )
        }
        return out
    }

    /** 解析 api_submissions 的单个 submission → (PostDetail, NovelDetail?)。 */
    fun parseSubmission(s: JsonObject, sid: String?): Pair<PostDetail, NovelDetail?> {
        val id = s.str("submission_id") ?: throw ApiException("inkbunny_format", "Inkbunny 作品缺少 id")
        val username = s.str("username").orEmpty()
        val rating = normRating(s.str("rating_id")) ?: normRating(s.str("rating_name"))
        val kind = kindOf(s)
        val descRaw = s.str("description")
        val descHtml = s.str("description_bbcode_parsed")
        val writingRaw = s.str("writing")
        val writingHtml = s.str("writing_bbcode_parsed")
        val keywords = s.objArray("keywords").mapNotNull { it.str("keyword_name") }
        val files = s.objArray("files")
        val images = mutableListOf<ImageRef>()
        val sources = mutableListOf<String>()
        var width: Int? = null
        var height: Int? = null
        for (f in files) {
            val mime = f.str("mimetype").orEmpty()
            val fileName = f.str("file_name").orEmpty()
            val ext = fileName.substringAfterLast('.', "").lowercase()
            val full = f.str("file_url_full")?.let { privateUrl(it, sid) }
            if (full == null) continue
            val w = f.str("full_size_x")?.toIntOrNull()
            val h = f.str("full_size_y")?.toIntOrNull()
            val isVideoFile = mime.startsWith("video/") || isVideoExt(ext)
            val isImageFile = mime.startsWith("image/")
            // 视频提交：把视频原文件放进 images[0].full，前端用 <video>（/img 已支持 Range）
            if (isImageFile || (kind == "video" && isVideoFile)) {
                if (width == null && w != null) width = w
                if (height == null && h != null) height = h
                // files[] 里没有 thumbnail_url_large/medium（实测只有 *_noncustom_），且 sample
                // 必须走 /img 代理：va.ib.metapix.net 无 Referer 会 403（真机「大图无法加载」根因）。
                val fileThumb = f.str("thumbnail_url_huge_noncustom")
                    ?: f.str("thumbnail_url_huge")
                    ?: f.str("thumbnail_url_large_noncustom")
                    ?: f.str("thumbnail_url_large")
                    ?: f.str("thumbnail_url_medium_noncustom")
                    ?: f.str("thumbnail_url_medium")
                val sampleRaw = (f.str("file_url_screen") ?: f.str("file_url_preview"))
                    ?.let { privateUrl(it, sid) }
                images.add(
                    ImageRef(
                        thumbnail = img("inkbunny", fileThumb?.let { privateUrl(it, sid) }),
                        sample = img("inkbunny", sampleRaw),
                        full = img("inkbunny", full) ?: full,
                        width = w,
                        height = h,
                    )
                )
            } else {
                sources.add(full)
            }
        }
        // 顶部缩略图实测在 *_noncustom_ 字段（thumbnail_url_large/medium 为空）→ 用 thumbUrl() 全回退链
        val previewRaw = thumbUrl(s)
        val item = Item(
            site = "inkbunny",
            id = id,
            url = "https://inkbunny.net/s/$id",
            title = s.str("title"),
            author = username.ifBlank { null }?.let {
                Author(
                    name = it,
                    id = s.str("user_id"),
                    url = "https://inkbunny.net/$it",
                    avatar = iconUrl(s)?.let { u -> img("inkbunny", privateUrl(u, sid)) },
                )
            },
            thumbnail = img("inkbunny", previewRaw?.let { privateUrl(it, sid) }),
            preview = img("inkbunny", previewRaw?.let { privateUrl(it, sid) }),
            width = width,
            height = height,
            rating = rating,
            tags = keywords,
            favCount = s.str("favorites_count")?.toIntOrNull(),
            commentCount = s.str("comments_count")?.toIntOrNull(),
            viewCount = s.str("views")?.toIntOrNull(),
            pageCount = s.str("pagecount")?.toIntOrNull()?.coerceAtLeast(1) ?: 1,
            createdAt = timestamp(s.str("create_datetime")),
            kind = kind,
            excerpt = stripBbcode(descRaw).take(500).ifBlank { null },
        )
        val detail = PostDetail(
            item = item,
            descriptionHtml = descHtml?.takeIf { it.isNotBlank() },
            descriptionText = if (!descRaw.isNullOrBlank()) stripBbcode(descRaw) else htmlToText(descHtml),
            images = images,
            sources = sources,
            comments = emptyList(),
        )
        val novel = if (kind == "story") {
            val content = when {
                !writingRaw.isNullOrBlank() -> stripBbcode(writingRaw)
                !writingHtml.isNullOrBlank() -> htmlToText(writingHtml)
                else -> stripBbcode(descRaw)
            }
            NovelDetail(
                site = "inkbunny",
                id = id,
                title = s.str("title") ?: "未命名小说",
                author = item.author,
                cover = img("inkbunny", previewRaw),
                content = content,
                tags = keywords,
                createdAt = item.createdAt,
                url = item.url,
            )
        } else {
            null
        }
        return detail to novel
    }

    fun parseAutosuggest(json: JsonObject): List<TagSuggestion> =
        json.objArray("results").mapNotNull { r ->
            val name = r.str("value") ?: return@mapNotNull null
            TagSuggestion(name = name, count = r.str("submissions_count")?.toIntOrNull())
        }

    /**
     * 用户主页 HTML → 画师简介（2026-12 真机站点结构，见 docs/site-research/inkbunny.md §10）：
     *
     * 旧实现只读 `<meta name="og:description">`，而 Inkbunny 把该 meta **截断到约 500 字符**
     * （结尾还是 HTML 实体），长简介用户点「展开全文」后自然没内容 = 用户反馈的根因。
     * 完整简介在页面正文 `div.title == "Profile"` 之后那个 `div` 里（`span[style*=word-wrap]`），
     * 保留 `<br>` 换行与段落；万一站点改版找不到再回退 meta。
     */
    fun parseProfilePage(doc: Document, fallbackName: String): Profile {
        val ogTitle = doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty()
        val ogImage = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?: doc.selectFirst("img[alt]")?.attr("src")
        val ogDesc = doc.selectFirst("meta[name=og:description]")?.attr("content")
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
        val decodedTitle = decodeEntities(ogTitle)
        val displayName = decodedTitle.substringBefore("<").trim()
            .ifBlank { decodedTitle.substringBefore("&lt;").trim() }
            .ifBlank { doc.selectFirst("meta[name=og:title]")?.attr("content")?.substringBefore("<")?.trim().orEmpty() }
            .ifBlank { fallbackName }
        val stats = linkedMapOf<String, String>()
        for (span in doc.select("span.stat[title]")) {
            val title = span.attr("title")
            val value = span.selectFirst("strong")?.text() ?: span.text().removePrefix("s").removePrefix("j").trim()
            if (title.isNotBlank() && value.isNotBlank()) stats[title] = value
        }
        // 关注/关注者数量：div.title 里的 "Watching N users" / "Watched By N users"
        for (title in doc.select("div.title")) {
            val t = title.text().replace(Regex("\\s+"), " ").trim()
            val strong = title.selectFirst("span.title_text strong")?.text()
                ?: title.selectFirst("strong")?.text()
            val count = strong?.replace(Regex("[^0-9]"), "")?.takeIf { it.isNotBlank() } ?: continue
            when {
                t.startsWith("Watching", ignoreCase = true) -> stats["关注中"] = count
                t.startsWith("Watched By", ignoreCase = true) -> stats["关注者"] = count
            }
        }
        // 完整简介（Profile 区块）
        val fullBio = run {
            val profileTitle = doc.select("div.title").firstOrNull {
                it.text().trim().equals("Profile", ignoreCase = true)
            }
            val body = profileTitle?.nextElementSibling()
                ?: profileTitle?.parent()?.selectFirst("div[style*=word-wrap]")?.parent()
            body?.let { htmlToText(it.html()) }.orEmpty()
        }
        val bio = fullBio.ifBlank { decodeEntities(ogDesc.orEmpty()) }
        // Links and Contact Details（Fur Affinity / Weasyl / Furry Network / 个人网站…）
        val links = parseProfileLinks(doc)
        // 登录态导航里能拿到 user_id（Inkbunny 的 API 也需要它做收藏流）
        val userId = Regex("user_id=(\\d+)").find(doc.html())?.groupValues?.get(1)
            ?.takeIf { it.isNotBlank() && it != "0" }
        return Profile(
            userId = userId,
            displayName = displayName,
            avatarUrl = ogImage,
            bio = bio,
            stats = stats,
            links = links,
        )
    }

    /** 「Links and Contact Details」区块 → NamedLink（label 来自上方的灰色标题 div）。 */
    fun parseProfileLinks(doc: Document): List<NamedLink> {
        val titleNode = doc.select("div.title").firstOrNull {
            it.text().trim().equals("Links and Contact Details", ignoreCase = true)
        } ?: return emptyList()
        val container = titleNode.parent() ?: return emptyList()
        val out = LinkedHashMap<String, NamedLink>()
        for (a in container.select("a[href]")) {
            val href = a.absUrl("href").ifBlank { a.attr("href") }
            if (!href.startsWith("http")) continue
            // 过滤掉「See All」这类站内链接（相对链接 absUrl 后仍是 inkbunny.net 内部链接）
            val label = a.parent()?.previousElementSibling()?.text()?.trim()?.ifBlank { null }
                ?: a.text().trim().ifBlank { null }
                ?: "链接"
            if (label.length > 40) continue
            out.putIfAbsent(href, NamedLink(title = label, url = href))
        }
        return out.values.take(16)
    }

    /**
     * 投稿页 HTML 的评论列表（评论区楼中楼）。
     *
     * 结构（2026-12 实测，见 docs/site-research/inkbunny.md §10）：
     * `div.widget_commentsList_comment#commentid_<id>[data-comment-id][data-parent-comment-id]`；
     * `data-parent-comment-id=0` 是顶层，其余是回复；父评论总在子评论之前渲染，
     * 所以按文档顺序就能算出 depth。头像在 `div.widget_commentsList_comment_usericon img`。
     */
    fun parsePageComments(doc: Document): List<Comment> {
        val nodes = doc.select("div.widget_commentsList_comment[data-comment-id]")
        if (nodes.isEmpty()) return emptyList()
        val depthById = HashMap<String, Int>(nodes.size)
        val out = ArrayList<Comment>(nodes.size)
        for (n in nodes) {
            val id = n.attr("data-comment-id").ifBlank {
                n.id().removePrefix("commentid_")
            }.takeIf { it.isNotBlank() } ?: continue
            val parentRaw = n.attr("data-parent-comment-id").trim()
            val parentId = parentRaw.takeIf { it.isNotBlank() && it != "0" }
            val depth = parentId?.let { (depthById[it] ?: 0) + 1 } ?: 0
            depthById[id] = depth
            val authorA = n.selectFirst("div.widget_commentsList_comment_details_username a")
            val authorName = authorA?.text()?.trim()?.ifBlank { null }
            val handle = authorA?.attr("href")?.trim('/')?.substringBefore('/')?.substringBefore('?')
                ?.ifBlank { null }
            val avatar = n.selectFirst("div.widget_commentsList_comment_usericon img")?.attr("src")
                ?.let { absUrl(it) }
            val textHtml = n.selectFirst("div[id\$=_main]")?.html()
                ?: n.selectFirst("div.widget_commentsList_comment_details")?.html()
            val text = htmlToText(textHtml)
            val exact = n.selectFirst("div[id\$=_exact]")?.text()?.trim()
            val createdAt = commentTimestamp(exact)
            if (text.isBlank() && authorName == null) continue
            out.add(
                Comment(
                    id = id,
                    author = (authorName ?: handle)?.let {
                        Author(
                            name = it,
                            id = handle,
                            url = handle?.let { h -> "https://inkbunny.net/$h" },
                            avatar = img("inkbunny", avatar),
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

    /**
     * Inkbunny 评论时间（`div[..._exact]`）：`09 Dec 2026 18:30 CET`。
     * 站点按访客时区可能带不同时区缩写，解析失败返回 null（不猜时间）。
     */
    fun commentTimestamp(raw: String?): Long? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        return try {
            val fmt = java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm z", java.util.Locale.ENGLISH)
            java.time.ZonedDateTime.parse(s, fmt).toInstant().toEpochMilli()
        } catch (_: Exception) {
            timestamp(s)
        }
    }

    // ---------------------------------------------------------------- 工具

    fun kindOf(s: JsonObject): String {
        val typeId = s.str("submission_type_id")
        val mime = s.str("mimetype").orEmpty()
        val fileName = s.str("file_name") ?: s.str("latest_file_name") ?: ""
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when {
            typeId == "12" -> "story"
            mime.startsWith("text/") -> "story"
            mime.startsWith("audio/") -> "music"
            mime.startsWith("video/") || isVideoExt(ext) -> "video"
            else -> "image"
        }
    }

    /** 视频/动画文件扩展名（gif 仍按 image 处理：WebView <video> 不能播 gif，img 可自动播放）。 */
    private val VIDEO_EXTS = setOf("mp4", "webm", "mov", "m4v", "swf", "avi", "mkv")

    fun isVideoExt(ext: String): Boolean = ext.lowercase() in VIDEO_EXTS

    /**
     * 列表缩略图 URL：**优先最大尺寸**。
     *
     * 2026-12 实测 api_search 同时返回三档：
     *  - `thumbnail_url_huge[_noncustom]`：长边 300px（`thumb_huge_x/y` 215x300）
     *  - `thumbnail_url_large[_noncustom]`：长边 200px（143x200）
     *  - `thumbnail_url_medium[_noncustom]`：长边 120px（86x120）
     * 老实现优先 medium → 真机「缩略图明显比其他站糊」。现在优先 huge（300px，列表卡片足够清晰），
     * 其次 large，最后 medium（文件大小 ~10-25KB/张，可接受）。
     */
    fun thumbUrl(s: JsonObject): String? =
        s.str("thumbnail_url_huge_noncustom")
            ?: s.str("thumbnail_url_huge")
            ?: s.str("thumbnail_url_large_noncustom")
            ?: s.str("thumbnail_url_large")
            ?: s.str("thumbnail_url_medium_noncustom")
            ?: s.str("thumbnail_url_medium")

    /**
     * 缩略图尺寸：真实 api_search 响应（2026-12 实测）字段名是
     * `thumb_large_noncustom_x/y`（旧 fixture 曾用 `thumb_large_x`），两种都兼容。
     */
    fun thumbDim(s: JsonObject, axis: String): Int? {
        val fields = listOf(
            "thumb_huge_noncustom_$axis",
            "thumb_huge_$axis",
            "thumb_large_noncustom_$axis",
            "thumb_large_$axis",
            "thumb_medium_noncustom_$axis",
            "thumb_medium_$axis",
        )
        for (f in fields) s.str(f)?.toIntOrNull()?.let { return it }
        return null
    }

    fun privateUrl(url: String, sid: String?): String {
        if (sid.isNullOrBlank()) return url
        if (!url.contains("/private_files/") && !url.contains("/private_thumbnails/")) return url
        val sep = if (url.contains('?')) '&' else '?'
        return url + sep + "sid=" + Http.enc(sid)
    }

    fun absUrl(raw: String?): String? {
        val v = raw?.trim().orEmpty()
        if (v.isEmpty()) return null
        return when {
            v.startsWith("//") -> "https:$v"
            v.startsWith("/") -> "https://inkbunny.net$v"
            else -> v
        }
    }

    /**
     * Inkbunny 时间戳格式：`2026-12-08 19:20:16.744025+00`（UTC，偏移只有 `+00` 两位）。
     * 规范化成 ISO-8601 后再解析；`+00`/`+0000` 补成 `+00:00`。全部按 UTC 语义解析（该字段恒为 UTC）。
     */
    fun timestamp(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        var t = raw.trim().replace(' ', 'T')
        t = t.replace(Regex("([+-]\\d{2})$"), "$1:00")
        t = t.replace(Regex("([+-]\\d{2})(\\d{2})$"), "$1:$2")
        epochOf(t)?.let { return it }
        val shortened = t.replace(Regex("(\\.\\d{3})\\d+"), "$1")
        epochOf(shortened)?.let { return it }
        return try {
            java.time.LocalDateTime.parse(shortened.substringBefore('+').substringBefore('Z'))
                .toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
        } catch (_: Exception) {
            null
        }
    }

    fun stripBbcode(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var t = raw.replace("\r\n", "\n").replace("\r", "\n")
        t = Regex("\\[\\[([^\\]]+)\\]\\]").replace(t, "$1")
        t = Regex("\\[/?[A-Za-z*][^\\[\\]]*\\]").replace(t, "")
        t = decodeEntities(t)
        t = t.lines().joinToString("\n") { it.trim() }
        t = Regex("\n{3,}").replace(t, "\n\n")
        return t.trim()
    }

    fun htmlToText(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var s = html
        s = Regex("(?is)<(script|style)[^>]*>.*?</\\1>").replace(s, " ")
        s = Regex("(?i)<br\\s*/?>").replace(s, "\n")
        s = Regex("(?i)</(p|div|li|tr|h[1-6]|blockquote)>").replace(s, "\n\n")
        s = Regex("(?s)<[^>]+>").replace(s, "")
        s = decodeEntities(s)
        s = s.lines().joinToString("\n") { it.trim() }
        return Regex("\n{3,}").replace(s, "\n\n").trim()
    }

    private fun decodeEntities(s: String): String = org.jsoup.parser.Parser.unescapeEntities(s, false)
}

/** 私有文件 URL 需要带上 sid 查询参数才能被站点接受（/img 代理会原样请求）。 */
private fun privateUrl(url: String, sid: String?): String {
    if (sid.isNullOrBlank()) return url
    if (!url.contains("/private_files/") && !url.contains("/private_thumbnails/")) return url
    val sep = if (url.contains('?')) '&' else '?'
    return url + sep + "sid=" + com.furhub.core.Http.enc(sid)
}
