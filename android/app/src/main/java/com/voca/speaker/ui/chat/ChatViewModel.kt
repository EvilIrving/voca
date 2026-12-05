package com.voca.speaker.ui.chat

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import com.voca.speaker.BuildConfig
import com.voca.speaker.audio.AudioPlayer
import com.voca.speaker.audio.ClipPlayer
import com.voca.speaker.audio.Pcm
import com.voca.speaker.audio.SileroVad
import com.voca.speaker.audio.Tts
import com.voca.speaker.audio.TtsOutcome
import com.voca.speaker.audio.TurnAudioStore
import com.voca.speaker.audio.VoiceClip
import com.voca.speaker.audio.VoiceRecorder
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.SeedContent
import com.voca.speaker.data.SessionRecord
import com.voca.speaker.data.SessionStore
import com.voca.speaker.data.analysis.DialogueMessage
import com.voca.speaker.data.analysis.DialogueOutcome
import com.voca.speaker.data.analysis.ModelCatalog
import com.voca.speaker.data.analysis.ModelCatalogStore
import com.voca.speaker.data.analysis.TextModel
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.data.analysis.TextProviderCatalog
import com.voca.speaker.data.analysis.TurnAnalyzer
import com.voca.speaker.data.analysis.TurnAnalyzerFactory
import com.voca.speaker.data.analysis.authSpec
import com.voca.speaker.data.assessor.SpeechAssessor
import com.voca.speaker.data.assessor.assessorOf
import com.voca.speaker.data.hosted.HostedAccountClient
import com.voca.speaker.data.hosted.HostedResult
import com.voca.speaker.data.hosted.HostedSpeechAssessor
import com.voca.speaker.data.hosted.HostedSpeechSynthesizer
import com.voca.speaker.data.hosted.HostedSpeechTranscriber
import com.voca.speaker.data.hosted.hostedTurnAnalyzer
import com.voca.speaker.data.db.MIGRATION_1_2
import com.voca.speaker.data.db.MIGRATION_2_3
import com.voca.speaker.data.db.MIGRATION_3_4
import com.voca.speaker.data.db.MIGRATION_4_5
import com.voca.speaker.data.db.MIGRATION_5_6
import com.voca.speaker.data.db.MIGRATION_6_7
import com.voca.speaker.data.db.MIGRATION_7_8
import com.voca.speaker.data.db.MIGRATION_8_9
import com.voca.speaker.data.db.VocaDatabase
import com.voca.speaker.data.settings.SettingsProjection
import com.voca.speaker.data.settings.SettingsStore
import com.voca.speaker.data.speech.RecordedAudio
import com.voca.speaker.data.speech.SpeechSynthesizer
import com.voca.speaker.data.speech.SpeechSynthesizerFactory
import com.voca.speaker.data.speech.SpeechTranscriber
import com.voca.speaker.data.speech.SpeechTranscriberFactory
import com.voca.speaker.data.speech.StreamingTtsSession
import com.voca.speaker.data.speech.TranscribeOutcome
import com.voca.speaker.data.speech.TtsResult
import com.voca.speaker.data.startOfLocalDay
import com.voca.speaker.domain.AnalysisSettings
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.CaptureFailure
import com.voca.speaker.domain.CheckInWeeks
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.ProviderLine
import com.voca.speaker.domain.Review
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.SpeechGate
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.TurnEffect
import com.voca.speaker.domain.TurnEvent
import com.voca.speaker.domain.TurnFlow
import com.voca.speaker.domain.TurnFlowState
import com.voca.speaker.domain.TurnPhase
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.domain.checkInWeeks
import com.voca.speaker.domain.checkInWindowStart
import com.voca.speaker.domain.dailyMemoryMaterial
import com.voca.speaker.domain.stampArrival
import com.voca.speaker.domain.systemPromptOf
import com.voca.speaker.domain.transcriptLine
import com.voca.speaker.ui.component.PlaybackState
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 界面可见的五档对话运行态，取代不透明的连接灯。 */
enum class ChatPhase { Idle, Recording, Transcribing, Thinking, Speaking }

