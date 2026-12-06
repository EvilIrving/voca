package com.voca.speaker.ui.chat

import android.app.Application
import androidx.room.Room
import com.voca.speaker.audio.TurnAudioStore
import com.voca.speaker.data.SessionStore
import com.voca.speaker.data.db.VocaDatabase
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.Turn
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SegmentControllerTest {

    private val app: Application = RuntimeEnvironment.getApplication()
    private lateinit var db: VocaDatabase
    private lateinit var store: SessionStore
    private lateinit var audioDir: File
    private lateinit var audioStore: TurnAudioStore
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(app, VocaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = SessionStore(db)
        audioDir = Files.createTempDirectory("voca-segment-controller-test").toFile()
        audioStore = TurnAudioStore(audioDir)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        audioDir.deleteRecursively()
    }

    @Test
    fun `closeAndRecord 落盘会话、更新打卡并在未命名时异步补齐自动标题`() = runBlocking {
        val nameCalls = AtomicInteger(0)
        val ledger = SessionLedger()
        val controller = SegmentController(
            scope = scope,
            store = store,
            audioStore = audioStore,
            ledger = ledger,
            nameSession = {
                nameCalls.incrementAndGet()
                "晨间咖啡闲聊"
            },
            nowMs = { System.currentTimeMillis() + 5_000L },
        )

        val startedAt = System.currentTimeMillis() - 10_000L
        val turns = listOf(
            Turn(id = "u1", speaker = Speaker.User, text = "I grabbed coffee today.", sessionId = "s1", durationMs = 2_000L, seq = 1),
            Turn(id = "e1", speaker = Speaker.Echo, text = "Nice! What did you order?", sessionId = "s1", seq = 2),
        )
        turns.forEach { store.insertTurn(it) }

        val recorded = controller.closeAndRecord(SessionClosure("s1", startedAt), turns)
        assertNotNull(recorded)
        assertEquals(1, recorded!!.rounds)
        assertEquals(listOf("s1"), controller.sessions.value.map { it.id })
        assertTrue(controller.checkIn.value.activeDays >= 1)
        assertEquals(2_000L, controller.checkIn.value.totalMs)

        awaitUntil { controller.sessions.value.firstOrNull()?.name == "晨间咖啡闲聊" }
        assertEquals(1, nameCalls.get())
        assertEquals("晨间咖啡闲聊", controller.sessions.value.first().name)
        assertFalse(controller.sessions.value.first().manualName)
    }

    @Test
    fun `closeAndRecord 对空会话返回 null 且跳过自动命名`() = runBlocking {
        val nameCalls = AtomicInteger(0)
        val controller = SegmentController(
            scope = scope,
            store = store,
            audioStore = audioStore,
            ledger = SessionLedger(),
            nameSession = {
                nameCalls.incrementAndGet()
                "不应生成"
            },
        )

        val now = System.currentTimeMillis()
        val result = controller.closeAndRecord(SessionClosure("empty-session", now - 5_000L, now), emptyList())

        assertNull(result)
        assertTrue(controller.sessions.value.isEmpty())
        delay(30L)
        assertEquals(0, nameCalls.get())
    }

    @Test
    fun `deleteSessions 删当前活动会话时触发 onAbandonActive、清音频且不再复活`() = runBlocking {
        val ledger = SessionLedger()
        val controller = SegmentController(
            scope = scope,
            store = store,
            audioStore = audioStore,
            ledger = ledger,
            nameSession = { null },
            nowMs = { System.currentTimeMillis() + 5_000L },
        )

        val startedAt = System.currentTimeMillis() - 10_000L
        val activeTurn = Turn(
            id = "u-active",
            speaker = Speaker.User,
            text = "Active session turn",
            sessionId = "s-active",
            durationMs = 3_000L,
            seq = 1,
        )
        val keepTurn = Turn(
            id = "u-keep",
            speaker = Speaker.User,
            text = "Keep session turn",
            sessionId = "s-keep",
            durationMs = 2_000L,
            seq = 1,
        )
        store.insertTurn(activeTurn)
        store.insertTurn(keepTurn)
        audioStore.write(activeTurn.id, byteArrayOf(1, 2, 3, 4))
        audioStore.write(keepTurn.id, byteArrayOf(5, 6, 7, 8))

        assertNotNull(controller.closeAndRecord(SessionClosure("s-keep", startedAt), listOf(keepTurn)))
        assertNotNull(controller.closeAndRecord(SessionClosure("s-active", startedAt), listOf(activeTurn)))
        ledger.adopt("s-active", startedAt)
        assertEquals(setOf("s-active", "s-keep"), controller.sessions.value.map { it.id }.toSet())

        var abandoned = 0
        controller.deleteSessions(
            ids = setOf("s-active"),
            activeSessionId = "s-active",
            onAbandonActive = {
                abandoned += 1
                // 放弃当前段不走 endSegment，直接作废账本并开启新段，阻断收口复活。
                ledger.discard()
                assertNull("discard 后当前段不得再交出收口记录", ledger.closeIfOpen())
                ledger.begin()
            },
        )

        assertEquals(1, abandoned)
        assertNull("当前会话的音频文件应一并删除", audioStore.read("u-active"))
        assertNotNull("其余会话的音频应原样保留", audioStore.read("u-keep"))
        assertTrue(store.transcript("s-active").isEmpty())
        assertEquals(listOf("s-keep"), controller.sessions.value.map { it.id })
        assertEquals(2_000L, controller.checkIn.value.totalMs)

        // 即使事后有迟到收口打到已删 id，也不得写出零轮记录或串入他段轮次导致复活。
        assertNull(controller.closeAndRecord(SessionClosure("s-active", startedAt), emptyList()))
        assertEquals(listOf("s-keep"), controller.sessions.value.map { it.id })
    }

    @Test
    fun `deleteSessions 仅删非活动会话时不触发 onAbandonActive`() = runBlocking {
        val ledger = SessionLedger()
        val controller = SegmentController(
            scope = scope,
            store = store,
            audioStore = audioStore,
            ledger = ledger,
            nameSession = { null },
        )

        val startedAt = System.currentTimeMillis() - 5_000L
        store.insertTurn(Turn(id = "t-active", speaker = Speaker.User, text = "stay", sessionId = "s-active", seq = 1))
        store.insertTurn(Turn(id = "t-other", speaker = Speaker.User, text = "gone", sessionId = "s-other", seq = 1))
        audioStore.write("t-active", byteArrayOf(1, 2))
        audioStore.write("t-other", byteArrayOf(3, 4))
        controller.closeAndRecord(SessionClosure("s-active", startedAt), emptyList())
        controller.closeAndRecord(SessionClosure("s-other", startedAt), emptyList())
        ledger.adopt("s-active", startedAt)

        var abandoned = 0
        controller.deleteSessions(
            ids = setOf("s-other"),
            activeSessionId = "s-active",
            onAbandonActive = { abandoned += 1 },
        )

        assertEquals(0, abandoned)
        assertEquals(listOf("s-active"), controller.sessions.value.map { it.id })
        assertNotNull(audioStore.read("t-active"))
        assertNull(audioStore.read("t-other"))
    }

    @Test
    fun `renameSession 立即生效、落库持久化并阻止在途自动命名覆盖`() = runBlocking {
        val namingStarted = CompletableDeferred<Unit>()
        val namingReply = CompletableDeferred<String?>()
        val controller = SegmentController(
            scope = scope,
            store = store,
            audioStore = audioStore,
            ledger = SessionLedger(),
            nameSession = {
                namingStarted.complete(Unit)
                namingReply.await()
            },
        )

        val startedAt = System.currentTimeMillis() - 5_000L
        val turn = Turn(id = "u-rn", speaker = Speaker.User, text = "Mock interview practice", sessionId = "s-rn", seq = 1)
        store.insertTurn(turn)
        controller.closeAndRecord(SessionClosure("s-rn", startedAt), listOf(turn))
        namingStarted.await()

        controller.renameSession("s-rn", "  面试热身  ")
        assertEquals("面试热身", controller.sessions.value.single { it.id == "s-rn" }.name)
        assertTrue(controller.sessions.value.single { it.id == "s-rn" }.manualName)

        // 空标题不覆盖已有手动标题。
        controller.renameSession("s-rn", "   ")
        assertEquals("面试热身", controller.sessions.value.single { it.id == "s-rn" }.name)

        // 放行在途自动命名，确认已被取消且库里手动名保持不变。
        namingReply.complete("自动生成的标题")
        awaitUntil { store.observeSessions().first().single { it.id == "s-rn" }.name == "面试热身" }
        delay(30L)

        val persisted = store.observeSessions().first().single { it.id == "s-rn" }
        assertEquals("面试热身", persisted.name)
        assertTrue(persisted.manualName)
        assertEquals("面试热身", controller.sessions.value.single { it.id == "s-rn" }.name)
    }

    @Test
    fun `refreshCheckIn 仅统计用户有效语音轮次并在删除后回落`() = runBlocking {
        val controller = SegmentController(
            scope = scope,
            store = store,
            audioStore = audioStore,
            ledger = SessionLedger(),
            nameSession = { null },
            nowMs = { System.currentTimeMillis() + 5_000L },
        )

        controller.refreshCheckIn()
        assertEquals(0, controller.checkIn.value.activeDays)
        assertEquals(0L, controller.checkIn.value.totalMs)

        store.insertTurn(Turn(id = "ci-u1", speaker = Speaker.User, text = "Hello", sessionId = "s-ci", durationMs = 2_000L, seq = 1))
        store.insertTurn(Turn(id = "ci-e1", speaker = Speaker.Echo, text = "Hi there", sessionId = "s-ci", durationMs = 4_000L, seq = 2))
        controller.refreshCheckIn()

        assertTrue(controller.checkIn.value.activeDays >= 1)
        assertEquals("助手音频时长不应计入打卡", 2_000L, controller.checkIn.value.totalMs)

        controller.deleteSession("s-ci", activeSessionId = null) {}
        assertEquals(0, controller.checkIn.value.activeDays)
        assertEquals(0L, controller.checkIn.value.totalMs)
    }

    @Test
    fun `backfillUnnamed 按上限补齐最近未命名会话并跳过已有标题会话`() = runBlocking {
        val generatedCount = AtomicInteger(0)
        val controller = SegmentController(
            scope = scope,
            store = store,
            audioStore = audioStore,
            ledger = SessionLedger(),
            nameSession = { turns ->
                val idx = generatedCount.incrementAndGet()
                "补名-$idx-${turns.first().sessionId}"
            },
            nowMs = { System.currentTimeMillis() + 5_000L },
        )

        val base = System.currentTimeMillis() - 60_000L
        listOf("u1", "u2", "u3", "named-1").forEachIndexed { idx, sid ->
            store.insertTurn(Turn(id = "t-$sid", speaker = Speaker.User, text = "Talk $sid", sessionId = sid, seq = 1))
            store.closeSession(sid, base + idx * 1_000L, base + idx * 1_000L + 500L)
        }
        store.rename("named-1", "已有标题", manual = true)

        controller.backfillUnnamed(maxCount = 2)

        assertEquals(2, generatedCount.get())
        val byId = controller.sessions.value.associateBy { it.id }
        assertEquals("已有标题", byId.getValue("named-1").name)
        assertEquals("按最新结束优先补齐两条，u3 与 u2 应先获名", 2, listOf("u1", "u2", "u3").count { byId.getValue(it).name.isNotBlank() })
        assertEquals("", byId.getValue("u1").name)
    }

    @Test
    fun `observeSessions 订阅自动同步底层数据库会话的新增、改名与删除`() = runBlocking {
        val controller = SegmentController(
            scope = scope,
            store = store,
            audioStore = audioStore,
            ledger = SessionLedger(),
            nameSession = { null },
        )

        val startedAt = System.currentTimeMillis() - 10_000L
        store.insertTurn(Turn(id = "u-live", speaker = Speaker.User, text = "Live update", sessionId = "s-live", seq = 1))
        store.closeSession("s-live", startedAt, startedAt + 5_000L)
        awaitUntil { controller.sessions.value.map { it.id } == listOf("s-live") }

        store.rename("s-live", "实时同步标题", manual = true)
        awaitUntil { controller.sessions.value.singleOrNull()?.name == "实时同步标题" }

        store.deleteSession("s-live")
        awaitUntil { controller.sessions.value.isEmpty() }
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
}
