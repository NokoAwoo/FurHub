// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.ApiException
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

/**
 * Furbooru（TBIB，tbib.org，Gelbooru 0.2）解析层测试。
 * fixtures 全部来自 2026-12 真实响应（dapi XML / 详情页 HTML / 收藏页 HTML / autocomplete）。
 */
class TbibSiteTest {
    private val site = TbibSite()

    private fun fixture(name: String): String =
        this::class.java.getResourceAsStream("/fixtures/$name")
            ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: error("fixture 缺失: $name")

    // ---------------------------------------------------------------- feed

    @Test
    fun parsesDapiPostsXml() {
        val items = site.parsePosts(fixture("tbib-posts.xml"))
        assertEquals(3, items.size)
        val first = items[0]
        assertEquals("tbib", first.site)
        assertEquals("29068005", first.id)
        assertEquals("https://tbib.org/index.php?page=post&s=view&id=29068005", first.url)
        assertEquals(1000, first.width)
        assertEquals(1200, first.height)
        assertEquals("questionable", first.rating)
        assertEquals(0, first.score)
        assertEquals(1, first.pageCount)
        assertEquals("image", first.kind)
        assertNotNull(first.createdAt)
        assertTrue(first.tags.contains("alien"))
        // 图片走统一 /img 代理；缩略图用 preview_url，预览图用 sample_url
        assertTrue(first.thumbnail!!.startsWith("/img?s=tbib&u="))
        assertTrue(first.thumbnail!!.contains("thumbnails"))
        assertTrue(first.preview!!.startsWith("/img?s=tbib&u="))
        // 列表 tags 无分类 → 作者只能在详情页解析（author=null）
        assertNull(first.author)
    }

    @Test
    fun parsesSinglePostAndMeta() {
        val raw = fixture("tbib-post-single.xml")
        val items = site.parsePosts(raw)
        assertEquals(1, items.size)
        val item = items[0]
        assertEquals("6524142", item.id)
        assertEquals(13, item.score)
        assertEquals("explicit", item.rating)
        assertEquals(750, item.width)
        assertEquals(791, item.height)
        // created_at "Wed Feb 07 04:29:09 +0100 2018" == change 1517974149
        assertEquals(1517974149000L, item.createdAt)
        assertTrue(item.tags.contains("anthro"))
        // png 原图/样例都是 images 路径
        assertNotNull(site.parsePostFileUrl(raw))
        assertTrue(site.parsePostFileUrl(raw)!!.contains("/images/6011/"))
        // 来源（source 属性里是多条 URL，xml entity 已解码）
        assertTrue(site.parseSources(raw).any { it.contains("inkbunny.net") })
        assertFalse(site.parseHasComments(raw))
        assertEquals(1, site.parsePosts(raw).size) // count 属性
    }

    @Test
    fun parsesPostCountAndMissingFieldsDefensively() {
        assertEquals(19849968, parseCount(fixture("tbib-posts.xml")) ?: -1)
        assertTrue(site.parsePosts("not xml").isEmpty())
        assertTrue(site.parsePosts("""<posts count="0"><post/></posts>""").isEmpty())
    }

