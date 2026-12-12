// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.ui.theme.Fur
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

// ============================================================
//  详情页互动按钮动效（收藏 / 赞踩 / 分享 / 保存原图）
//
//  设计约束（60fps）：
//   - 触发动效一律用 Animatable，静止时零开销；
//   - 持续动画只有「保存中」的进度环一个 infiniteTransition；
//   - 粒子/光环/对勾全部走 Canvas 的 draw 阶段读状态，只触发重绘不触发重组；
//   - 缩放走 graphicsLayer（draw 阶段），不做每帧测量。
// ============================================================

/** 保存原图按钮的阶段：驱动下载进度环 / 对勾 / 失败重试的视觉。 */
internal enum class PostSaveState { IDLE, SAVING, DONE, FAILED }

private val BURST_COLORS = arrayOf(
    Fur.pink,
    Fur.accent2,
    Color(0xFFFFE6F6),
    Color(0xFFB9A6FF),
)

private val SHARE_GREEN = Fur.green
private val SAVE_GREEN = Fur.green

// ----------------------------------------------------------------------------
//  通用按压回弹
// ----------------------------------------------------------------------------

/** 按下缩小、松开弹回；返回 draw 阶段可读的缩放值。 */
@Composable
private fun rememberPressScale(
    interaction: MutableInteractionSource,
    pressedScale: Float = 0.92f,
): Float {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.42f, stiffness = 900f),
        label = "postPressScale",
    )
    return scale
}

// ----------------------------------------------------------------------------
//  粒子 / 光环 / 对勾 Canvas 绘制（全部在 draw 阶段读进度，避免每帧重组）
// ----------------------------------------------------------------------------

/** 粒子参数一次算好复用，绘制时不分配。 */
private class BurstSpec private constructor(
    val count: Int,
    val angle: FloatArray,
    val speed: FloatArray,
    val radius: FloatArray,
) {
    companion object {
        fun create(count: Int): BurstSpec {
            val rnd = Random(0x5F3759DF)
            val angle = FloatArray(count)
            val speed = FloatArray(count)
            val radius = FloatArray(count)
            for (i in 0 until count) {
                angle[i] = if (i == 0) 0f else rnd.nextFloat() * 6.2831855f
                speed[i] = 0.55f + rnd.nextFloat() * 0.75f
                radius[i] = 2f + rnd.nextFloat() * 2.6f
            }
            return BurstSpec(count, angle, speed, radius)
        }
    }
}

/** 收藏成功：扩散光环 + 粒子 burst。 */
@Composable
private fun BurstOverlay(progress: () -> Float, modifier: Modifier = Modifier) {
    val spec = remember { BurstSpec.create(12) }
    Canvas(modifier) {
        val p = progress()
        if (p <= 0.001f || p >= 0.999f) return@Canvas
        val fade = 1f - p
        val cx = size.width / 2f
        val cy = size.height * 0.46f
        val reach = size.maxDimension
        drawCircle(
            color = BURST_COLORS[0].copy(alpha = 0.42f * fade),
            radius = reach * (0.16f + 0.60f * p),
            center = Offset(cx, cy),
            style = Stroke(width = 2.4f * fade + 0.4f),
        )
        drawCircle(
            color = BURST_COLORS[1].copy(alpha = 0.30f * fade),
            radius = reach * (0.10f + 0.42f * p),
            center = Offset(cx, cy),
            style = Stroke(width = 1.6f * fade + 0.3f),
        )
        for (i in 0 until spec.count) {
            val dist = reach * 0.66f * spec.speed[i] * p
            val lift = reach * 0.20f * p * p
            val x = cx + cos(spec.angle[i]) * dist
            val y = cy + sin(spec.angle[i]) * dist - lift
            drawCircle(
                color = BURST_COLORS[i % BURST_COLORS.size].copy(alpha = fade),
                radius = spec.radius[i] * (1.2f - 0.5f * p),
                center = Offset(x, y),
            )
        }
    }
}

