package com.voca.speaker.ui.chat

import android.content.Context
import android.os.SystemClock
import com.voca.speaker.AppContainer
import com.voca.speaker.audio.AudioPlayer
import com.voca.speaker.audio.ClipPlayer
import com.voca.speaker.audio.Tts
import com.voca.speaker.audio.TtsOutcome
import com.voca.speaker.audio.TurnAudioStore
import com.voca.speaker.audio.VoiceClip
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.Telemetry
import com.voca.speaker.data.speech.SpeechSynthesizer
import com.voca.speaker.data.speech.StreamingTtsSession
import com.voca.speaker.data.speech.TtsResult
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.ui.component.PlaybackState
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 正在伴随流式回复推进的一路语音合成句柄：文本流只负责投递字块、收口或取消。 */
class ActiveTtsStream internal constructor(
    val sessionId: Long,
    private val channel: Channel<String>?,
    private val job: Job?,
    private val onCancel: () -> Unit,
) {
    fun offer(delta: String) {
        channel?.trySend(delta)
    }

    suspend fun finishAndJoin() {
        channel?.close()
        job?.join()
    }

    fun cancel() {
        channel?.close()
        onCancel()
        job?.cancel()
    }
}

/**
 * 播放控制器：统一持有下行 PCM 播放器、试听播放器、单句朗读与流式语音合成会话，
 * 管理播放代次隔离、播完监测与本地轮次音频落盘，主 ViewModel 不再触碰音轨细节。
 */
