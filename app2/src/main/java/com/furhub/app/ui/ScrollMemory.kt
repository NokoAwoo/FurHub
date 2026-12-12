// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember

/**
 * 进程级滚动位置记忆：Compose 页面被 AnimatedContent 销毁后重建时，
 * 用上次的 firstVisibleItem index/offset 恢复，避免「返回后回到顶部」。
 * key 建议用稳定路由串，如 "discover"、"detail:e621:123"、"artist:fa:name"。
 */
object ScrollMemory {
    private data class Pos(val index: Int, val offset: Int)
    private val store = HashMap<String, Pos>()

    fun save(key: String, index: Int, offset: Int) {
        if (key.isBlank()) return
        store[key] = Pos(index.coerceAtLeast(0), offset)
    }

    fun index(key: String): Int = store[key]?.index ?: 0
    fun offset(key: String): Int = store[key]?.offset ?: 0
}

@Composable
fun rememberSavedStaggeredState(key: String): LazyStaggeredGridState {
    val state = rememberLazyStaggeredGridState(
        initialFirstVisibleItemIndex = ScrollMemory.index(key),
        initialFirstVisibleItemScrollOffset = ScrollMemory.offset(key),
    )
    DisposableEffect(key) {
        onDispose {
            ScrollMemory.save(key, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        }
    }
    return state
}

@Composable
fun rememberSavedListState(key: String): LazyListState {
    val state = rememberLazyListState(
        initialFirstVisibleItemIndex = ScrollMemory.index(key),
        initialFirstVisibleItemScrollOffset = ScrollMemory.offset(key),
    )
    DisposableEffect(key) {
        onDispose {
            ScrollMemory.save(key, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        }
    }
    return state
}
