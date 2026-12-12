// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.core

import java.io.File

/** 配置持久化：App 用应用私有目录，dev 用工程内目录，实现一致。 */
class ConfigStore(private val file: File) {
    private var cached: AppConfig? = null

    @Synchronized
    fun load(): AppConfig {
        cached?.let { return it }
        val cfg = try {
            if (file.exists()) {
                val p = AppJson.decodeFromString(AppConfig.serializer(), file.readText())
                normalize(p)
            } else defaults()
        } catch (e: Exception) {
            defaults()
        }
        cached = cfg
        return cfg
    }

    @Synchronized
    fun save(cfg: AppConfig): AppConfig {
        cached = cfg
        runCatching {
            ensureDir(file.parentFile ?: File("."))
            file.writeText(AppJson.encodeToString(AppConfig.serializer(), cfg))
        }
        return cfg
    }

    @Synchronized
    fun update(block: (AppConfig) -> AppConfig): AppConfig = save(block(load()))

    private fun normalize(c: AppConfig): AppConfig {
        val providers = if (c.aiProviders.isEmpty()) defaultProviders() else c.aiProviders
        val active = c.activeProviderId?.takeIf { id -> providers.any { it.id == id } } ?: providers.firstOrNull { it.apiKey.isNotBlank() }?.id ?: providers.firstOrNull()?.id
        return c.copy(aiProviders = providers, activeProviderId = active)
    }

    companion object {
        val PRESET_PROVIDERS: List<AiProviderConfig> = listOf(
            AiProviderConfig("deepseek", "DeepSeek", "openai", "https://api.deepseek.com/v1", "deepseek-chat"),
            AiProviderConfig("openai", "OpenAI", "openai", "https://api.openai.com/v1", "gpt-4o-mini"),
            AiProviderConfig("siliconflow", "硅基流动 SiliconFlow", "openai", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-72B-Instruct"),
            AiProviderConfig("openrouter", "OpenRouter", "openai", "https://openrouter.ai/api/v1", "google/gemini-2.0-flash-001"),
            AiProviderConfig("zhipu", "智谱 GLM", "openai", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash"),
            AiProviderConfig("moonshot", "Moonshot Kimi", "openai", "https://api.moonshot.cn/v1", "moonshot-v1-8k"),
            AiProviderConfig("gemini", "Google Gemini", "gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.0-flash"),
            AiProviderConfig("claude", "Anthropic Claude", "anthropic", "https://api.anthropic.com/v1", "claude-3-5-haiku-latest"),
        )

        fun defaultProviders(): List<AiProviderConfig> = PRESET_PROVIDERS

        fun defaults(): AppConfig = AppConfig(
            aiProviders = defaultProviders(),
            activeProviderId = "deepseek",
        )
    }
}
