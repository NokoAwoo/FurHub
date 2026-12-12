// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.core

/**
 * 进程级 Platform 单例：让 :core 的站点适配器能取到平台能力（目前只有 Weasyl 的 WebView 取数通道用）。
 *
 * Android 侧在 `AndroidPlatform` 构造时注册；dev server（JVM，无 WebView）不注册 → 适配器自动回退 OkHttp。
 */
object Platforms {
    @Volatile
    var platform: Platform? = null

    /**
     * 用系统 WebView（真实浏览器 TLS/JS 指纹）发请求，返回响应 body 文本；不可用/失败返回 null。
     *
     * 语义（与 [Platform.browserFetch] 一致）：
     *  - HTTP 响应（含 4xx/5xx）→ 返回 body 文本（由调用方判断内容/错误）；
     *  - 传输/JS 异常、超时、无 WebView → null（调用方回退 OkHttp）。
     */
    suspend fun browserFetch(
        url: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): String? = platform?.browserFetch(url, method, body, headers)
}
