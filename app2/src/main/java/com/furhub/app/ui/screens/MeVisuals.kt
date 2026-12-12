// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.furhub.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.ui.theme.Fur
import com.furhub.core.SiteInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged

// ─────────────────────────────────────────────────────────────────────────────
// Me* / Novel* 页面共用的「毛玻璃 + 动效」工具（不碰共享 ui/components）
//
// 设计目标：60fps —— 不用 Modifier.blur / RenderEffect，全部用双层渐变 + 细高光边
// + 主色淡光晕模拟毛玻璃；按压回弹用 spring，位移/透明度都在 graphicsLayer 里完成。
// ─────────────────────────────────────────────────────────────────────────────

private val MePressSpring = spring<Float>(stiffness = 720f, dampingRatio = 0.52f)

/** 顶栏/页面公共渐隐时长。 */
private const val ME_BAR_FADE_MS = 220

/** 列表顶部「隐藏标题」的滚动阈值（px 级 offset + 首个可见 item）。 */
private const val ME_BAR_TOP_OFFSET = 96

/**
 * 半透明毛玻璃底：
 * 1) 双层线性渐变（顶部亮、底部暗）；
 * 2) 顶部主色径向淡光晕；
 * 3) 1dp 渐变高光描边。
 * @param tint 高光颜色：暗色页面用白，浅色阅读主题传 theme.fg（变成深色玻璃）
 */
internal fun Modifier.meGlass(
    shape: RoundedCornerShape,
    accent: Color = Fur.accent,
    tint: Color = Color.White,
    glow: Float = 0.6f,
    strong: Boolean = false,
): Modifier = this
    .clip(shape)
    .drawBehind {
        val topAlpha = if (strong) 0.17f else 0.10f
        val bottomAlpha = if (strong) 0.06f else 0.035f
        drawRect(
            Brush.linearGradient(
                colors = listOf(tint.copy(alpha = topAlpha), tint.copy(alpha = bottomAlpha * 0.55f), tint.copy(alpha = bottomAlpha)),
                start = Offset.Zero,
                end = Offset(size.width, size.height),
            ),
        )
        drawRect(
            Brush.verticalGradient(
                listOf(Color.Transparent, Color.Black.copy(alpha = if (strong) 0.20f else 0.14f)),
            ),
        )
        if (glow > 0f) {
            val radius = size.maxDimension * 0.95f
            val center = Offset(size.width * 0.16f, 0f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.17f * glow), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
        }
    }
    .border(
        1.dp,
        Brush.linearGradient(
            listOf(tint.copy(alpha = 0.34f), tint.copy(alpha = 0.06f), accent.copy(alpha = 0.32f)),
        ),
        shape,
    )

/**
 * 顶部悬浮栏底：暗化遮罩 + 双层渐变 + 底部高光细线 + 主色淡光晕（模拟暗色毛玻璃）。
 * @param dark 暗化程度：页面在顶部时 ~0.58，滚出后 ~0.80（更遮内容、保证按钮可读）
 */
internal fun Modifier.meTopBarGlass(
    shape: RoundedCornerShape,
    accent: Color = Fur.accent,
    base: Color = Fur.bg,
    tint: Color = Color.White,
    dark: Float = 0.62f,
    glow: Float = 0.85f,
): Modifier = this
    .clip(shape)
    .drawBehind {
        drawRect(base.copy(alpha = dark.coerceIn(0f, 1f)))
        drawRect(
            Brush.verticalGradient(
                listOf(tint.copy(alpha = 0.10f), tint.copy(alpha = 0.03f), Color.Black.copy(alpha = 0.16f)),
            ),
        )
        if (glow > 0f) {
            val radius = size.maxDimension * 0.8f
            val center = Offset(size.width * 0.88f, 0f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.20f * glow), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
        }
        drawRect(
            Brush.horizontalGradient(
                listOf(Color.Transparent, tint.copy(alpha = 0.34f), Color.Transparent),
            ),
            topLeft = Offset(0f, size.height - 1.5f),
            size = Size(size.width, 1.5f),
        )
    }
    .border(
        1.dp,
        Brush.linearGradient(
            listOf(tint.copy(alpha = 0.26f), Color.Transparent, accent.copy(alpha = 0.30f)),
        ),
        shape,
    )

