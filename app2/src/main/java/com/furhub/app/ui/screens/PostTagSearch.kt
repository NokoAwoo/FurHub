// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.furhub.app.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.ui.theme.Fur
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.sin

// ============================================================
//  详情页「标签搜索」多选弹层（用户反馈第 7 条）
//
//  交互：
//   - 详情页点任意标签：把标签加入「已选标签」并弹出底部卡片（不再直接跳搜索页）；
//   - 可关闭卡片继续浏览别的插画/再点标签，已选标签跨作品保留（进程级记忆），
//     真正想去搜索时点卡片里的「搜索」按钮才跳到搜索页并立即执行；
//   - 卡片里可手动输入：空格 / 回车 / # 自动生成 chip，`-tag` 为排除样式；
//   - chip 点 ×（整颗 chip 可点）移除；「清空」清空全部，「取消」保留已选标签只关卡片。
// ============================================================

/** 标签搜索的已选标签：跨插画/跨页面保留，最后统一搜索。 */
internal object PostTagSearchMemory {
    var tags by mutableStateOf<List<String>>(emptyList())
}

/** 输入框里会触发「生成 chip」的分隔符：空格 / 换行 / Tab / 全角空格 / # / 全角＃。 */
private val POST_TAG_SEPARATORS = charArrayOf(' ', '\n', '\t', '\u3000', '#', '＃')

/** 输入文本 → 标签 token（`-` 前缀保留为排除标签；`#` 只是分隔符，不进查询）。 */
internal fun postTagInputTokens(raw: String): List<String> =
    raw.trim()
        .split(Regex("[\\s\\u3000#＃]+"))
        .map { it.trim() }
        .filter { it.isNotBlank() && it != "-" }

/** 添加标签：大小写不敏感去重；同名正/反标签互斥；`-` 前缀表示排除。 */
internal fun postTagAdd(tags: List<String>, raw: String): List<String> {
    val input = raw.trim()
    if (input.isEmpty()) return tags
    val exclude = input.startsWith("-")
    val name = input.removePrefix("-").trim()
    if (name.isEmpty()) return tags
    val target = (if (exclude) "-" else "") + name
    if (tags.any { it.equals(target, ignoreCase = true) }) return tags
    val rest = tags.filterNot { it.removePrefix("-").equals(name, ignoreCase = true) }
    return rest + target
}

/** 已选标签 → 搜索页查询串（空格连接 = AND 语义；`-tag` 表示排除）。 */
internal fun postTagQuery(tags: List<String>): String =
    tags.joinToString(" ") { it.trim() }.trim()

/** 把输入框里尚未生成 chip 的文字并入标签列表（点「搜索」时兜底）。 */
internal fun postTagMerge(tags: List<String>, pendingInput: String): List<String> {
    var out = tags
    postTagInputTokens(pendingInput).forEach { token -> out = postTagAdd(out, token) }
    return out
}

