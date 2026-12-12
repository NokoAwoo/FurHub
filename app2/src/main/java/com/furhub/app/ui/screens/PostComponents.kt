// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.data.MediaSaver
import com.furhub.app.ui.components.AvatarFallback
import com.furhub.app.ui.components.statText
import com.furhub.app.ui.theme.Fur
import com.furhub.core.ActionState
import com.furhub.core.Author
import com.furhub.core.Http
import com.furhub.core.Item
import com.furhub.core.PostDetail
import com.furhub.core.SiteInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

// ============================================================
//  作品详情页公用小组件 + 工具函数
//  （文件名前缀统一 Post/post，避免与同包其他 screen 文件撞名）
// ============================================================

/** 详情页基础卡片容器。 */
@Composable
internal fun PostCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Fur.surface)
            .border(1.dp, Fur.line, RoundedCornerShape(18.dp))
            .padding(contentPadding),
        content = content,
    )
}

@Composable
internal fun PostSectionTitle(title: String, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = Fur.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

/**
 * 顶部浮层「毛玻璃」按钮外壳（返回 / 保存 / 分享 / 全屏 / 查看器）：
 * - 半透明深色纵向渐变玻璃 + 细白高光边（上亮下暗）+ 主色内发光描边；
 * - 外圈主色径向光晕（Canvas radial gradient），按下时增强（pressed 光晕）；
 * - 按压缩放回弹 + 轻震动；disabled 时整体降透明度。
 * content 可放任意图标/动效 glyph（保存进度环、分享对勾等）。
 */
@Composable
internal fun PostGlassIconShell(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Int = 40,
    enabled: Boolean = true,
    glowColor: Color = Fur.accent,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.84f else 1f,
        animationSpec = spring(dampingRatio = 0.42f, stiffness = 900f),
        label = "glassPress",
    )
    val haptics = LocalHapticFeedback.current
    Box(
        modifier
            .padding(2.dp)
            .size(size.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.55f
            }
            .drawBehind {
                // 外圈主色光晕：按下时更亮（draw 阶段读 pressed，不触发重组）
                val strength = if (pressed) 1.6f else 1f
                val radius = this.size.maxDimension * 0.92f
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(
                            glowColor.copy(alpha = (0.30f * strength).coerceAtMost(0.55f)),
                            glowColor.copy(alpha = (0.09f * strength).coerceAtMost(0.20f)),
                            Color.Transparent,
                        ),
                        center = center,
                        radius = radius,
                    ),
                    radius = radius,
                    center = center,
                )
            }
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(Color(0xC2292149), Color(0x96100C1D))))
            .border(
                1.dp,
                Brush.verticalGradient(
                    listOf(Color(0x80FFFFFF), glowColor.copy(alpha = 0.30f), Color(0x1FFFFFFF)),
                ),
                CircleShape,
            )
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
                runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** 玻璃质感圆形图标按钮（返回 / 保存 / 分享 / 关闭 / 全屏）。 */
@Composable
internal fun PostGlassIcon(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = Fur.text,
    size: Int = 40,
    onClick: () -> Unit,
) {
    PostGlassIconShell(label = label, onClick = onClick, modifier = modifier, size = size) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size((size * 0.46f).dp))
    }
}

/** 顶部浮层「保存原图」玻璃按钮：复用 PostAnimations 的进度环/对勾 glyph。 */
@Composable
internal fun PostGlassSaveAction(
    state: PostSaveState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PostGlassIconShell(
        label = when (state) {
            PostSaveState.SAVING -> "保存中"
            PostSaveState.DONE -> "已保存"
            PostSaveState.FAILED -> "重试保存"
            PostSaveState.IDLE -> "保存原图"
        },
        onClick = onClick,
        modifier = modifier,
        enabled = state != PostSaveState.SAVING,
    ) {
        SaveGlyph(state, Modifier.size(20.dp), Fur.text)
    }
}

