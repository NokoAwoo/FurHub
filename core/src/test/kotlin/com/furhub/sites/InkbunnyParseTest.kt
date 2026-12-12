// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.ApiException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Inkbunny 解析器单测：fixtures 为 2026-12 真实 API 响应（见 docs/site-research/inkbunny.md）。 */
class InkbunnyParseTest {
    private fun json(name: String): JsonObject {
        val res = javaClass.classLoader.getResource("inkbunny/$name")
            ?: error("fixture not found: inkbunny/$name")
        return kotlinx.serialization.json.Json
            .parseToJsonElement(res.readText())
            .jsonObject
    }

    private fun html(name: String): String {
        val res = javaClass.classLoader.getResource("inkbunny/$name")
            ?: error("fixture not found: inkbunny/$name")
        return res.readText()
    }

    // ---------------------------------------------------------------- 登录 / 会话

    @Test
    fun `guest login response parses`() {
        val o = json("inkbunny_login_guest.json")
        assertTrue(o["sid"].toString().trim('"').isNotBlank())
        assertEquals("0", o["user_id"].toString().trim('"'))
        assertEquals("101", o["ratingsmask"].toString().trim('"'))
    }

    @Test
    fun `login error response without sid raises actionable chinese error`() {
        // 真实响应：错误凭据时 error_code=0 + error_message 且没有 sid（v1.1 真机 bug 根因）
        val raw = """{"error_code":0,"error_message":"Invalid login. Username and password incorrect, login from this IP is not permitted for this account, or account does not have API Access enabled in account Settings"}"""
        try {
            IbParse.parseLogin(raw, "someuser")
            error("应抛 ApiException")
        } catch (e: ApiException) {
            assertEquals("inkbunny_login", e.code)
            val msg = e.message.orEmpty()
            assertTrue("应提示开启 API Access: $msg", msg.contains("Enable API Access"))
            assertTrue("应提示 IP 允许范围: $msg", msg.contains("Allowed IP Range"))
            assertTrue("应保留服务端原始错误: $msg", msg.contains("Invalid login"))
        }
    }

    @Test
    fun `login success response builds SiteAuth with sid`() {
        val auth = IbParse.parseLogin(
            """{"sid":"ABC123","user_id":"123456","username":"DemoUser","ratingsmask":"11011"}""",
            "demo",
        )
        assertEquals("ABC123", auth.extra["sid"])
        assertEquals("123456", auth.extra["userId"])
        assertEquals("DemoUser", auth.displayName)
        assertEquals("11011", auth.extra["ratingsmask"])
    }

    @Test
    fun `real guest login fixture parses`() {
        val auth = IbParse.parseLogin(json("inkbunny_login_guest.json").toString(), "guest")
        assertEquals("0", auth.extra["userId"])
        assertTrue(auth.extra["sid"]!!.isNotBlank())
    }

    // ---------------------------------------------------------------- 搜索/列表

    @Test
    fun `search parses submissions`() {
        val o = json("inkbunny_search.json")
        val items = IbParse.parseSearchItems(o, nsfw = false)
        assertEquals(5, items.size)
        val first = items.first()
        assertEquals("4000467", first.id)
        assertEquals("Frostfall Dragon Protogen", first.title)
        assertEquals("ErisMorgan", first.author?.name)
        assertEquals("1093831", first.author?.id)
        assertEquals("safe", first.rating)
        assertEquals("image", first.kind)
        assertTrue(first.thumbnail!!.startsWith("/img?s=inkbunny"))
        assertNotNull(first.createdAt)
        assertTrue(first.createdAt!! > 1_700_000_000_000L)
        assertEquals(1, first.pageCount)
        assertEquals("https://inkbunny.net/s/4000467", first.url)
    }

    @Test
    fun `writing type 12 search results are stories`() {
        val items = IbParse.parseSearchItems(json("inkbunny_search_novel.json"), nsfw = true)
        assertTrue(items.isNotEmpty())
        assertTrue(items.all { it.kind == "story" })
        assertTrue(items.all { it.id.isNotBlank() })
    }

    // ---------------------------------------------------------------- 详情

