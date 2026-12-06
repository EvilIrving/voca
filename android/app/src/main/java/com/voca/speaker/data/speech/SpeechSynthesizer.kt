package com.voca.speaker.data.speech

import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Response

/** 语音合成结果：正常播完，或归类后的单句错误。 */
sealed interface TtsResult {
    data object Done : TtsResult
    data class Failed(val notice: String) : TtsResult
}

/**
 * 流式语音合成会话：边接收文本增量边推送 24kHz PCM16 音频块，cancel 立即断流。
 * 调用方不感知底层是全双工 WebSocket 还是按句 HTTP 流水线。
 */
interface StreamingTtsSession {
    suspend fun pushText(delta: String)
    suspend fun finish(): TtsResult
    fun cancel()
}

/** 语音合成唯一内部接口：主对话边出字边出声与评测/生词单句朗读共用同一套实现。 */
interface SpeechSynthesizer {
    fun openStream(onAudio: (ByteArray) -> Unit): StreamingTtsSession
    suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult
}

object SpeechSynthesizerFactory {

    private val sharedClient: OkHttpClient by lazy {
        VocaNet.client(connectSec = 8, readSec = 30, writeSec = 15)
    }

    fun create(settings: TtsSettings, client: OkHttpClient = sharedClient): SpeechSynthesizer? {
        val vendor = settings.provider ?: return null
        if (!settings.ready(vendor)) return null
        val voice = settings.voiceOf(vendor)
        return when (vendor) {
            TtsVendor.Qwen -> QwenRealtimeTts(settings.qwenApiKey, voice, client)
            TtsVendor.Doubao -> DoubaoRealtimeTts(settings.doubaoApiKey, voice, client)
            TtsVendor.Tencent -> TencentRealtimeTts(
                appId = settings.tencentAppId,
                secretId = settings.tencentSecretId,
                secretKey = settings.tencentSecretKey,
                voiceType = voice,
                client = client,
            )
            TtsVendor.Gemini -> GeminiRestTts(settings.geminiKey, voice, client)
            TtsVendor.OpenAi -> OpenAiRealtimeTts(settings.openAiKey, voice, client)
            TtsVendor.Azure -> AzureRestTts(settings.azureKey, settings.azureRegion, voice, client)
        }
    }
}

internal fun ttsFaultNotice(code: Int, vararg hints: String?): String =
    ProviderFault.stageFault("语音合成", ProviderFault.TTS_FAILED, code, *hints)

internal fun ttsWebSocketFailureNotice(vendor: String, error: Throwable, response: Response?): String {
    val code = response?.code ?: 0
    val body = runCatching { response?.body?.string() }.getOrNull()
    DiagLog.log("TTS", "$vendor fail code=$code err=${error.message.orEmpty().take(160)}")
    return if (code > 0) ttsFaultNotice(code, body, error.message) else ProviderFault.TTS_NETWORK_FAILED
}

/** 优先剥离 RIFF/WAVE 头，兼容裸 PCM，并强制对齐 16 位采样偶数字节防止爆音与错位。 */
internal fun unwrapWavOrRawPcm(decoded: ByteArray): ByteArray {
    val pcm = Pcm.extractWavPcm(decoded) ?: decoded
    val even = pcm.size and 1.inv()
    return if (even == pcm.size) pcm else pcm.copyOf(even)
}

/** 剥离标准 WAV 容器头；遇到不完整或无音频体的响应返回 null。 */
internal fun stripWavHeaderOrNull(riff: ByteArray): ByteArray? {
    if (riff.size <= Pcm.WAV_HEADER_BYTES) return null
    val pcm = Pcm.extractWavPcm(riff)?.takeIf(ByteArray::isNotEmpty)
        ?: riff.copyOfRange(Pcm.WAV_HEADER_BYTES, riff.size)
    val even = pcm.size and 1.inv()
    return if (even <= 0) null else if (even == pcm.size) pcm else pcm.copyOf(even)
}

