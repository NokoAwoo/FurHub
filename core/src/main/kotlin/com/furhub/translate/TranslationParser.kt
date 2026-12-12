// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import com.furhub.core.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 模型输出的稳健解析。
 *
 * LLM 不总是严格只输出 JSON 数组，这里依次尝试：
 *  1. 直接解析（含去掉 ```json / ``` 代码围栏）；
 *  2. 取第一个 `[` 到最后一个 `]` 之间的内容解析；
 *  3. 单段模式下退化为整段文本 / JSON 字符串字面量。
 * 条数不一致或解析失败返回 null，由调用方降级逐段翻译。
 */
internal object TranslationParser {

    fun parse(raw: String, expected: Int): List<String>? {
        if (expected <= 0) return emptyList()
        val cleaned = stripFences(raw).trim()
        if (cleaned.isEmpty()) return null

        // 1) 整体就是 JSON 数组
        tryParseArray(cleaned, expected)?.let { return it }

        // 2) 从多余文字中抠出第一个 [ ... 最后一个 ]
        val bracket = bracketSlice(cleaned)
        if (bracket != null) {
            tryParseArray(bracket, expected)?.let { return it }
        }

        // 3) 单段：允许模型直接返回一段译文
        if (expected == 1) {
            val arrayText = if (cleaned.startsWith("[")) cleaned else bracket
            if (arrayText != null) {
                val element = runCatching { AppJson.parseToJsonElement(arrayText) }.getOrNull()
                if (element is JsonArray) {
                    val first = element.firstOrNull()?.let { elementToText(it) }?.trim()
                    return if (!first.isNullOrEmpty()) listOf(first) else null
                }
            }
            val single = cleanSingle(cleaned)
            return if (single.isNotEmpty()) listOf(single) else null
        }
        return null
    }

    /** 去掉 Markdown 代码围栏（```json ... ``` / ``` ... ```）。 */
    fun stripFences(raw: String): String {
        var s = raw.trim()
        if (!s.startsWith("```")) return s
        val firstNewline = s.indexOf('\n')
        s = if (firstNewline >= 0) s.substring(firstNewline + 1) else s.removePrefix("```")
        s = s.trimEnd()
        if (s.endsWith("```")) s = s.removeSuffix("```")
        return s.trim()
    }

    /** 单段译文清理：去围栏、去外层 JSON 字符串引号、去常见「译文：」前缀。 */
    fun cleanSingle(raw: String): String {
        var s = stripFences(raw).trim()
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            val unquoted = runCatching {
                (AppJson.parseToJsonElement(s) as JsonPrimitive).content
            }.getOrNull()
            if (!unquoted.isNullOrBlank()) s = unquoted.trim()
        }
        for (prefix in LABEL_PREFIXES) {
            if (s.startsWith(prefix)) {
                s = s.removePrefix(prefix).trim()
                break
            }
        }
        return s
    }

    private fun tryParseArray(text: String, expected: Int): List<String>? {
        val element = runCatching { AppJson.parseToJsonElement(text) }.getOrNull()
        if (element !is JsonArray || element.size != expected) return null
        val items = element.map { elementToText(it) }
        if (items.any { it == null }) return null
        return items.map { it!!.trim() }
    }

    private fun elementToText(element: JsonElement): String? = when {
        element === JsonNull -> null
        element is JsonPrimitive -> element.content
        element is JsonObject -> sequenceOf("translation", "text", "content", "zh")
            .mapNotNull { key -> (element[key] as? JsonPrimitive)?.content }
            .firstOrNull()
        else -> null
    }

    /** 返回 [first '['..last ']'] 的子串；没有则 null。 */
    private fun bracketSlice(text: String): String? {
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }

    private val LABEL_PREFIXES = listOf("译文：", "译文:", "翻译：", "翻译:", "Translation:", "Translation：")
}
