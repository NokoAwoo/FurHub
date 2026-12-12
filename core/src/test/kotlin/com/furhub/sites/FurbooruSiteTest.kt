// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.site.Period
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Furbooru（Philomena）解析层测试：只用 fixtures，不依赖网络。 */
class FurbooruSiteTest {
    private val site = FurbooruSite()

    private fun fixture(name: String): String =
        this::class.java.getResourceAsStream("/fixtures/$name")
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("fixture 缺失: $name")

    @Test
    fun parsesImageList() {
        val feed = site.parseImageList(fixture("furbooru-search.json"), page = 1, perPage = 3, nsfw = true)
        assertEquals("furbooru", feed.site)
        assertEquals(3, feed.items.size)
        assertEquals(28438, feed.total)
        assertTrue(feed.hasMore)
        assertNull(feed.error)
        val first = feed.items[0]
        assertEquals("628083", first.id)
        assertEquals("https://furbooru.org/images/628083", first.url)
        assertEquals("safe", first.rating)
        assertNotNull(first.thumbnail)
        assertTrue(first.thumbnail!!.startsWith("/img?s=furbooru&u="))
        assertNotNull(first.preview)
        assertTrue(first.tags.isNotEmpty())
        assertFalse(first.tags.contains("safe")) // rating 标签不进 tags
        assertEquals("comifur", first.author?.name) // tags 里的 artist:comifur
        assertNotNull(first.createdAt)
        assertEquals(1, first.pageCount)
        assertEquals("image", first.kind)
        assertTrue(first.score != null)
        assertTrue(first.commentCount != null)
        assertTrue(first.favCount != null)
    }

    @Test
    fun nsfwFilterKeepsOnlySafe() {
        val feed = site.parseImageList(fixture("furbooru-search.json"), page = 1, perPage = 3, nsfw = false)
        assertTrue(feed.items.all { it.rating == "safe" })
    }

    @Test
    fun parsesDetailWithCommentsAndSources() {
        val detail = site.parseDetail(fixture("furbooru-detail.json"), fixture("furbooru-comments.json"))
        assertEquals("628044", detail.item.id)
        assertEquals(1, detail.images.size)
        assertTrue(detail.images[0].full.startsWith("/img?s=furbooru&u="))
        assertNotNull(detail.images[0].width)
        assertNotNull(detail.images[0].height)
        assertNotNull(detail.descriptionText)
        assertTrue(detail.descriptionText!!.contains("Foxy Haze"))
        assertNotNull(detail.descriptionHtml)
        assertTrue(detail.sources.any { it.contains("x.com") })
        assertEquals(10, detail.comments.size)
        val times = detail.comments.mapNotNull { it.createdAt }
        assertEquals(times.sorted(), times)
        assertTrue(detail.comments.all { it.text.isNotBlank() })
    }

    @Test
    fun parsesComments() {
        val comments = site.parseComments(fixture("furbooru-comments.json"))
        assertEquals(10, comments.size)
        assertNotNull(comments[0].author)
        assertFalse(comments[0].author!!.name.isBlank())
        assertNotNull(comments[0].createdAt)
    }

    @Test
    fun parsesTagSuggestions() {
        val tags = site.parseTagSuggest(fixture("furbooru-tags.json"))
        assertEquals(10, tags.size)
        assertEquals("wyvern", tags[0].name)
        assertEquals(602, tags[0].count)
        assertTrue(tags.all { it.name.isNotBlank() })
    }

    @Test
    fun parsesSingleTagObject() {
        val tag = site.parseTagObject(fixture("furbooru-tag-wolf.json"))!!
        assertEquals("wolf", tag["name"]?.toString()?.trim('"'))
        assertNotNull(tag["images"])
        assertNotNull(tag["description"])
    }

    @Test
    fun dropsHashLikeTitles() {
        assertNull(site.sanitizeTitle("bafkreigh3cz5litwhuzsfmjw3gyfbtl4min6poac6dfed6u7xiggqvsl7e"))
        assertNull(site.sanitizeTitle("QmYwAPJzv5CZsnA625s3Xf2nemtYgPpHdWEz79ojWnPbdG"))
        assertNull(site.sanitizeTitle("d41d8cd98f00b204e9800998ecf8427e"))
        assertNull(site.sanitizeTitle("   "))
        assertNull(site.sanitizeTitle("IMG_0458.jpeg"))
        assertNull(site.sanitizeTitle("HY-R5NmW4AAgLaF.jpg?name=orig"))
        assertNull(site.sanitizeTitle("HFpyColakAAQhGM.jpg?name=orig"))
        assertEquals("Foxy Haze", site.sanitizeTitle(" Foxy Haze "))
        assertEquals("Wolf at night", site.sanitizeTitle("Wolf at night"))
    }

    @Test
    fun actionStateUnsupported() = kotlinx.coroutines.runBlocking {
        // Furbooru 无登录体系，站内互动不可用（前端隐藏按钮）
        assertNull(site.actionState("628083", null))
    }

    @Test
    fun buildsQueries() {
        assertEquals("*", site.buildQuery(null, Period.ALL))
        val week = site.buildQuery(null, Period.WEEK)
        assertTrue(week.startsWith("created_at.gte:"))
        assertEquals("wolf", site.buildQuery("wolf", Period.MONTH))
        assertEquals("artist:comifur", site.buildQuery(" artist:comifur ", Period.DAY))
    }

    @Test
    fun normalizesNames() {
        assertEquals("comifur", site.normalizeArtist("artist:comifur"))
        assertEquals("fox-popvli", site.normalizeArtist("artist-colon-fox-popvli"))
        assertEquals("wolf", site.normalizeTag(" wolf "))
        assertEquals("my little pony", site.normalizeTag("my_little_pony"))
    }

    @Test
    fun mapsRatings() {
        assertEquals("questionable", site.ratingOf(listOf("suggestive", "female")))
        assertEquals("explicit", site.ratingOf(listOf("explicit")))
        assertEquals("safe", site.ratingOf(listOf("safe", "wolf")))
        assertNull(site.ratingOf(listOf("wolf")))
    }

    @Test
    fun handlesEmptySearch() {
        val feed = site.parseImageList("""{"total":0,"images":[],"interactions":[]}""", 1, 30, true)
        assertTrue(feed.items.isEmpty())
        assertFalse(feed.hasMore)
        assertEquals(0, feed.total)
        assertNull(feed.error)
    }

    @Test
    fun parseDetailMissingImageThrows() {
        var thrown = false
        try {
            site.parseDetail("""{"error":"Not found"}""", null)
        } catch (e: Exception) {
            thrown = true
        }
        assertTrue(thrown)
    }
}
