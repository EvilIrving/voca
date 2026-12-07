package com.voca.speaker.ui.chat

import android.app.Application
import androidx.room.Room
import com.voca.speaker.data.SessionStore
import com.voca.speaker.data.db.VocaDatabase
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.domain.VocabMastery
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class VocabControllerTest {

    private val app: Application = RuntimeEnvironment.getApplication()
    private lateinit var db: VocaDatabase
    private lateinit var store: SessionStore
    private lateinit var scope: CoroutineScope
    private lateinit var notices: CopyOnWriteArrayList<String>

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(app, VocaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = SessionStore(db)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        notices = CopyOnWriteArrayList()
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    @Test
    fun `loadNow 与 load 从数据库载入生词并按最近出现时间倒序`() = runBlocking {
        store.restoreVocab(card("older", lastSeenAt = 1_000L))
        store.restoreVocab(card("newer", lastSeenAt = 3_000L))
        store.restoreVocab(card("middle", lastSeenAt = 2_000L))

        val controller = newController()
        controller.loadNow()
        assertEquals(listOf("newer", "middle", "older"), controller.vocab.value.map { it.word })

        store.restoreVocab(card("latest", lastSeenAt = 4_000L))
        controller.load()
        controller.awaitIdle()
        assertEquals(listOf("latest", "newer", "middle", "older"), controller.vocab.value.map { it.word })
    }

    @Test
    fun `addFromTurn 乐观合并生词、大小写去重并同步累加复现次数`() = runBlocking {
        var now = 10_000L
        val controller = newController(nowMs = { now })

        controller.addFromTurn(
            turnId = "u1",
            cards = listOf(
                card("burn out", repeats = 1),
                card("Burn Out", repeats = 1),
                card("wrap up", repeats = 1),
            ),
        )
        assertEquals(setOf("burn out", "wrap up"), controller.vocab.value.map { it.word.lowercase() }.toSet())
        assertEquals(2, controller.vocab.value.size)
        assertTrue(controller.vocab.value.all { it.lastSeenAt > 0L && it.repeats == 1 })

        now = 20_000L
        controller.addFromTurn(
            turnId = "u2",
            cards = listOf(card("BURN OUT", repeats = 1)),
        )
        val memBurnOut = controller.vocab.value.single { it.word.equals("burn out", ignoreCase = true) }
        assertEquals(2, memBurnOut.repeats)
        assertTrue(memBurnOut.lastSeenAt > 0L)

        controller.awaitIdle()
        val persisted = store.loadVocab()
        assertEquals(2, persisted.size)
        val dbBurnOut = persisted.single { it.word.equals("burn out", ignoreCase = true) }
        assertEquals(2, dbBurnOut.repeats)
    }

    @Test
    fun `save 按轮次缓存落库并提示，未知轮次或清理缓存后静默忽略`() = runBlocking {
        val controller = newController(nowMs = { 50_000L })

        controller.addFromTurn("u1", listOf(card("take off", repeats = 1)))
        controller.save("u1")
        assertEquals(listOf("已收进生词本"), notices.toList())
        assertEquals(2, controller.vocab.value.single().repeats)

        controller.awaitIdle()
        assertEquals(2, store.loadVocab().single().repeats)

        notices.clear()
        controller.save("unknown-turn")
        assertTrue(notices.isEmpty())

        controller.clearTurnCache()
        controller.save("u1")
        assertTrue(notices.isEmpty())
        assertEquals(1, controller.vocab.value.size)
    }

    @Test
    fun `remove 与 restore 忽略大小写删除、按时间倒序恢复防重复且串行落库不乱序`() = runBlocking {
        store.restoreVocab(card("older", lastSeenAt = 1_000L, repeats = 1))
        store.restoreVocab(card("middle", lastSeenAt = 2_000L, repeats = 4))
        store.restoreVocab(card("newer", lastSeenAt = 3_000L, repeats = 2))

        val controller = newController()
        controller.loadNow()

        controller.remove("MIDDLE")
        assertEquals(listOf("newer", "older"), controller.vocab.value.map { it.word })

        // 删除后立即撤销：队列保证先删后插，避免多线程下 delete 反向覆盖 restore。
        controller.restore(card("middle", lastSeenAt = 2_000L, repeats = 4))
        assertEquals(listOf("newer", "middle", "older"), controller.vocab.value.map { it.word })

        // 重复撤销不同大小写的同一词不产生重复卡片。
        controller.restore(card("MIDDLE", lastSeenAt = 2_000L, repeats = 4))
        assertEquals(3, controller.vocab.value.size)

        controller.awaitIdle()
        val persisted = store.loadVocab()
        assertEquals(listOf("newer", "middle", "older"), persisted.map { it.word })
        assertEquals(4, persisted.single { it.word == "middle" }.repeats)
    }

    @Test
    fun `record 供迟到分析直接合并并同步落库，空列表不写入`() = runBlocking {
        val controller = newController(nowMs = { 30_000L })

        controller.record(emptyList())
        assertTrue(controller.vocab.value.isEmpty())
        assertTrue(store.loadVocab().isEmpty())

        controller.record(listOf(card("catch up", repeats = 1)))
        assertEquals(listOf("catch up"), controller.vocab.value.map { it.word })
        assertEquals(listOf("catch up"), store.loadVocab().map { it.word })
    }

    @Test
    fun `observeVocab 订阅自动同步底层数据库生词的新增与删除`() = runBlocking {
        val controller = newController()

        store.restoreVocab(card("catch up", lastSeenAt = 2_000L))
        awaitUntil { controller.vocab.value.map { it.word } == listOf("catch up") }

        store.restoreVocab(card("wrap up", lastSeenAt = 5_000L))
        awaitUntil { controller.vocab.value.map { it.word } == listOf("wrap up", "catch up") }

        store.deleteVocab("catch up")
        awaitUntil { controller.vocab.value.map { it.word } == listOf("wrap up") }
    }

    @Test
    fun `recordRecall 乐观推进掌握度与复现次数并持久化，且已掌握不回退`() = runBlocking {
        var now = 10_000L
        store.restoreVocab(card("snowed under", repeats = 1, lastSeenAt = 1_000L))
        val controller = newController(nowMs = { now })
        controller.loadNow()

        controller.recordRecall(mapOf("SNOWED UNDER" to VocabMastery.Prompted))
        val afterPrompt = controller.vocab.value.single()
        assertEquals(VocabMastery.Prompted, afterPrompt.mastery)
        assertEquals(2, afterPrompt.repeats)

        now = 20_000L
        controller.recordRecall(mapOf("snowed under" to VocabMastery.Mastered))
        val afterMaster = controller.vocab.value.single()
        assertEquals(VocabMastery.Mastered, afterMaster.mastery)
        assertEquals(3, afterMaster.repeats)

        // 已主动掌握的语块后续即便在提示场景再次用到，也不回退为 Prompted。
        now = 30_000L
        controller.recordRecall(mapOf("snowed under" to VocabMastery.Prompted))
        controller.awaitIdle()
        val persisted = store.loadVocab().single()
        assertEquals(VocabMastery.Mastered, persisted.mastery)
        assertEquals(4, persisted.repeats)
        assertEquals(30_000L, persisted.lastSeenAt)
    }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, condition: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("condition not met within ${timeoutMs}ms")
            }
            delay(10L)
        }
    }

    private fun newController(nowMs: () -> Long = System::currentTimeMillis): VocabController =
        VocabController(
            scope = scope,
            store = store,
            showNotice = { notices.add(it) },
            nowMs = nowMs,
        )

    private fun card(
        word: String,
        repeats: Int = 1,
        lastSeenAt: Long = 0L,
    ) = VocabCard(
        id = word,
        word = word,
        phonetic = "/test/",
        meaning = "释义",
        example = "I used $word today.",
        highlight = word,
        repeats = repeats,
        lastSeenAt = lastSeenAt,
    )
}
