// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState as rememberScroll
import com.furhub.app.data.ScreenCache
import com.furhub.app.ui.Route
import com.furhub.app.ui.components.ShimmerBox
import com.furhub.app.ui.components.SitePill
import com.furhub.app.ui.components.statText
import com.furhub.app.ui.components.DiagCopyLink
import com.furhub.app.ui.theme.Fur
import com.furhub.core.Item
import com.furhub.core.SiteInfo
import com.furhub.core.TagSuggestion
import kotlinx.coroutines.delay

/** 悬浮底栏（约 72dp）+ 系统导航栏的安全余量：页面底部 contentPadding 用它避免内容被底栏压住。 */
internal val FhBottomBarInset = 96.dp

/**
 * 压暗版毛玻璃（对齐「我的」页统计卡基准）：
 * 近黑半透明底 #CC0B0914 + 极淡同色渐变 + 1dp 主题色渐变细描边（不粗、不发光）。
 */
internal fun Modifier.fhDarkGlass(
    shape: RoundedCornerShape,
    accent: Color,
    strong: Boolean = false,
): Modifier = this
    .clip(shape)
    .background(Color(0xCC0B0914))
    .background(
        Brush.linearGradient(
            listOf(
                accent.copy(alpha = if (strong) 0.075f else 0.045f),
                Color.Transparent,
                accent.copy(alpha = 0.02f),
            ),
        ),
    )
    .border(
        1.dp,
        Brush.linearGradient(
            listOf(
                accent.copy(alpha = if (strong) 0.45f else 0.36f),
                accent.copy(alpha = 0.13f),
                Color.Transparent,
            ),
        ),
        shape,
    )

/** 卡片外极淡同色光晕（alpha ≤ 0.10，避免明显光斑）。 */
internal fun Modifier.fhFaintGlow(accent: Color, corner: Int = 19): Modifier = drawBehind {
    val pad = 2.dp.toPx()
    drawRoundRect(
        brush = Brush.radialGradient(
            listOf(accent.copy(alpha = 0.10f), Color.Transparent),
            center = Offset(size.width * 0.5f, size.height * 0.4f),
            radius = size.maxDimension * 0.95f,
        ),
        topLeft = Offset(-pad, -pad),
        size = androidx.compose.ui.geometry.Size(size.width + pad * 2, size.height + pad * 2),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner.dp.toPx()),
    )
}

/**
 * 搜索页跨重组 / 切 Tab 的轻量记忆（只放内存，不落盘）。
 * 「最近搜索」已迁移到 AppRepo.recentSearches() 持久化，这里只记本次会话的查询与筛选。
 */
internal object SearchMemory {
    var freeText: String = ""
    var tags: List<String> = emptyList()
    var submitted: String? = null
    var sites: Set<String> = emptySet()
    var orderIdx: Int = 0
    // 时间范围筛选（跨导航/切 Tab 保留）：0=不限 1=今天 2=本周 3=本月 4=今年 5=自定义
    var timeIdx: Int = 0
    var customStart: Long? = null
    var customEnd: Long? = null
}

// ---------------- 多标签查询工具 ----------------

/** 增删标签：去重；同名正/反标签互斥；`-` 前缀表示排除。 */
internal fun fhAddTag(tags: List<String>, raw: String): List<String> {
    val input = raw.trim()
    if (input.isEmpty()) return tags
    val exclude = input.startsWith("-")
    val name = input.removePrefix("-").trim()
    if (name.isEmpty()) return tags
    val target = (if (exclude) "-" else "") + name
    if (tags.any { it.equals(target, ignoreCase = true) }) return tags
    val rest = tags.filterNot { it.removePrefix("-").equals(name, ignoreCase = true) }
    return rest + target
}

/** 自由文本 + 标签 → 提交给后端的关键词串（空格连接 = AND 语义）。 */
internal fun fhBuildQuery(freeText: String, tags: List<String>): String {
    val parts = ArrayList<String>(tags.size + 1)
    val ft = freeText.trim()
    if (ft.isNotEmpty()) parts.add(ft)
    tags.forEach { tag -> if (tag.isNotBlank()) parts.add(tag.trim()) }
    return parts.joinToString(" ").trim()
}

/** 把自由文本中以 `-` 开头的 token 抽成排除标签。 */
internal fun fhExtractExclusion(freeText: String): Pair<String, List<String>> {
    val tokens = freeText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    val exclusions = tokens.filter { it.startsWith("-") && it.removePrefix("-").isNotBlank() }
    val rest = tokens.filterNot { it.startsWith("-") && it.removePrefix("-").isNotBlank() }
    return rest.joinToString(" ") to exclusions
}

/**
 * 输入框自由文本 → 标签 token 列表。
 * 空格 / 换行 / `#` 都是分隔符（`#` 只是标记，不进入查询；兼容全角空格与全角＃）；`-` 前缀保留排除语义。
 */
internal fun fhInputTokens(raw: String): List<String> =
    raw.trim()
        .split(Regex("[\\s\\u3000#＃]+"))
        .map { it.trim() }
        .filter { it.isNotBlank() && it != "-" }

