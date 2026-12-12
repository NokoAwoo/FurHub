// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicProtocolTest {

    @Test
    fun `anthropic 协议请求构造与响应解析`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { anthropicResponse("""["凯尔甩了甩尾巴。","他把兽装挂在门后。"]""") }
            val provider = TestConfigs.provider(
                id = "claude",
                name = "Anthropic Claude",
                style = "anthropic",
                baseUrl = server.baseUrl,
                model = "claude-test",
                apiKey = "anthropic-key",
            )
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            val response = translator.translate(listOf("Kael flicked his tail.", "He hung the fursuit by the door."))

            assertEquals(listOf("凯尔甩了甩尾巴。", "他把兽装挂在门后。"), response.translations)

            val request = server.lastRequest
            assertEquals("POST", request.method)
            assertEquals("/v1/messages", request.path)
            assertEquals("anthropic-key", request.header("x-api-key"))
            assertEquals("2023-06-01", request.header("anthropic-version"))
            assertNull(request.header("authorization"))

            val body = requestJson(request)
            assertEquals("claude-test", body["model"]!!.jsonPrimitive.content)
            assertTrue(body["max_tokens"]!!.jsonPrimitive.content.toInt() > 0)
            assertTrue(anthropicSystemPrompt(request).contains("兽圈"))
            val userSegments = Json.parseToJsonElement(anthropicUserContent(request)).jsonArray
                .map { it.jsonPrimitive.content }
            assertEquals(
                listOf("Kael flicked his tail.", "He hung the fursuit by the door."),
                userSegments,
            )
        }
    }

    @Test
    fun `anthropic baseUrl 带 v1 与尾斜杠`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { anthropicResponse("""["译文"]""") }
            val provider = TestConfigs.provider(
                id = "claude",
                style = "anthropic",
                baseUrl = server.baseUrl + "/v1/",
                model = "claude-test",
                apiKey = "anthropic-key",
            )
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            assertEquals(listOf("译文"), translator.translate(listOf("Hello")).translations)
            assertEquals("/v1/messages", server.lastRequest.path)
            assertEquals("anthropic-key", server.lastRequest.header("x-api-key"))
        }
    }

    @Test
    fun `anthropic 错误响应转中文`() {
        MockHttpServer().use { server ->
            server.handler = {
                MockResponse(401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""")
            }
            val provider = TestConfigs.provider(
                id = "claude",
                style = "anthropic",
                baseUrl = server.baseUrl,
                model = "claude-test",
                apiKey = "bad-key",
            )
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            val error = expectApiException { translator.translate(listOf("Hello")) }
            assertEquals("ai_auth", error.code)
            assertTrue(error.message!!.contains("API Key 无效或无权限"))
            assertEquals(1, server.requestCount)
        }
    }
}
