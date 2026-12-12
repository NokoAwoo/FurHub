// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import com.furhub.app.data.Images
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.theme.Fur
import com.furhub.core.ImageRef
import kotlinx.coroutines.launch

/**
 * 全屏图片查看器（覆盖层，不是独立路由）：
 * - 左右翻页（HorizontalPager）
 * - 双击 / 双指缩放，放大后单指拖动
 * - 下滑退出（以及系统返回键 / 返回手势退出，见 BackHandler）
 * - 保存原图到相册（MediaStore）
 */
@Composable
internal fun ViewerScreen(
    images: List<ImageRef>,
    startPage: Int,
    site: String,
    title: String?,
    onClose: () -> Unit,
) {
    if (images.isEmpty()) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(
        initialPage = startPage.coerceIn(0, images.lastIndex),
        pageCount = { images.size },
    )
    var zoomed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    val dragY = remember { Animatable(0f) }
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 120.dp.toPx() }

    // 系统返回键 / 返回手势退出（必须）
    BackHandler { onClose() }
    LaunchedEffect(pagerState.currentPage) { zoomed = false }
    // 打开时图片先出现、顶部/底部控件稍后渐显（退出由外层 AnimatedVisibility 负责）
    var controlsShown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { controlsShown = true }
    val controlsAlpha by animateFloatAsState(
        targetValue = if (controlsShown) 1f else 0f,
        animationSpec = tween(260),
        label = "viewerControls",
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0B0917), Color(0xFF030208))))
            .graphicsLayer {
                translationY = dragY.value
                alpha = (1f - dragY.value / 2400f).coerceIn(0.35f, 1f)
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = {
                        if (!zoomed) dragging = true
                    },
                    onVerticalDrag = { change, amount ->
                        if (zoomed) return@detectVerticalDragGestures
                        change.consume()
                        scope.launch {
                            dragY.snapTo((dragY.value + amount).coerceAtLeast(0f))
                        }
                    },
                    onDragEnd = {
                        dragging = false
                        scope.launch {
                            if (dragY.value > dismissThresholdPx) {
                                onClose()
                            } else {
                                dragY.animateTo(0f, tween(220))
                            }
                        }
                    },
                    onDragCancel = {
                        dragging = false
                        scope.launch { dragY.animateTo(0f, tween(180)) }
                    },
                )
            },
    ) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !zoomed && !dragging,
            beyondViewportPageCount = 1,
            key = { page -> "viewer-${page}-${images[page].full}" },
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            ViewerZoomableImage(
                ref = images[page],
                onZoomChanged = { on -> zoomed = on },
            )
        }

        // 顶部栏
        Row(
            Modifier
                .fillMaxWidth()
                .graphicsLayer { alpha = controlsAlpha }
                .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PostGlassIcon(Icons.Rounded.ArrowBack, "退出查看器") { onClose() }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                if (!title.isNullOrBlank()) {
                    Text(
                        title,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    "${pagerState.currentPage + 1} / ${images.size}",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 10.sp,
                )
            }
            if (saving) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        color = Fur.accent2,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                PostGlassIcon(Icons.Rounded.Download, "保存原图") {
                    if (!saving) {
                        saving = true
                        scope.launch {
                            val ref = images.getOrNull(pagerState.currentPage)
                            val message = PostMedia.saveToGallery(
                                ctx.applicationContext,
                                ref?.full,
                                title ?: "furhub_$site",
                            )
                            saving = false
                            UiBus.show(message)
                        }
                    }
                }
            }
        }

        // 底部页码圆点 + 操作提示：整体加一层 navigationBarsPadding，
        // 避免被系统导航栏（手势条 / 三键导航）遮挡。
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .graphicsLayer { alpha = controlsAlpha }
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (images.size in 2..12) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    val current = pagerState.currentPage
                    repeat(images.size) { index ->
                        Box(
                            Modifier
                                .size(if (index == current) 7.dp else 5.dp)
                                .background(
                                    if (index == current) Fur.accent2 else Color(0x66FFFFFF),
                                    androidx.compose.foundation.shape.CircleShape,
                                ),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Text(
                "下滑 / 返回 退出 · 双击或双指缩放",
                color = Color.White.copy(alpha = 0.45f),
                fontSize = 10.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// ----------------------------------------------------------------------------
//  可缩放单页
// ----------------------------------------------------------------------------

@Composable
private fun ViewerZoomableImage(ref: ImageRef, onZoomChanged: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    var scale by remember(ref.full) { mutableFloatStateOf(1f) }
    var offset by remember(ref.full) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    val request = remember(ref.full) { Images.request(ctx, ref.full) }

    fun clampOffset(candidate: Offset, currentScale: Float): Offset {
        if (currentScale <= 1.001f) return Offset.Zero
        val maxX = (currentScale - 1f) * containerSize.width / 2f
        val maxY = (currentScale - 1f) * containerSize.height / 2f
        return Offset(
            candidate.x.coerceIn(-maxX, maxX),
            candidate.y.coerceIn(-maxY, maxY),
        )
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .pointerInput(ref.full) {
                awaitEachGesture {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed == 0) break
                        if (pressed >= 2) {
                            // 双指缩放 + 平移
                            val zoomChange = event.calculateZoom()
                            val pan = event.calculatePan()
                            val nextScale = (scale * zoomChange).coerceIn(1f, 6f)
                            if (nextScale != scale || pan != Offset.Zero) {
                                scale = nextScale
                                offset = if (nextScale <= 1.001f) {
                                    Offset.Zero
                                } else {
                                    clampOffset(offset + pan, nextScale)
                                }
                                onZoomChanged(nextScale > 1.001f)
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) change.consume()
                                }
                            }
                        } else if (scale > 1.001f) {
                            // 放大后单指拖动查看细节
                            val pan = event.calculatePan()
                            if (pan != Offset.Zero) {
                                offset = clampOffset(offset + pan, scale)
                                event.changes.forEach { change ->
                                    if (change.positionChanged()) change.consume()
                                }
                            }
                        }
                    }
                    if (scale <= 1.001f) {
                        scale = 1f
                        offset = Offset.Zero
                        onZoomChanged(false)
                    }
                }
            }
            .pointerInput(ref.full) {
                detectTapGestures(
                    onDoubleTap = { tap ->
                        if (scale > 1.01f) {
                            scale = 1f
                            offset = Offset.Zero
                            onZoomChanged(false)
                        } else {
                            val target = 2.5f
                            val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
                            scale = target
                            offset = clampOffset((tap - center) * (1f - target), target)
                            onZoomChanged(true)
                        }
                    },
                )
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
        contentAlignment = Alignment.Center,
    ) {
        if (request == null) {
            Text("图片地址无效", color = Fur.faint, fontSize = 12.sp)
        } else {
            SubcomposeAsyncImage(
                model = request,
                imageLoader = Images.loader,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
                loading = {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(
                            color = Fur.accent2,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                },
                error = {
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Rounded.BrokenImage, null, tint = Fur.faint, modifier = Modifier.size(30.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("图片加载失败", color = Fur.faint, fontSize = 12.sp)
                    }
                },
            )
        }
    }
}
