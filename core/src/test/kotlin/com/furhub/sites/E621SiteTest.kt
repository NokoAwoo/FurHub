// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.SiteAuth
import com.furhub.site.FeedMode
import com.furhub.site.Period
import com.furhub.site.SearchOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** e621 解析层测试：只用 docs/site-research/fixtures 的真实响应，不依赖网络。 */
class E621SiteTest {
    private val site = E621Site()

    private fun fixture(name: String): String =
        this::class.java.getResourceAsStream("/fixtures/$name")
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("fixture 缺失: $name")

    @Test
    fun parsesPostList() {
        val items = site.parsePosts(fixture("e621-posts.json"))
        assertEquals(3, items.size)
        val first = items[0]
        assertEquals("e621", first.site)
        assertEquals("6914768", first.id)
        assertEquals("https://e621.net/posts/6914768", first.url)
        assertEquals("explicit", first.rating)
        assertEquals("image", first.kind)
        assertEquals(1, first.pageCount)
        assertNotNull(first.createdAt)
        assertNotNull(first.thumbnail)
        assertTrue(first.thumbnail!!.startsWith("/img?s=e621&u="))
        assertNotNull(first.preview)
        assertTrue(first.tags.isNotEmpty())
        assertTrue(first.tags.contains("anthro"))
        assertNotNull(first.author)
        assertEquals(items[1].rating, "questionable")
        assertEquals(items[2].rating, "safe")
    }

    @Test
    fun detectsVideoPosts() {
        val items = site.parsePosts(fixture("e621-search-score.json"))
        assertEquals(3, items.size)
        val video = items.first { it.id == "2976753" }
        assertEquals("video", video.kind)
        assertEquals("safe", video.rating)
        assertNotNull(video.thumbnail)
    }

    @Test
    fun parsesVideoDetailWithNullMediaGracefully() {
        val detail = site.parsePostDetail(fixture("e621-detail.json"), fixture("e621-comments.json"))
        assertEquals("5865715", detail.item.id)
        assertEquals("video", detail.item.kind)
        // 该 post 在实测响应里所有媒体 URL 为 null：不能崩，images 允许为空
        assertTrue(detail.images.isEmpty())
        assertNotNull(detail.descriptionText)
        assertTrue(detail.descriptionText!!.isNotBlank())
        assertEquals(8, detail.sources.size)
        assertTrue(detail.sources.any { it.contains("https://") })
        assertEquals(10, detail.comments.size)
        // 评论按时间升序
        val times = detail.comments.mapNotNull { it.createdAt }
        assertEquals(times.sorted(), times)
        assertTrue(detail.comments.all { it.text.isNotBlank() })
        assertNotNull(detail.item.author)
    }

    @Test
    fun fillsDetailStatsFromApiValues() {
        val detail = site.parsePostDetail(fixture("e621-detail.json"), null)
        assertEquals(356, detail.item.commentCount) // stats.comment_count
        assertEquals(27109, detail.item.score)      // stats.score.total（fixture 2026-12-09 实测）
        assertEquals(48915, detail.item.favCount)   // stats.fav_count
        assertNull(detail.item.viewCount)           // e621 没有浏览数
        assertEquals(1920, detail.item.width)
        assertEquals(1080, detail.item.height)
    }

    @Test
    fun parsesNormalDetail() {
        val detail = site.parsePostDetail(fixture("e621-detail-new.json"), null)
        assertEquals("6914768", detail.item.id)
        assertEquals(1, detail.images.size)
        val img = detail.images[0]
        assertTrue(img.full.startsWith("/img?s=e621&u="))
        assertNotNull(img.width)
        assertNotNull(img.height)
        assertTrue(img.full.contains("static1.e621.net".replace(".", "%2E"))
            || img.full.contains("static1.e621.net"))
    }

    @Test
    fun parsesComments() {
        val comments = site.parseComments(fixture("e621-comments.json"))
        assertEquals(10, comments.size)
        assertTrue(comments[0].id.isNotBlank())
        assertNotNull(comments[0].author)
        assertNotNull(comments[0].author!!.name)
        assertFalse(comments[0].text.isBlank())
        val times = comments.mapNotNull { it.createdAt }
        assertEquals(times.sorted(), times)
    }

