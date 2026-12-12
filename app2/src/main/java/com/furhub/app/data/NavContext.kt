// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.data

import androidx.compose.ui.geometry.Rect
import com.furhub.core.Item

/**
 * 「详情页上下翻」的进程级列表上下文。
 *
 * 列表页在 `nav.push(Route.Detail(...))` 之前调用 [set] 把当前列表交出来；
 * 详情页再用 [currentIndex] / [neighborItem] 定位当前作品在列表中的位置并翻相邻作品，
 * 翻页只改详情页内部状态，不 push 路由，返回列表时依旧是原列表（配合 ScreenCache 数据/位置都在）。
 *
 * 仅主线程使用；进程退出即清空。
 */
object NavContext {
    private var sourceKey: String = ""
    private var entries: List<Item> = emptyList()
    private var indexByKey: Map<String, Int> = emptyMap()

    /** 最近一次被定位到的列表下标（详情页翻页后随之更新；-1 = 当前不在列表上下文里）。 */
    var lastIndex: Int = -1
        private set

    /** 缩略图起点矩形（列表卡片封面图的 boundsInRoot），用于详情页「缩略图→大图」渐入放大。 */
    private var originRect: Rect? = null

    /** 是否有可用的列表上下文（详情页据此决定是否显示悬浮胶囊）。 */
    val isActive: Boolean get() = entries.isNotEmpty()

    /** 上下文来源页面的稳定 key，如 "discover"、"search"、"artist:fa:name"。 */
    val source: String get() = sourceKey

    val size: Int get() = entries.size

    /**
     * 保存当前列表上下文（按 site+id 去重并保留原始顺序）。
     * @param sourceKey 来源页面稳定 key，仅用于调试/回溯，不参与翻页。
     */
    fun set(sourceKey: String, items: List<Item>) {
        val cleaned = items
            .asSequence()
            .filter { it.id.isNotBlank() }
            .distinctBy { "${it.site}:${it.id}" }
            .toList()
        entries = cleaned
        indexByKey = HashMap<String, Int>(cleaned.size * 2).apply {
            cleaned.forEachIndexed { index, item -> putIfAbsent(itemKey(item.site, item.id), index) }
        }
        this.sourceKey = sourceKey
        lastIndex = -1
    }

    /** 当前作品在列表里的下标；-1 表示不在上下文里。命中时同步 [lastIndex]。 */
    fun currentIndex(site: String, id: String): Int {
        val index = indexByKey[itemKey(site, id)] ?: return -1
        lastIndex = index
        return index
    }

    /** 当前作品的相邻作品；delta = -1 上一个 / +1 下一个（越界返回 null）。 */
    fun neighborItem(site: String, id: String, delta: Int): Item? {
        val index = currentIndex(site, id)
        if (index < 0 || delta == 0) return null
        return entries.getOrNull(index + delta)
    }

    /** 直接按列表下标取作品（详情页翻页后可用于兜底）。 */
    fun itemAt(index: Int): Item? = entries.getOrNull(index)

    fun items(): List<Item> = entries

    /**
     * 记录被点缩略图的起点矩形（坐标系：Compose 根布局 `boundsInRoot()`）。
     * 列表页在 `nav.push(Route.Detail(...))` 之前调用；[set] 不会清它。
     */
    fun setOrigin(rect: Rect?) {
        originRect = rect
    }

    /** 读取缩略图起点矩形（不消费；详情页多用于判断是否有动画起点）。 */
    fun origin(): Rect? = originRect

    /** 读取并清空缩略图起点矩形（详情页首帧消费一次，避免下一次进入复用旧矩形）。 */
    fun takeOrigin(): Rect? {
        val rect = originRect
        originRect = null
        return rect
    }

    fun clearOrigin() {
        originRect = null
    }

    fun clear() {
        sourceKey = ""
        entries = emptyList()
        indexByKey = emptyMap()
        lastIndex = -1
        originRect = null
    }

    private fun itemKey(site: String, id: String): String = "$site:$id"
}
