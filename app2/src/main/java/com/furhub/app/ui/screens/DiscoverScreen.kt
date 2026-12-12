// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.data.CachedFeedPage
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
import com.furhub.app.ui.components.LoadingFeed
import com.furhub.app.ui.components.SitePill
import com.furhub.app.ui.frosted.FrostedGlassHost
import com.furhub.app.ui.frosted.FrostedTopBar
import com.furhub.app.ui.theme.Fur
import com.furhub.core.Item
import com.furhub.site.FeedMode
import com.furhub.site.Period
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** 每个「频道/时间/站点筛选」组合独立的滚动记忆 key（进程级，从详情返回时按恢复后的状态取值）。 */
private fun discoverScrollKey(modeIdx: Int, periodIdx: Int, siteFilter: String?): String =
    "discover:$modeIdx:$periodIdx:${siteFilter ?: "all"}"

private val PERIODS = listOf("今天", "本周", "本月", "全部")
private val PERIOD_ENUM = listOf(Period.DAY, Period.WEEK, Period.MONTH, Period.ALL)

/** 0=热门 1=最新 2=榜单 3=猜你喜欢（本地推荐，非站点 FeedMode）。 */
private const val MODE_RECOMMEND = 3
private val MODE_ENUM = listOf(FeedMode.HOT, FeedMode.NEW, FeedMode.TOP)

private data class ModeDef(val label: String, val icon: ImageVector)
private val MODE_DEFS = listOf(
    ModeDef("热门", Icons.Rounded.Whatshot),
    ModeDef("最新", Icons.Rounded.Schedule),
    ModeDef("榜单", Icons.Rounded.EmojiEvents),
    ModeDef("猜你喜欢", Icons.Rounded.AutoAwesome),
)

/**
 * 发现页进程级记忆：模式/时间/站点筛选跨导航持久化。
 * 否则从详情页返回时 modeIdx 会回到默认「热门」，导致明明在「最新/榜单/猜你喜欢」却跳回热门。
 * （滚动位置由 ScrollMemory 按 [discoverScrollKey] 分组合记忆，同样在进程内。）
 */
private object DiscoverMemory {
    var onboardingDismissed: Boolean = false
    var modeIdx: Int = 0
    var periodIdx: Int = 1
    var siteFilter: String? = null
}

