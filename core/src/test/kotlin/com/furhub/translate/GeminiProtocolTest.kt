// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiProtocolTest {

    @Test
    fun `gemini 协议请求构造与响应解析`() = runBlocking {
        MockHttpServer().use { server ->
            // 把 JSON 数组拆成多个 text part 返回，验证 parts 拼接
            server.handler = {
                geminiResponse(
                    """["鳞片在灯光下泛着光泽","""",
                    """那条龙收起翅膀，点了点头。"]""",
                )
            }
            val provider = TestConfigs.provider(
                id = "gemini",
                name = "Google Gemini",
                style = "gemini",
                baseUrl = server.baseUrl,
                model = "gemini-test",
                apiKey = "gemini-key",
            )
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            val response = translator.translate(listOf("The scales gleamed.", "The dragon nodded."))

            assertEquals(listOf("鳞片在灯光下泛着光泽", "那条龙收起翅膀，点了点头。"), response.translations)

            val request = server.lastRequest
            assertEquals("POST", request.method)
            assertTrue(request.path.endsWith("/v1beta/models/gemini-test:generateContent"))
            assertTrue(request.query!!.contains("key=gemini-key"))
            assertTrue(request.header("content-type")!!.startsWith("application/json"))

            val body = requestJson(request)
            assertTrue(geminiSystemPrompt(request).contains("兽圈"))
            val userSegments = Json.parseToJsonElement(geminiUserContent(request)).jsonArray
                .map { it.jsonPrimitive.content }
            assertEquals(listOf("The scales gleamed.", "The dragon nodded."), userSegments)

            val safety = body["safetySettings"]!!.jsonArray.map { it.jsonObject }
            assertTrue(safety.any { it["category"]!!.jsonPrimitive.content == "HARM_CATEGORY_SEXUALLY_EXPLICIT" })
            assertTrue(safety.all { it["threshold"]!!.jsonPrimitive.content == "BLOCK_ONLY_HIGH" })
            assertTrue(body["generationConfig"]!!.jsonObject.containsKey("temperature"))
        }
    }

    @Test
    fun `gemini baseUrl 已带版本时正确拼接`() = runBlocking {
        MockHttpServer().use { server ->
            server.handler = { geminiResponse("""["译文"]""") }
            val provider = TestConfigs.provider(
                id = "gemini",
                style = "gemini",
                baseUrl = server.baseUrl + "/v1beta",
                model = "models/gemini-2.0-flash",
                apiKey = "k",
            )
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            assertEquals(listOf("译文"), translator.translate(listOf("Hello")).translations)
            assertTrue(server.lastRequest.path.endsWith("/v1beta/models/gemini-2.0-flash:generateContent"))
            assertTrue(server.lastRequest.query!!.contains("key=k"))
        }
    }

    @Test
    fun `gemini 安全拦截转中文提示`() {
        MockHttpServer().use { server ->
            server.handler = {
                MockResponse(200, """{"promptFeedback":{"blockReason":"SAFETY"}}""")
            }
            val provider = TestConfigs.provider(
                id = "gemini",
                style = "gemini",
                baseUrl = server.baseUrl,
                model = "gemini-test",
                apiKey = "k",
            )
            val translator = TestConfigs.translator(TestConfigs.config(provider))

            val error = expectApiException { translator.translate(listOf("Hello")) }
            assertEquals("ai_blocked", error.code)
            assertTrue(error.message!!.contains("安全策略"))
        }
    }
}
