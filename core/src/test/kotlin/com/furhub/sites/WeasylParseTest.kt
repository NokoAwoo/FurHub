// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.ApiException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Weasyl 适配器解析器单测。fixtures 为 2026-12 真实站点响应
 * （HTML 用浏览器 TLS 指纹客户端抓取；API JSON 带测试账号 API Key 抓取，
 *  见 docs/site-research/weasyl.md 的「fixtures 来源」）。
 */
class WeasylParseTest {
    private fun html(name: String): String {
        val res = javaClass.classLoader.getResource("weasyl/$name")
            ?: error("fixture not found: weasyl/$name")
        return res.readText()
    }

    private fun doc(name: String): Document = Jsoup.parse(html(name), "https://www.weasyl.com/")

    private fun json(name: String): JsonObject =
        Json.parseToJsonElement(html(name)).jsonObject

    private fun obj(name: String): JsonObject = json(name)

    // ---------------------------------------------------------------- 列表（HTML 网格）

    @Test
    fun `search grid parses items with author thumbnail and url`() {
        val d = doc("weasyl_search_dragon.html")
        val items = WxParse.parseGrid(d, "weasyl")
        assertEquals(63, items.size)
        val first = items.first()
        assertEquals("2636480", first.id)
        assertEquals("Ashur Harasu", first.title)
        assertEquals("SuccubusBnny", first.author?.name)
        assertEquals("succubusbnny", first.author?.id)
        assertEquals("https://www.weasyl.com/submission/2636480/ashur-harasu", first.url)
        assertTrue("thumbnail 应走 img 代理: ${first.thumbnail}", first.thumbnail!!.startsWith("/img?s=weasyl"))
        assertEquals(167, first.width)
        assertEquals(250, first.height)
    }

    @Test
    fun `latest artwork page parses 66 items and next cursor`() {
        val d = doc("weasyl_latest_artwork.html")
        val items = WxParse.parseGrid(d, "weasyl")
        assertEquals(66, items.size)
        val next = WxParse.nextPageUrl(d, "https://www.weasyl.com/search?find=submit")
        assertNotNull("应有下一页链接", next)
        assertTrue("next=$next", next!!.contains("nextid=") && next.contains("/search"))
    }

    @Test
    fun `search page 2 keeps next cursor`() {
        val d = doc("weasyl_search_page2.html")
        val next = WxParse.nextPageUrl(d, "https://www.weasyl.com/search?q=dragon&find=submit")
        assertNotNull(next)
        assertTrue("next=$next", next!!.contains("nextid="))
    }

    @Test
    fun `popular page parses 49 items`() {
        val items = WxParse.parseGrid(doc("weasyl_popular.html"), "weasyl")
        assertEquals(49, items.size)
        assertTrue(items.first().title != null)
    }

    @Test
    fun `gallery page parses 60 items with next cursor and rating badges`() {
        val d = doc("weasyl_gallery.html")
        val items = WxParse.parseGrid(d, "weasyl")
        assertEquals(60, items.size)
        val first = items.first()
        assertEquals("2617154", first.id)
        assertEquals("Friday Night Shine", first.title)
        // 画廊缩略图有 byline 缺失但链接里带作者 /~fiz
        assertEquals("fiz", first.author?.id)
        assertEquals("questionable", first.rating) // span.rating mature
        val next = WxParse.nextPageUrl(d, "https://www.weasyl.com/submissions/fiz")
        assertTrue("next=$next", next!!.contains("nextid=2302891"))
    }

    @Test
    fun `favorites page parses grid without pagination`() {
        val d = doc("weasyl_favorites.html")
        val items = WxParse.parseGrid(d, "weasyl")
        assertEquals(22, items.size)
        assertNull(WxParse.nextPageUrl(d, "https://www.weasyl.com/favorites/fiz"))
    }

    // ---------------------------------------------------------------- 详情（HTML）

