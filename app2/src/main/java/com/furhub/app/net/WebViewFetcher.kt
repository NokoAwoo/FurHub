// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.net

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * 隐藏 WebView 取数通道（仅 Weasyl 使用）。
 *
 * 背景：Weasyl 前置 Cloudflare **按 TLS/HTTP 指纹**拦截非浏览器客户端 —— 同一 IP 下
 * curl_cffi safari17 指纹 200、chrome 指纹/OkHttp 被 403 或挑战页。OkHttp 无法伪装浏览器
 * TLS 指纹，只有系统 WebView（真实 Chrome 内核）能过；所以让 WebView 里用同源 `fetch()`
 * 取数据，再把文本回传给 Kotlin。
 *
 * 设计：
 *  - 进程级单例 WebView（不随 Activity 销毁；懒创建于主线程，`applicationContext`）；
 *  - 首次使用 `loadUrl("https://www.weasyl.com/")` 并等 `onPageFinished`（超时 15s → 本次返回 null，
 *    调用方回退 OkHttp；60s 内不重复尝试，避免反复卡网络）；
 *  - `evaluateJavascript` 执行 `fetch(url, {method, body, credentials:'include', headers})`，
 *    通过 `@JavascriptInterface` 回调把 `await text()` 结果送回（整体超时由调用方控制，默认 22s）；
 *  - Cookie：调用方传 `headers["Cookie"]` → 先写进 `CookieManager`（浏览器里 JS 不允许设置 Cookie 头）；
 *    同源登录会话（WebLoginActivity 用同一个 CookieManager）自动复用；`Origin` 也由浏览器按同源自动补；
 *  - 失败（JS 异常/超时/页面没加载好）返回 null，不抛异常，由 `WeasylSite` 回退 OkHttp。
 *
 * ⚠️ 真机注意：WebView 取数结果就是普通 HTTP 响应 body（含 4xx/5xx 的 body），
 * 调用方据内容判断；HTTP 状态码不单独回传（见 core `Platform.browserFetch` 契约）。
 */
object WebViewFetcher {
    private const val HOME = "https://www.weasyl.com/"
    private const val INIT_TIMEOUT_MS = 15_000L
    private const val INIT_RETRY_COOLDOWN_MS = 60_000L
    private const val ERR_PREFIX = "\u0000FURHUB_ERR:"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Mutex()
    private val seq = AtomicInteger(0)
    private val pending = ConcurrentHashMap<String, (String?) -> Unit>()

    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var ready = false

    @Volatile
    private var initFailedAt = 0L

    /** 用 WebView 发一次请求；返回响应 body 文本，失败返回 null。 */
    suspend fun fetch(
        context: Context,
        url: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 22_000L,
    ): String? {
        if (url.isBlank()) return null
        val appContext = context.applicationContext ?: context
        val result = withTimeoutOrNull(timeoutMs) {
            lock.withLock {
                if (!ensureReady(appContext)) return@withLock null
                execute(url, method, body, headers)
            }
        }
        return result
    }

    /** 预热（可选）：App 启动后可提前创建 WebView + 加载 weasyl 首页，避免首次取数慢。 */
    fun preload(context: Context) {
        val appContext = context.applicationContext ?: context
        mainHandler.post { runCatching { createIfNeeded(appContext, null) } }
    }

    // ---------------------------------------------------------------- 初始化

