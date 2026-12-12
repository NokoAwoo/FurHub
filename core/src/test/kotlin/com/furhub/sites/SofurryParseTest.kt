// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SoFurry 内部 JSON 接口解析器单测：fixtures 为 2026-12 真实响应（见 docs/site-research/sofurry.md）。 */
class SofurryParseTest {
    private fun json(name: String): JsonObject {
        val res = javaClass.classLoader.getResource("sofurry/$name")
            ?: error("fixture not found: sofurry/$name")
        return Json.parseToJsonElement(res.readText()).jsonObject
    }

    private fun submission(name: String): JsonObject =
        (json(name)["submission"] as JsonObject)

    // ---------------------------------------------------------------- 列表

    @Test
    fun `browse list parses items and pagination`() {
        val (meta, items) = SfParse.parseListItemsWithMeta(json("sofurry_browse.json"))
        assertEquals(3, items.size)
        assertTrue(meta.hasMore)
        assertEquals(10000, meta.total)
        val first = items.first()
        assertEquals("e3QaVkQn", first.id)
        assertEquals("My belly purrs now", first.title)
        assertEquals("Ido Hav Juan", first.author?.name)
        assertEquals("idohavjuan", first.author?.id)
        assertEquals("safe", first.rating)
        assertEquals("image", first.kind)
        assertTrue(first.thumbnail!!.startsWith("/img?s=sofurry"))
        assertTrue(first.tags.contains("heifer"))
        assertNotNull(first.createdAt)
        assertTrue(first.createdAt!! > 1_700_000_000_000L)
        assertTrue(first.excerpt!!.contains("Maybe it always has"))
        assertEquals("https://sofurry.com/s/e3QaVkQn", first.url)
    }

    @Test
    fun `search list parses`() {
        val (_, items) = SfParse.parseListItemsWithMeta(json("sofurry_search.json"))
        assertTrue(items.isNotEmpty())
        assertTrue(items.first().title!!.contains("Dragon", ignoreCase = true))
    }

    @Test
    fun `novel feed items are stories`() {
        val (_, items) = SfParse.parseListItemsWithMeta(json("sofurry_novel_feed.json"))
        assertTrue(items.isNotEmpty())
        assertTrue(items.all { it.kind == "story" })
    }

    @Test
    fun `top views list parses large counts`() {
        val (_, items) = SfParse.parseListItemsWithMeta(json("sofurry_top_views.json"))
        assertTrue(items.isNotEmpty())
        assertTrue((items.first().viewCount ?: 0) > 1_000_000)
    }

    @Test
    fun `empty data list parses`() {
        val empty = Json.parseToJsonElement("""{"data":[],"meta":{"currentPage":1,"lastPage":1,"total":0}}""").jsonObject
        val (meta, items) = SfParse.parseListItemsWithMeta(empty)
        assertTrue(items.isEmpty())
        assertFalse(meta.hasMore)
        assertEquals(0, meta.total)
    }

    // ---------------------------------------------------------------- 详情

    @Test
    fun `story submission exposes text content file`() {
        val ps = SfParse.parseSubmission(submission("sofurry_submission_story.json"))
        assertTrue(ps.isStory)
        assertEquals("story", ps.item.kind)
        assertEquals("Fateful Adventures Chapter 12: Cutting Ties", ps.item.title)
        assertEquals("WriterFluff", ps.item.author?.name)
        assertEquals("WriterFluff", ps.item.author?.id)
        assertTrue(ps.item.tags.contains("fox"))
        assertNotNull(ps.descriptionText)
        assertEquals(1, ps.textFiles.size)
        assertEquals("txt", ps.textFiles.first().extension)
        assertEquals("Chapter 12: Cutting Ties", ps.textFiles.first().title)
        assertTrue("预签名 URL: ${ps.textFiles.first().displayUrl}", ps.textFiles.first().displayUrl!!.startsWith("https://s3.sofurryfiles.com/"))
        assertTrue(ps.images.isEmpty())
        assertNotNull(ps.cover)
    }

    @Test
    fun `novel is built from injected text files`() {
        val ps = SfParse.parseSubmission(submission("sofurry_submission_story.json"))
        val text = "Ash'ton walked into the void.\n\nThe end."
        val novel = SfParse.novelOf("nAMW4jNn", ps, mapOf(ps.textFiles.first().id to text))
        assertEquals(text, novel.content)
        assertEquals("Fateful Adventures Chapter 12: Cutting Ties", novel.title)
        assertEquals(1, novel.chapters.size)
        assertEquals("Chapter 12: Cutting Ties", novel.chapters.first().title)
        assertTrue(novel.cover!!.startsWith("/img?s=sofurry"))
        assertEquals("nAMW4jNn", novel.id)
    }

