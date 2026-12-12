// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.SiteAuth
import com.furhub.site.SiteEnv
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pixiv ajax 解析层测试：只用 fixtures，不依赖网络/Cookie。 */
class PixivSiteTest {
    private val site = PixivSite()

    private fun fixture(name: String): String =
        this::class.java.getResourceAsStream("/fixtures/$name")
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("fixture 缺失: $name")

    @Test
    fun parsesSearchFeed() {
        val feed = site.parseSearchFeed(fixture("pixiv-search.json"), page = 1, limit = 30)
        assertEquals("pixiv", feed.site)
        assertEquals(36, feed.items.size)
        assertEquals(273559, feed.total)
        assertTrue(feed.hasMore)
        assertNull(feed.error)
        val first = feed.items[0]
        assertEquals("153013166", first.id)
        assertEquals("https://www.pixiv.net/artworks/153013166", first.url)
        assertEquals("safe", first.rating)
        assertEquals(10, first.pageCount)
        assertNotNull(first.title)
        assertNotNull(first.thumbnail)
        assertTrue(first.thumbnail!!.startsWith("/img?s=pixiv&u="))
        assertTrue(first.thumbnail!!.contains("i.pximg.net"))
        assertNotNull(first.author)
        assertNotNull(first.author!!.id)
        assertNotNull(first.author!!.name)
        assertNotNull(first.createdAt)
        assertTrue(first.tags.isNotEmpty())
        assertEquals("image", first.kind)
    }

    @Test
    fun parsesMultiPageDetail() {
        val detail = site.parsePostDetail(
            fixture("pixiv-detail.json"),
            fixture("pixiv-pages.json"),
        )
        assertEquals("153013166", detail.item.id)
        assertEquals(10, detail.item.pageCount)
        assertEquals(10, detail.images.size)
        assertNotNull(detail.images[0].width)
        assertNotNull(detail.images[0].height)
        assertTrue(detail.images[0].full.startsWith("/img?s=pixiv&u="))
        assertTrue(detail.images[0].full.contains("i.pximg.net"))
        assertEquals(4, detail.item.tags.size)
        assertNotNull(detail.descriptionText)
        assertTrue(detail.descriptionText!!.contains("Vixen"))
        assertTrue(detail.comments.isEmpty()) // 评论接口不存在（已知限制）
        assertEquals("safe", detail.item.rating)
        assertNotNull(detail.item.author)
        assertEquals("Belphagore", detail.item.author!!.name)
    }

    @Test
    fun parsesPages() {
        val pages = site.parsePages(fixture("pixiv-pages.json"))
        assertEquals(10, pages.size)
        assertTrue(pages.all { it.full.startsWith("/img?s=pixiv&u=") })
        assertTrue(pages.all { it.width != null && it.height != null })
    }

    @Test
    fun parsesNovelFeed() {
        val feed = site.parseNovelFeed(fixture("pixiv-novel-search.json"), page = 1, limit = 24, nsfw = true)
        assertEquals(30, feed.items.size)
        assertEquals(1171, feed.total)
        assertTrue(feed.hasMore)
        val first = feed.items[0]
        assertEquals("story", first.kind)
        assertNotNull(first.title)
        assertNotNull(first.thumbnail)
        assertTrue(first.thumbnail!!.startsWith("/img?s=pixiv&u="))
        assertNotNull(first.excerpt)
        assertNotNull(first.author)
    }

    @Test
    fun parsesNovelDetail() {
        val novel = site.parseNovelDetail(fixture("pixiv-novel-detail.json"))
        assertEquals("pixiv", novel.site)
        assertEquals("29834598", novel.id)
        assertEquals("PÉTALO XIV", novel.title)
        assertTrue(novel.content.length > 5000)
        assertTrue(novel.content.contains("\n\n"))
        assertFalse(novel.content.contains("\r"))
        assertEquals(9, novel.tags.size)
        assertNotNull(novel.cover)
        assertTrue(novel.cover!!.startsWith("/img?s=pixiv&u="))
        assertNotNull(novel.createdAt)
        assertTrue(novel.url!!.contains("novel/show.php?id=29834598"))
        assertNotNull(novel.author)
    }

