// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiException(val code: String, message: String) : Exception(message)

object Http {
    /** 对站点伪装浏览器 UA；部分站点(e621 等)要求 UA 可识别。 */
    const val UA =
        "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36 FurHub/1.0"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private data class CacheEntry(val exp: Long, val value: String)
    private val cache = ConcurrentHashMap<String, CacheEntry>(64)
    private val lastHit = ConcurrentHashMap<String, Long>(16)
    private val throttleLock = Any()

    /** 每站点最小请求间隔，防止把站点打挂（也是隐私/礼貌）。 */
    suspend fun throttle(host: String, minGapMs: Long = 350) {
        var wait: Long
        synchronized(throttleLock) {
            val now = System.currentTimeMillis()
            val last = lastHit[host] ?: 0L
            wait = last + minGapMs - now
            if (wait < 0) wait = 0
            lastHit[host] = now + wait
        }
        if (wait > 0) delay(wait)
    }

    fun buildRequest(
        url: String,
        headers: Map<String, String> = emptyMap(),
        method: String = "GET",
        body: okhttp3.RequestBody? = null,
        cookie: String? = null,
    ): Request {
        val b = Request.Builder().url(url).header("User-Agent", UA)
        b.header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8,ja;q=0.7")
        for ((k, v) in headers) b.header(k, v)
        if (!cookie.isNullOrBlank()) b.header("Cookie", cookie)
        return b.method(method, body).build()
    }

    /**
     * 可取消的请求：Coroutine 超时/取消时真正 cancel OkHttp call，
     * 避免 FA 等慢站点把整个聚合搜索卡住 30s+。
     */
    private suspend fun execute(req: Request): String = suspendCancellableCoroutine { cont ->
        val call = client.newCall(req)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(c: okhttp3.Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(ApiException("network", e.message ?: "网络错误"))
            }

            override fun onResponse(c: okhttp3.Call, response: okhttp3.Response) {
                try {
                    response.use { resp ->
                        val body = resp.body?.string() ?: ""
                        if (!resp.isSuccessful) {
                            cont.resumeWithException(
                                ApiException("http_${resp.code}", "HTTP ${resp.code} ${req.url.host}${req.url.encodedPath}")
                            )
                        } else {
                            cont.resume(body)
                        }
                    }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }

    /** 可取消的原始请求：返回 (状态码, body 文本)，不会因非 2xx 抛错。 */
    suspend fun executeRaw(req: Request): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        val call = client.newCall(req)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(c: okhttp3.Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(ApiException("network", e.message ?: "网络错误"))
            }

            override fun onResponse(c: okhttp3.Call, response: okhttp3.Response) {
                try {
                    response.use { cont.resume(it.code to (it.body?.string() ?: "")) }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }

    /** 可取消的二进制请求：返回 (状态码, bytes)。 */
    suspend fun executeBytes(req: Request): Pair<Int, ByteArray> = suspendCancellableCoroutine { cont ->
        val call = client.newCall(req)
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(c: okhttp3.Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(ApiException("network", e.message ?: "网络错误"))
            }

            override fun onResponse(c: okhttp3.Call, response: okhttp3.Response) {
                try {
                    response.use { cont.resume(it.code to (it.body?.bytes() ?: ByteArray(0))) }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }

    suspend fun text(
        url: String,
        headers: Map<String, String> = emptyMap(),
        cookie: String? = null,
    ): String {
        val req = buildRequest(url, headers, cookie = cookie)
        return execute(req)
    }

    suspend fun textCached(
        url: String,
        headers: Map<String, String> = emptyMap(),
        ttlMs: Long = 120_000,
        cookie: String? = null,
        /** 只有通过校验的响应才写入缓存（例如过滤 Cloudflare 挑战页，避免缓存后一直失败）。 */
        cacheIf: ((String) -> Boolean)? = null,
    ): String {
        val key = url + "|" + headers.entries.joinToString("&") { it.key + "=" + it.value } + "|" + (cookie ?: "")
        val now = System.currentTimeMillis()
        cache[key]?.let { if (it.exp > now) return it.value }
        val value = text(url, headers, cookie)
        if (cache.size > 1200) cache.entries.removeIf { it.value.exp < now }
        if (cacheIf == null || cacheIf(value)) cache[key] = CacheEntry(now + ttlMs, value)
        return value
    }

    suspend fun postForm(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
        cookie: String? = null,
    ): String {
        val req = buildRequest(url, headers + mapOf("Content-Type" to "application/x-www-form-urlencoded"), "POST", form.toQueryString().toRequestBody(), cookie)
        return execute(req)
    }

    suspend fun postJson(
        url: String,
        json: String,
        headers: Map<String, String> = emptyMap(),
        cookie: String? = null,
    ): String {
        val req = buildRequest(url, headers + mapOf("Content-Type" to "application/json"), "POST", json.toRequestBody("application/json".toMediaType()), cookie)
        return execute(req)
    }

    fun Map<String, String>.toQueryString(): String =
        entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }

    fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
}