/** 主色流光扫过（选中 chip / 主按钮）：与「我的」页分段选中流光同款。 */
@Composable
internal fun meFlowHighlight(
    accent: Color,
    shape: RoundedCornerShape,
    enabled: Boolean = true,
): Modifier {
    if (!enabled) return Modifier
    val flow by rememberInfiniteTransition(label = "me-flow").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
        label = "me-flow-x",
    )
    return Modifier
        .clip(shape)
        .drawBehind {
            val band = size.width * 0.55f
            val x = -band + (size.width + band * 2f) * flow
            drawRect(
                Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, accent.copy(alpha = 0.32f), Color.Transparent),
                    startX = x,
                    endX = x + band,
                ),
                topLeft = Offset(x, 0f),
                size = Size(band, size.height),
            )
        }
}

/** 按压回弹 + 轻震动：返回 interactionSource 与当前缩放，交给 graphicsLayer 使用。 */
@Composable
internal fun rememberMePress(pressedScale: Float = 0.95f): Pair<MutableInteractionSource, Float> {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) pressedScale else 1f, MePressSpring, label = "me-press")
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(pressed) {
        if (pressed) runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
    }
    return interaction to scale
}

// ─────────────────────────────────────────────────────────────────────────────
// 毛玻璃 Chip / 图标按钮 / 站点胶囊
// ─────────────────────────────────────────────────────────────────────────────

/** 毛玻璃 Chip：可点击（带按压回弹+震动）或纯展示（onClick = null）。 */
@Composable
internal fun MeGlassChip(
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    accent: Color = Fur.accent,
    tint: Color = Color.White,
    textColor: Color? = null,
    fontSize: TextUnit = 11.sp,
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
    leading: (@Composable RowScope.() -> Unit)? = null,
    /** 主色流光扫过（主按钮 / 选中项用，与「我的」页分段流光同款） */
    flow: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val (interaction, scale) = rememberMePress(0.93f)
    Row(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .heightIn(min = 30.dp)
            .meGlass(RoundedCornerShape(50), accent = accent, tint = tint, strong = selected)
            .then(meFlowHighlight(accent, RoundedCornerShape(50), enabled = flow))
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        leading?.invoke(this)
        Text(
            label,
            color = textColor ?: if (selected) Fur.text else Fur.dim,
            fontSize = fontSize,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/** 毛玻璃圆形图标按钮（返回 / 刷新 / 更多等）。 */
@Composable
internal fun MeGlassIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Int = 38,
    accent: Color = Fur.accent,
    tint: Color = Color.White,
    iconTint: Color = Fur.text,
    enabled: Boolean = true,
) {
    val (interaction, scale) = rememberMePress(0.90f)
    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .size(size.dp)
            .meGlass(CircleShape, accent = accent, tint = tint, glow = 0.45f)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription,
            tint = if (enabled) iconTint else iconTint.copy(alpha = 0.35f),
            modifier = Modifier.size((size * 0.48f).dp),
        )
    }
}

