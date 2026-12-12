// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.data

import android.content.Context
import android.net.Uri
import com.furhub.core.*
import com.furhub.site.*
import com.furhub.sites.Registry
import com.furhub.sites.WeasylSite
import com.furhub.translate.Translator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.encodeToString
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

/** Native 版数据中枢：直接调用 :core 的站点适配器，不再经过本地 HTTP 服务。 */
object AppRepo {
    lateinit var platform: Platform
        private set
    lateinit var configStore: ConfigStore
        private set
    lateinit var translator: Translator
        private set
    private lateinit var favoritesFile: File
    private lateinit var historyFile: File

    private val _config = MutableStateFlow<AppConfig>(AppConfig())
    val config: StateFlow<AppConfig> get() = _config

    val sites: List<Site> by lazy { Registry.sites() }
    private val siteMap: Map<String, Site> by lazy { sites.associateBy { it.id } }
    fun site(id: String?): Site? = id?.let { siteMap[it] }
    fun siteInfo(id: String?): SiteInfo? = site(id)?.info()

    fun init(ctx: Context) {
        platform = AndroidPlatform(ctx)
        configStore = ConfigStore(File(platform.dataDir, "native-config.json"))
        translator = Translator({ configStore.load() }, File(platform.dataDir, "native-translation-cache.json"))
        favoritesFile = File(platform.dataDir, "native-favorites.json")
        historyFile = File(platform.dataDir, "native-history.json")
        // 本地推荐引擎：画像/共现/历史持久化在 dataDir/recommend.json（纯本地，无 AI）
        runCatching { RecommendationEngine.init(platform.dataDir) }
        _config.value = configStore.load()
    }

    fun reloadConfig() { _config.value = configStore.load() }

    fun updateConfig(block: (AppConfig) -> AppConfig): AppConfig {
        val next = configStore.update(block)
        _config.value = next
        return next
    }

    // ---------------- feed / search ----------------

