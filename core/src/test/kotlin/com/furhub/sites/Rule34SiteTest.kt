// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.ApiException
import com.furhub.core.SiteAuth
import com.furhub.site.FeedMode
import com.furhub.site.Period
import com.furhub.site.SearchOrder
import com.furhub.site.SiteEnv
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rule 34（Gelbooru 风格 API）解析层测试：fixtures 为真实 autocomplete + 按官方 schema 构造的 dapi 响应。 */
class Rule34SiteTest {
    private val site = Rule34Site()

    private fun fixture(name: String): String =
        this::class.java.getResourceAsStream("/fixtures/$name")
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("fixture 缺失: $name")

    private fun furry(enabled: Boolean, block: () -> Unit) {
        val old = SiteEnv.furryOnly
        SiteEnv.furryOnly = enabled
        try {
            block()
        } finally {
            SiteEnv.furryOnly = old
        }
    }

    @Test
    fun siteInfoIsGeneralWithApiKey() {
        assertEquals("rule34", site.id)
        assertEquals("Rule 34", site.name)
        assertTrue(site.isGeneral)
        assertTrue(site.caps.contains(com.furhub.site.Capability.SEARCH))
        assertTrue(site.caps.contains(com.furhub.site.Capability.TAGS))
        assertTrue(site.caps.contains(com.furhub.site.Capability.APIKEY))
        assertTrue(site.loginModes.contains("apikey"))
        assertNotNull(site.notes)
    }

    @Test
    fun parsesPostList() {
        val items = site.parsePosts(fixture("rule34-posts.json"))
        assertEquals(3, items.size)
        val first = items[0]
        assertEquals("rule34", first.site)
        assertEquals("8765432", first.id)
        assertEquals("https://rule34.xxx/index.php?page=post&s=view&id=8765432", first.url)
        assertEquals("explicit", first.rating)
        assertEquals("image", first.kind)
        assertEquals(42, first.score)
        assertEquals(1200, first.width)
        assertEquals(1500, first.height)
        assertEquals(1, first.pageCount)
        assertNotNull(first.createdAt)
        assertEquals(1717245296000L, first.createdAt) // 2024-06-01 12:34:56 UTC
        assertTrue(first.tags.contains("furry"))
        assertTrue(first.tags.contains("wolf"))
        assertNotNull(first.thumbnail)
        assertTrue(first.thumbnail!!.startsWith("/img?s=rule34&u="))
        assertNotNull(first.preview)
        assertTrue(first.preview!!.startsWith("/img?s=rule34&u="))
        assertEquals("questionable", items[1].rating)
        assertEquals("video", items[2].kind) // file_url 是 .mp4
        assertEquals(301, items[2].score)
    }

    @Test
    fun parsesSinglePostDetailWithCommentsAndSources() {
        val detail = site.parsePostDetail(
            fixture("rule34-post-single.json"),
            fixture("rule34-comments.json"),
        )
        assertEquals("8765432", detail.item.id)
        assertEquals(1, detail.images.size)
        assertTrue(detail.images[0].full.startsWith("/img?s=rule34&u="))
        assertTrue(detail.images[0].full.contains("us.rule34.xxx"))
        assertNotNull(detail.images[0].sample)
        assertNotNull(detail.images[0].thumbnail)
        assertEquals(1200, detail.images[0].width)
        assertEquals(1500, detail.images[0].height)
        assertEquals(1, detail.sources.size)
        assertTrue(detail.sources[0].contains("example.com"))
        assertEquals(3, detail.comments.size)
        // 按时间升序：06-01 20:15 < 06-02 08:00 < 06-02 09:30
        assertEquals("9003", detail.comments[0].id)
        assertEquals("9001", detail.comments[1].id)
        assertEquals("furryfan", detail.comments[1].author?.name)
        assertTrue(detail.comments.any { it.text == "cute & fluffy" }) // HTML entity 已解码
    }

    @Test
    fun handlesEmptyResult() {
        assertTrue(site.parsePosts(fixture("rule34-empty.json")).isEmpty())
        var thrown = false
        try {
            site.parsePostDetail(fixture("rule34-empty.json"), null)
        } catch (e: ApiException) {
            thrown = true
            assertEquals("not_found", e.code)
        }
        assertTrue(thrown)
    }

