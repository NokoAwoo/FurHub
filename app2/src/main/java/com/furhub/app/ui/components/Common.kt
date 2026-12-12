// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.SiteImage
import com.furhub.app.ui.PostCardSeed
import com.furhub.app.ui.Route
import com.furhub.app.ui.sharedFeedCover
import com.furhub.app.ui.theme.Fur
import com.furhub.core.Item
import com.furhub.core.SiteInfo
import com.furhub.core.TagSuggestion
import com.furhub.site.Site

@Composable
fun FunTopBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(56.dp)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, contentDescription = "返回", tint = Fur.text)
            }
            Spacer(Modifier.width(4.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = Fur.text, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, color = Fur.faint, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
        actions()
    }
}

@Composable
fun SitePill(
    siteInfo: SiteInfo?,
    selected: Boolean = false,
    showDot: Boolean = true,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val color = Fur.siteColor(siteInfo?.color)
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) color.copy(alpha = 0.24f) else Color(0x14FFFFFF))
            .border(1.dp, if (selected) color.copy(alpha = 0.85f) else Fur.line, RoundedCornerShape(50))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showDot && siteInfo != null) Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Text(siteInfo?.name ?: "全部", color = if (selected) Fur.text else Fur.dim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun PillSelector(options: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x14FFFFFF))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { i, label ->
            val active = i == selected
            Box(
                Modifier
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (active) Color(0x26FFFFFF) else Color.Transparent)
                    .clickable { onSelect(i) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
                Text(label, fontSize = 12.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, color = if (active) Fur.text else Fur.faint)
            }
        }
    }
}

fun ratingColor(rating: String?): Color = when (rating) {
    "safe" -> Fur.ratingSafe
    "questionable" -> Fur.ratingQ
    "explicit" -> Fur.ratingE
    else -> Fur.faint
}

fun ratingLabel(rating: String?): String = when (rating) {
    "safe" -> "SFW"
    "questionable" -> "Q"
    "explicit" -> "NSFW"
    else -> ""
}

fun statText(v: Int?): String = when {
    v == null -> "—"
    v >= 10_000 -> "%.1fk".format(v / 1000f)
    else -> v.toString()
}

@Composable
fun ScoreStat(value: String, label: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x12FFFFFF))
            .border(1.dp, Fur.line, RoundedCornerShape(14.dp))
            .padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, color = Fur.text, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
        Text(label, color = Fur.faint, fontSize = 9.5.sp, modifier = Modifier.padding(top = 1.dp))
    }
}

@Composable
fun AvatarFallback(name: String?, color: Color = Fur.accent, size: Int = 46, avatarUrl: String? = null) {
    if (!avatarUrl.isNullOrBlank()) {
        SiteImage(
            proxyUrl = avatarUrl,
            modifier = Modifier.size(size.dp).clip(CircleShape).border(1.dp, color.copy(alpha = 0.5f), CircleShape),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            placeholder = color.copy(alpha = 0.25f),
        )
    } else {
        Box(
            Modifier.size(size.dp).clip(CircleShape).background(Brush.linearGradient(listOf(color.copy(alpha = 0.85f), color.copy(alpha = 0.35f)))),
            contentAlignment = Alignment.Center,
        ) {
            Text((name?.firstOrNull() ?: '?').uppercase(), color = Color.White, fontSize = (size * 0.4).sp, fontWeight = FontWeight.Black)
        }
    }
}

/** 一键复制脱敏诊断（含最近站点请求耗时/错误），方便用户反馈。 */
@Composable
fun DiagCopyLink(modifier: Modifier = Modifier, label: String = "复制诊断信息") {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    TextButton(
        onClick = {
            runCatching {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("FurHub 诊断", com.furhub.app.data.AppRepo.diagText()))
                com.furhub.app.ui.UiBus.show("诊断信息已复制，可粘贴反馈")
            }.onFailure { com.furhub.app.ui.UiBus.show("复制失败") }
        },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp, vertical = 2.dp),
        modifier = modifier,
    ) {
        Text(label, color = Fur.accent2, fontSize = 11.sp)
    }
}