/** 顶部浮层「分享」玻璃按钮：点击先闪绿色对勾反馈再执行分享。 */
@Composable
internal fun PostGlassShareAction(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val feedback = rememberCheckFeedback()
    PostGlassIconShell(
        label = "分享",
        onClick = {
            feedback.fire()
            onClick()
        },
        modifier = modifier,
    ) {
        Box(Modifier.size(19.dp), contentAlignment = Alignment.Center) {
            if (feedback.visible) {
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = "已分享",
                    tint = Fur.green,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    Icons.Rounded.Share,
                    contentDescription = null,
                    tint = Fur.text,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/** 互动栏按钮：图标 + 文案 + 选中态。 */
@Composable
internal fun PostActionChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    activeColor: Color = Fur.accent,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(stiffness = 700f, dampingRatio = 0.6f))
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale; alpha = if (enabled) 1f else 0.38f }
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) activeColor.copy(alpha = 0.18f) else Color(0x12FFFFFF))
            .border(1.dp, if (active) activeColor.copy(alpha = 0.55f) else Fur.line, RoundedCornerShape(14.dp))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) activeColor else Fur.dim,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            color = if (active) Fur.text else Fur.faint,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 主操作按钮（保存原图）：按压回弹 + 成功时渐变转绿。
 * [leading] 可替换左侧图标（下载进度环 / 对勾都在调用方文件里实现动效）。
 */
@Composable
internal fun PostPrimaryButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    flash: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(stiffness = 800f, dampingRatio = 0.5f),
        label = "primaryPress",
    )
    val startColor by animateColorAsState(if (flash) Fur.green else Fur.accent, tween(260), label = "primaryStart")
    val endColor by animateColorAsState(
        if (flash) Fur.green.copy(alpha = 0.86f) else Fur.pink.copy(alpha = 0.92f),
        tween(260),
        label = "primaryEnd",
    )
    Row(
        modifier
            .height(46.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.5f
            }
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.horizontalGradient(listOf(startColor, endColor)))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            loading -> CircularProgressIndicator(Modifier.size(15.dp), color = Color.White, strokeWidth = 2.dp)
            leading != null -> leading()
            else -> Icon(icon, null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(6.dp))
        Text(label, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/**
 * 次级按钮：按压回弹；[highlight] 时整颗按钮变绿（分享成功的对勾反馈）。
 * [leading] 可替换左侧图标，动画在调用方文件里实现。
 */
@Composable
internal fun PostGhostButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    highlight: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(stiffness = 800f, dampingRatio = 0.5f),
        label = "ghostPress",
    )
    val bg by animateColorAsState(
        if (highlight) Color(0x2A3DDC84) else Color(0x14FFFFFF),
        tween(240),
        label = "ghostBg",
    )
    val borderColor by animateColorAsState(
        if (highlight) Color(0x993DDC84) else Fur.line,
        tween(240),
        label = "ghostBorder",
    )
    val fg by animateColorAsState(if (highlight) Fur.text else Fur.dim, tween(220), label = "ghostFg")
    Row(
        modifier
            .height(46.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.5f
            }
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) leading() else Icon(icon, null, tint = fg, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = fg, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** 作者卡片：点头像/整卡进入画师页。 */
@Composable
internal fun PostAuthorCard(author: Author?, siteInfo: SiteInfo?, onClick: () -> Unit) {
    val name = author?.name?.takeIf { it.isNotBlank() } ?: return
    val color = Fur.siteColor(siteInfo?.color)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.98f else 1f, spring(stiffness = 700f, dampingRatio = 0.75f))
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(18.dp))
            .background(Fur.surface)
            .border(1.dp, Fur.line, RoundedCornerShape(18.dp))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarFallback(name, color, 46, author?.avatar)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = Fur.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("画师主页", color = Fur.faint, fontSize = 10.5.sp, modifier = Modifier.padding(top = 2.dp))
        }
        Text("查看", color = color, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        Icon(Icons.Rounded.ChevronRight, null, tint = color, modifier = Modifier.size(18.dp))
    }
}

/** 详情页统计项：label 已按站点语义取好，value 一定是有值的数据（不会出现「—」）。 */
internal data class PostStat(val label: String, val value: Int)

/**
 * 按「本站实际返回了什么」挑选指标，null 直接不出现：
 *  - e621 / Furbooru / Rule34：score → 评分；
 *  - FurAffinity：只有浏览 / 收藏 / 评论，没有评分；
 *  - Pixiv 的 score 实际是 likeCount（点赞数），按「赞」展示；SoFurry 的 favCount 是 likes，同样按「赞」；
 *  - viewCount / commentCount 谁有谁显示，评论数缺失但已加载评论时用评论条数兜底。
 */
