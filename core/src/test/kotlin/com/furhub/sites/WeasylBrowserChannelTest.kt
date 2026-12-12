// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.ApiException
import com.furhub.core.Platform
import com.furhub.core.Platforms
import com.furhub.core.SiteAuth
import com.furhub.site.FeedMode
import com.furhub.site.Period
import com.furhub.site.SearchOrder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Weasyl 的 **WebView 取数通道**集成测试：注册一个假 Platform（`browserFetch` 返回真实 fixtures），
 * 验证 `WeasylSite` 的读写都优先走 `Platforms.browserFetch`（真机上是 WebView 的真实 Chrome 指纹），
 * 完全离线、不依赖网络。
 *
 * 真机语义（app2 `WebViewFetcher`）：WebView 里同源 fetch，返回响应 body 文本；
 * Weasyl 的 Cloudflare 按 TLS/HTTP 指纹拦 OkHttp 的问题由该通道绕过（见 docs/site-research/weasyl.md）。
 */
class WeasylBrowserChannelTest {
    /** 单测强制 WebView 通道：默认生产顺序是 OkHttp 主通道 → WebView 兜底（见 WeasylHttpTest）。 */
    private fun site(): WeasylSite = WeasylSite().apply { forceBrowserChannel = true }

    private class Call(val url: String, val method: String, val body: String?, val headers: Map<String, String>)

    private class RoutePlatform(
        val router: (url: String, method: String) -> String?,
    ) : Platform {
        override val dataDir: File = File("/tmp/weasyl-browser-test")
        override val cacheDir: File = File("/tmp/weasyl-browser-test/cache")
        override val versionName: String = "test"
        override val mode: String = "test"
        override fun readAsset(path: String): ByteArray? = null

        val calls = mutableListOf<Call>()

        override suspend fun browserFetch(
            url: String,
            method: String,
            body: String?,
            headers: Map<String, String>,
        ): String? {
            calls.add(Call(url, method, body, headers))
            return router(url, method)
        }
    }

    private fun res(name: String): String {
        val r = javaClass.classLoader.getResource("weasyl/$name") ?: error("fixture not found: weasyl/$name")
        return r.readText()
    }

    private fun json(name: String) = res(name).trim()

    private fun galleryJson() = """{"backid": null, "nextid": null, "submissions": ${json("weasyl_api_frontpage.json")}}"""

    private fun messagesJson() =
        """{"submissions": ${json("weasyl_api_frontpage.json")}, "backtime": null, "nexttime": 1796960000}"""

    private fun install(router: (String, String) -> String?): RoutePlatform {
        val p = RoutePlatform(router)
        Platforms.platform = p
        return p
    }

    @Before
    fun reset() {
        Platforms.platform = null
    }

    @After
    fun tearDown() {
        Platforms.platform = null
    }

    /** 默认路由：覆盖 WeasylSite 用到的全部端点。 */
    private fun defaultRouter(
        whoami: String = """{"login":"demoartist","userid":777777}""",
        apiUser: String = json("weasyl_api_user.json"),
        submissionJson: String = json("weasyl_api_submission.json"),
        profileHtml: String = res("weasyl_profile.html"),
        searchHtml: String = res("weasyl_latest_artwork.html"),
    ): (String, String) -> String? = { url, _ ->
        when {
            url.endsWith("/api/whoami") -> whoami
            url.contains("/api/users/fiz/gallery") -> galleryJson()
            url.contains("/api/users/") && url.contains("/view") -> apiUser
            url.contains("/api/messages/submissions") -> messagesJson()
            url.contains("/api/submissions/") && url.contains("/view") -> submissionJson
            url.contains("/api/submissions/") && url.contains("/favorite") -> """{"success":true}"""
            url.contains("/api/submissions/") && url.contains("/unfavorite") -> """{"success":true}"""
            url.endsWith("/followuser") -> res("weasyl_profile_followed.html")
            url.endsWith("/ignoreuser") -> res("weasyl_profile_ignored.html")
            url.contains("/popular") -> res("weasyl_popular.html")
            url.startsWith("https://www.weasyl.com/favorites/") -> res("weasyl_favorites.html")
            url.startsWith("https://www.weasyl.com/submission/") -> res("weasyl_submission_comments.html")
            url.contains("/search") -> searchHtml
            url.startsWith("https://www.weasyl.com/~") -> profileHtml
            else -> null
        }
    }

    private fun withFavorited(favorited: Boolean): String =
        json("weasyl_api_submission.json").replace("\"favorited\": false", "\"favorited\": $favorited")

    // ---------------------------------------------------------------- 读

