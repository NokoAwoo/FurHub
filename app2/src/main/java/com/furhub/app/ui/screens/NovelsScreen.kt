// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.data.NavContext
import com.furhub.app.data.ScreenCache
import com.furhub.app.data.SiteImage
import com.furhub.app.ui.AppNav
import com.furhub.app.ui.Route
import com.furhub.app.ui.ScrollMemory
import com.furhub.app.ui.components.EmptyState
import com.furhub.app.ui.components.SectionError
import com.furhub.app.ui.components.ShimmerBox
import com.furhub.app.ui.components.SitePill
import com.furhub.app.ui.components.statText
import com.furhub.app.ui.rememberSavedListState
import com.furhub.app.ui.theme.Fur
import com.furhub.core.Feed
import com.furhub.core.Item
import com.furhub.core.SiteInfo
import com.furhub.site.Capability
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 时间戳 → 紧凑相对时间（列表/阅读器共用）。 */
internal fun fmtTimeShort(ts: Long?): String {
    if (ts == null || ts <= 0L) return ""
    val diff = System.currentTimeMillis() - ts
    return when {
        diff < 60_000L -> "刚刚"
        diff < 3_600_000L -> "${(diff / 60_000L).coerceAtLeast(1)} 分钟前"
        diff < 86_400_000L -> "${diff / 3_600_000L} 小时前"
        diff < 7 * 86_400_000L -> "${diff / 86_400_000L} 天前"
        else -> runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ts)) }.getOrDefault("")
    }
}

/** 字数 → 人类可读（阅读器用）。 */
internal fun fmtWordCount(n: Int): String = when {
    n <= 0 -> "—"
    n >= 10_000 -> "%.1f 万字".format(n / 10_000f)
    n >= 1_000 -> "%.1f 千字".format(n / 1_000f)
    else -> "$n 字"
}

/** 分站计数：有 total 用精确值；total 缺失但还能翻页时显示「72+」样式。 */
internal fun novelCountText(loaded: Int, total: Int?, hasMore: Boolean): String = when {
    total != null && total > 0 -> "${statText(total)} 篇"
    hasMore -> "${statText(loaded)}+ 篇"
    else -> "${statText(loaded)} 篇"
}

// ─────────────────────────────────────────────────────────────────────────────

/** 滚动位置记忆 key：从阅读器返回小说列表时恢复位置。 */
private const val NOVELS_SCROLL_KEY = "novels"

/**
 * 小说卡片右侧内容区的固定高度：
 * 标题/作者/摘要长短只影响内部布局，不再撑高或挤压卡片；底部统计行始终稳定可见。
 */
private val NOVEL_CARD_CONTENT_HEIGHT = 132.dp

/** 小说列表的单个站点 section（字段都是 Compose 状态，翻页后就地更新）。 */
private class NovelSection(feed: Feed) {
    val site: String = feed.site
    var items by mutableStateOf(feed.items.filter { it.id.isNotBlank() })
    var page by mutableStateOf(if (feed.page > 0) feed.page else 1)
    var hasMore by mutableStateOf(feed.hasMore)
    var total by mutableStateOf(feed.total)
    var error by mutableStateOf(feed.error?.takeIf { it.isNotBlank() })
    var loadingMore by mutableStateOf(false)

    /** 从进程缓存快照恢复（首帧直接出数据，不闪骨架）。 */
    constructor(c: CachedNovelSection) : this(
        Feed(site = c.site, items = c.items, page = c.page, hasMore = c.hasMore, total = c.total, error = c.error),
    )

    fun snapshot(): CachedNovelSection = CachedNovelSection(
        site = site,
        items = items,
        page = page,
        hasMore = hasMore,
        total = total,
        error = error,
    )
}

