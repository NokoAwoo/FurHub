// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.furhub.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.List
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.data.NavContext
import com.furhub.app.data.ScreenCache
import com.furhub.app.data.SiteImage
import com.furhub.app.ui.AppNav
import com.furhub.app.ui.FloatingNavPill
import com.furhub.app.ui.Route
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.components.AvatarFallback
import com.furhub.app.ui.components.PillSelector
import com.furhub.app.ui.components.ShimmerBox
import com.furhub.app.ui.components.TagFlow
import com.furhub.app.ui.rememberFloatingNavPillState
import com.furhub.app.ui.theme.Fur
import com.furhub.core.NovelDetail
import com.furhub.core.ProviderInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// ─────────────────────────────────────────────────────────────────────────────
// 阅读器主题 / 常量
// ─────────────────────────────────────────────────────────────────────────────

internal data class ReaderTheme(
    val id: String,
    val label: String,
    val bg: Color,
    val fg: Color,
    val dim: Color,
    val accent: Color,
)

private val READER_THEMES = listOf(
    ReaderTheme("night", "墨夜", Color(0xFF0A0912), Color(0xFFD9D4E8), Color(0xFF9A92B5), Color(0xFF8B6CFF)),
    ReaderTheme("sepia", "羊皮纸", Color(0xFFF4EAD8), Color(0xFF3B2E1E), Color(0xFF7A6A52), Color(0xFF9A5B2E)),
    ReaderTheme("green", "护眼", Color(0xFFDFE9DC), Color(0xFF25312A), Color(0xFF5F7064), Color(0xFF3F7A57)),
    ReaderTheme("paper", "白纸", Color(0xFFFBFBFD), Color(0xFF1D1B24), Color(0xFF6B6779), Color(0xFF5B4BD6)),
)

private val LINE_HEIGHTS = listOf(
    Triple("tight", "紧凑", 1.6f),
    Triple("normal", "标准", 1.85f),
    Triple("loose", "宽松", 2.1f),
)

private val READER_MODES = listOf("original" to "原文", "translated" to "译文", "compare" to "对照")

/** 单批翻译上限（字数 / 段数）。 */
private const val BATCH_CHARS = 1400
private const val BATCH_MAX_PARAS = 8

private fun splitParagraphs(content: String): List<String> =
    content.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }

private fun readingProgress(state: LazyListState, paragraphCount: Int): Float {
    if (paragraphCount <= 0) return 0f
    val total = state.layoutInfo.totalItemsCount
    if (total <= 0) return 0f
    val index = state.firstVisibleItemIndex
    val offset = state.firstVisibleItemScrollOffset.toFloat() / 1200f
    return ((index + offset) / total).coerceIn(0f, 1f)
}

