package com.voca.speaker.domain

import androidx.compose.runtime.Immutable
import com.voca.designsystem.Tone

/**
 * 六种口语练习模式：自由对练为默认路径，其余五种各自携带运行时教练协议与开场触发语，
 * 落库使用稳定 wire 标识，界面展示、时长与语气元数据统一从此处读取。
 */
enum class PracticeMode(
    val wire: String,
    val label: String,
    val meta: String,
    val durationMinutes: Int?,
    val tone: Tone,
) {
    Free("free", "自由对练", "不限时", null, Tone.You),
    ChunkDrill("chunk_drill", "语块特训", "15 分钟", 15, Tone.Grammar),
    BlindRecall("blind_recall", "盲测复习", "3 条", null, Tone.Pronunciation),
    Diagnostic("diagnostic", "诊断提炼", "5 分钟", 5, Tone.Warning),
    Ielts("ielts", "雅思迁移", "Part 1–3", null, Tone.Grammar),
    ScriptPause("script_pause", "台词半句", "贴台词", null, Tone.Pronunciation),
    ;

    companion object {
        fun of(wire: String?): PracticeMode {
            val normalized = wire?.trim()?.lowercase()
            return entries.firstOrNull { it.wire == normalized } ?: Free
        }
    }
}

/**
 * 为指定模式拼装运行时口语教练指令（不覆盖用户自定义角色提示词与全局记忆）。
 * 自由对练返回空串，沿用默认提示词与无感语块回收。
 */
fun modePromptBlock(
    mode: PracticeMode,
    targetChunks: List<VocabCard> = emptyList(),
    scriptText: String = "",
): String = when (mode) {
    PracticeMode.Free -> ""
    PracticeMode.BlindRecall -> recallPromptBlock(targetChunks, blindTest = true)
    PracticeMode.ChunkDrill -> buildString {
        append("本场为 15 分钟语块特训，按四阶段推进：")
        append("1）情境听读：先用自然口语讲一段 3 至 4 句的生活小故事，自然嵌入 3 条目标语块；")
        append("2）语块提炼：逐条带对方拆解这 3 条语块的意思与使用语境，每轮只讲一条并让对方复述确认；")
        append("3）换境实战：给每个语块换一个新生活场景，让对方用自己的话造句并口头运用；")
        append("4）收尾盲测：不提示原词，依次抛出 3 个简短场景检验对方能否主动说出。")
        if (targetChunks.isNotEmpty()) {
            append("\n本场目标语块：\n")
            append(formatChunkList(targetChunks))
        } else {
            append("\n对方暂未指定目标语块，请围绕日常工作或生活自选 3 条高频实用口语语块贯穿四阶段。")
        }
        append("\n全程纯口语英语交流、每次控制在两三句内、不使用 Markdown。")
    }
    PracticeMode.Diagnostic -> buildString {
        append("本场为 5 分钟诊断提炼：前 3 至 4 轮先围绕对方最近的工作、生活或感兴趣的话题轻松自由聊，")
        append("像真人朋友一样自然追问，不要中途打断纠错；")
        append("观察对方表达里最卡壳、最生硬或最依赖中式直译的地方，满 4 至 5 轮或对方收尾时，")
        append("口头提炼最值得立刻掌握的 3 条高频地道语块，结合对方刚才说过的原意给出替换示范，并邀请对方挑一条立刻用出来。")
        append("全程纯口语无 Markdown。")
    }
    PracticeMode.Ielts -> buildString {
        append("本场为雅思口语 Part 1 至 Part 3 语块迁移训练：")
        append("先用 2 轮 Part 1 日常短问热身，再给出一道 Part 2 话题卡请对方连续陈述 1 至 2 分钟，")
        append("最后切入 2 至 3 轮 Part 3 抽象追问；每个阶段自然创造机会让对方把目标语块迁移到不同语境与抽象层级里。")
        if (targetChunks.isNotEmpty()) {
            append("\n本场优先迁移的目标语块：\n")
            append(formatChunkList(targetChunks))
        }
        append("\n每次只抛一个问题、保持自然考官追问节奏，每轮简洁回应后再推进，全程纯口语无 Markdown。")
    }
    PracticeMode.ScriptPause -> buildString {
        val cleaned = scriptText.trim()
        append("本场为台词半句口语补全训练：")
        if (cleaned.isNotEmpty()) {
            append("从下方台词或素材中挑选 3 条最可迁移到日常口语的高频语块：\n")
            append(cleaned)
            append("\n")
        } else {
            append("对方未贴入台词，请先自选一段真实生活对话里的 3 条高频可迁移语块。")
        }
        append("规则：每次先说出台词或改写情境的前半句，在目标语块之前戛然而止并邀请对方口头补全后半句；")
        append("等对方说出后再简短反馈，未补出时先给情境提示、再给首词提示、最后给出完整表达让对方跟说一遍，")
        append("3 条全部练完后再把它们放进新场景做一轮快速回测。全程纯口语无 Markdown。")
    }
}