    @Test
    fun parsesActionStateFromStats() {
        val state = site.parseActionState(fixture("e621-detail.json"), "5865715")
        assertEquals("e621", state.site)
        assertEquals("5865715", state.id)
        assertEquals(false, state.faved)
        assertEquals(0, state.vote)
        assertEquals(48915, state.favoriteCount)
        assertEquals(27109, state.score)
        assertTrue(state.canFav)
        assertTrue(state.canVote)
        assertTrue(state.canVoteDown)
        assertFalse(state.canFollow)
        assertFalse(state.canLike)
    }

    @Test
    fun buildsActionCalls() {
        val favAdd = site.buildActionCall("fav_add", "123")
        assertEquals("POST", favAdd.method)
        assertEquals("https://e621.net/favorites.json", favAdd.url)
        assertEquals("123", favAdd.form["post_id"])

        val favRemove = site.buildActionCall("fav_remove", "123")
        assertEquals("DELETE", favRemove.method)
        assertEquals("https://e621.net/favorites/123.json", favRemove.url)
        assertTrue(favRemove.form.isEmpty())

        val up = site.buildActionCall("vote_up", "123")
        assertEquals("POST", up.method)
        assertEquals("https://e621.net/posts/123/votes.json", up.url)
        assertEquals("1", up.form["score"])
        assertEquals("-1", site.buildActionCall("vote_down", "123").form["score"])
        assertEquals("0", site.buildActionCall("unvote", "123").form["score"])

        var thrown = false
        try {
            site.buildActionCall("like", "123")
        } catch (e: com.furhub.core.ApiException) {
            thrown = true
            assertEquals("unsupported", e.code)
        }
        assertTrue(thrown)
    }

    @Test
    fun interactWithoutAuthThrowsUnauthorized() = runBlocking {
        var code: String? = null
        try {
            site.interact("6914768", "fav_add", null)
        } catch (e: com.furhub.core.ApiException) {
            code = e.code
        }
        assertEquals("unauthorized", code)
    }

    @Test
    fun cleansWikiBioFragments() {
        val raw = "[thumb]12345[/thumb]\n\nHello  world.\n\n\nthumb #98765 stray and #1234567\n\nReal bio text."
        val bio = site.cleanWikiBio(raw)!!
        assertFalse(bio.contains("thumb"))
        assertFalse(bio.contains("#1234567"))
        assertTrue(bio.contains("Real bio text"))
        assertFalse(bio.contains("\n\n\n"))
        assertTrue(bio.contains("Hello world"))
    }

    @Test
    fun parsesUploaderAvatar() {
        assertEquals(1745839L, site.parseUserAvatarId(fixture("e621-user.json")))
        assertNull(site.parseUserAvatarId("""{"id":1,"name":"x","avatar_id":null}"""))
        val preview = site.parsePostPreviewUrl(fixture("e621-avatar-post.json"))
        assertNotNull(preview)
        assertTrue(preview!!.startsWith("https://static1.e621.net/data/preview/"))
    }

    @Test
    fun prefersMp4ForVideoAndWebpSample() {
        val videoJson = """{"id": 1, "created_at": "2026-12-09T00:00:00Z", "rating": "e",
          "tags": ["x"], "uploader_id": 9, "uploader_name": "u",
          "stats": {"score": {"up":1,"down":0,"total":1}, "fav_count": 2, "is_favorited": false, "vote": 0, "comment_count": 0},
          "files": {"meta": {"ext": "webm", "size": 1, "duration": 12.5, "has_sample": true},
            "original": {"width": 1920, "height": 1080, "url": "https://static1.e621.net/data/a.webm"},
            "preview": {"width": 256, "height": 256, "jpg": "https://static1.e621.net/data/preview/a.jpg", "webp": "https://static1.e621.net/data/preview/a.webp"},
            "sample": {"width": 850, "height": 850, "jpg": "https://static1.e621.net/data/sample/a.jpg", "webp": "https://static1.e621.net/data/sample/a.webp"},
            "video": {"has": true,
              "original": {"url": "https://static1.e621.net/data/a.webm", "fps": 24, "codec": "vp9", "size": 1, "width": 1920, "height": 1080},
              "variants": {"mp4": {"url": "https://static1.e621.net/data/a.mp4", "fps": 24, "codec": "avc", "size": 1, "width": 1920, "height": 1080}}}},
          "has": {"parent": false, "children": false}, "relationships": {"parent_id": null, "children": []},
          "flags": {"deleted": false}, "description": "", "sources": []}"""
        val detail = site.parsePostDetail(videoJson, null)
        assertEquals("video", detail.item.kind)
        assertEquals(1, detail.images.size)
        // 视频优先 mp4 variants（WebView 兼容）
        assertTrue(detail.images[0].full.contains("a.mp4"))
        // 详情缩略优先 webp
        assertTrue(detail.images[0].sample!!.contains("a.webp"))
    }