private val DISCOVER_TABS = listOf(
    "关注" to Route.Following,
    "小说" to Route.Novels,
    "我的" to Route.Me,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoverScreen(nav: AppNav) {
    val cfg by AppRepo.config.collectAsState()
    val allInfos = remember { AppRepo.sites.map { it.info() } }
    val enabledInfos = remember(cfg.enabledSites) { allInfos.filter { it.id in cfg.enabledSites } }

    // 从进程级记忆恢复（返回发现页时保持上次的模式/时间/站点筛选，避免跳回热门）
    var modeIdx by remember { mutableStateOf(DiscoverMemory.modeIdx.coerceIn(0, MODE_DEFS.lastIndex)) }
    var periodIdx by remember { mutableStateOf(DiscoverMemory.periodIdx.coerceIn(0, PERIODS.lastIndex)) }
    var siteFilter by remember { mutableStateOf(DiscoverMemory.siteFilter) }
    // 状态变化写回记忆（模式/时间/站点筛选；用于下次进入本页恢复）
    LaunchedEffect(modeIdx, periodIdx, siteFilter) {
        DiscoverMemory.modeIdx = modeIdx
        DiscoverMemory.periodIdx = periodIdx
        DiscoverMemory.siteFilter = siteFilter
    }
    var menuOpen by remember { mutableStateOf(false) }
    var onboardingDismissed by remember { mutableStateOf(DiscoverMemory.onboardingDismissed) }
    val faLoggedIn = cfg.auth["furaffinity"] != null

    // 页面缓存：key 只跟筛选条件有关。命中缓存时首帧就有完整列表（不闪骨架、不发请求），
    // 返回本页时数据 + 滚动位置一起恢复，体验等于「页面没被销毁」。
    val contentFingerprint = remember(cfg) { ScreenCache.contentFingerprint(cfg) }
    val cacheKey = remember(siteFilter, modeIdx, periodIdx, contentFingerprint) {
        ScreenCache.discoverKey(modeIdx, periodIdx, siteFilter, contentFingerprint)
    }
    val cached = remember(cacheKey) { ScreenCache.get<CachedFeedPage>(cacheKey) }
    val items = remember(cacheKey) {
        mutableStateListOf<Item>().apply { cached?.items?.forEach { add(it) } }
    }
    val errors = remember(cacheKey) {
        mutableStateListOf<Pair<String, String>>().apply { cached?.errors?.forEach { add(it) } }
    }
    var loading by remember(cacheKey) { mutableStateOf(cached == null) }
    var refreshing by remember(cacheKey) { mutableStateOf(false) }
    var loadingMore by remember(cacheKey) { mutableStateOf(false) }
    var page by remember(cacheKey) { mutableStateOf(cached?.page ?: 1) }
    var hasMore by remember(cacheKey) { mutableStateOf(cached?.hasMore ?: true) }
    var favCount by remember { mutableStateOf<Int?>(null) }
    var histCount by remember { mutableStateOf<Int?>(null) }
    var slowHint by remember { mutableStateOf(false) }
    // 「猜你喜欢」：本地推荐引擎状态（冷启动提示用）
    var recColdStart by remember { mutableStateOf(false) }
    // 每个「模式/时间/站点」组合单独记滚动位置：首帧 key 用恢复后的状态计算；
    // 切频道/时间是原地操作，不把旧组合的位置套到新组合上。
    val scrollKey = remember { discoverScrollKey(modeIdx, periodIdx, siteFilter) }
    val gridState = rememberLazyStaggeredGridState(
        initialFirstVisibleItemIndex = ScrollMemory.index(scrollKey),
        initialFirstVisibleItemScrollOffset = ScrollMemory.offset(scrollKey),
    )
    // 离开发现页时把当前组合的滚动位置写回进程级记忆（返回时结合恢复后的模式一起生效）
    DisposableEffect(Unit) {
        onDispose {
            ScrollMemory.save(
                discoverScrollKey(modeIdx, periodIdx, siteFilter),
                gridState.firstVisibleItemIndex,
                gridState.firstVisibleItemScrollOffset,
            )
        }
    }
    // 命中缓存时首帧列表就是满的，初值（含 offset）已经生效，不需要再校正；
    // 只有未命中（异步加载）才等数据到齐后按记录位置校正一次。
    val restoreIndex = remember { if (cached != null) 0 else ScrollMemory.index(scrollKey) }
    var scrollRestored by remember { mutableStateOf(cached != null) }
    val scope = rememberCoroutineScope()
    val requestGen = remember { IntArray(1) }

    suspend fun refreshCounts() {
        val counts = withContext(Dispatchers.IO) {
            runCatching { AppRepo.favorites().size to AppRepo.history().size }.getOrElse { 0 to 0 }
        }
        favCount = counts.first
        histCount = counts.second
    }

    /**
     * 「猜你喜欢」：调用本地推荐引擎生成一批推荐（纯本地算法，非站点 FeedMode）。
     * @param keep true=下拉刷新：保留旧列表不闪骨架，成功后整体替换；同时强制刷新候选池
     */
    suspend fun loadRecommendations(keep: Boolean = false) {
        requestGen[0] += 1
        val gen = requestGen[0]
        loading = !keep
        loadingMore = false
        if (!keep) {
            errors.clear()
            items.clear()
            if (gridState.layoutInfo.totalItemsCount > 0) {
                scope.launch { runCatching { gridState.scrollToItem(0) } }
            }
        }
        // 推荐列表是「换一批」重新生成，不套用旧列表的滚动位置
        scrollRestored = true
        try {
            val rec = withTimeoutOrNull(12_000) {
                RecommendationEngine.recommend(
                    limit = 30,
                    siteFilter = siteFilter,
                    refreshCandidates = keep,
                )
            } ?: throw IllegalStateException("推荐生成超时，请检查网络后重试")
            if (requestGen[0] != gen) return
            items.clear()
            items.addAll(rec.items.filter { it.id.isNotBlank() })
            recColdStart = rec.coldStart
            hasMore = false
            page = 2
            errors.removeAll { it.first == "" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (requestGen[0] == gen) {
                errors.removeAll { it.first == "" }
                errors.add("" to (e.message ?: "推荐生成失败，请重试"))
            }
        } finally {
            if (requestGen[0] == gen) {
                loading = false
                loadingMore = false
                refreshing = false
            }
        }
    }

    suspend fun load(reset: Boolean, keep: Boolean = false) {
        // 第四模式「猜你喜欢」走本地推荐引擎，不走站点 feed
        if (modeIdx == MODE_RECOMMEND) {
            if (reset) loadRecommendations(keep = keep)
            return
        }
        val gen: Int
        if (reset) {
            requestGen[0] += 1
            gen = requestGen[0]
            loading = !keep
            loadingMore = false
            page = 1
            hasMore = true
            if (!keep) {
                items.clear()
                errors.clear()
                if (gridState.layoutInfo.totalItemsCount > 0) {
                    scope.launch { runCatching { gridState.scrollToItem(0) } }
                }
            }
        } else {
            if (loading || loadingMore || refreshing || !hasMore) return
            gen = requestGen[0]
            loadingMore = true
        }
        val p = if (reset) 1 else page
        try {
            // UI 层兜底超时：后端每站 12s，聚合最多再留 2s
            val feeds = withTimeoutOrNull(14_000) {
                AppRepo.feed(
                    siteFilter?.let { listOf(it) },
                    MODE_ENUM[modeIdx],
                    PERIOD_ENUM[periodIdx],
                    null,
                    p,
                    30,
                )
            } ?: throw IllegalStateException("加载超时：部分站点响应较慢，请重试或换站点")
            if (requestGen[0] != gen) return
            if (reset) {
                items.clear()
                errors.clear()
            }
            val flattened = AppRepo.mergeFeedItems(feeds, MODE_ENUM[modeIdx]).filter { it.id.isNotBlank() }
            val have = items.mapTo(HashSet()) { "${it.site}:${it.id}" }
            val added = ArrayList<Item>(flattened.size)
            flattened.forEach { candidate ->
                if (have.add("${candidate.site}:${candidate.id}")) added.add(candidate)
            }
            items.addAll(added)
            feeds.forEach { f ->
                val message = f.error
                if (!message.isNullOrBlank()) {
                    errors.removeAll { it.first == f.site }
                    errors.add(f.site to message)
                }
            }
            hasMore = flattened.isNotEmpty() && feeds.any { it.hasMore }
            page = p + 1
            // 真实请求成功后回写页面缓存（含分页位、hasMore 与站点错误），返回本页直接恢复
            ScreenCache.put(
                cacheKey,
                CachedFeedPage(items.toList(), page, hasMore, errors.toList()),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (requestGen[0] == gen) {
                errors.removeAll { it.first == "" }
                errors.add("" to (e.message ?: "加载失败，请检查网络"))
            }
        } finally {
            if (requestGen[0] == gen) {
                loading = false
                loadingMore = false
                refreshing = false
            }
        }
    }

    LaunchedEffect(Unit) { refreshCounts() }

    LaunchedEffect(cacheKey) {
        // 切换频道/站点/时间：作废上一个 key 的在途请求，避免旧数据写进新列表
        requestGen[0] += 1
        if (cached == null) {
            load(reset = true)
            if (hasMore && items.size < 10) load(reset = false)
        } else {
            // 命中该「模式/时间/站点」组合的缓存：回到这个组合上次的滚动位置（首帧初值已生效则不动）
            val saved = ScrollMemory.index(discoverScrollKey(modeIdx, periodIdx, siteFilter))
            if (saved > 0) runCatching { gridState.scrollToItem(saved) }
        }
    }

    // 看门狗：任何异常路径都不让 loading 永远转圈
    LaunchedEffect(loading, cacheKey) {
        if (loading) {
            slowHint = false
            delay(5_000)
            if (loading) slowHint = true
            delay(10_000)
            if (loading) {
                loading = false
                if (errors.isEmpty() && items.isEmpty()) {
                    errors.removeAll { it.first == "" }
                    errors.add("" to "加载超时：部分站点响应较慢，请检查网络或换站点")
                }
            }
        } else {
            slowHint = false
        }
    }
    LaunchedEffect(loadingMore, cacheKey) {
        if (loadingMore) {
            delay(15_000)
            if (loadingMore) loadingMore = false
        }
    }

    LaunchedEffect(gridState, cacheKey) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { last ->
                val total = gridState.layoutInfo.totalItemsCount
                if (total > 0 && last >= total - 5) load(reset = false)
            }
    }

    // 滚动位置恢复：首屏数据到齐后，把「返回前的位置」再应用一次（只执行一次）。
    LaunchedEffect(loading, items.size, cacheKey) {
        if (scrollRestored || loading || items.isEmpty()) return@LaunchedEffect
        scrollRestored = true
        if (restoreIndex > 0) runCatching { gridState.scrollToItem(restoreIndex) }
    }

    fun openItem(item: Item) {
        runCatching { AppRepo.addHistory(item) }
        // 保存列表上下文：详情页可上下翻相邻作品（返回时列表数据/位置仍在）
        NavContext.set("discover:$modeIdx:$periodIdx:${siteFilter ?: "all"}", items.toList())
        // story（NOEVL 站点）直接进阅读器；其它进详情页
        nav.push(feedItemRoute(item))
    }

    fun pickRandom() {
        val pool = items.filter { it.id.isNotBlank() }
        if (pool.isEmpty()) {
            UiBus.show("还没有加载到作品，先刷新或换个站点试试")
            return
        }
        val item = pool[Random.nextInt(pool.size)]
        openItem(item)
    }

    val siteNames = enabledInfos.take(4).joinToString("、") { it.name }

    // 透明悬浮顶栏：状态栏 inset + 顶栏高度（列表 contentPadding 用），缩略图可透到状态栏下
    val statusTopInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val floatingBarHeight = statusTopInset + 52.dp
    // 向下滚动渐隐上移，回滚/到顶渐显
    val topBarVisible = rememberScrollHideTopBar(gridState)
    // 下拉刷新：内容铺满整屏后指示器要躲开状态栏/悬浮顶栏
    val pullState = rememberPullToRefreshState()

    FrostedGlassHost(
        modifier = Modifier.fillMaxSize().background(Fur.bg),
        background = {
            DiscoverBackdrop()

            // 内容铺满整屏（缩略图能透到状态栏下）：网格顶部留出悬浮顶栏高度，首屏不被遮挡
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                refreshing = true
                scope.launch {
                    refreshCounts()
                    load(reset = true, keep = true)
                }
            },
            state = pullState,
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullState,
                    isRefreshing = refreshing,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 4.dp),
                    color = Fur.accent,
                )
            },
            modifier = Modifier.fillMaxSize(),
        ) {
                LazyVerticalStaggeredGrid(
                    columns = StaggeredGridCells.Fixed(2),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = floatingBarHeight + 2.dp, bottom = FhBottomBarInset),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalItemSpacing = 10.dp,
                ) {
                    // Hero
                    item(span = StaggeredGridItemSpan.FullLine, key = "hero") {
                        DiscoverHero(
                            siteCount = enabledInfos.size,
                            siteNames = siteNames,
                            favCount = favCount,
                            histCount = histCount,
                        )
                    }
                    // 首次使用引导（未验证 FurAffinity 时显示，可稍后）
                    if (!faLoggedIn && !onboardingDismissed) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "onboarding") {
                            DiscoverOnboardingCard(
                                onVerify = { openSiteWebLogin("furaffinity") },
                                onDismiss = {
                                    DiscoverMemory.onboardingDismissed = true
                                    onboardingDismissed = true
                                },
                            )
                        }
                    }
                    // 控件区（模式 / 时间 / 站点筛选）
                    item(span = StaggeredGridItemSpan.FullLine, key = "controls") {
                        DiscoverControls(
                            modeIdx = modeIdx,
                            periodIdx = periodIdx,
                            siteFilter = siteFilter,
                            siteInfos = enabledInfos,
                            onMode = { modeIdx = it },
                            onPeriod = { periodIdx = it },
                            onSiteFilter = { siteFilter = it },
                            onRecommendRefresh = { scope.launch { loadRecommendations() } },
                        )
                    }
                    // 「猜你喜欢」：本地推荐说明卡 + 换一批
                    if (modeIdx == MODE_RECOMMEND) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "rec-intro") {
                            DiscoverRecommendIntro(
                                coldStart = recColdStart,
                                busy = loading || refreshing,
                                hasItems = items.isNotEmpty(),
                                onRefresh = { scope.launch { loadRecommendations() } },
                            )
                        }
                    }
                    // 错误卡片
                    if (errors.isNotEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "errors") {
                            DiscoverErrorCard(
                                errors = errors.toList(),
                                onRetry = { scope.launch { load(reset = true) } },
                                onSwitchSite = { menuOpen = true },
                            )
                        }
                    }
                    if (loading && items.isEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "loading") { LoadingFeed() }
                        if (slowHint) {
                            item(span = StaggeredGridItemSpan.FullLine, key = "loading-hint") {
                                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.Center) {
                                    Text(
                                        "部分站点响应较慢，正在等待…",
                                        color = Fur.faint,
                                        fontSize = 10.5.sp,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 24.dp),
                                    )
                                }
                            }
                        }
                    }
                    items(items.size, key = { i -> "d:${items[i].site}:${items[i].id}" }) { i ->
                        val item = items[i]
                        DiscoverEntry(i) {
                            FeedCard(
                                item = item,
                                siteInfo = AppRepo.siteInfo(item.site),
                                onClick = { openItem(item) },
                            )
                        }
                    }
                    if (!loading && items.isEmpty() && errors.isEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "empty") {
                            if (enabledInfos.isEmpty()) {
                                EmptyState(
                                    title = "还没有启用任何站点",
                                    desc = "去设置里打开几个兽圈站点，就能开始逛了",
                                    actionLabel = "去设置",
                                    onAction = { nav.push(Route.Settings) },
                                )
                            } else if (modeIdx == MODE_RECOMMEND) {
                                EmptyState(
                                    title = "暂时没有推荐",
                                    desc = "多浏览、收藏几件作品后再试，推荐会越来越懂你的口味",
                                    actionLabel = "再换一批",
                                    onAction = { scope.launch { loadRecommendations() } },
                                )
                            } else {
                                EmptyState(
                                    title = "这个频道暂时没有内容",
                                    desc = "换个站点或时间范围试试",
                                    actionLabel = "刷新",
                                    onAction = { scope.launch { load(reset = true) } },
                                )
                            }
                        }
                    }
                    if (modeIdx == MODE_RECOMMEND) {
                        if (!loading && !refreshing && items.isNotEmpty()) {
                            item(span = StaggeredGridItemSpan.FullLine, key = "rec-more") {
                                DiscoverRecommendMore(count = items.size)
                            }
                        }
                    } else if (loadingMore) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "more-loading") { DiscoverLoadingFooter() }
                    } else if (!hasMore && items.isNotEmpty() && errors.isEmpty() && !loading) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "end") { DiscoverEndFooter(items.size) }
                    }
                    item(span = StaggeredGridItemSpan.FullLine, key = "space") {
                        Spacer(Modifier.height(10.dp))
                    }
                }
            }
        },
        foreground = {
            // 暗化毛玻璃悬浮顶栏：滚动时只有标题/副标题渐隐上移，左右按钮固定；高度 56→44 轻微收缩
            FrostedTopBar(
                visible = topBarVisible,
                leading = {
                    FhTopIconButton(Icons.Rounded.Menu, "菜单") { menuOpen = true }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FhBrandLogo(size = 28)
                        Spacer(Modifier.width(6.dp))
                        Column {
                            Row {
                                Text(
                                    "Fur",
                                    style = TextStyle(
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.Black,
                                        brush = Brush.linearGradient(listOf(Color(0xFFF6F3FF), Color(0xFFC9BAFF), Fur.accent2)),
                                    ),
                                )
                                Text(
                                    "Hub",
                                    style = TextStyle(
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.Black,
                                        brush = Brush.linearGradient(listOf(Fur.accent, Fur.pink, Fur.amber)),
                                    ),
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(Fur.green))
                                Spacer(Modifier.width(4.dp))
                                Text("本地服务", color = Fur.green, fontSize = 9.5.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                },
                actions = {
                    FhTopIconButton(Icons.Rounded.Shuffle, "随机") { pickRandom() }
                    Spacer(Modifier.width(4.dp))
                    FhTopIconButton(Icons.Rounded.Search, "搜索") { nav.replaceTab(Route.Search) }
                },
            )
        },
    )

    FhMenuSheet(
            visible = menuOpen,
            title = "快捷入口",
            subtitle = "切换发现的站点，或前往其他页面",
            sites = enabledInfos,
            selectedIds = siteFilter?.let { setOf(it) } ?: emptySet(),
            multiSelect = false,
            onToggleSite = { id ->
                siteFilter = if (siteFilter == id) null else id
                menuOpen = false
            },
            clearLabel = if (siteFilter != null) "显示全部站点" else null,
            onClearSites = { siteFilter = null },
            quickTabs = DISCOVER_TABS,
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

// ─────────────────────────────────────────────────────────────────────────────
// 背景 / 顶栏 / Hero / 控件
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun DiscoverBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Fur.accent.copy(alpha = 0.26f), Color.Transparent),
                center = Offset(size.width * 0.9f, size.height * 0.02f),
                radius = size.width * 0.8f,
            ),
            radius = size.width * 0.8f,
            center = Offset(size.width * 0.9f, size.height * 0.02f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Fur.accent2.copy(alpha = 0.09f), Color.Transparent),
                center = Offset(size.width * 0.02f, size.height * 0.14f),
                radius = size.width * 0.6f,
            ),
            radius = size.width * 0.6f,
            center = Offset(size.width * 0.02f, size.height * 0.14f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Fur.pink.copy(alpha = 0.07f), Color.Transparent),
                center = Offset(size.width * 0.1f, size.height * 0.5f),
                radius = size.width * 0.5f,
            ),
            radius = size.width * 0.5f,
            center = Offset(size.width * 0.1f, size.height * 0.5f),
        )
    }
}

