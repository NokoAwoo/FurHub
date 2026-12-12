// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    coil.annotation.ExperimentalCoilApi::class,
)

package com.furhub.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.furhub.app.R
import com.furhub.app.data.AppRepo
import com.furhub.app.data.Images
import com.furhub.app.ui.AppNav
import com.furhub.app.ui.UiBus
import com.furhub.app.ui.components.PillSelector
import com.furhub.app.ui.theme.Fur
import com.furhub.core.AiProviderConfig
import com.furhub.core.AppConfig
import com.furhub.core.SiteAuthStatus
import com.furhub.site.Site
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ─────────────────────────────────────────────────────────────────────────────
// 常量
// ─────────────────────────────────────────────────────────────────────────────

private val THEME_IDS = listOf("dark", "light", "auto")
private val THEME_LABELS = listOf("深色", "浅色", "跟随系统")
private val ACCENTS = listOf(
    "#7C5CFF", "#33E1FF", "#FF6BD6", "#FFB44F",
    "#3DDC84", "#60A5FA", "#FB7185", "#F97316",
)
private val STYLE_IDS = listOf("openai", "anthropic", "gemini")
private val STYLE_LABELS = mapOf(
    "openai" to "OpenAI 兼容",
    "anthropic" to "Anthropic",
    "gemini" to "Gemini",
    "claude" to "Anthropic",
)

private fun styleLabel(style: String): String = STYLE_LABELS[style.trim().lowercase()] ?: style