    @Test
    fun `submission page parses stats description tags images`() {
        val d = doc("weasyl_submission_comments.html")
        val p = WxParse.parseSubmissionPage(d) ?: error("parseSubmissionPage returned null")
        assertEquals("2055942", p.item.id)
        assertEquals("Fiz's \"fun\" plans", p.item.title)
        assertEquals("Ghostfox", p.item.author?.name)
        assertEquals("ghostfox", p.item.author?.id)
        assertEquals("safe", p.item.rating)
        assertTrue("views: ${p.item.viewCount}", (p.item.viewCount ?: 0) > 0)
        assertEquals(2, p.item.commentCount)
        assertTrue("favs: ${p.item.favCount}", (p.item.favCount ?: 0) > 0)
        assertTrue("tags: ${p.item.tags}", p.item.tags.isNotEmpty())
        assertTrue("description: ${p.descriptionText}", p.descriptionText!!.contains("sand"))
        assertEquals(1, p.images.size)
        // cdn.weasyl.com 会 403 浏览器 UA（WAF）→ 原图也必须走 /img 代理，由代理补 App UA/Referer
        assertTrue("full 应走 img 代理: ${p.images.first().full}", p.images.first().full.startsWith("/img?s=weasyl"))
        assertTrue("full 应指向原图 CDN: ${p.images.first().full}", p.images.first().full.contains("cdn.weasyl.com"))
        assertTrue("thumbnail 应走 img 代理: ${p.images.first().thumbnail}", p.images.first().thumbnail!!.startsWith("/img?s=weasyl"))
        assertTrue("author avatar: ${p.item.author?.avatar}", p.item.author!!.avatar!!.startsWith("/img?s=weasyl"))
        assertTrue(p.hasFavoriteForm)
        assertEquals(false, p.faved)
        assertEquals("image", p.item.kind)
    }

    @Test
    fun `submission comments are nested with parent and depth`() {
        val p = WxParse.parseSubmissionPage(doc("weasyl_submission_comments.html"))!!
        assertEquals(2, p.comments.size)
        val top = p.comments[0]
        val reply = p.comments[1]
        assertEquals("3066773", top.id)
        assertEquals("Fiz", top.author?.name)
        assertEquals(0, top.depth)
        assertNull(top.parentId)
        assertTrue(top.text.contains("Oh this is really really cute"))
        assertTrue("avatar: ${top.author?.avatar}", top.author!!.avatar!!.startsWith("/img?s=weasyl"))
        assertEquals("3066776", reply.id)
        assertEquals("Ghostfox", reply.author?.name)
        assertEquals(1, reply.depth)
        assertEquals("3066773", reply.parentId)
        assertTrue(reply.text.contains("buried in the sand"))
        assertNotNull(top.createdAt)
    }

    @Test
    fun `literary submission is a story with pdf source`() {
        val d = doc("weasyl_literary.html")
        val p = WxParse.parseSubmissionPage(d) ?: error("parseSubmissionPage returned null")
        assertEquals("2636461", p.item.id)
        assertEquals("Small Time", p.item.title)
        assertEquals("story", p.item.kind)
        assertEquals("foxgamer01", p.item.author?.id)
        assertEquals(1, p.item.favCount)
        assertEquals(15, p.item.viewCount)
        assertEquals("safe", p.item.rating)
        assertNull("PDF 类文学投稿没有 inline 正文", p.literaryText)
        assertTrue("description: ${p.descriptionText}", p.descriptionText!!.contains("Commissioned"))
        assertTrue(
            "sources 应含 PDF 下载: ${p.sources}",
            p.sources.any { it.contains(".pdf") },
        )
    }