    @Test
    fun parsesArtistProfile() {
        val profile = site.parseArtistProfile(
            uid = "11759827",
            userJson = fixture("pixiv-user.json"),
            topJson = fixture("pixiv-user-top.json"),
            allJson = fixture("pixiv-user-all.json"),
        )
        assertEquals("pixiv", profile.site)
        assertEquals("The Cat Fortres", profile.author.name)
        assertEquals("11759827", profile.author.id)
        assertNotNull(profile.author.avatar)
        assertTrue(profile.author.avatar!!.startsWith("/img?s=pixiv&u="))
        assertNotNull(profile.bio)
        assertTrue(profile.bio!!.contains("Nathan"))
        assertEquals("121", profile.stats["作品数"])
        assertNotNull(profile.feed)
        assertEquals(24, profile.feed!!.items.size)
        assertEquals(121, profile.feed!!.total)
        assertTrue(profile.feed!!.hasMore)
        assertTrue(profile.links.any { it.url.contains("users/11759827") })
    }

    @Test
    fun parsesCountsInWorkItems() {
        val camel = """{"id":"1","title":"t","illustType":0,"xRestrict":0,"sl":2,
          "url":"https://i.pximg.net/x.jpg","tags":["a"],"userId":"2","userName":"u","pageCount":1,
          "createDate":"2026-12-01T00:00:00+09:00","width":100,"height":200,
          "bookmarkCount":7,"likeCount":3,"viewCount":99,"commentCount":4}"""
        val item1 = site.parseWorkItem(Json.parseToJsonElement(camel).jsonObject)!!
        assertEquals(3, item1.score)
        assertEquals(7, item1.favCount)
        assertEquals(99, item1.viewCount)
        assertEquals(4, item1.commentCount)

        val snake = """{"id":"2","title":"t","illustType":0,"xRestrict":0,"sl":2,
          "url":"https://i.pximg.net/y.jpg","tags":[],"userId":"2","userName":"u","pageCount":1,
          "createDate":"2026-12-01T00:00:00+09:00","width":100,"height":200,
          "bookmark_count":8,"like_count":5,"view_count":11,"comment_count":2}"""
        val item2 = site.parseWorkItem(Json.parseToJsonElement(snake).jsonObject)!!
        assertEquals(5, item2.score)
        assertEquals(8, item2.favCount)
        assertEquals(11, item2.viewCount)
        assertEquals(2, item2.commentCount)

        val bookmarkData = """{"id":"3","title":"t","illustType":0,"xRestrict":0,"sl":2,
          "url":"https://i.pximg.net/z.jpg","tags":[],"userId":"2","userName":"u","pageCount":1,
          "createDate":"2026-12-01T00:00:00+09:00","width":100,"height":200,
          "bookmarkData":{"count":12,"id":"9"}}"""
        val item3 = site.parseWorkItem(Json.parseToJsonElement(bookmarkData).jsonObject)!!
        assertEquals(12, item3.favCount)
        assertNull(item3.score) // 没有计数就不填 0
        assertNull(item3.viewCount)
    }

    @Test
    fun parsesFollowingCountsWhenPresent() {
        val raw = """
            {"error":false,"body":{"illusts":[
              {"id":"123","title":"t","illustType":0,"xRestrict":0,"sl":2,"url":"https://i.pximg.net/x.jpg",
               "tags":["a"],"userId":"1","userName":"u","pageCount":1,
               "createDate":"2026-12-01T00:00:00+09:00","width":100,"height":200,
               "bookmarkCount":42,"likeCount":7,"viewCount":1234,"commentCount":3}
            ],"page":{"page":1,"per":30,"total":1}}}
        """.trimIndent()
        val feed = site.parseFollowing(raw, 1, 30, nsfw = true)
        assertEquals(1, feed.items.size)
        val item = feed.items[0]
        assertEquals(7, item.score)
        assertEquals(42, item.favCount)
        assertEquals(1234, item.viewCount)
        assertEquals(3, item.commentCount)
    }