/** 网络失败时的「大家都在搜」兜底标签。 */
internal val QUICK_TAGS = listOf("wolf", "dragon", "fox", "fursuit", "kemono", "anthro", "dragoness", "otter")

// ---------------- 搜索结果页缓存（接入 data/ScreenCache） ----------------

/**
 * 搜索结果分站快照（进程内缓存）：命中时搜索页首帧就能渲染结果，
 * 返回搜索页不闪骨架、不发请求、不回顶；随后可在后台静默刷新。
 */
internal data class CachedSearchSection(
    val site: String,
    val items: List<Item>,
    val hasMore: Boolean,
    val error: String?,
    val total: Int?,
)

/** 搜索结果页快照：分站 sections + 分页位 + 滚动位置（按查询串/站点范围/排序缓存）。 */
internal data class CachedSearchPage(
    val sections: List<CachedSearchSection>,
    val page: Int,
    val hasMore: Boolean,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
    val at: Long = System.currentTimeMillis(),
) : ScreenCache.Payload {
    override val weight: Int get() = sections.sumOf { it.items.size } + 1
}

/** 搜索页结果缓存的稳定 key：排序 + 站点范围（排序后去重，空=全部）+ 查询串。 */
internal fun searchCacheKey(
    query: String,
    siteIds: Collection<String>,
    orderIdx: Int,
    timeIdx: Int = 0,
    customStart: Long? = null,
    customEnd: Long? = null,
): String {
    val scope = siteIds
        .filter { it.isNotBlank() }
        .distinct()
        .sorted()
        .joinToString("+")
        .ifBlank { "all" }
    // 时间范围纳入缓存 key：切换时间段后自动重搜，不会把别的时段缓存当成当前结果
    val time = when {
        timeIdx == 5 && customStart != null && customEnd != null -> "c$customStart-$customEnd"
        timeIdx in 1..4 -> "t$timeIdx"
        else -> "all"
    }
    return "search:v2:$orderIdx:$time:$scope:${query.trim()}"
}

// ---------------- 时间范围筛选 ----------------

/** 时间段 chip 文案：不限 / 今天 / 本周 / 本月 / 今年 / 自定义（自定义显示起止日期）。 */
internal val FH_TIME_LABELS = listOf("不限", "今天", "本周", "本月", "今年", "自定义")

internal fun fhTimeFilterLabel(index: Int, customStart: Long?, customEnd: Long?): String {
    if (index != 5) return FH_TIME_LABELS.getOrElse(index) { "不限" }
    if (customStart == null || customEnd == null) return "自定义"
    fun fmt(ms: Long): String =
        java.time.Instant.ofEpochMilli(ms)
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalDate()
            .let { "${it.monthValue}/${it.dayOfMonth}" }
    return "${fmt(customStart)}-${fmt(customEnd)}"
}

/**
 * 时间范围换算为 [start, endExclusive) 毫秒区间；不限返回 null。
 * 今天/本周/本月/今年按本地时区自然日/自然周（周一起）计算；自定义包含结束日整天。
 */
internal fun fhTimeRange(
    index: Int,
    customStart: Long?,
    customEnd: Long?,
    now: Long = System.currentTimeMillis(),
): Pair<Long, Long>? {
    if (index <= 0) return null
    val zone = java.time.ZoneId.systemDefault()
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    fun dayStart(d: java.time.LocalDate): Long = d.atStartOfDay(zone).toInstant().toEpochMilli()
    fun utcDate(ms: Long): java.time.LocalDate =
        java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).toLocalDate()

    val start = when (index) {
        1 -> dayStart(today)
        2 -> dayStart(today.with(java.time.DayOfWeek.MONDAY))
        3 -> dayStart(today.withDayOfMonth(1))
        4 -> dayStart(today.withDayOfYear(1))
        else -> dayStart(utcDate(customStart ?: return null))
    }
    val end = when (index) {
        in 1..4 -> dayStart(today.plusDays(1))
        else -> dayStart(utcDate(customEnd ?: return null).plusDays(1))
    }
    return start to end
}

/**
 * 单条作品是否落在时间范围内（软过滤）：
 * createdAt 为空（不少站点的搜索结果不返回发布时间）时**保留**，无法判断时间就不丢；
 * 只有明确拿到发布时间且超出范围的才排除，避免「最热 + 时间段」被筛成 0 件。
 */
internal fun fhItemInTimeRange(item: Item, range: Pair<Long, Long>?): Boolean {
    if (range == null) return true
    val ts = item.createdAt ?: return true
    return ts >= range.first && ts < range.second
}

// ---------------- 品牌渐变 / 通用色 ----------------

/** 标题前半段（白） */
internal val FhTitleLightBrush = Brush.linearGradient(listOf(Color(0xFFF6F3FF), Color(0xFFDED6FF)))

/** 标题后半段（主题色→粉→橙）：@Composable 动态读取，跟随全局 Fur.accent 主题设置。 */
internal val FhTitleColorBrush: Brush
    @Composable
    get() = Brush.linearGradient(listOf(Fur.accent, Fur.pink, Fur.amber))

