package com.voca.speaker.domain

import kotlin.random.Random
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 打包在 assets 里的本机核心词库文件名（合并牛津 3000、朗文 3000 与 AWL 570 词族）。 */
const val CoreLexiconAssetName = "lexicon.json"

/** 产出客观水平画像所需的最低主动开口样本量，防止刚说一两句寒暄就草率定级。 */
const val MinProfileTokens = 30
const val MinProfileActiveWords = 15

enum class CefrLevel(val code: Int, val label: String) {
    A1(1, "A1"),
    A2(2, "A2"),
    B1(3, "B1"),
    B2(4, "B2"),
    ;

    val next: CefrLevel
        get() = when (this) {
            A1 -> A2
            A2 -> B1
            B1 -> B2
            B2 -> B2
        }

    companion object {
        fun parse(raw: String?): CefrLevel? = when (raw?.trim()?.uppercase()) {
            "A1" -> A1
            "A2" -> A2
            "B1" -> B1
            "B2" -> B2
            else -> null
        }
    }
}

/** 单条核心词索引：保留最低 CEFR 级别、朗文口语/书面频段与 AWL 词族分组。 */
data class LexiconEntry(
    val word: String,
    val cefr: CefrLevel? = null,
    val spoken: Int = 0,
    val written: Int = 0,
    val awl: Int = 0,
    val forms: List<String> = emptyList(),
) {
    val isSpoken: Boolean get() = spoken in 1..3
    val isWrittenOnly: Boolean get() = spoken == 0 && written in 1..3
    val isAcademic: Boolean get() = awl in 1..10
    val isMultiWord: Boolean get() = ' ' in word

    fun tagSummary(): String {
        val tags = mutableListOf<String>()
        if (cefr != null) tags += cefr.label
        if (isSpoken) tags += "S$spoken"
        if (isAcademic) tags += "AWL-$awl"
        return tags.joinToString("/")
    }
}

/** 基于用户历史真实口语发言离线统计出的主动词汇画像。 */
data class LexiconProfile(
    val totalSpokenTokens: Int = 0,
    val activeWords: Set<String> = emptySet(),
    val activeAwlFamilies: Set<String> = emptySet(),
    val cefrCounts: Map<CefrLevel, Int> = emptyMap(),
    val spokenBandCounts: Map<Int, Int> = emptyMap(),
    val currentLevel: CefrLevel = CefrLevel.A1,
    val nextTargetLevel: CefrLevel = CefrLevel.A2,
    val nextSpokenBand: Int = 1,
    val enoughData: Boolean = false,
) {
    val awlCount: Int get() = activeAwlFamilies.size

    companion object {
        val Empty = LexiconProfile()
    }
}

@Serializable
private data class RawLexiconDoc(
    val entries: List<RawLexiconEntry> = emptyList(),
)

@Serializable
private data class RawLexiconEntry(
    val w: String,
    val c: String? = null,
    val s: Int = 0,
    val r: Int = 0,
    val a: Int = 0,
    val f: List<String> = emptyList(),
)

/**
 * 端侧离线核心词库引擎：零 token 消耗完成三件事——
 * 1) 统计用户真实口语主动词汇画像并提炼单句摘要进全局记忆；
 * 2) 在不突破单场 3 目标预算的前提下挑选 1 到 3 个未激活高频口语/学术词供模型编织成语块；
 * 3) 对异步评测抽出的生词按口语高频度与学术相关性做稳定排序。
 */
class CoreLexicon(val entries: List<LexiconEntry>) {

    private val byWord: Map<String, LexiconEntry>
    private val awlFamilyByForm: Map<String, String>
    private val multiWordEntries: List<Pair<List<String>, LexiconEntry>>