    fun targetSites(siteIds: List<String>?, needed: Set<Capability> = emptySet()): List<Site> {
        val cfg = configStore.load()
        val enabled = cfg.enabledSites.toSet()
        val ids = siteIds?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() } ?: cfg.enabledSites
        return ids.mapNotNull { siteMap[it] }
            .filter { s -> (needed.isEmpty() || s.caps.any { it in needed }) && (s.id in enabled || siteIds != null) }
    }

    private suspend fun aggregate(siteIds: List<String>?, needed: Set<Capability>, block: suspend (Site) -> Feed): List<Feed> = coroutineScope {
        val cfg = configStore.load()
        val targets = targetSites(siteIds, needed)
        targets.map { s ->
            async(Dispatchers.IO) {
                val t0 = System.currentTimeMillis()
                val out = withTimeoutOrNull(20_000) {
                    try { block(s) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                        diag("aggregate", s.id, t0, e.message)
                        Feed(site = s.id, error = e.message ?: "请求失败")
                    }
                } ?: Feed(site = s.id, error = "请求超时").also { diag("aggregate", s.id, t0, "timeout") }
                out.cleanBy(cfg, siteMap)
            }
        }.awaitAll()
    }

    suspend fun feed(siteIds: List<String>?, mode: FeedMode, period: Period, tag: String?, page: Int, limit: Int): List<Feed> =
        aggregate(siteIds, when (mode) {
            FeedMode.HOT -> setOf(Capability.HOT)
            FeedMode.NEW -> setOf(Capability.NEW)
            FeedMode.TOP -> setOf(Capability.TOP)
            FeedMode.FOLLOWING -> setOf(Capability.FOLLOWING)
            FeedMode.FAVORITES -> setOf(Capability.FAVORITES)
        }) { s -> s.feed(mode, period, tag, page, limit, configStore.load().auth[s.id], configStore.load().showNsfw) }

    suspend fun search(
        query: String,
        siteIds: List<String>?,
        order: SearchOrder,
        page: Int,
        limit: Int,
        timeRange: LongRange? = null,
    ): List<Feed> {
        val feeds = aggregate(siteIds, setOf(Capability.SEARCH)) { s ->
            s.search(
                query, order, page, limit,
                configStore.load().auth[s.id], configStore.load().showNsfw, timeRange,
            )
        }
        // 搜索关键词作为弱信号（0.6）喂给本地推荐引擎；引擎内部 10 分钟去重
        if (query.isNotBlank() && page <= 1) {
            runCatching { RecommendationEngine.recordSearch(query) }
        }
        return feeds
    }

    suspend fun following(siteIds: List<String>?, page: Int): List<Feed> =
        aggregate(siteIds, setOf(Capability.FOLLOWING)) { s ->
            val auth = configStore.load().auth[s.id]
            if (auth == null) Feed(site = s.id, error = "未登录 ${s.id}") else s.feed(FeedMode.FOLLOWING, Period.WEEK, null, page, 30, auth, true)
        }

    /**
     * 跨站点聚合排序：
     * - NEW：按发布时间倒序（各站 createdAt 统一为 epoch ms）；
     * - HOT/TOP：按「站点内排名」轮转交织（每站的热门第 1 名、第 2 名…交替），
     *   避免某个站点一次占满整屏，同时保持各站自己的热度排序。
     */
    fun mergeFeedItems(feeds: List<Feed>, mode: FeedMode): List<Item> {
        val lists = feeds.filter { it.error.isNullOrBlank() && it.items.isNotEmpty() }.map { it.items }
        if (lists.size <= 1) return lists.firstOrNull().orEmpty()
        if (mode == FeedMode.NEW || mode == FeedMode.FOLLOWING) {
            return lists.flatten()
                .filter { it.id.isNotBlank() }
                .sortedByDescending { it.createdAt ?: 0L }
                .distinctBy { it.site + ":" + it.id }
        }
        val out = ArrayList<Item>()
        val max = lists.maxOf { it.size }
        for (i in 0 until max) {
            lists.forEach { list -> if (i < list.size) out.add(list[i]) }
        }
        return out.distinctBy { it.site + ":" + it.id }
    }

    /** 站点收藏流（需要该站点已登录）：直接复用各站点实现的 FeedMode.FAVORITES。 */
    suspend fun siteFavorites(siteId: String, page: Int, limit: Int): Feed = withContext(Dispatchers.IO) {
        val s = site(siteId) ?: throw ApiException("bad_site", "未知站点")
        val cfg = configStore.load()
        val feed = withTimeoutOrNull(30_000) {
            s.feed(FeedMode.FAVORITES, Period.ALL, null, page, limit, cfg.auth[s.id], cfg.showNsfw)
        } ?: Feed(site = siteId, page = page, error = "请求超时，请重试")
        val cleaned = feed.cleanBy(cfg, siteMap)
        // 站点收藏批量喂入推荐引擎（强信号 2.5；同一作品只计一次）
        if (cleaned.error.isNullOrBlank() && cleaned.items.isNotEmpty()) {
            runCatching { RecommendationEngine.recordSiteFavorites(siteId, cleaned.items) }
        }
        cleaned
    }

    /** 可在 App 内浏览「站点收藏」的站点（已登录且声明支持）。 */
    fun favoritesSites(): List<SiteInfo> {
        val cfg = configStore.load()
        return sites.filter { s ->
            s.id in cfg.enabledSites && cfg.auth[s.id] != null && s.caps.contains(Capability.FAVORITES)
        }.map { it.info() }
    }

    suspend fun post(siteId: String, id: String): PostDetail = withContext(Dispatchers.IO) {
        val s = site(siteId) ?: throw ApiException("bad_site", "未知站点")
        val t0 = System.currentTimeMillis()
        try {
            val detail = withTimeoutOrNull(30_000) { s.post(id, configStore.load().auth[s.id]) }
                ?: throw ApiException("timeout", "站点响应超时，请稍后重试")
            // 详情页成功打开 = 一次浏览信号（引擎内部 5 分钟去重，避免和列表点击重复计）
            runCatching { RecommendationEngine.recordView(detail.item) }
            detail
        } catch (e: Exception) {
            diag("post", siteId, t0, e.message); throw e
        } finally { diagOk("post", siteId, t0) }
    }

    suspend fun artist(siteId: String, name: String, page: Int): ArtistProfile = withContext(Dispatchers.IO) {
        val s = site(siteId) ?: throw ApiException("bad_site", "未知站点")
        val cfg = configStore.load()
        val t0 = System.currentTimeMillis()
        try {
            val profile = withTimeoutOrNull(30_000) { s.artist(name, page, cfg.auth[s.id]) }
                ?: throw ApiException("timeout", "画师页响应超时，请检查网络后重试")
            profile.copy(feed = profile.feed?.cleanBy(cfg, siteMap))
        } catch (e: Exception) {
            diag("artist", siteId, t0, e.message); throw e
        } finally { diagOk("artist", siteId, t0) }
    }

    suspend fun novels(siteIds: List<String>?, query: String?, page: Int): List<Feed> =
        aggregate(siteIds, setOf(Capability.NOVEL)) { s ->
            s.novels(query, page, configStore.load().auth[s.id], configStore.load().showNsfw)
        }

    suspend fun novel(siteId: String, id: String): NovelDetail = withContext(Dispatchers.IO) {
        val s = site(siteId) ?: throw ApiException("bad_site", "未知站点")
        withTimeoutOrNull(30_000) { s.novel(id, configStore.load().auth[s.id]) }
            ?: throw ApiException("timeout", "小说加载超时，请重试")
    }

    suspend fun tagSuggest(siteId: String?, q: String): List<TagSuggestion> = withContext(Dispatchers.IO) {
        val s = site(siteId) ?: sites.firstOrNull { it.caps.contains(Capability.TAGS) } ?: return@withContext emptyList()
        if (q.length < 2) emptyList() else s.tagSuggest(q)
    }

    // ---------------- actions ----------------

    suspend fun actionState(siteId: String, id: String): ActionState? = withContext(Dispatchers.IO) {
        val s = site(siteId) ?: return@withContext null
        try { withTimeoutOrNull(15_000) { s.actionState(id, configStore.load().auth[s.id]) } } catch (_: Exception) { null }
    }

    suspend fun interact(siteId: String, id: String, action: String): ActionState? = withContext(Dispatchers.IO) {
        val s = site(siteId) ?: throw ApiException("bad_site", "未知站点")
        s.interact(id, action, configStore.load().auth[s.id])
    }

    // ---------------- translate ----------------

    suspend fun translate(texts: List<String>, target: String? = null, context: String? = null): TranslateResponse =
        withContext(Dispatchers.IO) { translator.translate(texts, null, target, context) }

    fun providers(): List<ProviderInfo> = translator.providers()

    suspend fun testProvider(id: String): SimpleResult = withContext(Dispatchers.IO) { translator.test(id) }

    // ---------------- auth ----------------

    fun authStatus(): Map<String, SiteAuthStatus> {
        val cfg = configStore.load()
        return sites.associate { s ->
            val a = cfg.auth[s.id]
            s.id to SiteAuthStatus(
                loggedIn = a != null && (!a.cookie.isNullOrBlank() || !a.apiKey.isNullOrBlank() || !a.extra["sid"].isNullOrBlank()),
                displayName = a?.displayName ?: a?.username,
                mode = when {
                    a == null -> null
                    !a.cookie.isNullOrBlank() -> "cookie"
                    !a.apiKey.isNullOrBlank() -> "apikey"
                    else -> "password"
                },
            )
        }
    }

    fun saveAuth(siteId: String, auth: SiteAuth) {
        updateConfig { it.copy(auth = it.auth + (siteId to auth)) }
    }

    fun shouldRefreshAfterWebLogin(siteId: String) {}

    suspend fun login(siteId: String, username: String, password: String): SiteAuth = withContext(Dispatchers.IO) {
        val s = site(siteId) ?: throw ApiException("bad_site", "未知站点")
        val auth = s.login(username, password) ?: throw ApiException("login_unsupported", "该站点不支持账号密码登录，请用网页登录")
        val stored = auth.copy(displayName = auth.displayName ?: username)
        saveAuth(siteId, stored)
        stored
    }

    suspend fun validateCookie(siteId: String, cookie: String, extra: Map<String, String> = emptyMap()): Boolean = withContext(Dispatchers.IO) {
        val s = site(siteId) ?: return@withContext false
        val auth = SiteAuth(cookie = cookie.trim(), extra = extra, displayName = "Cookie 登录")
        val valid = try { withTimeoutOrNull(15_000) { s.validate(auth) } ?: true } catch (_: Exception) { true }
        saveAuth(siteId, auth)
        valid
    }

    fun saveApiKey(siteId: String, username: String, apiKey: String) {
        saveAuth(siteId, SiteAuth(username = username.ifBlank { null }, apiKey = apiKey.trim(), displayName = username.ifBlank { "API Key" }))
    }

    fun logout(siteId: String) {
        updateConfig { it.copy(auth = it.auth - siteId) }
    }

    // ---------------- favorites / history （本地） ----------------

    private val favCache = ConcurrentHashMap<String, Boolean>()

    fun favorites(): List<Item> = readItems(favoritesFile)
    fun isFavorite(item: Item): Boolean = favorites().any { it.site == item.site && it.id == item.id }
    fun toggleFavorite(item: Item): Boolean {
        val items = favorites().toMutableList()
        val existed = items.removeAll { it.site == item.site && it.id == item.id }
        if (existed) writeItems(favoritesFile, items) else writeItems(favoritesFile, (listOf(item) + items).take(2000))
        // 收藏 / 取消收藏：强信号（引擎内部即时增量更新画像）
        runCatching { RecommendationEngine.recordFavorite(item, added = !existed) }
        return !existed
    }

    fun history(): List<Item> = readItems(historyFile)
    fun addHistory(item: Item) {
        val items = history().toMutableList()
        items.removeAll { it.site == item.site && it.id == item.id }
        writeItems(historyFile, (listOf(item) + items).take(300))
        // 浏览历史：弱信号（同一作品重复打开权重递减，详情页/列表打开都会走到这里）
        runCatching { RecommendationEngine.recordView(item) }
    }

    private fun readItems(file: File): List<Item> = try {
        if (file.exists()) AppJson.decodeFromString<ItemsResponse>(file.readText()).items else emptyList()
    } catch (_: Exception) { emptyList() }

    private fun writeItems(file: File, items: List<Item>) {
        runCatching { file.writeText(AppJson.encodeToString(ItemsResponse(items))) }
    }

    // ---------------- 大家都在搜 / 最近搜索 ----------------

    private var trendingCache: Pair<Long, List<TagSuggestion>>? = null
    private val TRENDING_STOP = setOf(
        "hi_res", "digital_media_(artwork)", "anthro", "male", "female", "solo", "duo", "group",
        "text", "english_text", "clothed", "nude", "genitals", "penis", "vagina", "breasts", "nipples",
        "simple_background", "detailed_background", "absurd_res", "superabsurd_res", "huge_filesize",
        "sound_warning", "animated", "webm", "3d_(artwork)", "photo_(medium)",
    )

    /** 「大家都在搜」：e621 近期热门作品标签频率 + 全站高频标签兜底。缓存 10 分钟。 */
    suspend fun trendingTags(limit: Int = 14): List<TagSuggestion> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        trendingCache?.let { if (now - it.first < 10 * 60_000) return@withContext it.second }
        val result = linkedMapOf<String, Int>()
        // 1) 近期热门作品的高频标签（更能代表“当下”）
        runCatching {
            val date = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
            val tags = "order:hotness date:${date.minusDays(7)}..$date"
            val raw = Http.textCached(
                "https://e621.net/posts.json?tags=" + Http.enc(tags) + "&limit=40",
                mapOf("Accept" to "application/json"),
                ttlMs = 5 * 60_000,
            )
            val arr = AppJson.parseToJsonElement(raw).jsonArray
            for (post in arr) {
                post.jsonObject["tags"]?.jsonArray?.forEach { t ->
                    val name = t.jsonPrimitive.content
                    if (name.length in 3..32 && name !in TRENDING_STOP && !name.contains("(") && !name.contains(":")) {
                        result[name] = (result[name] ?: 0) + 1
                    }
                }
            }
        }
        // 2) 兜底：e621 全站标签使用量
        if (result.size < 8) {
            runCatching {
                val raw = Http.textCached(
                    "https://e621.net/tags.json?search%5Border%5D=count&limit=30",
                    mapOf("Accept" to "application/json"),
                    ttlMs = 30 * 60_000,
                )
                val arr = AppJson.parseToJsonElement(raw).jsonArray
                for (el in arr) {
                    val o = el.jsonObject
                    val name = o["name"]?.jsonPrimitive?.contentOrNull ?: continue
                    if (name.length in 3..32 && name !in TRENDING_STOP && !name.contains("(")) {
                        if (!result.containsKey(name)) result[name] = (o["post_count"]?.jsonPrimitive?.intOrNull ?: 0)
                    }
                }
            }
        }
        val out = result.entries.sortedByDescending { it.value }.take(limit)
            .map { TagSuggestion(it.key, it.value.takeIf { v -> v > 0 }) }
        trendingCache = now to out
        out
    }

    private val recentSearchesFile: File get() = File(platform.dataDir, "recent-searches.json")

    fun recentSearches(): List<String> = try {
        if (recentSearchesFile.exists()) AppJson.decodeFromString<List<String>>(recentSearchesFile.readText()) else emptyList()
    } catch (_: Exception) { emptyList() }

    fun addRecentSearch(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val items = recentSearches().toMutableList()
        items.removeAll { it.equals(q, ignoreCase = true) }
        items.add(0, q)
        runCatching { recentSearchesFile.writeText(AppJson.encodeToString(items.take(12))) }
    }

    fun clearRecentSearches() {
        runCatching { recentSearchesFile.writeText("[]") }
    }

    /** 站点连通自检：并发跑 feed + search，产出可复制文本（不含密文）。 */
    suspend fun selfTestText(): String = withContext(Dispatchers.IO) {
        val cfg = configStore.load()
        val sb = StringBuilder("=== 站点自检 ").append(hhmmss()).append(" ===\n")
        coroutineScope {
            sites.map { s ->
                async {
                    val t0 = System.currentTimeMillis()
                    var out = s.id + " feed="
                    try {
                        val f = withTimeoutOrNull(20_000) {
                            s.feed(FeedMode.NEW, Period.WEEK, null, 1, 10, cfg.auth[s.id], cfg.showNsfw)
                        }
                        out += if (f == null) "TIMEOUT" else "${f.items.size}项" + (f.error?.let { "/ERR:$it" } ?: "")
                    } catch (e: Exception) { out += "ERR:${e.message}" }
                    out += " | search="
                    try {
                        val f = withTimeoutOrNull(20_000) {
                            s.search("wolf", SearchOrder.RELEVANCE, 1, 10, cfg.auth[s.id], cfg.showNsfw)
                        }
                        out += if (f == null) "TIMEOUT" else "${f.items.size}项" + (f.error?.let { "/ERR:$it" } ?: "")
                    } catch (e: Exception) { out += "ERR:${e.message}" }
                    out += " | ${System.currentTimeMillis() - t0}ms"
                    out
                }
            }.awaitAll().sorted().forEach { sb.append(it).append('\n') }
        }
        sb.toString()
    }

    // ---------------- 诊断日志（用户可复制反馈） ----------------

    private val diagLock = Any()
    private val diagLines = ArrayDeque<String>()

    private fun diag(op: String, siteId: String, t0: Long, err: String?) {
        val ms = System.currentTimeMillis() - t0
        val line = "${hhmmss()} $op $siteId ${ms}ms ERR ${err ?: "?"}"
        synchronized(diagLock) {
            diagLines.addLast(line)
            while (diagLines.size > 40) diagLines.removeFirst()
        }
    }

    private fun diagOk(op: String, siteId: String, t0: Long) {
        val ms = System.currentTimeMillis() - t0
        synchronized(diagLock) {
            val line = "${hhmmss()} $op $siteId ${ms}ms OK"
            // 成功也记一行，便于判断是超时还是没发请求
            diagLines.addLast(line)
            while (diagLines.size > 60) diagLines.removeFirst()
        }
    }

    private fun hhmmss(): String = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())

    /** 供 UI 复制给开发者的脱敏诊断文本。 */
    fun diagText(): String {
        val cfg = configStore.load()
        val sb = StringBuilder()
        sb.append("FurHub Native ").append(platform.versionName).append("  ").append(hhmmss()).append('\n')
        sb.append("enabled=").append(cfg.enabledSites.joinToString(","))
            .append(" furryOnly=").append(cfg.furryOnly)
            .append(" showNsfw=").append(cfg.showNsfw)
            .append(" theme=").append(cfg.theme).append('\n')
        sb.append("auth=")
        sites.forEach { s ->
            val a = cfg.auth[s.id]
            sb.append(s.id).append(':')
            if (a == null) sb.append("none") else sb.append("cookie=").append(!a.cookie.isNullOrBlank())
                .append(",key=").append(!a.apiKey.isNullOrBlank())
            sb.append(' ')
        }
        sb.append('\n').append("--- recent ---\n")
        synchronized(diagLock) { diagLines.forEach { sb.append(it).append('\n') } }
        return sb.toString()
    }

    // ---------------- images ----------------

    data class ResolvedImage(val url: String, val headers: Map<String, String>)

    private val imageCache = ConcurrentHashMap<String, ResolvedImage>()

    /** 把站点适配器输出的 /img?s=&u= 代理地址还原成直连地址 + 站点请求头 */
    fun resolveImage(proxyUrl: String?): ResolvedImage? {
        if (proxyUrl.isNullOrBlank()) return null
        imageCache[proxyUrl]?.let { return it }
        val resolved = if (proxyUrl.startsWith("/img?")) {
            try {
                var site = ""
                var raw = ""
                Uri.parse("http://x$proxyUrl").let { u ->
                    site = u.getQueryParameter("s") ?: ""
                    raw = u.getQueryParameter("u") ?: ""
                }
                if (raw.isBlank()) null else ResolvedImage(if (raw.startsWith("//")) "https:$raw" else raw, headersForSite(site))
            } catch (_: Exception) { null }
        } else {
            // 少数适配器/历史数据会给裸 URL：按 CDN 主机识别站点，避免丢掉站点 UA/Referer
            val raw = if (proxyUrl.startsWith("//")) "https:$proxyUrl" else proxyUrl
            ResolvedImage(raw, headersForSite(siteIdForImageHost(raw)))
        }
        if (resolved != null) imageCache[proxyUrl] = resolved
        return resolved
    }

    /** 裸图片 URL 的站点识别（只认有防盗链/UA 要求的 CDN 主机；其它返回 ""）。 */
    private fun siteIdForImageHost(url: String): String {
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull() ?: return ""
        return when {
            host == "weasyl.com" || host.endsWith(".weasyl.com") -> "weasyl"
            else -> ""
        }
    }

    fun headersForSite(siteId: String): Map<String, String> = buildMap {
        put("User-Agent", Http.UA)
        put("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        when (siteId) {
            "pixiv" -> put("Referer", "https://www.pixiv.net/")
            "furaffinity" -> put("Referer", "https://www.furaffinity.net/")
            "furbooru" -> put("Referer", "https://furbooru.org/")
            "inkbunny" -> put("Referer", "https://inkbunny.net/")
            "sofurry" -> put("Referer", "https://www.sofurry.com/")
            "rule34" -> put("Referer", "https://rule34.xxx/")
            "e621" -> put("Referer", "https://e621.net/")
            "weasyl" -> {
                // Weasyl 主站与 cdn.weasyl.com 共用 Cloudflare WAF：全局 Http.UA 含 Mozilla/Chrome
                // 前缀会被判定「浏览器伪装流量」直接 403；CGN 只放行 App 自报 UA（2026-12 真机实测）。
                put("User-Agent", WeasylSite.USER_AGENT)
                put("Referer", "https://www.weasyl.com/")
            }
        }
    }
}

