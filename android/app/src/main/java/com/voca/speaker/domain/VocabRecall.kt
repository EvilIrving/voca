package com.voca.speaker.domain

/**
 * 生词（语块）向对话回流的纯规则：挑选待回收语块、拼装运行时提示段、以及依据发言判定主动或提示调用。
 * 全部无副作用、不依赖安卓框架，由单测直接覆盖边界。
 */

const val MaxRecallChunks = 3

/** 已主动掌握的语块至少隔三天再进入自由对练的间隔回收。 */
const val MasteredCooldownMs = 3L * 24 * 60 * 60 * 1000L

/** 显式语块盲测的内部开场触发句，不写入用户气泡，仅用于让陪练抛出第一道盲测场景。 */
const val BlindTestOpeningPrompt =
    "Please begin the blind recall practice now with the first natural everyday scenario. Do not reveal any target chunk."

/**
 * 自由对练的静默回流挑选：从待复习池里按掌握度、复现次数与旧日期升序取最多 [limit] 条，
 * 已主动掌握且仍在冷却期内的语块暂不打扰。
 */
fun selectRecallChunks(
    cards: List<VocabCard>,
    todayStart: Long,
    limit: Int = MaxRecallChunks,
): List<VocabCard> {
    if (limit <= 0) return emptyList()
    val cooldownCutoff = todayStart - MasteredCooldownMs
    return cards.asSequence()
        .filter { it.lastSeenAt < todayStart && it.repeats > 0 }
        .filterNot { it.mastery == VocabMastery.Mastered && it.lastSeenAt >= cooldownCutoff }
        .sortedWith(compareBy({ it.mastery.code }, { it.repeats }, { it.lastSeenAt }, { it.word.lowercase() }))
        .take(limit)
        .toList()
}

/**
 * 生词库显式发起语块盲测时的挑选：优先取待复习池，不足时从其余词条中按掌握度与复现次数补齐，
 * 保证刚积累少量语块的用户也能立刻做盲测练习。
 */
fun selectBlindTestChunks(
    cards: List<VocabCard>,
    todayStart: Long,
    limit: Int = MaxRecallChunks,
): List<VocabCard> {
    if (limit <= 0 || cards.isEmpty()) return emptyList()
    val due = cards
        .filter { it.lastSeenAt < todayStart && it.repeats > 0 }
        .sortedWith(compareBy({ it.mastery.code }, { it.repeats }, { it.lastSeenAt }, { it.word.lowercase() }))
    if (due.size >= limit) return due.take(limit)
    val pickedKeys = due.mapTo(HashSet()) { it.word.lowercase() }
    val supplement = cards
        .filterNot { it.word.lowercase() in pickedKeys }
        .sortedWith(compareBy({ it.mastery.code }, { it.repeats }, { it.lastSeenAt }, { it.word.lowercase() }))
    return (due + supplement).take(limit)
}

/**
 * 为本次会话拼装运行时语块回收提示段（不改写用户保存的角色提示词或全局记忆）。
 * [blindTest] 为真走严格盲测协议；为假走自由对练里的无感跨场景自然引导。
 */
fun recallPromptBlock(chunks: List<VocabCard>, blindTest: Boolean): String {
    if (chunks.isEmpty()) return ""
    val list = chunks.joinToString("\n") { card ->
        val gloss = card.meaning.trim()
        val reg = card.register.trim().takeIf { it.isNotEmpty() }?.let { "（$it）" }.orEmpty()
        if (gloss.isEmpty()) "- ${card.word}$reg" else "- ${card.word}$reg：$gloss"
    }
    return if (blindTest) {
        "本场为语块盲测复习，围绕下面这些待回收语块用纯口语英语逐个出题：\n$list\n" +
            "规则：不要提前念出、展示或暗示目标语块，按打乱顺序每次只抛出一个真实生活场景让对方作答；" +
            "等对方说完后再反馈；若对方卡住或没用出目标语块，依次按「补充情境线索 → 给出语块开头首词 → 给出完整表达并邀对方用自己的话重说」三阶递进提示；" +
            "未主动用出的语块不要当场重考原题，间隔三至五轮后换一个新场景再次测试；全程纯口语无 Markdown。"
    } else {
        "以下最多三条是对方近期待回收的语块，作为你的内部教学目标，不要直接念清单也不要强行塞进同一轮：\n$list\n" +
            "在对话中自然制造适合这些语块的真实生活情境，让对方有机会自己主动说出来；若对方表达接近但没用到，可自然重述示范一次；话题不契合时顺其自然，绝不生硬打断对话。"
    }
}

/**
 * 检测用户本轮发言是否用出了目标语块，并结合本场此前的助手回复区分主动调用与提示后调用：
 * 若本场此前助手尚未说出该语块即记为 [VocabMastery.Mastered]，否则记为 [VocabMastery.Prompted]。
 */
fun detectRecalledChunks(
    userText: String,
    targetChunks: List<VocabCard>,
    priorAssistantTurns: List<String>,
): Map<String, VocabMastery> {
    if (userText.isBlank() || targetChunks.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, VocabMastery>()
    for (chunk in targetChunks) {
        if (!containsChunk(userText, chunk.word)) continue
        val hintedByAssistant = priorAssistantTurns.any { containsChunk(it, chunk.word) }
        result[chunk.word] = if (hintedByAssistant) VocabMastery.Prompted else VocabMastery.Mastered
    }
    return result
}

/**
 * 词边界短语匹配：忽略大小写与标点，兼容英文常见规则屈折变化（复数、过去式、进行时），
 * 同时避免子串误伤（如 word 不匹配 world）。
 */
fun containsChunk(text: String, chunk: String): Boolean {
    val needle = tokenizeEnglish(chunk.replace("...", " "))
    if (needle.isEmpty()) return false
    val haystack = tokenizeEnglish(text)
    if (haystack.size < needle.size) return false
    val lastStart = haystack.size - needle.size
    for (start in 0..lastStart) {
        var matched = true
        for (offset in needle.indices) {
            if (!matchesToken(haystack[start + offset], needle[offset])) {
                matched = false
                break
            }
        }
        if (matched) return true
    }
    return false
}

private val WordTokenRegex = Regex("[a-z0-9]+(?:'[a-z0-9]+)*")

private fun tokenizeEnglish(raw: String): List<String> =
    WordTokenRegex.findAll(raw.lowercase()).map { it.value }.toList()

private fun matchesToken(spoken: String, target: String): Boolean {
    if (spoken == target) return true
    if (target.length < 4) return false
    if (spoken == "${target}s" || spoken == "${target}es" || spoken == "${target}ed" || spoken == "${target}d" || spoken == "${target}ing") {
        return true
    }
    // 去尾 e 变形：make/making、use/used、take/taking（已由常规规则或以下分支覆盖）
    if (target.endsWith("e")) {
        val stem = target.dropLast(1)
        if (spoken == "${stem}ing" || spoken == "${stem}ed") return true
    }
    // 辅音 + y 变形：try/tries/tried、study/studies/studied
    if (target.endsWith("y") && target.length >= 4) {
        val stem = target.dropLast(1)
        if (spoken == "${stem}ies" || spoken == "${stem}ied") return true
    }
    // 重读闭音节双写尾辅音：wrap/wrapped/wrapping、grab/grabbed/grabbing
    val last = target.last()
    if (last in 'a'..'z' && last !in "aeiouwxy") {
        val doubled = "$target$last"
        if (spoken == "${doubled}ed" || spoken == "${doubled}ing") return true
    }
    return false
}