internal fun postStatsOf(
    item: Item,
    state: ActionState?,
    loadedComments: Int,
    likeOverride: Int? = null,
): List<PostStat> {
    val out = ArrayList<PostStat>(4)
    // Pixiv 的 score 字段实际就是点赞数：本地点赞后的计数优先，点赞/取消赞后数字立刻滚动
    val score = (if (item.site == "pixiv") likeOverride else null) ?: state?.score ?: item.score
    val fav = state?.favoriteCount ?: item.favCount
    // SoFurry 的 favCount 就是「赞」数（没有独立收藏），点赞后同样用本地覆盖值
    val favValue = if (item.site == "sofurry") likeOverride ?: fav else fav
    if (score != null) out += PostStat(if (item.site == "pixiv") "赞" else "评分", score)
    if (favValue != null) out += PostStat(if (item.site == "sofurry") "赞" else "收藏", favValue)
    item.viewCount?.let { out += PostStat("浏览", it) }
    val comments = item.commentCount ?: loadedComments.takeIf { it > 0 }
    if (comments != null) out += PostStat("评论", comments)
    val like = likeOverride ?: state?.likeCount
    if (like != null && out.none { it.label == "赞" }) out += PostStat("赞", like)
    return out
}

/**
 * 自适应统计格：只渲染有值的指标，几个就均分几列
 * （4 个 4 列、3 个 3 列、2 个 2 列；只剩 1 个时居中半宽，不被拉满整行）。
 */
@Composable
internal fun PostStatsGrid(stats: List<PostStat>, modifier: Modifier = Modifier) {
    if (stats.isEmpty()) return
    if (stats.size == 1) {
        Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            PostStatCell(stats[0], Modifier.fillMaxWidth(0.56f))
        }
        return
    }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        stats.forEach { stat -> PostStatCell(stat, Modifier.weight(1f)) }
    }
}

@Composable
private fun PostStatCell(stat: PostStat, modifier: Modifier = Modifier) {
    // 投票/收藏后服务端计数变化时数字滚动到位，不硬切。
    val animated by animateIntAsState(
        targetValue = stat.value,
        animationSpec = tween(420, easing = FastOutSlowInEasing),
        label = "postStatValue",
    )
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x12FFFFFF))
            .border(1.dp, Fur.line, RoundedCornerShape(14.dp))
            .padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            statText(animated),
            color = Fur.text,
            fontSize = 15.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
        Text(
            stat.label,
            color = Fur.faint,
            fontSize = 9.5.sp,
            maxLines = 1,
            modifier = Modifier.padding(top = 1.dp),
        )
    }
}

@Composable
internal fun PostTagsCard(tags: List<String>, onTag: (String) -> Unit, modifier: Modifier = Modifier) {
    if (tags.isEmpty()) return
    PostCard(modifier) {
        PostSectionTitle("标签 · ${tags.size}")
        Spacer(Modifier.height(10.dp))
        PostAnimatedTagFlow(tags, onTag)
    }
}