/** 主按钮 / 搜索按钮渐变（动态主题色，不写死紫色）。 */
internal val FhAccentBrush: Brush
    @Composable
    get() = Brush.linearGradient(listOf(Fur.accent, Fur.accent.copy(alpha = 0.72f)))

// ---------------- 通用原子组件 ----------------

/**
 * 顶栏毛玻璃图标按钮（汉堡 / 随机 / 搜索 / 筛选 / 返回）：
 * 双层渐变底 + 高光描边 + 主色淡光晕；按压回弹 + 轻震动；可点区域 ≥44dp。
 */
@Composable
internal fun FhTopIconButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = Fur.dim,
    size: Int = 44,
    onClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.88f else 1f,
        animationSpec = spring(dampingRatio = 0.42f, stiffness = 900f),
        label = "fh-glass-btn-scale",
    )
    val glow by animateFloatAsState(
        targetValue = if (pressed) 1f else 0.5f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 520f),
        label = "fh-glass-btn-glow",
    )
    Box(
        modifier
            .size(size.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(15.dp))
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(Color(0x73FFFFFF), Color(0x1FFFFFFF), Color(0x30000000)),
                ),
                RoundedCornerShape(15.dp),
            )
            .drawBehind {
                val w = this.size.width
                val h = this.size.height
                val r = this.size.minDimension * 0.8f
                // 第一层：顶部亮、底部暗的玻璃渐变
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        listOf(Color(0x3DFFFFFF), Color(0x14FFFFFF), Color(0x0A000000)),
                    ),
                    cornerRadius = CornerRadius(15.dp.toPx()),
                )
                // 第二层：右上角主色淡光晕（按压时增强）
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Fur.accent.copy(alpha = 0.22f * glow), Color.Transparent),
                        center = Offset(w * 0.78f, h * 0.2f),
                        radius = r,
                    ),
                    radius = r,
                    center = Offset(w * 0.78f, h * 0.2f),
                )
            }
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size((size * 0.46f).dp))
    }
}

/**
 * 顶栏滚动隐藏检测（LazyStaggeredGrid 版，发现页/搜索结果页共用）：
 * 向下滚动超过阈值 → 顶栏渐隐上移；回滚或回到顶部 → 渐显。
 */
@Composable
internal fun rememberScrollHideTopBar(
    state: LazyStaggeredGridState,
    hideDp: Dp = 18.dp,
    showDp: Dp = 9.dp,
): Boolean {
    val density = LocalDensity.current
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(state) {
        val hidePx = with(density) { hideDp.toPx() }
        val showPx = with(density) { showDp.toPx() }
        var prevIndex = state.firstVisibleItemIndex
        var prevOffset = state.firstVisibleItemScrollOffset
        var acc = 0f
        snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                val atTop = index == 0 && offset <= 2
                val delta = (index - prevIndex) * 1200f + (offset - prevOffset)
                prevIndex = index
                prevOffset = offset
                if (atTop) {
                    acc = 0f
                    visible = true
                } else {
                    acc = (acc + delta).coerceIn(-hidePx * 5, hidePx * 5)
                    if (acc > hidePx && visible) {
                        visible = false
                        acc = 0f
                    } else if (acc < -showPx && !visible) {
                        visible = true
                        acc = 0f
                    }
                }
            }
    }
    return visible
}

/** 顶栏滚动隐藏检测（普通 verticalScroll 版，搜索首页共用）。 */
@Composable
internal fun rememberScrollHideTopBar(state: ScrollState): Boolean {
    val density = LocalDensity.current
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(state) {
        val hidePx = with(density) { 18.dp.toPx() }
        val showPx = with(density) { 9.dp.toPx() }
        var prev = state.value
        var acc = 0f
        snapshotFlow { state.value }
            .collect { value ->
                val delta = value - prev
                prev = value
                if (value <= 2) {
                    acc = 0f
                    visible = true
                } else {
                    acc = (acc + delta).coerceIn(-hidePx * 5, hidePx * 5)
                    if (acc > hidePx && visible) {
                        visible = false
                        acc = 0f
                    } else if (acc < -showPx && !visible) {
                        visible = true
                        acc = 0f
                    }
                }
            }
    }
    return visible
}

/** 选中弹性放大（站点 chips / 模式切换等）：选中瞬间弹一下再回落。 */
@Composable
internal fun FhElasticScale(
    selected: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(selected) {
        if (selected) {
            scale.snapTo(0.88f)
            scale.animateTo(1.07f, spring(dampingRatio = 0.34f, stiffness = 620f))
            scale.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 420f))
        } else {
            scale.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 500f))
        }
    }
    Box(
        modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        },
    ) { content() }
}

/** 品牌 Logo：App 图标 + 霓虹光晕（复用「我的」页 BrandAppIcon）。 */
@Composable
internal fun FhBrandLogo(size: Int = 46) {
    Box(Modifier.size((size + 16).dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size((size + 14).dp)
                .clip(CircleShape)
                .background(Brush.radialGradient(listOf(Fur.accent.copy(alpha = 0.40f), Color.Transparent))),
        )
        BrandAppIcon(size = size, corner = (size * 0.32f).toInt())
    }
}

