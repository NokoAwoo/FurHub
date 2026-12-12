// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.data

import com.furhub.app.ui.Route

/** 站内链接识别：把各站点 URL 映射成 App 内部路由；识别 FA 系列导航。 */
object LinkMapper {

    data class SeriesNav(
        val first: String? = null,
        val prev: String? = null,
        val next: String? = null,
        val last: String? = null,
        val index: Int? = null,
        val total: Int? = null,
    )

    fun mapUrl(rawUrl: String?): Route? {
        if (rawUrl.isNullOrBlank()) return null
        val url = rawUrl.trim()
        return try {
            val host = url.substringAfter("://").substringBefore('/').lowercase()
            when {
                host.endsWith("furaffinity.net") -> faRoute(url)
                host.endsWith("e621.net") || host.endsWith("e926.net") -> e621Route(url)
                host.endsWith("pixiv.net") || host.endsWith("pximg.net") -> pixivRoute(url)
                host.endsWith("inkbunny.net") -> inkbunnyRoute(url)
                host.endsWith("sofurry.com") -> sofurryRoute(url)
                host.endsWith("furbooru.org") -> furbooruRoute(url)
                host.endsWith("rule34.xxx") -> rule34Route(url)
                else -> null
            }
        } catch (_: Exception) { null }
    }

    private fun faRoute(url: String): Route? {
        Regex("furaffinity\\.net/view/(\\d+)").find(url)?.let { return Route.Detail("furaffinity", it.groupValues[1]) }
        Regex("furaffinity\\.net/user/([^/?#]+)").find(url)?.let { return Route.Artist("furaffinity", it.groupValues[1]) }
        Regex("furaffinity\\.net/(?:gallery|favorites|scraps)/([^/?#]+)").find(url)?.let { return Route.Artist("furaffinity", it.groupValues[1]) }
        return null
    }

    private fun e621Route(url: String): Route? {
        Regex("e(?:621|926)\\.net/posts/(\\d+)").find(url)?.let { return Route.Detail("e621", it.groupValues[1]) }
        Regex("e(?:621|926)\\.net/posts/(\\d+)").find(url)?.let { return Route.Detail("e621", it.groupValues[1]) }
        Regex("e(?:621|926)\\.net/users/([^/?#]+)").find(url)?.let { return Route.Artist("e621", it.groupValues[1]) }
        return null
    }

    private fun pixivRoute(url: String): Route? {
        Regex("pixiv\\.net/(?:en/)?artworks/(\\d+)").find(url)?.let { return Route.Detail("pixiv", it.groupValues[1]) }
        Regex("pixiv\\.net/(?:en/)?users/(\\d+)").find(url)?.let { return Route.Artist("pixiv", it.groupValues[1]) }
        return null
    }

    private fun inkbunnyRoute(url: String): Route? {
        Regex("[?&]submission_id=(\\d+)").find(url)?.let { return Route.Detail("inkbunny", it.groupValues[1]) }
        Regex("inkbunny\\.net/([^/?#]+)/?$").find(url)?.let { m ->
            val name = m.groupValues[1]
            if (name.isNotBlank() && name !in setOf("index.php", "api_documentation")) return Route.Artist("inkbunny", name)
        }
        return null
    }

    private fun sofurryRoute(url: String): Route? {
        Regex("sofurry\\.com/submission/([A-Za-z0-9]+)").find(url)?.let { return Route.Detail("sofurry", it.groupValues[1]) }
        Regex("sofurry\\.com/user/([^/?#]+)").find(url)?.let { return Route.Artist("sofurry", it.groupValues[1]) }
        return null
    }

    private fun furbooruRoute(url: String): Route? {
        Regex("furbooru\\.org/images/(\\d+)").find(url)?.let { return Route.Detail("furbooru", it.groupValues[1]) }
        Regex("furbooru\\.org/profiles/([^/?#]+)").find(url)?.let { return Route.Artist("furbooru", it.groupValues[1]) }
        return null
    }

    private fun rule34Route(url: String): Route? {
        Regex("[?&]id=(\\d+)").find(url)?.let { return Route.Detail("rule34", it.groupValues[1]) }
        return null
    }

    /** 从简介 HTML 中识别 FIRST/PREV/NEXT/END/LAST 等系列导航链接。 */
    fun extractSeries(descriptionHtml: String?): SeriesNav? {
        if (descriptionHtml.isNullOrBlank()) return null
        val out = HashMap<String, String>()
        Regex("<a\\s[^>]*href=[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)</a>", RegexOption.IGNORE_CASE)
            .findAll(descriptionHtml)
            .forEach { m ->
                val href = m.groupValues[1]
                val text = m.groupValues[2].replace(Regex("<[^>]+>"), " ").trim().lowercase()
                val key = when {
                    Regex("\\b(first|第一篇|首篇|最早|head|begin)\\b").containsMatchIn(text) -> "first"
                    Regex("\\b(prev|previous|上一篇|上篇|前篇|back)\\b").containsMatchIn(text) -> "prev"
                    Regex("\\b(next|下一篇|下篇|后篇|continue)\\b").containsMatchIn(text) -> "next"
                    Regex("\\b(end|last|最终|最後|末篇|最新|tail)\\b").containsMatchIn(text) -> "last"
                    else -> null
                }
                if (key != null && !out.containsKey(key)) out[key] = href
            }
        if (out.isEmpty()) return null
        // 从标题/正文里尝试解析 (3/12) 这样的序号
        val idx = Regex("\\((\\d+)\\s*/\\s*(\\d+)\\)").find(descriptionHtml)?.let { it.groupValues[1].toIntOrNull() to it.groupValues[2].toIntOrNull() }
        return SeriesNav(
            first = out["first"], prev = out["prev"], next = out["next"], last = out["last"],
            index = idx?.first, total = idx?.second,
        )
    }
}
