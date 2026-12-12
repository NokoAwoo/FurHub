// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui

import kotlinx.coroutines.flow.MutableSharedFlow

/** 全局 UI 事件：Toast / 网页登录入口 */
object UiBus {
    val toast = MutableSharedFlow<String>(extraBufferCapacity = 16)
    fun show(msg: String) { toast.tryEmit(msg) }

    /** 由 MainActivity 注入：打开原生网页验证/登录页 */
    var webLogin: ((site: String, url: String, label: String) -> Unit)? = null
    fun openWebLogin(site: String, url: String, label: String) { webLogin?.invoke(site, url, label) }
}
