package com.voca.speaker.domain

/**
 * 会话记忆的规矩。记忆跨会话保留：每一段开场从默认记忆起头，轮末由文本模型把新内容
 * 并进去，下一次建连接时整段进系统提示。这里只放纯粹的判定，读写编排在 ChatViewModel。
 * 记忆正文在设置页可见可改，改写规矩只由提示词与这几条判定定。
 */

/** 记忆正文字数上限。几百字装不下一个人讲过的事，几千字才够；再往上说明模型在抄对话原文。 */
const val MemoryMaxChars = 4000

/**
 * 系统提示的拼法：角色提示词在前，记忆在后。记忆是一段叙述而不是指令清单，
 * 记忆块前面那句把它交出去，模型才不会把记住的事当成需要复述给对方听的材料。
 */
fun systemPromptOf(rolePrompt: String, memory: String): String {
    val role = rolePrompt.trim()
    val remembered = memoryBlock(memory)
    return when {
        remembered.isEmpty() -> role
        role.isEmpty() -> remembered
        else -> "$role\n\n$remembered"
    }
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
 * 每日记忆的单行材料：用户轮次附带评测抽屉查出的语法点评与地道改写，
 * 让全局记忆在对话本身不输出书面纠错时依然能持续捕捉反复出错的语法弱项。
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
    if (note.isEmpty() && idiomatic == null) return base
    return buildString {
        append(base)
        append("（语法")
        append(review.grammar.score)
        append("分")
        if (note.isNotEmpty()) {
            append("：")
            append(note)
        }
        if (idiomatic != null) {
            append("；地道说法：")
            append(idiomatic)
        }
        append("）")
    }
}

/** 每日一次记忆刷新的准入：上次更新早于今天零点才触发，当天之内绝不重复改写。 */
fun shouldRefreshDailyMemory(lastUpdatedAt: Long, todayStart: Long): Boolean =
    lastUpdatedAt < todayStart

/** 将上次更新之后累积的对话与语法评测压成单份材料；超预算保留最新那一段，无有效对话返回 null。 */
fun dailyMemoryMaterial(turns: List<Turn>, budget: Int = DailyMemoryMaterialChars): String? {
    val lines = turns.filter { it.text.isNotBlank() }.map(::memoryLine)
    if (lines.isEmpty()) return null
    val kept = mutableListOf<String>()
    var remaining = budget
    for (line in lines.reversed()) {
        val cost = line.length + if (kept.isEmpty()) 0 else 1
        if (cost > remaining) break
        kept.add(0, line)
        remaining -= cost
    }
    return kept.joinToString("\n").takeIf { it.isNotBlank() }
}

const val DailyMemoryMaterialChars = 8_000