    @Test
    fun detectsMissingAuthenticationString() {
        assertTrue(site.isMissingAuth(fixture("rule34-missing-auth.json")))
        assertFalse(site.isMissingAuth("[]"))
        assertFalse(site.isMissingAuth("""[{"id":1}]"""))
        assertTrue(site.isMissingAuth("""{"error":"Missing authentication"}"""))
    }

    @Test
    fun parsesRealAutocompleteFixture() {
        val tags = site.parseTagSuggest(fixture("rule34-autocomplete.json"))
        assertEquals(10, tags.size)
        assertEquals("wolf", tags[0].name)
        assertEquals(318890, tags[0].count)
        assertEquals("wolf_girl", tags[1].name)
        assertEquals(48052, tags[1].count)
        // label 里的 HTML entity 与括号计数
        val odonnell = tags.firstOrNull { it.name.contains("o'donnell") }
        assertNotNull(odonnell)
        assertEquals(6417, odonnell!!.count)
        assertTrue(tags.all { it.name.isNotBlank() })
    }

    @Test
    fun feedTagsFollowFurryFilterAndSort() {
        furry(true) {
            val hot = site.buildFeedTags(FeedMode.HOT, null, nsfw = true)
            assertTrue(hot.contains("furry"))
            assertTrue(hot.contains("sort:score:desc"))
            val tagged = site.buildFeedTags(FeedMode.NEW, "wolf", nsfw = true)
            assertEquals("wolf furry sort:id:desc", tagged) // NEW 必须按最新发布（id desc）排序
            assertFalse(tagged.contains("sort:updated"))
            val safe = site.buildFeedTags(FeedMode.TOP, null, nsfw = false)
            assertTrue(safe.contains("furry"))
            assertTrue(safe.contains("sort:score:desc"))
            assertTrue(safe.contains("rating:safe"))
        }
        furry(false) {
            assertFalse(site.buildFeedTags(FeedMode.NEW, null, nsfw = true).contains("furry"))
            assertEquals("wolf sort:id:desc", site.buildFeedTags(FeedMode.NEW, "wolf", nsfw = true))
        }
    }

    @Test
    fun searchTagsFollowOrderAndFurryFilter() {
        furry(true) {
            assertEquals("wolf furry", site.buildSearchTags("wolf", SearchOrder.RELEVANCE, nsfw = true))
            assertEquals("wolf furry sort:score:desc", site.buildSearchTags("wolf", SearchOrder.POPULAR, nsfw = true))
            assertTrue(site.buildSearchTags("wolf", SearchOrder.NEW, nsfw = false).contains("sort:id:desc"))
            assertTrue(site.buildSearchTags("wolf", SearchOrder.NEW, nsfw = false).contains("rating:safe"))
        }
        furry(false) {
            assertEquals("wolf", site.buildSearchTags("wolf", SearchOrder.RELEVANCE, nsfw = true))
        }
    }

    @Test
    fun feedWithoutCredentialsReturnsNeedKeyStructured() = runBlocking {
        val feed = site.feed(FeedMode.NEW, Period.ALL, null, 1, 10, auth = null, nsfw = true)
        assertEquals("rule34", feed.site)
        assertNotNull(feed.error)
        assertTrue(feed.error!!.contains("API Key"))
        assertTrue(feed.items.isEmpty())

        val partial = SiteAuth(username = "12345") // 只有 user_id，没有 api_key
        assertTrue(site.feed(FeedMode.NEW, Period.ALL, null, 1, 10, partial, true).error!!.contains("API Key"))
    }

    @Test
    fun postWithoutCredentialsThrowsNeedKey() = runBlocking {
        var code: String? = null
        try {
            site.post("8765432", null)
        } catch (e: ApiException) {
            code = e.code
        }
        assertEquals("rule34_need_key", code)
    }

    @Test
    fun artistWithoutCredentialsThrowsNeedKey() = runBlocking {
        var code: String? = null
        try {
            site.artist("wolf", 1, null)
        } catch (e: ApiException) {
            code = e.code
        }
        assertEquals("rule34_need_key", code)
    }

