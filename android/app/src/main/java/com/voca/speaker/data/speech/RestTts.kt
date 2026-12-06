package com.voca.speaker.data.speech

import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.net.ManagedWebSocket
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.VocaWebSocket
import com.voca.speaker.data.net.arrayField
import com.voca.speaker.data.net.bearer
import com.voca.speaker.data.net.objField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import com.voca.speaker.data.net.useCancellable
import com.voca.speaker.domain.TtsVendor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener

private val SsmlMedia = "application/ssml+xml".toMediaType()

/**
 * Gemini TTS（gemini-3.8-flash-tts）：按句返回 WAV 或裸 24kHz PCM16，统一剥离容器头后送播。
 */
internal class GeminiRestTts(
    private val apiKey: String,
    private val voice: String,
    private val client: OkHttpClient,
    private val model: String = TtsVendor.Gemini.defaultModel,
) : SentencePipelinedTts() {

    override suspend fun synthesizeSentence(
        sentence: String,
        onAudio: (ByteArray) -> Unit,
        registerCall: (Call?) -> Unit,
    ): TtsResult = withContext(Dispatchers.IO) {
        val request = buildRequest(apiKey, voice, sentence, model)
        val call = client.newCall(request)
        registerCall(call)
        try {
            call.useCancellable { response ->
                val raw = response.body.string()
                if (!response.isSuccessful) {
                    DiagLog.log("TTS", "gemini http=${response.code} body=${raw.take(180)}")
                    return@useCancellable TtsResult.Failed(ttsFaultNotice(response.code, raw))
                }
                val pcm = extractPcm(raw)
                if (pcm == null || pcm.isEmpty()) {
                    return@useCancellable TtsResult.Failed(ProviderFault.TTS_INVALID_RESPONSE)
                }
                onAudio(pcm)
                TtsResult.Done
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagLog.log("TTS", "gemini err=${e.message}")
            TtsResult.Failed(ProviderFault.classifyException(e, ProviderFault.TTS_NETWORK_FAILED, ProviderFault.TTS_FAILED))
        } finally {
            registerCall(null)
        }
    }

    internal companion object {
        const val ENDPOINT_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
        val MODEL: String = TtsVendor.Gemini.defaultModel
        val ENDPOINT: String = "$ENDPOINT_BASE/$MODEL:generateContent"

        fun buildRequest(apiKey: String, voice: String, text: String, model: String = MODEL): Request {
            val body = buildJsonObject {
                putJsonArray("contents") {
                    add(buildJsonObject {
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", text) })
                        }
                    })
                }
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") { add(JsonPrimitive("AUDIO")) }
                    putJsonObject("speechConfig") {
                        putJsonObject("voiceConfig") {
                            putJsonObject("prebuiltVoiceConfig") { put("voiceName", voice) }
                        }
                    }
                }
            }.toString()
            return Request.Builder()
                .url("$ENDPOINT_BASE/$model:generateContent?key=${apiKey.trim()}")
                .header("Content-Type", "application/json")
                .post(body.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
                .build()
        }

        fun extractPcm(raw: String): ByteArray? {
            val root = parseJsonObject(raw) ?: return null
            val parts = (root.arrayField("candidates")?.firstOrNull() as? JsonObject)
                ?.objField("content")
                ?.arrayField("parts") ?: return null
            for (part in parts) {
                val data = (part as? JsonObject)?.objField("inlineData")?.stringField("data")
                if (!data.isNullOrBlank()) {
                    val decoded = runCatching { Pcm.decodeBase64(data) }.getOrNull() ?: return null
                    return unwrapPcm(decoded)
                }
            }
            return null
        }

        // gemini-3.8-flash-tts 返回标准 audio/wav，剥离 RIFF 头后按 16 位采样对齐，防止爆音与错位。
        internal fun unwrapPcm(decoded: ByteArray): ByteArray = unwrapWavOrRawPcm(decoded)
    }
}

