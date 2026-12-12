// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.data

import com.furhub.core.AppJson
import com.furhub.core.Item
import com.furhub.site.FeedMode
import com.furhub.site.Period
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * FurHub 本地推荐引擎（纯本地算法，不依赖 AI）：
 *
 * - 行为信号采集：浏览（弱）、本地收藏（强）、站点收藏（强）、搜索词（弱）、
 *   点赞（若可拿到，强）；每条信号即时增量更新画像（O(tags)），读取时按时间做惰性衰减。
 * - 画像：tag / 作者 / 站点 / rating 偏好，其中 tag 分数再乘 IDF（用本地见过的作品标签
 *   文档频率估算），并过滤 male/solo/hi_res 这类泛标签，避免画像被通用 tag 主导。
 * - 推荐：候选 = 多站点 HOT + NEW 池（进程内缓存 90s）+ 收藏作者的未看作品；
 *   打分 = tag 画像 × IDF + 作者画像 ×2 + 站点画像 + 新鲜度 − 已看惩罚；
 *   最终做 MMR 多样性重排（同作者 ≤2、同最高 tag ≤3、同站点上限，60% 高分 + 40% 探索）。
 * - 「猜你想搜」：60% 画像高分 tag + 40% 共现探索 tag，稀疏时用站点热门补。
 * - 持久化到 dataDir/recommend.json，节流（每 8 次更新或 30s）在 IO 线程写入。
 *
 * 线程模型：所有写操作 synchronized（主线程 O(tags) 很快）；recommend/recommendTags
 * 是 suspend 且整体切到 Dispatchers.Default，候选池网络请求由 AppRepo 内部切 IO。
 */
object RecommendationEngine {

    // ── 权重 / 衰减 / 上限参数 ────────────────────────────────────────────────
    private const val VIEW_WEIGHT = 1.0
    private const val FAV_WEIGHT = 3.0
    private const val SITE_FAV_WEIGHT = 2.5
    private const val LIKE_WEIGHT = 1.5
    private const val SEARCH_WEIGHT = 0.6

    /** 弱信号半衰期：7 天。 */
    private const val HALF_LIFE_WEAK_MS = 7L * 24 * 60 * 60 * 1000

    /** 强信号（收藏/站点收藏/点赞）半衰期 30 天：比浏览衰减慢，保留偏好基线。 */
    private const val HALF_LIFE_STRONG_MS = 30L * 24 * 60 * 60 * 1000

    /** 同一作品 5 分钟内重复打开（详情页 post + addHistory 双钩子）只计一次浏览。 */
    private const val VIEW_DEBOUNCE_MS = 5 * 60_000L

    /** 同一搜索词 10 分钟内重复提交只计一次弱信号。 */
    private const val SEARCH_DEBOUNCE_MS = 10 * 60_000L

    private const val SAVE_EVERY_UPDATES = 10
    private const val SAVE_MIN_INTERVAL_MS = 30_000L

    /** 候选池进程内缓存：90s 内「换一批/重进页面」不重复打站点接口。 */
    private const val CANDIDATE_TTL_MS = 90_000L

    /** 「换一批」记忆最近几批推荐，避免短时间内重复推同一批。 */
    private const val RECENT_BATCH_MEMORY = 3

    // MMR / 多样性参数
    private const val MMR_LAMBDA = 0.65
    private const val EXPLORE_RATIO = 0.4
    private const val MAX_AUTHOR_PER_BATCH = 2
    private const val MAX_TOP_TAG_PER_BATCH = 3

    /** 泛标签：不进画像、不参与打分（站点/评分/媒介等通用 tag）。 */
    private val GENERIC_TAGS = setOf(
        "male", "female", "solo", "duo", "group", "anthro", "feral", "human", "humanoid",
        "hi_res", "hi-res", "absurd_res", "superabsurd_res", "huge_filesize",
        "digital_media_(artwork)", "traditional_media_(artwork)", "3d_(artwork)", "photo_(medium)",
        "mixed_media", "comic", "sketch", "line_art", "monochrome", "greyscale", "color",
        "safe", "questionable", "explicit", "general", "sfw", "nsfw",
        "clothed", "nude", "nudity", "simple_background", "detailed_background", "transparent_background",
        "white_background", "text", "english_text", "commentary", "commentary_request",
        "sound_warning", "animated", "webm", "gif", "video", "novel", "story", "short_story",
        "1boy", "1girl", "multiple_boys", "multiple_girls", "solo_focus", "portrait", "full_body",
        "male/male", "male/female", "female/female", "intersex", "ambiguous_gender", "unknown_artist",
        "hi_res_comic", "comic_page", "page", "cover", "title_card",
    )

    // ── 持久化模型 ────────────────────────────────────────────────────────────

    /** 画像权重：strong=收藏类（半衰期 30d），weak=浏览/搜索（半衰期 7d）。 */
    @Serializable
    data class RecWeight(
        var strong: Double = 0.0,
        var weak: Double = 0.0,
        var ts: Long = 0L,
    )

