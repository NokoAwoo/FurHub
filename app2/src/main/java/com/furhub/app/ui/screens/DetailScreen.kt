// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.data.CachedPostDetail
import com.furhub.app.data.LinkMapper
import com.furhub.app.data.NavContext
import com.furhub.app.data.ScreenCache
import com.furhub.app.data.SiteImage
import com.furhub.app.ui.AppNav
import com.furhub.app.ui.FloatingNavPill
import com.furhub.app.ui.PostCardSeed
import com.furhub.app.ui.Route
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.components.DescriptionHtml
import com.furhub.app.ui.components.PillSelector
import com.furhub.app.ui.components.SeriesBar
import com.furhub.app.ui.components.ShimmerBox
import com.furhub.app.ui.components.SitePill
import com.furhub.app.ui.components.ratingColor
import com.furhub.app.ui.components.ratingLabel
import com.furhub.app.ui.rememberFloatingNavPillState
import com.furhub.app.ui.sharedFeedCover
import com.furhub.app.ui.rememberSavedListState
import com.furhub.app.ui.theme.Fur
import com.furhub.core.ActionState
import com.furhub.core.AppConfig
import com.furhub.core.ImageRef
import com.furhub.core.Item
import com.furhub.core.PostDetail
import com.furhub.core.SiteInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 详情页「上下翻」的目标：当前展示的作品 + 它在 NavContext 列表里的下标（-1=无上下文）。
 */
private data class DetailNavTarget(val site: String, val id: String, val index: Int)

/**
 * 作品详情页（原生 Compose）。
 *
 * 「缩略图↔大图」转场（用户反馈重设计版）：
 * - 封面图走 Compose 1.7 `SharedTransitionLayout` 共享元素（key = feed-cover:<site>:<id>，
 *   见 [com.furhub.app.ui.sharedFeedCover]）：进入详情时**只做图片位置的平滑迁移 + 内容淡入**，
 *   不再整屏缩放/抖动；详情内容 fadeIn + 轻微上移（200ms）；
 * - 退出时图片 sharedElement 自动回落到底层列表卡片（卡片已滚出视野则无匹配元素，
 *   自然退化为 MainActivity 路由转场的整页淡出 + 缩到 0.96，干净利落）；
 * - 【上下翻】NavContext 有列表上下文时显示悬浮胶囊，AnimatedContent 上下滑动切换相邻作品（不 push 路由）。
 * 从简介链接等非列表入口进来时无匹配元素：只播放普通路由淡入，行为与之前一致。
 */
@Composable
fun DetailScreen(nav: AppNav, site: String, id: String) {
    var target by remember(site, id) {
        mutableStateOf(DetailNavTarget(site, id, NavContext.currentIndex(site, id)))
    }
    // 胶囊位置状态放包装层：翻页重建详情内容时不重置位置
    val pillState = rememberFloatingNavPillState()

    fun goToAdjacent(delta: Int) {
        val from = target
        val next = NavContext.neighborItem(from.site, from.id, delta) ?: return
        runCatching { AppRepo.addHistory(next) }
        // 翻到新作品后同步 NavContext 当前 index（currentIndex 会更新 lastIndex）
        target = DetailNavTarget(next.site, next.id, NavContext.currentIndex(next.site, next.id))
    }

    // 当前作品一出场就预取相邻作品详情（最多 3 个）：用户点胶囊时首帧即有数据，过渡不闪骨架
    LaunchedEffect(target.site, target.id) {
        PostDetailPreloader.prefetchAround(target.site, target.id)
    }

    Box(Modifier.fillMaxSize().background(Fur.bg)) {
        AnimatedContent(
            targetState = target,
            transitionSpec = {
                // 下一个作品：新页从下方滑入；上一个：从上方滑入（带淡入+轻微缩放）
                val forward = targetState.index > initialState.index
                (
                    slideInVertically(tween(300)) { h -> if (forward) h else -h } +
                        fadeIn(tween(240)) +
                        scaleIn(tween(320), initialScale = 0.94f)
                    ).togetherWith(
                    slideOutVertically(tween(280)) { h -> if (forward) -h / 3 else h / 3 } +
                        fadeOut(tween(200)) +
                        scaleOut(tween(300), targetScale = 1.02f),
                )
            },
            label = "detailNav",
        ) { t ->
            val idx = t.index
            val hasContext = idx >= 0 && NavContext.size > 1
            val pill: (@Composable () -> Unit)? = if (hasContext) {
                {
                    FloatingNavPill(
                        canPrev = idx > 0,
                        canNext = idx < NavContext.size - 1,
                        onPrev = { goToAdjacent(-1) },
                        onNext = { goToAdjacent(1) },
                        modifier = Modifier.fillMaxSize(),
                        label = "${idx + 1}/${NavContext.size}",
                        state = pillState,
                    )
                }
            } else {
                null
            }
            DetailScreenContent(
                nav = nav,
                site = t.site,
                id = t.id,
                navPill = pill,
            )
        }
    }
}

/**
 * 详情页内容（多图 Pager / 全屏查看器入口 / 视频播放 / 简介 HTML + 系列链 + AI 翻译 / 站内互动 / 评论 / 来源）。
 * 由 [DetailScreen] 按当前作品实例化；上下翻页时整块内容随 AnimatedContent 重建（数据来自缓存/预取）。
 * 进入/退出的内容位移+缩放+透明度统一由 MainActivity 的镜像路由转场驱动（与退出严格反放），
 * 图片位置由 sharedElement 负责，这里不再叠加第二套内容动画。
 */