@Composable
private fun DiscoverHero(
    siteCount: Int,
    siteNames: String,
    favCount: Int?,
    histCount: Int?,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier
                .meGlass(RoundedCornerShape(50), accent = Fur.green, glow = 0.55f)
                .padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(Fur.green))
            Spacer(Modifier.width(6.dp))
            Text(
                "聚合 $siteCount 个站点 · 正在收听兽圈的脉搏",
                color = Fur.text,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(12.dp))
        FhTwoToneTitle("今晚，", "看点好毛", fontSize = 30.sp, lineHeight = 36.sp)
        Spacer(Modifier.height(8.dp))
        Text(
            if (siteNames.isBlank()) {
                "去设置里启用站点，发现页就会聚合兽圈的插画与小说。"
            } else {
                "$siteNames 等站点的插画与小说，一次刷个够。"
            },
            color = Fur.dim,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HeroStatCard(siteCount.toString(), "启用站点", Fur.accent)
            HeroStatCard(favCount?.toString() ?: "—", "我的收藏", Fur.accent2)
            HeroStatCard(histCount?.toString() ?: "—", "浏览历史", Fur.pink)
        }
        Spacer(Modifier.height(4.dp))
    }
}

/**
 * Hero 统计卡（严格对齐「我的」页统计卡基准，压暗版）：
 * 近黑半透明玻璃底 + 极淡同色渐变 + 1dp 主题色渐变细描边 + 卡片外极淡光晕；
 * 数字为纯主题色渐变字（紫/青/粉），标签柔和灰。
 */
