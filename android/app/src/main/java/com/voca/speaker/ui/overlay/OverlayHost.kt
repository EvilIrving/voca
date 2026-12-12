package com.voca.speaker.ui.overlay

import com.voca.designsystem.*
import com.voca.designsystem.icon.FluentIcons

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val DefaultNoticeDurationMs = 2_400L
private const val DefaultActionNoticeDurationMs = 5_000L

private val NoticePillShape @Composable get() = VocaTheme.shapes.pill
private val ModalSheetShape @Composable get() = VocaTheme.shapes.sheet
private val SecondaryActionShape @Composable get() = VocaTheme.shapes.chip
private val FeedbackCheckboxShape @Composable get() = VocaTheme.shapes.xs
private val NoticeActionShadow @Composable get() = Shadow(
    radius = 8.dp,
    color = VocaTheme.colors.shadowFloat,
    offset = DpOffset(0.dp, 2.dp),
)
private val ModalShadow @Composable get() = Shadow(
    radius = 16.dp,
    color = VocaTheme.colors.shadowFloat,
    offset = DpOffset(0.dp, 4.dp),
)
private val NoticeMessageStyle @Composable get() = VocaTheme.type.body.copy(
    fontSize = 14.sp,
    lineHeight = 20.sp,
    fontWeight = FontWeight.Medium,
    color = VocaTheme.colors.text1,
)
private val NoticeActionStyle @Composable get() = VocaTheme.type.label.copy(
    fontSize = 13.sp,
    lineHeight = 16.sp,
    fontWeight = FontWeight.Bold,
    color = VocaTheme.colors.onYou,
)

@Immutable
data class NoticeItem(
    val id: Long,
    val message: String,
    val actionLabel: String? = null,
    val durationMs: Long = DefaultNoticeDurationMs,
    val onAction: (() -> Unit)? = null,
) {
    val hasAction: Boolean get() = actionLabel != null && onAction != null
}

/**
 * 全局轻提示与撤销条调度中心：同一时刻只呈现一条，带动作的提示优先抢占普通提示，
 * 普通提示不打断正在展示的撤销窗口而是暂存待播，消除全局提示与页内撤销条重叠。
 */
@Stable
class NoticeCenter {
    private val lock = Any()
    private var nextId = 0L
    private var active: NoticeItem? = null
    private var pendingPlain: NoticeItem? = null
    private val _current = MutableStateFlow<NoticeItem?>(null)

    val current: StateFlow<NoticeItem?> = _current.asStateFlow()

    fun show(message: String, durationMs: Long = DefaultNoticeDurationMs) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        synchronized(lock) {
            val item = NoticeItem(
                id = ++nextId,
                message = clean,
                durationMs = durationMs,
            )
            if (active?.hasAction == true) {
                pendingPlain = item
            } else {
                active = item
                _current.value = item
            }
        }
    }

    fun showAction(
        message: String,
        actionLabel: String,
        durationMs: Long = DefaultActionNoticeDurationMs,
        onAction: () -> Unit,
    ) {
        val cleanMessage = message.trim()
        if (cleanMessage.isEmpty()) return
        val cleanLabel = actionLabel.trim()
        if (cleanLabel.isEmpty()) {
            show(cleanMessage, durationMs)
            return
        }
        synchronized(lock) {
            val item = NoticeItem(
                id = ++nextId,
                message = cleanMessage,
                actionLabel = cleanLabel,
                durationMs = durationMs,
                onAction = onAction,
            )
            active = item
            _current.value = item
        }
    }

    fun dismiss(id: Long? = null) {
        synchronized(lock) {
            if (id == null) {
                active = null
                pendingPlain = null
                _current.value = null
                return
            }
            if (active?.id != id) return
            promotePendingLocked()
        }
    }

    fun triggerAction(id: Long) {
        val action: (() -> Unit)? = synchronized(lock) {
            val item = active
            if (item == null || item.id != id) {
                null
            } else {
                val callback = item.onAction
                promotePendingLocked()
                callback
            }
        }
        // 在锁外执行回调，避免回调内继续推送轻提示造成重入或状态顺序反转。
        action?.invoke()
    }

    private fun promotePendingLocked() {
        val next = pendingPlain
        pendingPlain = null
        active = next
        _current.value = next
    }
}

