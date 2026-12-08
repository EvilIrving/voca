package com.voca.speaker.domain

/**
 * 会话记忆的规矩。记忆跨会话保留：每一段开场从默认记忆起头，轮末由文本模型把新内容
 * 并进去，下一次建连接时整段进系统提示。这里只放纯粹的判定，读写编排在 ChatViewModel。
 * 记忆正文在设置页可见可改，改写规矩只由提示词与这几条判定定。
 */

/** 记忆正文字数上限。几百字装不下一个人讲过的事，几千字才够；再往上说明模型在抄对话原文。 */
const val MemoryMaxChars = 4000

/**
 * 系统提示的拼法：角色提示词在前，记忆在中，运行时语块回收与轻量 i+1 扩词提示接在末尾。
 * 记忆是一段叙述而不是指令清单，前缀把它交出去，模型才不会把记住的事复述给对方听。
 */
fun systemPromptOf(
    rolePrompt: String,
    memory: String,
    recallBlock: String = "",
    expansionBlock: String = "",
): String {
    val parts = listOf(rolePrompt.trim(), memoryBlock(memory), recallBlock.trim(), expansionBlock.trim())
        .filter { it.isNotEmpty() }
    return parts.joinToString("\n\n")
}

private fun memoryBlock(memory: String): String {
    val text = memory.trim()
    return if (text.isEmpty()) "" else "以下是这场对话已经记住的事，当作你自己的记忆，不要向对方复述：\n$text"
}

/**
 * 改写回到手上时收不收：空文本、抄了原文的超长文本、与手上这份一字不差的都退回。
 * 这条判定只拦自动改写，设置页手写的那份原样收（见 MemoryLedger.replace）。
 * 返回 null 表示这一轮的记忆保持不变，宁可留旧的那份，也不收一份说不清来处的东西。
 */
fun admitMemory(current: String, candidate: String?): String? {
    val next = candidate?.trim().orEmpty()
    if (next.isEmpty() || next == current.trim()) return null
    if (next.length > MemoryMaxChars) return null
    return next
}

/** 对话流水的一行：谁说的、说了什么。会话名只看纯对话文本，继续走这一份写法。 */
fun transcriptLine(turn: Turn): String =
    "${if (turn.speaker == Speaker.User) "学生" else "助教"}：${turn.text}"

/**
 * 每日记忆的单行材料：用户轮次附带评测抽屉查出的语法点评、地道改写与声学发音偏误，
 * 让全局记忆持续捕捉高频语法弱项与易错音素。
 */
internal fun memoryLine(turn: Turn): String {
    val base = transcriptLine(turn)
    if (turn.speaker != Speaker.User) return base
    val review = turn.review ?: return base
    val note = review.grammar.note.trim()
    val idiomatic = review.rewrites
        .firstOrNull { it.register == Register.Idiomatic }
        ?.text
        ?.trim()
        ?.takeIf { it.isNotEmpty() && !it.equals(turn.text.trim(), ignoreCase = true) }
    val pron = review.pronunciation
    if (note.isEmpty() && idiomatic == null && pron == null) return base
    val segments = mutableListOf<String>()
    if (note.isNotEmpty() || idiomatic != null) {
        segments += buildString {
            append("语法")
            append(review.grammar.score)
            append("分")
            if (note.isNotEmpty()) {
                append("：")
                append(note)
            }
        }
    }
    if (idiomatic != null) {
        segments += "地道说法：$idiomatic"
    }
    if (pron != null) {
        val issues = pron.phonemes.take(2)
            .mapNotNull { issue ->
                val word = issue.word.trim()
                if (word.isEmpty()) return@mapNotNull null
                val ipa = issue.phonetic.trim()
                if (ipa.isEmpty()) word else "$word $ipa"
            }
        segments += if (issues.isEmpty()) {
            "发音${pron.score}分"
        } else {
            "发音${pron.score}分，易错音素：${issues.joinToString("、")}"
        }
    }
    return "$base（${segments.joinToString("；")}）"
}

/** 每日一次记忆刷新的准入：上次更新早于今天零点才触发，当天之内绝不重复改写。 */
fun shouldRefreshDailyMemory(lastUpdatedAt: Long, todayStart: Long): Boolean =
    lastUpdatedAt < todayStart

/**
 * 将上次更新之后累积的对话与语法评测压成单份材料；超预算保留最新那一段，无有效对话返回 null。
 * 附带本机词库离线画像 [lexiconSummary] 时置于材料开头，帮助每日记忆维持客观水平判断。
 */
fun dailyMemoryMaterial(
    turns: List<Turn>,
    budget: Int = DailyMemoryMaterialChars,
    lexiconSummary: String? = null,
): String? {
    val lines = turns.filter { it.text.isNotBlank() }.map(::memoryLine)
    if (lines.isEmpty()) return null
    val summary = lexiconSummary?.trim()?.takeIf { it.isNotEmpty() }
    val summaryCost = if (summary != null) summary.length + 1 else 0
    val dialogueBudget = if (summary != null && budget > summaryCost) budget - summaryCost else budget
    val kept = mutableListOf<String>()
    var remaining = dialogueBudget
    for (line in lines.reversed()) {
        val cost = line.length + if (kept.isEmpty()) 0 else 1
        if (cost > remaining) break
        kept.add(0, line)
        remaining -= cost
    }
    if (summary != null && budget > summaryCost && kept.isNotEmpty()) {
        kept.add(0, summary)
    }
    return kept.joinToString("\n").takeIf { it.isNotBlank() }
}

const val DailyMemoryMaterialChars = 8_000
