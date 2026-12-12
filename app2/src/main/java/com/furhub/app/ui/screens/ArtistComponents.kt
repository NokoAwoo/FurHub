// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PersonOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.ui.components.AvatarFallback
import com.furhub.app.ui.components.DescriptionHtml
import com.furhub.app.ui.components.LoadingFeed
import com.furhub.app.ui.components.ShimmerBox
import com.furhub.app.ui.components.SitePill
import com.furhub.app.ui.theme.Fur
import com.furhub.core.NamedLink
import com.furhub.core.SiteInfo

private val UUID_RE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val LONG_ID_RE = Regex("^[0-9a-fA-F]{20,}$|^\\d{16,}$")

/** 画师统计过滤：去掉 UUID/超长 ID/空字段等垃圾数据，最多保留 8 条。 */
internal fun cleanArtistStats(stats: Map<String, String>?): List<Pair<String, String>> {
    if (stats.isNullOrEmpty()) return emptyList()
    val out = ArrayList<Pair<String, String>>(stats.size)
    val seen = HashSet<String>()
    for ((rawKey, rawValue) in stats) {
        val key = rawKey.trim()
        val value = rawValue.trim()
        if (key.isEmpty() || value.isEmpty()) continue
        if (key.length > 10 || value.length > 60) continue
        if (UUID_RE.matches(value) || LONG_ID_RE.matches(value)) continue
        if (!seen.add(key)) continue
        out.add(key to value)
        if (out.size >= 8) break
    }
    return out
}

/** 画师页顶部返回条。 */
@Composable
internal fun ArtistTopBar(
    siteInfo: SiteInfo?,
    onBack: () -> Unit,
    onOpenSite: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Color(0x1AFFFFFF))
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.ArrowBack, contentDescription = "返回", tint = Fur.text, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("ARTIST", color = Fur.faint, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.4.sp)
            Text("画师主页", color = Fur.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        if (siteInfo != null) SitePill(siteInfo, selected = true)
        if (onOpenSite != null) {
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color(0x14FFFFFF))
                    .clickable(onClick = onOpenSite),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.OpenInNew, contentDescription = "打开原站", tint = Fur.dim, modifier = Modifier.size(17.dp))
            }
        }
    }
}

