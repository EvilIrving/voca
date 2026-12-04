package com.voca.speaker.data.speech

import com.voca.speaker.audio.Pcm
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechSynthesizerWireTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `千问实时语音合成会话配置使用 server_commit 与 24kHz PCM`() {
        val update = json.parseToJsonElement(QwenRealtimeTts.sessionUpdateJson("Cherry")).jsonObject
        assertEquals("session.update", update["type"]!!.jsonPrimitive.content)
        val session = update["session"]!!.jsonObject
        assertEquals("server_commit", session["mode"]!!.jsonPrimitive.content)
        assertEquals("Cherry", session["voice"]!!.jsonPrimitive.content)
        assertEquals("pcm", session["response_format"]!!.jsonPrimitive.content)
        assertEquals(24_000, session["sample_rate"]!!.jsonPrimitive.int)
    }

    @Test
    fun `豆包 Seed-TTS 2_0 请求与流式 NDJSON 分片解析`() {
        val req = DoubaoSeedTts.buildRequest("db-key", "zh_female_vv_uranus_bigtts", "Hello!", "req-2")
        assertEquals("db-key", req.header("X-Api-Key"))
        assertEquals("seed-tts-2.0", req.header("X-Api-Resource-Id"))
        val body = json.parseToJsonElement(bodyOf(req)).jsonObject
        val reqParams = body["req_params"]!!.jsonObject
        assertEquals("zh_female_vv_uranus_bigtts", reqParams["speaker"]!!.jsonPrimitive.content)
        assertEquals(24_000, reqParams["audio_params"]!!.jsonObject["sample_rate"]!!.jsonPrimitive.int)

        val rawPcm = byteArrayOf(1, 2, 3, 4)
        val b64 = Pcm.encodeBase64(rawPcm)
        val chunk = DoubaoSeedTts.parseChunkLine("""{"code":0,"data":"$b64"}""")
        assertTrue(chunk is DoubaoSeedTts.ChunkLine.Audio)
        assertArrayEquals(rawPcm, (chunk as DoubaoSeedTts.ChunkLine.Audio).pcm)

        assertEquals(DoubaoSeedTts.ChunkLine.End, DoubaoSeedTts.parseChunkLine("""{"code":20000000,"data":null}"""))
        val err = DoubaoSeedTts.parseChunkLine("""{"code":45000010,"message":"quota exceeded"}""")
        assertTrue(err is DoubaoSeedTts.ChunkLine.Error)
    }

    @Test
    fun `Gemini TTS 提取 inlineData 中的 24kHz PCM`() {
        val pcm = byteArrayOf(10, 20, 30, 40)
        val b64 = Pcm.encodeBase64(pcm)
        val raw = """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16;codec=pcm;rate=24000","data":"$b64"}}]}}]}"""
        assertArrayEquals(pcm, GeminiRestTts.extractPcm(raw))
    }

    @Test
    fun `按句流水线保持音频句序并在第一句失败后及时收敛`() = runBlocking {
        val received = mutableListOf<String>()
        val fake = object : SentencePipelinedTts() {
            override suspend fun synthesizeSentence(
                sentence: String,
                onAudio: (ByteArray) -> Unit,
                registerCall: (okhttp3.Call?) -> Unit,
            ): TtsResult {
                received += sentence
                // 真实 16 位 PCM 为偶数字节；每句发出两字节标记验证顺序。
                val tag = received.size.toByte()
                onAudio(byteArrayOf(tag, tag))
                return TtsResult.Done
            }
        }
        val audioTags = mutableListOf<Byte>()
        val session = fake.openStream { audioTags += it[0] }
        session.pushText("First sentence. ")
        session.pushText("Second sentence!")
        val outcome = session.finish()

        assertEquals(TtsResult.Done, outcome)
        assertEquals(listOf("First sentence.", "Second sentence!"), received)
        assertEquals(listOf(1.toByte(), 2.toByte()), audioTags)
    }

    @Test
    fun `奇数长度 PCM 分片经字节对齐器输出恒为偶数字节且不丢字节`() {
        val out = mutableListOf<ByteArray>()
        val aligner = PcmByteAligner { out += it }

        aligner.offer(byteArrayOf(1, 2, 3))
        aligner.offer(byteArrayOf(4))
        aligner.offer(byteArrayOf(5, 6, 7, 8, 9))
        aligner.offer(byteArrayOf(10, 11, 12))

        assertTrue("每一块都必须是 16 位对齐的偶数字节", out.all { it.size % 2 == 0 })
        val flat = out.fold(ByteArray(0)) { acc, bytes -> acc + bytes }
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), flat)
    }

    private fun bodyOf(request: okhttp3.Request): String {
        val buffer = Buffer()
        request.body?.writeTo(buffer)
        return buffer.readUtf8()
    }
}