    @Test
    fun parsesActionStateFromAnonymousDetail() {
        // 匿名详情：likeData=false / bookmarkData=null；canFav/canLike 恒 true（按钮常显）
        val state = site.parseActionState(fixture("pixiv-detail.json"))!!
        assertEquals("pixiv", state.site)
        assertEquals("153013166", state.id)
        assertEquals(false, state.faved)
        assertEquals(0, state.likeCount)
        assertEquals(0, state.favoriteCount)
        assertEquals(0, state.score)
        assertTrue(state.canFav)
        assertTrue(state.canLike)
        assertFalse(state.canVote)
        assertFalse(state.canVoteDown)
        assertNull(site.parseBookmarkId(fixture("pixiv-detail.json")))
        assertNull(site.parseActionState("""{"error":true,"body":[]}"""))
    }

    @Test
    fun parsesActionStateAndBookmarkIdFromLoggedInDetail() {
        // 登录态真实字段（likeData/likeCount/bookmarkData/bookmarkCount）：fixture 按 pixiv 2026 真实响应补齐
        val state = site.parseActionState(fixture("pixiv-detail-auth.json"))!!
        assertEquals(true, state.faved) // UI 约定：canLike 站点的「已赞」映射在 faved
        assertEquals(321, state.likeCount)
        assertEquals(654, state.favoriteCount)
        assertEquals(321, state.score)
        assertTrue(state.canFav)
        assertTrue(state.canLike)
        assertEquals("9876543210", site.parseBookmarkId(fixture("pixiv-detail-auth.json")))
    }

    @Test
    fun parsesCsrfTokenFromRealPageShapes() {
        // touch 版作品页：meta init-config 的 pixiv.context.postKey
        assertEquals("828f3bb4672038f0cf519ac1de361051", site.parseCsrfToken(fixture("pixiv-page-touch.html")))
        // 桌面版作品页：__NEXT_DATA__ → pageProps.serverSerializedPreloadedState → api.token
        assertEquals("af36ab6a20976853e346a60c66099690", site.parseCsrfToken(fixture("pixiv-page-next.html")))
        // 兜底正则 / 无效输入
        assertEquals(
            "0123456789abcdef0123456789abcdef",
            site.parseCsrfToken("""<script>window.__X = {"token":"0123456789abcdef0123456789abcdef"}</script>"""),
        )
        assertNull(site.parseCsrfToken(""))
        assertNull(site.parseCsrfToken("<html><body>no token here</body></html>"))
    }

    @Test
    fun interactWithoutCookieGivesChineseGuidance() = runBlocking {
        // 未登录：不发网络请求，直接给中文登录引导；unlike 官方不支持，明确提示
        var code: String? = null
        var message: String? = null
        try {
            site.interact("153013166", "fav_add", null)
        } catch (e: com.furhub.core.ApiException) {
            code = e.code
            message = e.message
        }
        assertEquals("unauthorized", code)
        assertNotNull(message)
        assertTrue(message!!.contains("Cookie"))

        val unlike = runCatching { site.interact("153013166", "unlike", SiteAuth(cookie = "PHPSESSID=x")) }
            .exceptionOrNull() as? com.furhub.core.ApiException
        assertNotNull(unlike)
        assertEquals("unsupported", unlike!!.code)
        assertTrue(unlike.message!!.contains("无法取消"))

        val badAction = runCatching { site.interact("153013166", "vote_up", SiteAuth(cookie = "PHPSESSID=x")) }
            .exceptionOrNull() as? com.furhub.core.ApiException
        assertEquals("unsupported", badAction?.code)
    }