    @Serializable
    data class RecState(
        val version: Int = 1,
        val tags: Map<String, RecWeight> = emptyMap(),
        val authors: Map<String, RecWeight> = emptyMap(),
        val sites: Map<String, RecWeight> = emptyMap(),
        /** 本地见过的作品里，tag 的文档频率（含候选池估算用）。 */
        val tagDf: Map<String, Int> = emptyMap(),
        /** tag 共现矩阵：tag -> (otherTag -> 次数)，用于「猜你想搜」探索。 */
        val cooc: Map<String, Map<String, Int>> = emptyMap(),
        val viewCounts: Map<String, Int> = emptyMap(),
        /** 作品 key -> 最近一次被看到的时间。 */
        val seen: Map<String, Long> = emptyMap(),
        /** 本地收藏过的作品 key -> 时间。 */
        val saved: Map<String, Long> = emptyMap(),
        /** 站点收藏喂入过的作品 key -> 时间（避免翻页重复加权）。 */
        val siteFav: Map<String, Long> = emptyMap(),
        /** 搜索词最近一次计入时间（去重）。 */
        val lastSearches: Map<String, Long> = emptyMap(),
        var ratingSfw: Double = 0.0,
        var ratingNsfw: Double = 0.0,
        var docCount: Int = 0,
        var signalCount: Int = 0,
        var updatedAt: Long = 0L,
    )

    /** 一次推荐结果。 */
    data class Recommendation(
        val items: List<Item>,
        val coldStart: Boolean,
        val profileStrength: Double,
        val reason: String = "",
    )

    /** 「猜你想搜」的一个 tag 及分数（UI 按分数排序）。 */
    data class TagScore(val name: String, val score: Double)

    // ── 运行时状态 ────────────────────────────────────────────────────────────

    private val lock = Any()
    private var state: RecState = normalizeState(RecState())
    private var file: File? = null
    private var loaded = false
    private var updatesSinceSave = 0
    private var lastSaveMs = 0L
    private var dirty = false

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class CandidateCache(
        val at: Long,
        val siteFilter: String?,
        val items: List<Item>,
        val rank: Map<String, Int>,
    )

    @Volatile
    private var candidateCache: CandidateCache? = null

    /** 收藏作者未看作品的临时缓存（与候选池同 TTL，避免每次「换一批」都抓画师页）。 */
    @Volatile
    private var enrichedCache: Pair<Long, List<Item>>? = null

    /** 「换一批」：最近几批推荐过的作品 key，用于第二批开始避免重复。 */
    private val recentBatches = ArrayDeque<Set<String>>()

    /** 每批推荐用不同的随机抖动，保证「换一批」结果有变化。 */
    private var batchSeed = 0

    // ── 初始化 / 持久化 ───────────────────────────────────────────────────────