    init {
        val singleMap = LinkedHashMap<String, LexiconEntry>(entries.size)
        val awlMap = HashMap<String, String>(3200)
        val multi = mutableListOf<Pair<List<String>, LexiconEntry>>()
        for (entry in entries) {
            val key = entry.word.lowercase()
            if (entry.isMultiWord) {
                val parts = tokenizeLexiconText(key)
                if (parts.size >= 2) multi += parts to entry
            } else {
                singleMap[key] = entry
            }
            if (entry.isAcademic) {
                awlMap[key] = key
                for (form in entry.forms) {
                    val norm = form.lowercase()
                    if (norm.isNotEmpty() && norm !in awlMap) {
                        awlMap[norm] = key
                    }
                }
            }
        }
        byWord = singleMap
        awlFamilyByForm = awlMap
        multiWordEntries = multi
    }

    val isEmpty: Boolean get() = entries.isEmpty()

    fun lookup(rawWord: String): LexiconEntry? = resolveSingleWord(rawWord.lowercase().trim())

    fun awlFamilyOf(rawWord: String): String? {
        val norm = rawWord.lowercase().trim()
        if (norm.isEmpty()) return null
        awlFamilyByForm[norm]?.let { return it }
        ukSpellingCandidates(norm).firstNotNullOfOrNull { awlFamilyByForm[it] }?.let { return it }
        val resolved = resolveSingleWord(norm) ?: return null
        return if (resolved.isAcademic) resolved.word else awlFamilyByForm[resolved.word]
    }

    /** 扫描用户历史发言，离线计算主动口语词汇画像。 */
    fun diagnose(userTexts: Iterable<String>): LexiconProfile {
        if (isEmpty) return LexiconProfile.Empty
        var totalTokens = 0
        val activeWords = LinkedHashSet<String>()
        val activeAwl = LinkedHashSet<String>()
        for (text in userTexts) {
            totalTokens += collectFromText(text, activeWords, activeAwl)
        }
        return buildProfile(totalTokens, activeWords, activeAwl)
    }

    /** 在已有画像上增量并入新一轮用户发言，避免每轮重扫整库。 */
    fun extend(current: LexiconProfile, userText: String): LexiconProfile {
        if (isEmpty || userText.isBlank()) return current
        val activeWords = LinkedHashSet(current.activeWords)
        val activeAwl = LinkedHashSet(current.activeAwlFamilies)
        val addedTokens = collectFromText(userText, activeWords, activeAwl)
        if (addedTokens == 0) return current
        return buildProfile(current.totalSpokenTokens + addedTokens, activeWords, activeAwl)
    }

    /**
     * 挑选最多 [limit] 个尚未被用户主动说出的 i+1 高频词：
     * 日常场景严格限定朗文口语频段（排除纯书面词与虚词）；命中雅思/托福/学术意图或达到 B2 时，
     * 预留 1 个名额给未激活的 AWL 学术词族（优先同时落在朗文口语频段的可开口学术词）。
     */
    fun selectExpansionWords(
        profile: LexiconProfile,
        savedVocab: List<VocabCard>,
        recentAssistantTurns: List<String>,
        academicIntent: Boolean,
        limit: Int = MaxRecallChunks,
        seed: Long = 0L,
    ): List<LexiconEntry> {
        if (isEmpty || limit <= 0) return emptyList()

        val excludedWords = HashSet<String>(profile.activeWords.size + savedVocab.size * 2 + 64)
        excludedWords.addAll(profile.activeWords)
        val excludedAwl = HashSet<String>(profile.activeAwlFamilies)

        for (card in savedVocab) {
            collectFromText(card.word, excludedWords, excludedAwl)
        }
        for (turn in recentAssistantTurns) {
            collectFromText(turn, excludedWords, excludedAwl)
        }

        val eligibleBase = entries.filter { entry ->
            !entry.isMultiWord &&
                entry.word.length >= 4 &&
                entry.word !in FunctionStopwords &&
                entry.word !in excludedWords &&
                (!entry.isAcademic || entry.word !in excludedAwl)
        }
        if (eligibleBase.isEmpty()) return emptyList()

        val picked = mutableListOf<LexiconEntry>()
        val pickedWords = HashSet<String>()
        val rng = Random(seed)

        // 学术或考试场景（或已达 B2）优先保留 1 枚高价值 AWL 词族，优先可自然开口的口语交集词。
        val wantAcademic = academicIntent || (profile.enoughData && profile.currentLevel == CefrLevel.B2)
        if (wantAcademic && picked.size < limit) {
            val awlPool = eligibleBase.filter { it.isAcademic }
            val awlTier = awlPool.filter { it.isSpoken && it.awl <= 5 }.ifEmpty {
                awlPool.filter { it.isSpoken }.ifEmpty {
                    awlPool.filter { it.awl <= 5 }.ifEmpty { awlPool }
                }
            }
            pickDeterministic(awlTier, count = 1, rng = rng, pickedWords = pickedWords).forEach {
                picked += it
                pickedWords += it.word
            }
        }

        val remaining = limit - picked.size
        if (remaining > 0) {
            val spokenPool = eligibleBase.filter { it.isSpoken && it.word !in pickedWords }
            val targetCefr = if (profile.enoughData) profile.nextTargetLevel else CefrLevel.A2
            val targetBand = if (profile.enoughData) profile.nextSpokenBand else 1

            val tiers = listOf(
                spokenPool.filter { it.cefr == targetCefr && it.spoken == targetBand },
                spokenPool.filter { it.cefr == targetCefr },
                spokenPool.filter { it.spoken == targetBand },
                spokenPool.filter { it.cefr == profile.currentLevel && it.spoken <= targetBand + 1 },
                spokenPool,
            )
            for (tier in tiers) {
                val need = limit - picked.size
                if (need <= 0) break
                val fresh = tier.filter { it.word !in pickedWords }
                pickDeterministic(fresh, count = need, rng = rng, pickedWords = pickedWords).forEach {
                    picked += it
                    pickedWords += it.word
                }
            }
        }

        return picked
    }

