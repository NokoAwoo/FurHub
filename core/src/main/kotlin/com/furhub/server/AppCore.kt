// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.server

import com.furhub.core.*
import com.furhub.site.*
import com.furhub.translate.Translator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File

@Serializable
internal data class LoginBody(val site: String, val username: String = "", val password: String = "")
@Serializable
internal data class CookieBody(val site: String, val cookie: String = "", val extra: Map<String, String> = emptyMap(), val displayName: String? = null)
@Serializable
internal data class ItemBody(val item: Item? = null)
@Serializable
internal data class ProviderTestBody(val providerId: String = "")

/**
 * 应用的 HTTP 路由层：Web 静态资源、JSON 接口、图片代理。
 * Android App 与 JVM dev server 复用同一个实例。
 */
class AppCore(
    private val platform: Platform,
    private val configStore: ConfigStore,
    private val sites: List<Site>,
    private val translator: Translator,
) {
    private val siteMap: Map<String, Site> = sites.associateBy { it.id }
    private val imageProxy = ImageProxy(platform.cacheDir)
    private val favoritesFile = File(platform.dataDir, "favorites.json")
    private val historyFile = File(platform.dataDir, "history.json")

    suspend fun handle(req: MiniServer.Req): MiniServer.Resp {
        val path = req.path
        return try {
            when {
                req.method == "OPTIONS" -> MiniServer.Resp(204)
                path == "/img" -> image(req)
                path == "/api" || path == "/api/" -> errorResp(404, "not_found", "未知接口")
                path.startsWith("/api/") -> api(req, path.substring(4))
                else -> static(req, path)
            }
        } catch (e: ApiException) {
            errorResp(400, e.code, e.message ?: "请求失败")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            errorResp(500, "internal", e.message ?: "服务器内部错误")
        }
    }

    // ---------- 静态资源 ----------

    private fun static(req: MiniServer.Req, path: String): MiniServer.Resp {
        var p = path
        if (p.isEmpty() || p == "/") p = "/index.html"
        var data = platform.readAsset("web$p")
        var fallback = false
        if (data == null && !p.substringAfterLast('/').contains('.')) {
            // SPA 路由回退到 index.html
            data = platform.readAsset("web/index.html")
            if (data != null) fallback = true
        }
        if (data == null) return MiniServer.Resp(404, "text/plain; charset=utf-8", "Not Found".toByteArray())
        // 全部 Web 资源都不缓存：APK 升级后 WebView 的 HTTP 缓存会命中旧 JS/CSS，
        // 导致“装了新包但界面/功能还是旧的”。本地服务开销可忽略，统一 no-store 最稳。
        return MiniServer.Resp(
            200,
            if (fallback) "text/html; charset=utf-8" else mimeOf(p),
            data,
            mapOf("Cache-Control" to "no-store, must-revalidate"),
        )
    }

    private fun mimeOf(p: String): String = when {
        p.endsWith(".html") -> "text/html; charset=utf-8"
        p.endsWith(".js") || p.endsWith(".mjs") -> "text/javascript; charset=utf-8"
        p.endsWith(".css") -> "text/css; charset=utf-8"
        p.endsWith(".svg") -> "image/svg+xml"
        p.endsWith(".png") -> "image/png"
        p.endsWith(".jpg") || p.endsWith(".jpeg") -> "image/jpeg"
        p.endsWith(".webp") -> "image/webp"
        p.endsWith(".gif") -> "image/gif"
        p.endsWith(".json") -> "application/json; charset=utf-8"
        p.endsWith(".woff2") -> "font/woff2"
        p.endsWith(".woff") -> "font/woff"
        p.endsWith(".ttf") -> "font/ttf"
        p.endsWith(".ico") -> "image/x-icon"
        else -> "application/octet-stream"
    }

    // ---------- 图片代理 ----------

    private fun image(req: MiniServer.Req): MiniServer.Resp {
        var raw = req.q("u") ?: return errorResp(400, "bad_request", "缺少图片地址")
        if (raw.startsWith("//")) raw = "https:$raw"
        val siteId = req.q("s") ?: ""
        val referer = siteMap[siteId]?.imageReferer
        val range = req.headers["range"]?.takeIf { it.startsWith("bytes=", ignoreCase = true) }
        return try {
            if (range != null) {
                // 视频播放需要 Range 支持：先落盘再按区间返回
                val file = imageProxy.ensureFile(raw, referer)
                serveFileRange(file, imageProxy.contentTypeOf(file, raw), range)
            } else {
                val (bytes, type) = imageProxy.fetch(raw, referer)
                MiniServer.Resp(
                    200, type, bytes,
                    mapOf("Cache-Control" to "public, max-age=604800", "Accept-Ranges" to "bytes"),
                )
            }
        } catch (e: Exception) {
            errorResp(502, "image_fetch_failed", e.message ?: "图片加载失败")
        }
    }

    private fun serveFileRange(file: File, type: String, rangeHeader: String): MiniServer.Resp {
        val total = file.length()
        val spec = rangeHeader.substringAfter("bytes=", "").trim()
        val first = spec.substringBefore("-").trim().toLongOrNull()
        val second = spec.substringAfter("-", "").trim().toLongOrNull()
        val start: Long
        val end: Long
        if (first == null || first < 0) {
            // suffix range: bytes=-N
            val n = second ?: return MiniServer.Resp(416, type, ByteArray(0), mapOf("Content-Range" to "bytes */$total"))
            start = (total - n).coerceAtLeast(0)
            end = total - 1
        } else {
            start = first
            end = if (second != null && second >= start) second.coerceAtMost(total - 1) else total - 1
        }
        if (total <= 0 || start >= total || start > end) {
            return MiniServer.Resp(416, type, ByteArray(0), mapOf("Content-Range" to "bytes */$total"))
        }
        return MiniServer.Resp(
            206, type, ByteArray(0),
            mapOf(
                "Content-Range" to "bytes $start-$end/$total",
                "Accept-Ranges" to "bytes",
                "Cache-Control" to "public, max-age=604800",
            ),
            file = file,
            fileOffset = start,
            fileLength = end - start + 1,
        )
    }

    // ---------- /api ----------

    private suspend fun api(req: MiniServer.Req, sub: String): MiniServer.Resp {
        val cfg = configStore.load()
        SiteEnv.furryOnly = cfg.furryOnly
        return when (sub) {
            "/ping" -> json(PingResponse(version = platform.versionName, mode = platform.mode))
            "/sites" -> json(mapOf("sites" to sites.map { it.info() }))
            "/config" -> {
                if (req.method == "PUT" || req.method == "POST") {
                    val body = req.bodyText()
                    val next = AppJson.decodeFromString<AppConfig>(body)
                    // auth 只能通过 /api/auth/* 修改；这里保留服务端现有登录态，
                    // 避免前端用启动时缓存的旧 config 覆盖掉刚保存的 Cookie/API Key。
                    val saved = configStore.update { cur -> next.copy(auth = cur.auth) }
                    json(ConfigResponse(saved))
                } else json(ConfigResponse(cfg))
            }
            "/feed" -> {
                val siteParam = req.q("site", "all")
                val mode = when (req.q("mode", "hot")) {
                    "new" -> FeedMode.NEW
                    "top" -> FeedMode.TOP
                    "following" -> FeedMode.FOLLOWING
                    "favorites" -> FeedMode.FAVORITES
                    else -> FeedMode.HOT
                }
                val period = when (req.q("period", "week")) {
                    "day" -> Period.DAY
                    "month" -> Period.MONTH
                    "all" -> Period.ALL
                    else -> Period.WEEK
                }
                val page = clamp(req.q("page")?.toIntOrNull() ?: 1, 1, 100)
                val limit = clamp(req.q("limit")?.toIntOrNull() ?: 30, 6, 60)
                val tag = req.q("tag")?.trim()?.takeIf { it.isNotEmpty() }
                val needs = when (mode) {
                    FeedMode.HOT -> setOf(Capability.HOT)
                    FeedMode.NEW -> setOf(Capability.NEW)
                    FeedMode.TOP -> setOf(Capability.TOP)
                    FeedMode.FOLLOWING -> setOf(Capability.FOLLOWING)
                    FeedMode.FAVORITES -> setOf(Capability.FAVORITES)
                }
                val sections = aggregate(siteParam, cfg, needs) { site ->
                    site.feed(mode, period, tag, page, limit, cfg.auth[site.id], cfg.showNsfw)
                }
                json(SectionsResponse(query = tag, sections = sections.map { it.clean(cfg) }))
            }
            "/search" -> {
                val q = req.q("q")?.trim() ?: ""
                if (q.isEmpty()) return errorResp(400, "bad_request", "缺少搜索词 q")
                val order = when (req.q("order", "relevance")) {
                    "new" -> SearchOrder.NEW
                    "popular" -> SearchOrder.POPULAR
                    else -> SearchOrder.RELEVANCE
                }
                val page = clamp(req.q("page")?.toIntOrNull() ?: 1, 1, 100)
                val limit = clamp(req.q("limit")?.toIntOrNull() ?: 24, 6, 60)
                val sections = aggregate(req.q("sites", "all"), cfg, setOf(Capability.SEARCH)) { site ->
                    site.search(q, order, page, limit, cfg.auth[site.id], cfg.showNsfw)
                }
                json(SectionsResponse(query = q, sections = sections.map { it.clean(cfg) }))
            }
            "/post" -> {
                val site = siteMap[req.q("site") ?: ""] ?: return errorResp(400, "bad_request", "未知站点")
                val id = req.q("id") ?: return errorResp(400, "bad_request", "缺少作品 id")
                json(DetailResponse(site.post(id, cfg.auth[site.id])))
            }
            "/artist" -> {
                val site = siteMap[req.q("site") ?: ""] ?: return errorResp(400, "bad_request", "未知站点")
                val name = req.q("name")?.trim() ?: ""
                if (name.isEmpty()) return errorResp(400, "bad_request", "缺少画师名")
                val page = clamp(req.q("page")?.toIntOrNull() ?: 1, 1, 100)
                val profile = site.artist(name, page, cfg.auth[site.id]).let { p ->
                    p.copy(feed = p.feed?.clean(cfg))
                }
                json(ArtistResponse(profile))
            }
            "/novels" -> {
                val page = clamp(req.q("page")?.toIntOrNull() ?: 1, 1, 100)
                val q = req.q("q")?.trim()?.takeIf { it.isNotEmpty() }
                val sections = aggregate(req.q("site", "all"), cfg, setOf(Capability.NOVEL)) { site ->
                    site.novels(q, page, cfg.auth[site.id], cfg.showNsfw)
                }
                json(SectionsResponse(query = q, sections = sections.map { it.clean(cfg) }))
            }
            "/novel" -> {
                val site = siteMap[req.q("site") ?: ""] ?: return errorResp(400, "bad_request", "未知站点")
                val id = req.q("id") ?: return errorResp(400, "bad_request", "缺少小说 id")
                json(NovelResponse(site.novel(id, cfg.auth[site.id])))
            }
            "/tags" -> {
                val requested = req.q("site")?.takeIf { it.isNotBlank() && it != "all" }
                val site = when {
                    requested != null -> siteMap[requested]
                    else -> cfg.enabledSites.mapNotNull { siteMap[it] }.firstOrNull { it.caps.contains(Capability.TAGS) }
                } ?: return json(TagsResponse())
                val q = req.q("q")?.trim() ?: ""
                if (q.length < 2) return json(TagsResponse())
                json(TagsResponse(site.tagSuggest(q).take(20)))
            }
            "/following" -> {
                val page = clamp(req.q("page")?.toIntOrNull() ?: 1, 1, 100)
                val sections = aggregate(req.q("site", "all"), cfg, setOf(Capability.FOLLOWING)) { site ->
                    val auth = cfg.auth[site.id]
                    if (auth == null) Feed(site = site.id, error = "未登录 ${site.id}")
                    else site.feed(FeedMode.FOLLOWING, Period.WEEK, null, page, 30, auth, cfg.showNsfw)
                }
                json(SectionsResponse(sections = sections.map { it.clean(cfg) }))
            }
            "/random" -> {
                val pool = cfg.enabledSites.mapNotNull { siteMap[it] }.filter { s ->
                    s.caps.any { it == Capability.HOT || it == Capability.NEW || it == Capability.TOP }
                }
                if (pool.isEmpty()) return errorResp(400, "no_sites", "没有启用的站点")
                var picked: Item? = null
                var lastError = ""
                var attempts = 0
                while (picked == null && attempts < 4) {
                    attempts++
                    val site = pool[(Math.random() * pool.size).toInt().coerceIn(0, pool.size - 1)]
                    val mode = when {
                        site.caps.contains(Capability.HOT) && attempts % 2 == 1 -> FeedMode.HOT
                        site.caps.contains(Capability.TOP) -> FeedMode.TOP
                        site.caps.contains(Capability.NEW) -> FeedMode.NEW
                        else -> FeedMode.HOT
                    }
                    val feed = try {
                        withTimeoutOrNull(18_000) {
                            site.feed(mode, Period.MONTH, null, 1, 30, cfg.auth[site.id], cfg.showNsfw)
                        } ?: Feed(site = site.id, error = "请求超时")
                    } catch (e: Exception) {
                        Feed(site = site.id, error = e.message ?: "请求失败")
                    }
                    lastError = feed.error ?: ""
                    val items = feed.clean(cfg).items
                    if (items.isNotEmpty()) {
                        picked = items[(Math.random() * items.size).toInt().coerceIn(0, items.size - 1)]
                    }
                }
                val item = picked
                if (item == null) {
                    errorResp(404, "empty", "随机失败，换个站点再试" + if (lastError.isBlank()) "" else "：$lastError")
                } else {
                    json(mapOf("item" to item))
                }
            }
            "/auth/status" -> json(authStatus(cfg))
            "/auth/login" -> {
                val body = req.bodyText().let { AppJson.decodeFromString<LoginBody>(it) }
                val site = siteMap[body.site] ?: return errorResp(400, "bad_request", "未知站点")
                if (body.username.isBlank() || body.password.isBlank()) return json(SimpleResult(false, "请填写账号和密码"))
                val auth = try {
                    site.login(body.username, body.password)
                } catch (e: Exception) {
                    return json(SimpleResult(false, "登录失败：${e.message ?: "网络错误"}"))
                }
                if (auth == null) return json(SimpleResult(false, "该站点不支持账号密码登录，请改用 Cookie 或 API Key"))
                val stored = auth.copy(displayName = auth.displayName ?: body.username)
                configStore.update { it.copy(auth = it.auth + (site.id to stored)) }
                json(SimpleResult(true, "登录成功"))
            }
            "/auth/cookie" -> {
                val body = req.bodyText().let { AppJson.decodeFromString<CookieBody>(it) }
                val site = siteMap[body.site] ?: return errorResp(400, "bad_request", "未知站点")
                if (body.cookie.isBlank()) return json(SimpleResult(false, "Cookie 不能为空"))
                // e621 等 API Key 站点：前端会以 cookie="apiKey=..." + extra{username} 提交
                val kv = parseCookiePairs(body.cookie)
                val apiKey = kv["apiKey"] ?: kv["api_key"] ?: kv["key"]
                val auth = if (apiKey != null && apiKey.isNotBlank()) {
                    val uname = body.extra["username"] ?: kv["username"] ?: ""
                    SiteAuth(
                        username = uname.ifBlank { null },
                        apiKey = apiKey.trim(),
                        extra = body.extra,
                        displayName = body.displayName ?: uname.ifBlank { "API Key" },
                    )
                } else {
                    SiteAuth(cookie = body.cookie.trim(), extra = body.extra, displayName = body.displayName ?: "Cookie 登录")
                }
                val valid = try {
                    withTimeoutOrNull(15_000) { site.validate(auth) } ?: true
                } catch (_: Exception) {
                    true
                }
                configStore.update { it.copy(auth = it.auth + (site.id to auth)) }
                json(SimpleResult(valid, if (valid) "已保存并校验通过" else "已保存，但校验未通过（可能是 Cookie 过期）"))
            }
            "/auth/logout" -> {
                val site = req.q("site") ?: ""
                configStore.update { it.copy(auth = it.auth - site) }
                json(SimpleResult(true, "已退出"))
            }
            "/action" -> {
                if (req.method == "POST") {
                    val body = req.bodyText().let { AppJson.decodeFromString<ActionRequest>(it) }
                    val site = siteMap[body.site] ?: return errorResp(400, "bad_request", "未知站点")
                    val state = try {
                        site.interact(body.id, body.action, cfg.auth[site.id])
                    } catch (e: ApiException) {
                        return json(ActionResponse(ok = false, state = null, message = e.message ?: "操作失败"))
                    } catch (e: Exception) {
                        return json(ActionResponse(ok = false, state = null, message = e.message ?: "网络错误"))
                    }
                    json(ActionResponse(ok = true, state = state))
                } else {
                    val site = siteMap[req.q("site") ?: ""] ?: return errorResp(400, "bad_request", "未知站点")
                    val id = req.q("id") ?: return errorResp(400, "bad_request", "缺少作品 id")
                    val state = try {
                        withTimeoutOrNull(15_000) { site.actionState(id, cfg.auth[site.id]) }
                    } catch (e: Exception) {
                        null
                    }
                    json(ActionStateResponse(state))
                }
            }
            "/favorites" -> favorites(req)
            "/history" -> history(req)
            "/translate" -> {
                val body = req.bodyText().let { AppJson.decodeFromString<TranslateRequest>(it) }
                if (body.texts.isEmpty()) return errorResp(400, "bad_request", "没有需要翻译的文本")
                val total = body.texts.sumOf { it.length }
                if (total > 16_000 || body.texts.size > 40) return errorResp(400, "too_large", "单次翻译内容过多，请分批")
                json(translator.translate(body.texts, body.providerId, body.target))
            }
            "/translate/providers" -> json(ProviderListResponse(translator.providers()))
            "/translate/test" -> {
                val body = req.bodyText().let { AppJson.decodeFromString<ProviderTestBody>(it) }
                json(translator.test(body.providerId))
            }
            "/debug/logs" -> {
                val crash = runCatching {
                    val f = File(platform.dataDir, "last-crash.txt")
                    if (f.exists()) f.readText().lines().take(80) else emptyList()
                }.getOrDefault(emptyList())
                val extra = listOf(
                    "mode=${platform.mode} version=${platform.versionName}",
                    "dataDir=${platform.dataDir.absolutePath}",
                ) + DebugLog.snapshot() + (if (crash.isEmpty()) emptyList() else listOf("--- last crash ---") + crash)
                MiniServer.jsonResp(200, AppJson.encodeToString(mapOf("lines" to extra)))
            }
            else -> errorResp(404, "not_found", "未知接口 $sub")
        }
    }

    private fun favorites(req: MiniServer.Req): MiniServer.Resp {
        val items = readItems(favoritesFile).toMutableList()
        return when (req.method) {
            "POST" -> {
                val body = AppJson.decodeFromString<ItemBody>(req.bodyText())
                val item = body.item ?: return errorResp(400, "bad_request", "缺少 item")
                items.removeAll { it.site == item.site && it.id == item.id }
                items.add(0, item)
                writeItems(favoritesFile, items.take(2000))
                json(ItemsResponse(items))
            }
            "DELETE" -> {
                val site = req.q("site") ?: ""
                val id = req.q("id") ?: ""
                items.removeAll { it.site == site && it.id == id }
                writeItems(favoritesFile, items)
                json(ItemsResponse(items))
            }
            else -> json(ItemsResponse(items))
        }
    }

    private fun history(req: MiniServer.Req): MiniServer.Resp {
        val items = readItems(historyFile).toMutableList()
        if (req.method == "POST") {
            val body = AppJson.decodeFromString<ItemBody>(req.bodyText())
            val item = body.item
            if (item != null) {
                items.removeAll { it.site == item.site && it.id == item.id }
                items.add(0, item)
                writeItems(historyFile, items.take(300))
            }
        }
        return json(ItemsResponse(items))
    }

    private fun readItems(file: File): List<Item> {
        if (!file.exists()) return emptyList()
        return try {
            AppJson.decodeFromString<ItemsResponse>(file.readText()).items
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeItems(file: File, items: List<Item>) {
        runCatching {
            ensureDir(file.parentFile ?: File("."))
            file.writeText(AppJson.encodeToString(ItemsResponse(items)))
        }
    }

    // ---------- 聚合与过滤 ----------

    private suspend fun aggregate(
        siteParam: String?,
        cfg: AppConfig,
        needed: Set<Capability>,
        block: suspend (Site) -> Feed,
    ): List<Feed> {
        val ids = when {
            siteParam.isNullOrBlank() || siteParam == "all" -> cfg.enabledSites
            else -> siteParam.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        }
        val targets = ids.mapNotNull { siteMap[it] }.filter { site -> site.caps.any { it in needed } }
        if (targets.isEmpty()) return emptyList()
        return coroutineScope {
            targets.map { site ->
                async(Dispatchers.IO) {
                    withTimeoutOrNull(25_000) {
                        try {
                            block(site)
                        } catch (e: Exception) {
                            Feed(site = site.id, error = e.message ?: "请求失败")
                        }
                    } ?: Feed(site = site.id, error = "请求超时")
                }
            }.awaitAll()
        }
    }

    private fun Feed.clean(cfg: AppConfig): Feed = copy(
        items = items.filter { keepItem(it, cfg) },
        error = error?.take(300),
    )

    private fun keepItem(item: Item, cfg: AppConfig): Boolean {
        if (!cfg.showNsfw && item.rating != null && item.rating != "safe") return false
        val tags = item.tags.map { it.trim().lowercase() }
        // 通用站点（Pixiv / Rule 34）的兽圈过滤：只保留明确兽人相关的作品
        if (cfg.furryOnly) {
            val site = siteMap[item.site]
            if (site != null && site.isGeneral) {
                if (tags.isNotEmpty() && !looksFurry(tags)) return false
            }
        }
        val black = cfg.blacklistTags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        for (b in black) {
            if (tags.any { it == b || it.startsWith("$b:") || it.contains(b) }) return false
            if (item.title?.lowercase()?.contains(b) == true) return false
        }
        return true
    }

    /** 判定一组标签是否属于兽人/兽人相关（含日文标签与常见兽圈 IP）。 */
    private fun looksFurry(tags: List<String>): Boolean {
        for (t in tags) {
            val clean = t.replace('_', ' ').trim()
            if (clean in FURRY_STRONG_TAGS) return true
            if (t in FURRY_STRONG_TAGS) return true
        }
        return false
    }

    private fun authStatus(cfg: AppConfig): AuthStatusResponse {
        val map = mutableMapOf<String, SiteAuthStatus>()
        for (s in sites) {
            val a = cfg.auth[s.id]
            map[s.id] = SiteAuthStatus(
                loggedIn = isLoggedIn(a),
                displayName = a?.displayName ?: a?.username,
                mode = when {
                    a == null -> null
                    !a.cookie.isNullOrBlank() -> "cookie"
                    !a.apiKey.isNullOrBlank() -> "apikey"
                    else -> "password"
                },
            )
        }
        return AuthStatusResponse(map)
    }

    // ---------- 小工具 ----------

    private inline fun <reified T> json(value: T): MiniServer.Resp =
        MiniServer.jsonResp(200, AppJson.encodeToString(value))

    private fun errorResp(status: Int, code: String, message: String): MiniServer.Resp =
        MiniServer.jsonResp(
            status,
            """{"error":${MiniServer.quote(code)},"message":${MiniServer.quote(message)}}""",
        )

    private fun parseCookiePairs(raw: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        raw.split(';', '\n').forEach { seg ->
            val s = seg.trim()
            if (s.isEmpty()) return@forEach
            val i = s.indexOf('=')
            if (i > 0) map[s.substring(0, i).trim()] = s.substring(i + 1).trim()
        }
        return map
    }

    private fun clamp(v: Int, min: Int, max: Int): Int = if (v < min) min else if (v > max) max else v

    companion object {
        /**
         * 通用站点兽圈过滤用的强信号标签：含日文（Pixiv）与欧美 booru（Rule 34）常用兽圈标签。
         * 只放「明确指向兽人/拟人动物」的标签，避免误杀（故不含 cat/dog/animal 等泛词）。
         */
        val FURRY_STRONG_TAGS: Set<String> = setOf(
            "furry", "fur", "anthro", "anthropomorphic", "anthropomorphism", "furry only", "furry_only",
            "fursona", "fursuit", "scalie", "feral", "feral only", "yiff", "kemono", "kemonomimi",
            "kemono friends", "けものフレンズ", "ケモノ", "けもの", "獣人", "獸人", "兽人", "兽圈",
            "ケモミミ", "獣耳", "兽耳", "オスケモ", "メスケモ", "獣", "動物", "animal", "anthropo",
            "pokemon", "pokémon", "digimon", "mlp", "my little pony", "my_little_pony", "sonic",
            "zootopia", "beastars", "animal crossing", "animal_crossing", "transformers", "werewolf",
            "dragon", "canine", "feline", "equine", "scalies", "paw", "paws", "furry porn", "furry art",
        )
    }
}
