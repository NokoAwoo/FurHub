// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.web

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 网页验证 / 登录页：在真实 WebView 里打开站点（可过 Cloudflare 人机验证 / 让用户登录），
 * 完成后把 Cookie + WebView UA + client hints 回传给 MainActivity 保存，供核心适配器重放请求。
 * 目前用于 FurAffinity 与 Pixiv。
 */
class WebLoginActivity : Activity() {
    companion object {
        const val EXTRA_SITE = "site"
        const val EXTRA_URL = "url"
        const val EXTRA_LABEL = "label"
        const val RESULT_SITE = "site"
        const val RESULT_COOKIE = "cookie"
        const val RESULT_EXTRA = "extra"
        const val RESULT_DISPLAY = "display"
        const val RESULT_OK_CODE = 1001
        const val RESULT_CANCEL_CODE = 1002
    }

    private lateinit var webView: WebView
    private var capturing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val site = intent.getStringExtra(EXTRA_SITE) ?: "furaffinity"
        val url = intent.getStringExtra(EXTRA_URL)
            ?: when (site) {
                "pixiv" -> "https://www.pixiv.net/"
                "sofurry" -> "https://www.sofurry.com/"
                "weasyl" -> "https://www.weasyl.com/"
                "inkbunny" -> "https://inkbunny.net/"
                "rule34" -> "https://rule34.xxx/"
                else -> "https://www.furaffinity.net/"
            }
        val label = intent.getStringExtra(EXTRA_LABEL) ?: "网页验证"
        val bg = Color.parseColor("#07060D")
        val barBg = Color.parseColor("#120F22")
        window.statusBarColor = bg
        window.navigationBarColor = bg

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(8), dp(8))
            setBackgroundColor(barBg)
        }
        val title = TextView(this).apply {
            text = "$label · 完成验证/登录后点右侧「完成」"
            setTextColor(Color.parseColor("#EDE9FF"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val done = Button(this).apply {
            text = "完成"
            setOnClickListener { captureAndFinish(site) }
        }
        bar.addView(title)
        bar.addView(done)

        webView = WebView(this)
        root.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(webView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.setBackgroundColor(bg)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadsImagesAutomatically = true
            mediaPlaybackRequiresUserGesture = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = WebSettings.getDefaultUserAgent(this@WebLoginActivity)
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = WebViewClient()
        webView.loadUrl(url)
    }

    private fun captureAndFinish(site: String) {
        if (capturing) return
        capturing = true
        webView.evaluateJavascript("navigator.userAgent") { uaRaw ->
            val ua = decodeJsString(uaRaw)
            val js = "(function(){var d=navigator.userAgentData||{};var b=(d.brands||[]).map(function(x){return '\"'+x.brand+'\";v=\"'+x.version+'\"'}).join(', ');return JSON.stringify({ua:navigator.userAgent,ch_ua:b,ch_mobile:(d.mobile?'?1':'?0'),ch_platform:'\"'+((d.platform)||'Android')+'\"'});})()"
            webView.evaluateJavascript(js) { hintsRaw ->
                val extra = JSONObject()
                try {
                    val hintsJson = decodeJsString(hintsRaw)
                    if (hintsJson.isNotBlank()) {
                        val obj = JSONObject(hintsJson)
                        extra.put("ua", obj.optString("ua", ua))
                        extra.put("ch_ua", obj.optString("ch_ua", ""))
                        extra.put("ch_mobile", obj.optString("ch_mobile", "?1"))
                        extra.put("ch_platform", obj.optString("ch_platform", "\"Android\""))
                    }
                } catch (_: Exception) {
                    extra.put("ua", ua)
                }
                if (extra.optString("ua").isBlank()) extra.put("ua", ua)

                val cookieHeader = collectCookies(site)
                val data = Intent().apply {
                    putExtra(RESULT_SITE, site)
                    putExtra(RESULT_COOKIE, cookieHeader)
                    putExtra(RESULT_EXTRA, extra.toString())
                    putExtra(RESULT_DISPLAY, if (site == "pixiv") "网页登录" else "网页验证")
                }
                setResult(Activity.RESULT_OK, data)
                finish()
            }
        }
    }

    private fun collectCookies(site: String): String {
        val cm = CookieManager.getInstance()
        val urls = when (site) {
            "furaffinity" -> listOf("https://www.furaffinity.net/", "https://furaffinity.net/")
            "pixiv" -> listOf("https://www.pixiv.net/", "https://www.pixiv.net/ajax/", "https://pixiv.net/")
            "sofurry" -> listOf("https://www.sofurry.com/", "https://sofurry.com/", "https://www.sofurry.com/api/")
            "weasyl" -> listOf("https://www.weasyl.com/", "https://weasyl.com/")
            "inkbunny" -> listOf("https://inkbunny.net/", "https://www.inkbunny.net/")
            "e621" -> listOf("https://e621.net/")
            "furbooru" -> listOf("https://furbooru.org/")
            "rule34" -> listOf("https://rule34.xxx/", "https://api.rule34.xxx/", "https://www.rule34.xxx/")
            else -> listOf("https://www.furaffinity.net/")
        }
        val parts = mutableListOf<String>()
        for (u in urls) {
            val c = try {
                cm.getCookie(u)
            } catch (_: Exception) {
                null
            }
            if (!c.isNullOrBlank()) parts.add(c)
        }
        val seen = mutableSetOf<String>()
        val pairs = mutableListOf<String>()
        parts.joinToString(";").split(";").forEach { seg ->
            val s = seg.trim()
            if (s.isEmpty()) return@forEach
            val name = s.substringBefore("=").trim()
            if (name.isEmpty() || !seen.add(name)) return@forEach
            pairs.add(s)
        }
        return pairs.joinToString("; ")
    }

    private fun decodeJsString(raw: String?): String {
        if (raw == null) return ""
        return try {
            val v = JSONTokener(raw).nextValue()
            if (v is String) v else raw.trim('"')
        } catch (_: Exception) {
            raw.trim('"').replace("\\\"", "\"")
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
