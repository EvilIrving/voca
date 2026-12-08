package com.voca.speaker.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.voca.speaker.BuildConfig
import com.voca.speaker.data.FeedbackResult
import com.voca.speaker.data.RemoteConfig
import com.voca.speaker.data.UpdateCheckResult
import com.voca.speaker.data.startOfLocalDay
import com.voca.speaker.domain.LegalContent
import com.voca.speaker.domain.PracticeMode
import com.voca.speaker.domain.PronunciationReview
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.VocabFilter
import com.voca.speaker.domain.currentStreakDays
import com.voca.speaker.domain.todayMinutes
import com.voca.speaker.domain.vocabPage
import com.voca.speaker.ui.chat.ChatActions
import com.voca.speaker.ui.chat.ChatPlayback
import com.voca.speaker.ui.chat.ChatScreen
import com.voca.speaker.ui.chat.ChatViewModel
import com.voca.speaker.ui.component.Pressable
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.navigation.NightEditorKind
import com.voca.speaker.ui.navigation.VocaRoute
import com.voca.speaker.ui.navigation.rememberVocaRouter
import com.voca.speaker.ui.onboarding.OnboardingFlow
import com.voca.speaker.ui.overlay.OverlayController
import com.voca.speaker.ui.overlay.VocaModal
import com.voca.speaker.ui.overlay.VocaNoticeHost
import com.voca.speaker.ui.overlay.VocaOverlayHost
import com.voca.speaker.ui.profile.ProfileScreen
import com.voca.speaker.ui.profile.TopupScreen
import com.voca.speaker.ui.profile.TopupSuccessScreen
import com.voca.speaker.ui.profile.formatMemoryTimestamp
import com.voca.speaker.ui.review.ReviewSheet
import com.voca.speaker.ui.review.ShadowPracticeScreen
import com.voca.speaker.ui.session.DrawerScaffold
import com.voca.speaker.ui.session.NewSessionModeSheet
import com.voca.speaker.ui.session.SessionDrawer
import com.voca.speaker.ui.session.rememberDrawerState
import com.voca.speaker.ui.settings.HostedActions
import com.voca.speaker.ui.settings.NightTextEditorScreen
import com.voca.speaker.ui.settings.ProviderDetailScreen
import com.voca.speaker.ui.settings.SettingsScreen
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type
import com.voca.speaker.ui.vocab.BlindTestScreen
import com.voca.speaker.ui.vocab.VocabDetailScreen
import com.voca.speaker.ui.vocab.VocabScreen
import kotlinx.coroutines.launch

private data class ActiveShadow(
    val targetText: String,
    val baseline: PronunciationReview?,
)

