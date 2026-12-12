// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.data.CachedFeedPage
import com.furhub.app.data.NavContext
import com.furhub.app.data.ScreenCache
import com.furhub.app.ui.AppNav
import com.furhub.app.ui.Route
import com.furhub.app.ui.feedItemRoute
import com.furhub.app.ui.ScrollMemory
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.components.EmptyState
import com.furhub.app.ui.components.FeedCard
import com.furhub.app.ui.frosted.FrostedGlassHost
import com.furhub.app.ui.frosted.FrostedTopBar
import com.furhub.app.ui.components.FunTopBar
import com.furhub.app.ui.components.LoadingFeed
import com.furhub.app.ui.components.SectionError
import com.furhub.app.ui.components.SitePill
import com.furhub.app.ui.rememberSavedStaggeredState
import com.furhub.app.ui.theme.Fur
import com.furhub.core.Feed
import com.furhub.core.Item
import com.furhub.core.SiteInfo
import com.furhub.site.Capability
import kotlinx.coroutines.launch

/** 滚动位置记忆 key：从作品详情返回关注流时恢复位置。 */
private const val FOLLOWING_SCROLL_KEY = "following"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FollowingScreen(nav: AppNav) {
    val cfg by AppRepo.config.collectAsState()
    val auth = AppRepo.authStatus()
    val supporting = remember { AppRepo.sites.filter { it.caps.contains(Capability.FOLLOWING) }.map { it.info() } }
    val loggedInIds = remember(cfg) { supporting.filter { auth[it.id]?.loggedIn == true }.map { it.id } }

    var siteFilter by remember { mutableStateOf<String?>(null) }
    // 页面缓存：key 含已登录站点集合（登录/退出后自动换 key，不会串旧账号的数据）。
    // 命中缓存时首帧直接有列表，既不闪骨架也不发网络请求。
    val contentFingerprint = remember(cfg) { ScreenCache.contentFingerprint(cfg) }
    val cacheKey = remember(siteFilter, loggedInIds, contentFingerprint) {
        ScreenCache.followingKey(siteFilter, loggedInIds, contentFingerprint)
    }
    val cached = remember(cacheKey) { ScreenCache.get<CachedFeedPage>(cacheKey) }
    val items = remember(cacheKey) {
        mutableStateListOf<Item>().apply { cached?.items?.forEach { add(it) } }
    }
    val errors = remember(cacheKey) {
        mutableStateListOf<Pair<String, String>>().apply { cached?.errors?.forEach { add(it) } }
    }
    var loading by remember(cacheKey) { mutableStateOf(false) }
    var refreshing by remember(cacheKey) { mutableStateOf(false) }
    var page by remember(cacheKey) { mutableStateOf(cached?.page ?: 1) }
    var hasMore by remember(cacheKey) { mutableStateOf(cached?.hasMore ?: false) }
    val gridState = rememberSavedStaggeredState(FOLLOWING_SCROLL_KEY)
    // 命中缓存时首帧列表已满，rememberSavedStaggeredState 的初值（含 offset）已生效；
    // 只有未命中（异步加载）才等数据到齐后按记录位置再校正一次。
    // 这两个不跟 cacheKey 绑定：切站点筛选是原地操作，不能把旧位置套到新筛选上。
    val restoreIndex = remember { if (cached != null) 0 else ScrollMemory.index(FOLLOWING_SCROLL_KEY) }
    var scrollRestored by remember { mutableStateOf(cached != null) }
    val scope = rememberCoroutineScope()

    suspend fun load(reset: Boolean) {
        if (loggedInIds.isEmpty()) return
        if (reset) { loading = true; page = 1; items.clear(); errors.clear() }
        val targetIds = siteFilter?.let { listOf(it) } ?: loggedInIds
        val p = if (reset) 1 else page
        val feeds: List<Feed> = try {
            AppRepo.following(targetIds, p)
        } catch (e: Exception) {
            errors.add("" to (e.message ?: "加载失败")); loading = false; refreshing = false; return
        }
        feeds.forEach { feed ->
            val err = feed.error
            if (!err.isNullOrBlank()) {
                if (err.contains("未登录") || err.contains("登录")) {
                    if (errors.none { it.first == feed.site }) errors.add(feed.site to "登录已失效，请重新登录")
                } else if (errors.none { it.first == feed.site }) {
                    errors.add(feed.site to err)
                }
            }
            items.addAll(feed.items.filterNot { new -> items.any { it.site == new.site && it.id == new.id } })
        }
        // 跨站点混排的「关注流」按发布时间倒序（各站 createdAt 统一为 epoch ms）
        if (items.size > 1) {
            val sorted = items.sortedWith(
                compareByDescending<Item> { it.createdAt ?: 0L }.thenByDescending { it.id.toLongOrNull() ?: 0L }
            )
            items.clear()
            items.addAll(sorted)
        }
        hasMore = feeds.any { it.hasMore } && items.isNotEmpty()
        page = p + 1
        loading = false
        refreshing = false
        // 真实请求成功后回写页面缓存（含分页位/hasMore/站点错误）
        ScreenCache.put(cacheKey, CachedFeedPage(items.toList(), page, hasMore, errors.toList()))
    }

    LaunchedEffect(cacheKey) {
        if (loggedInIds.isNotEmpty() && cached == null) load(reset = true)
    }

    LaunchedEffect(gridState, cacheKey) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (!loading && hasMore && last >= items.size - 4) load(reset = false)
        }
    }

    // 滚动位置恢复：首屏数据到齐后再应用一次返回前的位置。
    LaunchedEffect(loading, items.size, cacheKey) {
        if (scrollRestored || loading || items.isEmpty()) return@LaunchedEffect
        scrollRestored = true
        if (restoreIndex > 0) runCatching { gridState.scrollToItem(restoreIndex) }
    }

    // 暗化毛玻璃悬浮顶栏：状态栏 inset + 顶栏高度（列表顶部留白，缩略图可透到状态栏下）
    val statusTopInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topBarHeight = statusTopInset + 52.dp
    val gridBarVisible = rememberScrollHideTopBar(gridState)
    val topBarVisible = loggedInIds.isEmpty() || gridBarVisible
    val pullState = rememberPullToRefreshState()

    FrostedGlassHost(
        modifier = Modifier.fillMaxSize().background(Fur.bg),
        background = {
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { refreshing = true; scope.launch { load(reset = true) } },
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
                if (loggedInIds.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(top = topBarHeight)) {
                        LoginGuide(supporting, auth, nav)
                    }
                } else {
                    LazyVerticalStaggeredGrid(
                        columns = StaggeredGridCells.Fixed(2),
                        state = gridState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = topBarHeight + 4.dp, bottom = FhBottomBarInset),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalItemSpacing = 10.dp,
                    ) {
                    item(span = StaggeredGridItemSpan.FullLine) {
                        Column(Modifier.fillMaxWidth()) {
                            Text("FOLLOWING FEED", color = Fur.faint, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                            Text(
                                "关注流", fontSize = 30.sp, fontWeight = FontWeight.Black, lineHeight = 36.sp,
                                color = Fur.text, modifier = Modifier.padding(top = 4.dp),
                            )
                            Text("你关注的画师新作，跨站点聚合在一起。", color = Fur.faint, fontSize = 11.5.sp, modifier = Modifier.padding(top = 3.dp))
                            Spacer(Modifier.height(12.dp))
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                FhGlassSiteChip(
                                    siteInfo = null,
                                    selected = siteFilter == null,
                                    onClick = { siteFilter = null },
                                )
                                supporting.forEach { info ->
                                    val ok = auth[info.id]?.loggedIn == true
                                    val selected = siteFilter == info.id
                                    FhElasticScale(selected = selected) {
                                        FhGlassSiteChip(
                                            siteInfo = info,
                                            selected = selected,
                                            onClick = { siteFilter = if (selected) null else info.id },
                                            labelOverride = if (ok) null else "${info.name} · 未登录",
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                    }
                    errors.forEach { (site, msg) ->
                        item(span = StaggeredGridItemSpan.FullLine) {
                            val info = AppRepo.siteInfo(site)
                            SectionError(
                                message = (info?.name ?: site) + " · " + msg,
                                onRetry = { scope.launch { load(reset = true) } },
                                extraLabel = if (site == "furaffinity" || site == "pixiv" || site == "sofurry") "去登录" else null,
                                onExtra = if (site == "furaffinity" || site == "pixiv" || site == "sofurry") {
                                    { openSiteLogin(site) } as (() -> Unit)
                                } else null,
                            )
                        }
                    }
                    if (loading && items.isEmpty()) item(span = StaggeredGridItemSpan.FullLine) { LoadingFeed() }
                    items(items.size, key = { i -> items[i].site + ":" + items[i].id }) { i ->
                        val item = items[i]
                        FeedCard(item, AppRepo.siteInfo(item.site), onClick = {
                            AppRepo.addHistory(item)
                            // 保存列表上下文：详情页可上下翻相邻作品
                            NavContext.set("following:${siteFilter ?: "all"}", items.toList())
                            // story（NOVEL 站点）直接进阅读器；其它进详情页
                            nav.push(feedItemRoute(item))
                        })
                    }
                    if (!loading && items.isEmpty() && errors.isEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine) {
                            EmptyState(title = "还没有新作品", desc = "去发现页关注一些画师，或稍后下拉刷新")
                        }
                    }
                    if (hasMore) {
                        item(span = StaggeredGridItemSpan.FullLine) {
                            Box(Modifier.fillMaxWidth().padding(18.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = Fur.accent, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                    }
                }
            }
        },
        foreground = {
            // 暗化毛玻璃悬浮顶栏：滚动时只让标题/副标题渐隐上移，刷新/设置按钮固定；高度 56→44 轻微收缩
            FrostedTopBar(
                visible = topBarVisible,
                title = {
                    Column {
                        Text(
                            "关注流",
                            color = Fur.text,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${supporting.size} 个站点支持" + if (loggedInIds.isNotEmpty()) " · 已登录 ${loggedInIds.size}" else "",
                            color = Fur.faint,
                            fontSize = 9.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    FhTopIconButton(Icons.Rounded.Refresh, "刷新") {
                        scope.launch {
                            refreshing = true
                            load(reset = true)
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                    FhTopIconButton(Icons.Rounded.Settings, "设置") { nav.replaceTab(Route.Settings) }
                },
            )
        },
    )
}

private fun openSiteLogin(site: String) {
    when (site) {
        "furaffinity" -> UiBus.openWebLogin("furaffinity", "https://www.furaffinity.net/", "FurAffinity 网页验证")
        "pixiv" -> UiBus.openWebLogin("pixiv", "https://www.pixiv.net/", "Pixiv 网页登录")
        "sofurry" -> UiBus.openWebLogin("sofurry", "https://www.sofurry.com/", "SoFurry 网页登录")
        else -> UiBus.show("请在 设置 → 站点账号 中登录")
    }
}

@Composable
private fun LoginGuide(siteInfos: List<SiteInfo>, auth: Map<String, com.furhub.core.SiteAuthStatus>, nav: AppNav) {
    Column(
        Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(30.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Brush.linearGradient(listOf(Color(0x1F7C5CFF), Color(0x0F33E1FF))))
                .border(1.dp, Fur.line, RoundedCornerShape(24.dp))
                .padding(20.dp),
        ) {
            Column {
                Text("FOLLOWING FEED", color = Fur.faint, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                Text("关注流", color = Fur.text, fontSize = 30.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(top = 4.dp))
                Text("登录后，你关注画师的新作会跨站点聚合在这里。", color = Fur.dim, fontSize = 12.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
        Spacer(Modifier.height(14.dp))
        siteInfos.forEach { info ->
            val logged = auth[info.id]?.loggedIn == true
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Fur.surface)
                    .border(1.dp, Fur.line, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SitePill(info, showDot = true)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (logged) "已登录" else "未登录",
                    color = if (logged) Fur.green else Fur.faint,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                )
                if (!logged) {
                    Text(
                        "去登录",
                        color = Fur.accent2,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Fur.accent.copy(alpha = 0.18f))
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                            .clickable { openSiteLogin(info.id) },
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "也可前往设置配置 AI 翻译、主题与更多站点",
            color = Fur.faint,
            fontSize = 11.5.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x14FFFFFF))
                .padding(horizontal = 14.dp, vertical = 9.dp)
                .clickable { nav.replaceTab(Route.Settings) },
        )
    }
}