    @Test
    fun interactionUnsupportedConclusion() = runBlocking {
        // v1.2 结论：dapi 只读，网页投票需要登录会话 → actionState=null，interact 明确报不支持
        assertNull(site.actionState("8765432", null))
        assertNull(site.actionState("8765432", SiteAuth(username = "1", apiKey = "k")))
        var msg: String? = null
        try {
            site.interact("8765432", "fav_add", SiteAuth(username = "1", apiKey = "k"))
        } catch (e: ApiException) {
            assertEquals("unsupported", e.code)
            msg = e.message
        }
        assertNotNull(msg)
        assertTrue(msg!!.contains("只读"))
    }

    @Test
    fun normalizesArtistNames() {
        assertEquals("wolf", site.normalizeArtist("artist:wolf"))
        assertEquals("fox", site.normalizeArtist(" fox "))
        assertEquals("wolf", site.normalizeArtist("https://rule34.xxx/index.php?page=post&s=list&tags=wolf"))
    }

    @Test
    fun mapsRatings() {
        assertEquals("explicit", site.mapRating("explicit"))
        assertEquals("questionable", site.mapRating("questionable"))
        assertEquals("safe", site.mapRating("safe"))
        assertEquals("safe", site.mapRating("general"))
        assertNull(site.mapRating(null))
    }

    @Test
    fun parsesTimestamps() {
        assertEquals(1717245296000L, site.parseCreatedAt("2024-06-01 12:34:56"))
        assertEquals(1717245296000L, site.parseCreatedAt("1717245296"))
        assertEquals(1717245296000L, site.parseCreatedAt("2024-06-01T12:34:56Z"))
        assertNull(site.parseCreatedAt(null))
        assertNull(site.parseCreatedAt("not a date"))
    }

    // ---------------- v2.0：排序依据 / 收藏流明确不支持 / 画师统计 ----------------

    @Test
    fun hotTopNewSortingFollowOfficialCheatsheet() {
        // rule34.xxx 官方 Help→Cheat Sheet：可排序字段 id/score/user/height/width/parent/source/updated（无 created）
        furry(false) {
            assertEquals("sort:score:desc", site.buildFeedTags(FeedMode.HOT, null, nsfw = true))
            assertEquals("sort:score:desc", site.buildFeedTags(FeedMode.TOP, null, nsfw = true))
            assertEquals("sort:id:desc", site.buildFeedTags(FeedMode.NEW, null, nsfw = true))
            assertEquals("wolf sort:score:desc", site.buildSearchTags("wolf", SearchOrder.POPULAR, nsfw = true))
            assertEquals("wolf sort:id:desc", site.buildSearchTags("wolf", SearchOrder.NEW, nsfw = true))
        }
    }

    @Test
    fun favoritesFeedExplicitlyUnsupported() = runBlocking {
        val feed = site.feed(FeedMode.FAVORITES, Period.ALL, null, 1, 20, SiteAuth(username = "1", apiKey = "k"), true)
        assertTrue(feed.items.isEmpty())
        assertNotNull(feed.error)
        assertTrue(feed.error!!.contains("暂不支持"))
        assertTrue(feed.error!!.contains("收藏"))
        // 未实现收藏流 → 不声明 FAVORITES 能力（Native「站点收藏」不会把它列成可浏览站点）
        assertFalse(site.caps.contains(com.furhub.site.Capability.FAVORITES))
    }

    @Test
    fun findsExactTagCount() {
        val tags = listOf(
            com.furhub.core.TagSuggestion("wolf", 318943),
            com.furhub.core.TagSuggestion("wolf_girl", 48104),
            com.furhub.core.TagSuggestion("Wolf", 1),
        )
        assertEquals(318943, site.findTagCount(tags, "wolf"))
        assertEquals(48104, site.findTagCount(tags, "wolf_girl"))
        assertEquals(318943, site.findTagCount(tags, " WOLF "))
        assertNull(site.findTagCount(tags, "wol"))
        assertNull(site.findTagCount(tags, ""))
    }
}
