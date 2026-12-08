package com.voca.speaker.ui.chat

import com.voca.speaker.audio.TurnAudioStore
import com.voca.speaker.data.SessionRecord
import com.voca.speaker.data.SessionStore
import com.voca.speaker.domain.CheckInWeeks
import com.voca.speaker.domain.PracticeMode
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.checkInWeeks
import com.voca.speaker.domain.checkInWindowStart
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 一次会话收口交给持久化层的最小标识、时间边界与练习模式。 */
data class SessionClosure(
    val id: String,
    val startedAt: Long,
    val endedAt: Long? = null,
    val mode: PracticeMode = PracticeMode.Free,
)

fun Segment.toClosure(
    endedAt: Long? = null,
    mode: PracticeMode = PracticeMode.Free,
): SessionClosure = SessionClosure(id = id, startedAt = startedAt, endedAt = endedAt, mode = mode)

/**
 * 会话段控制器：承接会话列表与打卡热力图加载、收段落盘、异步自动命名、改名、
 * 批量删除（含删当前段时不走收段复活）以及冷启动补名。
 */
class SegmentController(
    private val scope: CoroutineScope,
    private val store: SessionStore,
    private val audioStore: TurnAudioStore,
    private val ledger: SessionLedger,
    private val nameSession: suspend (List<Turn>) -> String?,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val _sessions = MutableStateFlow<List<SessionRecord>>(emptyList())
    val sessions: StateFlow<List<SessionRecord>> = _sessions.asStateFlow()

    private val _checkIn = MutableStateFlow(checkInWeeks(emptyList(), nowMs()))
    val checkIn: StateFlow<CheckInWeeks> = _checkIn.asStateFlow()

    private val namingJobs = ConcurrentHashMap<String, Job>()
    private val pendingRenames = AtomicInteger(0)

    init {
        scope.launch {
            runCancellableCatching {
                store.observeSessions().collect { list ->
                    // 手动改名落盘前跳过旧快照，避免内存态新标题被在途 Room 推送短暂回滚。
                    if (pendingRenames.get() == 0) {
                        _sessions.value = list
                    }
                }
            }
        }
    }

    /** 直接读取按开始时间倒序排列的扁平会话列表，避开按天分组后再拍平的冗余开销，并同步刷新打卡热力图。 */
    suspend fun loadAll() {
        val records = runCancellableCatching { store.observeSessions().first() }
            .getOrDefault(emptyList())
        _sessions.value = records
        refreshCheckIn()
    }

    /**
     * 将收口会话落盘并刷新列表；库中无对应轮次或该段已被删除时 [SessionStore.closeSession] 返回 null，
     * 此时不写空记录也不触发自动命名。
     */
    suspend fun closeAndRecord(closure: SessionClosure, turns: List<Turn>): SessionRecord? {
        val endedAt = closure.endedAt ?: nowMs()
        val record = runCancellableCatching {
            store.closeSession(closure.id, closure.startedAt, endedAt, closure.mode)
        }.getOrNull()
        if (record == null) {
            loadAll()
            return null
        }
        loadAll()
        if (!record.manualName && record.name.isBlank()) {
            scheduleAutoName(closure.id, turns)
        }
        return record
    }

    fun renameSession(sessionId: String, title: String) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return
        namingJobs.remove(sessionId)?.cancel()
        pendingRenames.incrementAndGet()
        // 先同步刷新内存态的手动标记，避免在途自动命名先于落库协程完成时看到旧状态。
        _sessions.value = _sessions.value.map { record ->
            if (record.id == sessionId) record.copy(name = cleanTitle, manualName = true) else record
        }
        val released = AtomicBoolean(false)
        fun releaseRename() {
            if (released.compareAndSet(false, true)) pendingRenames.decrementAndGet()
        }
        val job = scope.launch {
            try {
                runCancellableCatching { store.rename(sessionId, cleanTitle, manual = true) }
            } finally {
                releaseRename()
            }
            loadAll()
        }
        job.invokeOnCompletion { releaseRename() }
    }

    /**
     * 删除指定会话集合：命中当前正在进行的会话时先通过 [onAbandonActive] 放弃当前段，
     * 阻断收口写回导致已删会话复活，再清理轮次音频、数据库轮次与会话行，最后刷新列表与打卡统计。
     */
    suspend fun deleteSessions(
        ids: Set<String>,
        activeSessionId: String?,
        onAbandonActive: () -> Unit,
    ) {
        if (ids.isEmpty()) return
        ids.forEach { id -> namingJobs.remove(id)?.cancel() }
        val hitActive = (activeSessionId != null && activeSessionId in ids) || ledger.current.id in ids
        if (hitActive) {
            onAbandonActive()
        }
        for (id in ids) {
            val turns = runCancellableCatching { store.transcript(id) }.getOrDefault(emptyList())
            for (turn in turns) {
                runCancellableCatching { audioStore.delete(turn.id) }
            }
            runCancellableCatching { store.deleteSession(id) }
        }
        loadAll()
    }

    suspend fun deleteSession(
        id: String,
        activeSessionId: String?,
        onAbandonActive: () -> Unit,
    ) = deleteSessions(setOf(id), activeSessionId, onAbandonActive)

    suspend fun refreshCheckIn() {
        val now = nowMs()
        val practice = runCancellableCatching { store.practiceSessions(checkInWindowStart(now)) }
            .getOrDefault(emptyList())
        _checkIn.value = checkInWeeks(practice, now)
    }

    /** 启动后补齐最近一天内遗漏的自动会话标题，最多处理 [maxCount] 条。 */
    suspend fun backfillUnnamed(maxCount: Int = 3) {
        if (maxCount <= 0) return
        val pending = runCancellableCatching { store.takeUnnamed(limit = maxCount, now = nowMs()) }
            .getOrDefault(emptyList())
        if (pending.isEmpty()) return
        var renamedAny = false
        for (record in pending) {
            if (record.manualName || record.name.isNotBlank()) continue
            val turns = runCancellableCatching { store.transcript(record.id) }.getOrDefault(emptyList())
            if (turns.isEmpty()) continue
            val title = runCancellableCatching { nameSession(turns) }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: continue
            runCancellableCatching { store.rename(record.id, title, manual = false) }
            renamedAny = true
        }
        if (renamedAny) {
            loadAll()
        }
    }

    private fun scheduleAutoName(sessionId: String, fallbackTurns: List<Turn>) {
        // 用 LAZY 先入表再启动，保证同步调度器下也能正确注册并在完成回调中清理自身。
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val resolvedTurns = runCancellableCatching { store.transcript(sessionId) }
                .getOrDefault(emptyList())
                .ifEmpty { fallbackTurns }
            if (resolvedTurns.isEmpty()) return@launch
            val generated = runCancellableCatching { nameSession(resolvedTurns) }
                .getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return@launch
            runCancellableCatching { store.rename(sessionId, generated, manual = false) }
            loadAll()
        }
        namingJobs.put(sessionId, job)?.cancel()
        job.invokeOnCompletion { namingJobs.remove(sessionId, job) }
        job.start()
    }
}

private inline fun <T> runCancellableCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    Result.failure(t)
}
