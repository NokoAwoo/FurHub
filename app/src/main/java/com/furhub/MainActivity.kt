// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import com.furhub.core.ConfigStore
import com.furhub.core.DebugLog
import com.furhub.core.SiteAuth
import com.furhub.server.AppCore
import com.furhub.server.MiniServer
import com.furhub.sites.Registry
import com.furhub.translate.Translator
import org.json.JSONObject
import java.io.File

class MainActivity : Activity() {
    companion object {
        private const val REQ_WEB_LOGIN = 4101
    }

    private lateinit var webView: WebView
    private var server: MiniServer? = null
    private var core: AppCore? = null
    private var store: ConfigStore? = null
    private var serverPort: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { t, e ->
                val detail = t.name + ": " + e.stackTraceToString().take(8000)
                DebugLog.add("crash", detail.take(4000))
                runCatching { File(filesDir, "last-crash.txt").writeText(detail) }
                prev?.uncaughtException(t, e)
            }
        }
        setupWindow()

        val platform = AndroidPlatform(this)
        val cfgStore = ConfigStore(File(platform.dataDir, "config.json"))
        store = cfgStore
        val translator = Translator({ cfgStore.load() }, File(platform.dataDir, "translation-cache.json"))
        core = AppCore(platform, cfgStore, Registry.sites(), translator)

        val srv = MiniServer { req -> core!!.handle(req) }
        server = srv
        val port = srv.start(18760)
        serverPort = port

        CookieManager.getInstance().setAcceptCookie(true)
        webView = WebView(this)
        setupWebView(port)
        setContentView(webView)
        webView.alpha = 0f
        runCatching { webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
        // 升级后强制清一次 WebView HTTP 缓存，避免加载到旧版 JS/CSS
        val version = platform.versionName
        val stampFile = File(filesDir, "web_version.txt")
        val prevVersion = runCatching { if (stampFile.exists()) stampFile.readText().trim() else "" }.getOrDefault("")
        if (prevVersion != version) {
            runCatching { webView.clearCache(true) }
            runCatching { stampFile.writeText(version) }
            DebugLog.add("boot", "web cache cleared for upgrade -> $version")
        }
        webView.loadUrl("http://127.0.0.1:$port/?v=" + android.net.Uri.encode(version))
    }

    private fun setupWindow() {
        val bg = Color.parseColor("#07060D")
        window.statusBarColor = bg
        window.navigationBarColor = bg
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = 0
    }

    private fun setupWebView(port: Int) {
        val dark = Color.parseColor("#07060D")
        webView.setBackgroundColor(dark)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadsImagesAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.addJavascriptInterface(JsBridge(), "FurHubNative")
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                Log.d("FurHubWeb", "${msg.message()} @ ${msg.sourceId()}:${msg.lineNumber()}")
                DebugLog.add("web", "${msg.message()} @ ${msg.sourceId()}:${msg.lineNumber()}")
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == "127.0.0.1" || url.host == "localhost") return false
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                    true
                } catch (_: Exception) {
                    true
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                Log.d("FurHubWeb", "loaded ${url ?: ""} (port $port)")
                if (view != null && view.alpha < 1f) {
                    view.animate().alpha(1f).setDuration(220).start()
                }
            }
        }
    }

    inner class JsBridge {
        @JavascriptInterface
        fun webLogin(site: String, url: String?, label: String?) {
            runOnUiThread { launchWebLogin(site, url, label) }
        }

        @JavascriptInterface
        fun version(): String = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.1.0"
        } catch (_: Exception) {
            "1.1.0"
        }

        @JavascriptInterface
        fun toast(text: String) {
            runOnUiThread { Toast.makeText(this@MainActivity, text, Toast.LENGTH_SHORT).show() }
        }

        @JavascriptInterface
        fun openExternal(url: String) {
            runOnUiThread {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            }
        }

        @JavascriptInterface
        fun vibrate(ms: Int) {
            runOnUiThread {
                runCatching {
                    val v = getSystemService(VIBRATOR_SERVICE) as android.os.Vibrator
                    @Suppress("DEPRECATION")
                    v.vibrate(ms.coerceIn(5, 80).toLong())
                }
            }
        }

        /** 保存图片到系统相册（APK 内 WebView 的下载按钮走这里）。url 可以是 /img?s=.. 相对地址。 */
        @JavascriptInterface
        fun saveImage(url: String, filename: String?) {
            Thread {
                val ok = runCatching { saveImageInternal(url, filename) }.getOrDefault(false)
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        if (ok) "已保存到相册 · Pictures/FurHub" else "保存失败，可长按图片或点原站打开",
                        Toast.LENGTH_SHORT,
                    ).show()
                    DebugLog.add("save", "saveImage ok=$ok url=${url.take(120)}")
                }
            }.start()
        }
    }

    private fun saveImageInternal(rawUrl: String, filename: String?): Boolean {
        val abs = when {
            rawUrl.startsWith("http://") || rawUrl.startsWith("https://") -> rawUrl
            rawUrl.startsWith("/") -> "http://127.0.0.1:$serverPort$rawUrl"
            else -> return false
        }
        val request = okhttp3.Request.Builder()
            .url(abs)
            .header("User-Agent", com.furhub.core.Http.UA)
            .build()
        val body = com.furhub.core.Http.client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return false
            resp.body?.bytes() ?: return false
        }
        if (body.isEmpty()) return false
        val name = (filename?.takeIf { it.isNotBlank() } ?: "furhub_${System.currentTimeMillis()}").let {
            if (it.contains('.')) it else "$it.jpg"
        }
        val mime = com.furhub.server.ImageProxy.sniff(body, abs)
        val resolver = contentResolver
        return if (android.os.Build.VERSION.SDK_INT >= 29) {
            val collection = if (mime.startsWith("video/")) {
                android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
                put(
                    android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    if (mime.startsWith("video/")) android.os.Environment.DIRECTORY_MOVIES + "/FurHub"
                    else android.os.Environment.DIRECTORY_PICTURES + "/FurHub",
                )
            }
            val uri = resolver.insert(collection, values) ?: return false
            resolver.openOutputStream(uri)?.use { it.write(body) } ?: return false
            true
        } else {
            val dir = java.io.File(getExternalFilesDir(null), "saved").apply { mkdirs() }
            val file = java.io.File(dir, name)
            file.writeBytes(body)
            true
        }
    }

    private fun launchWebLogin(site: String, url: String?, label: String?) {
        val intent = Intent(this, WebLoginActivity::class.java)
        intent.putExtra(WebLoginActivity.EXTRA_SITE, site)
        if (!url.isNullOrBlank()) intent.putExtra(WebLoginActivity.EXTRA_URL, url)
        if (!label.isNullOrBlank()) intent.putExtra(WebLoginActivity.EXTRA_LABEL, label)
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_WEB_LOGIN)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_WEB_LOGIN) return
        val site = data?.getStringExtra(WebLoginActivity.RESULT_SITE) ?: ""
        if (resultCode == WebLoginActivity.RESULT_OK_CODE && site.isNotEmpty()) {
            val cookie = data?.getStringExtra(WebLoginActivity.RESULT_COOKIE) ?: ""
            val extraJson = data?.getStringExtra(WebLoginActivity.RESULT_EXTRA) ?: "{}"
            val display = data?.getStringExtra(WebLoginActivity.RESULT_DISPLAY) ?: "网页验证"
            val extra = mutableMapOf<String, String>()
            runCatching {
                val o = JSONObject(extraJson)
                for (k in o.keys()) extra[k] = o.optString(k)
            }
            val auth = SiteAuth(cookie = cookie, extra = extra, displayName = display)
            store?.update { it.copy(auth = it.auth + (site to auth)) }
            DebugLog.add("weblogin", "saved $site cookies (${cookie.length} chars, ua=${extra["ua"]?.length ?: 0} chars)")
            notifyWebLogin(site, cookie.isNotBlank())
        } else {
            notifyWebLogin(site, false)
        }
    }

    private fun notifyWebLogin(site: String, ok: Boolean) {
        val payload = JSONObject().apply {
            put("site", site)
            put("ok", ok)
        }
        val jsArg = JSONObject.quote(payload.toString())
        webView.evaluateJavascript("window.__furHubWebLogin && window.__furHubWebLogin($jsArg)", null)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val web = if (::webView.isInitialized) webView else null
        if (web != null && web.canGoBack()) {
            web.goBack()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onDestroy() {
        runCatching { server?.stop() }
        runCatching {
            if (::webView.isInitialized) {
                webView.stopLoading()
                webView.destroy()
            }
        }
        super.onDestroy()
    }
}