    @Test
    fun `artwork submission parses pages dimensions`() {
        val ps = SfParse.parseSubmission(submission("sofurry_submission_art.json"))
        assertFalse(ps.isStory)
        assertEquals("image", ps.item.kind)
        assertEquals("My belly purrs now", ps.item.title)
        assertEquals(1, ps.images.size)
        val img = ps.images.first()
        assertTrue(img.full.startsWith("https://cdn.sofurryfiles.com/"))
        assertEquals(4000, img.width)
        assertEquals(1542, img.height)
        assertNotNull(ps.descriptionText)
    }

    // ---------------------------------------------------------------- 画师页

    @Test
    fun `profile parses bio stats links`() {
        val user = (json("sofurry_profile.json")["user"] as JsonObject)
        val p = SfParse.parseProfile(user, "idohavjuan")
        assertEquals("idohavjuan", p.handle)
        assertEquals("Ido Hav Juan", p.displayName)
        assertTrue(p.avatarUrl!!.startsWith("https://cdn.sofurryfiles.com/"))
        assertEquals("I draw a lot of butts!", p.bio) // about 为空时用 headline
        assertEquals("3", p.stats["关注者"])
        assertEquals("64", p.stats["作品数"])
        assertTrue(p.stats.containsKey("加入"))
        assertTrue(p.links.any { it.url.contains("bsky.app") })
        assertEquals(false, p.isFollowing)
    }

    // ---------------------------------------------------------------- 映射 / 工具

    @Test
    fun `rating scale maps 0 10 20`() {
        assertEquals("safe", SfParse.sfRating(0, false))
        assertEquals("questionable", SfParse.sfRating(10, true))
        assertEquals("explicit", SfParse.sfRating(20, true))
        assertEquals("explicit", SfParse.sfRating(30, true))
        assertEquals("questionable", SfParse.sfRating(null, true))
        assertNull(SfParse.sfRating(null, false))
    }

    @Test
    fun `kind classification`() {
        assertEquals("story", SfParse.kindOf("writing", "book"))
        assertEquals("story", SfParse.kindOf("story", "story"))
        assertEquals("music", SfParse.kindOf("music", "track"))
        assertEquals("video", SfParse.kindOf("video", "video"))
        assertEquals("image", SfParse.kindOf("artwork", "drawing"))
        assertTrue(SfParse.isStoryCategory(null, "short_story"))
        assertFalse(SfParse.isStoryCategory("artwork", "drawing"))
    }

    @Test
    fun `extensions classify`() {
        assertTrue(SfParse.isImageExt("PNG"))
        assertFalse(SfParse.isImageExt("txt"))
        assertTrue(SfParse.isTextExt("txt"))
        assertTrue(SfParse.isTextExt("docx"))
        assertFalse(SfParse.isTextExt("png"))
    }

    @Test
    fun `html about is converted to text`() {
        val t = SfParse.htmlToText("<p>Hello</p><p>World<br>again</p>")
        assertTrue(t.contains("Hello"))
        assertTrue(t.contains("World"))
        assertTrue(t.contains("again"))
    }

    @Test
    fun `empty search tags parse`() {
        assertTrue(SfParse.parseTags(json("sofurry_tags_empty.json")).isEmpty())
    }

    // ---------------------------------------------------------------- v1.2 新增：cookie / 点赞 / 视频

    @Test
    fun `bare session cookie value gets prefixed`() {
        assertEquals("_session=abc123", SfParse.normalizeCookie("abc123"))
        assertEquals("_session=abc123", SfParse.normalizeCookie("  abc123  "))
        assertEquals("_session=abc", SfParse.normalizeCookie("_session=abc"))
        assertEquals("a=1; _session=abc", SfParse.normalizeCookie("a=1; _session=abc"))
        // 裸 base64 值（含 URL 编码的 = 或 base64 padding）不能被误判成 name=value
        assertEquals("_session=eyJjc3JmVG9rZW4i%3D.sig", SfParse.normalizeCookie("eyJjc3JmVG9rZW4i%3D.sig"))
        assertNull(SfParse.normalizeCookie(""))
        assertNull(SfParse.normalizeCookie(null))
    }