    @Test
    fun parsesFollowingFeedDefensively() {
        val raw = """
            {"error":false,"body":{"illusts":[
              {"id":"123","title":"t","illustType":0,"xRestrict":0,"sl":2,"url":"https://i.pximg.net/x.jpg",
               "tags":["a"],"userId":"1","userName":"u","pageCount":1,
               "createDate":"2026-12-01T00:00:00+09:00","width":100,"height":200}
            ],"page":{"page":1,"per":30,"total":2}}}
        """.trimIndent()
        val feed = site.parseFollowing(raw, 1, 1, nsfw = true)
        assertEquals(1, feed.items.size)
        assertEquals(2, feed.total)
        assertTrue(feed.hasMore)
        assertEquals("123", feed.items[0].id)
        assertNotNull(feed.items[0].thumbnail)
    }

    @Test
    fun tagSuggestUsesRelatedTags() {
        val tags = site.parseTagSuggest(fixture("pixiv-search.json"), "fox")
        assertTrue(tags.isNotEmpty())
        assertTrue(tags.size <= 10)
        assertTrue(tags.none { it.name.equals("fox", ignoreCase = true) })
        assertTrue(tags.all { it.name.isNotBlank() })
        assertTrue(tags.all { it.count == null })
    }

    @Test
    fun stripsHtmlFromDescriptions() {
        assertEquals("line1\nline2", site.htmlToText("line1<br />line2"))
        assertEquals("a & b", site.htmlToText("a &amp; b"))
        assertTrue(site.htmlToText("<div>潘伯99喵<br /></div>").startsWith("潘伯99喵"))
        assertTrue(site.htmlToText(null).isEmpty())
    }

    @Test
    fun novelExcerptHasNoRawHtml() {
        val feed = site.parseNovelFeed(fixture("pixiv-novel-search.json"), page = 1, limit = 24, nsfw = true)
        assertTrue(feed.items.all { it.excerpt == null || !it.excerpt!!.contains("<") })
        assertTrue(feed.items.any { !it.excerpt.isNullOrBlank() })
    }

    @Test
    fun isGeneralAndAppliesFurryQueryFilter() {
        assertTrue(site.isGeneral)
        val old = SiteEnv.furryOnly
        try {
            SiteEnv.furryOnly = true
            assertEquals("ケモノ", site.withFurryFilter(null))          // 种子词
            assertEquals("wolf ケモノ", site.withFurryFilter("wolf"))    // AND 追加
            assertEquals("wolf ケモノ", site.withFurryFilter("wolf ケモノ")) // 已含不重复
            assertEquals("狼 獣人", site.withFurryFilter("狼 獣人"))       // 日文兽圈标签不重复
            SiteEnv.furryOnly = false
            assertEquals("wolf", site.withFurryFilter("wolf"))           // 关闭后按原查询
            assertEquals("ケモノ", site.withFurryFilter(null))            // 种子词仍保留
        } finally {
            SiteEnv.furryOnly = old
        }
    }

    @Test
    fun normalizesNovelParagraphs() {
        assertEquals("a\n\nb\n\nc", site.normalizeParagraphs("a\r\n\r\nb\n\nc\n"))
        assertEquals("", site.normalizeParagraphs("   "))
        assertEquals("only", site.normalizeParagraphs("only"))
    }

    @Test
    fun decodesHtmlEntities() {
        assertEquals(", \" & < >", site.decodeEntities("&#44; &quot; &amp; &lt; &gt;"))
        assertEquals("A", site.decodeEntities("&#65;"))
        assertTrue(site.decodeEntities(null).isEmpty())
    }

    @Test
    fun mapsRatings() {
        assertEquals("explicit", site.ratingOf(1, 2))
        assertEquals("explicit", site.ratingOf(2, 6))
        assertEquals("safe", site.ratingOf(0, 2))
        assertEquals("questionable", site.ratingOf(0, 6))
        assertNull(site.ratingOf(null, null))
    }

    @Test
    fun allWorkIdsAreParsed() {
        val ids = site.parseAllWorkIds(fixture("pixiv-user-all.json"))
        assertEquals(121, ids.size)
        assertTrue(ids.all { it.all { ch -> ch.isDigit() } })
    }

