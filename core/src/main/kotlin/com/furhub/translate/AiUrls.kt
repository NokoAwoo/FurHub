// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import java.net.URLEncoder

/**
 * AI 厂商接口 URL 归一化。
 *
 * 用户填写的 Base URL 形态五花八门：
 *  - `https://api.deepseek.com`            （不带版本）
 *  - `https://api.deepseek.com/v1`         （带版本）
 *  - `https://api.deepseek.com/v1/`        （带尾斜杠）
 *  - `https://api.openai.com/v1/chat/completions`（直接粘贴完整接口）
 *  - `https://open.bigmodel.cn/api/paas/v4`（版本号不是 v1）
 *  - `https://generativelanguage.googleapis.com/v1beta`（Gemini）
 *
 * 这里统一补全成可直接 POST 的地址；如果已经包含版本段或完整路径，则不再重复拼接。
 */
internal object AiUrls {

    /** OpenAI 兼容协议：`{base}/chat/completions`。 */
    fun openAiChat(baseUrl: String): String {
        val b = trimBase(baseUrl)
        if (b.endsWith("/chat/completions")) return b
        return if (isVersionSegment(b.lastPathSegment())) {
            "$b/chat/completions"
        } else {
            "$b/v1/chat/completions"
        }
    }

    /** Anthropic 协议：`{base}/messages`。 */
    fun anthropicMessages(baseUrl: String): String {
        val b = trimBase(baseUrl)
        if (b.endsWith("/messages")) return b
        return if (isVersionSegment(b.lastPathSegment())) {
            "$b/messages"
        } else {
            "$b/v1/messages"
        }
    }

    /** Gemini 协议：`{base}/models/{model}:generateContent?key={apiKey}`。 */
    fun geminiGenerate(baseUrl: String, model: String, apiKey: String): String {
        val b = trimBase(baseUrl)
        val m = model.trim().removePrefix("models/").ifEmpty { "gemini-2.0-flash" }
        val endpoint = when {
            b.contains(":generateContent") -> b
            b.endsWith("/models") -> "$b/$m:generateContent"
            isVersionSegment(b.lastPathSegment()) -> "$b/models/$m:generateContent"
            else -> "$b/v1beta/models/$m:generateContent"
        }
        if (endpoint.contains("key=")) return endpoint
        val sep = if (endpoint.contains('?')) "&" else "?"
        return endpoint + sep + "key=" + URLEncoder.encode(apiKey, "UTF-8")
    }

    fun trimBase(raw: String): String = raw.trim().trimEnd('/')

    /** 路径末段是否是版本号：v1、v4、v1beta、v2.5 …… */
    internal fun isVersionSegment(segment: String): Boolean = VERSION_RE.matches(segment)

    private fun String.lastPathSegment(): String = substringAfterLast('/')

    private val VERSION_RE = Regex("^v\\d+[a-zA-Z0-9.\\-]*$")
}