/** 选中态：两圈向外扩散的光环。 */
@Composable
private fun PulseOverlay(progress: () -> Float, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val p = progress().coerceIn(0f, 1f)
        if (p <= 0.001f || p >= 0.999f) return@Canvas
        val fade = 1f - p
        val cx = size.width / 2f
        val cy = size.height / 2f
        val base = size.minDimension * 0.5f
        drawCircle(
            color = color.copy(alpha = 0.45f * fade),
            radius = base * (0.5f + 1.15f * p),
            center = Offset(cx, cy),
            style = Stroke(width = 2f * fade + 0.5f),
        )
        drawCircle(
            color = color.copy(alpha = 0.22f * fade),
            radius = base * (0.35f + 0.90f * p),
            center = Offset(cx, cy),
            style = Stroke(width = 1.2f * fade + 0.4f),
        )
    }
}

/** 成功对勾：按进度描边（PathMeasure 分段），progress 0→1 画完。 */
@Composable
private fun AnimatedCheck(
    progress: () -> Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val path = remember { Path() }
    val segment = remember { Path() }
    val measure = remember { PathMeasure() }
    Canvas(modifier) {
        val p = progress().coerceIn(0f, 1f)
        if (p <= 0f) return@Canvas
        path.reset()
        path.moveTo(size.width * 0.22f, size.height * 0.54f)
        path.lineTo(size.width * 0.42f, size.height * 0.75f)
        path.lineTo(size.width * 0.80f, size.height * 0.27f)
        measure.setPath(path, false)
        segment.reset()
        measure.getSegment(0f, measure.length * p, segment, true)
        drawPath(
            path = segment,
            color = color,
            style = Stroke(
                width = (size.minDimension * 0.15f).coerceAtLeast(1.8f),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

/** 「保存中」的转圈进度弧。 */
@Composable
private fun SweepArc(modifier: Modifier, color: Color = Fur.accent2) {
    val transition = rememberInfiniteTransition(label = "postSaveArc")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing)),
        label = "postSaveArcAngle",
    )
    val sweep by transition.animateFloat(
        initialValue = 70f,
        targetValue = 230f,
        animationSpec = infiniteRepeatable(tween(760, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "postSaveArcSweep",
    )
    Canvas(modifier) {
        val stroke = 2.dp.toPx()
        drawArc(
            color = Color(0x33FFFFFF),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            style = Stroke(stroke),
        )
        drawArc(
            color = color,
            startAngle = angle,
            sweepAngle = sweep,
            useCenter = false,
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}

// ----------------------------------------------------------------------------
//  一次性对勾反馈（分享成功 / 已唤起分享面板）
// ----------------------------------------------------------------------------

@Stable
internal class CheckFeedback internal constructor(
    private val anim: Animatable<Float, AnimationVector1D>,
    private val scope: CoroutineScope,
) {
    var visible by mutableStateOf(false)
        private set

    /** 对勾描边进度（0..1）。 */
    val progress: Float get() = anim.value

    private var job: Job? = null

    fun fire() {
        job?.cancel()
        job = scope.launch {
            visible = true
            anim.snapTo(0f)
            anim.animateTo(1f, tween(520, easing = FastOutSlowInEasing))
            delay(680)
            visible = false
        }
    }
}

@Composable
internal fun rememberCheckFeedback(): CheckFeedback {
    val scope = rememberCoroutineScope()
    val anim = remember { Animatable(0f) }
    return remember(anim, scope) { CheckFeedback(anim, scope) }
}

// ----------------------------------------------------------------------------
//  分享 / 保存图标本体（环形进度、对勾、下载图标）
// ----------------------------------------------------------------------------

@Composable
private fun ShareGlyph(feedback: CheckFeedback, tint: Color, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Icon(
            imageVector = Icons.Rounded.Share,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = (1f - feedback.progress * 2.4f).coerceIn(0f, 1f) },
        )
        AnimatedVisibility(
            visible = feedback.visible,
            enter = scaleIn(
                initialScale = 0.3f,
                animationSpec = spring(dampingRatio = 0.4f, stiffness = 720f),
            ) + fadeIn(tween(90)),
            exit = scaleOut(targetScale = 1.5f, animationSpec = tween(160)) + fadeOut(tween(120)),
        ) {
            AnimatedCheck({ feedback.progress }, SHARE_GREEN, Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun SaveGlyph(
    state: PostSaveState,
    modifier: Modifier = Modifier,
    idleTint: Color = Fur.dim,
) {
    val check = remember { Animatable(0f) }
    LaunchedEffect(state) {
        if (state == PostSaveState.DONE) {
            check.snapTo(0f)
            check.animateTo(1f, tween(430, easing = FastOutSlowInEasing))
        } else {
            check.snapTo(0f)
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        when (state) {
            PostSaveState.SAVING -> SweepArc(Modifier.fillMaxSize(), Fur.accent2)
            PostSaveState.DONE -> AnimatedCheck({ check.value }, SAVE_GREEN, Modifier.fillMaxSize())
            PostSaveState.FAILED -> Icon(
                Icons.Rounded.Refresh,
                contentDescription = null,
                tint = Fur.amber,
                modifier = Modifier.fillMaxSize(0.8f),
            )
            PostSaveState.IDLE -> Icon(
                Icons.Rounded.Download,
                contentDescription = null,
                tint = idleTint,
                modifier = Modifier.fillMaxSize(0.86f),
            )
        }
    }
}

// ----------------------------------------------------------------------------
//  互动栏按钮壳（图标 + 文案 + 选中态）
// ----------------------------------------------------------------------------

@Composable
private fun ActionChipShell(
    interaction: MutableInteractionSource,
    pressScale: Float,
    enabled: Boolean,
    bg: Color,
    border: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
    label: @Composable () -> Unit,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    Box(
        modifier.graphicsLayer {
            scaleX = pressScale
            scaleY = pressScale
            alpha = if (enabled) 1f else 0.42f
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(bg)
                .border(1.dp, border, RoundedCornerShape(14.dp))
                .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            icon()
            Spacer(Modifier.height(4.dp))
            label()
        }
        overlay()
    }
}

/** 收藏：心形弹跳 + 粒子/光晕 burst；选中变粉、文案切「已收藏」。 */
@Composable
internal fun PostFavChip(
    faved: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressScale = rememberPressScale(interaction)
    val haptics = LocalHapticFeedback.current
    val heart = remember { Animatable(1f) }
    val burst = remember { Animatable(0f) }
    var prevFaved by remember { mutableStateOf(faved) }

    LaunchedEffect(faved) {
        if (faved == prevFaved) return@LaunchedEffect
        prevFaved = faved
        runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
        if (faved) {
            burst.snapTo(0f)
            launch { burst.animateTo(1f, tween(680, easing = FastOutSlowInEasing)) }
            heart.snapTo(0.70f)
            heart.animateTo(1f, spring(dampingRatio = 0.30f, stiffness = 620f))
        } else {
            burst.snapTo(0f)
            heart.snapTo(1.16f)
            heart.animateTo(1f, spring(dampingRatio = 0.60f, stiffness = 700f))
        }
    }

    val tint by animateColorAsState(if (faved) Fur.pink else Fur.faint, tween(220), label = "favTint")
    val bg by animateColorAsState(if (faved) Color(0x30FF6BD6) else Color(0x12FFFFFF), tween(260), label = "favBg")
    val borderColor by animateColorAsState(if (faved) Color(0x99FF6BD6) else Fur.line, tween(260), label = "favBorder")
    val labelColor by animateColorAsState(if (faved) Fur.text else Fur.faint, tween(220), label = "favLabelColor")

    ActionChipShell(
        interaction = interaction,
        pressScale = pressScale,
        enabled = enabled,
        bg = bg,
        border = borderColor,
        onClick = onClick,
        modifier = modifier,
        icon = {
            Box(
                Modifier
                    .size(19.dp)
                    .graphicsLayer {
                        scaleX = heart.value
                        scaleY = heart.value
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (faved) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (faved) "已收藏" else "收藏",
                    tint = tint,
                    modifier = Modifier.size(19.dp),
                )
            }
        },
        label = {
            AnimatedContent(
                targetState = if (faved) "已收藏" else "收藏",
                transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                label = "favLabel",
            ) { text ->
                Text(text, color = labelColor, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        overlay = { BurstOverlay({ burst.value }, Modifier.matchParentSize()) },
    )
}

/** 赞 / 踩 / 喜欢：thumb 弹跳 + 选中发光，再点一次由上层取消。 */
@Composable
internal fun PostVoteChip(
    up: Boolean,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeColor = if (up) Fur.green else Fur.red
    val interaction = remember { MutableInteractionSource() }
    val pressScale = rememberPressScale(interaction)
    val haptics = LocalHapticFeedback.current
    val bounce = remember { Animatable(1f) }
    val pulse = remember { Animatable(0f) }
    var prevActive by remember { mutableStateOf(active) }

    LaunchedEffect(active) {
        if (active == prevActive) return@LaunchedEffect
        prevActive = active
        if (active) {
            runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
            pulse.snapTo(0f)
            launch { pulse.animateTo(1f, tween(560, easing = FastOutSlowInEasing)) }
            bounce.snapTo(0.60f)
            bounce.animateTo(1f, spring(dampingRatio = 0.30f, stiffness = 600f))
        } else {
            bounce.snapTo(0.88f)
            bounce.animateTo(1f, spring(dampingRatio = 0.70f, stiffness = 720f))
        }
    }

    val tint by animateColorAsState(if (active) activeColor else Fur.faint, tween(200), label = "voteTint")
    val bg by animateColorAsState(
        if (active) activeColor.copy(alpha = 0.18f) else Color(0x12FFFFFF),
        tween(240),
        label = "voteBg",
    )
    val borderColor by animateColorAsState(
        if (active) activeColor.copy(alpha = 0.60f) else Fur.line,
        tween(240),
        label = "voteBorder",
    )
    val labelColor by animateColorAsState(if (active) Fur.text else Fur.faint, tween(200), label = "voteLabelColor")

    ActionChipShell(
        interaction = interaction,
        pressScale = pressScale,
        enabled = enabled,
        bg = bg,
        border = borderColor,
        onClick = onClick,
        modifier = modifier,
        icon = {
            Box(
                Modifier
                    .size(19.dp)
                    .graphicsLayer {
                        scaleX = bounce.value
                        scaleY = bounce.value
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (up) Icons.Rounded.ThumbUp else Icons.Rounded.ThumbDown,
                    contentDescription = if (up) "赞" else "踩",
                    tint = tint,
                    modifier = Modifier.size(19.dp),
                )
            }
        },
        label = {
            Text(if (up) "赞" else "踩", color = labelColor, fontSize = 10.sp, maxLines = 1)
        },
        overlay = { PulseOverlay({ pulse.value }, activeColor, Modifier.matchParentSize()) },
    )
}

/** 分享：按压回弹 + 绿色对勾反馈。 */
@Composable
internal fun PostShareChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressScale = rememberPressScale(interaction)
    val haptics = LocalHapticFeedback.current
    val feedback = rememberCheckFeedback()
    val tint by animateColorAsState(if (feedback.visible) SHARE_GREEN else Fur.faint, tween(200), label = "shareTint")
    val bg by animateColorAsState(
        if (feedback.visible) Color(0x2A3DDC84) else Color(0x12FFFFFF),
        tween(240),
        label = "shareBg",
    )
    val borderColor by animateColorAsState(
        if (feedback.visible) Color(0x993DDC84) else Fur.line,
        tween(240),
        label = "shareBorder",
    )
    val labelColor by animateColorAsState(if (feedback.visible) Fur.text else Fur.faint, tween(200), label = "shareLabelColor")

    ActionChipShell(
        interaction = interaction,
        pressScale = pressScale,
        enabled = enabled,
        bg = bg,
        border = borderColor,
        onClick = {
            runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
            feedback.fire()
            onClick()
        },
        modifier = modifier,
        icon = { ShareGlyph(feedback, tint, Modifier.size(19.dp)) },
        label = { Text("分享", color = labelColor, fontSize = 10.sp, maxLines = 1) },
        overlay = { PulseOverlay({ feedback.progress }, SHARE_GREEN, Modifier.matchParentSize()) },
    )
}

/** 保存原图：下载中进度环 → 完成对勾闪一下；失败可重试。 */
@Composable
internal fun PostSaveChip(
    state: PostSaveState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressScale = rememberPressScale(interaction)
    val haptics = LocalHapticFeedback.current
    val saving = state == PostSaveState.SAVING
    val done = state == PostSaveState.DONE
    val failed = state == PostSaveState.FAILED
    val pulse = remember { Animatable(0f) }

    LaunchedEffect(state) {
        if (state == PostSaveState.DONE) {
            runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
            pulse.snapTo(0f)
            pulse.animateTo(1f, tween(600, easing = FastOutSlowInEasing))
        } else {
            pulse.snapTo(0f)
        }
    }

    val bg by animateColorAsState(
        when {
            done -> Color(0x2A3DDC84)
            failed -> Color(0x26FFB44F)
            saving -> Color(0x1A33E1FF)
            else -> Color(0x12FFFFFF)
        },
        tween(240),
        label = "saveBg",
    )
    val borderColor by animateColorAsState(
        when {
            done -> Color(0x993DDC84)
            failed -> Color(0x99FFB44F)
            saving -> Color(0x6633E1FF)
            else -> Fur.line
        },
        tween(240),
        label = "saveBorder",
    )
    val labelColor by animateColorAsState(if (state == PostSaveState.IDLE) Fur.faint else Fur.text, tween(200), label = "saveLabelColor")
    val label = when (state) {
        PostSaveState.SAVING -> "保存中"
        PostSaveState.DONE -> "已保存"
        PostSaveState.FAILED -> "重试"
        PostSaveState.IDLE -> "保存原图"
    }

    ActionChipShell(
        interaction = interaction,
        pressScale = pressScale,
        enabled = !saving,
        bg = bg,
        border = borderColor,
        onClick = onClick,
        modifier = modifier,
        icon = { SaveGlyph(state, Modifier.size(19.dp), Fur.faint) },
        label = { Text(label, color = labelColor, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        overlay = { PulseOverlay({ pulse.value }, SAVE_GREEN, Modifier.matchParentSize()) },
    )
}

// ----------------------------------------------------------------------------
//  顶部浮层玻璃图标（保存 / 分享）
// ----------------------------------------------------------------------------

@Composable
private fun GlassActionShell(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Int = 40,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressScale = rememberPressScale(interaction, pressedScale = 0.86f)
    Box(
        modifier
            .padding(2.dp)
            .size(size.dp)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
                alpha = if (enabled) 1f else 0.55f
            }
            .clip(CircleShape)
            .background(Color(0x8C000000))
            .border(1.dp, Fur.line, CircleShape)
            .semantics { contentDescription = label }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
internal fun PostGlassSaveIcon(
    state: PostSaveState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassActionShell(
        label = when (state) {
            PostSaveState.SAVING -> "保存中"
            PostSaveState.DONE -> "已保存"
            PostSaveState.FAILED -> "重试保存"
            PostSaveState.IDLE -> "保存原图"
        },
        onClick = onClick,
        enabled = state != PostSaveState.SAVING,
        modifier = modifier,
    ) {
        SaveGlyph(state, Modifier.size(20.dp), Fur.text)
    }
}

@Composable
internal fun PostGlassShareIcon(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberCheckFeedback()
    GlassActionShell(
        label = "分享",
        onClick = {
            feedback.fire()
            onClick()
        },
        modifier = modifier,
    ) {
        ShareGlyph(feedback, Fur.text, Modifier.size(19.dp))
    }
}

// ----------------------------------------------------------------------------
//  底部操作行（保存 / 分享 / 原站）：按压回弹 + 成功反馈
// ----------------------------------------------------------------------------

@Composable
internal fun PostBottomMediaRow(
    state: PostSaveState,
    canDownload: Boolean,
    canShare: Boolean,
    canOpenOriginal: Boolean,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onOpenOriginal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!canDownload && !canShare && !canOpenOriginal) return
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canDownload) {
            PostPrimaryButton(
                icon = Icons.Rounded.Download,
                label = when (state) {
                    PostSaveState.SAVING -> "保存中…"
                    PostSaveState.DONE -> "已保存"
                    PostSaveState.FAILED -> "重试保存"
                    PostSaveState.IDLE -> "保存原图"
                },
                onClick = onDownload,
                enabled = state != PostSaveState.SAVING,
                flash = state == PostSaveState.DONE,
                leading = { SaveGlyph(state, Modifier.size(16.dp), Color.White) },
                modifier = Modifier.weight(1f),
            )
        }
        if (canShare) {
            val feedback = rememberCheckFeedback()
            PostGhostButton(
                icon = Icons.Rounded.Share,
                label = if (feedback.visible) "已分享" else "分享",
                onClick = {
                    feedback.fire()
                    onShare()
                },
                highlight = feedback.visible,
                leading = { ShareGlyph(feedback, Fur.dim, Modifier.size(16.dp)) },
                modifier = Modifier.weight(1f),
            )
        }
        if (canOpenOriginal) {
            PostGhostButton(
                icon = Icons.Rounded.OpenInNew,
                label = "原站",
                onClick = onOpenOriginal,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