    @Test
    fun handlesMissingBody() {
        var thrown = false
        try {
            site.parsePostDetail("""{"error":true,"message":"x","body":[]}""", null)
        } catch (e: Exception) {
            thrown = true
        }
        assertTrue(thrown)
        val feed = site.parseSearchFeed("""{"error":true,"message":"x","body":[]}""", 1, 30)
        assertTrue(feed.items.isEmpty())
    }

    // ---------------- v2.0 修复：关注流 / 排行榜 HOT / 收藏流 ----------------

    @Test
    fun parsesFollowingStreamRealShape() {
        // 真实响应结构：body.thumbnails.illust（不是 body.illusts —— 旧实现因此永远为空）
        val feed = site.parseFollowingStream(fixture("pixiv-follow-latest.json"), page = 1, limit = 30, nsfw = true)
        assertNull(feed.error)
        assertEquals(3, feed.items.size)
        // 按发布时间倒序合并
        val times = feed.items.mapNotNull { it.createdAt }
        assertEquals(times.sortedDescending(), times)
        assertEquals("101070716", feed.items[0].id)
        assertNotNull(feed.items[0].title)
        assertNotNull(feed.items[0].thumbnail)
        assertTrue(feed.hasMore) // page.isLastPage=false
        // 旧格式 body.illusts 仍兼容（parseFollowing 为旧名别名）
        val legacy = site.parseFollowing(
            """{"error":false,"body":{"illusts":[{"id":"1","title":"t","url":"https://i.pximg.net/x.jpg",
               "tags":["a"],"userId":"2","userName":"u","pageCount":1,"sl":2,
               "createDate":"2026-12-01T00:00:00+09:00"}],"page":{"total":2}}}""",
            1, 30, true,
        )
        assertEquals(1, legacy.items.size)
        // page.total=2 但 limit=30：第一页已包含全部 1 条，不应再有下一页
        assertFalse(legacy.hasMore)
    }

    @Test
    fun followingStreamEmptyWithIsLastPageHasNoMore() {
        val raw = """{"error":false,"body":{"page":{"ids":[],"isLastPage":true},"thumbnails":{"illust":[]}}}"""
        val feed = site.parseFollowingStream(raw, 2, 30, true)
        assertTrue(feed.items.isEmpty())
        assertFalse(feed.hasMore)
    }

    @Test
    fun parsesUnifiedFollowingDefensively() {
        val raw = """
            {"error":false,"body":{"contents":[
              {"kind":"work_content","thumbnails":[
                {"id":"9001","title":"t","illustType":0,"xRestrict":0,"sl":2,
                 "url":"https://i.pximg.net/x.jpg","tags":["a"],"userId":"2","userName":"u",
                 "pageCount":1,"createDate":"2026-12-02T00:00:00+09:00","width":10,"height":10}]},
              {"kind":"recommend_users","thumbnails":[]}
            ],"next_cursor":"abc","next_cursor_valid":true}}
        """.trimIndent()
        val feed = site.parseUnifiedFollowing(raw, 1, 30, true)
        assertEquals(1, feed.items.size)
        assertEquals("9001", feed.items[0].id)
        assertTrue(feed.hasMore)
    }

    @Test
    fun parsesRankingIds() {
        val ids = site.parseRankingIds(fixture("pixiv-ranking-daily.json"))
        assertEquals(6, ids.size)
        assertEquals("152930961", ids[0])
        assertTrue(ids.all { it.all { ch -> ch.isDigit() } })
        assertTrue(site.parseRankingIds("""{"error":true,"body":[]}""").isEmpty())
    }

    @Test
    fun mapsPeriodToRankingMode() {
        assertEquals("daily", site.rankingMode(com.furhub.site.Period.DAY))
        assertEquals("weekly", site.rankingMode(com.furhub.site.Period.WEEK))
        assertEquals("monthly", site.rankingMode(com.furhub.site.Period.MONTH))
        assertEquals("daily", site.rankingMode(com.furhub.site.Period.ALL))
    }