@Composable
fun NovelsScreen(nav: AppNav) {
    val cfg by AppRepo.config.collectAsState()
    val novelSites = remember { AppRepo.sites.filter { Capability.NOVEL in it.caps } }
    val enabledNovelSites = novelSites.filter { it.id in cfg.enabledSites }

    var query by remember { mutableStateOf("") }
    var debounced by remember { mutableStateOf("") }
    var activeSite by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val enabledNovelIds = enabledNovelSites.map { it.id }
    // 进程内页面缓存（data/ScreenCache.kt）：从阅读器 / 设置返回时首帧直接出数据，
    // 不重新拉网络、不闪骨架；用户主动刷新（reload>0）或缓存里没有实际列表时重新拉取。
    fun cachedNovelsPage(key: String): CachedNovelsPage? =
        ScreenCache.get<CachedNovelsPage>(key)?.takeIf { it.sections.isNotEmpty() }

    val initialCache = remember {
        cachedNovelsPage(novelCacheKey(activeSite, debounced, enabledNovelIds))
    }
    var cacheConsumed by remember { mutableStateOf(initialCache != null) }
    var loading by remember { mutableStateOf(initialCache == null) }
    var fatal by remember { mutableStateOf(initialCache?.fatal) }
    val sections = remember {
        mutableStateListOf<NovelSection>().apply {
            initialCache?.sections?.forEach { add(NovelSection(it)) }
        }
    }
    val listState = rememberSavedListState(NOVELS_SCROLL_KEY)
    // 列表先以骨架态组合，越界的恢复 index 会被 clamp；首屏数据到齐后再校正一次。
    val restoreIndex = remember { ScrollMemory.index(NOVELS_SCROLL_KEY) }
    var scrollRestored by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    fun currentCacheKey(): String = novelCacheKey(activeSite, debounced, enabledNovelIds)

    fun saveToCache() {
        runCatching {
            ScreenCache.put(
                currentCacheKey(),
                CachedNovelsPage(sections = sections.map { it.snapshot() }, fatal = fatal),
            )
        }
    }

    // 输入防抖：清空立即生效，输入 420ms 后触发
    LaunchedEffect(query) {
        if (query.isBlank()) {
            debounced = ""
            return@LaunchedEffect
        }
        delay(420)
        debounced = query
    }

    LaunchedEffect(debounced, activeSite, reload) {
        // 首帧已经用进程缓存渲染过：这一轮不重新拉网络（返回列表不闪烁）
        if (reload == 0 && cacheConsumed) {
            cacheConsumed = false
            return@LaunchedEffect
        }
        // 其它 key（切站点 / 搜索词）也先看缓存，命中直接展示
        if (reload == 0) {
            val cached = cachedNovelsPage(currentCacheKey())
            if (cached != null) {
                sections.clear()
                cached.sections.forEach { sections.add(NovelSection(it)) }
                fatal = cached.fatal
                loading = false
                saveToCache()
                return@LaunchedEffect
            }
        }
        cacheConsumed = false
        loading = true
        fatal = null
        val feeds: List<Feed> = try {
            AppRepo.novels(
                siteIds = activeSite?.let { listOf(it) },
                query = debounced.trim().ifBlank { null },
                page = 1,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fatal = e.message ?: "小说加载失败"
            emptyList()
        }
        sections.clear()
        feeds.forEach { f ->
            if (f.items.isNotEmpty() || f.error != null || f.hasMore) sections.add(NovelSection(f))
        }
        loading = false
        saveToCache()
    }

    // 滚动位置恢复：首屏数据到齐后，把「离开前的位置」再应用一次（只执行一次）。
    LaunchedEffect(loading, sections.size) {
        if (scrollRestored || loading || sections.isEmpty()) return@LaunchedEffect
        scrollRestored = true
        if (restoreIndex > 0) runCatching { listState.scrollToItem(restoreIndex) }
    }

    suspend fun loadMore(sec: NovelSection) {
        if (sec.loadingMore) return
        sec.loadingMore = true
        sec.error = null
        val next = sec.page + 1
        try {
            val feeds = AppRepo.novels(listOf(sec.site), debounced.trim().ifBlank { null }, next)
            val feed = feeds.firstOrNull { it.site == sec.site }
            if (feed != null) {
                val existing = sec.items.map { it.site + ":" + it.id }.toHashSet()
                val more = feed.items.filter { it.id.isNotBlank() && it.site + ":" + it.id !in existing }
                if (more.isNotEmpty()) sec.items = sec.items + more
                sec.page = next
                sec.hasMore = feed.hasMore && more.isNotEmpty()
                if (feed.total != null) sec.total = feed.total
                if (!feed.error.isNullOrBlank()) sec.error = feed.error
                if (more.isEmpty() && feed.hasMore) sec.hasMore = false
            } else {
                sec.hasMore = false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sec.error = e.message ?: "加载失败"
        } finally {
            sec.loadingMore = false
            saveToCache()
        }
    }

    suspend fun reloadSection(sec: NovelSection) {
        sec.error = null
        try {
            val feeds = AppRepo.novels(listOf(sec.site), debounced.trim().ifBlank { null }, 1)
            val feed = feeds.firstOrNull { it.site == sec.site }
            if (feed != null) {
                sec.items = feed.items.filter { it.id.isNotBlank() }
                sec.page = if (feed.page > 0) feed.page else 1
                sec.hasMore = feed.hasMore
                sec.total = feed.total
                sec.error = feed.error
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sec.error = e.message ?: "加载失败"
        }
        saveToCache()
    }

    fun retryAll() {
        reload += 1
    }

    val barVisible = rememberMeBarVisible(listState)
    Box(Modifier.fillMaxSize().background(Fur.bg)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 0.dp, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header") {
                NovelsHeader(
                    query = query,
                    onQuery = { query = it },
                    onClear = {
                        query = ""
                        focus.clearFocus()
                    },
                    onSearch = {
                        debounced = query.trim()
                        focus.clearFocus()
                    },
                    sites = enabledNovelSites.map { it.info() },
                    activeSite = activeSite,
                    onSite = { activeSite = it },
                )
            }

            if (fatal != null) {
                item(key = "fatal") {
                    SectionError(
                        message = fatal!!,
                        onRetry = { retryAll() },
                        extraLabel = if (fatal!!.contains("验证")) "去验证" else null,
                        onExtra = { openSiteWebLogin("furaffinity") },
                    )
                }
            }

            if (loading && sections.isEmpty()) {
                item(key = "skeleton") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                        repeat(3) { ShimmerBox(Modifier.fillMaxWidth().height(126.dp), 18) }
                    }
                }
            }

            val hasAnyItem = sections.any { it.items.isNotEmpty() }
            val hasAnyError = sections.any { !it.error.isNullOrBlank() }

            if (!loading && !hasAnyItem && !hasAnyError && fatal == null) {
                item(key = "empty") {
                    EmptyState(
                        title = if (debounced.isBlank()) "还没有小说" else "没有找到「${debounced.trim()}」",
                        desc = if (debounced.isBlank()) {
                            "小说站点暂时没有返回内容，稍后再试试"
                        } else {
                            "换个关键词试试，或切换站点筛选"
                        },
                        actionLabel = if (debounced.isBlank() && activeSite == null) "重新加载" else "清除搜索",
                        onAction = {
                            if (debounced.isBlank() && activeSite == null) {
                                retryAll()
                            } else {
                                query = ""
                                debounced = ""
                                activeSite = null
                            }
                        },
                    )
                }
            }

            sections.forEach { sec ->
                val info = AppRepo.siteInfo(sec.site)
                item(key = "head-${sec.site}") {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 2.dp, top = 6.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(Fur.siteColor(info?.color)))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            info?.name ?: sec.site,
                            color = Fur.text,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            novelCountText(sec.items.size, sec.total, sec.hasMore),
                            color = Fur.faint,
                            fontSize = 10.5.sp,
                        )
                    }
                }
                if (!sec.error.isNullOrBlank()) {
                    item(key = "err-${sec.site}") {
                        SectionError(
                            message = "${info?.name ?: sec.site} · ${sec.error}",
                            onRetry = { scope.launch { reloadSection(sec) } },
                            extraLabel = if (sec.error!!.contains("验证")) "去验证" else null,
                            onExtra = { openSiteWebLogin(sec.site) },
                        )
                    }
                }
                itemsIndexed(sec.items, key = { _, it -> "${sec.site}:${it.id}" }) { index, item ->
                    MeEntryReveal(index) {
                        NovelCard(
                        item = item,
                        info = info,
                        onClick = {
                            AppRepo.addHistory(item)
                            // 上下翻上下文：当前筛选/搜索下的完整列表顺序，阅读器据此切换相邻小说
                            NavContext.set(
                                "novels:" + debounced.trim(),
                                sections.flatMap { sec -> sec.items.filter { it.id.isNotBlank() } }.toList(),
                            )
                            nav.push(Route.Reader(item.site, item.id))
                        },
                        onAuthorClick = { openNovelArtist(nav, item.site, item.author) },
                        )
                    }
                }
                if (sec.hasMore) {
                    item(key = "more-${sec.site}") {
                        LoadMoreRow(
                            loading = sec.loadingMore,
                            nextPage = sec.page + 1,
                            onClick = { scope.launch { loadMore(sec) } },
                        )
                    }
                }
            }

            item(key = "footer") { Spacer(Modifier.height(8.dp)) }
        }

        // 透明悬浮顶栏：下滚标题渐隐、回到顶部/上滑渐显；内容从状态栏下延伸滚动
        MeTopFadeBar(
            title = "小说与故事",
            subtitle = "跨站聚合 · AI 逐段翻译",
            visible = barVisible,
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            MeGlassIconButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = "刷新",
                onClick = { retryAll() },
                enabled = !loading,
                iconTint = Fur.accent2,
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun NovelsHeader(
    query: String,
    onQuery: (String) -> Unit,
    onClear: () -> Unit,
    onSearch: () -> Unit,
    sites: List<SiteInfo>,
    activeSite: String?,
    onSite: (String?) -> Unit,
) {
    // 顶栏已改成透明悬浮（MeTopFadeBar），这里留出 statusBar + 52dp 悬浮栏高度
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 0.dp)) {
        Spacer(Modifier.height(52.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text("读点", color = Fur.text, fontSize = 30.sp, fontWeight = FontWeight.Black, lineHeight = 36.sp)
            Spacer(Modifier.width(2.dp))
            Text(
                "长故事",
                style = TextStyle(
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Black,
                    lineHeight = 36.sp,
                    brush = Brush.linearGradient(listOf(Fur.accent2, Fur.accent, Fur.pink)),
                ),
            )
        }
        Text(
            "跨站小说聚合 · 沉浸阅读器 · AI 逐段翻译",
            color = Fur.faint,
            fontSize = 10.5.sp,
            modifier = Modifier.padding(top = 3.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FeatureChip("✦ AI 翻译")
            FeatureChip("Aa 字号主题")
            FeatureChip("☰ 对照阅读")
        }
        Spacer(Modifier.height(13.dp))
        NovelSearchField(query = query, onQuery = onQuery, onClear = onClear, onSearch = onSearch)
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            MeGlassSitePill(null, selected = activeSite == null, onClick = { onSite(null) })
            sites.forEach { info ->
                MeGlassSitePill(info, selected = activeSite == info.id, onClick = {
                    onSite(if (activeSite == info.id) null else info.id)
                })
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun FeatureChip(label: String) {
    MeGlassChip(label, fontSize = 10.5.sp, contentPadding = PaddingValues(horizontal = 9.dp, vertical = 5.dp))
}

@Composable
private fun NovelSearchField(
    query: String,
    onQuery: (String) -> Unit,
    onClear: () -> Unit,
    onSearch: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(46.dp)
            .meGlass(RoundedCornerShape(15.dp), glow = 0.35f)
            .padding(start = 13.dp, end = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, tint = Fur.faint, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(9.dp))
        BasicTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = TextStyle(color = Fur.text, fontSize = 13.5.sp),
            cursorBrush = SolidColor(Fur.accent2),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            decorationBox = { inner ->
                if (query.isEmpty()) {
                    Text("搜索小说标题、作者或标签…", color = Fur.faint, fontSize = 13.sp)
                }
                inner()
            },
        )
        if (query.isNotEmpty()) {
            IconButton(onClick = onClear, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.Close, "清空", tint = Fur.faint, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun NovelCard(
    item: Item,
    info: SiteInfo?,
    onClick: () -> Unit,
    onAuthorClick: () -> Unit,
) {
    val color = Fur.siteColor(info?.color)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.972f else 1f, spring(stiffness = 700f, dampingRatio = 0.65f))
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .meGlass(RoundedCornerShape(18.dp), accent = color, glow = 0.30f)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(9.dp),
    ) {
        Box(
            Modifier
                .width(90.dp)
                .height(NOVEL_CARD_CONTENT_HEIGHT)
                .clip(RoundedCornerShape(13.dp))
                .background(Color(0xFF161226)),
        ) {
            SiteImage(item.thumbnail ?: item.preview, Modifier.fillMaxSize(), placeholder = Color(0xFF161226))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB3000000)))),
            )
            Text(
                "小说",
                color = Color.White,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(50))
                    .background(color.copy(alpha = 0.88f))
                    .padding(horizontal = 7.dp, vertical = 2.5.dp),
            )
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f).height(NOVEL_CARD_CONTENT_HEIGHT)) {
            // 标题/作者/摘要区：可被撑高，但超出部分只在本区内裁剪（clipToBounds），
            // 不会挤压或覆盖底部的浏览/收藏/阅读行。
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clipToBounds(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(RoundedCornerShape(50)).background(color))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        info?.name ?: item.site,
                        color = Fur.dim,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        fmtTimeShort(item.createdAt),
                        color = Fur.faint,
                        fontSize = 9.5.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Spacer(Modifier.height(4.dp))
                // 标题：最多 2 行 + 省略号（长标题不再把下方内容顶出卡片）
                Text(
                    item.title?.takeIf { it.isNotBlank() } ?: "无题小说",
                    color = Fur.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 作者名 / 头像单独可点（进画师主页），不会触发整卡进阅读器
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable(onClick = onAuthorClick)
                            .padding(vertical = 1.dp, horizontal = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AvatarDot(item)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            item.author?.name ?: "匿名",
                            color = Fur.dim,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            "›",
                            color = Fur.accent2.copy(alpha = 0.85f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                if (!item.excerpt.isNullOrBlank()) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        item.excerpt!!.replace(Regex("\\s+"), " ").trim(),
                        color = Fur.faint,
                        fontSize = 10.5.sp,
                        lineHeight = 14.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            // 底部统计行：固定高度、单行、不换行、不被上方内容压缩
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "◉ ${statText(item.viewCount)}",
                    color = Fur.faint,
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    softWrap = false,
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    "♥ ${statText(item.favCount ?: item.score)}",
                    color = Fur.faint,
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    softWrap = false,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "阅读 ›",
                    color = Fur.accent2,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun AvatarDot(item: Item) {
    val color = Fur.siteColor(AppRepo.siteInfo(item.site)?.color)
    com.furhub.app.ui.components.AvatarFallback(item.author?.name, color, 16, item.author?.avatar)
}

@Composable
private fun LoadMoreRow(loading: Boolean, nextPage: Int, onClick: () -> Unit) {
    val (interaction, scale) = rememberMePress(0.97f)
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .meGlass(RoundedCornerShape(14.dp), glow = 0.4f)
            .then(meFlowHighlight(Fur.accent, RoundedCornerShape(14.dp), enabled = !loading))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = !loading,
                onClick = onClick,
            )
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = Fur.accent2)
            Spacer(Modifier.width(8.dp))
            Text("加载第 $nextPage 页…", color = Fur.dim, fontSize = 12.sp)
        } else {
            Text("继续加载第 $nextPage 页 ›", color = Fur.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}