/**
 * OpenAI Realtime TTS（gpt-realtime-2.1-mini）：按句建立 Realtime WebSocket，
 * 要求逐字朗读并边收 response.output_audio.delta 24kHz PCM 边送播。
 */
internal class OpenAiRealtimeTts(
    private val apiKey: String,
    private val voice: String,
    private val client: OkHttpClient,
    private val model: String = TtsVendor.OpenAi.defaultModel,
    private val openSocket: (Request, WebSocketListener) -> WebSocket = { request, listener ->
        client.newWebSocket(request, listener)
    },
) : SentencePipelinedTts() {

    override suspend fun synthesizeSentence(
        sentence: String,
        onAudio: (ByteArray) -> Unit,
        registerCall: (Call?) -> Unit,
    ): TtsResult = withContext(Dispatchers.IO) {
        try {
            VocaWebSocket.openAndAwait<TtsResult>(
                request = buildHandshakeRequest(apiKey, model),
                openSocket = openSocket,
                timeoutMs = SENTENCE_TIMEOUT_MS,
                onOpen = { socket, _ ->
                    socket.send(sessionUpdateJson(voice, model))
                    socket.send(userItemJson(sentence))
                    socket.send(responseCreateJson())
                },
                onText = { socket, text, done ->
                    handleEvent(socket, text, onAudio, done)
                },
                onClosed = { code, reason, done ->
                    done.complete(
                        if (code == ManagedWebSocket.NORMAL_CLOSURE) {
                            TtsResult.Done
                        } else {
                            TtsResult.Failed(ttsFaultNotice(code, reason))
                        },
                    )
                },
                onFailure = { error, response, done ->
                    done.complete(TtsResult.Failed(ttsWebSocketFailureNotice("openai", error, response)))
                },
            ) ?: TtsResult.Failed(ProviderFault.TTS_TIMEOUT)
        } finally {
            registerCall(null)
        }
    }

    private fun handleEvent(
        socket: ManagedWebSocket,
        raw: String,
        onAudio: (ByteArray) -> Unit,
        done: CompletableDeferred<TtsResult>,
    ) {
        val obj = parseJsonObject(raw) ?: return
        when (obj.stringField("type")) {
            "response.output_audio.delta", "response.audio.delta" -> {
                val b64 = obj.stringField("delta") ?: return
                if (b64.isEmpty() || socket.isCancelled) return
                val pcm = runCatching { Pcm.decodeBase64(b64) }.getOrNull() ?: return
                if (pcm.isNotEmpty() && !socket.isCancelled) onAudio(pcm)
            }

            "response.done" -> {
                val resp = obj.objField("response")
                val status = resp?.stringField("status")
                if (status == "failed") {
                    val err = resp.objField("status_details")?.objField("error")
                    val code = err?.stringField("code")
                    val msg = err?.stringField("message")
                    DiagLog.log("TTS", "openai code=$code msg=${msg.orEmpty().take(160)}")
                    socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "error")
                    done.complete(TtsResult.Failed(ttsFaultNotice(0, code, msg)))
                } else {
                    socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "done")
                    done.complete(TtsResult.Done)
                }
            }

            "error" -> {
                val err = obj.objField("error")
                val code = err?.stringField("code")
                val msg = err?.stringField("message")
                DiagLog.log("TTS", "openai code=$code msg=${msg.orEmpty().take(160)}")
                socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "error")
                done.complete(TtsResult.Failed(ttsFaultNotice(0, code, msg)))
            }
        }
    }

    internal companion object {
        const val WS_ENDPOINT_BASE = "wss://api.openai.com/v1/realtime"
        val MODEL: String = TtsVendor.OpenAi.defaultModel
        private const val SENTENCE_TIMEOUT_MS = 20_000L
        private const val VERBATIM_INSTRUCTIONS =
            "You are a text-to-speech narrator. Read the exact user text verbatim in a natural spoken voice. Do not add, omit, or reply."

        fun buildHandshakeRequest(apiKey: String, model: String = MODEL): Request =
            Request.Builder()
                .url("$WS_ENDPOINT_BASE?model=$model")
                .bearer(apiKey)
                .build()

        fun sessionUpdateJson(voice: String, model: String = MODEL): String = buildJsonObject {
            put("type", "session.update")
            putJsonObject("session") {
                put("type", "realtime")
                put("model", model)
                putJsonArray("output_modalities") { add(JsonPrimitive("audio")) }
                put("instructions", VERBATIM_INSTRUCTIONS)
                putJsonObject("audio") {
                    putJsonObject("output") {
                        putJsonObject("format") {
                            put("type", "audio/pcm")
                            put("rate", Pcm.DOWNLINK_RATE)
                        }
                        put("voice", voice)
                    }
                }
            }
        }.toString()

        fun userItemJson(text: String): String = buildJsonObject {
            put("type", "conversation.item.create")
            putJsonObject("item") {
                put("type", "message")
                put("role", "user")
                putJsonArray("content") {
                    add(buildJsonObject {
                        put("type", "input_text")
                        put("text", text)
                    })
                }
            }
        }.toString()

        fun responseCreateJson(): String = buildJsonObject {
            put("type", "response.create")
            putJsonObject("response") {
                putJsonArray("output_modalities") { add(JsonPrimitive("audio")) }
            }
        }.toString()
    }
}

