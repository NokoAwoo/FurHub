// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.ui.components.AvatarFallback
import com.furhub.app.ui.components.statText
import com.furhub.app.ui.theme.Fur
import com.furhub.core.Comment

// ============================================================
//  详情页评论楼中楼（Comment.parentId / depth / likeCount）
//
//  性能约束（详情页 LazyColumn 的 item 内不能再嵌套 LazyColumn）：
//   - 列表先在 postCommentTree 里一次性整理成前序数组，LazyColumn 只按
//     itemsIndexed 平铺渲染（每条评论 = 一个 item），滚动 / 复用正常；
//   - 单条评论的缩进只用 padding + 一根 2.5dp 色条，不做每帧测量；
//   - 评论量级 ≤100 时建树 + 去重的开销可忽略。
// ============================================================

/** 评论最大缩进层级：超过 3 层的回复合并显示在第 3 层，避免手机上越缩越窄。 */
internal const val POST_COMMENT_MAX_DEPTH = 3

/** 每多一层回复的缩进量（12-16dp 之间的 14dp）。 */
private val POST_COMMENT_INDENT_STEP = 14.dp

/** 一条评论在渲染数组中的位置。 */
internal data class PostCommentNode(
    val comment: Comment,
    /** 实际渲染层级（已按 [POST_COMMENT_MAX_DEPTH] 钳制）。 */
    val level: Int,
    /** 后端数据里的真实层级，用于标记「更深回复已合并」。 */
    val rawLevel: Int = level,
)

/**
 * 把后端返回的平铺评论整理成「先顶层、回复紧跟其父」的渲染顺序：
 * - 按 `parentId` 建树后 DFS 前序展开（父评论后面紧跟它的整棵回复子树）；
 * - 顶层保持后端原始顺序，同一父评论的回复也保持原始顺序（稳定归位）；
 * - `parentId` 找不到父评论（父评论不在本页 / 已删除 / 自引用）时按顶层处理；
 * - 环路、重复 id 等脏数据用 visited 兜底，保证每条评论恰好渲染一次、不丢数据；
 * - 只有 `depth` 没有 `parentId` 的站点（纯缩进数据）：保留其 depth 作为缩进层级。
 */
internal fun postCommentTree(comments: List<Comment>): List<PostCommentNode> {
    if (comments.isEmpty()) return emptyList()
    val count = comments.size
    val idToIndex = HashMap<String, Int>(count * 2)
    comments.forEachIndexed { index, comment ->
        if (comment.id.isNotBlank()) idToIndex.putIfAbsent(comment.id, index)
    }
    // 子节点按原始顺序分组：DFS 时天然保持「同一 parent 的回复连续」
    val children = HashMap<Int, MutableList<Int>>(count)
    val roots = ArrayList<Int>(count)
    comments.forEachIndexed { index, comment ->
        val parentId = comment.parentId?.takeIf { it.isNotBlank() }
        val parentIndex = parentId?.let { idToIndex[it] }
        if (parentIndex != null && parentIndex != index) {
            children.getOrPut(parentIndex) { ArrayList(2) }.add(index)
        } else {
            roots.add(index)
        }
    }

    val out = ArrayList<PostCommentNode>(count)
    val visited = BooleanArray(count)

    fun walk(index: Int, level: Int) {
        if (visited[index]) return
        visited[index] = true
        val comment = comments[index]
        // 只有 depth 没有 parentId 的脏 / 简化数据：把 depth 当渲染层级
        val depthOnlyLevel = if (comment.parentId.isNullOrBlank()) comment.depth.coerceAtLeast(0) else 0
        val rawLevel = if (level == 0 && depthOnlyLevel > 0) depthOnlyLevel else level
        out.add(
            PostCommentNode(
                comment = comment,
                level = rawLevel.coerceAtMost(POST_COMMENT_MAX_DEPTH),
                rawLevel = rawLevel,
            ),
        )
        children[index]?.forEach { child -> walk(child, level + 1) }
    }

    roots.forEach { walk(it, 0) }
    // 环路等从顶层不可达的脏数据：兜底按顶层渲染，保证不丢评论
    for (index in 0 until count) {
        if (!visited[index]) walk(index, 0)
    }
    return out
}

/**
 * 楼中楼单条评论：
 * - 头像（[AvatarFallback]：有 avatar 直连加载，没有则首字母渐变兜底）、名字、时间；
 * - 正文（评论里的 HTML 先洗成纯文本）与点赞数（`likeCount` 非空才显示）；
 * - 回复按层级左侧缩进 + 竖色条表示层级，最深 3 层，更深的合并到第 3 层。
 */
@Composable
internal fun PostCommentRow(node: PostCommentNode, siteColor: Color, modifier: Modifier = Modifier) {
    val comment = node.comment
    val reply = node.level > 0
    val indent = POST_COMMENT_INDENT_STEP * node.level
    val shape = RoundedCornerShape(if (reply) 12.dp else 14.dp)
    val lineColor = siteColor.copy(
        alpha = when {
            node.rawLevel > POST_COMMENT_MAX_DEPTH -> 0.26f
            reply -> (0.62f - 0.13f * node.level).coerceAtLeast(0.32f)
            else -> 0.62f
        },
    )
    val body = postHtmlToText(comment.text).ifBlank { comment.text }

    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(start = 14.dp + indent, end = 14.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (reply) {
            // 层级竖线 / 色条：只画最近一层，配合缩进即可看出回复归属
            Box(
                Modifier
                    .padding(top = 2.dp, bottom = 2.dp)
                    .width(2.5.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(lineColor),
            )
            Spacer(Modifier.width(8.dp))
        }
        AvatarFallback(
            name = comment.author?.name,
            color = siteColor,
            size = if (reply) 26 else 32,
            avatarUrl = comment.author?.avatar,
        )
        Spacer(Modifier.width(9.dp))
        Column(
            Modifier
                .weight(1f)
                .clip(shape)
                .background(Fur.surface)
                .border(1.dp, if (reply) siteColor.copy(alpha = 0.20f) else Fur.line, shape)
                .padding(horizontal = 11.dp, vertical = 9.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    comment.author?.name?.takeIf { it.isNotBlank() } ?: "匿名",
                    color = Fur.text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                postTimeText(comment.createdAt)?.let {
                    Spacer(Modifier.width(6.dp))
                    Text(it, color = Fur.faint, fontSize = 9.5.sp, maxLines = 1)
                }
            }
            Spacer(Modifier.height(5.dp))
            Text(
                body,
                color = Fur.dim,
                fontSize = 12.5.sp,
                lineHeight = 19.sp,
            )
            val likes = comment.likeCount
            if (likes != null) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = "点赞数",
                        tint = Fur.pink.copy(alpha = 0.82f),
                        modifier = Modifier.size(11.dp),
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(statText(likes), color = Fur.faint, fontSize = 9.5.sp, maxLines = 1)
                }
            }
        }
    }
}
