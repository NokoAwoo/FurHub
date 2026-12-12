// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.server

import com.furhub.core.Http
import com.furhub.sites.WeasylSite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图片代理的站点请求头策略单测（完全离线）。
 *
 * 背景：cdn.weasyl.com 与 www.weasyl.com 共用 Cloudflare WAF，**伪装浏览器的 UA** 会被 403
 * （179 字节 block），App 自报的非浏览器 UA 才能 200（2026-12 真机实测）。
 * 全局 `Http.UA` 含 Mozilla/Chrome 前缀，所以 Weasyl 图片必须改用 [WeasylSite.USER_AGENT]。
 */
class ImageProxyTest {
    @Test
    fun `weasyl image urls use app user agent instead of browser ua`() {
        val weasylCdn = "https://cdn.weasyl.com/static/media/aa/bb/cc.webp"
        val ua = ImageProxy.userAgentFor(weasylCdn, "https://www.weasyl.com/")
        assertEquals(WeasylSite.USER_AGENT, ua)
        // 不能伪装浏览器，否则命中 WAF 的「Chrome UA」规则
        assertFalse("不能声称 Chrome: $ua", ua.contains("Chrome", ignoreCase = true))
        assertFalse("不能声称 Mozilla: $ua", ua.contains("Mozilla", ignoreCase = true))
        assertFalse("不能声称 Safari: $ua", ua.contains("Safari", ignoreCase = true))
        assertTrue("应标明是 FurHub App: $ua", ua.startsWith("FurHub/"))
    }

    @Test
    fun `weasyl detection covers cdn www avatar and referer fallback`() {
        assertTrue(ImageProxy.isWeasylImage("https://cdn.weasyl.com/static/character/1/2/3.thumb.png"))
        assertTrue(ImageProxy.isWeasylImage("https://www.weasyl.com/static/x.png"))
        assertTrue(ImageProxy.isWeasylImage("https://weasyl.com/x.png"))
        // URL 主机不匹配时看 Referer（AppCore 传 Site.imageReferer）
        assertTrue(ImageProxy.isWeasylImage("https://some-cdn.example/x.png", "https://www.weasyl.com/"))
        assertFalse(ImageProxy.isWeasylImage("https://cdn.furaffinity.net/x.png", "https://www.furaffinity.net/"))
        assertFalse(ImageProxy.isWeasylImage("not a url"))
    }

    @Test
    fun `other sites keep the global browser ua`() {
        assertEquals(
            Http.UA,
            ImageProxy.userAgentFor("https://cdn.furaffinity.net/art/x.png", "https://www.furaffinity.net/"),
        )
        assertEquals(Http.UA, ImageProxy.userAgentFor("https://e621.net/data/x.jpg", null))
    }

    @Test
    fun `sniff still detects common image magic`() {
        val jpeg = ByteArray(8).also {
            it[0] = 0xFF.toByte()
            it[1] = 0xD8.toByte()
        }
        assertEquals("image/jpeg", ImageProxy.sniff(jpeg, "https://x/y"))
        // PNG 签名是 8 字节：0x89 P N G \r \n \x1a \n
        val png = ByteArray(8).also {
            it[0] = 0x89.toByte()
            it[1] = 'P'.code.toByte()
            it[2] = 'N'.code.toByte()
            it[3] = 'G'.code.toByte()
        }
        assertEquals("image/png", ImageProxy.sniff(png, "https://x/y"))
        val webp = ByteArray(16).also {
            it[0] = 'R'.code.toByte()
            it[8] = 'W'.code.toByte()
        }
        assertEquals("image/webp", ImageProxy.sniff(webp, "https://x/y"))
        // 回归：不足 5 字节时曾对 bytes[4] 越界（IndexOutOfBoundsException），不能崩
        assertEquals("image/jpeg", ImageProxy.sniff(byteArrayOf(1, 2, 3, 4), "https://x/y"))
        assertEquals("image/png", ImageProxy.sniff(byteArrayOf(1, 2, 3, 4), "https://x/y.png"))
    }
}