/** 毛玻璃站点胶囊：外观与共享 SitePill 对齐，但换成双层渐变+高光边+淡光晕。 */
@Composable
internal fun MeGlassSitePill(
    siteInfo: SiteInfo?,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    showDot: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val color = Fur.siteColor(siteInfo?.color)
    val (interaction, scale) = rememberMePress(0.94f)
    Row(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .meGlass(
                RoundedCornerShape(50),
                accent = if (siteInfo != null) color else Fur.accent,
                strong = selected,
            )
            .then(
                meFlowHighlight(
                    if (siteInfo != null) color else Fur.accent,
                    RoundedCornerShape(50),
                    enabled = selected,
                ),
            )
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showDot && siteInfo != null) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        }
        Text(
            siteInfo?.name ?: "全部",
            color = if (selected) Fur.text else Fur.dim,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 毛玻璃分段控件（选中项带流光）
// ─────────────────────────────────────────────────────────────────────────────

internal data class MeSegItem(
    val label: String,
    val icon: ImageVector? = null,
    /** 徽标数字（>0 时展示），如收藏数量 */
    val badge: Int = 0,
)

/**
 * 毛玻璃分段控件：等宽选项，选中项有主色流光扫过 + 高光边，点击带按压回弹与震动。
 * 阅读器里传 tint = theme.fg / accent = theme.accent 即可适配浅色主题。
 */
@Composable
internal fun MeGlassSegment(
    items: List<MeSegItem>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = Fur.accent,
    tint: Color = Color.White,
    textSelected: Color = Fur.text,
    textIdle: Color = Fur.faint,
    compact: Boolean = false,
) {
    val flow by rememberInfiniteTransition(label = "seg-flow").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1900, easing = LinearEasing), RepeatMode.Restart),
        label = "seg-flow-x",
    )
    Row(
        modifier
            .fillMaxWidth()
            .meGlass(RoundedCornerShape(14.dp), accent = accent, tint = tint, glow = 0.5f)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items.forEachIndexed { index, item ->
            val active = index == selected
            val (interaction, scale) = rememberMePress(0.94f)
            Box(
                Modifier
                    .weight(1f)
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .heightIn(min = if (compact) 34.dp else 40.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .then(
                        if (active) {
                            Modifier
                                .background(tint.copy(alpha = 0.10f))
                                .drawBehind {
                                    // 选中流光：一道主色亮带从左向右扫过
                                    val bandW = size.width * 0.45f
                                    val x = -bandW + (size.width + bandW * 2) * flow
                                    val radius = size.height * 0.8f
                                    drawCircle(
                                        brush = Brush.radialGradient(
                                            colors = listOf(accent.copy(alpha = 0.30f), Color.Transparent),
                                            center = Offset(x + bandW / 2f, size.height / 2f),
                                            radius = radius,
                                        ),
                                        radius = radius,
                                        center = Offset(x + bandW / 2f, size.height / 2f),
                                    )
                                    drawRect(
                                        Brush.horizontalGradient(
                                            colors = listOf(Color.Transparent, accent.copy(alpha = 0.55f), Color.Transparent),
                                            startX = x,
                                            endX = x + bandW,
                                        ),
                                        topLeft = Offset(x, size.height - 1.5f),
                                        size = androidx.compose.ui.geometry.Size(bandW, 1.5f),
                                    )
                                }
                        } else {
                            Modifier
                        },
                    )
                    .border(
                        1.dp,
                        if (active) tint.copy(alpha = 0.22f) else Color.Transparent,
                        RoundedCornerShape(11.dp),
                    )
                    .clickable(interactionSource = interaction, indication = null) { onSelect(index) },
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    item.icon?.let { icon ->
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = if (active) textSelected else textIdle,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        if (item.badge > 0) "${item.label} ${item.badge}" else item.label,
                        color = if (active) textSelected else textIdle,
                        fontSize = if (compact) 11.sp else 11.5.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 悬浮透明顶栏 + 滚动渐隐
// ─────────────────────────────────────────────────────────────────────────────

/**
 * 顶部悬浮栏（对齐 native-a3 的 FrostedTopBar 方案）：
 * - 背景层单独用 alpha 随显隐 1→0 淡出（tween 240），不留常驻暗条；
 * - 高度随显隐 52dp → 44dp 收缩；
 * - 固定三槽：leading 永远左、标题槽 weight(1f) 恒定、actions 永远右，
 *   只有标题文字做 AnimatedVisibility（渐隐+上移），任何滚动位置按钮都不移动；
 * - 状态栏 inset 由本组件自己处理。
 */
@Composable
internal fun MeTopFadeBar(
    title: String,
    visible: Boolean,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    accent: Color = Fur.accent,
    tint: Color = Color.White,
    base: Color = Fur.bg,
    dark: Float = 0.80f,
    glow: Float = 0.9f,
    actions: @Composable RowScope.() -> Unit = {},
) {
    MeTopFadeBar(
        visible = visible,
        modifier = modifier,
        leading = leading,
        titleContent = {
            Column {
                Text(
                    title,
                    color = Fur.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle != null) {
                    Text(
                        subtitle,
                        color = Fur.faint,
                        fontSize = 9.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        actions = actions,
        accent = accent,
        tint = tint,
        base = base,
        dark = dark,
        glow = glow,
    )
}

/**
 * 顶栏核心实现（通用版本，阅读器用它传自定义标题）。
 * 固定三槽 + 背景随显隐淡出 + 高度 52→44 收缩。
 */
@Composable
internal fun MeTopFadeBar(
    visible: Boolean,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    titleContent: @Composable () -> Unit,
    accent: Color = Fur.accent,
    tint: Color = Color.White,
    base: Color = Fur.bg,
    dark: Float = 0.80f,
    glow: Float = 0.9f,
    expandedHeight: Dp = 52.dp,
    collapsedHeight: Dp = 44.dp,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val contentHeight by animateDpAsState(
        targetValue = if (visible) expandedHeight else collapsedHeight,
        animationSpec = tween(220),
        label = "me-topbar-height",
    )
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // 背景玻璃跟随显隐一起淡出：收起时高度收缩且渐变到透明，不留常驻暗条
    val surfaceAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(240),
        label = "me-topbar-alpha",
    )
    Box(
        modifier
            .fillMaxWidth()
            .height(statusTop + contentHeight),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = surfaceAlpha }
                .meTopBarGlass(
                    shape = RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp),
                    accent = accent,
                    base = base,
                    tint = tint,
                    dark = dark,
                    glow = glow,
                ),
        )
        // 固定槽位：leading 恒在左、title 槽 weight(1f) 恒定、actions 恒在右。
        Row(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .height(contentHeight)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box { leading?.invoke() }
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedVisibility(
                    visible = visible,
                    enter = fadeIn(tween(220)) +
                        slideInVertically(tween(260)) { height -> -height / 3 },
                    exit = fadeOut(tween(140)) +
                        slideOutVertically(tween(200)) { height -> -height / 3 },
                ) {
                    titleContent()
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                actions()
            }
        }
    }
}


/** 列表页顶栏显隐：滚出顶部后隐藏标题，往回滚或回到顶部时显示。 */
@Composable
internal fun rememberMeBarVisible(listState: LazyListState): Boolean {
    // 初始可见性跟随当前滚动位置（从详情返回时可能已经在中段）
    var visible by remember {
        mutableStateOf(listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset < ME_BAR_TOP_OFFSET)
    }
    LaunchedEffect(listState) {
        var lastIndex = listState.firstVisibleItemIndex
        var lastOffset = listState.firstVisibleItemScrollOffset
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (index, offset) ->
                val atTop = index == 0 && offset < ME_BAR_TOP_OFFSET
                val movedDown = index > lastIndex || (index == lastIndex && offset > lastOffset + 2)
                val movedUp = index < lastIndex || (index == lastIndex && offset < lastOffset - 2)
                when {
                    atTop -> visible = true
                    movedDown -> visible = false
                    movedUp -> visible = true
                }
                lastIndex = index
                lastOffset = offset
            }
    }
    return visible
}

/** 瀑布流（站点收藏）页顶栏显隐。 */
@Composable
internal fun rememberMeBarVisible(gridState: LazyStaggeredGridState): Boolean {
    var visible by remember {
        mutableStateOf(gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset < ME_BAR_TOP_OFFSET)
    }
    LaunchedEffect(gridState) {
        var lastIndex = gridState.firstVisibleItemIndex
        var lastOffset = gridState.firstVisibleItemScrollOffset
        snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (index, offset) ->
                val atTop = index == 0 && offset < ME_BAR_TOP_OFFSET
                val movedDown = index > lastIndex || (index == lastIndex && offset > lastOffset + 2)
                val movedUp = index < lastIndex || (index == lastIndex && offset < lastOffset - 2)
                when {
                    atTop -> visible = true
                    movedDown -> visible = false
                    movedUp -> visible = true
                }
                lastIndex = index
                offset.let { lastOffset = it }
            }
    }
    return visible
}

// ─────────────────────────────────────────────────────────────────────────────
// 卡片入场错落入场 / 毛玻璃卡片
// ─────────────────────────────────────────────────────────────────────────────

/** 列表卡片错落入场：延迟 = (index % 8) * 26ms，淡入 + 上浮；滚动回来不重播。 */
@Composable
internal fun MeEntryReveal(index: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!shown) {
            delay((index % 8) * 26L)
            shown = true
        }
    }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(240), label = "me-entry-alpha")
    val rise by animateFloatAsState(if (shown) 0f else 26f, tween(320), label = "me-entry-rise")
    Box(modifier.graphicsLayer { this.alpha = alpha; translationY = rise }) { content() }
}

/** 毛玻璃卡片容器（可点击：按压回弹 + 轻震动）。 */
@Composable
internal fun MeGlassCard(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(18.dp),
    accent: Color = Fur.accent,
    tint: Color = Color.White,
    glow: Float = 0.55f,
    strong: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val (interaction, scale) = rememberMePress(0.97f)
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .meGlass(shape, accent = accent, tint = tint, glow = glow, strong = strong)
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)
                } else {
                    Modifier
                },
            ),
        content = content,
    )
}
