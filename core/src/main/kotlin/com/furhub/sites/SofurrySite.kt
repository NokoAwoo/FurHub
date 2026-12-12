// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.*
import com.furhub.site.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup

/**
 * SoFurry 适配器：新版站点（React Router v7）**内部 JSON 接口**（非官方文档）。
 *
 * 已实测可用（匿名）：
 *  - `GET /api/browse-proxy?q=&category=&type=&sort_by=relevance|popularity|latest|views&date_from=&page=&perPage=`
 *  - `GET /api/submission/{nanoid}`（多页 content[]，写作类正文在 content[].displayUrl 的预签名 URL）
 *  - `GET /api/profile?handle=`、`/api/followers?handle=`、`/api/version`
 * 关注流 `/api/feed` 需要登录 Cookie `_session`（网页 OAuth/CSRF 流程，故本适配器登录方式仅 cookie）。
 *
 * 风险：内部接口可能随站点改版失效 → 全部解析防错，失败给结构化文案；文档见 docs/site-research/sofurry.md。
 */
class SofurrySite : Site {
    override val id = "sofurry"
    override val name = "SoFurry"
    override val color = "#2C9C6B"
    override val caps = cap(
        Capability.SEARCH, Capability.HOT, Capability.NEW, Capability.TOP,
        Capability.ARTIST, Capability.NOVEL, Capability.FOLLOWING, Capability.FAVORITES,
        Capability.LOGIN_COOKIE,
    )
    override val loginModes = setOf("cookie")
    override val imageReferer = "https://sofurry.com/"
    override val requiresAuthForNsfw = false
    override val notes =
        "使用 SoFurry 新版内部 JSON 接口（非官方公开 API，改版可能失效）；关注流/点赞/站点收藏（赞过）需网页登录。" +
            "看不到 R18 时：请先在 SoFurry 网页里关闭 SFW 开关（站点 R18 过滤是服务端会话级的），再重新『网页登录』。" +
            "热门按站点 /popular 的依据：近 N 天浏览数排序（sort_by=views + date_from）；" +
            "列表里的“赞”数（likes）是新版点赞功能，老作品天然偏低属正常；" +
            "登录异常时错误消息会附带 cookie 诊断（长度/包含哪些 cookie，不含值）"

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
            // 2026-12 实证（见 docs/site-research/sofurry.md §12）：
            //  - NEW：sort_by=latest = 按 publishedAt 倒序（站点“最新”语义）；
            //  - HOT：站点自己的 /popular 页 = sort_by=views + date_from（默认近 3 天），
            //    用该参数抓下来的 id 序列与 /popular 页面逐条吻合；sort_by=popularity 的排序语义不透明，不用；
            //  - TOP：sort_by=views 全时段（浏览数最高）。
            FeedMode.NEW -> listFeed(sortBy = "latest", q = tag, page = page, limit = limit, auth = auth)
            FeedMode.HOT -> listFeed(
                sortBy = "views",
                q = tag,
                dateFrom = periodDateFrom(period),
                page = page,
                limit = limit,
                auth = auth,
            )
            FeedMode.TOP -> listFeed(sortBy = "views", q = tag, page = page, limit = limit, auth = auth)
            FeedMode.FOLLOWING -> followingFeed(page, auth)
            FeedMode.FAVORITES -> favoritesFeed(page, auth, nsfw)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = e.message ?: "请求失败")
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "SoFurry 请求失败：${e.message ?: "网络错误"}")
    }

    override suspend fun search(
        query: String,
        order: SearchOrder,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
        timeRange: LongRange?): Feed = try {
        val sortBy = when (order) {
            SearchOrder.RELEVANCE -> "relevance"
            SearchOrder.NEW -> "latest"
            SearchOrder.POPULAR -> "popularity"
        }
        // 时间段：browse-proxy 支持 date_from/date_to（YYYY-MM-DD，2026-12-11 实测：date_from=12-01&date_to=12-03
        // 返回 142 条且 publishedAt 全在 12-03；date_from 单独用也生效），服务端过滤，不做本地过滤。
        val (dateFrom, dateTo) = SfParse.dateParamsFor(timeRange)
        listFeed(
            sortBy = sortBy, q = query, dateFrom = dateFrom, dateTo = dateTo,
            page = page, limit = limit, auth = auth,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = id, page = page, error = e.message ?: "请求失败")
    } catch (e: Exception) {
        Feed(site = id, page = page, error = "SoFurry 搜索失败：${e.message ?: "网络错误"}")
    }

    override suspend fun post(id: String, auth: SiteAuth?): PostDetail {
        val subId = id.trim().trim('/').substringAfterLast('/')
        if (subId.isBlank()) throw ApiException("sofurry_bad_id", "作品 id 不合法")
        val root = fetchSubmissionRoot(subId, auth)
        val sub = (root["submission"] as? JsonObject)
            ?: throw ApiException("sofurry_not_found", "找不到该 SoFurry 作品")
        val ps = SfParse.parseSubmission(sub)
        var detail = ps.toPostDetail()
        // 评论区（楼中楼）直接从详情 JSON 的 comments 树展开；评论总数回填 Item.commentCount。
        val comments = SfParse.parseComments(root)
        val commentTotal = SfParse.commentTotal(root) ?: comments.size
        detail = detail.copy(
            item = detail.item.copy(commentCount = commentTotal),
            comments = comments,
        )
        if (ps.isStory) {
            detail = detail.copy(novel = buildNovel(subId, ps, auth))
        }
        return detail
    }

    override suspend fun artist(name: String, page: Int, auth: SiteAuth?): ArtistProfile {
        val handle = name.trim().trimStart('@').trim()
        if (handle.isEmpty()) throw ApiException("bad_request", "缺少画师名")
        val profileJson = getJson("$BASE/api/profile?handle=${Http.enc(handle)}", auth, TTL_PROFILE)
        val user = (profileJson["user"] as? JsonObject)
            ?: throw ApiException("sofurry_not_found", "找不到该 SoFurry 用户")
        val parsed = SfParse.parseProfile(user, handle)
        val feedJson = getJson(
            "$BASE/api/browse-proxy?q=${Http.enc("@$handle")}&page=${page.coerceAtLeast(1)}&perPage=60",
            auth,
            TTL_LIST,
        )
        val items = SfParse.parseListItems(feedJson).second
        val meta = SfParse.parseListMeta(feedJson)
        return ArtistProfile(
            site = this.id,
            author = Author(
                name = parsed.displayName,
                id = parsed.handle,
                url = "$BASE/u/${parsed.handle}",
                avatar = img(this.id, parsed.avatarUrl),
            ),
            bio = parsed.bio.takeIf { it.isNotBlank() },
            stats = parsed.stats,
            isFollowing = parsed.isFollowing,
            feed = Feed(site = this.id, items = items, page = page, hasMore = meta.hasMore),
            links = parsed.links,
        )
    }

    override suspend fun novels(query: String?, page: Int, auth: SiteAuth?, nsfw: Boolean): Feed = try {
        val params = buildList {
            if (!query.isNullOrBlank()) add("q" to query)
            add("category" to "writing")
            add("sort_by" to "latest")
            add("page" to page.coerceAtLeast(1).toString())
            add("perPage" to "60")
        }
        val json = getJson(browseUrl(params), auth, TTL_LIST)
        val (meta, items) = SfParse.parseListItemsWithMeta(json)
        Feed(
            site = this.id,
            items = items.map { it.copy(kind = "story") },
            page = page,
            hasMore = meta.hasMore,
            total = meta.total,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Feed(site = this.id, page = page, error = e.message ?: "请求失败")
    } catch (e: Exception) {
        Feed(site = this.id, page = page, error = "SoFurry 小说列表失败：${e.message ?: "网络错误"}")
    }

    override suspend fun novel(id: String, auth: SiteAuth?): NovelDetail {
        val subId = id.trim().trim('/').substringAfterLast('/')
        if (subId.isBlank()) throw ApiException("sofurry_bad_id", "小说 id 不合法")
        val sub = fetchSubmission(subId, auth)
        val ps = SfParse.parseSubmission(sub)
        if (!ps.isStory) throw ApiException("sofurry_not_novel", "该作品不是文字类作品")
        return buildNovel(subId, ps, auth)
    }

    override suspend fun tagSuggest(q: String): List<TagSuggestion> = try {
        val json = getJson("$BASE/api/search-tags?q=${Http.enc(q)}", null, TTL_TAGS)
        SfParse.parseTags(json)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    override suspend fun login(username: String, password: String): SiteAuth? = null

    override suspend fun validate(auth: SiteAuth): Boolean {
        // WebLoginActivity 现在会合并 www/apex/api 多个 URL 的 Cookie（完整 Cookie 串）。
        // normalizeCookie 同时兼容「完整串」和「裸 _session 值」两种。
        val cookie = SfParse.normalizeCookie(auth.cookie) ?: return false
        // 明显不是 SoFurry 的 cookie（不含 _session / sofurry_session / XSRF-TOKEN）→ 判 false，
        // 让设置页提示用户重新网页登录；其余情况只校验接口可达，避免把 /api/feed 401 误当 Cookie 失效。
        if (!SfParse.looksLikeSofurryCookie(cookie)) return false
        return try {
            Http.throttle(HOST, 500)
            Http.text("$BASE/api/browse-proxy?perPage=1", jsonHeaders(), cookie = cookie)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 网络抖动不应让用户看到「Cookie 校验未通过」
            true
        }
    }

    // ------------------------------------------------------------------ 站内互动
    //
    // 点赞（含取消）：站点新版前端（docs 里 submission._id-*.js）实际调用
    //   POST /api/submission-like/{id}  body {}  header X-CSRF-Token
    //   → 响应 {liked: boolean, likes: number}（toggle 语义）
    // 匿名请求实测：无 CSRF → 403 "CSRF validation failed"；带 CSRF 无登录 → 401 Unauthenticated。
    // CSRF token 就在 _session cookie 的 base64 JSON 里（csrfToken 字段），无需额外页面请求。
    //
    // 关注 / 拉黑（2026-12 从站点自己的前端 chunk `profile._handle-*.js` 提取，真实在用的内部接口）：
    //   POST   /api/follow  body {handle, private}   → 关注
    //   DELETE /api/follow  body {handle}            → 取消关注
    //   POST   /api/block   body {handle}            → 拉黑
    //   DELETE /api/block   body {handle}            → 取消拉黑
    // 都需要登录 Cookie + `X-CSRF-Token`（与点赞一致），401/403 = 未登录/Cookie 失效。
    // 画师状态在 `/api/profile?handle=` 里：isFollowing / isBlocked / canFollow / isOwnProfile。
    //
    // actionState/interact 的 id 约定：8 位 nanoid（含大写）= 投稿；其他 = 画师 handle
    // （详情页 id 恒为 nanoid，画师页 id 是 handle；极端冲突时会先试投稿再回退画师）。

    override suspend fun actionState(id: String, auth: SiteAuth?): ActionState? = try {
        if (id.isBlank()) {
            null
        } else if (SfParse.looksLikeSubmissionId(id)) {
            try {
                submissionLikeState(id, auth)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                // nanoid 与 8 位 handle 撞形时回退画师状态（画师页不能因为先试了投稿就变空）
                artistState(id, auth)
            }
        } else {
            artistState(id, auth)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** 投稿详情 JSON → 点赞/收藏状态（ttl=0，保证实时）。 */
    private suspend fun submissionLikeState(rawId: String, auth: SiteAuth?): ActionState? {
        val subId = SfParse.submissionId(rawId) ?: return null
        val json = getJson("$BASE/api/submission/$subId", auth, 0L)
        val sub = json["submission"] as? JsonObject ?: return null
        return SfParse.likeState(subId, sub, loggedIn = !SfParse.normalizeCookie(auth?.cookie).isNullOrBlank())
    }

    /** 画师 handle → 关注/拉黑状态（`/api/profile?handle=`，ttl=0 保证操作后实时）。 */
    private suspend fun artistState(rawName: String, auth: SiteAuth?): ActionState? {
        val handle = SfParse.handleCandidate(rawName) ?: return null
        val json = getJson("$BASE/api/profile?handle=${Http.enc(handle)}", auth, 0L)
        val user = json["user"] as? JsonObject ?: return null
        return SfParse.artistState(handle, SfParse.parseProfile(user, handle))
    }

    override suspend fun interact(id: String, action: String, auth: SiteAuth?): ActionState? = when (action) {
        "follow", "unfollow", "block", "unblock" -> interactArtist(id, action, auth)
        else -> interactSubmission(id, action, auth)
    }

    /** 关注/拉黑写操作（真实内部接口，见本节顶部说明）。 */
    private suspend fun interactArtist(rawName: String, action: String, auth: SiteAuth?): ActionState {
        val handle = SfParse.handleCandidate(rawName)
            ?: throw ApiException("sofurry_bad_id", "画师名不合法")
        val cookie = SfParse.normalizeCookie(auth?.cookie)
            ?: throw ApiException(
                "sofurry_login_required",
                "SoFurry 关注/拉黑需要登录：请到 设置 → 站点账号 → SoFurry 点『网页登录』后再试",
            )
        val csrf = SfParse.csrfToken(cookie)
            ?: throw ApiException("sofurry_csrf", "SoFurry 会话缺少 CSRF token，请重新网页登录")
        val (method, path, body) = SfParse.artistActionCall(action, handle)
            ?: throw ApiException("unsupported", "SoFurry 不支持操作：$action")
        val current = try {
            artistState(handle, auth)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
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
        if (current != null) {
            if (wantFollow != null && current.following == wantFollow) return current
            if (wantBlock != null && current.blocked == wantBlock) return current
        }
        val resp = try {
            retryOnce {
                Http.throttle(HOST, 500)
                apiWriteJson(path, method, body, jsonHeaders() + mapOf("X-CSRF-Token" to csrf), cookie)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.code == "http_401" || e.code == "http_403") {
                throw ApiException(
                    "sofurry_login_required",
                    "SoFurry 未登录或 Cookie 未生效（关注/拉黑需要登录）：请重新『网页登录』后再试。" +
                        "诊断：" + SfParse.cookieDiagnostics(safeCookie(auth)),
                )
            }
            throw e
        }
        // 写接口成功一般返回空/JSON；以重新读取 profile 的结果为准，读失败再乐观回填。
        val refreshed = try {
            artistState(handle, auth)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (refreshed != null) return refreshed
        val base = current ?: ActionState(site = this.id, id = handle, canFollow = true, canBlock = true)
        return when {
            wantFollow != null -> base.copy(following = wantFollow, canFollow = true)
            wantBlock != null -> base.copy(blocked = wantBlock, canBlock = true)
            else -> base
        }
    }

    /** 点赞/取消（toggle 语义）。 */
    private suspend fun interactSubmission(rawId: String, action: String, auth: SiteAuth?): ActionState? {
        val subId = SfParse.submissionId(rawId) ?: throw ApiException("sofurry_bad_id", "作品 id 不合法")
        val cookie = SfParse.normalizeCookie(auth?.cookie)
            ?: throw ApiException("sofurry_login_required", "SoFurry 点赞需要登录：请到 设置 → 站点账号 → SoFurry 点『网页登录』")
        val wantLiked = when (action) {
            "like", "fav_add" -> true
            "unlike", "fav_remove" -> false
            else -> throw ApiException("unsupported", "SoFurry 不支持操作：$action")
        }
        val current = submissionLikeState(subId, auth)
            ?: throw ApiException("sofurry_state", "无法读取 SoFurry 当前点赞状态")
        if (current.faved == wantLiked) return current
        val csrf = SfParse.csrfToken(cookie)
            ?: throw ApiException("sofurry_csrf", "SoFurry 会话缺少 CSRF token，请重新网页登录")
        val resp = try {
            retryOnce {
                Http.throttle(HOST, 500)
                Http.postJson(
                    "$BASE/api/submission-like/$subId",
                    "{}",
                    headers = jsonHeaders() + mapOf("X-CSRF-Token" to csrf),
                    cookie = cookie,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.code == "http_401" || e.code == "http_403") {
                throw ApiException(
                    "sofurry_login_required",
                    "SoFurry 未登录或 Cookie 未生效（点赞需要登录）：请重新『网页登录』后再试。" +
                        "诊断：" + SfParse.cookieDiagnostics(safeCookie(auth)),
                )
            }
            throw e
        }
        val json = try {
            AppJson.parseToJsonElement(resp).jsonObject
        } catch (_: Exception) {
            JsonObject(emptyMap())
        }
        val liked = json.bool("liked")
        val likes = json.int("likes")
        return if (liked != null || likes != null) {
            ActionState(site = this.id, id = subId, faved = liked, likeCount = likes, canLike = true)
        } else {
            submissionLikeState(subId, auth) ?: current.copy(faved = wantLiked)
        }
    }

    /**
     * 带 JSON body 的非 POST 写请求（DELETE /api/follow、/api/block 等）。
     * 走 Http.buildRequest + executeRaw：非 2xx 转 ApiException，便于统一映射登录失效提示。
     */
    private suspend fun apiWriteJson(
        path: String,
        method: String,
        body: String,
        headers: Map<String, String>,
        cookie: String?,
    ): String {
        val req = Http.buildRequest(
            "$BASE$path",
            headers + ("Content-Type" to "application/json"),
            method = method,
            body = body.toRequestBody("application/json".toMediaType()),
            cookie = cookie,
        )
        val (code, text) = Http.executeRaw(req)
        if (code !in 200..299) {
            val msg = text.take(300).trim().ifBlank { "HTTP $code" }
            throw ApiException("http_$code", msg)
        }
        return text
    }

    // ------------------------------------------------------------------ 数据流

    private fun browseUrl(params: List<Pair<String, String>>): String =
        "$BASE/api/browse-proxy?" + params.joinToString("&") { (k, v) -> "${Http.enc(k)}=${Http.enc(v)}" }

    private suspend fun listFeed(
        sortBy: String,
        q: String?,
        dateFrom: String? = null,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        dateTo: String? = null,
    ): Feed {
        val params = buildList {
            if (!q.isNullOrBlank()) add("q" to q)
            if (!dateFrom.isNullOrBlank()) add("date_from" to dateFrom)
            if (!dateTo.isNullOrBlank()) add("date_to" to dateTo)
            add("sort_by" to sortBy)
            add("page" to page.coerceAtLeast(1).toString())
            add("perPage" to limit.coerceIn(6, 60).toString())
        }
        val json = getJson(browseUrl(params), auth, TTL_LIST)
        val (meta, items) = SfParse.parseListItemsWithMeta(json)
        return Feed(site = this.id, items = items, page = page, hasMore = meta.hasMore, total = meta.total)
    }

    /**
     * 站点收藏流（SoFurry 无独立“收藏”，站点把「赞过(Likes)」放在个人主页 /u/{handle}/likes）：
     *   `GET /api/profile?handle=<handle>&tab=likes&page=<0 起>&per_page=24`
     *   → `{ submissions: { data:[同 browse 列表项], page, hasNextPage } }`
     * 2026-12 实测（公开用户点赞列表匿名可读，逐条结构同 browse-proxy）。
     * 本人列表需要登录 Cookie + 识别自己的 handle；识别失败给明确中文提示（不猜）。
     */
    private suspend fun favoritesFeed(page: Int, auth: SiteAuth?, nsfw: Boolean): Feed {
        if (SfParse.normalizeCookie(auth?.cookie) == null) {
            throw ApiException(
                "sofurry_login_required",
                "SoFurry 站点收藏需要登录：请到 设置 → 站点账号 → SoFurry 点『网页登录』，" +
                    "在网页里完成登录（页头出现自己的头像）后再点完成",
            )
        }
        val handle = resolveHandle(auth)
            ?: throw ApiException(
                "sofurry_favorites_unsupported",
                "SoFurry 收藏流暂不支持自动读取：站点把收藏放在个人主页的「Likes（赞过）」里，需要先识别当前登录账号。" +
                    "请到 设置 → 站点账号 → SoFurry 重新『网页登录』并确认网页页头已显示自己的用户名/头像后再试；" +
                    "也可在 SoFurry 网页的个人主页 → Likes 查看。",
            )
        val page0 = (page - 1).coerceAtLeast(0)
        val url = "$BASE/api/profile?handle=${Http.enc(handle)}&tab=likes" +
            "&page=$page0&per_page=${24.coerceAtLeast(6)}"
        val json = try {
            getJson(url, auth, TTL_LIST)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.code == "http_401" || e.code == "http_403") {
                throw ApiException(
                    "sofurry_login_required",
                    "SoFurry 未登录或 Cookie 未生效（读取赞过列表被拒）。请重新『网页登录』后再试。" +
                        "诊断：" + SfParse.cookieDiagnostics(auth?.cookie),
                )
            }
            throw e
        }
        val (meta, items) = SfParse.parseProfileLikes(json)
        val filtered = if (nsfw) items else items.filterNot { ratingIsNsfw(it.rating) }
        return Feed(site = this.id, items = filtered, page = page, hasMore = meta.hasMore, total = meta.total)
    }

    /**
     * 识别当前登录用户的 handle（收藏流需要）：
     * 1) SiteAuth.username / displayName / extra["handle"]（WebLogin 通常只存“网页验证”占位，需过滤）；
     * 2) `_session` cookie 的 React-Router payload（若含 handle 字段）；
     * 3) 登录态接口 `/api/settings`（匿名 401）返回 JSON 里递归找 handle/username；
     * 4) 带 Cookie 抓首页，从页头 nav 的 `/u/<handle>` 链接识别（匿名页头没有该链接）。
     */
    private suspend fun resolveHandle(auth: SiteAuth?): String? {
        SfParse.handleCandidate(auth?.username)?.let { return it }
        SfParse.handleCandidate(auth?.extra?.get("handle"))?.let { return it }
        SfParse.handleCandidate(auth?.displayName)?.let { return it }
        SfParse.sessionPayload(auth?.cookie)?.let { payload ->
            SfParse.findHandle(payload)?.let { return it }
        }
        try {
            val json = getJson("$BASE/api/settings", auth, 0L)
            SfParse.findHandle(json)?.let { return it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // /api/settings 的结构未公开，拿不到就继续下一步
        }
        return try {
            Http.throttle(HOST, 500)
            val html = Http.text(
                "$BASE/",
                jsonHeaders() + mapOf("Accept" to "text/html,application/xhtml+xml,*/*"),
                cookie = SfParse.normalizeCookie(auth?.cookie),
            )
            SfParse.loggedInHandle(html)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun followingFeed(page: Int, auth: SiteAuth?): Feed {
        if (auth?.cookie.isNullOrBlank()) {
            throw ApiException(
                "sofurry_login_required",
                "SoFurry 关注流需要登录：请到 设置 → 站点账号 → SoFurry 点『网页登录』",
            )
        }
        val diag = SfParse.cookieDiagnostics(auth.cookie)
        val json = try {
            getJson("$BASE/api/feed?page=${page.coerceAtLeast(1)}", auth, TTL_LIST)
        } catch (e: ApiException) {
            if (e.code == "http_401" || e.code == "http_403") {
                // 401 = 服务端未识别登录态（Cookie 无效/未采集到 sofurry_session）
                throw ApiException(
                    "sofurry_login_required",
                    "SoFurry 未登录或 Cookie 未生效（服务端返回 401）。请重新『网页登录』，确认网页里已显示登录成功后再点完成。" +
                        "若仍失败，请把这条诊断反馈给开发者：$diag",
                )
            }
            throw e
        }
        val (meta, items) = SfParse.parseListItemsWithMeta(json)
        val hasNext = json.bool("hasNextPage") ?: meta.hasMore
        if (items.isEmpty()) {
            // 200 但空：区分「会话仍 SFW 模式」与「确实没有新内容」
            when (sfwLikelyOn(auth)) {
                true -> throw ApiException(
                    "sofurry_sfw_mode",
                    "SoFurry 会话仍是 SFW 模式：关注流里没有可显示内容。请到 SoFurry 网页关闭 SFW 开关后重新『网页登录』。" +
                        "诊断：$diag",
                )
                else -> Unit // 普通空关注流，正常返回空 Feed
            }
        }
        return Feed(site = this.id, items = items, page = page, hasMore = hasNext)
    }

    /**
     * 只读探测当前会话是否仍处于 SFW 模式（不修改用户设置）：
     * 1) 优先读 `_session` cookie 里可能包含的 sfwMode 字段（不同版本 cookie 结构可能不同）；
     * 2) 否则请求公共列表样本：出现任意 R18 → 非 SFW；样本 >=20 条且全 SFW → 很可能 SFW 模式。
     * 返回 null = 无法判断。
     */
    private suspend fun sfwLikelyOn(auth: SiteAuth?): Boolean? {
        SfParse.sfwModeFromCookie(auth?.cookie)?.let { return it }
        return try {
            val json = getJson("$BASE/api/browse-proxy?sort_by=latest&perPage=60", auth, 0L)
            SfParse.sfwLikelyFromItems(SfParse.parseListItems(json).second)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** 详情完整 JSON（含 `submission` 与 `comments` 两棵子树）；详情页与评论区都从这里取。 */
    private suspend fun fetchSubmissionRoot(id: String, auth: SiteAuth?): JsonObject =
        getJson("$BASE/api/submission/$id", auth, TTL_DETAIL)

    private suspend fun fetchSubmission(id: String, auth: SiteAuth?): JsonObject {
        val json = fetchSubmissionRoot(id, auth)
        return (json["submission"] as? JsonObject)
            ?: throw ApiException("sofurry_not_found", "找不到该 SoFurry 作品")
    }

    private suspend fun buildNovel(subId: String, ps: SfParse.ParsedSubmission, auth: SiteAuth?): NovelDetail {
        val texts = LinkedHashMap<String, String>()
        for (f in ps.textFiles) {
            val text = fetchContentText(f, auth)
            if (!text.isNullOrBlank()) texts[f.id] = text
        }
        if (texts.isEmpty() && ps.textFiles.isNotEmpty()) {
            // 预签名 URL 可能已过期（600s）：重取详情再试一次
            try {
                val sub = fetchSubmission(subId, auth)
                val retryParsed = SfParse.parseSubmission(sub)
                for (f in retryParsed.textFiles) {
                    val text = fetchContentText(f, auth)
                    if (!text.isNullOrBlank()) texts[f.id] = text
                }
                return SfParse.novelOf(subId, retryParsed, texts)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        return SfParse.novelOf(subId, ps, texts)
    }

    /**
     * 抓一章正文。
     *
     * 真机 bug：SoFurry 的「txt/generic」章节文件实际可能是 **HTML 富文本**（站点发布器把
     * `<p>&nbsp;…<a href=…>` 原样存进文件，S3 返回 `text/html`），老实现按扩展名直接当纯文本返回，
     * 阅读器里就显示成 HTML 源码。现在统一 sniff：像 HTML 就转纯文本（去标签/实体解码/保留段落），
     * 否则去 BBCode 控制符后原样返回。
     */
    private suspend fun fetchContentText(f: SfParse.ContentFile, auth: SiteAuth?): String? {
        val url = f.displayUrl ?: return null
        val ext = f.extension.lowercase()
        return try {
            Http.throttle(HOST, 500)
            val cookie = SfParse.normalizeCookie(auth?.cookie)
            when (ext) {
                "txt", "md", "markdown", "text", "html", "htm", "rtf", "docx" -> {
                    val raw = if (ext == "docx") {
                        val bytes = fetchBytes(url, cookie)
                        return SfParse.cleanContent(FaParse.docxText(bytes)).takeIf { it.isNotBlank() }
                    } else {
                        Http.text(url, textHeaders(), cookie = cookie)
                    }
                    when {
                        ext == "rtf" -> SfParse.cleanContent(SfParse.rtfToText(raw))
                        SfParse.looksLikeHtml(raw) -> SfParse.cleanContent(SfParse.htmlToText(raw))
                        else -> SfParse.cleanContent(raw)
                    }
                }
                else -> null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchBytes(url: String, cookie: String?): ByteArray = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        Http.throttle(HOST, 500)
        val headers = textHeaders() + mapOf("Accept" to "*/*")
        val req = Http.buildRequest(url, headers, cookie = cookie)
        val (code, bytes) = Http.executeBytes(req)
        if (code !in 200..299) throw ApiException("http_$code", "文档下载失败 HTTP $code")
        bytes
    }

    // ------------------------------------------------------------------ HTTP

    private suspend fun getJson(url: String, auth: SiteAuth?, ttlMs: Long): JsonObject {
        val text = retryOnce {
            Http.throttle(HOST, 500)
            val cookie = SfParse.normalizeCookie(auth?.cookie)
            val headers = jsonHeaders() + buildMap {
                if (!cookie.isNullOrBlank()) put("Cookie", cookie)
            }
            if (ttlMs > 0) {
                Http.textCached(url, headers, ttlMs)
            } else {
                Http.text(url, headers)
            }
        }
        return try {
            AppJson.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            throw ApiException("sofurry_format", "SoFurry 接口返回异常（可能已改版）：${e.message ?: "无法解析"}")
        }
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
            if (e2 is ApiException) {
                if (e2.code == "http_401" || e2.code == "http_403") {
                    throw ApiException(e2.code, "SoFurry 请求被拒绝：可能需要登录 Cookie 或站点改版")
                }
                throw e2
            }
            throw ApiException("sofurry_network", "SoFurry 网络请求失败：${e2.message ?: "连接异常"}")
        }
    }

    private fun jsonHeaders(): Map<String, String> = SfParse.apiHeaders(BASE)

    private fun textHeaders(): Map<String, String> = mapOf(
        "Accept" to "text/plain,*/*",
        "Accept-Language" to "en-US,en;q=0.9",
        "Referer" to "$BASE/",
    )

    private fun safeCookie(auth: SiteAuth?): String? = auth?.cookie

    private fun periodDateFrom(period: Period): String? {
        val days = when (period) {
            Period.DAY -> 1
            Period.WEEK -> 7
            Period.MONTH -> 30
            Period.ALL -> return null
        }
        return java.time.LocalDate.now().minusDays(days.toLong()).toString()
    }

    companion object {
        /**
         * 统一使用 apex（https://sofurry.com）而不是 www：
         * 实测 www.sofurry.com 的 API 会 301 → http://sofurry.com → https://sofurry.com（两跳），
         * OkHttp 跟随 301 时会把 POST 降级为 GET（点赞会 400），所以写接口必须直连 apex；
         * Cookie 是手动放进请求头的，与 CookieManager 采集 host（www/apex/api）无关，不影响发送。
         */
        private const val BASE = "https://sofurry.com"
        private const val HOST = "sofurry.com"
        private const val TTL_LIST = 120_000L
        private const val TTL_DETAIL = 180_000L
        private const val TTL_PROFILE = 300_000L
        private const val TTL_TAGS = 120_000L
    }
}

// ====================================================================== 解析器

internal object SfParse {
    data class ContentFile(
        val id: String,
        val position: Int,
        val title: String?,
        val extension: String,
        val displayUrl: String?,
        val width: Int?,
        val height: Int?,
    )

    data class ParsedProfile(
        val handle: String,
        val displayName: String,
        val avatarUrl: String?,
        val bio: String,
        val stats: Map<String, String>,
        val isFollowing: Boolean?,
        val links: List<NamedLink>,
        /** 站点允许被关注（false = 用户关闭了关注）；null = 未知/未登录 */
        val canFollow: Boolean? = null,
        /** 是否已被当前登录用户拉黑 */
        val isBlocked: Boolean? = null,
        /** 当前登录用户自己的主页（自己不能关注/拉黑自己） */
        val isOwnProfile: Boolean = false,
    )

    class ParsedSubmission(
        val item: Item,
        val title: String?,
        val descriptionText: String?,
        val descriptionHtml: String?,
        val images: List<ImageRef>,
        val textFiles: List<ContentFile>,
        val isStory: Boolean,
        val tags: List<String>,
        val createdAt: Long?,
        val cover: String?,
    ) {
        fun author(): Author? = item.author

        fun toPostDetail(): PostDetail = PostDetail(
            item = item,
            descriptionHtml = descriptionHtml,
            descriptionText = descriptionText,
            images = images,
            sources = emptyList(),
            comments = emptyList(),
        )
    }

    data class ListMeta(val hasMore: Boolean, val total: Int?)

    // ---------------------------------------------------------------- 列表

    fun parseListItemsWithMeta(json: JsonObject): Pair<ListMeta, List<Item>> {
        val meta = parseListMeta(json)
        return meta to parseListItems(json).second
    }

    /**
     * UI 时间段（epoch 毫秒，last=结束日次日零点）→ SoFurry `date_from/date_to`（YYYY-MM-DD，含首尾）。
     * 2026-12-11 真实 API 实测两个参数都生效（服务端按 publishedAt 过滤），因此绝对/相对区间都精确表达。
     */
    fun dateParamsFor(
        timeRange: LongRange?,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): Pair<String?, String?> {
        if (timeRange == null) return null to null
        val startDate = java.time.Instant.ofEpochMilli(timeRange.first).atZone(zone).toLocalDate()
        val endExclusive = java.time.Instant.ofEpochMilli(timeRange.last).atZone(zone).toLocalDate()
        val lastDay = endExclusive.minusDays(1)
        if (lastDay.isBefore(startDate)) return null to null
        return startDate.toString() to lastDay.toString()
    }

    fun parseListMeta(json: JsonObject): ListMeta {
        val meta = json["meta"] as? JsonObject
        val current = meta?.int("currentPage") ?: 1
        val last = meta?.int("lastPage") ?: 1
        val total = meta?.int("total")
        return ListMeta(hasMore = current < last, total = total)
    }

    /**
     * 单条列表项（browse-proxy / profile likes / feed 的 data[] 结构一致）。
     *
     * 统计字段说明（2026-12 实测）：`likes` 是站点新版“赞”的计数（真实值，很多老作品只有个位数，
     * 属于站点现状而非解析错误）；`views` 是浏览数。详情 `/api/submission/{id}` 也是同一组字段。
     */
    fun parseListItem(s: JsonObject): Item? {
        val id = s.str("id") ?: return null
        val handle = s.str("author").orEmpty()
        val authorName = s.str("authorName")
        val rating = sfRating(s.int("rating"), s.bool("isNsfw"))
        val contentCount = s.int("contentCount") ?: 1
        return Item(
            site = "sofurry",
            id = id,
            url = "https://sofurry.com/s/$id",
            title = s.str("title"),
            author = handle.ifBlank { null }?.let {
                Author(
                    name = authorName?.takeIf { n -> n.isNotBlank() } ?: it,
                    id = it,
                    url = "https://sofurry.com/u/$it",
                    avatar = s.str("authorAvatar")?.let { a -> img("sofurry", a) },
                )
            },
            thumbnail = img("sofurry", s.str("thumbUrl")),
            preview = img("sofurry", s.str("coverUrl") ?: s.str("thumbUrl")),
            rating = rating,
            tags = s.strList("tags"),
            favCount = s.int("likes"),
            viewCount = s.int("views"),
            pageCount = contentCount.coerceAtLeast(1),
            createdAt = epochOf(s.str("publishedAt")),
            kind = kindOf(s.str("category"), s.str("type")),
            excerpt = plainText(s.str("description"))?.take(500)?.ifBlank { null },
        )
    }

    fun parseListItems(json: JsonObject): Pair<Int, List<Item>> {
        val arr = (json["data"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        val items = arr.mapNotNull { parseListItem(it) }
        return items.size to items
    }

    /** 个人主页「赞过」列表：`{submissions:{data:[...],page,hasNextPage}}`（page 从 0 开始）。 */
    fun parseProfileLikes(json: JsonObject): Pair<ListMeta, List<Item>> {
        val sub = json["submissions"] as? JsonObject
            ?: return ListMeta(hasMore = false, total = null) to emptyList()
        val arr = (sub["data"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        val items = arr.mapNotNull { parseListItem(it) }
        val hasNext = sub.bool("hasNextPage") ?: false
        return ListMeta(hasMore = hasNext, total = null) to items
    }

    /** 站点把 React Router root loader 的登录用户放在页头 nav 的 `/u/<handle>` 链接里（匿名没有该链接）。 */
    fun loggedInHandle(html: String): String? {
        if (html.isBlank()) return null
        return try {
            val doc = Jsoup.parse(html, "https://sofurry.com/")
            val nav = doc.selectFirst("nav") ?: doc.selectFirst("header")
            if (nav != null) {
                for (a in nav.select("a[href^=/u/]")) {
                    handleCandidate(a.attr("href").removePrefix("/u/"))?.let { return it }
                }
            }
            // 兜底：整页里唯一一个 /u/<handle> 链接
            val names = doc.select("a[href^=/u/]")
                .mapNotNull { handleCandidate(it.attr("href").removePrefix("/u/").substringBefore('/')?.substringBefore('?')) }
                .distinct()
            names.singleOrNull()
        } catch (_: Exception) {
            null
        }
    }

    /** 合法的 SoFurry handle：字母/数字/_/-/.（排除 WebLogin 写入的“网页验证”这类占位文案）。 */
    fun handleCandidate(raw: String?): String? {
        var v = raw?.trim().orEmpty().trimStart('@', '~', '/')
        if (v.startsWith("u/")) v = v.removePrefix("u/")
        v = v.substringBefore('/').substringBefore('?').substringBefore('#').trim()
        if (v.length !in 2..40) return null
        if (v.any { it.code > 0x2E7F }) return null
        if (!v.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }) return null
        return v
    }

    /**
     * 在任意 JSON 结构里递归找 handle（兼容 /api/settings 等未公开响应形状）。
     * 只认字段名正好是 `handle`/`userHandle` 的字符串；站点列表项用 `author` 字段，
     * 不会误取其他投稿作者。
     */
    fun findHandle(json: JsonObject, depth: Int = 0): String? {
        if (depth > 5) return null
        json.str("handle")?.let { handleCandidate(it) }?.let { return it }
        json.str("userHandle")?.let { handleCandidate(it) }?.let { return it }
        for ((_, v) in json) {
            when (v) {
                is JsonObject -> findHandle(v, depth + 1)?.let { return it }
                is JsonArray -> for (item in v) {
                    (item as? JsonObject)?.let { findHandle(it, depth + 1)?.let { h -> return h } }
                }
                else -> Unit
            }
        }
        return null
    }

    // ---------------------------------------------------------------- 详情

    fun parseSubmission(s: JsonObject): ParsedSubmission {
        val id = s.str("id") ?: throw ApiException("sofurry_format", "SoFurry 作品缺少 id")
        val authorObj = s["author"] as? JsonObject
        val handle = authorObj?.str("handle") ?: s.str("author").orEmpty()
        val authorName = authorObj?.str("username") ?: s.str("authorName")
        val category = s.str("category")
        val type = s.str("type")
        val isStory = isStoryCategory(category, type)
        val tags = s.strList("tags")
        val createdAt = epochOf(s.str("publishedAt"))
        val thumb = s.str("thumbUrl")
        val coverUrl = s.str("coverUrl")
        val contentArr = (s["content"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        val contentFiles = contentArr.map { c ->
            val meta = c["meta"] as? JsonObject
            ContentFile(
                id = c.str("id") ?: "",
                position = c.int("position") ?: 0,
                title = c.str("title")?.takeIf { it.isNotBlank() },
                extension = c.str("extension").orEmpty().lowercase(),
                displayUrl = c.str("displayUrl")?.let { absUrl(it) },
                width = meta?.int("width"),
                height = meta?.int("height"),
            )
        }.sortedBy { it.position }
        val hasVideo = contentFiles.any { isVideoExt(it.extension) }
        val kind = when {
            isStory -> "story"
            hasVideo -> "video"
            else -> kindOf(category, type)
        }
        val images = contentFiles.filter { isImageExt(it.extension) || (kind == "video" && isVideoExt(it.extension)) }.map { f ->
            ImageRef(
                thumbnail = img("sofurry", thumb),
                sample = f.displayUrl,
                full = f.displayUrl ?: "",
                width = f.width,
                height = f.height,
            )
        }.filter { it.full.isNotBlank() }
        val description = s.str("description")
        val descriptionText = SfParse.plainText(description)
        val descriptionHtml = description?.takeIf { SfParse.looksLikeHtml(it) }
        val item = Item(
            site = "sofurry",
            id = id,
            url = "https://sofurry.com/s/$id",
            title = s.str("title"),
            author = if (handle.isBlank() && authorName.isNullOrBlank()) null else Author(
                name = authorName?.takeIf { it.isNotBlank() } ?: handle,
                id = handle.ifBlank { null },
                url = if (handle.isBlank()) null else "https://sofurry.com/u/$handle",
                avatar = authorObj?.str("avatarUrl")?.let { img("sofurry", it) } ?: s.str("authorAvatar")?.let { img("sofurry", it) },
            ),
            thumbnail = img("sofurry", thumb),
            preview = img("sofurry", coverUrl ?: thumb),
            width = images.firstOrNull()?.width,
            height = images.firstOrNull()?.height,
            rating = sfRating(s.int("rating"), s.bool("isNsfw")),
            tags = tags,
            favCount = s.int("likes"),
            commentCount = null,
            viewCount = s.int("views"),
            pageCount = contentFiles.size.coerceAtLeast(1),
            createdAt = createdAt,
            kind = kind,
            excerpt = descriptionText?.take(500)?.ifBlank { null },
        )
        return ParsedSubmission(
            item = item,
            title = s.str("title"),
            descriptionText = descriptionText?.takeIf { it.isNotBlank() },
            descriptionHtml = descriptionHtml,
            images = images,
            textFiles = contentFiles.filter { isTextExt(it.extension) && it.displayUrl != null },
            isStory = isStory,
            tags = tags,
            createdAt = createdAt,
            cover = coverUrl ?: thumb,
        )
    }

    /** 用已抓取到的正文构造 NovelDetail（测试可注入文本，不依赖网络）。 */
    fun novelOf(subId: String, ps: ParsedSubmission, texts: Map<String, String>): NovelDetail {
        // 兜底再清洗一次：章节文本/简介都可能是 HTML 富文本（站点发布器直接存 <p>/<a>）。
        val content = ps.textFiles
            .mapNotNull { texts[it.id] }
            .map { cleanContent(it) }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
            .ifBlank { cleanContent(ps.descriptionText.orEmpty()) }
        return NovelDetail(
            site = "sofurry",
            id = subId,
            title = ps.title ?: "未命名作品",
            author = ps.author(),
            cover = img("sofurry", ps.cover),
            content = content,
            tags = ps.tags,
            createdAt = ps.createdAt,
            url = "https://sofurry.com/s/$subId",
            chapters = ps.textFiles.map { NovelChapter(id = it.id, title = it.title ?: "") },
        )
    }

    fun parseProfile(user: JsonObject, fallbackHandle: String): ParsedProfile {
        val handle = user.str("handle")?.takeIf { it.isNotBlank() } ?: fallbackHandle
        val username = user.str("username")?.takeIf { it.isNotBlank() } ?: handle
        // about 是富文本 HTML（站点编辑器产出，含 <br>）；完整转成保留段落/换行的纯文本，
        // about 为空时回退 headline（简介不丢）。
        val about = htmlToText(user.str("about"))
        val headline = user.str("headline")?.takeIf { it.isNotBlank() }
        val bio = about.ifBlank { htmlToText(headline) }
        val stats = linkedMapOf<String, String>()
        user.int("followerCount")?.let { stats["关注者"] = it.toString() }
        user.int("followingCount")?.let { stats["关注中"] = it.toString() }
        user.int("submissionCount")?.let { stats["作品数"] = it.toString() }
        user.int("totalViews")?.let { stats["总浏览"] = it.toString() }
        user.int("totalLikes")?.let { stats["总赞"] = it.toString() }
        user.str("location")?.takeIf { it.isNotBlank() }?.let { stats["位置"] = it }
        user.str("createdAt")?.let { epochOf(it)?.let { ts -> stats["加入"] = java.time.Instant.ofEpochMilli(ts).toString().substring(0, 10) } }
        val links = mutableListOf<NamedLink>()
        user.str("websiteUrl")?.takeIf { it.isNotBlank() }?.let {
            links.add(NamedLink(user.str("websiteTitle") ?: "个人网站", it))
        }
        user.str("donationLink")?.takeIf { it.isNotBlank() }?.let { links.add(NamedLink("赞助", it)) }
        return ParsedProfile(
            handle = handle,
            displayName = username,
            avatarUrl = user.str("avatarUrl"),
            bio = bio,
            stats = stats,
            isFollowing = user.bool("isFollowing"),
            links = links,
            canFollow = user.bool("canFollow"),
            isBlocked = user.bool("isBlocked"),
            isOwnProfile = user.bool("isOwnProfile") ?: false,
        )
    }

    /**
     * 详情 JSON → 评论区（楼中楼）。`/api/submission/{id}` 响应自带
     * `comments:{comments:[{id,comment,createdAt,likeCount,isLiked,user{handle,username,avatarUrl},
     * depth,replies:[…],replyToHandle,isDeleted}],meta:{total,hasMore}}`（2026-12 真实响应）。
     * 递归展开成扁平列表：顶层 depth=0，回复 parentId=父评论 id、depth=父+1；删除的评论跳过。
     */
    fun parseComments(root: JsonObject): List<Comment> {
        val commentsObj = root["comments"] as? JsonObject ?: return emptyList()
        val top = (commentsObj["comments"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return emptyList()
        val out = ArrayList<Comment>()
        fun emit(node: JsonObject, parentId: String?, depth: Int) {
            val id = node.int("id")?.toString() ?: node.str("id") ?: return
            val deleted = node.bool("isDeleted") == true
            if (!deleted) {
                val user = node["user"] as? JsonObject
                val text = htmlToText(node.str("comment"))
                val author = user?.let { u ->
                    val handle = u.str("handle")?.takeIf { it.isNotBlank() }
                    val name = u.str("username")?.takeIf { it.isNotBlank() } ?: handle
                    if (name == null) null else Author(
                        name = name,
                        id = handle,
                        url = handle?.let { "https://sofurry.com/u/$it" },
                        avatar = u.str("avatarUrl")?.let { a -> img("sofurry", a) },
                    )
                }
                if (text.isNotBlank() || author != null) {
                    out.add(
                        Comment(
                            id = id,
                            author = author,
                            text = text,
                            createdAt = epochOf(node.str("createdAt")),
                            parentId = parentId,
                            depth = depth,
                            likeCount = node.int("likeCount"),
                        )
                    )
                }
            }
            val replies = (node["replies"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return
            for (r in replies) emit(r, id, depth + 1)
        }
        for (c in top) emit(c, null, 0)
        return out
    }

    /** 详情 JSON 的评论总数（`comments.meta.total`）；拿不到返回 null。 */
    fun commentTotal(root: JsonObject): Int? {
        val commentsObj = root["comments"] as? JsonObject ?: return null
        val meta = commentsObj["meta"] as? JsonObject ?: return null
        return meta.int("total")
    }

    /**
     * SoFurry 的投稿 id 是 8 位 nanoid（如 `e3QaVkQn`，混合大小写/数字；2026-12 实测全部 8 位），
     * 而画师 handle 一般是长名字/小写。`actionState/interact` 要同时服务「作品详情」和「画师页」，
     * 这里用「8 位且含大写」判定为投稿；不匹配时按画师 handle 处理（投稿路径 404 时也会回退到画师状态）。
     */
    fun looksLikeSubmissionId(raw: String?): Boolean {
        val id = submissionId(raw ?: return false) ?: return false
        return id.length == 8 && id.any { it.isUpperCase() }
    }

    /**
     * 关注/拉黑请求定义（站点前端 2026-12 实际调用，见 docs/site-research/sofurry.md §12）：
     *  - POST/DELETE `/api/follow`，JSON body `{handle,["private":false]}` / `{handle}`
     *  - POST/DELETE `/api/block`，JSON body `{handle}`
     * 返回 (HTTP method, path, JSON body)；action 不支持时返回 null。
     */
    fun artistActionCall(action: String, handle: String): Triple<String, String, String>? {
        // handle 只允许字母/数字/_/-/.，可直接内插进 JSON（无需额外转义）
        val h = handleCandidate(handle) ?: return null
        return when (action) {
            "follow" -> Triple("POST", "/api/follow", """{"handle":"$h","private":false}""")
            "unfollow" -> Triple("DELETE", "/api/follow", """{"handle":"$h"}""")
            "block" -> Triple("POST", "/api/block", """{"handle":"$h"}""")
            "unblock" -> Triple("DELETE", "/api/block", """{"handle":"$h"}""")
            else -> null
        }
    }

    fun parseTags(json: JsonObject): List<TagSuggestion> =
        (json["data"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.mapNotNull { t ->
            t.str("name")?.let { TagSuggestion(it, t.int("count")) }
        } ?: emptyList()

    // ---------------------------------------------------------------- 工具

    fun kindOf(category: String?, type: String?): String {
        val c = (category ?: "").lowercase()
        val t = (type ?: "").lowercase()
        return when {
            isStoryCategory(category, type) -> "story"
            c == "music" || t in setOf("track", "album", "music") -> "music"
            c == "video" || t in setOf("video", "animation") -> "video"
            else -> "image"
        }
    }

    fun isStoryCategory(category: String?, type: String?): Boolean {
        val c = (category ?: "").lowercase()
        val t = (type ?: "").lowercase()
        return c == "writing" || c == "story" ||
            t in setOf("story", "short_story", "book", "poem", "poetry", "writing", "chapter")
    }

    fun sfRating(rating: Int?, isNsfw: Boolean?): String? = when {
        rating != null && rating >= 20 -> "explicit"
        rating != null && rating >= 10 -> "questionable"
        rating != null && rating >= 0 -> "safe"
        isNsfw == true -> "questionable"
        else -> null
    }

    fun isImageExt(ext: String): Boolean =
        ext.lowercase() in setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "bmp")

    private val VIDEO_EXTS = setOf("mp4", "webm", "mov", "m4v", "swf", "avi", "mkv")

    /** 视频文件（gif 仍按图片处理：WebView <video> 不能播 gif，img 会动）。 */
    fun isVideoExt(ext: String): Boolean = ext.lowercase() in VIDEO_EXTS

    /** id 可能是 "e3QaVkQn"、"https://sofurry.com/s/e3QaVkQn" 或带 query 的 URL。 */
    fun submissionId(raw: String): String? {
        val v = raw.trim().substringBefore('?').substringBefore('#').trim('/')
        if (v.isEmpty()) return null
        // 支持 "e3QaVkQn"、"/s/e3QaVkQn/"、"https://sofurry.com/s/e3QaVkQn"
        val id = v.substringAfterLast('/')
        return id.takeIf { it.isNotBlank() && it.length <= 64 && it.all { c -> c.isLetterOrDigit() || c == '_' || c == '-' } }
    }

    /**
     * 网页登录采集到的 cookie 兼容：
     *  - 裸 `_session` 值（无 `_session=` 前缀）→ 自动补前缀
     *  - 完整 Cookie 头（含 ";" 或 name=value）原样返回
     */
    fun normalizeCookie(raw: String?): String? {
        var v = raw?.trim().orEmpty()
        if (v.isEmpty()) return null
        // 原生侧可能把整段请求头一起带过来（"Cookie: ..."），先剥掉
        if (v.startsWith("Cookie:", ignoreCase = true)) v = v.substringAfter(':').trim()
        if (v.isEmpty()) return null
        // 完整 Cookie 头（多条 cookie，含 _session）
        if (v.contains(';')) {
            return v.split(';').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("; ")
        }
        if (v.startsWith("_session=")) return v
        // "name=value"（单条 cookie，且 name 不像 base64 载荷）
        val eq = v.indexOf('=')
        if (eq > 0) {
            val name = v.substring(0, eq)
            val plausibleName = name.length in 1..24 &&
                name.all { it.isLetterOrDigit() || it == '_' || it == '-' } &&
                !name.startsWith("eyJ")
            if (plausibleName) return v
        }
        // 裸 _session 值（网页登录抓到的 HttpOnly cookie value）
        return "_session=$v"
    }

    /** 解析 _session cookie 的 base64 JSON payload（React Router session cookie = payload.signature）。 */
    fun sessionPayload(rawCookie: String?): JsonObject? {
        val ck = normalizeCookie(rawCookie) ?: return null
        val session = ck.split(';').map { it.trim() }
            .firstOrNull { it.startsWith("_session=", ignoreCase = true) }
            ?.substringAfter('=')
            ?: return null
        return try {
            val decoded = java.net.URLDecoder.decode(session, "UTF-8")
            val payload = decoded.substringBefore('.')
            val padded = payload + "=".repeat((4 - payload.length % 4) % 4)
            val bytes = try {
                java.util.Base64.getDecoder().decode(padded)
            } catch (_: Exception) {
                java.util.Base64.getUrlDecoder().decode(padded)
            }
            AppJson.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject
        } catch (_: Exception) {
            null
        }
    }

    /** 站点前端把 _session payload 里的 csrfToken 放 X-CSRF-Token 头。 */
    fun csrfToken(rawCookie: String?): String? =
        sessionPayload(rawCookie)?.str("csrfToken")?.takeIf { it.isNotBlank() }

    /** 若会话 cookie 里带 sfwMode 字段就解析出来（不同版本 cookie 结构可能没有该字段）。 */
    fun sfwModeFromCookie(rawCookie: String?): Boolean? = sessionPayload(rawCookie)?.bool("sfwMode")

    private fun cookieNames(rawCookies: String?): List<String> =
        normalizeCookie(rawCookies)?.split(';')?.mapNotNull { seg ->
            val s = seg.trim()
            if (s.isEmpty()) null else s.substringBefore('=').trim().lowercase().takeIf { it.isNotEmpty() }
        }?.distinct() ?: emptyList()

    /** 判断传入的 cookie 串是否像 SoFurry 的登录 Cookie（含任一站点关键 cookie 名）。 */
    fun looksLikeSofurryCookie(rawCookies: String?): Boolean {
        val names = cookieNames(rawCookies)
        return names.any {
            it == "_session" || it == "sofurry_session" || it == "xsrf-token" || it == "cf_clearance"
        }
    }

    /** 诊断信息：只包含长度/cookie 名，不包含任何 cookie 值（可安全展示给用户反馈）。 */
    fun cookieDiagnostics(rawCookies: String?): String {
        val cookie = normalizeCookie(rawCookies) ?: return "Cookie 为空"
        val names = cookieNames(cookie)
        fun has(n: String) = if (names.any { it.equals(n, ignoreCase = true) }) "有" else "无"
        val shown = names.take(12).joinToString(", ")
        return "长度 ${cookie.length}，_session=${has("_session")}，sofurry_session=${has("sofurry_session")}，" +
            "XSRF-TOKEN=${has("XSRF-TOKEN")}，cf_clearance=${has("cf_clearance")}，Cookie 名[$shown]"
    }

    /** 列表样本 → 是否很可能处于 SFW 模式：出现 R18 一定否；样本>=20 且全 SFW → 是；否则 null。 */
    fun sfwLikelyFromItems(items: List<Item>): Boolean? {
        if (items.isEmpty()) return null
        if (items.any { ratingIsNsfw(it.rating) }) return false
        return if (items.size >= 20) true else null
    }

    /** 浏览器同款 JSON 请求头（Cookie 由 Http 的 cookie 参数单独加，不在此处）。 */
    fun apiHeaders(base: String): Map<String, String> = linkedMapOf(
        "Accept" to "application/json, text/plain, */*",
        "Accept-Language" to "en-US,en;q=0.9",
        "Referer" to "$base/",
        "Origin" to base,
        "X-Requested-With" to "XMLHttpRequest",
        "Sec-Fetch-Dest" to "empty",
        "Sec-Fetch-Mode" to "cors",
        "Sec-Fetch-Site" to "same-origin",
    )

    /** 详情 JSON → 点赞状态（isLiked/likes 均为真实响应字段）。 */
    fun likeState(subId: String, sub: JsonObject, loggedIn: Boolean): ActionState = ActionState(
        site = "sofurry",
        id = subId,
        faved = sub.bool("isLiked"),
        likeCount = sub.int("likes"),
        canLike = loggedIn,
    )

    /**
     * 画师页状态：关注（isFollowing/canFollow）+ 拉黑（isBlocked）。
     * 自己主页不能关注/拉黑自己；站点允许被关注（canFollow=false）时隐藏关注按钮。
     */
    fun artistState(handle: String, profile: ParsedProfile): ActionState = ActionState(
        site = "sofurry",
        id = handle,
        following = profile.isFollowing,
        blocked = profile.isBlocked,
        canFollow = !profile.isOwnProfile && profile.canFollow != false,
        canBlock = !profile.isOwnProfile,
    )

    fun isTextExt(ext: String): Boolean =
        ext.lowercase() in setOf("txt", "text", "md", "markdown", "rtf", "html", "htm", "docx", "doc", "pdf")

    /** 是否是 HTML 富文本（SoFurry 章节文件经常是 `<p>…</p>` 这种，即使扩展名是 .txt）。 */
    fun looksLikeHtml(raw: String?): Boolean {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty()) return false
        if (!t.contains('<')) return t.contains("&nbsp;") || t.contains("&amp;")
        return Regex("(?i)<(p|div|br|a|span|strong|em|b|i|u|ul|ol|li|h[1-6]|blockquote|img|hr)\\b[^>]*>")
            .containsMatchIn(t) ||
            Regex("(?i)</(p|div|a|span|strong|em|b|i|u|ul|ol|li|h[1-6]|blockquote)>").containsMatchIn(t)
    }

    /** HTML 富文本 → 纯文本；非 HTML 则去 BBCode / 实体，保留换行。 */
    fun cleanContent(raw: String?): String = when {
        raw.isNullOrBlank() -> ""
        looksLikeHtml(raw) -> htmlToText(raw)
        else -> normalizePlainText(stripBbcode(raw))
    }

    /** 简介/摘要用：任何输入都转成适合单行展示的纯文本。 */
    fun plainText(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val t = if (looksLikeHtml(raw)) htmlToText(raw) else normalizePlainText(raw)
        return t.ifBlank { null }
    }

    /** 统一换行/空白：CRLF → LF、nbsp → 空格、行尾空格、3+ 空行压成 2。 */
    fun normalizePlainText(raw: String): String {
        var t = raw.replace("\r\n", "\n").replace('\r', '\n').replace('\u00a0', ' ')
        t = t.lines().joinToString("\n") { it.trimEnd() }
        t = t.trim()
        t = Regex("[ \t]{2,}").replace(t, " ")
        t = Regex("\\n{3,}").replace(t, "\n\n")
        return t
    }

    /** 去 BBCode 控制符（[b]/[url=..]/[img]…[/img] 等），保留可见文字。 */
    fun stripBbcode(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var t = raw
        t = Regex("\\[\\[([^\\]]+)\\]\\]").replace(t, "$1")
        t = Regex("\\[/?[A-Za-z*][^\\[\\]]*\\]").replace(t, "")
        return org.jsoup.parser.Parser.unescapeEntities(t, false)
    }

    fun htmlToText(html: String?): String {
        if (html.isNullOrBlank()) return ""
        var s = html
        s = Regex("(?is)<(script|style)[^>]*>.*?</\\1>").replace(s, " ")
        s = Regex("(?i)<br\\s*/?>").replace(s, "\n")
        s = Regex("(?i)<img[^>]*alt=\"([^\"]*)\"[^>]*>").replace(s, "$1")
        s = Regex("(?i)</(p|div|li|tr|h[1-6]|blockquote|section|article)>").replace(s, "\n\n")
        s = Regex("(?s)<[^>]+>").replace(s, "")
        s = org.jsoup.parser.Parser.unescapeEntities(s, false)
        s = s.replace('\u00a0', ' ')
        s = s.lines().joinToString("\n") { it.trim() }
        s = Regex("[ \t]{2,}").replace(s, " ")
        return Regex("\\n{3,}").replace(s, "\n\n").trim()
    }

    fun rtfToText(raw: String): String {
        if (raw.isBlank()) return ""
        var s = raw.replace("\\par", "\n\n").replace("\\line", "\n")
        s = Regex("\\\\'[0-9a-fA-F]{2}").replace(s, " ")
        s = Regex("\\\\[a-zA-Z]+-?\\d* ?").replace(s, " ")
        s = s.replace("{", "").replace("}", "")
        s = s.lines().joinToString("\n") { it.trim() }
        return Regex("\n{3,}").replace(s, "\n\n").trim()
    }

    private fun absUrl(url: String): String = when {
        url.startsWith("//") -> "https:$url"
        else -> url
    }
}
