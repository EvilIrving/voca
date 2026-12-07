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
import com.voca.speaker.domain.Turn
import com.voca.speaker.ui.chat.ChatActions
import com.voca.speaker.ui.chat.ChatPlayback
import com.voca.speaker.ui.chat.ChatScreen
import com.voca.speaker.ui.chat.ChatViewModel
import com.voca.speaker.ui.component.Pressable
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.navigation.VocaRoute
import com.voca.speaker.ui.navigation.rememberVocaRouter
import com.voca.speaker.ui.overlay.OverlayController
import com.voca.speaker.ui.overlay.VocaModal
import com.voca.speaker.ui.overlay.VocaNoticeHost
import com.voca.speaker.ui.overlay.VocaOverlayHost
import com.voca.speaker.ui.review.ReviewSheet
import com.voca.speaker.ui.session.DrawerScaffold
import com.voca.speaker.ui.session.SessionDrawer
import com.voca.speaker.ui.session.rememberDrawerState
import com.voca.speaker.ui.settings.HostedActions
import com.voca.speaker.ui.settings.SettingsScreen
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type
import com.voca.speaker.ui.vocab.VocabScreen
import kotlinx.coroutines.launch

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

    val vocab by vm.vocab.collectAsStateWithLifecycle()
    val todayStartMs = startOfLocalDay(System.currentTimeMillis())
    // 与 VocabCard.bucket 同口径：今天露过面的词条才计入今日角标，避免每次重组跑全量分档与排序。
    val vocabToday = remember(vocab, todayStartMs) {
        vocab.count { it.lastSeenAt >= todayStartMs }
    }
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val checkIn by vm.checkIn.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val hostedBusy by vm.hostedBusy.collectAsStateWithLifecycle()
    val otpCooldownSec by vm.otpCooldownSec.collectAsStateWithLifecycle()
    val pendingTopupUrl by vm.pendingTopupUrl.collectAsStateWithLifecycle()
    val trialTopupAvailable by vm.trialTopupAvailable.collectAsStateWithLifecycle()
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

    val router = rememberVocaRouter()
    val overlayController = remember { OverlayController() }
    val activeModal by overlayController.activeModal.collectAsStateWithLifecycle()
    var reviewTurn by remember { mutableStateOf<Turn?>(null) }
    var dismissedBanner by rememberSaveable { mutableStateOf<String?>(null) }
    var promptedOptionalVersion by rememberSaveable { mutableStateOf(0) }
    var askedMicOnce by rememberSaveable { mutableStateOf(false) }
    var uploadingLog by remember { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }
    val drawer = rememberDrawerState()
    val drawerShown by remember(drawer) { derivedStateOf { drawer.current > 0.001f } }
    // 屏幕上是不是接着某条历史会话聊：那一条的名字与标识都由视图模型一处报上来。
    val continuing = state.sessionId != null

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

    LaunchedEffect(initialDeepLink) {
        val link = initialDeepLink ?: return@LaunchedEffect
        if (router.handleDeepLink(link)) {
            reviewTurn = null
            drawer.close()
            if (router.current == VocaRoute.Settings) {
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
                // 服务端解除维护或强更后先撤掉强阻断窗，避免拦截后续普通可选更新提示。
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
            // 抽屉要占住整条左栏，飘着的轻提示先收掉，免得压住新会话那一行。
            vm.dismissNotice()
            vm.loadSessions()
        }
    }

    LaunchedEffect(router.current) {
        // 设置页里的打卡热力图读收段记录，和抽屉用的是同一份加载；已登录托管账号顺带同步一次额度。
        if (router.current == VocaRoute.Settings) {
            vm.loadSessions()
            if (settings.hosted.signedIn) vm.refreshHostedAccount()
        }
    }

    // 授权弹窗会吃掉当前这次按压，手指抬起事件不会回来。授权后只提示，等下一次真实按压再收音。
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

    val chatPlayback = remember(vm, playbackSessionId, playingTurnId) {
        ChatPlayback(
            streamingText = vm.streamingText,
            state = vm::playbackState,
            sessionId = playbackSessionId,
            playingTurnId = playingTurnId,
        )
    }

    val chatActions = remember(vm, drawer, router, ensureMicPermission) {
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
            onReviewClick = { reviewTurn = it },
            onRetryReply = vm::retryReply,
            onRetryAnalysis = vm::retryAnalysis,
            onSaveTurn = vm::setSaved,
            onDeleteTurn = vm::deleteTurn,
            onTranslateTurn = vm::toggleTranslate,
            onCopyTurn = vm::copyTurn,
            onVocabClick = { router.navigate(VocaRoute.Vocab) },
            onNewSession = vm::startNewSession,
            onExitSession = vm::leaveSession,
            // 切会话有两条路：底栏以上向右横滑拉出抽屉；或者看不见的那一块——点会话名。
            onSessionNameTap = { drawer.open() },
        )
    }

    BackHandler(
        enabled = activeModal != null || reviewTurn != null || drawerShown || router.canPop || continuing,
    ) {
        when {
            activeModal != null -> overlayController.requestDismiss()
            reviewTurn != null -> reviewTurn = null
            drawerShown -> drawer.close()
            router.canPop -> router.pop()
            continuing -> vm.leaveSession()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Palette.paper)) {
        DrawerScaffold(
            state = drawer,
            drawer = {
                SessionDrawer(
                    sessions = sessions,
                    viewingId = state.sessionId,
                    open = drawerShown,
                    onNewSession = {
                        drawer.close()
                        vm.startNewSession()
                    },
                    onPick = { id ->
                        drawer.close()
                        // 抽屉里点一条旧会话就接着它聊：顶栏换成那一条的名字与返回箭头，输入条照旧能用。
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
                )

                val bannerText = remoteConfig.noticeBanner
                var carriedBanner by remember { mutableStateOf("") }
                SideEffect {
                    if (bannerText.isNotBlank()) carriedBanner = bannerText
                }
                val showBanner = router.current == VocaRoute.Chat &&
                    bannerText.isNotBlank() &&
                    dismissedBanner != bannerText
                AnimatedVisibility(
                    visible = showBanner,
                    enter = fadeIn() + slideInVertically { -it / 2 },
                    exit = fadeOut() + slideOutVertically { -it / 2 },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 48.dp, start = Spacing.screen, end = Spacing.screen),
                ) {
                    NoticeBanner(
                        text = if (bannerText.isNotBlank()) bannerText else carriedBanner,
                        onDismiss = { dismissedBanner = bannerText },
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = reviewTurn != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            reviewTurn?.let { turn ->
                ReviewSheet(
                    turn = turn,
                    onDismiss = {
                        vm.cancelShadowPractice()
                        reviewTurn = null
                    },
                    onSaveToVocab = {
                        vm.cancelShadowPractice()
                        reviewTurn?.let { vm.saveTurnVocab(it.id) }
                        reviewTurn = null
                    },
                    onContinue = {
                        vm.cancelShadowPractice()
                        reviewTurn = null
                    },
                    onReplay = { reviewTurn?.let { vm.playTurn(it.id) } },
                    onSpeak = vm::speakText,
                    shadowState = shadowState,
                    onStartShadow = { target ->
                        if (ensureMicPermission()) vm.startShadowPractice(target)
                    },
                    onStopShadow = vm::stopShadowPractice,
                    onCancelShadow = vm::cancelShadowPractice,
                )
            }
        }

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
                    if (vm.startVocabBlindTest()) router.pop()
                },
            )
        }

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
        color = Palette.clayTint,
        shape = RoundedCornerShape(Radius.control),
        border = BorderStroke(1.dp, Palette.hairSoft),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = Type.captionInk2,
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
                pressing = Palette.clayTintPressed,
                contentDescription = "关闭公告",
                onClick = onDismiss,
            ) {
                Icon(
                    imageVector = FluentIcons.Dismiss,
                    contentDescription = null,
                    tint = Palette.clayDeep,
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
