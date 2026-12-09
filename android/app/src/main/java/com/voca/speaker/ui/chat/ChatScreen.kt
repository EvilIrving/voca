package com.voca.speaker.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.domain.PracticeMode
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.Turn
import com.voca.speaker.ui.component.CoachTypingBubble
import com.voca.speaker.ui.component.EchoTurn
import com.voca.speaker.ui.component.HintCard
import com.voca.speaker.ui.component.NightAmbientCanvas
import com.voca.speaker.ui.component.NightPill
import com.voca.speaker.ui.component.NightStatChip
import com.voca.speaker.ui.component.NightTopBar
import com.voca.speaker.ui.component.NightTopBarKind
import com.voca.speaker.ui.component.PlaybackState
import com.voca.speaker.ui.component.UserBubble
import com.voca.speaker.ui.component.YouPendingBubble
import com.voca.speaker.ui.component.nightGlow
import com.voca.speaker.ui.component.practiceModeVisual
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.session.claimHorizontalDrag
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type
import com.voca.speaker.ui.theme.VocaMotion
import kotlinx.coroutines.flow.StateFlow

private val ListBottomPadding = NightDockSpec.TotalBottomClearance + 12.dp
private val StatusPillBottomPadding = NightDockSpec.DockHeight + NightDockSpec.BottomPadding + 18.dp

/**
 * 主对话页的全部交互回调：收拢顶栏导航、语音采集、文本发送、玩法切换、草稿编辑与气泡操作。
 */
@Immutable
data class ChatActions(
    val onRecordPressStart: () -> Boolean,
    val onRecordArmed: (Boolean) -> Unit,
    val onRecordPressEnd: (cancelled: Boolean) -> Unit,
    val onRecordHold: (held: Boolean) -> Unit,
    val onPreviewToggle: () -> Unit,
    val onSendText: (String) -> Unit,
    val onStopResponding: () -> Unit,
    val onPlayTurn: (turnId: String) -> Unit,
    val onReviewClick: (Turn) -> Unit,
    val onRetryReply: (userTurnId: String) -> Unit,
    val onRetryAnalysis: (turnId: String) -> Unit,
    val onSaveTurn: (turnId: String, saved: Boolean) -> Unit,
    val onDeleteTurn: (turnId: String) -> Unit,
    val onTranslateTurn: (turnId: String) -> Unit,
    val onCopyTurn: (turnId: String) -> Unit,
    val onVocabClick: () -> Unit,
    val onNewSession: () -> Unit,
    val onExitSession: () -> Unit,
    val onSessionNameTap: () -> Unit,
    val onOpenDrawer: () -> Unit = onSessionNameTap,
    val onOpenProfile: () -> Unit = {},
    val onOpenModeSheet: () -> Unit = onNewSession,
    val onSelectStageMode: (PracticeMode) -> Unit = {},
    val onStartStageMode: (PracticeMode) -> Unit = {},
    val onTranscribeToDraft: () -> Unit = {},
    val onUpdateVoiceDraft: (String) -> Unit = {},
    val onSendVoiceDraft: () -> Unit = {},
    val onDiscardVoiceDraft: () -> Unit = {},
    val onPlayVoiceDraft: () -> Unit = {},
    val onShadowRewrite: (Turn, String) -> Unit = { _, _ -> },
    val onQuickSaveChunk: (word: String, example: String) -> Unit = { _, _ -> },
)

/** 流式字幕与当前音频播报句柄的打包投影。 */
@Immutable
data class ChatPlayback(
    val streamingText: StateFlow<String>,
    val state: () -> PlaybackState,
    val sessionId: Long = 0L,
    val playingTurnId: String? = null,
)

