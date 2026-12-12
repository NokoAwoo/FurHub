// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.server

import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * 极简阻塞式 HTTP/1.1 服务器：Android 与 JVM 都可用（不依赖 com.sun.net.httpserver）。
 * 只监听 127.0.0.1，仅服务本机 WebView / 浏览器。
 */
class MiniServer(private val handler: suspend (Req) -> Resp) {
    data class Req(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        fun q(name: String): String? = query[name]
        fun q(name: String, def: String): String = query[name] ?: def
        fun bodyText(): String = String(body, Charsets.UTF_8)
    }

    data class Resp(
        val status: Int = 200,
        val contentType: String = "application/json; charset=utf-8",
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
        /** 流式返回文件（视频等大文件），优先于 body。 */
        val file: java.io.File? = null,
        /** 只发送文件的部分字节区间 [fileOffset, fileOffset+fileLength)。 */
        val fileOffset: Long = 0,
        val fileLength: Long = -1,
    )

    private val pool = Executors.newFixedThreadPool(8) { r ->
        val t = Thread(r, "furhub-http")
        t.isDaemon = true
        t
    }
    @Volatile private var serverSocket: ServerSocket? = null

    var port: Int = 0
        private set

    fun start(preferredPort: Int = 0): Int {
        val ss = ServerSocket()
        ss.reuseAddress = true
        var bound = false
        if (preferredPort > 0) {
            try {
                ss.bind(InetSocketAddress("127.0.0.1", preferredPort))
                bound = true
            } catch (_: IOException) {
            }
        }
        if (!bound) ss.bind(InetSocketAddress("127.0.0.1", 0))
        serverSocket = ss
        port = ss.localPort
        Thread({ acceptLoop(ss) }, "furhub-accept").apply { isDaemon = true }.start()
        return port
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        pool.shutdownNow()
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val socket = try {
                ss.accept()
            } catch (_: Exception) {
                break
            }
            runCatching { pool.execute { handleClient(socket) } }.onFailure { runCatching { socket.close() } }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 30_000
                val input = BufferedInputStream(s.getInputStream())
                val out = BufferedOutputStream(s.getOutputStream())
                val requestLine = readLine(input) ?: return@runCatching
                val parts = requestLine.split(" ")
                if (parts.size < 2) return@runCatching
                val method = parts[0].uppercase()
                val target = parts[1]
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                val body = if (contentLength in 1..(32 * 1024 * 1024)) {
                    val buf = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = input.read(buf, read, contentLength - read)
                        if (n < 0) break
                        read += n
                    }
                    if (read == contentLength) buf else buf.copyOf(read)
                } else ByteArray(0)

                val qi = target.indexOf('?')
                val rawPath = if (qi >= 0) target.substring(0, qi) else target
                val queryString = if (qi >= 0) target.substring(qi + 1) else ""
                val req = Req(
                    method = method,
                    path = URLDecoder.decode(rawPath, "UTF-8"),
                    query = parseQuery(queryString),
                    headers = headers,
                    body = body,
                )
                val resp = try {
                    runBlocking { handler(req) }
                } catch (e: Exception) {
                    jsonResp(500, """{"error":"internal","message":${quote(e.message ?: "internal error")}}""")
                }
                writeResp(out, method, resp)
            }.onFailure { _ ->
            }
        }
    }

    private fun writeResp(out: BufferedOutputStream, method: String, resp: Resp) {
        val bodyLen: Long = if (resp.file != null) resp.fileLength.takeIf { it >= 0 } ?: resp.file.length() else resp.body.size.toLong()
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(resp.status).append(' ').append(statusText(resp.status)).append("\r\n")
        sb.append("Content-Type: ").append(resp.contentType).append("\r\n")
        sb.append("Content-Length: ").append(bodyLen).append("\r\n")
        sb.append("Connection: close\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Methods: GET, POST, PUT, DELETE, OPTIONS\r\n")
        sb.append("Access-Control-Allow-Headers: Content-Type, Range\r\n")
        for ((k, v) in resp.headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
        if (method != "HEAD") {
            if (resp.file != null) {
                java.io.FileInputStream(resp.file).use { input ->
                    input.channel.position(resp.fileOffset)
                    val buf = ByteArray(64 * 1024)
                    var remaining = resp.fileLength.takeIf { it >= 0 } ?: resp.file.length()
                    while (remaining > 0) {
                        val toRead = minOf(buf.size.toLong(), remaining).toInt()
                        val n = input.read(buf, 0, toRead)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        remaining -= n
                    }
                }
            } else {
                out.write(resp.body)
            }
        }
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream(256)
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) {
                val raw = buf.toString("UTF-8")
                return raw.removeSuffix("\r")
            }
            buf.write(b)
            if (buf.size() > 16_384) return buf.toString("UTF-8")
        }
    }

    companion object {
        fun parseQuery(q: String): Map<String, String> {
            if (q.isBlank()) return emptyMap()
            val map = mutableMapOf<String, String>()
            for (part in q.split("&")) {
                if (part.isEmpty()) continue
                val i = part.indexOf('=')
                if (i < 0) {
                    map[URLDecoder.decode(part, "UTF-8")] = ""
                } else {
                    map[URLDecoder.decode(part.substring(0, i), "UTF-8")] = URLDecoder.decode(part.substring(i + 1), "UTF-8")
                }
            }
            return map
        }

        fun statusText(code: Int): String = when (code) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Status"
        }

        fun quote(s: String): String = buildString {
            append('"')
            for (c in s) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c.code < 32) append("\\u%04x".format(c.code)) else append(c)
                }
            }
            append('"')
        }

        fun jsonResp(status: Int, json: String): Resp = Resp(status, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))

        fun bytesResp(status: Int, type: String, bytes: ByteArray, cacheControl: String = "public, max-age=604800"): Resp =
            Resp(status, type, bytes, mapOf("Cache-Control" to cacheControl))
    }
}