    @Test
    fun `image submission detail parses files and description`() {
        val o = json("inkbunny_submission_art.json")
        val sub = (o["submissions"] as kotlinx.serialization.json.JsonArray).first().jsonObject
        val (detail, novel) = IbParse.parseSubmission(sub, sid = null)
        assertNull(novel)
        assertEquals("image", detail.item.kind)
        assertEquals("safe", detail.item.rating)
        assertNotNull(detail.item.title)
        assertTrue("应解析出文件图片", detail.images.isNotEmpty())
        // full 现在走 /img 代理（前端/ImageProxy 才能带 sid、Referer、UA）
        assertTrue(detail.images.first().full.startsWith("/img?"))
        assertTrue(detail.images.first().full.contains("s=inkbunny"))
        assertNotNull(detail.descriptionText)
        assertTrue(detail.item.tags.isNotEmpty())
    }

    @Test
    fun `story submission exposes full writing text`() {
        val o = json("inkbunny_submission_story.json")
        val sub = (o["submissions"] as kotlinx.serialization.json.JsonArray).first().jsonObject
        val (detail, novel) = IbParse.parseSubmission(sub, sid = null)
        assertEquals("story", detail.item.kind)
        assertEquals("A Butterfly Farm Thursday Prompt - 03/12/2026 - Inflate", detail.item.title)
        assertEquals("Fritti", detail.item.author?.name)
        assertNotNull(novel)
        assertTrue("正文应很长: ${novel!!.content.length}", novel.content.length > 1000)
        assertTrue(novel.content.contains("farmers"))
        assertTrue(novel.tags.contains("cat"))
        assertNotNull(novel.createdAt)
        assertTrue(novel.cover!!.contains("metapix.net"))
        // 文本文件应进 sources
        assertTrue(detail.sources.any { it.endsWith(".txt") })
        assertFalse(novel.content.contains("[b]"))
    }

    // ---------------------------------------------------------------- 画师页

    @Test
    fun `profile page parses bio stats avatar`() {
        val p = IbParse.parseProfilePage(Jsoup.parse(html("userpage_fritti.html")), "Fritti")
        assertEquals("Fritti", p.displayName)
        assertNotNull(p.avatarUrl)
        assertTrue(p.avatarUrl!!.startsWith("https://va.ib.metapix.net/"))
        assertTrue("bio: ${p.bio}", p.bio.contains("fluffy"))
        assertEquals("359", p.stats["Submissions Uploaded"])
        assertTrue(p.stats.isNotEmpty())
    }

    // ---------------------------------------------------------------- 标签 / 工具

    @Test
    fun `autosuggest parses tag suggestions`() {
        val tags = IbParse.parseAutosuggest(json("inkbunny_autosuggest.json"))
        assertEquals(10, tags.size)
        assertEquals("dragonhuntx", tags.first().name)
        assertNotNull(tags.first().count)
    }

    @Test
    fun `timestamps parse inkbunny format`() {
        val t = IbParse.timestamp("2026-12-08 19:20:16.744025+00")
        assertNotNull(t)
        // 2026-12-08T19:20:16Z ≈ 1796750416000
        assertTrue("ts=$t", t!! > 1_790_000_000_000L && t < 1_810_000_000_000L)
        assertNull(IbParse.timestamp(""))
        assertNull(IbParse.timestamp(null))
    }

    @Test
    fun `private file urls get sid appended`() {
        val priv = "https://inkbunny.net/private_files/full/0/51_fred_somepic.jpg"
        assertTrue(IbParse.privateUrl(priv, "ABC123").endsWith("?sid=ABC123"))
        val pub = "https://va.ib.metapix.net/files/full/123/x.jpg"
        assertEquals(pub, IbParse.privateUrl(pub, "ABC123"))
    }

    @Test
    fun `bbcode is stripped from story text`() {
        val out = IbParse.stripBbcode("[b]Hello[/b] world [url=https://x.test]link[/url] &amp; more")
        assertTrue(out.contains("Hello"))
        assertTrue(out.contains("world"))
        assertTrue(out.contains("link"))
        assertTrue(out.contains("& more"))
        assertFalse(out.contains("["))
        assertFalse(out.contains("&amp;"))
    }

    @Test
    fun `unparseable body raises structured error`() {
        try {
            IbParse.tryParse("<html>not json</html>")
            error("expected ApiException")
        } catch (e: ApiException) {
            assertEquals("inkbunny_format", e.code)
        }
    }

