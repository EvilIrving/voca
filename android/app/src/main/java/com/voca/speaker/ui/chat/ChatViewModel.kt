package com.voca.speaker.ui.chat

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.voca.speaker.AppGraph
import com.voca.speaker.audio.Pcm
import com.voca.speaker.audio.SileroVad
import com.voca.speaker.audio.VoiceRecorder
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.FeedbackResult
import com.voca.speaker.data.RemoteConfig
import com.voca.speaker.data.SessionRecord
import com.voca.speaker.data.Telemetry
import com.voca.speaker.data.UpdateCheckResult
import com.voca.speaker.data.startOfLocalDay
import com.voca.speaker.data.analysis.DialogueMessage
import com.voca.speaker.data.analysis.DialogueOutcome
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.data.hosted.TopupPack
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.speech.RecordedAudio
import com.voca.speaker.data.speech.TranscribeOutcome
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.BlindOutcome
import com.voca.speaker.domain.BlindTestItem
import com.voca.speaker.domain.BlindTestOpeningPrompt
import com.voca.speaker.domain.BlindTestState
import com.voca.speaker.domain.CaptureFailure
import com.voca.speaker.domain.CheckInWeeks
import com.voca.speaker.domain.CoreLexicon
import com.voca.speaker.domain.LexiconEntry
import com.voca.speaker.domain.LexiconProfile
import com.voca.speaker.domain.MaxRecallChunks
import com.voca.speaker.domain.PracticeMode
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.domain.ProviderLine
import com.voca.speaker.domain.ScaffoldStep
import com.voca.speaker.domain.ShadowState
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.SpeechGate
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.TurnEffect
import com.voca.speaker.domain.TurnEvent
import com.voca.speaker.domain.TurnFlow
import com.voca.speaker.domain.TurnFlowState
import com.voca.speaker.domain.TurnPhase
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.domain.VocabMastery
import com.voca.speaker.domain.containsChunk
import com.voca.speaker.domain.detectRecalledChunks
import com.voca.speaker.domain.expansionPromptBlock
import com.voca.speaker.domain.hasAcademicIntent
import com.voca.speaker.domain.modeOpeningPrompt
import com.voca.speaker.domain.modePromptBlock
import com.voca.speaker.domain.recallPromptBlock
import com.voca.speaker.domain.selectBlindTestChunks
import com.voca.speaker.domain.selectRecallChunks
import com.voca.speaker.domain.stampArrival
import com.voca.speaker.domain.systemPromptOf
import com.voca.speaker.ui.component.PlaybackState
import com.voca.speaker.ui.overlay.NoticeCenter
import com.voca.speaker.ui.overlay.NoticeItem
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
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

/** B6 转文字草稿：免手持录音转写后停在草稿卡片，编辑完仍由用户手动点发送。 */
@Immutable
data class VoiceDraftState(
    val turnId: String,
    val text: String,
    val durationMs: Long,
    val audioPath: String? = null,
    val transcribing: Boolean = false,
)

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
    /** 当前会话训练模式。 */
    val mode: PracticeMode = PracticeMode.Free,
    /** 转文字草稿状态，非空时在舞台中央呈现 B6 草稿卡。 */
    val voiceDraft: VoiceDraftState? = null,
    /** 正在流式吐字的那一轮助手消息，界面只对它起播流式文字动画。 */
    val streamingTurnId: String? = null,
    /** 最近一轮回复失败的用户轮 id：界面在该用户气泡下方提供单点「重试回复」。 */
    val failedReplyTurnId: String? = null,
    /** 当前展开展示译文的轮次 id 集合。 */
    val expandedTranslations: Set<String> = emptySet(),
    /** 正在请求译文的轮次 id 集合。 */
    val loadingTranslations: Set<String> = emptySet(),
) {
    val recording: Boolean get() = phase == ChatPhase.Recording
    val round: Int get() = turns.count { it.speaker == Speaker.User && it.text.isNotBlank() }
}

