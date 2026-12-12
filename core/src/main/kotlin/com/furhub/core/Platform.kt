// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.core

import java.io.File

/** Android App 与 JVM dev server 的差异点抽象。 */
interface Platform {
    val dataDir: File
    val cacheDir: File
    val versionName: String
    /** app | dev */
    val mode: String

    /** 读取 Web 静态资源；path 形如 "web/index.html"。返回 null 表示不存在。 */
    fun readAsset(path: String): ByteArray?

    /**
     * 可选能力：用**系统 WebView（真实浏览器 TLS/JS 指纹）**发一次 HTTP 请求，返回响应 body 文本。
     *
     * 用途：部分站点（Weasyl）的 Cloudflare 按 TLS/HTTP 指纹拦截非浏览器客户端（OkHttp 直连 403），
     * 只有 WebView 能过。没有 WebView 的实现（JVM dev server / 旧 app）保持默认 null。
     *
     * @param url 目标 URL
     * @param method "GET" / "POST" 等
     * @param body 请求体文本（表单编码或 JSON 已由调用方序列化好）；GET 传 null
     * @param headers 额外请求头；特殊键 `Cookie` 由平台实现写进 WebView 的 CookieManager
     *               （浏览器禁止 JS 设置 Cookie/Origin 头）；`Origin` 会被浏览器按同源自动补
     * @return HTTP 响应 body（含 4xx/5xx 的 body）；传输/JS 异常、超时、无 WebView → null
     */
    suspend fun browserFetch(
        url: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): String? = null
}

fun ensureDir(f: File): File {
    if (!f.exists()) f.mkdirs()
    return f
}
