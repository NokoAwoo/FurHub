// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.core.Http
import com.furhub.core.SiteAuth
import okhttp3.ConnectionSpec
import okhttp3.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Weasyl 站点本地请求通道（UA 策略）配置单测，完全离线、不发网络请求。
 *
 * 背景（docs/site-research/weasyl.md §11）：Weasyl 的 Cloudflare WAF 会 403 「Chrome UA 伪装流量」，
 * 但放行 App 自报的非浏览器 UA。所以本站 OkHttp 通道固定用 `FurHub/... Weasyl-Client` UA +
 * 精简请求头（不发 sec-ch-ua / sec-fetch-* 等浏览器专属头），并作为主通道；
 * WebView 只在被拦/失败时兜底。这里锁定这套配置，防止以后误改回浏览器 UA。
 */
class WeasylHttpTest {
    // ---------------------------------------------------------------- UA

    @Test
    fun `app user agent is non browser and identifies furhub`() {
        val ua = WxHttp.UA
        assertTrue("应以 App 名开头: $ua", ua.startsWith("FurHub/"))
        assertTrue("应标明平台: $ua", ua.contains("Android"))
        assertTrue("应标明 Weasyl 客户端: $ua", ua.contains("Weasyl-Client"))
        // 不能伪装浏览器，否则会重新命中 WAF 的「Chrome UA」规则
        assertFalse("不能声称 Chrome: $ua", ua.contains("Chrome", ignoreCase = true))
        assertFalse("不能声称 Mozilla: $ua", ua.contains("Mozilla", ignoreCase = true))
        assertFalse("不能声称 Safari: $ua", ua.contains("Safari", ignoreCase = true))
    }

    // ---------------------------------------------------------------- 请求头

    private val browserOnlyHeaders = listOf(
        "sec-ch-ua",
        "sec-ch-ua-mobile",
        "sec-ch-ua-platform",
        "upgrade-insecure-requests",
        "sec-fetch-site",
        "sec-fetch-mode",
        "sec-fetch-dest",
        "sec-fetch-user",
        "priority",
        "accept-encoding",
    )

    @Test
    fun `html headers are minimal and carry no browser fingerprint headers`() {
        val h = WxHttp.headers(api = false, auth = null)
        assertEquals(listOf("user-agent", "accept", "accept-language"), h.keys.toList())
        assertEquals(WxHttp.UA, h["user-agent"])
        assertTrue("HTML 应接受 text/html: ${h["accept"]}", h.getValue("accept").contains("text/html"))
        assertEquals("en-US,en;q=0.9", h["accept-language"])
        for (name in browserOnlyHeaders) {
            assertNull("不应再发浏览器专属头 $name", h[name])
        }
    }

    @Test
    fun `api headers use json accept and api key`() {
        val key = "k".repeat(48)
        val h = WxHttp.headers(api = true, auth = SiteAuth(apiKey = key))
        assertEquals(listOf("user-agent", "accept", "accept-language", "X-Weasyl-API-Key"), h.keys.toList())
        assertEquals("application/json, text/plain, */*", h["accept"])
        assertEquals(key, h["X-Weasyl-API-Key"])
        // Origin 只由写请求在 fetchText 里补（Weasyl CSRF = Origin 校验）
        assertNull(h["origin"])
        assertNull(h["upgrade-insecure-requests"])
    }

    @Test
    fun `write requests add origin header for weasyl csrf`() {
        val htmlWrite = WxHttp.headers(api = false, auth = null, write = true)
        assertEquals(listOf("user-agent", "accept", "accept-language", "Origin"), htmlWrite.keys.toList())
        assertEquals(WeasylSite.BASE, htmlWrite["Origin"])
        val apiWrite = WxHttp.headers(api = true, auth = SiteAuth(apiKey = "k".repeat(48)), write = true)
        assertEquals(WeasylSite.BASE, apiWrite["Origin"])
        // GET 不带 Origin（避免多余的跨域信号）
        assertNull(WxHttp.headers(api = false, auth = null)["Origin"])
        assertNull(WxHttp.headers(api = true, auth = null)["Origin"])
    }

    // ---------------------------------------------------------------- client

    @Test
    fun `site local client keeps okhttp default tls and http2`() {
        assertTrue("Weasyl 必须用站点独立 client（不改全局 Http.client）", Http.client !== WxHttp.client)
        // 不再伪装 Chrome TLS：用 OkHttp 默认 ConnectionSpec（App UA 不需要浏览器指纹）
        assertTrue("应保留默认 MODERN_TLS: ${WxHttp.client.connectionSpecs}", ConnectionSpec.MODERN_TLS in WxHttp.client.connectionSpecs)
        assertEquals(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1), WxHttp.client.protocols)
        // 超时/重定向与全局 client 保持一致（站点独立不等于配置漂移）
        assertEquals(Http.client.connectTimeoutMillis, WxHttp.client.connectTimeoutMillis)
        assertEquals(Http.client.readTimeoutMillis, WxHttp.client.readTimeoutMillis)
        assertEquals(Http.client.followRedirects, WxHttp.client.followRedirects)
    }

    @Test
    fun `request keeps header order and adds cookie last`() {
        val h = WxHttp.headers(api = true, auth = SiteAuth(cookie = "WZL=abc"))
        val req = WxHttp.request("${WeasylSite.BASE}/api/whoami", h, cookie = "WZL=abc")
        assertEquals("https://www.weasyl.com/api/whoami", req.url.toString())
        assertEquals("GET", req.method)
        assertEquals("user-agent", req.headers.name(0))
        assertEquals("Cookie", req.headers.name(req.headers.size - 1))
        assertEquals("WZL=abc", req.headers["Cookie"])
        assertEquals(WxHttp.UA, req.headers["user-agent"])
        assertEquals("application/json, text/plain, */*", req.headers["accept"])
    }

    @Test
    fun `no cookie header when auth has none`() {
        val req = WxHttp.request("${WeasylSite.BASE}/", WxHttp.headers(api = false, auth = null))
        assertNull(req.headers["Cookie"])
        assertNotNull(req.headers["user-agent"])
        // 不显式声明 accept-encoding：交给 OkHttp 自动 gzip（可透明解压）
        assertNull(req.headers["accept-encoding"])
    }

    // ---------------------------------------------------------------- 通道顺序

    @Test
    fun `okhttp is primary channel and browser is fallback by default`() {
        val site = WeasylSite()
        assertFalse("默认应是 OkHttp 主通道（WebView 仅兜底）", site.forceBrowserChannel)
    }
}
