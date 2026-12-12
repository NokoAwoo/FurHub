// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder

/** 全局 JSON 配置：宽松解析，便于站点 API 演进。 */
val AppJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    isLenient = true
    coerceInputValues = true
}

@Serializable
data class Author(
    val name: String,
    val id: String? = null,
    val url: String? = null,
    val avatar: String? = null,
)

@Serializable
data class Item(
    val site: String,
    val id: String,
    val url: String = "",
    val title: String? = null,
    val author: Author? = null,
    /** 已代理的相对 URL（/img?s=..&u=..） */
    val thumbnail: String? = null,
    val preview: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val rating: String? = null,
    val tags: List<String> = emptyList(),
    val score: Int? = null,
    val favCount: Int? = null,
    val commentCount: Int? = null,
    val viewCount: Int? = null,
    val pageCount: Int = 1,
    val createdAt: Long? = null,
    val kind: String = "image",
    val excerpt: String? = null,
)

@Serializable
data class Feed(
    val site: String,
    val items: List<Item> = emptyList(),
    val page: Int = 1,
    val hasMore: Boolean = false,
    val total: Int? = null,
    val error: String? = null,
)

@Serializable
data class ImageRef(
    val thumbnail: String? = null,
    val sample: String? = null,
    val full: String,
    val width: Int? = null,
    val height: Int? = null,
)

@Serializable
data class Comment(
    val id: String,
    val author: Author? = null,
    val text: String,
    val createdAt: Long? = null,
    /** 父评论 id（楼中楼）；为空表示顶层评论。 */
    val parentId: String? = null,
    /** 楼中楼层级：0=顶层，1=二级…（解析端按数据计算好，UI 直接用）。 */
    val depth: Int = 0,
    val likeCount: Int? = null,
)

@Serializable
data class NovelDetail(
    val site: String,
    val id: String,
    val title: String,
    val author: Author? = null,
    val cover: String? = null,
    /** 纯文本，段落之间用空行分隔 */
    val content: String = "",
    val tags: List<String> = emptyList(),
    val createdAt: Long? = null,
    val url: String? = null,
    val chapters: List<NovelChapter> = emptyList(),
)

@Serializable
data class NovelChapter(val id: String, val title: String)

@Serializable
data class PostDetail(
    val item: Item,
    val descriptionHtml: String? = null,
    val descriptionText: String? = null,
    val images: List<ImageRef> = emptyList(),
    val sources: List<String> = emptyList(),
    val comments: List<Comment> = emptyList(),
    val novel: NovelDetail? = null,
)

@Serializable
data class ArtistProfile(
    val site: String,
    val author: Author,
    val bio: String? = null,
    val stats: Map<String, String> = emptyMap(),
    val isFollowing: Boolean? = null,
    val feed: Feed? = null,
    val links: List<NamedLink> = emptyList(),
)

@Serializable
data class NamedLink(val title: String, val url: String)

@Serializable
data class TagSuggestion(val name: String, val count: Int? = null)

@Serializable
data class SiteInfo(
    val id: String,
    val name: String,
    val color: String,
    val caps: List<String>,
    val loginModes: List<String> = emptyList(),
    val requiresAuthForNsfw: Boolean = false,
    val notes: String? = null,
)

@Serializable
data class SiteAuth(
    val username: String? = null,
    val apiKey: String? = null,
    val cookie: String? = null,
    val extra: Map<String, String> = emptyMap(),
    val displayName: String? = null,
)

@Serializable
data class AiProviderConfig(
    val id: String,
    val name: String,
    /** openai | anthropic | gemini */
    val style: String = "openai",
    val baseUrl: String,
    val model: String,
    val apiKey: String = "",
)

@Serializable
data class AppConfig(
    val enabledSites: List<String> = listOf("e621", "furaffinity", "pixiv", "inkbunny", "sofurry", "tbib", "weasyl"),
    val showNsfw: Boolean = true,
    val blurNsfw: Boolean = false,
    val blacklistTags: List<String> = emptyList(),
    /** 通用站点（Pixiv / Rule 34）只显示兽人/兽人相关作品 */
    val furryOnly: Boolean = true,
    val theme: String = "dark",
    val accent: String = "#7C5CFF",
    val targetLang: String = "zh-CN",
    val readerFontScale: Float = 1f,
    val auth: Map<String, SiteAuth> = emptyMap(),
    val aiProviders: List<AiProviderConfig> = emptyList(),
    val activeProviderId: String? = null,
    val imageQuality: String = "preview",
    val version: Int = 1,
)

@Serializable
data class ActionState(
    val site: String = "",
    val id: String = "",
    /** 已收藏/已赞 */
    val faved: Boolean? = null,
    /** e621 投票：1 赞 / -1 踩 / 0 未投 */
    val vote: Int? = null,
    val favoriteCount: Int? = null,
    val score: Int? = null,
    val following: Boolean? = null,
    val likeCount: Int? = null,
    val canFav: Boolean = false,
    val canVote: Boolean = false,
    val canVoteDown: Boolean = false,
    val canFollow: Boolean = false,
    val canLike: Boolean = false,
    /** 拉黑/忽略（站点支持时）：blocked=已拉黑，canBlock=可操作。 */
    val blocked: Boolean? = null,
    val canBlock: Boolean = false,
)

@Serializable
data class ActionRequest(val site: String = "", val id: String = "", val action: String = "")

@Serializable
data class ActionResponse(val ok: Boolean = false, val state: ActionState? = null, val message: String? = null)

@Serializable
data class ActionStateResponse(val state: ActionState? = null)

@Serializable
data class SiteAuthStatus(val loggedIn: Boolean = false, val displayName: String? = null, val mode: String? = null)

@Serializable
data class AuthStatusResponse(val sites: Map<String, SiteAuthStatus> = emptyMap())

@Serializable
data class SectionsResponse(val query: String? = null, val sections: List<Feed> = emptyList())

@Serializable
data class ItemsResponse(val items: List<Item> = emptyList())

@Serializable
data class DetailResponse(val detail: PostDetail)

@Serializable
data class ArtistResponse(val artist: ArtistProfile)

@Serializable
data class NovelResponse(val novel: NovelDetail)

@Serializable
data class TagsResponse(val tags: List<TagSuggestion> = emptyList())

@Serializable
data class ConfigResponse(val config: AppConfig)

@Serializable
data class SimpleResult(val ok: Boolean, val message: String? = null, val sample: String? = null)

@Serializable
data class PingResponse(val ok: Boolean = true, val version: String = "", val mode: String = "app")

@Serializable
data class TranslateRequest(val texts: List<String>, val target: String? = null, val providerId: String? = null)

@Serializable
data class TranslateResponse(val translations: List<String>, val provider: String = "", val ms: Long = 0)

@Serializable
data class ProviderInfo(
    val id: String,
    val name: String,
    val style: String,
    val model: String,
    val baseUrl: String,
    val configured: Boolean,
)

@Serializable
data class ProviderListResponse(val providers: List<ProviderInfo> = emptyList())

/** 图片代理 URL 工具：所有站点适配器都用它把原始图片地址转成前端可用的相对地址。 */
object Img {
    fun proxy(site: String, raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val u = when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("/img?") -> return raw
            else -> raw
        }
        if (!u.startsWith("http")) return u
        val enc = URLEncoder.encode(u, "UTF-8").replace("+", "%20")
        return "/img?s=$site&u=$enc"
    }
}
