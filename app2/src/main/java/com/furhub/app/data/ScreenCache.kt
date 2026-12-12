// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.data

import com.furhub.core.ActionState
import com.furhub.core.AppConfig
import com.furhub.core.ArtistProfile
import com.furhub.core.Item
import com.furhub.core.PostDetail

// ============================================================
//  页面数据缓存（进程内）
//
//  背景：MainActivity 的 AnimatedContent 会销毁非当前页面，之前只记忆了
//  滚动 index/offset：返回时页面重建会重新拉网络、先闪骨架屏，滚动位置也
//  会被空列表 clamp 掉，体验和「页面没销毁」差距很大。
//
//  这里缓存**页面数据**：命中缓存时首帧同步拿到数据，不显示骨架屏、不发
//  网络请求；刷新/翻页等真实请求成功后回写缓存。用户明确「RAM 占用不管」，
//  所以是纯内存缓存（进程退出即清空），用 LRU 双上限避免无限增长：
//   - 最多 [ScreenCache.MAX_ENTRIES] 个页面 key；
//   - 最多约 [ScreenCache.MAX_ITEMS] 条作品/评论（按条目权重累计）。
//
//  滚动位置仍由 ui/ScrollMemory 负责（列表首帧就有数据后初值能正确生效）。
// ============================================================

/** 作品流页面快照：发现页（mode/period/站点筛选）、关注流。 */
data class CachedFeedPage(
    val items: List<Item>,
    val page: Int,
    val hasMore: Boolean,
    val errors: List<Pair<String, String>> = emptyList(),
    val at: Long = System.currentTimeMillis(),
) : ScreenCache.Payload {
    override val weight: Int get() = items.size
}

/** 画师页快照：资料 + 作品分页 + 关注/拉黑状态（命中缓存时不再请求 actionState）。 */
data class CachedArtistPage(
    val profile: ArtistProfile,
    val items: List<Item>,
    val page: Int,
    val hasMore: Boolean,
    val feedError: String?,
    val feedTotal: Int?,
    val followState: ActionState?,
    val at: Long = System.currentTimeMillis(),
) : ScreenCache.Payload {
    override val weight: Int get() = items.size + 1
}

/** 作品详情快照：详情（含评论）+ 互动状态 + 本地收藏状态 + 当前大图页。 */
data class CachedPostDetail(
    val detail: PostDetail,
    val actionState: ActionState?,
    val faved: Boolean,
    val pagerPage: Int,
    val at: Long = System.currentTimeMillis(),
) : ScreenCache.Payload {
    override val weight: Int get() = detail.images.size + detail.comments.size + 1
}

/** 「我的 → 站点收藏」某个站点 / 登录态下的快照。 */
data class CachedSiteFavorites(
    val siteId: String,
    val items: List<Item>,
    val page: Int,
    val hasMore: Boolean,
    val total: Int?,
    val error: String?,
    val errorSite: String?,
    val everLoaded: Boolean,
    val at: Long = System.currentTimeMillis(),
) : ScreenCache.Payload {
    override val weight: Int get() = items.size
}

object ScreenCache {
    /** 缓存 payload 需要告诉缓存自己占多少条作品/评论，用于 [MAX_ITEMS] 上限。 */
    interface Payload {
        val weight: Int
    }

    /** 最多缓存的页面 key 数。 */
    const val MAX_ENTRIES = 24

    /** 所有页面加起来的作品/评论条目上限（约 2000 条，够几个大页面来回切）。 */
    const val MAX_ITEMS = 2000

    private class Entry(val value: Any, val weight: Int)

    private val lock = Any()

    /** accessOrder=true：读取即刷新 LRU 顺序，淘汰时最旧的在最前面。 */
    private val lru = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {}

    private var totalItems = 0

    /** 读缓存（同时刷新 LRU 顺序）；没有则返回 null。 */
    fun <T : Any> get(key: String): T? = synchronized(lock) {
        val entry = lru[key] ?: return@synchronized null
        @Suppress("UNCHECKED_CAST")
        entry.value as T
    }