    @Test
    fun `profile page parses userid bio stats and follow forms`() {
        val p = WxParse.parseProfilePage(doc("weasyl_profile.html")) ?: error("parseProfilePage returned null")
        assertEquals("fiz", p.loginName)
        assertEquals("Fiz", p.displayName)
        assertEquals("1014", p.userId)
        assertNotNull(p.avatarUrl)
        assertTrue("avatar: ${p.avatarUrl}", p.avatarUrl!!.contains("cdn.weasyl.com"))
        assertTrue("bio: ${p.bio}", p.bio.contains("crutch"))
        assertEquals("866", p.stats["Followers"])
        assertEquals("1011", p.stats["Submissions"])
        assertEquals("36", p.stats["Following"])
        assertTrue("joined: ${p.stats}", p.stats.containsKey("加入"))
        assertEquals(false, p.isFollowing)
        assertEquals(false, p.isBlocked)
        assertTrue(p.links.any { it.title.contains("picarto", ignoreCase = true) })
    }

    @Test
    fun `profile followed and ignored fixtures expose state from form actions`() {
        val followed = WxParse.parseProfilePage(doc("weasyl_profile_followed.html"))!!
        assertEquals(true, followed.isFollowing)
        val ignored = WxParse.parseProfilePage(doc("weasyl_profile_ignored.html"))!!
        assertEquals(true, ignored.isBlocked)
    }

    // ---------------------------------------------------------------- 官方 API JSON

    @Test
    fun `api submission parses stats media and author avatar`() {
        val sub = WxParse.parseApiSubmission(obj("weasyl_api_submission.json"), "2031", "weasyl")!!
        val item = sub.item
        assertEquals("2031", item.id)
        assertEquals("A Wesley!", item.title)
        assertEquals("Fiz", item.author?.name)
        assertEquals("fiz", item.author?.id)
        assertEquals("safe", item.rating)
        assertEquals(13, item.favCount)
        assertEquals(6, item.commentCount)
        assertEquals(1560, item.viewCount)
        assertEquals("image", item.kind)
        assertNotNull(item.createdAt)
        assertTrue(item.tags.contains("weasyl"))
        assertEquals(1, sub.images.size)
        // 详情 API 的原图同样必须走 /img 代理（CDN 对浏览器 UA 返回 Cloudflare 403）
        assertTrue("full 应走 img 代理: ${sub.images.first().full}", sub.images.first().full.startsWith("/img?s=weasyl"))
        assertTrue("full 应指向原图 CDN: ${sub.images.first().full}", sub.images.first().full.contains("cdn.weasyl.com"))
        assertTrue("thumbnail 应走 img 代理: ${sub.images.first().thumbnail}", sub.images.first().thumbnail!!.startsWith("/img?s=weasyl"))
        assertTrue("sample 应走 img 代理: ${sub.images.first().sample}", sub.images.first().sample!!.startsWith("/img?s=weasyl"))
        assertTrue("author avatar: ${item.author?.avatar}", item.author!!.avatar!!.startsWith("/img?s=weasyl"))
        assertTrue(sub.descriptionHtml!!.contains("flex"))
    }

    @Test
    fun `api literary submission is classified as story`() {
        val sub = WxParse.parseApiSubmission(obj("weasyl_api_literary.json"), "2636461", "weasyl")!!
        assertEquals("Small Time", sub.item.title)
        assertEquals("story", sub.item.kind)
        assertEquals(1, sub.item.favCount)
        assertEquals(15, sub.item.viewCount)
        assertTrue(sub.item.tags.contains("fox"))
    }

    @Test
    fun `api frontpage list parses submissions`() {
        val items = WxParse.parseApiSubmissions(
            Json.parseToJsonElement(html("weasyl_api_frontpage.json")),
            "weasyl",
        )
        assertEquals(3, items.size)
        val first = items.first()
        assertEquals("2636502", first.id)
        assertEquals("Slicer", first.title)
        assertEquals("Cat of Many Faces", first.author?.name)
        assertEquals("catofmanyfaces", first.author?.id)
        assertEquals("safe", first.rating)
        assertTrue(first.tags.contains("sword"))
        assertTrue(first.thumbnail!!.startsWith("/img?s=weasyl"))
        assertNotNull(first.createdAt)
        assertEquals("https://www.weasyl.com/submission/2636502/slicer", first.url)
    }

