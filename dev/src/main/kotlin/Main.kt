// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.dev

import com.furhub.core.ConfigStore
import com.furhub.core.Platform
import com.furhub.server.AppCore
import com.furhub.server.MiniServer
import com.furhub.sites.Registry
import com.furhub.translate.Translator
import java.io.File

/**
 * JVM 开发服务器：与 APK 内嵌服务器完全同契约。
 * 用法: ./gradlew :dev:run --args="8787"  （或 scripts/dev.sh）
 * 资源目录直接读 app/src/main/assets/web，改 Web 代码刷新浏览器即可。
 */
fun main(args: Array<String>) {
    val port = args.getOrNull(0)?.toIntOrNull() ?: 8787
    val root = findRoot()
    val webDir = File(root, "app/src/main/assets/web")
    require(webDir.isDirectory) { "找不到 Web 资源目录: $webDir" }
    val dataDir = File(root, ".devdata").also { it.mkdirs() }

    val platform = object : Platform {
        override val dataDir: File = dataDir
        override val cacheDir: File = File(dataDir, "cache").also { it.mkdirs() }
        override val versionName: String = "dev"
        override val mode: String = "dev"
        override fun readAsset(path: String): ByteArray? {
            val f = File(webDir, path.removePrefix("web/"))
            return if (f.isFile) f.readBytes() else null
        }
    }

    val store = ConfigStore(File(dataDir, "config.json"))
    val translator = Translator({ store.load() }, File(dataDir, "translation-cache.json"))
    val core = AppCore(platform, store, Registry.sites(), translator)
    val server = MiniServer { core.handle(it) }
    val realPort = server.start(port)
    println("=================================================")
    println("  FurHub dev server:  http://127.0.0.1:$realPort/")
    println("  config:             ${File(dataDir, "config.json")}")
    println("  web assets:         $webDir")
    println("=================================================")
    Thread.currentThread().join()
}

private fun findRoot(): File {
    var dir: File? = File(System.getProperty("user.dir")).absoluteFile
    repeat(4) {
        val d = dir ?: return@repeat
        if (File(d, "app/src/main/assets/web").isDirectory) return d
        dir = d.parentFile
    }
    return File(System.getProperty("user.dir")).absoluteFile
}