/**
 * Azure 神经语音合成：返回 riff-24khz-16bit-mono-pcm，剥离 WAV 头直推播放器。
 */
internal class AzureRestTts(
    private val key: String,
    private val region: String,
    private val voice: String,
    private val client: OkHttpClient,
) : SentencePipelinedTts() {

    override suspend fun synthesizeSentence(
        sentence: String,
        onAudio: (ByteArray) -> Unit,
        registerCall: (Call?) -> Unit,
    ): TtsResult = withContext(Dispatchers.IO) {
        val request = buildRequest(key, region, voice, sentence)
        val call = client.newCall(request)
        registerCall(call)
        try {
            call.useCancellable { response ->
                if (!response.isSuccessful) {
                    val raw = response.body.string()
                    DiagLog.log("TTS", "azure http=${response.code} body=${raw.take(180)}")
                    return@useCancellable TtsResult.Failed(ttsFaultNotice(response.code, raw))
                }
                val pcm = stripWavHeaderOrNull(response.body.bytes())
                    ?: return@useCancellable TtsResult.Failed(ProviderFault.TTS_INVALID_RESPONSE)
                onAudio(pcm)
                TtsResult.Done
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagLog.log("TTS", "azure err=${e.message}")
            TtsResult.Failed(ProviderFault.classifyException(e, ProviderFault.TTS_NETWORK_FAILED, ProviderFault.TTS_FAILED))
        } finally {
            registerCall(null)
        }
    }

    internal companion object {
        const val OUTPUT_FORMAT = "riff-24khz-16bit-mono-pcm"

        fun buildRequest(key: String, region: String, voice: String, text: String): Request =
            Request.Builder()
                .url("https://${region.trim().lowercase()}.tts.speech.microsoft.com/cognitiveservices/v1")
                .header("Ocp-Apim-Subscription-Key", key.trim())
                .header("Content-Type", "application/ssml+xml")
                .header("X-Microsoft-OutputFormat", OUTPUT_FORMAT)
                .header("User-Agent", "voca")
                .post(ssml(voice, text).toRequestBody(SsmlMedia))
                .build()

        fun ssml(voice: String, text: String): String {
            val escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            return "<speak version=\"1.0\" xmlns=\"http://www.w3.org/2001/10/synthesis\" xml:lang=\"en-US\">" +
                "<voice name=\"$voice\">$escaped</voice></speak>"
        }
    }
}