    @Test
    fun `api user parses bio stats relationship and links`() {
        val u = WxParse.parseApiUser(obj("weasyl_api_user.json"), "fiz")
        assertEquals("fiz", u.loginName)
        assertEquals("Fiz", u.displayName)
        assertNotNull(u.avatarUrl)
        assertTrue("bio: ${u.bio}", u.bio.contains("crutch"))
        assertEquals("866", u.stats["关注者"])
        assertEquals("36", u.stats["关注中"])
        assertEquals("1011", u.stats["作品数"])
        assertEquals(true, u.stats.containsKey("加入"))
        assertEquals(false, u.isFollowing)
        assertEquals(false, u.isBlocked)
        assertEquals(false, u.isSelf)
        // user_links 里只有 URL 形态的才成为 NamedLink（picarto 是 URL）
        assertTrue("links: ${u.links}", u.links.any { it.url.startsWith("http") })
    }

    @Test
    fun `gallery api cursor and submissions parse from object shape`() {
        // 手写 fixture（Weasyl 官方文档 response 形状 + 真实 submission 对象），验证 {submissions,nextid} 解析
        val raw = """
            {"backid": null, "nextid": 2609488,
             "submissions": [{"submitid": 2617154, "title": "Friday Night Shine", "rating": "mature",
               "posted_at": "2026-09-18T13:25:07Z", "subtype": "visual", "type": "submission",
               "owner": "Fiz", "owner_login": "fiz",
               "media": {"thumbnail-generated-webp": [{"url": "https://cdn.weasyl.com/static/media/x.webp"}]},
               "link": "https://www.weasyl.com/submission/2617154/friday-night-shine"}]}
        """.trimIndent()
        val j = Json.parseToJsonElement(raw).jsonObject
        assertEquals("2609488", WxParse.nextId(j))
        val items = WxParse.parseApiSubmissions(j, "weasyl")
        assertEquals(1, items.size)
        assertEquals("2617154", items.first().id)
        assertEquals("questionable", items.first().rating)
        assertTrue(items.first().thumbnail!!.startsWith("/img?s=weasyl"))
    }

    @Test
    fun `messages api nexttime cursor parses`() {
        val raw = """{"submissions": [], "backtime": null, "nexttime": 1796960000}"""
        val j = Json.parseToJsonElement(raw).jsonObject
        assertEquals("1796960000", WxParse.nextTime(j))
        assertTrue(WxParse.parseApiSubmissions(j, "weasyl").isEmpty())
        assertNull(WxParse.nextId(Json.parseToJsonElement("""{"nextid": null}""").jsonObject))
    }

    @Test
    fun `api multi page media all go through img proxy`() {
        // 多图（多页）投稿：media.submission 每一页都是要展示的原图 → 全部必须走 /img 代理
        val raw = """
            {"submitid": 2617154, "title": "多页作品", "rating": "general", "subtype": "visual",
             "media": {
               "thumbnail-generated-webp": [{"url": "https://cdn.weasyl.com/static/media/t.webp"}],
               "cover": [{"url": "https://cdn.weasyl.com/static/media/c.webp"}],
               "submission": [{"url": "https://cdn.weasyl.com/static/media/p1.webp"},
                              {"url": "https://cdn.weasyl.com/static/media/p2.webp"}]}}
        """.trimIndent()
        val sub = WxParse.parseApiSubmission(Json.parseToJsonElement(raw).jsonObject, "2617154", "weasyl")!!
        assertEquals(2, sub.images.size)
        for (ref in sub.images) {
            assertTrue("多图 full 应走 img 代理: ${ref.full}", ref.full.startsWith("/img?s=weasyl"))
            assertTrue("多图 thumbnail 应走 img 代理: ${ref.thumbnail}", ref.thumbnail!!.startsWith("/img?s=weasyl"))
            assertTrue("多图 sample 应走 img 代理: ${ref.sample}", ref.sample!!.startsWith("/img?s=weasyl"))
        }
        assertTrue(sub.images[0].full.contains("p1.webp"))
        assertTrue(sub.images[1].full.contains("p2.webp"))
        assertTrue(sub.item.thumbnail!!.startsWith("/img?s=weasyl"))
        assertTrue(sub.item.preview!!.startsWith("/img?s=weasyl"))
    }

