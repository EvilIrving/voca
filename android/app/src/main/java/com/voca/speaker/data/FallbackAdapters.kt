package com.voca.speaker.data

import com.voca.speaker.data.analysis.AnalysisOutcome
import com.voca.speaker.data.analysis.DialogueMessage
import com.voca.speaker.data.analysis.DialogueOutcome
import com.voca.speaker.data.analysis.TurnAnalysis
import com.voca.speaker.data.analysis.TurnAnalyzer
import com.voca.speaker.data.speech.RecordedAudio
import com.voca.speaker.data.speech.SpeechSynthesizer
import com.voca.speaker.data.speech.SpeechTranscriber
import com.voca.speaker.data.speech.StreamingTtsSession
import com.voca.speaker.data.speech.TranscribeOutcome
import com.voca.speaker.data.speech.TtsResult
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

/**
 * 多供应商语音识别自动回退：按用户配置顺序逐家尝试，主路失败时无感切到备用供应商；
 * 空语音表示本轮未说清而非服务故障，协程取消表示用户主动打断，两者均不回退。
 */
class FallbackSpeechTranscriber(
    private val candidates: List<Pair<String, SpeechTranscriber>>,
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome {
        if (candidates.isEmpty()) return TranscribeOutcome.Failed(ProviderFault.ASR_FAILED)
        var lastFailure: TranscribeOutcome.Failed? = null
        for (index in candidates.indices) {
            val (label, transcriber) = candidates[index]
            val outcome = try {
                transcriber.transcribe(audio)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TranscribeOutcome.Failed(
                    ProviderFault.classifyException(e, ProviderFault.NETWORK_FAILED, ProviderFault.ASR_FAILED),
                )
            }
            when (outcome) {
                is TranscribeOutcome.Done,
                TranscribeOutcome.Empty,
                -> return outcome
                is TranscribeOutcome.Failed -> {
                    lastFailure = outcome
                    if (index + 1 < candidates.size) {
                        val next = candidates[index + 1]
                        DiagLog.w("ASR", "fallback from=$label to=${next.first} notice=${outcome.notice}")
                    }
                }
            }
        }
        return lastFailure ?: TranscribeOutcome.Failed(ProviderFault.ASR_FAILED)
    }
}

/**
 * 多供应商文本引擎自动回退：
 * 流式对话一旦吐出首个字符就锁定当前供应商，避免半句之后换模型把回复拼乱；
 * 尚未吐字前的失败以及非流式任务（分析、译文、取名、记忆）均按顺序回退到下一家。
 */