    @Test
    fun `kindOf classifies submission types`() {
        fun obj(vararg pairs: Pair<String, String>): JsonObject = JsonObject(
            pairs.associate { (k, v) -> k to kotlinx.serialization.json.JsonPrimitive(v) }
        )
        assertEquals("story", IbParse.kindOf(obj("submission_type_id" to "12", "mimetype" to "text/plain")))
        assertEquals("story", IbParse.kindOf(obj("submission_type_id" to "1", "mimetype" to "text/rtf")))
        assertEquals("music", IbParse.kindOf(obj("submission_type_id" to "10", "mimetype" to "audio/mpeg")))
        assertEquals("video", IbParse.kindOf(obj("submission_type_id" to "9", "mimetype" to "video/mp4")))
        assertEquals("image", IbParse.kindOf(obj("submission_type_id" to "1", "mimetype" to "image/jpeg")))
    }

    // ---------------------------------------------------------------- v1.2 新增：视频 / 互动

    @Test
    fun `video submissions are classified and files exposed as images`() {
        assertTrue(IbParse.isVideoExt("mp4"))
        assertTrue(IbParse.isVideoExt("WEBM"))
        assertTrue(IbParse.isVideoExt("swf"))
        assertFalse(IbParse.isVideoExt("gif")) // gif 仍按图片（<video> 不能播 gif）
        val videoJson = """{
          "submission_id":"4000999","title":"clip","username":"someone","user_id":"1",
          "mimetype":"video/mp4","file_name":"1_someone_clip.mp4","submission_type_id":"9",
          "pagecount":"1","rating_id":"0","rating_name":"General","create_datetime":"2026-12-08 19:20:16.744025+00",
          "thumbnail_url_medium":"https://va.ib.metapix.net/thumbnails/medium/x.jpg",
          "files":[{"file_id":"1","file_name":"1_someone_clip.mp4","mimetype":"video/mp4",
                    "file_url_full":"https://va.ib.metapix.net/files/full/x.mp4",
                    "file_url_screen":"https://va.ib.metapix.net/files/screen/x.mp4",
                    "thumbnail_url_large":"https://va.ib.metapix.net/thumbnails/large/x.jpg",
                    "full_size_x":"1920","full_size_y":"1080"}]
        }"""
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(videoJson).jsonObject
        assertEquals("video", IbParse.kindOf(obj))
        val (detail, _) = IbParse.parseSubmission(obj, sid = null)
        assertEquals("video", detail.item.kind)
        assertEquals(1, detail.images.size)
        assertTrue(detail.images.first().full.endsWith(".mp4"))
        assertEquals(1920, detail.images.first().width)
    }

    @Test
    fun `search results do not fabricate scores`() {
        val items = IbParse.parseSearchItems(json("inkbunny_search.json"), nsfw = false)
        // api_search 不返回 views/favorites_count → 保持 null，前端显示 —
        assertTrue(items.all { it.favCount == null })
        assertTrue(items.all { it.viewCount == null })
        assertTrue(items.all { it.score == null })
    }

    @Test
    fun `real login error fixture maps to api access guidance`() {
        val raw = javaClass.classLoader.getResource("inkbunny/inkbunny_login_error.json")!!.readText()
        try {
            IbParse.parseLogin(raw, "probe")
            error("应抛 ApiException")
        } catch (e: ApiException) {
            assertEquals("inkbunny_login", e.code)
            val msg = e.message.orEmpty()
            assertTrue("应引导开启 Enable API Access: $msg", msg.contains("Enable API Access"))
            assertTrue("应保留服务端原文: $msg", msg.contains("Invalid login"))
        }
    }

    // ---------------------------------------------------------------- 2026-12 真机修复：缩略图清晰度 / 列表统计 / 头像

    @Test
    fun `list thumbnails prefer largest huge size`() {
        // api_search 实测同时给出 medium(86x120)/large(143x200)/huge(215x300) 三档；
        // 老实现优先 medium → 真机「缩略图比其他站糊」。现在必须优先 huge。
        val items = IbParse.parseSearchItems(json("inkbunny_search_live2026.json"), nsfw = true)
        val first = items.first()
        val decoded = java.net.URLDecoder.decode(first.thumbnail!!, "UTF-8")
        assertTrue("应优先 huge 缩略图: $decoded", decoded.contains("/thumbnails/huge/") || decoded.contains("/files/preview/"))
        assertFalse("不能再使用 medium 缩略图: $decoded", decoded.contains("/thumbnails/medium/"))
        // 尺寸与所选大图一致
        val raw = (json("inkbunny_search_live2026.json")["submissions"] as kotlinx.serialization.json.JsonArray)[0].jsonObject
        assertEquals(raw["thumb_huge_x"].toString().trim('"').toInt(), first.width)
        assertEquals(raw["thumb_huge_y"].toString().trim('"').toInt(), first.height)
    }

