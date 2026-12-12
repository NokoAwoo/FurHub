// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.data.AppRepo
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.theme.Fur
import com.furhub.core.AppConfig
import com.furhub.core.SiteAuthStatus
import com.furhub.site.Site
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// ─────────────────────────────────────────────────────────────────────────────
// 网页登录（原生 WebView 抓 Cookie）
// ─────────────────────────────────────────────────────────────────────────────

internal data class WebLoginSpec(val site: String, val url: String, val label: String, val hint: String)

/** FA / Pixiv / SoFurry 走原生网页登录（WebLoginActivity 抓 Cookie 后由 MainActivity 保存）。 */
internal val WEB_LOGIN_SPECS: Map<String, WebLoginSpec> = listOf(
    WebLoginSpec(
        "furaffinity",
        "https://www.furaffinity.net/",
        "FurAffinity 网页验证",
        "过 Cloudflare 人机验证 / 登录后点「完成」，自动保存 Cookie",
    ),
    WebLoginSpec(
        "weasyl",
        "https://www.weasyl.com/",
        "Weasyl 网页登录",
        "登录后点「完成」自动保存 Cookie（也可在设置用 API Key 登录）",
    ),
    WebLoginSpec(
        "pixiv",
        "https://www.pixiv.net/",
        "Pixiv 网页登录",
        "登录后自动导入 PHPSESSID，解锁 R18 与关注流",
    ),
    WebLoginSpec(
        "sofurry",
        "https://www.sofurry.com/",
        "SoFurry 网页登录",
        "登录后自动保存 _session Cookie，解锁关注流",
    ),
).associateBy { it.site }

internal fun webLoginSpec(siteId: String): WebLoginSpec? = WEB_LOGIN_SPECS[siteId]

internal fun openSiteWebLogin(siteId: String) {
    val spec = WEB_LOGIN_SPECS[siteId] ?: return
    UiBus.openWebLogin(spec.site, spec.url, spec.label)
}

private fun modeLabel(mode: String?): String = when (mode) {
    "cookie" -> "Cookie"
    "apikey" -> "API Key"
    "password" -> "账号密码"
    else -> ""
}

// ─────────────────────────────────────────────────────────────────────────────
// 站点登录面板（设置页展开后显示；也用于其它页面引导登录）
// ─────────────────────────────────────────────────────────────────────────────