    @Test
    fun `csrf token is extracted from session cookie json`() {
        val json = """{"csrfToken":"csrf-abc-123","frontpageRoll":{"id":"x"}}"""
        val b64 = java.util.Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
        val value = java.net.URLEncoder.encode(b64, "UTF-8") + ".fake-signature"
        val cookie = "_session=$value"
        assertEquals("csrf-abc-123", SfParse.csrfToken(cookie))
        // 裸值也应可用
        assertEquals("csrf-abc-123", SfParse.csrfToken(value))
        assertNull(SfParse.csrfToken("abc"))
    }

    @Test
    fun `like state is read from submission json`() {
        val sub = submission("sofurry_submission_story.json")
        val state = SfParse.likeState("nAMW4jNn", sub, loggedIn = true)
        assertEquals("sofurry", state.site)
        assertEquals("nAMW4jNn", state.id)
        assertEquals(false, state.faved) // isLiked:false
        assertEquals(0, state.likeCount) // likes:0
        assertEquals(true, state.canLike)
        val anon = SfParse.likeState("nAMW4jNn", sub, loggedIn = false)
        assertEquals(false, anon.canLike)
    }

    @Test
    fun `submission id is extracted from ids and urls`() {
        assertEquals("e3QaVkQn", SfParse.submissionId("e3QaVkQn"))
        assertEquals("e3QaVkQn", SfParse.submissionId("https://sofurry.com/s/e3QaVkQn"))
        assertEquals("e3QaVkQn", SfParse.submissionId("https://sofurry.com/s/e3QaVkQn?x=1"))
        assertEquals("e3QaVkQn", SfParse.submissionId(" /s/e3QaVkQn/ "))
        assertNull(SfParse.submissionId(""))
    }

    @Test
    fun `video content marks submission as video and exposes full file`() {
        assertTrue(SfParse.isVideoExt("mp4"))
        assertTrue(SfParse.isVideoExt("WEBM"))
        assertFalse(SfParse.isVideoExt("gif"))
        val videoJson = """{
          "id":"vid12345","title":"clip","description":"a clip","rating":0,"category":"artwork","type":"drawing",
          "publishedAt":"2026-12-08T20:00:55.000000Z","views":3,"likes":1,"tags":["animation"],
          "content":[{"id":"c1","position":0,"title":null,"extension":"mp4",
            "displayUrl":"https://cdn.sofurryfiles.com/submissions/contents/display/x.mp4",
            "meta":{"width":1920,"height":1080,"wordCount":null}}]
        }"""
        val sub = Json.parseToJsonElement(videoJson).jsonObject
        val ps = SfParse.parseSubmission(sub)
        assertEquals("video", ps.item.kind)
        assertEquals(1, ps.images.size)
        assertTrue(ps.images.first().full.endsWith(".mp4"))
        assertEquals(1920, ps.images.first().width)
    }

    // ---------------------------------------------------------------- v1.2.1：网页登录 cookie 兼容

    @Test
    fun `normalize cookie accepts native captured formats`() {
        // WebLoginActivity 可能给整段请求头 / 完整 Cookie 串 / 单条 cookie / 裸值
        assertEquals("_session=abc", SfParse.normalizeCookie("Cookie: _session=abc"))
        assertEquals("_session=abc", SfParse.normalizeCookie("cookie:_session=abc"))
        assertEquals("_session=a; other=b", SfParse.normalizeCookie(" _session=a ;  other=b "))
        assertEquals("other=b; _session=a", SfParse.normalizeCookie("other=b; _session=a"))
        // 单条非 _session cookie 原样保留（说明用户粘错也至少能保存/提示）
        assertEquals("foo=bar", SfParse.normalizeCookie("foo=bar"))
        // 裸值（含 URL 编码的 = 或 base64 payload）
        assertEquals("_session=eyJjc3Jm%3D.sig", SfParse.normalizeCookie("eyJjc3Jm%3D.sig"))
        assertEquals("_session=abc.def", SfParse.normalizeCookie("abc.def"))
    }

    // ---------------------------------------------------------------- v1.2.2：host/headers/cookie 诊断/SFW 探测

    @Test
    fun `full multi-cookie login string is kept intact`() {
        val full = "_session=eyJjc3JmIjoieCJ9.sig; sofurry_session=eyJpdiI6IjF4In0%3D.macsig; XSRF-TOKEN=eyJpdiI6IjJ5In0%3D.mac"
        val n = SfParse.normalizeCookie(full)
        assertEquals(full, n) // 整串原样（含 _session，不能变成 _session=_session=...）
        assertTrue(SfParse.looksLikeSofurryCookie(n))
        val diag = SfParse.cookieDiagnostics(n)
        assertTrue(diag, diag.contains("_session=有"))
        assertTrue(diag, diag.contains("sofurry_session=有"))
        assertTrue(diag, diag.contains("XSRF-TOKEN=有"))
    }

