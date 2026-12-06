package com.voca.speaker.data

import androidx.compose.runtime.Immutable
import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.analysis.DialogueMessage
import com.voca.speaker.data.analysis.DialogueOutcome
import com.voca.speaker.data.analysis.TurnAnalyzer
import com.voca.speaker.data.assessor.AssessFailure
import com.voca.speaker.data.assessor.AssessOutcome
import com.voca.speaker.data.assessor.SpeechAssessor
import com.voca.speaker.data.speech.RecordedAudio
import com.voca.speaker.data.speech.SpeechSynthesizer
import com.voca.speaker.data.speech.SpeechTranscriber
import com.voca.speaker.data.speech.TranscribeOutcome
import com.voca.speaker.data.speech.TtsResult
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

@Immutable
sealed interface ProbeResult {
    @Immutable
    data class Ok(val latencyMs: Long) : ProbeResult

    @Immutable
    data class Failed(val notice: String) : ProbeResult
}

/**
 * 设置页四路供应商轻量连通探针：发最小有效载荷走真实鉴权与端点，
 * 返回端到端往返耗时或归类后的单句错误，避免用户凭猜测排障。
 */
object ProviderProbe {

    const val ASR_TIMEOUT_MS: Long = 12_000L
    const val TEXT_TIMEOUT_MS: Long = 15_000L
    const val TTS_TIMEOUT_MS: Long = 15_000L
    const val ASSESSOR_TIMEOUT_MS: Long = 12_000L
    const val DEFAULT_LOCALE: String = "en-US"

    // 400ms 16kHz 单声道 16 位静音 PCM（12800 字节），足以通过最短时长校验且不浪费流量。
    internal const val PROBE_PCM_BYTES: Int = Pcm.UPLINK_RATE * 2 * 4 / 10

    private const val PROBE_TEXT: String = "Hi"
    private const val TEXT_PROBE_SYSTEM_PROMPT: String = "Reply with OK."
    private val TEXT_PROBE_HISTORY: List<DialogueMessage> = listOf(
        DialogueMessage(role = "user", content = PROBE_TEXT),
    )

    suspend fun probeAsr(
        transcriber: SpeechTranscriber?,
        timeoutMs: Long = ASR_TIMEOUT_MS,
    ): ProbeResult {
        if (transcriber == null) return ProbeResult.Failed("请先配置语音识别")
        return runProbe(
            stage = "asr",
            timeoutMs = timeoutMs,
            timeoutNotice = ProviderFault.ASR_TIMEOUT,
            networkNotice = ProviderFault.NETWORK_FAILED,
            fallbackNotice = ProviderFault.ASR_FAILED,
        ) { startNs ->
            val audio = RecordedAudio(pcm16k = ByteArray(PROBE_PCM_BYTES), oggOpus = null)
            when (val res = transcriber.transcribe(audio)) {
                is TranscribeOutcome.Done,
                TranscribeOutcome.Empty,
                -> ProbeResult.Ok(elapsedMsSince(startNs))
                is TranscribeOutcome.Failed ->
                    ProbeResult.Failed(res.notice.ifBlank { ProviderFault.ASR_FAILED })
            }
        }
    }

    suspend fun probeText(
        analyzer: TurnAnalyzer?,
        timeoutMs: Long = TEXT_TIMEOUT_MS,
    ): ProbeResult {
        if (analyzer == null) return ProbeResult.Failed("请先配置对话模型")
        return runProbe(
            stage = "text",
            timeoutMs = timeoutMs,
            timeoutNotice = "对话模型响应超时，请稍后重试",
            networkNotice = ProviderFault.NETWORK_FAILED,
            fallbackNotice = ProviderFault.CHAT_FAILED,
        ) { startNs ->
            // 走 streamReply 同时验证流式通道与分类错误（鉴权、额度、模型名），比 translate 能给出准确原因。
            var sawDelta = false
            when (
                val res = analyzer.streamReply(TEXT_PROBE_SYSTEM_PROMPT, TEXT_PROBE_HISTORY) { delta ->
                    if (delta.isNotBlank()) sawDelta = true
                }
            ) {
                is DialogueOutcome.Done -> {
                    if (res.text.isNotBlank() || sawDelta) {
                        ProbeResult.Ok(elapsedMsSince(startNs))
                    } else {
                        ProbeResult.Failed("对话模型未返回内容")
                    }
                }
                is DialogueOutcome.Failed ->
                    ProbeResult.Failed(res.notice.ifBlank { "对话模型未返回内容" })
            }
        }
    }

