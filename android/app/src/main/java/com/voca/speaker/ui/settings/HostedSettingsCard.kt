package com.voca.speaker.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voca.speaker.R
import com.voca.speaker.data.hosted.TopupPack
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.LegalContent
import com.voca.speaker.ui.component.Pressable
import com.voca.speaker.ui.component.VocaButton
import com.voca.speaker.ui.component.VocaButtonStyle
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.overlay.OverlayController
import com.voca.speaker.ui.overlay.VocaModal
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type

/** 账号与托管额度动作集合：保持 SettingsScreen 参数紧凑，不含手动刷新等冗余入口。 */
data class HostedActions(
    val onSendOtp: (email: String) -> Unit = {},
    val onVerifyOtp: (email: String, code: String) -> Unit = { _, _ -> },
    val onTopup: (TopupPack) -> Unit = {},
    val onRedeem: (code: String) -> Unit = {},
    val onToggleEnabled: (Boolean) -> Unit = {},
    val onSelectVoice: (String) -> Unit = {},
    val onLogout: () -> Unit = {},
    val onDeleteAccount: () -> Unit = {},
)

internal fun hostedBalanceDuration(hosted: HostedSettings): String =
    if (hosted.estimatedMinutes > 0L) "约 ${hosted.estimatedMinutes} 分钟" else ""

/**
 * 顶部账号卡：未登录时收成单行入口不打扰自带密钥用户；登录后直接展示余额、模式切换、
 * 双商品自然衔接的补充额度入口（体验口语 ¥0.90 与标准额度包 ¥10 起）与音色，
 * 不写说明性副标题、「已登录 / 已同步」状态字样，也不提供手动刷新按钮。
 */
@Composable
internal fun HostedCard(
    hosted: HostedSettings,
    open: Boolean,
    busy: Boolean,
    otpCooldownSec: Int,
    isOnline: Boolean,
    trialTopupAvailable: Boolean,
    onToggleOpen: () -> Unit,
    actions: HostedActions,
    overlay: OverlayController?,
    onNotice: ((String) -> Unit)? = null,
) {
    SettingsCard {
        if (!hosted.signedIn) {
            Pressable(modifier = Modifier.fillMaxWidth(), onClick = onToggleOpen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(ConfigRowHeight)
                        .padding(horizontal = CardInset),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Voca 账号",
                        style = Type.uiStrong,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(Spacing.block))
                    Text(
                        text = if (!isOnline) "离线" else "登录",
                        style = if (!isOnline) Type.captionDanger else Type.captionClay,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (open) FluentIcons.ChevUp else FluentIcons.ChevDown,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = if (open) Palette.clayDeep else Palette.ink4,
                    )
                }
            }
            if (open) {
                HostedSignInForm(
                    hosted = hosted,
                    busy = busy,
                    otpCooldownSec = otpCooldownSec,
                    actions = actions,
                    overlay = overlay,
                    onNotice = onNotice,
                )
            }
        } else {
            HostedSignedInDetail(
                hosted = hosted,
                busy = busy,
                isOnline = isOnline,
                trialTopupAvailable = trialTopupAvailable,
                actions = actions,
                onRequestRedeem = {
                    overlay?.show(
                        VocaModal.TextEditor(
                            title = "兑换码",
                            initialText = "",
                            placeholder = "输入兑换码",
                            singleLine = true,
                            confirmLabel = "兑换",
                            onConfirm = { code -> actions.onRedeem(code.trim()) },
                        ),
                    )
                },
                onRequestDelete = {
                    val body = buildString {
                        if (hosted.email.isNotBlank()) {
                            append(hosted.email)
                            append('\n')
                        }
                        append("删除后剩余 ${hosted.credits} Credits 清零且不可恢复，本机对话与生词保留。")
                    }
                    overlay?.let { controller ->
                        controller.show(
                            VocaModal.Confirm(
                                title = "删除账号",
                                body = body,
                                confirmLabel = "删除",
                                destructive = true,
                                busy = busy,
                                onConfirm = {
                                    controller.dismiss()
                                    actions.onDeleteAccount()
                                },
                            ),
                        )
                    }
                },
            )
        }
    }
}

private val ConsentCheckboxShape = RoundedCornerShape(5.dp)
private const val ConsentRequiredNotice = "请先勾选用户协议与隐私政策"

