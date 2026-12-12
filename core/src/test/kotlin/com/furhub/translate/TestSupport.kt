// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import com.furhub.core.AiProviderConfig
import com.furhub.core.ApiException
import com.furhub.core.AppConfig
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

// ---------------------------------------------------------------- 本地 mock HTTP 服务

internal data class MockRequest(
    val method: String,
    val path: String,
    val query: String?,
    val headers: Map<String, String>,
    val body: String,
) {
    fun header(name: String): String? = headers[name.lowercase()]
}

internal data class MockResponse(
    val status: Int,
    val body: String,
    val contentType: String = "application/json; charset=utf-8",
)

/** JDK 自带 com.sun.net.httpserver 的极简 mock；线程安全，可统计并发。 */
internal class MockHttpServer : AutoCloseable {
    val requests = CopyOnWriteArrayList<MockRequest>()
    val inFlight = AtomicInteger()
    val maxInFlight = AtomicInteger()

    @Volatile
    var handler: (MockRequest) -> MockResponse = {
        MockResponse(404, """{"error":{"message":"no handler"}}""")
    }

    private val pool = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "mock-ai-server").apply { isDaemon = true }
    }

    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { http ->
        http.createContext("/") { exchange -> handle(exchange) }
        http.setExecutor(pool)
        http.start()
    }

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"
    val lastRequest: MockRequest get() = requests.last()
    val requestCount: Int get() = requests.size

    private fun handle(exchange: HttpExchange) {
        val now = inFlight.incrementAndGet()
        maxInFlight.updateAndGet { maxOf(it, now) }
        try {
            val body = exchange.requestBody.use { it.readBytes().toString(StandardCharsets.UTF_8) }
            val headers = exchange.requestHeaders.entries.associate { (key, values) ->
                key.lowercase() to (values.firstOrNull() ?: "")
            }
            val request = MockRequest(
                method = exchange.requestMethod,
                path = exchange.requestURI.path ?: "/",
                query = exchange.requestURI.rawQuery,
                headers = headers,
                body = body,
            )
            requests += request
            val response = handler(request)
            val bytes = response.body.toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", response.contentType)
            exchange.sendResponseHeaders(response.status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        } catch (_: Exception) {
            runCatching { exchange.sendResponseHeaders(500, -1) }
        } finally {
            inFlight.decrementAndGet()
            runCatching { exchange.close() }
        }
    }

    override fun close() {
        server.stop(0)
        pool.shutdownNow()
    }
}

// ---------------------------------------------------------------- 配置 / 调用辅助

internal object TestConfigs {
    fun provider(
        id: String = "mock-openai",
        name: String = "Mock Provider",
        style: String = "openai",
        baseUrl: String,
        model: String = "test-model",
        apiKey: String = "test-key",
    ): AiProviderConfig = AiProviderConfig(
        id = id,
        name = name,
        style = style,
        baseUrl = baseUrl,
        model = model,
        apiKey = apiKey,
    )

    fun config(provider: AiProviderConfig, activeProviderId: String? = provider.id): AppConfig =
        AppConfig(aiProviders = listOf(provider), activeProviderId = activeProviderId)

    fun translator(config: AppConfig): Translator = Translator { config }
}

internal fun expectApiException(block: suspend () -> Unit): ApiException {
    try {
        runBlocking { block() }
    } catch (e: ApiException) {
        return e
    }
    throw AssertionError("预期抛出 ApiException，但调用成功")
}

// ---------------------------------------------------------------- 三种协议的 mock 响应

internal fun openAiResponse(content: String): MockResponse = MockResponse(
    200,
    buildJsonObject {
        putJsonArray("choices") {
            addJsonObject {
                put("index", 0)
                putJsonObject("message") {
                    put("role", "assistant")
                    put("content", content)
                }
            }
        }
    }.toString(),
)

internal fun anthropicResponse(content: String): MockResponse = MockResponse(
    200,
    buildJsonObject {
        put("id", "msg_test")
        put("type", "message")
        put("role", "assistant")
        putJsonArray("content") {
            addJsonObject {
                put("type", "text")
                put("text", content)
            }
        }
        put("stop_reason", "end_turn")
    }.toString(),
)

internal fun geminiResponse(vararg parts: String): MockResponse = MockResponse(
    200,
    buildJsonObject {
        putJsonArray("candidates") {
            addJsonObject {
                putJsonObject("content") {
                    put("role", "model")
                    putJsonArray("parts") {
                        parts.forEach { part ->
                            addJsonObject { put("text", part) }
                        }
                    }
                }
                put("finishReason", "STOP")
            }
        }
    }.toString(),
)

/** 根据请求里的 JSON 段数回显等长译文数组（用于并发/缓存测试）。 */
internal fun echoBatchResponse(userContent: String): MockResponse {
    // 新 prompt（Translator vNext）会在批量正文前附加「前文语境」段落，用户消息不再一定是
    // 纯 JSON 数组；这里从不带语境/带语境两种格式里都取出「待翻译正文」的 JSON 数组。
    val segments = Json.parseToJsonElement(extractUserJsonArray(userContent)).jsonArray
    val translations = buildJsonArray {
        segments.forEachIndexed { index, _ -> add("译文第${index + 1}段") }
    }
    return openAiResponse(translations.toString())
}

/** 取出用户消息里的正文 JSON 数组：兼容纯数组 / 带「【待翻译正文…】」语境前缀两种格式。 */
internal fun extractUserJsonArray(userContent: String): String {
    val trimmed = userContent.trim()
    if (trimmed.startsWith("[")) return trimmed
    val marker = trimmed.lastIndexOf("【待翻译正文")
    val from = if (marker >= 0) marker else 0
    val start = trimmed.indexOf('[', from)
    val end = trimmed.lastIndexOf(']')
    return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
}

// ---------------------------------------------------------------- 请求体解析辅助

internal fun requestJson(request: MockRequest): JsonObject =
    Json.parseToJsonElement(request.body).jsonObject

internal fun openAiSystemPrompt(request: MockRequest): String =
    requestJson(request)["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content

internal fun openAiUserContent(request: MockRequest): String =
    requestJson(request)["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonPrimitive.content

internal fun anthropicSystemPrompt(request: MockRequest): String =
    requestJson(request)["system"]!!.jsonPrimitive.content

internal fun anthropicUserContent(request: MockRequest): String =
    requestJson(request)["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content

internal fun geminiSystemPrompt(request: MockRequest): String =
    requestJson(request)["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!
        .jsonPrimitive.content

internal fun geminiUserContent(request: MockRequest): String =
    requestJson(request)["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!
        .jsonPrimitive.content