// ─────────────────────────────────────────────────────────────────────────────
// 设置主页
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun SettingsScreen(nav: AppNav) {
    val cfg by AppRepo.config.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var expandedSite by remember { mutableStateOf<String?>(null) }
    var editingProvider by remember { mutableStateOf<AiProviderConfig?>(null) }
    var providerEditorOpen by remember { mutableStateOf(false) }
    var deletingProvider by remember { mutableStateOf<AiProviderConfig?>(null) }
    var testingId by remember { mutableStateOf<String?>(null) }
    var blacklistInput by remember { mutableStateOf("") }
    var clearReaderConfirm by remember { mutableStateOf(false) }
    var clearBlacklistConfirm by remember { mutableStateOf(false) }
    var favCount by remember { mutableIntStateOf(0) }
    var histCount by remember { mutableIntStateOf(0) }
    // 透明悬浮顶栏：滚动方向决定标题渐隐/渐显
    val settingsListState = rememberLazyListState()
    val settingsBarVisible = rememberMeBarVisible(settingsListState)

    val statuses: Map<String, SiteAuthStatus> = AppRepo.authStatus()
    val loggedInCount = statuses.values.count { it.loggedIn }
    val providers = cfg.aiProviders
    val configuredCount = providers.count { it.apiKey.isNotBlank() }
    val version = runCatching { AppRepo.platform.versionName }.getOrDefault("2.0.0")
    val mode = runCatching { AppRepo.platform.mode }.getOrDefault("app")
    val dataDir = runCatching { AppRepo.platform.dataDir.absolutePath }.getOrDefault("—")
    val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    val android = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

    LaunchedEffect(cfg) {
        favCount = AppRepo.favorites().size
        histCount = AppRepo.history().size
    }

    // 翻译目标固定为简体中文（旧版本可选择其它语言）：进设置时静默把旧配置归一到 zh-CN，
    // 这样详情页等仍读 cfg.targetLang 的旧调用也不会继续输出其它语言。
    LaunchedEffect(Unit) {
        if (AppRepo.config.value.targetLang != "zh-CN") {
            AppRepo.updateConfig { it.copy(targetLang = "zh-CN") }
        }
    }

    fun saveBlacklist(tags: List<String>) {
        AppRepo.updateConfig { it.copy(blacklistTags = tags) }
    }

    fun addBlacklist(raw: String) {
        val tag = raw.trim().removePrefix("#").trim().lowercase()
        if (tag.isBlank()) return
        if (cfg.blacklistTags.any { it.equals(tag, ignoreCase = true) }) {
            UiBus.show("已经在黑名单里了")
            return
        }
        saveBlacklist(cfg.blacklistTags + tag)
        blacklistInput = ""
        UiBus.show("已加入黑名单")
    }

    fun diagnosticsText(): String = buildString {
        appendLine("=== FurHub Native 诊断 ===")
        appendLine("版本: $version")
        appendLine("运行模式: $mode")
        appendLine("站点: ${AppRepo.sites.size} 个 / 启用 ${cfg.enabledSites.size} / 已登录 $loggedInCount")
        appendLine("AI 厂商: $configuredCount/${providers.size} 已配置 · 默认 ${cfg.activeProviderId ?: "—"}")
        appendLine("收藏: $favCount · 历史: $histCount · 黑名单: ${cfg.blacklistTags.size}")
        appendLine("外观: theme=${cfg.theme} accent=${cfg.accent} readerFont=${cfg.readerFontScale}")
        appendLine("内容: nsfw=${cfg.showNsfw} blur=${cfg.blurNsfw} furryOnly=${cfg.furryOnly}")
        appendLine("数据目录: $dataDir")
        appendLine("设备: $device · $android")
        appendLine()
        appendLine(AppRepo.diagText())
    }

    fun copyText(text: String, label: String) {
        runCatching {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, text))
            UiBus.show("$label 已复制")
        }.onFailure { UiBus.show("复制失败") }
    }

    Box(Modifier.fillMaxSize().background(Fur.bg)) {
        LazyColumn(
            state = settingsListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 0.dp, bottom = 44.dp),
        ) {
            item(key = "header") { SettingsHeader(nav) }

            // ═════════════ 站点账号 ═════════════
            item(key = "accounts") {
                Column {
                    SectionHead(Icons.Rounded.Key, "站点账号", "$loggedInCount 个已连接")
                    SettingsCard {
                        AppRepo.sites.forEach { site ->
                            SiteAccountCard(
                                site = site,
                                cfg = cfg,
                                status = statuses[site.id] ?: SiteAuthStatus(),
                                expanded = expandedSite == site.id,
                                onToggle = { expandedSite = if (expandedSite == site.id) null else site.id },
                                onAuthChanged = { /* config StateFlow 会触发重组刷新状态 */ },
                            )
                            if (site !== AppRepo.sites.last()) Spacer(Modifier.height(8.dp))
                        }
                    }
                    SectionHint("FA / Pixiv / SoFurry 用内置网页登录自动抓 Cookie；Inkbunny 用账号密码；e621 / Rule 34 用用户名 + API Key。凭据只保存在本机。")
                }
            }

            // ═════════════ 内容与安全 ═════════════
            item(key = "content") {
                Column {
                    SectionHead(Icons.Rounded.Shield, "内容与安全")
                    SettingsCard {
                        SettingSwitchRow(
                            title = "显示 NSFW 内容",
                            desc = "关闭后各站点请求会过滤 R18 / 敏感作品",
                            checked = cfg.showNsfw,
                            onCheckedChange = { on ->
                                AppRepo.updateConfig { it.copy(showNsfw = on) }
                            },
                        )
                        SectionDivider()
                        SettingSwitchRow(
                            title = "NSFW 模糊",
                            desc = "命中敏感评级时打码，点击后显示（列表卡片）",
                            checked = cfg.blurNsfw,
                            enabled = cfg.showNsfw,
                            onCheckedChange = { on -> AppRepo.updateConfig { it.copy(blurNsfw = on) } },
                        )
                        SectionDivider()
                        SettingSwitchRow(
                            title = "只显示兽人内容",
                            desc = "通用站点（Pixiv、Rule 34）只保留兽人 / 兽人相关作品",
                            checked = cfg.furryOnly,
                            onCheckedChange = { on -> AppRepo.updateConfig { it.copy(furryOnly = on) } },
                        )
                        SectionDivider()
                        Column(Modifier.padding(top = 8.dp)) {
                            Text(
                                "标签黑名单 · ${cfg.blacklistTags.size} 个",
                                color = Fur.text,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "命中标签的作品会在所有列表与聚合流中被隐藏",
                                color = Fur.faint,
                                fontSize = 10.5.sp,
                                lineHeight = 15.sp,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            if (cfg.blacklistTags.isNotEmpty()) {
                                FlowRow(
                                    Modifier.fillMaxWidth().padding(top = 9.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    cfg.blacklistTags.forEach { tag ->
                                        BlacklistChip(tag) {
                                            saveBlacklist(cfg.blacklistTags.filter { it != tag })
                                            UiBus.show("已移除 #$tag")
                                        }
                                    }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth().padding(top = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LoginTextField(
                                    value = blacklistInput,
                                    onValueChange = { blacklistInput = it },
                                    placeholder = "输入标签，如 gore / 血腥 / guro",
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                MeGlassChip(
                                    label = "添加",
                                    textColor = if (blacklistInput.isNotBlank()) Fur.text else Fur.faint,
                                    fontSize = 12.sp,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                    leading = {
                                        Icon(
                                            Icons.Rounded.Add,
                                            null,
                                            tint = if (blacklistInput.isNotBlank()) Fur.text else Fur.faint,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    },
                                    onClick = { if (blacklistInput.isNotBlank()) addBlacklist(blacklistInput) },
                                )
                            }
                            if (cfg.blacklistTags.isNotEmpty()) {
                                MeGlassChip(
                                    label = "清空黑名单",
                                    textColor = Fur.faint,
                                    fontSize = 11.sp,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    onClick = { clearBlacklistConfirm = true },
                                )
                            }
                        }
                    }
                }
            }

            // ═════════════ AI 翻译 ═════════════
            item(key = "ai") {
                Column {
                    SectionHead(Icons.Rounded.Translate, "AI 翻译", "$configuredCount/${providers.size} 已配置")
                    SettingsCard {
                        if (providers.isEmpty()) {
                            Text(
                                "还没有配置 AI 厂商。添加 DeepSeek / OpenAI / Claude / Gemini 等兼容接口的 API Key 后，即可在阅读器里逐段翻译。",
                                color = Fur.faint,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                            )
                        }
                        providers.forEach { p ->
                            ProviderCard(
                                provider = p,
                                active = p.id == cfg.activeProviderId,
                                testing = testingId == p.id,
                                onActivate = {
                                    AppRepo.updateConfig { it.copy(activeProviderId = p.id) }
                                    UiBus.show("默认厂商已切换为 ${p.name.ifBlank { p.id }}")
                                },
                                onTest = {
                                    if (testingId != null) return@ProviderCard
                                    scope.launch {
                                        testingId = p.id
                                        try {
                                            val r = AppRepo.testProvider(p.id)
                                            UiBus.show(r.message ?: if (r.ok) "连接正常" else "连接失败")
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            UiBus.show(e.message ?: "测试失败")
                                        } finally {
                                            testingId = null
                                        }
                                    }
                                },
                                onEdit = {
                                    editingProvider = p
                                    providerEditorOpen = true
                                },
                                onDelete = { deletingProvider = p },
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        val (addProviderInteraction, addProviderScale) = rememberMePress(0.97f)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .graphicsLayer { scaleX = addProviderScale; scaleY = addProviderScale }
                                .meGlass(RoundedCornerShape(13.dp), glow = 0.5f)
                                .then(meFlowHighlight(Fur.accent, RoundedCornerShape(13.dp)))
                                .clickable(interactionSource = addProviderInteraction, indication = null) {
                                    editingProvider = null
                                    providerEditorOpen = true
                                }
                                .padding(vertical = 11.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Rounded.Add, null, tint = Fur.accent2, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("添加 AI 厂商", color = Fur.dim, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    SectionHint("阅读小说时按段落分批翻译（每批 ≤1400 字），译文固定输出简体中文，结果缓存在本机；API Key 只保存在本地配置。")
                }
            }

            // ═════════════ 外观 ═════════════
            item(key = "appearance") {
                Column {
                    SectionHead(Icons.Rounded.Palette, "外观")
                    SettingsCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("主题", color = Fur.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text("深色霓虹是 FurHub 的默认风格", color = Fur.faint, fontSize = 10.5.sp)
                            }
                            Spacer(Modifier.width(8.dp))
                            PillSelector(
                                options = THEME_LABELS,
                                selected = THEME_IDS.indexOf(cfg.theme).coerceAtLeast(0),
                            ) { idx ->
                                AppRepo.updateConfig { it.copy(theme = THEME_IDS[idx]) }
                                UiBus.show("主题：${THEME_LABELS[idx]}")
                            }
                        }
                        SectionDivider()
                        Column(Modifier.padding(top = 8.dp)) {
                            Text("主题强调色", color = Fur.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("影响按钮、选中态、流光与光晕颜色（点选后立即生效）", color = Fur.faint, fontSize = 10.5.sp, modifier = Modifier.padding(top = 2.dp))
                            FlowRow(
                                Modifier.fillMaxWidth().padding(top = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                ACCENTS.forEach { hex ->
                                    AccentSwatch(
                                        color = Fur.siteColor(hex),
                                        selected = cfg.accent.equals(hex, ignoreCase = true),
                                        onClick = {
                                            AppRepo.updateConfig { it.copy(accent = hex) }
                                            UiBus.show("强调色已切换")
                                        },
                                    )
                                }
                            }
                        }
                    }
                    SectionHint("外观偏好写入本地配置，重启 App 后依然保留。")
                }
            }

            // ═════════════ 数据与缓存 ═════════════
            item(key = "data") {
                Column {
                    SectionHead(Icons.Rounded.Storage, "数据与缓存")
                    SettingsCard {
                        SettingActionRow(
                            title = "清理图片缓存",
                            desc = "清空已下载的缩略图 / 原图（磁盘 + 内存），不会删除收藏",
                            actionLabel = "清理",
                        ) {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runCatching { Images.loader.memoryCache?.clear() }
                                    runCatching { Images.loader.diskCache?.clear() }
                                }
                                UiBus.show("图片缓存已清理")
                            }
                        }
                        SectionDivider()
                        SettingActionRow(
                            title = "清理译文缓存与阅读进度",
                            desc = "删除本机保存的 AI 译文、阅读进度与阅读器外观偏好",
                            actionLabel = "清理",
                            danger = true,
                            onAction = { clearReaderConfirm = true },
                        )
                        SectionDivider()
                        Column(Modifier.padding(top = 6.dp)) {
                            Text("版本与诊断", color = Fur.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(6.dp))
                            InfoRow("应用版本", "FurHub Native v$version")
                            InfoRow("运行模式", mode)
                            InfoRow("站点", "${AppRepo.sites.size} 个 · 启用 ${cfg.enabledSites.size} · 已登录 $loggedInCount")
                            InfoRow("AI 厂商", "$configuredCount/${providers.size} 已配置 · 默认 ${cfg.activeProviderId ?: "—"}")
                            InfoRow("收藏 / 历史", "$favCount / $histCount")
                            InfoRow("设备", "$device · $android")
                            InfoRow("数据目录", dataDir)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MeGlassChip(
                                    label = "复制诊断信息",
                                    textColor = Fur.accent2,
                                    fontSize = 11.5.sp,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
                                    leading = {
                                        Icon(Icons.Rounded.ContentCopy, null, tint = Fur.accent2, modifier = Modifier.size(14.dp))
                                    },
                                    onClick = { copyText(diagnosticsText(), "诊断信息") },
                                )
                                Spacer(Modifier.width(8.dp))
                                MeGlassChip(
                                    label = "自检站点并复制",
                                    textColor = Fur.accent2,
                                    fontSize = 11.5.sp,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
                                    leading = {
                                        Icon(Icons.Rounded.Refresh, null, tint = Fur.accent2, modifier = Modifier.size(14.dp))
                                    },
                                    onClick = {
                                        scope.launch {
                                            UiBus.show("正在自检站点连接…")
                                            val text = withContext(Dispatchers.IO) { AppRepo.selfTestText() }
                                            copyText(diagnosticsText() + "\n" + text, "站点自检结果")
                                        }
                                    },
                                )
                            }
                        }
                    }
                    SectionHint("诊断信息不包含 Cookie 与 API Key，可安全用于反馈问题。")
                }
            }

            // ═════════════ 关于 ═════════════
            item(key = "about") {
                Column {
                    SectionHead(Icons.Rounded.Info, "关于")
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .meGlass(RoundedCornerShape(18.dp), glow = 0.45f)
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BrandAppIcon(size = 44, corner = 15)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "FurHub Native",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    brush = Brush.linearGradient(listOf(Fur.accent2, Fur.pink)),
                                ),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            Text("v$version · Jetpack Compose 原生", color = Fur.faint, fontSize = 10.5.sp)
                        }
                        Text("BETA", color = Fur.accent2, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Fur.accent2.copy(alpha = 0.12f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    Text(
                        "纯原生 Compose 界面 · 数据来自各站点官方 / 第三方接口\nAI 译文由你配置的厂商生成，内容不经过 FurHub 服务器\n为兽圈同好而作 · 请支持原站创作者 🐾",
                        color = Fur.faint,
                        fontSize = 10.5.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(start = 4.dp, top = 10.dp, end = 4.dp),
                    )
                    // 创作者署名（用户反馈要求加入）
                    Row(
                        Modifier
                            .padding(start = 4.dp, top = 10.dp)
                            .meGlass(RoundedCornerShape(50), accent = Fur.accent2, glow = 0.55f)
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("企划 / 创作：", color = Fur.faint, fontSize = 10.sp)
                        Text(
                            "NokoAwoo",
                            color = Fur.accent2,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            item(key = "footer") {
                Text(
                    "所有设置均保存在本机",
                    color = Fur.faint,
                    fontSize = 10.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }

        // 透明悬浮顶栏：标题随列表滚动渐隐，回到顶部/上滑渐显（内容从状态栏下延伸）
        MeTopFadeBar(
            title = "设置",
            subtitle = "外观 · 账号 · AI · 缓存",
            visible = settingsBarVisible,
            modifier = Modifier.align(Alignment.TopCenter),
            leading = {
                MeGlassIconButton(
                    icon = Icons.Rounded.ArrowBack,
                    contentDescription = "返回",
                    onClick = { nav.pop() },
                    size = 34,
                )
            },
        ) {
            MeGlassChip(
                label = "自动保存",
                textColor = Fur.green.copy(alpha = 0.9f),
                fontSize = 9.5.sp,
                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 5.dp),
            )
        }

        // ── AI 厂商编辑弹层 ──
        if (providerEditorOpen) {
            ProviderEditorSheet(
                existing = editingProvider,
                onDismiss = {
                    providerEditorOpen = false
                    editingProvider = null
                },
                onSave = { p ->
                    AppRepo.updateConfig { c ->
                        val exists = c.aiProviders.any { it.id == p.id }
                        c.copy(
                            aiProviders = if (exists) c.aiProviders.map { if (it.id == p.id) p else it } else c.aiProviders + p,
                            activeProviderId = c.activeProviderId ?: p.id,
                        )
                    }
                    UiBus.show(if (editingProvider != null) "厂商已更新" else "厂商已添加")
                    providerEditorOpen = false
                    editingProvider = null
                },
            )
        }

        // ── 删除 AI 厂商确认 ──
        val pendingDelete = deletingProvider
        if (pendingDelete != null) {
            AlertDialog(
                onDismissRequest = { deletingProvider = null },
                title = { Text("删除 AI 厂商") },
                text = {
                    Text("确定删除「${pendingDelete.name.ifBlank { pendingDelete.id }}」吗？已缓存的译文不受影响。")
                },
                confirmButton = {
                    TextButton(onClick = {
                        AppRepo.updateConfig { c ->
                            val remaining = c.aiProviders.filter { it.id != pendingDelete.id }
                            c.copy(
                                aiProviders = remaining,
                                activeProviderId = if (c.activeProviderId == pendingDelete.id) {
                                    remaining.firstOrNull { it.apiKey.isNotBlank() }?.id ?: remaining.firstOrNull()?.id
                                } else {
                                    c.activeProviderId
                                },
                            )
                        }
                        deletingProvider = null
                        UiBus.show("已删除")
                    }) { Text("删除", color = Fur.red) }
                },
                dismissButton = {
                    TextButton(onClick = { deletingProvider = null }) { Text("取消", color = Fur.faint) }
                },
                containerColor = Fur.surface,
                titleContentColor = Fur.text,
                textContentColor = Fur.dim,
            )
        }

        // ── 清理译文缓存确认 ──
        if (clearReaderConfirm) {
            AlertDialog(
                onDismissRequest = { clearReaderConfirm = false },
                title = { Text("清理译文缓存") },
                text = { Text("将删除本机保存的全部 AI 译文、阅读进度与阅读器外观偏好（不影响 AI 厂商配置、收藏与账号）。") },
                confirmButton = {
                    TextButton(onClick = {
                        ReaderStore.clearAll(ctx)
                        clearReaderConfirm = false
                        UiBus.show("译文缓存与阅读进度已清理")
                    }) { Text("清理", color = Fur.red) }
                },
                dismissButton = {
                    TextButton(onClick = { clearReaderConfirm = false }) { Text("取消", color = Fur.faint) }
                },
                containerColor = Fur.surface,
                titleContentColor = Fur.text,
                textContentColor = Fur.dim,
            )
        }

        // ── 清空黑名单确认 ──
        if (clearBlacklistConfirm) {
            AlertDialog(
                onDismissRequest = { clearBlacklistConfirm = false },
                title = { Text("清空黑名单") },
                text = { Text("所有被屏蔽的标签都会被移除，确认吗？") },
                confirmButton = {
                    TextButton(onClick = {
                        saveBlacklist(emptyList())
                        clearBlacklistConfirm = false
                        UiBus.show("黑名单已清空")
                    }) { Text("清空", color = Fur.red) }
                },
                dismissButton = {
                    TextButton(onClick = { clearBlacklistConfirm = false }) { Text("取消", color = Fur.faint) }
                },
                containerColor = Fur.surface,
                titleContentColor = Fur.text,
                textContentColor = Fur.dim,
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 通用小组件
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun SettingsHeader(nav: AppNav) {
    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        // 顶栏已改成透明悬浮（MeTopFadeBar），这里留出 statusBar + 52dp 悬浮栏高度
        Spacer(Modifier.height(52.dp))
        Text(
            "把 FurHub 调成你的样子",
            color = Fur.text,
            fontSize = 22.sp,
            fontWeight = FontWeight.Black,
            modifier = Modifier.padding(start = 4.dp, top = 2.dp),
        )
        Text(
            "所有修改自动保存到本地，重启 App 后依然生效",
            color = Fur.faint,
            fontSize = 10.5.sp,
            modifier = Modifier.padding(start = 4.dp, top = 2.dp),
        )
    }
}

@Composable
private fun SectionHead(icon: ImageVector, title: String, meta: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, top = 22.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Fur.accent2, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(7.dp))
        Text(title, color = Fur.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        if (meta != null) Text(meta, color = Fur.faint, fontSize = 10.sp)
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .meGlass(RoundedCornerShape(18.dp), glow = 0.42f)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        content = content,
    )
}

@Composable
private fun SectionHint(text: String) {
    Text(
        text,
        color = Fur.faint,
        fontSize = 10.sp,
        lineHeight = 15.sp,
        modifier = Modifier.padding(start = 4.dp, top = 7.dp, end = 4.dp),
    )
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(color = Fur.line, modifier = Modifier.padding(vertical = 3.dp))
}

@Composable
private fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = Fur.accent,
    checkedBorderColor = Color.Transparent,
    uncheckedThumbColor = Fur.faint,
    uncheckedTrackColor = Color(0x1FFFFFFF),
    uncheckedBorderColor = Color.Transparent,
)

@Composable
private fun SettingSwitchRow(
    title: String,
    desc: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = if (enabled) Fur.text else Fur.faint,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
            if (desc != null) {
                Text(desc, color = Fur.faint, fontSize = 10.5.sp, lineHeight = 15.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = switchColors(),
            modifier = Modifier.size(width = 44.dp, height = 28.dp),
        )
    }
}

@Composable
private fun SettingActionRow(
    title: String,
    desc: String?,
    actionLabel: String,
    danger: Boolean = false,
    onAction: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Fur.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            if (desc != null) {
                Text(desc, color = Fur.faint, fontSize = 10.5.sp, lineHeight = 15.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        MeGlassChip(
            label = actionLabel,
            textColor = if (danger) Fur.red else Fur.dim,
            fontSize = 11.5.sp,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
            accent = if (danger) Fur.red else Fur.accent,
            onClick = onAction,
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, color = Fur.faint, fontSize = 10.5.sp, modifier = Modifier.width(78.dp))
        Text(
            value,
            color = Fur.dim,
            fontSize = 10.5.sp,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BlacklistChip(tag: String, onRemove: () -> Unit) {
    Row(
        Modifier
            .meGlass(RoundedCornerShape(9.dp), accent = Fur.red, glow = 0.35f)
            .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("#$tag", color = Fur.dim, fontSize = 10.5.sp)
        Spacer(Modifier.width(3.dp))
        Box(
            Modifier
                .size(18.dp)
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Close, "移除 $tag", tint = Fur.faint, modifier = Modifier.size(11.dp))
        }
    }
}

@Composable
private fun AccentSwatch(color: Color, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(50))
            .background(color)
            .border(
                width = if (selected) 2.5.dp else 1.dp,
                color = if (selected) Color.White else Color(0x22FFFFFF),
                shape = RoundedCornerShape(50),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(Icons.Rounded.Check, "已选择", tint = Color.White, modifier = Modifier.size(16.dp))
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 站点账号卡片
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun SiteAccountCard(
    site: Site,
    cfg: AppConfig,
    status: SiteAuthStatus,
    expanded: Boolean,
    onToggle: () -> Unit,
    onAuthChanged: () -> Unit,
) {
    val color = Fur.siteColor(site.color)
    val enabled = site.id in cfg.enabledSites
    Column(
        Modifier
            .fillMaxWidth()
            .meGlass(RoundedCornerShape(15.dp), accent = color, glow = if (expanded) 0.85f else 0.35f, strong = expanded),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickableNoRipple(onToggle)
                .padding(horizontal = 11.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(color))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(site.name, color = Fur.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (site.loginModes.isEmpty()) "无需登录" else "登录方式：" + site.loginModes.joinToString(" / "),
                    color = Fur.faint,
                    fontSize = 9.5.sp,
                )
            }
            Text(
                if (status.loggedIn) "已登录" else "未登录",
                color = if (status.loggedIn) Fur.green else Fur.faint,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .meGlass(
                        RoundedCornerShape(50),
                        accent = if (status.loggedIn) Fur.green else Fur.accent,
                        glow = if (status.loggedIn) 0.6f else 0.2f,
                    )
                    .padding(horizontal = 8.dp, vertical = 3.5.dp),
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                if (expanded) "收起" else "展开",
                tint = Fur.faint,
                modifier = Modifier.size(18.dp),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                Modifier.padding(start = 11.dp, end = 11.dp, bottom = 11.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("在聚合流中显示", color = Fur.dim, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                        Text("关闭后：发现 / 搜索 / 小说聚合流不再请求该站点", color = Fur.faint, fontSize = 9.5.sp)
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { on ->
                            AppRepo.updateConfig { c ->
                                c.copy(
                                    enabledSites = if (on) (c.enabledSites + site.id).distinct()
                                    else c.enabledSites.filter { it != site.id },
                                )
                            }
                            UiBus.show(if (on) "已启用 ${site.name}" else "已停用 ${site.name}")
                        },
                        colors = switchColors(),
                        modifier = Modifier.size(width = 44.dp, height = 28.dp),
                    )
                }
                HorizontalDivider(color = Fur.line)
                SiteLoginPanel(site = site, cfg = cfg, status = status, onAuthChanged = onAuthChanged)
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// AI 厂商卡片 & 编辑弹层
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun ProviderCard(
    provider: AiProviderConfig,
    active: Boolean,
    testing: Boolean,
    onActivate: () -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val configured = provider.apiKey.isNotBlank()
    Column(
        Modifier
            .fillMaxWidth()
            .meGlass(
                RoundedCornerShape(14.dp),
                accent = Fur.accent,
                glow = if (active) 1.0f else 0.32f,
                strong = active,
            )
            .padding(horizontal = 11.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(19.dp)
                    .clip(RoundedCornerShape(50))
                    .border(1.5.dp, if (active) Fur.accent else Fur.faint, RoundedCornerShape(50))
                    .clickable(onClick = onActivate),
                contentAlignment = Alignment.Center,
            ) {
                if (active) Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(Fur.accent))
            }
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        provider.name.ifBlank { provider.id },
                        color = Fur.text,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (configured) "已配置" else "缺少 Key",
                        color = if (configured) Fur.green else Fur.amber,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background((if (configured) Fur.green else Fur.amber).copy(alpha = 0.10f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                    if (active) {
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "默认",
                            color = Fur.accent2,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Fur.accent2.copy(alpha = 0.10f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    "${styleLabel(provider.style)} · ${provider.model.ifBlank { "未设置模型" }}",
                    color = Fur.dim,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    provider.baseUrl,
                    color = Fur.faint,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(4.dp))
            Row {
                IconButton(onClick = onTest, modifier = Modifier.size(32.dp), enabled = !testing) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = Fur.accent2)
                    } else {
                        Icon(Icons.Rounded.Refresh, "测试连接", tint = Fur.accent2, modifier = Modifier.size(15.dp))
                    }
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Edit, "编辑", tint = Fur.dim, modifier = Modifier.size(15.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Delete, "删除", tint = Fur.faint, modifier = Modifier.size(15.dp))
                }
            }
        }
    }
}

@Composable
private fun ProviderEditorSheet(
    existing: AiProviderConfig?,
    onDismiss: () -> Unit,
    onSave: (AiProviderConfig) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var style by remember { mutableStateOf(existing?.style?.takeIf { it in STYLE_IDS } ?: "openai") }
    var baseUrl by remember { mutableStateOf(existing?.baseUrl ?: "https://api.deepseek.com/v1") }
    var model by remember { mutableStateOf(existing?.model ?: "") }
    var apiKey by remember { mutableStateOf(existing?.apiKey ?: "") }
    var showKey by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Fur.surface,
        contentColor = Fur.text,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Fur.lineStrong) },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 30.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text(
                if (existing == null) "添加 AI 厂商" else "编辑 AI 厂商",
                color = Fur.text,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "支持 OpenAI 兼容 / Anthropic / Gemini 三种接口格式",
                color = Fur.faint,
                fontSize = 10.5.sp,
            )

            FieldLabel("显示名称")
            LoginTextField(name, { name = it }, "如：DeepSeek")

            FieldLabel("接口格式")
            PillSelector(
                options = STYLE_IDS.map { styleLabel(it) },
                selected = STYLE_IDS.indexOf(style).coerceAtLeast(0),
            ) { idx -> style = STYLE_IDS[idx] }

            FieldLabel("Base URL")
            LoginTextField(baseUrl, { baseUrl = it }, "https://api.example.com/v1")

            FieldLabel("模型")
            LoginTextField(model, { model = it }, "如 deepseek-chat / gpt-4o-mini")

            FieldLabel("API Key")
            LoginTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                placeholder = "sk-…",
                password = true,
                show = showKey,
                onToggleShow = { showKey = !showKey },
            )
            Text(
                "Key 保存在本地配置中，仅用于向该厂商发起翻译请求。",
                color = Fur.faint,
                fontSize = 10.sp,
                lineHeight = 14.5.sp,
            )

            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val (sheetCancelInteraction, sheetCancelScale) = rememberMePress(0.96f)
                Row(
                    Modifier
                        .weight(1f)
                        .height(42.dp)
                        .graphicsLayer { scaleX = sheetCancelScale; scaleY = sheetCancelScale }
                        .meGlass(RoundedCornerShape(12.dp), glow = 0.3f)
                        .clickable(interactionSource = sheetCancelInteraction, indication = null, onClick = onDismiss),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("取消", color = Fur.dim, fontSize = 12.5.sp)
                }
                PrimaryButton(
                    label = "保存",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val n = name.trim()
                        val url = baseUrl.trim()
                        val m = model.trim()
                        when {
                            n.isEmpty() -> UiBus.show("请填写名称")
                            !url.startsWith("http://") && !url.startsWith("https://") ->
                                UiBus.show("Base URL 需以 http(s):// 开头")
                            m.isEmpty() -> UiBus.show("请填写模型名")
                            else -> onSave(
                                AiProviderConfig(
                                    id = existing?.id ?: ("custom_" + System.currentTimeMillis().toString(36)),
                                    name = n,
                                    style = style,
                                    baseUrl = url,
                                    model = m,
                                    apiKey = apiKey.trim(),
                                ),
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(text, color = Fur.dim, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 2.dp))
}
