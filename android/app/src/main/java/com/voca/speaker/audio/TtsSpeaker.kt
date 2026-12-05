package com.voca.speaker.audio

import com.voca.speaker.data.hosted.HostedSpeechSynthesizer
import com.voca.speaker.data.speech.SpeechSynthesizerFactory
import com.voca.speaker.data.speech.TtsResult
import com.voca.speaker.domain.AppSettings

sealed interface TtsOutcome {
    data object Played : TtsOutcome
    data object Unconfigured : TtsOutcome
    data class Failed(val notice: String = "发音服务连接失败") : TtsOutcome
}

interface TtsSpeaker {
    suspend fun speak(text: String, onChunk: ((ByteArray) -> Unit)? = null): TtsOutcome
}

/**
 * 统一朗读入口：优先复用已启用的托管语音合成，否则走设置页配置的 [SpeechSynthesizer]，
 * 边收到 24kHz PCM 边推入播放器，绝不调用机械系统音，也不含任何供应商分支。
 */
class Tts(
    private val player: AudioPlayer,
    private val settings: () -> AppSettings,
    private val onHostedCredits: (Long) -> Unit = {},
) : TtsSpeaker {

    override suspend fun speak(text: String, onChunk: ((ByteArray) -> Unit)?): TtsOutcome {
        if (text.isBlank()) return TtsOutcome.Failed()
        val current = settings()
        val synth = if (current.hosted.ready) {
            HostedSpeechSynthesizer(
                baseUrl = current.hosted.normalizedBaseUrl,
                token = current.hosted.sessionToken,
                voice = current.hosted.resolvedVoice,
                onCredits = onHostedCredits,
            )
        } else {
            SpeechSynthesizerFactory.create(current.tts)
        } ?: return TtsOutcome.Unconfigured
        player.flush()
        player.beginSource()
        var receivedAudio = false
        val outcome = synth.synthesize(text) { pcm ->
            if (pcm.isNotEmpty()) {
                receivedAudio = true
                player.enqueue(pcm)
                onChunk?.invoke(pcm)
            }
        }
        return when (outcome) {
            TtsResult.Done -> if (receivedAudio) TtsOutcome.Played else TtsOutcome.Failed("语音合成返回为空")
            is TtsResult.Failed -> TtsOutcome.Failed(outcome.notice)
        }
    }
}