@Composable
fun VocaRoot(
    vm: ChatViewModel = viewModel(),
    initialDeepLink: String? = null,
    onDeepLinkHandled: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()
    val state by vm.state.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val playingTurnId by vm.playingTurnId.collectAsStateWithLifecycle()
    val playbackSessionId by vm.playbackSessionId.collectAsStateWithLifecycle()
    val levels = vm.levels
    val levelFrame by vm.levelFrame.collectAsStateWithLifecycle()
    val elapsedMs by vm.elapsedMs.collectAsStateWithLifecycle()
    val voicePreview by vm.voicePreview.collectAsStateWithLifecycle()
    val shadowState by vm.shadowState.collectAsStateWithLifecycle()
    val blindTestState by vm.blindTestState.collectAsStateWithLifecycle()
    val blindRecording by vm.blindRecording.collectAsStateWithLifecycle()
    val blindTranscribing by vm.blindTranscribing.collectAsStateWithLifecycle()

    val vocab by vm.vocab.collectAsStateWithLifecycle()
    val nowMs = System.currentTimeMillis()
    val todayStartMs = startOfLocalDay(nowMs)
    val vocabToday = remember(vocab, todayStartMs) {
        vocab.count { it.lastSeenAt >= todayStartMs }
    }
    val vocabDue = remember(vocab, todayStartMs) {
        vocabPage(vocab, todayStartMs, VocabFilter.Due).counts.due
    }
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val checkIn by vm.checkIn.collectAsStateWithLifecycle()
    val streakDays = remember(checkIn, todayStartMs) { checkIn.currentStreakDays(nowMs) }
    val todayMinutes = remember(checkIn, todayStartMs) { checkIn.todayMinutes(nowMs) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val hostedBusy by vm.hostedBusy.collectAsStateWithLifecycle()
    val otpCooldownSec by vm.otpCooldownSec.collectAsStateWithLifecycle()
    val pendingTopupUrl by vm.pendingTopupUrl.collectAsStateWithLifecycle()
    val trialTopupAvailable by vm.trialTopupAvailable.collectAsStateWithLifecycle()
    val lastTopupSuccess by vm.lastTopupSuccess.collectAsStateWithLifecycle()
    val isOnline by vm.isOnline.collectAsStateWithLifecycle()
    val remoteConfig by vm.remoteConfig.collectAsStateWithLifecycle()
    val hostedActions = remember(vm) {
        HostedActions(
            onSendOtp = vm::sendHostedOtp,
            onVerifyOtp = vm::verifyHostedOtp,
            onTopup = vm::requestHostedTopup,
            onRedeem = vm::redeemHostedCode,
            onToggleEnabled = vm::toggleHostedEnabled,
            onSelectVoice = vm::selectHostedVoice,
            onLogout = vm::logoutHosted,
            onDeleteAccount = vm::deleteHostedAccount,
        )
    }
    val providers by vm.providers.collectAsStateWithLifecycle()
    val textProviders by vm.textProviders.collectAsStateWithLifecycle()
    val probingGroup by vm.probingGroup.collectAsStateWithLifecycle()
    val memory by vm.memoryText.collectAsStateWithLifecycle()
    val memoryUpdatedAt by vm.memoryUpdatedAt.collectAsStateWithLifecycle()

    val router = rememberVocaRouter()
    val overlayController = remember { OverlayController() }
    val activeModal by overlayController.activeModal.collectAsStateWithLifecycle()
    var reviewTurnId by remember { mutableStateOf<String?>(null) }
    var activeShadow by remember { mutableStateOf<ActiveShadow?>(null) }
    var showModeSheet by remember { mutableStateOf(false) }
    var modeSheetInitial by remember { mutableStateOf(PracticeMode.Free) }
    var dismissedBanner by rememberSaveable { mutableStateOf<String?>(null) }
    var promptedOptionalVersion by rememberSaveable { mutableStateOf(0) }
    var askedMicOnce by rememberSaveable { mutableStateOf(false) }
    var uploadingLog by remember { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }
    val drawer = rememberDrawerState()
    val drawerShown by remember(drawer) { derivedStateOf { drawer.current > 0.001f } }
    val continuing = state.sessionId != null

    val reviewTurn = remember(reviewTurnId, state.turns) {
        val id = reviewTurnId ?: return@remember null
        state.turns.firstOrNull { it.id == id }
    }
    val reviewRoundNumber = remember(reviewTurnId, state.turns) {
        val id = reviewTurnId ?: return@remember 0
        var count = 0
        for (t in state.turns) {
            if (t.speaker == Speaker.User && t.text.isNotBlank()) count += 1
            if (t.id == id) return@remember count
        }
        0
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.onHostedForegroundResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(pendingTopupUrl) {
        val url = pendingTopupUrl ?: return@LaunchedEffect
        vm.consumePendingTopupUrl(url)
        val launched = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!launched) {
            vm.showNotice("未能打开支付页面，请检查支付宝或浏览器")
        }
    }

    LaunchedEffect(lastTopupSuccess) {
        val info = lastTopupSuccess ?: return@LaunchedEffect
        vm.consumeTopupSuccess()
        router.navigate(VocaRoute.TopupSuccess(info.addedCredits, info.totalCredits))
    }

    LaunchedEffect(initialDeepLink) {
        val link = initialDeepLink ?: return@LaunchedEffect
        if (router.handleDeepLink(link)) {
            reviewTurnId = null
            activeShadow = null
            showModeSheet = false
            drawer.close()
            if (router.current == VocaRoute.Settings || router.current == VocaRoute.Topup || router.current == VocaRoute.Profile) {
                vm.onHostedForegroundResume()
            }
        }
        onDeepLinkHandled(link)
    }

    LaunchedEffect(remoteConfig) {
        when {
            remoteConfig.isInMaintenance() -> {
                overlayController.show(
                    VocaModal.BlockingNotice(
                        title = "服务维护中",
                        body = remoteConfig.maintenanceMessage,
                    ),
                )
            }

            remoteConfig.requiresForceUpdate(BuildConfig.VERSION_CODE) -> {
                overlayController.show(forceUpdateModal(context, remoteConfig))
            }

            else -> {
                if (overlayController.activeModal.value is VocaModal.BlockingNotice) {
                    overlayController.dismiss()
                }
                if (
                    remoteConfig.hasOptionalUpdate(BuildConfig.VERSION_CODE) &&
                    remoteConfig.latestVersionCode != promptedOptionalVersion
                ) {
                    promptedOptionalVersion = remoteConfig.latestVersionCode
                    overlayController.show(optionalUpdateModal(context, overlayController, remoteConfig))
                }
            }
        }
    }

    LaunchedEffect(drawerShown) {
        if (drawerShown) {
            vm.dismissNotice()
            vm.loadSessions()
        }
    }

    LaunchedEffect(router.current) {
        if (router.current == VocaRoute.Settings || router.current == VocaRoute.Profile || router.current == VocaRoute.Topup) {
            vm.loadSessions()
            if (settings.hosted.signedIn) vm.refreshHostedAccount()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            vm.showNotice("麦克风已授权")
        } else {
            overlayController.show(micPermissionDeniedModal(context, overlayController))
        }
    }

    val ensureMicPermission: () -> Boolean = remember(context, activity, overlayController, permissionLauncher) {
        {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) {
                true
            } else {
                val permanentlyDenied = askedMicOnce &&
                    activity != null &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(
                        activity,
                        Manifest.permission.RECORD_AUDIO,
                    )
                if (permanentlyDenied) {
                    overlayController.show(micPermissionDeniedModal(context, overlayController))
                } else {
                    overlayController.show(
                        VocaModal.Confirm(
                            title = LegalContent.MicPermissionTitle,
                            body = LegalContent.MicPermissionRationale,
                            confirmLabel = "继续授权",
                            cancelLabel = "暂不",
                            onConfirm = {
                                overlayController.dismiss()
                                askedMicOnce = true
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                        ),
                    )
                }
                false
            }
        }
    }

    val openShadow: (String, PronunciationReview?) -> Unit = remember(vm, ensureMicPermission) {
        { targetText, baseline ->
            activeShadow = ActiveShadow(targetText, baseline)
            if (ensureMicPermission()) {
                vm.startShadowPractice(targetText)
            }
        }
    }

    val chatPlayback = remember(vm, playbackSessionId, playingTurnId) {
        ChatPlayback(
            streamingText = vm.streamingText,
            state = vm::playbackState,
            sessionId = playbackSessionId,
            playingTurnId = playingTurnId,
        )
    }

    val chatActions = remember(vm, drawer, router, ensureMicPermission, openShadow) {
        ChatActions(
            onRecordPressStart = {
                if (ensureMicPermission()) vm.onRecordPressStart() else false
            },
            onRecordArmed = vm::onRecordArmed,
            onRecordPressEnd = vm::onRecordPressEnd,
            onRecordHold = vm::onRecordHold,
            onPreviewToggle = vm::togglePreviewPlayback,
            onSendText = vm::sendText,
            onStopResponding = vm::stopResponding,
            onPlayTurn = vm::playTurn,
            onReviewClick = { reviewTurnId = it.id },
            onRetryReply = vm::retryReply,
            onRetryAnalysis = vm::retryAnalysis,
            onSaveTurn = vm::setSaved,
            onDeleteTurn = vm::deleteTurn,
            onTranslateTurn = vm::toggleTranslate,
            onCopyTurn = vm::copyTurn,
            onVocabClick = { router.navigate(VocaRoute.Vocab) },
            onNewSession = vm::startNewSession,
            onExitSession = vm::leaveSession,
            onSessionNameTap = { drawer.open() },
            onOpenDrawer = { drawer.open() },
            onOpenProfile = { router.navigate(VocaRoute.Profile) },
            onOpenModeSheet = {
                modeSheetInitial = vm.state.value.mode
                showModeSheet = true
            },
            onSelectStageMode = vm::selectStageMode,
            onStartStageMode = { mode ->
                if (mode == PracticeMode.BlindRecall) {
                    if (vm.openBlindTest()) router.navigate(VocaRoute.BlindTest)
                } else {
                    modeSheetInitial = mode
                    showModeSheet = true
                }
            },
            onTranscribeToDraft = vm::requestTranscribeToDraft,
            onUpdateVoiceDraft = vm::updateVoiceDraftText,
            onSendVoiceDraft = vm::sendVoiceDraft,
            onDiscardVoiceDraft = vm::discardVoiceDraft,
            onPlayVoiceDraft = vm::playVoiceDraftPreview,
            onShadowRewrite = { turn, text -> openShadow(text, turn.review?.pronunciation) },
            onQuickSaveChunk = vm::quickSaveChunk,
        )
    }

    val showFirstRunOnboarding = !settings.onboardingCompleted

    BackHandler(
        enabled = activeModal != null ||
            activeShadow != null ||
            reviewTurn != null ||
            showModeSheet ||
            drawerShown ||
            router.canPop ||
            continuing,
    ) {
        when {
            activeModal != null -> overlayController.requestDismiss()
            activeShadow != null -> {
                vm.cancelShadowPractice()
                activeShadow = null
            }
            reviewTurn != null -> {
                vm.cancelShadowPractice()
                reviewTurnId = null
            }
            showModeSheet -> showModeSheet = false
            drawerShown -> drawer.close()
            router.canPop -> {
                if (router.current == VocaRoute.BlindTest) vm.closeBlindTest()
                router.pop()
            }
            continuing -> vm.leaveSession()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Palette.bg)) {
        DrawerScaffold(
            state = drawer,
            drawer = {
                SessionDrawer(
                    sessions = sessions,
                    viewingId = state.sessionId,
                    open = drawerShown,
                    onNewSession = {
                        drawer.close()
                        modeSheetInitial = PracticeMode.Free
                        showModeSheet = true
                    },
                    onPick = { id ->
                        drawer.close()
                        sessions.firstOrNull { it.id == id }?.let(vm::resumeSession)
                    },
                    onSettings = {
                        drawer.close()
                        router.navigate(VocaRoute.Settings)
                    },
                    onDelete = vm::deleteSession,
                    onRename = vm::renameSession,
                    onDeleteMany = vm::deleteSessions,
                    overlay = overlayController,
                    streakDays = streakDays,
                    onOpenProfile = {
                        drawer.close()
                        router.navigate(VocaRoute.Profile)
                    },
                )
            },
        ) {
            Box(Modifier.fillMaxSize()) {
                ChatScreen(
                    state = state,
                    playback = chatPlayback,
                    actions = chatActions,
                    vocabToday = vocabToday,
                    elapsedMs = elapsedMs,
                    levels = levels,
                    levelFrame = levelFrame,
                    preview = voicePreview,
                    streakDays = streakDays,
                    todayMinutes = todayMinutes,
                    vocabDue = vocabDue,
                )

                val bannerText = remoteConfig.noticeBanner
                var carriedBanner by remember { mutableStateOf("") }
                SideEffect {
                    if (bannerText.isNotBlank()) carriedBanner = bannerText
                }
                val showBanner = router.current == VocaRoute.Chat &&
                    !showFirstRunOnboarding &&
                    bannerText.isNotBlank() &&
                    dismissedBanner != bannerText
                AnimatedVisibility(
                    visible = showBanner,
                    enter = fadeIn() + slideInVertically { -it / 2 },
                    exit = fadeOut() + slideOutVertically { -it / 2 },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 54.dp, start = Spacing.screen, end = Spacing.screen),
                ) {
                    NoticeBanner(
                        text = if (bannerText.isNotBlank()) bannerText else carriedBanner,
                        onDismiss = { dismissedBanner = bannerText },
                    )
                }
            }
        }

        // C6 新会话玩法面板
        AnimatedVisibility(
            visible = showModeSheet,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            NewSessionModeSheet(
                vocab = vocab,
                initialMode = modeSheetInitial,
                onDismiss = { showModeSheet = false },
                onStart = { mode, selectedChunks, scriptText ->
                    if (mode == PracticeMode.BlindRecall) {
                        if (vm.openBlindTest(selectedChunks.takeIf { it.isNotEmpty() })) {
                            showModeSheet = false
                            router.navigate(VocaRoute.BlindTest)
                        }
                    } else if (vm.startSessionWithMode(mode, selectedChunks, scriptText)) {
                        showModeSheet = false
                    }
                },
            )
        }

        // D1/D2 回合复盘抽屉
        AnimatedVisibility(
            visible = reviewTurn != null && activeShadow == null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            reviewTurn?.let { turn ->
                ReviewSheet(
                    turn = turn,
                    roundNumber = reviewRoundNumber,
                    onDismiss = {
                        vm.cancelShadowPractice()
                        reviewTurnId = null
                    },
                    onSaveToVocab = {
                        vm.cancelShadowPractice()
                        reviewTurnId?.let(vm::saveTurnVocab)
                        reviewTurnId = null
                    },
                    onContinue = {
                        vm.cancelShadowPractice()
                        reviewTurnId = null
                    },
                    onReplay = { reviewTurnId?.let(vm::playTurn) },
                    onSpeak = vm::speakText,
                    onOpenShadow = { targetText, baseline -> openShadow(targetText, baseline) },
                    shadowState = shadowState,
                    onStartShadow = { target ->
                        if (ensureMicPermission()) vm.startShadowPractice(target)
                    },
                    onStopShadow = vm::stopShadowPractice,
                    onCancelShadow = vm::cancelShadowPractice,
                )
            }
        }

        // D3/D4 全屏跟读与成绩庆贺
        AnimatedVisibility(
            visible = activeShadow != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            activeShadow?.let { session ->
                ShadowPracticeScreen(
                    targetText = session.targetText,
                    baseline = session.baseline,
                    shadowState = shadowState,
                    elapsedMs = elapsedMs,
                    levels = levels,
                    levelFrame = levelFrame,
                    onDismiss = {
                        vm.cancelShadowPractice()
                        activeShadow = null
                    },
                    onStart = { target ->
                        if (ensureMicPermission()) vm.startShadowPractice(target)
                    },
                    onStop = vm::stopShadowPractice,
                    onRetry = {
                        vm.cancelShadowPractice()
                        if (ensureMicPermission()) vm.startShadowPractice(session.targetText)
                    },
                    onSpeak = vm::speakText,
                )
            }
        }

        // E1 语块库
        AnimatedVisibility(
            visible = router.current == VocaRoute.Vocab,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            VocabScreen(
                cards = vocab,
                onDismiss = { router.pop() },
                onSpeak = vm::speakCard,
                onDelete = vm::deleteVocab,
                onRestore = vm::restoreVocab,
                onShowUndo = { msg, onUndo -> vm.showActionNotice(msg, "撤销", 5_000L, onUndo) },
                onStartBlindTest = {
                    if (vm.openBlindTest()) router.navigate(VocaRoute.BlindTest)
                },
                onOpenDetail = { card -> router.navigate(VocaRoute.VocabDetail(card.word)) },
            )
        }

        // E2 语块详情
        val detailRoute = router.current as? VocaRoute.VocabDetail
        AnimatedVisibility(
            visible = detailRoute != null,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
        ) {
            val card = detailRoute?.let { target ->
                vocab.firstOrNull { it.word.equals(target.word, ignoreCase = true) }
            }
            if (card != null) {
                VocabDetailScreen(
                    card = card,
                    onDismiss = { router.pop() },
                    onSpeak = vm::speakCard,
                    onPracticeChunk = { chosen ->
                        if (vm.startSessionWithMode(PracticeMode.ChunkDrill, listOf(chosen))) {
                            router.popToRoot()
                        }
                    },
                    onDelete = { vm.deleteVocab(it.word) },
                )
            }
        }

        // E3/E4 盲测与结算
        AnimatedVisibility(
            visible = router.current == VocaRoute.BlindTest,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            BlindTestScreen(
                state = blindTestState,
                recording = blindRecording,
                transcribing = blindTranscribing,
                elapsedMs = elapsedMs,
                levels = levels,
                levelFrame = levelFrame,
                onDismiss = {
                    vm.closeBlindTest()
                    router.pop()
                },
                onRevealScaffold = vm::revealBlindScaffold,
                onStartVoice = { if (ensureMicPermission()) vm.startBlindVoice() else false },
                onStopVoice = vm::stopBlindVoice,
                onSubmitText = vm::submitBlindAnswer,
                onSkip = vm::skipBlindItem,
                onRestart = vm::restartBlindTest,
            )
        }

        // F1 我
        AnimatedVisibility(
            visible = router.current == VocaRoute.Profile,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
        ) {
            ProfileScreen(
                checkIn = checkIn,
                sessions = sessions,
                vocab = vocab,
                settings = settings,
                memoryUpdatedAt = memoryUpdatedAt,
                onDismiss = { router.pop() },
                onOpenTopup = { router.navigate(VocaRoute.Topup) },
                onOpenSettings = { router.navigate(VocaRoute.Settings) },
                onOpenMemory = { router.navigate(VocaRoute.TextEditor(NightEditorKind.Memory)) },
                onOpenLogin = { router.navigate(VocaRoute.Onboarding) },
            )
        }

        // F2 充值
        AnimatedVisibility(
            visible = router.current == VocaRoute.Topup,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
        ) {
            TopupScreen(
                credits = settings.hosted.credits,
                trialAvailable = trialTopupAvailable,
                busy = hostedBusy,
                onDismiss = { router.pop() },
                onCheckout = vm::requestHostedTopup,
                onRedeem = vm::redeemHostedCode,
            )
        }

        // F3 支付成功
        val topupSuccessRoute = router.current as? VocaRoute.TopupSuccess
        AnimatedVisibility(
            visible = topupSuccessRoute != null,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            topupSuccessRoute?.let { info ->
                TopupSuccessScreen(
                    addedCredits = info.addedCredits,
                    totalCredits = info.totalCredits,
                    onDone = { router.popToRoot() },
                )
            }
        }

        // F4 设置
        AnimatedVisibility(
            visible = router.current == VocaRoute.Settings,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
        ) {
            SettingsScreen(
                settings = settings,
                providers = providers,
                textProviders = textProviders,
                checkIn = checkIn,
                memory = memory,
                defaultPrompt = vm.defaultPrompt,
                defaultMemory = vm.defaultMemory,
                onDismiss = { router.pop() },
                onUpdate = vm::updateSettings,
                onUpdateMemory = vm::updateMemory,
                onLoadModels = vm::loadModels,
                hostedBusy = hostedBusy,
                hostedActions = hostedActions,
                trialTopupAvailable = trialTopupAvailable,
                overlay = overlayController,
                otpCooldownSec = otpCooldownSec,
                isOnline = isOnline,
                memoryUpdatedAt = memoryUpdatedAt,
                onOpenProviderDetail = { group -> router.navigate(VocaRoute.ProviderDetail(group)) },
                onOpenEditor = { kind -> router.navigate(VocaRoute.TextEditor(kind)) },
                onOpenLogin = { router.navigate(VocaRoute.Onboarding) },
                onOpenTopup = { router.navigate(VocaRoute.Topup) },
                onOpenFeedback = {
                    overlayController.show(
                        VocaModal.Feedback { message, contact, includeLog ->
                            overlayController.updateBusy(true)
                            scope.launch {
                                when (val result = vm.submitFeedback(message, contact, includeLog)) {
                                    FeedbackResult.Sent -> {
                                        overlayController.dismiss()
                                        vm.showNotice("反馈已提交")
                                    }

                                    is FeedbackResult.Failed -> {
                                        overlayController.updateBusy(false)
                                        vm.showNotice(result.notice)
                                    }
                                }
                            }
                        },
                    )
                },
                onUploadDiagLog = {
                    if (!uploadingLog) {
                        uploadingLog = true
                        scope.launch {
                            try {
                                val ok = vm.uploadDiagLog()
                                vm.showNotice(if (ok) "诊断日志已上传" else "上传失败，请检查网络")
                            } finally {
                                uploadingLog = false
                            }
                        }
                    }
                },
                onCheckUpdate = {
                    if (!checkingUpdate) {
                        checkingUpdate = true
                        scope.launch {
                            try {
                                when (val result = vm.checkForUpdates()) {
                                    is UpdateCheckResult.Maintenance -> {
                                        overlayController.show(
                                            VocaModal.BlockingNotice(
                                                title = "服务维护中",
                                                body = result.config.maintenanceMessage,
                                            ),
                                        )
                                    }

                                    is UpdateCheckResult.ForceUpdate -> {
                                        overlayController.show(forceUpdateModal(context, result.config))
                                    }

                                    is UpdateCheckResult.OptionalUpdate -> {
                                        promptedOptionalVersion = result.config.latestVersionCode
                                        overlayController.show(
                                            optionalUpdateModal(context, overlayController, result.config),
                                        )
                                    }

                                    is UpdateCheckResult.UpToDate -> {
                                        vm.showNotice("当前已是最新版本")
                                    }

                                    is UpdateCheckResult.Failed -> {
                                        vm.showNotice(result.notice)
                                    }
                                }
                            } finally {
                                checkingUpdate = false
                            }
                        }
                    }
                },
                onNotice = vm::showNotice,
                probingGroup = probingGroup,
                onProbeProvider = vm::probeProvider,
            )
        }

        // F5 服务详情
        val providerRoute = router.current as? VocaRoute.ProviderDetail
        AnimatedVisibility(
            visible = providerRoute != null,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
        ) {
            providerRoute?.let { detail ->
                ProviderDetailScreen(
                    group = detail.group,
                    settings = settings,
                    textProviders = textProviders,
                    probing = probingGroup == detail.group,
                    onDismiss = { router.pop() },
                    onUpdate = vm::updateSettings,
                    onLoadModels = vm::loadModels,
                    onProbe = vm::probeProvider,
                    onNotice = vm::showNotice,
                )
            }
        }

        // F6 系统提示词 / 全局记忆全屏编辑
        val editorRoute = router.current as? VocaRoute.TextEditor
        AnimatedVisibility(
            visible = editorRoute != null,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
        ) {
            editorRoute?.let { editor ->
                val isMemory = editor.kind == NightEditorKind.Memory
                NightTextEditorScreen(
                    title = editor.kind.title,
                    updatedAtLabel = if (isMemory) formatMemoryTimestamp(memoryUpdatedAt) else "",
                    initialText = if (isMemory) memory else settings.prompt,
                    defaultText = if (isMemory) vm.defaultMemory else vm.defaultPrompt,
                    onDismiss = { router.pop() },
                    onSave = { text ->
                        if (isMemory) {
                            vm.updateMemory(text)
                        } else {
                            vm.updateSettings { it.copy(prompt = text) }
                        }
                        router.pop()
                    },
                )
            }
        }

        // A1–A4 首装引导或显式登录入口
        AnimatedVisibility(
            visible = showFirstRunOnboarding || router.current == VocaRoute.Onboarding,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            OnboardingFlow(
                hostedBusy = hostedBusy,
                otpCooldownSec = otpCooldownSec,
                isOnline = isOnline,
                signedIn = settings.hosted.signedIn,
                onSendOtp = vm::sendHostedOtp,
                onVerifyOtp = vm::verifyHostedOtp,
                onOpenDocument = { title, body ->
                    overlayController.show(VocaModal.Document(title = title, body = body))
                },
                onChooseByok = {
                    vm.completeOnboarding()
                    if (router.current == VocaRoute.Onboarding) router.pop()
                    router.navigate(VocaRoute.Settings)
                },
                onComplete = {
                    vm.completeOnboarding()
                    if (router.current == VocaRoute.Onboarding) router.pop()
                },
            )
        }

        VocaNoticeHost(
            item = notice,
            onDismiss = { id -> vm.dismissNotice(id) },
            onAction = { id -> vm.triggerNoticeAction(id) },
        )

        VocaOverlayHost(controller = overlayController)
    }
}

