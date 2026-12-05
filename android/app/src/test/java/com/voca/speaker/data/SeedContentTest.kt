package com.voca.speaker.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 出厂文字只有代码里这一份，运行时不读仓库里的 `prompts/`：改动时代码与工作副本同步修改。
 */
class SeedContentTest {

    @Test
    fun `出厂系统提示词包含自然口语建议且禁止附带书面点评或 Markdown`() {
        val prompt = SeedContent.DefaultPrompt

        assertTrue("这段是给陪练的行为说明", prompt.contains("可理解性输入"))
        assertTrue(prompt.contains("雅思六点五"))
        assertTrue("对话中自然给出更合适的口语表达建议", prompt.contains("更合适的表达"))
        assertTrue("禁止附带书面点评或 Markdown 符号", prompt.contains("严禁在回复末尾附带书面语法纠错"))
        assertFalse("出厂值不该带换行", prompt.contains("\n"))

        val repoCopy = File("../prompts/system.md")
        if (repoCopy.isFile) {
            assertEquals("代码常量与 prompts/system.md 必须保持逐字一致", repoCopy.readText().trim(), prompt)
        }
    }

    @Test
    fun `开场材料现在是空的，空就沿用固定问候`() {
        assertEquals("", SeedContent.SessionOpening)
        assertEquals("你好", com.voca.speaker.ui.chat.openingOf(SeedContent.SessionOpening, "你好"))
    }

    @Test
    fun `全局记忆的起点讲的是怎么记住`() {
        val seed = SeedContent.DefaultMemory

        assertTrue(seed.contains("记住"))
        assertTrue("还要说得清怎么改", seed.contains("旧说法被推翻就直接改写"))
        assertTrue("记忆是一段叙述", seed.contains("连贯的中文叙述"))
    }
}