@Composable
private fun RowScope.HeroStatCard(value: String, label: String, accent: Color) {
    Box(
        Modifier
            .weight(1f)
            .fhFaintGlow(accent, corner = 19),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fhDarkGlass(
                    RoundedCornerShape(19.dp),
                    accent = accent,
                    strong = false,
                )
                .padding(horizontal = 13.dp, vertical = 12.dp),
        ) {
            Text(
                value,
                style = TextStyle(
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Black,
                    brush = Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.62f))),
                ),
            )
            Text(label, color = Fur.faint, fontSize = 10.sp, modifier = Modifier.padding(top = 1.dp))
        }
    }
}

@Composable
private fun DiscoverOnboardingCard(
    onVerify: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(Fur.accent.copy(alpha = 0.13f), Fur.accent2.copy(alpha = 0.05f))))
            .border(1.dp, Fur.accent.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(7.dp))
            Text("首次使用引导", color = Fur.text, fontSize = 14.5.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text(
                "稍后",
                color = Fur.faint,
                fontSize = 11.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onDismiss)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(5.dp))
        Text("完成下面几步，FurHub 就完整可用了", color = Fur.faint, fontSize = 11.sp)
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0x12FFFFFF))
                .border(1.dp, Fur.line, RoundedCornerShape(14.dp))
                .clickable(onClick = onVerify)
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Fur.accent.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                Text("✓", color = Fur.accent2, fontSize = 14.sp, fontWeight = FontWeight.Black)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("验证 FurAffinity", color = Fur.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("通过 Cloudflare 人机验证，解锁直连", color = Fur.faint, fontSize = 10.5.sp)
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Fur.faint, modifier = Modifier.size(17.dp))
        }
    }
}