/**
 * 详情页标签 chip 流（带出现动效）：
 * 逐个 scale 弹入 + 主色高光闪一下 + 白色流光扫过；按下有回弹；静止后无持续动画（60fps）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PostAnimatedTagFlow(tags: List<String>, onTag: (String) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        tags.forEachIndexed { index, tag ->
            key(tag) {
                PostAnimatedTagChip(tag = tag, index = index, onClick = { onTag(tag) })
            }
        }
    }
}

/** 单个详情页标签 chip：弹入 + 高光 + 流光 + 按压回弹（一次性动效，静止零开销）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PostAnimatedTagChip(
    tag: String,
    onClick: () -> Unit,
    index: Int = 0,
    modifier: Modifier = Modifier,
) {
    val appear = remember(tag) { Animatable(0f) }
    val glow = remember(tag) { Animatable(1f) }
    val sweep = remember(tag) { Animatable(0f) }
    LaunchedEffect(tag) {
        delay((index % 14) * 18L)
        appear.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 520f))
        launch { glow.animateTo(0f, tween(620, easing = FastOutSlowInEasing)) }
        sweep.animateTo(1f, tween(520, easing = FastOutSlowInEasing))
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.88f else 1f,
        animationSpec = spring(dampingRatio = 0.4f, stiffness = 950f),
        label = "tagPress",
    )
    val haptics = LocalHapticFeedback.current
    Box(
        modifier
            .graphicsLayer {
                val s = appear.value.coerceIn(0f, 1.12f) * pressScale
                scaleX = s
                scaleY = s
                alpha = appear.value.coerceIn(0f, 1f)
            }
            .clip(RoundedCornerShape(9.dp))
            .background(Fur.accent.copy(alpha = 0.10f + 0.16f * glow.value.coerceIn(0f, 1f)))
            .border(1.dp, Fur.line, RoundedCornerShape(9.dp))
            .drawBehind {
                val g = glow.value.coerceIn(0f, 1f)
                if (g > 0.01f) {
                    drawRoundRect(
                        color = Fur.accent.copy(alpha = 0.26f * g),
                        size = size,
                        cornerRadius = CornerRadius(9.dp.toPx()),
                    )
                }
                val sv = sweep.value
                if (sv > 0.001f && sv < 0.999f) {
                    val bandW = size.width * 0.55f
                    val x = -bandW + (size.width + bandW) * sv
                    drawRect(
                        brush = Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.30f * (1f - sv)), Color.Transparent),
                            startX = x,
                            endX = x + bandW,
                        ),
                        topLeft = Offset(x, 0f),
                        size = Size(bandW, size.height),
                    )
                }
            }
            .clickable(interactionSource = interaction, indication = null) {
                runCatching { haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                onClick()
            }
            .padding(horizontal = 9.dp, vertical = 6.dp),
    ) {
        Text("# $tag", color = Fur.dim, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
internal fun PostSourcesCard(sources: List<String>, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    if (sources.isEmpty()) return
    PostCard(modifier) {
        PostSectionTitle("来源 · ${sources.size}")
        Spacer(Modifier.height(4.dp))
        sources.forEach { url ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onOpen(url) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Link, null, tint = Fur.accent2, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    url,
                    color = Fur.dim,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(Icons.Rounded.OpenInNew, null, tint = Fur.faint, modifier = Modifier.size(14.dp))
            }
        }
    }
}

/**
 * 「点赞 / 已赞」按钮（Pixiv 等 canLike 站点）：♡ / ♥ + 计数。
 * - liked 时爱心实心变粉、背景高亮，文案切「已赞」；
 * - likeCount 非空时在文案右侧展示计数（点赞成功由调用方乐观更新，失败回滚）。
 */
@Composable
internal fun PostLikeChip(
    liked: Boolean,
    likeCount: Int?,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(stiffness = 800f, dampingRatio = 0.55f),
        label = "likePress",
    )
    val heartScale by animateFloatAsState(
        targetValue = if (liked) 1.08f else 1f,
        animationSpec = spring(stiffness = 620f, dampingRatio = 0.34f),
        label = "likeHeart",
    )
    val tint by animateColorAsState(if (liked) Fur.pink else Fur.faint, tween(200), label = "likeTint")
    val bg by animateColorAsState(if (liked) Color(0x30FF6BD6) else Color(0x12FFFFFF), tween(260), label = "likeBg")
    val border by animateColorAsState(if (liked) Color(0x99FF6BD6) else Fur.line, tween(260), label = "likeBorder")
    val labelColor by animateColorAsState(if (liked) Fur.text else Fur.faint, tween(200), label = "likeLabelColor")

    Column(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.42f
            }
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            contentDescription = if (liked) "取消点赞" else "点赞",
            tint = tint,
            modifier = Modifier
                .size(19.dp)
                .graphicsLayer {
                    scaleX = heartScale
                    scaleY = heartScale
                },
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (liked) "已赞" else "点赞",
                color = labelColor,
                fontSize = 10.sp,
                maxLines = 1,
            )
            if (likeCount != null) {
                Spacer(Modifier.width(3.dp))
                Text(
                    statText(likeCount),
                    color = if (liked) Fur.pink.copy(alpha = 0.9f) else Fur.faint,
                    fontSize = 8.5.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 未登录引导条：站内互动需要登录时展示。 */
@Composable
internal fun PostLoginHint(siteName: String, modifier: Modifier = Modifier, onLogin: () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Fur.accent.copy(alpha = 0.10f))
            .border(1.dp, Fur.accent.copy(alpha = 0.32f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("🔐", fontSize = 15.sp)
        Spacer(Modifier.width(8.dp))
        Text(
            "登录 $siteName 后可收藏、赞踩",
            color = Fur.dim,
            fontSize = 11.5.sp,
            modifier = Modifier.weight(1f),
        )
        Text(
            "去登录",
            color = Fur.accent2,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color(0x1A33E1FF))
                .clickable(onClick = onLogin)
                .padding(horizontal = 11.dp, vertical = 5.dp),
        )
    }
}

/** 底部操作行：保存 / 分享 / 原站。 */
@Composable
internal fun PostBottomActions(
    downloading: Boolean,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onOpenOriginal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PostPrimaryButton(
            icon = Icons.Rounded.Download,
            label = if (downloading) "保存中…" else "保存原图",
            onClick = onDownload,
            enabled = !downloading,
            loading = downloading,
            modifier = Modifier.weight(1f),
        )
        PostGhostButton(Icons.Rounded.Share, "分享", onShare, Modifier.weight(1f))
        PostGhostButton(Icons.Rounded.OpenInNew, "原站", onOpenOriginal, Modifier.weight(1f))
    }
}