internal suspend fun SpeechSynthesizer.synthesizeViaStream(
    text: String,
    onAudio: (ByteArray) -> Unit,
): TtsResult {
    val cleaned = SpeechSanitizer.cleanSentence(text)
    if (cleaned.isEmpty()) return TtsResult.Done
    val session = openStream(onAudio)
    return try {
        session.pushText(cleaned)
        session.finish()
    } catch (e: CancellationException) {
        session.cancel()
        throw e
    }
}

/** 保证交付给 16 位单声道播放器的每一块 PCM 都是偶数字节，避免跨帧奇数边界错位。 */
internal class PcmByteAligner(private val sink: (ByteArray) -> Unit) {
    private var carry = -1

    fun offer(chunk: ByteArray, length: Int = chunk.size) {
        if (length <= 0) return
        val total = length + if (carry >= 0) 1 else 0
        val aligned = total and 1.inv()
        if (aligned <= 0) {
            carry = chunk[0].toInt() and 0xFF
            return
        }
        if (carry < 0 && aligned == chunk.size) {
            sink(chunk)
            return
        }
        val out = ByteArray(aligned)
        var dst = 0
        if (carry >= 0) {
            out[dst++] = carry.toByte()
            carry = -1
        }
        val copyLen = aligned - dst
        System.arraycopy(chunk, 0, out, dst, copyLen)
        if (length > copyLen) carry = chunk[copyLen].toInt() and 0xFF
        sink(out)
    }
}

/**
 * 按句流水线基类：把流式 LLM 文本增量用 [SentenceSplitter] 切成自然句，
 * 在后台协程按到达顺序逐句请求合成并边收边播，支持随时 cancel 断流。
 */
internal abstract class SentencePipelinedTts : SpeechSynthesizer {

    protected abstract suspend fun synthesizeSentence(
        sentence: String,
        onAudio: (ByteArray) -> Unit,
        registerCall: (Call?) -> Unit,
    ): TtsResult

    override suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult {
        val cleaned = SpeechSanitizer.cleanSentence(text)
        if (cleaned.isEmpty()) return TtsResult.Done
        val aligner = PcmByteAligner(onAudio)
        return synthesizeSentence(cleaned, aligner::offer) {}
    }

    override fun openStream(onAudio: (ByteArray) -> Unit): StreamingTtsSession {
        val splitter = SentenceSplitter()
        val aligner = PcmByteAligner(onAudio)
        val queue = Channel<String>(Channel.UNLIMITED)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cancelled = AtomicBoolean(false)
        val callLock = Any()
        var activeCall: Call? = null
        val firstError = AtomicReference<TtsResult.Failed?>(null)

        val worker: Job = scope.launch {
            for (sentence in queue) {
                if (cancelled.get() || firstError.get() != null) break
                val outcome = try {
                    synthesizeSentence(sentence, aligner::offer) { call ->
                        synchronized(callLock) {
                            activeCall = call
                            if (cancelled.get()) call?.cancel()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    TtsResult.Failed(ProviderFault.TTS_FAILED)
                } finally {
                    synchronized(callLock) { activeCall = null }
                }
                if (outcome is TtsResult.Failed) {
                    firstError.compareAndSet(null, outcome)
                    break
                }
            }
        }

        return object : StreamingTtsSession {
            override suspend fun pushText(delta: String) {
                if (cancelled.get()) return
                for (sentence in splitter.push(delta)) {
                    queue.trySend(sentence)
                }
            }

            override suspend fun finish(): TtsResult {
                if (cancelled.get()) {
                    queue.close()
                    scope.cancel()
                    return TtsResult.Done
                }
                splitter.flush()?.let { queue.trySend(it) }
                queue.close()
                try {
                    worker.join()
                } catch (e: CancellationException) {
                    cancel()
                    throw e
                } finally {
                    // SupervisorJob 不会随子协程结束自动释放，必须在会话收尾时显式取消。
                    scope.cancel()
                }
                return if (cancelled.get()) TtsResult.Done else (firstError.get() ?: TtsResult.Done)
            }

            override fun cancel() {
                if (!cancelled.compareAndSet(false, true)) return
                queue.close()
                synchronized(callLock) { activeCall?.cancel() }
                scope.cancel()
            }
        }
    }
}
