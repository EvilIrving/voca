package com.voca.speaker.ui.chat

import com.voca.speaker.data.SessionStore
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.domain.VocabMastery
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 生词本控制器：统一持有生词列表流、当前段按轮次缓存的新词以及串行化数据库同步队列，
 * 避免快速删除后立即撤销或并发写入造成内存状态与本地数据库失步。
 */
class VocabController(
    private val scope: CoroutineScope,
    private val store: SessionStore,
    private val showNotice: (String) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private class DbOp(
        val action: suspend () -> Unit,
        val isWrite: Boolean = false,
        val done: CompletableDeferred<Unit>? = null,
    )

    private val _vocab = MutableStateFlow<List<VocabCard>>(emptyList())
    val vocab: StateFlow<List<VocabCard>> = _vocab.asStateFlow()

    private val turnVocab = ConcurrentHashMap<String, List<VocabCard>>()
    private val dbQueue = Channel<DbOp>(Channel.UNLIMITED)
    private val pendingWrites = AtomicInteger(0)

    init {
        val worker = scope.launch {
            for (op in dbQueue) {
                try {
                    op.action()
                    op.done?.complete(Unit)
                } catch (e: CancellationException) {
                    op.done?.completeExceptionally(e)
                    throw e
                } catch (t: Throwable) {
                    op.done?.completeExceptionally(t)
                } finally {
                    if (op.isWrite) pendingWrites.decrementAndGet()
                }
            }
        }
        worker.invokeOnCompletion { cause ->
            dbQueue.close()
            val error = cause ?: CancellationException("VocabController closed")
            while (true) {
                val pending = dbQueue.tryReceive().getOrNull() ?: break
                if (pending.isWrite) pendingWrites.decrementAndGet()
                pending.done?.completeExceptionally(error)
            }
        }
        scope.launch {
            runVocabCatching {
                store.observeVocab().collect { cards ->
                    // 乐观写入尚未全量落盘时跳过中间快照，防止快速删除后立即撤销被旧状态闪烁覆盖。
                    if (pendingWrites.get() == 0) {
                        _vocab.value = cards
                    }
                }
            }
        }
    }

    /** 异步从本地数据库重新载入全部生词卡。 */
    fun load() {
        enqueue {
            _vocab.value = runVocabCatching { store.loadVocab() }.getOrDefault(emptyList())
        }
    }

    /** 挂起等待前置队列落盘后从数据库重新载入生词列表。 */
    suspend fun loadNow() {
        enqueueAndAwait {
            _vocab.value = runVocabCatching { store.loadVocab() }.getOrDefault(emptyList())
        }
    }

    /** 本轮分析产出新词：记录轮次缓存、乐观合并到内存流并按序落库。 */
    fun addFromTurn(turnId: String, cards: List<VocabCard>) {
        val unique = cards.distinctBy { it.word.lowercase() }
        if (unique.isEmpty()) return
        turnVocab[turnId] = unique
        pendingWrites.incrementAndGet()
        merge(unique)
        enqueueWrite { runVocabCatching { store.recordVocab(unique) } }
    }

    /** 迟到分析（会话已切走后写回）直接合并并同步落库。 */
    suspend fun record(cards: List<VocabCard>) {
        val unique = cards.distinctBy { it.word.lowercase() }
        if (unique.isEmpty()) return
        pendingWrites.incrementAndGet()
        merge(unique)
        enqueueWriteAndAwait { runVocabCatching { store.recordVocab(unique) } }
    }

    /** 评测抽屉主动点「收进生词本」：落库该轮生词并同步更新内存态与提示。 */
    fun save(turnId: String) {
        val cards = turnVocab[turnId].orEmpty()
        if (cards.isEmpty()) return
        pendingWrites.incrementAndGet()
        merge(cards)
        enqueueWrite { runVocabCatching { store.recordVocab(cards) } }
        showNotice(NOTICE_SAVED)
    }

    /** 对话或盲测中命中待回收语块：乐观推进掌握度与复现次数并串行落库。 */
    fun recordRecall(recalled: Map<String, VocabMastery>) {
        if (recalled.isEmpty()) return
        val now = nowMs()
        val byKey = recalled.entries.associate { (word, mastery) -> word.lowercase() to mastery }
        pendingWrites.incrementAndGet()
        _vocab.update { current ->
            current.map { card ->
                val hit = byKey[card.word.lowercase()] ?: return@map card
                val promoted = if (hit.code > card.mastery.code) hit else card.mastery
                card.copy(mastery = promoted, repeats = card.repeats + 1, lastSeenAt = now)
            }.sortedByDescending { it.lastSeenAt }
        }
        enqueueWrite {
            runVocabCatching {
                recalled.forEach { (word, mastery) -> store.recordVocabRecall(word, mastery, now) }
            }
        }
    }

    /** 忽略大小写乐观移除并按序删除数据库行。 */
    fun remove(word: String) {
        pendingWrites.incrementAndGet()
        _vocab.update { list -> list.filterNot { it.word.equals(word, ignoreCase = true) } }
        enqueueWrite { runVocabCatching { store.deleteVocab(word) } }
    }

    /** 撤销删除：若内存流尚未存在则按最近出现时间倒序插回，并按序恢复数据库行。 */
    fun restore(card: VocabCard) {
        pendingWrites.incrementAndGet()
        var added = false
        _vocab.update { list ->
            if (list.any { it.word.equals(card.word, ignoreCase = true) }) {
                added = false
                list
            } else {
                added = true
                (listOf(card) + list).sortedByDescending { it.lastSeenAt }
            }
        }
        if (added) {
            enqueueWrite { runVocabCatching { store.restoreVocab(card) } }
        } else {
            pendingWrites.decrementAndGet()
        }
    }

    /** 切换会话段时清空当前段按轮次缓存的生词映射，不影响已入库生词列表。 */
    fun clearTurnCache() {
        turnVocab.clear()
    }

    /** 等待所有已入队的数据库读写执行完毕，供单测精准同步状态。 */
    internal suspend fun awaitIdle() {
        enqueueAndAwait {}
    }

    private fun merge(cards: List<VocabCard>) {
        val now = nowMs()
        val incoming = cards.distinctBy { it.word.lowercase() }.associateBy { it.word.lowercase() }
        _vocab.update { current ->
            val known = current.mapTo(HashSet()) { it.word.lowercase() }
            val merged = current.map { card ->
                incoming[card.word.lowercase()]?.let { card.copy(repeats = card.repeats + 1, lastSeenAt = now) }
                    ?: card
            }
            val fresh = incoming.values
                .filterNot { it.word.lowercase() in known }
                .map { it.copy(lastSeenAt = now) }
            fresh + merged
        }
    }

    private fun enqueue(action: suspend () -> Unit) {
        dbQueue.trySend(DbOp(action))
    }

    private suspend fun enqueueAndAwait(action: suspend () -> Unit) {
        if (!scope.isActive) return
        val done = CompletableDeferred<Unit>()
        if (dbQueue.trySend(DbOp(action, done = done)).isFailure) return
        done.await()
    }

    private fun enqueueWrite(action: suspend () -> Unit) {
        if (dbQueue.trySend(DbOp(action, isWrite = true)).isFailure) {
            pendingWrites.decrementAndGet()
        }
    }

    private suspend fun enqueueWriteAndAwait(action: suspend () -> Unit) {
        if (!scope.isActive) {
            pendingWrites.decrementAndGet()
            return
        }
        val done = CompletableDeferred<Unit>()
        if (dbQueue.trySend(DbOp(action, isWrite = true, done = done)).isFailure) {
            pendingWrites.decrementAndGet()
            return
        }
        done.await()
    }

    companion object {
        private const val NOTICE_SAVED = "已收进生词本"
    }
}

private inline fun <T> runVocabCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    Result.failure(t)
}
