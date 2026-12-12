// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import android.app.Activity
import android.content.pm.ActivityInfo
import android.media.MediaPlayer
import android.net.Uri
import android.view.ViewGroup
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.furhub.app.data.SiteImage
import com.furhub.app.ui.theme.Fur
import kotlinx.coroutines.delay

/**
 * 视频播放（原生 VideoView）：
 * 直连地址 + 站点请求头由 [com.furhub.app.data.AppRepo.resolveImage] 解析好后传进来，
 * 通过 VideoView.setVideoURI(uri, headers) 播放（e621 webm / InkBunny / SoFurry 等）。
 */

internal data class VideoMedia(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val poster: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val originalUrl: String? = null,
) {
    /** 展示宽高比（宽/高），未知时 16:9。 */
    val aspectRatio: Float
        get() {
            val w = width ?: 0
            val h = height ?: 0
            if (w > 0 && h > 0) return (w.toFloat() / h).coerceIn(0.56f, 2.4f)
            return 16f / 9f
        }
}

private fun videoMmss(ms: Int): String {
    val total = (ms.coerceAtLeast(0)) / 1000
    val m = total / 60
    val s = total % 60
    return "%d:%02d".format(m, s)
}

/** VideoView 的持有者：避免把 View 放进 Compose 状态导致额外重组。 */
private class VideoHandle {
    var view: VideoView? = null
    var lastUrl: String? = null
    var retryKey: Int = -1
}

// ----------------------------------------------------------------------------
//  详情页内嵌播放器
// ----------------------------------------------------------------------------