    @Test
    fun `sofur cookies are recognized`() {
        assertTrue(SfParse.looksLikeSofurryCookie("_session=abc"))
        assertTrue(SfParse.looksLikeSofurryCookie("sofurry_session=abc; other=1"))
        assertTrue(SfParse.looksLikeSofurryCookie("XSRF-TOKEN=abc"))
        assertTrue(SfParse.looksLikeSofurryCookie("cf_clearance=abc"))
        assertFalse(SfParse.looksLikeSofurryCookie("foo=bar"))
        assertFalse(SfParse.looksLikeSofurryCookie(""))
        assertFalse(SfParse.looksLikeSofurryCookie(null))
    }

    @Test
    fun `cookie diagnostics never leaks values`() {
        val cookie = "_session=SECRET_SESSION_VALUE; sofurry_session=SECRET_LARAVEL_VALUE"
        val diag = SfParse.cookieDiagnostics(cookie)
        assertTrue(diag, diag.contains("长度"))
        assertTrue(diag, diag.contains("_session=有"))
        assertTrue(diag, diag.contains("sofurry_session=有"))
        assertTrue(diag, diag.contains("XSRF-TOKEN=无"))
        assertFalse("诊断不能包含 cookie 值: $diag", diag.contains("SECRET"))
    }

    @Test
    fun `session payload exposes csrf and sfw mode`() {
        val json = """{"csrfToken":"tok-1","sfwMode":true,"frontpageRoll":{"id":"x"}}"""
        val b64 = java.util.Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
        val value = java.net.URLEncoder.encode(b64, "UTF-8") + ".fake-sig"
        val cookie = "_session=$value; sofurry_session=abc"
        assertEquals("tok-1", SfParse.csrfToken(cookie))
        assertEquals(true, SfParse.sfwModeFromCookie(cookie))
        assertNotNull(SfParse.sessionPayload(cookie))
        // 没有 sfwMode 字段时返回 null（不能瞎猜）
        val json2 = """{"csrfToken":"tok-2"}"""
        val b64b = java.util.Base64.getEncoder().encodeToString(json2.toByteArray(Charsets.UTF_8))
        assertNull(SfParse.sfwModeFromCookie("_session=" + java.net.URLEncoder.encode(b64b, "UTF-8") + ".sig"))
        assertNull(SfParse.sfwModeFromCookie("foo=bar"))
    }

    @Test
    fun `sfw likelihood heuristic from list sample`() {
        fun item(rating: String?) = com.furhub.core.Item(site = "sofurry", id = "x", rating = rating)
        val safe20 = (1..20).map { item("safe") }
        assertEquals(true, SfParse.sfwLikelyFromItems(safe20))
        assertEquals(false, SfParse.sfwLikelyFromItems(safe20 + item("explicit")))
        assertEquals(false, SfParse.sfwLikelyFromItems(listOf(item("questionable"))))
        assertNull(SfParse.sfwLikelyFromItems(safe20.take(5)))
        assertNull(SfParse.sfwLikelyFromItems(emptyList()))
    }

    @Test
    fun `api headers mimic browser`() {
        val h = SfParse.apiHeaders("https://sofurry.com")
        assertEquals("https://sofurry.com", h["Origin"])
        assertEquals("https://sofurry.com/", h["Referer"])
        assertEquals("XMLHttpRequest", h["X-Requested-With"])
        assertEquals("application/json, text/plain, */*", h["Accept"])
        assertTrue(h["Accept-Language"]!!.contains("en-US"))
    }

    // ---------------------------------------------------------------- 2026-12 真机修复：小说正文 HTML / 收藏流 / 热门依据

    private fun text(name: String): String {
        val res = javaClass.classLoader.getResource("sofurry/$name")
            ?: error("fixture not found: sofurry/$name")
        return res.readText()
    }

    @Test
    fun `chapter files containing html render as plain text`() {
        // SoFurry 发布器把富文本章节存成 .txt，但内容是 <p>/<a>/&nbsp; 的 HTML；
        // 老实现直接返回源码 → 阅读器显示 HTML 标签。现在必须转纯文本。
        val raw = text("sofurry_chapter_html_live2026.html")
        assertTrue("样例确实是 HTML", SfParse.looksLikeHtml(raw))
        val cleaned = SfParse.cleanContent(raw)
        assertTrue("正文应有内容: ${cleaned.length}", cleaned.length > 300)
        assertFalse("不能残留 HTML 标签", cleaned.contains("<p") || cleaned.contains("</p>") || cleaned.contains("<a href"))
        assertFalse("不能残留 HTML 实体", cleaned.contains("&nbsp;") || cleaned.contains("&amp;"))
        assertTrue("首段内容应保留", cleaned.contains("Skeld", ignoreCase = true))
        assertTrue("段落之间应有空行", cleaned.contains("\n\n"))
    }