// ─────────────────────────────────────────────────────────────────────────────
// 阅读器
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun ReaderScreen(nav: AppNav, initialSite: String, initialId: String) {
    val ctx = LocalContext.current.applicationContext
    val cfg by AppRepo.config.collectAsState()
    // 上下翻时在阅读器内部切换当前小说：路由参数只是初始值，site/id 为可变的当前状态
    var site by remember(initialSite) { mutableStateOf(initialSite) }
    var id by remember(initialId) { mutableStateOf(initialId) }
    val key = "$site:$id"
    val scope = rememberCoroutineScope()

    // 进程内正文缓存：从设置等页面回到阅读器时首帧直接出正文，不闪骨架、不重复请求
    val initialCachedNovel = remember(site, id) {
        ScreenCache.get<NovelDetail>(novelDetailCacheKey(site, id))?.takeIf { it.content.isNotBlank() }
    }
    var loading by remember { mutableStateOf(initialCachedNovel == null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loadTick by remember { mutableIntStateOf(0) }
    var novel by remember { mutableStateOf(initialCachedNovel) }
    val paras = remember {
        mutableStateListOf<String>().apply {
            initialCachedNovel?.let { n -> addAll(splitParagraphs(n.content).ifEmpty { listOf(n.content.trim()) }) }
        }
    }
    val translations = remember { mutableStateListOf<String>().apply { addAll(List(paras.size) { "" }) } }

    var themeId by remember { mutableStateOf(ReaderStore.theme(ctx)) }
    var lineId by remember { mutableStateOf(ReaderStore.line(ctx)) }
    var mode by remember { mutableStateOf(ReaderStore.mode(ctx, key)) }
    var fontScale by remember { mutableFloatStateOf(cfg.readerFontScale.coerceIn(0.85f, 1.6f)) }
    var dragScale by remember { mutableFloatStateOf(fontScale) }

    var providerId by remember { mutableStateOf<String?>(null) }
    var currentProvider by remember { mutableStateOf<String?>(null) }
    var translating by remember { mutableStateOf(false) }
    var transDone by remember { mutableIntStateOf(0) }
    var transTotal by remember { mutableIntStateOf(0) }
    var translateJob by remember { mutableStateOf<Job?>(null) }

    var showFontSheet by remember { mutableStateOf(false) }
    var showTocSheet by remember { mutableStateOf(false) }
    var showTransSheet by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var clearCacheConfirm by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    // 墨夜（默认深色阅读主题）的强调色跟随全局「主题强调色」，实现全局一致；
    // 羊皮纸/护眼/白纸等浅色主题保留各自的阅读配色。
    val theme = (READER_THEMES.firstOrNull { it.id == themeId } ?: READER_THEMES[0])
        .let { if (it.id == "night") it.copy(accent = Fur.accent) else it }
    val lineFactor = LINE_HEIGHTS.firstOrNull { it.first == lineId }?.third ?: 1.85f
    val providers = remember(cfg) { AppRepo.providers() }
    val transCount = translations.count { it.isNotBlank() }
    val progress by remember { derivedStateOf { readingProgress(listState, paras.size) } }

    // 阅读器顶栏：滚动时只渐隐标题，返回/更多按钮常显
    val readerBarTitleVisible = rememberMeBarVisible(listState)

    // 主题切换过渡：背景色渐变 + 正文轻微淡入，不重建列表（保持阅读位置与译文）
    val pageBg by androidx.compose.animation.animateColorAsState(theme.bg, tween(300), label = "reader-bg")
    val contentFade = remember { Animatable(1f) }
    val pageScale = remember { Animatable(1f) }
    LaunchedEffect(themeId) {
        contentFade.snapTo(0.35f)
        contentFade.animateTo(1f, tween(240))
    }

    // ── 上下翻：上下文由小说列表在进入阅读器前写入 NavContext（source = "novels:…"）──
    // 用户反馈小说上下翻胶囊用不上：关闭（保留组件与 NavContext 逻辑供插画使用）
    val navEnabled = false
    val navItems = remember { if (navEnabled) NavContext.items() else emptyList() }
    val navStartIndex = remember { if (navEnabled) NavContext.currentIndex(initialSite, initialId) else -1 }
    var navIndex by remember { mutableIntStateOf(navStartIndex.coerceAtLeast(0)) }
    // 胶囊位置跨重组复用（可拖拽、松手吸附左右边）
    val pillState = rememberFloatingNavPillState()
    // 切小说时的滑入 + 淡入动画
    val slideX = remember { Animatable(0f) }
    val fadeAnim = remember { Animatable(1f) }

    // 插画详情页同款能力：本地收藏 / 分享 / 保存全文（原站入口在作者行与更多菜单）
    var faved by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val originalUrl = novelOriginalUrl(novel, site, id)
    LaunchedEffect(novel) {
        val n = novel
        faved = if (n == null) false else runCatching { AppRepo.isFavorite(novelAsItem(n)) }.getOrDefault(false)
    }

    LaunchedEffect(cfg.readerFontScale) {
        val v = cfg.readerFontScale.coerceIn(0.85f, 1.6f)
        if (v != fontScale) {
            fontScale = v
            dragScale = v
        }
    }

    /** 正文到手后统一初始化：段落、译文占位、厂商选择与译文缓存恢复。 */
    fun applyNovel(n: NovelDetail) {
        // 上下翻切换后按新 key 恢复阅读模式（原文/译文/对照）
        mode = ReaderStore.mode(ctx, key)
        val parts = splitParagraphs(n.content).ifEmpty { listOf(n.content.trim()) }
        novel = n
        paras.clear()
        paras.addAll(parts)
        translations.clear()
        translations.addAll(List(parts.size) { "" })

        // 选择翻译厂商 + 恢复该厂商的译文缓存
        val saved = ReaderStore.provider(ctx, key)
        val pid = saved?.takeIf { sid -> providers.any { it.id == sid } }
            ?: cfg.activeProviderId?.takeIf { aid -> providers.any { it.id == aid } }
            ?: providers.firstOrNull { it.configured }?.id
        providerId = pid
        currentProvider = pid
        if (pid != null) {
            ReaderStore.translations(ctx, key, pid)?.forEachIndexed { i, t ->
                if (i < translations.size) translations[i] = t
            }
        }
        loading = false
    }

    // ── 加载小说（先读进程内缓存：从设置 / 网页登录等页面回来不重复请求）──
    LaunchedEffect(site, id, loadTick) {
        error = null
        try {
            if (loadTick == 0) {
                val cached: NovelDetail? = ScreenCache.get(novelDetailCacheKey(site, id))
                if (cached != null && cached.content.isNotBlank()) {
                    applyNovel(cached)
                    return@LaunchedEffect
                }
            }
            loading = true
            val n = AppRepo.novel(site, id)
            if (n.content.isBlank()) throw IllegalStateException("小说正文为空，可能源站改版或需要登录")
            ScreenCache.put(novelDetailCacheKey(site, id), n)
            applyNovel(n)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "小说加载失败"
            loading = false
        }
    }

    // ── 骨架屏看门狗：加载超过 25s 仍未出正文则显示错误，避免一直卡骨架 ──
    LaunchedEffect(site, id, novel, error) {
        if (novel != null || error != null) return@LaunchedEffect
        delay(25_000)
        if (novel == null && error == null) {
            error = "小说加载超时：源站响应慢或正文解析失败，可点重试；若反复失败请反馈作品链接"
            loading = false
        }
    }

    // ── 上下翻：登记当前 index + 预加载相邻小说（最多 3 个，失败静默）──
    LaunchedEffect(Unit) {
        if (navEnabled) NavContext.currentIndex(site, id) // 命中时同步 NavContext.lastIndex
    }
    LaunchedEffect(site, id, navIndex, navEnabled) {
        if (!navEnabled) return@LaunchedEffect
        delay(600) // 先让当前正文渲染出来，别和首屏抢带宽
        val around = LinkedHashSet<Int>()
        var distance = 1
        while (around.size < 3 && distance <= navItems.size) {
            (navIndex + distance).takeIf { it in navItems.indices }?.let { around.add(it) }
            if (around.size < 3) (navIndex - distance).takeIf { it in navItems.indices }?.let { around.add(it) }
            distance += 1
        }
        for (idx in around) {
            val target = navItems.getOrNull(idx) ?: continue
            val cacheKey = novelDetailCacheKey(target.site, target.id)
            if (ScreenCache.get<NovelDetail>(cacheKey) != null) continue
            try {
                val n = AppRepo.novel(target.site, target.id)
                if (n.content.isNotBlank()) ScreenCache.put(cacheKey, n)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 预加载失败不打扰用户：真的翻过去时会走正常加载 / 错误态
            }
        }
    }

    // ── 恢复阅读进度（每篇小说独立；上下翻切换后重新应用）──
    var restored by remember(site, id) { mutableStateOf(false) }
    LaunchedEffect(novel) {
        if (novel == null || restored) return@LaunchedEffect
        restored = true
        val saved = ReaderStore.progress(ctx, key)
        if (saved > 0.02f) {
            delay(180)
            val target = (saved * (paras.size - 1)).roundToInt().coerceIn(0, (paras.size - 1).coerceAtLeast(0))
            runCatching { listState.scrollToItem(target + 1) }
            UiBus.show("已恢复上次阅读进度 ${(saved * 100).roundToInt()}%")
        } else {
            // 新打开 / 上下翻到没有阅读记录的小说：从顶部开始
            runCatching { listState.scrollToItem(0) }
        }
    }

    // ── 离开阅读器 / 切换小说时立即落盘（防止快速返回丢进度）──
    DisposableEffect(key) {
        onDispose {
            // 切小说时 site/id 已指向新小说，旧 key 的进度在 navigateNovel 里已经存过，避免覆盖
            if (key == "$site:$id") {
                runCatching {
                    ReaderStore.setProgress(ctx, key, readingProgress(listState, paras.size))
                }
            }
        }
    }

    // ── 保存阅读进度（滚动停顿 500ms 后写盘）──
    LaunchedEffect(listState, novel, key) {
        if (novel == null) return@LaunchedEffect
        snapshotFlow { readingProgress(listState, paras.size) }.collectLatest { p ->
            delay(500)
            ReaderStore.setProgress(ctx, key, p)
        }
    }

    fun setMode(next: String) {
        if (next != "original" && transCount == 0 && !translating) {
            UiBus.show("还没有译文，先点「AI 翻译」试试")
            return
        }
        mode = next
        ReaderStore.setMode(ctx, key, next)
    }

    fun applyFontScale(v: Float) {
        val scale = v.coerceIn(0.85f, 1.6f)
        fontScale = scale
        dragScale = scale
        AppRepo.updateConfig { it.copy(readerFontScale = scale) }
    }

    fun applyTheme(next: String) {
        themeId = next
        ReaderStore.setTheme(ctx, next)
    }

    fun applyLine(next: String) {
        lineId = next
        ReaderStore.setLine(ctx, next)
    }

    fun toggleFav() {
        val n = novel ?: return
        runCatching { AppRepo.toggleFavorite(novelAsItem(n)) }
            .onSuccess { now ->
                faved = now
                UiBus.show(if (now) "已加入本地收藏" else "已取消收藏")
            }
            .onFailure { UiBus.show("收藏操作失败，请稍后重试") }
    }

    fun saveNovelText() {
        val n = novel ?: return
        if (saving) return
        saving = true
        scope.launch {
            val header = buildString {
                appendLine(n.title)
                n.author?.name?.takeIf { it.isNotBlank() }?.let { appendLine("作者：$it") }
                originalUrl?.let { appendLine("原站：$it") }
                appendLine()
            }
            val message = novelSaveText(ctx, n.title, site, id, header + paras.joinToString("\n\n"))
            saving = false
            UiBus.show(message)
        }
    }

    fun saveTranslationsCache() {
        val pid = currentProvider ?: return
        ReaderStore.saveTranslations(ctx, key, pid, translations.toList())
        ReaderStore.setProvider(ctx, key, pid)
    }

    fun clearTranslations() {
        val pids = providers.map { it.id } + listOfNotNull(currentProvider, providerId)
        ReaderStore.clearTranslations(ctx, key, pids.distinct())
        for (i in translations.indices) translations[i] = ""
        mode = "original"
        ReaderStore.setMode(ctx, key, mode)
        UiBus.show("本章译文缓存已清除")
    }

    fun buildBatches(pending: List<Int>): List<List<Int>> {
        val out = ArrayList<List<Int>>()
        var cur = ArrayList<Int>()
        var chars = 0
        for (i in pending) {
            val len = paras.getOrElse(i) { "" }.length.coerceAtMost(BATCH_CHARS)
            if (cur.isNotEmpty() && (cur.size >= BATCH_MAX_PARAS || chars + len > BATCH_CHARS)) {
                out += cur
                cur = ArrayList()
                chars = 0
            }
            cur += i
            chars += len
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    fun startTranslation() {
        if (translating) {
            UiBus.show("正在翻译中…")
            return
        }
        val pid = providerId
        if (pid == null) {
            UiBus.show("请选择一个 AI 厂商（设置 → AI 翻译）")
            return
        }
        val configured = providers.firstOrNull { it.id == pid }?.configured == true
        if (!configured) {
            UiBus.show("该厂商还没有配置 API Key（设置 → AI 翻译）")
            return
        }

        // 切换厂商：优先恢复该厂商的译文缓存
        if (currentProvider != pid) {
            currentProvider = pid
            ReaderStore.setProvider(ctx, key, pid)
            val cached = ReaderStore.translations(ctx, key, pid)
            if (cached != null && cached.any { it.isNotBlank() }) {
                for (i in translations.indices) translations[i] = cached.getOrElse(i) { "" }
            } else {
                for (i in translations.indices) translations[i] = ""
            }
        }

        val pending = translations.indices.filter { translations[it].isBlank() }
        if (pending.isEmpty()) {
            UiBus.show("本章已全部翻译完成")
            if (mode == "original") setMode("compare")
            return
        }

        if (mode == "original") {
            mode = "compare"
            ReaderStore.setMode(ctx, key, mode)
        }
        translating = true
        transTotal = pending.size
        transDone = 0
        val batches = buildBatches(pending)
        // 目标语言固定为简体中文（设置里已移除目标语言选择，目标用户是中文母语者）
        val target = "zh-CN"
        translateJob = scope.launch {
            var failed = false
            try {
                for (batch in batches) {
                    // 带上前几段原文作为语境，保证人称/术语/文风前后一致
                    val contextText = paras.subList(maxOf(0, batch.first() - 2), batch.first())
                        .joinToString("\n")
                        .takeLast(900)
                    val resp = AppRepo.translate(
                        batch.map { paras.getOrElse(it) { "" } },
                        target,
                        contextText.takeIf { it.isNotBlank() },
                    )
                    resp.translations.forEachIndexed { k, text ->
                        val pi = batch.getOrNull(k) ?: return@forEachIndexed
                        if (pi in translations.indices) translations[pi] = text
                    }
                    transDone = (transDone + batch.size).coerceAtMost(transTotal)
                    saveTranslationsCache()
                    delay(40)
                }
            } catch (e: CancellationException) {
                saveTranslationsCache()
                throw e
            } catch (e: Exception) {
                failed = true
                UiBus.show(e.message ?: "翻译失败")
            } finally {
                translating = false
                translateJob = null
            }
            if (!failed) {
                saveTranslationsCache()
                UiBus.show("翻译完成 · ${translations.count { it.isNotBlank() }} 段译文已缓存")
            }
        }
    }

    fun cancelTranslation() {
        if (!translating) return
        translateJob?.cancel()
        translating = false
        translateJob = null
        saveTranslationsCache()
        UiBus.show("已取消翻译，保留已完成的 ${translations.count { it.isNotBlank() }} 段")
    }

    fun playSwitchAnim(dir: Int) {
        scope.launch {
            slideX.snapTo(dir * 92f)
            fadeAnim.snapTo(0.12f)
            pageScale.snapTo(0.985f)
            launch { slideX.animateTo(0f, tween(340, easing = FastOutSlowInEasing)) }
            launch { pageScale.animateTo(1f, tween(320)) }
            fadeAnim.animateTo(1f, tween(240))
        }
    }

    /** 上/下翻：切到上下文里的相邻小说（不退出阅读器）。 */
    fun navigateNovel(delta: Int) {
        if (!navEnabled) return
        val targetIndex = navIndex + delta
        if (targetIndex !in navItems.indices) return
        val target = navItems[targetIndex]
        if (target.site == site && target.id == id) return
        // 先落盘当前小说的阅读进度（key 还是切换前的 site/id）
        runCatching { ReaderStore.setProgress(ctx, key, readingProgress(listState, paras.size)) }
        // 进行中的翻译取消，避免译文串到下一篇
        translateJob?.cancel()
        translateJob = null
        translating = false
        transDone = 0
        transTotal = 0
        saving = false
        navIndex = targetIndex
        // 翻页后更新 NavContext 当前 index（currentIndex 会同步 lastIndex）
        NavContext.currentIndex(target.site, target.id)
        loadTick = 0 // 切到新的小说不再沿用上一篇的「重新加载」标记，允许读预加载缓存
        site = target.site
        id = target.id
        playSwitchAnim(delta)
    }

    // ── 页面 ──
    Box(Modifier.fillMaxSize().background(pageBg)) {
    Column(Modifier.fillMaxSize()) {
        // 顶栏改为与其它页面统一的三槽悬浮栏（overlay，定义在页面底部）：这里只留状态栏 + 52dp 让位
        Spacer(Modifier.fillMaxWidth().statusBarsPadding().height(52.dp))

        // 阅读进度条
        Box(Modifier.fillMaxWidth().height(2.5.dp).background(theme.fg.copy(alpha = 0.08f))) {
            Box(
                Modifier
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .height(2.5.dp)
                    .background(Brush.horizontalGradient(listOf(Fur.accent, Fur.accent2))),
            )
        }

        if (loading) {
            Box(Modifier.weight(1f).fillMaxWidth()) { ReaderSkeleton(theme) }
        } else if (error != null) {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 30.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("📖", fontSize = 34.sp)
                Spacer(Modifier.height(12.dp))
                Text("小说加载失败", color = theme.fg, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(
                    error ?: "",
                    color = theme.dim,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RoundButton("重试", theme.accent) { loadTick += 1 }
                    RoundButton("返回", theme.fg.copy(alpha = 0.12f), textColor = theme.fg) { nav.pop() }
                }
            }
        } else {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .graphicsLayer {
                        // 上下翻：新正文从滑动方向滑入 + 淡入；主题切换再叠一层轻微淡入
                        translationX = slideX.value
                        alpha = fadeAnim.value * contentFade.value
                        scaleX = pageScale.value
                        scaleY = pageScale.value
                    },
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    // 底部工具条 + 系统导航栏会盖住列表底部，留足空间
                    contentPadding = PaddingValues(bottom = 170.dp),
                ) {
                    item(key = "hero") {
                        ReaderHero(
                            novel = novel,
                            site = site,
                            theme = theme,
                            nav = nav,
                            onAuthorClick = { openNovelArtist(nav, site, novel?.author) },
                        )
                    }
                    item(key = "actions") {
                        NovelReaderActions(
                            faved = faved,
                            busy = false,
                            saving = saving,
                            theme = theme,
                            onToggleFav = { toggleFav() },
                            onShare = { novelShare(ctx, novel, site, id) },
                            onSave = { saveNovelText() },
                            modifier = Modifier.padding(horizontal = 22.dp),
                        )
                    }
                    items(
                        count = paras.size,
                        key = { "p$it" },
                    ) { i ->
                        ReaderParagraph(
                            text = paras.getOrElse(i) { "" },
                            translation = translations.getOrElse(i) { "" },
                            mode = mode,
                            theme = theme,
                            fontScale = fontScale,
                            lineFactor = lineFactor,
                        )
                    }
                    item(key = "end") {
                        Column(
                            Modifier.fillMaxWidth().padding(top = 30.dp, bottom = 20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            HorizontalDivider(color = theme.dim.copy(alpha = 0.25f), modifier = Modifier.width(60.dp))
                            Spacer(Modifier.height(12.dp))
                            Text("— 全文完 —", color = theme.dim, fontSize = 11.sp)
                            Spacer(Modifier.height(14.dp))
                            RoundButton("返回小说列表", theme.fg.copy(alpha = 0.10f), textColor = theme.dim) {
                                nav.pop()
                            }
                        }
                    }
                    item(key = "interaction") {
                        NovelInteractionSection(
                            siteName = AppRepo.siteInfo(site)?.name ?: site,
                            hasOriginal = !originalUrl.isNullOrBlank(),
                            theme = theme,
                            onOpenOriginal = { novelOpenOriginal(ctx, novel, site, id) },
                            modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                        )
                    }
                }

                // ── 底部工具条 ──
                Column(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    theme.bg.copy(alpha = 0f),
                                    theme.bg.copy(alpha = 0.66f),
                                    theme.bg.copy(alpha = 0.90f),
                                ),
                            ),
                        )
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp)
                        .padding(top = 8.dp, bottom = 6.dp),
                ) {
                    AnimatedVisibility(visible = translating, enter = fadeIn(), exit = fadeOut()) {
                        TranslationProgressPanel(
                            done = transDone,
                            total = transTotal,
                            theme = theme,
                            onCancel = { cancelTranslation() },
                        )
                    }
                    // 原文 / 译文 / 对照（毛玻璃分段，选中项流光）
                    MeGlassSegment(
                        items = READER_MODES.map { (_, label) -> MeSegItem(label = label) },
                        selected = READER_MODES.indexOfFirst { it.first == mode }.coerceAtLeast(0),
                        onSelect = { index -> setMode(READER_MODES[index].first) },
                        accent = theme.accent,
                        tint = theme.fg,
                        textSelected = theme.fg,
                        textIdle = theme.dim,
                        compact = true,
                    )
                    Spacer(Modifier.height(7.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        ReaderToolButton(
                            icon = Icons.Rounded.List,
                            label = "目录",
                            theme = theme,
                            modifier = Modifier.weight(1f),
                            onClick = { showTocSheet = true },
                        )
                        ReaderToolButton(
                            icon = Icons.Rounded.Translate,
                            label = "AI 翻译",
                            theme = theme,
                            highlight = true,
                            badge = transCount,
                            modifier = Modifier.weight(1f),
                            onClick = { showTransSheet = true },
                        )
                        ReaderToolButton(
                            icon = Icons.Rounded.FormatSize,
                            label = "字号",
                            theme = theme,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                dragScale = fontScale
                                showFontSheet = true
                            },
                        )
                    }
                }
            }
        }
    }
        // 顶栏：与小说/我的/设置统一的三槽悬浮栏（只渐隐标题，按钮位置永不移动；背景随显隐淡出）
        MeTopFadeBar(
            visible = readerBarTitleVisible,
            modifier = Modifier.align(Alignment.TopCenter),
            leading = {
                MeGlassIconButton(
                    icon = Icons.Rounded.ArrowBack,
                    contentDescription = "返回",
                    onClick = { nav.pop() },
                    size = 36,
                    accent = theme.accent,
                    tint = theme.fg,
                    iconTint = theme.fg,
                )
            },
            titleContent = {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(5.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Fur.siteColor(AppRepo.siteInfo(site)?.color)),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            AppRepo.siteInfo(site)?.name ?: site,
                            color = theme.dim,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        novel?.title?.takeIf { it.isNotBlank() } ?: "阅读器",
                        color = theme.fg,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            actions = {
                Box {
                    MeGlassIconButton(
                        icon = Icons.Rounded.MoreHoriz,
                        contentDescription = "更多",
                        onClick = { showMoreMenu = true },
                        size = 36,
                        accent = theme.accent,
                        tint = theme.fg,
                        iconTint = theme.fg,
                    )
                    DropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false },
                        containerColor = Fur.surface,
                    ) {
                        DropdownMenuItem(
                            text = { Text("阅读设置", color = Fur.text, fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Rounded.FormatSize, null, tint = Fur.dim, modifier = Modifier.size(17.dp)) },
                            onClick = {
                                showMoreMenu = false
                                dragScale = fontScale
                                showFontSheet = true
                            },
                        )
                        if (!originalUrl.isNullOrBlank()) {
                            DropdownMenuItem(
                                text = { Text("打开原站", color = Fur.text, fontSize = 13.sp) },
                                leadingIcon = { Icon(Icons.Rounded.OpenInNew, null, tint = Fur.dim, modifier = Modifier.size(17.dp)) },
                                onClick = {
                                    showMoreMenu = false
                                    novelOpenOriginal(ctx, novel, site, id)
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("复制原文", color = Fur.text, fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Rounded.ContentCopy, null, tint = Fur.dim, modifier = Modifier.size(17.dp)) },
                            onClick = {
                                showMoreMenu = false
                                copyToClipboard(ctx, "小说原文", paras.joinToString("\n\n"))
                                UiBus.show("原文已复制")
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("重新加载正文", color = Fur.text, fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Refresh, null, tint = Fur.dim, modifier = Modifier.size(17.dp)) },
                            onClick = {
                                showMoreMenu = false
                                ScreenCache.remove(novelDetailCacheKey(site, id))
                                loadTick += 1
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("清除本章译文缓存", color = Fur.red, fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Rounded.DeleteSweep, null, tint = Fur.red, modifier = Modifier.size(17.dp)) },
                            onClick = {
                                showMoreMenu = false
                                clearCacheConfirm = true
                            },
                        )
                    }
                }
            },
            accent = theme.accent,
            tint = theme.fg,
            base = theme.bg,
            dark = 0.86f,
            glow = 0.7f,
        )

        // 悬浮上下翻胶囊（共享组件 native-b3 的 FloatingNavPill）：从小说列表进入且上下文命中时显示
        if (navEnabled) {
            FloatingNavPill(
                canPrev = navIndex > 0,
                canNext = navIndex < navItems.lastIndex,
                onPrev = { navigateNovel(-1) },
                onNext = { navigateNovel(1) },
                modifier = Modifier.fillMaxSize(),
                label = "${navIndex + 1}/${navItems.size}",
                accent = theme.accent,
                state = pillState,
            )
        }
    }

    // ── 阅读设置弹层 ──
    if (showFontSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFontSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Fur.surface,
            contentColor = Fur.text,
            dragHandle = { BottomSheetDefaults.DragHandle(color = Fur.lineStrong) },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 30.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("阅读设置", color = Fur.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)

                // 字号
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("字号", color = Fur.dim, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.weight(1f))
                        Text("${(dragScale * 100).roundToInt()}%", color = Fur.accent2, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SizeStepButton("A−") { applyFontScale(fontScale - 0.05f) }
                        Slider(
                            value = dragScale,
                            onValueChange = { dragScale = it },
                            onValueChangeFinished = { applyFontScale(dragScale) },
                            valueRange = 0.85f..1.6f,
                            steps = 14,
                            colors = SliderDefaults.colors(
                                thumbColor = Fur.accent,
                                activeTrackColor = Fur.accent,
                                inactiveTrackColor = Fur.line,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        SizeStepButton("A+") { applyFontScale(fontScale + 0.05f) }
                    }
                }

                // 行距
                Column {
                    Text("行距", color = Fur.dim, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    val lineIndex = LINE_HEIGHTS.indexOfFirst { it.first == lineId }.coerceAtLeast(0)
                    PillSelector(
                        options = LINE_HEIGHTS.map { it.second },
                        selected = lineIndex,
                    ) { idx -> applyLine(LINE_HEIGHTS[idx].first) }
                }

                // 主题
                Column {
                    Text("阅读主题", color = Fur.dim, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        READER_THEMES.forEach { t ->
                            val active = t.id == themeId
                            Column(
                                Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(t.bg)
                                    .border(
                                        if (active) 2.dp else 1.dp,
                                        if (active) Fur.accent else Fur.line,
                                        RoundedCornerShape(13.dp),
                                    )
                                    .clickable { applyTheme(t.id) }
                                    .padding(vertical = 13.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("Aa", color = t.fg, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(3.dp))
                                Text(t.label, color = t.dim, fontSize = 9.5.sp)
                            }
                        }
                    }
                }

                HorizontalDivider(color = Fur.line)
                TextButton(
                    onClick = {
                        showFontSheet = false
                        clearCacheConfirm = true
                    },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Icon(Icons.Rounded.DeleteSweep, null, tint = Fur.faint, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("清除本章译文缓存", color = Fur.faint, fontSize = 11.5.sp)
                }
            }
        }
    }

    // ── 目录弹层 ──
    if (showTocSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTocSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Fur.surface,
            contentColor = Fur.text,
            dragHandle = { BottomSheetDefaults.DragHandle(color = Fur.lineStrong) },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 30.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                Text("目录", color = Fur.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                val chapters = novel?.chapters ?: emptyList()
                Text(
                    "${if (chapters.isEmpty()) "全文" else "${chapters.size} 章"} · ${paras.size} 段 · 阅读进度 ${(progress * 100).roundToInt()}%",
                    color = Fur.faint,
                    fontSize = 10.5.sp,
                )
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)),
                    color = Fur.accent,
                    trackColor = Fur.line,
                )
                if (chapters.isEmpty()) {
                    Text(
                        "这篇小说没有分章，全文已合并展示，继续向下滑动即可阅读。",
                        color = Fur.faint,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    )
                } else {
                    chapters.forEachIndexed { i, ch ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(11.dp))
                                .background(Color(0x0AFFFFFF))
                                .clickable {
                                    showTocSheet = false
                                    UiBus.show("全文已合并展示，继续向下滑动即可阅读")
                                }
                                .padding(horizontal = 11.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                (i + 1).toString().padStart(2, '0'),
                                color = Fur.accent2,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(30.dp),
                            )
                            Text(
                                ch.title,
                                color = Fur.text,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(
                        onClick = {
                            showTocSheet = false
                            scope.launch { listState.scrollToItem(0) }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x12FFFFFF)),
                    ) { Text("回到开头", color = Fur.dim, fontSize = 12.5.sp) }
                    TextButton(
                        onClick = {
                            showTocSheet = false
                            scope.launch { listState.animateScrollToItem((paras.size).coerceAtLeast(0)) }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x12FFFFFF)),
                    ) { Text("跳到结尾", color = Fur.dim, fontSize = 12.5.sp) }
                }
            }
        }
    }

    // ── AI 翻译弹层 ──
    if (showTransSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTransSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Fur.surface,
            contentColor = Fur.text,
            dragHandle = { BottomSheetDefaults.DragHandle(color = Fur.lineStrong) },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 30.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("AI 翻译本章", color = Fur.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(
                    "${paras.size} 段 · 已翻译 $transCount 段 · 译文固定为简体中文",
                    color = Fur.faint,
                    fontSize = 10.5.sp,
                )
                val configuredProviders = providers.filter { it.configured }
                if (configuredProviders.isEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(13.dp))
                            .background(Fur.amber.copy(alpha = 0.08f))
                            .border(1.dp, Fur.amber.copy(alpha = 0.25f), RoundedCornerShape(13.dp))
                            .padding(12.dp),
                    ) {
                        Text(
                            if (providers.isEmpty()) {
                                "还没有配置 AI 厂商。去设置里添加 DeepSeek / OpenAI / Claude 等兼容接口的 API Key，即可翻译小说。"
                            } else {
                                "当前 AI 厂商都还没有填写 API Key。去设置 → AI 翻译 填写后即可使用。"
                            },
                            color = Fur.dim,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    providers.forEach { p ->
                        ProviderSelectRow(
                            provider = p,
                            selected = p.id == providerId,
                            onSelect = {
                                if (p.configured) {
                                    providerId = p.id
                                } else {
                                    UiBus.show("「${p.name}」还没有配置 API Key")
                                }
                            },
                        )
                    }
                    Text(
                        "按段落分批翻译（每批 ≤$BATCH_CHARS 字），翻译调用你自己配置的 AI 厂商，内容不经过 FurHub 服务器。",
                        color = Fur.faint,
                        fontSize = 10.sp,
                        lineHeight = 14.5.sp,
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TextButton(
                        onClick = { showTransSheet = false },
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x12FFFFFF)),
                    ) { Text("取消", color = Fur.dim, fontSize = 12.5.sp) }
                    if (configuredProviders.isEmpty()) {
                        PrimaryButton(
                            label = "去设置",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                showTransSheet = false
                                nav.push(Route.Settings)
                            },
                        )
                    } else {
                        PrimaryButton(
                            label = if (transCount > 0) "继续翻译" else "开始翻译",
                            modifier = Modifier.weight(1f),
                            loading = translating,
                            onClick = {
                                showTransSheet = false
                                startTranslation()
                            },
                        )
                    }
                }
            }
        }
    }

    // ── 清除译文缓存确认 ──
    if (clearCacheConfirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { clearCacheConfirm = false },
            title = { Text("清除译文缓存") },
            text = { Text("将删除本章在本机缓存的全部译文（不影响 AI 厂商配置与账号）。") },
            confirmButton = {
                TextButton(onClick = {
                    clearCacheConfirm = false
                    clearTranslations()
                }) { Text("清除", color = Fur.red) }
            },
            dismissButton = {
                TextButton(onClick = { clearCacheConfirm = false }) { Text("取消", color = Fur.faint) }
            },
            containerColor = Fur.surface,
            titleContentColor = Fur.text,
            textContentColor = Fur.dim,
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 阅读器子组件
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun ReaderSkeleton(theme: ReaderTheme) {
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        ShimmerBox(Modifier.fillMaxWidth().height(170.dp).padding(top = 8.dp), 18)
        Spacer(Modifier.height(16.dp))
        ShimmerBox(Modifier.fillMaxWidth(0.8f).height(26.dp), 8)
        Spacer(Modifier.height(10.dp))
        ShimmerBox(Modifier.fillMaxWidth(0.5f).height(14.dp), 7)
        Spacer(Modifier.height(22.dp))
        repeat(6) {
            ShimmerBox(Modifier.fillMaxWidth(if (it % 3 == 2) 0.75f else 1f).height(15.dp), 6)
            Spacer(Modifier.height(9.dp))
        }
    }
}

