// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.data.CachedArtistPage
import com.furhub.app.data.LinkMapper
import com.furhub.app.data.NavContext
import com.furhub.app.data.ScreenCache
import com.furhub.app.ui.AppNav
import com.furhub.app.ui.Route
import com.furhub.app.ui.feedItemRoute
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.components.DiagCopyLink
import com.furhub.app.ui.components.EmptyState
import com.furhub.app.ui.components.FeedCard
import com.furhub.app.ui.components.SectionError
import com.furhub.app.ui.rememberSavedStaggeredState
import com.furhub.app.ui.theme.Fur
import com.furhub.core.ActionState
import com.furhub.core.ArtistProfile
import com.furhub.core.Item
import com.furhub.core.NamedLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private fun loginEntryFor(site: String): Pair<String, String>? = when (site) {
    "furaffinity" -> "furaffinity" to "https://www.furaffinity.net/"
    "pixiv" -> "pixiv" to "https://www.pixiv.net/"
    "sofurry" -> "sofurry" to "https://www.sofurry.com/"
    "weasyl" -> "weasyl" to "https://www.weasyl.com/"
    else -> null
}

/** 画师在对应站点的公开主页（拿不到 profile 时用于「原站」跳转）。 */
private fun artistSiteUrl(site: String, name: String): String? {
    val n = name.trim().trimStart('~', '!', '@')
    if (n.isEmpty()) return null
    val enc = runCatching { java.net.URLEncoder.encode(n, "UTF-8") }.getOrDefault(n)
    return when (site) {
        "furaffinity" -> "https://www.furaffinity.net/user/$enc/"
        "e621" -> "https://e621.net/posts?tags=$enc"
        "e926" -> "https://e926.net/posts?tags=$enc"
        "pixiv" -> "https://www.pixiv.net/users/$enc"
        "furbooru" -> "https://furbooru.org/search?q=artist%3A$enc"
        "inkbunny" -> "https://inkbunny.net/$enc"
        "sofurry" -> "https://www.sofurry.com/u/$enc"
        "rule34" -> "https://rule34.xxx/index.php?page=post&s=list&tags=$enc"
        else -> null
    }
}

