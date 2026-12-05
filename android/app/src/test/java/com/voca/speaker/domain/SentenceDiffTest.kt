package com.voca.speaker.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceDiffTest {

    @Test
    fun `标记原句与改写句之间的词级替换并保持原文无损还原`() {
        val original = "I am very interesting in this book."
        val rewrite = "I'm really interested in this book."

        val diff = diffSentence(original, rewrite)

        assertTrue(diff.hasDiff)
        assertEquals(original, diff.original.joinToString("") { it.text })
        assertEquals(rewrite, diff.rewrite.joinToString("") { it.text })
        assertEquals(
            listOf(
                DiffSpan("I am very interesting", DiffMark.Changed),
                DiffSpan(" in this book.", DiffMark.Same),
            ),
            diff.original,
        )
        assertEquals(
            listOf(
                DiffSpan("I'm really interested", DiffMark.Changed),
                DiffSpan(" in this book.", DiffMark.Same),
            ),
            diff.rewrite,
        )
    }

    @Test
    fun `中英混说只标出中文片段与对应的英文替换`() {
        val original = "Yesterday I went to a 咖啡店 and bought a coffee."
        val rewrite = "Yesterday I went to a coffee shop and grabbed a coffee."

        val diff = diffSentence(original, rewrite)

        assertTrue(diff.hasDiff)
        assertEquals(original, diff.original.joinToString("") { it.text })
        assertEquals(rewrite, diff.rewrite.joinToString("") { it.text })
        assertEquals(
            listOf("咖啡店", "bought"),
            diff.original.filter { it.mark == DiffMark.Changed }.map { it.text },
        )
        assertEquals(
            listOf("coffee shop", "grabbed"),
            diff.rewrite.filter { it.mark == DiffMark.Changed }.map { it.text },
        )
    }

    @Test
    fun `纯大小写与引号格式差异不算改动`() {
        val diff = diffSentence("i don't know.", "I don’t know.")

        assertFalse(diff.hasDiff)
        assertTrue(diff.original.all { it.mark == DiffMark.Same })
        assertTrue(diff.rewrite.all { it.mark == DiffMark.Same })
    }

    @Test
    fun `完全无重叠词时不整句标红`() {
        val diff = diffSentence("我昨天去了咖啡店。", "I went to a coffee shop yesterday.")

        assertFalse(diff.hasDiff)
        assertEquals(listOf(DiffSpan("我昨天去了咖啡店。", DiffMark.Same)), diff.original)
        assertEquals(
            listOf(DiffSpan("I went to a coffee shop yesterday.", DiffMark.Same)),
            diff.rewrite,
        )
    }
}
