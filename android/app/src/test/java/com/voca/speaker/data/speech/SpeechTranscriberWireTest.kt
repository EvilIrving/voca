package com.voca.speaker.data.speech

import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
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
    fun `千问语音识别优先传 OGG 缺省回退 WAV 且解析数组或字符串返回`() {
        val oggReq = QwenFlashTranscriber.buildRequest(
            "sk-qwen",
            RecordedAudio(pcm16k = ByteArray(640), oggOpus = byteArrayOf(0x4F, 0x67, 0x67, 0x53)),
        )
        assertEquals("Bearer sk-qwen", oggReq.header("Authorization"))
        assertEquals("disable", oggReq.header("X-DashScope-SSE"))
        val oggBody = bodyOf(oggReq)
        assertTrue(oggBody.contains("data:audio/ogg;base64,"))

        val wavReq = QwenFlashTranscriber.buildRequest(
            "sk-qwen",
            RecordedAudio(pcm16k = ByteArray(640), oggOpus = null),
        )
        assertTrue(bodyOf(wavReq).contains("data:audio/wav;base64,"))

        val parsed = QwenFlashTranscriber.parseResponse(
            """{"output":{"choices":[{"message":{"content":[{"text":"Hello digital forensics."}]}}]}}""",
        )
        assertEquals(TranscribeOutcome.Done("Hello digital forensics."), parsed)

        val empty = QwenFlashTranscriber.parseResponse(
            """{"output":{"choices":[{"message":{"content":[{"text":"   "}]}}]}}""",
        )
        assertEquals(TranscribeOutcome.Empty, empty)
    }

    @Test
    fun `豆包极速识别携带必填请求头并区分静音码与错误码`() {
        val req = DoubaoFlashTranscriber.buildRequest(
            "db-key",
            RecordedAudio(pcm16k = ByteArray(640), oggOpus = byteArrayOf(1, 2, 3)),
            requestId = "req-1",
        )
        assertEquals("db-key", req.header("X-Api-Key"))
        assertEquals(DoubaoFlashTranscriber.RESOURCE_ID, req.header("X-Api-Resource-Id"))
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
    fun `腾讯云极速识别按 ASCII 签名直填 Authorization 并支持 OGG 与 WAV 回退`() {
        val oggBytes = byteArrayOf(0x4F, 0x67, 0x67, 0x53, 0x00, 0x02)
        val now = 1_700_000_000L
        val origin = TencentFlashTranscriber.signOrigin("1300000001", "AKID-demo", "ogg-opus", now)
        assertEquals(
            "POSTasr.cloud.tencent.com/asr/flash/v1/1300000001?" +
                "engine_type=16k_zh_large&secretid=AKID-demo&timestamp=1700000000&voice_format=ogg-opus",
            origin,
        )

        val oggReq = TencentFlashTranscriber.buildRequest(
            appId = "1300000001",
            secretId = "AKID-demo",
            secretKey = "secret-demo",
            audio = RecordedAudio(pcm16k = ByteArray(640), oggOpus = oggBytes),
            nowSeconds = now,
        )
        assertEquals(
            "https://asr.cloud.tencent.com/asr/flash/v1/1300000001?" +
                "engine_type=16k_zh_large&secretid=AKID-demo&timestamp=1700000000&voice_format=ogg-opus",
            oggReq.url.toString(),
        )
        val auth = oggReq.header("Authorization")!!
        assertFalse("腾讯云极速版签名不能带 Bearer 前缀", auth.startsWith("Bearer "))
        assertEquals(tencentHmacSha1("secret-demo", origin), auth)
        assertEquals("application/octet-stream", oggReq.body?.contentType()?.toString())
        assertArrayEquals(oggBytes, rawBodyOf(oggReq))

        val pcm = ByteArray(640) { 7 }
        val wavReq = TencentFlashTranscriber.buildRequest(
            appId = "1300000001",
            secretId = "AKID-demo",
            secretKey = "secret-demo",
            audio = RecordedAudio(pcm16k = pcm, oggOpus = null),
            nowSeconds = now,
        )
        assertTrue(wavReq.url.toString().contains("voice_format=wav"))
        assertArrayEquals(Pcm.wavBytes(pcm), rawBodyOf(wavReq))
    }

    @Test
    fun `腾讯云极速识别解析 flash_result 与 sentence_list 回退并归类错误码`() {
        assertEquals(
            TranscribeOutcome.Done("Hello there. How are you?"),
            TencentFlashTranscriber.parseResponse(
                """{"code":0,"message":"success","flash_result":[{"text":"Hello there."},{"text":"How are you?"}]}""",
            ),
        )
        assertEquals(
            TranscribeOutcome.Done("Sentence fallback works."),
            TencentFlashTranscriber.parseResponse(
                """{"code":0,"flash_result":[{"text":" ","sentence_list":[{"text":"Sentence fallback works."}]}]}""",
            ),
        )
        assertEquals(
            TranscribeOutcome.Done("Top level sentence."),
            TencentFlashTranscriber.parseResponse(
                """{"code":0,"sentence_list":[{"text":"Top level sentence."}]}""",
            ),
        )
        assertEquals(
            TranscribeOutcome.Empty,
            TencentFlashTranscriber.parseResponse("""{"code":0,"flash_result":[{"text":"   "}]}"""),
        )
        assertEquals(
            TranscribeOutcome.Failed("语音识别：${ProviderFault.Key}"),
            TencentFlashTranscriber.parseResponse("""{"code":4002,"message":"auth failed"}"""),
        )
        assertEquals(
            TranscribeOutcome.Failed("语音识别：${ProviderFault.Quota}"),
            TencentFlashTranscriber.parseResponse("""{"code":4005,"message":"quota exhausted"}"""),
        )
        assertEquals(
            TranscribeOutcome.Failed("语音识别：${ProviderFault.Busy}"),
            TencentFlashTranscriber.parseResponse("""{"code":4006,"message":"concurrency limit"}"""),
        )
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
    fun `OpenAI 转写升级到 gpt-4o-transcribe 并解析文本与空文本`() {
        val req = OpenAiTranscriber.buildRequest("sk-openai", ByteArray(640))
        assertEquals("Bearer sk-openai", req.header("Authorization"))
        assertTrue(bodyOf(req).contains("gpt-4o-transcribe"))

        assertEquals(
            TranscribeOutcome.Done("Practice makes progress."),
            OpenAiTranscriber.parseResponse("""{"text":"Practice makes progress."}"""),
        )
        assertEquals(TranscribeOutcome.Empty, OpenAiTranscriber.parseResponse("""{"text":"  "}"""))
    }

    @Test
    fun `SpeechTranscriberFactory 正确装配腾讯云与 Gemini REST 实现`() {
        val partialTencent = AsrSettings(tencentAppId = "1300000001", tencentSecretId = "AKID")
            .select(AsrVendor.Tencent)
        assertNull(SpeechTranscriberFactory.create(partialTencent))

        val readyTencent = partialTencent.withTencent("1300000001", "AKID", "SEC").select(AsrVendor.Tencent)
        assertTrue(SpeechTranscriberFactory.create(readyTencent) is TencentFlashTranscriber)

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
}
