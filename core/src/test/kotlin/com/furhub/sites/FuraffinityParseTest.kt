// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.site.normRating
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FurAffinity 直连解析器单测：全部使用 core/src/test/resources/fa-html 下的真实页面快照
 * （2025-12 抓取，见 docs/site-research/furaffinity-direct.md），不依赖网络。
 */
class FuraffinityParseTest {
    private fun html(name: String): String {
        val res = javaClass.classLoader.getResource("fa-html/$name")
            ?: error("fixture not found: fa-html/$name")
        return res.readText()
    }

    private fun doc(name: String): Document = Jsoup.parse(html(name), "https://www.furaffinity.net/")

    // ---------------------------------------------------------------- 列表

    @Test
    fun `msg submissions first page parses 72 items`() {
        val d = doc("www.furaffinity.net_msg_submissions-firstpage.html")
        val items = FaParse.parseMessageFigures(d, "furaffinity")
        assertEquals(72, items.size)
        val first = items.first()
        assertEquals("60097041", first.id)
        assertEquals("On The Wings of Light", first.title)
        assertEquals("https://www.furaffinity.net/view/60097041/", first.url)
        assertEquals("leilryu", first.author?.id)
        assertEquals("safe", first.rating)
        assertTrue(first.thumbnail!!.startsWith("/img?s=furaffinity"))
        assertTrue("tag 应来自 data-tags: ${first.tags}", first.tags.contains("dragon"))
        assertTrue("createdAt 应从缩略图 URL 时间戳推出", (first.createdAt ?: 0L) > 1_600_000_000_000L)
        assertEquals("image", first.kind)
    }

    @Test
    fun `gallery page parses figures and detects next page`() {
        val d = doc("www.furaffinity.net_gallery_tiaamaito_.html")
        val items = FaParse.parseGalleryFigures(d, "furaffinity")
        assertEquals(72, items.size)
        assertEquals("60072465", items.first().id)
        assertTrue(FaParse.galleryHasNext(d))
    }

    @Test
    fun `favorites page parses figures`() {
        val d = doc("www.furaffinity.net_favorites_tiaamaito_.html")
        val items = FaParse.parseGalleryFigures(d, "furaffinity")
        assertEquals(72, items.size)
        assertEquals("59999998", items.first().id)
        assertEquals("CM | Moss", items.first().title)
        // fav 标记应被当作普通列表项解析
        assertTrue(items.first().thumbnail!!.startsWith("/img?s=furaffinity"))
    }

    @Test
    fun `scraps page parses figures`() {
        val d = doc("www.furaffinity.net_scraps_tiaamaito_.html")
        assertEquals(72, FaParse.parseGalleryFigures(d, "furaffinity").size)
    }

    // ---------------------------------------------------------------- 详情