    fun init(dataDir: File) {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            val f = File(dataDir, "recommend.json")
            file = f
            state = normalizeState(
                runCatching {
                    if (f.exists()) AppJson.decodeFromString<RecState>(f.readText()) else RecState()
                }.getOrElse { RecState() },
            )
            lastSaveMs = System.currentTimeMillis()
        }
    }

    private fun normalizeState(s: RecState): RecState = RecState(
        version = s.version,
        tags = LinkedHashMap(s.tags),
        authors = LinkedHashMap(s.authors),
        sites = LinkedHashMap(s.sites),
        tagDf = LinkedHashMap(s.tagDf),
        cooc = s.cooc.mapValuesTo(LinkedHashMap()) { LinkedHashMap(it.value) },
        viewCounts = LinkedHashMap(s.viewCounts),
        seen = LinkedHashMap(s.seen),
        saved = LinkedHashMap(s.saved),
        siteFav = LinkedHashMap(s.siteFav),
        lastSearches = LinkedHashMap(s.lastSearches),
        ratingSfw = s.ratingSfw,
        ratingNsfw = s.ratingNsfw,
        docCount = s.docCount,
        signalCount = s.signalCount,
        updatedAt = s.updatedAt,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <V> Map<String, V>.mutable(): MutableMap<String, V> = this as MutableMap<String, V>

    private fun markUpdatedLocked(now: Long) {
        state.updatedAt = now
        updatesSinceSave += 1
        dirty = true
    }

    private fun maybePersist() {
        val now = System.currentTimeMillis()
        val should = synchronized(lock) {
            dirty && (updatesSinceSave >= SAVE_EVERY_UPDATES || now - lastSaveMs >= SAVE_MIN_INTERVAL_MS)
        }
        if (should) persistAsync()
    }

    private fun persistAsync() {
        synchronized(lock) {
            val target = file ?: return
            pruneLocked(System.currentTimeMillis())
            val text = runCatching { AppJson.encodeToString(state) }.getOrNull()
            updatesSinceSave = 0
            lastSaveMs = System.currentTimeMillis()
            dirty = false
            if (text != null) {
                ioScope.launch { runCatching { target.writeText(text) } }
            }
        }
    }

    /** 数据有界：避免长期使用把画像/历史/共现矩阵无限撑大。 */
    private fun pruneLocked(now: Long) {
        trimByEffective(state.tags.mutable(), 800, now)
        trimByEffective(state.authors.mutable(), 400, now)
        trimByEffective(state.sites.mutable(), 40, now)
        trimByCount(state.tagDf.mutable(), 3000)
        trimByCount(state.viewCounts.mutable(), 3000)
        trimByValue(state.seen.mutable(), 3000)
        trimByValue(state.saved.mutable(), 600)
        trimByValue(state.siteFav.mutable(), 2000)
        trimByValue(state.lastSearches.mutable(), 300)
        val cooc = state.cooc.mutable()
        if (cooc.size > 500) {
            val keep = cooc.entries
                .sortedByDescending { it.value.values.sumOf { v -> v } }
                .take(500)
                .map { it.key }
                .toHashSet()
            cooc.keys.retainAll(keep)
        }
        cooc.values.forEach { inner -> if (inner.size > 40) trimByCount(inner.mutable(), 40) }
    }

    private fun trimByEffective(map: MutableMap<String, RecWeight>, max: Int, now: Long) {
        if (map.size <= max) return
        val keep = map.entries
            .sortedByDescending { it.value.effective(now) }
            .take(max)
            .map { it.key }
            .toHashSet()
        map.keys.retainAll(keep)
    }

    private fun trimByCount(map: MutableMap<String, Int>, max: Int) {
        if (map.size <= max) return
        val keep = map.entries
            .sortedByDescending { it.value }
            .take(max)
            .map { it.key }
            .toHashSet()
        map.keys.retainAll(keep)
    }

    private fun trimByValue(map: MutableMap<String, Long>, max: Int) {
        if (map.size <= max) return
        val keep = map.entries
            .sortedByDescending { it.value }
            .take(max)
            .map { it.key }
            .toHashSet()
        map.keys.retainAll(keep)
    }

    // ── 时间衰减 ──────────────────────────────────────────────────────────────

    private fun RecWeight.effective(now: Long): Double {
        if (ts <= 0L) return 0.0
        val dt = (now - ts).coerceAtLeast(0L).toDouble()
        val strongPart = strong * 0.5.pow(dt / HALF_LIFE_STRONG_MS)
        val weakPart = weak * 0.5.pow(dt / HALF_LIFE_WEAK_MS)
        return strongPart + weakPart
    }

    /** 增量更新一个画像条目：先把旧值衰减到 now，再加权重（O(1)）。 */
    private fun bump(
        map: MutableMap<String, RecWeight>,
        key: String,
        weight: Double,
        now: Long,
        strong: Boolean,
    ) {
        val e = map[key]
        if (e == null) {
            map[key] = RecWeight(
                strong = if (strong) weight else 0.0,
                weak = if (!strong) weight else 0.0,
                ts = now,
            )
            return
        }
        val dt = (now - e.ts).coerceAtLeast(0L).toDouble()
        e.strong = (e.strong * 0.5.pow(dt / HALF_LIFE_STRONG_MS) + if (strong) weight else 0.0)
            .coerceIn(0.0, 1e9)
        e.weak = (e.weak * 0.5.pow(dt / HALF_LIFE_WEAK_MS) + if (!strong) weight else 0.0)
            .coerceIn(0.0, 1e9)
        e.ts = now
    }

    // ── 信号采集（由 AppRepo 钩子调用，全程很快） ─────────────────────────────

    /** 浏览一个作品：弱信号 1.0，同一作品重复打开权重按次数递减（1/√n，下限 0.25）。 */
    fun recordView(item: Item, baseWeight: Double = VIEW_WEIGHT) {
        if (item.id.isBlank()) return
        val now = System.currentTimeMillis()
        var changed = false
        synchronized(lock) {
            val key = itemKey(item.site, item.id)
            val lastTs = state.seen[key] ?: 0L
            val firstDoc = lastTs == 0L && !state.saved.containsKey(key)
            val count = (state.viewCounts[key] ?: 0) + 1
            state.viewCounts.mutable()[key] = count
            state.seen.mutable()[key] = now
            if (now - lastTs >= VIEW_DEBOUNCE_MS) {
                val w = (baseWeight / sqrt(count.toDouble())).coerceAtLeast(0.25)
                applyItemSignalLocked(item, w, strong = false, now = now, newDoc = firstDoc)
                state.signalCount += 1
                changed = true
            }
            if (changed) markUpdatedLocked(now)
        }
        if (changed) maybePersist()
    }

    /** 本地收藏 / 取消收藏：正向强信号 3.0；取消收藏按权重回退（近似）。 */
    fun recordFavorite(item: Item, added: Boolean) {
        if (item.id.isBlank()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val key = itemKey(item.site, item.id)
            if (added) {
                if (state.saved.containsKey(key)) return
                val firstDoc = !state.seen.containsKey(key)
                state.saved.mutable()[key] = now
                applyItemSignalLocked(item, FAV_WEIGHT, strong = true, now = now, newDoc = firstDoc)
                state.signalCount += 1
            } else {
                if (!state.saved.containsKey(key)) return
                state.saved.mutable().remove(key)
                applyItemSignalLocked(
                    item,
                    -FAV_WEIGHT,
                    strong = true,
                    now = now,
                    newDoc = false,
                    countDoc = false,
                )
                state.signalCount = (state.signalCount - 1).coerceAtLeast(0)
            }
            markUpdatedLocked(now)
        }
        // 收藏变化后让「收藏作者的未看作品」缓存失效
        enrichedCache = null
        maybePersist()
    }

    /** 点赞/喜欢（站点能力可拿到时喂入）：强信号 1.5。 */
    fun recordLike(item: Item) {
        if (item.id.isBlank()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val firstDoc = !state.seen.containsKey(itemKey(item.site, item.id))
            applyItemSignalLocked(item, LIKE_WEIGHT, strong = true, now = now, newDoc = firstDoc)
            state.signalCount += 1
            markUpdatedLocked(now)
        }
        maybePersist()
    }

    /** 站点收藏流批量喂入：强信号 2.5，同一作品只计一次（翻页/刷新不重复加权）。 */
    fun recordSiteFavorites(site: String, items: List<Item>) {
        if (items.isEmpty()) return
        val now = System.currentTimeMillis()
        var changed = false
        synchronized(lock) {
            items.take(80).forEach { raw ->
                val id = raw.id.ifBlank { return@forEach }
                val s = raw.site.ifBlank { site }
                val key = itemKey(s, id)
                if (state.siteFav.containsKey(key) || state.saved.containsKey(key)) return@forEach
                val firstDoc = !state.seen.containsKey(key)
                state.siteFav.mutable()[key] = now
                applyItemSignalLocked(
                    raw.copy(site = s, id = id),
                    SITE_FAV_WEIGHT,
                    strong = true,
                    now = now,
                    newDoc = firstDoc,
                )
                state.seen.mutable()[key] = now
                changed = true
            }
            if (changed) {
                state.signalCount += 1
                markUpdatedLocked(now)
            }
        }
        if (changed) {
            enrichedCache = null
            maybePersist()
        }
    }

    /** 搜索关键词：弱信号 0.6（按词均摊 + 10 分钟去重）。 */
    fun recordSearch(query: String) {
        val raw = query.trim()
        if (raw.isEmpty()) return
        val tokens = raw.lowercase(Locale.ROOT)
            .split(Regex("[\\s#]+"))
            .map { it.trim().removePrefix("-") }
            .filter { normalizeTag(it) != null }
            .distinct()
            .take(8)
        if (tokens.isEmpty()) return
        val now = System.currentTimeMillis()
        var changed = false
        synchronized(lock) {
            val fresh = tokens.filter { t -> now - (state.lastSearches[t] ?: 0L) >= SEARCH_DEBOUNCE_MS }
            if (fresh.isEmpty()) return
            // 多词查询的每个词均摊 0.6，避免一次搜索喂出过高权重
            val per = SEARCH_WEIGHT / (1.0 + ln(tokens.size.toDouble()))
            fresh.forEach { t ->
                state.lastSearches.mutable()[t] = now
                bump(state.tags.mutable(), t, per, now, strong = false)
                changed = true
            }
            if (changed) markUpdatedLocked(now)
        }
        if (changed) maybePersist()
    }

    /** 把一个作品的正/负向信号写进 tag/作者/站点/rating 画像（O(tags)）。 */
    private fun applyItemSignalLocked(
        item: Item,
        weight: Double,
        strong: Boolean,
        now: Long,
        newDoc: Boolean,
        countDoc: Boolean = true,
    ) {
        val tags = usefulTags(item)
        if (tags.isNotEmpty()) {
            if (newDoc && countDoc && weight > 0) {
                state.docCount += 1
                val df = state.tagDf.mutable()
                tags.forEach { t -> df[t] = (df[t] ?: 0) + 1 }
            }
            // 标签多的作品（e621 常见 20+ tag）均摊，避免一次浏览把一堆 tag 同时拉高
            val per = weight / (1.0 + ln(1.0 + tags.size.toDouble()))
            tags.forEach { t -> bump(state.tags.mutable(), t, per, now, strong) }
            if (weight > 0) bumpCoocLocked(tags)
        }
        authorKey(item)?.let { a ->
            bump(state.authors.mutable(), a, weight, now, strong)
        }
        if (item.site.isNotBlank()) {
            bump(state.sites.mutable(), item.site, weight * 0.5, now, strong)
        }
        val rating = item.rating?.trim()?.lowercase(Locale.ROOT)
        if (rating != null && weight > 0) {
            when (rating) {
                "e", "explicit", "adult", "nsfw" -> state.ratingNsfw += weight
                "s", "safe", "sfw" -> state.ratingSfw += weight
            }
        }
    }

    /** 更新 tag 共现矩阵（只取前 12 个有效 tag，两两计数）。 */
    private fun bumpCoocLocked(tags: List<String>) {
        val list = tags.take(12)
        if (list.size < 2) return
        val cooc = state.cooc.mutable()
        for (i in list.indices) {
            val inner = cooc.getOrPut(list[i]) { LinkedHashMap() }.mutable()
            for (j in i + 1 until list.size) {
                val b = list[j]
                inner[b] = (inner[b] ?: 0) + 1
                val back = cooc.getOrPut(b) { LinkedHashMap() }.mutable()
                back[list[i]] = (back[list[i]] ?: 0) + 1
            }
        }
    }

    // ── 画像快照（读取时惰性衰减重算） ───────────────────────────────────────

    private class Snapshot(
        val now: Long,
        val tagScores: Map<String, Double>,
        val idf: Map<String, Double>,
        val tagDf: Map<String, Int>,
        val docCount: Int,
        val authorScores: Map<String, Double>,
        val siteScores: Map<String, Double>,
        val seen: Map<String, Long>,
        val saved: Set<String>,
        val cooc: Map<String, Map<String, Int>>,
        val ratingSfw: Double,
        val ratingNsfw: Double,
        val profileStrength: Double,
        val signalCount: Int,
    ) {
        val hasProfile: Boolean get() = signalCount >= 5 && tagScores.isNotEmpty()
    }

    private fun snapshotLocked(): Snapshot {
        val now = System.currentTimeMillis()
        val n = state.docCount.coerceAtLeast(1)
        val idf = HashMap<String, Double>(state.tagDf.size * 2)
        state.tagDf.forEach { (tag, df) -> idf[tag] = ln((n + 1.0) / (df + 1.0)) + 1.0 }
        val tagScores = HashMap<String, Double>(state.tags.size * 2)
        var strength = 0.0
        state.tags.forEach { (tag, w) ->
            val s = w.effective(now)
            if (s > 0.001) {
                strength += s
                tagScores[tag] = s * (idf[tag] ?: 2.0)
            }
        }
        val authorScores = HashMap<String, Double>(state.authors.size * 2)
        state.authors.forEach { (a, w) ->
            val s = w.effective(now)
            if (s > 0.001) authorScores[a] = s
        }
        val siteScores = HashMap<String, Double>(state.sites.size * 2)
        state.sites.forEach { (s, w) ->
            val score = w.effective(now)
            if (score > 0.001) siteScores[s] = score
        }
        val coocCopy = HashMap<String, Map<String, Int>>(state.cooc.size * 2)
        state.cooc.forEach { (k, v) -> coocCopy[k] = LinkedHashMap(v) }
        return Snapshot(
            now = now,
            tagScores = tagScores,
            idf = idf,
            tagDf = LinkedHashMap(state.tagDf),
            docCount = state.docCount,
            authorScores = authorScores,
            siteScores = siteScores,
            seen = LinkedHashMap(state.seen),
            saved = HashSet(state.saved.keys),
            cooc = coocCopy,
            ratingSfw = state.ratingSfw,
            ratingNsfw = state.ratingNsfw,
            profileStrength = strength,
            signalCount = state.signalCount,
        )
    }

    // ── 对外能力查询（UI 用，同步且很快） ────────────────────────────────────

    /** 是否已有足够行为画像（冷启动提示用）。 */
    fun hasProfile(): Boolean = synchronized(lock) {
        state.signalCount >= 5 && state.tags.isNotEmpty()
    }

    fun signalCount(): Int = synchronized(lock) { state.signalCount }

    // ── 候选池 ────────────────────────────────────────────────────────────────

    private suspend fun loadCandidates(siteFilter: String?, force: Boolean): CandidateCache {
        val now = System.currentTimeMillis()
        candidateCache?.let {
            if (!force && now - it.at < CANDIDATE_TTL_MS && it.siteFilter == siteFilter) return it
        }
        val filters = siteFilter?.let { listOf(it) }
        val feeds = coroutineScope {
            listOf(
                async {
                    runCatching { AppRepo.feed(filters, FeedMode.HOT, Period.WEEK, null, 1, 40) }
                        .getOrDefault(emptyList())
                },
                async {
                    runCatching { AppRepo.feed(filters, FeedMode.NEW, Period.WEEK, null, 1, 40) }
                        .getOrDefault(emptyList())
                },
                async {
                    runCatching { AppRepo.feed(filters, FeedMode.HOT, Period.MONTH, null, 1, 40) }
                        .getOrDefault(emptyList())
                },
            ).awaitAll()
        }
        val pool = LinkedHashMap<String, Item>()
        val rank = HashMap<String, Int>()
        feeds.forEach { perSite ->
            perSite.forEach { feed ->
                if (!feed.error.isNullOrBlank()) return@forEach
                feed.items.forEach { item ->
                    if (item.id.isBlank()) return@forEach
                    val key = itemKey(item.site, item.id)
                    if (pool.putIfAbsent(key, item) == null) rank[key] = pool.size - 1
                }
            }
        }
        val cache = CandidateCache(now, siteFilter, pool.values.toList(), rank)
        candidateCache = cache
        return cache
    }

    /** 本地收藏作者的未看作品：最多取画像最强的 2 个作者，各抓一页画师作品（静默失败）。 */
    private suspend fun enrichFromFavoriteAuthors(snap: Snapshot): List<Item> {
        enrichedCache?.let {
            if (System.currentTimeMillis() - it.first < CANDIDATE_TTL_MS) return it.second
        }
        val favorites = withContext(Dispatchers.IO) {
            runCatching { AppRepo.favorites() }.getOrDefault(emptyList())
        }
        if (favorites.isEmpty()) {
            enrichedCache = System.currentTimeMillis() to emptyList()
            return emptyList()
        }
        val authors = favorites
            .mapNotNull { authorKey(it) }
            .distinct()
            .sortedByDescending { snap.authorScores[it] ?: 0.0 }
            .take(2)
        if (authors.isEmpty()) return emptyList()
        val out = ArrayList<Item>()
        authors.forEach { key ->
            val parts = key.split(":", limit = 2)
            if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) return@forEach
            val profile = withTimeoutOrNull(6_000) {
                runCatching { AppRepo.artist(parts[0], parts[1], 1) }.getOrNull()
            } ?: return@forEach
            profile.feed?.items?.forEach { item ->
                val k = itemKey(item.site, item.id)
                if (k !in snap.saved && (snap.seen[k] ?: 0L) == 0L) out.add(item)
            }
        }
        val result = out.distinctBy { itemKey(it.site, it.id) }
        enrichedCache = System.currentTimeMillis() to result
        return result
    }

    // ── 打分 ──────────────────────────────────────────────────────────────────

    private class Scored(
        val item: Item,
        val key: String,
        val tags: List<String>,
        val authorKey: String?,
        val authorScore: Double,
        val topTag: String?,
        val explore: Boolean,
        val scoreRaw: Double,
    ) {
        var norm: Double = 0.0
    }

    /**
     * 打分：tag 画像 × IDF + 作者画像 ×2 + 站点画像 + freshness/人气小幅加成
     * − 已看惩罚；rating 偏好微调。冷启动时改用「热门排名 + 大家都在搜命中」。
     */
    private fun scoreCandidates(
        snap: Snapshot,
        candidates: List<Item>,
        cold: Boolean,
        trendingTags: Set<String>,
        rank: Map<String, Int>,
        avoid: Set<String>,
        rng: Random,
    ): List<Scored> {
        if (candidates.isEmpty()) return emptyList()

        // 候选池的 tag 文档频率并入 IDF：让「只在候选里常见」的泛 tag 权重降下来
        val candDf = HashMap<String, Int>()
        var candDocs = 0
        val tagCache = HashMap<String, List<String>>(candidates.size * 2)
        candidates.forEach { item ->
            val tags = usefulTags(item)
            tagCache[itemKey(item.site, item.id)] = tags
            if (tags.isNotEmpty()) candDocs += 1
            tags.forEach { t -> candDf[t] = (candDf[t] ?: 0) + 1 }
        }
        val totalDocs = (snap.docCount + candDocs).coerceAtLeast(1)
        fun idfOf(tag: String): Double {
            val df = (candDf[tag] ?: 0) + (snap.tagDf[tag] ?: 0)
            return ln((totalDocs + 1.0) / (df + 1.0)) + 1.0
        }

        val ratingTotal = snap.ratingSfw + snap.ratingNsfw
        val nsfwRatio = if (ratingTotal > 0.5) snap.ratingNsfw / ratingTotal else 0.5
        val knownAuthors = topAuthors(snap)

        val scored = ArrayList<Scored>(candidates.size)
        candidates.forEach { item ->
            val key = itemKey(item.site, item.id)
            if (key in snap.saved) return@forEach // 收藏过的不再推荐（避免复制收藏列表）
            val tags = tagCache[key] ?: emptyList()
            val author = authorKey(item)
            val authorScore = author?.let { snap.authorScores[it] } ?: 0.0
            val siteScore = snap.siteScores[item.site] ?: 0.0
            var topTag: String? = null
            var raw: Double
            if (cold) {
                val idx = rank[key] ?: candidates.size
                raw = 1.0 - (idx.toDouble() / candidates.size).coerceIn(0.0, 1.0) * 0.85
                var hits = 0
                tags.forEach { t -> if (t in trendingTags) hits += 1 }
                raw += hits.coerceAtMost(3) * 0.45
            } else {
                var tagSum = 0.0
                var bestTagVal = 0.0
                tags.forEach { t ->
                    val s = snap.tagScores[t] ?: return@forEach
                    if (s <= 0) return@forEach
                    val v = s * idfOf(t)
                    tagSum += v
                    if (v > bestTagVal) {
                        bestTagVal = v
                        topTag = t
                    }
                }
                // tag 命中做对数阻尼：命中很多 tag 的候选不会碾压精准命中
                val tagPart = if (tagSum > 0) tagSum / (1.0 + ln(1.0 + tags.size.toDouble())) else 0.0
                raw = tagPart + authorScore * 2.0 + siteScore * 0.8
                // rating 偏好：轻微修正，不主导
                if (ratingTotal > 0.5) {
                    val r = item.rating?.lowercase(Locale.ROOT)
                    if (r == "e" || r == "explicit") raw += (nsfwRatio - 0.5) * 0.4
                    if (r == "s" || r == "safe") raw += (0.5 - nsfwRatio) * 0.4
                }
            }
            // 新鲜度：7 天内线性小幅加成（新作品更值得探索）
            val created = item.createdAt ?: 0L
            if (created > 0L) {
                val ageDays = (snap.now - created).coerceAtLeast(0L).toDouble() / 86_400_000.0
                if (ageDays <= 7.0) raw += 0.3 * (1.0 - ageDays / 7.0)
            }
            // 人气小幅加成（帮助冷启动/探索排序）
            val pop = item.favCount ?: item.score ?: 0
            if (pop > 0) raw += 0.05 * ln(1.0 + pop)
            // 已看惩罚：最近看过明显降权；老历史轻微降权
            val seenTs = snap.seen[key]
            if (seenTs != null) {
                val ageH = (snap.now - seenTs).coerceAtLeast(0L).toDouble() / 3_600_000.0
                raw -= if (ageH < 48.0) 0.9 else 0.35
            }
            // 「换一批」避免短时间内重复推同一批
            if (key in avoid) raw -= 0.75
            raw += rng.nextDouble() * 0.02 // 同分批次抖动，让换一批有变化
            val explore = !cold && authorScore < 0.9 && author !in knownAuthors
            scored.add(Scored(item, key, tags, author, authorScore, topTag, explore, raw))
        }
        // min-max 归一化，供 MMR 使用
        if (scored.isEmpty()) return emptyList()
        val min = scored.minOf { it.scoreRaw }
        val max = scored.maxOf { it.scoreRaw }
        val span = (max - min).takeIf { it > 1e-6 } ?: 1.0
        scored.forEach { it.norm = ((it.scoreRaw - min) / span).coerceIn(0.0, 1.0) }
        return scored
    }

    private fun topAuthors(snap: Snapshot): Set<String> = snap.authorScores.entries
        .sortedByDescending { it.value }
        .take(10)
        .map { it.key }
        .toSet()

    // ── 多样性重排（MMR） ─────────────────────────────────────────────────────

    private fun similarity(a: Scored, b: Scored): Double {
        if (a.authorKey != null && a.authorKey == b.authorKey) return 0.95
        if (a.tags.isEmpty() || b.tags.isEmpty()) return if (a.item.site == b.item.site) 0.12 else 0.0
        val setB = b.tags.toHashSet()
        var inter = 0
        a.tags.forEach { if (it in setB) inter += 1 }
        if (inter == 0) return if (a.item.site == b.item.site) 0.1 else 0.0
        val jaccard = inter.toDouble() / (a.tags.size + b.tags.size - inter)
        val siteBonus = if (a.item.site == b.item.site) 0.08 else 0.0
        return (jaccard + siteBonus).coerceAtMost(0.9)
    }

    /**
     * MMR 贪心选择：60% 高分（画像命中的强相关）+ 40% 探索（低作者权重新作者/跨站），
     * 同时约束同作者 ≤2、同最高 tag ≤3、同站点 ≤上限。
     */
    private fun selectDiverse(
        snap: Snapshot,
        scored: List<Scored>,
        limit: Int,
        cold: Boolean,
        avoid: Set<String>,
    ): List<Item> {
        if (scored.isEmpty() || limit <= 0) return emptyList()
        val remaining = scored.toMutableList()
        val selected = ArrayList<Scored>(limit)
        val authorCount = HashMap<String, Int>()
        val tagCount = HashMap<String, Int>()
        val siteCount = HashMap<String, Int>()
        val primaryQuota = (limit * (1.0 - EXPLORE_RATIO)).toInt().coerceAtLeast(1)
        val maxPerSite = maxOf(2, (limit * 0.45).toInt())
        val rng = Random(batchSeed++)

        while (selected.size < limit && remaining.isNotEmpty()) {
            // 前 60% 优先高分位（非探索项略加分，但不硬排除探索项，避免候选不足时选不满）
            val wantExplore = selected.size >= primaryQuota && remaining.any { it.explore }
            var best: Scored? = null
            var bestVal = Double.NEGATIVE_INFINITY
            for (c in remaining) {
                if (c.authorKey != null && (authorCount[c.authorKey] ?: 0) >= MAX_AUTHOR_PER_BATCH) continue
                if (c.topTag != null && (tagCount[c.topTag] ?: 0) >= MAX_TOP_TAG_PER_BATCH) continue
                if ((siteCount[c.item.site] ?: 0) >= maxPerSite) continue
                if (wantExplore && !c.explore) continue
                var maxSim = 0.0
                selected.forEach { s ->
                    val sim = similarity(c, s)
                    if (sim > maxSim) maxSim = sim
                }
                var mmr = MMR_LAMBDA * c.norm - (1.0 - MMR_LAMBDA) * maxSim
                if (!wantExplore && !c.explore) mmr += 0.04 // 高分位略优先
                if (wantExplore) {
                    // 探索位偏好「tag 命中的新作者」与「跨站」内容
                    if (c.topTag != null) mmr += 0.05
                    if ((siteCount[c.item.site] ?: 0) == 0) mmr += 0.03
                }
                val v = mmr + rng.nextDouble() * 0.02
                if (v > bestVal) {
                    bestVal = v
                    best = c
                }
            }
            if (best == null) {
                // 约束过紧：放宽约束取剩余最高分（仍尽量避开「换一批」重复项）
                val fallback = remaining
                    .filter { cold || it.key !in avoid }
                    .maxByOrNull { it.norm }
                    ?: remaining.maxByOrNull { it.norm }
                    ?: break
                best = fallback
            }
            selected.add(best)
            remaining.remove(best)
            best.authorKey?.let { authorCount[it] = (authorCount[it] ?: 0) + 1 }
            best.topTag?.let { tagCount[it] = (tagCount[it] ?: 0) + 1 }
            siteCount[best.item.site] = (siteCount[best.item.site] ?: 0) + 1
        }
        return selected.map { it.item }
    }

    // ── 对外推荐 API ──────────────────────────────────────────────────────────

    /**
     * 「猜你喜欢」：生成一批评分 + 多样性重排后的推荐。
     * @param siteFilter 可选站点筛选（发现页站点胶囊）
     * @param refreshCandidates true=强制重新拉候选池（下拉刷新用；普通「换一批」走 90s 缓存）
     */
    suspend fun recommend(
        limit: Int = 30,
        siteFilter: String? = null,
        refreshCandidates: Boolean = false,
    ): Recommendation = withContext(Dispatchers.Default) {
        val snap = synchronized(lock) { snapshotLocked() }
        val cold = !snap.hasProfile
        val trending = if (cold) {
            runCatching { AppRepo.trendingTags(12) }
                .getOrDefault(emptyList())
                .map { normalizeTag(it.name) }
                .filterNotNull()
                .toSet()
        } else {
            emptySet()
        }
        val cache = loadCandidates(siteFilter, force = refreshCandidates)
        val pool = ArrayList<Item>(cache.items.size + 16)
        pool.addAll(cache.items)
        if (!cold) {
            // 本地收藏里作者的未看作品（最多 2 个作者，失败不影响主流程）
            runCatching { enrichFromFavoriteAuthors(snap) }.getOrDefault(emptyList()).forEach { pool.add(it) }
        }
        val avoid: Set<String> = synchronized(lock) {
            if (cold) emptySet() else recentBatches.flatMapTo(HashSet()) { it }
        }
        val rng = Random(System.nanoTime() xor (batchSeed++).toLong())
        val scored = scoreCandidates(snap, pool, cold, trending, cache.rank, avoid, rng)
        val picked = selectDiverse(snap, scored, limit, cold, avoid)
        synchronized(lock) {
            recentBatches.addLast(picked.mapTo(HashSet()) { itemKey(it.site, it.id) })
            while (recentBatches.size > RECENT_BATCH_MEMORY) recentBatches.removeFirst()
        }
        Recommendation(
            items = picked,
            coldStart = cold,
            profileStrength = snap.profileStrength,
            reason = if (cold) "冷启动：站点热门 + 大家都在搜" else "根据你的收藏与浏览生成",
        )
    }

    /**
     * 「猜你想搜」：60% 画像高分 tag + 40% 共现探索 tag；冷启动/稀疏时用站点热门补。
     */
    suspend fun recommendTags(limit: Int = 12): List<TagScore> = withContext(Dispatchers.Default) {
        if (limit <= 0) return@withContext emptyList()
        val snap = synchronized(lock) { snapshotLocked() }
        val out = LinkedHashMap<String, Double>()
        val profileShare = ((limit * 0.6).toInt())
            .coerceIn(1, limit)
            .coerceAtLeast(minOf(2, limit))
        val ranked = snap.tagScores.entries
            .filter { it.value > 0.05 }
            .sortedByDescending { it.value * (snap.idf[it.key] ?: 1.0) }
        ranked.take(profileShare).forEach { (tag, score) ->
            out[tag] = score * (snap.idf[tag] ?: 1.0)
        }
        // 共现探索：与画像 top tag 经常一起出现、但用户还没收藏进画像的 tag
        val topTags = ranked.take(6).map { it.key }
        val explore = HashMap<String, Double>()
        topTags.forEachIndexed { idx, seed ->
            val seedWeight = 1.0 / (1.0 + idx)
            snap.cooc[seed]?.forEach { (other, count) ->
                if (other in out) return@forEach
                if ((snap.tagScores[other] ?: 0.0) > 0.25) return@forEach
                explore[other] = (explore[other] ?: 0.0) + count * seedWeight * (snap.idf[other] ?: 1.5)
            }
        }
        explore.entries
            .sortedByDescending { it.value }
            .take((limit - out.size).coerceAtLeast(0))
            .forEach { out[it.key] = it.value * 0.6 }
        // 稀疏兜底：站点热门标签（冷启动时基本全靠这个）
        if (out.size < limit) {
            runCatching { AppRepo.trendingTags(limit * 2) }.getOrDefault(emptyList()).forEach { suggestion ->
                if (out.size >= limit) return@forEach
                val t = normalizeTag(suggestion.name) ?: return@forEach
                if (t !in out) out[t] = 0.05
            }
        }
        out.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { TagScore(it.key, it.value) }
    }

    // ── 工具 ──────────────────────────────────────────────────────────────────

    private fun itemKey(site: String, id: String): String = "$site:$id"

    private fun authorKey(item: Item): String? {
        val author = item.author ?: return null
        val id = author.id?.takeIf { it.isNotBlank() } ?: author.name.takeIf { it.isNotBlank() } ?: return null
        return item.site + ":" + id.lowercase(Locale.ROOT)
    }

    private fun normalizeTag(raw: String): String? {
        val t = raw.trim().lowercase(Locale.ROOT)
        if (t.length < 3 || t.length > 40) return null
        if (t in GENERIC_TAGS) return null
        if (t.count { it.isDigit() } == t.length) return null
        if (t.startsWith("http")) return null
        return t
    }

    /** 一个作品参与画像/打分的有效 tag：过滤泛标签，最多 16 个。 */
    private fun usefulTags(item: Item): List<String> {
        if (item.tags.isEmpty()) return emptyList()
        val out = ArrayList<String>(minOf(item.tags.size, 16))
        item.tags.forEach { raw ->
            if (out.size >= 16) return@forEach
            val t = normalizeTag(raw) ?: return@forEach
            if (!out.contains(t)) out.add(t)
        }
        return out
    }
}