@Composable
fun VocaNoticeHost(
    item: NoticeItem?,
    onDismiss: (Long) -> Unit,
    onAction: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestOnDismiss = rememberUpdatedState(onDismiss)
    LaunchedEffect(item?.id) {
        val active = item ?: return@LaunchedEffect
        if (active.durationMs > 0L) {
            delay(active.durationMs)
            latestOnDismiss.value(active.id)
        }
    }

    // 退场那一帧 item 已经置空，保留上一条内容让淡出动画画完。
    var carried by remember { mutableStateOf<NoticeItem?>(null) }
    SideEffect {
        if (item != null) carried = item
    }
    val shown = item ?: carried

    Box(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.statusBars),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = item != null,
            enter = fadeIn(VocaMotion.toastProgressSpec) +
                slideInVertically(VocaMotion.toastOffsetSpec) { -it / 2 },
            exit = fadeOut(VocaMotion.toastProgressSpec) +
                slideOutVertically(VocaMotion.toastOffsetSpec) { -it / 2 },
            modifier = Modifier.padding(top = 52.dp, start = VocaTheme.space.edge, end = VocaTheme.space.edge),
        ) {
            shown?.let { notice ->
                if (notice.hasAction) {
                    ActionNoticeCapsule(
                        item = notice,
                        onDismiss = { onDismiss(notice.id) },
                        onAction = { onAction(notice.id) },
                    )
                } else {
                    PlainNoticeCapsule(
                        item = notice,
                        onDismiss = { onDismiss(notice.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PlainNoticeCapsule(
    item: NoticeItem,
    onDismiss: () -> Unit,
) {
    Pressable(
        shape = NoticePillShape,
        resting = VocaTheme.colors.surfaceElevated,
        pressing = VocaTheme.colors.surfaceRaised,
        border = BorderStroke(1.dp, VocaTheme.colors.strokeSoft),
        onClick = onDismiss,
    ) {
        Text(
            text = item.message,
            style = NoticeMessageStyle,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun ActionNoticeCapsule(
    item: NoticeItem,
    onDismiss: () -> Unit,
    onAction: () -> Unit,
) {
    Surface(
        color = VocaTheme.colors.surfaceElevated,
        shape = NoticePillShape,
        border = BorderStroke(1.dp, VocaTheme.colors.strokeSoft),
        modifier = Modifier
            .widthIn(min = 240.dp, max = 328.dp)
            .dropShadow(NoticePillShape, NoticeActionShadow),
    ) {
        Row(
            modifier = Modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.message,
                style = NoticeMessageStyle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(10.dp))
            Pressable(
                modifier = Modifier.semantics { role = Role.Button },
                shape = NoticePillShape,
                resting = VocaTheme.colors.you,
                pressing = VocaTheme.colors.you.copy(alpha = 0.85f),
                onClick = onAction,
            ) {
                Text(
                    text = item.actionLabel.orEmpty(),
                    style = NoticeActionStyle,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Immutable
sealed interface VocaModal {
    /**
     * 二次确认弹窗：确认回调由调用方决定立即关闭或通过 [OverlayController.updateBusy] 进入异步等待态。
     */
    data class Confirm(
        val title: String,
        val body: String = "",
        val confirmLabel: String,
        val cancelLabel: String = "取消",
        val destructive: Boolean = false,
        val busy: Boolean = false,
        val onConfirm: () -> Unit,
    ) : VocaModal

    data class TextEditor(
        val title: String,
        val initialText: String,
        val placeholder: String = "",
        val singleLine: Boolean = false,
        val maxLength: Int = Int.MAX_VALUE,
        val confirmLabel: String = "保存",
        val cancelLabel: String = "取消",
        val secondaryLabel: String? = null,
        val onSecondary: (() -> String)? = null,
        val onConfirm: (String) -> Unit,
    ) : VocaModal

    data class BlockingNotice(
        val title: String,
        val body: String,
        val actionLabel: String? = null,
        val onAction: (() -> Unit)? = null,
    ) : VocaModal

    data class Document(
        val title: String,
        val body: String,
        val confirmLabel: String = "知道了",
    ) : VocaModal

    /**
     * 意见反馈弹窗：提交回调负责通过 [OverlayController.updateBusy] 切换上传态并在完成后关闭。
     */
    data class Feedback(
        val busy: Boolean = false,
        val onSubmit: (message: String, contact: String, includeLog: Boolean) -> Unit,
    ) : VocaModal
}

/**
 * 互斥模态弹窗控制器：全应用同一时刻只挂载一个模态窗口，强阻断公告不可被普通弹窗抢占。
 */
@Stable
class OverlayController {
    private val lock = Any()
    private val _activeModal = MutableStateFlow<VocaModal?>(null)

    val activeModal: StateFlow<VocaModal?> = _activeModal.asStateFlow()

    fun show(modal: VocaModal) {
        synchronized(lock) {
            if (_activeModal.value is VocaModal.BlockingNotice && modal !is VocaModal.BlockingNotice) {
                return
            }
            _activeModal.value = modal
        }
    }

    fun dismiss() {
        synchronized(lock) {
            _activeModal.value = null
        }
    }

    /** 界面层收起入口：强阻断公告与忙碌态弹窗拒绝外部点击或返回键关闭。 */
    fun requestDismiss(): Boolean = synchronized(lock) {
        val current = _activeModal.value
        if (current == null || !isUserDismissible(current)) {
            false
        } else {
            _activeModal.value = null
            true
        }
    }

    fun updateBusy(busy: Boolean) {
        synchronized(lock) {
            when (val current = _activeModal.value) {
                is VocaModal.Confirm -> if (current.busy != busy) {
                    _activeModal.value = current.copy(busy = busy)
                }

                is VocaModal.Feedback -> if (current.busy != busy) {
                    _activeModal.value = current.copy(busy = busy)
                }

                else -> Unit
            }
        }
    }

    companion object {
        internal fun isUserDismissible(modal: VocaModal): Boolean = when (modal) {
            is VocaModal.BlockingNotice -> false
            is VocaModal.Confirm -> !modal.busy
            is VocaModal.TextEditor -> true
            is VocaModal.Document -> true
            is VocaModal.Feedback -> !modal.busy
        }
    }
}

@Composable
fun VocaOverlayHost(controller: OverlayController) {
    val modal by controller.activeModal.collectAsStateWithLifecycle()
    val reducedMotion = rememberPrefersReducedMotion()
    var carried by remember { mutableStateOf<VocaModal?>(modal) }
    SideEffect {
        if (modal != null) carried = modal
    }
    val visible = modal != null
    val progress = remember { Animatable(if (visible && reducedMotion) 1f else 0f) }

    LaunchedEffect(visible, reducedMotion) {
        val target = if (visible) 1f else 0f
        if (reducedMotion) {
            progress.snapTo(target)
        } else if (progress.value != target || progress.isRunning) {
            progress.animateTo(targetValue = target, animationSpec = VocaMotion.dialogProgressSpec)
        }
        if (!visible && progress.value <= 0.001f) {
            carried = null
        }
    }

    val current = modal ?: carried
    val mounted = visible || progress.value > 0.001f || progress.isRunning
    if (!mounted || current == null) return

    val dismissible = visible && OverlayController.isUserDismissible(current)
    val maxCardWidth = when (current) {
        is VocaModal.TextEditor -> if (current.singleLine) 300.dp else 320.dp
        is VocaModal.Document, is VocaModal.Feedback -> 320.dp
        is VocaModal.Confirm, is VocaModal.BlockingNotice -> 300.dp
    }

    Dialog(
        onDismissRequest = { controller.requestDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = dismissible,
            dismissOnClickOutside = dismissible,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        // 弹窗是独立窗口，显式让出键盘与阴影扩展区，卡片按临界阻尼弹簧微升显影。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = VocaTheme.space.edge, vertical = FloatingShadowInset),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                color = VocaTheme.colors.surface,
                shape = ModalSheetShape,
                border = BorderStroke(1.dp, VocaTheme.colors.strokeSoft),
                modifier = Modifier
                    .widthIn(max = maxCardWidth)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val p = progress.value.coerceIn(0f, 1f)
                        val s = VocaMotion.DialogStartScale + (1f - VocaMotion.DialogStartScale) * p
                        scaleX = s
                        scaleY = s
                        alpha = p
                        translationY = (1f - p) * VocaMotion.DialogStartLift.toPx()
                        transformOrigin = TransformOrigin.Center
                    }
                    .dropShadow(ModalSheetShape, ModalShadow),
            ) {
                when (current) {
                    is VocaModal.Confirm -> ConfirmModalContent(
                        modal = current,
                        onDismiss = { controller.requestDismiss() },
                    )

                    is VocaModal.TextEditor -> TextEditorModalContent(
                        modal = current,
                        onCancel = { controller.requestDismiss() },
                        onSubmit = { edited ->
                            controller.dismiss()
                            current.onConfirm(edited)
                        },
                    )

                    is VocaModal.BlockingNotice -> BlockingNoticeModalContent(modal = current)

                    is VocaModal.Document -> DocumentModalContent(
                        modal = current,
                        onDismiss = { controller.requestDismiss() },
                    )

                    is VocaModal.Feedback -> FeedbackModalContent(
                        modal = current,
                        onCancel = { controller.requestDismiss() },
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmModalContent(
    modal: VocaModal.Confirm,
    onDismiss: () -> Unit,
) {
    Column(Modifier.padding(VocaTheme.space.edge)) {
        Text(modal.title, style = VocaTheme.type.subheading)
        if (modal.body.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(modal.body, style = VocaTheme.type.ui)
        }
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VocaButton(
                label = modal.cancelLabel,
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
                kind = VocaButtonKind.Secondary,
                size = VocaButtonSize.M,
                enabled = !modal.busy,
            )
            VocaButton(
                label = modal.confirmLabel,
                onClick = modal.onConfirm,
                modifier = Modifier.weight(1f),
                kind = if (modal.destructive) VocaButtonKind.Danger else VocaButtonKind.Primary,
                size = VocaButtonSize.M,
                enabled = !modal.busy,
                busy = modal.busy,
            )
        }
    }
}

@Composable
private fun TextEditorModalContent(
    modal: VocaModal.TextEditor,
    onCancel: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var text by remember(modal) { mutableStateOf(clampText(modal.initialText, modal.maxLength)) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    // 弹窗窗口不会自动继承主窗口焦点，入场主动聚焦并唤起输入法。
    LaunchedEffect(modal) {
        focus.requestFocus()
        keyboard?.show()
    }

    Column(
        modifier = Modifier
            .heightIn(max = 560.dp)
            .verticalScroll(rememberScrollState())
            .padding(VocaTheme.space.edge),
    ) {
        Text(modal.title, style = VocaTheme.type.subheading)
        Spacer(Modifier.height(14.dp))
        VocaField(
            value = text,
            onValueChange = { text = clampText(it, modal.maxLength) },
            placeholder = modal.placeholder,
            singleLine = modal.singleLine,
            minLines = if (modal.singleLine) 1 else 6,
            maxLines = if (modal.singleLine) 1 else 14,
            textStyleOverride = if (modal.singleLine) VocaTheme.type.ui.copy(color = VocaTheme.colors.text1) else VocaTheme.type.promptProse,
            keyboardOptions = if (modal.singleLine) KeyboardOptions(imeAction = ImeAction.Done) else KeyboardOptions.Default,
            keyboardActions = if (modal.singleLine) KeyboardActions(onDone = { onSubmit(text) }) else KeyboardActions.Default,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus)
                .then(if (modal.singleLine) Modifier else Modifier.heightIn(min = 160.dp, max = 260.dp))
                // 返回键收起输入法时不清空焦点，轻点输入框时再次请求唤起输入法。
                .pointerInput(modal) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val up = waitForUpOrCancellation(pass = PointerEventPass.Initial)
                        if (up != null && (up.position - down.position).getDistance() <= viewConfiguration.touchSlop) {
                            keyboard?.show()
                        }
                    }
                },
        )
        if (modal.secondaryLabel != null && modal.onSecondary != null) {
            Spacer(Modifier.height(10.dp))
            Pressable(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { role = Role.Button },
                shape = SecondaryActionShape,
                onClick = { text = clampText(modal.onSecondary.invoke(), modal.maxLength) },
            ) {
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(text = modal.secondaryLabel, style = VocaTheme.type.uiStrong.copy(color = VocaTheme.colors.you))
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VocaButton(
                label = modal.cancelLabel,
                onClick = onCancel,
                modifier = Modifier.weight(1f),
                kind = VocaButtonKind.Secondary,
                size = VocaButtonSize.M,
            )
            VocaButton(
                label = modal.confirmLabel,
                onClick = { onSubmit(text) },
                modifier = Modifier.weight(1f),
                kind = VocaButtonKind.Primary,
                size = VocaButtonSize.M,
            )
        }
    }
}

@Composable
private fun BlockingNoticeModalContent(modal: VocaModal.BlockingNotice) {
    Column(Modifier.padding(VocaTheme.space.edge)) {
        Text(modal.title, style = VocaTheme.type.subheading)
        if (modal.body.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(modal.body, style = VocaTheme.type.ui)
        }
        if (modal.actionLabel != null && modal.onAction != null) {
            Spacer(Modifier.height(18.dp))
            VocaButton(
                label = modal.actionLabel,
                onClick = modal.onAction,
                modifier = Modifier.fillMaxWidth(),
                kind = VocaButtonKind.Primary,
                size = VocaButtonSize.M,
            )
        }
    }
}

@Composable
private fun DocumentModalContent(
    modal: VocaModal.Document,
    onDismiss: () -> Unit,
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(modal) {
        scrollState.scrollTo(0)
    }
    Column(Modifier.padding(VocaTheme.space.edge)) {
        Text(modal.title, style = VocaTheme.type.subheading)
        if (modal.body.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 380.dp)
                    .verticalScroll(scrollState),
            ) {
                Text(
                    text = modal.body,
                    style = VocaTheme.type.promptProse,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        VocaButton(
            label = modal.confirmLabel,
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            kind = VocaButtonKind.Primary,
            size = VocaButtonSize.M,
        )
    }
}

@Composable
private fun FeedbackModalContent(
    modal: VocaModal.Feedback,
    onCancel: () -> Unit,
) {
    // 键挂在提交回调实例上：updateBusy 复制弹窗只改 busy，不清空正在填写的内容。
    var message by remember(modal.onSubmit) { mutableStateOf("") }
    var contact by remember(modal.onSubmit) { mutableStateOf("") }
    var includeLog by remember(modal.onSubmit) { mutableStateOf(true) }
    val canSubmit = message.isNotBlank() && !modal.busy
    val submit = {
        if (canSubmit) {
            modal.onSubmit(message.trim(), contact.trim(), includeLog)
        }
    }

    Column(
        modifier = Modifier
            .heightIn(max = 560.dp)
            .verticalScroll(rememberScrollState())
            .padding(VocaTheme.space.edge),
    ) {
        Text("意见反馈", style = VocaTheme.type.subheading)
        Spacer(Modifier.height(14.dp))
        VocaField(
            value = message,
            onValueChange = { message = it },
            placeholder = "描述遇到的问题或建议",
            singleLine = false,
            minLines = 4,
            maxLines = 8,
            enabled = !modal.busy,
            textStyleOverride = VocaTheme.type.ui.copy(color = VocaTheme.colors.text1),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        VocaField(
            value = contact,
            onValueChange = { contact = it },
            placeholder = "邮箱或联系方式（选填）",
            singleLine = true,
            enabled = !modal.busy,
            textStyleOverride = VocaTheme.type.ui.copy(color = VocaTheme.colors.text1),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Pressable(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    role = Role.Checkbox
                    toggleableState = if (includeLog) ToggleableState.On else ToggleableState.Off
                },
            shape = SecondaryActionShape,
            enabled = !modal.busy,
            contentAlignment = Alignment.CenterStart,
            onClick = { includeLog = !includeLog },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FeedbackCheckBox(checked = includeLog)
                Spacer(Modifier.width(10.dp))
                Text(text = "附带诊断日志", style = VocaTheme.type.ui.copy(color = VocaTheme.colors.text1))
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VocaButton(
                label = "取消",
                onClick = onCancel,
                modifier = Modifier.weight(1f),
                kind = VocaButtonKind.Secondary,
                size = VocaButtonSize.M,
                enabled = !modal.busy,
            )
            VocaButton(
                label = if (modal.busy) "提交中…" else "提交",
                onClick = submit,
                modifier = Modifier.weight(1f),
                kind = VocaButtonKind.Primary,
                size = VocaButtonSize.M,
                enabled = canSubmit,
                busy = modal.busy,
            )
        }
    }
}

@Composable
private fun FeedbackCheckBox(checked: Boolean) {
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(FeedbackCheckboxShape)
            .then(
                if (checked) {
                    Modifier.background(VocaTheme.colors.you)
                } else {
                    Modifier.border(1.dp, VocaTheme.colors.surfaceElevated, FeedbackCheckboxShape)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Icon(
                imageVector = FluentIcons.CheckMark,
                contentDescription = null,
                tint = VocaTheme.colors.surface,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

private fun clampText(text: String, maxLength: Int): String {
    if (maxLength <= 0) return ""
    return if (text.length > maxLength) text.substring(0, maxLength) else text
}
