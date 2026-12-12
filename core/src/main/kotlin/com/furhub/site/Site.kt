// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.site

import com.furhub.core.*

enum class Capability {
    SEARCH, HOT, NEW, TOP, ARTIST, NOVEL, TAGS, FOLLOWING, FAVORITES,
    LOGIN_PASSWORD, LOGIN_COOKIE, APIKEY
}

enum class FeedMode { HOT, NEW, TOP, FOLLOWING, FAVORITES }

enum class SearchOrder { RELEVANCE, NEW, POPULAR }

enum class Period { DAY, WEEK, MONTH, ALL }

/** 每个站点实现这一个接口，注册到 SiteRegistry 即可被 API 层调用。 */
interface Site {
    val id: String
    val name: String
    val color: String
    val caps: Set<Capability>

    /** 登录方式：password / cookie / apikey（对应 caps 里的 LOGIN_*） */
    val loginModes: Set<String> get() = emptySet()

    /** 图片代理需要附加的 Referer（如 pixiv 的 i.pximg.net 必须带）。 */
    val imageReferer: String? get() = null

    val notes: String? get() = null

    /** 该站 R18 是否需要登录（前端提示用） */
    val requiresAuthForNsfw: Boolean get() = false

    /** 通用站点（非兽圈原生，如 Pixiv / Rule 34）：开启「只显示兽人内容」时需要过滤人类作品 */
    val isGeneral: Boolean get() = false

    suspend fun feed(
        mode: FeedMode,
        period: Period,
        tag: String?,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
    ): Feed

    suspend fun search(
        query: String,
        order: SearchOrder,
        page: Int,
        limit: Int,
        auth: SiteAuth?,
        nsfw: Boolean,
        timeRange: LongRange? = null,
    ): Feed

    suspend fun post(id: String, auth: SiteAuth?): PostDetail

    suspend fun artist(name: String, page: Int, auth: SiteAuth?): ArtistProfile =
        throw ApiException("unsupported", "该站点暂不支持画师页")

    suspend fun novels(query: String?, page: Int, auth: SiteAuth?, nsfw: Boolean): Feed =
        throw ApiException("unsupported", "该站点暂不支持小说")

    suspend fun novel(id: String, auth: SiteAuth?): NovelDetail =
        throw ApiException("unsupported", "该站点暂不支持小说")

    suspend fun tagSuggest(q: String): List<TagSuggestion> = emptyList()

    /** 账号密码登录：返回可直接持久化的 SiteAuth；不支持则返回 null。 */
    suspend fun login(username: String, password: String): SiteAuth? = null

    /** 校验已保存的登录态是否仍然有效（可发一个轻量请求）。 */
    suspend fun validate(auth: SiteAuth): Boolean = true

    /**
     * 查询当前登录用户对该作品的互动状态（收藏/点赞/投票/关注画师）。
     * 返回 null 表示该站点不支持站内互动，前端隐藏对应按钮（本地收藏仍可用）。
     */
    suspend fun actionState(id: String, auth: SiteAuth?): ActionState? = null

    /**
     * 执行站内互动，返回更新后的状态。
     * action ∈ fav_add / fav_remove / vote_up / vote_down / unvote / like / unlike / follow / unfollow
     */
    suspend fun interact(id: String, action: String, auth: SiteAuth?): ActionState? =
        throw ApiException("unsupported", "该站点不支持此操作")

    fun info(): SiteInfo = SiteInfo(
        id = id,
        name = name,
        color = color,
        caps = caps.map { it.name },
        loginModes = loginModes.toList(),
        requiresAuthForNsfw = requiresAuthForNsfw,
        notes = notes,
    )
}
