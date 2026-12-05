package com.voca.speaker.data.speech

import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTranscriberWireTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `千问 3_1 语音识别带格式参数并解析新版 sentence 与空语音错误`() {
        val oggReq = QwenFlashTranscriber.buildRequest(
            "sk-qwen",
            RecordedAudio(pcm16k = ByteArray(640), oggOpus = byteArrayOf(0x4F, 0x67, 0x67, 0x53)),
        )
        assertEquals("Bearer sk-qwen", oggReq.header("Authorization"))
        assertEquals("disable", oggReq.header("X-DashScope-SSE"))
        val oggJson = json.parseToJsonElement(bodyOf(oggReq)).jsonObject
        assertEquals("qwen-audio-3.1-asr-flash", oggJson["model"]!!.jsonPrimitive.content)
        assertEquals("ogg", oggJson["parameters"]!!.jsonObject["format"]!!.jsonPrimitive.content)
        assertEquals(48_000, oggJson["parameters"]!!.jsonObject["sample_rate"]!!.jsonPrimitive.int)
        assertTrue(bodyOf(oggReq).contains("data:audio/ogg;base64,"))

        val wavReq = QwenFlashTranscriber.buildRequest(
            "sk-qwen",
            RecordedAudio(pcm16k = ByteArray(640), oggOpus = null),
        )
        val wavJson = json.parseToJsonElement(bodyOf(wavReq)).jsonObject
        assertEquals("wav", wavJson["parameters"]!!.jsonObject["format"]!!.jsonPrimitive.content)
        assertEquals(16_000, wavJson["parameters"]!!.jsonObject["sample_rate"]!!.jsonPrimitive.int)
        assertTrue(bodyOf(wavReq).contains("data:audio/wav;base64,"))

        assertEquals(
            TranscribeOutcome.Done("Hello, how are you doing today?"),
            QwenFlashTranscriber.parseResponse(
                """{"output":{"output":{"sentence":{"text":"Hello, how are you doing today? "}}}}""",
            ),
        )
        assertEquals(
            TranscribeOutcome.Done("Direct text works."),
            QwenFlashTranscriber.parseResponse("""{"output":{"text":"Direct text works."}}"""),
        )
        assertTrue(
            QwenFlashTranscriber.isNoWordsResponse(
                """{"code":"CLIENT_ERROR","message":"ASR_RESPONSE_HAVE_NO_WORDS"}""",
            ),
        )
        assertEquals(
            TranscribeOutcome.Empty,
            QwenFlashTranscriber.parseResponse(
                """{"code":"CLIENT_ERROR","message":"ASR_RESPONSE_HAVE_NO_WORDS"}""",
            ),
        )
    }

    @Test
    fun `豆包 Seed-ASR 2_0 携带必填请求头并区分静音码与错误码`() {
        val req = DoubaoFlashTranscriber.buildRequest(
            "db-key",
            RecordedAudio(pcm16k = ByteArray(640), oggOpus = byteArrayOf(1, 2, 3)),
            requestId = "req-1",
        )
        assertEquals("db-key", req.header("X-Api-Key"))
        assertEquals("volc.seedasr.auc", req.header("X-Api-Resource-Id"))
        assertEquals("req-1", req.header("X-Api-Request-Id"))
        assertEquals("-1", req.header("X-Api-Sequence"))
        val parsedBody = json.parseToJsonElement(bodyOf(req)).jsonObject
        assertEquals("ogg", parsedBody["audio"]!!.jsonObject["format"]!!.jsonPrimitive.content)

        assertEquals(
            TranscribeOutcome.Done("Nice to meet you."),
            DoubaoFlashTranscriber.parseResponse("""{"result":{"text":"Nice to meet you."}}""", "20000000", "OK"),
        )
        assertEquals(
            TranscribeOutcome.Empty,
            DoubaoFlashTranscriber.parseResponse("""{}""", "20000003", "silent"),
        )
        val authErr = DoubaoFlashTranscriber.parseResponse("""{}""", "45000010", "unauthorized api key")
        assertEquals(TranscribeOutcome.Failed("语音识别：${ProviderFault.Key}"), authErr)
    }

    @Test
    fun `腾讯云混元 ASR 3_0 按字典序签名建连并分片发送 16k PCM 合并稳态结果`() = runBlocking {
        val now = 1_700_000_000L
        val params = TencentRealtimeTranscriber.queryParams("AKID-demo", "voice-42", now, 123456)
        val origin = TencentRealtimeTranscriber.signOrigin("1300000001", params)
        assertEquals(
            "asr.cloud.tencent.com/asr/v2/1300000001?" +
                "engine_model_type=Hy-ASR-3.0-preview&expired=1700003600&nonce=123456&" +
                "secretid=AKID-demo&timestamp=1700000000&voice_format=1&voice_id=voice-42",
            origin,
        )
        val url = TencentRealtimeTranscriber.buildUrl("1300000001", "AKID-demo", "secret-demo", "voice-42", now, 123456)
        val expectedSig = encodeTencentQueryValue(tencentHmacSha1("secret-demo", origin))
        assertEquals("wss://$origin&signature=$expectedSig", url)
        assertFalse(url.contains("+"))

        val binaryFrames = mutableListOf<ByteArray>()
        val textFrames = mutableListOf<String>()
        lateinit var listenerRef: WebSocketListener
        lateinit var socketRef: WebSocket
        val transcriber = TencentRealtimeTranscriber(
            appId = "1300000001",
            secretId = "AKID-demo",
            secretKey = "secret-demo",
            client = OkHttpClient(),
            chunkDelayMs = 0L,
            openSocket = { _, listener ->
                listenerRef = listener
                socketRef = fakeWebSocket(
                    onSendBytes = { bytes ->
                        binaryFrames += bytes.toByteArray()
                        true
                    },
                    onSendText = { text ->
                        textFrames += text
                        if (text == TencentRealtimeTranscriber.END_FRAME) {
                            listenerRef.onMessage(
                                socketRef,
                                """{"code":0,"result":{"index":0,"slice_type":1,"voice_text_str":"Hello"}}""",
                            )
                            listenerRef.onMessage(
                                socketRef,
                                """{"code":0,"result":{"index":0,"slice_type":2,"voice_text_str":"Hello world."}}""",
                            )
                            listenerRef.onMessage(
                                socketRef,
                                """{"code":0,"result":{"index":1,"slice_type":2,"voice_text_str":"Nice to meet you."}}""",
                            )
                            listenerRef.onMessage(socketRef, """{"code":0,"final":1}""")
                        }
                        true
                    },
                )
                listenerRef.onMessage(socketRef, """{"code":0,"message":"success"}""")
                socketRef
            },
        )

        val pcm = ByteArray(TencentRealtimeTranscriber.CHUNK_BYTES + 400) { 3 }
        val outcome = transcriber.transcribe(RecordedAudio(pcm16k = pcm))
        assertEquals(TranscribeOutcome.Done("Hello world. Nice to meet you."), outcome)
        assertEquals(2, binaryFrames.size)
        assertEquals(TencentRealtimeTranscriber.CHUNK_BYTES, binaryFrames[0].size)
        assertEquals(400, binaryFrames[1].size)
        assertEquals(listOf(TencentRealtimeTranscriber.END_FRAME), textFrames)

        assertEquals("语音识别：${ProviderFault.Key}", TencentRealtimeTranscriber.faultNotice(4002, "auth failed"))
        assertEquals("语音识别：${ProviderFault.Quota}", TencentRealtimeTranscriber.faultNotice(4004, "资源包耗尽"))
        assertEquals("语音识别：${ProviderFault.Busy}", TencentRealtimeTranscriber.faultNotice(4006, "concurrency limit"))
    }

    @Test
    fun `Gemini REST 转写使用 gemini-3-5-transcribe 并优先解析 audioTranscription`() {
        val oggReq = GeminiRestTranscriber.buildRequest(
            apiKey = "AIza-test",
            audio = RecordedAudio(pcm16k = ByteArray(640), oggOpus = byteArrayOf(0x4F, 0x67, 0x67, 0x53)),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-transcribe:generateContent?key=AIza-test",
            oggReq.url.toString(),
        )
        val oggParts = json.parseToJsonElement(bodyOf(oggReq)).jsonObject["contents"]!!
            .jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertEquals("audio/ogg", oggParts[0].jsonObject["inlineData"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content)
        assertEquals(GeminiRestTranscriber.PROMPT, oggParts[1].jsonObject["text"]!!.jsonPrimitive.content)

        val wavReq = GeminiRestTranscriber.buildRequest(
            apiKey = "AIza-test",
            audio = RecordedAudio(pcm16k = ByteArray(640), oggOpus = null),
        )
        val wavParts = json.parseToJsonElement(bodyOf(wavReq)).jsonObject["contents"]!!
            .jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertEquals("audio/wav", wavParts[0].jsonObject["inlineData"]!!.jsonObject["mimeType"]!!.jsonPrimitive.content)

        assertEquals(
            TranscribeOutcome.Done("Spoken verbatim."),
            GeminiRestTranscriber.parseResponse(
                """{"candidates":[{"content":{"parts":[{"audioTranscription":{"text":"Spoken verbatim."}},{"text":"ignored"}]}}]}""",
            ),
        )
        assertEquals(
            TranscribeOutcome.Done("Plain text fallback."),
            GeminiRestTranscriber.parseResponse(
                """{"candidates":[{"content":{"parts":[{"thought":true,"text":"thinking..."},{"text":"Plain text fallback."}]}}]}""",
            ),
        )
        assertEquals(
            TranscribeOutcome.Empty,
            GeminiRestTranscriber.parseResponse("""{"candidates":[{"content":{"parts":[{"text":"  "}]}}]}"""),
        )
    }

    @Test
    fun `OpenAI 转写升级到 gpt-transcribe 并解析文本与空文本`() {
        val req = OpenAiTranscriber.buildRequest("sk-openai", ByteArray(640))
        assertEquals("Bearer sk-openai", req.header("Authorization"))
        assertTrue(bodyOf(req).contains("gpt-transcribe"))

        assertEquals(
            TranscribeOutcome.Done("Practice makes progress."),
            OpenAiTranscriber.parseResponse("""{"text":"Practice makes progress."}"""),
        )
        assertEquals(TranscribeOutcome.Empty, OpenAiTranscriber.parseResponse("""{"text":"  "}"""))
    }

    @Test
    fun `SpeechTranscriberFactory 正确装配腾讯云实时与 Gemini REST 实现`() {
        val partialTencent = AsrSettings(tencentAppId = "1300000001", tencentSecretId = "AKID")
            .select(AsrVendor.Tencent)
        assertNull(SpeechTranscriberFactory.create(partialTencent))

        val readyTencent = partialTencent.withTencent("1300000001", "AKID", "SEC").select(AsrVendor.Tencent)
        assertTrue(SpeechTranscriberFactory.create(readyTencent) is TencentRealtimeTranscriber)

        val readyGemini = AsrSettings(geminiKey = "AIza").select(AsrVendor.Gemini)
        assertNotNull(SpeechTranscriberFactory.create(readyGemini))
        assertTrue(SpeechTranscriberFactory.create(readyGemini) is GeminiRestTranscriber)
    }

    private fun bodyOf(request: okhttp3.Request): String = rawBodyOf(request).decodeToString()

    private fun rawBodyOf(request: okhttp3.Request): ByteArray {
        val buffer = Buffer()
        request.body?.writeTo(buffer)
        return buffer.readByteArray()
    }

    private fun fakeWebSocket(
        onSendText: (String) -> Boolean = { true },
        onSendBytes: (ByteString) -> Boolean = { true },
    ): WebSocket = object : WebSocket {
        override fun request(): Request = Request.Builder().url("https://example.com").build()
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean = onSendText(text)
        override fun send(bytes: ByteString): Boolean = onSendBytes(bytes)
        override fun close(code: Int, reason: String?): Boolean = true
        override fun cancel() = Unit
    }
}