@Composable
fun ChatScreen(
    state: ChatState,
    playback: ChatPlayback,
    actions: ChatActions,
    vocabToday: Int,
    elapsedMs: Long,
    levels: FloatArray,
    levelFrame: Long,
    preview: VoicePreview? = null,
    streakDays: Int = 0,
    todayMinutes: Int = 0,
    vocabDue: Int = 0,
) {
    val turns = state.turns
    val sessionName = state.sessionName.orEmpty()
    val streamingText = playback.streamingText
    val playbackState = playback.state
    val playbackSessionId = playback.sessionId
    val playingTurnId = playback.playingTurnId

    // 还没出字的草稿轮占的是轮次位置，不直接画成空泡。
    val shown = remember(turns, state.streamingTurnId) {
        turns.filter { it.text.isNotBlank() || it.id == state.streamingTurnId }
    }
    val reversed = remember(shown) { shown.asReversed() }
    val retryTargets = remember(turns) {
        buildMap {
            for (turn in turns) {
                if (turn.speaker == Speaker.Echo) {
                    retryTargetOf(turns, turn.id)?.let { put(turn.id, it) }
                }
            }
        }
    }
    // 陪练气泡下可一键收录的语块：优先取陪练轮自身，否则从紧邻的本轮用户评测中提取。
    val echoChunks = remember(turns) {
        buildMap {
            for (index in turns.indices) {
                val turn = turns[index]
                if (turn.speaker == Speaker.Echo) {
                    val own = turn.review?.chunks.orEmpty()
                    val fromUser = if (own.isEmpty() && index > 0 && turns[index - 1].speaker == Speaker.User) {
                        turns[index - 1].review?.chunks.orEmpty()
                    } else {
                        emptyList()
                    }
                    val chunks = (own.ifEmpty { fromUser }).filter { it.isNotBlank() }.take(2)
                    if (chunks.isNotEmpty()) put(turn.id, chunks)
                }
            }
        }
    }

    val isEmptyStage = shown.isEmpty() &&
        state.phase != ChatPhase.Transcribing &&
        state.phase != ChatPhase.Thinking

    NightAmbientCanvas {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
        ) {
            if (isEmptyStage) {
                NightTopBar(
                    kind = NightTopBarKind.Home,
                    onLeadingClick = actions.onOpenDrawer,
                    onTrailingClick = actions.onOpenProfile,
                )
            } else {
                NightTopBar(
                    kind = NightTopBarKind.Chat,
                    title = sessionName.ifBlank { state.mode.label },
                    subtitle = "${state.mode.label} · 第 ${state.round.coerceAtLeast(1)} 回合",
                    onLeadingClick = actions.onOpenDrawer,
                    onTitleClick = actions.onOpenDrawer,
                    onTrailingClick = actions.onOpenModeSheet,
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                val showPhasePill = state.phase == ChatPhase.Transcribing ||
                    state.phase == ChatPhase.Thinking ||
                    state.phase == ChatPhase.Speaking

                if (isEmptyStage) {
                    EmptyStageContent(
                        selectedMode = state.mode,
                        streakDays = streakDays,
                        todayMinutes = todayMinutes,
                        vocabDue = vocabDue,
                        onOpenProfile = actions.onOpenProfile,
                        onOpenVocab = actions.onVocabClick,
                        onSelectMode = { mode ->
                            actions.onSelectStageMode(mode)
                            if (mode != PracticeMode.Free) {
                                actions.onStartStageMode(mode)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (!state.recording && state.voiceDraft == null) {
                        NightPill(
                            label = "按住说话 · 点一下长说",
                            height = 30.dp,
                            fill = Palette.s2,
                            contentColor = Palette.text2,
                            textStyle = Type.nightLabel.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = StatusPillBottomPadding),
                        )
                    }
                } else {
                    val listState = rememberLazyListState()
                    val newestKey = when {
                        state.phase == ChatPhase.Thinking && state.streamingTurnId == null -> "coach-typing"
                        state.phase == ChatPhase.Transcribing -> "you-pending"
                        else -> shown.lastOrNull()?.id
                    }
                    var pinnedNewest by remember { mutableStateOf<String?>(null) }
                    SideEffect {
                        if (newestKey != null && newestKey != pinnedNewest) {
                            listState.requestScrollToItem(0)
                            pinnedNewest = newestKey
                        }
                    }

                    LazyColumn(
                        state = listState,
                        reverseLayout = true,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = Spacing.screen,
                            end = Spacing.screen,
                            top = Spacing.bubble,
                            bottom = if (showPhasePill) ListBottomPadding + 54.dp else ListBottomPadding,
                        ),
                        verticalArrangement = Arrangement.spacedBy(Spacing.bubble, Alignment.Bottom),
                    ) {
                        if (state.phase == ChatPhase.Thinking && state.streamingTurnId == null) {
                            item(key = "coach-typing", contentType = "typing") {
                                CoachTypingBubble()
                            }
                        }
                        if (state.phase == ChatPhase.Transcribing) {
                            item(key = "you-pending", contentType = "pending") {
                                YouPendingBubble()
                            }
                        }
                        state.hint?.let { hint ->
                            item(key = "hint", contentType = "hint") { HintCard(hint) }
                        }
                        items(
                            items = reversed,
                            key = { it.id },
                            contentType = { it.speaker },
                        ) { turn ->
                            when (turn.speaker) {
                                Speaker.Echo -> {
                                    val isStreaming = turn.id == state.streamingTurnId
                                    val isPlaying = turn.id == playingTurnId
                                    val retryTarget = retryTargets[turn.id]
                                    EchoRow(
                                        turn = turn,
                                        streaming = isStreaming,
                                        isPlaying = isPlaying,
                                        streamingText = if (isStreaming) streamingText else null,
                                        playbackState = if (isStreaming || isPlaying) playbackState else null,
                                        playbackSessionId = if (isStreaming || isPlaying) playbackSessionId else 0L,
                                        translation = turn.translation,
                                        expanded = turn.id in state.expandedTranslations,
                                        translating = turn.id in state.loadingTranslations,
                                        retryable = retryTarget != null,
                                        chunks = echoChunks[turn.id].orEmpty(),
                                        onPlay = { actions.onPlayTurn(turn.id) },
                                        onTranslate = { actions.onTranslateTurn(turn.id) },
                                        onSave = { actions.onSaveTurn(turn.id, !turn.saved) },
                                        onCopy = { actions.onCopyTurn(turn.id) },
                                        onRetry = { retryTarget?.let(actions.onRetryAnalysis) },
                                        onDelete = { actions.onDeleteTurn(turn.id) },
                                        onQuickSaveChunk = { chunk -> actions.onQuickSaveChunk(chunk, turn.text) },
                                    )
                                }

                                Speaker.User -> UserBubble(
                                    turn = turn,
                                    onOpenReview = { actions.onReviewClick(turn) },
                                    onRetryAnalysis = { actions.onRetryAnalysis(turn.id) },
                                    replyFailed = state.failedReplyTurnId == turn.id,
                                    onRetryReply = { actions.onRetryReply(turn.id) },
                                    onShadowRewrite = { rewriteText -> actions.onShadowRewrite(turn, rewriteText) },
                                )
                            }
                        }
                    }
                }

                // C1/C2/播报阶段状态胶囊：青柠点（转写）或紫光点（思考/播放）+ 单点停止。
                androidx.compose.animation.AnimatedVisibility(
                    visible = showPhasePill && !state.recording && state.voiceDraft == null,
                    enter = fadeIn(VocaMotion.toastProgressSpec) +
                        slideInVertically(VocaMotion.toastOffsetSpec) { it / 2 },
                    exit = fadeOut(VocaMotion.toastProgressSpec) +
                        slideOutVertically(VocaMotion.toastOffsetSpec) { it / 2 },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = StatusPillBottomPadding),
                ) {
                    NightStatusPill(
                        phase = state.phase,
                        onStop = actions.onStopResponding,
                    )
                }

                VoiceInputBar(
                    elapsedMs = elapsedMs,
                    levels = levels,
                    levelFrame = levelFrame,
                    recording = state.recording,
                    acceptsText = true,
                    preview = preview,
                    vocabToday = vocabToday,
                    voiceDraft = state.voiceDraft,
                    onVocabClick = actions.onVocabClick,
                    onTranscribeToDraft = actions.onTranscribeToDraft,
                    onUpdateVoiceDraft = actions.onUpdateVoiceDraft,
                    onSendVoiceDraft = actions.onSendVoiceDraft,
                    onDiscardVoiceDraft = actions.onDiscardVoiceDraft,
                    onPlayVoiceDraft = actions.onPlayVoiceDraft,
                    onPressStart = actions.onRecordPressStart,
                    onArmed = actions.onRecordArmed,
                    onPressEnd = actions.onRecordPressEnd,
                    onHold = actions.onRecordHold,
                    onPreviewToggle = actions.onPreviewToggle,
                    onSendText = actions.onSendText,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/** B1 · 空舞台：大标题 + 发光青柠点 + 三枚统计芯片 + 横滑六种玩法卡。 */
@Composable
private fun EmptyStageContent(
    selectedMode: PracticeMode,
    streakDays: Int,
    todayMinutes: Int,
    vocabDue: Int,
    onOpenProfile: () -> Unit,
    onOpenVocab: () -> Unit,
    onSelectMode: (PracticeMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(top = 28.dp, bottom = StatusPillBottomPadding + 48.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 24.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = "Voca",
                    style = Type.nightDisplay,
                    maxLines = 1,
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .padding(bottom = 14.dp)
                        .size(14.dp)
                        .nightGlow(Palette.lime, alpha = 0.8f, radius = 14.dp)
                        .clip(CircleShape)
                        .background(Palette.lime),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Speak freely.",
                style = Type.heroTagline,
                maxLines = 1,
            )
            Spacer(Modifier.height(28.dp))
            Box(modifier = Modifier.fillMaxWidth().claimHorizontalDrag()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NightStatChip(
                        label = "$streakDays 天",
                        icon = FluentIcons.Fire,
                        iconTint = Palette.amber,
                        onClick = onOpenProfile,
                    )
                    NightStatChip(
                        label = "$todayMinutes 分钟",
                        icon = FluentIcons.Timer,
                        iconTint = Palette.text2,
                        onClick = onOpenProfile,
                    )
                    NightStatChip(
                        label = "待复习 $vocabDue",
                        icon = FluentIcons.Flash,
                        iconTint = Palette.pink,
                        onClick = onOpenVocab,
                    )
                }
            }
            Spacer(Modifier.height(42.dp))
            Text(
                text = "玩法",
                style = Type.nightLabel.copy(fontSize = 13.sp, color = Palette.text3),
            )
        }

        Spacer(Modifier.height(12.dp))

        Box(modifier = Modifier.fillMaxWidth().claimHorizontalDrag()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(items = PracticeMode.entries, key = { it.wire }) { mode ->
                    val (icon, tint) = practiceModeVisual(mode)
                    val meta = if (mode == PracticeMode.BlindRecall && vocabDue > 0) {
                        "$vocabDue 条"
                    } else {
                        mode.meta
                    }
                    StageModeCard(
                        name = mode.label,
                        meta = meta,
                        icon = icon,
                        accent = tint,
                        selected = mode == selectedMode,
                        onClick = { onSelectMode(mode) },
                    )
                }
            }
        }
    }
}

/** 空舞台横滑玩法卡（136×168dp）：选中为发光青柠实卡，未选为 surface-1 深卡配玩法色图标块。 */
@Composable
private fun StageModeCard(
    name: String,
    meta: String,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(26.dp)
    Surface(
        modifier = Modifier
            .then(
                if (selected) Modifier.nightGlow(Palette.lime, alpha = 0.32f, radius = 22.dp)
                else Modifier,
            )
            .size(width = 136.dp, height = 168.dp)
            .clip(shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        color = if (selected) Palette.lime else Palette.s1,
        shape = shape,
        border = if (selected) null else BorderStroke(1.dp, Palette.strokeSubtle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (selected) Palette.bg else accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) Palette.lime else accent,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = name,
                    style = Type.nightHeading.copy(
                        fontSize = 18.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (selected) Palette.bg else Palette.text1,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = meta,
                    style = Type.nightLabel.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Normal,
                        color = if (selected) Palette.bg.copy(alpha = 0.7f) else Palette.text3,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 陪练一轮：气泡在上，夜光动作条与可收语块芯片紧贴在下。 */
@Composable
private fun EchoRow(
    turn: Turn,
    streaming: Boolean,
    isPlaying: Boolean,
    streamingText: StateFlow<String>?,
    playbackState: (() -> PlaybackState)?,
    playbackSessionId: Long,
    translation: String?,
    expanded: Boolean,
    translating: Boolean,
    retryable: Boolean,
    chunks: List<String>,
    onPlay: () -> Unit,
    onTranslate: () -> Unit,
    onSave: () -> Unit,
    onCopy: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
    onQuickSaveChunk: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        EchoTurn(
            turn = turn,
            translation = translation,
            expanded = expanded,
            streaming = streaming,
            isPlaying = isPlaying,
            streamingText = streamingText,
            playbackState = playbackState,
            playbackSessionId = playbackSessionId,
        )
        if (!streaming) {
            Spacer(Modifier.height(MessageActionsSpec.BubbleGap))
            MessageActionBar(
                actions = messageActions(
                    MessageActionsState(
                        text = turn.text,
                        saved = turn.saved,
                        expanded = expanded,
                        translating = translating,
                        retryable = retryable,
                    ),
                ),
                reading = isPlaying,
                saved = turn.saved,
                chunks = chunks,
                onQuickSaveChunk = onQuickSaveChunk,
                onPick = { command ->
                    when (command) {
                        MessageCommand.Speak -> onPlay()
                        MessageCommand.Translate -> onTranslate()
                        MessageCommand.Save -> onSave()
                        MessageCommand.Copy -> onCopy()
                        MessageCommand.Retry -> onRetry()
                        MessageCommand.Delete -> onDelete()
                    }
                },
            )
        }
    }
}

/** 夜光过场状态胶囊（StatusPill）：转写用青柠灯，思考与播放用紫光灯，右侧竖线隔开停止动作。 */
@Composable
private fun NightStatusPill(
    phase: ChatPhase,
    onStop: () -> Unit,
) {
    val label = when (phase) {
        ChatPhase.Transcribing -> "正在转写"
        ChatPhase.Thinking -> "正在思考"
        ChatPhase.Speaking -> "正在播放"
        else -> return
    }
    val isYouTone = phase == ChatPhase.Transcribing
    val dotColor = if (isYouTone) Palette.lime else Palette.violet
    val actionLabel = if (isYouTone) "取消" else "停止"

    Surface(
        color = Palette.s2,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, Palette.strokeSoft),
    ) {
        Row(
            modifier = Modifier
                .height(36.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .nightGlow(dotColor, alpha = 0.85f, radius = 8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = label,
                style = Type.nightLabel.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Palette.text2,
                ),
                maxLines = 1,
            )
            Box(
                modifier = Modifier
                    .size(width = 1.dp, height = 14.dp)
                    .background(Palette.text1.copy(alpha = 0.15f)),
            )
            Text(
                text = actionLabel,
                style = Type.nightLabel.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.lime,
                ),
                maxLines = 1,
                modifier = Modifier
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onStop,
                    )
                    .padding(vertical = 4.dp),
            )
        }
    }
}

/** 对话进行中才出新会话动作；空着的新会话与接着聊的历史会话都不放。 */
internal fun showNewSessionAction(continuing: Boolean, turnCount: Int): Boolean =
    !continuing && turnCount > 0

/** 顶栏尺寸常数，保留供单测与既有布局校验使用。 */
object TopBarSpec {
    val IconButton = 32.dp
    val Icon = 20.dp
    val NameMax = 108.dp
    val NameMin = 76.dp
    val Badge = 16.dp
}