// ============================================================
//  工具函数
// ============================================================

internal fun postSiteBase(site: String, itemUrl: String?): String? {
    if (!itemUrl.isNullOrBlank() && itemUrl.startsWith("http")) {
        val host = try {
            val u = java.net.URI(itemUrl)
            if (u.scheme != null && u.host != null) "${u.scheme}://${u.host}" else null
        } catch (_: Exception) {
            null
        }
        if (host != null) return host
    }
    return when (site) {
        "furaffinity" -> "https://www.furaffinity.net"
        "e621" -> "https://e621.net"
        "pixiv" -> "https://www.pixiv.net"
        "inkbunny" -> "https://inkbunny.net"
        "sofurry" -> "https://www.sofurry.com"
        "furbooru" -> "https://furbooru.org"
        "rule34" -> "https://rule34.xxx"
        else -> null
    }
}

/** 把简介里的相对 / 协议相对链接补成绝对地址（站内跳转依赖它）。 */
internal fun postAbsoluteUrl(raw: String?, site: String, itemUrl: String? = null): String? {
    val u = raw?.trim().orEmpty()
    if (u.isEmpty()) return null
    if (u.startsWith("#")) return null
    val lower = u.lowercase()
    if (lower.startsWith("javascript:") || lower.startsWith("data:")) return null
    if (lower.startsWith("http://") || lower.startsWith("https://")) return u.replace("&amp;", "&")
    if (lower.startsWith("mailto:") || lower.startsWith("tel:")) return u
    if (u.startsWith("//")) return "https:$u"
    val base = postSiteBase(site, itemUrl) ?: return null
    return if (u.startsWith("/")) {
        base.trimEnd('/') + u
    } else {
        base.trimEnd('/') + "/" + u.removePrefix("./")
    }
}

/** 简介 HTML 中的 <a> 链接统一改写成绝对地址；无法识别的链接退化成纯文本（避免点击崩溃）。 */
internal fun postNormalizeHtml(html: String?, site: String, itemUrl: String? = null): String? {
    if (html.isNullOrBlank()) return null
    return try {
        Regex("(?is)<a\\b([^>]*)>(.*?)</a>").replace(html) { m ->
            val attrs = m.groupValues[1]
            val inner = m.groupValues[2]
            val href = Regex("(?i)href\\s*=\\s*([\"'])(.*?)\\1")
                .find(attrs)?.groupValues?.get(2)
            val abs = postAbsoluteUrl(href, site, itemUrl)
            if (abs == null) {
                inner
            } else {
                val safeHref = abs.replace("\"", "%22").replace("'", "%27")
                val cleanAttrs = attrs.replace(Regex("(?i)href\\s*=\\s*([\"']).*?\\1"), "href=\"$safeHref\"")
                "<a$cleanAttrs>$inner</a>"
            }
        }
    } catch (_: Exception) {
        html
    }
}

/** 简介纯文本：优先 descriptionText，否则从 HTML 洗出。 */
internal fun postPlainText(detail: PostDetail): String {
    val fromText = detail.descriptionText?.takeIf { it.isNotBlank() }
    val raw = fromText ?: detail.descriptionHtml?.takeIf { it.isNotBlank() }?.let { postHtmlToText(it) } ?: ""
    return raw.replace("\r\n", "\n").replace(Regex("\n{3,}"), "\n\n").trim()
}

internal fun postHtmlToText(html: String?): String {
    if (html.isNullOrBlank()) return ""
    return try {
        html
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), "")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), "")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</p\\s*>"), "\n\n")
            .replace(Regex("(?i)<p[^>]*>"), "")
            .replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex(" ?\\n ?"), "\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    } catch (_: Exception) {
        ""
    }
}