    @Test
    fun parsesTagSuggestions() {
        val tags = site.parseTagsSuggest(fixture("e621-autocomplete.json"))
        assertEquals(10, tags.size)
        assertEquals("wolf", tags[0].name)
        assertEquals(431960, tags[0].count)
        assertTrue(tags.all { it.name.isNotBlank() })
    }

    @Test
    fun parsesWikiBio() {
        val bio = site.parseWikiBody(fixture("e621-wiki.json"))
        assertNotNull(bio)
        assertTrue(bio!!.contains("Furry")) // 正文
        assertFalse(bio.contains("[section=")) // dtext section 标签已剥离
        assertFalse(bio.contains("[/section]"))
    }

    @Test
    fun parsesTagListShapes() {
        val tags = site.parseTagsSuggest("""{"tags":[{"name":"wolf","post_count":42}]}""")
        assertEquals(1, tags.size)
        assertEquals(42, tags[0].count)
    }

    @Test
    fun buildsFeedQueries() {
        val hot = site.buildFeedQuery(FeedMode.HOT, Period.WEEK, null, nsfw = false)
        assertTrue(hot.contains("order:hotness"))
        assertTrue(hot.contains("date:"))
        assertTrue(hot.contains("rating:s"))

        val top = site.buildFeedQuery(FeedMode.TOP, Period.ALL, "wolf", nsfw = true)
        assertTrue(top.contains("order:score"))
        assertTrue(top.contains("wolf"))
        assertFalse(top.contains("rating:s"))
        assertFalse(top.contains("date:"))

        val new = site.buildFeedQuery(FeedMode.NEW, Period.DAY, null, nsfw = true)
        assertTrue(new.contains("order:date"))
        assertTrue(new.contains("date:"))
    }

    @Test
    fun buildsBasicAuthHeaderOnlyWhenCredentialsPresent() {
        val withAuth = site.authHeaders(SiteAuth(username = "user", apiKey = "key"))
        assertTrue(withAuth.containsKey("Authorization"))
        assertTrue(withAuth["Authorization"]!!.startsWith("Basic "))
        // base64("user:key") == dXNlcjprZXk=
        assertEquals("Basic dXNlcjprZXk=", withAuth["Authorization"])

        assertFalse(site.authHeaders(null).containsKey("Authorization"))
        assertFalse(site.authHeaders(SiteAuth(username = "only-user")).containsKey("Authorization"))
    }

    @Test
    fun capsIncludeFollowing() {
        assertTrue(site.caps.contains(com.furhub.site.Capability.FOLLOWING))
        assertTrue(site.caps.contains(com.furhub.site.Capability.APIKEY))
    }

    @Test
    fun parsesTagSubscriptions() {
        val subs = site.parseSubscriptions(fixture("e621-tag-subscriptions.json"))
        assertEquals(3, subs.size)
        assertEquals("15873", subs[0].id)
        assertEquals("wolfblade_(artist)", subs[0].tagName)
        assertEquals("dragon", subs[2].tagName)
        // 防御式：对象包装 / name 字段
        val wrapped = site.parseSubscriptions("""{"tag_subscriptions":[{"id":9,"name":"fox_(artist)"}]}""")
        assertEquals(1, wrapped.size)
        assertEquals("fox_(artist)", wrapped[0].tagName)
    }

