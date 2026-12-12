// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import com.furhub.core.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 直接测试 [TranslationCache] 的持久化格式、容量淘汰与写盘节流。 */
class TranslationCacheTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `写入后 flush 落盘并可被新实例加载`() {
        val file = File(temp.root, "translation-cache.json")
        val cache = TranslationCache(file)

        cache.put("key-a", "译文甲")
        cache.put("key-b", "译文乙")
        cache.flushNow()

        assertTrue(file.isFile)
        val root = AppJson.parseToJsonElement(file.readText(Charsets.UTF_8)) as JsonArray
        assertEquals(2, root.size)
        val first = root[0].jsonObject
        assertEquals("key-a", first["k"]!!.jsonPrimitive.content)
        assertEquals("译文甲", first["v"]!!.jsonPrimitive.content)
        assertTrue(first.containsKey("t"))

        val reloaded = TranslationCache(file)
        assertEquals(2, reloaded.persistedCount())
        assertEquals("译文甲", reloaded.get("key-a"))
        assertEquals("译文乙", reloaded.get("key-b"))
    }

    @Test
    fun `文件不存在时正常从空缓存开始`() {
        val file = File(temp.root, "not-exist.json")
        val cache = TranslationCache(file)

        assertEquals(0, cache.persistedCount())
        assertNull(cache.get("missing"))
        cache.put("k", "v")
        cache.flushNow()
        assertTrue(file.isFile)
    }

    @Test
    fun `损坏或格式不符的文件被忽略`() {
        val file = File(temp.root, "corrupt.json")
        file.writeText("[{broken json", Charsets.UTF_8)
        assertEquals(0, TranslationCache(file).persistedCount())

        file.writeText("""{"k":"v"}""", Charsets.UTF_8) // 不是数组
        assertEquals(0, TranslationCache(file).persistedCount())

        // 数组里混入坏元素：只接受合法的 k/v 字符串
        val mixed = """
            [
              {"k": 1, "v": null},
              "junk",
              {"k": "good", "v": "正常"},
              {"k": "", "v": "空 key"}
            ]
        """.trimIndent()
        file.writeText(mixed, Charsets.UTF_8)
        val cache = TranslationCache(file)
        assertEquals(1, cache.persistedCount())
        assertEquals("正常", cache.get("good"))
    }

    @Test
    fun `超过磁盘上限按 lastUsed 淘汰最旧`() {
        val file = File(temp.root, "cap.json")
        var now = 1_000L
        val cache = TranslationCache(file, clock = { now })

        repeat(500) { i ->
            now += 1
            cache.put("k$i", "v$i")
        }
        assertEquals(500, cache.persistedCount())

        now += 1
        cache.put("k500", "v500")

        assertEquals(500, cache.persistedCount())
        assertFalse(cache.containsPersisted("k0"))
        assertTrue(cache.containsPersisted("k1"))
        assertTrue(cache.containsPersisted("k500"))

        cache.flushNow()
        val reloaded = TranslationCache(file)
        assertEquals(500, reloaded.persistedCount())
        assertFalse(reloaded.containsPersisted("k0"))
        assertEquals("v500", reloaded.get("k500"))
    }

    @Test
    fun `写盘节流与累积变更触发`() {
        val file = File(temp.root, "throttle.json")
        var now = 1_000_000L
        val cache = TranslationCache(
            file,
            flushIntervalMs = 2_000L,
            maxPendingWrites = 3,
            clock = { now },
        )

        cache.put("a", "1")
        cache.flushIfDue() // 首次变更 lastFlushAt==0，立即写盘
        assertTrue(file.readText(Charsets.UTF_8).contains("\"k\":\"a\""))

        now += 100
        cache.put("b", "2")
        cache.flushIfDue() // 未到 2s 且累计 1 条 < 3，不写
        assertFalse(file.readText(Charsets.UTF_8).contains("\"k\":\"b\""))

        cache.put("c", "3")
        cache.flushIfDue() // 累计 2 条 < 3，不写
        assertFalse(file.readText(Charsets.UTF_8).contains("\"k\":\"c\""))
        cache.put("d", "4")
        cache.flushIfDue() // 累计 3 条触发写盘
        assertTrue(file.readText(Charsets.UTF_8).contains("\"k\":\"d\""))

        now += 2_000
        cache.put("e", "5")
        cache.flushIfDue() // 距上次写盘满 2s，触发写盘
        assertTrue(file.readText(Charsets.UTF_8).contains("\"k\":\"e\""))
    }

    @Test
    fun `写失败静默忽略不影响读写`() {
        val dir = File(temp.root, "cache-is-a-directory")
        assertTrue(dir.mkdirs())
        val cache = TranslationCache(dir)

        cache.put("a", "1")
        cache.flushIfDue() // 目标不可写：不抛异常
        cache.flushNow()

        assertTrue(dir.isDirectory)
        assertEquals("1", cache.get("a")) // 内存缓存仍然可用
    }

    @Test
    fun `cacheFile 为 null 时不写盘`() {
        val cache = TranslationCache(null)
        cache.put("a", "1")
        cache.flushIfDue()
        cache.flushNow()
        assertEquals("1", cache.get("a"))
        assertEquals(1, cache.persistedCount())
    }

    @Test
    fun `内存容量小于磁盘时仍可从磁盘索引命中`() {
        val file = File(temp.root, "fallback.json")
        val cache = TranslationCache(file, memoryCapacity = 2, persistCapacity = 10)
        cache.put("k0", "v0")
        cache.put("k1", "v1")
        cache.put("k2", "v2") // 内存 LRU 淘汰 k0，但磁盘索引仍保留

        assertEquals("v0", cache.get("k0"))
    }

    @Test
    fun `清空后磁盘文件为空数组`() {
        val file = File(temp.root, "clear.json")
        val cache = TranslationCache(file)
        cache.put("a", "1")
        cache.flushNow()
        cache.clear()

        assertEquals(0, cache.persistedCount())
        val root = AppJson.parseToJsonElement(file.readText(Charsets.UTF_8)) as JsonArray
        assertEquals(0, root.size)
    }
}
