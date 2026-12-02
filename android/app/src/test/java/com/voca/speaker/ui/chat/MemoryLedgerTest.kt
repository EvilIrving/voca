package com.voca.speaker.ui.chat

import com.voca.speaker.data.SeedContent
import com.voca.speaker.domain.MemoryMaxChars
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全局记忆账本契约：初始种入、每日一次跨天刷新（含无变化时刷新时间戳防重复请求）与设置页手写改写。
 */
class MemoryLedgerTest {

    private val saved = mutableListOf<String>()

    private fun ledger(seed: String = "") = MemoryLedger(seed, persist = { saved += it })

    @Test
    fun `库是空的时候种下出厂起点，并且当场写库`() = runBlocking {
        val memory = ledger()

        memory.seedWith(SeedContent.DefaultMemory)

        assertEquals(SeedContent.DefaultMemory, memory.text.value)
        assertEquals(listOf(SeedContent.DefaultMemory), saved)
    }

    @Test
    fun `库里留着上一场那份就接着用，不重种`() = runBlocking {
        val memory = ledger()

        memory.seedWith("他叫李明，周四面试，准备雅思。")

        assertEquals("他叫李明，周四面试，准备雅思。", memory.text.value)
        assertEquals(1, saved.size)
    }

    @Test
    fun `当天已更新过不发请求，跨天后有对话才改写一次`() = runBlocking {
        val memory = ledger("旧记忆")
        val todayStart = 1_700_000_000_000L
        var calls = 0

        assertFalse(
            memory.refreshDaily(
                lastUpdatedAt = todayStart + 1_000L,
                todayStart = todayStart,
                materialProvider = { "学生：hello" },
                rewrite = { _, _ -> calls += 1; "不应触发" },
            ),
        )
        assertEquals(0, calls)

        assertFalse(
            memory.refreshDaily(
                lastUpdatedAt = todayStart - 1_000L,
                todayStart = todayStart,
                materialProvider = { null },
                rewrite = { _, _ -> calls += 1; "不应触发" },
            ),
        )
        assertEquals(0, calls)

        assertTrue(
            memory.refreshDaily(
                lastUpdatedAt = todayStart - 1_000L,
                todayStart = todayStart,
                materialProvider = { "学生：I am preparing for IELTS." },
                rewrite = { _, _ -> calls += 1; "他在准备雅思。" },
            ),
        )
        assertEquals(1, calls)
        assertEquals("他在准备雅思。", memory.text.value)
        assertEquals(listOf("他在准备雅思。"), saved)
    }

    @Test
    fun `模型返回一字不差的原文也刷新时间戳，避免当天重复发请求；失败与超长则拒绝`() = runBlocking {
        val memory = ledger("他叫李明。")
        val todayStart = 1_700_000_000_000L

        assertTrue(
            "返回相同文本表示今日无新事实，需写回推进 updatedAt",
            memory.refreshDaily(
                lastUpdatedAt = todayStart - 1_000L,
                todayStart = todayStart,
                materialProvider = { "学生：Hi" },
                rewrite = { _, _ -> "他叫李明。" },
            ),
        )
        assertEquals(listOf("他叫李明。"), saved)
        saved.clear()

        listOf(null, "   ", "字".repeat(MemoryMaxChars + 1)).forEach { bad ->
            assertFalse(
                memory.refreshDaily(
                    lastUpdatedAt = todayStart - 1_000L,
                    todayStart = todayStart,
                    materialProvider = { "学生：Hi" },
                    rewrite = { _, _ -> bad },
                ),
            )
            assertEquals("他叫李明。", memory.text.value)
        }
        assertTrue("失败或抄原文时不推进时间戳", saved.isEmpty())
    }

    @Test
    fun `设置页手写的整段当场收并写库，没改动不重写`() = runBlocking {
        val memory = ledger("他叫李明。")

        memory.replace("他叫李明。")
        assertTrue(saved.isEmpty())

        memory.replace("  他在准备雅思，周四面试。\n")
        assertEquals("他在准备雅思，周四面试。", memory.text.value)
        assertEquals(listOf("他在准备雅思，周四面试。"), saved)

        val long = "字".repeat(MemoryMaxChars + 1)
        memory.replace(long)
        assertEquals(long, memory.text.value)
    }
}
