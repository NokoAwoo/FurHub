// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.data.NavContext
import com.furhub.app.data.RecommendationEngine
import com.furhub.app.data.ScreenCache
import com.furhub.app.ui.AppNav
import com.furhub.app.ui.Route
import com.furhub.app.ui.feedItemRoute
import com.furhub.app.ui.ScrollMemory
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.components.EmptyState
import com.furhub.app.ui.components.FeedCard
import com.furhub.app.ui.components.PillSelector
import com.furhub.app.ui.components.SectionError
import com.furhub.app.ui.components.ShimmerBox
import com.furhub.app.ui.components.SitePill
import com.furhub.app.ui.frosted.FrostedGlassHost
import com.furhub.app.ui.frosted.FrostedTopBar
import com.furhub.app.ui.theme.Fur
import com.furhub.core.Item
import com.furhub.core.TagSuggestion
import com.furhub.site.SearchOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 滚动位置记忆 key：从作品详情返回搜索结果时恢复位置。 */
private const val SEARCH_SCROLL_KEY = "search"

/** 结果缓存的新鲜期：命中且未过期时直接渲染缓存、不再发起请求；过期后后台静默刷新。 */
private const val SEARCH_CACHE_FRESH_MS = 120_000L

private val ORDER_LABELS = listOf("相关度", "最新", "最热")
private val ORDER_ENUM = listOf(SearchOrder.RELEVANCE, SearchOrder.NEW, SearchOrder.POPULAR)
private const val PAGE_SIZE = 24

/** UI 层兜底超时：后端每站 12s，聚合最多再留 2s，超过就明确报错，避免无限转圈。 */
private const val SEARCH_HARD_TIMEOUT_MS = 14_000L

private val QUICK_TABS = listOf(
    "发现" to Route.Discover,
    "关注" to Route.Following,
    "小说" to Route.Novels,
    "我的" to Route.Me,
)

/** 单个站点的聚合搜索结果分组。 */
private data class SearchSection(
    val site: String,
    val items: List<Item> = emptyList(),
    val hasMore: Boolean = false,
    val error: String? = null,
    val total: Int? = null,
)

