package com.voca.speaker.data.analysis

import com.voca.speaker.domain.GrammarFix
import com.voca.speaker.domain.GrammarReview
import com.voca.speaker.domain.Register
import com.voca.speaker.domain.Review
import com.voca.speaker.domain.Rewrite
import com.voca.speaker.domain.VocabCard

data class TurnAnalysis(
    val review: Review,
    val vocab: List<VocabCard>,
)

/** 单次文本分析的结果：成功带着报告与生词，失败带着归类后的原因。 */
sealed interface AnalysisOutcome {
    data class Done(val analysis: TurnAnalysis) : AnalysisOutcome
    data class Failed(val notice: String) : AnalysisOutcome
}

/** 一轮对话消息，传给流式文本回复接口。 */
data class DialogueMessage(
    val role: String,
    val content: String,
)

/** 单次流式对话回复结果：成文或归类后的单句错误。 */
sealed interface DialogueOutcome {
    data class Done(val text: String) : DialogueOutcome
    data class Failed(val notice: String) : DialogueOutcome
}

/**
 * 异步文本分析与流式口语对话统一接口。
 * 对话、语法分析、气泡译文、会话命名与记忆合并共用设置页装配的同一台 OpenAI 兼容引擎。
 */
interface TurnAnalyzer {
    /** 流式口语回复：逐块回调 [onDelta] 实现边出字边送 TTS，协程取消立即断开网络流。 */
    suspend fun streamReply(
        systemPrompt: String,
        history: List<DialogueMessage>,
        onDelta: suspend (String) -> Unit,
    ): DialogueOutcome = DialogueOutcome.Failed("未配置文本模型")

    suspend fun analyze(text: String, turnId: String, context: String? = null): TurnAnalysis?

    suspend fun analyzeOutcome(text: String, turnId: String, context: String? = null): AnalysisOutcome =
        analyze(text, turnId, context)?.let(AnalysisOutcome::Done) ?: AnalysisOutcome.Failed("")

    /** 气泡译文：中文释义随轮落库。 */
    suspend fun translate(text: String): String?

    /** 会话名：材料是整段对话的文字流水，返回能指认内容的短语。 */
    suspend fun name(transcript: String): String?

    /**
     * 会话记忆：把这一轮的材料并进现有记忆，返回改写后的整段正文。
     * 记忆是内部机制，界面没有入口，改写规则写在提示词里，用户改的是角色与场景。
     */
    suspend fun memorize(memory: String, material: String): String?
}

internal fun rewriteOf(register: Register, text: String?, gloss: String?): Rewrite? {
    if (text.isNullOrBlank()) return null
    return Rewrite(register = register, text = text, gloss = gloss.orEmpty())
}

internal fun reviewOf(
    original: String,
    score: Int,
    note: String,
    rewrites: List<Rewrite>,
    issues: List<GrammarFix> = emptyList(),
): Review = Review(
    original = original,
    grammar = GrammarReview(score = score.coerceIn(0, 100), note = note, issues = issues),
    pronunciation = null,
    rewrites = rewrites,
)