@Composable
private fun NoticeBanner(
    text: String,
    onDismiss: () -> Unit,
) {
    Surface(
        color = Palette.s2,
        shape = RoundedCornerShape(Radius.control),
        border = BorderStroke(1.dp, Palette.lime.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = Type.nightBody.copy(color = Palette.text1),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Pressable(
                modifier = Modifier
                    .size(28.dp)
                    .semantics { role = Role.Button },
                shape = CircleShape,
                pressing = Palette.s3,
                contentDescription = "关闭公告",
                onClick = onDismiss,
            ) {
                Icon(
                    imageVector = FluentIcons.Dismiss,
                    contentDescription = null,
                    tint = Palette.text2,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

private fun forceUpdateModal(
    context: Context,
    config: RemoteConfig,
): VocaModal.BlockingNotice {
    val versionName = config.latestVersionName.ifBlank { "最新版本" }
    val url = config.updateUrl.takeIf { it.isNotBlank() }
    return VocaModal.BlockingNotice(
        title = "需要更新",
        body = "当前版本已停用，请更新至 $versionName",
        actionLabel = if (url != null) "前往更新" else null,
        onAction = url?.let { target -> { openUrl(context, target) } },
    )
}

private fun optionalUpdateModal(
    context: Context,
    overlayController: OverlayController,
    config: RemoteConfig,
): VocaModal.Confirm {
    val version = config.latestVersionName.trim()
    val title = if (version.isNotEmpty()) "发现新版本 $version" else "发现新版本"
    return VocaModal.Confirm(
        title = title,
        body = "建议更新以获取最新修复与改进。",
        confirmLabel = "前往更新",
        cancelLabel = "暂不",
        onConfirm = {
            overlayController.dismiss()
            if (config.updateUrl.isNotBlank()) {
                openUrl(context, config.updateUrl)
            }
        },
    )
}

private fun micPermissionDeniedModal(
    context: Context,
    overlayController: OverlayController,
): VocaModal.Confirm = VocaModal.Confirm(
    title = LegalContent.MicPermissionTitle,
    body = LegalContent.MicPermissionDeniedBody,
    confirmLabel = "去设置",
    cancelLabel = "暂不",
    onConfirm = {
        overlayController.dismiss()
        openAppSettings(context)
    },
)

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        val next = current.baseContext
        if (next === current) return null
        current = next
    }
    return current as? Activity
}

private fun openAppSettings(context: Context) {
    runCatching {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
