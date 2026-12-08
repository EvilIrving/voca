package com.voca.speaker.data

import android.content.Context
import androidx.compose.runtime.Immutable
import com.voca.speaker.data.db.MemoryRow
import com.voca.speaker.data.db.SessionRow
import com.voca.speaker.data.db.TurnRow
import com.voca.speaker.data.db.VocaDatabase
import com.voca.speaker.data.db.VocaDb
import com.voca.speaker.data.db.VocabRow
import com.voca.speaker.domain.AnalysisStatus
import com.voca.speaker.domain.PracticeMode
import com.voca.speaker.domain.PracticeSession
import com.voca.speaker.domain.Review
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.SpokenTurn
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.domain.VocabMastery
import com.voca.speaker.domain.withoutAnnotation
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

/**
 * 会话与生词的本地存储。全部数据留在设备上，不上传任何服务端。
 */
class SessionStore(
    private val db: VocaDatabase,
) {
    constructor(context: Context) : this(VocaDb.open(context))

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun loadTurns(): List<Turn> = db.turns().all().mapNotNull { it.toTurn() }

    /** 用户全部非空发言原文，供本机核心词库离线统计主动词汇画像。 */
    suspend fun loadUserTexts(): List<String> = db.turns().userTexts()

    /** 观察全部会话的时间线变化，按开始时间倒序推送。 */
    fun observeSessions(): Flow<List<SessionRecord>> =
        db.sessions().observeAll().map { rows -> rows.map { it.toRecord() } }

    /** 观察生词库变化，按最近出现时间倒序推送。 */
    fun observeVocab(): Flow<List<VocabCard>> =
        db.vocab().observeAll().map { rows -> rows.map { it.toCard() } }

    /** 全局记忆：跨会话保留的那一段。库里没有这一行时返回 null，由调用方拿默认起点顶上。 */
    suspend fun globalMemory(): String? = db.memory().byId(GlobalMemoryId)?.text

    /** 带上次更新时刻的全局记忆记录，供每日一次的自动刷新判定是否已跨天。 */
    suspend fun globalMemoryRecord(): MemoryRecord? =
        db.memory().byId(GlobalMemoryId)?.let { MemoryRecord(it.text, it.updatedAt) }

    /** 指定时间段内落库的全部对话轮次，供跨天后的每日记忆汇总。 */
    suspend fun turnsSince(sinceMs: Long, untilMs: Long = System.currentTimeMillis()): List<Turn> =
        db.turns().between(sinceMs, untilMs).mapNotNull { it.toTurn() }

    /** 改写完的记忆整段盖掉，时间戳只作记录，读的时候不参与判定。设置页改的也是这条路。 */
    suspend fun saveMemory(text: String) {
        db.memory().put(MemoryRow(id = GlobalMemoryId, text = text, updatedAt = System.currentTimeMillis()))
    }

    /** 写入一条新轮次；同 id 已存在时忽略，保留首次创建时刻与先后序号。 */
    suspend fun insertTurn(turn: Turn) {
        db.turns().insertIfAbsent(turn.toRow())
    }

    /**
     * 只更新仍在库里的轮次：迟到的译文、音频路径或回复更新走这条路，
     * 轮次已被删掉时受影响行数为 0，直接返回假而不重新插回。
     */
    suspend fun updateTurn(turn: Turn): Boolean {
        val row = turn.toRow()
        return db.turns().update(
            id = row.id,
            speaker = row.speaker,
            text = row.text,
            reviewJson = row.reviewJson,
            audioPath = row.audioPath,
            translation = row.translation,
            sessionId = row.sessionId,
            durationMs = row.durationMs,
        ) > 0
    }

    suspend fun setSaved(turnId: String, saved: Boolean) = db.turns().setSaved(turnId, saved)

    /**
     * 只写这一轮的评测结果：收段之后才回来的分析走这条路，按主键单行定位，不扫全表也不重新插行。
     * 这一轮已经被删掉就不写，返回假表示没有落到任何一行上。
     */
    suspend fun saveReview(turnId: String, review: Review): Boolean {
        val row = db.turns().byId(turnId) ?: return false
        return db.turns().update(
            id = row.id,
            speaker = row.speaker,
            text = row.text,
            reviewJson = json.encodeToString(review),
            audioPath = row.audioPath,
            translation = row.translation,
            sessionId = row.sessionId,
            durationMs = row.durationMs,
        ) > 0
    }

    suspend fun deleteTurn(turnId: String) = db.turns().delete(turnId)

    /** 全部词条按最近出现时间倒序；分组与筛选由 domain 的 vocabPage 统一算，存储层不再自己分天。 */
    suspend fun loadVocab(): List<VocabCard> = db.vocab().all().map { it.toCard() }

    suspend fun recordVocab(cards: List<VocabCard>) {
        val now = System.currentTimeMillis()
        cards.forEach { card ->
            val inserted = db.vocab().insertIfAbsent(
                VocabRow(
                    word = card.word,
                    phonetic = card.phonetic,
                    meaning = card.meaning,
                    example = card.example,
                    highlight = card.highlight,
                    repeats = card.repeats,
                    firstSeenAt = now,
                    lastSeenAt = now,
                    mastery = card.mastery.code,
                    register = card.register,
                ),
            )
            // 已在库里的词是又出现了一次：内容刷新、复现次数加一，firstSeenAt 保持首次收录的时间。
            if (inserted == -1L) {
                db.vocab().refresh(
                    word = card.word,
                    phonetic = card.phonetic,
                    meaning = card.meaning,
                    example = card.example,
                    highlight = card.highlight,
                    register = card.register,
                    now = now,
                )
            }
        }
    }

    /** 记录对话或语块盲测中的调用结果，推进复现次数、最近出现时刻与掌握度。 */
    suspend fun recordVocabRecall(
        word: String,
        mastery: VocabMastery,
        now: Long = System.currentTimeMillis(),
    ) = db.vocab().recordRecall(word, mastery.code, now)

    /** 左滑删掉的词先落库：界面已经乐观拿掉，库里不删就是下次冷启动又冒出来。 */
    suspend fun deleteVocab(word: String) = db.vocab().delete(word)

    /** 撤销时整行插回去，复现次数、掌握度与语体都按原值恢复。 */
    suspend fun restoreVocab(card: VocabCard) = db.vocab().restore(
        VocabRow(
            word = card.word,
            phonetic = card.phonetic,
            meaning = card.meaning,
            example = card.example,
            highlight = card.highlight,
            repeats = card.repeats,
            firstSeenAt = card.lastSeenAt,
            lastSeenAt = card.lastSeenAt,
            mastery = card.mastery.code,
            register = card.register,
        ),
    )

    /**
     * 会话结束时签到一条记录，轮次、双项均值与新词数从 [startedAt] 到 [endedAt] 的库里算出来。
     * 已经有一行的（接着聊回来的那一段）不另起一行，只把收口时间与重算的读数写回去，
     * 名字与起点保持第一次的值；尚未成行且没有落盘任何轮次时返回 null，避免删当前会话后写出零轮空记录。
     */
    suspend fun closeSession(
        id: String,
        startedAt: Long,
        endedAt: Long = System.currentTimeMillis(),
        mode: PracticeMode = PracticeMode.Free,
    ): SessionRecord? {
        val existing = db.sessions().byId(id)
        val turnsInSession = if (existing != null) {
            db.turns().bySession(id)
        } else {
            db.turns().bindSession(id, startedAt, endedAt)
            db.turns().bySession(id)
        }
        if (existing == null && turnsInSession.isEmpty()) return null
        val reviews = turnsInSession.mapNotNull { it.toTurn()?.review }
        val rounds = turnsInSession.count { it.speaker == Speaker.User.name }
        val pronunciationAvg = reviews.mapNotNull { it.pronunciation?.score }.mean()
        val grammarAvg = reviews.map { it.grammar.score }.mean()
        val newWordCount = db.vocab().countFirstSeenSince(startedAt)
        if (existing != null) {
            db.sessions().updateStats(id, endedAt, rounds, pronunciationAvg, grammarAvg, newWordCount)
            return db.sessions().byId(id)?.toRecord() ?: existing.toRecord()
        }
        val row = SessionRow(
            id = id,
            name = "",
            startedAt = startedAt,
            endedAt = endedAt,
            rounds = rounds,
            pronunciationAvg = pronunciationAvg,
            grammarAvg = grammarAvg,
            newWordCount = newWordCount,
            manualName = false,
            mode = mode.wire,
        )
        db.sessions().insertIfAbsent(row)
        return db.sessions().byId(id)?.toRecord() ?: row.toRecord()
    }

    /**
     * 打卡热力图读的那份流水：窗口内的每段会话，连同其中每一轮自己说过的录音长度。
     * 间隔怎么并成块在 domain 的 practiceBlocks 里，存储层只把料备齐。
     */
    suspend fun practiceSessions(since: Long): List<PracticeSession> =
        db.turns().practiceTurnsSince(since)
            .groupBy({ it.sessionId }, { SpokenTurn(it.createdAt, it.durationMs) })
            .map { (_, turns) -> PracticeSession(turns) }

    suspend fun loadSessions(now: Long = System.currentTimeMillis()): List<SessionGroup> =
        db.sessions().all().map { it.toRecord() }.groupedByDay(now)

    /** 启动时补写遗漏的自动名：最近一天里还没名字的会话，最新结束的排在前面。 */
    suspend fun takeUnnamed(limit: Int = 3, now: Long = System.currentTimeMillis()): List<SessionRecord> =
        db.sessions().unnamedSince(now - UnnamedWindow, limit).map { it.toRecord() }

    /** 自动命名与回看要看整段对话，优先按 sessionId 取，找不到时退回时间窗圈词条。 */
    suspend fun transcript(sessionId: String): List<Turn> {
        val bySession = db.turns().bySession(sessionId).mapNotNull { it.toTurn() }
        if (bySession.isNotEmpty()) return bySession
        val session = db.sessions().byId(sessionId) ?: return emptyList()
        return db.turns().between(session.startedAt, session.endedAt).mapNotNull { it.toTurn() }
    }

    /** [manual] 为真表示用户亲手改的名字，此后自动补名不能覆盖。 */
    suspend fun rename(id: String, name: String, manual: Boolean) {
        // 空名字会让会话永远停在未命名状态，同时把自动补名挡在门外。
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        db.sessions().rename(id, trimmed, manual)
    }

    /** 删一段会话：轮次、录音文件与会话自身一起清，音频按列里的路径逐个删。 */
    suspend fun deleteSession(sessionId: String) {
        val turns = db.turns().bySession(sessionId)
        turns.mapNotNull { it.audioPath }.forEach { path -> runCatching { File(path).delete() } }
        db.turns().deleteBySession(sessionId)
        db.sessions().delete(sessionId)
    }

    private fun Turn.toRow(createdAt: Long = System.currentTimeMillis()): TurnRow = TurnRow(
        id = id,
        speaker = speaker.name,
        text = text,
        reviewJson = review?.let { json.encodeToString(it) },
        createdAt = createdAt,
        audioPath = audioPath,
        saved = saved,
        translation = translation,
        sessionId = sessionId,
        durationMs = durationMs,
        seq = seq,
    )

    private fun TurnRow.toTurn(): Turn? {
        val speaker = runCatching { Speaker.valueOf(speaker) }.getOrNull() ?: return null
        val review = reviewJson?.let { runCatching { json.decodeFromString<Review>(it) }.getOrNull() }
        return Turn(
            id = id,
            speaker = speaker,
            text = text,
            review = review,
            audioPath = audioPath,
            analysis = if (review != null) AnalysisStatus.Ready else AnalysisStatus.None,
            saved = saved,
            translation = translation,
            sessionId = sessionId,
            durationMs = durationMs,
            seq = seq,
        )
    }

    private fun VocabRow.toCard(): VocabCard = VocabCard(
        id = word,
        word = word,
        phonetic = phonetic,
        meaning = meaning.withoutAnnotation(),
        example = example,
        highlight = highlight,
        repeats = repeats,
        lastSeenAt = lastSeenAt,
        mastery = VocabMastery.of(mastery),
        register = register,
    )

    private fun SessionRow.toRecord(): SessionRecord = SessionRecord(
        id = id,
        name = name,
        startedAt = startedAt,
        endedAt = endedAt,
        rounds = rounds,
        pronunciationAvg = pronunciationAvg,
        grammarAvg = grammarAvg,
        newWordCount = newWordCount,
        manualName = manualName,
        mode = PracticeMode.of(mode),
    )

    private fun List<Int>.mean(): Int? = if (isEmpty()) null else (sum().toDouble() / size).roundToInt()

    private companion object {
        const val UnnamedWindow = 24 * 60 * 60 * 1000L

        /** 全局记忆只有这一条，不按会话分表，也不随会话收口增删。 */
        const val GlobalMemoryId = "global"
    }
}

/** 带上次更新时刻的全局记忆记录。 */
@Immutable
data class MemoryRecord(val text: String, val updatedAt: Long)
