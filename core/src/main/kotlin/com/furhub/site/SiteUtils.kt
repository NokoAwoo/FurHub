// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.site

import com.furhub.core.Img
import java.time.Instant
import java.time.OffsetDateTime

/** 图片代理 URL 快捷方法。 */
fun img(site: String, raw: String?): String? = Img.proxy(site, raw)

fun imgList(site: String, raws: List<String?>): List<String?> = raws.map { Img.proxy(site, it) }

/** ISO8601 → epoch millis，解析失败返回 null。 */
fun epochOf(iso: String?): Long? {
    if (iso.isNullOrBlank()) return null
    return try {
        Instant.parse(iso).toEpochMilli()
    } catch (_: Exception) {
        try {
            OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        } catch (_: Exception) {
            try {
                if (iso.all { it.isDigit() }) iso.toLongOrNull()?.let { if (it < 10_000_000_000L) it * 1000 else it } else null
            } catch (_: Exception) {
                null
            }
        }
    }
}

fun epochOfSec(sec: Long?): Long? = sec?.let { if (it in 1..9_999_999_999L) it * 1000 else it }

/** 归一化 rating：safe / questionable / explicit。 */
fun normRating(raw: String?): String? {
    val r = raw?.lowercase()?.trim() ?: return null
    return when {
        r.startsWith("s") || r == "general" || r == "0" || r == "sfw" -> "safe"
        r.startsWith("q") || r == "mature" || r == "1" -> "questionable"
        r.startsWith("e") || r == "adult" || r == "2" -> "explicit"
        else -> null
    }
}

fun ratingIsNsfw(rating: String?): Boolean = rating == "questionable" || rating == "explicit"

fun cap(vararg c: Capability): Set<Capability> = c.toSet()

fun isLoggedIn(auth: com.furhub.core.SiteAuth?): Boolean {
    if (auth == null) return false
    return !auth.cookie.isNullOrBlank() || !auth.apiKey.isNullOrBlank() ||
        (!auth.username.isNullOrBlank() && auth.extra["sid"].isNullOrBlank().not())
}