/** 双色渐变标题：前半段白、后半段紫粉橙渐变。 */
@Composable
internal fun FhTwoToneTitle(
    first: String,
    second: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 30.sp,
    lineHeight: TextUnit = 36.sp,
) {
    Row(modifier) {
        Text(
            first,
            style = TextStyle(
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = FontWeight.Black,
                brush = FhTitleLightBrush,
            ),
        )
        Text(
            second,
            style = TextStyle(
                fontSize = fontSize,
                lineHeight = lineHeight,
                fontWeight = FontWeight.Black,
                brush = FhTitleColorBrush,
            ),
        )
    }
}

/**
 * 结果页控件区收起后的迷你条：关键词/已选标签摘要 + 搜索图标，点击立即展开控件区。
 * 毛玻璃质感与悬浮顶栏统一；收起状态下标签合并为「#wolf #transformation +1」形式。
 */
@Composable
internal fun SearchResultsMiniBar(
    query: String,
    tags: List<String>,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary = remember(query, tags) {
        when {
            tags.isNotEmpty() -> {
                val names = tags.take(3).joinToString(" ") { raw ->
                    if (raw.startsWith("-")) "−#${raw.removePrefix("-")}" else "#$raw"
                }
                if (tags.size > 3) "$names +${tags.size - 3}" else names
            }
            query.isNotBlank() -> query
            else -> "筛选与排序"
        }
    }
    val (interaction, scale) = rememberMePress(0.97f)
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .padding(top = 6.dp, bottom = 6.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .meGlass(RoundedCornerShape(16.dp), accent = Fur.accent, glow = 0.55f)
            .clickable(interactionSource = interaction, indication = null, onClick = onExpand)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(24.dp)
                .meGlass(RoundedCornerShape(8.dp), accent = Fur.accent2, glow = 0.45f),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Search,
                contentDescription = null,
                tint = Fur.accent2,
                modifier = Modifier.size(14.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            summary,
            color = Fur.text,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            Icons.Rounded.KeyboardArrowDown,
            contentDescription = "展开控件",
            tint = Fur.faint,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** 搜索页时间范围选择条：毛玻璃 chip 组（不限/今天/本周/本月/今年/自定义），选中态流光。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FhSearchTimeBar(
    timeIdx: Int,
    customStart: Long?,
    customEnd: Long?,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(26.dp)
                .meGlass(RoundedCornerShape(9.dp), accent = Fur.accent, glow = 0.5f),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Schedule,
                contentDescription = null,
                tint = Fur.accent2,
                modifier = Modifier.size(15.dp),
            )
        }
        FH_TIME_LABELS.forEachIndexed { i, label ->
            val selected = i == timeIdx
            MeGlassChip(
                label = if (i == 5) fhTimeFilterLabel(5, customStart, customEnd) else label,
                selected = selected,
                accent = Fur.accent,
                fontSize = 11.sp,
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
                flow = selected && i == 5,
                onClick = { onSelect(i) },
            )
        }
    }
}

/** 区块标题：毛玻璃图标底 + 渐变标题 + 右侧附加内容（与「我的」页质感统一）。 */
@Composable
internal fun FhSectionHeader(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(26.dp)
                .meGlass(RoundedCornerShape(9.dp), accent = Fur.accent, glow = 0.5f),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(15.dp))
        }
        Spacer(Modifier.width(8.dp))
        Text(
            title,
            style = TextStyle(
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                brush = Brush.linearGradient(listOf(Fur.text, Color(0xFFC9BAFF), Fur.accent2)),
            ),
        )
        Spacer(Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** 标签 / 搜索词胶囊。 */
@Composable
internal fun FhTagChip(
    text: String,
    count: Int? = null,
    prefix: String? = "#",
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // 入场：弹入 + 主色光晕闪一下（与详情页标签统一动效语言）
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val pop by animateFloatAsState(
        targetValue = if (appeared) 1f else 0.72f,
        animationSpec = spring(dampingRatio = 0.4f, stiffness = 640f),
        label = "fh-tag-chip-pop",
    )
    val alpha by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(150),
        label = "fh-tag-chip-alpha",
    )
    val press by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.4f, stiffness = 900f),
        label = "fh-tag-chip-press",
    )
    val glow by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 520f),
        label = "fh-tag-chip-glow",
    )
    Row(
        modifier
            .graphicsLayer {
                scaleX = pop * press
                scaleY = pop * press
                this.alpha = alpha
            }
            .clip(RoundedCornerShape(50))
            .background(Brush.linearGradient(listOf(Color(0x1FFFFFFF), Color(0x0DFFFFFF))))
            .border(1.dp, Fur.line, RoundedCornerShape(50))
            .drawBehind {
                if (glow > 0.01f) {
                    val g = glow
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Fur.accent.copy(alpha = 0.35f * g), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.5f),
                            radius = size.width * 0.8f,
                        ),
                        radius = size.width * 0.8f,
                        center = Offset(size.width * 0.5f, size.height * 0.5f),
                    )
                }
            }
            .clickable(interactionSource = interaction, indication = null) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (prefix != null) {
            Text(prefix, color = Fur.accent2, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text,
            color = Fur.text,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 170.dp),
        )
        if (count != null) {
            Spacer(Modifier.width(5.dp))
            Text(statText(count), color = Fur.faint, fontSize = 9.5.sp)
        }
    }
}

