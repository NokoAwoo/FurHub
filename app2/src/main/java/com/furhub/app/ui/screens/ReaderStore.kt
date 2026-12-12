// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import android.content.Context
import org.json.JSONArray

/**
 * 阅读器本地偏好与译文缓存（SharedPreferences）。
 *
 * - 主题 / 行距 / 阅读模式 / 选择的 AI 厂商 / 阅读进度按小说 key（site:id）持久化；
 * - 译文按 (site:id, providerId) 分组缓存为 JSON 数组，退出阅读器再进来可直接恢复；
 * - 只保存普通数值与译文文本，不保存 Cookie / API Key。
 */
internal object ReaderStore {
    private const val FILE = "furhub_reader"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun theme(ctx: Context): String = sp(ctx).getString("theme", null) ?: "night"
    fun setTheme(ctx: Context, id: String) {
        sp(ctx).edit().putString("theme", id).apply()
    }

    fun line(ctx: Context): String = sp(ctx).getString("line", null) ?: "normal"
    fun setLine(ctx: Context, id: String) {
        sp(ctx).edit().putString("line", id).apply()
    }

    fun mode(ctx: Context, key: String): String = sp(ctx).getString("mode.$key", null) ?: "original"
    fun setMode(ctx: Context, key: String, mode: String) {
        sp(ctx).edit().putString("mode.$key", mode).apply()
    }

    fun provider(ctx: Context, key: String): String? = sp(ctx).getString("provider.$key", null)
    fun setProvider(ctx: Context, key: String, id: String) {
        sp(ctx).edit().putString("provider.$key", id).apply()
    }

    fun progress(ctx: Context, key: String): Float =
        runCatching { sp(ctx).getFloat("progress.$key", 0f) }.getOrDefault(0f).coerceIn(0f, 1f)

    fun setProgress(ctx: Context, key: String, ratio: Float) {
        if (ratio <= 0f) return
        runCatching { sp(ctx).edit().putFloat("progress.$key", ratio.coerceIn(0f, 1f)).apply() }
    }

    fun translations(ctx: Context, key: String, providerId: String): List<String>? {
        val raw = runCatching { sp(ctx).getString("trans.$key.$providerId", null) }.getOrNull() ?: return null
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i -> arr.optString(i, "") }
        }.getOrNull()
    }

    fun saveTranslations(ctx: Context, key: String, providerId: String, values: List<String>) {
        runCatching {
            val arr = JSONArray()
            values.forEach { arr.put(it) }
            sp(ctx).edit().putString("trans.$key.$providerId", arr.toString()).apply()
        }
    }

    fun clearTranslations(ctx: Context, key: String, providerIds: Collection<String>) {
        runCatching {
            val editor = sp(ctx).edit()
            providerIds.forEach { editor.remove("trans.$key.$it") }
            editor.apply()
        }
    }

    /** 清理阅读器全部本地数据（译文缓存、阅读进度、外观偏好）。 */
    fun clearAll(ctx: Context) {
        runCatching { sp(ctx).edit().clear().apply() }
    }
}
