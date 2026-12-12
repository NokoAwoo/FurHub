// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Fur {
    val bg = Color(0xFF07060D)
    val bgSoft = Color(0xFF0B0914)
    val surface = Color(0xFF120F20)
    val surface2 = Color(0xFF181428)
    val line = Color(0x1FFFFFFF)
    val lineStrong = Color(0x33FFFFFF)
    val text = Color(0xFFEDE9FF)
    val dim = Color(0xFFB9B1D6)
    val faint = Color(0xFF847CA6)
    /** 全局强调色：由设置里的「主题强调色」驱动（State 支撑，读它的 Composable 会自动重组）。 */
    var accent by androidx.compose.runtime.mutableStateOf(Color(0xFF7C5CFF))
        private set

    /** 由 MainActivity 在配置变化时调用：hex 形如 #7C5CFF，非法值回退默认紫。 */
    fun setAccent(hex: String?) {
        accent = hexColor(hex) ?: Color(0xFF7C5CFF)
    }
    val accent2 = Color(0xFF33E1FF)
    val pink = Color(0xFFFF6BD6)
    val amber = Color(0xFFFFB44F)
    val green = Color(0xFF3DDC84)
    val red = Color(0xFFFF5C7A)
    val glass = Color(0xCC0E0B1A)
    val glassSoft = Color(0x990E0B1A)

    fun siteColor(hex: String?): Color = try {
        if (hex.isNullOrBlank()) accent else Color(android.graphics.Color.parseColor(hex))
    } catch (_: Exception) { accent }

    val ratingSafe = Color(0xFF3DDC84)
    val ratingQ = Color(0xFFFFB44F)
    val ratingE = Color(0xFFFF5C7A)
}

private val scheme = darkColorScheme(
    primary = Fur.accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF2A1F5C),
    onPrimaryContainer = Fur.text,
    secondary = Fur.accent2,
    onSecondary = Color(0xFF01212A),
    tertiary = Fur.pink,
    background = Fur.bg,
    onBackground = Fur.text,
    surface = Fur.surface,
    onSurface = Fur.text,
    surfaceVariant = Fur.surface2,
    onSurfaceVariant = Fur.dim,
    outline = Fur.lineStrong,
    error = Fur.red,
)

private val typography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Black, fontSize = 34.sp, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.ExtraBold, fontSize = 26.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 20.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 10.sp, letterSpacing = 0.6.sp),
)

private val lightScheme = androidx.compose.material3.lightColorScheme(
    primary = Fur.accent,
    onPrimary = Color.White,
    secondary = Color(0xFF0078A0),
    background = Color(0xFFF7F4FC),
    onBackground = Color(0xFF1A1428),
    surface = Color.White,
    onSurface = Color(0xFF1A1428),
    surfaceVariant = Color(0xFFEDE8F7),
    onSurfaceVariant = Color(0xFF5B5470),
    outline = Color(0x33000000),
)

private fun hexColor(v: String?): Color? = try {
    if (v != null && Regex("^#[0-9a-fA-F]{6}$").matches(v)) Color(android.graphics.Color.parseColor(v)) else null
} catch (_: Exception) { null }

/** 主题：深/浅色 + 用户强调色（0xRRGGBB 十六进制串），由 MainActivity 从 AppConfig 读取后传入。 */
@Composable
fun FurHubTheme(dark: Boolean = true, accentHex: String? = null, content: @Composable () -> Unit) {
    val accent = hexColor(accentHex) ?: Fur.accent
    val base = if (dark) scheme else lightScheme
    val cs = base.copy(
        primary = accent,
        primaryContainer = accent.copy(alpha = if (dark) 0.26f else 0.14f),
        secondary = if (dark) Fur.accent2 else base.secondary,
    )
    MaterialTheme(colorScheme = cs, typography = typography, content = content)
}