@Composable
private fun HostedSignInForm(
    hosted: HostedSettings,
    busy: Boolean,
    otpCooldownSec: Int,
    actions: HostedActions,
    overlay: OverlayController? = null,
    onNotice: ((String) -> Unit)? = null,
) {
    var email by remember(hosted.email) { mutableStateOf(hosted.email) }
    var code by remember { mutableStateOf("") }
    var agreed by rememberSaveable { mutableStateOf(false) }
    FormBody {
        EditField("邮箱", email) { email = it }
        EditField("验证码", code) { code = it }
        ConsentRow(
            agreed = agreed,
            enabled = !busy,
            onToggle = { agreed = !agreed },
            onOpenAgreement = {
                overlay?.show(
                    VocaModal.Document(
                        title = LegalContent.UserAgreementTitle,
                        body = LegalContent.UserAgreementBody,
                    ),
                )
            },
            onOpenPrivacy = {
                overlay?.show(
                    VocaModal.Document(
                        title = LegalContent.PrivacyPolicyTitle,
                        body = LegalContent.PrivacyPolicyBody,
                    ),
                )
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VocaButton(
                label = if (otpCooldownSec > 0) "${otpCooldownSec}s" else "发送验证码",
                onClick = {
                    if (!agreed) {
                        onNotice?.invoke(ConsentRequiredNotice)
                    } else {
                        actions.onSendOtp(email)
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .height(OptionRowHeight),
                style = VocaButtonStyle.Secondary,
                enabled = otpCooldownSec <= 0,
                busy = busy,
            )
            VocaButton(
                label = "登录",
                onClick = {
                    if (!agreed) {
                        onNotice?.invoke(ConsentRequiredNotice)
                    } else {
                        actions.onVerifyOtp(email, code)
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .height(OptionRowHeight),
                style = VocaButtonStyle.Primary,
                busy = busy,
            )
        }
    }
}

@Composable
private fun ConsentRow(
    agreed: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    onOpenAgreement: () -> Unit,
    onOpenPrivacy: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Pressable(
            modifier = Modifier.semantics(mergeDescendants = true) {
                role = Role.Checkbox
                toggleableState = if (agreed) ToggleableState.On else ToggleableState.Off
            },
            shape = RoundedCornerShape(Radius.chip),
            enabled = enabled,
            contentDescription = LegalContent.ConsentCheckboxLabel,
            contentAlignment = Alignment.CenterStart,
            onClick = onToggle,
        ) {
            Row(
                modifier = Modifier.padding(top = 7.dp, bottom = 7.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ConsentCheckBox(checked = agreed)
                Spacer(Modifier.width(8.dp))
                Text(text = "我已阅读并同意", style = Type.captionInk3, maxLines = 1)
            }
        }
        ConsentLink(label = LegalContent.UserAgreementTitle, onClick = onOpenAgreement)
        Text(text = "与", style = Type.captionInk3, maxLines = 1)
        ConsentLink(label = LegalContent.PrivacyPolicyTitle, onClick = onOpenPrivacy)
    }
}

@Composable
private fun ConsentLink(
    label: String,
    onClick: () -> Unit,
) {
    Pressable(
        modifier = Modifier.semantics { role = Role.Button },
        shape = RoundedCornerShape(Radius.chip),
        onClick = onClick,
    ) {
        Text(
            text = label,
            style = Type.captionClay,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun ConsentCheckBox(checked: Boolean) {
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(ConsentCheckboxShape)
            .then(
                if (checked) {
                    Modifier.background(Palette.clay)
                } else {
                    Modifier.border(1.dp, Palette.hairStrong, ConsentCheckboxShape)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Icon(
                imageVector = FluentIcons.CheckMark,
                contentDescription = null,
                tint = Palette.card,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}

@Composable
private fun HostedSignedInDetail(
    hosted: HostedSettings,
    busy: Boolean,
    isOnline: Boolean,
    trialTopupAvailable: Boolean,
    actions: HostedActions,
    onRequestRedeem: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val duration = hostedBalanceDuration(hosted)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CardInset, vertical = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
        ) {
            Text(
                text = "${hosted.credits} Credits",
                style = Type.monoBalance,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!isOnline) {
                Spacer(Modifier.width(8.dp))
                Text("离线", style = Type.captionDanger)
            } else if (duration.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                Text(duration, style = Type.clockInk4)
            }
        }
        if (hosted.email.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = hosted.email,
                style = Type.clockInk4,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(12.dp))
        ServiceModeToggle(
            hostedEnabled = hosted.enabled,
            enabled = !busy,
            onSelect = actions.onToggleEnabled,
        )
    }

    CardDivider()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CardInset, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("补充额度", style = Type.captionInk3)
            Spacer(Modifier.width(8.dp))
            Image(
                painter = painterResource(R.drawable.ic_alipay_aipay),
                contentDescription = "支付宝 AI 付",
                contentScale = ContentScale.Fit,
                modifier = Modifier.height(14.dp),
            )
            Spacer(Modifier.weight(1f))
            Pressable(
                modifier = Modifier.semantics { role = Role.Button },
                shape = RoundedCornerShape(Radius.chip),
                pressing = Palette.clayTint,
                enabled = !busy,
                onClick = onRequestRedeem,
            ) {
                Text(
                    text = "兑换码",
                    style = Type.captionClay,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
        if (trialTopupAvailable) {
            TopupTierRow(
                title = "体验口语",
                creditsText = "150 Credits · 约 13 分钟",
                priceText = "¥0.90",
                featured = true,
                enabled = !busy,
                onClick = { actions.onTopup(TopupPack.Trial) },
            )
        }
        TopupTierRow(
            title = "标准额度包",
            creditsText = "1,000 / 3,000 / 10,000 Credits",
            priceText = "¥10 起",
            featured = false,
            enabled = !busy,
            onClick = { actions.onTopup(TopupPack.Standard) },
        )
    }

    CardDivider()

    PickerRow(
        label = "音色",
        value = HostedVoiceCatalog.displayName(hosted.resolvedVoice),
        spec = hostedVoiceMenu(hosted.resolvedVoice),
        startPadding = CardInset,
        onPick = actions.onSelectVoice,
    )

    CardDivider()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Pressable(
            modifier = Modifier
                .weight(1f)
                .semantics { role = Role.Button },
            enabled = !busy,
            onClick = actions.onLogout,
        ) {
            Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
                Text("退出", style = Type.captionInk2)
            }
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(18.dp)
                .background(Palette.hairSoft),
        )
        Pressable(
            modifier = Modifier
                .weight(1f)
                .semantics { role = Role.Button },
            enabled = !busy,
            onClick = onRequestDelete,
        ) {
            Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
                Text("删除账号", style = Type.captionDanger)
            }
        }
    }
}

/** 二选一模式槽：直接切换官方托管与自带密钥，避免整行大按钮割裂账号卡片结构。 */
@Composable
private fun ServiceModeToggle(
    hostedEnabled: Boolean,
    enabled: Boolean,
    onSelect: (Boolean) -> Unit,
) {
    val trackShape = RoundedCornerShape(Radius.drawerRow)
    val thumbShape = RoundedCornerShape(Radius.chip)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(trackShape)
            .background(Palette.tint)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        ModeOption(
            label = "官方托管",
            active = hostedEnabled,
            enabled = enabled,
            shape = thumbShape,
            modifier = Modifier.weight(1f),
            onClick = { if (!hostedEnabled) onSelect(true) },
        )
        ModeOption(
            label = "自带密钥",
            active = !hostedEnabled,
            enabled = enabled,
            shape = thumbShape,
            modifier = Modifier.weight(1f),
            onClick = { if (hostedEnabled) onSelect(false) },
        )
    }
}

@Composable
private fun ModeOption(
    label: String,
    active: Boolean,
    enabled: Boolean,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Pressable(
        modifier = modifier.semantics {
            role = Role.Tab
            selected = active
        },
        shape = shape,
        resting = if (active) Palette.card else Color.Transparent,
        pressing = if (active) Palette.card else Palette.hairSoft,
        enabled = enabled,
        onClick = onClick,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = if (active) Type.captionInk2 else Type.captionInk4,
                maxLines = 1,
            )
        }
    }
}

/** 补充额度行：将体验档与标准多档自然排成统一商品行，点击直达对应支付宝收银台。 */
@Composable
private fun TopupTierRow(
    title: String,
    creditsText: String,
    priceText: String,
    featured: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(Radius.control)
    val bg = if (featured) Palette.clayTint else Palette.paper
    val pressing = if (featured) Palette.clayTintPressed else Palette.tint
    val stroke = if (featured) Palette.clay else Palette.hairStrong
    Pressable(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, stroke, shape)
            .semantics { role = Role.Button },
        shape = shape,
        resting = bg,
        pressing = pressing,
        enabled = enabled,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.block, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = Type.uiStrong,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = creditsText,
                    style = if (featured) Type.clockClay else Type.clockInk4,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(Spacing.block))
            Text(
                text = priceText,
                style = if (featured) Type.uiStrongClay else Type.uiStrong,
                maxLines = 1,
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = FluentIcons.ChevRight,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = if (featured) Palette.clayDeep else Palette.ink4,
            )
        }
    }
}

@Composable
private fun CardDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = CardInset)
            .height(1.dp)
            .background(Palette.hairSoft),
    )
}