class PlaybackController(
    private val scope: CoroutineScope,
    private val player: AudioPlayer,
    private val clipPlayer: ClipPlayer,
    private val turnAudio: TurnAudioStore,
    private val currentSettings: () -> AppSettings,
    private val showNotice: (String) -> Unit,
    private val onHostedCredits: (Long) -> Unit = {},
    private val acceptsTurn: (String) -> Boolean = { true },
    private val onPlayingChanged: () -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        container: AppContainer,
        currentSettings: () -> AppSettings,
        showNotice: (String) -> Unit,
        onHostedCredits: (Long) -> Unit = {},
        acceptsTurn: (String) -> Boolean = { true },
        onPlayingChanged: () -> Unit = {},
    ) : this(
        scope = scope,
        player = AudioPlayer(context),
        clipPlayer = ClipPlayer(),
        turnAudio = container.turnAudioStore,
        currentSettings = currentSettings,
        showNotice = showNotice,
        onHostedCredits = onHostedCredits,
        acceptsTurn = acceptsTurn,
        onPlayingChanged = onPlayingChanged,
        ioDispatcher = container.dispatchers.io,
    )

    /** 朗读入口统一走语音合成接口，供评测改写、生词卡与气泡重播共用。 */
    private val tts by lazy { Tts(player, currentSettings, onHostedCredits) }

    private val _playingTurnId = MutableStateFlow<String?>(null)
    val playingTurnId: StateFlow<String?> = _playingTurnId.asStateFlow()

    private val _playbackSessionId = MutableStateFlow(0L)
    val playbackSessionId: StateFlow<Long> = _playbackSessionId.asStateFlow()

    private val _voicePreview = MutableStateFlow<VoicePreview?>(null)
    val voicePreview: StateFlow<VoicePreview?> = _voicePreview.asStateFlow()

    private var audioTurnId: String? = null
    private var playbackWatchJob: Job? = null
    private var speakJob: Job? = null
    private var activeTtsSession: StreamingTtsSession? = null
    private var ttsStreamingTurnId: String? = null
    private var streamGen = 0L
    private var previewClip: VoiceClip? = null
    private var previewJob: Job? = null

    /** 已经落到文件的轮次，持久化时统一补齐 audioPath。 */
    private val recordedTurns = ConcurrentHashMap.newKeySet<String>()
    private val audioWrites = Channel<AudioChunk>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (chunk in audioWrites) {
                if (acceptsTurn(chunk.turnId)) turnAudio.append(chunk.turnId, chunk.pcm)
            }
        }
        scope.launch { turnAudio.prune() }
    }

    fun playbackState(streamingTurnId: String? = null): PlaybackState {
        val playing = _playingTurnId.value
        if (playing != null) {
            if (streamingTurnId != null && playing != streamingTurnId) return PlaybackState.Idle
            val snap = player.snapshot() ?: return PlaybackState.Idle
            val audioStreaming = streamingTurnId == playing || ttsStreamingTurnId == playing
            return PlaybackState(
                playedMs = snap.playedMs,
                enqueuedMs = snap.enqueuedMs,
                audioStreaming = audioStreaming,
                active = snap.active,
            )
        }
        if (streamingTurnId != null) {
            return PlaybackState(playedMs = 0L, enqueuedMs = 0L, audioStreaming = true, active = true)
        }
        return PlaybackState.Idle
    }

    /** 为流式文本回复建立并行的语音合成会话；未配置合成器或建流失败时返回空操作句柄不阻断文字流。 */
    fun startTtsStream(
        turnId: String,
        synthesizer: SpeechSynthesizer?,
        vendorLabel: String,
        startedAtMs: Long,
        onStreamClosed: () -> Unit,
    ): ActiveTtsStream {
        stopPlayback()
        val myGen = ++streamGen
        val playSession = ++_playbackSessionId.value
        if (synthesizer == null) {
            return ActiveTtsStream(sessionId = playSession, channel = null, job = null, onCancel = {})
        }

        val firstAudioLogged = AtomicBoolean(false)
        val ttsSession = runCatching {
            synthesizer.openStream { pcm ->
                if (firstAudioLogged.compareAndSet(false, true)) {
                    val firstAudioMs = SystemClock.elapsedRealtime() - startedAtMs
                    DiagLog.log("TTS", "firstAudio turn=$turnId ms=$firstAudioMs bytes=${pcm.size}")
                }
                scope.launch {
                    if (enqueueStreamPcm(turnId, myGen, pcm)) {
                        recordedTurns += turnId
                        audioWrites.trySend(AudioChunk(turnId, pcm))
                    }
                }
            }
        }.getOrNull() ?: return ActiveTtsStream(sessionId = playSession, channel = null, job = null, onCancel = {})

        val ttsChannel = Channel<String>(Channel.UNLIMITED)
        activeTtsSession = ttsSession
        ttsStreamingTurnId = turnId
        val ttsJob = scope.launch(ioDispatcher) {
            try {
                for (delta in ttsChannel) {
                    ttsSession.pushText(delta)
                }
                when (val ttsOutcome = ttsSession.finish()) {
                    TtsResult.Done -> {
                        val ttsMs = SystemClock.elapsedRealtime() - startedAtMs
                        DiagLog.log("TTS", "done turn=$turnId totalMs=$ttsMs")
                        Telemetry.recordTiming(stage = "tts", durationMs = ttsMs, ok = true, vendor = vendorLabel)
                    }
                    is TtsResult.Failed -> {
                        val ttsMs = SystemClock.elapsedRealtime() - startedAtMs
                        DiagLog.log("TTS", "fail turn=$turnId notice=${ttsOutcome.notice}")
                        Telemetry.recordTiming(
                            stage = "tts",
                            durationMs = ttsMs,
                            ok = false,
                            vendor = vendorLabel,
                            errorKind = "failed",
                        )
                        // 合成失败不抹文字，只浮一句归类提示，用户仍可读正文并点朗读。
                        scope.launch {
                            if (myGen == streamGen) showNotice(ttsOutcome.notice)
                        }
                    }
                }
            } catch (e: CancellationException) {
                ttsSession.cancel()
                throw e
            } catch (e: Exception) {
                val ttsMs = SystemClock.elapsedRealtime() - startedAtMs
                DiagLog.w("TTS", "stream failed", mapOf("turn" to turnId), e)
                Telemetry.recordTiming(
                    stage = "tts",
                    durationMs = ttsMs,
                    ok = false,
                    vendor = vendorLabel,
                    errorKind = e.javaClass.simpleName,
                )
                ttsSession.cancel()
            } finally {
                scope.launch {
                    if (activeTtsSession === ttsSession) activeTtsSession = null
                    if (ttsStreamingTurnId == turnId) ttsStreamingTurnId = null
                    onStreamClosed()
                    watchPlaybackFinish(turnId)
                }
            }
        }
        return ActiveTtsStream(
            sessionId = playSession,
            channel = ttsChannel,
            job = ttsJob,
            onCancel = {
                // 只在仍是当前代次时递增，防止上一轮回复被新回复顶掉后误杀新回复的音频。
                if (streamGen == myGen) streamGen += 1
                ttsSession.cancel()
                if (activeTtsSession === ttsSession) activeTtsSession = null
                if (ttsStreamingTurnId == turnId) ttsStreamingTurnId = null
            },
        )
    }

    /**
     * 气泡朗读与评测原文复听共用：本轮已有本地 24kHz 录音直接播录音；
     * 助手消息若当时合成失败未落盘，现场调用 TTS 合成边播边落盘，且随时可被停止或新一轮覆盖。
     */
    fun playTurnAudio(turn: Turn, onSynthesized: (String) -> Unit = {}) {
        stopPlayback()
        speakJob = scope.launch {
            val pcm = turnAudio.read(turn.id)
            if (pcm != null) {
                startLocalPlayback(turn.id, pcm)
            } else if (turn.speaker == Speaker.User) {
                showNotice(NOTICE_NO_SAVED_AUDIO)
            } else {
                synthesizeAndPlay(turn, onSynthesized)
            }
        }
    }

    fun playLocalTurn(turnId: String, pcm: ByteArray) {
        if (pcm.isEmpty()) return
        stopPlayback()
        startLocalPlayback(turnId, pcm)
    }

    fun speakCard(card: VocabCard) {
        val text = card.example.trim().ifEmpty { card.word.trim() }
        speakText(text)
    }

    fun speakText(text: String) {
        if (text.isBlank()) return
        stopPlayback()
        val settings = currentSettings()
        DiagLog.log("PLAY", "speak tts=${ttsVendorLabelOf(settings)} voice=${ttsVoiceLabelOf(settings)} chars=${text.length}")
        speakJob = scope.launch {
            when (val outcome = tts.speak(text)) {
                TtsOutcome.Played -> Unit
                TtsOutcome.Unconfigured -> showNotice(TtsUnconfigured)
                is TtsOutcome.Failed -> showNotice(outcome.notice)
            }
        }
    }

    fun showPreview(clip: VoiceClip) {
        previewJob?.cancel()
        previewJob = null
        clipPlayer.release()
        previewClip = clip
        _voicePreview.value = VoicePreview(clip.waveform, clip.durationMs, 0f, false)
    }

    fun togglePreview() {
        val preview = _voicePreview.value ?: return
        val clip = previewClip ?: return
        if (preview.playing) {
            clipPlayer.pause()
            previewJob?.cancel()
            previewJob = null
            _voicePreview.value = preview.copy(playing = false, progress = clipPlayer.progress())
            return
        }
        previewJob?.cancel()
        previewJob = scope.launch {
            if (!clipPlayer.prepare(clip.path)) return@launch
            if (previewClip !== clip || !clipPlayer.start()) return@launch
            _voicePreview.value = (_voicePreview.value ?: preview).copy(playing = true)
            while (isActive) {
                delay(PreviewTickMs)
                val progress = clipPlayer.progress()
                val playing = clipPlayer.isPlaying()
                _voicePreview.value = _voicePreview.value?.copy(progress = progress, playing = playing)
                if (!playing) break
            }
        }
    }

    /** 预留拖动进度更新入口：当前底层试听器只支持从头播与暂停，先把展示进度钳制在合法区间。 */
    fun seekPreview(progress: Float) {
        val clamped = progress.coerceIn(0f, 1f)
        _voicePreview.update { it?.copy(progress = clamped) }
    }

    fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        clipPlayer.release()
        previewClip = null
        _voicePreview.value = null
    }

    fun cancelActiveTtsStream() {
        streamGen += 1
        activeTtsSession?.cancel()
        activeTtsSession = null
        ttsStreamingTurnId = null
    }

    fun stopPlayback() {
        cancelActiveTtsStream()
        speakJob?.cancel()
        speakJob = null
        playbackWatchJob?.cancel()
        playbackWatchJob = null
        audioTurnId = null
        setPlayingTurn(null)
        player.flush()
    }

    fun stopAll() {
        stopPlayback()
        stopPreview()
        player.stop()
    }

    fun release() {
        audioWrites.close()
        stopAll()
    }

    suspend fun writeTurnAudio(turnId: String, pcm24k: ByteArray): String? =
        turnAudio.write(turnId, pcm24k)?.also { recordedTurns += turnId }

    fun resolveAudioPath(turn: Turn): String? =
        if (turn.audioPath == null && turn.id in recordedTurns) turnAudio.path(turn.id) else turn.audioPath

    fun fillAudioPaths(turns: List<Turn>, sessionId: String): Pair<List<Turn>, List<Turn>> {
        val pending = turns.filter { it.audioPath == null && it.id in recordedTurns }.mapTo(HashSet()) { it.id }
        if (pending.isEmpty()) return turns to emptyList()
        val updated = turns.map { turn ->
            if (turn.id in pending) {
                turn.copy(audioPath = turnAudio.path(turn.id), sessionId = turn.sessionId ?: sessionId)
            } else {
                turn
            }
        }
        return updated to updated.filter { it.id in pending }
    }

    fun clearRecordedTurns() {
        recordedTurns.clear()
    }

    fun forgetTurnAudio(turnId: String) {
        recordedTurns -= turnId
        scope.launch { turnAudio.delete(turnId) }
    }

    private fun startLocalPlayback(turnId: String, pcm: ByteArray) {
        val sid = ++_playbackSessionId.value
        audioTurnId = turnId
        player.beginSource()
        player.enqueue(pcm)
        setPlayingTurn(turnId)
        DiagLog.log("PLAY", "cached turn=$turnId session=$sid ms=${pcm.size / 48}")
        watchPlaybackFinish(turnId)
    }

    private suspend fun synthesizeAndPlay(turn: Turn, onSynthesized: (String) -> Unit) {
        val sid = ++_playbackSessionId.value
        val cached = ByteArrayOutputStream()
        val settings = currentSettings()
        ttsStreamingTurnId = turn.id
        setPlayingTurn(turn.id)
        DiagLog.log(
            "PLAY",
            "synth turn=${turn.id} session=$sid tts=${ttsVendorLabelOf(settings)} voice=${ttsVoiceLabelOf(settings)} chars=${turn.text.length}",
        )
        val outcome = try {
            tts.speak(turn.text) { chunk -> cached.write(chunk) }
        } finally {
            if (ttsStreamingTurnId == turn.id) ttsStreamingTurnId = null
        }
        when (outcome) {
            TtsOutcome.Played -> {
                val bytes = cached.toByteArray()
                if (bytes.isNotEmpty()) {
                    turnAudio.write(turn.id, bytes)
                    recordedTurns += turn.id
                    onSynthesized(turn.id)
                }
                watchPlaybackFinish(turn.id)
            }
            TtsOutcome.Unconfigured -> {
                if (_playingTurnId.value == turn.id) setPlayingTurn(null)
                showNotice(TtsUnconfigured)
            }
            is TtsOutcome.Failed -> {
                if (_playingTurnId.value == turn.id) setPlayingTurn(null)
                showNotice(outcome.notice)
            }
        }
    }

    private fun enqueueStreamPcm(turnId: String, gen: Long, pcm: ByteArray): Boolean {
        if (gen != streamGen || pcm.isEmpty() || !acceptsTurn(turnId)) return false
        if (turnId != audioTurnId) {
            audioTurnId = turnId
            player.beginSource()
        }
        player.enqueue(pcm)
        setPlayingTurn(turnId)
        return true
    }

    /** TTS 推流结束后监控播放头，播完或硬件播放头停住即收口播放态，回到 Idle。 */
    private fun watchPlaybackFinish(turnId: String) {
        if (_playingTurnId.value != turnId) return
        playbackWatchJob?.cancel()
        playbackWatchJob = scope.launch {
            var lastPlayedMs = -1L
            var stalledMs = 0L
            while (isActive && _playingTurnId.value == turnId) {
                if (ttsStreamingTurnId == turnId) {
                    stalledMs = 0L
                    delay(PlaybackWatchMs)
                    continue
                }
                val snap = player.snapshot()
                if (snap == null || (snap.enqueuedMs > 0L && snap.playedMs >= snap.enqueuedMs - 20L)) break
                if (snap.playedMs == lastPlayedMs) {
                    stalledMs += PlaybackWatchMs
                    if (stalledMs >= PlaybackStallMs) break
                } else {
                    lastPlayedMs = snap.playedMs
                    stalledMs = 0L
                }
                delay(PlaybackWatchMs)
            }
            if (_playingTurnId.value == turnId && ttsStreamingTurnId != turnId) {
                setPlayingTurn(null)
            }
        }
    }

    private fun setPlayingTurn(turnId: String?) {
        if (_playingTurnId.value == turnId) return
        _playingTurnId.value = turnId
        onPlayingChanged()
    }

    private companion object {
        const val PreviewTickMs = 80L
        const val PlaybackWatchMs = 100L
        const val PlaybackStallMs = 600L
        const val NOTICE_NO_SAVED_AUDIO = "这一轮没有保存录音"
    }
}

internal class AudioChunk(val turnId: String, val pcm: ByteArray)

internal class AudioGate {
    private val deleted = mutableSetOf<String>()
    fun delete(turnId: String) { deleted += turnId }
    fun accepts(turnId: String): Boolean = turnId !in deleted
    fun reset() = deleted.clear()
}

internal const val TtsUnconfigured = "请先在设置中配置语音合成"
