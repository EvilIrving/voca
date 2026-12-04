package com.voca.speaker.data.speech

import com.voca.speaker.data.ProviderFault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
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
    fun `Gemini 转写 setup 指定 gemini-3-5-transcribe-live 且开启输入转写`() {
        val setup = json.parseToJsonElement(GeminiLiveTranscriber.setupMessage()).jsonObject["setup"]!!.jsonObject
        assertEquals("models/gemini-3.5-transcribe-live", setup["model"]!!.jsonPrimitive.content)
        assertEquals(
            "TEXT",
            setup["generationConfig"]!!.jsonObject["responseModalities"]!!.jsonArray[0].jsonPrimitive.content,
        )
        assertTrue(setup.containsKey("inputAudioTranscription"))
    }

    @Test
    fun `OpenAI 转写返回文本与空文本解析`() {
        assertEquals(
            TranscribeOutcome.Done("Practice makes progress."),
            OpenAiTranscriber.parseResponse("""{"text":"Practice makes progress."}"""),
        )
        assertEquals(TranscribeOutcome.Empty, OpenAiTranscriber.parseResponse("""{"text":"  "}"""))
    }

    private fun bodyOf(request: okhttp3.Request): String {
        val buffer = Buffer()
        request.body?.writeTo(buffer)
        return buffer.readUtf8()
    }
}
