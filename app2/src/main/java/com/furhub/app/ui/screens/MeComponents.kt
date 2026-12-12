// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.furhub.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.data.CachedSiteFavorites
import com.furhub.app.data.ScreenCache
import com.furhub.app.ui.ScrollMemory
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.components.EmptyState
import com.furhub.app.ui.components.FeedCard
import com.furhub.app.ui.components.LoadingFeed
import com.furhub.app.ui.components.SitePill
import com.furhub.app.ui.rememberSavedStaggeredState
import com.furhub.app.ui.theme.Fur
import com.furhub.core.Feed
import com.furhub.core.Item
import com.furhub.core.SiteInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// ─────────────────────────────────────────────────────────────────────────────
// 收藏模式分段：本地收藏 / 站点收藏（风格同发现页的 ModeSegment）
// ─────────────────────────────────────────────────────────────────────────────

private val ME_FAV_MODES = listOf(
    "本地收藏" to Icons.Rounded.Favorite,
    "站点收藏" to Icons.Rounded.Public,
)

/** 「我的 → 收藏」顶部的分段控件：毛玻璃底 + 选中项流光（统一视觉）。 */
@Composable
internal fun MeFavModeSegment(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    MeGlassSegment(
        items = ME_FAV_MODES.mapIndexed { index, (label, icon) ->
            MeSegItem(label = label, icon = icon, badge = 0)
        },
        selected = selected,
        onSelect = onSelect,
        modifier = modifier,
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// 站点收藏：状态容器
// ─────────────────────────────────────────────────────────────────────────────

private const val SITE_FAV_PAGE_SIZE = 30

/** 滚动位置记忆 key：从作品详情返回「我的 → 站点收藏」时恢复位置。 */
internal const val SITE_FAV_SCROLL_KEY = "me:sitefav"

/**
 * 「我的 → 收藏 → 站点收藏」的状态。
 *
 * 站点收藏不是本地数据：每个站点返回自己账号收藏的 Feed，按 30 条/页分页。
 * 有的站点后端还没实现收藏流（例如 FurAffinity / Pixiv 返回中文「暂不支持」），
 * 这里不猜测、不吞错，把后端的原始错误文案交给 UI 原样展示。
 */
internal class MeSiteFavStore {
    /** 可浏览站点收藏的站点（已启用 + 已登录），来自己 `AppRepo.favoritesSites()`。 */
    var sites by mutableStateOf<List<SiteInfo>>(emptyList())
        private set

    /** 已启用、有登录方式但尚未登录的站点：UI 里置灰提示「登录后可看」。 */
    var loggedOutSites by mutableStateOf<List<SiteInfo>>(emptyList())
        private set

    var selectedId by mutableStateOf<String?>(null)
        private set

    val items = mutableStateListOf<Item>()
    var loading by mutableStateOf(false)
    var refreshing by mutableStateOf(false)
    var loadingMore by mutableStateOf(false)
    var page by mutableIntStateOf(1)
        private set
    var hasMore by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var errorSite by mutableStateOf<String?>(null)
    var total by mutableStateOf<Int?>(null)
    var slowHint by mutableStateOf(false)

    /** 当前站点是否至少完成过一次第一页请求：区分「还没加载」与「确实没有收藏」。 */
    var everLoaded by mutableStateOf(false)
        private set

    /** 页面缓存对应的登录态指纹：同一站点不同账号/登录状态的数据不串。 */
    private var cacheEpoch: String = ""

    /** 当前列表是否来自页面缓存（true 时页面首帧不再请求网络）。 */
    var restoredFromCache by mutableStateOf(false)
        private set

    private var gen = 0

    val selectedSite: SiteInfo? get() = sites.firstOrNull { it.id == selectedId }

    fun siteInfo(id: String?): SiteInfo? = sites.firstOrNull { it.id == id }

    /**
     * 与 AppRepo 的登录态同步（切回前台 / 网页登录返回 / 退出登录后调用）。
     * @param preferredId 上次浏览的站点：仍然可用时优先保持选中（从详情返回时不会跳回第一个站点）
     */
    fun syncSites(preferredId: String? = null, configEpoch: String? = null) {
        if (configEpoch != null) cacheEpoch = configEpoch
        val cfg = runCatching { AppRepo.config.value }.getOrNull() ?: return
        val available = runCatching { AppRepo.favoritesSites() }.getOrElse { emptyList() }
        val loggedOut = runCatching {
            AppRepo.sites
                .filter { site ->
                    site.id in cfg.enabledSites && site.loginModes.isNotEmpty() && cfg.auth[site.id] == null
                }
                .map { it.info() }
        }.getOrElse { emptyList() }
        sites = available
        loggedOutSites = loggedOut
        val usable = { id: String? -> id != null && available.any { it.id == id } }
        val current = selectedId?.takeIf { usable(it) }
        val target = current
            ?: preferredId?.takeIf { usable(it) }
            ?: available.firstOrNull()?.id
        if (target != selectedId) {
            selectedId = target
            restoreOrInvalidate(target)
        }
    }

    fun selectSite(id: String?) {
        if (id == selectedId) return
        selectedId = id
        restoreOrInvalidate(id)
    }

    /** 看门狗兜底：任何异常路径都不能让列表永远转圈。 */
    fun resetForStuck(message: String) {
        gen += 1
        loading = false
        loadingMore = false
        refreshing = false
        slowHint = false
        error = message
        errorSite = selectedId
    }

    private fun invalidate() {
        gen += 1
        items.clear()
        error = null
        errorSite = null
        total = null
        hasMore = false
        page = 1
        everLoaded = false
        loading = false
        loadingMore = false
        refreshing = false
        slowHint = false
        restoredFromCache = false
    }

    private fun cacheKeyOf(siteId: String): String =
        ScreenCache.siteFavoritesKey(siteId, cacheEpoch)

    /** 切站点/登录态后用缓存恢复；没有缓存则回到初始空态并等待网络加载。 */
    private fun restoreOrInvalidate(siteId: String?) {
        if (siteId == null) {
            invalidate()
            return
        }
        val cached = ScreenCache.get<CachedSiteFavorites>(cacheKeyOf(siteId))
        if (cached == null) invalidate() else applyCached(cached)
    }

    /**
     * 当前选中站点命中页面缓存时直接恢复列表（不发网络请求），返回是否命中。
     * 页面每次组合（重新进入「我的」、切站点、登录态变化）调用一次。
     */
    fun restoreSelected(): Boolean {
        val siteId = selectedId ?: return false
        val cached = ScreenCache.get<CachedSiteFavorites>(cacheKeyOf(siteId)) ?: return false
        applyCached(cached)
        return true
    }

    private fun applyCached(cached: CachedSiteFavorites) {
        gen += 1
        items.clear()
        items.addAll(cached.items)
        page = cached.page
        hasMore = cached.hasMore
        total = cached.total
        error = cached.error
        errorSite = cached.errorSite
        everLoaded = cached.everLoaded
        loading = false
        loadingMore = false
        refreshing = false
        slowHint = false
        restoredFromCache = true
    }

    /** 真实请求成功后把当前站点列表写回页面缓存（含分页位/总数/错误态）。 */
    private fun writeCache() {
        val siteId = selectedId ?: return
        ScreenCache.put(
            cacheKeyOf(siteId),
            CachedSiteFavorites(
                siteId = siteId,
                items = items.toList(),
                page = page,
                hasMore = hasMore,
                total = total,
                error = error,
                errorSite = errorSite,
                everLoaded = everLoaded,
            ),
        )
    }

    /**
     * 加载当前站点收藏。
     * @param reset true=第一页（下拉刷新/切站点/重试），false=滚动加载下一页
     * @param keep 刷新时保留旧列表（不白屏）
     */
    suspend fun load(reset: Boolean, keep: Boolean = false) {
        val siteId = selectedId ?: return
        val request: Int
        if (reset) {
            gen += 1
            request = gen
            loading = !keep
            refreshing = keep
            loadingMore = false
            page = 1
            hasMore = true
            error = null
            errorSite = null
            restoredFromCache = false
            if (!keep) {
                items.clear()
                total = null
                everLoaded = false
            }
        } else {
            if (loading || loadingMore || refreshing || !hasMore) return
            request = gen
            loadingMore = true
        }
        val targetPage = if (reset) 1 else page
        try {
            val feed = withTimeoutOrNull(40_000) {
                AppRepo.siteFavorites(siteId, targetPage, SITE_FAV_PAGE_SIZE)
            } ?: Feed(site = siteId, page = targetPage, error = "请求超时，请重试")
            // 期间切了站点 / 又发起了新请求：丢弃这次结果
            if (gen != request || selectedId != siteId) return
            val message = feed.error?.takeIf { it.isNotBlank() }
            if (message != null) {
                // 原样保留后端中文错误（如「暂不支持收藏」），不做二次加工
                error = message
                errorSite = siteId
                hasMore = false
                everLoaded = true
            } else {
                if (reset) items.clear()
                error = null
                errorSite = null
                val seen = items.mapTo(HashSet()) { it.site + ":" + it.id }
                feed.items.forEach { item ->
                    if (item.id.isNotBlank() && seen.add(item.site + ":" + item.id)) items.add(item)
                }
                feed.total?.let { total = it }
                hasMore = feed.hasMore && feed.items.isNotEmpty()
                page = targetPage + 1
                everLoaded = true
                writeCache()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (gen == request && selectedId == siteId) {
                error = e.message?.takeIf { it.isNotBlank() } ?: "加载失败，请检查网络后重试"
                errorSite = siteId
                hasMore = false
                everLoaded = true
            }
        } finally {
            if (gen == request && selectedId == siteId) {
                loading = false
                loadingMore = false
                refreshing = false
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 站点收藏：整个页面主体（自带顶部 header 槽位 + 2 列瀑布流 + 下拉刷新 + 无限滚动）
// ─────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MeSiteFavoritesPane(
    store: MeSiteFavStore,
    preferredSiteId: String?,
    /** 配置/登录态指纹：网页登录返回后自动重载当前站点收藏 */
    configEpoch: String,
    /** 页面级瀑布流 state（顶栏要读滚动方向；位置记忆由 rememberSavedStaggeredState 负责） */
    gridState: LazyStaggeredGridState,
    header: @Composable () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDetail: (Item) -> Unit,
) {
    val scope = rememberCoroutineScope()
    // 站点收藏是异步加载的：列表先以空态组合，越界的恢复 index 会被 clamp，
    // 首屏数据到齐后再按记录位置校正一次（本页面实例只做一次）。
    val restoreIndex = remember { ScrollMemory.index(SITE_FAV_SCROLL_KEY) }
    var scrollRestored by remember { mutableStateOf(false) }

    fun loginFor(siteId: String?) {
        val id = siteId ?: return
        if (webLoginSpec(id) != null) {
            openSiteWebLogin(id)
        } else {
            UiBus.show("请在 设置 → 站点账号 中登录或填写 API Key")
            onOpenSettings()
        }
    }

    // 进入站点收藏 / 切换站点 / 登录态变化：先把站点列表与登录态对齐，再拉第一页
    var paneFirstPass by remember { mutableStateOf(true) }
    var lastSelectedSite by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(store.selectedId, configEpoch) {
        store.syncSites(preferredSiteId, configEpoch)
        val selected = store.selectedId
        // 换站点后回到顶部，避免停在上一份列表的滚动位置；首次组合不回顶，
        // 否则会把从详情返回时恢复的位置顶掉。
        if (!paneFirstPass && selected != lastSelectedSite && gridState.firstVisibleItemIndex > 0) {
            runCatching { gridState.scrollToItem(0) }
        }
        paneFirstPass = false
        lastSelectedSite = selected
        if (selected != null) {
            // 命中页面缓存：首帧恢复列表 + 滚动位置，不请求网络；未命中才拉第一页
            if (store.restoreSelected()) {
                // 缓存数据首帧就带 offset，不需要再走「数据到齐后校正一次」的逻辑
                scrollRestored = true
            } else {
                store.load(reset = true)
                // 屏幕高、首屏可能没填满：自动补一页（同发现页）
                if (store.hasMore && store.items.size < 8) store.load(reset = false)
            }
        }
    }

    // 滚动位置恢复：首屏数据到齐后，把「离开前的位置」再应用一次（只执行一次）。
    LaunchedEffect(store.loading, store.items.size) {
        if (scrollRestored || store.restoredFromCache || store.loading || store.items.isEmpty()) return@LaunchedEffect
        scrollRestored = true
        if (restoreIndex > 0) runCatching { gridState.scrollToItem(restoreIndex) }
    }

    // 看门狗：loading / refreshing / loadingMore 异常时兜底
    LaunchedEffect(store.loading) {
        if (store.loading) {
            store.slowHint = false
            delay(6_000)
            if (store.loading) store.slowHint = true
            delay(24_000)
            if (store.loading) store.resetForStuck("加载超时，请检查网络后重试")
        } else {
            store.slowHint = false
        }
    }
    LaunchedEffect(store.loadingMore) {
        if (store.loadingMore) {
            delay(15_000)
            if (store.loadingMore) store.loadingMore = false
        }
    }
    LaunchedEffect(store.refreshing) {
        if (store.refreshing) {
            delay(35_000)
            if (store.refreshing) store.resetForStuck("刷新超时，请稍后重试")
        }
    }

    // 无限滚动：快到最后 4 项时加载下一页
    LaunchedEffect(gridState) {
        snapshotFlow {
            val last = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            last to gridState.layoutInfo.totalItemsCount
        }
            .distinctUntilChanged()
            .collect { (last, count) ->
                if (count > 0 && last >= count - 4) scope.launch { store.load(reset = false) }
            }
    }

    Box(Modifier.fillMaxSize().background(Fur.bg)) {
        PullToRefreshBox(
            isRefreshing = store.refreshing,
            onRefresh = {
                store.refreshing = true
                scope.launch {
                    val before = store.selectedId
                    store.syncSites(configEpoch = configEpoch)
                    if (store.selectedId == null) {
                        store.refreshing = false
                    } else {
                        // 站点没变才保留旧列表，换了站点就重新出骨架
                        store.load(reset = true, keep = store.selectedId == before)
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(2),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 0.dp, bottom = 112.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalItemSpacing = 10.dp,
            ) {
                item(span = StaggeredGridItemSpan.FullLine, key = "me-header") { header() }

                item(span = StaggeredGridItemSpan.FullLine, key = "site-fav-top") {
                    MeSiteTopSection(
                        store = store,
                        onOpenSettings = onOpenSettings,
                        // 先同步站点/登录态（未登录时也能靠它刷新出站点），再重载收藏
                        onRefresh = {
                            scope.launch {
                                store.syncSites(configEpoch = configEpoch)
                                store.load(reset = true)
                            }
                        },
                    )
                }

                if (store.sites.isNotEmpty()) {
                    val message = store.error
                    // 第一页失败：错误卡在列表上方；翻页失败：错误卡在列表下方（不打断已加载内容）
                    if (message != null && store.items.isEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "site-fav-error") {
                            MeSiteFavErrorCard(
                                info = store.siteInfo(store.errorSite ?: store.selectedId),
                                message = message,
                                onLogin = { loginFor(store.errorSite ?: store.selectedId) },
                                onRetry = { scope.launch { store.load(reset = true) } },
                            )
                        }
                    }

                    if (store.loading && store.items.isEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "site-fav-loading") {
                            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                LoadingFeed()
                                if (store.slowHint) {
                                    Text(
                                        "站点响应较慢，正在等待它的收藏列表…",
                                        color = Fur.faint,
                                        fontSize = 10.5.sp,
                                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }

                    items(store.items.size, key = { i -> "sf:${store.items[i].site}:${store.items[i].id}" }) { i ->
                        val item = store.items[i]
                        MeEntryReveal(i) {
                            FeedCard(
                                item = item,
                                siteInfo = AppRepo.siteInfo(item.site),
                                onClick = { onOpenDetail(item) },
                            )
                        }
                    }

                    if (message != null && store.items.isNotEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "site-fav-error-more") {
                            MeSiteFavErrorCard(
                                info = store.siteInfo(store.errorSite ?: store.selectedId),
                                message = message,
                                onLogin = { loginFor(store.errorSite ?: store.selectedId) },
                                onRetry = { scope.launch { store.load(reset = true) } },
                            )
                        }
                    }

                    if (store.everLoaded && !store.loading && store.items.isEmpty() && message == null) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "site-fav-empty") {
                            EmptyState(
                                title = "这个站点还没有收藏",
                                desc = "去「${store.selectedSite?.name ?: "站点"}」网页端收藏一些作品，" +
                                    "回到这里下拉刷新就能看到。",
                                actionLabel = "刷新",
                                onAction = { scope.launch { store.load(reset = true) } },
                            )
                        }
                    }

                    when {
                        store.loadingMore -> item(span = StaggeredGridItemSpan.FullLine, key = "site-fav-more") {
                            MeSiteFavLoadingFooter()
                        }
                        !store.loading && !store.hasMore && store.items.isNotEmpty() && message == null -> {
                            item(span = StaggeredGridItemSpan.FullLine, key = "site-fav-end") {
                                MeSiteFavEndFooter(store.items.size, store.total)
                            }
                        }
                    }
                }

                item(span = StaggeredGridItemSpan.FullLine, key = "site-fav-space") {
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 站点收藏：顶部（站点 chips / 未登录提示 / 登录引导）
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun MeSiteTopSection(
    store: MeSiteFavStore,
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit,
) {
    if (store.sites.isEmpty()) {
        MeSiteLoginGuide(store = store, onOpenSettings = onOpenSettings, onRefresh = onRefresh)
        return
    }
    Column(Modifier.fillMaxWidth()) {
        // 顶部横向站点 chips
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            store.sites.forEach { info ->
                MeGlassSitePill(
                    siteInfo = info,
                    selected = store.selectedId == info.id,
                    onClick = { store.selectSite(info.id) },
                )
            }
            Spacer(Modifier.width(18.dp))
        }
        Spacer(Modifier.height(9.dp))
        // 当前站点概览 + 刷新
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            val color = Fur.siteColor(store.selectedSite?.color)
            Box(Modifier.size(6.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(6.dp))
            Text(
                buildString {
                    append(store.selectedSite?.name ?: "站点收藏")
                    when {
                        store.loading && store.items.isEmpty() -> append(" · 正在同步…")
                        store.items.isNotEmpty() -> {
                            append(" · 已加载 ${store.items.size} 件")
                            store.total?.takeIf { it > 0 }?.let { append(" / 共约 $it 件") }
                        }
                        else -> append(" · 站内收藏")
                    }
                },
                color = Fur.dim,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            MeGlassIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "刷新收藏",
                onClick = onRefresh,
                enabled = !store.loading && !store.refreshing,
                size = 34,
                iconTint = if (store.loading || store.refreshing) Fur.faint.copy(alpha = 0.4f) else Fur.accent2,
            )
        }
        // 未登录站点：置灰提示（不列入 chips，但明确告诉用户去登录）
        if (store.loggedOutSites.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x0DFFFFFF))
                    .border(1.dp, Fur.line, RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenSettings)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Lock, null, tint = Fur.faint, modifier = Modifier.size(11.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    "未登录：" + store.loggedOutSites.take(4).joinToString("、") { it.name } +
                        if (store.loggedOutSites.size > 4) " 等" else "",
                    color = Fur.faint,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text("去登录 ›", color = Fur.accent2, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun MeSiteLoginGuide(store: MeSiteFavStore, onOpenSettings: () -> Unit, onRefresh: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Fur.surface)
            .border(1.dp, Fur.line, RoundedCornerShape(18.dp))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(Fur.accent.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Public, null, tint = Fur.accent2, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("站点收藏需要登录", color = Fur.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    "读取的是站点账号里的收藏，不会同步成本地收藏",
                    color = Fur.faint,
                    fontSize = 10.5.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            if (store.loggedOutSites.isEmpty()) {
                "还没有启用可登录的站点。到「设置 → 站点」打开站点，并在「站点账号」里登录后，就能在这里分页浏览站内收藏。"
            } else {
                "已启用但未登录：${store.loggedOutSites.joinToString("、") { it.name }}。" +
                    "登录后即可在这里分页浏览该账号收藏的作品；未登录的站点不会显示在站点列表里。"
            },
            color = Fur.dim,
            fontSize = 11.5.sp,
            lineHeight = 17.sp,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MeActionButton("去设置登录", primary = true, onClick = onOpenSettings)
            MeActionButton("刷新", primary = false, onClick = onRefresh)
        }
        if (store.loggedOutSites.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                store.loggedOutSites.forEach { info ->
                    MeGlassChip(
                        label = "${info.name} · 未登录",
                        fontSize = 10.sp,
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 6.dp),
                        leading = {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(Fur.faint.copy(alpha = 0.5f)))
                        },
                        onClick = { onOpenSettings() },
                    )
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 站点收藏：错误卡 / 底部状态 / 按钮
// ─────────────────────────────────────────────────────────────────────────────

/** 错误卡：原样展示后端中文错误（含「暂不支持」），并提供「去登录」「重试」。 */
@Composable
private fun MeSiteFavErrorCard(
    info: SiteInfo?,
    message: String,
    onLogin: () -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .meGlass(RoundedCornerShape(18.dp), accent = Fur.amber, glow = 0.7f)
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
                    "${info?.name ?: "站点"} · 站点收藏加载失败",
                    color = Fur.text,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    message,
                    color = Fur.dim,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            MeActionButton("去登录", primary = true, onClick = onLogin)
            MeActionButton("重试", primary = false, onClick = onRetry)
        }
    }
}

@Composable
private fun MeActionButton(label: String, primary: Boolean, onClick: () -> Unit) {
    val (interaction, scale) = rememberMePress(0.95f)
    Row(
        Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .height(44.dp)
            .meGlass(
                RoundedCornerShape(12.dp),
                accent = Fur.accent,
                glow = if (primary) 1.1f else 0.35f,
                strong = primary,
            )
            .then(meFlowHighlight(Fur.accent, RoundedCornerShape(12.dp), enabled = primary))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = if (primary) Fur.text else Fur.dim,
            fontSize = 12.sp,
            fontWeight = if (primary) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun MeSiteFavLoadingFooter() {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Fur.accent2, strokeWidth = 2.dp)
        Spacer(Modifier.width(9.dp))
        Text("正在同步更多收藏…", color = Fur.faint, fontSize = 11.sp)
    }
}

@Composable
private fun MeSiteFavEndFooter(loaded: Int, total: Int?) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 18.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Refresh, null, tint = Fur.faint.copy(alpha = 0.5f), modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            total?.takeIf { it > 0 }?.let { "已经到底啦 · 已加载 $loaded / 约 $it 件" }
                ?: "已经到底啦 · 共 $loaded 件收藏",
            color = Fur.faint,
            fontSize = 11.sp,
        )
    }
}
