package com.voca.speaker.data.analysis

import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.arrayField
import com.voca.speaker.data.net.intField
import com.voca.speaker.data.net.nonBlankStringField
import com.voca.speaker.data.net.objField
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * models.json 与各家 /models 清单的解析。三种外壳都认：data 数组、models 数组、按 id 作键的对象。
 * 字段名各厂不一致，按别名依次尝试；类型不对一律当没有，不抛异常。
 * Gemini 原生 /v1beta/models 在 name 上带 models/ 前缀并附带 supportedGenerationMethods，
 * 进来即摘前缀并按 generateContent 过滤，与目录按同一个 id 对齐。
 */
object ModelsJson {

    fun parse(raw: String): List<TextModel> {
        val root = runCatching { VocaNet.json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        return entries(root).mapNotNull { (id, entry) -> model(id, entry) }
    }

    private fun entries(root: JsonElement): List<Pair<String, JsonObject>> =
        when (root) {
            is JsonArray -> arrayEntries(root)
            is JsonObject -> when (val boxed = root["data"] ?: root["models"]) {
                is JsonArray -> arrayEntries(boxed)
                is JsonObject -> boxed.entries.mapNotNull { (id, value) ->
                    (value as? JsonObject)?.let { id to it }
                }
                null -> mapEntries(root)
                else -> emptyList()
            }
            else -> emptyList()
        }

    private fun arrayEntries(array: JsonArray): List<Pair<String, JsonObject>> =
        array.mapNotNull { element ->
            val entry = element as? JsonObject ?: return@mapNotNull null
            val id = entry.nonBlankStringField("id")
                ?: entry.nonBlankStringField("name")
                ?: return@mapNotNull null
            id to entry
        }

    /** 按 id 作键的对象只在每个值都是对象时才算模型清单，否则是别的东西。 */
    private fun mapEntries(root: JsonObject): List<Pair<String, JsonObject>> {
        if (root.isEmpty() || root.values.any { it !is JsonObject }) return emptyList()
        return root.entries.map { (id, value) -> id to (value as JsonObject) }
    }

    /** 一条模型条目 → 元数据。id 在调用方给的和条目自带的里取，tools 目录用键当 id。 */
    internal fun model(id: String, entry: JsonObject): TextModel? {
        val methods = entry.arrayField("supportedGenerationMethods")?.strings()
        if (methods != null && methods.none { it.equals("generateContent", ignoreCase = true) }) {
            return null
        }
        val modelId = normalize(
            id.ifBlank { entry.nonBlankStringField("id") ?: entry.nonBlankStringField("name").orEmpty() },
        )
        if (modelId.isBlank()) return null
        val limit = entry.objField("limit")
        val top = entry.objField("top_provider")
        return TextModel(
            id = modelId,
            context = entry.intField("context_window")
                ?: entry.intField("context_length")
                ?: entry.intField("context")
                ?: entry.intField("context_size")
                ?: entry.intField("input_token_limit")
                ?: entry.intField("inputTokenLimit")
                ?: entry.intField("max_context_length")
                ?: entry.intField("max_context_tokens")
                ?: entry.intField("max_input_tokens")
                ?: limit?.intField("context")
                ?: limit?.intField("input")
                ?: top?.intField("context_length")
                ?: 0,
            maxOutput = entry.intField("max_output_tokens")
                ?: entry.intField("max_tokens")
                ?: entry.intField("max_completion_tokens")
                ?: entry.intField("output_token_limit")
                ?: entry.intField("outputTokenLimit")
                ?: limit?.intField("output")
                ?: top?.intField("max_completion_tokens")
                ?: 0,
            thinking = entry.thinking() ?: false,
            defaultEffort = entry.defaultEffort(),
            effortLevels = entry.effortLevels(),
            releaseDate = entry.nonBlankStringField("release_date")
                ?: entry.nonBlankStringField("released")
                ?: entry.nonBlankStringField("releaseDate"),
        )
    }

    fun normalize(id: String): String = id.trim().removePrefix("models/")

    private fun JsonObject.defaultEffort(): String? =
        nonBlankStringField("reasoning_effort")
            ?: objField("effort")?.nonBlankStringField("default")
            ?: objField("reasoning")?.nonBlankStringField("effort")
            ?: objField("thinking")?.nonBlankStringField("effort")

    /** 档位表各家挂在 effort、reasoning 或顶层，字段名 supported_levels / effort_levels / levels 都见过。 */
    private fun JsonObject.effortLevels(): List<String> {
        val holders = listOf(this, objField("effort"), objField("reasoning"), objField("thinking")).filterNotNull()
        holders.forEach { holder ->
            listOf("supported_levels", "effort_levels", "levels", "supported_efforts").forEach { key ->
                holder.arrayField(key)?.strings()?.takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        return emptyList()
    }

    private fun JsonArray.strings(): List<String> =
        mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { text -> text.isNotEmpty() } }

    private fun JsonObject.thinking(): Boolean? =
        flag("reasoning")
            ?: flag("supports_reasoning")
            ?: flag("thinking")
            ?: objField("thinking")?.let { it.flag("enabled") ?: true }
            ?: objField("reasoning")?.let { it.flag("enabled") ?: true }
            ?: objField("capabilities")?.flag("reasoning")
            ?: effortLevels().takeIf { it.isNotEmpty() }?.let { true }
            ?: parameters()?.let { it.contains("reasoning") || it.contains("include_reasoning") }

    private fun JsonObject.parameters(): List<String>? =
        arrayField("supported_parameters")?.strings()

    private fun JsonObject.flag(key: String): Boolean? = when (val value = this[key]) {
        is JsonPrimitive -> when (value.contentOrNull?.lowercase()) {
            "true", "1", "yes" -> true
            "false", "0", "no" -> false
            else -> null
        }
        else -> null
    }
}