class FallbackTurnAnalyzer(
    private val candidates: List<Pair<String, TurnAnalyzer>>,
) : TurnAnalyzer {

    override suspend fun streamReply(
        systemPrompt: String,
        history: List<DialogueMessage>,
        onDelta: suspend (String) -> Unit,
    ): DialogueOutcome {
        if (candidates.isEmpty()) return DialogueOutcome.Failed(UNCONFIGURED_TEXT_NOTICE)
        var lastFailure: DialogueOutcome.Failed? = null
        for (index in candidates.indices) {
            val (label, analyzer) = candidates[index]
            var emitted = false
            val outcome = try {
                analyzer.streamReply(systemPrompt, history) { delta ->
                    if (delta.isNotEmpty()) emitted = true
                    onDelta(delta)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DialogueOutcome.Failed(
                    ProviderFault.classifyException(e, ProviderFault.NETWORK_FAILED, ProviderFault.CHAT_FAILED),
                )
            }
            when (outcome) {
                is DialogueOutcome.Done -> return outcome
                is DialogueOutcome.Failed -> {
                    // 界面与 TTS 已经开始消费正文时绝不重放，否则会产生前后拼接的错乱回复。
                    if (emitted) return outcome
                    lastFailure = outcome
                    if (index + 1 < candidates.size) {
                        val next = candidates[index + 1]
                        DiagLog.w(
                            "LLM",
                            "fallback op=streamReply from=$label to=${next.first} notice=${outcome.notice}",
                        )
                    }
                }
            }
        }
        return lastFailure ?: DialogueOutcome.Failed(UNCONFIGURED_TEXT_NOTICE)
    }

    override suspend fun analyze(text: String, turnId: String, context: String?): TurnAnalysis? =
        (analyzeOutcome(text, turnId, context) as? AnalysisOutcome.Done)?.analysis

    override suspend fun analyzeOutcome(text: String, turnId: String, context: String?): AnalysisOutcome {
        if (text.isBlank() || candidates.isEmpty()) return AnalysisOutcome.Failed("")
        var lastFailure: AnalysisOutcome.Failed? = null
        for (index in candidates.indices) {
            val (label, analyzer) = candidates[index]
            val outcome = try {
                analyzer.analyzeOutcome(text, turnId, context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AnalysisOutcome.Failed(ProviderFault.classifyException(e))
            }
            when (outcome) {
                is AnalysisOutcome.Done -> return outcome
                is AnalysisOutcome.Failed -> {
                    lastFailure = outcome
                    if (index + 1 < candidates.size) {
                        val next = candidates[index + 1]
                        DiagLog.w(
                            "LLM",
                            "fallback op=analyze from=$label to=${next.first} notice=${outcome.notice}",
                        )
                    }
                }
            }
        }
        return lastFailure ?: AnalysisOutcome.Failed("")
    }

    override suspend fun translate(text: String): String? {
        if (text.isBlank()) return null
        return tryNonNull("translate") { it.translate(text) }
    }

    override suspend fun name(transcript: String): String? {
        if (transcript.isBlank()) return null
        return tryNonNull("name") { it.name(transcript) }
    }

    override suspend fun memorize(memory: String, material: String): String? {
        if (material.isBlank()) return null
        return tryNonNull("memorize") { it.memorize(memory, material) }
    }

    private suspend fun tryNonNull(
        op: String,
        call: suspend (TurnAnalyzer) -> String?,
    ): String? {
        if (candidates.isEmpty()) return null
        for (index in candidates.indices) {
            val (label, analyzer) = candidates[index]
            val result = try {
                call(analyzer)?.takeIf { it.isNotBlank() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagLog.w("LLM", "$op failed provider=$label err=${e.message}")
                null
            }
            if (result != null) return result
            if (index + 1 < candidates.size) {
                val next = candidates[index + 1]
                DiagLog.w("LLM", "fallback op=$op from=$label to=${next.first}")
            }
        }
        return null
    }

    private companion object {
        const val UNCONFIGURED_TEXT_NOTICE = "未配置文本模型"
    }
}

/**
 * 多供应商语音合成自动回退：
 * 尚未送出任何音频块前主路失败即无感切到备用供应商；一旦开始出声则锁定当次音色，避免半句变声或重复起播。
 */
class FallbackSpeechSynthesizer(
    private val candidates: List<Pair<String, SpeechSynthesizer>>,
) : SpeechSynthesizer {

    override suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult {
        if (candidates.isEmpty()) return TtsResult.Failed(ProviderFault.TTS_FAILED)
        var lastFailure: TtsResult.Failed? = null
        for (index in candidates.indices) {
            val (label, synthesizer) = candidates[index]
            val emitted = AtomicBoolean(false)
            val outcome = try {
                synthesizer.synthesize(text) { chunk ->
                    if (chunk.isNotEmpty()) emitted.set(true)
                    onAudio(chunk)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TtsResult.Failed(
                    ProviderFault.classifyException(e, ProviderFault.TTS_NETWORK_FAILED, ProviderFault.TTS_FAILED),
                )
            }
            when (outcome) {
                TtsResult.Done -> return TtsResult.Done
                is TtsResult.Failed -> {
                    if (emitted.get()) return outcome
                    lastFailure = outcome
                    if (index + 1 < candidates.size) {
                        val next = candidates[index + 1]
                        DiagLog.w(
                            "TTS",
                            "fallback op=synthesize from=$label to=${next.first} notice=${outcome.notice}",
                        )
                    }
                }
            }
        }
        return lastFailure ?: TtsResult.Failed(ProviderFault.TTS_FAILED)
    }

    override fun openStream(onAudio: (ByteArray) -> Unit): StreamingTtsSession {
        if (candidates.isEmpty()) {
            return object : StreamingTtsSession {
                override suspend fun pushText(delta: String) = Unit
                override suspend fun finish(): TtsResult = TtsResult.Failed(ProviderFault.TTS_FAILED)
                override fun cancel() = Unit
            }
        }
        if (candidates.size == 1) {
            return candidates[0].second.openStream(onAudio)
        }

        val (primaryLabel, primarySynth) = candidates[0]
        val emitted = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        val primaryFailure = AtomicReference<TtsResult.Failed?>(null)
        val activeFallbackJob = AtomicReference<Job?>(null)
        val bufferLock = Any()
        val buffered = StringBuilder()

        val trackedOnAudio: (ByteArray) -> Unit = { chunk ->
            if (!cancelled.get()) {
                // 首块音频一落地即释放文本缓冲，既避免长流占内存也锁死后续不再回退。
                if (chunk.isNotEmpty() && emitted.compareAndSet(false, true)) {
                    synchronized(bufferLock) { buffered.setLength(0) }
                }
                onAudio(chunk)
            }
        }

        val primarySession: StreamingTtsSession? = try {
            primarySynth.openStream(trackedOnAudio)
        } catch (e: Exception) {
            primaryFailure.set(
                TtsResult.Failed(
                    ProviderFault.classifyException(e, ProviderFault.TTS_NETWORK_FAILED, ProviderFault.TTS_FAILED),
                ),
            )
            null
        }

        return object : StreamingTtsSession {
            override suspend fun pushText(delta: String) {
                if (cancelled.get()) return
                if (!emitted.get() && delta.isNotEmpty()) {
                    synchronized(bufferLock) {
                        if (!emitted.get()) buffered.append(delta)
                    }
                }
                val session = primarySession ?: return
                if (primaryFailure.get() != null) return
                try {
                    session.pushText(delta)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    primaryFailure.compareAndSet(
                        null,
                        TtsResult.Failed(
                            ProviderFault.classifyException(e, ProviderFault.TTS_NETWORK_FAILED, ProviderFault.TTS_FAILED),
                        ),
                    )
                    runCatching { session.cancel() }
                }
            }

            override suspend fun finish(): TtsResult {
                if (cancelled.get()) {
                    runCatching { primarySession?.cancel() }
                    return TtsResult.Done
                }
                val recordedFailure = primaryFailure.get()
                val primaryOutcome = if (recordedFailure != null || primarySession == null) {
                    recordedFailure ?: TtsResult.Failed(ProviderFault.TTS_FAILED)
                } else {
                    try {
                        primarySession.finish()
                    } catch (e: CancellationException) {
                        runCatching { primarySession.cancel() }
                        throw e
                    } catch (e: Exception) {
                        TtsResult.Failed(
                            ProviderFault.classifyException(e, ProviderFault.TTS_NETWORK_FAILED, ProviderFault.TTS_FAILED),
                        )
                    }
                }
                if (cancelled.get()) return TtsResult.Done
                val initialFailure = when (primaryOutcome) {
                    TtsResult.Done -> return TtsResult.Done
                    is TtsResult.Failed -> primaryOutcome
                }
                if (emitted.get()) return initialFailure

                val fullText = synchronized(bufferLock) {
                    val snapshot = buffered.toString()
                    buffered.setLength(0)
                    snapshot
                }
                if (fullText.isBlank()) return initialFailure

                var prevLabel = primaryLabel
                var lastFailure: TtsResult.Failed = initialFailure
                for (index in 1 until candidates.size) {
                    if (cancelled.get()) return TtsResult.Done
                    val (nextLabel, nextSynth) = candidates[index]
                    DiagLog.w(
                        "TTS",
                        "fallback op=openStream from=$prevLabel to=$nextLabel notice=${lastFailure.notice}",
                    )
                    val nextEmitted = AtomicBoolean(false)
                    val nextOnAudio: (ByteArray) -> Unit = { chunk ->
                        if (!cancelled.get()) {
                            if (chunk.isNotEmpty()) nextEmitted.set(true)
                            onAudio(chunk)
                        }
                    }
                    val outcome = runCancellableFallback(activeFallbackJob, cancelled) {
                        nextSynth.synthesize(fullText, nextOnAudio)
                    }
                    if (cancelled.get()) return TtsResult.Done
                    when (outcome) {
                        TtsResult.Done -> return TtsResult.Done
                        is TtsResult.Failed -> {
                            if (nextEmitted.get()) return outcome
                            lastFailure = outcome
                            prevLabel = nextLabel
                        }
                    }
                }
                return lastFailure
            }

            override fun cancel() {
                if (!cancelled.compareAndSet(false, true)) return
                synchronized(bufferLock) { buffered.setLength(0) }
                runCatching { primarySession?.cancel() }
                activeFallbackJob.getAndSet(null)?.cancel()
            }
        }
    }

    /** 把流式回退合成装进可独立取消的子协程，使外部 session.cancel() 能立即中断在途请求。 */
    private suspend fun runCancellableFallback(
        slot: AtomicReference<Job?>,
        cancelled: AtomicBoolean,
        block: suspend () -> TtsResult,
    ): TtsResult = coroutineScope {
        val deferred = async {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TtsResult.Failed(
                    ProviderFault.classifyException(e, ProviderFault.TTS_NETWORK_FAILED, ProviderFault.TTS_FAILED),
                )
            }
        }
        slot.set(deferred)
        if (cancelled.get()) deferred.cancel()
        try {
            deferred.await()
        } catch (e: CancellationException) {
            // 调用方协程自身被取消时必须继续上抛，只有显式 session.cancel() 才静默收口。
            coroutineContext.ensureActive()
            if (cancelled.get()) TtsResult.Done else throw e
        } finally {
            slot.compareAndSet(deferred, null)
        }
    }
}