    /**
     * 对异步语法分析提取出的生词卡做稳定排序：
     * 高频口语语块（含多词搭配）与口语高频词排在前面，学术意图下提升 AWL 权重，纯书面词排在后面，
     * 不丢弃模型给出的有效表达。
     */
    fun rankAnalysisVocab(cards: List<VocabCard>, academicIntent: Boolean = false): List<VocabCard> {
        if (isEmpty || cards.size <= 1) return cards
        return cards.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<VocabCard>> { scoreVocabCard(it.value, academicIntent) }
                    .thenBy { it.index },
            )
            .map { it.value }
    }

    private fun scoreVocabCard(card: VocabCard, academicIntent: Boolean): Int {
        val tokens = expandContractedTokens(tokenizeLexiconText(card.word))
        if (tokens.isEmpty()) return 0
        val contentTokens = tokens.filter { it.length >= 3 && it !in FunctionStopwords }.ifEmpty { tokens }
        val isChunk = tokens.size >= 2

        var bestSpokenBonus = 0
        var hasCefr = false
        var bestAwlBonus = 0
        var allWrittenOnly = true

        for (token in contentTokens) {
            val entry = resolveSingleWord(token)
            val awlFamily = awlFamilyOf(token)
            if (entry != null) {
                if (entry.isSpoken) {
                    allWrittenOnly = false
                    val spokenScore = when (entry.spoken) {
                        1 -> 30
                        2 -> 25
                        3 -> 18
                        else -> 0
                    }
                    if (spokenScore > bestSpokenBonus) bestSpokenBonus = spokenScore
                } else if (!entry.isWrittenOnly) {
                    allWrittenOnly = false
                }
                if (entry.cefr != null) hasCefr = true
                if (entry.isAcademic) {
                    val awlScore = (if (academicIntent) 35 else 14) + (11 - entry.awl)
                    if (awlScore > bestAwlBonus) bestAwlBonus = awlScore
                }
            } else {
                allWrittenOnly = false
            }
            if (awlFamily != null && bestAwlBonus == 0) {
                val awlEntry = byWord[awlFamily]
                val sublist = awlEntry?.awl ?: 5
                val awlScore = (if (academicIntent) 35 else 14) + (11 - sublist)
                if (awlScore > bestAwlBonus) bestAwlBonus = awlScore
            }
        }

        var score = bestSpokenBonus + bestAwlBonus + if (hasCefr) 10 else 0
        if (isChunk) score += 20
        if (!isChunk && allWrittenOnly && !(academicIntent && bestAwlBonus > 0)) {
            score -= 25
        }
        return score
    }

    private fun collectFromText(
        text: String,
        activeWords: MutableSet<String>,
        activeAwl: MutableSet<String>,
    ): Int {
        val rawTokens = tokenizeLexiconText(text)
        if (rawTokens.isEmpty()) return 0
        val tokens = expandContractedTokens(rawTokens)
        for (token in tokens) {
            val entry = resolveSingleWord(token)
            if (entry != null) {
                activeWords += entry.word
                if (entry.isAcademic) activeAwl += entry.word
            }
            awlFamilyOf(token)?.let { activeAwl += it }
        }
        // 匹配词表里的少量多词固定条目（如 according to、used to、of course）。
        if (rawTokens.size >= 2 && multiWordEntries.isNotEmpty()) {
            for ((parts, entry) in multiWordEntries) {
                if (containsSequence(rawTokens, parts)) {
                    activeWords += entry.word
                    if (entry.isAcademic) activeAwl += entry.word
                }
            }
        }
        return tokens.size
    }

    private fun buildProfile(
        totalTokens: Int,
        activeWords: Set<String>,
        activeAwl: Set<String>,
    ): LexiconProfile {
        val cefrCounts = mutableMapOf(
            CefrLevel.A1 to 0,
            CefrLevel.A2 to 0,
            CefrLevel.B1 to 0,
            CefrLevel.B2 to 0,
        )
        val spokenCounts = mutableMapOf(1 to 0, 2 to 0, 3 to 0)

        for (word in activeWords) {
            val entry = byWord[word] ?: multiWordEntries.firstOrNull { it.second.word == word }?.second ?: continue
            entry.cefr?.let { level -> cefrCounts[level] = (cefrCounts[level] ?: 0) + 1 }
            if (entry.isSpoken) {
                spokenCounts[entry.spoken] = (spokenCounts[entry.spoken] ?: 0) + 1
            }
        }

        val enoughData = totalTokens >= MinProfileTokens && activeWords.size >= MinProfileActiveWords
        val currentLevel = if (enoughData) estimateCefrLevel(cefrCounts) else CefrLevel.A1
        val nextLevel = currentLevel.next
        val s1Count = spokenCounts[1] ?: 0
        val nextSpokenBand = when (currentLevel) {
            CefrLevel.A1 -> if (s1Count < 80) 1 else 2
            CefrLevel.A2 -> 2
            CefrLevel.B1 -> if ((spokenCounts[2] ?: 0) < 60) 2 else 3
            CefrLevel.B2 -> 3
        }

        return LexiconProfile(
            totalSpokenTokens = totalTokens,
            activeWords = activeWords,
            activeAwlFamilies = activeAwl,
            cefrCounts = cefrCounts,
            spokenBandCounts = spokenCounts,
            currentLevel = currentLevel,
            nextTargetLevel = nextLevel,
            nextSpokenBand = nextSpokenBand,
            enoughData = enoughData,
        )
    }

    private fun estimateCefrLevel(counts: Map<CefrLevel, Int>): CefrLevel {
        val a1 = counts[CefrLevel.A1] ?: 0
        val a2 = counts[CefrLevel.A2] ?: 0
        val b1 = counts[CefrLevel.B1] ?: 0
        val b2 = counts[CefrLevel.B2] ?: 0
        val total = a1 + a2 + b1 + b2
        if (total == 0) return CefrLevel.A1

        val b1Plus = b1 + b2
        val a2Plus = a2 + b1Plus
        val b2Share = b2.toDouble() / total
        val b1PlusShare = b1Plus.toDouble() / total
        val a2PlusShare = a2Plus.toDouble() / total

        // 自然口语服从齐普夫分布，A1 核心词与功能词天然占绝对多数，阈值需同时兼容覆盖数与占比。
        return when {
            (b2 >= 16 && b2Share >= 0.08) || (b2 >= 28 && b1PlusShare >= 0.18) -> CefrLevel.B2
            (b1Plus >= 18 && b1PlusShare >= 0.12) || (b1Plus >= 35 && b1PlusShare >= 0.09) -> CefrLevel.B1
            (a2Plus >= 12 && a2PlusShare >= 0.16) || a2Plus >= 30 -> CefrLevel.A2
            else -> CefrLevel.A1
        }
    }

    private fun resolveSingleWord(token: String): LexiconEntry? {
        if (token.isEmpty()) return null
        byWord[token]?.let { return it }
        IrregularLemmas[token]?.let { lemma -> byWord[lemma]?.let { return it } }

        // 美式拼写转英式词头回退（牛津/朗文/AWL 原表大量使用英式拼写，如 analyse / organise / colour）。
        for (uk in ukSpellingCandidates(token)) {
            byWord[uk]?.let { return it }
        }

        for (stem in regularStemCandidates(token)) {
            byWord[stem]?.let { return it }
            for (uk in ukSpellingCandidates(stem)) {
                byWord[uk]?.let { return it }
            }
        }
        return null
    }

    companion object {
        val Empty = CoreLexicon(emptyList())

        private val json = Json { ignoreUnknownKeys = true }

        fun parse(rawJson: String): CoreLexicon {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return Empty
            val doc = runCatching { json.decodeFromString<RawLexiconDoc>(trimmed) }.getOrNull() ?: return Empty
            val parsed = doc.entries.mapNotNull { raw ->
                val word = raw.w.trim().lowercase()
                if (word.isEmpty()) return@mapNotNull null
                LexiconEntry(
                    word = word,
                    cefr = CefrLevel.parse(raw.c),
                    spoken = raw.s.coerceIn(0, 3),
                    written = raw.r.coerceIn(0, 3),
                    awl = raw.a.coerceIn(0, 10),
                    forms = raw.f.map { it.trim().lowercase() }.filter { it.isNotEmpty() },
                )
            }
            return CoreLexicon(parsed)
        }
    }
}

