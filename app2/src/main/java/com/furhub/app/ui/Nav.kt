// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.furhub.app.data.AppRepo
import com.furhub.core.Item

sealed interface Route {
    data object Discover : Route
    data object Search : Route
    data object Following : Route
    data object Novels : Route
    data object Me : Route
    data object Settings : Route
    data class Detail(val site: String, val id: String) : Route
    data class Artist(val site: String, val name: String) : Route
    data class Reader(val site: String, val id: String) : Route
}

val TAB_ROUTES = listOf(Route.Discover, Route.Search, Route.Following, Route.Novels, Route.Me)

fun Route.isTab(): Boolean = this in TAB_ROUTES

class AppNav internal constructor(initial: Route) {
    val stack = mutableStateListOf<Route>(initial)
    var searchSeed by mutableStateOf<String?>(null)
    /** 打开搜索页后是否立刻执行搜索（详情页「标签弹层」点搜索按钮时为 true）。 */
    var searchAutoRun by mutableStateOf(false)

    val current: Route get() = stack.last()
    fun push(route: Route) { stack.add(route) }
    fun replaceTab(route: Route) { stack.removeAll { it.isTab() }; stack.add(route) }
    fun pop(): Boolean {
        if (stack.size > 1) { stack.removeAt(stack.size - 1); return true }
        return false
    }
    fun popToTab() {
        while (stack.size > 1 && !stack.last().isTab()) stack.removeAt(stack.size - 1)
    }
    fun openSearch(query: String, runNow: Boolean = false) {
        searchSeed = query
        searchAutoRun = runNow
        if (stack.last() != Route.Search) replaceTab(Route.Search)
    }
}

@Composable
fun rememberAppNav(initial: Route = Route.Discover): AppNav = remember { AppNav(initial) }

/**
 * 列表点卡片的统一目标：
 * 支持 NOVEL 能力的站点（SoFurry/Weasyl/FA/Pixiv/Inkbunny…）上的文字作品（kind=story）
 * 直接进小说阅读器（Route.Reader，读 AppRepo.novel），不再先绕一层只有占位图的详情页；
 * 其余作品照旧进详情页（详情页内也保留「开始阅读」入口）。
 */
fun feedItemRoute(item: Item): Route {
    val supportsNovel = AppRepo.siteInfo(item.site)?.caps?.contains("NOVEL") == true
    return if (item.kind == "story" && supportsNovel) {
        Route.Reader(item.site, item.id)
    } else {
        Route.Detail(item.site, item.id)
    }
}