    @Test
    fun `image submission parses title author image stats tags description`() {
        val d = doc("www.furaffinity.net_view_49338772-nocomment.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        assertEquals("The hookah", ps.title)
        assertEquals("annetpeas", ps.authorName)
        assertEquals("AnnetPeas", ps.authorDisplay)
        assertEquals("safe", ps.item.rating)
        assertFalse(ps.isStory)
        assertEquals("image", ps.item.kind)
        assertEquals(810, ps.item.viewCount)
        assertEquals(65, ps.item.favCount)
        assertEquals(0, ps.item.commentCount)
        assertTrue("keywords: ${ps.tags}", ps.tags.contains("lil-maj"))
        assertTrue(ps.descriptionText.orEmpty().contains("YCH for"))
        assertEquals(1, ps.images.size)
        val img = ps.images.first()
        assertEquals("https://d.furaffinity.net/art/annetpeas/1665402309/1665402309.annetpeas_the_hookah_fa.png", img.full)
        assertTrue("thumbnail 应走 img 代理: ${img.thumbnail}", img.thumbnail!!.startsWith("/img?s=furaffinity"))
        assertNotNull(img.width)
        assertNotNull(img.height)
        // 图片投稿的 Download 与 data-fullview-src 指向同一原图，因此不出现在 sources
        assertTrue(ps.sources.none { it.contains("bogus") })
        assertNull(ps.storyInlineHtml)
    }

    @Test
    fun `comments page parses comments`() {
        val d = doc("www.furaffinity.net_view_48519387-comments.html")
        val comments = FaParse.parseComments(d)
        assertTrue("应解析出评论: ${comments.size}", comments.isNotEmpty())
        val first = comments.first()
        assertEquals("166652793", first.id)
        assertEquals("Terriniss", first.author?.name)
        assertTrue(first.text.contains("BID HERE"))
        assertNotNull(first.createdAt)
    }

    @Test
    fun `story submission is detected and exposes docx download`() {
        val d = doc("www.furaffinity.net_view_65390484_story-text.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        assertTrue(ps.isStory)
        assertEquals("story", ps.item.kind)
        assertEquals("Prepared for the Fallout (gift)", ps.title)
        assertEquals("botsu1x", ps.authorName)
        assertNotNull("应识别下载文档 URL", ps.documentUrl)
        assertTrue(ps.documentUrl!!.endsWith(".docx"))
        assertNotNull(ps.previewImage)
        assertTrue(ps.previewImage!!.startsWith("https://t.furaffinity.net/"))
    }

    @Test
    fun `pdf story is detected as story`() {
        val d = doc("www.furaffinity.net_view_65394772_story-pdf.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        assertTrue(ps.isStory)
        assertEquals("story", ps.item.kind)
        assertTrue(ps.documentUrl!!.endsWith(".pdf"))
    }

    @Test
    fun `audio submission is detected as music`() {
        val d = doc("www.furaffinity.net_view_57658790_audio.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        assertEquals("music", ps.item.kind)
        assertEquals("Fading Light", ps.title)
        assertTrue("sources 应含 mp3: ${ps.sources}", ps.sources.any { it.endsWith(".mp3") })
    }

    @Test
    fun `blocked tag submission still parses core metadata`() {
        val d = doc("www.furaffinity.net_view_67157955-blocked-tag.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        assertEquals("BUSTIN OUT SOME LIL DUDES", ps.title)
        assertEquals("Tartii", ps.authorDisplay)
    }

    // ---------------------------------------------------------------- 用户页 / 登录态

    @Test
    fun `user page parses profile`() {
        val d = doc("www.furaffinity.net_user_terriniss.html")
        val u = FaParse.parseUserPage(d) ?: error("parseUserPage returned null")
        assertEquals("terriniss", u.username)
        assertEquals("Terriniss", u.displayName)
        assertTrue("avatar: ${u.avatar}", u.avatar!!.startsWith("https://a.furaffinity.net/"))
        assertTrue("bio 不应为空", u.bio.isNotBlank())
        assertEquals(true, u.isFollowing) // 页面上是 -Watch
        assertTrue("stats: ${u.stats}", u.stats.isNotEmpty())
    }

    @Test
    fun `logged in user is extracted from mobile nav`() {
        val d = doc("www.furaffinity.net_msg_submissions-firstpage.html")
        assertEquals("furrycount", FaParse.loggedInUser(d))
        assertEquals("1", d.body()?.attr("data-user-logged-in"))
    }

    // ---------------------------------------------------------------- 错误页

    @Test
    fun `system message page is detected`() {
        val d = doc("www.furaffinity.net_user_disabled-user-message.html")
        val msg = FaParse.systemMessage(d)
        assertNotNull(msg)
        assertTrue(msg!!.contains("Access has been disabled"))
    }

    @Test
    fun `system error page is detected`() {
        val d = doc("www.furaffinity.net_user_username-system-error.html")
        val msg = FaParse.systemMessage(d)
        assertNotNull(msg)
        assertTrue(msg!!.contains("cannot be found"))
    }

    @Test
    fun `challenge detection`() {
        assertTrue(FaParse.isChallenge("<html><head><title>Just a moment...</title></head></html>"))
        assertTrue(FaParse.isChallenge("<script>window._cf_chl_opt={}</script>"))
        assertFalse(FaParse.isChallenge(html("www.furaffinity.net_view_49338772-nocomment.html")))
    }

    // ---------------------------------------------------------------- 工具 / URL

    @Test
    fun `html to text keeps paragraphs`() {
        val text = FaParse.htmlToText("<p>第一段</p><p>第二段<br>换行</p>")
        assertTrue(text.contains("第一段"))
        assertTrue(text.contains("第二段"))
        assertTrue(text.contains("换行"))
    }

    @Test
    fun `search url contains fa search params`() {
        val url = FaParse.searchUrl(
            base = "https://www.furaffinity.net",
            q = "dragon rider",
            orderBy = "popularity",
            orderDirection = "desc",
            range = "7days",
            ratings = setOf("general", "mature", "adult"),
            types = setOf("story"),
            page = 2,
            perPage = 72,
        )
        assertTrue(url.startsWith("https://www.furaffinity.net/search/?q=dragon"))
        assertTrue(url.contains("order-by=popularity"))
        assertTrue(url.contains("order-direction=desc"))
        assertTrue(url.contains("range=7days"))
        assertTrue(url.contains("rating-general=1"))
        assertTrue(url.contains("rating-mature=1"))
        assertTrue(url.contains("rating-adult=1"))
        assertTrue(url.contains("type-story=1"))
        assertTrue(url.contains("mode=extended"))
        assertTrue(url.contains("page=2"))
        assertTrue(url.contains("perpage=72"))
    }

    @Test
    fun `gallery and submission urls`() {
        assertEquals(
            "https://www.furaffinity.net/gallery/tiaamaito/",
            FaParse.galleryUrl("https://www.furaffinity.net", "tiaamaito", 1),
        )
        assertEquals(
            "https://www.furaffinity.net/gallery/tiaamaito/3/",
            FaParse.galleryUrl("https://www.furaffinity.net", "tiaamaito", 3),
        )
        assertEquals(
            "https://www.furaffinity.net/view/49338772/",
            FaParse.submissionUrl("https://www.furaffinity.net", "49338772"),
        )
    }

    @Test
    fun `rating tokens map to contract values`() {
        assertEquals("safe", normRating("general"))
        assertEquals("questionable", normRating("mature"))
        assertEquals("explicit", normRating("adult"))
        val d = doc("www.furaffinity.net_msg_submissions-firstpage.html")
        val fig = d.selectFirst("figure")!!
        assertEquals("safe", FaParse.figureRating(fig))
    }

    // ---------------------------------------------------------------- v1.2 新增：互动 / 小说 / 画师

    @Test
    fun `fav button state and url are parsed`() {
        val d = doc("www.furaffinity.net_view_49338772-nocomment.html")
        val main = d.selectFirst("div#submission-main-content")!!
        val (url, faved) = FaParse.parseFavAction(main)
        assertNotNull("应解析出收藏按钮 URL", url)
        assertTrue("fav url: $url", url!!.startsWith("https://www.furaffinity.net/fav/49338772/"))
        assertEquals(false, faved) // fixture 是 +Fav = 未收藏
    }

    @Test
    fun `favorited state parses from -Fav text`() {
        val snippet = Jsoup.parse(
            """<div id="submission-main-content"><div id="submission-options">
                 <a class="button standard" href="/fav/123/?key=deadbeef">-Fav</a>
               </div></div>"""
        )
        val (url, faved) = FaParse.parseFavAction(snippet.selectFirst("div#submission-main-content")!!)
        assertEquals("https://www.furaffinity.net/fav/123/?key=deadbeef", url)
        assertEquals(true, faved)
    }

    @Test
    fun `user page exposes watch url following state and meaningful stats only`() {
        val d = doc("www.furaffinity.net_user_terriniss.html")
        val u = FaParse.parseUserPage(d) ?: error("parseUserPage returned null")
        assertNotNull("应解析出关注按钮 URL", u.watchUrl)
        assertTrue("watch url: ${u.watchUrl}", u.watchUrl!!.contains("/unwatch/terriniss/"))
        assertEquals(true, u.isFollowing)
        assertEquals("2257", u.stats["关注者"])
        assertEquals("120", u.stats["关注中"])
        assertTrue(u.stats.containsKey("注册"))
        assertTrue(u.stats.containsKey("身份"))
        // 不输出 UUID/长 ID 类垃圾字段
        val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}")
        assertFalse(u.stats.values.any { uuid.containsMatchIn(it) })
        assertTrue(u.stats.values.none { it.length > 60 })
    }

    @Test
    fun `novel search url filters story and poetry content types`() {
        val url = FaParse.searchUrl(
            base = "https://www.furaffinity.net",
            q = "",
            orderBy = "date",
            orderDirection = "desc",
            range = "all",
            ratings = setOf("general", "mature", "adult"),
            types = setOf("story", "poetry"),
            page = 1,
            perPage = 72,
        )
        assertTrue(url.contains("type-story=1"))
        assertTrue(url.contains("type-poetry=1"))
        assertFalse(url.contains("type-art=1"))
    }

    @Test
    fun `search total is parsed from display range text`() {
        val d = Jsoup.parse("<html><body><section id='gallery-search-results'><p>Displaying 1 - 72 of 1,234 results</p></section></body></html>")
        assertEquals(1234, FaParse.parseSearchTotal(d))
        val none = Jsoup.parse("<html><body>nothing here</body></html>")
        assertNull(FaParse.parseSearchTotal(none))
    }

    @Test
    fun `story content is extracted from c-submissionContent`() {
        val d = Jsoup.parse(
            """<div id="submission-main-content"><div class="submission-area submission-writing">
                 <div id="c-submissionContent"><p>First paragraph.</p><p>Second paragraph.</p></div>
               </div></div>"""
        )
        val html = FaParse.storyInlineHtml(d.selectFirst("div#submission-main-content")!!)
        assertNotNull(html)
        val text = FaParse.htmlToText(html)
        assertTrue(text.contains("First paragraph."))
        assertTrue(text.contains("Second paragraph."))
        assertTrue("段落之间应保留空行: $text", text.contains("First paragraph.\n\nSecond paragraph."))
    }

    @Test
    fun `story fixture category marks it as writing content`() {
        val d = doc("www.furaffinity.net_view_65390484_story-text.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        assertTrue(ps.isStory)
        assertEquals("Story", ps.category)
        assertNotNull(ps.documentUrl)
    }

    @Test
    fun `following list items keep scores null`() {
        val d = doc("www.furaffinity.net_msg_submissions-firstpage.html")
        val items = FaParse.parseMessageFigures(d, "furaffinity")
        assertTrue(items.isNotEmpty())
        // FA 关注流页面没有分数/收藏数 → 必须是 null（前端显示 —），不能是 0
        assertTrue(items.all { it.favCount == null })
        assertTrue(items.all { it.score == null })
        assertTrue(items.all { it.viewCount == null })
    }

    // ---------------------------------------------------------------- v1.2.1：小说过滤/正文兜底/头像 CDN

    @Test
    fun `mixed search results can be filtered to writing only`() {
        val d = doc("synthetic-search-mixed.html")
        val all = FaParse.parseSearchFigures(d, "furaffinity")
        assertEquals(2, all.size)
        assertEquals("image", all[0].kind)
        assertEquals("story", all[1].kind)
        val onlyStories = all.filter { it.kind == "story" }
        assertEquals(1, onlyStories.size)
        assertEquals("65390484", onlyStories.first().id)
        assertEquals("Prepared for the Fallout (gift)", onlyStories.first().title)
    }

    @Test
    fun `text submission detection is lenient`() {
        // writing 区域 / #c-submissionContent 容器 / category·theme / 文档下载，任一命中即文字类
        assertTrue(FaParse.isTextSubmission(true, null, null, null, false))
        assertTrue(FaParse.isTextSubmission(false, "Story", "All", null, false))
        assertTrue(FaParse.isTextSubmission(false, null, "Poetry", null, false))
        assertTrue(FaParse.isTextSubmission(false, null, null, "https://d.furaffinity.net/a/b.docx", false))
        assertTrue(FaParse.isTextSubmission(false, null, null, "//d.furaffinity.net/a/b.txt?x=1", false))
        assertTrue(FaParse.isTextSubmission(false, null, null, null, true))
        // 普通插画不是文字类
        assertFalse(FaParse.isTextSubmission(false, "Artwork (Digital)", "Doodle", "https://d.furaffinity.net/a/b.png", false))
        assertFalse(FaParse.isTextSubmission(false, null, null, null, false))
    }

    @Test
    fun `image page is not classified as text`() {
        val d = doc("www.furaffinity.net_view_49338772-nocomment.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        assertFalse(ps.isStory)
        assertFalse(ps.hasStoryContainer)
    }

    @Test
    fun `story page has content container marker`() {
        val d = doc("www.furaffinity.net_view_65390484_story-text.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        assertTrue(ps.isStory)
        assertTrue(ps.hasStoryContainer)
    }

    @Test
    fun `readable novel content falls back to description`() {
        val d = doc("www.furaffinity.net_view_49338772-nocomment.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        // 正文提取为 null 时必须回退到简介，而不是空内容/抛错
        val content = FaParse.readableNovelContent(ps, null)
        assertTrue(content.isNotBlank())
        assertEquals(ps.descriptionText, content)
        assertEquals("fallback", FaParse.readableNovelContent(ps, "fallback"))
    }

    @Test
    fun `authors get avatar via fixed cdn rule`() {
        // 详情页 fixture 没有作者头像节点 → 用 FA 固定规则 https://a.furaffinity.net/{username}.gif 兜底
        val d = doc("www.furaffinity.net_view_49338772-nocomment.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        val avatar = ps.item.author?.avatar
        assertNotNull("作者头像应有 CDN 兜底: ${ps.authorName}", avatar)
        assertTrue("avatar=$avatar", avatar!!.startsWith("/img?s=furaffinity"))
        val decoded = java.net.URLDecoder.decode(avatar, "UTF-8")
        assertTrue("avatar=$decoded", decoded.contains("a.furaffinity.net/annetpeas.gif"))

        val story = FaParse.parseSubmission(doc("www.furaffinity.net_view_65390484_story-text.html"))
        val storyAvatar = java.net.URLDecoder.decode(story!!.item.author!!.avatar!!, "UTF-8")
        assertTrue(storyAvatar, storyAvatar.contains("a.furaffinity.net/botsu1x.gif"))
    }

    @Test
    fun `cdn avatar helper builds lowercase url safely`() {
        assertEquals("https://a.furaffinity.net/annetpeas.gif", FaParse.cdnAvatar("AnnetPeas"))
        assertEquals("https://a.furaffinity.net/botsu1x.gif", FaParse.cdnAvatar("botsu1x"))
        assertNull(FaParse.cdnAvatar(null))
        assertNull(FaParse.cdnAvatar(""))
        assertNull(FaParse.cdnAvatar("bad name!"))
    }

    // ================================================================ 2026-12 真机修复回归
    // 覆盖：小说列表(browse cat=13) / 正文 document_viewer+PDF / 标签元数据过滤 / 收藏页解析 / HOT-NEW URL

    private fun bytes(name: String): ByteArray {
        val res = javaClass.classLoader.getResource("fa-html/$name")
            ?: error("fixture not found: fa-html/$name")
        return res.readBytes()
    }

    @Test
    fun `browse story list parses real items with time thumb author`() {
        val d = doc("live-2026-browse-story-p1.html")
        val items = FaParse.parseBrowseFigures(d, "furaffinity")
        assertEquals(72, items.size)
        assertTrue("browse cat=13 应全部是文字类", items.all { it.kind == "story" })
        val first = items.first()
        assertEquals("67294178", first.id)
        assertEquals("1.14 - User (Re)Generated Reality - dry dry", first.title)
        assertEquals("weirdlyhotpepper", first.author?.id)
        assertEquals("WeirdlyHotPepper", first.author?.name) // 显示名保留作者原始大小写
        assertTrue("缩略图应走 /img 代理: ${first.thumbnail}", first.thumbnail!!.startsWith("/img?s=furaffinity"))
        assertNotNull("列表应带上传时间（缩略图时间戳）", first.createdAt)
        assertTrue(first.createdAt!! > 1_700_000_000_000L)
        assertTrue("真实标签不应含元标签: ${first.tags}", first.tags.contains("adventure"))
        assertTrue(first.tags.none { it.startsWith("u_") || it.startsWith("c_") || it.startsWith("t_") || it.startsWith("s_") })
        assertTrue(FaParse.browseHasNext(d, 1))
    }

    @Test
    fun `browse second page also has next`() {
        val d = doc("live-2026-browse-story-p2.html")
        val items = FaParse.parseBrowseFigures(d, "furaffinity")
        assertEquals(72, items.size)
        assertTrue(FaParse.browseHasNext(d, 2))
    }

    @Test
    fun `novel browse url uses cat story and rating params`() {
        val url = FaParse.browseUrl(
            base = "https://www.furaffinity.net",
            cat = 13,
            ratings = setOf("general", "mature", "adult"),
            page = 2,
            perPage = 72,
        )
        assertTrue(url, url.startsWith("https://www.furaffinity.net/browse/?"))
        assertTrue(url, url.contains("cat=13"))
        assertTrue(url, url.contains("perpage=72"))
        assertTrue(url, url.contains("page=2"))
        assertTrue(url, url.contains("rating_adult=1"))
        // 安全模式只放 general
        val safe = FaParse.browseUrl("https://www.furaffinity.net", 13, setOf("general"), 1)
        assertTrue(safe, safe.contains("rating_adult=0") && safe.contains("rating_general=1"))
    }

    @Test
    fun `story detail exposes document url upload id and stats`() {
        val d = doc("live-2026-view-story.html")
        val ps = FaParse.parseSubmission(d) ?: error("parseSubmission returned null")
        assertTrue(ps.isStory)
        assertEquals("Chapter 46: Meanwhile in Evsteadton (Part 1)", ps.title)
        assertEquals("thedraconeawriter", ps.authorName)
        // 下载文档链接（游客页正文在 document_viewer 里，HTML 里 #c-submissionContent 是空的）
        assertNotNull(ps.documentUrl)
        assertTrue(ps.documentUrl!!.endsWith(".txt"))
        assertEquals("1796841860", ps.uploadId)
        assertNull("游客页没有内联正文", ps.inlineStoryText)
        assertNull(ps.viewerIframeUrl)
        // 详情页统计字段（列表页不提供，只有详情页有）
        assertEquals(22, ps.item.viewCount)
        assertEquals(0, ps.item.commentCount)
        assertEquals(0, ps.item.favCount)
    }

    @Test
    fun `document viewer shell yields real document url`() {
        val docx = html("live-2026-document-viewer-docx.html")
        val docxUrl = FaParse.documentUrlFromViewer(docx)
        assertNotNull("DOCX viewer 应能解析真实文档 URL", docxUrl)
        assertTrue(docxUrl!!.contains("/stories/1364341963"))
        assertTrue("docx 文档 URL: $docxUrl", docxUrl.contains(".docx"))
        val rtf = html("live-2026-document-viewer-rtf.html")
        val rtfUrl = FaParse.documentUrlFromViewer(rtf)
        assertNotNull(rtfUrl)
        assertTrue("rtf 文档 URL: $rtfUrl", rtfUrl!!.contains(".rtf"))
        assertTrue(FaParse.documentViewerUrl("https://www.furaffinity.net", "1796841860")
            .endsWith("/route/document_viewer?upload_id=1796841860"))
    }

    @Test
    fun `upload id extractor handles story urls`() {
        assertEquals(
            "1796841860",
            FaParse.uploadIdFromUrl("//d.furaffinity.net/download/art/thedraconeawriter/stories/1796841860/1796841860.x.txt"),
        )
        assertEquals(
            "1796841860",
            FaParse.uploadIdFromUrl("//d.furaffinity.net/art/u/stories/1796841860/1796841860.thumbnail.x.jpg"),
        )
        assertEquals("1796841860", FaParse.uploadIdFromUrl("//t.furaffinity.net/67293847@600-1796841860.jpg"))
        assertNull(FaParse.uploadIdFromUrl("https://www.furaffinity.net/view/1/"))
    }

    @Test
    fun `pdf story text is extracted without libraries`() {
        // 原 fixture 是从 d.furaffinity.net 下载的他人文字作品 PDF（样例 #65394772）。
        // 那是第三方受版权保护的内容，不适合随开源仓库一起分发，已在开源前移除。
        // 想本地验证：把任意 PDF 放到 core/src/test/resources/fa-html/story-sample.pdf，
        // 本用例会自动启用；没有 fixture 则跳过（不判定失败）。
        val fixture = javaClass.classLoader.getResource("fa-html/story-sample.pdf")
        org.junit.Assume.assumeTrue(
            "需要自备 core/src/test/resources/fa-html/story-sample.pdf",
            fixture != null,
        )
        // 只验证「能解析出字符串、不抛异常、不把 PDF 原始结构泄漏成正文」。
        // 具体提取质量取决于 PDF 本身，因此不对字数/特定作者名做断言。
        val text = FaParse.pdfText(bytes("story-sample.pdf"))
        assertFalse("PDF 原始结构不应泄漏到正文", text.contains("%PDF-"))
    }

    @Test
    fun `non pdf input yields empty text instead of throwing`() {
        assertEquals("", FaParse.pdfText(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun `tags filter meta prefixes from data-tags`() {
        val tags = FaParse.tagsFromDataTags(
            "u_someuser c_story t_fantasy s_fox a_meta male dragon dragon male",
        )
        assertEquals(listOf("male", "dragon"), tags)
        assertTrue(FaParse.isMetaTag("u_abc"))
        assertTrue(FaParse.isMetaTag("c_story"))
        assertTrue(FaParse.isMetaTag("t_fantasy"))
        assertTrue(FaParse.isMetaTag("s_fox"))
        assertTrue(FaParse.isMetaTag("a_meta"))
        assertTrue(FaParse.isMetaTag(""))
        assertFalse(FaParse.isMetaTag("dragon"))
    }

    @Test
    fun `detail tags come from tag block not meta tags`() {
        val d = doc("live-2026-view-story.html")
        val main = d.selectFirst("div#submission-main-content")!!
        val tags = FaParse.parseSubmissionTags(main)
        assertTrue("应解析出真实标签: $tags", tags.contains("dragon"))
        assertTrue(tags.contains("male"))
        assertTrue("不能有元标签: $tags", tags.none { it.startsWith("u_") || it.startsWith("c_") || it.startsWith("t_") || it.startsWith("s_") })
        // 无标签容器时回退 data-tags，同样过滤元标签
        val synthetic = Jsoup.parse(
            """<div id="submission-main-content">
                 <img id="submissionImg" data-tags="u_x c_story t_fantasy s_fox a_meta male dragon">
               </div>"""
        ).selectFirst("div#submission-main-content")!!
        assertEquals(listOf("male", "dragon"), FaParse.parseSubmissionTags(synthetic))
    }

    @Test
    fun `favorites page parses items and cursor next`() {
        val d = doc("live-2026-favorites-user.html")
        val items = FaParse.parseFavoritesFigures(d, "furaffinity")
        assertEquals(48, items.size)
        val first = items.first()
        assertEquals("67069300", first.id)
        assertEquals("natedraws", first.author?.id)
        assertTrue(first.thumbnail!!.startsWith("/img?s=furaffinity"))
        val next = FaParse.favoritesNextUrl(d, "https://www.furaffinity.net/favorites/tiaamaito/")
        assertNotNull("收藏页 Next 是游标 form", next)
        assertTrue(next!!.contains("/favorites/tiaamaito/"))
        assertTrue(next.endsWith("/next"))
        assertEquals(
            "https://www.furaffinity.net/favorites/tiaamaito/",
            FaParse.favoritesUrl("https://www.furaffinity.net", "tiaamaito"),
        )
    }

    @Test
    fun `logged in username is resolved from any logged in page`() {
        assertEquals("furrycount", FaParse.loggedInUsername(doc("www.furaffinity.net_loggedin.html")))
        assertTrue(FaParse.isLoggedInPage(doc("www.furaffinity.net_loggedin.html")))
        val anonControls = doc("live-2026-controls-anon.html")
        assertNull("未登录时不能猜用户名", FaParse.loggedInUsername(anonControls))
        assertFalse(FaParse.isLoggedInPage(anonControls))
    }

    @Test
    fun `search total and next detection support 2026 markup`() {
        val d = Jsoup.parse("<html><body><p>(1 - 72 of 21163), 0.694 sec.</p></body></html>")
        assertEquals(21163, FaParse.parseSearchTotal(d))
        val nextPage = Jsoup.parse(
            """<html><body><form><select name="page"><option value="2">2</option></select>
                 <button type="submit" name="page" value="2">Next</button></form></body></html>"""
        )
        assertTrue(FaParse.searchHasNext(nextPage, 1))
        assertFalse(FaParse.searchHasNext(nextPage, 2))
        // 真实搜索页 fixture 也应有下一页
        assertTrue(FaParse.searchHasNext(doc("live-2026-search-story-q.html"), 1))
    }

    @Test
    fun `novel text normalization keeps paragraphs`() {
        val raw = "第一段\r\n第二行\u00a0\r\n\r\n\r\n\r\n第三段   \r\n"
        val text = FaParse.normalizeNovelText(raw)
        assertTrue(text.contains("第一段"))
        assertTrue(text.contains("第三段"))
        assertFalse(text.contains("\r"))
        assertFalse(text.contains("\u00a0"))
        assertFalse("空行最多一个: $text", text.contains("\n\n\n"))
    }
}