    @Test
    fun `multimedia video proxies direct media and keeps embed as external source`() {
        val raw = """
            {"submitid": 4242, "title": "动画短片", "rating": "general", "subtype": "multimedia",
             "embedlink": "https://www.youtube.com/embed/abcdef",
             "media": {"thumbnail-generated": [{"url": "https://cdn.weasyl.com/static/media/t.png"}],
                       "submission": [{"url": "https://cdn.weasyl.com/static/media/clip.mp4"}]}}
        """.trimIndent()
        val sub = WxParse.parseApiSubmission(Json.parseToJsonElement(raw).jsonObject, "4242", "weasyl")!!
        assertEquals("video", sub.item.kind)
        // 外部 embed 链接是「原站打开」用，保持裸 URL（播放器/浏览器自己处理）
        assertTrue("embed 应保留裸 URL: ${sub.sources}", sub.sources.contains("https://www.youtube.com/embed/abcdef"))
        assertTrue("直链视频也应保留在 sources: ${sub.sources}", sub.sources.any { it.endsWith("clip.mp4") })
        // 直链 mp4 放进 images 供播放器取流 → 必须走 /img 代理（Range 由代理支持，且补 App UA）
        assertEquals(1, sub.images.size)
        val ref = sub.images.first()
        assertTrue("视频 full 应走 img 代理: ${ref.full}", ref.full.startsWith("/img?s=weasyl"))
        assertTrue("视频 full 应指向 mp4: ${ref.full}", ref.full.contains("clip.mp4"))
        assertTrue("视频 thumbnail 应走 img 代理: ${ref.thumbnail}", ref.thumbnail!!.startsWith("/img?s=weasyl"))
    }

    @Test
    fun `video without direct media keeps embed only`() {
        val raw = """
            {"submitid": 4243, "title": "只有 embed", "rating": "general", "subtype": "multimedia",
             "embedlink": "https://www.youtube.com/embed/xyz",
             "media": {"thumbnail-generated": [{"url": "https://cdn.weasyl.com/static/media/t2.png"}]}}
        """.trimIndent()
        val sub = WxParse.parseApiSubmission(Json.parseToJsonElement(raw).jsonObject, "4243", "weasyl")!!
        assertEquals("video", sub.item.kind)
        assertTrue(sub.images.isEmpty())
        assertTrue(sub.sources.contains("https://www.youtube.com/embed/xyz"))
        assertTrue(sub.item.thumbnail!!.startsWith("/img?s=weasyl"))
    }

    // ---------------------------------------------------------------- 映射 / 工具

    @Test
    fun `rating mapping covers weasyl scale`() {
        assertEquals("safe", WxParse.rating("general"))
        assertEquals("questionable", WxParse.rating("moderate"))
        assertEquals("questionable", WxParse.rating("mature"))
        assertEquals("explicit", WxParse.rating("explicit"))
        assertNull(WxParse.rating(null))
    }

    @Test
    fun `kind mapping from subtype and embed`() {
        fun o(vararg p: Pair<String, String>): JsonObject = JsonObject(
            p.associate { (k, v) -> k to kotlinx.serialization.json.JsonPrimitive(v) },
        )
        assertEquals("image", WxParse.kind(o("subtype" to "visual")))
        assertEquals("story", WxParse.kind(o("subtype" to "literary")))
        assertEquals("video", WxParse.kind(o("subtype" to "multimedia", "embedlink" to "https://x.test/v")))
        assertEquals("video", WxParse.kind(o("subtype" to "visual", "file_name" to "clip.mp4")))
        assertEquals("image", WxParse.kind(o()))
    }

