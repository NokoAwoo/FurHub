// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.data.ScreenCache
import com.furhub.app.ui.AppNav
import com.furhub.app.ui.Route
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.theme.Fur
import com.furhub.core.Author
import com.furhub.core.Item
import com.furhub.core.NovelDetail
import com.furhub.site.Capability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// ─────────────────────────────────────────────────────────────────────────────
// 小说页进程内缓存（ScreenCache 的 Novel 快照，data/ScreenCache.kt 只读复用）
// ─────────────────────────────────────────────────────────────────────────────

/** 单个站点的小说分页快照。 */
internal data class CachedNovelSection(
    val site: String,
    val items: List<Item>,
    val page: Int,
    val hasMore: Boolean,
    val total: Int?,
    val error: String?,
)

/** 小说列表整页快照：sections + 全局错误，命中缓存时首帧直接出数据、不重新拉网络。 */
internal data class CachedNovelsPage(
    val sections: List<CachedNovelSection>,
    val fatal: String? = null,
    val at: Long = System.currentTimeMillis(),
) : ScreenCache.Payload {
    override val weight: Int get() = sections.sumOf { it.items.size } + 1
}

/** 小说列表缓存 key：站点筛选 + 搜索词 + 已启用的小说站点集合（配置变化自动换 key）。 */
internal fun novelCacheKey(activeSite: String?, query: String, enabledSiteIds: List<String>): String =
    "novels:${activeSite ?: "all"}:${query.trim().lowercase()}:${enabledSiteIds.sorted().joinToString("+")}"

/** 阅读器正文缓存 key（同一篇小说从设置等页面返回时不重复请求站点）。 */
internal fun novelDetailCacheKey(site: String, id: String): String = "novel:$site:$id"

// ─────────────────────────────────────────────────────────────────────────────
// 小说页共享工具：画师主页跳转 / 本地收藏映射 / 原站链接 / 全文保存
// 只给 NovelsScreen 与 ReaderScreen 使用（Novel 前缀，不侵占共享组件目录）。
// ─────────────────────────────────────────────────────────────────────────────

/**
 * 小说 → 本地收藏用的 Item。
 * kind 固定 story：这样从「我的 → 本地收藏」点开仍会进阅读器而不是插画详情。
 */
internal fun novelAsItem(novel: NovelDetail): Item = Item(
    site = novel.site,
    id = novel.id,
    url = novel.url.orEmpty(),
    title = novel.title,
    author = novel.author,
    thumbnail = novel.cover,
    preview = novel.cover,
    tags = novel.tags,
    createdAt = novel.createdAt,
    pageCount = 1,
    kind = "story",
)

/** 小说原站地址：优先接口返回的 url，缺失时按站点规则兜底拼接。 */
internal fun novelOriginalUrl(novel: NovelDetail?, site: String, id: String): String? {
    val fromApi = novel?.url?.trim().orEmpty()
    if (fromApi.startsWith("http://") || fromApi.startsWith("https://")) return fromApi
    return postSiteUrl(site, id)
}

/**
 * 画师主页路由名：
 * - FA 的 id 是用户名、Pixiv 的 id 是 uid、SoFurry 的 id 是 handle —— 都用 id 更准（显示名可能是昵称）；
 * - Inkbunny 的 id 是数字 uid，但画师页按用户名访问 —— 用作者名；
 * - 其余站点按作者名兜底。
 */
internal fun novelArtistRouteName(site: String, author: Author?): String? {
    val name = author?.name?.trim().takeIf { !it.isNullOrBlank() }
    val id = author?.id?.trim().takeIf { !it.isNullOrBlank() }
    return when (site) {
        "furaffinity", "pixiv", "sofurry" -> id ?: name
        else -> name ?: id
    }
}

/** 点击作者：站点支持画师页就进 Route.Artist，不支持或数据缺失时给明确提示（不静默失败）。 */
internal fun openNovelArtist(nav: AppNav, site: String, author: Author?) {
    val siteName = AppRepo.siteInfo(site)?.name ?: site
    val supportsArtist = runCatching { AppRepo.site(site)?.caps?.contains(Capability.ARTIST) == true }.getOrDefault(false)
    if (!supportsArtist) {
        UiBus.show("$siteName 暂不支持画师主页，可到原站查看作者")
        return
    }
    val route = novelArtistRouteName(site, author)
    if (route.isNullOrBlank()) {
        UiBus.show("作者信息不完整，无法打开画师主页")
        return
    }
    nav.push(Route.Artist(site, route))
}

/** 分享小说链接（ACTION_SEND；优先原站地址）。 */
internal fun novelShare(ctx: Context, novel: NovelDetail?, site: String, id: String) {
    val url = novelOriginalUrl(novel, site, id)
    if (url.isNullOrBlank()) {
        UiBus.show("没有可分享的链接")
        return
    }
    val title = novel?.title?.takeIf { it.isNotBlank() }
    val text = if (title == null) url else "$title\n$url"
    try {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        // 阅读器里拿到的是 applicationContext，用 NEW_TASK 起选择器才不会抛 "outside of an Activity"
        val chooser = Intent.createChooser(send, "分享小说").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(chooser)
    } catch (e: Exception) {
        UiBus.show("分享失败：${e.message ?: "没有可用应用"}")
    }
}