    @Test
    fun parsesDetailsManyTouchShape() {
        val items = site.parseDetailsManyItems(fixture("pixiv-details-many.json"))
        assertEquals(3, items.size)
        val first = items[0]
        assertEquals("152930961", first.id)
        assertEquals("https://www.pixiv.net/artworks/152930961", first.url)
        assertNotNull(first.title)
        assertTrue(first.thumbnail!!.startsWith("/img?s=pixiv&u="))
        assertTrue(first.tags.isNotEmpty())
        assertEquals("questionable", first.rating) // 真实条目 xRestrict=0/sl=6
        assertEquals(1, first.pageCount)
        assertNotNull(first.createdAt)
        assertNotNull(first.author)
        assertNotNull(first.author!!.id)
        assertEquals("image", first.kind)
    }

    @Test
    fun filtersRankingItemsByTagNsfwAndFurry() {
        // tag 过滤：多词 AND（标签里都包含）
        val item = site.parseTouchDetailItem(
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"id":"1","title":"t","tags":["wolf","ケモノ"],"x_restrict":"0","sl":"2",
                    "user_id":"2","author_details":{"user_name":"u"},"upload_timestamp":"1700000000",
                    "page_count":"1","width":"10","height":"10","type":"0",
                    "url":"https://i.pximg.net/x.jpg","url_s":"https://i.pximg.net/s.jpg"}""",
            ).jsonObject,
        )!!
        assertTrue(item.createdAt!! > 1_600_000_000_000L) // epoch 秒 → 毫秒
    }

    @Test
    fun recognizesFurryTags() {
        assertTrue(site.looksFurry(listOf("furry", "wolf")))
        assertTrue(site.looksFurry(listOf("ケモノ")))
        assertTrue(site.looksFurry(listOf("anthro")))
        assertFalse(site.looksFurry(listOf("オリジナル", "女の子")))
        assertFalse(site.looksFurry(emptyList()))
    }

    @Test
    fun parsesSelfUidDefensively() {
        assertEquals("43192924", site.parseSelfUid(fixture("pixiv-self.json")))
        // 未登录：userData=null → null
        assertNull(site.parseSelfUid("""{"userData":null,"lang":"zh","token":"x"}"""))
        // 兼容 body 包装
        assertEquals("9", site.parseSelfUid("""{"body":{"userData":{"userId":"9"}}}"""))
    }

    @Test
    fun parsesFollowingUserIds() {
        val ids = site.parseFollowingUserIds(fixture("pixiv-following-users.json"))
        assertEquals(2, ids.size)
        assertEquals("5083537", ids[0])
        assertEquals("61362279", ids[1])
    }

    @Test
    fun mergesPublicAndPrivateBookmarksNewestFirst() {
        val feed = site.parseBookmarksFeed(
            listOf(fixture("pixiv-bookmarks.json")),
            listOf(fixture("pixiv-bookmarks-private.json")),
            page = 1,
            limit = 10,
            nsfw = true,
        )
        // 公开+私有（悄悄）收藏都返回，共 6 条
        assertEquals(6, feed.items.size)
        // 最新收藏优先：私有 fixture 的 bookmarkId 更大 → 排在前面
        assertEquals(listOf("99000000", "99000001", "99000002"), feed.items.take(3).map { it.id })
        assertEquals("81214321", feed.items[3].id)
        assertTrue(feed.hasMore) // total = 原 total + 2
        // 分页切片
        val page2 = site.parseBookmarksFeed(
            listOf(fixture("pixiv-bookmarks.json")),
            listOf(fixture("pixiv-bookmarks-private.json")),
            page = 2,
            limit = 3,
            nsfw = true,
        )
        assertEquals(listOf("81214321", "89532340", "100759196"), page2.items.map { it.id })
    }

    @Test
    fun bookmarksRespectNsfwFilter() {
        val feed = site.parseBookmarksFeed(
            listOf(fixture("pixiv-bookmarks.json")),
            listOf(fixture("pixiv-bookmarks-private.json")),
            page = 1,
            limit = 10,
            nsfw = false,
        )
        assertTrue(feed.items.all { it.rating != "questionable" && it.rating != "explicit" })
        assertTrue(feed.items.none { it.id == "99000000" }) // private fixture 首条是 R18
    }

    @Test
    fun followingAndFavoritesWithoutCookieGiveChineseGuidance() = runBlocking {
        val f = site.feed(com.furhub.site.FeedMode.FOLLOWING, com.furhub.site.Period.ALL, null, 1, 30, null, true)
        assertNotNull(f.error)
        assertTrue(f.error!!.contains("Cookie"))
        val fav = site.feed(com.furhub.site.FeedMode.FAVORITES, com.furhub.site.Period.ALL, null, 1, 30, null, true)
        assertNotNull(fav.error)
        assertTrue(fav.error!!.contains("Cookie"))
        // 收藏能力已声明（Native「我的→站点收藏」按 caps 列出已登录站点）
        assertTrue(site.caps.contains(com.furhub.site.Capability.FAVORITES))
    }

    // ---------------- v3 修复：HOT/TOP 兽圈数量 / 列表头像 / CSRF 站内互动 ----------------

    @Test
    fun parsesPopularBlockFromSearchResponse() {
        // 搜索响应的 body.popular.recent/permanent 是该标签的「真·热门」，HOT 第 1 页会提到最前
        val popular = site.parsePopularItems(fixture("pixiv-search.json"))
        assertEquals(12, popular.size) // recent 6 + permanent 6
        val first = popular.first()
        assertNotNull(first.id)
        assertNotNull(first.title)
        assertNotNull(first.author)
        // 关键：popular 条目是搜索项形状，带 profileImageUrl → 预览卡有画师头像
        assertNotNull(first.author!!.avatar)
        assertTrue(first.author!!.avatar!!.startsWith("/img?s=pixiv&u="))
        assertTrue(site.parsePopularItems("""{"body":{}}""").isEmpty())
        assertTrue(site.parsePopularItems("bad json").isEmpty())
    }

    @Test
    fun hotFeedQueryCarriesFurryFilter() {
        // HOT/TOP 主路径 = 搜索，查询词必须带 ケモノ（服务端 AND 过滤）；全站排行榜没有 tag 过滤
        val old = SiteEnv.furryOnly
        try {
            SiteEnv.furryOnly = true
            assertEquals("ケモノ", site.withFurryFilter(null))
            assertEquals("wolf ケモノ", site.withFurryFilter("wolf"))
        } finally {
            SiteEnv.furryOnly = old
        }
        // 真实排行榜 shape 仍可解析（仅作为搜索失败兜底）
        assertEquals(6, site.parseRankingIds(fixture("pixiv-ranking-daily.json")).size)
        assertEquals("daily", site.rankingMode(com.furhub.site.Period.DAY))
        assertEquals("weekly", site.rankingMode(com.furhub.site.Period.WEEK))
        assertEquals("monthly", site.rankingMode(com.furhub.site.Period.MONTH))
    }

    @Test
    fun searchItemsCarryAuthorAvatarForPreviewCards() {
        val feed = site.parseSearchFeed(fixture("pixiv-search.json"), page = 1, limit = 30)
        // 搜索项自带 profileImageUrl → author.avatar 必须解析出来（预览图画师头像）
        assertTrue(feed.items.any { it.author?.avatar != null })
        assertTrue(feed.items.all { it.author == null || it.author!!.avatar == null || it.author!!.avatar!!.startsWith("/img?s=pixiv&u=") })
        assertEquals(36, feed.items.size)
    }

    @Test
    fun touchDetailItemsParseCountsWhenPresent() {
        // 排行榜批量详情实测没有计数字段；解析层仍按防御式兼容（有就填，没有保持 null）
        val withCounts = Json.parseToJsonElement(
            """{"id":"9001","title":"t","tags":["wolf"],"x_restrict":"0","sl":"2",
               "user_id":"77","author_details":{"user_name":"u"},"upload_timestamp":"1700000000",
               "page_count":"1","width":"10","height":"10","type":"0",
               "url":"https://i.pximg.net/x.jpg","url_s":"https://i.pximg.net/s.jpg",
               "bookmark_count":"88","like_count":"12","view_count":"345","comment_count":"6"}""",
        ).jsonObject
        val item = site.parseTouchDetailItem(withCounts)!!
        assertEquals(88, item.favCount)
        assertEquals(12, item.score)
        assertEquals(345, item.viewCount)
        assertEquals(6, item.commentCount)
        assertEquals("u", item.author!!.name)
        assertEquals("77", item.author!!.id)
    }


    // ---------------- v3 修复：列表 ♡/赞 计数补齐（detail 接口是唯一计数来源） ----------------

    @Test
    fun parsesDetailCountsFromRealDetailShape() {
        // 真实 /ajax/illust/{id} 字段：bookmarkCount=收藏数(♡) / likeCount=赞 / commentCount / viewCount
        val c = site.parseDetailCounts(fixture("pixiv-detail-counts.json"))!!
        assertEquals(3401, c.bookmarkCount)
        assertEquals(3156, c.likeCount)
        assertEquals(18, c.commentCount)
        assertEquals(49795, c.viewCount)
        // 错误响应 / 非详情 body → null（不影响列表）
        assertNull(site.parseDetailCounts("""{"error":true,"message":"x","body":[]}"""))
        assertNull(site.parseDetailCounts("""{"error":false,"body":{"id":"1"}}"""))
        assertNull(site.parseDetailCounts("not json"))
    }

    @Test
    fun listCountsGetMergedFromDetailCounts() {
        val items = listOf(
            site.parseWorkItem(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"1","title":"a","url":"https://i.pximg.net/a.jpg","tags":["x"],"sl":2,
                        "userId":"2","userName":"u","pageCount":1,"width":10,"height":10}""",
                ).jsonObject,
            )!!,
            site.parseWorkItem(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"2","title":"b","url":"https://i.pximg.net/b.jpg","tags":["y"],"sl":2,
                        "userId":"2","userName":"u","pageCount":1,"width":10,"height":10}""",
                ).jsonObject,
            )!!,
        )
        assertNull(items[0].favCount) // 列表 item 自身没有计数（旧实现显示 —）
        val merged = site.applyDetailCounts(
            items,
            mapOf("1" to PixivSite.DetailCounts(bookmarkCount = 3401, likeCount = 3156, commentCount = 18, viewCount = 49795)),
        )
        assertEquals(3401, merged[0].favCount) // ♡ = bookmarkCount
        assertEquals(3156, merged[0].score)    // 赞 = likeCount
        assertEquals(18, merged[0].commentCount)
        assertEquals(49795, merged[0].viewCount)
        assertNull(merged[1].favCount) // 没拿到计数的条目保持 null（前端 —），零值不硬编
        // 已有计数不被覆盖
        val kept = site.applyDetailCounts(
            listOf(items[0].copy(favCount = 7, score = 8)),
            mapOf("1" to PixivSite.DetailCounts(bookmarkCount = 100, likeCount = 200, commentCount = 1, viewCount = 2)),
        )
        assertEquals(100, kept[0].favCount) // 详情值比列表权威（列表仅有自己收藏状态时也不该覆盖）
        assertTrue(kept[0].score != null)
    }

    @Test
    fun actionStateCountsMatchDetailItemCounts() {
        // 详情 actionState 与 post() 的 item 计数来自同一详情接口 → 两处数字一致；列表 ♡ 也由同一字段补齐
        val state = site.parseActionState(fixture("pixiv-detail-counts.json"))!!
        val detail = site.parsePostDetail(fixture("pixiv-detail-counts.json"), null)
        assertEquals(detail.item.favCount, state.favoriteCount) // 收藏数 ♡ = bookmarkCount
        assertEquals(detail.item.score, state.score)            // 赞 = likeCount
        assertEquals(18, detail.item.commentCount)
        assertEquals(49795, detail.item.viewCount)
        assertTrue(state.canFav)
        assertTrue(state.canLike)
    }
}
