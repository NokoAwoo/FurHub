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
import org.junit.Ignore
import org.junit.Test

/** 临时真实网络冒烟（验证后删除）。凭据只从环境变量读取，不落盘。
 *
 * 默认 @Ignore：依赖外网（tbib / furbooru 等）波动会让 :core:test 偶发失败；
 * 需要做真机烟测时手动移除 @Ignore 单独跑：
 *   ./gradlew :core:test --tests "com.furhub.sites.LiveTbibA3Test"
 */
@Ignore("临时真机网络冒烟（外网波动不适合默认跑）；需要时手动移除 @Ignore")
class LiveTbibA3Test {
    private val site = TbibSite()
    private fun t0() = System.currentTimeMillis()
    private val logFile = java.io.File("/tmp/live-tbib.log")
    private fun log(msg: String) {
        println(msg)
        logFile.appendText(msg + "\n")
    }
    private fun took(t: Long) = "${System.currentTimeMillis() - t}ms"

    @Test
    fun feedsReal() = runBlocking {
        for (mode in listOf(FeedMode.NEW, FeedMode.HOT, FeedMode.TOP)) {
            val t = t0()
            val f = site.feed(mode, Period.WEEK, null, 1, 12, null, true)
            log("FEED $mode ${took(t)} items=${f.items.size} err=${f.error} total=${f.total} scores=${f.items.take(5).map { it.score }} ids=${f.items.take(3).map { it.id }}")
            assertNull(f.error)
            assertTrue(f.items.size >= 8)
            assertTrue(f.items.all { it.thumbnail != null })
            if (mode == FeedMode.TOP || mode == FeedMode.HOT) {
                val sc = f.items.mapNotNull { it.score }
                assertEquals(sc.sortedDescending(), sc)
            }
        }
        val t = t0()
        val sfw = site.feed(FeedMode.NEW, Period.ALL, null, 1, 12, null, false)
        log("FEED sfw ${took(t)} items=${sfw.items.size} ratings=${sfw.items.map { it.rating }}")
        assertTrue(sfw.items.all { it.rating == "safe" })
    }

    @Test
    fun searchReal() = runBlocking {
        val t = t0()
        val f = site.search("wolf solo", SearchOrder.POPULAR, 1, 12, null, true)
        log("SEARCH ${took(t)} items=${f.items.size} err=${f.error} total=${f.total} scores=${f.items.take(5).map { it.score }}")
        assertNull(f.error)
        assertTrue(f.items.isNotEmpty())
        assertTrue(f.items.all { it.tags.contains("wolf") && it.tags.contains("solo") })
        val pop = f.items.mapNotNull { it.score }
        assertEquals(pop.sortedDescending(), pop)
    }

    @Test
    fun postDetailReal() = runBlocking {
        for (id in listOf("6259874", "6524142")) {
            val t = t0()
            val d = site.post(id, null)
            log("POST $id ${took(t)} author=${d.item.author?.name} score=${d.item.score} images=${d.images.size} comments=${d.comments.size} sources=${d.sources.size} kind=${d.item.kind} tags=${d.item.tags.size}")
            assertNotNull(d.item.author?.name)
            assertEquals(0, d.comments.size)
            assertTrue(d.images.isNotEmpty())
            assertTrue(d.item.tags.isNotEmpty())
        }
        // 有评论的刷屏帖：只验证不炸/耗时
        val t = t0()
        val spam = site.post("6165972", null)
        log("POST spam ${took(t)} comments=${spam.comments.size}")
        assertEquals(0, spam.comments.size)
        assertTrue(spam.item.tags.isNotEmpty())
    }

    @Test
    fun artistAndTagsReal() = runBlocking {
        val t = t0()
        val a = site.artist("norithics", 1, null)
        log("ARTIST ${took(t)} name=${a.author.name} stats=${a.stats} feed=${a.feed?.items?.size} err=${a.feed?.error}")
        assertTrue(a.feed!!.items.isNotEmpty())
        val t2 = t0()
        val tags = site.tagSuggest("wol")
        log("TAGSUGGEST ${took(t2)} -> ${tags.take(4)}")
        assertTrue(tags.isNotEmpty())
    }

    @Test
    fun loginAndFavoritesReal() = runBlocking {
        val u = System.getenv("TBIB_USER").orEmpty()
        val p = System.getenv("TBIB_PASS").orEmpty()
        if (u.isBlank() || p.isBlank()) { log("LOGIN skipped (no env)"); return@runBlocking }
        val t = t0()
        val auth = site.login(u, p) ?: throw IllegalStateException("login returned null")
        log("LOGIN ${took(t)} cookieNames=${auth.cookie?.split(';')?.map { it.trim().substringBefore('=') }}")
        assertTrue(auth.cookie!!.contains("user_id="))
        assertTrue(auth.cookie!!.contains("pass_hash="))
        val t2 = t0()
        val ok = site.validate(auth)
        log("VALIDATE ${took(t2)} -> $ok")
        assertTrue(ok)

        // favorites feed
        val t3 = t0()
        val favs = site.feed(FeedMode.FAVORITES, Period.ALL, null, 1, 30, auth, true)
        log("FAVORITES ${took(t3)} items=${favs.items.size} err=${favs.error} hasMore=${favs.hasMore} ids=${favs.items.take(3).map { it.id }}")
        assertNull(favs.error)

        // actionState / interact
        val pid = "6259874"
        val t4 = t0()
        val st0 = site.actionState(pid, auth)
        log("ACTIONSTATE ${took(t4)} -> $st0")
        assertNotNull(st0)
        val t5 = t0()
        val st1 = site.interact(pid, "fav_add", auth)
        log("FAV_ADD ${took(t5)} -> faved=${st1?.faved}")
        assertEquals(true, st1?.faved)
        // 收藏流应包含刚添加的作品（作者名来自收藏页 JS 元数据）
        val t6 = t0()
        val favs2 = site.feed(FeedMode.FAVORITES, Period.ALL, null, 1, 30, auth, true)
        log("FAVORITES after add ${took(t6)} ids=${favs2.items.take(3).map { it.id }} author=${favs2.items.firstOrNull()?.author?.name}")
        assertTrue(favs2.items.any { it.id == pid })
        val t7 = t0()
        val st2 = site.interact(pid, "fav_remove", auth)
        log("FAV_REMOVE ${took(t7)} -> faved=${st2?.faved}")
        assertEquals(false, st2?.faved)

        // 匿名 actionState 不应发网络请求（应立即返回、有 canFav）
        val t8 = t0()
        val anon = site.actionState(pid, null)
        log("ACTIONSTATE anon ${took(t8)} -> canFav=${anon?.canFav} vote=${anon?.canVote}")
        assertEquals(true, anon?.canFav)
        assertTrue(took(t8).removeSuffix("ms").toLong() < 100) // 未登录不应发请求
        assertEquals(false, anon?.canVote)
    }
}