    @SuppressLint("SetJavaScriptEnabled")
    private fun createIfNeeded(ctx: Context, onFinished: ((Boolean) -> Unit)?) {
        if (ready && webView != null) {
            onFinished?.invoke(true)
            return
        }
        if (initFailedAt > 0 && System.currentTimeMillis() - initFailedAt < INIT_RETRY_COOLDOWN_MS) {
            onFinished?.invoke(false)
            return
        }
        try {
            var createdNow = false
            val wv = webView ?: WebView(ctx).also { created ->
                createdNow = true
                created.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    // 只取数据不渲染图片，省流量/提速
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                }
                CookieManager.getInstance().apply {
                    setAcceptCookie(true)
                    setAcceptThirdPartyCookies(created, true)
                }
                created.addJavascriptInterface(Bridge(), "FurHubBridge")
                created.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (ready) return
                        ready = true
                        initFailedAt = 0
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: android.webkit.WebResourceRequest?,
                        error: android.webkit.WebResourceError?,
                    ) {
                        // 主文档失败才算初始化失败（子资源失败忽略）
                        if (request?.isForMainFrame == true && !ready) {
                            initFailedAt = System.currentTimeMillis()
                        }
                    }
                }
                webView = created
            }
            if (createdNow) {
                wv.loadUrl(HOME)
            } else if (!ready) {
                // 上次加载失败/超时后重试：重新导航到首页再等 onPageFinished
                runCatching { wv.loadUrl(HOME) }
            }
            // 轮询等待 onPageFinished（最长为 INIT_TIMEOUT_MS，由外层保证）
            waitReady(wv, onFinished)
        } catch (e: Exception) {
            initFailedAt = System.currentTimeMillis()
            webView = null
            onFinished?.invoke(false)
        }
    }

    private fun waitReady(wv: WebView, onFinished: ((Boolean) -> Unit)?) {
        if (onFinished == null) return
        val deadline = System.currentTimeMillis() + INIT_TIMEOUT_MS
        val post = object : Runnable {
            override fun run() {
                when {
                    ready -> onFinished(true)
                    System.currentTimeMillis() >= deadline || initFailedAt > 0 -> onFinished(false)
                    else -> mainHandler.postDelayed(this, 120)
                }
            }
        }
        mainHandler.postDelayed(post, 120)
    }

    private suspend fun ensureReady(ctx: Context): Boolean {
        if (ready && webView != null) return true
        val ok = withTimeoutOrNull(INIT_TIMEOUT_MS) {
            suspendCancellableCoroutine<Boolean> { cont ->
                mainHandler.post {
                    createIfNeeded(ctx) { success -> if (cont.isActive) cont.resume(success) }
                }
            }
        } ?: false
        if (!ok) initFailedAt = System.currentTimeMillis()
        return ok
    }

    // ---------------------------------------------------------------- 执行 fetch

    private suspend fun execute(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): String? {
        val cookie = headers.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }?.value
        // 浏览器禁止 JS 设置 Cookie / Origin 头：Cookie 走 CookieManager，Origin 由浏览器自动补
        val jsHeaders = LinkedHashMap<String, String>()
        for ((k, v) in headers) {
            if (k.equals("Cookie", ignoreCase = true)) continue
            if (k.equals("Origin", ignoreCase = true)) continue
            jsHeaders[k] = v
        }
        val id = "f${seq.incrementAndGet()}"
        return suspendCancellableCoroutine { cont ->
            pending[id] = { text -> if (cont.isActive) cont.resume(text) }
            cont.invokeOnCancellation { mainHandler.post { pending.remove(id) } }
            mainHandler.post {
                val wv = webView
                if (wv == null || !ready) {
                    pending.remove(id)
                    if (cont.isActive) cont.resume(null)
                    return@post
                }
                if (!cookie.isNullOrBlank()) {
                    runCatching {
                        CookieManager.getInstance().apply {
                            setAcceptCookie(true)
                            setCookie(url, cookie)
                            flush()
                        }
                    }
                }
                val payload = JSONObject().apply {
                    put("id", id)
                    put("url", url)
                    put("method", method.ifBlank { "GET" })
                    if (body != null) put("body", body) else put("body", JSONObject.NULL)
                    put("headers", JSONObject(jsHeaders as Map<*, *>))
                }
                val js = """
                    (function(){
                      var p = $payload;
                      fetch(p.url, {
                        method: p.method,
                        credentials: 'include',
                        headers: p.headers,
                        body: (p.body === null || p.method === 'GET') ? undefined : p.body
                      }).then(function(r){ return r.text(); })
                        .then(function(t){ window.FurHubBridge.deliver(p.id, t); })
                        .catch(function(e){ window.FurHubBridge.deliver(p.id, '$ERR_PREFIX' + e); });
                    })();
                """.trimIndent()
                try {
                    wv.evaluateJavascript(js, null)
                } catch (e: Exception) {
                    pending.remove(id)
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private class Bridge {
        /** JS 侧回调（运行在 WebView 的 JavaBridge 线程，转到主线程处理）。 */
        @JavascriptInterface
        fun deliver(id: String, body: String) {
            mainHandler.post {
                val callback = pending.remove(id) ?: return@post
                if (body.startsWith(ERR_PREFIX)) {
                    callback(null)
                } else {
                    callback(body)
                }
            }
        }
    }
}
