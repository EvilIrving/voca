package com.voca.speaker.data.analysis

import com.voca.speaker.domain.AuthKind
import kotlinx.serialization.Serializable

/**
 * 鉴权在请求上的落点。目录给每个供应商定一份默认值，自定义端点可以三样都手填。
 */
data class AuthSpec(
    val kind: AuthKind,
    val name: String = "",
    val prefix: String = "",
) {
    companion object {
        fun bearer(): AuthSpec = AuthSpec(AuthKind.Bearer, "Authorization", "Bearer ")
        fun header(name: String, prefix: String = ""): AuthSpec = AuthSpec(AuthKind.Header, name, prefix)
        fun query(name: String): AuthSpec = AuthSpec(AuthKind.Query, name)
    }
}

/**
 * 一个模型的元数据。context 与 maxOutput 为 0 表示还没同步到真实值，界面据此显示待同步。
 * thinking 表示请求可以带思考参数，defaultEffort 是默认发出的 reasoning_effort 档位，
 * effortLevels 是接口自报的全部档位，releaseDate 取 ISO 日期、缺失表示目录里也查不到。
 */
@Serializable
data class TextModel(
    val id: String,
    val context: Int = 0,
    val maxOutput: Int = 0,
    val thinking: Boolean = false,
    val defaultEffort: String? = null,
    val effortLevels: List<String> = emptyList(),
    val releaseDate: String? = null,
) {
    /** 请求里要发的档位：接口给了默认值就用它，只给了档位表就取第一档。 */
    val effort: String? get() = defaultEffort ?: effortLevels.firstOrNull()
}

/**
 * 显式关闭思维链的请求字段格式：部分模型默认开启思考，仅靠省略字段无法压低首字延迟。
 */
enum class ThinkingOffMode {
    None,
    ThinkingDisabled,
    EnableThinkingFalse,
}

/** 文本引擎走的底层协议：OpenAI 走 Responses，Gemini 走 GenerateContent，其余兼容端点走 Chat Completions。 */
enum class TextProtocol {
    OpenAiResponses,
    OpenAiChat,
    GeminiNative,
}

/**
 * 一个供应商的接入参数。endpoint 是基地址，请求地址由对应协议引擎补路径得到。
 * models 不再带出厂种子，界面从 [ModelCatalogStore] 的缓存填进来。
 */
data class TextProvider(
    val id: String,
    val label: String,
    val endpoint: String,
    val auth: AuthSpec,
    val models: List<TextModel> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val jsonMode: Boolean = true,
    val custom: Boolean = false,
    val thinkingOff: ThinkingOffMode = ThinkingOffMode.None,
    val protocol: TextProtocol = TextProtocol.OpenAiChat,
) {
    val chatUrl: String get() = appendPath(endpoint, "chat/completions")
    val modelsUrl: String get() = modelsUrl(endpoint)
}

/** 端点可能已经是完整的子路径地址，重复补路径会拼出重复段。 */
internal fun appendPath(base: String, path: String): String {
    val trimmed = base.trimEnd('/')
    return if (trimmed.endsWith("/$path")) trimmed else "$trimmed/$path"
}

/** 清单地址落在基地址上：手填成完整 chat 或 responses 地址时先摘掉那一段，免得拼出错误路径。 */
internal fun modelsUrl(base: String): String {
    val trimmed = base.trimEnd('/')
    val root = when {
        trimmed.endsWith("/chat/completions") -> trimmed.removeSuffix("/chat/completions")
        trimmed.endsWith("/responses") -> trimmed.removeSuffix("/responses")
        else -> trimmed
    }
    return appendPath(root, "models")
}

/**
 * 六家预置供应商加一个自定义端点。目录只管端点、鉴权与展示名，模型清单全部来自接口与缓存。
 */
object TextProviderCatalog {

    const val CustomId = "custom"
    const val GeminiId = "gemini"

    val deepseek = TextProvider(
        id = "deepseek",
        label = "DeepSeek",
        endpoint = "https://api.deepseek.com/v1",
        auth = AuthSpec.bearer(),
        thinkingOff = ThinkingOffMode.ThinkingDisabled,
    )

    val qwen = TextProvider(
        id = "qwen",
        label = "千问",
        endpoint = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        auth = AuthSpec.bearer(),
        thinkingOff = ThinkingOffMode.EnableThinkingFalse,
    )

    val gemini = TextProvider(
        id = GeminiId,
        label = "Gemini",
        endpoint = "https://generativelanguage.googleapis.com/v1beta",
        auth = AuthSpec.header("x-goog-api-key"),
        protocol = TextProtocol.GeminiNative,
    )

    val openai = TextProvider(
        id = "openai",
        label = "OpenAI",
        endpoint = "https://api.openai.com/v1",
        auth = AuthSpec.bearer(),
        protocol = TextProtocol.OpenAiResponses,
    )

    val kimi = TextProvider(
        id = "kimi",
        label = "Kimi",
        endpoint = "https://api.moonshot.cn/v1",
        auth = AuthSpec.bearer(),
    )

    val glm = TextProvider(
        id = "glm",
        label = "GLM",
        endpoint = "https://open.bigmodel.cn/api/paas/v4",
        auth = AuthSpec.bearer(),
    )

    val custom = TextProvider(
        id = CustomId,
        label = "自定义端点",
        endpoint = "",
        auth = AuthSpec.bearer(),
        custom = true,
    )

    val all: List<TextProvider> = listOf(deepseek, qwen, gemini, openai, kimi, glm, custom)

    fun of(id: String): TextProvider? = all.firstOrNull { it.id == id }

    /**
     * 界面上的供应商 id 对 models.dev 目录里那一家的键。Kimi 指的是月之暗面（moonshotai），
     * GLM 指的是智谱（zhipuai），千问挂在阿里云（alibaba）名下，Gemini 挂在谷歌（google）名下；自定义端点没有目录。
     */
    private val catalogKeys: Map<String, String> = mapOf(
        deepseek.id to "deepseek",
        qwen.id to "alibaba",
        gemini.id to "google",
        openai.id to "openai",
        kimi.id to "moonshotai",
        glm.id to "zhipuai",
    )

    /** 目录里查哪一家，自定义端点返回 null。 */
    fun catalogKeyOf(providerId: String): String? = catalogKeys[providerId]
}
