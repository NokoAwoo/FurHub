// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.frosted

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.furhub.app.ui.theme.Fur

/**
 * 真·毛玻璃（backdrop blur，Compose 1.7 GraphicsLayer 方案）。
 *
 * 原理：不截图。由 [FrostedGlassHost] 在**每帧绘制背景内容时**把背景录进一个
 * [GraphicsLayer]（same-layer，滚动时背后画面实时跟着变），[FrostedSurface] 再用
 * `drawLayer()` 把该 layer 平移到自己所在位置、裁剪到自身范围并叠加 BlurEffect，
 * 得到真正的磨砂模糊 + 暗化 + 高光边 + 主色淡光晕。
 *
 * 降级策略：
 * - Android < 12（API 31）没有 RenderEffect：`BlurEffect.isSupported()` 为 false，
 *   自动降级为多层暗化渐变（观感接近，不会崩）；
 * - 没有 [FrostedGlassHost] 提供的背景 layer 时同样走渐变降级；
 * - 所有绘制包在 runCatching 里，异常时当帧回退到渐变，页面不受影响。
 */
val LocalFrostedBackdrop = staticCompositionLocalOf<GraphicsLayer?> { null }

/** 供自定义场景使用：拿到一个可被 [FrostedGlassHost] 复用的 graphics layer。 */
@Composable
fun rememberFrostedBackdropLayer(): GraphicsLayer = rememberGraphicsLayer()

/**
 * 把当前节点的绘制内容录进 [layer]（用于 [FrostedGlassHost] 的背景槽位）。
 * 只在自定义 Host 时使用；一般直接用 [FrostedGlassHost] 即可。
 */
fun Modifier.frostedBackdrop(layer: GraphicsLayer): Modifier = drawWithContent {
    runCatching {
        layer.record(
            density = this,
            layoutDirection = layoutDirection,
            size = IntSize(size.width.toInt(), size.height.toInt()),
        ) {
            this@drawWithContent.drawContent()
        }
    }
    drawContent()
}

/**
 * 磨砂玻璃宿主：把屏幕内容拆成「背景槽（会被录进 layer）」与「前景槽（顶栏等磨砂面板）」。
 * 背景槽只画一次；前景里的 [FrostedSurface] 通过 [LocalFrostedBackdrop] 取到背景 layer 做实时模糊。
 */
@Composable
fun FrostedGlassHost(
    modifier: Modifier = Modifier,
    background: @Composable BoxScope.() -> Unit,
    foreground: @Composable BoxScope.() -> Unit,
) {
    val layer = rememberGraphicsLayer()
    CompositionLocalProvider(LocalFrostedBackdrop provides layer) {
        Box(modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .frostedBackdrop(layer),
            ) {
                background()
            }
            foreground()
        }
    }
}

/**
 * 磨砂玻璃面板：实时模糊「背后」的内容 + 暗化遮罩 + 细高光边 + 主色淡光晕。
 *
 * @param blurRadius 模糊半径（API31+ 生效，18dp 观感接近 iOS 毛玻璃）
 * @param dim 暗化遮罩透明度（0.25~0.35 观感最好）
 * @param shape 面板形状（默认矩形；顶栏可传底边圆角）
 */