    suspend fun probeTts(
        synthesizer: SpeechSynthesizer?,
        timeoutMs: Long = TTS_TIMEOUT_MS,
    ): ProbeResult {
        if (synthesizer == null) return ProbeResult.Failed("请先配置语音合成")
        return runProbe(
            stage = "tts",
            timeoutMs = timeoutMs,
            timeoutNotice = ProviderFault.TTS_TIMEOUT,
            networkNotice = ProviderFault.TTS_NETWORK_FAILED,
            fallbackNotice = ProviderFault.TTS_FAILED,
        ) { startNs ->
            val receivedBytes = AtomicLong(0L)
            val res = synthesizer.synthesize(PROBE_TEXT) { chunk ->
                receivedBytes.addAndGet(chunk.size.toLong())
            }
            when (res) {
                TtsResult.Done -> {
                    if (receivedBytes.get() > 0L) {
                        ProbeResult.Ok(elapsedMsSince(startNs))
                    } else {
                        ProbeResult.Failed("语音合成未返回音频")
                    }
                }
                is TtsResult.Failed ->
                    ProbeResult.Failed(res.notice.ifBlank { ProviderFault.TTS_FAILED })
            }
        }
    }

    suspend fun probeAssessor(
        assessor: SpeechAssessor?,
        locale: String = DEFAULT_LOCALE,
        timeoutMs: Long = ASSESSOR_TIMEOUT_MS,
    ): ProbeResult {
        if (assessor == null) return ProbeResult.Failed("请先选择发音评测")
        val targetLocale = locale.ifBlank { DEFAULT_LOCALE }
        return runProbe(
            stage = "assessor",
            timeoutMs = timeoutMs,
            timeoutNotice = AssessFailure.Offline.notice,
            networkNotice = AssessFailure.Offline.notice,
            fallbackNotice = AssessFailure.Service.notice,
        ) { startNs ->
            val pcm = ByteArray(PROBE_PCM_BYTES)
            when (val res = assessor.assess(pcm, PROBE_TEXT, targetLocale)) {
                is AssessOutcome.Scored -> ProbeResult.Ok(elapsedMsSince(startNs))
                is AssessOutcome.Failed -> {
                    // 静音探针仅触发音频无效时，说明鉴权与端点均已通过服务端校验。
                    if (res.failure == AssessFailure.Audio) {
                        ProbeResult.Ok(elapsedMsSince(startNs))
                    } else {
                        ProbeResult.Failed(res.failure.notice)
                    }
                }
            }
        }
    }

    private suspend fun runProbe(
        stage: String,
        timeoutMs: Long,
        timeoutNotice: String,
        networkNotice: String,
        fallbackNotice: String,
        block: suspend (startNs: Long) -> ProbeResult,
    ): ProbeResult {
        val startNs = System.nanoTime()
        val result = try {
            withTimeout(timeoutMs.coerceAtLeast(1L)) { block(startNs) }
        } catch (_: TimeoutCancellationException) {
            coroutineContext.ensureActive()
            ProbeResult.Failed(timeoutNotice)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProbeResult.Failed(ProviderFault.classifyException(e, networkNotice, fallbackNotice))
        }
        when (result) {
            is ProbeResult.Ok -> DiagLog.i("Probe", "$stage ok ms=${result.latencyMs}")
            is ProbeResult.Failed -> DiagLog.w("Probe", "$stage fail notice=${result.notice}")
        }
        return result
    }

    private fun elapsedMsSince(startNs: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(0L)
}