@Composable
private fun DiscoverControls(
    modeIdx: Int,
    periodIdx: Int,
    siteFilter: String?,
    siteInfos: List<com.furhub.core.SiteInfo>,
    onMode: (Int) -> Unit,
    onPeriod: (Int) -> Unit,
    onSiteFilter: (String?) -> Unit,
    onRecommendRefresh: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        // 单行：四模式分段均匀铺满剩余宽度 + 右侧紧凑时间胶囊（推荐模式分段铺满整行，不留空）
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ModeSegment(modeIdx, onMode, Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            if (modeIdx == MODE_RECOMMEND) {
                RecommendRefreshPill(onRecommendRefresh)
            } else {
                PeriodMenu(periodIdx, onPeriod)
            }
        }
        Spacer(Modifier.height(11.dp))
        // 站点胶囊横向滚动：右侧留 padding + 渐隐，避免看起来被截断
        Box(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                FhGlassSiteChip(
                    siteInfo = null,
                    selected = siteFilter == null,
                    onClick = { onSiteFilter(null) },
                )
                siteInfos.forEach { info ->
                    val selected = siteFilter == info.id
                    FhElasticScale(selected = selected) {
                        FhGlassSiteChip(
                            siteInfo = info,
                            selected = selected,
                            onClick = { onSiteFilter(if (selected) null else info.id) },
                        )
                    }
                }
                Spacer(Modifier.width(22.dp))
            }
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(24.dp)
                    .height(32.dp)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, Fur.bg))),
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun ModeSegment(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x14FFFFFF))
            .border(1.dp, Fur.line, RoundedCornerShape(14.dp))
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        MODE_DEFS.forEachIndexed { i, def ->
            val active = i == selected
            // 选中瞬间流光扫过一次（只在切换时动画 ~420ms，不影响 60fps）
            val sweep = remember { Animatable(1f) }
            LaunchedEffect(active) {
                if (active) {
                    sweep.snapTo(0f)
                    sweep.animateTo(1f, tween(420))
                }
            }
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .then(if (active) Modifier.background(FhAccentBrush) else Modifier)
                    .drawBehind {
                        if (active && sweep.value < 1f) {
                            val cx = size.width * sweep.value
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(Color.Transparent, Color(0x73FFFFFF), Color.Transparent),
                                    startX = cx - size.width * 0.4f,
                                    endX = cx + size.width * 0.4f,
                                ),
                            )
                        }
                    }
                    .clickable { onSelect(i) }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    def.icon,
                    contentDescription = null,
                    tint = if (active) Color.White else Fur.faint,
                    modifier = Modifier.size(11.dp),
                )
                Spacer(Modifier.width(2.dp))
                Text(
                    def.label,
                    color = if (active) Color.White else Fur.faint,
                    fontSize = 10.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TimeChips(selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
        PERIODS.forEachIndexed { i, label ->
            val active = i == selected
            Box(
                Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (active) Color(0x26FFFFFF) else Color.Transparent)
                    .clickable { onSelect(i) }
                    .padding(horizontal = 6.dp, vertical = 5.dp),
            ) {
                Text(
                    label,
                    color = if (active) Fur.text else Fur.faint,
                    fontSize = 10.5.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 「猜你喜欢」模式右侧的换一批按钮：与时间胶囊同尺寸，填满右侧视觉重量。 */
@Composable
private fun RecommendRefreshPill(onRefresh: () -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x14FFFFFF))
            .border(1.dp, Fur.line, RoundedCornerShape(12.dp))
            .clickable(onClick = onRefresh)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(4.dp))
        Text("换一批", color = Fur.text, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun PeriodMenu(selected: Int, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x14FFFFFF))
                .border(1.dp, Fur.line, RoundedCornerShape(12.dp))
                .clickable { open = true }
                .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Schedule, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(12.dp))
            Spacer(Modifier.width(4.dp))
            Text(PERIODS[selected], color = Fur.text, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Icon(Icons.Rounded.ArrowDropDown, contentDescription = null, tint = Fur.dim, modifier = Modifier.size(15.dp))
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = Fur.surface,
        ) {
            PERIODS.forEachIndexed { i, label ->
                DropdownMenuItem(
                    text = {
                        Text(
                            label,
                            color = if (i == selected) Fur.accent2 else Fur.text,
                            fontSize = 12.sp,
                            fontWeight = if (i == selected) FontWeight.Bold else FontWeight.Normal,
                        )
                    },
                    onClick = {
                        open = false
                        if (i != selected) onSelect(i)
                    },
                )
            }
        }
    }
}

