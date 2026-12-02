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
import com.voca.speaker.audio.ClipPlayer
import com.voca.speaker.audio.AudioPlayer
import com.voca.speaker.audio.Tts
import com.voca.speaker.audio.TtsOutcome
import com.voca.speaker.audio.TurnAudioStore
import com.voca.speaker.audio.SileroVad
import com.voca.speaker.audio.VoiceClip
import com.voca.speaker.audio.VoiceRecorder
import com.voca.speaker.data.SeedContent
import com.voca.speaker.data.SessionRecord
import com.voca.speaker.data.SessionStore
import com.voca.speaker.data.startOfLocalDay
import com.voca.speaker.data.analysis.ModelCatalog
import com.voca.speaker.data.analysis.ModelCatalogStore
import com.voca.speaker.data.analysis.TextModel
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.data.analysis.TextProviderCatalog
import com.voca.speaker.data.analysis.TurnAnalyzer
import com.voca.speaker.data.analysis.TurnAnalyzerFactory
import com.voca.speaker.data.analysis.authSpec
import com.voca.speaker.data.assessor.assessorOf
import com.voca.speaker.data.db.MIGRATION_1_2
import com.voca.speaker.data.db.MIGRATION_2_3
import com.voca.speaker.data.db.MIGRATION_3_4
import com.voca.speaker.data.db.MIGRATION_4_5
import com.voca.speaker.data.db.MIGRATION_5_6
import com.voca.speaker.data.db.MIGRATION_6_7
import com.voca.speaker.data.db.MIGRATION_7_8
import com.voca.speaker.data.db.MIGRATION_8_9
import com.voca.speaker.data.db.VocaDatabase
import com.voca.speaker.data.realtime.Capabilities
import com.voca.speaker.data.realtime.ProviderFault
import com.voca.speaker.data.realtime.RealtimeEvent
import com.voca.speaker.data.realtime.RealtimeSession
import com.voca.speaker.data.realtime.RealtimeSessionFactory
import com.voca.speaker.data.settings.SettingsProjection
import com.voca.speaker.data.settings.SettingsStore
import com.voca.speaker.domain.CaptureFailure
import com.voca.speaker.domain.AnalysisSettings
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.AssessorProvider
import com.voca.speaker.domain.AssessorSettings
import com.voca.speaker.domain.CheckInWeeks
import com.voca.speaker.domain.LiveChange
import com.voca.speaker.domain.LiveSettings
import com.voca.speaker.domain.LiveVendor
import com.voca.speaker.domain.key
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.domain.ProviderLine
import com.voca.speaker.domain.Review
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.stampArrival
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
import com.voca.speaker.domain.continuationHistory
import com.voca.speaker.domain.dailyMemoryMaterial
import com.voca.speaker.domain.dialogContextOf
import com.voca.speaker.domain.liveChange
import com.voca.speaker.domain.systemPromptOf
import com.voca.speaker.domain.transcriptLine
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/** 连接状态只在内部流转，界面上不呈现：连不上就按退避重连，失败原文进日志。 */
enum class Connection { Unconfigured, Connecting, Ready, Failed }