/** 打开原站（无链接时给提示）。 */
internal fun novelOpenOriginal(ctx: Context, novel: NovelDetail?, site: String, id: String) {
    postOpenExternal(ctx, novelOriginalUrl(novel, site, id))
}

/**
 * 保存小说全文到「下载/FurHub」：API 29+ 走 MediaStore（免存储权限），旧系统存 App 目录。
 * 返回展示给用户的文案，不抛异常。
 */
internal suspend fun novelSaveText(
    ctx: Context,
    title: String?,
    site: String,
    id: String,
    content: String,
): String = withContext(Dispatchers.IO) {
    if (content.isBlank()) return@withContext "正文为空，无法保存"
    val safe = (title ?: "").replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_', '.', ' ').take(60)
        .ifBlank { "novel_${site}_$id" }
    val name = "FurHub_${safe}_${System.currentTimeMillis()}.txt"
    try {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FurHub")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext "保存失败：无法创建文件"
            val stream = ctx.contentResolver.openOutputStream(uri)
                ?: return@withContext "保存失败：无法写入文件"
            stream.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            "已保存到 下载/FurHub/$name"
        } else {
            val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "novels").apply { mkdirs() }
            File(dir, name).writeText(content, Charsets.UTF_8)
            "已保存到 App 文件目录/$name"
        }
    } catch (e: Exception) {
        "保存失败：${e.message ?: "请稍后重试"}"
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 阅读器：操作条（收藏 / 分享 / 保存全文）
// ─────────────────────────────────────────────────────────────────────────────

/** 阅读器正文上方的操作条：跟随阅读主题配色。 */
@Composable
internal fun NovelReaderActions(
    faved: Boolean,
    busy: Boolean,
    saving: Boolean,
    theme: ReaderTheme,
    onToggleFav: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NovelReaderActionChip(
            icon = if (faved) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            label = if (faved) "已收藏" else "收藏",
            active = faved,
            enabled = !busy,
            theme = theme,
            onClick = onToggleFav,
            modifier = Modifier.weight(1f),
        )
        NovelReaderActionChip(
            icon = Icons.Rounded.Share,
            label = "分享",
            theme = theme,
            enabled = true,
            onClick = onShare,
            modifier = Modifier.weight(1f),
        )
        NovelReaderActionChip(
            icon = Icons.Rounded.SaveAlt,
            label = if (saving) "保存中…" else "保存全文",
            theme = theme,
            enabled = !saving,
            onClick = onSave,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun NovelReaderActionChip(
    icon: ImageVector,
    label: String,
    theme: ReaderTheme,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
) {
    val tint = when {
        !enabled -> theme.dim.copy(alpha = 0.45f)
        active -> theme.accent
        else -> theme.dim
    }
    Row(
        modifier
            .height(42.dp)
            .meGlass(
                RoundedCornerShape(12.dp),
                accent = theme.accent,
                tint = theme.fg,
                glow = if (active) 1.0f else 0.35f,
                strong = active,
            )
            .then(meFlowHighlight(theme.accent, RoundedCornerShape(12.dp), enabled = active))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(5.dp))
        Text(
            label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 阅读器：互动与评论区（小说接口没有评论 / 点赞数据，明确说明站点限制而不是留白）
// ─────────────────────────────────────────────────────────────────────────────

@Composable
internal fun NovelInteractionSection(
    siteName: String,
    hasOriginal: Boolean,
    theme: ReaderTheme,
    onOpenOriginal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(theme.fg.copy(alpha = 0.05f))
            .border(1.dp, theme.fg.copy(alpha = 0.09f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("互动与评论", color = theme.fg, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text(
                "站点限制",
                color = theme.dim.copy(alpha = 0.85f),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(theme.fg.copy(alpha = 0.07f))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        NovelInteractionRow(
            badge = "💬",
            title = "评论",
            desc = "该站点暂不支持小说评论",
            theme = theme,
        )
        Spacer(Modifier.height(8.dp))
        NovelInteractionRow(
            badge = "♥",
            title = "点赞 · 评分",
            desc = "小说接口没有提供点赞 / 评分数据",
            theme = theme,
        )
        Spacer(Modifier.height(9.dp))
        Text(
            "小说接口只返回正文、作者与标签等基础信息；评论与互动数据请到 $siteName 原站页面查看。",
            color = theme.dim.copy(alpha = 0.9f),
            fontSize = 10.sp,
            lineHeight = 14.5.sp,
        )
        if (hasOriginal) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(theme.accent.copy(alpha = 0.13f))
                    .border(1.dp, theme.accent.copy(alpha = 0.35f), RoundedCornerShape(50))
                    .clickable(onClick = onOpenOriginal)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.OpenInNew, null, tint = theme.accent, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(5.dp))
                Text("去原站看评论", color = theme.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun NovelInteractionRow(badge: String, title: String, desc: String, theme: ReaderTheme) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(badge, fontSize = 13.sp, color = theme.dim)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = theme.fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(desc, color = theme.dim.copy(alpha = 0.9f), fontSize = 10.5.sp, lineHeight = 14.5.sp)
        }
        Text("—", color = theme.dim.copy(alpha = 0.5f), fontSize = 12.sp)
    }
}