    @Test
    fun `feed NEW uses browser channel and parses grid`() = runBlocking {
        val fake = install(defaultRouter())
        val feed = site().feed(FeedMode.NEW, Period.ALL, null, 1, 30, null, true)
        assertEquals(66, feed.items.size)
        assertNull(feed.error)
        assertEquals("2636503", feed.items.first().id)
        assertEquals("SonicSpirit", feed.items.first().author?.name)
        assertTrue(feed.hasMore)
        assertTrue("应走 WebView 通道", fake.calls.any { it.url.contains("/search") })
    }

    @Test
    fun `search HOT popular and favorites use browser channel`() = runBlocking {
        val fake = install(defaultRouter())
        val site = site()
        val search = site.search("dragon", SearchOrder.POPULAR, 1, 30, null, true)
        assertEquals(66, search.items.size) // fixture 是 latest 页，仅验证通道/解析
        val hot = site.feed(FeedMode.HOT, Period.WEEK, null, 1, 30, null, true)
        assertEquals(49, hot.items.size)
        val auth = SiteAuth(apiKey = "k".repeat(48))
        val fav = site.feed(FeedMode.FAVORITES, Period.ALL, null, 1, 30, auth, true)
        assertEquals(22, fav.items.size)
        assertTrue(fake.calls.any { it.url.contains("/popular") })
        assertTrue(fake.calls.any { it.url.contains("/favorites/") })
        // API Key 必须透传到 WebView fetch 的请求头（JS 自定义头，同源允许）
        assertTrue(fake.calls.any { it.headers["X-Weasyl-API-Key"] == "k".repeat(48) })
    }

    @Test
    fun `post merges API json and HTML comments via browser channel`() = runBlocking {
        val fake = install(defaultRouter())
        val d = site().post("2031", null)
        assertEquals("2031", d.item.id)
        assertEquals(2, d.comments.size) // 评论只在网页 HTML 里
        assertEquals(0, d.comments[0].depth)
        assertEquals(1, d.comments[1].depth)
        assertNotNull(d.item.viewCount)
        assertTrue(d.images.isNotEmpty())
        // 详情大图/缩略图都必须走 /img 代理（cdn.weasyl.com 会 403 浏览器 UA）
        assertTrue(
            "详情原图应走 img 代理: ${d.images.first().full}",
            d.images.first().full.startsWith("/img?s=weasyl"),
        )
        assertTrue(
            "详情缩略图应走 img 代理: ${d.images.first().thumbnail}",
            d.images.first().thumbnail!!.startsWith("/img?s=weasyl"),
        )
        assertTrue(
            "详情作品缩略图应走 img 代理: ${d.item.thumbnail}",
            d.item.thumbnail!!.startsWith("/img?s=weasyl"),
        )
        assertTrue(
            "作者头像应走 img 代理: ${d.item.author?.avatar}",
            d.item.author!!.avatar!!.startsWith("/img?s=weasyl"),
        )
        assertTrue(fake.calls.any { it.url.contains("/api/submissions/2031/view") })
        assertTrue(fake.calls.any { it.url.contains("/submission/2031") })
    }

    @Test
    fun `artist uses API user and gallery via browser channel`() = runBlocking {
        val fake = install(defaultRouter())
        val a = site().artist("fiz", 1, null)
        assertEquals("fiz", a.author.id)
        assertEquals("Fiz", a.author.name)
        assertTrue(a.author.avatar!!.startsWith("/img?s=weasyl"))
        assertTrue(a.bio!!.contains("crutch"))
        assertEquals("866", a.stats["关注者"])
        assertTrue(a.feed!!.items.isNotEmpty())
        assertTrue(fake.calls.any { it.url.contains("/api/users/fiz/view") })
    }

    @Test
    fun `following feed uses messages API via browser channel`() = runBlocking {
        install(defaultRouter())
        val feed = site().feed(
            FeedMode.FOLLOWING, Period.WEEK, null, 1, 30,
            SiteAuth(apiKey = "k".repeat(48)), true,
        )
        assertEquals(3, feed.items.size)
        assertTrue(feed.hasMore) // nexttime != null
    }

    @Test
    fun `novel parses literary API plus page`() = runBlocking {
        val fake = install(
            defaultRouter(submissionJson = json("weasyl_api_literary.json")),
        )
        val n = site().novel("2636461", null)
        assertEquals("2636461", n.id)
        assertEquals("Small Time", n.title)
        assertTrue(n.content.isNotBlank())
        assertTrue(fake.calls.any { it.url.contains("/api/submissions/2636461/view") })
    }

    // ---------------------------------------------------------------- 写 / 状态