@Immutable
data class ChatState(
    val turns: List<Turn>,
    val hint: String? = null,
    val phase: ChatPhase = ChatPhase.Idle,
    val notice: String? = null,
    /** 顶栏中段显示的会话名：新的一段不显示，接着聊某条历史会话时显示那条的名字。 */
    val sessionName: String? = null,
    /** 正在接着聊的那条历史会话；null 表示屏幕上就是手上新的一段。 */
    val sessionId: String? = null,
    /** 正在流式吐字的那一轮助手消息，界面只对它起播流式文字动画。 */
    val streamingTurnId: String? = null,
    /** 最近一轮回复失败的用户轮 id：界面在该用户气泡下方提供单点「重试回复」。 */
    val failedReplyTurnId: String? = null,
) {
    val recording: Boolean get() = phase == ChatPhase.Recording
    val round: Int get() = turns.count { it.speaker == Speaker.User && it.text.isNotBlank() }
}

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val recorder = VoiceRecorder(viewModelScope)
    private val clipPlayer = ClipPlayer()
    private val player = AudioPlayer(application)
    private val settingsStore = SettingsStore(application)
    private val hostedClient = HostedAccountClient()
    private val store = SessionStore(application)
    private val turnAudio = TurnAudioStore(application)

    /** 模型清单的缓存与拉取，和会话库共用 voca.db。 */
    private val catalogs by lazy {
        ModelCatalogStore(
            Room.databaseBuilder(application, VocaDatabase::class.java, "voca.db")
                .addMigrations(
                    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                    MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9,
                )
                .build()
                .modelCatalogs(),
        )
    }

    /** 朗读入口统一走语音合成接口，供评测改写、生词卡与气泡重播共用。 */
    private val tts by lazy { Tts(player, { settingsStore.settings.value }, ::onHostedCredits) }

    val settings: StateFlow<AppSettings> = settingsStore.settings
    val defaultPrompt: String get() = settingsStore.defaultPrompt
    val defaultMemory: String get() = SeedContent.DefaultMemory

    private val _hostedBusy = MutableStateFlow(false)
    val hostedBusy: StateFlow<Boolean> = _hostedBusy.asStateFlow()

    private val _state = MutableStateFlow(ChatState(turns = emptyList()))
    val state: StateFlow<ChatState> = _state.asStateFlow()

    /** 正在流式吐字那一轮的独立文本流，32ms 一拍只重组末尾气泡。 */
    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    /** 播放器正在播哪一轮的声音（流式回复或点击重播）。 */
    private val _playingTurnId = MutableStateFlow<String?>(null)
    val playingTurnId: StateFlow<String?> = _playingTurnId.asStateFlow()
    private val _playbackSessionId = MutableStateFlow(0L)
    val playbackSessionId: StateFlow<Long> = _playbackSessionId.asStateFlow()
    private var audioTurnId: String? = null
    private var playbackWatchJob: Job? = null

    fun playbackState(): PlaybackState {
        val streaming = _state.value.streamingTurnId
        val playing = _playingTurnId.value
        if (playing != null) {
            if (streaming != null && playing != streaming) return PlaybackState.Idle
            val snap = player.snapshot() ?: return PlaybackState.Idle
            val audioStreaming = streaming == playing || ttsStreamingTurnId == playing
            return PlaybackState(
                playedMs = snap.playedMs,
                enqueuedMs = snap.enqueuedMs,
                audioStreaming = audioStreaming,
                active = snap.active,
            )
        }
        if (streaming != null) {
            return PlaybackState(playedMs = 0L, enqueuedMs = 0L, audioStreaming = true, active = true)
        }
        return PlaybackState.Idle
    }

    private val _lastSession = MutableStateFlow<SessionRecord?>(null)
    val lastSession: StateFlow<SessionRecord?> = _lastSession.asStateFlow()

    private val _sessions = MutableStateFlow<List<SessionRecord>>(emptyList())
    val sessions: StateFlow<List<SessionRecord>> = _sessions.asStateFlow()

    private val _checkIn = MutableStateFlow(checkInWeeks(emptyList(), System.currentTimeMillis()))
    val checkIn: StateFlow<CheckInWeeks> = _checkIn.asStateFlow()

    private val levelBuffer = FloatArray(BarCount)
    val levels: FloatArray get() = levelBuffer

    private val _levelFrame = MutableStateFlow(0L)
    val levelFrame: StateFlow<Long> = _levelFrame.asStateFlow()

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    private val _voicePreview = MutableStateFlow<VoicePreview?>(null)
    val voicePreview: StateFlow<VoicePreview?> = _voicePreview.asStateFlow()
    private var previewClip: VoiceClip? = null
    private var previewJob: Job? = null

    private val _vocab = MutableStateFlow<List<VocabCard>>(emptyList())
    val vocab: StateFlow<List<VocabCard>> = _vocab.asStateFlow()

    private val _providers = MutableStateFlow<List<ProviderLine>>(emptyList())
    val providers: StateFlow<List<ProviderLine>> = _providers.asStateFlow()

    private val _textProviders = MutableStateFlow(TextProviderCatalog.all)
    val textProviders: StateFlow<List<TextProvider>> = _textProviders.asStateFlow()

    private val events = Channel<TurnEvent>(Channel.UNLIMITED)
    private val transcript = TranscriptBuffer()
    private var transcriptFlush: Job? = null
    private var flow = TurnFlowState()
    private var notice: String? = null
    private var noticeId = 0L
    private var noticeJob: Job? = null

    private val ledger = SessionLedger()
    private var turnSeq = 0L
    private var plan = SegmentPlan(settingsStore.settings.value.prompt)
    private val memory = MemoryLedger(persist = { store.saveMemory(it) })
    val memoryText: StateFlow<String> = memory.text

    private var timerJob: Job? = null
    private var retryCaptureJob: Job? = null
    private var holdJob: Job? = null
    private var finishRecordJob: Job? = null
    private var transcribeJob: Job? = null
    private var replyJob: Job? = null
    private var speakJob: Job? = null
    private var activeTtsSession: StreamingTtsSession? = null
    private var ttsStreamingTurnId: String? = null
    private var replyGen = 0L
    private var pendingRecording: PendingRecording? = null

    private var continuing: SessionRecord? = null
    private var resumeJob: Job? = null
    private var startedAt = 0L
    private val turnVocab = mutableMapOf<String, List<VocabCard>>()

    private val sessionId: String get() = ledger.current.id

    /** 已经落到文件的轮次，持久化时补齐 audioPath。 */
    private val recordedTurns = mutableSetOf<String>()
    private val audioWrites = Channel<AudioChunk>(Channel.UNLIMITED)
    private val audio = AudioGate()

    private val vad = SileroVad {
        getApplication<Application>().assets.open(SileroVad.AssetName).readBytes()
    }

    private val uplinkLock = Any()
    private val uplink = ByteArrayOutputStream()
    private val turnUplinks = TurnUplinkCache()

    init {
        DiagLog.init(application)
        viewModelScope.launch(Dispatchers.Default) { runCatching { vad.warmUp() } }
        viewModelScope.launch {
            for (event in events) {
                if (event is TurnEvent.AssistantDelta) {
                    transcript.hold(event.delta, event.echoTurnId)?.let { handle(it) }
                    paceTranscript()
                } else {
                    transcript.drain()?.let { handle(it) }
                    handle(event)
                }
            }
        }
        viewModelScope.launch {
            for (chunk in audioWrites) {
                if (audio.accepts(chunk.turnId)) turnAudio.append(chunk.turnId, chunk.pcm)
            }
        }
        viewModelScope.launch {
            _vocab.value = store.loadVocab()
            refreshProviders()
            publishCachedModels()
            val record = runCatching { store.globalMemoryRecord() }.getOrNull()
            memory.seedWith(record?.text ?: SeedContent.DefaultMemory)
            if (record != null) {
                val now = System.currentTimeMillis()
                viewModelScope.launch {
                    runCatching {
                        memory.refreshDaily(
                            lastUpdatedAt = record.updatedAt,
                            todayStart = startOfLocalDay(now),
                            materialProvider = {
                                dailyMemoryMaterial(store.turnsSince(record.updatedAt + 1, now))
                            },
                            rewrite = { current, material -> analyzer().memorize(current, material) },
                        )
                    }
                }
            }
        }
        viewModelScope.launch { turnAudio.prune() }
        viewModelScope.launch { backfillSessionNames() }
        listenSettings()
        watchIdle()
    }

    private fun listenSettings() {
        viewModelScope.launch {
            var previous = settingsStore.settings.value
            settingsStore.settings.drop(1).collect { next ->
                if (previous.prompt != next.prompt) {
                    plan = plan.resuming(next.prompt)
                }
                previous = next
            }
        }
    }

    private fun dispatch(event: TurnEvent) {
        ledger.touch()
        events.trySend(event)
    }

    private fun paceTranscript() {
        if (transcriptFlush?.isActive == true) return
        transcriptFlush = viewModelScope.launch {
            delay(TranscriptWindowMs)
            transcript.drain()?.let { handle(it) }
        }
    }

    private suspend fun handle(event: TurnEvent) {
        val reduction = TurnFlow.reduce(flow, event, nextTurnId = ::newTurnId)
        flow = reduction.state.copy(turns = reduction.state.turns.stampArrival(::nextTurnSeq))
        applyEffects(reduction.effects)
        if (event is TurnEvent.ReplyComplete || event is TurnEvent.StopResponding || event is TurnEvent.PressStart) {
            attachAudioPaths()
        }
        project()
    }

    private fun applyEffects(effects: List<TurnEffect>) {
        effects.forEach { effect ->
            when (effect) {
                is TurnEffect.StartCapture -> beginCaptureOrRetry()

                TurnEffect.AbortCapture -> {
                    retryCaptureJob?.cancel()
                    retryCaptureJob = null
                    holdJob?.cancel()
                    holdJob = null
                    stopCaptureTimers()
                    recorder.cancel()
                    dropUplink()
                    pendingRecording = null
                }

                is TurnEffect.Transcribe -> launchTranscription(effect.turnId)

                is TurnEffect.RequestReply -> launchReply(effect.userTurnId, effect.echoTurnId)

                TurnEffect.CancelInFlight -> cancelInFlightNetwork()

                TurnEffect.StopPlayback -> stopPlaybackNow()

                is TurnEffect.Persist -> {
                    val turn = flow.turns.firstOrNull { it.id == effect.turn.id } ?: effect.turn
                    val path = if (turn.audioPath == null && turn.id in recordedTurns) {
                        turnAudio.path(turn.id)
                    } else {
                        turn.audioPath
                    }
                    val toSave = if (turn.sessionId == null) {
                        turn.copy(sessionId = sessionId, audioPath = path)
                    } else {
                        turn.copy(audioPath = path)
                    }
                    viewModelScope.launch { store.saveTurn(toSave) }
                }

                is TurnEffect.Delete -> purgeTurn(effect.turnId)

                is TurnEffect.Analyze -> launchAnalysis(effect.turnId, effect.text)

                is TurnEffect.LearnVocab -> {
                    turnVocab[effect.turnId] = effect.cards
                    mergeVocab(effect.cards)
                    viewModelScope.launch { store.recordVocab(effect.cards) }
                }

                is TurnEffect.Notify -> showNotice(effect.message)
            }
        }
    }

    private fun stopCaptureTimers() {
        timerJob?.cancel()
        timerJob = null
        stopPreview()
        java.util.Arrays.fill(levelBuffer, 0f)
        _levelFrame.value += 1
    }

    private fun cancelInFlightNetwork() {
        replyGen += 1
        finishRecordJob?.cancel()
        finishRecordJob = null
        transcribeJob?.cancel()
        transcribeJob = null
        replyJob?.cancel()
        replyJob = null
        activeTtsSession?.cancel()
        activeTtsSession = null
        ttsStreamingTurnId = null
        pendingRecording = null
    }

    private fun stopPlaybackNow() {
        replyGen += 1
        speakJob?.cancel()
        speakJob = null
        playbackWatchJob?.cancel()
        playbackWatchJob = null
        audioTurnId = null
        _playingTurnId.value = null
        player.flush()
    }

    /** 上一轮句柄刚释放时设备可能短暂占用，重试一次再判失败，避免快速连按时按下去没反应。 */
    private fun beginCaptureOrRetry() {
        retryCaptureJob?.cancel()
        retryCaptureJob = null
        if (tryStartCapture()) return
        retryCaptureJob = viewModelScope.launch {
            delay(180)
            if (flow.phase !is TurnPhase.Recording) return@launch
            if (!tryStartCapture()) {
                dispatch(TurnEvent.CaptureFailed(recorder.lastFailure ?: CaptureFailure.Busy))
            }
        }
    }

    private fun tryStartCapture(): Boolean {
        dropUplink()
        val started = recorder.start(
            getApplication<Application>().cacheDir,
            onFrame = { frame -> appendUplink(frame) },
            onLevel = ::pushLevel,
            onInterrupted = { cause -> dispatch(TurnEvent.CaptureFailed(cause)) },
        )
        if (started) {
            startedAt = SystemClock.elapsedRealtime()
            _elapsedMs.value = 0L
            startTimer()
        }
        return started
    }

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (isActive) {
                _elapsedMs.value = SystemClock.elapsedRealtime() - startedAt
                delay(80)
            }
        }
    }

    private fun launchTranscription(userTurnId: String) {
        val recording = pendingRecording?.takeIf { it.turnId == userTurnId }
        pendingRecording = null
        if (recording == null || (recording.pcm16k.isEmpty() && recording.oggOpus == null)) {
            dispatch(TurnEvent.TranscribeFailed(userTurnId, NoSpeech))
            return
        }
        val transcriber = transcriberOf(settingsStore.settings.value)
        if (transcriber == null) {
            dispatch(TurnEvent.TranscribeFailed(userTurnId, FillAsrKey))
            return
        }
        transcribeJob?.cancel()
        transcribeJob = viewModelScope.launch {
            // 保存用户 24kHz PCM 与 16kHz 评测音频与云端转写并行执行，不拖慢首字延迟。
            turnUplinks.put(userTurnId, recording.pcm16k)
            val saveUserAudio = async(Dispatchers.IO) {
                val pcm24k = Pcm.uplinkBytesToDownlink(recording.pcm16k)
                turnAudio.write(userTurnId, pcm24k)
            }
            val asrStart = SystemClock.elapsedRealtime()
            val asrMode = if (settingsStore.settings.value.hosted.ready) "hosted" else settingsStore.settings.value.asr.provider?.key ?: "none"
            DiagLog.log("ASR", "start turn=$userTurnId vendor=$asrMode ogg=${recording.oggOpus?.size ?: 0} pcm=${recording.pcm16k.size}")
            val outcome = transcriber.transcribe(RecordedAudio(recording.pcm16k, recording.oggOpus))
            val asrMs = SystemClock.elapsedRealtime() - asrStart
            val userAudioPath = saveUserAudio.await()
            if (userAudioPath != null) recordedTurns += userTurnId

            when (outcome) {
                is TranscribeOutcome.Done -> {
                    DiagLog.log("ASR", "done turn=$userTurnId ms=$asrMs chars=${outcome.text.length}")
                    dispatch(
                        TurnEvent.Transcribed(
                            userTurnId = userTurnId,
                            text = outcome.text,
                            audioPath = userAudioPath,
                            durationMs = recording.durationMs,
                        ),
                    )
                }

                TranscribeOutcome.Empty -> {
                    DiagLog.log("ASR", "empty turn=$userTurnId ms=$asrMs")
                    dispatch(TurnEvent.TranscribeFailed(userTurnId, "没有听清，请重说"))
                }

                is TranscribeOutcome.Failed -> {
                    DiagLog.log("ASR", "fail turn=$userTurnId ms=$asrMs notice=${outcome.notice}")
                    dispatch(TurnEvent.TranscribeFailed(userTurnId, outcome.notice))
                }
            }
        }
    }

    /**
     * 流式对话回复 + 实时语音合成并行协同：
     * 1. LLM SSE 逐块推入状态机更新字幕，同时无阻塞投递给 TTS 通道实现边出字边出声；
     * 2. TTS 失败绝不取消或打断 LLM 文本流，助手气泡完整保留且支持随时点击朗读；
     * 3. LLM 失败立即取消 TTS 并保留用户气泡，供用户单点「重试回复」。
     */
    private fun launchReply(userTurnId: String?, echoTurnId: String) {
        replyJob?.cancel()
        activeTtsSession?.cancel()
        activeTtsSession = null
        ttsStreamingTurnId = null

        val currentSettings = settingsStore.settings.value
        if (!currentSettings.hosted.ready && !currentSettings.analysis.active.ready) {
            dispatch(TurnEvent.ReplyFailed(userTurnId, echoTurnId, FillTextKey))
            return
        }

        val systemPrompt = systemPromptOf(plan.prompt, memory.text.value)
        val history = dialogueHistoryUpTo(flow.turns, userTurnId)
        val synthesizer = synthesizerOf(currentSettings)
        stopPlaybackNow()
        val myGen = ++replyGen
        val playSession = ++_playbackSessionId.value
        val replyStart = SystemClock.elapsedRealtime()
        var firstDeltaMs = -1L
        var firstAudioMs = -1L
        val llmMode = if (currentSettings.hosted.ready) "hosted" else "${currentSettings.analysis.provider}/${currentSettings.analysis.model}"
        val ttsMode = if (currentSettings.hosted.ready) "hosted" else currentSettings.tts.provider?.key ?: "none"
        DiagLog.log("LLM", "start turn=$echoTurnId session=$playSession llm=$llmMode tts=$ttsMode history=${history.size}")

        replyJob = viewModelScope.launch {
            val engine = analyzer()
            val ttsChannel = Channel<String>(Channel.UNLIMITED)
            var ttsSession: StreamingTtsSession? = null
            var ttsJob: Job? = null

            if (synthesizer != null) {
                ttsSession = runCatching {
                    synthesizer.openStream { pcm ->
                        if (firstAudioMs < 0L) {
                            firstAudioMs = SystemClock.elapsedRealtime() - replyStart
                            DiagLog.log("TTS", "firstAudio turn=$echoTurnId ms=$firstAudioMs bytes=${pcm.size}")
                        }
                        viewModelScope.launch { enqueueEchoAudio(echoTurnId, myGen, pcm) }
                    }
                }.getOrNull()
                if (ttsSession != null) {
                    activeTtsSession = ttsSession
                    ttsStreamingTurnId = echoTurnId
                    val sessionRef = ttsSession
                    ttsJob = launch(Dispatchers.IO) {
                        try {
                            for (delta in ttsChannel) {
                                sessionRef.pushText(delta)
                            }
                            when (val ttsOutcome = sessionRef.finish()) {
                                TtsResult.Done -> {
                                    DiagLog.log("TTS", "done turn=$echoTurnId totalMs=${SystemClock.elapsedRealtime() - replyStart}")
                                }
                                is TtsResult.Failed -> {
                                    DiagLog.log("TTS", "fail turn=$echoTurnId notice=${ttsOutcome.notice}")
                                    // 合成失败不抹文字，只浮一句归类提示，用户仍可读正文并点朗读。
                                    viewModelScope.launch {
                                        if (myGen == replyGen) showNotice(ttsOutcome.notice)
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            sessionRef.cancel()
                            throw e
                        } catch (e: Exception) {
                            Log.w(Tag, "tts stream failed: ${e.message}")
                            DiagLog.log("TTS", "exception turn=$echoTurnId err=${e.message}")
                            sessionRef.cancel()
                        } finally {
                            viewModelScope.launch {
                                if (activeTtsSession === sessionRef) activeTtsSession = null
                                if (ttsStreamingTurnId == echoTurnId) ttsStreamingTurnId = null
                                attachAudioPaths()
                                watchPlaybackFinish(echoTurnId)
                            }
                        }
                    }
                }
            }

            val outcome = try {
                engine.streamReply(systemPrompt, history) { delta ->
                    if (firstDeltaMs < 0L) {
                        firstDeltaMs = SystemClock.elapsedRealtime() - replyStart
                        DiagLog.log("LLM", "ttft turn=$echoTurnId ms=$firstDeltaMs")
                    }
                    dispatch(TurnEvent.AssistantDelta(echoTurnId, delta))
                    ttsChannel.trySend(delta)
                }
            } catch (e: CancellationException) {
                ttsChannel.close()
                ttsSession?.cancel()
                ttsJob?.cancel()
                throw e
            }

            when (outcome) {
                is DialogueOutcome.Done -> {
                    DiagLog.log("LLM", "done turn=$echoTurnId ms=${SystemClock.elapsedRealtime() - replyStart} chars=${outcome.text.length}")
                    ttsChannel.close()
                    dispatch(TurnEvent.ReplyComplete(echoTurnId))
                    // 等待 TTS 收口（不阻塞 ReplyComplete），如用户未配 TTS 则立刻返回。
                    ttsJob?.join()
                }

                is DialogueOutcome.Failed -> {
                    DiagLog.log("LLM", "fail turn=$echoTurnId ms=${SystemClock.elapsedRealtime() - replyStart} notice=${outcome.notice}")
                    replyGen += 1
                    ttsChannel.close()
                    ttsSession?.cancel()
                    ttsJob?.cancel()
                    if (activeTtsSession === ttsSession) activeTtsSession = null
                    if (ttsStreamingTurnId == echoTurnId) ttsStreamingTurnId = null
                    stopPlaybackNow()
                    dispatch(TurnEvent.ReplyFailed(userTurnId, echoTurnId, outcome.notice))
                }
            }
        }
    }

    private fun enqueueEchoAudio(turnId: String, gen: Long, pcm: ByteArray) {
        if (gen != replyGen || pcm.isEmpty() || !audio.accepts(turnId)) return
        if (turnId != audioTurnId) {
            audioTurnId = turnId
            player.beginSource()
        }
        player.enqueue(pcm)
        _playingTurnId.value = turnId
        recordedTurns += turnId
        audioWrites.trySend(AudioChunk(turnId, pcm))
        project()
    }

    /** TTS 推流结束后监控播放头，播完或硬件播放头停住即收口播放态，回到 Idle。 */
    private fun watchPlaybackFinish(turnId: String) {
        if (_playingTurnId.value != turnId) return
        playbackWatchJob?.cancel()
        playbackWatchJob = viewModelScope.launch {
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
                _playingTurnId.value = null
                project()
            }
        }
    }

    private fun project() {
        val phase = flow.phase
        val activeEchoId = (phase as? TurnPhase.Responding)?.echoTurnId
        val activeEchoText = activeEchoId?.let { id -> flow.turns.firstOrNull { it.id == id }?.text }.orEmpty()
        val streamingId = if (activeEchoId != null && activeEchoText.isNotEmpty()) activeEchoId else null
        _streamingText.value = if (streamingId != null) activeEchoText else ""
        val projectedTurns = if (streamingId != null) {
            flow.turns.map { if (it.id == streamingId) it.copy(text = "") else it }
        } else {
            flow.turns
        }
        val uiPhase = when {
            phase is TurnPhase.Recording -> ChatPhase.Recording
            phase is TurnPhase.Transcribing -> ChatPhase.Transcribing
            phase is TurnPhase.Responding && streamingId == null -> ChatPhase.Thinking
            phase is TurnPhase.Responding || _playingTurnId.value != null -> ChatPhase.Speaking
            else -> ChatPhase.Idle
        }
        _state.update {
            it.copy(
                turns = projectedTurns,
                phase = uiPhase,
                notice = notice,
                sessionName = continuing?.name?.ifBlank { null },
                sessionId = continuing?.id,
                streamingTurnId = streamingId,
                failedReplyTurnId = flow.failedReplyTurnId,
            )
        }
    }

    private fun launchAnalysis(turnId: String, text: String) {
        val pcm = turnUplinks.get(turnId)
        val context = previousAssistantText(flow.turns, turnId)
        val assessor = assessorFor(settingsStore.settings.value)
        viewModelScope.launch {
            when (val result = evaluateTurn(analyzer(), assessor, turnId, text, context, pcm, AssessorLocale)) {
                is TurnReviewOutcome.Failed -> {
                    if (result.notice.isNotBlank()) showNotice("文本分析：${result.notice}")
                    if (analysisRoute(flow.turns, turnId) == AnalysisRoute.Flow) {
                        dispatch(TurnEvent.AnalysisFailed(turnId))
                    }
                }

                is TurnReviewOutcome.Done -> {
                    if (!result.pronunciationNotice.isNullOrBlank()) showNotice(result.pronunciationNotice)
                    when (analysisRoute(flow.turns, turnId)) {
                        AnalysisRoute.Flow -> dispatch(TurnEvent.AnalysisDone(turnId, result.review, result.vocab))
                        AnalysisRoute.Store -> writeBackAnalysis(turnId, result.review, result.vocab)
                    }
                }
            }
        }
    }

    private suspend fun writeBackAnalysis(turnId: String, review: Review, vocab: List<VocabCard>) {
        store.saveReview(turnId, review)
        if (vocab.isEmpty()) return
        mergeVocab(vocab)
        store.recordVocab(vocab)
    }

    private fun attachAudioPaths(): List<Turn> {
        val pending = flow.turns
            .filter { it.audioPath == null && it.id in recordedTurns }
            .map { it.id }
            .toSet()
        if (pending.isEmpty()) return emptyList()
        flow = flow.copy(
            turns = flow.turns.map { turn ->
                if (turn.id in pending) turn.copy(audioPath = turnAudio.path(turn.id)) else turn
            },
        )
        val filled = flow.turns.filter { it.id in pending }
        viewModelScope.launch {
            filled.forEach {
                store.saveTurn(if (it.sessionId == null) it.copy(sessionId = sessionId) else it)
            }
        }
        return filled
    }

    private fun mergeVocab(cards: List<VocabCard>) {
        val now = System.currentTimeMillis()
        val current = _vocab.value
        val incoming = cards.distinctBy { it.word.lowercase() }.associateBy { it.word.lowercase() }
        val known = current.mapTo(HashSet()) { it.word.lowercase() }
        val merged = current.map { card ->
            incoming[card.word.lowercase()]?.let { card.copy(repeats = card.repeats + 1, lastSeenAt = now) } ?: card
        }
        val fresh = incoming.values
            .filterNot { it.word.lowercase() in known }
            .map { it.copy(lastSeenAt = now) }
        _vocab.value = fresh + merged
    }

    /** 按下麦克风立即本地开录，无需等待网络长连接握手。 */
    fun onRecordPressStart(): Boolean {
        ledger.touch()
        val current = settingsStore.settings.value
        if (!current.hosted.ready && !current.asr.ready) {
            showNotice(FillAsrKey)
            return false
        }
        // 上一轮还在跑异步 VAD 收尾时若用户抢先按下，先归零上一轮状态，避免状态机卡在 Recording。
        if (finishRecordJob?.isActive == true || flow.phase is TurnPhase.Recording) {
            finishRecordJob?.cancel()
            finishRecordJob = null
            dispatch(TurnEvent.Cancel)
        }
        dispatch(TurnEvent.PressStart)
        return true
    }

    fun onRecordArmed(armed: Boolean) = dispatch(TurnEvent.ArmCancel(armed))

    fun onRecordPressEnd(cancelled: Boolean) {
        retryCaptureJob?.cancel()
        retryCaptureJob = null
        finishRecordJob?.cancel()
        finishRecordJob = null
        if (cancelled) {
            holdJob?.cancel()
            holdJob = null
            stopCaptureTimers()
            recorder.cancel()
            dropUplink()
            dispatch(TurnEvent.Cancel)
            return
        }
        val userTurnId = (flow.phase as? TurnPhase.Recording)?.userTurnId ?: return
        stopCaptureTimers()
        val pendingHold = holdJob
        holdJob = null
        finishRecordJob = viewModelScope.launch {
            pendingHold?.join()
            // 电平序列必须在 finish 清掉会话前快照。
            val levels = recorder.peekLevels()
            val clip = recorder.finish()
            val pcm16k = takeUplink()
            val oggBytes = withContext(Dispatchers.IO) {
                clip?.path?.let { path ->
                    val file = File(path)
                    val bytes = runCatching { if (file.isFile) file.readBytes() else null }.getOrNull()
                    runCatching { file.delete() }
                    bytes?.takeIf { it.isNotEmpty() }
                }
            }
            if (pcm16k.isEmpty()) {
                settleSilentTurn()
                return@launch
            }
            val pcmShorts = withContext(Dispatchers.Default) { Pcm.bytesToShorts(pcm16k) }
            val hasSpeech = withContext(Dispatchers.Default) { vad.hasSpeech(pcmShorts) }
            val loudMs = withContext(Dispatchers.Default) {
                SpeechGate.longestLoudMs(levels, VoiceRecorder.FRAME_MS.toLong())
            }
            if (!hasSpeech && SpeechGate.shouldDrop(loudMs)) {
                Log.i(Tag, "这一段没人说话，电平 ${loudMs}ms")
                settleSilentTurn()
                return@launch
            }
            val durationMs = clip?.durationMs?.takeIf { it > 0L }
                ?: (pcm16k.size.toLong() * 1000L / (Pcm.UPLINK_RATE * 2))
            pendingRecording = PendingRecording(
                turnId = userTurnId,
                pcm16k = pcm16k,
                oggOpus = oggBytes,
                durationMs = durationMs,
            )
            dispatch(TurnEvent.CommitRecording)
        }
    }

    /** 免提态暂停与恢复：串行化 hold 与 resume，防止快速连点暂停再恢复时撞上尚未收尾的采集线程。 */
    fun onRecordHold(held: Boolean) {
        if (held) {
            timerJob?.cancel()
            timerJob = null
            stopPreview()
            val prior = holdJob
            holdJob = viewModelScope.launch {
                prior?.join()
                val clip = recorder.hold() ?: return@launch
                previewClip = clip
                _voicePreview.value = VoicePreview(clip.waveform, clip.durationMs, 0f, false)
            }
            return
        }
        stopPreview()
        val prior = holdJob
        holdJob = viewModelScope.launch {
            prior?.join()
            if (flow.phase !is TurnPhase.Recording) return@launch
            if (!recorder.resume()) {
                showNotice("麦克风被占用")
                dispatch(TurnEvent.Cancel)
                dropUplink()
                return@launch
            }
            startedAt = SystemClock.elapsedRealtime() - _elapsedMs.value
            startTimer()
        }
    }

    fun togglePreviewPlayback() {
        val preview = _voicePreview.value ?: return
        val clip = previewClip ?: return
        if (preview.playing) {
            clipPlayer.pause()
            previewJob?.cancel()
            previewJob = null
            _voicePreview.value = preview.copy(playing = false, progress = clipPlayer.progress())
            return
        }
        viewModelScope.launch {
            if (!clipPlayer.prepare(clip.path) || !clipPlayer.start()) return@launch
            _voicePreview.value = (_voicePreview.value ?: preview).copy(playing = true)
            previewJob?.cancel()
            previewJob = viewModelScope.launch {
                while (isActive) {
                    delay(PreviewTickMs)
                    val progress = clipPlayer.progress()
                    val playing = clipPlayer.isPlaying()
                    _voicePreview.value = _voicePreview.value?.copy(progress = progress, playing = playing)
                    if (!playing) break
                }
            }
        }
    }

    private fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        clipPlayer.release()
        previewClip = null
        _voicePreview.value = null
    }

    /** 文字发送：直接落用户气泡并并行触发回复与分析。 */
    fun sendText(text: String) {
        if (text.isBlank()) return
        val current = settingsStore.settings.value
        if (!current.hosted.ready && !current.analysis.active.ready) {
            showNotice(FillTextKey)
            return
        }
        if (finishRecordJob?.isActive == true) {
            finishRecordJob?.cancel()
            finishRecordJob = null
            dispatch(TurnEvent.Cancel)
        }
        dispatch(TurnEvent.TextTurn(text))
    }

    /** 主动中止当前转写、思考、流式输出或语音播放。 */
    fun stopResponding() {
        dispatch(TurnEvent.StopResponding)
    }

    /** 回复失败时单点重发该轮文本回复与语音合成，保留已转写文字。 */
    fun retryReply(userTurnId: String) {
        val current = settingsStore.settings.value
        if (!current.hosted.ready && !current.analysis.active.ready) {
            showNotice(FillTextKey)
            return
        }
        dispatch(TurnEvent.RetryReply(userTurnId))
    }

    fun retryAnalysis(turnId: String) = dispatch(TurnEvent.RetryAnalysis(turnId))

    suspend fun translate(text: String): String? {
        if (text.isBlank()) return null
        val turn = flow.turns.lastOrNull { it.speaker == Speaker.Echo && it.text == text }
        turn?.translation?.let { return it }
        val translated = analyzer().translate(text) ?: return null
        if (turn != null) {
            dispatch(TurnEvent.TranslationDone(turn.id, translated))
            viewModelScope.launch { store.saveTurn(turn.copy(translation = translated)) }
        }
        return translated
    }

    fun setSaved(turnId: String, saved: Boolean) {
        val turn = flow.turns.firstOrNull { it.id == turnId }
        if (turn != null) {
            if (turn.saved == saved) return
            flow = flow.copy(turns = flow.turns.map { if (it.id == turnId) it.copy(saved = saved) else it })
            project()
        }
        viewModelScope.launch { store.setSaved(turnId, saved) }
        if (saved) showNotice("已收进生词本")
    }

    /**
     * 气泡朗读与评测原文复听共用：本轮已有本地 24kHz 录音直接播录音；
     * 助手消息若当时合成失败未落盘，现场调用 TTS 合成边播边落盘，且随时可被停止或新一轮覆盖。
     */
    fun playTurn(turnId: String) {
        val turn = turnById(turnId) ?: return
        stopPlaybackNow()
        speakJob = viewModelScope.launch {
            val pcm = turnAudio.read(turnId)
            if (pcm != null) {
                val sid = ++_playbackSessionId.value
                audioTurnId = turnId
                player.beginSource()
                player.enqueue(pcm)
                _playingTurnId.value = turnId
                DiagLog.log("PLAY", "cached turn=$turnId session=$sid ms=${pcm.size / 48}")
                project()
                watchPlaybackFinish(turnId)
            } else if (turn.speaker == Speaker.User) {
                showNotice("这一轮没有保存录音")
            } else {
                val sid = ++_playbackSessionId.value
                val cached = ByteArrayOutputStream()
                _playingTurnId.value = turnId
                ttsStreamingTurnId = turnId
                DiagLog.log("PLAY", "synth turn=$turnId session=$sid chars=${turn.text.length}")
                project()
                val outcome = try {
                    tts.speak(turn.text) { chunk -> cached.write(chunk) }
                } finally {
                    if (ttsStreamingTurnId == turnId) ttsStreamingTurnId = null
                }
                when (outcome) {
                    TtsOutcome.Played -> {
                        val bytes = cached.toByteArray()
                        if (bytes.isNotEmpty()) {
                            turnAudio.write(turnId, bytes)
                            recordedTurns += turnId
                            attachAudioPaths()
                        }
                        watchPlaybackFinish(turnId)
                    }
                    TtsOutcome.Unconfigured -> {
                        if (_playingTurnId.value == turnId) _playingTurnId.value = null
                        project()
                        showNotice(TtsUnconfigured)
                    }
                    is TtsOutcome.Failed -> {
                        if (_playingTurnId.value == turnId) _playingTurnId.value = null
                        project()
                        showNotice(outcome.notice)
                    }
                }
            }
        }
    }

    fun copyTurn(turnId: String) {
        val turn = turnById(turnId) ?: return
        val clip = getApplication<Application>().getSystemService(ClipboardManager::class.java) ?: return
        clip.setPrimaryClip(ClipData.newPlainText(CopyLabel, copiedText(turn)))
        showNotice("已复制")
    }

    fun deleteTurn(turnId: String) {
        stopPlaybackNow()
        if (flow.turns.any { it.id == turnId }) {
            flow = flow.copy(
                turns = flow.turns.minusTurn(turnId),
                failedReplyTurnId = flow.failedReplyTurnId.takeUnless { it == turnId },
            )
            project()
        }
        purgeTurn(turnId)
    }

    private fun purgeTurn(turnId: String) {
        recordedTurns -= turnId
        turnUplinks.remove(turnId)
        audio.delete(turnId)
        viewModelScope.launch {
            store.deleteTurn(turnId)
            turnAudio.delete(turnId)
        }
    }

    private fun turnById(turnId: String): Turn? = flow.turns.firstOrNull { it.id == turnId }

    fun speakCard(card: VocabCard) {
        val text = card.example.trim().ifEmpty { card.word.trim() }
        speakText(text)
    }

    fun speakText(text: String) {
        if (text.isBlank()) return
        stopPlaybackNow()
        speakJob = viewModelScope.launch {
            when (val outcome = tts.speak(text)) {
                TtsOutcome.Played -> Unit
                TtsOutcome.Unconfigured -> showNotice(TtsUnconfigured)
                is TtsOutcome.Failed -> showNotice(outcome.notice)
            }
        }
    }

    private fun endSegment(): Boolean {
        val ended = ledger.closeIfOpen() ?: return false
        val closedTurns = flow.turns
        cancelInFlightNetwork()
        stopCaptureTimers()
        recorder.cancel()
        stopPlaybackNow()
        player.stop()
        attachAudioPaths()
        flow = flow.copy(phase = TurnPhase.Idle, cancelArmed = false, failedReplyTurnId = null)
        clearNotice()
        project()
        if (closedTurns.isEmpty()) return true
        viewModelScope.launch {
            val record = runCatching { store.closeSession(ended.id, ended.startedAt) }.getOrNull()
            publishSession(record)
            loadSessions()
            if (record == null || record.name.isNotBlank()) return@launch
            val name = nameOfSession(ended.id, closedTurns) ?: return@launch
            publishSession(autoNameTarget(_lastSession.value, ended.id, name) ?: return@launch)
            loadSessions()
        }
        return true
    }

    private fun rollSegment() {
        endSegment()
        beginSegment()
    }

    private fun beginSegment() {
        resumeJob?.cancel()
        resumeJob = null
        ledger.begin()
        plan = plan.resuming(settingsStore.settings.value.prompt)
        continuing = null
        recordedTurns.clear()
        turnVocab.clear()
        audio.reset()
        turnUplinks.clear()
        dropUplink()
        flow = TurnFlowState()
        project()
    }

    private fun publishSession(record: SessionRecord?) {
        _lastSession.value = record
        project()
    }

    fun resumeSession(record: SessionRecord) {
        resumeJob?.cancel()
        endSegment()
        resumeJob = viewModelScope.launch {
            val turns = runCatching { store.transcript(record.id) }.getOrDefault(emptyList())
            if (!isActive) return@launch
            continuing = record
            ledger.adopt(record.id, record.startedAt)
            plan = plan.resuming(settingsStore.settings.value.prompt)
            recordedTurns.clear()
            turnVocab.clear()
            audio.reset()
            turnUplinks.clear()
            dropUplink()
            flow = TurnFlowState(turns = turns)
            project()
        }
    }

    fun leaveSession() {
        if (continuing == null) return
        rollSegment()
    }

    fun startNewSession() = rollSegment()

    fun loadSessions() {
        viewModelScope.launch {
            val records = runCatching { store.loadSessions() }.getOrDefault(emptyList())
            _sessions.value = records.flatMap { it.sessions }
            val now = System.currentTimeMillis()
            val practice = runCatching { store.practiceSessions(checkInWindowStart(now)) }.getOrDefault(emptyList())
            _checkIn.value = checkInWeeks(practice, now)
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            store.deleteSession(sessionId)
            loadSessions()
            if (continuing?.id == sessionId || ledger.current.id == sessionId) {
                startNewSession()
            }
        }
    }

    fun deleteSessions(sessionIds: List<String>) {
        if (sessionIds.isEmpty()) return
        viewModelScope.launch {
            sessionIds.forEach { store.deleteSession(it) }
            loadSessions()
            if (continuing?.id in sessionIds || ledger.current.id in sessionIds) {
                startNewSession()
            }
        }
    }

    fun renameSession(sessionId: String, name: String) {
        viewModelScope.launch {
            store.rename(sessionId, name, manual = true)
            loadSessions()
            if (continuing?.id == sessionId) {
                continuing = continuing?.copy(name = name, manualName = true)
                project()
            }
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val before = settingsStore.settings.value
        settingsStore.update(transform)
        val after = settingsStore.settings.value
        refreshProviders()
        viewModelScope.launch { syncCatalog(before.analysis, after.analysis) }
    }

    fun updateMemory(text: String) {
        viewModelScope.launch {
            memory.replace(text)
            showNotice("记忆已更新")
        }
    }

    fun sendHostedOtp(email: String) {
        if (_hostedBusy.value) return
        val cleanUrl = settingsStore.settings.value.hosted.normalizedBaseUrl
            .ifBlank { BuildConfig.VOCA_HOSTED_URL.trim().trimEnd('/') }
        val cleanEmail = email.trim()
        if (cleanUrl.isBlank()) {
            showNotice("托管服务暂不可用，请稍后重试")
            return
        }
        if (cleanEmail.isBlank()) {
            showNotice("请输入邮箱地址")
            return
        }
        settingsStore.update { it.copy(hosted = it.hosted.copy(baseUrl = cleanUrl, email = cleanEmail)) }
        viewModelScope.launch {
            _hostedBusy.value = true
            try {
                when (val res = hostedClient.sendEmailOtp(cleanUrl, cleanEmail)) {
                    is HostedResult.Ok -> {
                        val dev = res.value.devCode
                        showNotice(if (dev != null) "验证码已发送，开发码 $dev" else "验证码已发送，请查收邮件")
                    }
                    is HostedResult.Failed -> showNotice(res.notice)
                }
            } finally {
                _hostedBusy.value = false
            }
        }
    }

    fun verifyHostedOtp(email: String, code: String) {
        if (_hostedBusy.value) return
        val cleanUrl = settingsStore.settings.value.hosted.normalizedBaseUrl
            .ifBlank { BuildConfig.VOCA_HOSTED_URL.trim().trimEnd('/') }
        val cleanEmail = email.trim()
        val cleanCode = code.trim()
        if (cleanUrl.isBlank()) {
            showNotice("托管服务暂不可用，请稍后重试")
            return
        }
        if (cleanEmail.isBlank() || cleanCode.isBlank()) {
            showNotice("请输入邮箱与验证码")
            return
        }
        viewModelScope.launch {
            _hostedBusy.value = true
            try {
                when (val res = hostedClient.verifyEmailOtp(cleanUrl, cleanEmail, cleanCode)) {
                    is HostedResult.Ok -> {
                        val reply = res.value
                        settingsStore.update { current ->
                            current.copy(
                                hosted = current.hosted.copy(
                                    enabled = true,
                                    baseUrl = cleanUrl,
                                    sessionToken = reply.token,
                                    email = reply.account.email.ifBlank { cleanEmail },
                                    credits = reply.account.credits,
                                ),
                            )
                        }
                        showNotice(
                            if (reply.isNew) "已登录，赠送 ${reply.account.credits} Credits" else "已登录托管服务",
                        )
                    }
                    is HostedResult.Failed -> showNotice(res.notice)
                }
            } finally {
                _hostedBusy.value = false
            }
        }
    }

    fun refreshHostedAccount(silent: Boolean = false) {
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) return
        if (!silent && _hostedBusy.value) return
        val tokenSnapshot = hosted.sessionToken
        viewModelScope.launch {
            if (!silent) _hostedBusy.value = true
            try {
                when (val res = hostedClient.fetchAccount(hosted.normalizedBaseUrl, tokenSnapshot)) {
                    is HostedResult.Ok -> {
                        val account = res.value.account
                        settingsStore.update { current ->
                            if (current.hosted.sessionToken != tokenSnapshot) return@update current
                            current.copy(
                                hosted = current.hosted.copy(
                                    email = account.email.ifBlank { current.hosted.email },
                                    credits = account.credits,
                                ),
                            )
                        }
                        if (!silent) showNotice("额度已更新")
                    }
                    is HostedResult.Failed -> {
                        if (res.httpStatus == 401 && settingsStore.settings.value.hosted.sessionToken == tokenSnapshot) {
                            clearHostedSession()
                            showNotice(res.notice)
                        } else if (!silent) {
                            showNotice(res.notice)
                        }
                    }
                }
            } finally {
                if (!silent) _hostedBusy.value = false
            }
        }
    }

    fun redeemHostedCode(code: String) {
        if (_hostedBusy.value) return
        val cleanCode = code.trim()
        if (cleanCode.isBlank()) {
            showNotice("请输入兑换码")
            return
        }
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) {
            showNotice("请先登录托管账号")
            return
        }
        val tokenSnapshot = hosted.sessionToken
        viewModelScope.launch {
            _hostedBusy.value = true
            try {
                when (val res = hostedClient.redeemCode(hosted.normalizedBaseUrl, tokenSnapshot, cleanCode)) {
                    is HostedResult.Ok -> {
                        val reply = res.value
                        settingsStore.update { current ->
                            if (current.hosted.sessionToken != tokenSnapshot) return@update current
                            current.copy(hosted = current.hosted.copy(credits = reply.credits))
                        }
                        showNotice("已兑换 ${reply.creditedCredits} Credits")
                    }
                    is HostedResult.Failed -> {
                        if (res.httpStatus == 401 && settingsStore.settings.value.hosted.sessionToken == tokenSnapshot) {
                            clearHostedSession()
                        }
                        showNotice(res.notice)
                    }
                }
            } finally {
                _hostedBusy.value = false
            }
        }
    }

    fun toggleHostedEnabled(enabled: Boolean) {
        val hosted = settingsStore.settings.value.hosted
        if (enabled && !hosted.signedIn) {
            showNotice("请先登录托管账号")
            return
        }
        settingsStore.update { it.copy(hosted = it.hosted.copy(enabled = enabled)) }
        showNotice(if (enabled) "已启用托管服务" else "已切回自带密钥")
    }

    fun selectHostedVoice(voice: String) {
        if (!HostedVoiceCatalog.isKnown(voice)) return
        settingsStore.update { it.copy(hosted = it.hosted.copy(voice = voice)) }
    }

    fun logoutHosted() {
        val hosted = settingsStore.settings.value.hosted
        clearHostedSession()
        showNotice("已退出托管账号")
        if (hosted.signedIn) {
            viewModelScope.launch {
                runCatching { hostedClient.logout(hosted.normalizedBaseUrl, hosted.sessionToken) }
            }
        }
    }

    fun deleteHostedAccount() {
        if (_hostedBusy.value) return
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) return
        val tokenSnapshot = hosted.sessionToken
        viewModelScope.launch {
            _hostedBusy.value = true
            try {
                when (val res = hostedClient.deleteAccount(hosted.normalizedBaseUrl, tokenSnapshot)) {
                    is HostedResult.Ok -> {
                        clearHostedSession()
                        showNotice("托管账号已删除")
                    }
                    is HostedResult.Failed -> {
                        if (res.httpStatus == 401 && settingsStore.settings.value.hosted.sessionToken == tokenSnapshot) {
                            clearHostedSession()
                        }
                        showNotice(res.notice)
                    }
                }
            } finally {
                _hostedBusy.value = false
            }
        }
    }

    private fun clearHostedSession() {
        settingsStore.update { current ->
            current.copy(
                hosted = current.hosted.copy(
                    enabled = false,
                    sessionToken = "",
                    email = "",
                    credits = 0L,
                ),
            )
        }
    }

    private fun onHostedCredits(credits: Long) {
        val normalized = credits.coerceAtLeast(0L)
        viewModelScope.launch {
            val current = settingsStore.settings.value.hosted
            if (!current.signedIn || current.credits == normalized) return@launch
            settingsStore.update { it.copy(hosted = it.hosted.copy(credits = normalized)) }
        }
    }

    private fun transcriberOf(current: AppSettings): SpeechTranscriber? = if (current.hosted.ready) {
        HostedSpeechTranscriber(
            baseUrl = current.hosted.normalizedBaseUrl,
            token = current.hosted.sessionToken,
            onCredits = ::onHostedCredits,
        )
    } else {
        SpeechTranscriberFactory.create(current.asr)
    }

    private fun synthesizerOf(current: AppSettings): SpeechSynthesizer? = if (current.hosted.ready) {
        HostedSpeechSynthesizer(
            baseUrl = current.hosted.normalizedBaseUrl,
            token = current.hosted.sessionToken,
            voice = current.hosted.resolvedVoice,
            onCredits = ::onHostedCredits,
        )
    } else {
        SpeechSynthesizerFactory.create(current.tts)
    }

    private fun assessorFor(current: AppSettings): SpeechAssessor? = if (current.hosted.ready) {
        HostedSpeechAssessor(
            baseUrl = current.hosted.normalizedBaseUrl,
            token = current.hosted.sessionToken,
            onCredits = ::onHostedCredits,
        )
    } else {
        assessorOf(current.assessor)
    }

    private fun refreshProviders() {
        _providers.value = SettingsProjection.providerLines(settingsStore.settings.value)
    }

    fun loadModels(providerId: String) {
        viewModelScope.launch {
            publishModels(providerId)
            refreshModels(providerId)
        }
    }

    private suspend fun publishCachedModels() {
        TextProviderCatalog.all.forEach { publishModels(it.id) }
    }

    private suspend fun publishModels(providerId: String) {
        val models = runCatching { catalogs.models(providerId) }.getOrDefault(emptyList())
        _textProviders.update { injectModels(it, providerId, models) }
        adoptModel(providerId, models)
    }

    private suspend fun refreshModels(providerId: String) {
        val provider = TextProviderCatalog.of(providerId) ?: return
        val credentials = settingsStore.settings.value.analysis.of(providerId)
        val models = runCatching {
            catalogs.refresh(
                provider = provider,
                apiKey = credentials.apiKey,
                endpoint = credentials.endpoint.ifBlank { provider.endpoint },
                auth = credentials.authSpec(provider),
            )
        }.getOrDefault(emptyList())
        _textProviders.update { injectModels(it, provider.id, models) }
        adoptModel(provider.id, models)
    }

    private suspend fun adoptModel(providerId: String, models: List<TextModel>) {
        // 刷新期间用户可能已清空该供应商密钥，此时不得写回只有 model 的幽灵配置。
        if (!settingsStore.settings.value.analysis.of(providerId).ready) return
        val next = pickedAnalysis(settingsStore.settings.value.analysis, providerId, models) ?: return
        settingsStore.update { it.copy(analysis = next) }
        refreshProviders()
    }

    private suspend fun syncCatalog(before: AnalysisSettings, after: AnalysisSettings) {
        val ids = (before.saved.keys + after.saved.keys).ifEmpty { setOf(after.provider) }
        ids.forEach { id -> if (before.of(id) != after.of(id)) refreshModels(id) }
    }

    fun saveTurnVocab(turnId: String) {
        val cards = turnVocab[turnId].orEmpty()
        if (cards.isEmpty()) return
        viewModelScope.launch { store.recordVocab(cards) }
        showNotice("已收进生词本")
    }

    fun dismissNotice() {
        clearNotice()
        project()
    }

    fun showNotice(message: String) {
        noticeId += 1
        val current = noticeId
        notice = message
        noticeJob?.cancel()
        noticeJob = viewModelScope.launch {
            delay(NOTICE_MS)
            if (noticeId == current) {
                notice = null
                project()
            }
        }
        project()
    }

    private fun clearNotice() {
        noticeJob?.cancel()
        noticeJob = null
        notice = null
    }

    private fun pushLevel(level: Float) {
        for (i in 0 until BarCount - 1) levelBuffer[i] = levelBuffer[i + 1]
        levelBuffer[BarCount - 1] = level
        _levelFrame.value += 1
    }

    fun deleteVocab(word: String) {
        _vocab.value = _vocab.value.filterNot { it.word.equals(word, ignoreCase = true) }
        viewModelScope.launch { store.deleteVocab(word) }
    }

    fun restoreVocab(card: VocabCard) {
        if (_vocab.value.none { it.word.equals(card.word, ignoreCase = true) }) {
            _vocab.value = (listOf(card) + _vocab.value).sortedByDescending { it.lastSeenAt }
        }
        viewModelScope.launch { store.restoreVocab(card) }
    }

    private fun settleSilentTurn() {
        recorder.cancel()
        stopPreview()
        dispatch(TurnEvent.SilentTurn)
        showNotice(NoSpeech)
        dropUplink()
    }

    private fun appendUplink(frame: ShortArray) {
        synchronized(uplinkLock) {
            if (uplink.size() >= MaxUplinkBytes) return
            for (sample in frame) {
                val value = sample.toInt()
                uplink.write(value and 0xFF)
                uplink.write((value shr 8) and 0xFF)
            }
        }
    }

    private fun takeUplink(): ByteArray = synchronized(uplinkLock) {
        uplink.toByteArray().also { uplink.reset() }
    }

    private fun dropUplink() {
        synchronized(uplinkLock) { uplink.reset() }
    }

    private suspend fun analyzer(): TurnAnalyzer {
        val current = settingsStore.settings.value
        if (current.hosted.ready) {
            return hostedTurnAnalyzer(current.hosted, onCredits = ::onHostedCredits)
        }
        val analysis = current.analysis
        return TurnAnalyzerFactory.of(analysis, metaOf(analysis))
    }

    private suspend fun metaOf(analysis: AnalysisSettings): List<TextModel> {
        if (analysis.model.isBlank()) return emptyList()
        return listOfNotNull(runCatching { catalogs.model(analysis.provider, analysis.model) }.getOrNull())
    }

    private suspend fun nameOfSession(id: String, fallback: List<Turn>): String? {
        val current = settingsStore.settings.value
        if (!current.hosted.ready && current.analysis.apiKey.isBlank()) return null
        val turns = runCatching { store.transcript(id) }.getOrDefault(emptyList()).ifEmpty { fallback }
        val transcript = transcriptOf(turns) ?: return null
        val name = analyzer().name(transcript) ?: return null
        runCatching { store.rename(id, name, manual = false) }
        return name
    }

    private fun transcriptOf(turns: List<Turn>): String? = turns
        .filter { it.text.isNotBlank() }
        .joinToString("\n", transform = ::transcriptLine)
        .takeIf { it.isNotBlank() }

    private suspend fun backfillSessionNames() {
        val pending = runCatching { store.takeUnnamed() }.getOrDefault(emptyList())
        pending.forEach { record -> nameOfSession(record.id, emptyList()) }
    }

    private fun newTurnId(prefix: String) = "$prefix-${SystemClock.elapsedRealtimeNanos()}"

    private fun nextTurnSeq(): Long {
        turnSeq = maxOf(turnSeq, flow.turns.maxOfOrNull { it.seq } ?: 0L)
        turnSeq = maxOf(turnSeq + 1, System.currentTimeMillis())
        return turnSeq
    }

    private fun watchIdle() {
        viewModelScope.launch {
            while (isActive) {
                delay(IdleCut.CheckMs)
                if (flow.turns.isEmpty()) continue
                if (!ledger.idleDue(flow.phase is TurnPhase.Recording)) continue
                endSegment()
                beginSegment()
            }
        }
    }

    override fun onCleared() {
        events.close()
        audioWrites.close()
        retryCaptureJob?.cancel()
        holdJob?.cancel()
        cancelInFlightNetwork()
        stopPlaybackNow()
        recorder.cancel()
        stopPreview()
        player.stop()
        vad.close()
        timerJob?.cancel()
        persistOnExit()
        super.onCleared()
    }

    private fun persistOnExit() {
        val ended = ledger.closeIfOpen() ?: return
        if (flow.turns.isEmpty()) return
        val filled = attachAudioPaths()
        runBlocking {
            withTimeoutOrNull(ExitPersistMs) {
                runCatching {
                    filled.forEach { store.saveTurn(it) }
                    store.closeSession(ended.id, ended.startedAt)
                }.onFailure { Log.w(Tag, "退出时落库失败: ${it.message}") }
            }
        }
    }

    companion object {
        const val BarCount = 34
        private const val NOTICE_MS = 2_400L
        private const val PreviewTickMs = 80L
        private const val TranscriptWindowMs = 32L
        private const val PlaybackWatchMs = 100L
        private const val PlaybackStallMs = 600L
        private const val Tag = "ChatViewModel"
        private const val CopyLabel = "Voca"
        private const val AssessorLocale = "en-US"
        private const val ExitPersistMs = 2_000L

        /** 单轮最长支持 5 分钟录音（16kHz 16bit 单声道约 9.6MB）。 */
        private const val MaxUplinkBytes = 16_000 * 2 * 300
    }
}