/** 识别角色提示词或全局记忆里的考试/学术意图，触发 AWL 学术词族激活与加权。 */
fun hasAcademicIntent(rolePrompt: String, memory: String): Boolean {
    val combined = "${rolePrompt.lowercase()}\n${memory.lowercase()}"
    return AcademicKeywords.any { keyword -> combined.contains(keyword) }
}

/** 产出供每日全局记忆消费的一行客观词汇画像；样本不足返回 null。 */
fun lexiconProfileSummary(profile: LexiconProfile): String? {
    if (!profile.enoughData) return null
    val a1 = profile.cefrCounts[CefrLevel.A1] ?: 0
    val a2 = profile.cefrCounts[CefrLevel.A2] ?: 0
    val b1 = profile.cefrCounts[CefrLevel.B1] ?: 0
    val b2 = profile.cefrCounts[CefrLevel.B2] ?: 0
    val s1 = profile.spokenBandCounts[1] ?: 0
    val s2 = profile.spokenBandCounts[2] ?: 0
    val s3 = profile.spokenBandCounts[3] ?: 0
    return "本机词库统计：累计主动说出 ${profile.activeWords.size} 个核心词" +
        "（A1 $a1、A2 $a2、B1 $b1、B2 $b2；朗文口语 S1 $s1、S2 $s2、S3 $s3；AWL 学术词族 ${profile.awlCount} 个），" +
        "当前主动表达处于 ${profile.currentLevel.label}，下一阶段优先激活 ${profile.nextTargetLevel.label} 与 S${profile.nextSpokenBand} 高频口语词。"
}