/** 错误信息是否像「未登录/需验证」类，用于引导网页登录。 */
private fun looksAuthMessage(message: String?): Boolean {
    if (message.isNullOrBlank()) return false
    return message.contains("登录") || message.contains("验证") ||
        message.contains("cookie", ignoreCase = true) || message.contains("auth", ignoreCase = true)
}

@Composable
private fun DiscoverErrorCard(
    errors: List<Pair<String, String>>,
    onRetry: () -> Unit,
    onSwitchSite: () -> Unit,
) {
    val first = errors.firstOrNull() ?: return
    val info = AppRepo.siteInfo(first.first)
    val title = if (errors.size > 1) {
        "${info?.name ?: first.first} 等 ${errors.size} 个站点"
    } else {
        info?.name ?: first.first.ifBlank { "加载失败" }
    }
    val authSite = errors.firstOrNull { (site, message) ->
        webLoginSpec(site) != null && looksAuthMessage(message)
    }?.first
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(top = 10.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Fur.amber.copy(alpha = 0.06f))
                .border(1.dp, Fur.amber.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                .padding(14.dp),
        ) {
            Row {
                Box(
                    Modifier
                        .padding(top = 1.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, Fur.amber, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("!", color = Fur.amber, fontSize = 12.sp, fontWeight = FontWeight.Black)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "$title ·",
                        color = Fur.text,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        first.second,
                        color = Fur.dim,
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (errors.size > 1) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "另有 ${errors.size - 1} 个站点也失败了，可以在菜单里换站点",
                            color = Fur.faint,
                            fontSize = 10.5.sp,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (authSite != null) {
                    ErrorActionButton("去网页验证", primary = true) { openSiteWebLogin(authSite) }
                }
                ErrorActionButton("重试", primary = false, onClick = onRetry)
                ErrorActionButton("换站点", primary = false, onClick = onSwitchSite)
            }
        }
    }
}

@Composable
private fun ErrorActionButton(label: String, primary: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (primary) FhAccentBrush else Brush.linearGradient(listOf(Color(0x14FFFFFF), Color(0x14FFFFFF))))
            .border(1.dp, if (primary) Color.Transparent else Fur.line, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = if (primary) Color.White else Fur.dim,
            fontSize = 11.5.sp,
            fontWeight = if (primary) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun DiscoverRecommendIntro(
    coldStart: Boolean,
    busy: Boolean,
    hasItems: Boolean,
    onRefresh: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(listOf(Fur.accent.copy(alpha = 0.14f), Fur.accent2.copy(alpha = 0.05f))))
            .border(1.dp, Fur.accent.copy(alpha = 0.32f), RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("猜你喜欢", color = Fur.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            Text(
                if (coldStart) {
                    "冷启动：先用站点热门 + 大家都在搜；多浏览、收藏后会更准"
                } else {
                    "本地算法根据你的收藏、浏览与标签偏好生成 · 越逛越准"
                },
                color = Fur.faint,
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
            )
        }
    }
}

@Composable
private fun DiscoverRecommendMore(count: Int) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("已为你挑选 $count 件 · 不满意可点顶部「换一批」", color = Fur.faint, fontSize = 10.5.sp)
    }
}