internal data class FhChipItem(val text: String, val count: Int? = null, val prefix: String? = "#")

/** 自动换行的胶囊组。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FhChipFlow(chips: List<FhChipItem>, onClick: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        maxItemsInEachRow = 4,
    ) {
        chips.forEach { chip ->
            FhTagChip(chip.text, chip.count, chip.prefix) { onClick(chip.text) }
        }
    }
}

/** 搜索输入行：玻璃输入框 + 右侧紫色渐变搜索按钮。 */
@Composable
internal fun FhSearchInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    onSearch: () -> Unit,
    onClear: () -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { onFocusChanged(it.isFocused) },
            singleLine = true,
            placeholder = {
                Text(
                    "搜索作品、标签、画师…",
                    color = Fur.faint,
                    fontSize = if (compact) 13.sp else 13.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingIcon = {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = Fur.faint, modifier = Modifier.size(20.dp))
            },
            trailingIcon = {
                if (value.isNotEmpty()) {
                    IconButton(onClick = onClear, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "清空输入", tint = Fur.faint, modifier = Modifier.size(17.dp))
                    }
                }
            },
            shape = RoundedCornerShape(17.dp),
            textStyle = TextStyle(color = Fur.text, fontSize = 14.sp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color(0x14FFFFFF),
                unfocusedContainerColor = Color(0x14FFFFFF),
                disabledContainerColor = Color(0x14FFFFFF),
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                cursorColor = Fur.accent2,
                focusedTextColor = Fur.text,
                unfocusedTextColor = Fur.text,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        )
        Spacer(Modifier.width(8.dp))
        // 搜索按钮：按下回弹 + 主色光晕 + 轻震动
        val searchHaptic = LocalHapticFeedback.current
        val searchInteraction = remember { MutableInteractionSource() }
        val searchPressed by searchInteraction.collectIsPressedAsState()
        val searchScale by animateFloatAsState(
            targetValue = if (searchPressed) 0.9f else 1f,
            animationSpec = spring(dampingRatio = 0.4f, stiffness = 900f),
            label = "fh-search-btn-scale",
        )
        val searchGlow by animateFloatAsState(
            targetValue = if (searchPressed) 1f else 0f,
            animationSpec = spring(dampingRatio = 0.7f, stiffness = 500f),
            label = "fh-search-btn-glow",
        )
        Box(
            Modifier
                .size(if (compact) 50.dp else 54.dp)
                .graphicsLayer {
                    scaleX = searchScale
                    scaleY = searchScale
                }
                .clip(RoundedCornerShape(17.dp))
                .background(FhAccentBrush)
                .border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(17.dp))
                .drawBehind {
                    if (searchGlow > 0.01f) {
                        val w = this.size.width
                        val h = this.size.height
                        val r = this.size.minDimension * 0.95f
                        drawCircle(
                            brush = Brush.radialGradient(
                                listOf(
                                    Fur.accent.copy(alpha = 0.75f * searchGlow),
                                    Fur.accent2.copy(alpha = 0.35f * searchGlow),
                                    Color.Transparent,
                                ),
                                center = Offset(w * 0.5f, h * 0.35f),
                                radius = r,
                            ),
                            radius = r,
                            center = Offset(w * 0.5f, h * 0.35f),
                        )
                    }
                }
                .clickable(
                    interactionSource = searchInteraction,
                    indication = null,
                ) {
                    searchHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSearch()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Search, contentDescription = "搜索", tint = Color.White, modifier = Modifier.size(23.dp))
        }
    }
}