/**
 * 为自由对练拼装轻量 i+1 扩词提示段（最多 1 至 3 个未激活高频词，约百字以内）。
 * 严禁把孤立词念成词单考试，要求模型只在话题契合时将其自然编织成日常语块。
 */
fun expansionPromptBlock(
    words: List<LexiconEntry>,
    profile: LexiconProfile,
    academicIntent: Boolean = false,
): String {
    if (words.isEmpty()) return ""
    val items = words.joinToString("、") { entry ->
        val tag = entry.tagSummary()
        if (tag.isEmpty()) entry.word else "${entry.word}（$tag）"
    }
    val levelHint = if (profile.enoughData) {
        "对方当前主动口语处于 ${profile.currentLevel.label}"
    } else {
        "本场为初期探索阶段"
    }
    val styleHint = if (academicIntent) "兼顾自然口语与学术表达" else "优先日常现代口语"
    return "$levelHint，以下最多三条是尚未被对方主动说出的候选高频词（$styleHint）：$items。\n" +
        "规则：不要孤立报单词、不要当堂考释义，只在话题自然契合时每轮最多挑选其中一条编织成地道语块或常见搭配融入你的口语回复，话题不贴合就直接跳过。"
}

private fun pickDeterministic(
    pool: List<LexiconEntry>,
    count: Int,
    rng: Random,
    pickedWords: Set<String>,
): List<LexiconEntry> {
    if (count <= 0 || pool.isEmpty()) return emptyList()
    val candidates = pool.filter { it.word !in pickedWords }
    if (candidates.size <= count) return candidates
    // 固定按字典序作为基线后再做种子洗牌，确保同一种子跨运行结果完全稳定。
    val mutable = candidates.sortedBy { it.word }.toMutableList()
    for (i in 0 until count) {
        val j = i + rng.nextInt(mutable.size - i)
        val tmp = mutable[i]
        mutable[i] = mutable[j]
        mutable[j] = tmp
    }
    return mutable.take(count)
}