internal fun postTimeText(createdAt: Long?): String? {
    if (createdAt == null || createdAt <= 0L) return null
    val ms = if (createdAt < 10_000_000_000L) createdAt * 1000 else createdAt
    val diff = System.currentTimeMillis() - ms
    return when {
        diff < 0L -> postDateText(ms)
        diff < 60_000L -> "刚刚"
        diff < 3_600_000L -> "${diff / 60_000L} 分钟前"
        diff < 86_400_000L -> "${diff / 3_600_000L} 小时前"
        diff < 30L * 86_400_000L -> "${diff / 86_400_000L} 天前"
        else -> postDateText(ms)
    }
}

private fun postDateText(ms: Long): String = try {
    java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date(ms))
} catch (_: Exception) {
    ""
}

/** 原站作品页地址（item.url 缺失时按站点规则兜底拼接）。 */
internal fun postOriginalUrl(item: Item?): String? {
    if (item == null) return null
    val u = item.url
    if (!u.isNullOrBlank() && u.startsWith("http")) return u
    return postSiteUrl(item.site, item.id)
}

internal fun postSiteUrl(site: String, id: String): String? = when (site) {
    "furaffinity" -> "https://www.furaffinity.net/view/$id/"
    "e621" -> "https://e621.net/posts/$id"
    "pixiv" -> "https://www.pixiv.net/artworks/$id"
    "inkbunny" -> "https://inkbunny.net/s/$id"
    "sofurry" -> "https://www.sofurry.com/submission/$id"
    "furbooru" -> "https://furbooru.org/images/$id"
    "rule34" -> "https://rule34.xxx/index.php?page=post&s=view&id=$id"
    else -> null
}

/** 用系统浏览器打开外链。 */
internal fun postOpenExternal(ctx: Context, url: String?) {
    val target = url?.trim().orEmpty()
    if (target.isEmpty()) {
        com.furhub.app.ui.UiBus.show("没有可打开的链接")
        return
    }
    if (!target.startsWith("http://") && !target.startsWith("https://")) {
        com.furhub.app.ui.UiBus.show("无法识别的链接：${target.take(60)}")
        return
    }
    try {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (e: Exception) {
        com.furhub.app.ui.UiBus.show("打开链接失败：${e.message ?: "没有可用浏览器"}")
    }
}

/** 系统分享。 */
internal fun postShare(ctx: Context, title: String?, url: String?) {
    val target = url?.trim().orEmpty()
    if (target.isEmpty()) {
        com.furhub.app.ui.UiBus.show("没有可分享的链接")
        return
    }
    val text = if (title.isNullOrBlank()) target else "$title\n$target"
    try {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        ctx.startActivity(Intent.createChooser(intent, "分享作品"))
    } catch (e: Exception) {
        com.furhub.app.ui.UiBus.show("分享失败：${e.message ?: "没有可用应用"}")
    }
}

/** 作品媒体保存：图片/视频进系统相册（API 29+ 走 MediaStore，低版本存 App 目录免权限）。 */
internal object PostMedia {

    /** 保存图片/视频到系统相册，返回展示给用户的文案。 */
    suspend fun saveToGallery(ctx: Context, proxyUrl: String?, baseName: String?): String {
        val resolved = AppRepo.resolveImage(proxyUrl)
        if (resolved == null) return "无法解析媒体地址"
        val name = "FurHub_${postNameSafe(baseName)}_${System.currentTimeMillis()}${postExtOf(resolved.url)}"
        val ok = try {
            MediaSaver.save(ctx.applicationContext, proxyUrl, name)
        } catch (_: Exception) {
            false
        }
        return if (ok) "已保存到相册 · FurHub" else "保存失败：请检查网络后重试"
    }

    private fun postNameSafe(raw: String?): String {
        val cleaned = (raw ?: "furhub").replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_', '.', ' ')
        return cleaned.take(40).ifBlank { "furhub" }
    }

    private fun postExtOf(url: String): String {
        val path = url.lowercase().substringBefore('?')
        return when {
            path.endsWith(".png") -> ".png"
            path.endsWith(".gif") -> ".gif"
            path.endsWith(".webp") -> ".webp"
            path.endsWith(".webm") -> ".webm"
            path.endsWith(".mp4") -> ".mp4"
            path.endsWith(".mov") -> ".mov"
            path.endsWith(".jpeg") -> ".jpeg"
            else -> ".jpg"
        }
    }
}
