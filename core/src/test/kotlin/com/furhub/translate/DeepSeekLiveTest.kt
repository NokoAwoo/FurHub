// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import com.furhub.core.AiProviderConfig
import com.furhub.core.ApiException
import com.furhub.core.AppConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * 真实 DeepSeek 联调（需要环境变量 FURHUB_TEST_KEY，未设置时整类跳过）。
 *
 * 运行方式：
 *   FURHUB_TEST_KEY="$(cat /tmp/furhub-key.txt)" ./gradlew :core:test --tests "com.furhub.translate.DeepSeekLiveTest"
 *
 * 注意：Key 只从环境变量读取，绝不写入代码、日志或仓库。
 */
class DeepSeekLiveTest {

    private val apiKey: String? = System.getenv("FURHUB_TEST_KEY")
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it.startsWith("sk-") }

    @Before
    fun requireKey() {
        Assume.assumeTrue(
            "未设置 FURHUB_TEST_KEY 环境变量，跳过真实 DeepSeek 联调",
            apiKey != null,
        )
    }

    @Test(timeout = 180_000)
    fun `DeepSeek 真实翻译两段英文兽圈小说`() = runBlocking {
        val config = AppConfig(
            aiProviders = listOf(
                AiProviderConfig(
                    id = "deepseek",
                    name = "DeepSeek",
                    style = "openai",
                    baseUrl = "https://api.deepseek.com/v1",
                    model = "deepseek-chat",
                    apiKey = apiKey!!,
                ),
            ),
            activeProviderId = "deepseek",
            targetLang = "zh-CN",
        )
        val translator = Translator { config }

        val texts = listOf(
            "Kael, an anthro grey wolf, adjusted the muzzle of his fursuit and studied the ref sheet " +
                "of his new fursona. \"Another YCH?\" his feral companion teased, tail wagging.",
            "The dragon's scales shimmered under the convention lights as he signed the commission sheet, " +
                "promising to finish the next chapter before the next full moon.",
        )

        val response = try {
            translator.translate(texts, providerId = "deepseek", target = "zh-CN")
        } catch (e: ApiException) {
            if (e.code == "ai_network" || e.code == "ai_timeout") {
                Assume.assumeTrue("网络不可用，跳过真实 DeepSeek 联调：${e.message}", false)
                return@runBlocking
            }
            throw AssertionError("DeepSeek 真实联调失败：[${e.code}] ${e.message}", e)
        }

        assertEquals("DeepSeek", response.provider)
        assertEquals(2, response.translations.size)
        response.translations.forEachIndexed { index, text ->
            assertTrue("第 ${index + 1} 段译文不能为空", text.isNotBlank())
            val cjkCount = text.count { it.code in 0x4E00..0x9FFF }
            assertTrue("第 ${index + 1} 段应为中文译文（CJK 字数 $cjkCount）：$text", cjkCount >= 5)
        }
        val joined = response.translations.joinToString("\n")
        val furryHints = listOf("兽", "狼", "狐", "龙", "爪", "尾", "鳞", "兽装", "兽设", "YCH", "fursuit")
        assertTrue("译文应体现兽圈语境：$joined", furryHints.any { joined.contains(it) })
        println("===== DeepSeek 真实译文样例（第 1 段）=====")
        println(response.translations[0])
        println("===== DeepSeek 真实译文样例（第 2 段）=====")
        println(response.translations[1])
    }
}