    /** 写缓存；同一 key 覆盖写。payload 建议带 [Payload.weight]（Item 条数）。 */
    fun put(key: String, value: Any) {
        if (key.isBlank()) return
        val weight = weightOf(value)
        synchronized(lock) {
            lru.remove(key)?.let { totalItems = (totalItems - it.weight).coerceAtLeast(0) }
            lru[key] = Entry(value, weight)
            totalItems += weight
            trim()
        }
    }

    /** 已有 key 时原地更新（例如详情页点赞后把新的 actionState 写回缓存）。 */
    fun <T : Any> update(key: String, transform: (T) -> T) {
        synchronized(lock) {
            val entry = lru[key] ?: return@synchronized
            @Suppress("UNCHECKED_CAST")
            val next = transform(entry.value as T)
            val weight = weightOf(next)
            totalItems = (totalItems - entry.weight + weight).coerceAtLeast(0)
            lru[key] = Entry(next, weight)
            trim()
        }
    }

    fun remove(key: String) {
        synchronized(lock) {
            lru.remove(key)?.let { totalItems = (totalItems - it.weight).coerceAtLeast(0) }
        }
    }

    fun clear() {
        synchronized(lock) {
            lru.clear()
            totalItems = 0
        }
    }

    fun contains(key: String): Boolean = synchronized(lock) { lru.containsKey(key) }

    /** 调试/自测用：当前 key 数与总条目权重。 */
    fun stats(): String = synchronized(lock) { "keys=${lru.size}/$MAX_ENTRIES items=$totalItems/$MAX_ITEMS" }

    fun keys(): List<String> = synchronized(lock) { lru.keys.toList() }

    private fun weightOf(value: Any): Int = when (value) {
        is Payload -> value.weight
        is Collection<*> -> value.size
        else -> 1
    }

    private fun trim() {
        if (lru.size <= MAX_ENTRIES && totalItems <= MAX_ITEMS) return
        val iterator = lru.entries.iterator()
        // 至少保留一条：单个页面就超过条目上限时宁可超大也不清空
        while ((lru.size > MAX_ENTRIES || totalItems > MAX_ITEMS) && lru.size > 1) {
            val oldest = iterator.next()
            iterator.remove()
            totalItems = (totalItems - oldest.value.weight).coerceAtLeast(0)
        }
    }

    // ---------------------------------------------------------- 稳定 key 工具

    /** 发现页：频道 + 时间范围 + 站点筛选（null=全部站点）+ 内容配置指纹。 */
    fun discoverKey(modeIdx: Int, periodIdx: Int, siteFilter: String?, contentFingerprint: String): String =
        "discover:$modeIdx:$periodIdx:${siteFilter ?: "all"}:$contentFingerprint"

    /** 关注流：站点筛选 + 内容配置指纹 + 已登录站点集合（登录态变化时自动换 key，避免串台）。 */
    fun followingKey(siteFilter: String?, loggedInIds: List<String>, contentFingerprint: String): String =
        "following:${siteFilter ?: "all"}:$contentFingerprint:${loggedInIds.sorted().joinToString("+")}"

    /**
     * 影响信息流内容的配置指纹：启用站点 / NSFW / 兽圈过滤 / 黑名单 / 登录态。
     * 用户改这些设置后 key 变化 → 自动重新拉取，不会拿旧配置的缓存冒充新内容。
     */
    fun contentFingerprint(cfg: AppConfig): String {
        val raw = buildString {
            append(cfg.enabledSites.sorted().joinToString(","))
            append('|').append(cfg.showNsfw)
            append('|').append(cfg.furryOnly)
            append('|').append(cfg.blacklistTags.sorted().joinToString(","))
            append('|').append(cfg.auth.keys.sorted().joinToString(","))
        }
        return Integer.toHexString(raw.hashCode())
    }

    fun artistKey(site: String, name: String): String = "artist:$site:${name.trim()}"

    fun detailKey(site: String, id: String): String = "detail:$site:$id"

    /** 我的 → 站点收藏：站点 + 登录态指纹（登录/退出后 key 变化，不会展示旧账号数据）。 */
    fun siteFavoritesKey(siteId: String, configEpoch: String): String =
        "me:sitefav:$siteId:$configEpoch"
}
