package com.voca.speaker.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.BuildConfig
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.CheckInWeeks
import com.voca.speaker.domain.LegalContent
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.domain.ProviderLine
import com.voca.speaker.ui.component.NightAmbientCanvas
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightCard
import com.voca.speaker.ui.component.NightDivider
import com.voca.speaker.ui.component.NightTopBar
import com.voca.speaker.ui.component.NightTopBarKind
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.navigation.NightEditorKind
import com.voca.speaker.ui.overlay.OverlayController
import com.voca.speaker.ui.overlay.VocaModal
import com.voca.speaker.ui.profile.formatMemoryTimestamp
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Type

internal const val SettingsDisabledAlpha = 0.4f
private const val HostedLockedNotice = "已启用托管服务，请先切回自带密钥"

/**
 * 夜光设置页（F4）：顶部账号与模式卡、四组服务概览、陪练提示词与全局记忆、关于与账号退出/注销。
 * 未接入外层导航回调时，支持就地打开服务详情与全屏文本编辑器。
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    providers: List<ProviderLine>,
    textProviders: List<TextProvider>,
    checkIn: CheckInWeeks = CheckInWeeks(emptyList(), 0, 0L),
    memory: String = "",
    defaultPrompt: String = "",
    defaultMemory: String = "",
    onDismiss: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit = {},
    onUpdateMemory: (String) -> Unit = {},
    onLoadModels: (String) -> Unit = {},
    hostedBusy: Boolean = false,
    hostedActions: HostedActions = HostedActions(),
    trialTopupAvailable: Boolean = true,
    overlay: OverlayController? = null,
    otpCooldownSec: Int = 0,
    isOnline: Boolean = true,
    memoryUpdatedAt: Long = 0L,
    onOpenProviderDetail: ((ProviderGroup) -> Unit)? = null,
    onOpenEditor: ((NightEditorKind) -> Unit)? = null,
    onOpenLogin: (() -> Unit)? = null,
    onOpenTopup: (() -> Unit)? = null,
    onOpenFeedback: (() -> Unit)? = null,
    onUploadDiagLog: (() -> Unit)? = null,
    onCheckUpdate: (() -> Unit)? = null,
    onNotice: ((String) -> Unit)? = null,
    probingGroup: ProviderGroup? = null,
    onProbeProvider: ((ProviderGroup) -> Unit)? = null,
) {
    // checkIn 与 trialTopupAvailable 留在签名里兼容既有调用方，F4 页自身已迁往「我」与「充值」。
    @Suppress("UNUSED_VARIABLE")
    val unusedCompat = checkIn to trialTopupAvailable

    val hostedActive = settings.hosted.ready
    val memoryTimestamp = remember(memoryUpdatedAt) { formatMemoryTimestamp(memoryUpdatedAt) }
    var localProviderGroup by remember { mutableStateOf<ProviderGroup?>(null) }
    var localEditorKind by remember { mutableStateOf<NightEditorKind?>(null) }

    val activeLocalGroup = if (onOpenProviderDetail == null) localProviderGroup else null
    val activeLocalEditor = if (onOpenEditor == null) localEditorKind else null

    BackHandler(enabled = activeLocalGroup != null || activeLocalEditor != null) {
        localProviderGroup = null
        localEditorKind = null
    }

    if (activeLocalGroup != null) {
        ProviderDetailScreen(
            group = activeLocalGroup,
            settings = settings,
            textProviders = textProviders,
            probing = probingGroup == activeLocalGroup,
            onDismiss = { localProviderGroup = null },
            onUpdate = onUpdate,
            onLoadModels = onLoadModels,
            onProbe = { group -> onProbeProvider?.invoke(group) },
            onNotice = { msg -> onNotice?.invoke(msg) },
        )
        return
    }

    if (activeLocalEditor != null) {
        val isMemory = activeLocalEditor == NightEditorKind.Memory
        NightTextEditorScreen(
            title = activeLocalEditor.title,
            updatedAtLabel = if (isMemory) memoryTimestamp else "",
            initialText = if (isMemory) memory else settings.prompt,
            defaultText = if (isMemory) defaultMemory else defaultPrompt,
            onDismiss = { localEditorKind = null },
            onSave = { text ->
                if (isMemory) onUpdateMemory(text) else onUpdate { it.copy(prompt = text) }
                localEditorKind = null
            },
        )
        return
    }

    NightAmbientCanvas {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Back,
                title = "设置",
                onLeadingClick = onDismiss,
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Spacer(Modifier.height(2.dp))
                HostedCard(
                    hosted = settings.hosted,
                    busy = hostedBusy,
                    otpCooldownSec = otpCooldownSec,
                    isOnline = isOnline,
                    actions = hostedActions,
                    overlay = overlay,
                    onOpenLogin = onOpenLogin,
                    onOpenTopup = onOpenTopup,
                    onNotice = onNotice,
                )

                Spacer(Modifier.height(4.dp))
                SettingsSectionHeader(title = "服务", dimmed = hostedActive)
                ProviderSummaryCard(
                    providers = providers,
                    hostedActive = hostedActive,
                    onHostedLocked = { onNotice?.invoke(HostedLockedNotice) },
                    onOpenGroup = { group ->
                        if (onOpenProviderDetail != null) {
                            onOpenProviderDetail(group)
                        } else {
                            localProviderGroup = group
                        }
                    },
                )

                Spacer(Modifier.height(4.dp))
                SettingsSectionHeader(title = "陪练")
                NightCard(modifier = Modifier.fillMaxWidth(), padding = 0.dp) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        NightSettingRow(
                            icon = FluentIcons.Chats,
                            label = "系统提示词",
                            onClick = {
                                if (onOpenEditor != null) {
                                    onOpenEditor(NightEditorKind.Prompt)
                                } else {
                                    localEditorKind = NightEditorKind.Prompt
                                }
                            },
                        )
                        NightSettingRow(
                            icon = FluentIcons.Brain,
                            label = "全局记忆",
                            value = memoryTimestamp,
                            onClick = {
                                if (onOpenEditor != null) {
                                    onOpenEditor(NightEditorKind.Memory)
                                } else {
                                    localEditorKind = NightEditorKind.Memory
                                }
                            },
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                SettingsSectionHeader(title = "关于")
                NightCard(modifier = Modifier.fillMaxWidth(), padding = 0.dp) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        if (onOpenFeedback != null) {
                            NightSettingRow(
                                icon = FluentIcons.Edit,
                                label = "意见反馈",
                                onClick = onOpenFeedback,
                            )
                        }
                        if (onUploadDiagLog != null) {
                            NightSettingRow(
                                icon = FluentIcons.Cloud,
                                label = "上传诊断日志",
                                onClick = onUploadDiagLog,
                            )
                        }
                        NightSettingRow(
                            icon = FluentIcons.Sync,
                            label = if (onCheckUpdate != null) "检查更新" else "版本",
                            value = "v${BuildConfig.VERSION_NAME}",
                            onClick = onCheckUpdate,
                        )
                        NightSettingRow(
                            icon = FluentIcons.Book,
                            label = LegalContent.UserAgreementTitle,
                            onClick = {
                                overlay?.show(
                                    VocaModal.Document(
                                        title = LegalContent.UserAgreementTitle,
                                        body = LegalContent.UserAgreementBody,
                                    ),
                                )
                            },
                        )
                        NightSettingRow(
                            icon = FluentIcons.Shield,
                            label = LegalContent.PrivacyPolicyTitle,
                            onClick = {
                                overlay?.show(
                                    VocaModal.Document(
                                        title = LegalContent.PrivacyPolicyTitle,
                                        body = LegalContent.PrivacyPolicyBody,
                                    ),
                                )
                            },
                        )
                        if (settings.hosted.signedIn) {
                            NightDivider(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
                            NightSettingRow(
                                icon = FluentIcons.Signout,
                                label = "退出账号",
                                enabled = !hostedBusy,
                                onClick = hostedActions.onLogout,
                            )
                            NightSettingRow(
                                icon = FluentIcons.Delete,
                                label = "删除账号",
                                danger = true,
                                enabled = !hostedBusy,
                                onClick = {
                                    val hosted = settings.hosted
                                    val body = buildString {
                                        if (hosted.email.isNotBlank()) {
                                            append(hosted.email)
                                            append('\n')
                                        }
                                        append("删除后剩余 ${hosted.credits} Credits 清零且不可恢复，本机对话与生词保留。")
                                    }
                                    if (overlay != null) {
                                        overlay.show(
                                            VocaModal.Confirm(
                                                title = "删除账号",
                                                body = body,
                                                confirmLabel = "删除",
                                                destructive = true,
                                                busy = hostedBusy,
                                                onConfirm = {
                                                    overlay.dismiss()
                                                    hostedActions.onDeleteAccount()
                                                },
                                            ),
                                        )
                                    } else {
                                        hostedActions.onDeleteAccount()
                                    }
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(
    title: String,
    dimmed: Boolean = false,
) {
    Text(
        text = title,
        style = Type.sectionLabel,
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .then(if (dimmed) Modifier.alpha(SettingsDisabledAlpha) else Modifier),
    )
}

@Composable
private fun NightSettingRow(
    icon: ImageVector,
    label: String,
    value: String? = null,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val tileFill = if (danger) Palette.dangerTint else Palette.s3
    val tileTint = if (danger) Palette.danger else Palette.text2
    val labelColor = if (danger) Palette.danger else Palette.text1
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(tileFill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tileTint,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            text = label,
            style = Type.uiStrong.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = labelColor,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (!value.isNullOrBlank()) {
            Text(
                text = value,
                style = Type.nightLabel.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Palette.text3,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onClick != null && !danger) {
            Icon(
                imageVector = FluentIcons.ChevR,
                contentDescription = null,
                tint = Palette.text4,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * 全屏文本编辑器（F6）：用于编辑「全局记忆」与「系统提示词」，支持恢复默认与保存。
 */