private fun looksLikeAuthError(message: String): Boolean =
    message.contains("登录") || message.contains("cookie", ignoreCase = true) ||
        message.contains("auth", ignoreCase = true) || message.contains("凭据")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistScreen(nav: AppNav, site: String, name: String) {
    val siteInfo = remember(site) { AppRepo.siteInfo(site) }
    val color = Fur.siteColor(siteInfo?.color)
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    // 每个画师一个稳定的滚动位置 key：从作品详情返回画师页时恢复到上次位置。
    val scrollKey = remember(site, name) { "artist:$site:${name.trim()}" }
    val gridState = rememberSavedStaggeredState(scrollKey)

    // 页面缓存：同一画师从作品详情返回时，资料 / 作品分页 / 关注状态直接恢复，不再请求。
    val cacheKey = remember(site, name) { ScreenCache.artistKey(site, name) }
    val cached = remember(cacheKey) { ScreenCache.get<CachedArtistPage>(cacheKey) }

    var profile by remember(cacheKey) { mutableStateOf(cached?.profile) }
    val items = remember(cacheKey) {
        mutableStateListOf<Item>().apply { cached?.items?.forEach { add(it) } }
    }
    var loading by remember(cacheKey) { mutableStateOf(cached == null) }
    var refreshing by remember(cacheKey) { mutableStateOf(false) }
    var loadingMore by remember(cacheKey) { mutableStateOf(false) }
    var page by remember(cacheKey) { mutableStateOf(cached?.page ?: 1) }
    var hasMore by remember(cacheKey) { mutableStateOf(cached?.hasMore ?: false) }
    var error by remember(cacheKey) { mutableStateOf<String?>(null) }
    var feedError by remember(cacheKey) { mutableStateOf(cached?.feedError) }
    var feedTotal by remember(cacheKey) { mutableStateOf(cached?.feedTotal) }
    var followState by remember(cacheKey) { mutableStateOf(cached?.followState) }
    var slowHint by remember(cacheKey) { mutableStateOf(false) }
    var followBusy by remember { mutableStateOf(false) }
    var blockBusy by remember { mutableStateOf(false) }
    val requestGen = remember(cacheKey) { IntArray(1) }

    /** 把当前资料 + 作品分页 + 关注/拉黑状态写回页面缓存（loadPage / 关注操作后调用）。 */
    fun writeCache() {
        val snapshot = profile ?: return
        ScreenCache.put(
            cacheKey,
            CachedArtistPage(
                profile = snapshot,
                items = items.toList(),
                page = page,
                hasMore = hasMore,
                feedError = feedError,
                feedTotal = feedTotal,
                followState = followState,
            ),
        )
    }

    fun openInBrowser(url: String?) {
        if (url.isNullOrBlank()) {
            UiBus.show("没有可打开的原站地址")
            return
        }
        runCatching { uriHandler.openUri(url) }.onFailure { UiBus.show("打开链接失败") }
    }

    fun navigateOrOpen(url: String?) {
        if (url.isNullOrBlank()) return
        val route = LinkMapper.mapUrl(url)
        if (route != null) {
            nav.push(route)
            return
        }
        if (url.startsWith("http", ignoreCase = true)) {
            runCatching { uriHandler.openUri(url) }.onFailure { UiBus.show("打开链接失败") }
        } else {
            UiBus.show("暂不支持打开这个链接")
        }
    }

    suspend fun loadPage(reset: Boolean, keep: Boolean = false) {
        val target = name.trim()
        if (target.isEmpty()) {
            error = "缺少画师名"
            loading = false
            return
        }
        val gen: Int
        if (reset) {
            requestGen[0] += 1
            gen = requestGen[0]
            loading = !keep
            if (!keep) {
                profile = null
                items.clear()
                feedError = null
                feedTotal = null
                error = null
            }
            loadingMore = false
            page = 1
            hasMore = false
        } else {
            if (loading || loadingMore || refreshing || !hasMore) return
            gen = requestGen[0]
            loadingMore = true
        }
        val p = if (reset) 1 else page
        try {
            // UI 层兜底超时：即使后端聚合异常，也保证 15s 内结束骨架屏
            val fetched = withTimeoutOrNull(15_000) { AppRepo.artist(site, target, p) }
            if (fetched == null) {
                if (requestGen[0] == gen) {
                    val msg = if (site == "furaffinity") {
                        "画师页加载超时：FurAffinity 需要先完成网页验证（设置 → 站点账号），首次加载也可能较慢"
                    } else {
                        "画师页加载超时，请重试"
                    }
                    if (reset) error = msg else feedError = msg
                }
                return
            }
            if (requestGen[0] != gen) return
            if (reset) {
                profile = fetched
                items.clear()
                feedError = null
                feedTotal = null
            }
            if (profile == null) profile = fetched
            val feed = fetched.feed
            if (feed != null) {
                feedError = feed.error
                feed.total?.let { feedTotal = it }
                val have = items.mapTo(HashSet()) { it.id }
                val added = ArrayList<Item>(feed.items.size)
                feed.items.forEach { candidate ->
                    if (candidate.id.isNotBlank() && have.add(candidate.id)) added.add(candidate)
                }
                items.addAll(added)
                hasMore = feed.hasMore && feed.error.isNullOrBlank()
                if (feed.items.isEmpty() && !reset) hasMore = false
            } else {
                hasMore = false
            }
            page = p + 1
            writeCache()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (requestGen[0] == gen) {
                if (reset) error = e.message ?: "画师页加载失败" else feedError = e.message ?: "加载更多失败"
            }
        } finally {
            if (requestGen[0] == gen) {
                loading = false
                loadingMore = false
                refreshing = false
            }
        }
    }

    fun onFollow() {
        if (followBusy) return
        val target = name.trim()
        val loggedIn = runCatching { AppRepo.authStatus()[site]?.loggedIn == true }.getOrDefault(false)
        val state = followState
        // 状态未知：FA 未登录/读取失败时先引导登录
        if (state?.canFollow != true) {
            if (site == "furaffinity") {
                if (!loggedIn) {
                    UiBus.show("关注画师需要先登录 FurAffinity")
                    UiBus.openWebLogin("furaffinity", "https://www.furaffinity.net/", "FurAffinity 网页登录")
                } else {
                    scope.launch {
                        followBusy = true
                        try {
                            followState = AppRepo.actionState(site, target)
                            if (followState?.canFollow != true) UiBus.show("暂时读不到关注状态，可以到网页端操作")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            UiBus.show(e.message ?: "读取关注状态失败")
                        } finally {
                            followBusy = false
                        }
                    }
                }
            } else {
                UiBus.show("该站点暂不支持在 App 内关注")
            }
            return
        }
        val want = if (state.following == true) "unfollow" else "follow"
        scope.launch {
            followBusy = true
            try {
                val next = AppRepo.interact(site, target, want)
                followState = next ?: state.copy(following = want == "follow")
                writeCache()
                UiBus.show(if (want == "follow") "已关注 ${profile?.author?.name ?: target}" else "已取消关注")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "操作失败"
                UiBus.show(message)
                if (looksLikeAuthError(message)) {
                    loginEntryFor(site)?.let { (id, url) -> UiBus.openWebLogin(id, url, "${siteInfo?.name ?: id} 网页登录") }
                }
            } finally {
                followBusy = false
            }
        }
    }

    /**
     * 拉黑 / 取消拉黑：只有站点声明 canBlock 时才展示入口（不支持的站点按钮整颗不显示，
     * 不会出现「点了才报错」）。失败沿用关注按钮的统一 toast + 登录引导。
     */
    fun onBlock() {
        if (blockBusy) return
        val target = name.trim()
        val state = followState ?: return
        if (!state.canBlock) return
        val want = if (state.blocked == true) "unblock" else "block"
        scope.launch {
            blockBusy = true
            try {
                val next = AppRepo.interact(site, target, want)
                followState = next ?: state.copy(blocked = want == "block")
                writeCache()
                UiBus.show(
                    if (want == "block") "已拉黑 ${profile?.author?.name ?: target}" else "已取消拉黑 ${profile?.author?.name ?: target}",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "操作失败"
                UiBus.show(message)
                if (looksLikeAuthError(message)) {
                    loginEntryFor(site)?.let { (id, url) -> UiBus.openWebLogin(id, url, "${siteInfo?.name ?: id} 网页登录") }
                }
            } finally {
                blockBusy = false
            }
        }
    }

    LaunchedEffect(cacheKey) {
        // 命中缓存：首帧就是完整画师页，不再发首屏请求
        if (cached == null) {
            loadPage(reset = true)
            if (hasMore && items.size < 8) loadPage(reset = false)
        }
    }

    LaunchedEffect(cacheKey) {
        // 命中页面缓存：资料/作品/关注状态都直接恢复，不再请求 actionState
        if (cached != null) return@LaunchedEffect
        followState = try {
            AppRepo.actionState(site, name.trim())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // 首屏 loadPage 可能先完成（缓存里 followState 为 null），这里补写一次
        writeCache()
    }

    // 看门狗 + 8s 慢提示：loading 不允许永远为 true
    LaunchedEffect(loading) {
        if (loading) {
            slowHint = false
            delay(8_000)
            if (loading) slowHint = true
            delay(7_000)
            if (loading) {
                loading = false
                if (profile == null && error == null) {
                    error = if (site == "furaffinity") {
                        "画师页加载超时：FurAffinity 需要先完成网页验证，或网络较慢"
                    } else {
                        "画师页加载超时，请重试"
                    }
                }
            }
        } else {
            slowHint = false
        }
    }
    LaunchedEffect(loadingMore) {
        if (loadingMore) {
            delay(15_000)
            if (loadingMore) loadingMore = false
        }
    }
    LaunchedEffect(refreshing) {
        if (refreshing) {
            delay(16_000)
            if (refreshing) refreshing = false
        }
    }

    LaunchedEffect(gridState) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { last ->
                val total = gridState.layoutInfo.totalItemsCount
                if (total > 0 && last >= total - 5) loadPage(reset = false)
            }
    }

    val p = profile
    val following = followState?.following ?: p?.isFollowing
    val showFollow = following != null || followState?.canFollow == true || (site == "furaffinity" && followState == null)
    // 拉黑：站点声明支持（canBlock）才显示；不支持时整颗按钮不出现，不报错。
    val blocked = followState?.blocked == true
    val showBlock = followState?.canBlock == true
    val siteUrl = p?.author?.url?.takeIf { it.isNotBlank() }
    val fallbackSiteUrl = remember(site, name) { artistSiteUrl(site, name) }
    val openSite: (() -> Unit)? = (siteUrl ?: fallbackSiteUrl)?.let { url ->
        { openInBrowser(url) }
    }
    val statPairs = remember(p?.stats) { cleanArtistStats(p?.stats) }
    val links: List<NamedLink> = p?.links.orEmpty()

    Box(Modifier.fillMaxSize().background(Fur.bg)) {
        when {
            p == null && error != null -> Column(Modifier.fillMaxSize()) {
                ArtistTopBar(siteInfo, onBack = { nav.pop() }, onOpenSite = null)
                ArtistLoadError(
                    message = error.orEmpty(),
                    siteName = siteInfo?.name ?: site,
                    canLogin = webLoginSpec(site) != null,
                    onRetry = { scope.launch { loadPage(reset = true) } },
                    onLogin = { openSiteWebLogin(site) },
                    onOpenSite = (fallbackSiteUrl)?.let { url -> { openInBrowser(url) } },
                )
                DiagCopyLink(modifier = Modifier.padding(start = 20.dp))
            }

            p == null -> Column(Modifier.fillMaxSize()) {
                ArtistTopBar(siteInfo, onBack = { nav.pop() })
                ArtistSkeleton(
                    hint = if (slowHint) {
                        if (site == "furaffinity") {
                            "FurAffinity 需要完成网页验证并清缓存，首次加载可能较慢…"
                        } else {
                            "站点响应较慢，请稍候…"
                        }
                    } else null,
                )
            }

            else -> PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = {
                    refreshing = true
                    scope.launch { loadPage(reset = true, keep = true) }
                },
                modifier = Modifier.fillMaxSize(),
            ) {
                LazyVerticalStaggeredGrid(
                    columns = StaggeredGridCells.Fixed(2),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 0.dp, bottom = 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalItemSpacing = 10.dp,
                ) {
                    item(span = StaggeredGridItemSpan.FullLine, key = "topbar") {
                        ArtistTopBar(siteInfo, onBack = { nav.pop() }, onOpenSite = openSite)
                    }
                    item(span = StaggeredGridItemSpan.FullLine, key = "banner") {
                        ArtistBanner(
                            name = p.author.name,
                            handle = p.author.id,
                            siteInfo = siteInfo,
                            avatarUrl = p.author.avatar,
                            color = color,
                        )
                    }
                    item(span = StaggeredGridItemSpan.FullLine, key = "actions") {
                        ArtistActionsRow(
                            showFollow = showFollow,
                            following = following == true,
                            followBusy = followBusy,
                            onFollow = { onFollow() },
                            showBlock = showBlock,
                            blocked = blocked,
                            blockBusy = blockBusy,
                            onBlock = { onBlock() },
                            onSearchWorks = { nav.openSearch(p.author.name) },
                            onOpenSite = openSite,
                        )
                    }
                    val bio = p.bio
                    if (!bio.isNullOrBlank()) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "bio") {
                            ArtistBioCard(bio) { url -> navigateOrOpen(url) }
                        }
                    }
                    if (statPairs.isNotEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "stats") {
                            ArtistStatsCard(statPairs)
                        }
                    }
                    if (links.isNotEmpty()) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "links") {
                            ArtistLinksCard(links) { link -> navigateOrOpen(link.url) }
                        }
                    }
                    item(span = StaggeredGridItemSpan.FullLine, key = "works-header") {
                        ArtistWorksHeader(
                            count = items.size,
                            total = feedTotal,
                            hasMore = hasMore,
                            onRefresh = {
                                refreshing = true
                                scope.launch { loadPage(reset = true, keep = true) }
                            },
                        )
                    }
                    if (items.isEmpty() && feedError == null && !loading) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "empty") {
                            EmptyState(
                                title = "还没有作品",
                                desc = "这个画师还没有公开作品，或者作品需要登录后才能查看",
                                actionLabel = "用名字搜索",
                                onAction = { nav.openSearch(p.author.name) },
                            )
                        }
                    }
                    items(items.size, key = { i -> "w:${items[i].id}" }) { i ->
                        val item = items[i]
                        ArtistEntry(i) {
                            FeedCard(
                                item = item,
                                siteInfo = AppRepo.siteInfo(item.site),
                                onClick = {
                                    runCatching { AppRepo.addHistory(item) }
                                    // 保存列表上下文：详情页可上下翻该画师的其他作品
                                    NavContext.set("artist:$site:${name.trim()}", items.toList())
                                    // story（NOVEL 站点）直接进阅读器；其它进详情页
                                    nav.push(feedItemRoute(item))
                                },
                            )
                        }
                    }
                    if (feedError != null) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "works-error") {
                            SectionError(
                                message = feedError.orEmpty(),
                                onRetry = { scope.launch { if (items.isEmpty()) loadPage(reset = true) else loadPage(reset = false) } },
                            )
                        }
                    }
                    if (loadingMore) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "more-loading") { ArtistLoadingFooter() }
                    } else if (!hasMore && items.isNotEmpty() && feedError == null) {
                        item(span = StaggeredGridItemSpan.FullLine, key = "works-end") {
                            ArtistEndFooter(items.size)
                        }
                    }
                    item(span = StaggeredGridItemSpan.FullLine, key = "space") {
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistLoadError(
    message: String,
    siteName: String,
    canLogin: Boolean,
    onRetry: () -> Unit,
    onLogin: () -> Unit,
    onOpenSite: (() -> Unit)?,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(40.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Fur.surface)
                .border(1.dp, Fur.line, RoundedCornerShape(20.dp))
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Fur.amber.copy(alpha = 0.12f))
                    .border(1.dp, Fur.amber.copy(alpha = 0.35f), RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text("⚠", color = Fur.amber, fontSize = 22.sp)
            }
            Spacer(Modifier.height(12.dp))
            Text("$siteName 画师页加载失败", color = Fur.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(7.dp))
            Text(
                message,
                color = Fur.faint,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canLogin) {
                    ArtistErrorButton("去登录", primary = true, onClick = onLogin)
                }
                ArtistErrorButton("重试", primary = false, onClick = onRetry)
                if (onOpenSite != null) {
                    ArtistErrorButton("原站", primary = false, onClick = onOpenSite)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "提示：若一直失败，可到 设置 → 站点账号 检查该站点的登录状态，或点「原站」在浏览器中打开。",
            color = Fur.faint,
            fontSize = 10.5.sp,
            lineHeight = 16.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun ArtistErrorButton(label: String, primary: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .height(38.dp)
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
            fontSize = 12.sp,
            fontWeight = if (primary) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun ArtistEndFooter(count: Int) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("已经到底啦 · 共 $count 件作品", color = Fur.faint, fontSize = 11.sp)
    }
}

/** 画师页卡片错落入场：每个 key 只播一次。 */
@Composable
private fun ArtistEntry(index: Int, content: @Composable () -> Unit) {
    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!shown) {
            delay((index % 6) * 24L)
            shown = true
        }
    }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(220), label = "artist-entry-alpha")
    val offsetY by animateFloatAsState(if (shown) 0f else 20f, tween(300), label = "artist-entry-y")
    Box(
        Modifier.graphicsLayer {
            this.alpha = alpha
            translationY = offsetY
        },
    ) { content() }
}