@Composable
internal fun SiteLoginPanel(
    site: Site,
    cfg: AppConfig,
    status: SiteAuthStatus,
    onAuthChanged: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val stored = cfg.auth[site.id]
    var username by remember(site.id) { mutableStateOf(stored?.username ?: "") }
    var password by remember(site.id) { mutableStateOf("") }
    var apiKey by remember(site.id) { mutableStateOf(stored?.apiKey ?: "") }
    var cookie by remember(site.id) { mutableStateOf(stored?.cookie ?: "") }
    var showPassword by remember(site.id) { mutableStateOf(false) }
    var error by remember(site.id) { mutableStateOf<String?>(null) }
    var busy by remember(site.id) { mutableStateOf(false) }
    val loginModes = site.loginModes
    val web = webLoginSpec(site.id)

    fun submit(block: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            error = null
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 站点适配器的 message 已是可操作的中文提示，原样展示
                error = e.message ?: "登录失败"
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x0AFFFFFF))
            .border(1.dp, Fur.line, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        // 当前登录状态
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (status.loggedIn) Fur.green else Fur.faint),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                if (status.loggedIn) {
                    "已登录" + (status.displayName?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") +
                        (modeLabel(status.mode)?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
                } else {
                    "未登录"
                },
                color = if (status.loggedIn) Fur.text else Fur.dim,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            if (status.loggedIn) {
                TextButton(
                    onClick = {
                        AppRepo.logout(site.id)
                        password = ""
                        error = null
                        onAuthChanged()
                        UiBus.show("已退出 ${site.name}")
                    },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Icon(Icons.Rounded.Logout, null, tint = Fur.faint, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("退出登录", color = Fur.faint, fontSize = 11.5.sp)
                }
            }
        }

        // 网页登录入口（FA / Pixiv / SoFurry）
        if (web != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Fur.accent.copy(alpha = 0.12f))
                    .border(1.dp, Fur.accent.copy(alpha = 0.32f), RoundedCornerShape(12.dp))
                    .clickableNoRipple { openSiteWebLogin(site.id) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Public, null, tint = Fur.accent2, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        web.label + if (status.loggedIn) "（重新验证）" else "（推荐）",
                        color = Fur.text,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(web.hint, color = Fur.faint, fontSize = 10.sp, lineHeight = 14.sp)
                }
                Text("打开 ›", color = Fur.accent2, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }

        // 账号密码（Inkbunny）
        if ("password" in loginModes && !status.loggedIn) {
            FormTitle(Icons.Rounded.Lock, "账号密码登录")
            LoginTextField(
                value = username,
                onValueChange = { username = it },
                placeholder = "用户名",
                keyboardType = KeyboardType.Text,
            )
            LoginTextField(
                value = password,
                onValueChange = { password = it },
                placeholder = "密码",
                password = true,
                show = showPassword,
                onToggleShow = { showPassword = !showPassword },
            )
            PrimaryButton(
                label = "登录 ${site.name}",
                loading = busy,
                onClick = {
                    if (username.isBlank() || password.isBlank()) {
                        error = "请填写用户名和密码"
                    } else {
                        submit {
                            val auth = AppRepo.login(site.id, username.trim(), password)
                            password = ""
                            error = null
                            onAuthChanged()
                            UiBus.show("${site.name} 登录成功 · ${auth.displayName ?: username}")
                        }
                    }
                },
            )
            FormHint("凭据只保存在本机，用于向 ${site.name} 发起请求。")
        }

        // API Key（e621 / Rule34）
        if ("apikey" in loginModes && !status.loggedIn) {
            val isR34 = site.id == "rule34"
            FormTitle(Icons.Rounded.Key, "API Key 登录")
            LoginTextField(
                value = username,
                onValueChange = { username = it },
                placeholder = if (isR34) "user_id（数字 ID）" else "用户名",
                keyboardType = if (isR34) KeyboardType.Number else KeyboardType.Text,
            )
            LoginTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                placeholder = if (isR34) "API Key（api_key）" else "API Key",
                password = true,
                show = showPassword,
                onToggleShow = { showPassword = !showPassword },
            )
            PrimaryButton(
                label = if (isR34) "保存 user_id + API Key" else "保存并验证",
                loading = busy,
                onClick = {
                    if (username.isBlank() || apiKey.isBlank()) {
                        error = if (isR34) "请填写 user_id 和 API Key" else "请填写用户名和 API Key"
                    } else {
                        submit {
                            AppRepo.login(site.id, username.trim(), apiKey.trim())
                            error = null
                            onAuthChanged()
                            UiBus.show("${site.name} 登录信息已保存")
                        }
                    }
                },
            )
            FormHint(
                if (isR34) {
                    "Rule 34 需要 user_id + API Key（网站 Account → Options 获取），保存后即可浏览 / 搜索。"
                } else {
                    "在 e621 账号设置（Applications）生成 API Key，保存后解锁收藏等需要登录的功能。"
                },
            )
        }

        // 手动 Cookie 兜底（所有站点均可）
        if (!status.loggedIn) {
            var cookieOpen by remember(site.id) { mutableStateOf(web == null) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { cookieOpen = !cookieOpen },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                ) {
                    Text(
                        if (cookieOpen) "收起手动 Cookie 登录" else "手动粘贴 Cookie（兜底）",
                        color = Fur.faint,
                        fontSize = 11.sp,
                    )
                }
            }
            AnimatedVisibility(visible = cookieOpen) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LoginTextField(
                        value = cookie,
                        onValueChange = { cookie = it },
                        placeholder = "粘贴浏览器 Cookie，如 a=xxx; b=xxx",
                        singleLine = false,
                    )
                    PrimaryButton(
                        label = "保存 Cookie",
                        loading = busy,
                        onClick = {
                            if (cookie.isBlank()) {
                                error = "请粘贴 Cookie"
                            } else {
                                submit {
                                    val valid = AppRepo.validateCookie(site.id, cookie.trim())
                                    error = null
                                    onAuthChanged()
                                    UiBus.show(if (valid) "${site.name} Cookie 已保存并校验通过" else "${site.name} Cookie 已保存（校验未通过，可能仍可用）")
                                }
                            }
                        },
                    )
                    FormHint("在浏览器登录后从开发者工具复制整段 Cookie（含 HttpOnly 项）。")
                }
            }
        }

        // SoFurry：NSFW 由网页会话里的 SFW 开关控制，必须在网页里关掉后再抓 Cookie
        if (site.id == "sofurry") {
            FormHint(
                "提示：SoFurry 的 NSFW 显示由网页会话里的 SFW 开关控制 —— " +
                    "请先在 SoFurry 网页关闭 SFW 过滤，再回来点「网页登录」，之后才能看到 R18 内容。",
            )
        }
        // 站点自带提示（SiteInfo.notes：登录方式 / 首次使用注意事项）
        val siteNotes = site.notes
        if (!siteNotes.isNullOrBlank()) {
            FormHint(siteNotes)
        }

        // 登录错误：站点适配器 message 原样展示（Inkbunny 的 API Access 提示等）
        AnimatedVisibility(visible = error != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Fur.red.copy(alpha = 0.10f))
                    .border(1.dp, Fur.red.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .padding(10.dp),
            ) {
                Text(
                    error ?: "",
                    color = Fur.red,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun FormTitle(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Fur.accent2, modifier = Modifier.size(13.dp))
        Spacer(Modifier.width(5.dp))
        Text(text, color = Fur.dim, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun FormHint(text: String) {
    Text(text, color = Fur.faint, fontSize = 10.sp, lineHeight = 14.5.sp)
}

@Composable
internal fun LoginTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
    show: Boolean = false,
    onToggleShow: (() -> Unit)? = null,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        maxLines = if (singleLine) 1 else 5,
        placeholder = { Text(placeholder, color = Fur.faint, fontSize = 12.5.sp) },
        textStyle = TextStyle(color = Fur.text, fontSize = 13.sp),
        visualTransformation = if (password && !show) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = keyboardType),
        trailingIcon = if (password && onToggleShow != null) {
            {
                IconButton(onClick = onToggleShow) {
                    Icon(
                        if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        "显示密码",
                        tint = Fur.faint,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        } else {
            null
        },
        shape = RoundedCornerShape(11.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Fur.accent.copy(alpha = 0.7f),
            unfocusedBorderColor = Fur.line,
            focusedContainerColor = Color(0x0DFFFFFF),
            unfocusedContainerColor = Color(0x0AFFFFFF),
            cursorColor = Fur.accent2,
        ),
    )
}

@Composable
internal fun PrimaryButton(
    label: String,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.fillMaxWidth().height(42.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Fur.accent,
            contentColor = Color.White,
            disabledContainerColor = Fur.accent.copy(alpha = 0.35f),
            disabledContentColor = Color.White.copy(alpha = 0.7f),
        ),
    ) {
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** 无涟漪点击：视觉上更轻，和整页霓虹风格一致。 */
internal fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier {
    val interaction = androidx.compose.foundation.interaction.MutableInteractionSource()
    return this.then(
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            onClick = onClick,
        ),
    )
}