/** 「已选标签」栏：多标签 chips（× 移除，排除标签红色+删除线），右侧清空。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FhSelectedTagsBar(
    tags: List<String>,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (tags.isEmpty()) return
    // 加入/删除动画：新 tag 先弹入；删除时保留条目播完「缩小淡出」再真正移除（与详情页标签一致）
    val display = remember { mutableStateListOf<String>() }
    val removing = remember { mutableStateListOf<String>() }
    LaunchedEffect(tags) {
        tags.forEach { if (it !in display) display.add(it) }
        val gone = display.filter { it !in tags }
        if (gone.isNotEmpty()) {
            gone.forEach { if (it !in removing) removing.add(it) }
            delay(200)
            removing.removeAll(gone.toSet())
            display.removeAll(gone.toSet())
        }
    }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("已选标签", color = Fur.faint, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
            Spacer(Modifier.width(5.dp))
            Text("${tags.size}", color = Fur.accent2, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text(
                "清空",
                color = Fur.accent2,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onClear)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            maxItemsInEachRow = 4,
        ) {
            display.forEach { tag ->
                AnimatedSelectedTagChip(
                    tag = tag,
                    exclude = tag.startsWith("-"),
                    removing = tag in removing,
                    onRemove = { onRemove(tag) },
                )
            }
        }
    }
}

/** 「已选标签」单个 chip：弹入 + 主色光晕闪 + 按压回弹；删除时缩小淡出。 */
@Composable
private fun AnimatedSelectedTagChip(
    tag: String,
    exclude: Boolean,
    removing: Boolean,
    onRemove: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val name = tag.removePrefix("-")
    val color = if (exclude) Fur.red else Fur.accent
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val enter by animateFloatAsState(
        targetValue = if (appeared) 1f else 0.6f,
        animationSpec = spring(dampingRatio = 0.36f, stiffness = 700f),
        label = "tag-selected-enter",
    )
    val exit by animateFloatAsState(
        targetValue = if (removing) 0f else 1f,
        animationSpec = tween(180),
        label = "tag-selected-exit",
    )
    val glow = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        glow.snapTo(1f)
        glow.animateTo(0f, tween(460))
    }
    val removeInteraction = remember { MutableInteractionSource() }
    val removePressed by removeInteraction.collectIsPressedAsState()
    val removeScale by animateFloatAsState(
        targetValue = if (removePressed) 0.8f else 1f,
        animationSpec = spring(dampingRatio = 0.4f, stiffness = 900f),
        label = "tag-selected-remove-press",
    )
    Row(
        Modifier
            .graphicsLayer {
                scaleX = enter * (0.7f + 0.3f * exit)
                scaleY = enter * (0.7f + 0.3f * exit)
                alpha = exit
            }
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.13f))
            .border(1.dp, color.copy(alpha = 0.55f + 0.45f * glow.value), RoundedCornerShape(50))
            .drawBehind {
                val g = glow.value
                if (g > 0.01f) {
                    val r = size.width * 0.8f
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(color.copy(alpha = 0.5f * g), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.5f),
                            radius = r,
                        ),
                        radius = r,
                        center = Offset(size.width * 0.5f, size.height * 0.5f),
                    )
                }
            }
            .padding(start = 9.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (exclude) "−" else "#",
            color = if (exclude) Fur.red else Fur.accent2,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.width(3.dp))
        Text(
            name,
            color = if (exclude) Fur.red else Fur.text,
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textDecoration = if (exclude) androidx.compose.ui.text.style.TextDecoration.LineThrough else null,
            modifier = Modifier.widthIn(max = 150.dp),
        )
        Spacer(Modifier.width(4.dp))
        Box(
            Modifier
                .graphicsLayer {
                    scaleX = removeScale
                    scaleY = removeScale
                }
                .size(20.dp)
                .clip(CircleShape)
                .background(Color(0x22FFFFFF))
                .clickable(interactionSource = removeInteraction, indication = null) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onRemove()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = "移除标签",
                tint = if (exclude) Fur.red else Fur.dim,
                modifier = Modifier.size(11.dp),
            )
        }
    }
}