    @Test
    fun `html detection and entity decoding`() {
        assertTrue(SfParse.looksLikeHtml("<p>&nbsp;hello</p>"))
        assertTrue(SfParse.looksLikeHtml("plain &amp; escaped"))
        assertFalse(SfParse.looksLikeHtml("plain text"))
        assertFalse(SfParse.looksLikeHtml(""))
        val t = SfParse.htmlToText("Hello<br />World &amp; <a href=\"x\">link</a>&nbsp;!")
        assertTrue(t.contains("Hello"))
        assertTrue(t.contains("World"))
        assertTrue(t.contains("link"))
        assertTrue(t.contains("&"))
        assertFalse(t.contains("&amp;"))
        assertFalse(t.contains("\u00a0"))
    }

    @Test
    fun `detail description is converted from html`() {
        val sub = (json("sofurry_submission_htmlchapters_live2026.json")["submission"] as JsonObject)
        val ps = SfParse.parseSubmission(sub)
        assertNotNull("HTML 简介应保留 descriptionHtml", ps.descriptionHtml)
        val descText = ps.descriptionText.orEmpty()
        assertTrue(descText.isNotBlank())
        assertFalse("简介不能含 HTML 标签", descText.contains("<br") || descText.contains("<p"))
    }

    @Test
    fun `profile likes list parses as favorites feed`() {
        val json = json("sofurry_profile_likes_live2026.json")
        val (meta, items) = SfParse.parseProfileLikes(json)
        assertEquals(3, items.size)
        assertFalse(meta.hasMore) // 该用户公开赞过只有 3 条（per_page=8）
        val first = items.first()
        assertEquals("qmykgg61", first.id)
        assertEquals(34, first.favCount) // 真实 likes 计数
        assertEquals(414, first.viewCount)
        assertNotNull(first.createdAt)
        assertTrue(first.thumbnail!!.startsWith("/img?s=sofurry"))
        // 无 submissions 字段时安全返回空
        val empty = SfParse.parseProfileLikes(Json.parseToJsonElement("{}").jsonObject)
        assertTrue(empty.second.isEmpty())
        assertFalse(empty.first.hasMore)
    }

    @Test
    fun `logged in handle can be read from page nav`() {
        val loggedIn = """<html><body><nav><a href="/browse">BROWSE</a>
            <a href="/u/myhandle"><img src="a.jpg">Me</a></nav></body></html>"""
        assertEquals("myhandle", SfParse.loggedInHandle(loggedIn))
        val anon = """<html><body><nav><a href="/browse">BROWSE</a><a href="/login">Login</a></nav></body></html>"""
        assertNull(SfParse.loggedInHandle(anon))
    }

    @Test
    fun `handle candidate rejects placeholder text`() {
        assertEquals("idohavjuan", SfParse.handleCandidate("@idohavjuan"))
        assertEquals("some.name", SfParse.handleCandidate("/u/some.name/"))
        assertNull(SfParse.handleCandidate("网页验证"))
        assertNull(SfParse.handleCandidate("网页登录"))
        assertNull(SfParse.handleCandidate(""))
        assertNull(SfParse.handleCandidate("a"))
    }

    @Test
    fun `find handle in settings json`() {
        val o = Json.parseToJsonElement(
            """{"settings":{"theme":"dark"},"user":{"username":"Some","handle":"somehandle"}}""",
        ).jsonObject
        assertEquals("somehandle", SfParse.findHandle(o))
        assertNull(SfParse.findHandle(Json.parseToJsonElement("""{"ok":true}""").jsonObject))
    }

    @Test
    fun `likes count is real but low on old submissions`() {
        // 2026-12 实证：36M 浏览的 2015 老作品 likes=4；新版“赞”是较新功能，
        // 因此列表/详情 like 数偏低是站点现状，解析字段没错（likes → Item.favCount）。
        val sub = (json("sofurry_submission_story.json")["submission"] as JsonObject)
        val ps = SfParse.parseSubmission(sub)
        assertNotNull(ps.item.favCount)
        assertTrue("likes 字段已解析", (ps.item.favCount ?: -1) >= 0)
        // 数值低仍应原样保留（不能置 null 或估算）
        assertEquals(sub.int("likes"), ps.item.favCount)
    }
}
