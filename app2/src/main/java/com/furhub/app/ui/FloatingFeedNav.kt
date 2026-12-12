// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.ui.theme.Fur
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// ============================================================
//  悬浮「上一个 / 下一个」胶囊（详情页翻作品；小说阅读器翻章节复用）
//
//  设计：
//   - 长胶囊竖向布局：▲ / 进度「2/45」/ ▼，半透明毛玻璃底 + 细白边，
//     外圈 Canvas 径向渐变主色光晕（发光感）；
//   - 可拖动：拖动时跟随手指，松手自动吸附到「离得最近的左/右边缘」，
//     吸附用 Animatable + spring（bouncy，Q 弹回弹）；
//   - 箭头可用时高亮、不可用置灰；点按有缩放回弹 + 轻震动；
//   - 位置状态可外部传入 [FloatingNavPillState] 复用（详情页翻页重建内容时胶囊不跳位）。
// ============================================================

/** 悬浮胶囊的位置状态：可在页面重建/详情翻页时复用，避免胶囊位置重置。 */
@Stable
class FloatingNavPillState internal constructor() {
    internal var size by mutableStateOf(IntSize.Zero)
    internal var placed = false
    internal val offsetX = Animatable(0f)
    internal val offsetY = Animatable(0f)
}

@Composable
fun rememberFloatingNavPillState(): FloatingNavPillState = remember { FloatingNavPillState() }

/**
 * 悬浮翻页胶囊。
 *
 * @param canPrev 是否还有上一个；false 时 ▲ 置灰不可点
 * @param canNext 是否还有下一个；false 时 ▼ 置灰不可点
 * @param onPrev / [onNext] 点按回调
 * @param modifier 应用在漂浮层（会 fillMaxSize 铺满父容器；建议直接交给全屏 Box）
 * @param label 进度文案，如 "2/45"；null 时只显示箭头
 * @param accent 主色（光晕 / 箭头高亮）
 * @param state 位置状态；阅读器/详情页翻页重建时传入同一个即可保持位置
 */
@Composable
fun FloatingNavPill(
    canPrev: Boolean,
    canNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    accent: Color = Fur.accent,
    state: FloatingNavPillState = rememberFloatingNavPillState(),
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val boundsW = with(density) { maxWidth.toPx() }
        val boundsH = with(density) { maxHeight.toPx() }
        val margin = with(density) { 10.dp.toPx() }
        val scope = rememberCoroutineScope()
        val pillSize = state.size
        val maxX = (boundsW - pillSize.width - margin).coerceAtLeast(margin)
        val maxY = (boundsH - pillSize.height - margin).coerceAtLeast(margin)

        // 首次测量后放在右侧居中；旋转/尺寸变化后把位置夹回屏幕内，保证不会飘出屏幕
        LaunchedEffect(boundsW, boundsH, pillSize) {
            if (pillSize == IntSize.Zero) return@LaunchedEffect
            if (!state.placed) {
                state.placed = true
                state.offsetX.snapTo(maxX)
                state.offsetY.snapTo(((boundsH - pillSize.height) / 2f).coerceIn(margin, maxY))
            } else {
                state.offsetX.snapTo(state.offsetX.value.coerceIn(margin, maxX))
                state.offsetY.snapTo(state.offsetY.value.coerceIn(margin, maxY))
            }
        }

        Box(
            Modifier
                .offset { IntOffset(state.offsetX.value.roundToInt(), state.offsetY.value.roundToInt()) }
                .onSizeChanged { size -> state.size = size }
                .pointerInput(pillSize, boundsW, boundsH) {
                    if (pillSize == IntSize.Zero) return@pointerInput
                    detectDragGestures(
                        onDragEnd = {
                            // 松手吸附：按「离左/右哪边近」吸附到最近边缘，spring bouncy 回弹
                            val left = state.offsetX.value + pillSize.width / 2f < boundsW / 2f
                            val target = if (left) margin else maxX
                            scope.launch {
                                state.offsetX.animateTo(
                                    targetValue = target,
                                    animationSpec = spring(
                                        dampingRatio = 0.34f,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                )
                            }
                        },
                    ) { change, dragAmount ->
                        change.consume()
                        scope.launch {
                            state.offsetX.snapTo(
                                (state.offsetX.value + dragAmount.x).coerceIn(margin, maxX),
                            )
                            state.offsetY.snapTo(
                                (state.offsetY.value + dragAmount.y).coerceIn(margin, maxY),
                            )
                        }
                    }
                },
        ) {
            Column(
                Modifier
                    .drawBehind {
                        // 外圈主色光晕：Canvas 径向渐变（发光感），画在胶囊底下、允许溢出胶囊边界
                        val glowRadius = size.maxDimension * 0.85f
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    accent.copy(alpha = 0.40f),
                                    accent.copy(alpha = 0.12f),
                                    Color.Transparent,
                                ),
                                center = center,
                                radius = glowRadius,
                            ),
                            radius = glowRadius,
                            center = center,
                        )
                    }
                    .clip(RoundedCornerShape(50))
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xCC221B3E), Color(0xB30C0917)),
                        ),
                    )
                    .border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(50))
                    .padding(horizontal = 7.dp, vertical = 9.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                FloatingNavArrow(up = true, enabled = canPrev, accent = accent, onClick = onPrev)
                if (!label.isNullOrBlank()) {
                    Text(
                        label,
                        color = Fur.dim,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(
                        Modifier
                            .width(18.dp)
                            .height(1.dp)
                            .background(Color(0x33FFFFFF)),
                    )
                }
                FloatingNavArrow(up = false, enabled = canNext, accent = accent, onClick = onNext)
            }
        }
    }
}

/** 胶囊里的单个箭头：点按缩放回弹 + 轻震动；不可用时置灰禁用。 */
@Composable
private fun FloatingNavArrow(
    up: Boolean,
    enabled: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.76f else 1f,
        animationSpec = spring(dampingRatio = 0.4f, stiffness = 900f),
        label = "floatingNavArrow",
    )
    val haptics = LocalHapticFeedback.current
    val tint = if (enabled) accent else Fur.faint.copy(alpha = 0.42f)
    Box(
        Modifier
            .size(40.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(if (enabled) accent.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
                runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (up) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = if (up) "上一个作品" else "下一个作品",
            tint = tint,
            modifier = Modifier.size(23.dp),
        )
    }
}