class ChatViewModel @JvmOverloads constructor(
    application: Application,
    private val savedState: SavedStateHandle = SavedStateHandle(),
) : AndroidViewModel(application) {

    private val container = AppGraph.get(application)
    private val store = container.sessionStore
    private val recorder = VoiceRecorder(viewModelScope)
    private val noticeCenter = NoticeCenter()
    private val ledger = SessionLedger()
    private val audio = AudioGate()

    private val hostedAccount: HostedAccountController = HostedAccountController(
        viewModelScope, container.settingsStore, container.hostedClient, ::showNotice, { refreshRemoteConfig() },
    )
    private val settingsController: SettingsController = SettingsController(
        viewModelScope,
        container,
        ::showNotice,
        hostedAccount::updateCredits,
        ::onHostedAutoRenewed,
    )
    private val vocabController = VocabController(viewModelScope, store, ::showNotice)
    private val segmentController = SegmentController(
        viewModelScope, store, container.turnAudioStore, ledger, settingsController::nameSession,
    )

    private val _state = MutableStateFlow(ChatState(turns = emptyList()))
    val state: StateFlow<ChatState> = _state.asStateFlow()

    /** 正在流式吐字那一轮的独立文本流，32ms 一拍只重组末尾气泡。 */
    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    private var flow = TurnFlowState()
    private var continuing: SessionRecord? = null

    private val playbackController = PlaybackController(
        context = application,
        scope = viewModelScope,
        container = container,
        currentSettings = { settingsController.settings.value },
        showNotice = ::showNotice,
        onHostedCredits = hostedAccount::updateCredits,
        acceptsTurn = audio::accepts,
        onPlayingChanged = ::project,
    )

    val notice: StateFlow<NoticeItem?> = noticeCenter.current
    val settings: StateFlow<AppSettings> = settingsController.settings
    val defaultPrompt: String get() = settingsController.defaultPrompt
    val defaultMemory: String get() = settingsController.defaultMemory
    val memoryText: StateFlow<String> = settingsController.memoryText
    val memoryUpdatedAt: StateFlow<Long> = settingsController.memoryUpdatedAt
    val providers: StateFlow<List<ProviderLine>> = settingsController.providers
    val textProviders: StateFlow<List<TextProvider>> = settingsController.textProviders
    val probingGroup: StateFlow<ProviderGroup?> = settingsController.probingGroup
    val remoteConfig: StateFlow<RemoteConfig> = settingsController.remoteConfig
    val vocab: StateFlow<List<VocabCard>> = vocabController.vocab
    val playingTurnId: StateFlow<String?> = playbackController.playingTurnId
    val playbackSessionId: StateFlow<Long> = playbackController.playbackSessionId
    val voicePreview: StateFlow<VoicePreview?> = playbackController.voicePreview
    val hostedBusy: StateFlow<Boolean> = hostedAccount.busy
    val otpCooldownSec: StateFlow<Int> = hostedAccount.otpCooldownSec
    val pendingTopupUrl: StateFlow<String?> = hostedAccount.pendingTopupUrl
    val trialTopupAvailable: StateFlow<Boolean> = hostedAccount.trialTopupAvailable
    val billingState: StateFlow<com.voca.speaker.domain.HostedBillingState> = hostedAccount.billingState
    val lastTopupSuccess: StateFlow<TopupSuccessInfo?> = hostedAccount.lastTopupSuccess
    val isOnline: StateFlow<Boolean> = container.networkMonitor.isOnline
    val sessions: StateFlow<List<SessionRecord>> = segmentController.sessions
    val checkIn: StateFlow<CheckInWeeks> = segmentController.checkIn

    private val _blindTestState = MutableStateFlow(BlindTestState())
    val blindTestState: StateFlow<BlindTestState> = _blindTestState.asStateFlow()
    private val _blindRecording = MutableStateFlow(false)
    val blindRecording: StateFlow<Boolean> = _blindRecording.asStateFlow()
    private val _blindTranscribing = MutableStateFlow(false)
    val blindTranscribing: StateFlow<Boolean> = _blindTranscribing.asStateFlow()

    private val levelBuffer = FloatArray(BarCount)
    val levels: FloatArray get() = levelBuffer
    private val _levelFrame = MutableStateFlow(0L)
    val levelFrame: StateFlow<Long> = _levelFrame.asStateFlow()
    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()
    private val _shadowState = MutableStateFlow<ShadowState>(ShadowState.Idle)
    val shadowState: StateFlow<ShadowState> = _shadowState.asStateFlow()

    private val events = Channel<TurnEvent>(Channel.UNLIMITED)
    private val transcript = TranscriptBuffer()
    private var transcriptFlush: Job? = null
    private var turnSeq = 0L
    private var segmentSeq = 0L
    private var lexicon: CoreLexicon = CoreLexicon.Empty
    private var lexiconProfile: LexiconProfile = LexiconProfile.Empty
    private var plan = SegmentPlan(settingsController.settings.value.prompt)
    private val recalledInSegment = mutableSetOf<String>()

    private var timerJob: Job? = null
    private var retryCaptureJob: Job? = null
    private var holdJob: Job? = null
    private var finishRecordJob: Job? = null
    private var transcribeJob: Job? = null
    private var replyJob: Job? = null
    private var resumeJob: Job? = null
    private var playTurnCheckJob: Job? = null
    private var shadowJob: Job? = null
    private var draftTranscribeJob: Job? = null
    private var blindVoiceJob: Job? = null
    private var voiceDraftState: VoiceDraftState? = null
    private var draftPcm16k: ByteArray = ByteArray(0)
    private val expandedTranslations = mutableSetOf<String>()
    private val loadingTranslations = mutableSetOf<String>()
    private val translationJobs = ConcurrentHashMap<String, Job>()
    private var pendingRecording: PendingRecording? = null
    private var startedAt = 0L
    private val sessionId: String get() = ledger.current.id

    private val vad = SileroVad { getApplication<Application>().assets.open(SileroVad.AssetName).readBytes() }
    private val uplinkLock = Any()
    private val uplink = ByteArrayOutputStream()
    private val shadowUplinkLock = Any()
    private val shadowUplink = ByteArrayOutputStream()
    private val turnUplinks = TurnUplinkCache()
    private val unregisterTrim = AppGraph.registerTrimCallback { turnUplinks.clear() }

    init {
        DiagLog.init(application)
        VocaNet.setUnauthorizedHandler(hostedAccount::handleUnauthorized)
        viewModelScope.launch { noticeCenter.current.collect { item -> _state.update { it.copy(notice = item?.message) } } }
        viewModelScope.launch(container.dispatchers.default) { runCatching { vad.warmUp() } }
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
            vocabController.loadNow()
            settingsController.loadInitial()
            val (loadedLexicon, diagnosed) = withContext(container.dispatchers.io) {
                val loaded = container.coreLexicon
                val userTexts = runCatching { store.loadUserTexts() }.getOrDefault(emptyList())
                loaded to loaded.diagnose(userTexts)
            }
            lexicon = loadedLexicon
            var profile = diagnosed
            flow.turns.forEach { turn ->
                if (turn.speaker == Speaker.User && turn.text.isNotBlank()) {
                    profile = loadedLexicon.extend(profile, turn.text)
                }
            }
            lexiconProfile = profile
            if (!plan.blindTest) {
                val dueChunks = currentDueRecallChunks(reserveExpansionSlot = !loadedLexicon.isEmpty)
                val expansion = currentExpansionWords(dueChunks, flow.turns)
                plan = plan.resuming(
                    prompt = settingsController.settings.value.prompt,
                    targetChunks = dueChunks,
                    expansionWords = expansion,
                    blindTest = false,
                )
                val a1 = profile.cefrCounts[com.voca.speaker.domain.CefrLevel.A1] ?: 0
                val a2 = profile.cefrCounts[com.voca.speaker.domain.CefrLevel.A2] ?: 0
                val b1 = profile.cefrCounts[com.voca.speaker.domain.CefrLevel.B1] ?: 0
                val b2 = profile.cefrCounts[com.voca.speaker.domain.CefrLevel.B2] ?: 0
                DiagLog.log(
                    "LEX",
                    "ready entries=${loadedLexicon.entries.size} active=${profile.activeWords.size} " +
                        "cefr=$a1/$a2/$b1/$b2 awl=${profile.awlCount} level=${profile.currentLevel.label} " +
                        "due=${dueChunks.size} expand=${expansion.joinToString(",") { it.word }}",
                )
            }
            segmentController.loadAll()
            restoreActiveSessionIfNeeded()
        }
        settingsController.syncHostedRuntime(application)
        viewModelScope.launch {
            var previous = settingsController.settings.value
            settingsController.settings.drop(1).collect { next ->
                if (previous.prompt != next.prompt) {
                    val expansion = if (plan.blindTest) {
                        emptyList()
                    } else {
                        currentExpansionWords(plan.targetChunks, flow.turns, promptOverride = next.prompt)
                    }
                    plan = plan.resuming(next.prompt, plan.targetChunks, expansion, plan.blindTest)
                }
                previous = next
            }
        }
        backfillUnnamed()
        watchIdle()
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
        val priorAssistantTurns = if (event is TurnEvent.Transcribed || event is TurnEvent.TextTurn) {
            flow.turns.filter { it.speaker == Speaker.Echo && it.text.isNotBlank() }.map { it.text }
        } else emptyList()
        val prevTurnCount = flow.turns.size
        val reduction = TurnFlow.reduce(flow, event, nextTurnId = ::newTurnId)
        flow = reduction.state.copy(turns = reduction.state.turns.stampArrival(::nextTurnSeq))
        if ((event is TurnEvent.Transcribed || event is TurnEvent.TextTurn) && flow.turns.size > prevTurnCount) {
            val latestUser = flow.turns.lastOrNull { it.speaker == Speaker.User }
            if (latestUser != null) {
                recordVocabRecalls(latestUser.text, priorAssistantTurns)
                if (!lexicon.isEmpty) {
                    lexiconProfile = lexicon.extend(lexiconProfile, latestUser.text)
                }
            }
        }
        if (event is TurnEvent.TranslationDone && loadingTranslations.remove(event.turnId)) {
            expandedTranslations += event.turnId
        }
        applyEffects(reduction.effects)
        if (event is TurnEvent.ReplyComplete || event is TurnEvent.StopResponding || event is TurnEvent.PressStart) {
            attachAudioPaths()
        }
        project()
    }

    private fun recordVocabRecalls(userText: String, priorAssistantTurns: List<String>) {
        val remaining = plan.targetChunks.filterNot { it.word.lowercase() in recalledInSegment }
        if (remaining.isEmpty()) return
        val recalled = detectRecalledChunks(userText, remaining, priorAssistantTurns)
        if (recalled.isEmpty()) return
        recalled.keys.forEach { recalledInSegment += it.lowercase() }
        vocabController.recordRecall(recalled)
    }

    /**
     * 自由对练单场总目标预算为 3：生词本待复习语块优先，本机核心词库就绪时保留 1 个槽位给未激活
     * i+1 高频词，避免生词本积累较多后扩词通道长期饿死。
     */
    private fun currentDueRecallChunks(reserveExpansionSlot: Boolean = !lexicon.isEmpty): List<VocabCard> {
        val recallLimit = if (reserveExpansionSlot) MaxRecallChunks - 1 else MaxRecallChunks
        return selectRecallChunks(vocabController.vocab.value, startOfLocalDay(System.currentTimeMillis()), limit = recallLimit)
    }

    private fun currentExpansionWords(
        dueChunks: List<VocabCard>,
        turns: List<Turn>,
        promptOverride: String? = null,
    ): List<LexiconEntry> {
        if (lexicon.isEmpty) return emptyList()
        val remaining = (MaxRecallChunks - dueChunks.size).coerceAtLeast(0)
        if (remaining == 0) return emptyList()
        val prompt = promptOverride ?: settingsController.settings.value.prompt
        val memory = settingsController.memoryText.value
        val recentAssistant = turns.filter { it.speaker == Speaker.Echo }.takeLast(8).map { it.text }
        return lexicon.selectExpansionWords(
            profile = lexiconProfile,
            savedVocab = vocabController.vocab.value,
            recentAssistantTurns = recentAssistant,
            academicIntent = hasAcademicIntent(prompt, memory),
            limit = remaining,
            seed = startOfLocalDay(System.currentTimeMillis()) + segmentSeq,
        )
    }

    private fun applyEffects(effects: List<TurnEffect>) {
        effects.forEach { effect ->
            when (effect) {
                is TurnEffect.StartCapture -> beginCaptureOrRetry()
                TurnEffect.AbortCapture -> abortRecording()
                is TurnEffect.Transcribe -> launchTranscription(effect.turnId)
                is TurnEffect.RequestReply -> launchReply(effect.userTurnId, effect.echoTurnId)
                TurnEffect.CancelInFlight -> cancelInFlightNetwork()
                TurnEffect.StopPlayback -> {
                    playTurnCheckJob = playTurnCheckJob.cancelAndClear()
                    playbackController.stopPlayback()
                }
                is TurnEffect.Persist -> persistTurn(effect.turn, effect.isNew)
                is TurnEffect.Delete -> purgeTurn(effect.turnId)
                is TurnEffect.Analyze -> launchAnalysis(effect.turnId, effect.text)
                is TurnEffect.LearnVocab -> vocabController.addFromTurn(effect.turnId, effect.cards)
                is TurnEffect.Notify -> showNotice(effect.message)
            }
        }
    }

    private fun persistTurn(candidate: Turn, isNew: Boolean) {
        if (!audio.accepts(candidate.id)) return
        val turn = flow.turns.firstOrNull { it.id == candidate.id } ?: candidate
        val toSave = turn.copy(sessionId = turn.sessionId ?: sessionId, audioPath = playbackController.resolveAudioPath(turn))
        viewModelScope.launch { if (isNew) store.insertTurn(toSave) else store.updateTurn(toSave) }
    }

    private fun abortRecording() {
        cancelCaptureJobs()
        stopCaptureTimers()
        recorder.cancel()
        dropUplink()
        pendingRecording = null
    }

    private fun cancelCaptureJobs() {
        retryCaptureJob = retryCaptureJob.cancelAndClear()
        holdJob = holdJob.cancelAndClear()
    }

    private fun stopCaptureTimers() {
        timerJob = timerJob.cancelAndClear()
        playbackController.stopPreview()
        levelBuffer.fill(0f)
        _levelFrame.value += 1
    }

    private fun cancelInFlightNetwork() {
        finishRecordJob = finishRecordJob.cancelAndClear()
        transcribeJob = transcribeJob.cancelAndClear()
        replyJob = replyJob.cancelAndClear()
        playbackController.cancelActiveTtsStream()
        pendingRecording = null
    }

    /** 上一轮句柄刚释放时设备可能短暂占用，重试一次再判失败，避免快速连按时按下去没反应。 */
    private fun beginCaptureOrRetry() {
        retryCaptureJob = retryCaptureJob.cancelAndClear()
        if (tryStartCapture()) return
        retryCaptureJob = viewModelScope.launch {
            delay(180)
            if (flow.phase is TurnPhase.Recording && !tryStartCapture()) {
                dispatch(TurnEvent.CaptureFailed(recorder.lastFailure ?: CaptureFailure.Busy))
            }
        }
    }

    private fun tryStartCapture(): Boolean {
        dropUplink()
        val started = recorder.start(
            getApplication<Application>().cacheDir,
            onFrame = ::appendUplink,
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
            while (isActive) { _elapsedMs.value = SystemClock.elapsedRealtime() - startedAt; delay(80) }
        }
    }

    private fun launchTranscription(userTurnId: String) {
        val recording = pendingRecording?.takeIf { it.turnId == userTurnId }
        pendingRecording = null
        if (recording == null || (recording.pcm16k.isEmpty() && recording.oggOpus == null)) {
            dispatch(TurnEvent.TranscribeFailed(userTurnId, NoSpeech))
            return
        }
        if (!requireOnline()) {
            // 录音中掉网时需显式退出 Transcribing，避免状态机悬空并保证用户看到断网提示。
            dispatch(TurnEvent.TranscribeFailed(userTurnId, ""))
            return
        }
        val transcriber = settingsController.transcriber(turnId = userTurnId) ?: run {
            dispatch(TurnEvent.TranscribeFailed(userTurnId, FillAsrKey))
            return
        }
        transcribeJob?.cancel()
        transcribeJob = viewModelScope.launch {
            // 保存用户 24kHz PCM 与 16kHz 评测音频与云端转写并行执行，不拖慢首字延迟。
            turnUplinks.put(userTurnId, recording.pcm16k)
            val saveUserAudio = async(container.dispatchers.io) {
                playbackController.writeTurnAudio(userTurnId, Pcm.uplinkBytesToDownlink(recording.pcm16k))
            }
            val started = SystemClock.elapsedRealtime()
            val vendor = settingsController.asrVendorLabel()
            DiagLog.log("ASR", "start turn=$userTurnId vendor=$vendor ogg=${recording.oggOpus?.size ?: 0} pcm=${recording.pcm16k.size}")
            val outcome = transcriber.transcribe(RecordedAudio(recording.pcm16k, recording.oggOpus))
            val ms = SystemClock.elapsedRealtime() - started
            val userAudioPath = saveUserAudio.await()
            when (outcome) {
                is TranscribeOutcome.Done -> {
                    recordStage("ASR", "asr", ms, true, vendor, log = "done turn=$userTurnId ms=$ms chars=${outcome.text.length}")
                    dispatch(TurnEvent.Transcribed(userTurnId, outcome.text, userAudioPath, recording.durationMs))
                }
                TranscribeOutcome.Empty -> {
                    recordStage("ASR", "asr", ms, false, vendor, "empty", "empty turn=$userTurnId ms=$ms")
                    dispatch(TurnEvent.TranscribeFailed(userTurnId, "没有听清，请重说"))
                }
                is TranscribeOutcome.Failed -> {
                    recordStage("ASR", "asr", ms, false, vendor, "failed", "fail turn=$userTurnId ms=$ms notice=${outcome.notice}")
                    dispatch(TurnEvent.TranscribeFailed(userTurnId, outcome.notice))
                }
            }
        }
    }

    /** 流式对话回复与实时语音合成并行协同：合成失败不打断文字流，LLM 失败立即停播并保留用户气泡供重试。 */
    private fun launchReply(userTurnId: String?, echoTurnId: String) {
        replyJob?.cancel()
        playbackController.stopPlayback()
        if (!settingsController.canReply()) {
            dispatch(TurnEvent.ReplyFailed(userTurnId, echoTurnId, FillTextKey))
            return
        }
        if (!requireOnline()) {
            dispatch(TurnEvent.ReplyFailed(userTurnId, echoTurnId, ""))
            return
        }
        val turnScope = userTurnId ?: echoTurnId
        val recallBlock = if (plan.mode == PracticeMode.Free) {
            recallPromptBlock(plan.targetChunks, plan.blindTest)
        } else {
            modePromptBlock(plan.mode, plan.targetChunks, plan.scriptText)
        }
        val memoryText = settingsController.memoryText.value
        val pendingExpansion = if (plan.blindTest || plan.mode != PracticeMode.Free) {
            emptyList()
        } else {
            plan.expansionWords.filterNot { entry ->
                entry.word in lexiconProfile.activeWords ||
                    (entry.isAcademic && entry.word in lexiconProfile.activeAwlFamilies)
            }
        }
        val expansionBlock = expansionPromptBlock(
            words = pendingExpansion,
            profile = lexiconProfile,
            academicIntent = hasAcademicIntent(plan.prompt, memoryText),
        )
        val systemPrompt = systemPromptOf(plan.prompt, memoryText, recallBlock, expansionBlock)
        val rawHistory = dialogueHistoryUpTo(flow.turns, userTurnId)
        val openingPrompt = modeOpeningPrompt(plan.mode, plan.targetChunks, plan.scriptText)
        val history = if (rawHistory.isEmpty() && (plan.blindTest || openingPrompt != null)) {
            listOf(DialogueMessage("user", openingPrompt ?: BlindTestOpeningPrompt))
        } else {
            rawHistory
        }
        val synthesizer = settingsController.synthesizer(turnId = turnScope)
        val llmMode = settingsController.llmVendorLabel()
        val ttsMode = settingsController.ttsVendorLabel()
        val ttsVoice = settingsController.ttsVoiceLabel()
        val replyStart = SystemClock.elapsedRealtime()
        var firstDeltaMs = -1L

        replyJob = viewModelScope.launch {
            val engine = settingsController.analyzer(turnId = turnScope)
            val ttsStream = playbackController.startTtsStream(echoTurnId, synthesizer, ttsMode, replyStart) { attachAudioPaths() }
            DiagLog.log("LLM", "start turn=$echoTurnId session=${ttsStream.sessionId} llm=$llmMode tts=$ttsMode voice=$ttsVoice history=${history.size}")
            val outcome = try {
                engine.streamReply(systemPrompt, history) { delta ->
                    if (firstDeltaMs < 0L) {
                        firstDeltaMs = SystemClock.elapsedRealtime() - replyStart
                        DiagLog.log("LLM", "ttft turn=$echoTurnId ms=$firstDeltaMs")
                    }
                    dispatch(TurnEvent.AssistantDelta(echoTurnId, delta))
                    ttsStream.offer(delta)
                }
            } catch (e: CancellationException) {
                ttsStream.cancel()
                throw e
            }
            val ms = SystemClock.elapsedRealtime() - replyStart
            when (outcome) {
                is DialogueOutcome.Done -> {
                    recordStage("LLM", "llm", ms, true, llmMode, log = "done turn=$echoTurnId ms=$ms chars=${outcome.text.length}")
                    dispatch(TurnEvent.ReplyComplete(echoTurnId))
                    ttsStream.finishAndJoin()
                }
                is DialogueOutcome.Failed -> {
                    recordStage("LLM", "llm", ms, false, llmMode, "failed", "fail turn=$echoTurnId ms=$ms notice=${outcome.notice}")
                    ttsStream.cancel()
                    playbackController.stopPlayback()
                    dispatch(TurnEvent.ReplyFailed(userTurnId, echoTurnId, outcome.notice))
                }
            }
        }
    }

    private fun project() {
        val phase = flow.phase
        val activeEchoId = (phase as? TurnPhase.Responding)?.echoTurnId
        val activeEchoText = activeEchoId?.let { id -> flow.turns.firstOrNull { it.id == id }?.text }.orEmpty()
        val streamingId = activeEchoId?.takeIf { activeEchoText.isNotEmpty() }
        _streamingText.value = if (streamingId != null) activeEchoText else ""
        val projectedTurns = if (streamingId != null) {
            flow.turns.map { if (it.id == streamingId) it.copy(text = "") else it }
        } else flow.turns
        val uiPhase = when {
            phase is TurnPhase.Recording -> ChatPhase.Recording
            phase is TurnPhase.Transcribing -> ChatPhase.Transcribing
            phase is TurnPhase.Responding && streamingId == null -> ChatPhase.Thinking
            phase is TurnPhase.Responding || playbackController.playingTurnId.value != null -> ChatPhase.Speaking
            else -> ChatPhase.Idle
        }
        _state.update {
            it.copy(
                turns = projectedTurns, phase = uiPhase, notice = noticeCenter.current.value?.message,
                sessionName = continuing?.name?.ifBlank { null }, sessionId = continuing?.id,
                mode = plan.mode,
                voiceDraft = voiceDraftState,
                streamingTurnId = streamingId, failedReplyTurnId = flow.failedReplyTurnId,
                expandedTranslations = expandedTranslations.toSet(),
                loadingTranslations = loadingTranslations.toSet(),
            )
        }
    }

    private fun launchAnalysis(turnId: String, text: String) {
        val pcm = turnUplinks.get(turnId)
        val context = previousAssistantText(flow.turns, turnId)
        val assessor = settingsController.assessor(turnId = turnId)
        val vendor = settingsController.assessorVendorLabel()
        val started = SystemClock.elapsedRealtime()
        viewModelScope.launch {
            val result = evaluateTurn(settingsController.analyzer(turnId = turnId), assessor, turnId, text, context, pcm, AssessorLocale)
            val ms = SystemClock.elapsedRealtime() - started
            when (result) {
                is TurnReviewOutcome.Failed -> {
                    recordStage(null, "assess", ms, false, vendor, "failed")
                    if (result.notice.isNotBlank()) showNotice("文本分析：${result.notice}")
                    if (analysisRoute(flow.turns, turnId) == AnalysisRoute.Flow) dispatch(TurnEvent.AnalysisFailed(turnId))
                }
                is TurnReviewOutcome.Done -> {
                    val pronErr = result.pronunciationNotice?.takeIf { it.isNotBlank() }
                    recordStage(null, "assess", ms, pronErr == null, vendor, if (pronErr == null) null else "pronunciation")
                    if (pronErr != null) showNotice(pronErr)
                    val rankedVocab = lexicon.rankAnalysisVocab(
                        result.vocab,
                        academicIntent = hasAcademicIntent(plan.prompt, settingsController.memoryText.value),
                    )
                    when (analysisRoute(flow.turns, turnId)) {
                        AnalysisRoute.Flow -> dispatch(TurnEvent.AnalysisDone(turnId, result.review, rankedVocab))
                        AnalysisRoute.Store -> {
                            store.saveReview(turnId, result.review)
                            vocabController.record(rankedVocab)
                        }
                    }
                }
            }
        }
    }

    private fun recordStage(
        logTag: String?, stage: String, durationMs: Long, ok: Boolean, vendor: String,
        errorKind: String? = null, log: String? = null,
    ) {
        if (logTag != null && log != null) DiagLog.log(logTag, log)
        Telemetry.recordTiming(stage, durationMs, ok = ok, vendor = vendor, errorKind = errorKind)
        settingsController.maybeFlushTelemetry()
    }

    private fun attachAudioPaths(persistAsync: Boolean = true): List<Turn> {
        val (updated, filled) = playbackController.fillAudioPaths(flow.turns, sessionId)
        if (filled.isEmpty()) return emptyList()
        flow = flow.copy(turns = updated)
        if (persistAsync) viewModelScope.launch { filled.forEach { store.updateTurn(it) } }
        return filled
    }

    /** 按下麦克风立即本地开录，无需等待网络长连接握手。 */
    fun onRecordPressStart(): Boolean {
        cancelShadowPractice()
        ledger.touch()
        if (!settingsController.canTranscribe()) {
            showNotice(FillAsrKey)
            return false
        }
        if (!requireOnline()) return false
        // 上一轮还在跑异步 VAD 收尾时若用户抢先按下，先归零上一轮状态，避免状态机卡在 Recording。
        if (finishRecordJob?.isActive == true || flow.phase is TurnPhase.Recording) {
            finishRecordJob = finishRecordJob.cancelAndClear()
            dispatch(TurnEvent.Cancel)
        }
        dispatch(TurnEvent.PressStart)
        return true
    }

    fun onRecordArmed(armed: Boolean) = dispatch(TurnEvent.ArmCancel(armed))

    fun onRecordPressEnd(cancelled: Boolean) {
        retryCaptureJob = retryCaptureJob.cancelAndClear()
        finishRecordJob = finishRecordJob.cancelAndClear()
        if (cancelled) {
            abortRecording()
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
            val oggBytes = withContext(container.dispatchers.io) {
                clip?.path?.let { path ->
                    val file = File(path)
                    runCatching { if (file.isFile) file.readBytes() else null }.getOrNull()
                        .also { runCatching { file.delete() } }?.takeIf { it.isNotEmpty() }
                }
            }
            val silent = pcm16k.isEmpty() || withContext(container.dispatchers.default) {
                val hasSpeech = vad.hasSpeech(Pcm.bytesToShorts(pcm16k))
                val loudMs = SpeechGate.longestLoudMs(levels, VoiceRecorder.FRAME_MS.toLong())
                (!hasSpeech && SpeechGate.shouldDrop(loudMs)).also { dropped ->
                    if (dropped) DiagLog.i("CAPTURE", "silent turn", mapOf("loudMs" to loudMs))
                }
            }
            if (silent) {
                settleSilentTurn()
                return@launch
            }
            val durationMs = clip?.durationMs?.takeIf { it > 0L }
                ?: (pcm16k.size.toLong() * 1000L / (Pcm.UPLINK_RATE * 2))
            pendingRecording = PendingRecording(userTurnId, pcm16k, oggBytes, durationMs)
            dispatch(TurnEvent.CommitRecording)
        }
    }

    /** 免提态暂停与恢复：串行化 hold 与 resume，防止快速连点暂停再恢复时撞上尚未收尾的采集线程。 */
    fun onRecordHold(held: Boolean) {
        if (held) timerJob = timerJob.cancelAndClear()
        playbackController.stopPreview()
        val prior = holdJob
        holdJob = viewModelScope.launch {
            prior?.join()
            if (held) {
                recorder.hold()?.let(playbackController::showPreview)
                return@launch
            }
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

    private fun requireOnline(): Boolean {
        if (isOnline.value) return true
        showNotice(OfflineNotice)
        return false
    }

    private fun requireReplyReady(): Boolean {
        if (settingsController.canReply()) return true
        showNotice(FillTextKey)
        return false
    }

    /** 文字发送：直接落用户气泡并并行触发回复与分析。 */
    fun sendText(text: String) {
        if (text.isBlank() || !requireOnline() || !requireReplyReady()) return
        if (finishRecordJob?.isActive == true) {
            finishRecordJob = finishRecordJob.cancelAndClear()
            dispatch(TurnEvent.Cancel)
        }
        dispatch(TurnEvent.TextTurn(text))
    }

    fun stopResponding() = dispatch(TurnEvent.StopResponding)
    fun retryReply(userTurnId: String) { if (requireOnline() && requireReplyReady()) dispatch(TurnEvent.RetryReply(userTurnId)) }
    fun retryAnalysis(turnId: String) { if (requireOnline()) dispatch(TurnEvent.RetryAnalysis(turnId)) }

    /** 切换气泡译文展开态：已有译文离线也可直接展开/收起，未译过时先查网络再发起翻译并防重入。 */
    fun toggleTranslate(turnId: String) {
        if (expandedTranslations.remove(turnId)) {
            project()
            return
        }
        val turn = turnById(turnId) ?: return
        if (turn.text.isBlank()) return
        if (!turn.translation.isNullOrBlank()) {
            expandedTranslations += turnId
            project()
            return
        }
        if (turnId in loadingTranslations) return
        if (!requireOnline()) return
        val noticeBefore = noticeCenter.current.value?.id
        loadingTranslations += turnId
        project()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val translated = translate(turnId)
                if (translated != null) {
                    val current = turnById(turnId)
                    if (current == null) {
                        loadingTranslations.remove(turnId)
                        project()
                    } else if (!current.translation.isNullOrBlank() && loadingTranslations.remove(turnId)) {
                        expandedTranslations += turnId
                        project()
                    }
                    // 译文正通过 TranslationDone 进状态机，等 handle() 同帧落译文与展开态，避免单帧闪烁。
                } else if (loadingTranslations.remove(turnId)) {
                    project()
                    if (turnById(turnId) != null && noticeCenter.current.value?.id == noticeBefore) {
                        showNotice(TranslateFailedNotice)
                    }
                }
            } catch (e: CancellationException) {
                loadingTranslations.remove(turnId)
                throw e
            }
        }
        translationJobs[turnId] = job
        job.invokeOnCompletion { translationJobs.remove(turnId, job) }
        job.start()
    }

    suspend fun translate(turnId: String): String? {
        val turn = turnById(turnId) ?: return null
        if (turn.text.isBlank()) return null
        turn.translation?.let { return it }
        val translated = settingsController.analyzer().translate(turn.text) ?: return null
        // 翻译请求在飞期间该轮可能已被删：先核对删标再只更新在库行，防止译文把已删轮次写活。
        if (!audio.accepts(turnId)) return null
        val target = (turnById(turnId) ?: turn).copy(translation = translated)
        if (!withContext(container.dispatchers.io) { store.updateTurn(target) }) return null
        if (turnById(turnId) != null) dispatch(TurnEvent.TranslationDone(turnId, translated))
        return translated
    }

    fun setSaved(turnId: String, saved: Boolean) {
        flow.turns.firstOrNull { it.id == turnId }?.let { turn ->
            if (turn.saved == saved) return
            flow = flow.copy(turns = flow.turns.map { if (it.id == turnId) it.copy(saved = saved) else it })
            project()
        }
        viewModelScope.launch { store.setSaved(turnId, saved) }
        if (saved) showNotice("已收进生词本")
    }

    fun playTurn(turnId: String) {
        val turn = turnById(turnId) ?: return
        playTurnCheckJob = playTurnCheckJob.cancelAndClear()
        // 本地用户录音或在线播放直接走原路径；离线回放助手轮先查本地缓存，无缓存才拦断网。
        if (isOnline.value || turn.speaker == Speaker.User) {
            playbackController.playTurnAudio(turn) { attachAudioPaths() }
            return
        }
        playTurnCheckJob = viewModelScope.launch {
            val pcm = container.turnAudioStore.read(turn.id)
            if (pcm != null) {
                playbackController.playLocalTurn(turn.id, pcm)
            } else if (requireOnline()) {
                playbackController.playTurnAudio(turn) { attachAudioPaths() }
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
        val wasStreamingEcho = turnId == (flow.phase as? TurnPhase.Responding)?.echoTurnId
        if (wasStreamingEcho) {
            // 删掉正在流式吐字的助手轮时先截断缓冲与在飞请求，再移出列表并通知状态机停响应，防止残句写回复活。
            transcriptFlush = transcriptFlush.cancelAndClear()
            transcript.drain()
            cancelInFlightNetwork()
        }
        translationJobs.remove(turnId)?.cancel()
        val removedExpanded = expandedTranslations.remove(turnId)
        val removedLoading = loadingTranslations.remove(turnId)
        playbackController.stopPlayback()
        if (wasStreamingEcho || flow.turns.any { it.id == turnId } || removedExpanded || removedLoading) {
            flow = flow.copy(
                turns = flow.turns.minusTurn(turnId),
                failedReplyTurnId = flow.failedReplyTurnId.takeUnless { it == turnId },
                createdEchoTurnId = if (wasStreamingEcho) turnId else flow.createdEchoTurnId,
            )
            project()
        }
        if (wasStreamingEcho) dispatch(TurnEvent.StopResponding)
        purgeTurn(turnId)
    }

    private fun purgeTurn(turnId: String) {
        turnUplinks.remove(turnId)
        audio.delete(turnId)
        playbackController.forgetTurnAudio(turnId)
        viewModelScope.launch { store.deleteTurn(turnId) }
    }

    private fun turnById(turnId: String): Turn? = flow.turns.firstOrNull { it.id == turnId }

    private fun isRecordingActive(): Boolean =
        flow.phase is TurnPhase.Recording || finishRecordJob?.isActive == true || pendingRecording != null

    private fun cancelTranslationJobs() {
        translationJobs.values.forEach { it.cancel() }
        translationJobs.clear()
        loadingTranslations.clear()
    }

    private fun clearTranslationState() {
        cancelTranslationJobs()
        expandedTranslations.clear()
    }

    private fun stopActiveWork() {
        cancelShadowPractice()
        playTurnCheckJob = playTurnCheckJob.cancelAndClear()
        cancelTranslationJobs()
        abortRecording()
        cancelInFlightNetwork()
        playbackController.stopAll()
    }

    private fun endSegment(): Boolean {
        if (isRecordingActive()) {
            showNotice("当前录音未发送，已取消切换")
            return false
        }
        val ended = ledger.closeIfOpen() ?: return true
        val closedTurns = flow.turns
        stopActiveWork()
        attachAudioPaths()
        flow = flow.copy(phase = TurnPhase.Idle, cancelArmed = false, failedReplyTurnId = null, createdEchoTurnId = null)
        noticeCenter.dismiss()
        project()
        if (closedTurns.isNotEmpty()) {
            val mode = plan.mode
            viewModelScope.launch { segmentController.closeAndRecord(ended.toClosure(mode = mode), closedTurns) }
        }
        return true
    }

    /** 删除当前正在进行的会话时直接放弃本段并起新段，绝不走 endSegment() 防止已删会话被收段写活。 */
    private fun abandonSegment() {
        resumeJob = resumeJob.cancelAndClear()
        transcriptFlush = transcriptFlush.cancelAndClear()
        transcript.drain()
        stopActiveWork()
        ledger.discard()
        ledger.begin()
        noticeCenter.dismiss()
        resetSegmentState()
    }

    private fun rollSegment() { if (endSegment()) beginSegment() }

    private fun beginSegment() {
        resumeJob = resumeJob.cancelAndClear()
        ledger.begin()
        resetSegmentState()
    }

    private fun resetSegmentState(
        turns: List<Turn> = emptyList(),
        resumed: SessionRecord? = null,
        targetChunks: List<VocabCard> = currentDueRecallChunks(),
        blindTest: Boolean = false,
        mode: PracticeMode = resumed?.mode ?: if (blindTest) PracticeMode.BlindRecall else PracticeMode.Free,
        scriptText: String = "",
    ) {
        segmentSeq += 1
        recalledInSegment.clear()
        draftTranscribeJob = draftTranscribeJob.cancelAndClear()
        voiceDraftState = null
        draftPcm16k = ByteArray(0)
        val expansion = if (blindTest || mode != PracticeMode.Free) emptyList() else currentExpansionWords(targetChunks, turns)
        plan = plan.resuming(
            prompt = settingsController.settings.value.prompt,
            targetChunks = targetChunks,
            expansionWords = expansion,
            blindTest = blindTest || mode == PracticeMode.BlindRecall,
            mode = mode,
            scriptText = scriptText,
        )
        continuing = resumed
        savedState[KEY_ACTIVE_SESSION_ID] = resumed?.id
        clearTranslationState()
        playbackController.clearRecordedTurns()
        vocabController.clearTurnCache()
        audio.reset()
        turnUplinks.clear()
        dropUplink()
        flow = TurnFlowState(turns = turns)
        project()
    }

    /** 进程被系统回收后自动回到上次正在续聊的历史会话；若用户冷启已抢先开聊则不打断。 */
    private fun restoreActiveSessionIfNeeded() {
        val savedId = savedState.get<String>(KEY_ACTIVE_SESSION_ID)?.takeIf { it.isNotBlank() } ?: return
        if (continuing != null || flow.turns.isNotEmpty() || flow.phase != TurnPhase.Idle || resumeJob?.isActive == true) {
            return
        }
        val record = segmentController.sessions.value.firstOrNull { it.id == savedId }
        if (record == null) {
            savedState[KEY_ACTIVE_SESSION_ID] = null
            return
        }
        resumeSession(record)
    }

    fun resumeSession(record: SessionRecord) {
        if (!endSegment()) return
        resumeJob?.cancel()
        resumeJob = viewModelScope.launch {
            val turns = runCatching { store.transcript(record.id) }.getOrDefault(emptyList())
            if (!isActive) return@launch
            ledger.adopt(record.id, record.startedAt)
            resetSegmentState(turns = turns, resumed = record)
        }
    }

    fun leaveSession() { if (continuing != null) rollSegment() }
    fun startNewSession() = rollSegment()

    /** 空舞台横滑切换当前会话玩法（不打断已有轮次）。 */
    fun selectStageMode(mode: PracticeMode) {
        if (flow.turns.isNotEmpty()) return
        plan = plan.copy(mode = mode, blindTest = mode == PracticeMode.BlindRecall)
        project()
    }

    /** 按指定训练模式开启新会话（自由对练、语块特训、盲测复习、诊断提炼、雅思迁移、台词半句）。 */
    fun startSessionWithMode(
        mode: PracticeMode,
        selectedChunks: List<VocabCard> = emptyList(),
        scriptText: String = "",
    ): Boolean {
        val needsOpening = modeOpeningPrompt(mode, selectedChunks, scriptText) != null
        if (needsOpening && (!requireOnline() || !requireReplyReady())) return false
        val chunks = when {
            selectedChunks.isNotEmpty() -> selectedChunks
            mode == PracticeMode.BlindRecall || mode == PracticeMode.ChunkDrill ->
                selectBlindTestChunks(vocabController.vocab.value, startOfLocalDay(System.currentTimeMillis()))
            else -> currentDueRecallChunks()
        }
        if (!endSegment()) return false
        resumeJob = resumeJob.cancelAndClear()
        ledger.begin()
        resetSegmentState(
            targetChunks = chunks,
            blindTest = mode == PracticeMode.BlindRecall,
            mode = mode,
            scriptText = scriptText,
        )
        if (needsOpening) {
            dispatch(TurnEvent.RequestOpening)
        }
        return true
    }

    /** B6 转文字草稿：将当前免手持或暂停态录音转写到可编辑草稿卡，不自动发送。 */
    fun requestTranscribeToDraft() {
        val userTurnId = (flow.phase as? TurnPhase.Recording)?.userTurnId ?: return
        retryCaptureJob = retryCaptureJob.cancelAndClear()
        finishRecordJob = finishRecordJob.cancelAndClear()
        stopCaptureTimers()
        val pendingHold = holdJob
        holdJob = null
        draftTranscribeJob = draftTranscribeJob.cancelAndClear()
        draftTranscribeJob = viewModelScope.launch {
            pendingHold?.join()
            val levels = recorder.peekLevels()
            val clip = recorder.finish()
            val pcm16k = takeUplink()
            val oggBytes = withContext(container.dispatchers.io) {
                clip?.path?.let { path ->
                    val file = File(path)
                    runCatching { if (file.isFile) file.readBytes() else null }.getOrNull()
                        .also { runCatching { file.delete() } }?.takeIf { it.isNotEmpty() }
                }
            }
            val silent = pcm16k.isEmpty() || withContext(container.dispatchers.default) {
                val hasSpeech = vad.hasSpeech(Pcm.bytesToShorts(pcm16k))
                val loudMs = SpeechGate.longestLoudMs(levels, VoiceRecorder.FRAME_MS.toLong())
                !hasSpeech && SpeechGate.shouldDrop(loudMs)
            }
            if (silent) {
                settleSilentTurn()
                return@launch
            }
            val durationMs = clip?.durationMs?.takeIf { it > 0L }
                ?: (pcm16k.size.toLong() * 1000L / (Pcm.UPLINK_RATE * 2))
            dispatch(TurnEvent.Cancel)
            if (!requireOnline()) return@launch
            val transcriber = settingsController.transcriber(turnId = userTurnId) ?: run {
                showNotice(FillAsrKey)
                return@launch
            }
            val audioPath = withContext(container.dispatchers.io) {
                playbackController.writeTurnAudio(userTurnId, Pcm.uplinkBytesToDownlink(pcm16k))
            }
            draftPcm16k = pcm16k
            voiceDraftState = VoiceDraftState(
                turnId = userTurnId,
                text = "",
                durationMs = durationMs,
                audioPath = audioPath,
                transcribing = true,
            )
            project()
            when (val outcome = transcriber.transcribe(RecordedAudio(pcm16k, oggBytes))) {
                is TranscribeOutcome.Done -> {
                    voiceDraftState = voiceDraftState?.copy(text = outcome.text, transcribing = false)
                    project()
                }
                TranscribeOutcome.Empty -> {
                    voiceDraftState = null
                    draftPcm16k = ByteArray(0)
                    showNotice("没有听清，请重说")
                    project()
                }
                is TranscribeOutcome.Failed -> {
                    voiceDraftState = null
                    draftPcm16k = ByteArray(0)
                    showNotice(outcome.notice)
                    project()
                }
            }
        }
    }

    fun updateVoiceDraftText(text: String) {
        val current = voiceDraftState ?: return
        voiceDraftState = current.copy(text = text)
        project()
    }

    fun discardVoiceDraft() {
        draftTranscribeJob = draftTranscribeJob.cancelAndClear()
        voiceDraftState = null
        draftPcm16k = ByteArray(0)
        project()
    }

    fun playVoiceDraftPreview() {
        val draft = voiceDraftState ?: return
        val path = draft.audioPath ?: return
        viewModelScope.launch {
            val pcm = withContext(container.dispatchers.io) {
                runCatching { File(path).takeIf { it.isFile }?.readBytes() }.getOrNull()
            }
            if (pcm != null && pcm.isNotEmpty()) {
                playbackController.playLocalTurn(draft.turnId, pcm)
            }
        }
    }

    fun sendVoiceDraft() {
        val draft = voiceDraftState ?: return
        val clean = draft.text.trim()
        if (clean.isEmpty() || !requireOnline() || !requireReplyReady()) return
        val pcm = draftPcm16k
        voiceDraftState = null
        draftPcm16k = ByteArray(0)
        if (pcm.isNotEmpty()) {
            turnUplinks.put(draft.turnId, pcm)
        }
        // 复用主流程：带着原声音频路径与时长发送，保留发音评测能力。
        flow = flow.copy(phase = TurnPhase.Transcribing(draft.turnId))
        dispatch(TurnEvent.Transcribed(draft.turnId, clean, draft.audioPath, draft.durationMs))
    }

    /** 陪练气泡下点击 + 语块芯片，即时收入本机生词库。 */
    fun quickSaveChunk(word: String, example: String) {
        val clean = word.trim()
        if (clean.isEmpty()) return
        val card = VocabCard(
            id = "quick-${clean.lowercase()}",
            word = clean,
            phonetic = "",
            meaning = "",
            example = example.trim(),
            highlight = clean,
            repeats = 1,
        )
        viewModelScope.launch { vocabController.record(listOf(card)) }
        showNotice("已收进语块：$clean")
    }

    /** 完成首装引导，此后冷启动直达空舞台。 */
    fun completeOnboarding() {
        settingsController.updateSettings { it.copy(onboardingCompleted = true) }
    }

    /** E3 盲测：准备最多 3 条待复习语块及对应场景题，支持三阶渐进提示与结算。 */
    fun openBlindTest(cards: List<VocabCard>? = null): Boolean {
        val picked = (cards ?: selectBlindTestChunks(
            vocabController.vocab.value,
            startOfLocalDay(System.currentTimeMillis()),
        )).take(MaxRecallChunks)
        if (picked.isEmpty()) {
            showNotice("还没有可测试的语块")
            return false
        }
        val items = picked.map { card ->
            BlindTestItem(
                card = card,
                scenario = defaultBlindScenario(card),
                contextHint = defaultBlindContextHint(card),
            )
        }
        _blindTestState.value = BlindTestState(items = items, currentIndex = 0, loading = false, finished = false)
        return true
    }

    fun revealBlindScaffold(step: ScaffoldStep) {
        _blindTestState.update { state ->
            val idx = state.currentIndex
            if (idx !in state.items.indices) return@update state
            val updated = state.items.toMutableList()
            val cur = updated[idx]
            val nextStep = when {
                cur.revealedStep == null -> step
                step.ordinal > cur.revealedStep.ordinal -> step
                else -> cur.revealedStep
            }
            updated[idx] = cur.copy(revealedStep = nextStep)
            state.copy(items = updated)
        }
    }

    fun submitBlindAnswer(answer: String) {
        val clean = answer.trim()
        if (clean.isEmpty()) return
        val state = _blindTestState.value
        val idx = state.currentIndex
        if (idx !in state.items.indices || state.finished) return
        val item = state.items[idx]
        val hit = containsChunk(clean, item.card.word)
        val outcome = when {
            hit && item.revealedStep == null -> BlindOutcome.Active
            hit -> BlindOutcome.Hinted
            else -> BlindOutcome.Missed
        }
        if (outcome == BlindOutcome.Active || outcome == BlindOutcome.Hinted) {
            val mastery = if (outcome == BlindOutcome.Active) VocabMastery.Mastered else VocabMastery.Prompted
            vocabController.recordRecall(mapOf(item.card.word to mastery))
        }
        val updated = state.items.toMutableList()
        updated[idx] = item.copy(outcome = outcome)
        val nextIdx = idx + 1
        _blindTestState.value = state.copy(
            items = updated,
            currentIndex = nextIdx.coerceAtMost(updated.lastIndex),
            finished = nextIdx >= updated.size,
        )
    }

    fun skipBlindItem() {
        val state = _blindTestState.value
        val idx = state.currentIndex
        if (idx !in state.items.indices || state.finished) return
        val updated = state.items.toMutableList()
        updated[idx] = updated[idx].copy(outcome = BlindOutcome.Missed)
        val nextIdx = idx + 1
        _blindTestState.value = state.copy(
            items = updated,
            currentIndex = nextIdx.coerceAtMost(updated.lastIndex),
            finished = nextIdx >= updated.size,
        )
    }

    fun startBlindVoice(): Boolean {
        if (!settingsController.canTranscribe()) {
            showNotice(FillAsrKey)
            return false
        }
        if (!requireOnline()) return false
        playbackController.stopPlayback()
        dropShadowUplink()
        val started = recorder.start(
            getApplication<Application>().cacheDir,
            onFrame = ::appendShadowUplink,
            onLevel = ::pushLevel,
            onInterrupted = { cause ->
                viewModelScope.launch {
                    _blindRecording.value = false
                    stopCaptureTimers()
                    showNotice(cause.notice)
                }
            },
        )
        if (!started) {
            showNotice((recorder.lastFailure ?: CaptureFailure.Busy).notice)
            return false
        }
        startedAt = SystemClock.elapsedRealtime()
        _elapsedMs.value = 0L
        startTimer()
        _blindRecording.value = true
        return true
    }

    fun stopBlindVoice(cancelled: Boolean) {
        _blindRecording.value = false
        stopCaptureTimers()
        if (cancelled) {
            recorder.cancel()
            dropShadowUplink()
            return
        }
        blindVoiceJob = blindVoiceJob.cancelAndClear()
        blindVoiceJob = viewModelScope.launch {
            val levels = recorder.peekLevels()
            val clip = recorder.finish()
            val pcm16k = takeShadowUplink()
            val oggBytes = withContext(container.dispatchers.io) {
                clip?.path?.let { path ->
                    val file = File(path)
                    runCatching { if (file.isFile) file.readBytes() else null }.getOrNull()
                        .also { runCatching { file.delete() } }?.takeIf { it.isNotEmpty() }
                }
            }
            val silent = pcm16k.isEmpty() || withContext(container.dispatchers.default) {
                val hasSpeech = vad.hasSpeech(Pcm.bytesToShorts(pcm16k))
                val loudMs = SpeechGate.longestLoudMs(levels, VoiceRecorder.FRAME_MS.toLong())
                !hasSpeech && SpeechGate.shouldDrop(loudMs)
            }
            if (silent) {
                showNotice(NoSpeech)
                return@launch
            }
            val transcriber = settingsController.transcriber(turnId = newTurnId("blind")) ?: run {
                showNotice(FillAsrKey)
                return@launch
            }
            _blindTranscribing.value = true
            try {
                when (val outcome = transcriber.transcribe(RecordedAudio(pcm16k, oggBytes))) {
                    is TranscribeOutcome.Done -> submitBlindAnswer(outcome.text)
                    TranscribeOutcome.Empty -> showNotice("没有听清，请重说")
                    is TranscribeOutcome.Failed -> showNotice(outcome.notice)
                }
            } finally {
                _blindTranscribing.value = false
            }
        }
    }

    fun restartBlindTest() {
        val currentCards = _blindTestState.value.items.map { it.card }.ifEmpty { null }
        openBlindTest(currentCards)
    }

    fun closeBlindTest() {
        blindVoiceJob = blindVoiceJob.cancelAndClear()
        if (_blindRecording.value) {
            _blindRecording.value = false
            stopCaptureTimers()
            recorder.cancel()
            dropShadowUplink()
        }
        _blindTranscribing.value = false
    }

    /** 从生词库发起语块盲测会话：挑选最多三条待复习语块开新段并由陪练先抛出第一道真实场景。 */
    fun startVocabBlindTest(): Boolean {
        if (!requireOnline() || !requireReplyReady()) return false
        val selected = selectBlindTestChunks(vocabController.vocab.value, startOfLocalDay(System.currentTimeMillis()))
        if (selected.isEmpty()) {
            showNotice("还没有可测试的语块")
            return false
        }
        if (!endSegment()) return false
        resumeJob = resumeJob.cancelAndClear()
        ledger.begin()
        resetSegmentState(targetChunks = selected, blindTest = true)
        dispatch(TurnEvent.RequestOpening)
        return true
    }
    fun loadSessions() { viewModelScope.launch { segmentController.loadAll() } }
    fun backfillUnnamed() { viewModelScope.launch { segmentController.backfillUnnamed() } }
    fun deleteSession(sessionId: String) {
        viewModelScope.launch { segmentController.deleteSession(sessionId, continuing?.id, ::abandonSegment) }
    }
    fun deleteSessions(sessionIds: List<String>) {
        if (sessionIds.isNotEmpty()) {
            viewModelScope.launch { segmentController.deleteSessions(sessionIds.toSet(), continuing?.id, ::abandonSegment) }
        }
    }
    fun renameSession(sessionId: String, name: String) {
        val clean = name.trim().ifEmpty { return }
        segmentController.renameSession(sessionId, clean)
        if (continuing?.id == sessionId) {
            continuing = continuing?.copy(name = clean, manualName = true)
            project()
        }
    }

    fun playbackState(): PlaybackState = playbackController.playbackState(_state.value.streamingTurnId)
    fun togglePreviewPlayback() = playbackController.togglePreview()
    fun speakCard(card: VocabCard) {
        if (card.example.isBlank() && card.word.isBlank()) return
        if (!requireOnline()) return
        playbackController.speakCard(card)
    }
    fun speakText(text: String) {
        if (text.isBlank()) return
        if (!requireOnline()) return
        if (_shadowState.value is ShadowState.Recording) cancelShadowPractice()
        playbackController.speakText(text)
    }

    /** 评测抽屉改写句声学跟读：独占本地录音与发音评测通道，与主对话互不串线。 */
    fun startShadowPractice(targetText: String): Boolean {
        val clean = targetText.trim()
        if (clean.isEmpty() || isRecordingActive()) return false
        if (!requireOnline()) return false
        if (settingsController.assessor() == null) {
            showNotice(FillAssessorNotice)
            return false
        }
        cancelShadowPractice()
        playbackController.stopPlayback()
        dropShadowUplink()
        val started = recorder.start(
            getApplication<Application>().cacheDir,
            onFrame = ::appendShadowUplink,
            onLevel = ::pushLevel,
            onInterrupted = { cause ->
                viewModelScope.launch {
                    cancelShadowPractice()
                    showNotice(cause.notice)
                }
            },
        )
        if (!started) {
            showNotice((recorder.lastFailure ?: CaptureFailure.Busy).notice)
            return false
        }
        startedAt = SystemClock.elapsedRealtime()
        _elapsedMs.value = 0L
        startTimer()
        _shadowState.value = ShadowState.Recording(clean)
        return true
    }

    fun stopShadowPractice() {
        val recording = _shadowState.value as? ShadowState.Recording ?: return
        stopCaptureTimers()
        _shadowState.value = ShadowState.Assessing(recording.targetText)
        shadowJob?.cancel()
        shadowJob = viewModelScope.launch {
            val levels = recorder.peekLevels()
            val clip = recorder.finish()
            clip?.path?.let { path -> runCatching { File(path).delete() } }
            val pcm16k = takeShadowUplink()
            val silent = pcm16k.isEmpty() || withContext(container.dispatchers.default) {
                val hasSpeech = vad.hasSpeech(Pcm.bytesToShorts(pcm16k))
                val loudMs = SpeechGate.longestLoudMs(levels, VoiceRecorder.FRAME_MS.toLong())
                !hasSpeech && SpeechGate.shouldDrop(loudMs)
            }
            if (silent) {
                _shadowState.value = ShadowState.Idle
                showNotice(NoSpeech)
                return@launch
            }
            val assessor = settingsController.assessor(turnId = newTurnId("shadow"))
            if (assessor == null) {
                _shadowState.value = ShadowState.Idle
                showNotice(FillAssessorNotice)
                return@launch
            }
            val outcome = assessPronunciation(
                text = recording.targetText,
                assessor = assessor,
                pcm = pcm16k,
                locale = AssessorLocale,
            )
            val review = outcome.review
            if (review != null) {
                _shadowState.value = ShadowState.Result(recording.targetText, review)
            } else {
                _shadowState.value = ShadowState.Idle
                outcome.notice?.takeIf { it.isNotBlank() }?.let(::showNotice)
            }
        }
    }

    fun cancelShadowPractice() {
        shadowJob = shadowJob.cancelAndClear()
        if (_shadowState.value is ShadowState.Recording) {
            stopCaptureTimers()
            recorder.cancel()
        }
        dropShadowUplink()
        if (_shadowState.value != ShadowState.Idle) {
            _shadowState.value = ShadowState.Idle
        }
    }

    fun probeProvider(group: ProviderGroup) {
        if (!requireOnline()) return
        settingsController.probeGroup(group)
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) = settingsController.updateSettings(transform)
    fun updateMemory(text: String) = settingsController.updateMemory(text)
    fun loadModels(providerId: String) = settingsController.loadModels(providerId)
    fun refreshRemoteConfig() = settingsController.syncHostedRuntime(getApplication<Application>())
    suspend fun checkForUpdates(): UpdateCheckResult = settingsController.checkForUpdates()
    suspend fun submitFeedback(message: String, contact: String, includeLog: Boolean): FeedbackResult =
        settingsController.submitFeedback(getApplication<Application>(), message, contact, includeLog)
    suspend fun uploadDiagLog(): Boolean = settingsController.uploadDiagLog(getApplication<Application>())

    fun saveTurnVocab(turnId: String) = vocabController.save(turnId)
    fun loadVocab() = vocabController.load()
    fun deleteVocab(word: String) = vocabController.remove(word)
    fun restoreVocab(card: VocabCard) = vocabController.restore(card)

    fun sendHostedOtp(email: String) = hostedAccount.sendEmailOtp(email)
    fun verifyHostedOtp(email: String, code: String) = hostedAccount.verifyEmailOtp(email, code)
    fun refreshHostedAccount() = hostedAccount.refreshAccount()
    fun requestHostedTopup(pack: TopupPack = TopupPack.Standard) = hostedAccount.requestTopup(pack)
    fun requestHostedSubscription(planId: String) = hostedAccount.requestSubscriptionCheckout(planId)
    fun modifyHostedSubscription(action: String, targetPlanId: String = "") = hostedAccount.modifySubscription(action, targetPlanId)
    fun signHostedAutoRenewal(packId: String, triggerCredits: Long) = hostedAccount.signAutoRenewal(packId, triggerCredits)
    fun disableHostedAutoRenewal() = hostedAccount.disableAutoRenewal()
    fun consumePendingTopupUrl(url: String) = hostedAccount.consumePendingTopupUrl(url)
    fun consumeTopupSuccess() = hostedAccount.consumeTopupSuccess()
    fun onHostedForegroundResume() = hostedAccount.onForegroundResume()
    fun redeemHostedCode(code: String) = hostedAccount.redeemCode(code)
    fun toggleHostedEnabled(enabled: Boolean) = hostedAccount.toggleEnabled(enabled)
    fun selectHostedVoice(voice: String) = hostedAccount.selectVoice(voice)
    fun logoutHosted() = hostedAccount.logout()
    fun deleteHostedAccount() = hostedAccount.deleteAccount()
    fun updateHostedCredits(credits: Long) = hostedAccount.updateCredits(credits)

    private fun onHostedAutoRenewed(addedCredits: Long) {
        if (addedCredits <= 0L) return
        showNotice("已自动续购 +$addedCredits Credits")
        hostedAccount.refreshAccount()
    }

    fun dismissNotice(id: Long? = null) = noticeCenter.dismiss(id)
    fun showNotice(message: String) = noticeCenter.show(message)
    fun showActionNotice(
        message: String,
        actionLabel: String,
        durationMs: Long = 5_000L,
        onAction: () -> Unit,
    ) = noticeCenter.showAction(message, actionLabel, durationMs, onAction)
    fun triggerNoticeAction(id: Long) = noticeCenter.triggerAction(id)

    private fun pushLevel(level: Float) {
        for (i in 0 until BarCount - 1) levelBuffer[i] = levelBuffer[i + 1]
        levelBuffer[BarCount - 1] = level
        _levelFrame.value += 1
    }

    private fun settleSilentTurn() {
        recorder.cancel()
        playbackController.stopPreview()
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

    private fun takeUplink(): ByteArray = synchronized(uplinkLock) { uplink.toByteArray().also { uplink.reset() } }
    private fun dropUplink() = synchronized(uplinkLock) { uplink.reset() }

    private fun appendShadowUplink(frame: ShortArray) {
        synchronized(shadowUplinkLock) {
            if (shadowUplink.size() >= MaxShadowUplinkBytes) return
            for (sample in frame) {
                val value = sample.toInt()
                shadowUplink.write(value and 0xFF)
                shadowUplink.write((value shr 8) and 0xFF)
            }
        }
    }

    private fun takeShadowUplink(): ByteArray =
        synchronized(shadowUplinkLock) { shadowUplink.toByteArray().also { shadowUplink.reset() } }

    private fun dropShadowUplink() = synchronized(shadowUplinkLock) { shadowUplink.reset() }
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
                if (flow.turns.isEmpty() || !ledger.idleDue(isRecordingActive())) continue
                if (endSegment()) beginSegment()
            }
        }
    }

    override fun onCleared() {
        unregisterTrim()
        VocaNet.setUnauthorizedHandler(null)
        events.close()
        cancelShadowPractice()
        playTurnCheckJob = playTurnCheckJob.cancelAndClear()
        cancelTranslationJobs()
        cancelCaptureJobs()
        cancelInFlightNetwork()
        recorder.cancel()
        playbackController.release()
        vad.close()
        timerJob?.cancel()
        persistOnExit()
        super.onCleared()
    }

    private fun persistOnExit() {
        val ended = ledger.closeIfOpen() ?: return
        if (flow.turns.isEmpty()) return
        val filled = attachAudioPaths(persistAsync = false)
        runBlocking {
            withTimeoutOrNull(ExitPersistMs) {
                runCatching {
                    filled.forEach { store.updateTurn(it) }
                    store.closeSession(ended.id, ended.startedAt)
                }.onFailure { DiagLog.w(Tag, "exit persist failed", error = it) }
            }
        }
    }

    companion object {
        const val BarCount = 34
        internal const val KEY_ACTIVE_SESSION_ID = "active_session_id"
        private const val OfflineNotice = "网络未连接，请检查网络"
        private const val TranslateFailedNotice = "翻译失败，请稍后重试"
        private const val FillAssessorNotice = "请先在设置中配置发音评测"
        private const val TranscriptWindowMs = 32L
        private const val Tag = "ChatViewModel"
        private const val CopyLabel = "Voca"
        private const val AssessorLocale = "en-US"
        private const val ExitPersistMs = 2_000L
        /** 单轮最长支持 5 分钟录音（16kHz 16bit 单声道约 9.6MB）。 */
        private const val MaxUplinkBytes = 16_000 * 2 * 300
        /** 改写句跟读上限 30 秒，与短音频评测上限对齐。 */
        private const val MaxShadowUplinkBytes = 16_000 * 2 * 30
    }
}