@Composable
internal fun VideoPlayerInline(
    media: VideoMedia,
    paused: Boolean,
    onFullscreen: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val holder = remember { VideoHandle() }
    var prepared by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var durationMs by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableIntStateOf(0) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var started by remember { mutableStateOf(false) }
    val retryKey = retry

    LaunchedEffect(media.url) {
        started = false
        prepared = false
        playing = false
        durationMs = 0
        positionMs = 0
        buffering = true
        error = null
    }
    LaunchedEffect(paused) {
        if (paused) {
            runCatching { holder.view?.pause() }
            playing = false
        }
    }
    LaunchedEffect(playing, prepared) {
        while (playing && prepared && !paused) {
            holder.view?.let { view ->
                if (view.duration > 0) durationMs = view.duration
                positionMs = view.currentPosition.coerceAtLeast(0)
            }
            delay(250)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { holder.view?.stopPlayback() }
            holder.view = null
        }
    }

    fun togglePlay() {
        val view = holder.view ?: return
        if (error != null) return
        try {
            if (view.isPlaying) {
                view.pause()
                playing = false
            } else {
                view.start()
                playing = true
                started = true
            }
        } catch (e: Exception) {
            error = "播放失败：${e.message ?: "未知错误"}"
        }
    }

    Box(modifier.background(Color.Black)) {
        if (error == null || holder.view != null) {
            AndroidView(
                factory = { c ->
                    VideoView(c).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        setOnPreparedListener { mp: MediaPlayer ->
                            prepared = true
                            durationMs = mp.duration
                            buffering = false
                        }
                        setOnCompletionListener {
                            playing = false
                            positionMs = durationMs
                        }
                        setOnErrorListener { _, what, extra ->
                            error = "视频加载失败（$what / $extra）"
                            playing = false
                            buffering = false
                            true
                        }
                        setOnInfoListener { _, what, _ ->
                            when (what) {
                                MediaPlayer.MEDIA_INFO_BUFFERING_START -> buffering = true
                                MediaPlayer.MEDIA_INFO_BUFFERING_END,
                                MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START,
                                MediaPlayer.MEDIA_INFO_VIDEO_TRACK_LAGGING,
                                -> buffering = false
                            }
                            true
                        }
                    }.also { holder.view = it }
                },
                modifier = Modifier.fillMaxSize(),
                update = { view ->
                    holder.view = view
                    if (holder.lastUrl != media.url || holder.retryKey != retryKey) {
                        holder.lastUrl = media.url
                        holder.retryKey = retryKey
                        prepared = false
                        playing = false
                        buffering = true
                        positionMs = 0
                        error = null
                        runCatching {
                            view.setVideoURI(Uri.parse(media.url), HashMap(media.headers))
                            view.requestFocus()
                        }.onFailure { error = "视频地址无效：${it.message ?: "解析失败"}" }
                    }
                },
            )
        }

        // 未开始播放时用封面占位（VideoView 准备好之前是黑屏）
        if (!started && error == null) {
            media.poster?.let { poster ->
                SiteImage(
                    proxyUrl = poster,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    placeholder = Color(0xFF0A0812),
                )
            }
        }

        if (error != null) {
            Column(
                Modifier.fillMaxSize().padding(18.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Rounded.BrokenImage, null, tint = Fur.amber, modifier = Modifier.size(30.dp))
                Spacer(Modifier.height(8.dp))
                Text(
                    error ?: "视频加载失败",
                    color = Fur.dim,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "重试",
                        color = Fur.text,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x33FFFFFF))
                            .clickable { retry = retry + 1 }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                    media.originalUrl?.let { original ->
                        Text(
                            "原站打开",
                            color = Fur.accent2,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x1A33E1FF))
                                .clickable { postOpenExternal(ctx, original) }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        } else {
            if (!prepared || buffering) {
                CircularProgressIndicator(
                    color = Fur.accent2,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.align(Alignment.Center).size(30.dp),
                )
            }
            if (prepared && !playing) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(62.dp)
                        .clip(CircleShape)
                        .background(Color(0x99000000))
                        .clickable { togglePlay() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        contentDescription = "播放",
                        tint = Color.White,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
            if (prepared) {
                VideoControlBar(
                    playing = playing,
                    durationMs = durationMs,
                    positionMs = positionMs,
                    onTogglePlay = { togglePlay() },
                    onSeek = { target ->
                        runCatching { holder.view?.seekTo(target) }
                        positionMs = target
                    },
                    fullscreenAction = {
                        onFullscreen(runCatching { holder.view?.currentPosition }.getOrNull() ?: positionMs)
                    },
                    // 控制条放在播放器内部底部安全区：留出内边距，不与上方作品角标/评分重叠
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
    }
}

// ----------------------------------------------------------------------------
//  全屏播放器（独立覆盖层，返回键 / 返回手势可退出）
// ----------------------------------------------------------------------------

@Composable
internal fun VideoPlayerFullscreen(
    media: VideoMedia,
    startPositionMs: Int,
    onClose: (Int) -> Unit,
) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val configuration = LocalConfiguration.current
    val holder = remember { VideoHandle() }
    var prepared by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var durationMs by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableIntStateOf(startPositionMs.coerceAtLeast(0)) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val retryKey = retry

    // 全屏控件显隐：点击画面切换；3 秒无操作自动淡出（进度条一起淡出）
    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableIntStateOf(0) }
    fun pokeControls() {
        controlsVisible = true
        interactionTick++
    }

    fun currentPosition(): Int = runCatching { holder.view?.currentPosition }.getOrNull() ?: positionMs

    BackHandler { onClose(currentPosition()) }

    // 全屏播放：横屏（不再重建 Activity，manifest 已声明 configChanges）
    DisposableEffect(Unit) {
        val previous = activity?.requestedOrientation
        runCatching {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose {
            runCatching {
                activity?.requestedOrientation = previous ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }
    // 沉浸式：隐藏系统状态栏/导航栏，下滑/横滑临时唤出；横竖屏切换后重新隐藏
    LaunchedEffect(configuration) {
        val window = activity?.window ?: return@LaunchedEffect
        runCatching {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    // 退出全屏：恢复系统栏
    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                val window = activity?.window
                if (window != null) {
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.show(WindowInsetsCompat.Type.systemBars())
                    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                }
            }
        }
    }
    // 3 秒无操作自动隐藏控件（拖动进度条 / 点按钮会重置计时）
    LaunchedEffect(controlsVisible, interactionTick, error) {
        if (controlsVisible && error == null) {
            delay(3_000)
            controlsVisible = false
        }
    }
    LaunchedEffect(playing, prepared) {
        while (playing && prepared) {
            holder.view?.let { view ->
                if (view.duration > 0) durationMs = view.duration
                positionMs = view.currentPosition.coerceAtLeast(0)
            }
            delay(250)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { holder.view?.stopPlayback() }
            holder.view = null
        }
    }

    fun togglePlay() {
        val view = holder.view ?: return
        if (error != null) return
        runCatching {
            if (view.isPlaying) {
                view.pause()
                playing = false
            } else {
                view.start()
                playing = true
            }
        }.onFailure { error = "播放失败：${it.message ?: "未知错误"}" }
        pokeControls()
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { c ->
                VideoView(c).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setOnPreparedListener { mp: MediaPlayer ->
                        prepared = true
                        durationMs = mp.duration
                        buffering = false
                        if (startPositionMs > 0) runCatching { seekTo(startPositionMs) }
                        runCatching { start() }
                        playing = true
                    }
                    setOnCompletionListener {
                        playing = false
                        positionMs = durationMs
                        pokeControls()
                    }
                    setOnErrorListener { _, what, extra ->
                        error = "视频加载失败（$what / $extra）"
                        playing = false
                        buffering = false
                        true
                    }
                    setOnInfoListener { _, what, _ ->
                        when (what) {
                            MediaPlayer.MEDIA_INFO_BUFFERING_START -> buffering = true
                            MediaPlayer.MEDIA_INFO_BUFFERING_END,
                            MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START,
                            -> buffering = false
                        }
                        true
                    }
                }.also { holder.view = it }
            },
            modifier = Modifier.fillMaxSize(),
            update = { view ->
                holder.view = view
                if (holder.lastUrl != media.url || holder.retryKey != retryKey) {
                    holder.lastUrl = media.url
                    holder.retryKey = retryKey
                    prepared = false
                    playing = false
                    buffering = true
                    error = null
                    runCatching {
                        view.setVideoURI(Uri.parse(media.url), HashMap(media.headers))
                        view.requestFocus()
                    }.onFailure { error = "视频地址无效：${it.message ?: "解析失败"}" }
                }
            },
        )

        // 点击画面切换控件显隐（这层在视频之上、控件之下：点空白处切换，控件自身点击不会误触）
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    if (controlsVisible) controlsVisible = false else pokeControls()
                },
        )

        if (error != null) {
            Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Rounded.BrokenImage, null, tint = Fur.amber, modifier = Modifier.size(34.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    error ?: "视频加载失败",
                    color = Fur.dim,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "重试",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x33FFFFFF))
                            .clickable { pokeControls(); retry = retry + 1 }
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                    )
                    Text(
                        "退出",
                        color = Fur.accent2,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x1A33E1FF))
                            .clickable { onClose(currentPosition()) }
                            .padding(horizontal = 18.dp, vertical = 9.dp),
                    )
                }
            }
        } else {
            if (!prepared || buffering) {
                CircularProgressIndicator(
                    color = Fur.accent2,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.align(Alignment.Center).size(36.dp),
                )
            }
            // 顶部/底部控件都放在安全区内：顶部 statusBars、底部 navigationBars，并留 10~12dp 间距；
            // 控件隐藏时整组淡出（进度条一起淡出），点击画面可再次淡入。
            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(260)),
            ) {
                Box(Modifier.fillMaxSize()) {
                    Row(
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color(0xB3000000), Color.Transparent)))
                            .statusBarsPadding()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PostGlassIcon(Icons.Rounded.ArrowBack, "退出全屏") {
                            onClose(currentPosition())
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "视频播放",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                            )
                            Text(
                                "点击画面显隐控件 · 返回手势可退出",
                                color = Color.White.copy(alpha = 0.55f),
                                fontSize = 9.5.sp,
                                maxLines = 1,
                            )
                        }
                        media.originalUrl?.let { original ->
                            PostGlassIcon(Icons.Rounded.OpenInNew, "原站打开") {
                                postOpenExternal(ctx, original)
                            }
                        }
                    }

                    if (prepared && !playing) {
                        Box(
                            Modifier
                                .align(Alignment.Center)
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(Color(0x99000000))
                                .clickable { togglePlay() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.PlayArrow,
                                "播放",
                                tint = Color.White,
                                modifier = Modifier.size(40.dp),
                            )
                        }
                    }

                    if (prepared) {
                        Column(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(horizontal = 12.dp)
                                .padding(bottom = 10.dp),
                        ) {
                            VideoControlBar(
                                playing = playing,
                                durationMs = durationMs,
                                positionMs = positionMs,
                                onTogglePlay = { togglePlay() },
                                onSeek = { target ->
                                    interactionTick++
                                    controlsVisible = true
                                    runCatching { holder.view?.seekTo(target) }
                                    positionMs = target
                                },
                                fullscreenAction = null,
                                onInteraction = { pokeControls() },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------------
//  共用控制条
// ----------------------------------------------------------------------------

@Composable
private fun VideoControlBar(
    playing: Boolean,
    durationMs: Int,
    positionMs: Int,
    onTogglePlay: () -> Unit,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
    fullscreenAction: (() -> Unit)? = null,
    onInteraction: () -> Unit = {},
) {
    var scrubbing by remember { mutableStateOf(false) }
    var scrub by remember { mutableFloatStateOf(0f) }
    val base = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val shown = if (scrubbing) scrub else base
    Column(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Slider(
            value = shown,
            onValueChange = {
                scrubbing = true
                scrub = it
                onInteraction()
            },
            onValueChangeFinished = {
                if (durationMs > 0) onSeek((scrub * durationMs).toInt())
                scrubbing = false
                onInteraction()
            },
            modifier = Modifier.fillMaxWidth(),
            colors = SliderDefaults.colors(
                thumbColor = Fur.accent2,
                activeTrackColor = Fur.accent,
                inactiveTrackColor = Color(0x40FFFFFF),
            ),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onInteraction(); onTogglePlay() }, modifier = Modifier.size(44.dp)) {
                Icon(
                    if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playing) "暂停" else "播放",
                    tint = Color.White,
                    modifier = Modifier.size(23.dp),
                )
            }
            Text(
                "${videoMmss(positionMs)} / ${videoMmss(durationMs)}",
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 10.5.sp,
            )
            Spacer(Modifier.weight(1f))
            if (fullscreenAction != null) {
                IconButton(onClick = { onInteraction(); fullscreenAction() }, modifier = Modifier.size(44.dp)) {
                    Icon(
                        Icons.Rounded.Fullscreen,
                        contentDescription = "全屏",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}