    @Test
    fun `submission id and login name parsing`() {
        assertEquals("2636502", WxParse.submitId("2636502"))
        assertEquals("2636502", WxParse.submitId("https://www.weasyl.com/submission/2636502/slicer"))
        assertEquals("2636502", WxParse.submitId("/~catofmanyfaces/submissions/2636502/slicer"))
        assertNull(WxParse.submitId("fiz"))
        assertEquals("fiz", WxParse.loginName("fiz"))
        assertEquals("fiz", WxParse.loginName("~fiz"))
        assertEquals("fiz", WxParse.loginName("https://www.weasyl.com/~fiz/submissions/2617154"))
        assertNull(WxParse.loginName("202020"))
        assertNull(WxParse.loginName("bad name!"))
    }

    @Test
    fun `url builders`() {
        val base = "https://www.weasyl.com"
        assertEquals(
            "https://www.weasyl.com/search?q=dragon+rider&find=submit&cat=2000&nextid=123",
            WxParse.searchUrl(base, "dragon rider", 2000, "123"),
        )
        assertEquals("https://www.weasyl.com/search?find=submit", WxParse.searchUrl(base, "", null, null))
        assertEquals("https://www.weasyl.com/~fiz", WxParse.profileUrl(base, "fiz"))
        assertEquals("https://www.weasyl.com/submissions/fiz", WxParse.galleryUrl(base, "fiz"))
        assertEquals("https://www.weasyl.com/favorites/fiz", WxParse.favoritesUrl(base, "fiz"))
        assertEquals("https://www.weasyl.com/submission/2031", WxParse.submissionUrl(base, "2031"))
    }

    @Test
    fun `html to text keeps paragraphs`() {
        val t = WxParse.htmlToText("<p>第一段</p><p>第二段<br>换行</p>")
        assertTrue(t.contains("第一段"))
        assertTrue(t.contains("换行"))
        assertTrue("段落之间应保留空行: $t", t.contains("第一段\n\n第二段"))
    }

    @Test
    fun `blocked page detection`() {
        assertTrue(
            WxParse.isBlocked(
                "If you're a legitimate user of the Weasyl API and you see this block message, " +
                    "please contact support. You've been caught up in a block targeting abusive traffic.",
            ),
        )
        assertTrue(WxParse.isBlocked("<html><head><title>Just a moment...</title></head></html>"))
        assertFalse(WxParse.isBlocked(html("weasyl_search_dragon.html")))
    }

    // ---------------------------------------------------------------- Site / 注册

    @Test
    fun `site info declares weasyl caps and login modes`() {
        val site = WeasylSite()
        val info = site.info()
        assertEquals("weasyl", info.id)
        assertEquals("Weasyl", info.name)
        assertTrue(info.color.startsWith("#"))
        assertTrue(info.caps.contains("SEARCH"))
        assertTrue(info.caps.contains("NEW"))
        assertTrue(info.caps.contains("HOT"))
        assertTrue(info.caps.contains("ARTIST"))
        assertTrue(info.caps.contains("NOVEL"))
        assertTrue(info.caps.contains("FOLLOWING"))
        assertTrue(info.caps.contains("FAVORITES"))
        assertTrue(info.caps.contains("APIKEY"))
        assertTrue(info.caps.contains("LOGIN_COOKIE"))
        assertTrue(site.loginModes.contains("apikey"))
        assertTrue(site.loginModes.contains("cookie"))
        assertEquals("https://www.weasyl.com/", site.imageReferer)
    }

    @Test
    fun `registry includes weasyl`() {
        assertTrue(Registry.sites().any { it.id == "weasyl" })
    }

    @Test
    fun `tag suggest is empty and empty auth fails validation`() = runBlocking {
        val site = WeasylSite()
        assertTrue(site.tagSuggest("drag").isEmpty())
        // 空凭据不会发网络请求：直接 false
        assertEquals(false, site.validate(com.furhub.core.SiteAuth()))
    }
}