@Immutable
data class ChatState(
    val turns: List<Turn>,
    val hint: String? = null,
    val recording: Boolean = false,
    val connection: Connection = Connection.Connecting,
    val notice: String? = null,
    /** 顶栏中段显示的会话名：新的一段不显示，接着聊某条历史会话时是那一条的名字。 */
    val sessionName: String? = null,
    /** 正在接着聊的那条历史会话；null 表示屏幕上就是手上新的一段。 */
    val sessionId: String? = null,
    /** 正在流式吐字的那一轮助手消息，界面只对它从头起播文字动画。 */
    val streamingTurnId: String? = null,
    /** 当前语音线路是否允许打字输入，不支持时输入条收成纯粹的按住说话状态。 */
    val acceptsText: Boolean = true,
) {
    val round: Int get() = turns.count { it.speaker == Speaker.User && it.text.isNotBlank() }
}

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val recorder = VoiceRecorder(viewModelScope)
    private val clipPlayer = ClipPlayer()
    private val player = AudioPlayer(application)
    private val settingsStore = SettingsStore(application)
    private val store = SessionStore(application)
    private val turnAudio = TurnAudioStore(application)

    /** 模型清单的缓存与拉取。和会话库共用一个文件，只读清单那一张表。 */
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

    /** 朗读入口只认统一的 TtsSpeaker，内部按设置里的供应商能力调度，外部无感知。 */
    private val tts by lazy {
        Tts(player) { settingsStore.settings.value }
    }

    val settings: StateFlow<AppSettings> = settingsStore.settings

    /** 出厂的系统提示词，设置页那个「恢复默认」要向它回来。 */
    val defaultPrompt: String get() = settingsStore.defaultPrompt

    /** 出厂的那段记忆口吻，同样是设置页「恢复默认」的去处。 */
    val defaultMemory: String get() = SeedContent.DefaultMemory

    private val _state = MutableStateFlow(
        ChatState(
            turns = emptyList(),
            hint = null,
            connection = Connection.Connecting,
        ),
    )
    val state: StateFlow<ChatState> = _state.asStateFlow()

    /**
     * 正在流式吐字那一轮的独立文本流。与 [ChatState.turns] 隔离后，
     * 32 毫秒一批的转写增量只由末尾气泡自己收集，不再拉动整份列表重组与比对。
     */
    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    /** 播放器正在放哪一轮的声音。文字流完了，声音还在放的那十几秒靠它把流光留在这一轮上。 */
    private val _playingTurnId = MutableStateFlow<String?>(null)

    /** 播放器当前计着哪一轮的帧；换轮时把播放头基准挪到当下。 */
    private var audioTurnId: String? = null
    val playingTurnId: StateFlow<String?> = _playingTurnId.asStateFlow()

    /**
     * 这一轮的播放进度，0 到 1。声音还没到时是 0，字已经出来但还没读到；
     * 音频放完、播放器收口以后是 1，整段回到实色。
     */
    fun playbackProgress(): Float {
        val streaming = _state.value.streamingTurnId
        val playing = _playingTurnId.value
        if (playing != null) {
            // 上一轮的声音还没被新的一轮替换掉时，新气泡从零起，不接旧进度。
            if (streaming != null && playing != streaming) return 0f
            player.progress()?.let { raw ->
                // 这一轮还在说话时，播放头追平已经收到的音频不算读完；字还没说完就熄灯会很怪。
                return if (streaming != null) raw.coerceAtMost(0.999f) else raw
            }
            return 1f
        }
        // 这一轮在等自己的声音，或者文字已经流完：前者从零起，后者没有可放的音频。
        return 0f
    }

    /** 最近收掉的那条会话记录：自动命名写好之后会被替换一次。 */
    private val _lastSession = MutableStateFlow<SessionRecord?>(null)
    val lastSession: StateFlow<SessionRecord?> = _lastSession.asStateFlow()

    private val _sessions = MutableStateFlow<List<SessionRecord>>(emptyList())
    val sessions: StateFlow<List<SessionRecord>> = _sessions.asStateFlow()

    /** 设置页那张打卡热力图：收段记录一有新的一份就重算，界面不再自己扫库。 */
    private val _checkIn = MutableStateFlow(checkInWeeks(emptyList(), System.currentTimeMillis()))
    val checkIn: StateFlow<CheckInWeeks> = _checkIn.asStateFlow()

    /** 收音一停就量出来的真实长度，按轮 id 存着，落库时挂到那一轮上。 */
    private val spokenMs = mutableMapOf<String, Long>()
    private var capturingTurnId: String? = null

    // 电平每二十毫秒一帧、持续整段收音，绝不新建数组：采集侧就地把数值写进同一个缓冲，
    // 界面只订阅帧计数，重绘一次读一次。
    private val levelBuffer = FloatArray(BarCount)
    val levels: FloatArray get() = levelBuffer

    private val _levelFrame = MutableStateFlow(0L)
    val levelFrame: StateFlow<Long> = _levelFrame.asStateFlow()

    private val _elapsedMs = MutableStateFlow(0L)
    val elapsedMs: StateFlow<Long> = _elapsedMs.asStateFlow()

    /** 暂停态摊在输入条上的那一段：波形、时长与播到哪儿。空表示没有预览。 */
    private val _voicePreview = MutableStateFlow<VoicePreview?>(null)
    val voicePreview: StateFlow<VoicePreview?> = _voicePreview.asStateFlow()
    private var previewClip: VoiceClip? = null
    private var previewJob: Job? = null

    // 只存扁平的卡片：分档、计数与排序由 `vocabPage` 一处算，界面与角标不会各用一份「今天」。

    private val _vocab = MutableStateFlow<List<VocabCard>>(emptyList())
    val vocab: StateFlow<List<VocabCard>> = _vocab.asStateFlow()

    private val _providers = MutableStateFlow<List<ProviderLine>>(emptyList())
    val providers: StateFlow<List<ProviderLine>> = _providers.asStateFlow()

    /** 文本分析七家的接入参数，models 是缓存里的可见清单，界面只读这一份不取静态目录。 */
    private val _textProviders = MutableStateFlow(TextProviderCatalog.all)
    val textProviders: StateFlow<List<TextProvider>> = _textProviders.asStateFlow()

    private val events = Channel<TurnEvent>(Channel.UNLIMITED)

    /** 转写的合帧缓冲：连续同属一轮的块并成一条再进状态机。 */
    private val transcript = TranscriptBuffer()
    private var transcriptFlush: Job? = null
    private var flow = TurnFlowState()
    private var connection = Connection.Connecting
    private var notice: String? = null
    private var noticeId = 0L
    private var noticeJob: Job? = null
    private var session: RealtimeSession? = null

    /** 当前这一段的账：起点、上次活动、有没有收过。四种收段时机都从这里过。 */
    private val ledger = SessionLedger()

    /** 会话内的序号：落一页老会话时从它已有的最大序号接着数。 */
    private var turnSeq = 0L

    /** 当前这一段开场时定下的系统提示词。 */
    private var plan = SegmentPlan(settingsStore.settings.value.prompt)

    /**
     * 全局记忆：跨会话保留的那一段，设置页可见可改。库里留着上一场写下的那份就接着用，
     * 库里没有这一行时才种下 [SeedContent.DefaultMemory] 那段口吻；自动改写每天最多执行一次，
     * 对练进行中不触发。建连接时它接在系统提示词后面进 setup，换连接、断线重连都能把最新的那份带上。
     */
    private val memory = MemoryLedger(persist = { store.saveMemory(it) })

    /** 设置页那张记忆卡照它显示：自动改写留下新的一份，这里跟着换，不用重进设置页。 */
    val memoryText: StateFlow<String> = memory.text

    /** 当前连接自报的能力清单，打字输入与开场问候按它开关。 */
    private var capabilities: Capabilities? = null
    private var timerJob: Job? = null

    /** 松手后的 VAD 判定：上一轮还没判完就来了新的一轮，先把它掐掉。 */
    private var vadJob: Job? = null

    /** 每次开连接加一，适配器回调里带着这一格，旧连接迟到的事件按作废处理。 */
    private var connectSeq = 0
    private var reconnect = ReconnectState()
    private var reconnectJob: Job? = null

    /** 正在接着聊的那条历史会话；null 表示手上的这一段是新开的。 */
    private var continuing: SessionRecord? = null

    /** 这一段开场时带进来的历史流水：接着聊的那一条重连也要把同一段带上。 */
    private var historyOf: String? = null

    /** 正在读进来的那条历史会话：连点两条时后来的接管，前一条的连接不会留在外面。 */
    private var resumeJob: Job? = null
    private var startedAt = 0L
    private var greeted = false
    private val turnVocab = mutableMapOf<String, List<VocabCard>>()

    private val sessionId: String get() = ledger.current.id

    /** 已经落到文件上的助手轮次，持久化时据此补 audioPath。 */
    private val recordedTurns = mutableSetOf<String>()
    private val audioWrites = Channel<AudioChunk>(Channel.UNLIMITED)

    /** 删掉的那几轮还会继续吐音频：出声与写盘都先问它一句。 */
    private val audio = AudioGate()

    /** 这一轮有没有人说话由本地 VAD 判断，模型随包走，第一次用到时在后台建会话。 */
    private val vad = SileroVad {
        getApplication<Application>().assets.open(SileroVad.AssetName).readBytes()
    }

    // 上行快照的读写跨线程，缓冲本身不设可见性保证，所有触碰都在这一把锁里完成。
    private val uplinkLock = Any()
    private val uplink = ByteArrayOutputStream()

    /** 按轮次归属的用户上行音频池：进入分析后绑定到 turnId，点重试仍能补齐发音评测。 */
    private val turnUplinks = TurnUplinkCache()

    /** 突发上传线路待服务端确认的那一轮音频：发送遇空闲断连时保留一份，自动重连后立即补发。 */
    private var pendingBurst: PendingBurst? = null

    private fun isBurstUplink(): Boolean = capabilities?.burstUplink == true

    init {
        viewModelScope.launch(Dispatchers.Default) { runCatching { vad.warmUp() } }
        // 转写块先在缓冲里攒 1 拍再进状态机，其余回合事件一律先把它放掉，顺序不乱。
        viewModelScope.launch {
            for (event in events) {
                if (event is TurnEvent.AssistantText) {
                    transcript.hold(event.text, event.turnId)?.let { handle(it) }
                    paceTranscript()
                } else {
                    transcript.drain()?.let { handle(it) }
                    handle(event)
                }
            }
        }
        // 录音文件按到达顺序追加，单消费者保证块序，播放时才不会把同一轮的话打乱。
        // 过闸才写：删掉的那一轮排着的分片比删除动作晚到，不拦下来会重写出一份残段。
        viewModelScope.launch {
            for (chunk in audioWrites) {
                if (audio.accepts(chunk.turnId)) turnAudio.append(chunk.turnId, chunk.pcm)
            }
        }
        viewModelScope.launch {
            // 冷启动开的是新的一段：上一次的对话留在历史里回看，不搬进这一段的列表。
            _vocab.value = store.loadVocab()
            refreshProviders()
            publishCachedModels()
            // 记忆先于连接到位，第一条连接就带着上一次留下来的事。
            val record = runCatching { store.globalMemoryRecord() }.getOrNull()
            memory.seedWith(record?.text ?: SeedContent.DefaultMemory)
            connect()
            // 跨天后在后台汇总上次更新以来的对话刷新一次，当天内与对练过程中不再重复改写。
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

    /**
     * 设置变了只做两件事：凭据或供应商换了重建连接，其余的只提一句要等新会话。
     * 练习中改音色或模型不碰在跑的连接，正在进行的一轮不会被掐断。
     */
    private fun listenSettings() {
        viewModelScope.launch {
            var previous = settingsStore.settings.value
            settingsStore.settings.drop(1).collect { next ->
                when (liveChange(previous, next)) {
                    LiveChange.Rebuild -> reconnect()
                    LiveChange.Voice -> showNotice("音色将在新会话生效")
                    LiveChange.Model -> showNotice("模型将在新会话生效")
                    LiveChange.Prompt -> showNotice("提示词将在新会话生效")
                    LiveChange.None -> Unit
                }
                previous = next
            }
        }
    }

    private fun dispatch(event: TurnEvent) {
        // 任何一道回合事件都算活动，静默三十分钟从这一刻重新数。
        ledger.touch()
        events.trySend(event)
    }

    /** 已经排着一次放行就不再排：连续推来的块全都搭这趟车交出去。 */
    private fun paceTranscript() {
        if (transcriptFlush?.isActive == true) return
        transcriptFlush = viewModelScope.launch {
            delay(TranscriptWindowMs)
            transcript.drain()?.let { handle(it) }
        }
    }

    private suspend fun handle(event: TurnEvent) {
        when (event) {
            TurnEvent.SessionReady -> {
                connection = Connection.Ready
                // 握手成功一次，退避序号就从一秒重新数。
                cancelReconnect()
                clearNotice()
            }

            TurnEvent.SessionLost -> {
                pendingBurst = null
                connection = Connection.Failed
            }

            is TurnEvent.UserText,
            is TurnEvent.AssistantText,
            is TurnEvent.Audio,
            TurnEvent.TurnComplete,
            TurnEvent.PressStart,
            TurnEvent.Cancel,
            TurnEvent.SilentTurn,
            is TurnEvent.TextTurn,
            -> pendingBurst = null

            else -> Unit
        }

        val reduction = TurnFlow.reduce(flow, event, burstUplink = isBurstUplink(), nextTurnId = ::newTurnId)
        flow = reduction.state.copy(turns = reduction.state.turns.stampArrival(::nextTurnSeq))
        applyEffects(reduction.effects)
        if (event == TurnEvent.SessionReady) onSessionReadySettled()
        if (event in AttachAudioEvents) attachAudioPaths()
        project()
    }

    /** 连接就绪且状态机切换完毕后：有尚未发出的突发录音优先送出且只送一次，否则空会话按状态机发开场白。 */
    private fun onSessionReadySettled() {
        val pending = pendingBurst
        if (pending != null) {
            greeted = true
            if (!pending.dispatched) {
                pendingBurst = pending.copy(dispatched = true)
                session?.sendAudioTurn(pending.pcm)
            }
            return
        }
        if (!greeted && flow.turns.isEmpty() && flow.phase == TurnPhase.Idle) {
            greeted = true
            // 开场问候必须走状态机进入 Awaiting，音频与字幕才会被接收，不会在 Idle 下静默丢弃。
            if (textGate(Connection.Ready, capabilities) == TextGate.Allowed) {
                dispatch(TurnEvent.Greet(openingOf(SeedContent.SessionOpening, GreetingPrompt)))
            }
        }
    }

    private fun applyEffects(effects: List<TurnEffect>) {
        effects.forEach { effect ->
            when (effect) {
                is TurnEffect.StartCapture -> {
                    capturingTurnId = effect.turnId
                    beginCaptureOrRetry()
                }

                TurnEffect.StopCapture -> {
                    timerJob?.cancel()
                    timerJob = null
                    stopPreview()
                    // 这一段是发出去还是作废，落到文件上的那只 OGG 都不再有人用，
                    // 封口前先量出它的真实长度，打卡认的就是这个数。
                    val captured = capturingTurnId
                    capturingTurnId = null
                    viewModelScope.launch {
                        recorder.finish()?.let { clip ->
                            if (captured != null) spokenMs[captured] = clip.durationMs
                            runCatching { File(clip.path).delete() }
                        }
                    }
                    java.util.Arrays.fill(levelBuffer, 0f)
                    _levelFrame.value += 1
                }

                TurnEffect.SendTurnStart -> session?.startTurn()
                TurnEffect.SendTurnEnd -> {
                    // 回合提交瞬间将当前录音唯一归属到本轮 turnId，彻底隔离后续轮次录音与历史重试。
                    val turnId = (flow.phase as? TurnPhase.Awaiting)?.userTurnId
                    val pcm = takeUplink()
                    if (turnId != null && pcm.isNotEmpty()) turnUplinks.put(turnId, pcm)
                    if (isBurstUplink()) {
                        if (turnId != null && pcm.isNotEmpty()) submitBurstTurn(turnId, pcm)
                    } else {
                        session?.endTurn()
                    }
                }
                is TurnEffect.SendText -> session?.sendText(effect.text)

                // 取消要发到适配器：服务端停下这一轮并开黑名单，迟到的文本与音频由 TurnFlow 认 id 丢掉。
                is TurnEffect.CancelTurn -> session?.cancelTurn(effect.turnId)

                is TurnEffect.Play -> {
                    val turnId = effect.turnId
                    // 已经删掉的那一轮：声音与录音都不该再多活一秒。
                    if (turnId != null && !audio.accepts(turnId)) return@forEach
                    if (turnId != null && turnId != audioTurnId) {
                        audioTurnId = turnId
                        player.beginSource()
                    }
                    player.enqueue(effect.pcm)
                    turnId?.let { id ->
                        _playingTurnId.value = id
                        recordedTurns += id
                        audioWrites.trySend(AudioChunk(id, effect.pcm))
                    }
                }

                TurnEffect.StopPlayback -> {
                    _playingTurnId.value = null
                    player.flush()
                }

                is TurnEffect.Persist -> {
                    // 落库的这份从状态里取：状态里那一份带着本轮落地的先后，效果里这份只是当时的快照。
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
                    // 自己说的那一轮带上量到的长度；打字发的、助手说的都没有这一段录音。
                    val spoken = if (turn.speaker == Speaker.User) spokenMs.remove(turn.id) else null
                    val withSpoken = if (spoken == null) toSave else toSave.copy(durationMs = spoken)
                    viewModelScope.launch { store.saveTurn(withSpoken) }
                }

                is TurnEffect.Delete -> {
                    // 作废掉的那一轮不会再落库，量到的长度也跟着丢，别留在这张表里。
                    spokenMs.remove(effect.turnId)
                    purgeTurn(effect.turnId)
                }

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

    /**
     * 松手后提交突发录音：仅在连接已 Ready 时立即发且标 dispatched；
     * 连接正在握手时静候 Ready 后单次发出，离线则立刻重连，杜绝双层缓存重复上传。
     */
    private fun submitBurstTurn(turnId: String, pcm: ByteArray) {
        val current = session
        if (current != null && connection == Connection.Ready) {
            pendingBurst = PendingBurst(turnId = turnId, pcm = pcm, retries = 0, dispatched = true)
            current.sendAudioTurn(pcm)
            return
        }
        pendingBurst = PendingBurst(turnId = turnId, pcm = pcm, retries = 0, dispatched = false)
        if (current == null || connection == Connection.Failed) retryNow()
    }

    /** 上一轮句柄刚释放时设备可能短暂占用，重试一次再判失败，避免快速连按时按下去没反应。 */
    private fun beginCaptureOrRetry() {
        // 边录边传线路没就绪时麦克风本来就不该开；突发上传线路只在本地录音，允许离线起录。
        if (!isBurstUplink() && session == null) {
            dispatch(TurnEvent.CaptureFailed(CaptureFailure.Offline))
            return
        }
        if (tryStartCapture()) return
        viewModelScope.launch {
            delay(180)
            if (!tryStartCapture()) {
                dispatch(TurnEvent.CaptureFailed(recorder.lastFailure ?: CaptureFailure.Busy))
            }
        }
    }

    private fun tryStartCapture(): Boolean {
        if (!isBurstUplink() && session == null) return false
        dropUplink()
        val started = recorder.start(
            getApplication<Application>().cacheDir,
            onFrame = { frame ->
                appendUplink(frame)
                if (!isBurstUplink()) session?.sendAudio(frame)
            },
            onLevel = ::pushLevel,
            // 采样线程自己断了（读写异常、句柄被收走）时按失败收尾，输入条不停在录音态。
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

    private fun project() {
        val phase = flow.phase
        val activeId = (phase as? TurnPhase.Awaiting)?.echoTurnId
        val activeText = activeId?.let { id -> flow.turns.firstOrNull { it.id == id }?.text }.orEmpty()
        val streamingId = if (activeId != null && activeText.isNotEmpty()) activeId else null
        _streamingText.value = if (streamingId != null) activeText else ""
        val projectedTurns = if (streamingId != null) {
            flow.turns.map { if (it.id == streamingId) it.copy(text = "") else it }
        } else {
            flow.turns
        }
        _state.update {
            it.copy(
                turns = projectedTurns,
                recording = phase is TurnPhase.Recording,
                connection = connection,
                notice = notice,
                sessionName = continuing?.name?.ifBlank { null },
                sessionId = continuing?.id,
                streamingTurnId = streamingId,
                acceptsText = capabilities?.acceptsText != false,
            )
        }
    }

    /**
     * 通过实时会话工厂按当前设置创建连接，业务层不直接分支具体供应商。
     */
    private fun connect(history: String? = historyOf) {
        val current = settingsStore.settings.value
        val seq = connectSeq + 1
        // 记忆每一轮都在变，连接却只在开场、换连接与重连时建，系统提示与全局记忆在这里一起进 setup。
        // 正在进行的那条连接上下文里本来就有这段对话，中途再灌一份只会把上下文撑大。
        val instructions = systemPromptOf(plan.prompt, memory.text.value)
        val created = RealtimeSessionFactory.create(
            live = current.live,
            instructions = instructions,
            history = history,
            context = dialogContextOf(flow.turns),
            onEvent = { event -> onEvent(seq, event) },
        )
        if (created == null) {
            capabilities = null
            connection = Connection.Unconfigured
            cancelReconnect()
            project()
            return
        }
        connectSeq = seq
        session = created
        capabilities = created.capabilities
        connection = Connection.Connecting
        project()
        created.connect()
    }

    /** 关掉当前连接，并让它在关掉之后还排在队列里的事件不再算数。重连同一供应商期间保留能力清单。 */
    private fun dropSession() {
        connectSeq += 1
        session?.close()
        session = null
    }

    private fun onEvent(seq: Int, event: RealtimeEvent) {
        if (seq != connectSeq) return
        when (event) {
            RealtimeEvent.Ready -> dispatch(TurnEvent.SessionReady)
            is RealtimeEvent.UserText -> dispatch(TurnEvent.UserText(event.text, event.turnId))
            is RealtimeEvent.AssistantText -> dispatch(TurnEvent.AssistantText(event.text, event.turnId))
            is RealtimeEvent.Audio -> dispatch(TurnEvent.Audio(event.pcm, event.turnId))
            RealtimeEvent.Interrupted -> dispatch(TurnEvent.Interrupted)
            RealtimeEvent.TurnComplete -> dispatch(TurnEvent.TurnComplete)
            is RealtimeEvent.Failed -> {
                viewModelScope.launch {
                    if (seq != connectSeq) return@launch
                    val pending = pendingBurst
                    if (pending != null && pending.retries == 0 && event.message.isBlank()) {
                        // 突发上传刚发出去遇到空闲断连：保住用户这一轮，立即重连并在就绪后补发整段录音。
                        pendingBurst = pending.copy(retries = 1, dispatched = false)
                        Log.i(Tag, "突发上传遇断连，立即重连补发")
                        retryNow()
                        return@launch
                    }
                    pendingBurst = null
                    // 认得出类别的（额度、鉴权、模型）带出「语音模型：」前缀，网络与协议杂音只进日志。
                    if (event.message.isNotBlank()) showNotice(liveFaultNotice(event.message)) else Log.i(Tag, "连接失败，按退避重连")
                    dispatch(TurnEvent.SessionLost)
                    // 适配器自己那两次带 handle 的短退避已经用尽，或者初次握手就不成立，长退避从这里接手。
                    scheduleReconnect(seq)
                }
            }
        }
    }

    /**
     * 未连接后的自动重连：一秒起、逐次翻倍、封顶三十秒，每次叠 0..300 ms 抖动。
     * 只排一次，[reconnect] 的序号只在真正握手成功、收段与改配置时归零。
     */
    private fun scheduleReconnect(seq: Int) {
        if (seq != connectSeq) return
        // 这一段已经收掉就不必再接：下一次操作会开新的一段并重连。
        if (ledger.current.closed) return
        if (!settingsStore.settings.value.live.ready) return
        if (reconnectJob?.isActive == true) return
        val mine = reconnect
        val wait = mine.waitMs(Random.nextDouble())
        reconnect = mine.scheduled()
        reconnectJob = viewModelScope.launch {
            delay(wait)
            reconnectJob = null
            // 这一轮等待期间被取消过就作废，别把已经收掉的那一段重新拉起来。
            if (!reconnect.isCurrent(mine.epoch) || seq != connectSeq) return@launch
            retryNow()
        }
    }

    private fun cancelReconnect() {
        reconnectJob?.cancel()
        reconnectJob = null
        reconnect = reconnect.reset()
    }

    /** 退避到点：跳过当前这次等待，序号不动，下一次失败照旧翻倍。 */
    private fun retryNow() {
        reconnectJob?.cancel()
        reconnectJob = null
        reconnect = reconnect.skipped()
        dropSession()
        connect()
    }

    private fun launchAnalysis(turnId: String, text: String) {
        // 音频已在提交瞬间绑定到 turnId；分析与重试永远只读本轮归属的音频，不碰正在录制的全局缓冲。
        val pcm = turnUplinks.get(turnId)
        val context = previousAssistantText(flow.turns, turnId)
        val assessor = assessorOf(settingsStore.settings.value.assessor)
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

    /**
     * 收段把这一轮带走了：结果进不了状态机，直接按 id 写回库，评测与生词都不丢。
     * 库里已经没有这一行（用户删了它）就什么都不写。
     */
    private suspend fun writeBackAnalysis(turnId: String, review: Review, vocab: List<VocabCard>) {
        store.saveReview(turnId, review)
        if (vocab.isEmpty()) return
        mergeVocab(vocab)
        store.recordVocab(vocab)
    }

    /** 音频文件路径晚于文本落库，回合收尾时把还缺路径的那几轮补写一次；返回补上的那几轮。 */
    private fun attachAudioPaths(): List<Turn> {
        val pending = flow.turns
            .filter { it.speaker == Speaker.Echo && it.audioPath == null && it.id in recordedTurns }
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
        // 再见到的词推进最近出现时间并加一次复现，与库里 refresh 写法一致，跨天后它会挪回今天。
        val merged = current.map { card ->
            incoming[card.word.lowercase()]?.let { card.copy(repeats = card.repeats + 1, lastSeenAt = now) } ?: card
        }
        val fresh = incoming.values
            .filterNot { it.word.lowercase() in known }
            .map { it.copy(lastSeenAt = now) }
        _vocab.value = fresh + merged
    }

    /** 配置变更后重开连接：这一轮退避作废，序号回到一秒。 */
    fun reconnect() {
        pendingBurst = null
        cancelReconnect()
        dispatch(TurnEvent.SessionLost)
        dropSession()
        plan = plan.resuming(settingsStore.settings.value.prompt)
        // 接着聊的那一段重连时模型已经从流水里接过上下文，开场那一句不再发。
        greeted = continuing != null
        connect()
    }

    /**
     * 按下去的这一下有没有被收下。突发上传线路只在本地录音，已配置就立刻开录、离线悄悄后台重连；
     * 边录边传线路未就绪时统一给出明确状态反馈，失败态按下立即触发重连。
     */
    fun onRecordPressStart(): Boolean {
        // 上一段已经收尾（静默到点或刚从一条历史会话退出来），这一下就是新的一段的第一手。
        ledger.touch()
        if (isBurstUplink()) {
            if (connection == Connection.Unconfigured) {
                showNotice(FillLiveKey)
                return false
            }
            if (connection == Connection.Failed) retryNow()
        } else if (!requireReadyConnection()) {
            return false
        }
        // 上一轮的判定还在跑就掐掉：它的结论属于上一段，落到这一轮会把这一段判错。
        vadJob?.cancel()
        vadJob = null
        dispatch(TurnEvent.PressStart)
        return true
    }

    private fun requireReadyConnection(): Boolean = when (connection) {
        Connection.Ready -> true
        Connection.Unconfigured -> {
            showNotice(FillLiveKey)
            false
        }
        Connection.Connecting -> {
            showNotice(ConnectingNotice)
            false
        }
        Connection.Failed -> {
            showNotice(ReconnectingNotice)
            reconnect()
            false
        }
    }

    fun onRecordArmed(armed: Boolean) = dispatch(TurnEvent.ArmCancel(armed))

    fun onRecordPressEnd(cancelled: Boolean) {
        vadJob?.cancel()
        vadJob = null
        if (cancelled) {
            recorder.cancel()
            stopPreview()
            dispatch(TurnEvent.Cancel)
            dropUplink()
            return
        }
        // 这一段里没有人说话就在这里结束：本地回 Idle，不发收尾、不落气泡。
        // 判定要跑一遍模型，几百毫秒，挪到后台；采集照旧跑到收尾事件把它停掉，多录的那点静音无害。
        // 模型与电平两条判据都判掉才算静音：模型看频谱形状，气声近了以后形状不典型；
        // 电平那条只看这一段有没有持续高出自己底噪的时间。任何一条说有人声就发出去。
        val pcm = peekUplink()
        if (pcm.isEmpty()) {
            settleSilentTurn()
            return
        }
        vadJob = viewModelScope.launch {
            val speechMs = withContext(Dispatchers.Default) {
                SpeechGate.longestSpeechMs(vad.probabilities(pcm))
            }
            // 电平那条要增益之前的那一串：放大后的电平带着增益爬坡，安静的一段也会被判成说话。
            val levels = recorder.peekLevels()
            val loudMs = withContext(Dispatchers.Default) {
                SpeechGate.longestLoudMs(levels, VoiceRecorder.FRAME_MS.toLong())
            }
            if (SpeechGate.shouldDrop(speechMs) && SpeechGate.shouldDrop(loudMs)) {
                Log.i(Tag, "这一段没人说话，人声 ${speechMs}ms 电平 ${loudMs}ms")
                settleSilentTurn()
                return@launch
            }
            dispatch(TurnEvent.Commit)
        }
    }

    /**
     * 暂停与恢复。暂停把采集停在原地并封住这一段，波形与时长交给输入条的预览；
     * 中途不能再开一段新的，所以这里只认 hold 与 resume，新的一段要等 StopCapture 收完。
     */
    fun onRecordHold(held: Boolean) {
        if (held) {
            timerJob?.cancel()
            timerJob = null
            stopPreview()
            viewModelScope.launch {
                val clip = recorder.hold() ?: return@launch
                previewClip = clip
                _voicePreview.value = VoicePreview(clip.waveform, clip.durationMs, 0f, false)
            }
            return
        }
        stopPreview()
        if (!recorder.resume()) {
            // 麦克风没抢回来这一段就继续不下去，当场收掉，界面不留在锁定态。
            showNotice("麦克风被占用")
            dispatch(TurnEvent.Cancel)
            dropUplink()
            return
        }
        startedAt = SystemClock.elapsedRealtime() - _elapsedMs.value
        startTimer()
    }

    /** 预览条上的播放键：在放就停下，停下再点从头放。 */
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

    /** 预览只在暂停态存在：放掉播放器、清掉波形，回到录音态与收尾都不该留着它。 */
    private fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        clipPlayer.release()
        previewClip = null
        _voicePreview.value = null
    }

    /** 打字发送：不收音也不开新的 activity，落一条用户轮之后直接送文本。 */
    fun sendText(text: String) {
        if (text.isBlank()) return
        when (textGate(connection, capabilities)) {
            TextGate.Allowed -> dispatch(TurnEvent.TextTurn(text))
            TextGate.Unconfigured -> showNotice(FillLiveKey)
            TextGate.Unsupported -> Log.i(Tag, TextUnsupported)
            TextGate.Waiting -> requireReadyConnection()
        }
    }

    fun retryAnalysis(turnId: String) = dispatch(TurnEvent.RetryAnalysis(turnId))

    /** 气泡译文：库里已有就直接给，没有才请求一次，回来先显示再随轮落库。 */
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

    /** 气泡上的书签：库里的 saved 位是唯一数据源，界面读 Turn.saved。 */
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

    /** 气泡朗读键：这一轮留下过录音就播录音，没有就交给语音合成读正文。 */
    fun playTurn(turnId: String) {
        val turn = turnById(turnId) ?: return
        viewModelScope.launch {
            val pcm = turnAudio.read(turnId)
            if (pcm != null) player.enqueue(pcm) else speakText(turn.text)
        }
    }

    /** 长按菜单里的复制：只有正文进系统剪贴板，译文那行是辅助，不跟着贴出去。 */
    fun copyTurn(turnId: String) {
        val turn = turnById(turnId) ?: return
        val clip = getApplication<Application>().getSystemService(ClipboardManager::class.java) ?: return
        clip.setPrimaryClip(ClipData.newPlainText(CopyLabel, copiedText(turn)))
        showNotice("已复制")
    }

    /**
     * 长按菜单里的删除：这一轮从列表、库里与录音文件上一起撤掉，只动这一轮。
     * 会话记录那一行不重算，轮次与双项均值是收段那一刻算下的，删一句不回写历史统计。
     */
    fun deleteTurn(turnId: String) {
        // 正在播的那一段先停：删掉的那一句不该还把声音放完。
        player.stop()
        if (flow.turns.any { it.id == turnId }) {
            flow = flow.copy(turns = flow.turns.minusTurn(turnId))
            project()
        }
        purgeTurn(turnId)
    }

    /**
     * 撤掉一轮留下的东西：库里的行、录音文件、以及排队中的音频分片。
     * 长按菜单的删除与状态机发的 Delete 共用这一份，两处不会各写一遍。
     */
    private fun purgeTurn(turnId: String) {
        recordedTurns -= turnId
        turnUplinks.remove(turnId)
        audio.delete(turnId)
        viewModelScope.launch {
            store.deleteTurn(turnId)
            turnAudio.delete(turnId)
        }
    }

    /** 当前这一段找一轮：接着聊的历史会话与手上的新一段走同一份列表，轮次 id 一致。 */
    private fun turnById(turnId: String): Turn? = flow.turns.firstOrNull { it.id == turnId }

    /** 生词卡上的朗读：直接朗读例句句子，例句缺失时朗读词条。 */
    fun speakCard(card: VocabCard) {
        val word = card.word.trim()
        val example = card.example.trim()
        val text = example.ifEmpty { word }
        speakText(text)
    }

    fun speakText(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            when (tts.speak(text)) {
                TtsOutcome.Played -> Unit
                TtsOutcome.Unconfigured -> showNotice(TtsUnconfigured)
                TtsOutcome.Failed -> showNotice(TtsFailed)
            }
        }
    }

    /**
     * 收段：把这一段落库，轮次与均值由 [SessionStore.closeSession] 当场算好，再异步取一次会话名。
     * 同一段只会写一遍，切场景与静默同时到点也只是一条记录。收完停在闭合态，
     * 开新的一段由调用方决定：切场景、点新会话、静默之后的下一手操作各接各的。
     */
    private fun endSegment(): Boolean {
        val ended = ledger.closeIfOpen() ?: return false
        val closedTurns = flow.turns
        pendingBurst = null
        // 这一段到此为止，自动重连与计时都停，圆点停在红色。
        cancelReconnect()
        timerJob?.cancel()
        timerJob = null
        recorder.cancel()
        stopPreview()
        player.stop()
        dropSession()
        attachAudioPaths()
        // 这一屏对话留到下一段开起来再换，自动命名要拿它算。
        flow = flow.copy(phase = TurnPhase.Offline, cancelArmed = false)
        connection = if (settingsStore.settings.value.live.ready) Connection.Failed else Connection.Unconfigured
        clearNotice()
        greeted = false
        player.flush()
        project()
        // 一轮都没有的一段没有可记的东西，不往历史里塞空壳，命名也不必发一次请求。
        if (closedTurns.isEmpty()) return true
        viewModelScope.launch {
            val record = runCatching { store.closeSession(ended.id, ended.startedAt) }.getOrNull()
            publishSession(record)
            loadSessions()
            // 名字只写一次：接着聊回来的那一段早就有名字，收回去时原样留着。
            if (record == null || record.name.isNotBlank()) return@launch
            // 材料取整段对话；manualName 为真的会话在 SQL 那一层就挡住自动名。
            val name = nameOfSession(ended.id, closedTurns) ?: return@launch
            // 自动名只写给收口的那一段：期间换了段、或者用户自己改过名，这一次自动名就丢掉。
            publishSession(autoNameTarget(_lastSession.value, ended.id, name) ?: return@launch)
            loadSessions()
        }
        return true
    }

    /** 收段之后紧接着开新的一段：点新会话、离开接着聊的那一条都走这里。 */
    private fun rollSegment() {
        endSegment()
        beginSegment()
    }

    /**
     * 开新的一段：角色提示词照旧带走，只换会话标识与那一屏对话。
     * 历史对话留在库里，接着聊那条链只看 sessionId，不靠清表。
     * [greet] 为假就不让助手先开口：静默收段那一段是收给空房间的，用户回来自己起头即可。
     */
    private fun beginSegment(greet: Boolean = true) {
        // 读进来的那一截还没跑完就换了段：那一次续聊作废，别把它接上来的连接留在线路上。
        resumeJob?.cancel()
        resumeJob = null
        ledger.begin()
        plan = plan.resuming(settingsStore.settings.value.prompt)
        // 新的一段不是接着哪一条聊的，顶栏中段的会话名与开场流水都跟着退下去。
        continuing = null
        historyOf = null
        recordedTurns.clear()
        turnVocab.clear()
        // 新的一段从空阔的闸开起：上一段删过哪几轮与这一段的轮次无关。
        audio.reset()
        turnUplinks.clear()
        dropUplink()
        flow = TurnFlowState()
        greeted = !greet
        project()
        connect()
    }

    /** 记录收段历史：自动命名完成后写回并通知界面。 */
    private fun publishSession(record: SessionRecord?) {
        _lastSession.value = record
        project()
    }

    /**
     * 接着一条历史会话聊：把那一整段对话读回手上，新的一轮续在后面，账本改用那条的标识与起点，
     * 连接按那段流水开场，模型接着原来的场景说下去。
     */
    fun resumeSession(record: SessionRecord) {
        cancelReconnect()
        resumeJob?.cancel()
        endSegment()
        resumeJob = viewModelScope.launch {
            val turns = runCatching { store.transcript(record.id) }.getOrDefault(emptyList())
            // 读库期间又被别的操作接管了：这一次续聊作废，不接上连接。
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
            historyOf = continuationHistory(turns)
            // 开场那一句不再发：模型已经从这段流水里接过上下文。
            greeted = true
            project()
            connect()
        }
    }

    /** 离开接着聊的那一条：这一段收回去写进同一条记录，屏幕上换成新的一段。 */
    fun leaveSession() {
        if (continuing == null) return
        rollSegment()
    }

    /** 顶栏气泡加号与抽屉里的「新会话」走同一条：手上这一段收掉，开新的一段。 */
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

    /** 删掉的一段会话如果就是正在看的那条，当场开新的一段，不回看一个已经不存在的段。 */
    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            store.deleteSession(sessionId)
            loadSessions()
            if (continuing?.id == sessionId || ledger.current.id == sessionId) {
                startNewSession()
            }
        }
    }

    /** 批量删除走同一条级联，正在看的那段在名单里就只开一次新段。 */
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

    /** 手动改名是真名字：接回来那条的 manualName 跟着置真，自动补名不能再盖掉它。 */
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

    /**
     * 设置页手写的全局记忆：当场落库，下一轮改写从这一段接着写，下一次建连接整段进系统提示。
     * 手上的连接系统提示已经发过了，所以只说一句等新会话生效。
     */
    fun updateMemory(text: String) {
        viewModelScope.launch {
            memory.replace(text)
            showNotice("记忆将在新会话生效")
        }
    }

    private fun refreshProviders() {
        _providers.value = SettingsProjection.providerLines(settingsStore.settings.value)
    }

    /**
     * 供应商展开：缓存命中的清单先上屏，有密钥再拉一次 /models。
     * 没有密钥那家不列模型，界面据此把行设成不可展开。
     */
    fun loadModels(providerId: String) {
        viewModelScope.launch {
            publishModels(providerId)
            refreshModels(providerId)
        }
    }

    /** 上一次拉到的清单先上屏，一个请求都不发。 */
    private suspend fun publishCachedModels() {
        TextProviderCatalog.all.forEach { publishModels(it.id) }
    }

    private suspend fun publishModels(providerId: String) {
        val models = runCatching { catalogs.models(providerId) }.getOrDefault(emptyList())
        _textProviders.update { injectModels(it, providerId, models) }
        adoptModel(providerId, models)
    }

    /**
     * 拉一次该家的清单并落库。密钥为空就地清掉该家缓存；拉取失败保留旧清单，不弹提示。
     * 每家拿自己那一格的密钥与端点，因此没被选中的那几家照样能列出清单。
     */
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

    /** 清单到位就把选择钉进清单：空清单不动，选中的不在清单里就落到最新一个。 */
    private suspend fun adoptModel(providerId: String, models: List<TextModel>) {
        val next = pickedAnalysis(settingsStore.settings.value.analysis, providerId, models) ?: return
        settingsStore.update { it.copy(analysis = next) }
        refreshProviders()
    }

    /**
     * 只重拉凭据变过的那几家：密钥、端点、鉴权任一格变了才发请求，清空密钥则由存储器顺手清缓存。
     * 单纯换选中的家不发请求，别家的清单原样留着，切回来时不用再等一次。
     */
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

    /** 左滑删掉的词先拿掉再落库：等库回来再改界面会先闪一下那一行。 */
    fun deleteVocab(word: String) {
        _vocab.value = _vocab.value.filterNot { it.word.equals(word, ignoreCase = true) }
        viewModelScope.launch { store.deleteVocab(word) }
    }

    /** 撤销时把卡片按原样插回并按最近出现时间归位，界面不等库回来。 */
    fun restoreVocab(card: VocabCard) {
        if (_vocab.value.none { it.word.equals(card.word, ignoreCase = true) }) {
            _vocab.value = (listOf(card) + _vocab.value).sortedByDescending { it.lastSeenAt }
        }
        viewModelScope.launch { store.restoreVocab(card) }
    }

    /** 这一轮按静音收尾：采集停掉、预览收掉、上行音频丢掉，界面回空态。
     *  界面要说一句没收到声音：不说的话，用户分不清是没录上、录上了没认出来，还是被当成了静音。 */
    private fun settleSilentTurn() {
        recorder.cancel()
        stopPreview()
        dispatch(TurnEvent.SilentTurn)
        showNotice(NoSpeech)
        // 这一轮不会走到评测，攒下的上行音频也就没有归属，当场丢掉，免得起下一轮评错人。
        dropUplink()
    }

    /** 上行是十六千赫兹单声道十六位，评测接口要的就是这个形态，按小端摊平即可。 */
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

    /** 判定用：读一份上行音频的副本，不动缓冲本身。 */
    private fun peekUplink(): ShortArray = synchronized(uplinkLock) {
        val bytes = uplink.toByteArray()
        ShortArray(bytes.size / 2) { index ->
            val low = bytes[index * 2].toInt() and 0xFF
            val high = bytes[index * 2 + 1].toInt()
            ((high shl 8) or low).toShort()
        }
    }

    private fun dropUplink() {
        synchronized(uplinkLock) { uplink.reset() }
    }

    /**
     * 文本分析一律按设置页当下的设置现装配，供应商、端点、鉴权与思考参数都从那里取，
     * 清单条目一并带上，上下文窗口、输出上限与思考档位才进得了请求体。
     */
    private suspend fun analyzer(): TurnAnalyzer {
        val analysis = settingsStore.settings.value.analysis
        return TurnAnalyzerFactory.of(analysis, metaOf(analysis))
    }

    /** 装配要的清单条目按键取一条，越出界面展示八条的旧模型也查得到；模型名空着就没有条目。 */
    private suspend fun metaOf(analysis: AnalysisSettings): List<TextModel> {
        if (analysis.model.isBlank()) return emptyList()
        return listOfNotNull(runCatching { catalogs.model(analysis.provider, analysis.model) }.getOrNull())
    }

    /**
     * 自动会话名：材料取整段对话，产出能指认内容的短语。
     * 只有一个自由文本回复，不走结构化解析，所以放在这里而不是结构化分析那一层。
     */
    private suspend fun nameOfSession(id: String, fallback: List<Turn>): String? {
        val settings = settingsStore.settings.value.analysis
        if (settings.apiKey.isBlank()) return null
        val turns = runCatching { store.transcript(id) }.getOrDefault(emptyList()).ifEmpty { fallback }
        val transcript = transcriptOf(turns) ?: return null
        val name = TurnAnalyzerFactory.of(settings, metaOf(settings)).name(transcript) ?: return null
        runCatching { store.rename(id, name, manual = false) }
        return name
    }

    private fun transcriptOf(turns: List<Turn>): String? = turns
        .filter { it.text.isNotBlank() }
        .joinToString("\n", transform = ::transcriptLine)
        .takeIf { it.isNotBlank() }

    /** 启动补写：最近一天里没写成名字的会话最多补三条。 */
    private suspend fun backfillSessionNames() {
        val pending = runCatching { store.takeUnnamed() }.getOrDefault(emptyList())
        pending.forEach { record -> nameOfSession(record.id, emptyList()) }
    }

    private fun newTurnId(prefix: String) = "$prefix-${SystemClock.elapsedRealtimeNanos()}"

    /**
     * 一轮落地那一刻定下它的先后，只增不减；接一段老会话时先对齐到它已有的最大序号，
     * 新轮才不会排到旧轮前面。
     */
    private fun nextTurnSeq(): Long {
        turnSeq = maxOf(turnSeq, flow.turns.maxOfOrNull { it.seq } ?: 0L)
        turnSeq = maxOf(turnSeq + 1, System.currentTimeMillis())
        return turnSeq
    }

    /**
     * 静默三十分钟收段：判定是纯函数 [IdleCut]，走表只在这一处，界面不自己起表。
     * 收完接着开新的一段但不让助手先开口，一段还没开口就没有轮，下一轮静默也就不会再切它。
     */
    private fun watchIdle() {
        viewModelScope.launch {
            while (isActive) {
                delay(IdleCut.CheckMs)
                // 一轮都没有的一段没有可收的东西，也就不去碰它。
                if (flow.turns.isEmpty()) continue
                if (!ledger.idleDue(flow.phase is TurnPhase.Recording)) continue
                endSegment()
                beginSegment(greet = false)
            }
        }
    }

    override fun onCleared() {
        events.close()
        audioWrites.close()
        recorder.cancel()
        stopPreview()
        player.stop()
        timerJob?.cancel()
        session?.close()
        persistOnExit()
        super.onCleared()
    }

    /**
     * 进程退出没有下一段：把手上这一段落库。命名不在这里发，留给下次启动的补写，
     * 退出这一条路上等不起一次网络往返。
     */
    private fun persistOnExit() {
        val ended = ledger.closeIfOpen() ?: return
        if (flow.turns.isEmpty()) return
        // 被打断那一轮的音频路径可能还没补上：这条路上自己拿列表写完，viewModelScope 已经不可用。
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
        private const val NOTICE_MS = 2_000L

        /** 预览进度八十毫秒读一次，跟得上耳朵又不至于每帧问一次播放器。 */
        private const val PreviewTickMs = 80L

        /** 转写攒这么久再放行：两帧一拍，既比每块都重组省下一大截，又看不出落后。 */
        private const val TranscriptWindowMs = 32L
        private const val Tag = "ChatViewModel"
        private const val CopyLabel = "Voca"
        private const val AssessorLocale = "en-US"
        private const val ExitPersistMs = 2_000L
        private const val MaxUplinkBytes = 16_000 * 2 * 120
        private const val GreetingPrompt =
            "用一句自然的英文开场，问我今天过得怎么样，不要解释你是模型。"

        /** 这几种事件都会让一轮助手回复停下来，被截断的那几轮要补齐音频路径。 */
        private val AttachAudioEvents = setOf<TurnEvent>(
            TurnEvent.TurnComplete,
            TurnEvent.Interrupted,
            TurnEvent.PressStart,
        )
    }
}

/**
 * 自动名回到手上时该写给哪一条：只有还是收口的那一段、并且没被手动改过名才写回。
 * 期间可能已经换了段（A 段的名字不能写到 B 段上），或者用户自己改了名（手动名不让顶掉）。
 */
internal fun autoNameTarget(last: SessionRecord?, endedId: String, name: String): SessionRecord? =
    last?.takeIf { it.id == endedId && !it.manualName }?.copy(name = name)

/** 一轮助手回复的一段下行音频，落到这一轮自己的录音文件上。 */
internal class AudioChunk(val turnId: String, val pcm: ByteArray)

/** 待确认的突发录音：遇空闲断连时保留，新连接就绪后补发一次；dispatched 保证同条连接不重发。 */
private data class PendingBurst(
    val turnId: String,
    val pcm: ByteArray,
    val retries: Int,
    val dispatched: Boolean,
)

/**
 * 音频的闸：删掉的那一轮在队列里排着的分片会比删除动作晚到，
 * 不拦下来就会把刚抹掉的录音文件重写出一份残段，声音也会接着放。
 */
internal class AudioGate {
    private val deleted = mutableSetOf<String>()

    fun delete(turnId: String) {
        deleted += turnId
    }

    /** 这一块还能不能写盘、还能不能出声。 */
    fun accepts(turnId: String): Boolean = turnId !in deleted

    /** 开新的一段整份清掉：轮次标识带纳秒，新的一段不会与旧的撞上。 */
    fun reset() = deleted.clear()
}

/** 分析结果的去处：那一轮还在手上交给状态机，已经被收段带走就直接落地。 */
internal enum class AnalysisRoute { Flow, Store }

/**
 * 收段会换掉整屏对话，在飞的分析回来时状态机里已经找不到这一轮；
 * 那一下再 dispatch 就被丢掉，评测与发音分永远停在待分析。
 */
internal fun analysisRoute(turns: List<Turn>, turnId: String): AnalysisRoute =
    if (turns.any { it.id == turnId }) AnalysisRoute.Flow else AnalysisRoute.Store

/** 把一家的可见清单注入目录副本，界面只读 provider.models，不写供应商分支。 */
internal fun injectModels(
    providers: List<TextProvider>,
    providerId: String,
    models: List<TextModel>,
): List<TextProvider> = providers.map { if (it.id == providerId) it.copy(models = models) else it }

/** 实时语音还缺凭证时的提示语。按录音与打字输入共用同一句，指向设置里那一栏。 */
internal const val FillLiveKey = "请填写语音模型 apikey"
private const val ConnectingNotice = "正在连接语音服务"
private const val ReconnectingNotice = "连接失败，正在重连"

/** 线路不收文字时的提示语。开场问候与打字输入共用同一句。 */
internal const val TextUnsupported = "当前语音模型不支持打字"

/** 发音网络请求失败时的提示语。 */
internal const val TtsUnconfigured = "当前所选模型不支持朗读"
internal const val TtsFailed = "发音服务连接失败"

/** 松手后本地判定没收到人声时的提示语。不说这一句，界面回空态就与“没录上”无从分辨。 */
internal const val NoSpeech = "没有听到声音"

/** 删一轮只从这一轮身上动手，别的轮次原样留着。 */
internal fun List<Turn>.minusTurn(turnId: String): List<Turn> = filterNot { it.id == turnId }

/**
 * 文本通道的准入：连接先得就绪，适配器的能力清单还得自报收文字。
 * 未就绪只在日志里说一句，界面不出声；只有配置问题与能力不支持才弹提示。
 */
internal enum class TextGate { Allowed, Waiting, Unsupported, Unconfigured }

internal fun textGate(connection: Connection, capabilities: Capabilities?): TextGate = when (connection) {
    Connection.Unconfigured -> TextGate.Unconfigured
    Connection.Connecting, Connection.Failed -> TextGate.Waiting
    Connection.Ready -> if (capabilities?.acceptsText == false) TextGate.Unsupported else TextGate.Allowed
}

/** 实时语音链路的供应商故障统一带出「语音模型：」前缀，免得和发音评测、文本分析混成一团。 */
internal fun liveFaultNotice(message: String): String = when (message) {
    ProviderFault.Key,
    ProviderFault.Quota,
    ProviderFault.Busy,
    ProviderFault.Region,
    ProviderFault.Config,
    -> "语音模型：$message"
    else -> message
}

/**
 * 清单到位后的选择：每家各写自己那一格，空清单与已落在清单里的选择都不动，
 * 空着或不在清单里就改到最新一个。返回 null 表示设置不用改写。
 */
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

private fun hostOf(provider: TextProvider): String =
    provider.endpoint.substringAfter("://").substringBefore('/').ifBlank { "未填写" }

/**
 * 未连接后的长退避时间表。底数一秒逐次翻倍、封顶三十秒，每次叠 0..300 ms 抖动，
 * 抖动取 [0,1] 的比例参数，便于把上下界写进单测而不依赖随机源。
 */
object ReconnectBackoff {
    const val BaseMs = 1_000L
    const val MaxMs = 30_000L
    const val JitterMs = 300L

    fun delayMs(attempt: Int, jitter: Double): Long {
        var base = BaseMs
        repeat(attempt.coerceAtLeast(0)) {
            if (base < MaxMs) base = (base * 2).coerceAtMost(MaxMs)
        }
        return base + (jitter.coerceIn(0.0, 1.0) * JitterMs).toLong()
    }
}

/**
 * 一轮自动重连的序号与代号。[epoch] 每被取消、跳过或重置一次就前进一格，
 * 已经在飞的等待回来时拿着旧代号对不上就作废，取消因此不必只靠取消定时器收竞态。
 */
data class ReconnectState(val attempt: Int = 0, val epoch: Int = 0) {
    fun waitMs(jitter: Double): Long = ReconnectBackoff.delayMs(attempt, jitter)

    /** 这一次等待已经排上，下一次失败按翻倍算。 */
    fun scheduled(): ReconnectState = copy(attempt = attempt + 1)

    /** 跳过当前等待立刻重试一次：序号不动，只作废在飞的那次定时。 */
    fun skipped(): ReconnectState = copy(epoch = epoch + 1)

    /** 握手成功，或者收段、进入回看、改配置取消这一轮：序号回到一秒。 */
    fun reset(): ReconnectState = ReconnectState(attempt = 0, epoch = epoch + 1)

    fun isCurrent(epoch: Int): Boolean = epoch == this.epoch
}