/** 图片上的站点徽章：实心深色底，保证在任何亮色插画上可读。 */
@Composable
fun CardSiteBadge(siteInfo: SiteInfo?) {
    val color = Fur.siteColor(siteInfo?.color)
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0x8C0B0914))
            .border(0.8.dp, Color(0x33FFFFFF), RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Text(
            siteInfo?.name ?: "全部",
            color = Color(0xFFF2EEFF),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
fun FeedCard(item: Item, siteInfo: SiteInfo?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val color = Fur.siteColor(siteInfo?.color)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.965f else 1f, spring(stiffness = 700f, dampingRatio = 0.6f))
    val ratio = if (item.width != null && item.height != null && item.width!! > 0) {
        (item.height!!.toFloat() / item.width!!).coerceIn(0.6f, 1.8f)
    } else 1.25f
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(18.dp))
            .background(Fur.surface)
            .border(1.dp, Fur.line, RoundedCornerShape(18.dp))
            .clickable(interactionSource = interaction, indication = null) {
                // 记录被点作品：详情页首帧用它（缩略图）先占住 hero，保证首次打开也有共享元素转场
                PostCardSeed.record(item)
                onClick()
            },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f / ratio),
        ) {
            SiteImage(
                proxyUrl = item.thumbnail ?: item.preview,
                // 与详情大图共用 sharedElement key：进入/退出详情时图片位置平滑迁移（不整屏缩放）
                modifier = Modifier.fillMaxSize().sharedFeedCover(item.site, item.id),
                placeholder = Color(0xFF161226),
            )
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                CardSiteBadge(siteInfo)
                val rl = ratingLabel(item.rating)
                if (rl.isNotEmpty()) {
                    Text(
                        rl,
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(ratingColor(item.rating).copy(alpha = 0.85f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            if (item.kind == "video") {
                Box(Modifier.align(Alignment.Center).size(42.dp).clip(CircleShape).background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
                    Text("▶", color = Color.White, fontSize = 17.sp)
                }
            }
        }
        Column(Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
            if (!item.title.isNullOrBlank()) {
                Text(item.title!!, color = Fur.text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                AvatarFallback(item.author?.name, color, 22, item.author?.avatar)
                Spacer(Modifier.width(7.dp))
                Text(
                    item.author?.name ?: siteInfo?.name ?: "",
                    color = Fur.dim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val likeBase = item.favCount ?: item.score
                if (likeBase != null) {
                    Icon(Icons.Rounded.Favorite, null, tint = Fur.faint, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(statText(likeBase), color = Fur.faint, fontSize = 10.5.sp)
                }
            }
        }
    }
}

@Composable
fun ShimmerBox(modifier: Modifier = Modifier, corner: Int = 16) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val x by transition.animateFloat(
        initialValue = -1f, targetValue = 2f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart), label = "x",
    )
    Box(
        modifier
            .clip(RoundedCornerShape(corner.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF14101F), Color(0xFF221C33), Color(0xFF14101F)),
                    start = Offset(x * 400f, 0f), end = Offset(x * 400f + 220f, 220f),
                ),
            ),
    )
}

@Composable
fun LoadingFeed(columns: Int = 2, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(columns) { col ->
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(3) { i ->
                    ShimmerBox(Modifier.fillMaxWidth().aspectRatio(if ((i + col) % 3 == 0) 0.72f else 1.05f), 18)
                }
            }
        }
    }
}

@Composable
fun SectionError(message: String, onRetry: (() -> Unit)? = null, extraLabel: String? = null, onExtra: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Fur.amber.copy(alpha = 0.07f))
            .border(1.dp, Fur.amber.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⚠", color = Fur.amber, fontSize = 14.sp)
        Spacer(Modifier.width(8.dp))
        Text(message, color = Fur.dim, fontSize = 11.5.sp, modifier = Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (extraLabel != null && onExtra != null) {
            TextButton(onClick = onExtra) { Text(extraLabel, fontSize = 11.sp, color = Fur.accent2) }
        }
        if (onRetry != null) {
            IconButton(onClick = onRetry, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.Refresh, "重试", tint = Fur.amber, modifier = Modifier.size(17.dp))
            }
        }
    }
}

@Composable
fun EmptyState(title: String, desc: String? = null, actionLabel: String? = null, onAction: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(76.dp).clip(RoundedCornerShape(24.dp)).background(Color(0x14FFFFFF)).border(1.dp, Fur.line, RoundedCornerShape(24.dp)),
            contentAlignment = Alignment.Center,
        ) { Text("🐾", fontSize = 30.sp) }
        Spacer(Modifier.height(16.dp))
        Text(title, color = Fur.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        if (desc != null) {
            Spacer(Modifier.height(6.dp))
            Text(desc, color = Fur.faint, fontSize = 12.5.sp, lineHeight = 19.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onAction, colors = ButtonDefaults.buttonColors(containerColor = Fur.accent)) {
                Text(actionLabel, color = Color.White)
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun TagFlow(tags: List<String>, onTag: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        tags.forEach { tag ->
            Text(
                "# $tag",
                color = Fur.dim,
                fontSize = 11.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color(0x12FFFFFF))
                    .border(1.dp, Fur.line, RoundedCornerShape(9.dp))
                    .clickable { onTag(tag) }
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                maxLines = 1,
            )
        }
    }
}

@Composable
fun BottomBar(current: Route, onSelect: (Route) -> Unit) {
    val items = listOf(
        Triple(Route.Discover, "发现", Icons.Rounded.Explore),
        Triple(Route.Search, "搜索", Icons.Rounded.Search),
        Triple(Route.Following, "关注", Icons.Rounded.Groups),
        Triple(Route.Novels, "小说", Icons.Rounded.AutoStories),
        Triple(Route.Me, "我的", Icons.Rounded.Person),
    )
    Row(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(26.dp))
            // 悬浮毛玻璃：双层渐变 + 顶部高光边，透出下方内容
            .background(
                Brush.verticalGradient(
                    listOf(Color(0x66FFFFFF).copy(alpha = 0.10f), Color(0x33000000))
                )
            )
            .background(Color(0x990B0914))
            .border(
                1.dp,
                Brush.verticalGradient(listOf(Color(0x33FFFFFF), Fur.line)),
                RoundedCornerShape(26.dp),
            )
            .padding(vertical = 6.dp, horizontal = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        items.forEach { (route, label, icon) ->
            val active = current == route
            val activeBg by animateColorAsState(
                if (active) Fur.accent.copy(alpha = 0.22f) else Color.Transparent,
                animationSpec = tween(260),
                label = "tabBg",
            )
            val scale by animateFloatAsState(
                if (active) 1.06f else 1f,
                animationSpec = spring(dampingRatio = 0.5f, stiffness = 500f),
                label = "tabScale",
            )
            Column(
                Modifier
                    .weight(1f)
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .clip(RoundedCornerShape(18.dp))
                    .background(activeBg)
                    .clickable { onSelect(route) }
                    .padding(vertical = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(icon, contentDescription = label, tint = if (active) Fur.text else Fur.faint, modifier = Modifier.size(21.dp))
                Text(label, color = if (active) Fur.text else Fur.faint, fontSize = 10.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}