private val LexiconTokenRegex = Regex("[a-z]+(?:[-'][a-z]+)*")

internal fun tokenizeLexiconText(raw: String): List<String> =
    LexiconTokenRegex.findAll(raw.lowercase()).map { it.value }.toList()

private fun expandContractedTokens(tokens: List<String>): List<String> {
    val out = ArrayList<String>(tokens.size + 4)
    for (token in tokens) {
        if ('\'' !in token) {
            out += token
            continue
        }
        when {
            token == "o'clock" -> out += token
            token == "can't" -> {
                out += "can"
                out += "not"
            }
            token == "won't" -> {
                out += "will"
                out += "not"
            }
            token == "shan't" -> {
                out += "shall"
                out += "not"
            }
            token.endsWith("n't") && token.length > 3 -> {
                out += token.removeSuffix("n't")
                out += "not"
            }
            token.endsWith("'m") && token.length > 2 -> {
                out += token.removeSuffix("'m")
                out += "be"
            }
            token.endsWith("'re") && token.length > 3 -> {
                out += token.removeSuffix("'re")
                out += "be"
            }
            token.endsWith("'ve") && token.length > 3 -> {
                out += token.removeSuffix("'ve")
                out += "have"
            }
            token.endsWith("'ll") && token.length > 3 -> {
                out += token.removeSuffix("'ll")
                out += "will"
            }
            token.endsWith("'d") && token.length > 2 -> {
                out += token.removeSuffix("'d")
                out += "would"
            }
            token.endsWith("'s") && token.length > 2 -> {
                out += token.removeSuffix("'s")
            }
            else -> out += token
        }
    }
    return out
}

private fun containsSequence(haystack: List<String>, needle: List<String>): Boolean {
    if (needle.isEmpty() || haystack.size < needle.size) return false
    val lastStart = haystack.size - needle.size
    for (start in 0..lastStart) {
        var matched = true
        for (i in needle.indices) {
            if (haystack[start + i] != needle[i]) {
                matched = false
                break
            }
        }
        if (matched) return true
    }
    return false
}

private fun ukSpellingCandidates(token: String): List<String> {
    val out = mutableListOf<String>()
    if (token.endsWith("ize") && token.length > 4) out += token.dropLast(3) + "ise"
    if (token.endsWith("ized") && token.length > 5) out += token.dropLast(4) + "ised"
    if (token.endsWith("izing") && token.length > 6) out += token.dropLast(5) + "ising"
    if (token.endsWith("izes") && token.length > 5) out += token.dropLast(4) + "ises"
    if (token.endsWith("ization") && token.length > 8) out += token.dropLast(7) + "isation"
    if (token.endsWith("yze") && token.length > 4) out += token.dropLast(3) + "yse"
    if (token.endsWith("yzed") && token.length > 5) out += token.dropLast(4) + "ysed"
    if (token.endsWith("yzing") && token.length > 6) out += token.dropLast(5) + "ysing"
    if (token.endsWith("or") && token.length > 4) out += token.dropLast(2) + "our"
    if (token.endsWith("ors") && token.length > 5) out += token.dropLast(3) + "ours"
    if (token.endsWith("er") && token.length > 4 && token in UsReWords) out += token.dropLast(2) + "re"
    return out
}

