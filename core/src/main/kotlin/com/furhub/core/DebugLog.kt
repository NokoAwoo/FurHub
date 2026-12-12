// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 内存环形日志：WebView console / 未捕获异常 / 关键请求，便于在手机浏览器 /api/debug/logs 查看。 */
object DebugLog {
    private const val MAX = 400
    private val lines = ArrayDeque<String>(MAX)
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun add(tag: String, message: String) {
        if (lines.size >= MAX) lines.removeFirst()
        lines.addLast(fmt.format(Date()) + " [" + tag + "] " + message.take(2000))
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    @Synchronized
    fun clear() = lines.clear()
}