    @Test
    fun parsesSubscribeOutcome() {
        val outcome = site.parseSubscribeOutcome(fixture("e621-tag-subscription-create.json"))
        assertEquals(listOf("comifur_(artist)"), outcome.addedTags)
        assertEquals(1, outcome.skipped.size)
        assertEquals("zzz_not_a_tag_(artist)", outcome.skipped[0].first)
        assertEquals("does not exist", outcome.skipped[0].second)
    }

    @Test
    fun buildsFollowCandidates() {
        assertEquals(listOf("wolfblade_(artist)", "wolfblade"), site.followCandidates("wolfblade"))
        assertEquals(listOf("wolfblade_(artist)"), site.followCandidates("wolfblade_(artist)"))
        assertEquals(listOf("fox_blade_(artist)", "fox_blade"), site.followCandidates("artist:Fox Blade"))
        assertEquals(
            listOf("wolfblade_(artist)", "wolfblade"),
            site.followCandidates("https://e621.net/posts?tags=wolfblade"),
        )
        assertTrue(site.followCandidates("  ").isEmpty())
    }

    @Test
    fun matchesSubscriptionsToArtist() {
        val subs = site.parseSubscriptions(fixture("e621-tag-subscriptions.json"))
        assertEquals("15873", site.matchSubscription(subs, "wolfblade")?.id)
        assertEquals("15873", site.matchSubscription(subs, "wolfblade_(artist)")?.id)
        assertEquals("15873", site.matchSubscription(subs, "Wolfblade_(Artist)")?.id)
        assertNull(site.matchSubscription(subs, "zackary"))
        assertEquals("15874", site.matchSubscription(subs, "zackary911")?.id)
    }

    @Test
    fun distinguishesPostRefFromArtistName() {
        assertTrue(site.isPostRef("6914768"))
        assertTrue(site.isPostRef("https://e621.net/posts/6914768"))
        assertTrue(site.isPostRef("post_id=6914768"))
        assertFalse(site.isPostRef("wolfblade"))
        assertFalse(site.isPostRef("artist:wolfblade"))
    }

    @Test
    fun buildsSubscriptionsQuery() {
        assertEquals("search:subscriptions order:date", site.buildSubscriptionsQuery(nsfw = true))
        assertEquals("search:subscriptions order:date rating:s", site.buildSubscriptionsQuery(nsfw = false))
    }

    @Test
    fun artistFollowStateWithoutAuthIsNull() = runBlocking {
        // 未配置 API Key → null（前端引导登录）；不产生网络请求
        assertNull(site.actionState("wolfblade", null))
        assertNull(site.actionState("wolfblade_(artist)", SiteAuth(username = "u")))
    }

    @Test
    fun followingFeedWithoutAuthReturnsGuidance() = runBlocking {
        val feed = site.feed(com.furhub.site.FeedMode.FOLLOWING, com.furhub.site.Period.WEEK, null, 1, 10, null, true)
        assertEquals("e621", feed.site)
        assertNotNull(feed.error)
        assertTrue(feed.error!!.contains("API Key"))
        assertTrue(feed.items.isEmpty())
    }

    @Test
    fun followWithoutAuthThrowsUnauthorized() = runBlocking {
        var code: String? = null
        try {
            site.interact("wolfblade", "follow", null)
        } catch (e: com.furhub.core.ApiException) {
            code = e.code
        }
        assertEquals("unauthorized", code)
    }

    @Test
    fun parsesArtistRecord() {
        val record = site.parseArtistRecord(fixture("e621-artist-show-or-new.json"))!!
        assertEquals(3171L, record.id)
        assertEquals("wolfblade", record.name)
        assertNull(record.linkedUserId)
        assertEquals(listOf("kuma_kun"), record.otherNames)
        assertNotNull(record.notes)
        assertTrue(record.urls.size >= 10)
        assertTrue(record.urls.any { it.url.contains("furaffinity.net") })
        assertTrue(record.urls.all { it.title.isNotBlank() && it.url.startsWith("http") })
    }