/** 输入联想下拉卡：搜索整串 + 标签联想列表。 */
@Composable
internal fun FhTagSuggestPanel(
    query: String,
    suggestions: List<TagSuggestion>,
    onRunQuery: () -> Unit,
    onPick: (String) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Fur.surface)
            .border(1.dp, Fur.line, RoundedCornerShape(18.dp)),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onRunQuery)
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0x14FFFFFF)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(9.dp))
            Text("搜索", color = Fur.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(3.dp))
            Text("“$query”", color = Fur.text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f))
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Fur.faint, modifier = Modifier.size(16.dp))
        }
        if (suggestions.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Fur.line))
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("# 标签联想", color = Fur.faint, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
                Spacer(Modifier.weight(1f))
                Text("点选补全", color = Fur.faint.copy(alpha = 0.7f), fontSize = 9.sp)
            }
            suggestions.take(8).forEachIndexed { index, suggestion ->
                // 联想项：错落淡入 + 上浮、按压回弹 + 轻震动（与 chip 统一动效语言）
                val suggestionHaptic = LocalHapticFeedback.current
                val suggestionInteraction = remember { MutableInteractionSource() }
                val suggestionPressed by suggestionInteraction.collectIsPressedAsState()
                val suggestionScale by animateFloatAsState(
                    targetValue = if (suggestionPressed) 0.97f else 1f,
                    animationSpec = spring(dampingRatio = 0.4f, stiffness = 900f),
                    label = "fh-suggest-press",
                )
                var appeared by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay((index % 6) * 18L)
                    appeared = true
                }
                val appearAlpha by animateFloatAsState(
                    targetValue = if (appeared) 1f else 0f,
                    animationSpec = tween(160),
                    label = "fh-suggest-alpha",
                )
                val appearY by animateFloatAsState(
                    targetValue = if (appeared) 0f else 8f,
                    animationSpec = tween(200),
                    label = "fh-suggest-y",
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            scaleX = suggestionScale
                            scaleY = suggestionScale
                            alpha = appearAlpha
                            translationY = appearY
                        }
                        .clickable(interactionSource = suggestionInteraction, indication = null) {
                            suggestionHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onPick(suggestion.name)
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(Fur.accent.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("#", color = Fur.accent2, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        suggestion.name,
                        color = Fur.text,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (suggestion.count != null) {
                        Text(statText(suggestion.count), color = Fur.faint, fontSize = 10.sp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Fur.faint.copy(alpha = 0.7f), modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

/**
 * 站点过滤 chip（毛玻璃/流光版，与「我的」页站点账号 chips 同款质感）：
 * 双层渐变 + 高光描边 + 主色淡光晕 + 按压弹性回弹 + 轻震动；选中态带主色流光扫过。
 */
@Composable
internal fun FhGlassSiteChip(
    siteInfo: SiteInfo?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    labelOverride: String? = null,
    showDot: Boolean = true,
) {
    val color = if (siteInfo != null) Fur.siteColor(siteInfo.color) else Fur.accent
    val (interaction, scale) = rememberMePress(0.94f)
    Row(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .meGlass(
                RoundedCornerShape(50),
                accent = color,
                strong = selected,
            )
            .then(
                meFlowHighlight(
                    color,
                    RoundedCornerShape(50),
                    enabled = selected,
                ),
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showDot && siteInfo != null) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        }
        Text(
            labelOverride ?: siteInfo?.name ?: "全部",
            color = if (selected) Fur.text else Fur.dim,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * 「搜索范围」站点行卡片（与「我的 → 站点账号」同款毛玻璃流光）：
 * 双层渐变 + 高光细边 + 站点色淡光晕；选中态主色流光扫过；按压弹性回弹 + 轻震动。
 */
@Composable
internal fun FhSiteScopeRow(
    siteInfo: SiteInfo,
    capsText: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val color = Fur.siteColor(siteInfo.color)
    val (interaction, scale) = rememberMePress(0.97f)
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .fhFaintGlow(color, corner = 18)
            .fhDarkGlass(
                RoundedCornerShape(18.dp),
                accent = color,
                strong = selected,
            )
            .then(
                meFlowHighlight(
                    color,
                    RoundedCornerShape(18.dp),
                    enabled = selected,
                ),
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(9.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            siteInfo.name,
            color = if (selected) Fur.text else Fur.dim,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.weight(1f))
        Text(capsText, color = Fur.faint, fontSize = 11.sp)
        Spacer(Modifier.width(8.dp))
        if (selected) {
            Icon(Icons.Rounded.CheckCircle, contentDescription = "已选中", tint = color, modifier = Modifier.size(18.dp))
        } else {
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Fur.faint, modifier = Modifier.size(18.dp))
        }
    }
}

/** 站点分组的标题 + 「查看全部」。 */
@Composable
internal fun SearchSectionHeader(
    siteInfo: SiteInfo?,
    count: Int,
    total: Int?,
    onSeeAll: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SitePill(siteInfo, selected = true)
        Spacer(Modifier.width(7.dp))
        Text(
            buildString {
                append(count)
                append(" 件")
                if (total != null && total > count) append(" / $total")
            },
            color = Fur.faint, fontSize = 10.5.sp,
        )
        Spacer(Modifier.weight(1f))
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onSeeAll)
                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("查看全部", color = Fur.accent2, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(15.dp))
        }
    }
}

/** 整页错误态（一个站点都没成功时）。 */
@Composable
internal fun SearchErrorState(
    message: String,
    onRetry: () -> Unit,
    webVerifyLabel: String? = null,
    onWebVerify: (() -> Unit)? = null,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScroll())
            .padding(horizontal = 24.dp, vertical = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(76.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0x14FFFFFF))
                .border(1.dp, Fur.line, RoundedCornerShape(24.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text("📡", fontSize = 30.sp)
        }
        Spacer(Modifier.height(16.dp))
        Text("搜索没有成功", color = Fur.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            message,
            color = Fur.faint,
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (webVerifyLabel != null && onWebVerify != null) {
                Row(
                    Modifier
                        .height(36.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(FhAccentBrush)
                        .clickable(onClick = onWebVerify)
                        .padding(horizontal = 15.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(webVerifyLabel, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            Row(
                Modifier
                    .height(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x14FFFFFF))
                    .border(1.dp, Fur.line, RoundedCornerShape(12.dp))
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Fur.amber, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("重试", color = Fur.dim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** 结果列表底部：加载更多 / 到底提示。 */
@Composable
internal fun SearchListFooter(label: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Fur.faint, fontSize = 11.sp)
    }
        Spacer(Modifier.height(8.dp))
        DiagCopyLink()
}

@Composable
internal fun SearchLoadingFooter() {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            color = Fur.accent2,
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.width(9.dp))
        Text("正在加更多作品…", color = Fur.faint, fontSize = 11.sp)
    }
}

/** 首次搜索加载中的骨架屏。 */
@Composable
internal fun SearchSkeleton() {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .padding(top = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ShimmerBox(Modifier.width(64.dp).height(24.dp), 12)
            Spacer(Modifier.width(8.dp))
            ShimmerBox(Modifier.width(44.dp).height(12.dp), 6)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(3) { i -> ShimmerBox(Modifier.fillMaxWidth().height(if (i % 2 == 0) 150.dp else 120.dp), 18) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(3) { i -> ShimmerBox(Modifier.fillMaxWidth().height(if (i % 2 == 0) 120.dp else 150.dp), 18) }
            }
        }
    }
}

/** 老页面沿用的「关于」小标题（画师页也在用，保留）。 */
@Composable
internal fun SearchBlockLabel(text: String) {
    Text(text, color = Fur.faint, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
}

/**
 * 侧边栏 / 筛选底部弹层：站点范围（单选或多选）+ 快捷跳转 + 设置。
 * 发现页（单站切换）与搜索页（多选范围）共用。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun FhMenuSheet(
    visible: Boolean,
    title: String,
    subtitle: String? = null,
    sites: List<SiteInfo>,
    selectedIds: Set<String>,
    multiSelect: Boolean,
    siteDesc: (SiteInfo) -> String? = { null },
    onToggleSite: (String) -> Unit,
    clearLabel: String? = null,
    onClearSites: (() -> Unit)? = null,
    quickTabs: List<Pair<String, Route>> = emptyList(),
    onQuickTab: (Route) -> Unit = {},
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // 暗色毛玻璃弹层：近黑半透明底 + 顶部圆角；内容层再叠极淡主色渐变与高光细线
        containerColor = Color(0xF00B0914),
        scrimColor = Color(0xB3000000),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                modifier = Modifier.padding(top = 4.dp),
                color = Color(0x3DFFFFFF),
            )
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Fur.accent.copy(alpha = 0.06f), Color.Transparent, Color.Transparent),
                    ),
                )
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 34.dp),
        ) {
            // 顶部高光细线
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, Color(0x4DFFFFFF), Color.Transparent),
                        ),
                    ),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                title,
                style = TextStyle(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    brush = Brush.linearGradient(listOf(Fur.text, Color(0xFFC9BAFF), Fur.accent2)),
                ),
            )
            if (subtitle != null) {
                Text(subtitle, color = Fur.faint, fontSize = 11.5.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(12.dp))
            sites.forEach { info ->
                val selected = info.id in selectedIds
                val color = Fur.siteColor(info.color)
                val (siteInteraction, siteScale) = rememberMePress(0.97f)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .graphicsLayer {
                            scaleX = siteScale
                            scaleY = siteScale
                        }
                        .fhFaintGlow(color, corner = 15)
                        .fhDarkGlass(
                            RoundedCornerShape(15.dp),
                            accent = color,
                            strong = selected,
                        )
                        .clickable(interactionSource = siteInteraction, indication = null) {
                            onToggleSite(info.id)
                        }
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(info.name, color = Fur.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        val desc = siteDesc(info)
                        if (!desc.isNullOrBlank()) {
                            Text(desc, color = Fur.faint, fontSize = 10.sp, modifier = Modifier.padding(top = 1.dp))
                        }
                    }
                    if (multiSelect) {
                        if (selected) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = "已选中", tint = color, modifier = Modifier.size(18.dp))
                        } else {
                            Box(Modifier.size(18.dp).clip(CircleShape).border(1.dp, Fur.lineStrong, CircleShape))
                        }
                    } else if (selected) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = "当前站点", tint = color, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Fur.faint, modifier = Modifier.size(18.dp))
                    }
                }
            }
            if (clearLabel != null && onClearSites != null) {
                val (clearInteraction, clearScale) = rememberMePress(0.97f)
                Row(
                    Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth()
                        .graphicsLayer {
                            scaleX = clearScale
                            scaleY = clearScale
                        }
                        .meGlass(RoundedCornerShape(12.dp), accent = Fur.accent2, glow = 0.45f)
                        .clickable(interactionSource = clearInteraction, indication = null, onClick = onClearSites)
                        .padding(horizontal = 13.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        clearLabel,
                        color = Fur.accent2,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(14.dp))
                }
            }
            if (quickTabs.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color.Transparent, Fur.line, Color.Transparent),
                            ),
                        ),
                )
                Spacer(Modifier.height(10.dp))
                SearchBlockLabel("快捷入口")
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    quickTabs.forEach { (label, route) ->
                        MeGlassChip(
                            label = label,
                            accent = Fur.accent,
                            fontSize = 12.sp,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            leading = {
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(Fur.accent2),
                                )
                            },
                            onClick = { onQuickTab(route) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            val (settingsInteraction, settingsScale) = rememberMePress(0.97f)
            Row(
                Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = settingsScale
                        scaleY = settingsScale
                    }
                    .fhFaintGlow(Fur.accent, corner = 16)
                    .fhDarkGlass(RoundedCornerShape(16.dp), accent = Fur.accent, strong = false)
                    .clickable(interactionSource = settingsInteraction, indication = null, onClick = onOpenSettings)
                    .padding(horizontal = 13.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(28.dp)
                        .meGlass(RoundedCornerShape(9.dp), accent = Fur.accent, glow = 0.5f),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text("设置", color = Fur.text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = Fur.faint, modifier = Modifier.size(17.dp))
            }
        }
    }
}

/** 站点能力描述：「插画」/「插画 + 小说」。 */
internal fun siteCapsText(siteInfo: SiteInfo): String {
    val novel = siteInfo.caps.contains("NOVEL")
    return if (novel) "插画 + 小说" else "插画"
}