private fun Job?.cancelAndClear(): Job? = null.also { this?.cancel() }

private class PendingRecording(val turnId: String, val pcm16k: ByteArray, val oggOpus: ByteArray?, val durationMs: Long)

/** 从当前会话轮次构建发给文本模型的消息列表，截至指定 userTurnId（含）。 */
internal fun dialogueHistoryUpTo(turns: List<Turn>, userTurnId: String?): List<DialogueMessage> {
    val idx = userTurnId?.let { id -> turns.indexOfLast { it.id == id } } ?: -1
    val cut = if (idx >= 0) turns.subList(0, idx + 1) else turns
    return cut.mapNotNull { turn ->
        val text = turn.text.trim().ifEmpty { return@mapNotNull null }
        DialogueMessage(role = if (turn.speaker == Speaker.User) "user" else "assistant", content = text)
    }
}

internal fun autoNameTarget(last: SessionRecord?, endedId: String, name: String): SessionRecord? =
    last?.takeIf { it.id == endedId && !it.manualName }?.copy(name = name)

internal enum class AnalysisRoute { Flow, Store }

internal fun analysisRoute(turns: List<Turn>, turnId: String): AnalysisRoute =
    if (turns.any { it.id == turnId }) AnalysisRoute.Flow else AnalysisRoute.Store

internal const val NoSpeech = "没有听到声音"

internal fun List<Turn>.minusTurn(turnId: String): List<Turn> = filterNot { it.id == turnId }

private fun defaultBlindScenario(card: VocabCard): String {
    val meaning = card.meaning.trim()
    val masked = if (card.example.isNotBlank()) {
        card.example.replace(Regex(Regex.escape(card.word), RegexOption.IGNORE_CASE), "_____")
    } else ""
    return when {
        meaning.isNotEmpty() -> "How would you naturally say “$meaning” in English right now?"
        masked.isNotEmpty() -> "Complete this sentence naturally: $masked"
        else -> "Use the target expression naturally in a short sentence about your day."
    }
}

private fun defaultBlindContextHint(card: VocabCard): String {
    val meaning = card.meaning.trim()
    return when {
        meaning.isNotEmpty() -> meaning
        card.register.isNotBlank() -> "常用${card.register}表达"
        else -> "想想最近对话里遇到的地道搭配"
    }
}
