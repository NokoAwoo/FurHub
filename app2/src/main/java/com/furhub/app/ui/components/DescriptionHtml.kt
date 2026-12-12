// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.LinkMapper
import com.furhub.app.ui.theme.Fur

private fun stripTags(s: String): String = s
    .replace(Regex("(?i)<br\\s*/?>"), "\n")
    .replace(Regex("<[^>]+>"), "")
    .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
    .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")

/** 把简介 HTML 转成带可点击链接的 AnnotatedString。 */
fun buildDescriptionText(html: String?): AnnotatedString {
    if (html.isNullOrBlank()) return AnnotatedString("")
    return buildAnnotatedString {
        var last = 0
        Regex("(?is)<a\\s[^>]*href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>").findAll(html).forEach { m ->
            val startRange = m.range.first
            if (startRange > last) append(stripTags(html.substring(last, startRange)))
            val label = stripTags(m.groupValues[2]).ifBlank { m.groupValues[1] }
            val start = length
            append(label)
            addStringAnnotation("URL", m.groupValues[1], start, length)
            last = m.range.last + 1
        }
        if (last < html.length) append(stripTags(html.substring(last)))
    }
}

@Composable
fun DescriptionHtml(
    html: String?,
    fallbackText: String? = null,
    collapsedLines: Int = 8,
    onOpenLink: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val source = html?.takeIf { it.isNotBlank() } ?: fallbackText ?: return
    val annotated = remember(source) { buildDescriptionText(source) }
    val uriHandler = LocalUriHandler.current
    Column(Modifier.fillMaxWidth()) {
        ClickableText(
            text = annotated,
            style = TextStyle(color = Fur.dim, fontSize = 13.sp, lineHeight = 20.sp),
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            overflow = TextOverflow.Ellipsis,
            onClick = { offset ->
                val url = annotated.getStringAnnotations("URL", offset, offset).firstOrNull()?.item
                if (!url.isNullOrBlank()) {
                    if (LinkMapper.mapUrl(url) != null) onOpenLink(url) else uriHandler.openUri(url)
                }
            },
        )
        if (!expanded && source.length > 260) {
            TextButton(onClick = { expanded = true }, contentPadding = PaddingValues(0.dp)) {
                Text("展开全文", fontSize = 11.5.sp, color = Fur.accent2)
            }
        }
    }
}

/** FA 系列导航按钮：首篇/上一篇/下一篇/末篇 */
@Composable
fun SeriesBar(
    first: String?, prev: String?, next: String?, last: String?,
    index: Int?, total: Int?,
    onOpen: (String) -> Unit,
) {
    if (first == null && prev == null && next == null && last == null) return
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0x14223355))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (index != null && total != null) {
            Text(
                "第 $index/$total 篇", color = Fur.accent2, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            )
        }
        listOf(
            Triple("首篇", first, first == null), Triple("上一篇", prev, prev == null),
            Triple("下一篇", next, next == null), Triple("末篇", last, last == null),
        ).forEach { (label, url, disabled) ->
            TextButton(onClick = { if (!url.isNullOrBlank()) onOpen(url) }, enabled = !disabled, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(label, fontSize = 11.5.sp, color = if (disabled) Fur.faint.copy(alpha = 0.5f) else Fur.text)
            }
        }
    }
}
