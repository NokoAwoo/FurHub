// SPDX-FileCopyrightText: 2026 FurHub Authors
// SPDX-License-Identifier: GPL-3.0-only

package com.furhub.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiUrlsTest {

    @Test
    fun `openai baseUrl 智能补全`() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AiUrls.openAiChat("https://api.deepseek.com"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AiUrls.openAiChat("https://api.deepseek.com/"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AiUrls.openAiChat("https://api.deepseek.com/v1"),
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AiUrls.openAiChat("https://api.deepseek.com/v1/"),
        )
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            AiUrls.openAiChat("https://open.bigmodel.cn/api/paas/v4"),
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            AiUrls.openAiChat("https://api.openai.com/v1/chat/completions"),
        )
        assertEquals(
            "https://api.moonshot.cn/v1/chat/completions",
            AiUrls.openAiChat("https://api.moonshot.cn/v1"),
        )
    }

    @Test
    fun `anthropic baseUrl 智能补全`() {
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            AiUrls.anthropicMessages("https://api.anthropic.com"),
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            AiUrls.anthropicMessages("https://api.anthropic.com/v1"),
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            AiUrls.anthropicMessages("https://api.anthropic.com/v1/"),
        )
        assertEquals(
            "https://proxy.example.com/anthropic/v1/messages",
            AiUrls.anthropicMessages("https://proxy.example.com/anthropic/v1/messages"),
        )
    }

    @Test
    fun `gemini baseUrl 智能补全并带 key`() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=k-123",
            AiUrls.geminiGenerate("https://generativelanguage.googleapis.com/v1beta", "gemini-2.0-flash", "k-123"),
        )
        // 不带版本目录时补 /v1beta
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=k-123",
            AiUrls.geminiGenerate("https://generativelanguage.googleapis.com", "gemini-2.0-flash", "k-123"),
        )
        // 模型带 models/ 前缀不会重复
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=k",
            AiUrls.geminiGenerate(
                "https://generativelanguage.googleapis.com/v1beta",
                "models/gemini-2.0-flash",
                "k",
            ),
        )
        // baseUrl 已带 /models
        assertEquals(
            "https://example.com/models/gemini-pro:generateContent?key=k",
            AiUrls.geminiGenerate("https://example.com/models", "gemini-pro", "k"),
        )
        // 完整地址不重复拼 key
        assertEquals(
            "https://example.com/v1beta/models/gemini-pro:generateContent?key=old",
            AiUrls.geminiGenerate(
                "https://example.com/v1beta/models/gemini-pro:generateContent?key=old",
                "gemini-pro",
                "new",
            ),
        )
    }

    @Test
    fun `版本段识别`() {
        assertTrue(AiUrls.isVersionSegment("v1"))
        assertTrue(AiUrls.isVersionSegment("v1beta"))
        assertTrue(AiUrls.isVersionSegment("v4"))
        assertTrue(AiUrls.isVersionSegment("v2.5"))
        assertTrue(!AiUrls.isVersionSegment("chat"))
        assertTrue(!AiUrls.isVersionSegment("api.deepseek.com"))
    }
}
