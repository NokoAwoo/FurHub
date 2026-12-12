// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.furhub.app.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowForwardIos
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.R
import com.furhub.app.data.AppRepo
import com.furhub.app.data.NavContext
import com.furhub.app.data.SiteImage
import com.furhub.app.ui.AppNav
import com.furhub.app.ui.Route
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.feedItemRoute
import com.furhub.app.ui.components.CardSiteBadge
import com.furhub.app.ui.components.EmptyState
import com.furhub.app.ui.rememberSavedListState
import com.furhub.app.ui.rememberSavedStaggeredState
import com.furhub.app.ui.theme.Fur
import com.furhub.core.AppConfig
import com.furhub.core.Item
import com.furhub.core.SiteAuthStatus
import com.furhub.core.SiteInfo

private val ME_TABS = listOf(
    Triple("favorites", "收藏", Icons.Rounded.Favorite),
    Triple("history", "历史", Icons.Rounded.History),
    Triple("blacklist", "黑名单", Icons.Rounded.Shield),
)

/** 收藏 tab 下的两种收藏：0=本地收藏，1=站点收藏（站内账号的收藏流）。 */
private const val FAV_MODE_LOCAL = 0
private const val FAV_MODE_SITE = 1

/**
 * 「我的」页跨导航记忆（同发现页的 DiscoverMemory 做法）：
 * MainActivity 的 AnimatedContent 会销毁非当前页面，用进程级记忆记住
 * 「收藏 tab / 本地或站点模式 / 上次站点」，从作品详情返回时能回到原处。
 */
private object MeMemory {
    var tab: String = "favorites"
    var favMode: Int = FAV_MODE_LOCAL
    var siteId: String? = null
}

