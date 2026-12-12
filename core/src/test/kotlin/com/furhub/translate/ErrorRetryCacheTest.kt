// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorRetryCacheTest {

    private fun newTranslator(server: MockHttpServer, name: String = "Mock Provider") = TestConfigs.translator(
        TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl, name = name)),
    ).also { it.retryBackoffMs = 5 }

    @Test
    fun `401 转 API Key 无效并只请求一次`() {
        MockHttpServer().use { server ->
            server.handler = { MockResponse(401, """{"error":{"message":"invalid key"}}""") }
            val translator = newTranslator(server)

            val error = expectApiException { translator.translate(listOf("Hello")) }

            assertEquals("ai_auth", error.code)
            assertTrue(error.message!!.contains("API Key 无效或无权限"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `403 同样转 API Key 无权限`() {
        MockHttpServer().use { server ->
            server.handler = { MockResponse(403, """{"error":{"message":"forbidden"}}""") }
            val translator = newTranslator(server)

            val error = expectApiException { translator.translate(listOf("Hello")) }

            assertEquals("ai_auth", error.code)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `429 退避后重试一次成功`() = runBlocking {
        MockHttpServer().use { server ->
            var calls = 0
            server.handler = {
                calls++
                if (calls == 1) MockResponse(429, """{"error":{"message":"rate limited"}}""")
                else openAiResponse("""["限流后成功的译文"]""")
            }
            val translator = newTranslator(server)

            val response = translator.translate(listOf("Hello"))

            assertEquals(listOf("限流后成功的译文"), response.translations)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `5xx 重试一次后仍失败则报厂商限流服务异常`() {
        MockHttpServer().use { server ->
            server.handler = { MockResponse(500, """{"error":{"message":"internal"}}""") }
            val translator = newTranslator(server)

            val error = expectApiException { translator.translate(listOf("Hello")) }

            assertEquals("ai_upstream", error.code)
            assertTrue(error.message!!.contains("厂商限流/服务异常"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun `400 转厂商拒绝并带 HTTP 码`() {
        MockHttpServer().use { server ->
            server.handler = { MockResponse(400, """{"error":{"message":"model not found"}}""") }
            val translator = newTranslator(server)

            val error = expectApiException { translator.translate(listOf("Hello")) }

            assertTrue(error.code.startsWith("ai_http_400"))
            assertTrue(error.message!!.contains("HTTP 400"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `网络失败转中文提示且不重试无限循环`() {
        val server = MockHttpServer()
        val baseUrl = server.baseUrl
        server.close() // 端口关闭，连接被拒绝
        val translator = TestConfigs.translator(
            TestConfigs.config(TestConfigs.provider(baseUrl = baseUrl)),
        ).also { it.retryBackoffMs = 5 }

        val error = expectApiException { translator.translate(listOf("Hello")) }

        assertEquals("ai_network", error.code)
        assertTrue(error.message!!.contains("无法连接"))
    }

    @Test
    fun `相同文本第二次命中缓存不再请求`() = runBlocking {
        MockHttpServer().use { server ->
            var calls = 0
            server.handler = {
                calls++
                openAiResponse("""["缓存译文$calls"]""")
            }
            val provider = TestConfigs.provider(baseUrl = server.baseUrl)
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            val first = translator.translate(listOf("Kael wagged his tail."))
            val second = translator.translate(listOf("Kael wagged his tail."))

            assertEquals(first.translations, second.translations)
            assertEquals(1, server.requestCount)
            assertEquals(1, translator.cachedCount())
        }
    }

    @Test
    fun `一次调用内重复段落只请求一次且结果一致`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["重复段落译文"]""") }
            val translator = TestConfigs.translator(TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl)))

            val response = translator.translate(listOf("Same paragraph.", "Same paragraph."))

            assertEquals(listOf("重复段落译文", "重复段落译文"), response.translations)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `缓存按 provider 与 target 隔离`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["译文"]""") }
            val translator = TestConfigs.translator(TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl)))

            translator.translate(listOf("Hello"), target = "zh-CN")
            translator.translate(listOf("Hello"), target = "ja")

            assertEquals(2, server.requestCount) // 不同 target 不命中
        }
    }

    @Test
    fun `同厂商并发请求最多 3 个`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { request ->
                Thread.sleep(100)
                echoBatchResponse(openAiUserContent(request))
            }
            val translator = newTranslator(server)
            val texts = (1..40).map { "段落 $it 的内容。" }

            val response = translator.translate(texts)

            assertEquals(40, response.translations.size)
            assertEquals(5, server.requestCount) // 40 段 / 每批 8 段
            assertTrue("并发数应不超过 3，实际 ${server.maxInFlight.get()}", server.maxInFlight.get() <= 3)
            assertTrue("应存在并行请求，实际 ${server.maxInFlight.get()}", server.maxInFlight.get() >= 2)
        }
    }

    @Test
    fun `分段批量响应的数量不符时不缓存错误结果`() = runBlocking {
        MockHttpServer().use { server ->
            var call = 0
            server.handler = {
                call++
                when (call) {
                    1 -> openAiResponse("""["只有一条"]""") // 批量条数不符 -> 降级
                    else -> openAiResponse("补翻的译文$call")
                }
            }
            val translator = TestConfigs.translator(TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl)))

            val response = translator.translate(listOf("First.", "Second."))

            assertEquals(listOf("补翻的译文2", "补翻的译文3"), response.translations)
            assertEquals(2, translator.cachedCount())
        }
    }
}