private class PendingRecording(
    val turnId: String,
    val pcm16k: ByteArray,
    val oggOpus: ByteArray?,
    val durationMs: Long,
)

/** 从当前会话轮次构建发给文本模型的消息列表，截至指定 userTurnId（含）。 */
internal fun dialogueHistoryUpTo(turns: List<Turn>, userTurnId: String?): List<DialogueMessage> {
    val cut = if (userTurnId == null) {
        turns
    } else {
        val idx = turns.indexOfLast { it.id == userTurnId }
        if (idx >= 0) turns.subList(0, idx + 1) else turns
    }
    return cut.mapNotNull { turn ->
        val text = turn.text.trim()
        if (text.isEmpty()) null
        else DialogueMessage(
            role = if (turn.speaker == Speaker.User) "user" else "assistant",
            content = text,
        )
    }
}

internal fun autoNameTarget(last: SessionRecord?, endedId: String, name: String): SessionRecord? =
    last?.takeIf { it.id == endedId && !it.manualName }?.copy(name = name)

internal class AudioChunk(val turnId: String, val pcm: ByteArray)

internal class AudioGate {
    private val deleted = mutableSetOf<String>()

    fun delete(turnId: String) {
        deleted += turnId
    }

    fun accepts(turnId: String): Boolean = turnId !in deleted

    fun reset() = deleted.clear()
}

internal enum class AnalysisRoute { Flow, Store }

internal fun analysisRoute(turns: List<Turn>, turnId: String): AnalysisRoute =
    if (turns.any { it.id == turnId }) AnalysisRoute.Flow else AnalysisRoute.Store

internal fun injectModels(
    providers: List<TextProvider>,
    providerId: String,
    models: List<TextModel>,
): List<TextProvider> = providers.map { if (it.id == providerId) it.copy(models = models) else it }

internal const val FillAsrKey = "请先在设置中配置语音识别"
internal const val FillTextKey = "请先在设置中配置对话与分析模型"
internal const val TtsUnconfigured = "请先在设置中配置语音合成"
internal const val NoSpeech = "没有听到声音"

internal fun List<Turn>.minusTurn(turnId: String): List<Turn> = filterNot { it.id == turnId }

internal fun pickedAnalysis(
    analysis: AnalysisSettings,
    providerId: String,
    models: List<TextModel>,
): AnalysisSettings? {
    val current = analysis.of(providerId).model
    val picked = ModelCatalog.pick(ModelCatalog.ordered(models), current)
    if (picked.isBlank() || picked == current) return null
    return analysis.amend(providerId) { it.copy(model = picked) }
}
