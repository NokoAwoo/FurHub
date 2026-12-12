// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import com.furhub.core.AiProviderConfig
import com.furhub.core.ApiException
import com.furhub.core.AppConfig
import com.furhub.core.AppJson
import com.furhub.core.ProviderInfo
import com.furhub.core.SimpleResult
import com.furhub.core.TranslateResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * AI 翻译器：支持 OpenAI 兼容 / Anthropic / Gemini 三种协议风格。
 *
 * 由 AppCore 依赖的公共 API（请勿更改签名）：
 *  - [providers] 列出已配置厂商（不含 API Key）
 *  - [translate] 批量翻译（内部自动分批、并行、缓存、重试）
 *  - [test] 用固定样例真实调用某厂商，返回连接结果与译文样例
 *
 * 并发控制：同一厂商同时最多 [MAX_CONCURRENCY_PER_PROVIDER] 个 HTTP 请求，
 * 单次 translate 内部的分段请求会并行但受该信号量约束。
 */
class Translator(
    private val configProvider: () -> AppConfig,
    /** 可选的磁盘缓存文件；传 null 则只用进程内存 LRU（老调用方无需修改）。 */
    private val cacheFile: File? = null,
) {

    /**
     * 向后兼容老调用 `Translator { config }`：
     * 主构造函数第二个参数不是函数类型，尾随 lambda 只能绑定到「最后一个参数」，
     * 所以单独提供一个只接收 configProvider 的重载（等价于 cacheFile = null，纯内存缓存）。
     */
    constructor(configProvider: () -> AppConfig) : this(configProvider, null)

    companion object {
        /** 单次调用最多段数。 */
        const val MAX_SEGMENTS = 40

        /** 单次调用最多字符数。 */
        const val MAX_CHARS = 16_000

        /** 内存 LRU 缓存条数上限。 */
        const val CACHE_CAPACITY = 1000

        /** 磁盘持久化缓存条数上限（超出按 lastUsed 淘汰最旧）。 */
        const val PERSIST_CACHE_CAPACITY = 500

        /** 同一厂商最大并发 HTTP 请求数。 */
        const val MAX_CONCURRENCY_PER_PROVIDER = 3

        /** 单批最多段数（控制单次请求的上下文与输出长度）。 */
        internal const val BATCH_MAX_SEGMENTS = 8

        /** 单批最多字符数。 */
        internal const val BATCH_MAX_CHARS = 6000

        /** 429/5xx/网络失败时的退避基数（毫秒），只重试一次。 */
        internal const val RETRY_BACKOFF_MS = 800L

        private const val MAX_ATTEMPTS = 2
        private const val ANTHROPIC_VERSION = "2023-06-01"
        private const val ANTHROPIC_MAX_TOKENS = 8192
        private const val GEMINI_MAX_OUTPUT_TOKENS = 8192

        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .callTimeout(180, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }

        private val GEMINI_SAFETY_CATEGORIES = listOf(
            "HARM_CATEGORY_SEXUALLY_EXPLICIT",
            "HARM_CATEGORY_HARASSMENT",
            "HARM_CATEGORY_HATE_SPEECH",
            "HARM_CATEGORY_DANGEROUS_CONTENT",
        )

        private val GEMINI_BLOCKED_FINISH_REASONS = setOf(
            "SAFETY",
            "PROHIBITED_CONTENT",
            "BLOCKLIST",
            "SPII",
        )
    }

    /** 测试可调小，避免重试用例变慢。 */
    internal var retryBackoffMs: Long = RETRY_BACKOFF_MS

    private val cache = TranslationCache(
        cacheFile = cacheFile,
        memoryCapacity = CACHE_CAPACITY,
        persistCapacity = PERSIST_CACHE_CAPACITY,
    )
    private val semaphores = ConcurrentHashMap<String, Semaphore>()

    // ---------------------------------------------------------------- 公共 API

    fun providers(): List<ProviderInfo> {
        val config = safeConfig()
        return config.aiProviders.map { p ->
            ProviderInfo(
                id = p.id,
                name = p.name.ifBlank { p.id },
                style = p.style,
                model = p.model,
                baseUrl = p.baseUrl,
                configured = p.apiKey.isNotBlank(),
            )
        }
    }

    suspend fun translate(texts: List<String>, providerId: String? = null, target: String? = null, context: String? = null): TranslateResponse {
        if (texts.isEmpty()) throw ApiException("bad_request", "没有需要翻译的文本")
        val totalChars = texts.sumOf { it.length }
        if (texts.size > MAX_SEGMENTS || totalChars > MAX_CHARS) {
            throw ApiException(
                "too_large",
                "单次翻译内容过多（最多 $MAX_SEGMENTS 段 / $MAX_CHARS 字符），请分批翻译",
            )
        }

        val config = safeConfig()
        val provider = resolveProvider(config, providerId)
        val targetLang = resolveTarget(config, target)
        val startedAt = System.currentTimeMillis()

        val results = arrayOfNulls<String>(texts.size)
        // 文本 -> 出现的下标；重复段落只请求一次
        val pending = LinkedHashMap<String, MutableList<Int>>()
        texts.forEachIndexed { index, text ->
            if (text.isBlank()) {
                results[index] = text
                return@forEachIndexed
            }
            val cached = cache.get(cacheKey(provider.id, targetLang, text))
            if (cached != null) {
                results[index] = cached
                return@forEachIndexed
            }
            pending.getOrPut(text) { mutableListOf() }.add(index)
        }

        if (pending.isNotEmpty()) {
            val uniqueTexts = pending.keys.toList()
            val translated = translateAll(provider, targetLang, uniqueTexts, context)
            if (translated.size != uniqueTexts.size) {
                throw ApiException("ai_bad_response", "AI 厂商返回的译文数量与原文不一致，请重试")
            }
            uniqueTexts.forEachIndexed { i, text ->
                val value = translated[i]
                cache.put(cacheKey(provider.id, targetLang, text), value)
                pending[text]?.forEach { results[it] = value }
            }
        }

        val out = texts.indices.map { results[it] ?: "" }
        // 节流写盘：最多每 2 秒或累计 10 条变更落盘一次；写入失败不影响本次翻译结果
        withContext(Dispatchers.IO) { cache.flushIfDue() }
        return TranslateResponse(
            translations = out,
            provider = provider.name.ifBlank { provider.id },
            ms = System.currentTimeMillis() - startedAt,
        )
    }

    suspend fun test(providerId: String): SimpleResult {
        val config = safeConfig()
        val provider = try {
            resolveProvider(config, providerId.ifBlank { null })
        } catch (e: ApiException) {
            return SimpleResult(false, e.message ?: "尚未配置 AI 翻译厂商（设置 → AI 翻译）")
        }
        val targetLang = resolveTarget(config, null)
        return try {
            val sample = translateOne(provider, targetLang, TranslationPrompt.SAMPLE_TEXT)
            SimpleResult(true, "连接成功", sample)
        } catch (e: ApiException) {
            SimpleResult(false, e.message ?: "连接失败")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            SimpleResult(false, "连接失败：${e.message?.take(160) ?: e.javaClass.simpleName}")
        }
    }

    // ---------------------------------------------------------------- 缓存（测试/诊断用）

    /** 当前内存缓存条数。 */
    internal fun cachedCount(): Int = cache.memoryCount()

    /** 当前磁盘索引条数（未持久化或未写盘时为内存中已索引的数量）。 */
    internal fun persistedCacheCount(): Int = cache.persistedCount()

    /** 立即写盘（测试与退出前使用；失败静默忽略）。 */
    internal fun flushCacheNow() = cache.flushNow()

    internal fun clearCache() = cache.clear()

    // ---------------------------------------------------------------- 配置解析

    private fun safeConfig(): AppConfig =
        runCatching { configProvider() }.getOrDefault(AppConfig())

    private fun resolveProvider(config: AppConfig, providerId: String?): AiProviderConfig {
        val all = config.aiProviders
        if (all.isEmpty()) {
            throw notConfigured("尚未配置 AI 翻译厂商与 API Key（设置 → AI 翻译）")
        }
        val wanted = providerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: config.activeProviderId?.trim()?.takeIf { it.isNotEmpty() }
        val provider = if (wanted != null) {
            all.firstOrNull { it.id == wanted }
                ?: all.firstOrNull { it.id.equals(wanted, ignoreCase = true) }
                ?: throw notConfigured("找不到 AI 厂商配置「$wanted」，请检查设置")
        } else {
            all.firstOrNull { it.apiKey.isNotBlank() } ?: all.first()
        }
        if (provider.apiKey.isBlank()) {
            throw notConfigured("厂商「${provider.name}」尚未填写 API Key（设置 → AI 翻译）")
        }
        if (provider.baseUrl.isBlank()) {
            throw notConfigured("厂商「${provider.name}」的 Base URL 未配置（设置 → AI 翻译）")
        }
        if (provider.model.isBlank()) {
            throw notConfigured("厂商「${provider.name}」的模型未配置（设置 → AI 翻译）")
        }
        return provider
    }

    private fun resolveTarget(config: AppConfig, target: String?): String =
        target?.trim()?.takeIf { it.isNotEmpty() }
            ?: config.targetLang.trim().takeIf { it.isNotEmpty() }
            ?: "zh-CN"

    private fun notConfigured(message: String) = ApiException("ai_not_configured", message)

    // ---------------------------------------------------------------- 批量 / 分批 / 并行

    private suspend fun translateAll(
        provider: AiProviderConfig,
        targetLang: String,
        texts: List<String>,
        context: String? = null,
    ): List<String> {
        val baseContext = context?.trim().orEmpty()
        if (texts.size == 1) return listOf(translateOne(provider, targetLang, texts[0], baseContext))

        val chunks = chunkTexts(texts)
        val out = arrayOfNulls<String>(texts.size)
        coroutineScope {
            chunks.map { chunk ->
                async {
                    // 每批带上「前一批的最后 1-2 段」作为前文语境，保证指代/人称/术语一致
                    val prevTail = texts.subList(maxOf(0, chunk.start - 2), chunk.start).joinToString("\n")
                    val chunkContext = listOf(baseContext, prevTail).filter { it.isNotBlank() }.joinToString("\n")
                    val translated = translateChunk(provider, targetLang, chunk.texts, chunkContext)
                    chunk.texts.indices.forEach { i -> out[chunk.start + i] = translated[i] }
                }
            }.awaitAll()
        }
        return out.map { it ?: "" }
    }

    private data class Chunk(val start: Int, val texts: List<String>)

    private fun chunkTexts(texts: List<String>): List<Chunk> {
        val chunks = ArrayList<Chunk>()
        var start = 0
        var current = ArrayList<String>()
        var chars = 0
        texts.forEachIndexed { index, text ->
            if (current.isNotEmpty() && (current.size >= BATCH_MAX_SEGMENTS || chars + text.length > BATCH_MAX_CHARS)) {
                chunks += Chunk(start, current)
                start = index
                current = ArrayList()
                chars = 0
            }
            current += text
            chars += text.length
        }
        if (current.isNotEmpty()) chunks += Chunk(start, current)
        return chunks
    }

    /** 一批段落：优先一次请求拿 JSON 数组；解析失败/条数不符时降级逐段重试。 */
    private suspend fun translateChunk(
        provider: AiProviderConfig,
        targetLang: String,
        texts: List<String>,
        context: String? = null,
    ): List<String> {
        if (texts.size == 1) return listOf(translateOne(provider, targetLang, texts[0], context))
        val raw = callModel(
            provider,
            TranslationPrompt.system(targetLang),
            TranslationPrompt.batchUser(texts, context),
        )
        val parsed = TranslationParser.parse(raw, texts.size)
        if (parsed != null && parsed.size == texts.size && parsed.all { it.isNotBlank() }) {
            return parsed
        }
        val out = ArrayList<String>(texts.size)
        for (text in texts) out += translateOne(provider, targetLang, text, context)
        return out
    }

    /** 单段翻译：传纯文本，模型直接返回译文（也容忍它返回单元素 JSON 数组）。 */
    private suspend fun translateOne(provider: AiProviderConfig, targetLang: String, text: String, context: String? = null): String {
        val raw = callModel(provider, TranslationPrompt.system(targetLang), TranslationPrompt.singleUser(text, context))
        val parsed = TranslationParser.parse(raw, 1)
        val single = parsed?.firstOrNull()?.trim()
        if (single.isNullOrEmpty()) {
            throw ApiException("ai_bad_response", "AI 厂商返回了空译文，请稍后重试")
        }
        return single
    }

    // ---------------------------------------------------------------- HTTP 调用（协议分发）

    private suspend fun callModel(provider: AiProviderConfig, system: String, user: String): String =
        semaphoreFor(provider.id).withPermit {
            withContext(Dispatchers.IO) { requestText(provider, system, user) }
        }

    private fun semaphoreFor(providerId: String): Semaphore =
        semaphores.computeIfAbsent(providerId) { Semaphore(MAX_CONCURRENCY_PER_PROVIDER) }

    private fun styleOf(provider: AiProviderConfig): String = when (provider.style.trim().lowercase()) {
        "anthropic", "claude" -> "anthropic"
        "gemini", "google" -> "gemini"
        else -> "openai"
    }

    private fun requestText(provider: AiProviderConfig, system: String, user: String): String {
        var attempt = 1
        while (true) {
            try {
                return requestOnce(provider, system, user)
            } catch (transient: TransientFailure) {
                if (attempt >= MAX_ATTEMPTS) throw transient.apiError
                attempt++
                sleepQuietly(retryBackoffMs * (attempt - 1))
            }
        }
    }

    private fun requestOnce(provider: AiProviderConfig, system: String, user: String): String {
        val (code, body) = try {
            executeHttp(provider, system, user)
        } catch (e: SocketTimeoutException) {
            throw TransientFailure(ApiException("ai_timeout", "AI 服务响应超时，请检查网络后重试"))
        } catch (e: InterruptedIOException) {
            throw TransientFailure(ApiException("ai_timeout", "AI 服务响应超时，请检查网络后重试"))
        } catch (e: UnknownHostException) {
            throw TransientFailure(ApiException("ai_network", "无法连接 AI 服务：域名解析失败，请检查网络"))
        } catch (e: IOException) {
            throw TransientFailure(
                ApiException("ai_network", "无法连接 AI 服务（${e.message?.take(120) ?: "网络异常"}），请检查网络后重试"),
            )
        }

        if (code in 200..299) return extract(provider, body)

        when {
            code == 401 || code == 403 ->
                throw ApiException(
                    "ai_auth",
                    "API Key 无效或无权限（HTTP $code），请在「设置 → AI 翻译」中检查密钥",
                )
            code == 429 || code >= 500 ->
                throw TransientFailure(
                    ApiException("ai_upstream", "厂商限流/服务异常，请稍后重试（HTTP $code）"),
                )
            else ->
                throw ApiException(
                    "ai_http_$code",
                    "请求被 AI 厂商拒绝（HTTP $code）：${body.take(200)}",
                )
        }
    }

    private fun executeHttp(provider: AiProviderConfig, system: String, user: String): Pair<Int, String> {
        val request = when (styleOf(provider)) {
            "anthropic" -> anthropicRequest(provider, system, user)
            "gemini" -> geminiRequest(provider, system, user)
            else -> openAiRequest(provider, system, user)
        }
        client.newCall(request).execute().use { response ->
            return response.code to (response.body?.string() ?: "")
        }
    }

    private fun baseRequest(url: String): Request.Builder = Request.Builder()
        .url(url)
        .header("Content-Type", "application/json")
        .header("Accept", "application/json")
        .header("User-Agent", "FurHub/1.0 AI-Translate")

    /** OpenAI 兼容：{base}/chat/completions + Authorization: Bearer。 */
    private fun openAiRequest(provider: AiProviderConfig, system: String, user: String): Request {
        val body = buildJsonObject {
            put("model", provider.model)
            put("temperature", 0.65)
            put("stream", false)
            put("frequency_penalty", 0.15)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "system")
                    put("content", system)
                }
                addJsonObject {
                    put("role", "user")
                    put("content", user)
                }
            }
        }.toString()
        return baseRequest(AiUrls.openAiChat(provider.baseUrl))
            .header("Authorization", "Bearer ${provider.apiKey.trim()}")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
    }

    /** Anthropic：{base}/messages + x-api-key + anthropic-version。 */
    private fun anthropicRequest(provider: AiProviderConfig, system: String, user: String): Request {
        val body = buildJsonObject {
            put("model", provider.model)
            put("max_tokens", ANTHROPIC_MAX_TOKENS)
            put("temperature", 0.65)
            put("system", system)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    put("content", user)
                }
            }
        }.toString()
        return baseRequest(AiUrls.anthropicMessages(provider.baseUrl))
            .header("x-api-key", provider.apiKey.trim())
            .header("anthropic-version", ANTHROPIC_VERSION)
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
    }

    /** Gemini：{base}/models/{model}:generateContent?key=。 */
    private fun geminiRequest(provider: AiProviderConfig, system: String, user: String): Request {
        val body = buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    addJsonObject { put("text", system) }
                }
            }
            putJsonArray("contents") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        addJsonObject { put("text", user) }
                    }
                }
            }
            putJsonObject("generationConfig") {
                put("temperature", 0.65)
                put("maxOutputTokens", GEMINI_MAX_OUTPUT_TOKENS)
            }
            putJsonArray("safetySettings") {
                for (category in GEMINI_SAFETY_CATEGORIES) {
                    addJsonObject {
                        put("category", category)
                        put("threshold", "BLOCK_ONLY_HIGH")
                    }
                }
            }
        }.toString()
        val url = AiUrls.geminiGenerate(provider.baseUrl, provider.model, provider.apiKey.trim())
        return baseRequest(url)
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
    }

    // ---------------------------------------------------------------- 响应解析

    private fun extract(provider: AiProviderConfig, raw: String): String {
        val root = runCatching { AppJson.parseToJsonElement(raw) }.getOrNull()
        if (root !is JsonObject) {
            throw ApiException("ai_bad_response", "AI 厂商返回内容无法解析：${raw.take(200)}")
        }
        val errorField = root["error"]
        if (errorField != null && errorField !== JsonNull) {
            val message = if (errorField is JsonObject) {
                (errorField["message"] as? JsonPrimitive)?.content ?: errorField.toString()
            } else {
                errorField.toString()
            }
            throw ApiException("ai_upstream", "AI 厂商返回错误：${message.take(200)}")
        }
        return when (styleOf(provider)) {
            "anthropic" -> extractAnthropic(root)
            "gemini" -> extractGemini(root, raw)
            else -> extractOpenAi(root, raw)
        }
    }

    private fun extractOpenAi(root: JsonObject, raw: String): String {
        val first = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        val message = first?.get("message") as? JsonObject
        val text = textOf(message?.get("content")) ?: textOf(first?.get("text"))
        return text?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw ApiException("ai_bad_response", "AI 厂商没有返回译文：${raw.take(200)}")
    }

    private fun extractAnthropic(root: JsonObject): String {
        val content = root["content"] as? JsonArray
        val text = content?.joinToString("") { block ->
            ((block as? JsonObject)?.get("text") as? JsonPrimitive)?.content ?: ""
        }
        return text?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw ApiException(
                "ai_bad_response",
                "Claude 未返回译文${(root["stop_reason"] as? JsonPrimitive)?.content?.let { "（stop_reason=$it）" } ?: ""}",
            )
    }

    private fun extractGemini(root: JsonObject, raw: String): String {
        val candidates = root["candidates"] as? JsonArray
        if (candidates.isNullOrEmpty()) {
            val blockReason = ((root["promptFeedback"] as? JsonObject)?.get("blockReason") as? JsonPrimitive)?.content
                ?: ((root["error"] as? JsonObject)?.get("status") as? JsonPrimitive)?.content
            throw if (blockReason != null) {
                ApiException("ai_blocked", "Gemini 安全策略拦截了本次翻译（$blockReason），请更换厂商或调整内容")
            } else {
                ApiException("ai_bad_response", "Gemini 没有返回候选结果：${raw.take(200)}")
            }
        }
        val candidate = candidates[0] as? JsonObject
        val parts = (candidate?.get("content") as? JsonObject)?.get("parts") as? JsonArray
        val text = parts?.joinToString("") { block ->
            textOf((block as? JsonObject)?.get("text")) ?: ""
        }
        val trimmed = text?.trim()
        if (!trimmed.isNullOrEmpty()) return trimmed
        val finishReason = (candidate?.get("finishReason") as? JsonPrimitive)?.content
        throw if (finishReason != null && finishReason in GEMINI_BLOCKED_FINISH_REASONS) {
            ApiException("ai_blocked", "Gemini 安全策略拦截了本次翻译（$finishReason），请更换厂商或调整内容")
        } else {
            ApiException(
                "ai_bad_response",
                "Gemini 未返回译文${finishReason?.let { "（finishReason=$it）" } ?: ""}",
            )
        }
    }

    private fun textOf(element: JsonElement?): String? = when {
        element == null || element === JsonNull -> null
        element is JsonPrimitive -> element.content
        element is JsonArray -> element.joinToString("") { part ->
            ((part as? JsonObject)?.get("text") as? JsonPrimitive)?.content ?: ""
        }.takeIf { it.isNotEmpty() }
        else -> null
    }

    // ---------------------------------------------------------------- 内部工具

    private class TransientFailure(val apiError: ApiException) : Exception(apiError.message)

    private fun sleepQuietly(ms: Long) {
        if (ms <= 0) return
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun cacheKey(providerId: String, target: String, text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$providerId|$target|$text".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

}
