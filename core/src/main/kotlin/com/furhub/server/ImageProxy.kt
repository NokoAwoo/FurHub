// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.server

import com.furhub.core.Http
import com.furhub.core.ensureDir
import com.furhub.sites.WeasylSite
import okhttp3.Request
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/** 图片代理 + 磁盘缓存：补 Referer/UA、规避防盗链、离线缓存。 */
class ImageProxy(private val cacheDir: File) {
    private val dir = ensureDir(File(cacheDir, "img"))
    private val counter = AtomicInteger(0)
    private val maxBytes = 400L * 1024 * 1024

    fun fetch(url: String, referer: String?): Pair<ByteArray, String> {
        val file = cacheFile(url)
        if (file.exists() && file.length() > 0) {
            val bytes = file.readBytes()
            if (bytes.isNotEmpty()) return bytes to sniff(bytes, url)
        }
        val b = Request.Builder().url(url).header("User-Agent", userAgentFor(url, referer))
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        if (!referer.isNullOrBlank()) b.header("Referer", referer)
        Http.client.newCall(b.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("image HTTP ${resp.code}")
            val bytes = resp.body?.bytes() ?: throw RuntimeException("empty image")
            val type = resp.header("Content-Type")?.substringBefore(";") ?: sniff(bytes, url)
            if (bytes.size in 1..(20 * 1024 * 1024)) {
                runCatching {
                    val tmp = File(dir, file.name + ".tmp")
                    tmp.writeBytes(bytes)
                    tmp.renameTo(file)
                }
            }
            maybeEvict()
            return bytes to type
        }
    }

    /** 下载到磁盘缓存并返回文件（视频/大文件用；带大小上限，超出抛异常）。 */
    fun ensureFile(url: String, referer: String?, maxBytes: Long = 80L * 1024 * 1024): File {
        val file = cacheFile(url)
        if (file.exists() && file.length() > 0) return file
        val b = Request.Builder().url(url).header("User-Agent", userAgentFor(url, referer))
            .header("Accept", "*/*")
        if (!referer.isNullOrBlank()) b.header("Referer", referer)
        Http.client.newCall(b.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("file HTTP ${resp.code}")
            val bodyStream = resp.body?.byteStream() ?: throw RuntimeException("empty body")
            val tmp = File(dir, file.name + ".part")
            var written = 0L
            bodyStream.use { input ->
                java.io.FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        written += n
                        if (written > maxBytes) {
                            tmp.delete()
                            throw RuntimeException("file too large")
                        }
                        output.write(buf, 0, n)
                    }
                }
            }
            tmp.renameTo(file)
            maybeEvict()
            return file
        }
    }

    fun contentTypeOf(file: File, url: String): String {
        val head = ByteArray(16)
        return try {
            java.io.FileInputStream(file).use { it.read(head) }
            sniff(head, url)
        } catch (_: Exception) {
            "application/octet-stream"
        }
    }

    private fun cacheFile(url: String): File {
        val md = MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
        val name = md.joinToString("") { "%02x".format(it) }
        return File(dir, name)
    }

    private fun maybeEvict() {
        if (counter.incrementAndGet() % 97 != 0) return
        try {
            val files = dir.listFiles() ?: return
            var total = files.sumOf { it.length() }
            if (total <= maxBytes) return
            files.sortedBy { it.lastModified() }.forEach { f ->
                if (total <= maxBytes * 3 / 4) return
                val len = f.length()
                if (f.delete()) total -= len
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        /**
         * 图片请求 UA：默认用全局浏览器伪装 UA（多数站点 CDN 需要），
         * **Weasyl 例外**：主站与 cdn.weasyl.com 的 Cloudflare WAF 会 403「Chrome/Mozilla 伪装流量」，
         * 必须用 App 自报 UA（真机 2026-12 实测，见 docs/site-research/weasyl.md §11）。
         */
        fun userAgentFor(url: String, referer: String? = null): String =
            if (isWeasylImage(url, referer)) WeasylSite.USER_AGENT else Http.UA

        /** URL 主机或 Referer 指向 weasyl（cdn.weasyl.com / www.weasyl.com）。 */
        fun isWeasylImage(url: String, referer: String? = null): Boolean {
            val host = try {
                URL(url).host.lowercase()
            } catch (_: Exception) {
                ""
            }
            if (host == "weasyl.com" || host.endsWith(".weasyl.com")) return true
            return referer?.lowercase()?.contains("weasyl.com") == true
        }

        fun sniff(bytes: ByteArray, url: String): String {
            if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return "image/jpeg"
            if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte()) return "image/png"
            if (bytes.size >= 6 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte()) return "image/gif"
            if (bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[8] == 'W'.code.toByte()) return "image/webp"
            if (bytes.size >= 12 && bytes[4] == 'f'.code.toByte() && bytes[8] == 'a'.code.toByte()) return "image/avif"
            if (bytes.size >= 5 && bytes[4] == 'f'.code.toByte()) return "video/mp4"
            return when {
                url.contains(".gif") -> "image/gif"
                url.contains(".png") -> "image/png"
                url.contains(".webp") -> "image/webp"
                url.contains(".mp4") -> "video/mp4"
                else -> "image/jpeg"
            }
        }
    }
}