@Composable
private fun DiscoverLoadingFooter() {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Fur.accent2, strokeWidth = 2.dp)
        Spacer(Modifier.width(9.dp))
        Text("正在加更多作品…", color = Fur.faint, fontSize = 11.sp)
    }
}

@Composable
private fun DiscoverEndFooter(count: Int) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Fur.faint.copy(alpha = 0.5f), modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(6.dp))
        Text("已经到底啦 · 共 $count 件", color = Fur.faint, fontSize = 11.sp)
    }
}

/** 发现页卡片错落入场：每个 key 只播一次（滚动回来不重播）。 */
@Composable
private fun DiscoverEntry(index: Int, content: @Composable () -> Unit) {
    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!shown) {
            delay((index % 6) * 18L)
            shown = true
        }
    }
    val alpha by androidx.compose.animation.core.animateFloatAsState(
        if (shown) 1f else 0f,
        androidx.compose.animation.core.tween(200),
        label = "discover-entry-alpha",
    )
    // 入场位移用弹簧（轻微回弹）+ 错落入场，滚动回收时不重播
    val offsetY by androidx.compose.animation.core.animateFloatAsState(
        if (shown) 0f else 26f,
        androidx.compose.animation.core.spring(dampingRatio = 0.78f, stiffness = 380f),
        label = "discover-entry-y",
    )
    Box(
        Modifier.graphicsLayer {
            this.alpha = alpha
            translationY = offsetY
        },
    ) { content() }
}