/**
 * 模式开场时发给模型的内部触发语（不落入用户气泡）：
 * 自由对练与诊断提炼由用户先开口，返回 null；其余模式由陪练先抛出第一轮任务。
 */
fun modeOpeningPrompt(
    mode: PracticeMode,
    targetChunks: List<VocabCard> = emptyList(),
    scriptText: String = "",
): String? = when (mode) {
    PracticeMode.Free, PracticeMode.Diagnostic -> null
    PracticeMode.BlindRecall -> BlindTestOpeningPrompt
    PracticeMode.ChunkDrill -> if (targetChunks.isNotEmpty()) {
        "Please begin Stage 1 of the 15-minute chunk drill now. Tell a short, natural 3-sentence everyday story that weaves in the target chunks, then invite me to respond."
    } else {
        "Please begin Stage 1 of the 15-minute chunk drill now. Pick 3 useful everyday spoken chunks, tell a short natural 3-sentence story using them, and invite me to respond."
    }
    PracticeMode.Ielts ->
        "Please start our IELTS speaking transfer session with a warm, natural Part 1 opening question."
    PracticeMode.ScriptPause -> if (scriptText.isNotBlank()) {
        "Please start the script-pause drill using the provided script. Pick the first transferable chunk, deliver the spoken lead-in up to right before that chunk, and pause for me to complete it aloud."
    } else {
        "Please start the script-pause drill with a natural everyday half-sentence lead-in, pausing right before a useful spoken chunk for me to complete aloud."
    }
}

private fun formatChunkList(chunks: List<VocabCard>): String = chunks.joinToString("\n") { card ->
    val gloss = card.meaning.trim()
    val reg = card.register.trim().takeIf { it.isNotEmpty() }?.let { "（$it）" }.orEmpty()
    if (gloss.isEmpty()) "- ${card.word}$reg" else "- ${card.word}$reg：$gloss"
}

/** 盲测卡片的判定结局：未作答、无提示主动说出、经提示说出、未能说出。 */
enum class BlindOutcome { Pending, Active, Hinted, Missed }

/** 盲测三阶脚手架提示：语境线索、首词提示、完整语块。 */
enum class ScaffoldStep { Context, FirstWord, Full }

/** 单道盲测题的界面投影状态。 */
@Immutable
data class BlindTestItem(
    val card: VocabCard,
    val scenario: String,
    val contextHint: String,
    val revealedStep: ScaffoldStep? = null,
    val outcome: BlindOutcome = BlindOutcome.Pending,
)

/** 盲测复习会话的整体进度状态。 */
@Immutable
data class BlindTestState(
    val items: List<BlindTestItem> = emptyList(),
    val currentIndex: Int = 0,
    val loading: Boolean = false,
    val finished: Boolean = false,
)