/** 统一过滤：NSFW 开关、兽圈过滤（通用站点）、黑名单。 */
fun Feed.cleanBy(cfg: AppConfig, siteMap: Map<String, Site>): Feed = copy(
    items = items.filter { keepItem(it, cfg, siteMap) },
    error = error?.take(400),
)

private val FURRY_MARKERS = setOf(
    "furry", "fur", "anthro", "anthropomorphic", "fursona", "fursuit", "scalie", "feral", "yiff",
    "kemono", "kemonomimi", "ケモノ", "けもの", "獣人", "獸人", "兽人", "ケモミミ", "獣耳", "兽耳",
    "オスケモ", "メスケモ", "pokemon", "pokémon", "digimon", "mlp", "my little pony", "sonic",
    "zootopia", "beastars", "animal crossing", "けものフレンズ", "kemono friends", "dragon", "canine",
    "feline", "equine", "scalies", "werewolf", "yiff",
)

fun keepItem(item: Item, cfg: AppConfig, siteMap: Map<String, Site>): Boolean {
    if (!cfg.showNsfw && item.rating != null && item.rating != "safe") return false
    val tags = item.tags.map { it.trim().lowercase() }
    if (cfg.furryOnly) {
        val site = siteMap[item.site]
        if (site != null && site.isGeneral && tags.isNotEmpty()) {
            val furry = tags.any { t ->
                val clean = t.replace('_', ' ')
                FURRY_MARKERS.any { m -> clean == m || clean.contains(m) }
            }
            if (!furry) return false
        }
    }
    for (b in cfg.blacklistTags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }) {
        if (tags.any { it.contains(b) }) return false
        if (item.title?.lowercase()?.contains(b) == true) return false
    }
    return true
}
