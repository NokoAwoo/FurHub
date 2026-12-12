// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationParserTest {

    @Test
    fun `纯 JSON 数组`() {
        val result = TranslationParser.parse("""["你好，狼。","第二段。"]""", 2)
        assertEquals(listOf("你好，狼。", "第二段。"), result)
    }

    @Test
    fun `代码围栏 json`() {
        val raw = "```json\n[\"凯尔抖了抖耳朵。\", \"他低声笑了。\"]\n```"
        assertEquals(listOf("凯尔抖了抖耳朵。", "他低声笑了。"), TranslationParser.parse(raw, 2))
    }

    @Test
    fun `代码围栏无语言标记`() {
        val raw = "```\n[\"只有一段\"]\n```"
        assertEquals(listOf("只有一段"), TranslationParser.parse(raw, 1))
    }

    @Test
    fun `数组前后有多余文字`() {
        val raw = "好的，以下是翻译结果：\n[\"第一条译文\", \"第二条译文\"]\n希望对你有帮助。"
        assertEquals(listOf("第一条译文", "第二条译文"), TranslationParser.parse(raw, 2))
    }

    @Test
    fun `条数不一致返回 null 由调用方降级`() {
        assertNull(TranslationParser.parse("""["只有一条"]""", 2))
        assertNull(TranslationParser.parse("""["a","b","c"]""", 2))
    }

    @Test
    fun `坏 JSON 返回 null`() {
        assertNull(TranslationParser.parse("这不是 JSON", 2))
        assertNull(TranslationParser.parse("""["未闭合""", 2))
    }

    @Test
    fun `单段允许纯文本输出`() {
        val raw = "```\n凯尔抖了抖耳朵，尾巴轻轻拍打着地面。\n```"
        assertEquals(listOf("凯尔抖了抖耳朵，尾巴轻轻拍打着地面。"), TranslationParser.parse(raw, 1))
    }

    @Test
    fun `单段容忍多元素数组取第一条`() {
        assertEquals(listOf("第一段"), TranslationParser.parse("""["第一段"]""", 1))
        assertEquals(listOf("第一段"), TranslationParser.parse("""["第一段","多余的"]""", 1))
    }

    @Test
    fun `单段容忍 JSON 字符串字面量与译文前缀`() {
        assertEquals(listOf("你好"), TranslationParser.parse("\"你好\"", 1))
        assertEquals(listOf("你好"), TranslationParser.parse("译文：你好", 1))
    }

    @Test
    fun `数组元素为 text 对象时也能解析`() {
        val raw = """[{"text":"甲"},{"translation":"乙"}]"""
        assertEquals(listOf("甲", "乙"), TranslationParser.parse(raw, 2))
    }

    @Test
    fun `围栏清理与 JSON 字符串清理`() {
        assertEquals("abc", TranslationParser.stripFences("```json\nabc\n```"))
        assertEquals("abc", TranslationParser.cleanSingle("\"abc\""))
    }

    @Test
    fun `空输出返回 null`() {
        assertNull(TranslationParser.parse("", 1))
        assertNull(TranslationParser.parse("   ", 1))
    }

    @Test
    fun `译文含转义换行`() {
        val raw = """["第一行\n第二行"]"""
        assertEquals(listOf("第一行\n第二行"), TranslationParser.parse(raw, 1))
        assertTrue(TranslationParser.parse(raw, 1)!!.first().contains('\n'))
    }
}