@Composable
fun MeScreen(nav: AppNav) {
    val cfg by AppRepo.config.collectAsState()
    val statuses: Map<String, SiteAuthStatus> = AppRepo.authStatus()
    var tab by remember { mutableStateOf(MeMemory.tab) }
    var favMode by remember { mutableIntStateOf(MeMemory.favMode) }
    var favorites by remember { mutableStateOf(AppRepo.favorites()) }
    var history by remember { mutableStateOf(AppRepo.history()) }
    var blacklistInput by remember { mutableStateOf("") }
    var removeTarget by remember { mutableStateOf<Item?>(null) }
    var clearBlacklistConfirm by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    // 「我的」页本地列表的滚动位置记忆：从详情/阅读器返回时恢复上次位置。
    val listState = rememberSavedListState("me")
    // 站点收藏瀑布流也提到页面级：透明顶栏要读它的滚动方向（自身仍记忆位置）
    val siteGridState = rememberSavedStaggeredState(SITE_FAV_SCROLL_KEY)

    // 站点收藏的状态挂在页面级，切换「本地/站点」不丢数据；离开「我的」页才会重建。
    val siteFav = remember { MeSiteFavStore() }
    // 记住上次选中的站点，从作品详情返回时还能停在同一个站点
    var lastSiteId by remember { mutableStateOf(MeMemory.siteId) }

    val accountInfos = remember { AppRepo.sites.filter { it.loginModes.isNotEmpty() }.map { it.info() } }
    val loggedInCount = statuses.values.count { it.loggedIn }
    val siteMode = tab == "favorites" && favMode == FAV_MODE_SITE
    // 登录态 / 启用站点指纹：站点收藏页据此在网页登录返回后自动重载当前站点
    val configEpoch = remember(cfg) {
        cfg.auth.hashCode().toString() + "|" + cfg.enabledSites.joinToString(",")
    }

    fun openItem(item: Item) {
        if (item.kind == "story") nav.push(Route.Reader(item.site, item.id)) else nav.push(Route.Detail(item.site, item.id))
    }

    fun openSiteItem(item: Item) {
        runCatching { AppRepo.addHistory(item) }
        runCatching { NavContext.set("me:sitefav:${siteFav.selectedId ?: ""}", siteFav.items.toList()) }
        // 站点收藏里的文字作品（NOVEL 站点）也直接进阅读器，和发现/搜索/关注流一致
        nav.push(feedItemRoute(item))
    }

    fun removeFavorite(item: Item) {
        runCatching { AppRepo.toggleFavorite(item) }
        favorites = favorites.filterNot { it.site == item.site && it.id == item.id }
        UiBus.show("已取消收藏")
    }

    fun addBlacklist(raw: String) {
        val tag = raw.trim().removePrefix("#").trim().lowercase()
        if (tag.isBlank()) return
        if (cfg.blacklistTags.any { it.equals(tag, true) }) {
            UiBus.show("已经在黑名单里了")
            return
        }
        AppRepo.updateConfig { it.copy(blacklistTags = it.blacklistTags + tag) }
        blacklistInput = ""
        UiBus.show("已加入黑名单")
    }

    fun openSettings() { nav.push(Route.Settings) }

    // 登录态 / 启用站点变化（含网页登录返回）时，同步「可浏览站点收藏」的站点列表
    LaunchedEffect(cfg) { siteFav.syncSites(lastSiteId, configEpoch) }
    LaunchedEffect(siteFav.selectedId) {
        val id = siteFav.selectedId
        if (id != null) lastSiteId = id
    }
    // 跨导航记忆「我的」页位置
    LaunchedEffect(tab, favMode, lastSiteId) {
        MeMemory.tab = tab
        MeMemory.favMode = favMode
        MeMemory.siteId = lastSiteId
    }

    // 切 tab / 收藏模式后回到当前滚动容器顶部，避免停在旧容器被记住的滚动位置。
    // 首次组合时不要回顶，否则会把从详情返回时恢复的位置顶掉。
    var listFirstComposition by remember { mutableStateOf(true) }
    LaunchedEffect(tab, favMode) {
        if (listFirstComposition) {
            listFirstComposition = false
            return@LaunchedEffect
        }
        if (!siteMode && listState.firstVisibleItemIndex > 0) runCatching { listState.scrollToItem(0) }
    }

    val header: @Composable () -> Unit = {
        MeHeader(
            cfg = cfg,
            favoritesCount = favorites.size,
            historyCount = history.size,
            loggedInCount = loggedInCount,
            statuses = statuses,
            accountInfos = accountInfos,
            tab = tab,
            favMode = favMode,
            onTab = { tab = it },
            onOpenLocalFavorites = {
                tab = "favorites"
                favMode = FAV_MODE_LOCAL
            },
            onFavMode = { favMode = it },
            onOpenSettings = { openSettings() },
        )
    }

    // 顶部透明悬浮栏：滚动方向决定标题渐隐/渐显（本地列表与站点收藏瀑布流各一套 state）
    val listBarVisible = rememberMeBarVisible(listState)
    val gridBarVisible = rememberMeBarVisible(siteGridState)
    val barVisible = if (siteMode) gridBarVisible else listBarVisible

    Box(Modifier.fillMaxSize()) {
    if (siteMode) {
        MeSiteFavoritesPane(
            store = siteFav,
            preferredSiteId = lastSiteId,
            configEpoch = configEpoch,
            gridState = siteGridState,
            header = header,
            onOpenSettings = { openSettings() },
            onOpenDetail = { item -> openSiteItem(item) },
        )
    } else {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().background(Fur.bg),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 0.dp, bottom = 112.dp),
        ) {
            // ── 头部（含 收藏/历史/黑名单 tab；收藏 tab 下多一行「本地收藏 / 站点收藏」分段）──
            item(key = "me-header") { header() }

            // ── 内容 ──
            run {
                val current: String = tab
                when (current) {
                    "favorites" -> {
                        if (favorites.isEmpty()) {
                            item(key = "fav-empty") {
                                Column(Modifier.fillMaxWidth()) {
                                    EmptyState(
                                        title = "还没有本地收藏",
                                        desc = "在作品详情点一下爱心，作品就会出现在这里。长按卡片可取消收藏。",
                                        actionLabel = "去发现页逛逛",
                                        onAction = { nav.replaceTab(Route.Discover) },
                                    )
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                        MeGlassChip(
                                            label = "想看站点账号里的收藏？切到「站点收藏」",
                                            textColor = Fur.accent2,
                                            fontSize = 11.sp,
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                                            onClick = { favMode = FAV_MODE_SITE },
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                }
                            }
                        } else {
                            item(key = "fav-hint") {
                                Text(
                                    "${favorites.size} 件收藏 · 长按可移除",
                                    color = Fur.faint,
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                                )
                            }
                            favorites.chunked(2).forEachIndexed { rowIdx, rowItems ->
                                item(key = "fav-row-$rowIdx") {
                                    MeEntryReveal(rowIdx) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        rowItems.forEach { item ->
                                            FavoriteCard(
                                                item = item,
                                                info = AppRepo.siteInfo(item.site),
                                                modifier = Modifier.weight(1f),
                                                onClick = {
                                                    NavContext.set("me:favorites", favorites)
                                                    openItem(item)
                                                },
                                                onLongPress = { removeTarget = item },
                                            )
                                        }
                                        if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                    }
                                }
                            }
                        }
                    }

                    "history" -> {
                        if (history.isEmpty()) {
                            item(key = "hist-empty") {
                                EmptyState(
                                    title = "还没有浏览记录",
                                    desc = "打开任意作品详情或小说，就会自动记录在这里（最多 300 条）。",
                                    actionLabel = "去发现页",
                                    onAction = { nav.replaceTab(Route.Discover) },
                                )
                            }
                        } else {
                            item(key = "hist-head") {
                                Row(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("最近 ${history.size} 条浏览", color = Fur.faint, fontSize = 10.sp)
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        "刷新",
                                        color = Fur.accent2,
                                        fontSize = 10.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .clickable { history = AppRepo.history(); refreshTick += 1 }
                                            .padding(horizontal = 7.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            itemsIndexed(history, key = { _, it -> "h-${it.site}:${it.id}" }) { index, item ->
                                MeEntryReveal(index) {
                                    HistoryRow(item = item, info = AppRepo.siteInfo(item.site), onClick = {
                                        NavContext.set("me:history", history)
                                        openItem(item)
                                    })
                                }
                            }
                        }
                    }

                    else -> {
                        item(key = "blacklist") {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .meGlass(RoundedCornerShape(18.dp), glow = 0.4f)
                                    .padding(14.dp),
                            ) {
                                Text(
                                    "被屏蔽标签的作品会在所有列表中被隐藏。支持按站点标签的原始语言填写。",
                                    color = Fur.faint,
                                    fontSize = 10.5.sp,
                                    lineHeight = 15.sp,
                                )
                                Spacer(Modifier.height(10.dp))
                                if (cfg.blacklistTags.isNotEmpty()) {
                                    androidx.compose.foundation.layout.FlowRow(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        cfg.blacklistTags.forEach { tag ->
                                            Row(
                                                Modifier
                                                    .clip(RoundedCornerShape(9.dp))
                                                    .background(Fur.red.copy(alpha = 0.08f))
                                                    .border(1.dp, Fur.red.copy(alpha = 0.22f), RoundedCornerShape(9.dp))
                                                    .padding(start = 8.dp, end = 3.dp, top = 4.dp, bottom = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text("#$tag", color = Fur.dim, fontSize = 10.5.sp)
                                                Spacer(Modifier.width(2.dp))
                                                Box(
                                                    Modifier
                                                        .size(18.dp)
                                                        .clip(CircleShape)
                                                        .clickable {
                                                            AppRepo.updateConfig { c -> c.copy(blacklistTags = c.blacklistTags.filter { it != tag }) }
                                                            UiBus.show("已移除 #$tag")
                                                        },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Icon(Icons.Rounded.Close, "移除", tint = Fur.faint, modifier = Modifier.size(11.dp))
                                                }
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                } else {
                                    Text("还没有屏蔽任何标签", color = Fur.faint, fontSize = 10.5.sp)
                                    Spacer(Modifier.height(10.dp))
                                }
                                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    androidx.compose.material3.OutlinedTextField(
                                        value = blacklistInput,
                                        onValueChange = { blacklistInput = it },
                                        modifier = Modifier.weight(1f),
                                        singleLine = true,
                                        placeholder = { Text("输入标签，如 gore / 血腥 / guro", color = Fur.faint, fontSize = 12.sp) },
                                        textStyle = androidx.compose.ui.text.TextStyle(color = Fur.text, fontSize = 13.sp),
                                        shape = RoundedCornerShape(11.dp),
                                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = Fur.accent.copy(alpha = 0.7f),
                                            unfocusedBorderColor = Fur.line,
                                            focusedContainerColor = Color(0x0DFFFFFF),
                                            unfocusedContainerColor = Color(0x0AFFFFFF),
                                            cursorColor = Fur.accent2,
                                        ),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    TextButton(
                                        onClick = { addBlacklist(blacklistInput) },
                                        enabled = blacklistInput.isNotBlank(),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(11.dp))
                                            .background(Fur.accent.copy(alpha = if (blacklistInput.isNotBlank()) 0.9f else 0.3f)),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    ) {
                                        Icon(Icons.Rounded.Add, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(3.dp))
                                        Text("添加", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                if (cfg.blacklistTags.isNotEmpty()) {
                                    TextButton(
                                        onClick = { clearBlacklistConfirm = true },
                                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                                    ) {
                                        Text("清空黑名单", color = Fur.faint, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "me-footer") {
                Column(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "本地收藏与浏览历史保存在本机，卸载 App 会清除",
                        color = Fur.faint,
                        fontSize = 9.5.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    MeGlassChip(
                        label = "打开设置 ›",
                        fontSize = 11.sp,
                        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp),
                        leading = {
                            Icon(Icons.Rounded.Settings, null, tint = Fur.dim, modifier = Modifier.size(14.dp))
                        },
                        onClick = { openSettings() },
                    )
                }
            }
        }
    }
        MeTopFadeBar(
            title = "我的",
            subtitle = "收藏 · 历史 · 黑名单",
            visible = barVisible,
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            MeGlassIconButton(
                icon = Icons.Rounded.Settings,
                contentDescription = "设置",
                onClick = { openSettings() },
            )
        }
    }

    // 长按移除收藏确认
    val target = removeTarget
    if (target != null) {
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("取消收藏") },
            text = { Text("确定将「${target.title ?: "无题作品"}」从收藏中移除吗？") },
            confirmButton = {
                TextButton(onClick = {
                    removeFavorite(target)
                    removeTarget = null
                }) { Text("移除", color = Fur.red) }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) { Text("取消", color = Fur.faint) }
            },
            containerColor = Fur.surface,
            titleContentColor = Fur.text,
            textContentColor = Fur.dim,
        )
    }

    // 清空黑名单确认
    if (clearBlacklistConfirm) {
        AlertDialog(
            onDismissRequest = { clearBlacklistConfirm = false },
            title = { Text("清空黑名单") },
            text = { Text("所有被屏蔽的标签都会被移除，确认吗？") },
            confirmButton = {
                TextButton(onClick = {
                    AppRepo.updateConfig { it.copy(blacklistTags = emptyList()) }
                    clearBlacklistConfirm = false
                    UiBus.show("黑名单已清空")
                }) { Text("清空", color = Fur.red) }
            },
            dismissButton = {
                TextButton(onClick = { clearBlacklistConfirm = false }) { Text("取消", color = Fur.faint) }
            },
            containerColor = Fur.surface,
            titleContentColor = Fur.text,
            textContentColor = Fur.dim,
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 「我的」页头部：头像 / 统计 / 站点账号 / tab / 收藏分段
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun MeHeader(
    cfg: AppConfig,
    favoritesCount: Int,
    historyCount: Int,
    loggedInCount: Int,
    statuses: Map<String, SiteAuthStatus>,
    accountInfos: List<SiteInfo>,
    tab: String,
    favMode: Int,
    onTab: (String) -> Unit,
    onOpenLocalFavorites: () -> Unit,
    onFavMode: (Int) -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        // 顶部栏已改成透明悬浮（MeTopFadeBar），内容从状态栏下开始，这里留出悬浮栏高度
        Spacer(Modifier.height(52.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(contentAlignment = Alignment.BottomEnd) {
                BrandAppIcon(size = 64, corner = 21)
                Box(
                    Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Fur.bg)
                        .padding(3.dp)
                        .clip(CircleShape)
                        .background(Fur.green),
                )
            }
            Spacer(Modifier.width(13.dp))
            Column(Modifier.weight(1f)) {
                Text("本地旅行者", color = Fur.text, fontSize = 20.sp, fontWeight = FontWeight.Black)
                Text(
                    "数据保存在本机 · 无需账号",
                    color = Fur.faint,
                    fontSize = 10.5.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(14.dp))

        // 统计
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MeStat(favoritesCount.toString(), "本地收藏", Fur.pink, Modifier.weight(1f)) { onOpenLocalFavorites() }
            MeStat(historyCount.toString(), "历史", Fur.accent2, Modifier.weight(1f)) { onTab("history") }
            MeStat(cfg.blacklistTags.size.toString(), "屏蔽标签", Fur.red, Modifier.weight(1f)) { onTab("blacklist") }
        }
        Spacer(Modifier.height(12.dp))

        // 站点账号卡片（毛玻璃）
        Column(
            Modifier
                .fillMaxWidth()
                .meGlass(RoundedCornerShape(18.dp), glow = 0.45f)
                .padding(horizontal = 13.dp, vertical = 11.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (loggedInCount > 0) Fur.green else Fur.faint))
                Spacer(Modifier.width(7.dp))
                Text("站点账号", color = Fur.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(6.dp))
                Text("$loggedInCount 个已连接", color = Fur.faint, fontSize = 9.5.sp)
                Spacer(Modifier.weight(1f))
                MeGlassChip(
                    label = "管理 ›",
                    textColor = Fur.accent2,
                    fontSize = 10.5.sp,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    onClick = { onOpenSettings() },
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                accountInfos.forEach { info ->
                    val logged = statuses[info.id]?.loggedIn == true
                    MeGlassChip(
                        label = info.name,
                        selected = logged,
                        accent = Fur.siteColor(info.color),
                        fontSize = 10.sp,
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 6.dp),
                        leading = {
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (logged) Fur.siteColor(info.color) else Fur.faint.copy(alpha = 0.5f)),
                            )
                        },
                        onClick = { onOpenSettings() },
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        // Tab（毛玻璃分段，选中项带流光）
        MeGlassSegment(
                items = ME_TABS.map { (id, label, icon) ->
                    MeSegItem(
                        label = label,
                        icon = icon,
                        badge = when (id) {
                            "favorites" -> favoritesCount
                            "history" -> historyCount
                            else -> cfg.blacklistTags.size
                        },
                    )
                },
                selected = ME_TABS.indexOfFirst { it.first == tab }.coerceAtLeast(0),
                onSelect = { index -> onTab(ME_TABS[index].first) },
            )

        // 收藏 tab 顶部：本地收藏 / 站点收藏 分段
        if (tab == "favorites") {
            Spacer(Modifier.height(10.dp))
            MeFavModeSegment(selected = favMode, onSelect = onFavMode)
        }
        Spacer(Modifier.height(12.dp))
    }
}

// ─────────────────────────────────────────────────────────────────────────────

/**
 * 品牌头像：使用 App 图标（res/drawable-nodpi/app_icon_ui.png），圆角方形 + 1dp 细边 + 淡霓虹光晕。
 * 「我的」页顶部与「设置 → 关于」共用，替换旧的渐变字母 / 黑爪占位。
 */
@Composable
internal fun BrandAppIcon(size: Int = 64, corner: Int = 21, modifier: Modifier = Modifier) {
    Box(modifier.size((size + 10).dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size((size + 8).dp)
                .clip(RoundedCornerShape((corner + 4).dp))
                .background(
                    Brush.linearGradient(
                        listOf(Fur.accent.copy(alpha = 0.22f), Fur.accent2.copy(alpha = 0.10f)),
                    ),
                ),
        )
        Image(
            painter = painterResource(R.drawable.app_icon_ui),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size.dp)
                .clip(RoundedCornerShape(corner.dp))
                .border(1.dp, Fur.lineStrong, RoundedCornerShape(corner.dp)),
        )
    }
}

@Composable
private fun MeStat(value: String, label: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val (interaction, scale) = rememberMePress(0.96f)
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .meGlass(RoundedCornerShape(16.dp), accent = color, glow = 0.55f)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 11.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, color = color, fontSize = 20.sp, fontWeight = FontWeight.Black)
        Text(label, color = Fur.faint, fontSize = 9.5.sp, modifier = Modifier.padding(top = 1.dp))
    }
}

@Composable
private fun FavoriteCard(
    item: Item,
    info: SiteInfo?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    val color = Fur.siteColor(info?.color)
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(stiffness = 700f, dampingRatio = 0.65f))
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .meGlass(RoundedCornerShape(16.dp), accent = color, glow = 0.30f)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongPress,
                onLongClickLabel = "移除收藏",
            ),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f / 1.15f)) {
            SiteImage(item.thumbnail ?: item.preview, Modifier.fillMaxSize(), placeholder = Color(0xFF161226))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000)))),
            )
            Row(
                Modifier.fillMaxWidth().padding(7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                CardSiteBadge(info ?: AppRepo.siteInfo(item.site))
                if (item.kind == "story") {
                    Text(
                        "小说",
                        color = Color.White,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Fur.accent.copy(alpha = 0.9f))
                            .padding(horizontal = 7.dp, vertical = 2.5.dp),
                    )
                } else if (item.kind == "video") {
                    Text(
                        "▶",
                        color = Color.White,
                        fontSize = 9.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xAA000000))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                "♥",
                color = Fur.pink,
                fontSize = 13.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(7.dp),
            )
        }
        Column(Modifier.padding(horizontal = 9.dp, vertical = 7.dp)) {
            Text(
                item.title?.takeIf { it.isNotBlank() } ?: "无题作品",
                color = Fur.text,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                item.author?.name ?: info?.name ?: "",
                color = Fur.faint,
                fontSize = 9.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HistoryRow(item: Item, info: SiteInfo?, onClick: () -> Unit) {
    val color = Fur.siteColor(info?.color)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 7.dp)
            .meGlass(RoundedCornerShape(14.dp), accent = color, glow = 0.30f)
            .clickable(onClick = onClick)
            .padding(9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(54.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(Color(0xFF161226)),
        ) {
            SiteImage(item.thumbnail ?: item.preview, Modifier.fillMaxSize(), placeholder = Color(0xFF161226))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title?.takeIf { it.isNotBlank() } ?: "无题作品",
                color = Fur.text,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 与其它列表统一：毛玻璃深色底 + 站点彩点 + 白字站点徽章
                CardSiteBadge(info ?: AppRepo.siteInfo(item.site))
                if (!item.author?.name.isNullOrBlank()) {
                    Spacer(Modifier.width(7.dp))
                    Text(
                        item.author?.name ?: "",
                        color = Fur.faint,
                        fontSize = 9.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = Fur.faint, modifier = Modifier.size(16.dp))
    }
}
