// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub

import android.content.Context
import com.furhub.core.Platform
import java.io.File

class AndroidPlatform(private val ctx: Context) : Platform {
    override val dataDir: File get() = ctx.filesDir
    override val cacheDir: File get() = ctx.cacheDir
    override val versionName: String
        get() = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    override val mode: String = "app"

    override fun readAsset(path: String): ByteArray? = try {
        ctx.assets.open(path).use { it.readBytes() }
    } catch (_: Exception) {
        null
    }
}
