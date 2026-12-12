// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.sites

import com.furhub.site.Site

/** 站点注册表：新增站点只需加一行。 */
object Registry {
    fun sites(): List<Site> = listOf(
        E621Site(),
        FuraffinitySite(),
        PixivSite(),
        InkbunnySite(),
        SofurrySite(),
        Rule34Site(),
        TbibSite(),
        WeasylSite(),
    )
}