private fun regularStemCandidates(token: String): List<String> {
    if (token.length < 4) return emptyList()
    val out = mutableListOf<String>()
    if (token.endsWith("ies") && token.length > 4) out += token.dropLast(3) + "y"
    if (token.endsWith("ied") && token.length > 4) out += token.dropLast(3) + "y"
    if (token.endsWith("ing") && token.length > 5) {
        val base = token.dropLast(3)
        out += base
        out += "${base}e"
        if (base.length >= 3 && base.last() == base[base.length - 2]) {
            out += base.dropLast(1)
        }
    }
    if (token.endsWith("ed") && token.length > 4) {
        val base = token.dropLast(2)
        out += base
        out += "${base}e"
        if (base.length >= 3 && base.last() == base[base.length - 2]) {
            out += base.dropLast(1)
        }
    }
    if (token.endsWith("es") && token.length > 4) {
        out += token.dropLast(2)
        out += token.dropLast(1)
    } else if (token.endsWith("s") && token.length > 3 && !token.endsWith("ss")) {
        out += token.dropLast(1)
    }
    if (token.endsWith("ier") && token.length > 4) out += token.dropLast(3) + "y"
    if (token.endsWith("iest") && token.length > 5) out += token.dropLast(4) + "y"
    if (token.endsWith("er") && token.length > 4) {
        val base = token.dropLast(2)
        out += base
        out += "${base}e"
    }
    if (token.endsWith("est") && token.length > 5) {
        val base = token.dropLast(3)
        out += base
        out += "${base}e"
    }
    if (token.endsWith("ily") && token.length > 5) out += token.dropLast(3) + "y"
    if (token.endsWith("ly") && token.length > 4) out += token.dropLast(2)
    return out
}

private val AcademicKeywords = listOf(
    "ielts",
    "toefl",
    "gre",
    "gmat",
    "academic",
    "essay",
    "thesis",
    "research",
    "雅思",
    "托福",
    "学术",
    "论文",
    "考研",
    "留学",
)

private val UsReWords = setOf("center", "meter", "theater", "fiber", "liter")

/** 高频虚词、代词、情态词与连接词，不作为扩词目标，避免给练习者推「because / their」。 */
private val FunctionStopwords = setOf(
    "about", "above", "across", "after", "again", "against", "almost", "along", "already", "also",
    "although", "always", "among", "another", "anybody", "anymore", "anyone", "anything", "anyway",
    "anywhere", "around", "because", "been", "before", "behind", "being", "below", "beside", "between",
    "beyond", "both", "could", "does", "done", "down", "during", "each", "either", "else", "enough",
    "even", "ever", "every", "everybody", "everyone", "everything", "everywhere", "from", "have", "here",
    "hers", "herself", "himself", "however", "into", "itself", "just", "less", "like", "many", "maybe",
    "might", "mine", "more", "most", "much", "must", "myself", "neither", "never", "nobody", "none",
    "nothing", "nowhere", "often", "once", "only", "onto", "other", "others", "ours", "ourselves",
    "over", "perhaps", "please", "probably", "quite", "rather", "really", "same", "several", "shall",
    "should", "since", "some", "somebody", "someone", "something", "somewhere", "still", "such", "than",
    "that", "their", "theirs", "them", "themselves", "then", "there", "these", "they", "this", "those",
    "though", "through", "throughout", "thus", "together", "toward", "towards", "under", "unless",
    "until", "upon", "very", "well", "were", "what", "whatever", "when", "whenever", "where", "wherever",
    "whether", "which", "while", "whom", "whose", "will", "with", "within", "without", "would", "yeah",
    "your", "yours", "yourself", "yourselves",
    "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    "january", "february", "march", "april", "june", "july", "august", "september", "october", "november", "december",
    "zero", "four", "five", "seven", "eight", "nine", "eleven", "twelve", "thirteen", "fourteen",
    "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty", "fifty",
    "sixty", "seventy", "eighty", "ninety", "hundred", "thousand", "million", "billion",
    "first", "second", "third", "fourth", "fifth", "o'clock",
)

