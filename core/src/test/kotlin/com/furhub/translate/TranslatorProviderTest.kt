// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import com.furhub.core.AiProviderConfig
import com.furhub.core.AppConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslatorProviderTest {

    @Test
    fun `providers 不泄露 key 并标记 configured`() {
        val config = AppConfig(
            aiProviders = listOf(
                AiProviderConfig("p1", "Provider One", "openai", "https://a.example.com/v1", "m1", "key-1"),
                AiProviderConfig("p2", "Provider Two", "anthropic", "https://b.example.com/v1", "m2", ""),
            ),
            activeProviderId = "p1",
        )
        val infos = TestConfigs.translator(config).providers()

        assertEquals(2, infos.size)
        assertEquals("p1", infos[0].id)
        assertEquals("openai", infos[0].style)
        assertTrue(infos[0].configured)
        assertFalse(infos[1].configured)
        // ProviderInfo 只有白名单字段，不含 key
        assertFalse(infos.joinToString().contains("key-1"))
    }

    @Test
    fun `没有任何厂商时抛 ai_not_configured`() {
        val translator = TestConfigs.translator(AppConfig(aiProviders = emptyList()))
        val error = expectApiException { translator.translate(listOf("Hello")) }
        assertEquals("ai_not_configured", error.code)
        assertTrue(error.message!!.contains("AI"))
    }

    @Test
    fun `providerId 找不到时抛 ai_not_configured`() {
        val config = TestConfigs.config(TestConfigs.provider(baseUrl = "https://example.com/v1"))
        val translator = TestConfigs.translator(config)
        val error = expectApiException { translator.translate(listOf("Hello"), providerId = "nope") }
        assertEquals("ai_not_configured", error.code)
        assertTrue(error.message!!.contains("nope"))
    }

    @Test
    fun `厂商未填 API Key 时抛 ai_not_configured`() {
        val config = TestConfigs.config(TestConfigs.provider(baseUrl = "https://example.com/v1", apiKey = "  "))
        val translator = TestConfigs.translator(config)
        val error = expectApiException { translator.translate(listOf("Hello")) }
        assertEquals("ai_not_configured", error.code)
        assertTrue(error.message!!.contains("API Key"))
    }

    @Test
    fun `providerId 为空时使用 activeProviderId`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["译文"]""") }
            val noKey = AiProviderConfig("p1", "No Key", "openai", "https://invalid.example", "m", "")
            val withKey = AiProviderConfig(
                "p2", "Active", "openai", server.baseUrl, "m2", "active-key",
            )
            val translator = TestConfigs.translator(
                AppConfig(aiProviders = listOf(noKey, withKey), activeProviderId = "p2"),
            )

            val response = translator.translate(listOf("Hello"))

            assertEquals(listOf("译文"), response.translations)
            assertEquals("Active", response.provider)
            assertEquals("Bearer active-key", server.lastRequest.header("authorization"))
        }
    }

    @Test
    fun `没有 activeProviderId 时回退到第一个有 key 的厂商`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["译文"]""") }
            val noKey = AiProviderConfig("p1", "No Key", "openai", "https://invalid.example", "m", "")
            val withKey = AiProviderConfig("p2", "Has Key", "openai", server.baseUrl, "m2", "k2")
            val translator = TestConfigs.translator(AppConfig(aiProviders = listOf(noKey, withKey), activeProviderId = null))

            assertEquals(listOf("译文"), translator.translate(listOf("Hello")).translations)
            assertEquals("Bearer k2", server.lastRequest.header("authorization"))
        }
    }

    @Test
    fun `target 覆盖配置的 targetLang 并写入提示词`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["译文"]""") }
            val config = TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl)).copy(targetLang = "zh-CN")
            val translator = TestConfigs.translator(config)

            translator.translate(listOf("Hello"), target = "ja")

            val system = openAiSystemPrompt(server.lastRequest)
            assertTrue(system.contains("日语"))
            assertFalse(system.contains("翻译成简体中文"))
        }
    }

    @Test
    fun `默认目标语言为配置的 zh-CN 即简体中文`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["译文"]""") }
            val config = TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl))
            val translator = TestConfigs.translator(config)

            translator.translate(listOf("Hello"))

            assertTrue(openAiSystemPrompt(server.lastRequest).contains("简体中文"))
        }
    }

    @Test
    fun `空白段落保留原文且不产生请求`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("译文") }
            val translator = TestConfigs.translator(TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl)))

            val response = translator.translate(listOf("", "  ", "Hello"))

            assertEquals(3, response.translations.size)
            assertEquals("", response.translations[0])
            assertEquals("  ", response.translations[1])
            assertEquals("译文", response.translations[2])
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `超过段数上限抛 too_large 且不发请求`() {
        MockHttpServer().use { server ->
            val translator = TestConfigs.translator(TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl)))
            val texts = (1..Translator.MAX_SEGMENTS + 1).map { "line $it" }

            val error = expectApiException { translator.translate(texts) }

            assertEquals("too_large", error.code)
            assertTrue(error.message!!.contains("最多"))
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `超过字符上限抛 too_large`() {
        MockHttpServer().use { server ->
            val translator = TestConfigs.translator(TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl)))
            val text = "a".repeat(Translator.MAX_CHARS + 1)

            val error = expectApiException { translator.translate(listOf(text)) }

            assertEquals("too_large", error.code)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `空列表抛 bad_request`() {
        val translator = TestConfigs.translator(TestConfigs.config(TestConfigs.provider(baseUrl = "https://example.com/v1")))
        val error = expectApiException { translator.translate(emptyList()) }
        assertEquals("bad_request", error.code)
    }

    @Test
    fun `test 成功返回连接成功与样例译文`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("兽人狐狸拉上兽装，又检查了一遍兽设设定图。") }
            val translator = TestConfigs.translator(TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl)))

            val result = translator.test("mock-openai")

            assertTrue(result.ok)
            assertEquals("连接成功", result.message)
            assertTrue(result.sample!!.contains("兽装"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `test 未知厂商返回失败原因`() = runBlocking {
        val translator = TestConfigs.translator(TestConfigs.config(TestConfigs.provider(baseUrl = "https://example.com/v1")))
        val result = translator.test("missing")
        assertFalse(result.ok)
        assertTrue(result.message!!.isNotBlank())
        assertTrue(result.message!!.contains("missing"))
    }

    @Test
    fun `test 未填 key 返回失败原因`() = runBlocking {
        val translator = TestConfigs.translator(
            TestConfigs.config(TestConfigs.provider(baseUrl = "https://example.com/v1", apiKey = "")),
        )
        val result = translator.test("mock-openai")
        assertFalse(result.ok)
        assertTrue(result.message!!.contains("API Key"))
    }

    @Test
    fun `test 网络失败返回中文原因而不是抛异常`() = runBlocking {
        val provider = TestConfigs.provider(baseUrl = "http://127.0.0.1:1") // 必然拒绝连接
        val translator = TestConfigs.translator(TestConfigs.config(provider))
        translator.retryBackoffMs = 1
        val result = translator.test("mock-openai")
        assertFalse(result.ok)
        assertTrue(result.message!!.contains("连接") || result.message!!.contains("网络") || result.message!!.contains("无法"))
        assertNotEquals(null, result.message)
    }
}