/** 画师 banner：渐变 + 光斑 + 点阵，底部头像/名字/站点胶囊；没 banner 图也不会空。 */
@Composable
internal fun ArtistBanner(
    name: String,
    handle: String?,
    siteInfo: SiteInfo?,
    avatarUrl: String?,
    color: Color,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.verticalGradient(listOf(color.copy(alpha = 0.40f), Fur.surface, Fur.bg.copy(alpha = 0.94f))))
            .border(1.dp, Fur.line, RoundedCornerShape(22.dp)),
    ) {
        Canvas(Modifier.matchParentSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(color.copy(alpha = 0.62f), Color.Transparent),
                    center = Offset(size.width * 0.82f, 0f),
                    radius = size.width * 0.68f,
                ),
                radius = size.width * 0.68f,
                center = Offset(size.width * 0.82f, 0f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Fur.accent2.copy(alpha = 0.20f), Color.Transparent),
                    center = Offset(size.width * 0.05f, size.height * 0.95f),
                    radius = size.width * 0.5f,
                ),
                radius = size.width * 0.5f,
                center = Offset(size.width * 0.05f, size.height * 0.95f),
            )
            val step = 24f
            var y = step
            while (y < size.height) {
                var x = step
                while (x < size.width) {
                    drawCircle(Color(0x0FFFFFFF), radius = 1.1f, center = Offset(x, y))
                    x += step
                }
                y += step
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
            Spacer(Modifier.height(54.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                AvatarFallback(name = name, color = color, size = 82, avatarUrl = avatarUrl)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        name,
                        style = TextStyle(
                            fontSize = 23.sp,
                            fontWeight = FontWeight.Black,
                            lineHeight = 27.sp,
                            brush = Brush.linearGradient(listOf(Color.White, Fur.text, color.copy(alpha = 0.85f))),
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(5.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SitePill(siteInfo, selected = true)
                        if (!handle.isNullOrBlank() && !handle.equals(name, ignoreCase = true)) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "@$handle",
                                color = Fur.faint,
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 关注按钮：已关注=玻璃态+对勾，未关注=强调色实心。 */
@Composable
internal fun FollowButton(
    following: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (following) Color(0x1AFFFFFF) else Fur.accent)
            .border(1.dp, if (following) Fur.lineStrong else Color.Transparent, RoundedCornerShape(50))
            .clickable(enabled = !busy, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                color = if (following) Fur.text else Color.White,
                strokeWidth = 2.dp,
            )
        } else {
            Icon(
                if (following) Icons.Rounded.Check else Icons.Rounded.PersonAdd,
                contentDescription = null,
                tint = if (following) Fur.green else Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            when {
                busy -> "处理中"
                following -> "已关注"
                else -> "关注"
            },
            color = if (following) Fur.text else Color.White,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** 拉黑按钮：与关注按钮同款胶囊；未拉黑=玻璃态，已拉黑=红色调底 + 「已拉黑」。 */
@Composable
internal fun BlockButton(
    blocked: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (blocked) Fur.red.copy(alpha = 0.16f) else Color(0x12FFFFFF))
            .border(1.dp, if (blocked) Fur.red.copy(alpha = 0.45f) else Fur.line, RoundedCornerShape(50))
            .clickable(enabled = !busy, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                color = Fur.red,
                strokeWidth = 2.dp,
            )
        } else {
            Icon(
                if (blocked) Icons.Rounded.PersonOff else Icons.Rounded.Block,
                contentDescription = null,
                tint = Fur.red,
                modifier = Modifier.size(16.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            when {
                busy -> "处理中"
                blocked -> "已拉黑"
                else -> "拉黑"
            },
            color = if (blocked) Fur.red else Fur.dim,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

/** 次级操作胶囊（搜索作品 / 原站 / 链接等）。 */
@Composable
internal fun ArtistActionChip(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = Fur.dim,
) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0x12FFFFFF))
            .border(1.dp, Fur.line, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = Fur.dim, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArtistActionsRow(
    showFollow: Boolean,
    following: Boolean,
    followBusy: Boolean,
    onFollow: () -> Unit,
    showBlock: Boolean = false,
    blocked: Boolean = false,
    blockBusy: Boolean = false,
    onBlock: () -> Unit = {},
    onSearchWorks: () -> Unit,
    onOpenSite: (() -> Unit)?,
) {
    FlowRow(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showFollow) FollowButton(following, followBusy, onFollow)
        if (showBlock) BlockButton(blocked, blockBusy, onBlock)
        ArtistActionChip(Icons.Rounded.Search, "搜 TA 的作品", onSearchWorks)
        if (onOpenSite != null) ArtistActionChip(Icons.Rounded.OpenInNew, "原站", onOpenSite)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArtistStatsCard(pairs: List<Pair<String, String>>) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Fur.surface)
            .border(1.dp, Fur.line, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        SearchBlockLabel("数据")
        Spacer(Modifier.height(9.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            pairs.forEach { (label, value) ->
                Column(
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0x10FFFFFF))
                        .border(1.dp, Fur.line, RoundedCornerShape(12.dp))
                        .padding(horizontal = 11.dp, vertical = 7.dp),
                ) {
                    Text(label, color = Fur.faint, fontSize = 9.sp)
                    Spacer(Modifier.height(1.dp))
                    Text(
                        value,
                        color = Fur.text,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 148.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ArtistBioCard(bio: String, onOpenLink: (String) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Fur.surface)
            .border(1.dp, Fur.line, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        SearchBlockLabel("关于")
        Spacer(Modifier.height(8.dp))
        DescriptionHtml(
            html = bio,
            fallbackText = bio,
            collapsedLines = 6,
            onOpenLink = onOpenLink,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArtistLinksCard(links: List<NamedLink>, onOpen: (NamedLink) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Fur.surface)
            .border(1.dp, Fur.line, RoundedCornerShape(18.dp))
            .padding(14.dp),
    ) {
        SearchBlockLabel("相关链接")
        Spacer(Modifier.height(9.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            links.take(8).forEach { link ->
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x12FFFFFF))
                        .border(1.dp, Fur.line, RoundedCornerShape(50))
                        .clickable { onOpen(link) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Link, contentDescription = null, tint = Fur.accent2, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        link.title.ifBlank { link.url },
                        color = Fur.dim,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 150.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ArtistWorksHeader(
    count: Int,
    total: Int?,
    hasMore: Boolean,
    onRefresh: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("作品", color = Fur.text, fontSize = 17.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.width(8.dp))
        Text(
            buildString {
                append(count)
                if (hasMore) append("+")
                if (total != null && total > count) append(" / $total")
            },
            color = Fur.faint,
            fontSize = 10.5.sp,
        )
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onRefresh, modifier = Modifier.size(34.dp)) {
            Icon(Icons.Rounded.Refresh, contentDescription = "刷新", tint = Fur.faint, modifier = Modifier.size(17.dp))
        }
    }
}

/** 首次加载骨架屏；[hint] 用于超过 8s 仍未出结果时提示 FA 较慢。 */
@Composable
internal fun ArtistSkeleton(hint: String? = null) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        ShimmerBox(Modifier.fillMaxWidth().height(178.dp), 22)
        if (hint != null) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                Text(
                    hint,
                    color = Fur.faint,
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 10.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            ShimmerBox(Modifier.size(72.dp), 36)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ShimmerBox(Modifier.fillMaxWidth(0.66f).height(20.dp), 8)
                ShimmerBox(Modifier.fillMaxWidth(0.42f).height(12.dp), 6)
                ShimmerBox(Modifier.fillMaxWidth(0.80f).height(12.dp), 6)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShimmerBox(Modifier.width(96.dp).height(34.dp), 17)
            ShimmerBox(Modifier.width(122.dp).height(34.dp), 17)
        }
        Spacer(Modifier.height(18.dp))
        LoadingFeed(2)
    }
}

@Composable
internal fun ArtistLoadingFooter() {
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
        Text("正在加载更多作品…", color = Fur.faint, fontSize = 11.sp)
    }
}
