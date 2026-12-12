// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiProtocolTest {

    @Test
    fun `openai 协议请求构造与响应解析`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["你好，狼。","第二段。"]""") }
            val provider = TestConfigs.provider(baseUrl = server.baseUrl)
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            val response = translator.translate(listOf("Hello wolf.", "Second paragraph."))

            assertEquals(listOf("你好，狼。", "第二段。"), response.translations)
            assertEquals("Mock Provider", response.provider)
            assertTrue(response.ms >= 0)

            val request = server.lastRequest
            assertEquals("POST", request.method)
            assertEquals("/v1/chat/completions", request.path)
            assertEquals("Bearer test-key", request.header("authorization"))
            assertTrue(request.header("content-type")!!.startsWith("application/json"))

            val body = requestJson(request)
            assertEquals("test-model", body["model"]!!.jsonPrimitive.content)

            val userSegments = Json.parseToJsonElement(openAiUserContent(request)).jsonArray
                .map { it.jsonPrimitive.content }
            assertEquals(listOf("Hello wolf.", "Second paragraph."), userSegments)

            val system = openAiSystemPrompt(request)
            assertTrue(system.contains("兽圈"))
            assertTrue(system.contains("简体中文"))
            assertTrue(system.contains("JSON 字符串数组"))
            assertTrue(system.contains("fursona=兽设"))
            assertTrue(system.contains("R18"))
        }
    }

    @Test
    fun `baseUrl 带完整 chat completions 路径`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["译文"]""") }
            val provider = TestConfigs.provider(baseUrl = server.baseUrl + "/v1/chat/completions")
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            assertEquals(listOf("译文"), translator.translate(listOf("Hello")).translations)
            assertEquals("/v1/chat/completions", server.lastRequest.path)
        }
    }

    @Test
    fun `单段翻译直接发送纯文本`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("这是一段译文。") }
            val provider = TestConfigs.provider(baseUrl = server.baseUrl)
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            val response = translator.translate(listOf("This is one paragraph."))

            assertEquals(listOf("这是一段译文。"), response.translations)
            assertEquals("This is one paragraph.", openAiUserContent(server.lastRequest))
        }
    }

    @Test
    fun `多段返回格式不符时降级逐段重试`() = runBlocking {
        MockHttpServer().use { server ->
            var call = 0
            server.handler = {
                call++
                if (call == 1) openAiResponse("抱歉，我不太确定这段的意思。") else openAiResponse("单段译文$call")
            }
            val provider = TestConfigs.provider(baseUrl = server.baseUrl)
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            val response = translator.translate(listOf("Alpha paragraph.", "Beta paragraph."))

            assertEquals(3, server.requestCount) // 1 次批量 + 2 次逐段
            assertEquals(listOf("单段译文2", "单段译文3"), response.translations)
        }
    }

    @Test
    fun `模型返回代码围栏 JSON 数组也能解析`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("```json\n[\"甲\",\"乙\"]\n```") }
            val provider = TestConfigs.provider(baseUrl = server.baseUrl)
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            assertEquals(listOf("甲", "乙"), translator.translate(listOf("a", "b")).translations)
            assertEquals(1, server.requestCount)
        }
    }
}