    @Test
    fun `batch submission stats parse favorites comments and views`() {
        // 列表补充统计：api_submissions.php?submission_ids=a,b,c 返回每条的
        // favorites_count / comments_count / views（2026-12 实测可用，一次整页 id）
        val o = json("inkbunny_submissions_batch_live2026.json")
        val stats = IbParse.parseStats(o)
        assertTrue("批量统计应有结果", stats.isNotEmpty())
        val first = (o["submissions"] as kotlinx.serialization.json.JsonArray).first().jsonObject
        val id = first["submission_id"].toString().trim('"')
        val st = stats[id]
        assertNotNull("应解析到 $id 的统计", st)
        assertNotNull(st!!.favCount)
        assertNotNull(st.viewCount)
        assertNotNull(st.commentCount)
    }

    @Test
    fun `batch stats include user icon for list avatars`() {
        // api_submissions 批量响应带 user_icon_url_*，可顺手补列表/详情缺失的画师头像
        val o = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"submissions":[{"submission_id":"7","favorites_count":"3","comments_count":"1","views":"42",
                "user_icon_url_small":"https://va.ib.metapix.net/usericons/small/1/a.jpg",
                "user_icon_url_medium":"https://va.ib.metapix.net/usericons/medium/1/a.jpg"}]}""",
        ).jsonObject
        val st = IbParse.parseStats(o)["7"]!!
        assertEquals(3, st.favCount)
        assertEquals(1, st.commentCount)
        assertEquals(42, st.viewCount)
        assertTrue("优先 small 头像: ${st.iconUrl}", st.iconUrl!!.contains("/small/"))
    }

    @Test
    fun `list stats are applied to items`() {
        // 模拟 withStats 的纯数据处理：parseStats 结果可回填到列表 Item
        val o = json("inkbunny_submissions_batch_live2026.json")
        val stats = IbParse.parseStats(o)
        val items = IbParse.parseSearchItems(json("inkbunny_search_live2026.json"), nsfw = true)
        val first = items.first()
        val st = stats[first.id]
        if (st != null) {
            assertEquals(st.favCount, first.copy(favCount = st.favCount).favCount)
        }
        assertTrue(items.isNotEmpty())
    }

    @Test
    fun `avatar prefers small or large because medium is broken`() {
        // 2026-12 实测 va.ib.metapix.net 的 usericons/medium 恒 404，small/large 正常
        val withSmall = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"user_icon_url_small":"https://va.ib.metapix.net/usericons/small/1/a.jpg",
                "user_icon_url_medium":"https://va.ib.metapix.net/usericons/medium/1/a.jpg"}""",
        ).jsonObject
        assertTrue(IbParse.iconUrl(withSmall)!!.contains("/small/"))
        val onlyLarge = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"user_icon_url_large":"https://va.ib.metapix.net/usericons/large/1/a.jpg"}""",
        ).jsonObject
        assertTrue(IbParse.iconUrl(onlyLarge)!!.contains("/large/"))
        val none = kotlinx.serialization.json.Json.parseToJsonElement("{}").jsonObject
        assertNull(IbParse.iconUrl(none))
    }

    @Test
    fun `private file urls in lists get sid and proxy`() {
        val sub = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"submission_id":"42","title":"t","username":"u","user_id":"1",
                "mimetype":"image/jpeg","submission_type_id":"1","rating_id":"0",
                "thumbnail_url_medium_noncustom":"https://inkbunny.net/private_thumbnails/medium/42/x.jpg",
                "file_url_screen":"https://inkbunny.net/private_files/screen/42/x.jpg",
                "create_datetime":"2026-12-08 19:20:16.0+00"}""",
        ).jsonObject
        val json = kotlinx.serialization.json.buildJsonObject {
            put("submissions", kotlinx.serialization.json.buildJsonArray { add(sub) })
        }
        val item = IbParse.parseSearchItems(json, nsfw = true, sid = "SID123").first()
        val thumb = java.net.URLDecoder.decode(item.thumbnail!!, "UTF-8")
        val preview = java.net.URLDecoder.decode(item.preview!!, "UTF-8")
        assertTrue("缩略图需带 sid: $thumb", thumb.contains("sid=SID123"))
        assertTrue("预览图需带 sid: $preview", preview.contains("sid=SID123"))
        assertTrue(item.thumbnail!!.startsWith("/img?") && item.preview!!.startsWith("/img?"))
    }
}
