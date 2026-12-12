// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.furhub.app.data.AppRepo
import com.furhub.app.data.Images
import com.furhub.app.ui.FastOutSlowInReversed
import com.furhub.app.ui.LocalPageAnimatedVisibilityScope
import com.furhub.app.ui.LocalSharedTransitionScope
import com.furhub.app.ui.POST_DETAIL_TRANSITION_MS
import com.furhub.app.ui.POST_LIST_SCALE_MS
import com.furhub.app.ui.POST_LIST_TRANSITION_IN_MS
import com.furhub.app.ui.Route
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.components.BottomBar
import com.furhub.app.ui.isTab
import com.furhub.app.ui.rememberAppNav
import com.furhub.app.ui.screens.ArtistScreen
import com.furhub.app.ui.screens.DetailScreen
import com.furhub.app.ui.screens.DiscoverScreen
import com.furhub.app.ui.screens.FollowingScreen
import com.furhub.app.ui.screens.MeScreen
import com.furhub.app.ui.screens.NovelsScreen
import com.furhub.app.ui.screens.ReaderScreen
import com.furhub.app.ui.screens.SearchScreen
import com.furhub.app.ui.screens.SettingsScreen
import com.furhub.app.ui.theme.Fur
import com.furhub.app.ui.theme.FurHubTheme
import com.furhub.app.web.WebLoginActivity
import com.furhub.core.SiteAuth
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private fun applySystemBars() {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppRepo.init(applicationContext)
        Images.init(applicationContext)
        applySystemBars()
        setContent {
            val cfg by AppRepo.config.collectAsState()
            Fur.setAccent(cfg.accent)
            val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            val dark = when (cfg.theme) { "light" -> false; "auto" -> systemDark; else -> true }
            androidx.compose.runtime.LaunchedEffect(dark) { applySystemBars() }
            FurHubTheme(dark = dark, accentHex = cfg.accent) { AppRoot(this) }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun AppRoot(activity: ComponentActivity) {
    val nav = rememberAppNav()
    val snackbar = remember { SnackbarHostState() }

    val webLoginLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val site = data.getStringExtra("site").orEmpty()
            val cookie = data.getStringExtra("cookie").orEmpty()
            val extraJson = data.getStringExtra("extra") ?: "{}"
            val display = data.getStringExtra("display") ?: "网页验证"
            val extra = mutableMapOf<String, String>()
            runCatching {
                val o = JSONObject(extraJson)
                for (k in o.keys()) extra[k] = o.optString(k)
            }
            if (site.isNotBlank() && cookie.isNotBlank()) {
                AppRepo.saveAuth(site, SiteAuth(cookie = cookie, extra = extra, displayName = display))
                UiBus.show("$site 登录信息已保存")
            } else {
                UiBus.show("未获取到 Cookie，请重试")
            }
        } else {
            UiBus.show("已取消网页验证")
        }
    }
    UiBus.webLogin = { site, url, label ->
        val i = Intent(activity, WebLoginActivity::class.java)
        i.putExtra(WebLoginActivity.EXTRA_SITE, site)
        i.putExtra(WebLoginActivity.EXTRA_URL, url)
        i.putExtra(WebLoginActivity.EXTRA_LABEL, label)
        webLoginLauncher.launch(i)
    }

    LaunchedEffect(Unit) {
        UiBus.toast.collect { snackbar.showSnackbar(it) }
    }

    // 「缩略图↔大图」共享元素转场：SharedTransitionLayout 包住整个路由内容，
    // 列表 FeedCard 封面与详情大图用同一个 sharedElement key 平滑迁移（不整屏缩放/不抖动）。
    SharedTransitionLayout {
        val sharedScope = this
        CompositionLocalProvider(LocalSharedTransitionScope provides sharedScope) {
            Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0, 0, 0, 0),
                snackbarHost = { SnackbarHost(snackbar) },
                bottomBar = {
                    if (nav.current.isTab()) BottomBar(nav.current) { route -> nav.replaceTab(route) }
                },
            ) { padding ->
                // 内容延伸到悬浮底栏下方（底栏半透明，透过它可见内容，显示面积更大）
                Box(Modifier.fillMaxSize().background(Fur.bg)) {
                    AnimatedContent(
                        targetState = nav.stack.last(),
                        transitionSpec = {
                            // 说明：进入详情分支与退出详情分支严格互为反放——
                            //   同一组「透明度/位移/缩放」参数、同一时长；
                            //   进入用 FastOutSlowInReversed（曲线倒放），退出用 FastOutSlowInEasing；
                            //   列表侧同样成对：退出时列表 fadeIn+scaleIn(0.98)，
                            //   进入时列表 fadeOut+scaleOut(0.98)，参数与时长一一对应。
                            //   封面图片由 SharedTransitionLayout 的 sharedElement 从卡片 bounds
                            //   展开到大图 bounds（不是仅图片闪入）。
                            when {
                                // ① 进入详情 = ② 退出详情的严格反放
                                targetState is Route.Detail -> {
                                    (
                                        fadeIn(tween(POST_DETAIL_TRANSITION_MS, easing = FastOutSlowInReversed)) +
                                            slideInVertically(tween(POST_DETAIL_TRANSITION_MS, easing = FastOutSlowInReversed)) { h -> h / 14 } +
                                            scaleIn(tween(POST_DETAIL_TRANSITION_MS, easing = FastOutSlowInReversed), initialScale = 0.96f)
                                        ).togetherWith(
                                        fadeOut(tween(POST_LIST_TRANSITION_IN_MS, easing = FastOutSlowInReversed)) +
                                            scaleOut(tween(POST_LIST_SCALE_MS, easing = FastOutSlowInReversed), targetScale = 0.98f),
                                    )
                                }
                                // ② 退出详情：内容 fadeOut + 下移 14dp + scale→0.96；
                                //    图片 sharedElement 在目标卡片仍在视野内时自动回落，否则整页淡出缩小
                                initialState is Route.Detail -> {
                                    (
                                        fadeIn(tween(POST_LIST_TRANSITION_IN_MS, easing = FastOutSlowInEasing)) +
                                            scaleIn(tween(POST_LIST_SCALE_MS, easing = FastOutSlowInEasing), initialScale = 0.98f)
                                        ).togetherWith(
                                        fadeOut(tween(POST_DETAIL_TRANSITION_MS, easing = FastOutSlowInEasing)) +
                                            slideOutVertically(tween(POST_DETAIL_TRANSITION_MS, easing = FastOutSlowInEasing)) { h -> h / 14 } +
                                            scaleOut(tween(POST_DETAIL_TRANSITION_MS, easing = FastOutSlowInEasing), targetScale = 0.96f),
                                    )
                                }
                                else -> {
                                    (fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.97f)) togetherWith
                                        (fadeOut(tween(140)) + scaleOut(tween(160), targetScale = 1.02f))
                                }
                            }
                        },
                        label = "route",
                    ) { route ->
                        // 把当前路由内容的 AnimatedVisibilityScope 下发给列表卡片 / 详情大图
                        val pageScope = this
                        CompositionLocalProvider(LocalPageAnimatedVisibilityScope provides pageScope) {
                            when (route) {
                                Route.Discover -> DiscoverScreen(nav)
                                Route.Search -> SearchScreen(nav)
                                Route.Following -> FollowingScreen(nav)
                                Route.Novels -> NovelsScreen(nav)
                                Route.Me -> MeScreen(nav)
                                Route.Settings -> SettingsScreen(nav)
                                is Route.Detail -> DetailScreen(nav, route.site, route.id)
                                is Route.Artist -> ArtistScreen(nav, route.site, route.name)
                                is Route.Reader -> ReaderScreen(nav, route.site, route.id)
                            }
                        }
                    }
                }
            }

            BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
        }
    }
}