/**
 * 底部「标签搜索」卡片。由 DetailScreen 在点击详情页标签后调用；
 * onSearch 拿到最终标签列表（已含输入框里未提交的 token），由调用方拼查询串并跳搜索页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PostTagSearchSheet(
    tags: List<String>,
    onTagsChange: (List<String>) -> Unit,
    onDismiss: () -> Unit,
    onSearch: (List<String>) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    // 正在播放「缩小淡出+抖动」退出动画的 chip；动画播完才真正从已选列表移除
    var removingTag by remember { mutableStateOf<String?>(null) }

    fun removeTagAnimated(tag: String) {
        if (removingTag != null) return
        removingTag = tag
        scope.launch {
            delay(190)
            // 用最新已选列表做移除，避免 190ms 内又添加的标签被旧快照覆盖
            onTagsChange(PostTagSearchMemory.tags.filterNot { it == tag })
            if (removingTag == tag) removingTag = null
        }
    }

    fun dismissAnimated() {
        scope.launch {
            runCatching { sheetState.hide() }
            onDismiss()
        }
    }

    /** 回车 / 提交输入框：把当前输入生成 chip。 */
    fun commitPendingInput() {
        val next = postTagMerge(tags, input)
        if (next != tags) onTagsChange(next)
        input = ""
    }

    /** 输入变化：遇到分隔符就把完整 token 立即转成 chip，未完成的留在输入框。 */
    fun onInputChange(raw: String) {
        val cut = raw.lastIndexOfAny(POST_TAG_SEPARATORS)
        if (cut < 0) {
            input = raw
            return
        }
        val complete = raw.substring(0, cut + 1)
        val pending = raw.substring(cut + 1)
        val next = postTagMerge(tags, complete)
        if (next != tags) onTagsChange(next)
        input = pending
    }

    val mergedTags = postTagMerge(tags, input)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Fur.surface,
        contentColor = Fur.text,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Fur.lineStrong) },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("标签搜索", color = Fur.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                if (tags.isNotEmpty()) {
                    Text("已选 ${tags.size} 个", color = Fur.faint, fontSize = 10.5.sp)
                }
            }
            Text(
                "从详情页点标签会加进这里，可继续浏览别的作品再添加；手动输入时 空格 / # / 回车生成标签，-tag 表示排除。",
                color = Fur.faint,
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
            )

            if (tags.isEmpty()) {
                Text(
                    "还没有已选标签：点详情页的标签，或在下面输入",
                    color = Fur.faint.copy(alpha = 0.8f),
                    fontSize = 11.5.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0x0FFFFFFF))
                        .border(1.dp, Fur.line, RoundedCornerShape(12.dp))
                        .padding(vertical = 14.dp),
                )
            } else {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 132.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    tags.forEach { tag ->
                        PostTagSearchChip(
                            tag = tag,
                            removing = removingTag == tag,
                            onRemove = { removeTagAnimated(tag) },
                        )
                    }
                }
            }

            // 输入框：空格 / 回车 / # 自动生成 chip
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x14FFFFFF))
                    .border(1.dp, Fur.line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("#", color = Fur.accent2, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(7.dp))
                BasicTextField(
                    value = input,
                    onValueChange = { raw -> onInputChange(raw) },
                    modifier = Modifier.weight(1f),
                    textStyle = TextStyle(color = Fur.text, fontSize = 13.sp),
                    singleLine = true,
                    cursorBrush = SolidColor(Fur.accent2),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { commitPendingInput() }),
                    decorationBox = { inner ->
                        Box {
                            if (input.isBlank()) {
                                Text(
                                    "输入标签，如 wolf 或 -human",
                                    color = Fur.faint,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )
                if (input.isNotBlank()) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "清空输入",
                        tint = Fur.faint,
                        modifier = Modifier
                            .size(15.dp)
                            .clickable { input = "" },
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = {
                        input = ""
                        onTagsChange(emptyList())
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("清空", color = Fur.faint, fontSize = 12.sp)
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { dismissAnimated() },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("取消", color = Fur.dim, fontSize = 12.sp)
                }
                Spacer(Modifier.width(4.dp))
                Button(
                    onClick = {
                        if (mergedTags.isNotEmpty()) {
                            onTagsChange(mergedTags)
                            input = ""
                            onSearch(mergedTags)
                        }
                    },
                    enabled = mergedTags.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Fur.accent,
                        disabledContainerColor = Fur.accent.copy(alpha = 0.28f),
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.Search, null, tint = Color.White, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("搜索", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * 已选标签 chip（标签弹层）：
 * 添加时 scale 弹入 + 主色高光闪一下 + 白色流光扫过；点按有回弹+震动；
 * 删除时缩小淡出 + 左右抖动（由调用方 removing 驱动退出动画，播完再真正移除）。
 * `-tag`（排除）用红色样式区分。
 */
@Composable
private fun PostTagSearchChip(
    tag: String,
    removing: Boolean,
    onRemove: () -> Unit,
) {
    val exclude = tag.startsWith("-")
    val name = tag.removePrefix("-")
    val tint = if (exclude) Fur.red else Fur.accent2
    val appear = remember(tag) { Animatable(0f) }
    val glow = remember(tag) { Animatable(1f) }
    val sweep = remember(tag) { Animatable(0f) }
    val exit = remember(tag) { Animatable(0f) }
    LaunchedEffect(tag) {
        appear.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 540f))
        launch { glow.animateTo(0f, tween(600, easing = FastOutSlowInEasing)) }
        sweep.animateTo(1f, tween(500, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(removing) {
        if (removing) exit.animateTo(1f, tween(180, easing = FastOutSlowInEasing))
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.86f else 1f,
        animationSpec = spring(dampingRatio = 0.4f, stiffness = 950f),
        label = "sheetTagPress",
    )
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier
            .graphicsLayer {
                val s = appear.value.coerceIn(0f, 1.1f) * pressScale * (1f - 0.42f * exit.value)
                scaleX = s
                scaleY = s
                alpha = appear.value.coerceIn(0f, 1f) * (1f - exit.value)
                // 删除抖动：快速左右摆动 + 轻微旋转，幅度随退出衰减
                translationX = sin(exit.value * 46f) * 3.dp.toPx() * (1f - exit.value)
                rotationZ = sin(exit.value * 34f) * 2.4f * (1f - exit.value)
            }
            .clip(RoundedCornerShape(50))
            .background(tint.copy(alpha = 0.13f + 0.14f * glow.value.coerceIn(0f, 1f)))
            .border(1.dp, tint.copy(alpha = 0.42f), RoundedCornerShape(50))
            .drawBehind {
                val sv = sweep.value
                if (sv > 0.001f && sv < 0.999f) {
                    val bandW = size.width * 0.6f
                    val x = -bandW + (size.width + bandW) * sv
                    drawRect(
                        brush = Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.32f * (1f - sv)), Color.Transparent),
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
                onRemove()
            }
            .padding(start = 9.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            (if (exclude) "−#" else "#") + name,
            color = if (exclude) Fur.red else Fur.dim,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Spacer(Modifier.width(5.dp))
        Icon(
            Icons.Rounded.Close,
            contentDescription = "移除标签 $tag",
            tint = tint,
            modifier = Modifier.size(12.dp),
        )
    }
}