    private fun parseCount(raw: String): Int? {
        val m = Regex("""<posts[^>]*count="(\d+)"""").find(raw) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    @Test
    fun buildsTagQueriesForSortAndNsfw() {
        // HOT/TOP：站点无时间热度维度 → 最高分
        assertEquals("wolf sort:score:desc", site.buildTagQuery("wolf", "sort:score:desc", nsfw = true))
        // NEW：默认排序（id desc = 最新发布），不额外加 sort
        assertEquals("wolf", site.buildTagQuery("wolf", null, nsfw = true))
        // 未开 NSFW：加 rating:safe（实测该站 rating:safe 只返回 s 级）
        assertEquals("sort:score:desc rating:safe", site.buildTagQuery(null, "sort:score:desc", nsfw = false))
        assertEquals("rating:safe", site.buildTagQuery(null, null, nsfw = false))
        // search 排序映射
        assertEquals("sort:score:desc", site.searchOrderTag(SearchOrder.POPULAR))
        assertNull(site.searchOrderTag(SearchOrder.NEW))
        assertNull(site.searchOrderTag(SearchOrder.RELEVANCE))
    }

    // ---------------------------------------------------------------- tags

    @Test
    fun parsesTagInfo() {
        // 真实 tag api 响应（合并 wolf=通用标签 + norithics=画师标签）
        val first = site.parseTagInfo(fixture("tbib-tags.xml"))!!
        assertTrue(first.found)
        assertEquals("wolf", first.name)
        assertEquals(0, first.type)
        assertEquals(439436, first.count)

        val artist = site.parseTagInfo("""<tags><tag type="1" count="1258" name="norithics"/></tags>""")!!
        assertEquals(1, artist.type) // type=1 = artist
        assertEquals(1258, artist.count)
        assertNull(site.parseTagInfo("<tags/>"))
    }

    @Test
    fun parsesAutocomplete() {
        val tags = site.parseTagSuggest(fixture("tbib-autocomplete.json"))
        assertEquals(10, tags.size)
        assertEquals("wolf", tags[0].name)
        assertEquals(439436, tags[0].count)
        // label 里的 HTML entity 要解码（value 是可用标签名）
        assertTrue(tags.any { it.name == "wolf_o'donnell" })
        assertTrue(tags.all { it.name.isNotBlank() })
    }

    // ------------------------------------------------------------- artwork

    @Test
    fun parsesArtistTagsFromViewHtml() {
        val artists = site.parseArtistTags(fixture("tbib-view.html"))
        assertEquals(listOf("norithics"), artists)
        // 只有 tag-type-artist 会被当成画师，general 标签不会
        assertFalse(artists.contains("2023"))
        assertTrue(site.parseArtistTags("<html><body></body></html>").isEmpty())
    }

    // ----------------------------------------------------------- favorites

    @Test
    fun parsesFavoritesPage() {
        val feed = site.parseFavoritesPage(fixture("tbib-favorites.html"), page = 1, limit = 30, nsfw = true)
        assertEquals(2, feed.items.size)
        assertEquals("29067975", feed.items[0].id)
        assertEquals("6524142", feed.items[1].id)
        assertEquals("questionable", feed.items[0].rating)
        assertEquals("explicit", feed.items[1].rating)
        assertEquals(13, feed.items[1].score)
        assertTrue(feed.items[0].tags.contains("norithics"))
        assertTrue(feed.items[0].thumbnail!!.startsWith("/img?s=tbib&u="))
        assertTrue(feed.items[0].url.contains("s=view&id=29067975"))
        // 收藏页 JS 元数据带上传者昵称 → 预览卡作者名
        assertNotNull(feed.items[0].author)
        assertFalse(feed.hasMore)
    }

    @Test
    fun favoritesRespectNsfwFilter() {
        val all = site.parseFavoritesPage(fixture("tbib-favorites.html"), 1, 30, nsfw = true)
        assertEquals(2, all.items.size)
        val safe = site.parseFavoritesPage(fixture("tbib-favorites.html"), 1, 30, nsfw = false)
        assertTrue(safe.items.isEmpty()) // 两条都是 questionable/explicit
    }

    @Test
    fun parsesFavoriteStateFromFavoritesPage() {
        val html = fixture("tbib-favorites.html")
        // 命中 → 已收藏；未命中且本页未满 50 → 确定没收藏
        assertEquals(true, site.parseFavoriteState(html, "29067975"))
        assertEquals(true, site.parseFavoriteState(html, "6524142"))
        assertEquals(false, site.parseFavoriteState(html, "123456"))
        // 页面里解析出的收藏 id（按页面顺序）
        assertEquals(listOf("29067975", "6524142"), site.parsedFavoriteIds(html))
        // 空页面（用户没有收藏）→ 确定未收藏；完全没拿到页面 → 未知(null)
        assertEquals(false, site.parseFavoriteState("<html><body></body></html>", "1"))
        assertNull(site.parseFavoriteState("", "1"))
    }

    @Test
    fun favoriteStateOnFullPageIsUnknownWhenNotFound() {
        // 第 1 页已满 50 条且没命中 → 不能误判「未收藏」（可能在第 2 页），返回 null
        val rows = (1..50).joinToString("") { i ->
            "posts[$i] = {'tags':'wolf'.split(/ /g), 'rating':'Safe', 'score':0, 'user':'u'}"
        }
        val html = "<html><body>$rows</body></html>"
        assertEquals(50, site.parsedFavoriteIds(html).size)
        assertEquals(true, site.parseFavoriteState(html, "7"))
        assertNull(site.parseFavoriteState(html, "999"))
    }

    @Test
    fun anonymousActionStateShowsFavoriteButtonWithoutNetwork() = runBlocking {
        // 未登录：不发网络请求，立即返回 canFav=true（点按弹中文登录引导），投票不可用
        val st = site.actionState("6524142", null)
        assertNotNull(st)
        assertEquals("tbib", st!!.site)
        assertEquals("6524142", st.id)
        assertNull(st.faved)
        assertTrue(st.canFav)
        assertFalse(st.canVote)
        assertFalse(st.canVoteDown)
        assertFalse(st.canFollow)
        assertFalse(st.canLike)
        assertNull(site.actionState("", null))
    }

    // ---------------------------------------------------------------- auth

    @Test
    fun parsesUidAndLoggedInMarkers(): Unit = runBlocking {
        assertEquals("103259", site.parseUidFromCookie("user_id=103259; pass_hash=deadbeef"))
        assertEquals("103259", site.parseUidFromCookie("pass_hash=x; user_id=103259"))
        assertNull(site.parseUidFromCookie("pass_hash=deadbeef"))
        assertFalse(site.validate(SiteAuth(cookie = "")))
        // 真实登录后 account home（含 Logout / You have mail）判定为已登录
        assertTrue(site.isLoggedInHtml(fixture("tbib-account-home.html")))
        assertFalse(site.isLoggedInHtml("<h2>You are not logged in.</h2>"))
    }

    @Test
    fun normalizesTagsAndIds() {
        assertEquals("wolf solo", site.normalizeTag(" wolf solo "))
        assertEquals("norithics", site.normalizeArtist("artist:norithics"))
        assertEquals("norithics", site.normalizeArtist("norithics"))
        assertEquals("norithics", site.normalizeArtist("https://tbib.org/index.php?page=post&s=list&tags=norithics"))
        assertEquals("6524142", site.extractPostId("6524142"))
        assertEquals("6524142", site.extractPostId("https://tbib.org/index.php?page=post&s=view&id=6524142"))
        assertNull(site.extractPostId(""))
    }

    @Test
    fun mapsRatings() {
        assertEquals("safe", site.mapRating("s"))
        assertEquals("questionable", site.mapRating("q"))
        assertEquals("explicit", site.mapRating("e"))
        assertEquals("safe", site.mapRating("Safe"))
        assertEquals("explicit", site.mapRating("Explicit"))
        assertNull(site.mapRating(null))
    }

    // ------------------------------------------------------ caps / guidance

    @Test
    fun siteInfoDeclaresCapabilitiesAndLoginModes() {
        assertEquals("tbib", site.id)
        assertEquals("Furbooru", site.name)
        assertNotNull(site.color)
        val caps = site.caps
        assertTrue(caps.contains(com.furhub.site.Capability.SEARCH))
        assertTrue(caps.contains(com.furhub.site.Capability.HOT))
        assertTrue(caps.contains(com.furhub.site.Capability.NEW))
        assertTrue(caps.contains(com.furhub.site.Capability.TOP))
        assertTrue(caps.contains(com.furhub.site.Capability.ARTIST))
        assertTrue(caps.contains(com.furhub.site.Capability.TAGS))
        assertTrue(caps.contains(com.furhub.site.Capability.FAVORITES))
        assertTrue(caps.contains(com.furhub.site.Capability.LOGIN_PASSWORD))
        assertTrue(caps.contains(com.furhub.site.Capability.LOGIN_COOKIE))
        // 没有投票/关注/API Key 能力
        assertFalse(caps.contains(com.furhub.site.Capability.APIKEY))
        assertFalse(caps.contains(com.furhub.site.Capability.FOLLOWING))
        assertEquals(setOf("password", "cookie"), site.loginModes)
        assertFalse(site.isGeneral)
        assertFalse(site.requiresAuthForNsfw)
    }

    @Test
    fun favoritesWithoutLoginGivesChineseGuidance() = runBlocking {
        val feed = site.feed(FeedMode.FAVORITES, Period.ALL, null, 1, 30, null, true)
        assertEquals("tbib", feed.site)
        assertTrue(feed.items.isEmpty())
        assertNotNull(feed.error)
        assertTrue(feed.error!!.contains("登录"))
    }

    @Test
    fun followingIsNotSupported() = runBlocking {
        val feed = site.feed(FeedMode.FOLLOWING, Period.ALL, null, 1, 30, null, true)
        assertTrue(feed.items.isEmpty())
        assertNotNull(feed.error)
        assertTrue(feed.error!!.contains("关注"))
    }

    @Test
    fun interactWithoutCookieThrowsUnauthorizedWithoutNetwork() = runBlocking {
        val codes = mutableListOf<String>()
        for (action in listOf("fav_add", "fav_remove")) {
            try {
                site.interact("6524142", action, null)
            } catch (e: ApiException) {
                codes += e.code
            }
        }
        assertEquals(listOf("unauthorized", "unauthorized"), codes)
        // 投票/关注类操作明确不支持
        var unsupported: String? = null
        try {
            site.interact("6524142", "vote_up", SiteAuth(cookie = "user_id=1; pass_hash=x"))
        } catch (e: ApiException) {
            unsupported = e.code
        }
        assertEquals("unsupported", unsupported)
    }
}