@Composable
private fun DetailScreenContent(
    nav: AppNav,
    site: String,
    id: String,
    navPill: (@Composable () -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by AppRepo.config.collectAsState()
    val siteInfo = remember(site) { AppRepo.siteInfo(site) }

    // 页面缓存：命中时首帧就有详情（含评论/简介/互动状态），不闪骨架、不发网络请求；
    // 从列表返回详情时数据 + 滚动位置（rememberSavedListState）+ 大图页一起恢复。
    val cacheKey = remember(site, id) { ScreenCache.detailKey(site, id) }
    val cachedDetail = remember(cacheKey) { ScreenCache.get<CachedPostDetail>(cacheKey) }
    // 【首帧共享元素】列表 FeedCard 点卡片时记录了 item（PostCardSeed），列表上下文里也能拿到：
    // 首帧先用它合成一个最小 PostDetail（缩略图/预览当大图），让 hero 图片节点带
    // Modifier.sharedFeedCover 立即进入组合 —— SharedTransitionLayout 第一帧就能匹配到列表封面，
    // 首次打开也有缩略图→大图共享元素动画。真实详情到达后只替换数据，hero 仍是同一个 composable/同一 key。
    val seedItem = remember(site, id) {
        PostCardSeed.take(site, id) ?: NavContext.itemAt(NavContext.currentIndex(site, id))
    }
    val seedDetail = remember(seedItem) { seedItem?.let { postSeedDetail(it) } }
    var detail by remember(cacheKey) { mutableStateOf(cachedDetail?.detail ?: seedDetail) }
    var loading by remember(cacheKey) { mutableStateOf(cachedDetail == null) }
    // 真实详情是否已就绪（缓存命中或网络返回）：占位期间不写缓存、不出评论区/保存按钮，避免假数据
    var detailLoaded by remember(cacheKey) { mutableStateOf(cachedDetail != null) }
    var error by remember(cacheKey) { mutableStateOf<String?>(null) }
    var actionState by remember(cacheKey) { mutableStateOf(cachedDetail?.actionState) }
    var faved by remember(cacheKey) { mutableStateOf(cachedDetail?.faved ?: false) }
    var busy by remember(site, id) { mutableStateOf(false) }
    // 点赞按钮的本地覆盖态：初始由 actionState.faved/likeCount 映射，点击后乐观更新、失败回滚
    var likedOverride by remember(site, id) { mutableStateOf<Boolean?>(null) }
    var likeCountOverride by remember(site, id) { mutableStateOf<Int?>(null) }
    var saveState by remember(site, id) { mutableStateOf(PostSaveState.IDLE) }
    var reloadTick by remember(site, id) { mutableIntStateOf(0) }
    var viewerPage by remember(site, id) { mutableStateOf<Int?>(null) }
    var videoFullscreen by remember(site, id) { mutableStateOf(false) }
    var videoStartPos by remember(site, id) { mutableIntStateOf(0) }
    // 标签多选搜索弹层：点详情页标签 → 加入已选（跨作品记忆）并打开；点「搜索」才跳搜索页
    var tagSearchOpen by remember(site, id) { mutableStateOf(false) }

    // 多图 pager 状态提到页面级：保存原图时能存「当前正在看的那一张」，而不是永远第一张；
    // 初始页用缓存里离开前停留的大图页。
    val mediaImages = remember(detail) { detail?.let { detailMediaRefs(it) } ?: emptyList() }
    val pager = rememberPagerState(
        initialPage = cachedDetail?.pagerPage?.coerceIn(0, mediaImages.lastIndex.coerceAtLeast(0)) ?: 0,
        pageCount = { if (mediaImages.isEmpty()) 1 else mediaImages.size },
    )
    LaunchedEffect(mediaImages.size) {
        // 重新加载后图片可能变少，把 pager 拉回合法页，避免越界
        if (mediaImages.isNotEmpty() && pager.currentPage > mediaImages.lastIndex) {
            pager.scrollToPage(mediaImages.lastIndex)
        }
    }

    /** 写回详情页缓存：详情 + 互动状态 + 本地收藏 + 当前大图页（只写真实数据，绝不写首帧占位）。 */
    fun writeDetailCache(st: ActionState? = actionState, fav: Boolean = faved) {
        if (!detailLoaded) return
        val d = detail ?: return
        ScreenCache.put(cacheKey, CachedPostDetail(d, st, fav, pager.currentPage))
    }

    LaunchedEffect(cacheKey, reloadTick) {
        // 命中缓存且不是重试/刷新：直接展示缓存数据，不请求网络
        if (reloadTick == 0 && cachedDetail != null) return@LaunchedEffect
        loading = true
        error = null
        saveState = PostSaveState.IDLE
        try {
            val loaded = AppRepo.post(site, id)
            detail = loaded
            detailLoaded = true
            faved = runCatching { AppRepo.isFavorite(loaded.item) }.getOrDefault(false)
            runCatching { AppRepo.addHistory(loaded.item) }
            loading = false
            writeDetailCache(fav = faved)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message?.take(300) ?: "加载失败，请重试"
            loading = false
        }
    }
    LaunchedEffect(cacheKey, reloadTick) {
        likedOverride = null
        likeCountOverride = null
        // 缓存已带回互动状态时不再重复请求（返回详情页 0 网络请求）；
        // 预取条目只带详情、actionState 为 null，这里静默补拉，点赞/收藏状态随后到位。
        if (reloadTick == 0 && cachedDetail?.actionState != null) return@LaunchedEffect
        actionState = AppRepo.actionState(site, id)
        writeDetailCache()
    }
    // 大图翻页后把当前页写回缓存：返回详情页还停在离开前的那一张
    LaunchedEffect(pager.currentPage) {
        if (detail != null) writeDetailCache()
    }

    val loggedIn = remember(cfg.auth, site) {
        cfg.auth[site]?.let {
            !it.cookie.isNullOrBlank() || !it.apiKey.isNullOrBlank() || !it.extra["sid"].isNullOrBlank()
        } == true
    }

    fun doReload() {
        reloadTick += 1
    }

    /** 点赞选中态：本地乐观覆盖优先；Pixiv 把 like 状态映射在 actionState.faved 上。 */
    fun isLikedNow(): Boolean = likedOverride ?: (actionState?.faved == true)

    /** 点赞数：本地覆盖优先；Pixiv 的 score 字段实际也是点赞数，作兜底。 */
    fun likeCountNow(): Int? {
        val st = actionState ?: return null
        if (!st.canLike) return null
        return likeCountOverride ?: st.likeCount ?: st.score
    }

    /** 把本地收藏列表同步成指定状态（站内收藏成功后调用，避免本地/站点不一致）。 */
    fun syncLocalFavorite(item: Item, want: Boolean): Boolean = runCatching {
        if (AppRepo.isFavorite(item) == want) want else AppRepo.toggleFavorite(item)
    }.getOrDefault(want)

    fun originalUrl(): String? = postOriginalUrl(detail?.item) ?: postSiteUrl(site, id)

    fun doOpenOriginal() {
        postOpenExternal(ctx, originalUrl())
    }

    fun doShare() {
        postShare(ctx, detail?.item?.title, originalUrl())
    }

    /** 当前作品可保存的媒体目标（有看过的那一页就存那一页）；null 时保存按钮整颗不显示。 */
    fun downloadTarget(): String? {
        val d = detail ?: return null
        val list = if (mediaImages.isEmpty()) detailMediaRefs(d) else mediaImages
        val page = pager.currentPage.coerceIn(0, (list.lastIndex).coerceAtLeast(0))
        return list.getOrNull(page)?.full ?: d.item.preview ?: d.item.thumbnail
    }

    fun doDownload() {
        val d = detail ?: return
        if (saveState == PostSaveState.SAVING) return
        val target = downloadTarget()
        if (target.isNullOrBlank()) {
            UiBus.show("该作品没有可保存的媒体文件")
            return
        }
        saveState = PostSaveState.SAVING
        scope.launch {
            val message = runCatching {
                PostMedia.saveToGallery(ctx.applicationContext, target, d.item.title ?: "${site}_$id")
            }.getOrElse { "保存失败：${it.message ?: "请检查网络后重试"}" }
            UiBus.show(message)
            saveState = if (message.startsWith("已保存")) PostSaveState.DONE else PostSaveState.FAILED
            delay(1500)
            if (saveState == PostSaveState.DONE || saveState == PostSaveState.FAILED) {
                saveState = PostSaveState.IDLE
            }
        }
    }

    /**
     * 收藏：所有站点都写本地收藏列表（「我的」页可见）；
     * 站点支持 canFav 时（Pixiv / FA 等）先走站点 fav_add / fav_remove，
     * 成功后再把本地列表同步成同一状态；失败只 toast、不改本地（避免假收藏）。
     */
    fun doToggleFav() {
        val d = detail ?: return
        if (busy) return
        busy = true
        scope.launch {
            try {
                val want = !faved
                if (actionState?.canFav == true) {
                    // Pixiv 可能同时支持收藏与点赞：收藏接口返回的 faved 不能把点赞态带偏，
                    // 因此先记住当前点赞态，收藏成功后再钉回去。
                    val likeBefore = if (actionState?.canLike == true) isLikedNow() else null
                    try {
                        val next = AppRepo.interact(site, id, if (want) "fav_add" else "fav_remove")
                        if (next != null) actionState = next
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        UiBus.show(e.message?.take(160) ?: "站内收藏失败，请稍后重试")
                        return@launch
                    }
                    if (likeBefore != null) likedOverride = likeBefore
                    val localNow = syncLocalFavorite(d.item, want)
                    faved = localNow
                    writeDetailCache(fav = localNow)
                    UiBus.show(if (localNow) "已收藏" else "已取消收藏")
                } else {
                    val localNow = runCatching { AppRepo.toggleFavorite(d.item) }.getOrDefault(!faved)
                    faved = localNow
                    writeDetailCache(fav = localNow)
                    UiBus.show(if (localNow) "已加入本地收藏" else "已取消本地收藏")
                }
            } finally {
                busy = false
            }
        }
    }

    fun doVote(up: Boolean) {
        if (busy) return
        val st = actionState ?: return
        if (!st.canVote && !st.canVoteDown) return
        busy = true
        scope.launch {
            try {
                val action = when {
                    up && st.vote == 1 -> "unvote"
                    !up && st.vote == -1 -> "unvote"
                    up -> "vote_up"
                    else -> "vote_down"
                }
                val next = AppRepo.interact(site, id, action)
                if (next != null) actionState = next
                writeDetailCache()
                UiBus.show(
                    when (action) {
                        "unvote" -> "已取消投票"
                        "vote_up" -> "已赞"
                        else -> "已踩"
                    },
                )
            } catch (e: Exception) {
                UiBus.show(e.message?.take(160) ?: "投票失败")
            } finally {
                busy = false
            }
        }
    }

    /**
     * canLike 站点（Pixiv / SoFurry）的赞 / 取消赞：
     * 初始状态取 actionState.faved（Pixiv 把 like 映射在 faved 上），计数取 likeCount；
     * 点击先乐观更新高亮 + 计数，接口失败回滚并中文 toast。
     */
    fun doLike() {
        if (busy) return
        val st = actionState ?: return
        if (!st.canLike) return
        val target = !isLikedNow()
        val prevLiked = likedOverride
        val prevCount = likeCountOverride
        val oldCount = likeCountNow()
        busy = true
        likedOverride = target
        likeCountOverride = oldCount?.let { (it + if (target) 1 else -1).coerceAtLeast(0) }
        scope.launch {
            try {
                val next = AppRepo.interact(site, id, if (target) "like" else "unlike")
                if (next != null) {
                    actionState = next
                    if (next.faved != null) likedOverride = next.faved
                    if (next.likeCount != null) likeCountOverride = next.likeCount
                }
                writeDetailCache()
                UiBus.show(if (target) "已点赞" else "已取消点赞")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // 失败回滚到点击前的状态，避免本地高亮与站点不一致
                likedOverride = prevLiked
                likeCountOverride = prevCount
                UiBus.show(e.message?.take(160) ?: "点赞失败，请稍后重试")
            } finally {
                busy = false
            }
        }
    }

    fun doLogin() {
        when (site) {
            "furaffinity" -> UiBus.openWebLogin("furaffinity", "https://www.furaffinity.net/", "网页登录")
            "pixiv" -> UiBus.openWebLogin("pixiv", "https://www.pixiv.net/", "网页登录")
            "sofurry" -> UiBus.openWebLogin("sofurry", "https://www.sofurry.com/", "网页登录")
            else -> nav.push(Route.Settings)
        }
    }

    fun doOpenLink(raw: String) {
        val absolute = postAbsoluteUrl(raw, site, detail?.item?.url)
        val route = absolute?.let { LinkMapper.mapUrl(it) }
        if (route != null) nav.push(route) else postOpenExternal(ctx, absolute ?: raw)
    }

    val d = detail
    Box(Modifier.fillMaxSize().background(Fur.bg)) {
        when {
            d == null && loading -> DetailLoadingState()
            d == null -> DetailErrorState(
                message = error ?: "加载失败",
                onRetry = { doReload() },
                onBack = { nav.pop() },
            )
            // 首帧占位（seed 缩略图）加载失败：整页错误态；重试时回到占位继续加载
            error != null && !loading && !detailLoaded -> DetailErrorState(
                message = error ?: "加载失败",
                onRetry = { doReload() },
                onBack = { nav.pop() },
            )
            else -> {
                val videoMedia = if (d.item.kind == "video") {
                    remember(d) { detailVideoMedia(d) }
                } else {
                    null
                }
                val normalizedHtml = remember(d) { postNormalizeHtml(d.descriptionHtml, d.item.site, d.item.url) }
                val seriesNav = remember(normalizedHtml) { LinkMapper.extractSeries(normalizedHtml) }
                val descriptionText = remember(d) { postPlainText(d) }
                val siteColor = Fur.siteColor(siteInfo?.color)
                val comments = d.comments
                // 楼中楼：parentId 建树 → 前序平铺（回复紧跟父评论），LazyColumn 内不再嵌套 Lazy
                val commentTree = remember(comments) { postCommentTree(comments) }
                // 小说阅读器入口：适配器已返回小说正文，或「站点声明 NOVEL 能力 + 条目是 story」。
                // 不再只按 kind 判断：避免非小说站点把 story 条目送进读不出正文的阅读器。
                val capsNovel = siteInfo?.caps?.contains("NOVEL") == true
                val storyTarget = if (d.novel != null || (d.item.kind == "story" && capsNovel)) {
                    { nav.push(Route.Reader(site, id)) }
                } else {
                    null
                }
                // 站点能力：没有的数据整颗按钮不展示（不是点了才提示）
                val canDownload = detailLoaded && mediaImages.isNotEmpty()
                val canShare = remember(d) { !(postOriginalUrl(d.item) ?: postSiteUrl(site, id)).isNullOrBlank() }
                val canOpenOriginal = canShare
                val canVideoFullscreen = d.item.kind == "video" && videoMedia != null
                val likedState = isLikedNow()
                val likeCountState = likeCountNow()
                val likeCountForStats = if (actionState?.canLike == true) likeCountState else null
                val stats = remember(d.item, actionState, comments.size, likeCountForStats) {
                    postStatsOf(d.item, actionState, comments.size, likeCountForStats)
                }

                // 详情页滚动位置记忆：从画师页/系列链进来又返回时，恢复上次浏览位置。
                val detailScrollKey = remember(site, id) { "detail:$site:$id" }
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = rememberSavedListState(detailScrollKey),
                    contentPadding = PaddingValues(bottom = 26.dp),
                ) {
                    item(key = "media") {
                        // hero 节点从第一帧就在（占位时用列表缩略图），这里只在上面叠一层淡 shimmer，
                        // 不替换/不移除 hero 节点 → 共享元素节点全程不重建，动画不中断。
                        Box {
                            DetailMediaHero(
                                detail = d,
                                siteInfo = siteInfo,
                                images = mediaImages,
                                pagerState = pager,
                                videoMedia = videoMedia,
                                videoPaused = videoFullscreen,
                                onOpenViewer = { page -> viewerPage = page },
                                onVideoFullscreen = { pos ->
                                    videoStartPos = pos
                                    videoFullscreen = true
                                },
                                onOpenOriginal = { doOpenOriginal() },
                                onOpenReader = storyTarget,
                                // 列表封面 ↔ 详情大图（第 1 张）共享元素
                                coverSharedModifier = Modifier.sharedFeedCover(d.item.site, d.item.id),
                            )
                            if (!detailLoaded) {
                                // 占位阶段：hero 上叠 16% 透明 shimmer 表示加载中（可点击穿透，不挡图片节点）
                                ShimmerBox(Modifier.matchParentSize().alpha(0.16f), corner = 0)
                                Text(
                                    "预览加载中…",
                                    color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 9.5.sp,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(start = 14.dp, bottom = 10.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(Color(0x66000000))
                                        .padding(horizontal = 9.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                    if (seriesNav != null) {
                        item(key = "series") {
                            Box(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                                SeriesBar(
                                    first = seriesNav.first,
                                    prev = seriesNav.prev,
                                    next = seriesNav.next,
                                    last = seriesNav.last,
                                    index = seriesNav.index,
                                    total = seriesNav.total,
                                    onOpen = { url -> doOpenLink(url) },
                                )
                            }
                        }
                    }
                    item(key = "title") { DetailTitleBlock(d, siteInfo) }
                    if (!d.item.author?.name.isNullOrBlank()) {
                        item(key = "author") {
                            Box(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                                PostAuthorCard(d.item.author, siteInfo) {
                                    val name = detailArtistRouteName(d)
                                    if (name != null) nav.push(Route.Artist(site, name))
                                }
                            }
                        }
                    }
                    item(key = "actions") {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            // 本地收藏所有站点都可用，始终展示
                            PostFavChip(
                                faved = faved,
                                enabled = !busy,
                                onClick = { doToggleFav() },
                                modifier = Modifier.weight(1f),
                            )
                            // 赞 / 踩 / 点赞：站点声明哪种能力就展示哪种（e621 赞踩、Pixiv/SoFurry 点赞）
                            val st = actionState
                            if (st != null) {
                                val vote = st.vote ?: 0
                                if (st.canVote) {
                                    PostVoteChip(
                                        up = true,
                                        active = vote == 1,
                                        enabled = !busy,
                                        onClick = { doVote(true) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                if (st.canVoteDown) {
                                    PostVoteChip(
                                        up = false,
                                        active = vote == -1,
                                        enabled = !busy,
                                        onClick = { doVote(false) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                // Pixiv 等：canLike 时固定展示「点赞/已赞」（♡/♥），与收藏相互独立
                                if (st.canLike) {
                                    PostLikeChip(
                                        liked = likedState,
                                        likeCount = likeCountState,
                                        enabled = !busy,
                                        onClick = { doLike() },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            if (canShare) {
                                PostShareChip(
                                    onClick = { doShare() },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (canDownload) {
                                PostSaveChip(
                                    state = saveState,
                                    onClick = { doDownload() },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    if (!loggedIn && (actionState?.canFav == true || actionState?.canVote == true || actionState?.canLike == true)) {
                        item(key = "login-hint") {
                            Box(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                                PostLoginHint(siteInfo?.name ?: site) { doLogin() }
                            }
                        }
                    }
                    // 只渲染本站实际有值的指标；没有数据的站点整块隐藏
                    if (stats.isNotEmpty()) {
                        item(key = "stats") {
                            Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                                PostStatsGrid(stats)
                            }
                        }
                    }
                    item(key = "tags") {
                        PostTagsCard(
                            tags = d.item.tags,
                            onTag = { tag ->
                                // 不再直接跳搜索页：加入「标签搜索」已选列表并弹出多选卡片，
                                // 用户可关掉卡片继续看别的作品，最后在卡片里点「搜索」统一搜索。
                                PostTagSearchMemory.tags = postTagAdd(PostTagSearchMemory.tags, tag)
                                tagSearchOpen = true
                            },
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                    item(key = "description") {
                        DetailDescriptionSection(
                            detail = d,
                            normalizedHtml = normalizedHtml,
                            plainText = descriptionText,
                            cfg = cfg,
                            onOpenLink = { url -> doOpenLink(url) },
                            onOpenSettings = { nav.push(Route.Settings) },
                            onOpenReader = storyTarget,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                    // 评论区等真实详情就绪后再出，避免首帧占位用空数据闪出「还没有评论」
                    if (detailLoaded) {
                    item(key = "comments-title") {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "评论${if (comments.isNotEmpty()) " · ${comments.size}" else ""}",
                                color = Fur.text,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.weight(1f))
                            val total = d.item.commentCount
                            if (total != null) {
                                Text("共 ${statTextOrDash(total)} 条", color = Fur.faint, fontSize = 10.5.sp)
                            }
                        }
                    }
                    if (comments.isEmpty()) {
                        item(key = "comments-empty") {
                            Box(
                                Modifier
                                    .padding(horizontal = 14.dp, vertical = 4.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Fur.surface)
                                    .border(1.dp, Fur.line, RoundedCornerShape(14.dp))
                                    .padding(16.dp),
                            ) {
                                Text(
                                    if (d.item.commentCount != null && d.item.commentCount!! > 0) "评论暂时无法加载，可到原站查看"
                                    else "还没有评论，去原站抢个沙发吧",
                                    color = Fur.faint,
                                    fontSize = 11.5.sp,
                                )
                            }
                        }
                    } else {
                        itemsIndexed(
                            commentTree,
                            key = { index, node -> "comment-${node.comment.id}-$index" },
                        ) { _, node ->
                            PostCommentRow(node, siteColor)
                        }
                    }
                    }
                    item(key = "sources") {
                        PostSourcesCard(
                            sources = d.sources,
                            onOpen = { url -> doOpenLink(url) },
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                    item(key = "bottom-actions") {
                        Column(
                            Modifier
                                .navigationBarsPadding()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            if (d.item.createdAt != null) {
                                Text(
                                    "发布于 ${postTimeText(d.item.createdAt) ?: ""}",
                                    color = Fur.faint,
                                    fontSize = 10.5.sp,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }
                            PostBottomMediaRow(
                                state = saveState,
                                canDownload = canDownload,
                                canShare = canShare,
                                canOpenOriginal = canOpenOriginal,
                                onDownload = { doDownload() },
                                onShare = { doShare() },
                                onOpenOriginal = { doOpenOriginal() },
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "FurHub Native · ${siteInfo?.name ?: site}",
                                color = Fur.faint.copy(alpha = 0.6f),
                                fontSize = 9.5.sp,
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                DetailTopOverlayBar(
                    siteInfo = siteInfo,
                    canFullscreen = canVideoFullscreen,
                    canDownload = canDownload,
                    canShare = canShare,
                    saveState = saveState,
                    onBack = { nav.pop() },
                    onVideoFullscreen = {
                        videoStartPos = 0
                        videoFullscreen = true
                    },
                    onDownload = { doDownload() },
                    onShare = { doShare() },
                )

                // 标签多选搜索卡片（半屏 ModalBottomSheet，可下滑关闭继续浏览详情页）
                if (tagSearchOpen) {
                    PostTagSearchSheet(
                        tags = PostTagSearchMemory.tags,
                        onTagsChange = { PostTagSearchMemory.tags = it },
                        onDismiss = { tagSearchOpen = false },
                        onSearch = { picked ->
                            tagSearchOpen = false
                            val query = postTagQuery(picked)
                            if (query.isNotEmpty()) {
                                // 已选标签 → 搜索页查询串，并立即执行聚合搜索
                                nav.openSearch(query, runNow = true)
                            }
                        },
                    )
                }
            }
        }

        // 上下翻悬浮胶囊：画在详情内容之上、全屏查看器/视频浮层之下（浮层会盖住它）
        navPill?.invoke()

        if (detail == null) {
            PostGlassIcon(
                icon = Icons.Rounded.ArrowBack,
                label = "返回",
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                onClick = { nav.pop() },
            )
        }

        val loaded = detail
        // 查看器最后停留页：退出动画期间 viewerPage 已置 null，仍用最后页把内容渲染到动画结束
        var viewerLastPage by remember(site, id) { mutableIntStateOf(0) }
        LaunchedEffect(viewerPage) { viewerPage?.let { viewerLastPage = it } }
        val viewerImages = remember(loaded) { loaded?.let { detailMediaRefs(it) } ?: emptyList() }
        AnimatedVisibility(
            visible = loaded != null && viewerPage != null && viewerImages.isNotEmpty(),
            // 打开：图片从详情大图位置淡入放大（scale 0.92→1 + fade 220ms）；关闭反向淡出回缩
            enter = fadeIn(tween(200)) +
                scaleIn(tween(220, easing = FastOutSlowInEasing), initialScale = 0.92f),
            exit = fadeOut(tween(200)) +
                scaleOut(tween(220, easing = FastOutSlowInEasing), targetScale = 0.94f),
        ) {
            ViewerScreen(
                images = viewerImages,
                startPage = viewerLastPage.coerceIn(0, viewerImages.lastIndex.coerceAtLeast(0)),
                site = site,
                title = loaded?.item?.title,
                onClose = { viewerPage = null },
            )
        }
        LaunchedEffect(loaded, viewerPage, viewerImages.size) {
            if (loaded != null && viewerPage != null && viewerImages.isEmpty()) viewerPage = null
        }
        if (loaded != null && videoFullscreen) {
            val media = remember(loaded) { detailVideoMedia(loaded) }
            if (media != null) {
                VideoPlayerFullscreen(
                    media = media,
                    startPositionMs = videoStartPos,
                    onClose = { pos ->
                        videoStartPos = pos
                        videoFullscreen = false
                    },
                )
            } else {
                LaunchedEffect(Unit) { videoFullscreen = false }
            }
        }
    }
}

// ----------------------------------------------------------------------------
//  顶部浮层工具栏
// ----------------------------------------------------------------------------

/**
 * 顶部浮层工具栏：保留 statusBarsPadding（贴边沉浸），按钮按站点能力/媒体数据显隐，
 * 保存/分享用动效图标（下载进度环、成功对勾）。
 */
@Composable
private fun DetailTopOverlayBar(
    siteInfo: SiteInfo?,
    canFullscreen: Boolean,
    canDownload: Boolean,
    canShare: Boolean,
    saveState: PostSaveState,
    onBack: () -> Unit,
    onVideoFullscreen: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            // 更透明的顶部渐变：内容可透到状态栏下，按钮本身的毛玻璃保证可读
            .background(Brush.verticalGradient(listOf(Color(0x9907060D), Color(0x0007060D))))
            .statusBarsPadding()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PostGlassIcon(Icons.Rounded.ArrowBack, "返回", onClick = onBack)
        Spacer(Modifier.width(8.dp))
        if (siteInfo != null) SitePill(siteInfo)
        Spacer(Modifier.weight(1f))
        if (canFullscreen) {
            PostGlassIcon(Icons.Rounded.Fullscreen, "全屏播放", onClick = onVideoFullscreen)
        }
        if (canDownload) PostGlassSaveAction(state = saveState, onClick = onDownload)
        if (canShare) PostGlassShareAction(onClick = onShare)
    }
}

// ----------------------------------------------------------------------------
//  标题 / 元数据
// ----------------------------------------------------------------------------

@Composable
private fun DetailTitleBlock(detail: PostDetail, siteInfo: SiteInfo?) {
    val item = detail.item
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
        Text(
            item.title?.takeIf { it.isNotBlank() } ?: "${siteInfo?.name ?: item.site} · ${item.id}",
            color = Fur.text,
            fontSize = 21.sp,
            fontWeight = FontWeight.ExtraBold,
            lineHeight = 28.sp,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            SitePill(siteInfo)
            val label = ratingLabel(item.rating)
            if (label.isNotEmpty()) {
                Text(
                    label,
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(ratingColor(item.rating).copy(alpha = 0.85f))
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
            if (item.pageCount > 1) {
                Text(
                    "${item.pageCount}P",
                    color = Fur.accent2,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x1A33E1FF))
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                )
            }
            postTimeText(item.createdAt)?.let {
                Text(it, color = Fur.faint, fontSize = 10.5.sp, maxLines = 1)
            }
        }
    }
}

// ----------------------------------------------------------------------------
//  媒体区（多图 Pager / 视频 / 占位）
// ----------------------------------------------------------------------------

@Composable
private fun DetailMediaHero(
    detail: PostDetail,
    siteInfo: SiteInfo?,
    images: List<ImageRef>,
    pagerState: androidx.compose.foundation.pager.PagerState,
    videoMedia: VideoMedia?,
    videoPaused: Boolean,
    onOpenViewer: (Int) -> Unit,
    onVideoFullscreen: (Int) -> Unit,
    onOpenOriginal: () -> Unit,
    /** 文字作品（story）的「开始阅读」入口：支持 NOVEL 的站点才有，null 表示不显示。 */
    onOpenReader: (() -> Unit)? = null,
    coverSharedModifier: Modifier = Modifier,
) {
    val isVideo = detail.item.kind == "video"
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val siteColor = Fur.siteColor(siteInfo?.color)
    // 媒体区顶部安全区 = 状态栏高度 + 顶部浮层工具栏高度（52dp）。
    // hero 内容（图片/视频/角标/查看大图按钮）从状态栏与浮动按钮下方开始，
    // 不再顶到状态栏、也不会被顶部按钮压住；顶部保留深色沉浸底色，整体仍是 edge-to-edge。
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 52.dp
    BoxWithConstraints(Modifier.fillMaxWidth().background(Color(0xFF0A0812))) {
        val width = maxWidth
        // 扣掉顶部安全区后再算媒体高度，避免整页 hero 过高
        val availableH = (screenHeight - topInset).coerceAtLeast(300.dp)
        val heroHeight: Dp = if (isVideo) {
            // 先 coerceAtMost 再 coerceAtLeast：窗口很矮时也不会抛 IllegalArgumentException
            val cap = (availableH * 0.66f).coerceAtLeast(190.dp)
            (width / (videoMedia?.aspectRatio ?: 1.78f)).coerceAtMost(cap).coerceAtLeast(190.dp)
        } else {
            val ref = images.firstOrNull()
            val w = ref?.width ?: detail.item.width
            val h = ref?.height ?: detail.item.height
            val ar = if (w != null && h != null && w > 0 && h > 0) {
                (w.toFloat() / h).coerceIn(0.62f, 2.2f)
            } else {
                1.15f
            }
            val cap = (availableH * 0.74f).coerceAtLeast(220.dp)
            (width / ar).coerceAtMost(cap).coerceAtLeast(220.dp)
        }
        // 状态栏 + 顶栏区域：深色沉浸底色（图片不会透到状态栏后面）
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(topInset)
                .background(Brush.verticalGradient(listOf(Color(0xFF171225), Color(0xFF0A0812)))),
        )
        // hero 内容区：整体从 topInset 下方开始（总高 = topInset + heroHeight）
        Box(Modifier.fillMaxWidth().height(topInset + heroHeight).padding(top = topInset)) {
            when {
                isVideo -> {
                    if (videoMedia == null) {
                        Column(
                            Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("视频地址解析失败", color = Fur.dim, fontSize = 12.5.sp)
                            Spacer(Modifier.height(10.dp))
                            PostGhostButton(Icons.Rounded.Fullscreen, "原站打开", onOpenOriginal)
                        }
                    } else {
                        VideoPlayerInline(
                            media = videoMedia,
                            paused = videoPaused,
                            onFullscreen = onVideoFullscreen,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                images.isEmpty() -> {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .clickable { onOpenOriginal() },
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            when (detail.item.kind) {
                                "story" -> "文字作品"
                                "music" -> "音频作品"
                                else -> "暂无图片"
                            },
                            color = Fur.text,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (detail.item.kind == "story" && onOpenReader != null) {
                                "正文可直接在 App 内阅读"
                            } else {
                                "点击到原站查看"
                            },
                            color = Fur.faint,
                            fontSize = 11.sp,
                        )
                        // 真机反馈：SoFurry 文字作品从列表进来只看到「文字作品 / 点击到原站查看」，
                        // 找不到阅读入口。这里在占位区放显眼的主按钮，直接进小说阅读器（读 AppRepo.novel）。
                        if (detail.item.kind == "story" && onOpenReader != null) {
                            Spacer(Modifier.height(16.dp))
                            PostPrimaryButton(
                                icon = Icons.Rounded.MenuBook,
                                label = "开始阅读",
                                onClick = onOpenReader,
                                modifier = Modifier.width(176.dp),
                            )
                        }
                    }
                }
                else -> {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxSize(),
                        key = { page -> "media-page-${page}" },
                    ) { page ->
                        Box(
                            Modifier
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { onOpenViewer(page) },
                        ) {
                            // 静态占位（不用无限 shimmer：加载完成后不残留逐帧动画）
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color(0xFF14101F), Color(0xFF221C33), Color(0xFF14101F)),
                                        ),
                                    ),
                            )
                            SiteImage(
                                proxyUrl = images[page].full,
                                // 只有第 1 张图参与列表封面↔详情大图共享元素转场
                                modifier = Modifier
                                    .fillMaxSize()
                                    .then(if (page == 0) coverSharedModifier else Modifier),
                                contentScale = ContentScale.Fit,
                                placeholder = Color.Transparent,
                            )
                        }
                    }
                }
            }

            if (isVideo) {
                // 视频：播放器自带底部进度条/控制条和渐变，这里只在工具栏下方放信息徽标，
                // 不再叠加底部遮罩与「点击看大图」，否则会压住播放/全屏按钮。
                Row(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 14.dp, top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val label = ratingLabel(detail.item.rating)
                    if (label.isNotEmpty()) {
                        Text(
                            label,
                            color = Color.White,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(ratingColor(detail.item.rating).copy(alpha = 0.88f))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Text(
                        "视频",
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Fur.accent.copy(alpha = 0.85f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            } else {
                // 图片：底部渐变保证徽标可读 + 评分/多图提示 + 页码
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(74.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB307060D)))),
                )

                Row(
                    Modifier.align(Alignment.BottomStart).padding(start = 14.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val label = ratingLabel(detail.item.rating)
                    if (label.isNotEmpty()) {
                        Text(
                            label,
                            color = Color.White,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(ratingColor(detail.item.rating).copy(alpha = 0.88f))
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    if (images.size > 1) {
                        Text(
                            "点击看大图",
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 10.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x66000000))
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }

                if (images.size > 1) {
                    Text(
                        "${pagerState.currentPage + 1} / ${images.size}",
                        color = Color.White,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 14.dp, bottom = 12.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x99000000))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }

                if (images.isNotEmpty()) {
                    // 媒体内容区已整体避开「状态栏+顶栏」，这里按内容区内部定位即可
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 12.dp, end = 12.dp)
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x8C000000))
                            .border(1.dp, Fur.line, RoundedCornerShape(12.dp))
                            .clickable { onOpenViewer(pagerState.currentPage) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Fullscreen, "查看大图", tint = Color.White, modifier = Modifier.size(19.dp))
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------------
//  简介 + AI 翻译 + 系列链
// ----------------------------------------------------------------------------

@Composable
private fun DetailDescriptionSection(
    detail: PostDetail,
    normalizedHtml: String?,
    plainText: String,
    cfg: AppConfig,
    onOpenLink: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenReader: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val hasDescription = !(normalizedHtml.isNullOrBlank() && plainText.isBlank())
    if (!hasDescription && onOpenReader == null) return

    var showTranslated by remember(detail.item.id) { mutableStateOf(false) }
    var translated by remember(detail.item.id) { mutableStateOf<String?>(null) }
    var translating by remember(detail.item.id) { mutableStateOf(false) }
    var progress by remember(detail.item.id) { mutableStateOf<String?>(null) }
    var translateError by remember(detail.item.id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val providers = remember(cfg.aiProviders, cfg.activeProviderId) { AppRepo.providers() }
    val activeProvider = providers.firstOrNull { it.id == cfg.activeProviderId && it.configured }
        ?: providers.firstOrNull { it.configured }

    fun startTranslate() {
        if (translating) return
        if (activeProvider == null) {
            UiBus.show("请先在 设置 → AI 翻译 配置厂商 API Key")
            return
        }
        val src = plainText.ifBlank { postHtmlToText(normalizedHtml) }.take(20_000)
        if (src.isBlank()) {
            UiBus.show("简介为空，无法翻译")
            return
        }
        translating = true
        translateError = null
        progress = "准备中…"
        scope.launch {
            try {
                val paragraphs = src.split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }
                val batches = ArrayList<List<String>>()
                var current = ArrayList<String>()
                var chars = 0
                paragraphs.forEach { paragraph ->
                    if (current.isNotEmpty() && (current.size >= 8 || chars + paragraph.length > 3200)) {
                        batches.add(current)
                        current = ArrayList()
                        chars = 0
                    }
                    current.add(paragraph)
                    chars += paragraph.length
                }
                if (current.isNotEmpty()) batches.add(current)
                if (batches.isEmpty()) {
                    translateError = "简介为空，无法翻译"
                    return@launch
                }
                val out = StringBuilder()
                var failure: String? = null
                for ((index, batch) in batches.withIndex()) {
                    if (failure != null) break
                    progress = "翻译中 ${index + 1}/${batches.size}"
                    val texts: List<String>? = try {
                        AppRepo.translate(batch).translations
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failure = e.message?.take(180) ?: "翻译失败"
                        null
                    }
                    if (texts != null) {
                        val chunk = if (texts.size == batch.size) texts.joinToString("\n\n") else batch.joinToString("\n\n")
                        if (out.isNotEmpty()) out.append("\n\n")
                        out.append(chunk)
                    }
                }
                translated = out.toString().trim().ifBlank { null }
                translateError = failure
                if (translated != null) showTranslated = true
                failure?.let { UiBus.show(it) }
            } finally {
                translating = false
                progress = null
            }
        }
    }

    PostCard(modifier) {
        PostSectionTitle("简介") {
            when {
                translated != null -> PillSelector(
                    options = listOf("原文", "译文"),
                    selected = if (showTranslated) 1 else 0,
                ) { showTranslated = it == 1 }
                translating -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = Fur.accent2,
                        strokeWidth = 1.8.dp,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(progress ?: "翻译中…", color = Fur.accent2, fontSize = 10.5.sp)
                }
                activeProvider == null -> Text(
                    "去配置 AI",
                    color = Fur.accent2,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x1A33E1FF))
                        .clickable { onOpenSettings() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
                else -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Fur.accent.copy(alpha = 0.16f))
                        .border(1.dp, Fur.accent.copy(alpha = 0.4f), RoundedCornerShape(50))
                        .clickable { startTranslate() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Icon(Icons.Rounded.Translate, null, tint = Fur.accent2, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("AI 翻译", color = Fur.accent2, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        translateError?.let {
            Spacer(Modifier.height(6.dp))
            Text("⚠ $it", color = Fur.amber, fontSize = 11.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.height(10.dp))
        when {
            showTranslated && translated != null -> Text(
                translated ?: "",
                color = Fur.dim,
                fontSize = 13.sp,
                lineHeight = 20.sp,
            )
            normalizedHtml != null -> DescriptionHtml(
                html = normalizedHtml,
                fallbackText = plainText,
                collapsedLines = 8,
                onOpenLink = onOpenLink,
            )
            else -> Text(plainText, color = Fur.dim, fontSize = 13.sp, lineHeight = 20.sp)
        }
        if (onOpenReader != null) {
            Spacer(Modifier.height(12.dp))
            PostGhostButton(
                icon = Icons.Rounded.MenuBook,
                label = "阅读全文",
                onClick = onOpenReader,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// ----------------------------------------------------------------------------
//  加载 / 错误态
// ----------------------------------------------------------------------------

@Composable
private fun DetailLoadingState() {
    Column(Modifier.fillMaxSize()) {
        ShimmerBox(Modifier.fillMaxWidth().aspectRatio(1.05f), 0)
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ShimmerBox(Modifier.fillMaxWidth(0.82f).height(22.dp), 8)
            ShimmerBox(Modifier.fillMaxWidth(0.48f).height(13.dp), 6)
            Spacer(Modifier.height(2.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(4) { ShimmerBox(Modifier.weight(1f).height(54.dp), 14) }
            }
            Spacer(Modifier.height(4.dp))
            ShimmerBox(Modifier.fillMaxWidth().height(130.dp), 16)
            ShimmerBox(Modifier.fillMaxWidth().height(64.dp), 16)
            ShimmerBox(Modifier.fillMaxWidth(0.7f).height(20.dp), 8)
        }
    }
}

@Composable
private fun DetailErrorState(message: String, onRetry: () -> Unit, onBack: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(76.dp).clip(RoundedCornerShape(24.dp)).background(Color(0x14FFFFFF))
                .border(1.dp, Fur.line, RoundedCornerShape(24.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text("🐾", fontSize = 30.sp)
        }
        Spacer(Modifier.height(16.dp))
        Text("加载失败", color = Fur.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(message, color = Fur.faint, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 18.sp)
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onRetry, colors = ButtonDefaults.buttonColors(containerColor = Fur.accent)) {
                Text("重试", color = Color.White)
            }
            OutlinedButton(onClick = onBack) {
                Text("返回", color = Fur.dim)
            }
        }
    }
}

// ----------------------------------------------------------------------------
//  数据小工具
// ----------------------------------------------------------------------------

private fun detailMediaRefs(detail: PostDetail): List<ImageRef> {
    val list = detail.images.filter { it.full.isNotBlank() }
    if (list.isNotEmpty()) return list
    val fallback = detail.item.preview ?: detail.item.thumbnail
    return if (!fallback.isNullOrBlank()) {
        listOf(
            ImageRef(
                thumbnail = detail.item.thumbnail,
                sample = detail.item.preview,
                full = fallback,
                width = detail.item.width,
                height = detail.item.height,
            ),
        )
    } else {
        emptyList()
    }
}

private fun detailVideoMedia(detail: PostDetail): VideoMedia? {
    if (detail.item.kind != "video") return null
    val ref = detail.images.firstOrNull()
    val full = ref?.full ?: detail.item.preview ?: detail.item.thumbnail ?: return null
    val resolved = AppRepo.resolveImage(full) ?: return null
    return VideoMedia(
        url = resolved.url,
        headers = resolved.headers,
        poster = detail.item.preview ?: detail.item.thumbnail,
        width = ref?.width ?: detail.item.width,
        height = ref?.height ?: detail.item.height,
        originalUrl = postOriginalUrl(detail.item),
    )
}

private fun detailArtistRouteName(detail: PostDetail): String? {
    val author = detail.item.author ?: return null
    return when (detail.item.site) {
        "furaffinity", "pixiv" -> author.id?.takeIf { it.isNotBlank() } ?: author.name.takeIf { it.isNotBlank() }
        else -> author.name.takeIf { it.isNotBlank() }
    }
}

private fun statTextOrDash(value: Int): String = if (value >= 10_000) "%.1fk".format(value / 1000f) else value.toString()

/**
 * 列表 item → 首帧占位 PostDetail：
 * 只带「立刻能渲染」的字段（缩略图/预览、宽高、标题、作者、标签、统计），
 * 让详情页第一帧就有 hero 图片节点 + 标题，不闪整页骨架；真实详情到达后原地替换数据。
 * 视频先按图片占位（显示缩略图海报），真实数据到达后再切播放器。
 */
private fun postSeedDetail(item: Item): PostDetail {
    val seed = if (item.kind == "video") item.copy(kind = "image") else item
    return PostDetail(item = seed)
}
