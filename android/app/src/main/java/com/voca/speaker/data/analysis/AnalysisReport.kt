package com.voca.speaker.data.analysis

import com.voca.speaker.data.net.arrayField
import com.voca.speaker.data.net.boolField
import com.voca.speaker.data.net.nonBlankStringField
import com.voca.speaker.data.net.objField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.primitiveField
import com.voca.speaker.domain.GrammarFix
import com.voca.speaker.domain.Register
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.domain.withoutAnnotation
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 分析返回体的解析层：不联网、不打日志，输入是一段模型返回的 JSON 文本。
 * 提示词里的 schema 与这里的字段名是同一份约定，改一处必须改另一处。
 */

/** 从一家供应商的响应体里抠出正文。OpenAI 兼容层给 choices，Gemini 原生层给 candidates。 */
internal fun replyText(raw: String): String? {
    val root = parseJsonObject(raw) ?: return null
    val choice = root.arrayField("choices")?.firstOrNull() as? JsonObject
    val message = choice?.objField("message")
    message?.content()?.let { return it }
    choice?.nonBlankStringField("text")?.let { return it }
    val candidate = root.arrayField("candidates")?.firstOrNull() as? JsonObject
    val part = candidate?.objField("content")?.arrayField("parts")
        ?.firstOrNull { (it as? JsonObject)?.boolField("thought") != true } as? JsonObject
    return part?.nonBlankStringField("text")
}

/** content 可能是纯字符串，也可能是分段数组，两种都读。 */
private fun JsonObject.content(): String? = when (val value = this["content"]) {
    is JsonPrimitive -> value.contentOrNull
    is JsonArray -> value.mapNotNull { (it as? JsonObject)?.nonBlankStringField("text") }
        .joinToString("")
        .takeIf { it.isNotBlank() }
    else -> null
}

/**
 * 解析分析报告。score 缺失就整份作废，其余字段读到多少算多少。
 */
fun parseAnalysisReport(raw: String, original: String, turnId: String): TurnAnalysis? {
    val report = objectOf(raw) ?: return null
    val score = report.score() ?: return null
    val rewrites = listOfNotNull(
        rewriteOf(
            Register.Idiomatic,
            report.objField("idiomatic")?.nonBlankStringField("text"),
            report.objField("idiomatic")?.nonBlankStringField("gloss"),
        ),
        rewriteOf(
            Register.Advanced,
            report.objField("advanced")?.nonBlankStringField("text"),
            report.objField("advanced")?.nonBlankStringField("gloss"),
        ),
    )
    val issues = grammarFixes(report.arrayField("fixes"))
    return TurnAnalysis(
        review = reviewOf(original, score, report.nonBlankStringField("note").orEmpty(), rewrites, issues),
        vocab = vocabCards(report.arrayField("vocab"), turnId),
    )
}

internal fun grammarFixes(items: JsonArray?): List<GrammarFix> {
    if (items == null) return emptyList()
    return items.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val original = item.nonBlankStringField("original") ?: return@mapNotNull null
        val fixed = item.nonBlankStringField("fixed") ?: return@mapNotNull null
        GrammarFix(
            original = original,
            fixed = fixed,
            reason = item.nonBlankStringField("reason").orEmpty(),
        )
    }
}

/** 只取第一个 { 到最后一个 }，模型偶尔在 JSON 前后带一句客套话或代码块围栏。 */
private fun objectOf(raw: String): JsonObject? {
    val start = raw.indexOf('{')
    val end = raw.lastIndexOf('}')
    if (start < 0 || end <= start) return null
    return parseJsonObject(raw.substring(start, end + 1))
}

/**
 * 记忆正文的取法。模型偶尔把整段记忆包成 {"memory": "…"} 这种对象，字段名不固定，
 * 按 memory、text、content 三个常见的认一次，认不出就把原文当正文。
 */
internal fun parseMemory(raw: String): String? {
    val text = raw.trim()
    if (text.startsWith("{")) {
        val report = objectOf(text)
        val unwrapped = listOf("memory", "text", "content").firstNotNullOfOrNull { report?.nonBlankStringField(it) }
        if (unwrapped != null) return unwrapped
    }
    return text.takeIf { it.isNotEmpty() }
}

internal fun vocabCards(items: JsonArray?, turnId: String): List<VocabCard> {
    if (items == null) return emptyList()
    return items.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val word = item.nonBlankStringField("word") ?: return@mapNotNull null
        val example = item.nonBlankStringField("example").orEmpty()
        VocabCard(
            id = "$turnId-$word",
            word = word,
            phonetic = item.nonBlankStringField("phonetic").orEmpty(),
            meaning = item.nonBlankStringField("meaning").orEmpty().withoutAnnotation(),
            example = example,
            highlight = highlightOf(item.nonBlankStringField("highlight"), word, example),
            repeats = 1,
            register = normalizeRegister(item.nonBlankStringField("register")),
        )
    }.distinctBy { it.word.lowercase() }
}

private fun normalizeRegister(raw: String?): String = when (raw?.trim()) {
    "口语", "中性", "正式" -> raw.trim()
    else -> ""
}

/**
 * 例句里的陶土高亮按子串匹配，高亮片段不在例句里就标不出来，
 * 这一层把它退回词形，保证字面上一定对得上。
 */
internal fun highlightOf(highlight: String?, word: String, example: String): String {
    val shown = listOfNotNull(highlight, word)
        .filter { it.isNotBlank() }
        .firstOrNull { example.contains(it, ignoreCase = true) }
    return shown ?: highlight?.takeIf { it.isNotBlank() } ?: word
}

private fun JsonObject.score(): Int? {
    primitiveField("score")?.scoreValue()?.let { return it }
    return objField("grammar")?.primitiveField("score")?.scoreValue()
}

private fun JsonPrimitive.scoreValue(): Int? =
    intOrNull ?: contentOrNull?.toDoubleOrNull()?.toInt()
