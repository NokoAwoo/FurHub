// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 翻译缓存持久化的端到端测试：
 * 第一次翻译落盘 → 新建 Translator 实例从磁盘加载 → 相同文本命中缓存、不再发起 HTTP。
 */
class TranslationCachePersistenceTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val firstText = "Kael flicked his tail and grinned."
    private val firstTranslation = "凯尔甩了甩尾巴，咧嘴笑了。"

    @Test
    fun `写入后新实例命中缓存不发起 HTTP`() = runBlocking {
        val cacheFile = File(temp.root, "translation-cache.json")
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["$firstTranslation"]""") }
            val config = TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl))

            val first = Translator({ config }, cacheFile)
            val firstResponse = first.translate(listOf(firstText))
            assertEquals(listOf(firstTranslation), firstResponse.translations)
            assertEquals(1, server.requestCount)
            assertTrue("首次翻译后应已落盘", cacheFile.isFile)
            assertEquals(1, first.persistedCacheCount())

            // 模拟进程重启：新的 Translator 实例从同一文件加载缓存
            val second = Translator({ config }, cacheFile)
            assertEquals(1, second.cachedCount())
            assertEquals(1, second.persistedCacheCount())
            val secondResponse = second.translate(listOf(firstText))
            assertEquals(listOf(firstTranslation), secondResponse.translations)
            assertEquals("命中持久化缓存后不应再发 HTTP", 1, server.requestCount)
        }
    }

    @Test
    fun `缓存文件目录不存在时自动创建`() = runBlocking {
        val cacheFile = File(temp.root, "nested/deep/translation-cache.json")
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["自动创建目录的译文"]""") }
            val config = TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl))

            val first = Translator({ config }, cacheFile)
            assertEquals(listOf("自动创建目录的译文"), first.translate(listOf("Hello.")).translations)
            assertTrue(cacheFile.isFile)

            val second = Translator({ config }, cacheFile)
            second.translate(listOf("Hello."))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `损坏的缓存文件被忽略并重建`() = runBlocking {
        val cacheFile = File(temp.root, "translation-cache.json")
        cacheFile.writeText("[{not-json", Charsets.UTF_8)
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["重建后的译文"]""") }
            val config = TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl))

            val first = Translator({ config }, cacheFile)
            assertEquals(listOf("重建后的译文"), first.translate(listOf("Corrupted.")).translations)
            assertTrue(cacheFile.readText(Charsets.UTF_8).contains("重建后的译文"))

            val second = Translator({ config }, cacheFile)
            second.translate(listOf("Corrupted."))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `缓存文件不可写不影响翻译主流程`() = runBlocking {
        val cacheFile = File(temp.root, "cache-is-a-directory")
        assertTrue(cacheFile.mkdirs())
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["只读也能翻译"]""") }
            val config = TestConfigs.config(TestConfigs.provider(baseUrl = server.baseUrl))

            val translator = Translator({ config }, cacheFile)
            val response = translator.translate(listOf("Read only."))

            assertEquals(listOf("只读也能翻译"), response.translations)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `老的单参数构造仍然可用且不写盘`() {
        val single = Translator { TestConfigs.config(TestConfigs.provider(baseUrl = "https://example.com/v1")) }
        val dual = Translator(
            { TestConfigs.config(TestConfigs.provider(baseUrl = "https://example.com/v1")) },
            File(temp.root, "dual.json"),
        )
        assertNotNull(single.providers())
        assertNotNull(dual.providers())
        assertEquals(0, single.persistedCacheCount())
    }

    @Test
    fun `不同 provider 与 target 不会误命中持久化缓存`() = runBlocking {
        val cacheFile = File(temp.root, "isolation.json")
        MockHttpServer().use { server ->
            server.handler = { openAiResponse("""["隔离测试译文"]""") }
            val providerA = TestConfigs.provider(id = "p-a", baseUrl = server.baseUrl)
            val providerB = TestConfigs.provider(id = "p-b", baseUrl = server.baseUrl)
            val text = "Kael wagged his tail."

            val first = Translator({ TestConfigs.config(providerA) }, cacheFile)
            first.translate(listOf(text), target = "zh-CN")
            first.flushCacheNow()
            assertEquals(1, server.requestCount)

            // 同 provider + 同 target：命中持久化缓存
            val same = Translator({ TestConfigs.config(providerA) }, cacheFile)
            same.translate(listOf(text), target = "zh-CN")
            assertEquals(1, server.requestCount)

            // 不同 provider：不命中
            val other = Translator({ TestConfigs.config(providerB) }, cacheFile)
            other.translate(listOf(text), target = "zh-CN")
            assertEquals(2, server.requestCount)

            // 同 provider、不同 target：不命中
            other.translate(listOf(text), target = "ja")
            assertEquals(3, server.requestCount)
        }
    }
}
