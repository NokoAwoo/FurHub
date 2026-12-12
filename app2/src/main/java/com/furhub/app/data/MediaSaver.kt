// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/** 保存原图/视频到系统相册（Pictures/FurHub、Movies/FurHub）。 */
object MediaSaver {
    suspend fun save(ctx: Context, proxyUrl: String?, filename: String? = null): Boolean = withContext(Dispatchers.IO) {
        val resolved = AppRepo.resolveImage(proxyUrl) ?: return@withContext false
        val req = Request.Builder().url(resolved.url).apply {
            resolved.headers.forEach { (k, v) -> header(k, v) }
        }.build()
        val bytes = try {
            com.furhub.core.Http.client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@withContext false
                r.body?.bytes() ?: return@withContext false
            }
        } catch (_: Exception) { return@withContext false }
        if (bytes.isEmpty()) return@withContext false
        val isVideo = (filename ?: "").endsWith(".mp4") || (filename ?: "").endsWith(".webm") ||
            resolved.url.contains(".mp4") || resolved.url.contains(".webm")
        val mime = if (isVideo) "video/mp4" else com.furhub.server.ImageProxy.sniff(bytes, resolved.url)
        val name = (filename ?: "furhub_${System.currentTimeMillis()}").let {
            if (it.contains('.')) it else it + (if (isVideo) ".mp4" else ".jpg")
        }
        return@withContext try {
            if (Build.VERSION.SDK_INT >= 29) {
                val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        if (isVideo) android.os.Environment.DIRECTORY_MOVIES + "/FurHub" else android.os.Environment.DIRECTORY_PICTURES + "/FurHub",
                    )
                }
                val uri = ctx.contentResolver.insert(collection, values) ?: return@withContext false
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return@withContext false
                true
            } else {
                val dir = File(ctx.getExternalFilesDir(null), "saved").apply { mkdirs() }
                FileOutputStream(File(dir, name)).use { it.write(bytes) }
                true
            }
        } catch (_: Exception) { false }
    }
}