@Composable
fun NightTextEditorScreen(
    title: String,
    updatedAtLabel: String,
    initialText: String,
    defaultText: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by rememberSaveable(title, initialText) { mutableStateOf(initialText) }
    val editorShape = RoundedCornerShape(24.dp)

    NightAmbientCanvas {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Back,
                title = title,
                onLeadingClick = onDismiss,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            ) {
                if (updatedAtLabel.isNotBlank()) {
                    Text(
                        text = updatedAtLabel,
                        style = Type.nightLabel.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Palette.text3,
                        ),
                        modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
                    )
                } else {
                    Spacer(Modifier.height(6.dp))
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(editorShape)
                        .background(Palette.s1)
                        .border(1.dp, Palette.lime.copy(alpha = 0.50f), editorShape)
                        .padding(18.dp),
                ) {
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = Type.nightChatCn.copy(
                            fontSize = 15.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.Normal,
                            color = Palette.text2,
                        ),
                        cursorBrush = SolidColor(Palette.lime),
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                NightButton(
                    label = "恢复默认",
                    onClick = { text = defaultText },
                    kind = NightButtonKind.Secondary,
                    size = NightButtonSize.M,
                    modifier = Modifier.weight(1f),
                )
                NightButton(
                    label = "保存",
                    onClick = { onSave(text) },
                    kind = NightButtonKind.Primary,
                    size = NightButtonSize.M,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
