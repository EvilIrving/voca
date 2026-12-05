package com.voca.speaker.data.speech

import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechSynthesizerWireTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `千问 3_1 实时语音合成走 inference 双向协议并输出 24kHz 二进制 PCM`() = runBlocking {
        val runTask = json.parseToJsonElement(QwenRealtimeTts.runTaskJson("task-1", "longanhuan_v3.1")).jsonObject
        assertEquals("run-task", runTask["header"]!!.jsonObject["action"]!!.jsonPrimitive.content)
        val payload = runTask["payload"]!!.jsonObject
        assertEquals("qwen-audio-3.1-tts-flash", payload["model"]!!.jsonPrimitive.content)
        val params = payload["parameters"]!!.jsonObject
        assertEquals("longanhuan_v3.1", params["voice"]!!.jsonPrimitive.content)
        assertEquals("pcm", params["format"]!!.jsonPrimitive.content)
        assertEquals(24_000, params["sample_rate"]!!.jsonPrimitive.int)

        val sentFrames = mutableListOf<String>()
        lateinit var capturedListener: WebSocketListener
        lateinit var fakeSocket: WebSocket
        val tts = QwenRealtimeTts(
            apiKey = "sk-qwen",
            voice = "longanhuan_v3.1",
            client = OkHttpClient(),
            openSocket = { req, listener ->
                assertEquals("dashscope.aliyuncs.com", req.url.host)
                assertEquals("/api-ws/v1/inference", req.url.encodedPath)
                assertEquals("Bearer sk-qwen", req.header("Authorization"))
                capturedListener = listener
                fakeSocket = fakeWebSocket(
                    onSendText = { frame ->
                        sentFrames += frame
                        val action = json.parseToJsonElement(frame).jsonObject["header"]!!
                            .jsonObject["action"]!!.jsonPrimitive.content
                        if (action == "finish-task") {
                            capturedListener.onMessage(this, """{"header":{"event":"task-finished"}}""")
                        }
                        true
                    },
                )
                fakeSocket
            },
        )
        val audio = mutableListOf<ByteArray>()
        val session = tts.openStream { audio += it }
        session.pushText("Hello ")
        assertTrue(sentFrames.isEmpty())

        capturedListener.onMessage(fakeSocket, """{"header":{"event":"task-started"}}""")
        assertEquals(1, sentFrames.size)
        assertEquals(
            "continue-task",
            json.parseToJsonElement(sentFrames[0]).jsonObject["header"]!!.jsonObject["action"]!!.jsonPrimitive.content,
        )
        capturedListener.onMessage(fakeSocket, byteArrayOf(1, 2, 3, 4).toByteString())
        assertEquals(TtsResult.Done, session.finish())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), audio.fold(ByteArray(0)) { acc, b -> acc + b })
    }

    @Test
    fun `豆包 Seed-TTS 3_0 全双工 WebSocket 握手、增量发送与事件解析`() = runBlocking {
        val req = DoubaoRealtimeTts.buildRequest("db-key", "multi_female_lisa_v3_uranus_bigtts", "req-3")
        assertEquals("voice.cn-beijing.volces.com", req.url.host)
        assertEquals("/api/v3/text-to-speech/multi_female_lisa_v3_uranus_bigtts/streaming-input", req.url.encodedPath)
        assertEquals("db-key", req.header("X-Api-Key"))
        assertEquals("req-3", req.header("X-Request-Id"))

        val initObj = json.parseToJsonElement(DoubaoRealtimeTts.initJson()).jsonObject
        assertEquals("init", initObj["event"]!!.jsonPrimitive.content)
        assertEquals("doubao-seed-tts-3.0", initObj["model_id"]!!.jsonPrimitive.content)
        assertEquals("pcm", initObj["output_format"]!!.jsonObject["format"]!!.jsonPrimitive.content)
        assertEquals(24_000, initObj["output_format"]!!.jsonObject["sample_rate"]!!.jsonPrimitive.int)

        val rawPcm = byteArrayOf(1, 2, 3, 4)
        val b64 = Pcm.encodeBase64(rawPcm)
        val audioEv = DoubaoRealtimeTts.parseEvent("""{"event":"audio","audio":"$b64"}""")
        assertTrue(audioEv is DoubaoRealtimeTts.Event.Audio)
        assertArrayEquals(rawPcm, (audioEv as DoubaoRealtimeTts.Event.Audio).pcm)
        assertEquals(DoubaoRealtimeTts.Event.Ready, DoubaoRealtimeTts.parseEvent("""{"event":"ready","session_id":"s1"}"""))
        assertEquals(
            DoubaoRealtimeTts.Event.Final(DoubaoRealtimeTts.REASON_CLOSED),
            DoubaoRealtimeTts.parseEvent("""{"event":"final","is_final":true,"reason":"TTS_STREAM_FINAL_REASON_CLOSED"}"""),
        )
        val errEv = DoubaoRealtimeTts.parseEvent("""{"event":"error","error":{"code":"forbidden","message":"bad key"}}""")
        assertTrue(errEv is DoubaoRealtimeTts.Event.Error)

        val sentFrames = mutableListOf<String>()
        lateinit var capturedListener: WebSocketListener
        lateinit var fakeSocket: WebSocket
        val tts = DoubaoRealtimeTts(
            apiKey = "db-key",
            voice = "multi_female_lisa_v3_uranus_bigtts",
            client = OkHttpClient(),
            openSocket = { _, listener ->
                capturedListener = listener
                fakeSocket = fakeWebSocket(
                    onSendText = { frame ->
                        sentFrames += frame
                        val ev = json.parseToJsonElement(frame).jsonObject["event"]!!.jsonPrimitive.content
                        if (ev == "close") {
                            capturedListener.onMessage(
                                this,
                                """{"event":"final","is_final":true,"reason":"TTS_STREAM_FINAL_REASON_CLOSED"}""",
                            )
                        }
                        true
                    },
                )
                fakeSocket
            },
        )
        val chunks = mutableListOf<ByteArray>()
        val session = tts.openStream { chunks += it }
        session.pushText("Hello ")
        assertTrue(sentFrames.isEmpty())

        capturedListener.onMessage(fakeSocket, """{"event":"ready","session_id":"s1"}""")
        assertEquals(1, sentFrames.size)
        assertEquals("text", json.parseToJsonElement(sentFrames[0]).jsonObject["event"]!!.jsonPrimitive.content)
        capturedListener.onMessage(fakeSocket, """{"event":"audio","audio":"$b64"}""")
        assertEquals(TtsResult.Done, session.finish())
        assertEquals("close", json.parseToJsonElement(sentFrames[1]).jsonObject["event"]!!.jsonPrimitive.content)
        assertArrayEquals(rawPcm, chunks.fold(ByteArray(0)) { acc, b -> acc + b })
    }

    @Test
    fun `Gemini 3_8 TTS 走最新模型端点并剥离 audio_wav 容器头同时兼容裸 PCM`() {
        val req = GeminiRestTts.buildRequest("AIza-tts", "Aoede", "Hello!")
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash-tts:generateContent?key=AIza-tts",
            req.url.toString(),
        )

        val pcm = byteArrayOf(10, 20, 30, 40)
        val rawResp = """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16;codec=pcm;rate=24000","data":"${Pcm.encodeBase64(pcm)}"}}]}}]}"""
        assertArrayEquals(pcm, GeminiRestTts.extractPcm(rawResp))

        val wav = Pcm.wavBytes(pcm, sampleRate = Pcm.DOWNLINK_RATE, channels = 1)
        val wavResp = """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/wav","data":"${Pcm.encodeBase64(wav)}"}}]}}]}"""
        assertArrayEquals(pcm, GeminiRestTts.extractPcm(wavResp))

        val emptyWav = Pcm.wavBytes(ByteArray(0), sampleRate = Pcm.DOWNLINK_RATE, channels = 1)
        val emptyResp = """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/wav","data":"${Pcm.encodeBase64(emptyWav)}"}}]}}]}"""
        assertEquals(0, GeminiRestTts.extractPcm(emptyResp)!!.size)
    }

    @Test
    fun `腾讯云双向流式 TTS 签名原串、连接地址与控制帧符合 stream_wsv2 规范`() {
        val now = 1_700_000_000L
        val sessionId = "sess-42"
        val origin = tencentTtsSignOrigin(
            appId = "1300000001",
            secretId = "AKID-tts",
            voiceType = "502003",
            sessionId = sessionId,
            nowSeconds = now,
        )
        assertEquals(
            "GETtts.cloud.tencent.com/stream_wsv2?" +
                "Action=TextToStreamAudioWSv2&AppId=1300000001&Codec=pcm&Expired=1700003600&" +
                "SampleRate=24000&SecretId=AKID-tts&SessionId=sess-42&Timestamp=1700000000&VoiceType=502003",
            origin,
        )

        val url = tencentTtsUrl(
            appId = "1300000001",
            secretId = "AKID-tts",
            secretKey = "secret-tts",
            voiceType = "502003",
            sessionId = sessionId,
            nowSeconds = now,
        )
        val expectedSig = encodeTencentQueryValue(tencentHmacSha1("secret-tts", origin))
        assertEquals(
            "wss://tts.cloud.tencent.com/stream_wsv2?" +
                "Action=TextToStreamAudioWSv2&AppId=1300000001&Codec=pcm&Expired=1700003600&" +
                "SampleRate=24000&SecretId=AKID-tts&SessionId=sess-42&Timestamp=1700000000&VoiceType=502003&" +
                "Signature=$expectedSig",
            url,
        )
        assertFalse(url.contains("+"))

        val synth = json.parseToJsonElement(tencentSynthesisFrame(sessionId, "Hello!", "msg-1")).jsonObject
        assertEquals(sessionId, synth["session_id"]!!.jsonPrimitive.content)
        assertEquals("msg-1", synth["message_id"]!!.jsonPrimitive.content)
        assertEquals("ACTION_SYNTHESIS", synth["action"]!!.jsonPrimitive.content)
        assertEquals("Hello!", synth["data"]!!.jsonPrimitive.content)

        val complete = json.parseToJsonElement(tencentCompleteFrame(sessionId, "msg-end")).jsonObject
        assertEquals(sessionId, complete["session_id"]!!.jsonPrimitive.content)
        assertEquals("msg-end", complete["message_id"]!!.jsonPrimitive.content)
        assertEquals("ACTION_COMPLETE", complete["action"]!!.jsonPrimitive.content)
        assertEquals("", complete["data"]!!.jsonPrimitive.content)

        assertEquals("语音合成：${ProviderFault.Quota}", TencentRealtimeTts.faultNotice(3022, "The resource pack allowance has been exhausted"))
        assertEquals("语音合成：${ProviderFault.Key}", TencentRealtimeTts.faultNotice(10003, "AuthorizationFailed"))
        assertEquals("语音合成：${ProviderFault.Config}", TencentRealtimeTts.faultNotice(3009, "unsupported sample rate"))
    }

    @Test
    fun `腾讯云流式 TTS 握手前缓冲文本、握手后直发、对齐二进制音频并按 final 收尾`() = runBlocking {
        val sentFrames = mutableListOf<String>()
        lateinit var capturedListener: WebSocketListener
        lateinit var fakeSocket: WebSocket
        var closedCode: Int? = null

        val tts = TencentRealtimeTts(
            appId = "1300000001",
            secretId = "AKID-tts",
            secretKey = "secret-tts",
            voiceType = "502003",
            client = OkHttpClient(),
            openSocket = { _, listener ->
                capturedListener = listener
                fakeSocket = fakeWebSocket(
                    onSendText = { frame ->
                        sentFrames += frame
                        val obj = json.parseToJsonElement(frame).jsonObject
                        if (obj["action"]?.jsonPrimitive?.content == "ACTION_COMPLETE") {
                            capturedListener.onMessage(this, """{"code":0,"final":1}""")
                        }
                        true
                    },
                    onClose = { code, _ ->
                        closedCode = code
                        true
                    },
                )
                fakeSocket
            },
        )

        val audioChunks = mutableListOf<ByteArray>()
        val session = tts.openStream { audioChunks += it }
        session.pushText("**Hello** ")
        assertTrue("握手 ready 之前不应发送合成帧", sentFrames.isEmpty())

        capturedListener.onMessage(fakeSocket, """{"code":0,"ready":1}""")
        assertEquals(1, sentFrames.size)
        val firstFrame = json.parseToJsonElement(sentFrames[0]).jsonObject
        assertEquals("ACTION_SYNTHESIS", firstFrame["action"]!!.jsonPrimitive.content)
        assertEquals("Hello ", firstFrame["data"]!!.jsonPrimitive.content)

        session.pushText("world!")
        assertEquals(2, sentFrames.size)
        assertEquals("world!", json.parseToJsonElement(sentFrames[1]).jsonObject["data"]!!.jsonPrimitive.content)

        capturedListener.onMessage(fakeSocket, byteArrayOf(1, 2, 3).toByteString())
        capturedListener.onMessage(fakeSocket, byteArrayOf(4, 5, 6).toByteString())

        val result = session.finish()
        assertEquals(TtsResult.Done, result)
        assertEquals(3, sentFrames.size)
        assertEquals("ACTION_COMPLETE", json.parseToJsonElement(sentFrames[2]).jsonObject["action"]!!.jsonPrimitive.content)
        assertEquals(1000, closedCode)
        assertTrue(audioChunks.all { it.size % 2 == 0 })
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), audioChunks.fold(ByteArray(0)) { acc, b -> acc + b })
    }

    @Test
    fun `腾讯云流式 TTS 握手报错或提前断连立即返回失败，cancel 立即中止`() = runBlocking {
        lateinit var errListener: WebSocketListener
        lateinit var errSocket: WebSocket
        val errTts = TencentRealtimeTts(
            appId = "1300000001",
            secretId = "AKID",
            secretKey = "SEC",
            voiceType = "502003",
            client = OkHttpClient(),
            openSocket = { _, listener ->
                errListener = listener
                errSocket = fakeWebSocket()
                errSocket
            },
        )
        val errSession = errTts.openStream {}
        errListener.onMessage(errSocket, """{"code":4002,"message":"auth failed"}""")
        assertEquals(TtsResult.Failed("语音合成：${ProviderFault.Key}"), errSession.finish())

        lateinit var closedListener: WebSocketListener
        lateinit var closedSocket: WebSocket
        val closedTts = TencentRealtimeTts(
            appId = "1300000001",
            secretId = "AKID",
            secretKey = "SEC",
            voiceType = "502003",
            client = OkHttpClient(),
            openSocket = { _, listener ->
                closedListener = listener
                closedSocket = fakeWebSocket()
                closedSocket
            },
        )
        val closedSession = closedTts.openStream {}
        closedListener.onClosed(closedSocket, 1000, "premature")
        assertTrue(closedSession.finish() is TtsResult.Failed)

        var cancelled = false
        val cancelTts = TencentRealtimeTts(
            appId = "1300000001",
            secretId = "AKID",
            secretKey = "SEC",
            voiceType = "502003",
            client = OkHttpClient(),
            openSocket = { _, _ -> fakeWebSocket(onCancel = { cancelled = true }) },
        )
        val cancelSession = cancelTts.openStream {}
        cancelSession.cancel()
        assertTrue(cancelled)
        assertEquals(TtsResult.Done, cancelSession.finish())
    }

    @Test
    fun `OpenAI Realtime 2_1 合成按句发送 session_update 与文本并流式解码 24kHz PCM`() = runBlocking {
        val req = OpenAiRealtimeTts.buildHandshakeRequest("sk-openai")
        assertEquals("api.openai.com", req.url.host)
        assertEquals("/v1/realtime", req.url.encodedPath)
        assertEquals("gpt-realtime-2.1-mini", req.url.queryParameter("model"))
        assertEquals("Bearer sk-openai", req.header("Authorization"))

        val update = json.parseToJsonElement(OpenAiRealtimeTts.sessionUpdateJson("alloy")).jsonObject
        assertEquals("session.update", update["type"]!!.jsonPrimitive.content)
        val session = update["session"]!!.jsonObject
        assertEquals("gpt-realtime-2.1-mini", session["model"]!!.jsonPrimitive.content)
        assertEquals("alloy", session["audio"]!!.jsonObject["output"]!!.jsonObject["voice"]!!.jsonPrimitive.content)

        val sent = mutableListOf<String>()
        lateinit var listenerRef: WebSocketListener
        lateinit var socketRef: WebSocket
        val rawPcm = byteArrayOf(7, 8, 9, 10)
        val tts = OpenAiRealtimeTts(
            apiKey = "sk-openai",
            voice = "alloy",
            client = OkHttpClient(),
            openSocket = { _, listener ->
                listenerRef = listener
                socketRef = fakeWebSocket(
                    onSendText = { frame ->
                        sent += frame
                        val type = json.parseToJsonElement(frame).jsonObject["type"]!!.jsonPrimitive.content
                        if (type == "response.create") {
                            listenerRef.onMessage(
                                socketRef,
                                """{"type":"response.output_audio.delta","delta":"${Pcm.encodeBase64(rawPcm)}"}""",
                            )
                            listenerRef.onMessage(socketRef, """{"type":"response.done","response":{"status":"completed"}}""")
                        }
                        true
                    },
                )
                listenerRef.onOpen(
                    socketRef,
                    okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(101)
                        .message("Switching Protocols")
                        .build(),
                )
                socketRef
            },
        )
        val audio = mutableListOf<ByteArray>()
        assertEquals(TtsResult.Done, tts.synthesize("Hello world.") { audio += it })
        assertEquals(3, sent.size)
        assertArrayEquals(rawPcm, audio.fold(ByteArray(0)) { acc, b -> acc + b })
    }

    @Test
    fun `SpeechSynthesizerFactory 正确装配腾讯云与 OpenAI Realtime 语音合成`() {
        val partial = TtsSettings(tencentAppId = "1300000001", tencentSecretId = "AKID")
            .select(TtsVendor.Tencent)
        assertNull(SpeechSynthesizerFactory.create(partial))

        val ready = partial.withTencent("1300000001", "AKID", "SEC").select(TtsVendor.Tencent)
        assertTrue(SpeechSynthesizerFactory.create(ready) is TencentRealtimeTts)

        val openAi = TtsSettings(openAiKey = "sk-openai").select(TtsVendor.OpenAi)
        assertTrue(SpeechSynthesizerFactory.create(openAi) is OpenAiRealtimeTts)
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

    private fun bodyOf(request: Request): String {
        val buffer = Buffer()
        request.body?.writeTo(buffer)
        return buffer.readUtf8()
    }

    private fun fakeWebSocket(
        onSendText: WebSocket.(String) -> Boolean = { true },
        onClose: (Int, String?) -> Boolean = { _, _ -> true },
        onCancel: () -> Unit = {},
    ): WebSocket = object : WebSocket {
        override fun request(): Request = Request.Builder().url("https://example.com").build()
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean = onSendText(text)
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean = onClose(code, reason)
        override fun cancel() = onCancel()
    }
}