    @Test
    fun parsesSearchSubscriptionsPosts() {
        // 匿名 search:subscriptions 实测返回 []（正常空结果，不是错误）
        assertTrue(site.parsePosts(fixture("e621-search-subscriptions.json")).isEmpty())
    }

    @Test
    fun normalizesArtistTags() {
        assertEquals("Foo_Bar", site.normalizeArtistTag("artist:Foo Bar"))
        assertEquals("wolfblade", site.normalizeArtistTag("wolfblade"))
        assertEquals("zackary911_(artist)", site.normalizeArtistTag(" zackary911_(artist) "))
        assertEquals("", site.normalizeArtistTag("   "))
    }

    @Test
    fun toleratesWrappedPostObjectFormat() {
        val post = fixture("e621-posts.json")
        // 旧格式 {"posts":[...]} 也应能解析
        val items = site.parsePosts("""{"posts":$post}""")
        assertEquals(3, items.size)
        assertNull(items[0].title)
    }

    @Test
    fun extractsIdsFromUrls() {
        // 通过公开 API 的 id 容错不可直接测（private），但 parsePostDetail 会兜底包装格式
        val detail = site.parsePostDetail("""{"post":${fixture("e621-detail-new.json")}}""", null)
        assertEquals("6914768", detail.item.id)
    }

    // ---------------- v2.0 修复：extended tags / 画师作品流 / 收藏流 ----------------

    @Test
    fun parsesExtendedTagsAndArtistAuthor() {
        // 真实响应：/posts.json?...&mode=extended（tags 为分类对象）
        val items = site.parsePosts(fixture("e621-posts-extended.json"))
        assertEquals(2, items.size)
        val first = items[0]
        assertNotNull(first.author)
        // root cause：旧逻辑靠 `_(artist)` 后缀识别画师 → 当前站画师 tag 无后缀，作者退化成了上传者
        assertEquals("wolfblade", first.author!!.name)
        assertEquals("wolfblade", first.author!!.id)
        assertTrue(first.author!!.url!!.contains("tags=wolfblade"))
        // tags 已扁平化，且 artist 分类在最前
        assertTrue(first.tags.contains("wolfblade"))
        assertEquals("wolfblade", first.tags.first())
        // 评论数/收藏数可取；e621 没有浏览数 → null
        assertNotNull(first.commentCount)
        assertNotNull(first.favCount)
        assertNull(first.viewCount)
        assertEquals("explicit", first.rating)
    }