private val IrregularLemmas = mapOf(
    "am" to "be", "is" to "be", "are" to "be", "was" to "be", "were" to "be", "been" to "be",
    "ate" to "eat", "eaten" to "eat",
    "became" to "become",
    "began" to "begin", "begun" to "begin",
    "bit" to "bite", "bitten" to "bite",
    "blew" to "blow", "blown" to "blow",
    "broke" to "break", "broken" to "break",
    "brought" to "bring",
    "built" to "build",
    "burnt" to "burn",
    "bought" to "buy",
    "caught" to "catch",
    "chose" to "choose", "chosen" to "choose",
    "came" to "come",
    "dealt" to "deal",
    "did" to "do", "done" to "do", "does" to "do",
    "drew" to "draw", "drawn" to "draw",
    "dreamt" to "dream",
    "drank" to "drink", "drunk" to "drink",
    "drove" to "drive", "driven" to "drive",
    "fell" to "fall", "fallen" to "fall",
    "fed" to "feed",
    "felt" to "feel",
    "fought" to "fight",
    "found" to "find",
    "flew" to "fly", "flown" to "fly",
    "forgot" to "forget", "forgotten" to "forget",
    "froze" to "freeze", "frozen" to "freeze",
    "gave" to "give", "given" to "give",
    "went" to "go", "gone" to "go",
    "got" to "get", "gotten" to "get",
    "grew" to "grow", "grown" to "grow",
    "had" to "have", "has" to "have",
    "heard" to "hear",
    "held" to "hold",
    "hid" to "hide", "hidden" to "hide",
    "hung" to "hang",
    "kept" to "keep",
    "knew" to "know", "known" to "know",
    "laid" to "lay",
    "led" to "lead",
    "left" to "leave",
    "lent" to "lend",
    "lit" to "light",
    "lost" to "lose",
    "made" to "make",
    "meant" to "mean",
    "met" to "meet",
    "paid" to "pay",
    "proven" to "prove",
    "ran" to "run",
    "rang" to "ring", "rung" to "ring",
    "rode" to "ride", "ridden" to "ride",
    "rose" to "rise", "risen" to "rise",
    "said" to "say",
    "saw" to "see", "seen" to "see",
    "sold" to "sell",
    "sent" to "send",
    "shook" to "shake", "shaken" to "shake",
    "shot" to "shoot",
    "shown" to "show",
    "sang" to "sing", "sung" to "sing",
    "sank" to "sink", "sunk" to "sink",
    "sat" to "sit",
    "slept" to "sleep",
    "sought" to "seek",
    "spoke" to "speak", "spoken" to "speak",
    "spent" to "spend",
    "stood" to "stand",
    "stole" to "steal", "stolen" to "steal",
    "struck" to "strike",
    "swore" to "swear", "sworn" to "swear",
    "swam" to "swim", "swum" to "swim",
    "took" to "take", "taken" to "take",
    "taught" to "teach",
    "tore" to "tear", "torn" to "tear",
    "told" to "tell",
    "thought" to "think",
    "threw" to "throw", "thrown" to "throw",
    "understood" to "understand",
    "woke" to "wake", "woken" to "wake",
    "wore" to "wear", "worn" to "wear",
    "won" to "win",
    "wrote" to "write", "written" to "write",
    "children" to "child",
    "men" to "man",
    "women" to "woman",
    "people" to "person",
    "feet" to "foot",
    "teeth" to "tooth",
    "better" to "good", "best" to "good",
    "worse" to "bad", "worst" to "bad",
    "further" to "far", "furthest" to "far",
)
