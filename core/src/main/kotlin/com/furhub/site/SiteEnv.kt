// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.site

/**
 * 运行时全局开关：AppCore 在每次处理请求前按 AppConfig 写入，
 * 供通用站点适配器（Pixiv / Rule 34）在查询时追加兽圈标签。
 */
object SiteEnv {
    @Volatile
    var furryOnly: Boolean = true
}