    @Test
    fun parsesFlatTagsInBasicModeStillIdentifiesLegacyArtistSuffix() {
        val o = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":1,"tags":["wolf","foo_(artist)","x"],"uploader_id":9,"uploader_name":"up",
                "stats":{"comment_count":3,"fav_count":4,"score":{"total":5}}}""",
        ).let { it as kotlinx.serialization.json.JsonObject }
        val item = site.parsePost(o)
        assertEquals("foo", item.author!!.name) // 旧式 _(artist) 后缀展示名去掉后缀
        assertEquals("foo_(artist)", item.author!!.id) // id 保留完整 tag，便于导航
        assertEquals(3, item.commentCount)
        assertEquals(4, item.favCount)
        assertEquals(5, item.score)
    }

    @Test
    fun parsesPostTagsBothShapes() {
        val (flat, flatArtists) = site.parsePostTags(
            kotlinx.serialization.json.Json.parseToJsonElement("""["wolf","foo_(artist)"]"""),
        )
        assertEquals(listOf("wolf", "foo_(artist)"), flat)
        assertEquals(listOf("foo_(artist)"), flatArtists)

        val obj = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"general":["wolf"],"artist":["wolfblade"],"character":["digimon_(species)"]}""",
        )
        val (all, artists) = site.parsePostTags(obj)
        assertEquals(listOf("wolfblade", "digimon_(species)", "wolf"), all)
        assertEquals(listOf("wolfblade"), artists)
        assertTrue(site.parsePostTags(null).first.isEmpty())
    }

    @Test
    fun buildsExtendedPostsUrl() {
        val url = site.buildPostsUrl("wolfblade order:date", 2, 30)
        assertTrue(url.startsWith("https://e621.net/posts.json?tags="))
        assertTrue(url.contains("&mode=extended")) // 不加 extended 就拿不到画师分类
        assertTrue(url.contains("&page=2"))
        assertTrue(url.contains("&limit=30"))
    }

    @Test
    fun artistTagCandidatesHandleBothNamingSchemes() {
        assertEquals(listOf("wolfblade", "wolfblade_(artist)"), site.artistTagCandidates("wolfblade"))
        // 旧式后缀输入：先去后缀作为首选，其次保留原输入
        assertEquals(listOf("wolfblade", "wolfblade_(artist)"), site.artistTagCandidates("wolfblade_(artist)"))
        assertEquals(listOf("foo_bar", "foo_bar_(artist)"), site.artistTagCandidates("artist:Foo Bar"))
        assertEquals(
            listOf("wolfblade", "wolfblade_(artist)"),
            site.artistTagCandidates("https://e621.net/posts?tags=wolfblade"),
        )
        assertTrue(site.artistTagCandidates("  ").isEmpty())
        assertEquals("wolfblade", site.artistDisplayName("wolfblade_(artist)"))
        assertEquals("wolfblade", site.artistDisplayName("wolfblade"))
    }

    @Test
    fun normalizesArtistTagFromPastedUrls() {
        assertEquals("wolfblade", site.normalizeArtistTag("https://e621.net/posts?tags=wolfblade"))
        assertEquals("comifur", site.normalizeArtistTag("https://e621.net/posts?tags=comifur%20order%3Adate"))
        assertEquals("123", site.normalizeArtistTag("https://e621.net/posts/123"))
    }

    @Test
    fun parsesUploaderIdFromExtendedDetail() {
        val id = site.parseUploaderId(fixture("e621-detail-new.json"))
        assertNotNull(id)
        assertTrue(id!!.all { it.isDigit() })
        assertNull(site.parseUploaderId("""{"uploader_id":null}"""))
    }

    @Test
    fun favoritesFeedWithoutAuthReturnsGuidance() = runBlocking {
        val feed = site.feed(FeedMode.FAVORITES, Period.ALL, null, 1, 20, null, true)
        assertEquals("e621", feed.site)
        assertTrue(feed.items.isEmpty())
        assertNotNull(feed.error)
        assertTrue(feed.error!!.contains("API Key"))
        // 收藏能力已声明（Native「我的→站点收藏」按 caps 列出站点）
        assertTrue(site.caps.contains(com.furhub.site.Capability.FAVORITES))
    }

    // ---------------- v3 修复：评论楼中楼 / 评论头像 / 列表头像 / 统计补齐 ----------------

    @Test
    fun parsesNestedCommentRepliesFromQuoteBlocks() {
        // 真实响应：e621 comments API 没有 parent_id/reply_to 字段，回复关系靠正文 [quote] 反推。
        // fixture 取真实帖子（/comments.json?search[post_id]=5865715&limit=320）里两棵树 + 一条三层回复链。
        val comments = site.parseComments(fixture("e621-comments-nested.json"))
        assertEquals(25, comments.size)
        val byId = comments.associateBy { it.id }
        // 顶层
        assertEquals(0, byId["9339817"]!!.depth)
        assertNull(byId["9339817"]!!.parentId)
        assertEquals(0, byId["9340317"]!!.depth)
        // 一级回复：引用了 9339817
        assertEquals("9339817", byId["10148324"]!!.parentId)
        assertEquals(1, byId["10148324"]!!.depth)
        // 二级回复：9418005 引用 9417900，9417900 又引用 9339817
        assertEquals("9417900", byId["9418005"]!!.parentId)
        assertEquals(2, byId["9418005"]!!.depth)
        // 三层回复链：9347085(0) → 9348749(1) → 9352411(2) → 9361434(3)
        assertEquals(0, byId["9347085"]!!.depth)
        assertEquals("9347085", byId["9348749"]!!.parentId)
        assertEquals(1, byId["9348749"]!!.depth)
        assertEquals("9348749", byId["9352411"]!!.parentId)
        assertEquals(2, byId["9352411"]!!.depth)
        assertEquals("9352411", byId["9361434"]!!.parentId)
        assertEquals(3, byId["9361434"]!!.depth)
        // 每个 parentId 都能在本页找到（UI 建树不会出现悬空父）
        assertTrue(comments.all { it.parentId == null || byId.containsKey(it.parentId) })
        // 时间升序保持
        val times = comments.mapNotNull { it.createdAt }
        assertEquals(times.sorted(), times)
        // likeCount：e621 评论用 score（正分才映射，负分/0 不填，避免「-9 个赞」）
        assertEquals(542, byId["9339817"]!!.likeCount)
        assertNull(byId["9712233"]!!.likeCount) // score = -1
        assertNull(byId["9353862"]!!.likeCount) // score = 0
        // 头像由 post() 在批量查询后回填，解析层保持 null
        assertNull(byId["10148324"]!!.author!!.avatar)
        assertNotNull(byId["10148324"]!!.author!!.id)
    }

    @Test
    fun parsesUsersAvatarBatch() {
        // 真实响应：GET /users.json?search[id]=<25 个评论者>&limit=100
        val map = site.parseUsersAvatarIds(fixture("e621-users-batch.json"))
        assertEquals(25, map.size)
        assertEquals(5605489L, map[2281083L]) // avatar_id = 头像 post id
        assertEquals(5141498L, map[2103608L])
        assertNull(map[2742527L]) // avatar_id = null
        assertTrue(site.parseUsersAvatarIds("[]").isEmpty())
        assertTrue(site.parseUsersAvatarIds("not json").isEmpty())
    }

    @Test
    fun parsesAvatarPostPreviewsBatch() {
        // 真实响应：GET /posts.json?tags=id:<18 个头像 post id>&limit=100
        val map = site.parseAvatarPostPreviews(fixture("e621-avatar-posts-batch.json"))
        assertEquals(18, map.size)
        val preview = map[5605489L]!!
        assertTrue(preview.startsWith("https://static1.e621.net/data/preview/"))
        assertTrue(preview.endsWith(".jpg") || preview.endsWith(".webp"))
        assertTrue(site.parseAvatarPostPreviews("[]").isEmpty())
    }

    @Test
    fun appliesUploaderAvatarsToListItems() {
        val raw = fixture("e621-posts-extended.json")
        val items = site.parsePosts(raw)
        val uploaders = site.parseUploaderIdsByPost(raw)
        assertEquals(items.size, uploaders.size)
        assertTrue(uploaders.values.all { it > 0 })
        val avatarByUser = uploaders.values.toSet().associateWith { "https://img.example/$it" }
        val enriched = site.applyUploaderAvatars(items, uploaders, avatarByUser)
        assertTrue(enriched.all { it.author?.avatar?.startsWith("https://img.example/") == true })
        // 已有头像不覆盖
        val withAvatar = items.map { it.copy(author = it.author?.copy(avatar = "keep")) }
        assertEquals(withAvatar, site.applyUploaderAvatars(withAvatar, uploaders, avatarByUser))
        // 空映射直接返回原列表
        assertEquals(items, site.applyUploaderAvatars(items, uploaders, emptyMap()))
        assertTrue(site.parseUploaderIdsByPost("[]").isEmpty())
    }

    @Test
    fun listItemsCarryCountsAndNullViewCount() {
        val items = site.parsePosts(fixture("e621-posts-extended.json"))
        val first = items.first()
        assertNotNull(first.commentCount)
        assertNotNull(first.favCount)
        assertNull(first.viewCount) // e621 没有浏览量
    }

    @Test
    fun fillsCommentCountFallbackWhenStatsMissing() {
        // stats 缺失时用实际解析到的评论数兜底（详情页不显示「—」）
        val post = """{"id": 123, "rating": "s", "tags": [], "files": {}}"""
        val detail = site.parsePostDetail(post, fixture("e621-comments.json"))
        assertEquals(10, detail.item.commentCount)
        assertNull(detail.item.viewCount)
    }

}