private fun looksAuthMessage(message: String?): Boolean {
    if (message.isNullOrBlank()) return false
    return message.contains("登录") || message.contains("验证") ||
        message.contains("cookie", ignoreCase = true) || message.contains("auth", ignoreCase = true)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(nav: AppNav) {
    val cfg by AppRepo.config.collectAsState()
    val allInfos = remember { AppRepo.sites.map { it.info() } }
    val enabledInfos = remember(cfg.enabledSites) { allInfos.filter { it.id in cfg.enabledSites } }
    val searchInfos = remember(enabledInfos) { enabledInfos.filter { "SEARCH" in it.caps } }

    // 从插画详情 / 阅读器点标签进来（nav.openSearch(seed)）：不自动搜索，
    // 而是把 seed 预置成「已选标签」chip，停在搜索首页让用户继续添加后统一搜索。
    val seedTokens = remember { nav.searchSeed?.let { fhInputTokens(it) }.orEmpty() }

    // ── 结果缓存：按 查询串 + 站点范围 + 排序 缓存 sections / 分页位 / 滚动位置 ──
    // 命中时首帧直接渲染缓存（不闪骨架、不发请求、不回顶），随后后台静默刷新。
    val initialCacheKey = remember {
        val q = SearchMemory.submitted?.trim().orEmpty()
        if (q.isEmpty() || seedTokens.isNotEmpty()) {
            ""
        } else {
            searchCacheKey(
                q,
                SearchMemory.sites.toList(),
                SearchMemory.orderIdx,
                SearchMemory.timeIdx,
                SearchMemory.customStart,
                SearchMemory.customEnd,
            )
        }
    }
    val initialCached = remember(initialCacheKey) {
        if (initialCacheKey.isEmpty()) null else ScreenCache.get<CachedSearchPage>(initialCacheKey)
    }

    var freeText by remember { mutableStateOf(if (seedTokens.isEmpty()) SearchMemory.freeText else "") }
    var tags by remember {
        mutableStateOf(
            if (seedTokens.isEmpty()) {
                SearchMemory.tags
            } else {
                seedTokens.fold(SearchMemory.tags) { acc, token -> fhAddTag(acc, token) }
            },
        )
    }
    var submitted by remember { mutableStateOf(if (seedTokens.isEmpty()) SearchMemory.submitted else null) }
    var selectedSites by remember { mutableStateOf(SearchMemory.sites) }
    var orderIdx by remember { mutableStateOf(SearchMemory.orderIdx) }
    // 时间范围筛选：0=不限 1=今天 2=本周 3=本月 4=今年 5=自定义（跨导航保留在 SearchMemory）
    var timeIdx by remember { mutableStateOf(SearchMemory.timeIdx.coerceIn(0, 5)) }
    var customStart by remember { mutableStateOf(SearchMemory.customStart) }
    var customEnd by remember { mutableStateOf(SearchMemory.customEnd) }
    var showDateRange by remember { mutableStateOf(false) }
    val timeRange = remember(timeIdx, customStart, customEnd) {
        fhTimeRange(timeIdx, customStart, customEnd)
    }
    LaunchedEffect(timeIdx, customStart, customEnd) {
        SearchMemory.timeIdx = timeIdx
        SearchMemory.customStart = customStart
        SearchMemory.customEnd = customEnd
    }
    var focusSite by remember { mutableStateOf<String?>(null) }
    var focused by remember { mutableStateOf(false) }
    var suggestions by remember { mutableStateOf<List<TagSuggestion>>(emptyList()) }
    var trending by remember { mutableStateOf<List<TagSuggestion>>(emptyList()) }
    var trendingLoading by remember { mutableStateOf(true) }
    var recent by remember { mutableStateOf<List<String>>(emptyList()) }
    var menuOpen by remember { mutableStateOf(false) }
    val sections = remember {
        mutableStateListOf<SearchSection>().apply {
            initialCached?.sections?.forEach { s ->
                add(SearchSection(s.site, s.items, s.hasMore, s.error, s.total))
            }
        }
    }
    var loading by remember {
        mutableStateOf(seedTokens.isEmpty() && SearchMemory.submitted != null && initialCached == null)
    }
    var loadingMore by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(initialCached?.page ?: 1) }
    var hasMore by remember { mutableStateOf(initialCached?.hasMore ?: false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    // 「猜你想搜」：本地推荐引擎生成的 tag（60% 画像高分 + 40% 共现探索，冷启动用热门补）
    var recTags by remember { mutableStateOf<List<RecommendationEngine.TagScore>>(emptyList()) }
    var recCold by remember { mutableStateOf(!RecommendationEngine.hasProfile()) }

    // 有缓存时用缓存里的滚动位置做初值（首帧列表就是满的，直接生效）；
    // 没缓存时退回进程级滚动记忆（异步加载路径会在数据到齐后生效）。
    val gridState = rememberLazyStaggeredGridState(
        initialFirstVisibleItemIndex = initialCached?.scrollIndex ?: ScrollMemory.index(SEARCH_SCROLL_KEY),
        initialFirstVisibleItemScrollOffset = initialCached?.scrollOffset ?: ScrollMemory.offset(SEARCH_SCROLL_KEY),
    )
    val idleScroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    // 请求代数：筛选/标签快速切换时旧的响应直接丢弃，避免串台
    val requestGen = remember { IntArray(1) }

    // 离开搜索页时把滚动位置写回结果缓存（按当前查询/范围/排序）与进程级滚动记忆
    DisposableEffect(Unit) {
        onDispose {
            val index = gridState.firstVisibleItemIndex
            val offset = gridState.firstVisibleItemScrollOffset
            ScrollMemory.save(SEARCH_SCROLL_KEY, index, offset)
            val q = submitted?.trim().orEmpty()
            if (q.isNotEmpty()) {
                val targetIds = focusSite?.let { listOf(it) } ?: selectedSites.toList()
                runCatching {
                    // 只更新滚动位置，不动 at（数据新鲜度仍按最近一次真实请求时间算）
                    ScreenCache.update<CachedSearchPage>(
                        searchCacheKey(q, targetIds, orderIdx, timeIdx, customStart, customEnd),
                    ) {
                        it.copy(scrollIndex = index, scrollOffset = offset)
                    }
                }
            }
        }
    }

    /** 把当前 sections / 分页 / 滚动位置写回结果缓存。 */
    fun writeSearchCache(
        key: String,
        scrollIndex: Int = gridState.firstVisibleItemIndex,
        scrollOffset: Int = gridState.firstVisibleItemScrollOffset,
    ) {
        if (key.isEmpty()) return
        runCatching {
            ScreenCache.put(
                key,
                CachedSearchPage(
                    sections = sections.map {
                        CachedSearchSection(it.site, it.items, it.hasMore, it.error, it.total)
                    },
                    page = page,
                    hasMore = hasMore,
                    scrollIndex = scrollIndex,
                    scrollOffset = scrollOffset,
                ),
            )
        }
    }

    /**
     * 搜索加载。
     * @param reset true=第一页（新查询/刷新），false=滚动加载下一页
     * @param silent true=后台静默刷新（命中结果缓存后使用）：不清空列表、不显示骨架、
     *               不打断滚动，只把第一页结果合并进已有缓存列表；失败也不打断已有内容
     */
    suspend fun load(reset: Boolean, silent: Boolean = false) {
        val q = submitted?.trim().orEmpty()
        if (q.isEmpty()) return
        val gen: Int
        if (reset) {
            requestGen[0] += 1
            gen = requestGen[0]
            if (!silent) {
                loading = true
                loadingMore = false
                searchError = null
                page = 1
                hasMore = true
                sections.clear()
            }
        } else {
            if (loading || loadingMore || !hasMore) return
            gen = requestGen[0]
            loadingMore = true
        }
        SearchMemory.freeText = freeText
        SearchMemory.tags = tags
        SearchMemory.submitted = q
        SearchMemory.sites = selectedSites
        SearchMemory.orderIdx = orderIdx
        SearchMemory.timeIdx = timeIdx
        SearchMemory.customStart = customStart
        SearchMemory.customEnd = customEnd
        val target: List<String>? =
            focusSite?.let { listOf(it) } ?: selectedSites.takeIf { it.isNotEmpty() }?.toList()
        // 结果缓存 key 与本次请求的查询串 / 站点范围 / 排序 / 时间范围一致
        val cacheKey = searchCacheKey(q, target.orEmpty(), orderIdx, timeIdx, customStart, customEnd)
        val range = fhTimeRange(timeIdx, customStart, customEnd)
        // 有本地时间过滤时多取一些（100），过滤后不足再放宽/提示
        val fetchLimit = if (range != null) 100 else PAGE_SIZE

        val p = if (reset) 1 else page
        try {
            // UI 层硬超时兜底：即使后端聚合异常，也保证 14s 内结束 loading
            // 真实时间段检索：把本地时间范围换算成站点查询参数（站点侧过滤）；
            // 各站点按自身能力实现，不支持时间段的站点忽略该参数，仍由下方软过滤兜底展示。
            val searchTimeRange = range?.let { LongRange(it.first, it.second) }
            val feeds = withTimeoutOrNull(SEARCH_HARD_TIMEOUT_MS) {
                AppRepo.search(
                    q,
                    target,
                    ORDER_ENUM[orderIdx],
                    p,
                    fetchLimit,
                    timeRange = searchTimeRange,
                )
            } ?: throw IllegalStateException("搜索超时：部分站点响应太慢，请重试或减少搜索站点")
            // 用户已经清空/换了关键词/换了筛选：丢弃这批过期结果
            if (requestGen[0] != gen || submitted?.trim() != q) return
            if (reset && silent) {
                // 静默刷新：只取第一页，按「新第一页 + 旧列表里尚未出现的条目」合并，
                // 列表不变短、滚动位置不跳；分页进度沿用缓存，继续翻页不会重复拉第一页。
                val oldSections = sections.toList()
                val bySite = oldSections.associateBy { it.site }
                val merged = ArrayList<SearchSection>(oldSections.size.coerceAtLeast(feeds.size))
                val silentFiltered = feeds.associate { f ->
                    f.site to f.items
                        .filter { it.id.isNotBlank() && fhItemInTimeRange(it, range) }
                        .distinctBy { it.id }
                }
                val silentRaw = feeds.associate { f ->
                    f.site to f.items.filter { it.id.isNotBlank() }.distinctBy { it.id }
                }
                feeds.forEach { f ->
                    if (f.items.isEmpty() && f.error.isNullOrBlank()) return@forEach
                    // 软过滤兜底（按站点）：该站过滤后为空但原始结果非空 → 展示原始结果，不丢条目
                    val kept = silentFiltered[f.site].orEmpty()
                    val raw = silentRaw[f.site].orEmpty()
                    val fresh = if (range != null && kept.isEmpty() && raw.isNotEmpty()) raw else kept
                    val old = bySite[f.site]
                    val items = if (old == null) {
                        fresh
                    } else {
                        val freshIds = fresh.mapTo(HashSet()) { it.id }
                        fresh + old.items.filterNot { it.id in freshIds }
                    }
                    merged.add(
                        SearchSection(
                            site = f.site,
                            items = items,
                            hasMore = old?.hasMore ?: f.hasMore,
                            error = f.error ?: old?.error,
                            total = f.total ?: old?.total,
                        ),
                    )
                }
                // 本次响应没有的站点（例如某站短暂失败）保留旧内容，避免列表闪烁
                oldSections.forEach { old -> if (merged.none { it.site == old.site }) merged.add(old) }
                if (sections.map { it.site } == merged.map { it.site }) {
                    merged.forEachIndexed { i, s -> sections[i] = s }
                } else {
                    sections.clear()
                    sections.addAll(merged)
                }
                writeSearchCache(cacheKey)
            } else {
                if (reset) sections.clear()
                // 先按时间范围软过滤，再决定本页展示过滤结果还是原始结果：
                // 有些站点（FA/部分聚合结果）不返回发布时间，createdAt=null 会被保留；
                // 若整页仍被筛空但原始结果非空，则用原始结果兜底 + 顶部提示，避免 0 件/加载条卡死。
                val filteredBySite = feeds.associate { f ->
                    f.site to f.items
                        .filter { it.id.isNotBlank() && fhItemInTimeRange(it, range) }
                        .distinctBy { it.id }
                }
                val rawBySite = feeds.associate { f ->
                    f.site to f.items.filter { it.id.isNotBlank() }.distinctBy { it.id }
                }
                var addedAny = false
                feeds.forEach { f ->
                    if (f.items.isEmpty() && f.error.isNullOrBlank()) return@forEach
                    // 软过滤兜底（按站点）：站点不支持时间过滤时会返回时间段外条目，
                    // 若该站过滤后为空但原始结果非空，则展示原始结果，避免该站 0 件/整页空态。
                    val kept = filteredBySite[f.site].orEmpty()
                    val raw = rawBySite[f.site].orEmpty()
                    val source = if (range != null && kept.isEmpty() && raw.isNotEmpty()) raw else kept
                    val idx = sections.indexOfFirst { it.site == f.site }
                    if (idx < 0) {
                        sections.add(SearchSection(f.site, source, f.hasMore, f.error, f.total))
                        if (source.isNotEmpty()) addedAny = true
                    } else {
                        val old = sections[idx]
                        val have = old.items.mapTo(HashSet()) { it.id }
                        val added = ArrayList<Item>(source.size)
                        source.forEach { candidate ->
                            if (have.add(candidate.id)) added.add(candidate)
                        }
                        if (added.isNotEmpty()) addedAny = true
                        sections[idx] = old.copy(
                            items = old.items + added,
                            hasMore = f.hasMore,
                            error = f.error,
                            total = f.total ?: old.total,
                        )
                    }
                }
                val anyItems = feeds.any { it.items.isNotEmpty() }
                hasMore = anyItems && feeds.any { it.hasMore }
                // 分页在时间过滤下可能反复拉到「过滤后无新增」的页：本页没有任何可见新增就结束分页，
                // 避免「正在加更多作品…」无限挂起（同时 hasMore=false 让 footer 收掉）
                if (!reset && range != null && !addedAny) {
                    hasMore = false
                }
                page = p + 1
                // 真实请求成功后回写结果缓存（含分页位 / 站点错误 / 当前滚动位置）；
                // 全部站点都失败时不写，避免返回页面时直接展示错误缓存而不自动重试
                if (feeds.any { it.error.isNullOrBlank() }) writeSearchCache(cacheKey)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 静默刷新失败不影响已渲染的缓存内容，不弹错误
            if (!silent && requestGen[0] == gen && submitted?.trim() == q) {
                searchError = e.message ?: "搜索失败，请检查网络连接"
            }
        } finally {
            if (requestGen[0] == gen) {
                if (!silent) loading = false
                loadingMore = false
            }
        }
    }

    // ---------------- 标签/查询状态操作 ----------------
    fun clearToIdle() {
        focused = false
        focusManager.clearFocus()
        freeText = ""
        tags = emptyList()
        submitted = null
        focusSite = null
        suggestions = emptyList()
        searchError = null
        sections.clear()
        loading = false
        loadingMore = false
        hasMore = false
        page = 1
        SearchMemory.freeText = ""
        SearchMemory.tags = emptyList()
        SearchMemory.submitted = null
        // 回到搜索首页时从顶部开始
        scope.launch { runCatching { idleScroll.scrollTo(0) } }
    }

    /** 清空输入框（× 或删空）：若当前在结果页则回到搜索首页（同时清空标签与结果）。 */
    fun clearInput() {
        freeText = ""
        SearchMemory.freeText = ""
        if (submitted != null) clearToIdle()
    }

    fun currentQuery(): String = fhBuildQuery(freeText, tags)

    fun syncSubmittedAfterTags() {
        if (submitted == null) return
        val q = currentQuery()
        if (q.isBlank()) clearToIdle() else submitted = q
    }

    /**
     * 把输入框里的 token 立刻落成「已选标签」chip（空格 / 回车 / `#` 触发）。
     * `#` 只作标记不进入查询；`-` 前缀保留排除语义。返回新增的 chip 数量。
     */
    fun pushInputTokens(raw: String): Int {
        val tokens = fhInputTokens(raw)
        if (tokens.isEmpty()) return 0
        var next = tags
        var added = 0
        tokens.forEach { token ->
            val merged = fhAddTag(next, token)
            if (merged != next) added += 1
            next = merged
        }
        if (added > 0) {
            tags = next
            SearchMemory.tags = next
            syncSubmittedAfterTags()
        }
        return added
    }

    /**
     * 输入框内容变化：
     * - 结果页里删空输入框 → 回到搜索首页（需求：清空输入框回首页）；
     * - 输入空格 / 换行 / `#` → 已输入的词自动变成「已选标签」chip，输入框清空。
     */
    fun onInputChange(raw: String) {
        // 只有「本来有内容、被删空」才算清空回首页；避免部分输入法开始组合时为空串误触
        if (raw.isEmpty() && submitted != null && freeText.isNotEmpty()) {
            clearToIdle()
            return
        }
        if (raw.any { it == ' ' || it == '\n' || it == '\t' || it == '\u3000' || it == '#' || it == '＃' }) {
            val added = pushInputTokens(raw)
            if (added == 0 && submitted == null) {
                val dup = fhInputTokens(raw)
                if (dup.isNotEmpty()) {
                    UiBus.show("已经在已选标签里了：" + dup.joinToString(" ") { "#${it.removePrefix("-")}" })
                }
            }
            freeText = ""
            SearchMemory.freeText = ""
            return
        }
        freeText = raw
        SearchMemory.freeText = raw
    }

    fun addTag(raw: String): Boolean {
        val next = fhAddTag(tags, raw)
        if (next == tags) return false
        tags = next
        SearchMemory.tags = next
        syncSubmittedAfterTags()
        return true
    }

    fun removeTag(raw: String) {
        val next = tags.filterNot { it == raw }
        if (next == tags) return
        tags = next
        SearchMemory.tags = next
        syncSubmittedAfterTags()
    }

    fun clearTags() {
        if (tags.isEmpty()) return
        tags = emptyList()
        SearchMemory.tags = emptyList()
        syncSubmittedAfterTags()
    }

    fun toggleSite(id: String) {
        selectedSites = if (id in selectedSites) selectedSites - id else selectedSites + id
    }

    fun submit() {
        // IME 搜索键 / 右侧搜索按钮：先把输入框里所有空格分隔 token 全部转成 chips，
        // 再用「chips 拼出的查询串」统一搜索；提交后清空输入框。
        pushInputTokens(freeText)
        freeText = ""
        val q = fhBuildQuery("", tags)
        if (q.isEmpty()) {
            UiBus.show("先输入关键词或选择标签")
            return
        }
        if (searchInfos.isEmpty()) {
            UiBus.show("还没有启用支持搜索的站点，去设置里打开几个吧")
            return
        }
        focused = false
        focusManager.clearFocus()
        suggestions = emptyList()
        SearchMemory.freeText = ""
        SearchMemory.tags = tags
        scope.launch {
            withContext(Dispatchers.IO) { AppRepo.addRecentSearch(q) }
            recent = withContext(Dispatchers.IO) { AppRepo.recentSearches() }
        }
        if (submitted == q) {
            // 同一查询再点搜索：静默刷新（不清列表、不回顶、不闪骨架）
            scope.launch { load(true, silent = true) }
        } else {
            submitted = q
            // 新关键词从顶部开始；滚动位置记忆只用于「从作品详情返回」的场景，
            // 避免上一次结果的位置把新搜索结果带到底部。
            scope.launch { runCatching { gridState.scrollToItem(0) } }
        }
    }

    fun quickTag(tag: String) {
        // 推荐标签 / 大家都在搜：与手动输入、联想、最近搜索共用同一套 addTag（只生成 chip，不自动搜索）
        if (!addTag(tag)) {
            UiBus.show("已经在已选标签里了：#$tag")
        }
    }

    fun applyRecent(query: String) {
        // 「最近搜索」= 一条历史查询：按同一套 addTag 拆成 chips，不自动搜索，等用户点搜索按钮
        val tokens = fhInputTokens(query)
        if (tokens.isEmpty()) return
        var next = tags
        var added = 0
        tokens.forEach { token ->
            val merged = fhAddTag(next, token)
            if (merged != next) added += 1
            next = merged
        }
        if (added == 0) {
            UiBus.show("已经在已选标签里了")
            return
        }
        tags = next
        SearchMemory.tags = next
        syncSubmittedAfterTags()
    }

    fun applySuggestion(name: String) {
        // 吃掉正在输入的最后一个 token，避免 "dra + dragon" 拼出重复词；保留 - 排除语义；
        // 联想点选 = 生成 chip（不自动搜索），与手动输入/推荐标签统一走 addTag。
        val tokens = freeText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.toMutableList()
        var exclude = false
        if (tokens.isNotEmpty()) {
            val last = tokens.removeAt(tokens.lastIndex)
            exclude = last.startsWith("-")
        }
        freeText = tokens.joinToString(" ")
        SearchMemory.freeText = freeText
        addTag(if (exclude) "-$name" else name)
    }

    // ---------------- 副作用 ----------------
    // 1) 打开时的种子标签 + 最近搜索 + 大家都在搜
    LaunchedEffect(Unit) {
        val seed = nav.searchSeed
        val autoRun = nav.searchAutoRun
        if (!seed.isNullOrBlank()) {
            nav.searchSeed = null
            nav.searchAutoRun = false
            // 从插画详情点标签进来：只把标签放进「已选标签」，停在搜索首页，
            // 不自动搜索；用户可继续从其它插画添标签，最后点搜索按钮统一搜索。
            seedTokens.forEach { token -> addTag(token) }
            freeText = ""
            submitted = null
            loading = false
            searchError = null
            sections.clear()
            SearchMemory.freeText = ""
            SearchMemory.tags = tags
            SearchMemory.submitted = null
            scope.launch { runCatching { idleScroll.scrollTo(0) } }
            if (autoRun) {
                // 详情页「标签弹层」里点了搜索：带本次标签立即搜索
                submit()
            } else if (seedTokens.isNotEmpty()) {
                UiBus.show(
                    "已添加标签 " + seedTokens.joinToString(" ") { "#${it.removePrefix("-")}" } +
                        "，可继续添加或点右侧搜索",
                )
            }
        }
        recent = withContext(Dispatchers.IO) { AppRepo.recentSearches() }
        trending = try {
            AppRepo.trendingTags(14)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        trendingLoading = false
        // 本地推荐引擎的「猜你想搜」tag（纯本地算法；冷启动时用站点热门兜底）
        recTags = runCatching { RecommendationEngine.recommendTags(12) }.getOrDefault(emptyList())
        recCold = !RecommendationEngine.hasProfile()
    }

    // 2) 查询 / 范围 / 排序变化 → 重新搜索；命中结果缓存时先渲染缓存，再后台静默刷新
    // 本次组合首帧已用缓存初始化时记录 key，避免把恢复的场景误判成「换了查询」而回顶
    var appliedCacheKey by remember { mutableStateOf(if (initialCached != null) initialCacheKey else "") }

    fun applyCachedSections(cached: CachedSearchPage) {
        val rebuilt = cached.sections.map { SearchSection(it.site, it.items, it.hasMore, it.error, it.total) }
        if (sections.map { it.site } == rebuilt.map { it.site }) {
            rebuilt.forEachIndexed { i, s -> sections[i] = s }
        } else {
            sections.clear()
            sections.addAll(rebuilt)
        }
    }

    LaunchedEffect(submitted, selectedSites, orderIdx, focusSite, searchInfos.size, timeIdx, customStart, customEnd) {
        val q = submitted?.trim().orEmpty()
        if (q.isEmpty() || searchInfos.isEmpty()) return@LaunchedEffect
        val targetIds = focusSite?.let { listOf(it) } ?: selectedSites.toList()
        val key = searchCacheKey(q, targetIds, orderIdx, timeIdx, customStart, customEnd)
        val cachedNow = ScreenCache.get<CachedSearchPage>(key)
        val cacheFresh = cachedNow != null && System.currentTimeMillis() - cachedNow.at < SEARCH_CACHE_FRESH_MS
        if (key != appliedCacheKey) {
            // 查询 / 范围 / 排序变了：切到该组合。有缓存就先渲染缓存（从头开始），过期才静默刷新
            appliedCacheKey = key
            searchError = null
            loadingMore = false
            if (cachedNow != null) {
                applyCachedSections(cachedNow)
                page = cachedNow.page
                hasMore = cachedNow.hasMore
                loading = false
                scope.launch { runCatching { gridState.scrollToItem(0) } }
                if (!cacheFresh) load(reset = true, silent = true)
            } else {
                loading = true
                load(reset = true)
                if (hasMore && sections.sumOf { it.items.size } < 10) load(false)
                // 兜底：跑完这一轮一定收掉 loading（防止极端情况下 UI 一直转圈）
                if (loading) loading = false
            }
        } else {
            // 本次组合首帧已经用缓存初始化（通常是「从详情页返回搜索页」）：
            // 保留内容与滚动位置；缓存未过期就不重复请求，过期才后台静默刷新。
            // 若列表恰好为空（例如回到首页后重新搜同一个词），先用缓存填充再决定是否刷新。
            if (cachedNow != null) {
                if (sections.isEmpty()) {
                    applyCachedSections(cachedNow)
                    page = cachedNow.page
                    hasMore = cachedNow.hasMore
                    loading = false
                    scope.launch { runCatching { gridState.scrollToItem(0) } }
                }
                if (!cacheFresh) load(reset = true, silent = true)
            } else {
                loading = true
                load(reset = true)
                if (hasMore && sections.sumOf { it.items.size } < 10) load(false)
                if (loading) loading = false
            }
        }
    }

    // 3) 加载看门狗：即使任何路径漏了复位，也保证 15s 内结束 loading
    LaunchedEffect(loading) {
        if (loading) {
            delay(15_000)
            if (loading) {
                loading = false
                if (searchError == null) searchError = "搜索超时，请重试（部分站点响应较慢）"
            }
        }
    }
    LaunchedEffect(loadingMore) {
        if (loadingMore) {
            delay(15_000)
            if (loadingMore) loadingMore = false
        }
    }

    // 4) 标签联想：300ms 防抖
    LaunchedEffect(freeText, focused, focusSite) {
        if (!focused) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        val token = freeText.trim().substringAfterLast(' ').trim().removePrefix("-")
        if (token.length < 2) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(300)
        val suggestSite = focusSite?.takeIf {
            AppRepo.siteInfo(it)?.caps?.contains("TAGS") == true
        }
        suggestions = try {
            AppRepo.tagSuggest(suggestSite, token).take(10)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    // 5) 无限滚动（load 内部自带并发/到底保护）
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { last ->
                val total = gridState.layoutInfo.totalItemsCount
                if (total > 0 && last >= total - 5) load(false)
            }
    }

    // 结果页返回键：回到「搜索首页」而不是直接退出 App
    BackHandler(enabled = submitted != null) { clearToIdle() }

    fun openItem(item: Item) {
        runCatching { AppRepo.addHistory(item) }
        // 保存搜索结果上下文：详情页可上下翻当前结果里的相邻作品
        NavContext.set("search", sections.flatMap { it.items })
        // story（NOVEL 站点）直接进阅读器；其它进详情页
        nav.push(feedItemRoute(item))
    }

    val focusInfo = remember(focusSite) { focusSite?.let { AppRepo.siteInfo(it) } }
    val flatCount = sections.sumOf { it.items.size }
    val showSuggest = focused && freeText.trim().isNotEmpty() && suggestions.isNotEmpty()
    val slowNote = ""
    val scopeSuffix = if (selectedSites.isNotEmpty()) " · 已选 ${selectedSites.size} 站" else ""
    val topSubtitle = when {
        submitted == null -> "${searchInfos.size} 个站点同时搜索$scopeSuffix"
        loading -> "正在同时搜索 ${searchInfos.size} 个站点…$slowNote"
        else -> "${sections.size} 个站点 · 共 $flatCount 件作品"
    }
    // 全部站点都失败（没有一件作品）→ 整页错误卡，而不是一排空 section
    val failedSections = sections.filter { it.items.isEmpty() && !it.error.isNullOrBlank() }
    val allFailed = sections.isNotEmpty() && failedSections.size == sections.size && flatCount == 0
    val allFailedMessage = remember(allFailed, failedSections) {
        if (!allFailed) {
            ""
        } else {
            val preview = failedSections.take(3).joinToString("；") { f ->
                val siteName = AppRepo.siteInfo(f.site)?.name ?: f.site
                siteName + "：" + f.error.orEmpty().take(80)
            }
            if (failedSections.size > 3) "$preview；等 ${failedSections.size} 个站点均失败" else preview
        }
    }
    // 整页失败时，如果提示验证/超时且站点支持网页登录，给「去网页验证」
    val errorWebVerifySite = remember(searchError, allFailed, failedSections, searchInfos) {
        val hintMessage = searchError ?: allFailedMessage
        val authish = looksAuthMessage(hintMessage) ||
            hintMessage.contains("超时") || hintMessage.contains("验证")
        if (!authish) null
        else failedSections.firstOrNull { webLoginSpec(it.site) != null }?.site
            ?: searchInfos.firstOrNull { webLoginSpec(it.id) != null }?.id
    }

    // 暗化毛玻璃悬浮顶栏：状态栏 inset + 顶栏高度；列表滚动方向决定标题渐隐与高度收缩
    val statusTopInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val floatingBarHeight = statusTopInset + 52.dp
    val idleTopBarVisible = rememberScrollHideTopBar(idleScroll)
    val gridTopBarVisible = rememberScrollHideTopBar(gridState)
    val topBarVisible = if (submitted == null) idleTopBarVisible else gridTopBarVisible

    FrostedGlassHost(
        modifier = Modifier.fillMaxSize().background(Fur.bg),
        background = {
            SearchBackdrop()

            Column(Modifier.fillMaxSize()) {
            if (submitted == null) {
                // ---------------- 搜索首页（Idle） ----------------
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(idleScroll)
                        .imePadding()
                        .padding(bottom = FhBottomBarInset),
                ) {
                    // 悬浮顶栏高度占位：随内容一起滚走，滚动时内容可从透明顶栏下透出
                    Spacer(Modifier.height(floatingBarHeight))
                    // Hero：毛玻璃卡片 + 渐变标题（与「我的」页头部同款质感）
                    Column(
                        Modifier
                            .padding(horizontal = 16.dp)
                            .padding(top = 10.dp)
                            .fillMaxWidth()
                            .meGlass(RoundedCornerShape(18.dp), accent = Fur.accent, glow = 0.55f)
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                    ) {
                        FhTwoToneTitle("搜索", "整个兽圈", fontSize = 30.sp, lineHeight = 36.sp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "一次输入，同时检索 ${searchInfos.size} 个站点的插画、小说与标签。",
                            color = Fur.dim,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    FhSearchInputRow(
                        value = freeText,
                        onValueChange = { onInputChange(it) },
                        onSearch = { submit() },
                        onClear = { clearInput() },
                        onFocusChanged = { focused = it },
                        modifier = Modifier.padding(horizontal = 14.dp),
                    )
                    if (tags.isNotEmpty()) {
                        FhSelectedTagsBar(
                            tags = tags,
                            onRemove = { removeTag(it) },
                            onClear = { clearTags() },
                            modifier = Modifier.padding(horizontal = 14.dp).padding(top = 10.dp),
                        )
                        Row(
                            Modifier.padding(horizontal = 16.dp).padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "继续输入可添加更多标签，点右侧搜索按钮统一搜索",
                                color = Fur.faint,
                                fontSize = 10.sp,
                            )
                        }
                    }
                    if (showSuggest) {
                        Column(Modifier.padding(horizontal = 14.dp).padding(top = 8.dp)) {
                            FhTagSuggestPanel(freeText.trim(), suggestions, onRunQuery = { submit() }, onPick = { applySuggestion(it) })
                        }
                    }
                    Spacer(Modifier.height(20.dp))

                    // 猜你想搜：本地推荐引擎（画像 tag + 共现探索；冷启动/稀疏时用站点热门补）
                    if (recTags.isNotEmpty()) {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            FhSectionHeader(Icons.Rounded.AutoAwesome, "猜你想搜") {
                                Text(
                                    if (recCold) "先按站点热门 · 多逛会更准" else "根据你的收藏与浏览生成",
                                    color = Fur.faint,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (recCold) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "多浏览、收藏几件作品后，「猜你想搜」会越来越懂你的口味",
                                    color = Fur.faint,
                                    fontSize = 10.5.sp,
                                    lineHeight = 15.sp,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            // 点选 = 加入已选标签 chips（沿用 addTag，不自动搜索）
                            FhChipFlow(recTags.map { FhChipItem(it.name, null) }) { tag -> quickTag(tag) }
                        }
                        Spacer(Modifier.height(20.dp))
                    }

                    // 大家都在搜
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        FhSectionHeader(Icons.Rounded.Whatshot, "大家都在搜") {
                            Text("实时标签热度", color = Fur.faint, fontSize = 10.5.sp)
                        }
                        Spacer(Modifier.height(10.dp))
                        if (trendingLoading) {
                            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                listOf(52, 66, 48, 74).forEach { w ->
                                    ShimmerBox(Modifier.width(w.dp).height(30.dp), 15)
                                }
                            }
                        } else {
                            val chips = if (trending.isNotEmpty()) {
                                trending.map { FhChipItem(it.name, it.count) }
                            } else {
                                QUICK_TAGS.map { FhChipItem(it, null) }
                            }
                            FhChipFlow(chips) { tag -> quickTag(tag) }
                        }
                    }
                    Spacer(Modifier.height(20.dp))

                    // 最近搜索
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        FhSectionHeader(Icons.Rounded.History, "最近搜索") {
                            if (recent.isNotEmpty()) {
                                Text(
                                    "清除",
                                    color = Fur.accent2,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .clickable {
                                            scope.launch {
                                                withContext(Dispatchers.IO) { AppRepo.clearRecentSearches() }
                                                recent = emptyList()
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        if (recent.isEmpty()) {
                            Text("还没有搜索记录，搜点什么吧 🐾", color = Fur.faint, fontSize = 11.5.sp)
                        } else {
                            FhChipFlow(recent.map { FhChipItem(it, null, prefix = null) }) { q -> applyRecent(q) }
                        }
                    }
                    Spacer(Modifier.height(20.dp))

                    // 时间范围：本地按发布时间过滤（聚合时多取一些再筛）
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        FhSectionHeader(Icons.Rounded.Schedule, "时间范围") {
                            Text("按发布时间本地过滤", color = Fur.faint, fontSize = 10.5.sp)
                        }
                        Spacer(Modifier.height(10.dp))
                        FhSearchTimeBar(
                            timeIdx = timeIdx,
                            customStart = customStart,
                            customEnd = customEnd,
                            onSelect = { idx ->
                                if (idx == 5) showDateRange = true else timeIdx = idx
                            },
                        )
                    }
                    Spacer(Modifier.height(20.dp))

                    // 搜索范围
                    Column {
                        FhSectionHeader(
                            Icons.Rounded.Layers,
                            "搜索范围",
                            Modifier.padding(horizontal = 16.dp),
                        ) {
                            Text(
                                if (selectedSites.isEmpty()) "未选择 = 全部" else "已选 ${selectedSites.size} 站",
                                color = Fur.faint,
                                fontSize = 10.5.sp,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Column(Modifier.padding(horizontal = 12.dp)) {
                            searchInfos.forEach { info ->
                                FhSiteScopeRow(
                                    siteInfo = info,
                                    capsText = siteCapsText(info),
                                    selected = info.id in selectedSites,
                                    onClick = { toggleSite(info.id) },
                                )
                            }
                            if (selectedSites.isNotEmpty()) {
                                Text(
                                    "清空选择（恢复搜索全部站点）",
                                    color = Fur.accent2,
                                    fontSize = 11.5.sp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { selectedSites = emptySet() }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(
                            "小提示：输入标签后按空格 / 回车 / # 自动生成「已选标签」；- 前缀表示排除（如 -female）；点右侧搜索按钮统一聚合搜索，清空输入框回到首页",
                            color = Fur.faint,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
            } else {
                // ---------------- 结果页 ----------------
                // 悬浮顶栏高度占位（固定区，不随结果网格滚动）
                Spacer(Modifier.height(floatingBarHeight))

                // ---------------- 可折叠控件区（仅结果页） ----------------
                // 向下滚 >16dp 收起为迷你条，向上滚 >8dp / 回到顶部展开；300ms 缓动。
                // 控件区位于 Column 布局流内（不覆盖网格），收起时网格自然上移，首行不会被遮挡。
                val headerVisible = rememberScrollHideTopBar(gridState, hideDp = 16.dp, showDp = 8.dp)
                var headerManualExpand by remember { mutableStateOf(false) }
                // 点击迷你条展开后，用户一旦再滚动就交还给滚动方向判定，避免霸占展开状态
                LaunchedEffect(gridState) {
                    snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
                        .collect { if (headerManualExpand) headerManualExpand = false }
                }
                val headerExpanded = headerVisible || headerManualExpand
                AnimatedContent(
                    targetState = headerExpanded,
                    transitionSpec = {
                        (fadeIn(tween(260)) +
                            slideInVertically(tween(320, easing = FastOutSlowInEasing)) { it / 4 })
                            .togetherWith(
                                fadeOut(tween(180)) +
                                    slideOutVertically(tween(240, easing = FastOutSlowInEasing)) { -it / 3 },
                            )
                            .using(
                                SizeTransform(
                                    clip = false,
                                    sizeAnimationSpec = { _, _ ->
                                        tween(300, easing = FastOutSlowInEasing)
                                    },
                                ),
                            )
                    },
                    label = "search-results-header-area",
                ) { expand ->
                    if (expand) {
                        Column(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 14.dp).padding(top = 6.dp)) {
                    FhSearchInputRow(
                        value = freeText,
                        onValueChange = { onInputChange(it) },
                        onSearch = { submit() },
                        onClear = { clearInput() },
                        onFocusChanged = { focused = it },
                        compact = true,
                    )
                    if (tags.isNotEmpty()) {
                        FhSelectedTagsBar(
                            tags = tags,
                            onRemove = { removeTag(it) },
                            onClear = { clearTags() },
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    }
                }
                // 结果页顶部保留「返回搜索首页」入口（清空输入框 / 点 × 同样会回到首页）
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { clearToIdle() }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("‹ 返回搜索首页", color = Fur.accent2, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.weight(1f))
                    Text("清空输入框也会回到首页", color = Fur.faint, fontSize = 9.5.sp)
                }
                if (showSuggest) {
                    Column(Modifier.padding(horizontal = 14.dp).padding(top = 8.dp)) {
                        FhTagSuggestPanel(freeText.trim(), suggestions, onRunQuery = { submit() }, onPick = { applySuggestion(it) })
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .padding(top = 10.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PillSelector(ORDER_LABELS, orderIdx) { orderIdx = it }
                    Spacer(Modifier.weight(1f))
                    if (focusSite != null) {
                        SitePill(focusInfo, selected = true)
                        Spacer(Modifier.width(6.dp))
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x14FFFFFF))
                                .clickable { focusSite = null }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("返回聚合", color = Fur.accent2, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x14FFFFFF))
                                .border(1.dp, Fur.line, RoundedCornerShape(50))
                                .clickable { menuOpen = true }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = null, tint = Fur.faint, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (selectedSites.isEmpty()) "全部站点" else "${selectedSites.size} 个站点",
                                color = Fur.dim,
                                fontSize = 10.5.sp,
                            )
                        }
                    }
                }

                // 时间范围筛选：切换后自动重搜（时间段已纳入结果缓存 key，不会串用别的时段缓存）
                FhSearchTimeBar(
                    timeIdx = timeIdx,
                    customStart = customStart,
                    customEnd = customEnd,
                    onSelect = { idx ->
                        if (idx == 5) showDateRange = true else timeIdx = idx
                    },
                    modifier = Modifier
                        .padding(horizontal = 14.dp)
                        .padding(top = 2.dp, bottom = 6.dp),
                )
                        }
                    } else {
                        // 收起后的最小可操作条：关键词/标签摘要 + 搜索图标，点击立即展开
                        SearchResultsMiniBar(
                            query = submitted.orEmpty(),
                            tags = tags,
                            onExpand = { headerManualExpand = true },
                        )
                    }
                }

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        searchInfos.isEmpty() -> EmptyState(
                            title = "还没有可搜索的站点",
                            desc = "去设置里启用至少一个支持搜索的站点（e621、FurAffinity、Pixiv、Inkbunny…）",
                            actionLabel = "去设置",
                            onAction = { nav.push(Route.Settings) },
                        )

                        loading && sections.isEmpty() -> SearchSkeleton()

                        allFailed -> SearchErrorState(
                            message = allFailedMessage.ifBlank { "所有站点都没有返回结果，请稍后重试" },
                            onRetry = { scope.launch { load(true) } },
                            webVerifyLabel = if (errorWebVerifySite != null) "去登录" else null,
                            onWebVerify = errorWebVerifySite?.let { site -> { openSiteWebLogin(site) } },
                        )

                        searchError != null && sections.isEmpty() -> SearchErrorState(
                            message = searchError.orEmpty(),
                            onRetry = { scope.launch { load(true) } },
                            webVerifyLabel = if (errorWebVerifySite != null) "去登录" else null,
                            onWebVerify = errorWebVerifySite?.let { site -> { openSiteWebLogin(site) } },
                        )

                        sections.isEmpty() && timeRange != null -> EmptyState(
                            title = "该时间段没有找到作品",
                            desc = "时间范围内没有匹配结果，试试放宽时间范围、换个关键词或调整站点范围",
                            actionLabel = "清除时间筛选",
                            onAction = { timeIdx = 0 },
                        )

                        sections.isEmpty() -> EmptyState(
                            title = "没有找到相关作品",
                            desc = "换个关键词，或放宽搜索范围再试试",
                            actionLabel = "重新搜索",
                            onAction = { clearToIdle() },
                        )

                        else -> LazyVerticalStaggeredGrid(
                            columns = StaggeredGridCells.Fixed(2),
                            state = gridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 4.dp, bottom = FhBottomBarInset),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalItemSpacing = 10.dp,
                        ) {
                            if (focusSite == null) {
                                sections.forEach { section ->
                                    val info = AppRepo.siteInfo(section.site)
                                    item(span = StaggeredGridItemSpan.FullLine, key = "h:${section.site}") {
                                        SearchSectionHeader(info, section.items.size, section.total) {
                                            focusSite = section.site
                                        }
                                    }
                                    if (!section.error.isNullOrBlank() && section.items.isEmpty()) {
                                        item(span = StaggeredGridItemSpan.FullLine, key = "e:${section.site}") {
                                            SectionError(
                                                message = "${info?.name ?: section.site} · ${section.error}",
                                                onRetry = { scope.launch { load(true) } },
                                                extraLabel = if (webLoginSpec(section.site) != null && sectionNeedsVerify(section.site, section.error)) "去登录" else null,
                                                onExtra = if (webLoginSpec(section.site) != null && sectionNeedsVerify(section.site, section.error)) {
                                                    { openSiteWebLogin(section.site) }
                                                } else null,
                                            )
                                        }
                                    }
                                    if (section.items.isNotEmpty()) {
                                        items(section.items.size, key = { i -> "i:${section.site}:${section.items[i].id}" }) { i ->
                                            val item = section.items[i]
                                            SearchEntry(i) {
                                                FeedCard(
                                                    item = item,
                                                    siteInfo = AppRepo.siteInfo(item.site),
                                                    onClick = { openItem(item) },
                                                )
                                            }
                                        }
                                        if (!section.error.isNullOrBlank()) {
                                            item(span = StaggeredGridItemSpan.FullLine, key = "e:${section.site}") {
                                                SectionError(
                                                    message = "${info?.name ?: section.site} · ${section.error}",
                                                    onRetry = { scope.launch { load(true) } },
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                val section = sections.firstOrNull()
                                val list = section?.items.orEmpty()
                                items(list.size, key = { i -> "i:${list[i].site}:${list[i].id}" }) { i ->
                                    val item = list[i]
                                    SearchEntry(i) {
                                        FeedCard(
                                            item = item,
                                            siteInfo = AppRepo.siteInfo(item.site),
                                            onClick = { openItem(item) },
                                        )
                                    }
                                }
                                if (!section?.error.isNullOrBlank() && list.isEmpty()) {
                                    item(span = StaggeredGridItemSpan.FullLine, key = "e-focus") {
                                        SectionError(
                                            message = section?.error.orEmpty(),
                                            onRetry = { scope.launch { load(true) } },
                                        )
                                    }
                                }
                            }
                            if (searchError != null && sections.isNotEmpty() && !loadingMore) {
                                item(span = StaggeredGridItemSpan.FullLine, key = "footer-error") {
                                    SectionError(
                                        message = searchError.orEmpty(),
                                        onRetry = { scope.launch { load(false) } },
                                    )
                                }
                            }
                            if (loadingMore) {
                                item(span = StaggeredGridItemSpan.FullLine, key = "footer-loading") { SearchLoadingFooter() }
                            } else if (!loading && !hasMore && flatCount > 0 && searchError == null) {
                                item(span = StaggeredGridItemSpan.FullLine, key = "footer-end") {
                                    SearchListFooter("已经到底啦 · 共 $flatCount 件作品")
                                }
                            }
                            item(span = StaggeredGridItemSpan.FullLine, key = "footer-space") {
                                Spacer(Modifier.height(8.dp))
                            }
                        }
                    }
                }
            }
        }
        },
        foreground = {
            // 暗化毛玻璃悬浮顶栏：滚动时只让标题/副标题渐隐上移，菜单/筛选按钮固定；高度 56→44 轻微收缩
            FrostedTopBar(
                visible = topBarVisible,
                leading = {
                    FhTopIconButton(Icons.Rounded.Menu, "菜单") { menuOpen = true }
                },
                title = {
                    Column {
                        Text("聚合搜索", color = Fur.text, fontSize = 19.sp, fontWeight = FontWeight.Black)
                        Text(
                            topSubtitle,
                            color = Fur.faint,
                            fontSize = 9.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    FhTopIconButton(Icons.Rounded.Tune, "筛选") { menuOpen = true }
                },
            )
        },
    )

    // 自定义时间范围：Material3 DateRangePicker 弹层
    if (showDateRange) {
        val pickerState = rememberDateRangePickerState(
            initialSelectedStartDateMillis = customStart,
            initialSelectedEndDateMillis = customEnd,
        )
        val rangePicked = pickerState.selectedStartDateMillis != null &&
            pickerState.selectedEndDateMillis != null
        DatePickerDialog(
            onDismissRequest = { showDateRange = false },
            confirmButton = {
                TextButton(
                    enabled = rangePicked,
                    onClick = {
                        val start = pickerState.selectedStartDateMillis
                        val end = pickerState.selectedEndDateMillis
                        if (start != null && end != null) {
                            customStart = start
                            customEnd = end
                            timeIdx = 5
                        }
                        showDateRange = false
                    },
                ) {
                    Text("确定", color = if (rangePicked) Fur.accent2 else Fur.faint)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDateRange = false }) {
                    Text("取消", color = Fur.dim)
                }
            },
        ) {
            DateRangePicker(
                state = pickerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(460.dp),
                showModeToggle = false,
                title = {
                    Text(
                        "选择时间范围",
                        color = Fur.text,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 24.dp, top = 16.dp),
                    )
                },
            )
        }
    }

    FhMenuSheet(
            visible = menuOpen,
            title = "菜单",
            subtitle = "选择搜索范围、跳转页面或进入设置；不选站点则搜索全部 ${searchInfos.size} 个站点",
            sites = searchInfos,
            selectedIds = selectedSites,
            multiSelect = true,
            siteDesc = { siteCapsText(it) },
            onToggleSite = { toggleSite(it) },
            clearLabel = if (selectedSites.isNotEmpty()) "清空选择（搜索全部站点）" else null,
            onClearSites = { selectedSites = emptySet() },
            quickTabs = QUICK_TABS,
            onQuickTab = { route ->
                menuOpen = false
                nav.replaceTab(route)
            },
            onOpenSettings = {
                menuOpen = false
                nav.push(Route.Settings)
            },
            onDismiss = { menuOpen = false },
        )
}

/** 站点错误是否需要引导去网页验证：鉴权类提示，或 FA 超时（大概率是未验证）。 */
private fun sectionNeedsVerify(site: String, message: String?): Boolean {
    if (looksAuthMessage(message)) return true
    val timedOut = message?.contains("超时") == true
    return false
}

/** 搜索页背景光晕。 */
@Composable
private fun SearchBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Fur.accent.copy(alpha = 0.22f), Color.Transparent),
                center = Offset(size.width * 0.88f, size.height * 0.03f),
                radius = size.width * 0.75f,
            ),
            radius = size.width * 0.75f,
            center = Offset(size.width * 0.88f, size.height * 0.03f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Fur.accent2.copy(alpha = 0.10f), Color.Transparent),
                center = Offset(size.width * 0.05f, size.height * 0.30f),
                radius = size.width * 0.6f,
            ),
            radius = size.width * 0.6f,
            center = Offset(size.width * 0.05f, size.height * 0.30f),
        )
    }
}

/** 搜索结果卡片错落入场：每个 key 只播一次（滚动回来不重播）。 */
@Composable
private fun SearchEntry(index: Int, content: @Composable () -> Unit) {
    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!shown) {
            delay((index % 6) * 24L)
            shown = true
        }
    }
    val alpha by androidx.compose.animation.core.animateFloatAsState(
        if (shown) 1f else 0f,
        androidx.compose.animation.core.tween(220),
        label = "search-entry-alpha",
    )
    val offsetY by androidx.compose.animation.core.animateFloatAsState(
        if (shown) 0f else 20f,
        androidx.compose.animation.core.tween(300),
        label = "search-entry-y",
    )
    Box(
        Modifier.graphicsLayer {
            this.alpha = alpha
            translationY = offsetY
        },
    ) { content() }
}
