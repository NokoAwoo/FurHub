// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import com.furhub.app.data.AppRepo
import com.furhub.app.data.CachedPostDetail
import com.furhub.app.data.NavContext
import com.furhub.app.data.ScreenCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * 相邻作品详情预取（详情页上下翻用）。
 *
 * 详情页展示当前作品时，在后台把列表里前后相邻的最多 3 个作品的 `AppRepo.post`
 * 详情预取并写进 [ScreenCache] 的 detail:<site>:<id> 条目：
 * 用户点悬浮胶囊翻页时，详情页首帧就能拿到完整数据（图片/简介/评论），过渡动画不闪骨架。
 *
 * 说明：
 * - 预取只含 PostDetail（互动 actionState 由详情页打开时再补拉，头像/点赞等稍后到位即可）；
 * - 已有缓存条目不再重复请求；同一作品并发预取去重；
 * - 进程级协程作用域，页面销毁不影响已完成预取，失败静默（翻页时会正常加载）。
 */
object PostDetailPreloader {
    /** 每次最多预取的相邻作品数。 */
    private const val MAX_PREFETCH = 3

    /** 优先级：先下后上（用户更常往下翻），再补更远的一个。 */
    private val OFFSETS = intArrayOf(1, -1, 2)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /** 预取当前作品在 [NavContext] 列表里前后相邻的作品详情。 */
    fun prefetchAround(site: String, id: String) {
        if (!NavContext.isActive) return
        var started = 0
        for (delta in OFFSETS) {
            if (started >= MAX_PREFETCH) break
            val item = NavContext.neighborItem(site, id, delta) ?: continue
            val targetSite = item.site
            val targetId = item.id
            if (targetSite.isBlank() || targetId.isBlank()) continue
            val cacheKey = ScreenCache.detailKey(targetSite, targetId)
            // 已有缓存（用户看过 / 已预取过）就不再请求
            if (ScreenCache.get<CachedPostDetail>(cacheKey) != null) continue
            if (!inFlight.add(cacheKey)) continue
            started += 1
            scope.launch {
                try {
                    val detail = AppRepo.post(targetSite, targetId)
                    if (ScreenCache.get<CachedPostDetail>(cacheKey) == null) {
                        val faved = runCatching { AppRepo.isFavorite(detail.item) }.getOrDefault(false)
                        ScreenCache.put(
                            cacheKey,
                            CachedPostDetail(
                                detail = detail,
                                actionState = null,
                                faved = faved,
                                pagerPage = 0,
                            ),
                        )
                    }
                } catch (_: Throwable) {
                    // 预取失败静默：真正翻过去时会走正常加载并给出错误态
                } finally {
                    inFlight.remove(cacheKey)
                }
            }
        }
    }
}