@Composable
private fun ReaderHero(
    novel: NovelDetail?,
    site: String,
    theme: ReaderTheme,
    nav: AppNav,
    onAuthorClick: () -> Unit,
) {
    val info = AppRepo.siteInfo(site)
    val appCtx = LocalContext.current.applicationContext
    val cover = novel?.cover
    // 原站链接：接口没给 url 时按站点规则兜底拼，按钮不再因为 url 缺失而消失
    val originalUrl = novelOriginalUrl(novel, site, novel?.id.orEmpty())
    Column {
        if (!cover.isNullOrBlank()) {
            Box(Modifier.fillMaxWidth().height(180.dp)) {
                SiteImage(cover, Modifier.fillMaxSize(), placeholder = Color(0xFF141020))
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, theme.bg.copy(alpha = 0.75f), theme.bg),
                            ),
                        ),
                )
            }
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(90.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Fur.accent.copy(alpha = 0.18f), theme.bg),
                        ),
                    ),
            )
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(Fur.siteColor(info?.color)))
                Spacer(Modifier.width(6.dp))
                Text(
                    info?.name ?: site,
                    color = theme.dim,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    if ((novel?.chapters?.size ?: 0) > 0) "${novel?.chapters?.size} 章" else "短篇",
                    color = theme.dim,
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Spacer(Modifier.height(8.dp))
            // 标题：最多 2 行 + 省略号，长标题不把作者/标签区顶出头部，也不影响正文阅读
            Text(
                novel?.title?.takeIf { it.isNotBlank() } ?: "无题小说",
                color = theme.fg,
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.Black,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 作者名 / 头像可点：进画师主页（不支持的站点会在 openNovelArtist 里给提示）
                Row(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onAuthorClick)
                        .padding(vertical = 2.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AvatarFallback(
                        novel?.author?.name,
                        Fur.siteColor(info?.color),
                        36,
                        novel?.author?.avatar,
                    )
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                novel?.author?.name ?: "匿名",
                                color = theme.fg,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(3.dp))
                            Text("›", color = theme.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            listOfNotNull(
                                fmtTimeShort(novel?.createdAt).ifBlank { null },
                                fmtWordCount(novel?.content?.replace(Regex("\\s"), "")?.length ?: 0),
                            ).joinToString(" · "),
                            color = theme.dim,
                            fontSize = 9.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (!originalUrl.isNullOrBlank()) {
                    Text(
                        "原站 ›",
                        color = theme.accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(theme.fg.copy(alpha = 0.07f))
                            .clickable { openExternalUrl(appCtx, originalUrl) }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
            val tags = novel?.tags.orEmpty()
            if (tags.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                TagFlow(tags.take(10)) { tag -> nav.openSearch(tag) }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun ReaderParagraph(
    text: String,
    translation: String,
    mode: String,
    theme: ReaderTheme,
    fontScale: Float,
    lineFactor: Float,
) {
    val size = (16.5f * fontScale).sp
    val lineHeight = (16.5f * fontScale * lineFactor).sp
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 8.dp),
    ) {
        if (mode != "translated") {
            Text(
                text,
                color = theme.fg,
                fontSize = size,
                lineHeight = lineHeight,
                letterSpacing = 0.2.sp,
            )
        }
        when (mode) {
            "translated" -> {
                if (translation.isNotBlank()) {
                    Text(
                        translation,
                        color = theme.fg,
                        fontSize = size,
                        lineHeight = lineHeight,
                    )
                } else {
                    Text(
                        text,
                        color = theme.dim,
                        fontSize = size,
                        lineHeight = lineHeight,
                    )
                    Text(
                        "· 未翻译",
                        color = theme.dim.copy(alpha = 0.7f),
                        fontSize = 9.sp,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
            "compare" -> {
                if (translation.isNotBlank()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 7.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(theme.accent.copy(alpha = 0.10f))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            translation,
                            color = theme.fg.copy(alpha = 0.92f),
                            fontSize = (15.5f * fontScale).sp,
                            lineHeight = (15.5f * fontScale * lineFactor).sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationProgressPanel(
    done: Int,
    total: Int,
    theme: ReaderTheme,
    onCancel: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .meGlass(RoundedCornerShape(13.dp), accent = theme.accent, tint = theme.fg, glow = 0.55f)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                modifier = Modifier.size(13.dp),
                strokeWidth = 1.8.dp,
                color = theme.accent,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "AI 翻译中 $done / $total 段",
                color = theme.fg,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                Text("取消", color = theme.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            progress = { if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(50)),
            color = theme.accent,
            trackColor = theme.fg.copy(alpha = 0.10f),
        )
    }
}

@Composable
private fun ReaderToolButton(
    icon: ImageVector,
    label: String,
    theme: ReaderTheme,
    modifier: Modifier = Modifier,
    highlight: Boolean = false,
    badge: Int = 0,
    onClick: () -> Unit,
) {
    val tint = if (highlight) theme.accent else theme.dim
    val (interaction, scale) = rememberMePress(0.93f)
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .meGlass(
                RoundedCornerShape(12.dp),
                accent = theme.accent,
                tint = theme.fg,
                glow = if (highlight) 0.9f else 0.35f,
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            Icon(icon, label, tint = tint, modifier = Modifier.size(18.dp))
            if (badge > 0) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(start = 12.dp)
                        .clip(RoundedCornerShape(50))
                        .background(theme.accent)
                        .padding(horizontal = 4.dp, vertical = 0.5.dp),
                ) {
                    Text(
                        if (badge > 99) "99+" else badge.toString(),
                        color = Color.White,
                        fontSize = 7.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(label, color = tint, fontSize = 9.5.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SizeStepButton(label: String, onClick: () -> Unit) {
    val (interaction, scale) = rememberMePress(0.92f)
    Box(
        Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .size(38.dp)
            .meGlass(RoundedCornerShape(10.dp), glow = 0.4f)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Fur.dim, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun RoundButton(
    label: String,
    background: Color,
    textColor: Color = Color.White,
    onClick: () -> Unit,
) {
    val (interaction, scale) = rememberMePress(0.95f)
    Row(
        Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .meGlass(RoundedCornerShape(12.dp), accent = background, glow = 0.5f)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = textColor, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ProviderSelectRow(provider: ProviderInfo, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Fur.accent.copy(alpha = 0.12f) else Color(0x0AFFFFFF))
            .border(1.dp, if (selected) Fur.accent.copy(alpha = 0.45f) else Fur.line, RoundedCornerShape(12.dp))
            .clickable(onClick = onSelect)
            .padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(18.dp)
                .clip(RoundedCornerShape(50))
                .border(1.5.dp, if (selected) Fur.accent else Fur.faint, RoundedCornerShape(50)),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(9.dp).clip(RoundedCornerShape(50)).background(Fur.accent))
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(
                provider.name,
                color = Fur.text,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "${provider.model} · ${provider.baseUrl}",
                color = Fur.faint,
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            if (provider.configured) "已配置" else "缺 Key",
            color = if (provider.configured) Fur.green else Fur.amber,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 小工具
// ─────────────────────────────────────────────────────────────────────────────

private fun openExternalUrl(ctx: Context, url: String?) {
    if (url.isNullOrBlank()) return
    runCatching {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.onFailure { UiBus.show("无法打开链接") }
}

private fun copyToClipboard(ctx: Context, label: String, text: String) {
    runCatching {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}

@Suppress("unused")
private fun toastShort(ctx: Context, msg: String) {
    runCatching { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
}
