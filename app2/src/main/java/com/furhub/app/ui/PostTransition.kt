// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)

package com.furhub.app.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.furhub.core.Item

// ============================================================
//  「缩略图 ↔ 大图」共享元素转场（用户反馈重设计版）
//
//  设计（轻量、不整屏缩放、不抖动）：
//   - MainActivity 用 Compose 1.7 `SharedTransitionLayout` 包一层路由内容，并通过
//     CompositionLocal 下发 SharedTransitionScope + 每个路由 AnimatedContent 的
//     AnimatedVisibilityScope；
//   - 列表 FeedCard 封面 & 详情大图（第 1 张）用同一个 key `feed-cover:<site>:<id>`
//     挂 `Modifier.sharedElement(...)`：进入详情时只有图片位置平滑迁移 + 内容淡入；
//     退出时图片回落到底层列表卡片（卡片不在视野内时自然退化为普通淡出，由路由转场负责）；
//   - 全程只在 SharedTransitionLayout 内置的动画帧里工作，不产生业务层逐帧重组。
// ============================================================

/** 当前页面 SharedTransitionScope（MainActivity 的 SharedTransitionLayout 提供）。 */
val LocalSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

/** 当前路由内容的 AnimatedVisibilityScope（MainActivity 路由 AnimatedContent 提供）。 */
val LocalPageAnimatedVisibilityScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

/** 列表封面 / 详情大图共享元素 key。 */
fun sharedCoverKey(site: String, id: String): String = "feed-cover:$site:$id"

/**
 * 列表 FeedCard 最近一次点击的作品（进程级，一份即可）。
 *
 * 作用：首次打开某作品时详情数据还在网络路上，详情页可先用这里记录的 [Item]
 * （含缩略图/预览、宽高、标题、作者、标签）合成「首帧占位详情」，
 * 让 hero 图片节点从第一帧就带 sharedElement 进入组合 —— SharedTransitionLayout 才能匹配到
 * 列表封面，缩略图→大图的共享元素动画首次打开也生效；真实详情到达后只替换数据，节点不重建。
 */
object PostCardSeed {
    private var key: String? = null
    private var item: Item? = null

    fun record(item: Item) {
        key = "${item.site}:${item.id}"
        this.item = item
    }

    /** 取与 [site]/[id] 匹配的最近点击作品（不清理，允许同一作品重复打开复用）。 */
    fun take(site: String, id: String): Item? =
        item?.takeIf { key == "$site:$id" }

    fun clear() {
        key = null
        item = null
    }
}

// ---------------- 「进入详情 = 退出详情的严格反放」转场参数 ----------------
// 同一组位移/缩放/透明度参数、同一时长，进入用反向 easing、退出用正向 easing，
// 视觉上两者严格成对镜像（MainActivity 路由 AnimatedContent / DetailScreen 共用）。

/** 详情页进入/退出内容转场时长（ms）：进入与退出完全一致。 */
const val POST_DETAIL_TRANSITION_MS = 220

/** 共享元素图片展开/回落的过渡时间参考（SharedTransitionLayout 内部 spring 动画不受此控制）。 */
const val POST_LIST_TRANSITION_IN_MS = 200
const val POST_LIST_SCALE_MS = 240

/**
 * [FastOutSlowInEasing] 的数学反向曲线：把同一条曲线倒放。
 * 进入动画用它，退出动画用正向曲线，两者时长相同 → 严格互为反放。
 */
val FastOutSlowInReversed: Easing = Easing { fraction ->
    1f - FastOutSlowInEasing.transform(1f - fraction)
}

/**
 * 给「列表封面」或「详情大图（第 1 张）」挂共享元素。
 * 若当前不在 SharedTransitionLayout 内（例如单元测试/预览）则原样返回 modifier，行为退化为普通布局。
 */
@Composable
fun Modifier.sharedFeedCover(site: String, id: String): Modifier {
    val sharedScope = LocalSharedTransitionScope.current ?: return this
    val visibilityScope = LocalPageAnimatedVisibilityScope.current ?: return this
    return with(sharedScope) {
        this@sharedFeedCover.sharedElement(
            rememberSharedContentState(sharedCoverKey(site, id)),
            visibilityScope,
        )
    }
}