    @Test
    fun `submission favorite reads state and POSTs via browser channel`() = runBlocking {
        var favorited = false
        val fake = install { url, method ->
            when {
                url.contains("/api/submissions/2031/view") -> withFavorited(favorited)
                url.contains("/api/submissions/2031/favorite") -> {
                    favorited = true
                    """{"success":true}"""
                }
                else -> defaultRouter()(url, method)
            }
        }
        val site = site()
        val auth = SiteAuth(apiKey = "k".repeat(48))
        val before = site.actionState("2031", auth)!!
        assertEquals(false, before.faved)
        assertEquals(true, before.canFav)
        val after = site.interact("2031", "fav_add", auth)!!
        assertEquals(true, after.faved)
        val post = fake.calls.firstOrNull { it.method == "POST" && it.url.contains("/favorite") }
        assertNotNull("应 POST /api/submissions/2031/favorite", post)
        assertEquals("k".repeat(48), post!!.headers["X-Weasyl-API-Key"])
    }

    @Test
    fun `artist follow reads form state and POSTs userid via browser channel`() = runBlocking {
        var followed = false
        val fake = install { url, method ->
            when {
                url.endsWith("/followuser") -> {
                    followed = true
                    res("weasyl_profile_followed.html")
                }
                url.startsWith("https://www.weasyl.com/~") ->
                    if (followed) res("weasyl_profile_followed.html") else res("weasyl_profile.html")
                else -> defaultRouter()(url, method)
            }
        }
        val site = site()
        val auth = SiteAuth(cookie = "WZL=abc")
        val before = site.actionState("fiz", auth)!!
        assertEquals(false, before.following)
        assertTrue(before.canFollow)
        assertTrue(before.canBlock)
        val after = site.interact("fiz", "follow", auth)!!
        assertEquals(true, after.following)
        val post = fake.calls.firstOrNull { it.method == "POST" && it.url.endsWith("/followuser") }
        assertNotNull("应 POST /followuser", post)
        assertTrue("form body: ${post!!.body}", post.body!!.contains("userid=1014"))
        assertTrue(post.body!!.contains("action=follow"))
        // Cookie 用户：Cookie 头交给 WebViewFetcher 写 CookieManager；Origin 由浏览器自动补
        assertEquals("WZL=abc", post.headers["Cookie"])
        assertEquals(WeasylSite.BASE, post.headers["Origin"])
    }

    @Test
    fun `artist ignore maps to blocked state via browser channel`() = runBlocking {
        var ignored = false
        install { url, method ->
            when {
                url.endsWith("/ignoreuser") -> {
                    ignored = true
                    res("weasyl_profile_ignored.html")
                }
                url.startsWith("https://www.weasyl.com/~") ->
                    if (ignored) res("weasyl_profile_ignored.html") else res("weasyl_profile.html")
                else -> defaultRouter()(url, method)
            }
        }
        val site = site()
        val auth = SiteAuth(cookie = "WZL=abc")
        val before = site.actionState("fiz", auth)!!
        assertEquals(false, before.blocked)
        val after = site.interact("fiz", "block", auth)!!
        assertEquals(true, after.blocked)
    }

    @Test
    fun `api key can read artist follow state but follow needs cookie session`() = runBlocking {
        install(defaultRouter())
        val site = site()
        val auth = SiteAuth(apiKey = "k".repeat(48))
        val state = site.actionState("fiz", auth)!!
        // API relationship 可读关注状态；但网页 /followuser 只认 session → canFollow=false（前端隐藏按钮）
        assertEquals(false, state.following)
        assertEquals(false, state.canFollow)
        assertEquals(false, state.canBlock)
        val error = runCatching { site.interact("fiz", "follow", auth) }.exceptionOrNull()
        assertTrue("应提示需要网页 Cookie: $error", error is ApiException)
        assertEquals("weasyl_cookie_required", (error as ApiException).code)
    }

    // ---------------------------------------------------------------- 登录态校验

    @Test
    fun `validate api key uses whoami via browser channel`() = runBlocking {
        install(defaultRouter())
        val site = site()
        assertEquals(true, site.validate(SiteAuth(apiKey = "k".repeat(48))))
        install(defaultRouter(whoami = """{"error":{"name":"token"}}"""))
        assertEquals(false, site.validate(SiteAuth(apiKey = "bad")))
    }

    @Test
    fun `browser channel blocked content maps to actionable error`() = runBlocking {
        install { _, _ ->
            "If you're a legitimate user of the Weasyl API and you see this block message, " +
                "please contact support. You've been caught up in a block targeting abusive traffic."
        }
        val feed = site().feed(FeedMode.NEW, Period.ALL, null, 1, 30, null, true)
        assertTrue(feed.items.isEmpty())
        assertEquals("weasyl_blocked", runCatching { site().post("2031", null) }
            .exceptionOrNull()?.let { (it as ApiException).code })
        assertTrue(
            runCatching { site().post("2031", null) }.exceptionOrNull()
                ?.message?.contains("换手机蜂窝数据") == true,
        )
    }

    @Test
    fun `no platform registered returns null browser channel`() = runBlocking {
        // dev server / 未注册平台时 Platforms.browserFetch 返回 null → WeasylSite 自动回退 OkHttp
        assertNull(Platforms.browserFetch("https://www.weasyl.com/"))
    }
}