@Composable
fun FrostedSurface(
    modifier: Modifier = Modifier,
    blurRadius: Dp = 18.dp,
    dim: Float = 0.32f,
    shape: Shape = RectangleShape,
    content: @Composable BoxScope.() -> Unit,
) {
    val layer = LocalFrostedBackdrop.current
    val density = LocalDensity.current
    var positionInRoot by remember { mutableStateOf(Offset.Zero) }
    val blurPx = with(density) { blurRadius.toPx() }
    // 只在 API31+ 且 BlurEffect 受支持时启用真模糊，否则 null → 走渐变降级
    val blurEffect = remember(blurPx) {
        runCatching {
            if (blurPx > 0.5f) {
                BlurEffect(blurPx, blurPx, TileMode.Clamp).takeIf { it.isSupported() }
            } else {
                null
            }
        }.getOrNull()
    }
    Box(
        modifier
            .onGloballyPositioned { positionInRoot = it.positionInRoot() }
            .clip(shape)
            .drawWithContent {
                var blurred = false
                if (layer != null && blurEffect != null) {
                    blurred = runCatching {
                        layer.renderEffect = blurEffect
                        // layer 内容记录于根坐标，需平移回本面板位置
                        clipRect(0f, 0f, size.width, size.height) {
                            translate(-positionInRoot.x, -positionInRoot.y) {
                                drawLayer(layer)
                            }
                        }
                        true
                    }.getOrDefault(false)
                }
                if (!blurred) {
                    // 降级：多层暗化渐变（观感接近毛玻璃）
                    drawRect(
                        Brush.verticalGradient(
                            listOf(Color(0xE6141220), Color(0xD9181628), Color(0xCC0E0C18)),
                        ),
                    )
                }
                // 暗化遮罩（让上方文字/按钮在亮图上也清晰）
                drawRect(Color.Black.copy(alpha = dim.coerceIn(0f, 0.7f)))
                // 主色淡光晕（右上角）
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Fur.accent.copy(alpha = 0.16f), Color.Transparent),
                        center = Offset(size.width * 0.82f, 0f),
                        radius = size.width * 0.9f,
                    ),
                    radius = size.width * 0.9f,
                    center = Offset(size.width * 0.82f, 0f),
                )
                // 细高光边：上缘微亮、下缘高光分割线
                drawLine(
                    Color(0x26FFFFFF),
                    Offset(0f, 0.5f),
                    Offset(size.width, 0.5f),
                    strokeWidth = 1.dp.toPx(),
                )
                drawLine(
                    Color(0x5EFFFFFF),
                    Offset(0f, size.height - 0.5f),
                    Offset(size.width, size.height - 0.5f),
                    strokeWidth = 1.dp.toPx(),
                )
                drawContent()
            },
        content = content,
    )
}

/**
 * 磨砂悬浮顶栏（发现页 / 搜索页 / 关注页共用）：
 * - 底色为 [FrostedSurface]（真模糊 + 暗化 + 高光边 + 主色光晕）；
 * - 滚动隐藏时**只有标题/副标题渐隐上移**，左右按钮保持不动；
 * - 高度随显隐轻微收缩（默认 56dp → 44dp），状态栏 inset 由本组件自己处理。
 */
@Composable
fun FrostedTopBar(
    visible: Boolean,
    modifier: Modifier = Modifier,
    expandedContentHeight: Dp = 52.dp,
    collapsedContentHeight: Dp = 44.dp,
    blurRadius: Dp = 18.dp,
    leading: @Composable () -> Unit = {},
    title: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val contentHeight by animateDpAsState(
        targetValue = if (visible) expandedContentHeight else collapsedContentHeight,
        animationSpec = tween(220),
        label = "frosted-topbar-height",
    )
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // 背景玻璃跟随显隐一起淡出：收回时 52→44dp 且渐变到透明，不留一条常驻暗条
    val surfaceAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(240),
        label = "frosted-topbar-alpha",
    )
    val dim by animateFloatAsState(
        targetValue = if (visible) 0.30f else 0.36f,
        animationSpec = tween(240),
        label = "frosted-topbar-dim",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(statusTop + contentHeight),
    ) {
        // 只有背景层随可见性渐隐；按钮本身自带玻璃质感，始终可见
        FrostedSurface(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = surfaceAlpha },
            blurRadius = blurRadius,
            dim = dim,
            shape = RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp),
        ) {}
        // 固定槽位：leading 永远在左、actions 永远在右、title 占中间 weight(1f)；
        // 标题隐藏时槽位不变，避免按钮在布局上跑到另一侧。
        Row(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .height(contentHeight)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            Box { leading() }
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
                    title()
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
