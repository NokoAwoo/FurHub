// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.data

import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.ImageRequest
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** 原生图片加载：直接连 CDN（绕过本地代理），按站点补 Referer/UA，带磁盘缓存。 */
object Images {
    lateinit var loader: ImageLoader
        private set

    fun init(ctx: Context) {
        val cacheDir = File(ctx.cacheDir, "img-http")
        val client = OkHttpClient.Builder()
            .cache(Cache(cacheDir, 200L * 1024 * 1024))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
        loader = ImageLoader.Builder(ctx)
            .okHttpClient(client)
            .memoryCache { MemoryCache.Builder(ctx).maxSizePercent(0.22).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(ctx.cacheDir, "img-disk"))
                    .maxSizeBytes(600L * 1024 * 1024)
                    .build()
            }
            .components {
                add(GifDecoder.Factory())
                if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory())
            }
            .crossfade(180)
            .build()
    }

    fun request(context: Context, proxyUrl: String?, crossfadeMs: Int = 180): ImageRequest? {
        val resolved = AppRepo.resolveImage(proxyUrl) ?: return null
        val builder = ImageRequest.Builder(context)
            .data(resolved.url)
            .diskCacheKey(resolved.url)
            .memoryCacheKey(resolved.url)
            .crossfade(crossfadeMs)
        resolved.headers.forEach { (k, v) -> builder.addHeader(k, v) }
        return builder.build()
    }
}

@Composable
fun SiteImage(
    proxyUrl: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholder: Color = Color(0xFF14101F),
) {
    val ctx = LocalContext.current
    val request = remember(proxyUrl) { Images.request(ctx, proxyUrl) }
    if (request == null) {
        Box(modifier.background(placeholder))
    } else {
        AsyncImage(
            model = request,
            imageLoader = Images.loader,
            contentDescription = null,
            modifier = modifier,
            contentScale = contentScale,
        )
    }
}
