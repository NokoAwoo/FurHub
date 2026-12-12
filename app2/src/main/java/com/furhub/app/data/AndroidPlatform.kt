// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.data

import android.content.Context
import com.furhub.app.net.WebViewFetcher
import com.furhub.core.Platform
import com.furhub.core.Platforms
import java.io.File

class AndroidPlatform(private val ctx: Context) : Platform {
    init {
        // 供 :core 站点适配器（Weasyl）取到 WebView 取数通道；dev/JVM 无此实现则自动回退 OkHttp
        Platforms.platform = this
    }

    override val dataDir: File get() = ctx.filesDir
    override val cacheDir: File get() = ctx.cacheDir
    override val versionName: String
        get() = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "2.0.0"
        } catch (_: Exception) {
            "2.0.0"
        }
    override val mode: String = "native"
    override fun readAsset(path: String): ByteArray? = null

    /** Weasyl 的 Cloudflare 按 TLS/HTTP 指纹拦 OkHttp → 用系统 WebView（真实 Chrome 指纹）取数。 */
    override suspend fun browserFetch(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): String? = WebViewFetcher.fetch(ctx, url, method, body, headers)
}
