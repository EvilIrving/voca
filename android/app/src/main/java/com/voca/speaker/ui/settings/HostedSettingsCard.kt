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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voca.speaker.R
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

/** 托管服务卡片动作集合：保持 SettingsScreen 参数紧凑，不把八个回调平铺在签名里。 */
data class HostedActions(
    val onSendOtp: (email: String) -> Unit = {},
    val onVerifyOtp: (email: String, code: String) -> Unit = { _, _ -> },
    val onRefresh: () -> Unit = {},
    val onTopup: () -> Unit = {},
    val onRedeem: (code: String) -> Unit = {},
    val onToggleEnabled: (Boolean) -> Unit = {},
    val onSelectVoice: (String) -> Unit = {},
    val onLogout: () -> Unit = {},
    val onDeleteAccount: () -> Unit = {},
)

internal fun hostedSummaryLine(hosted: HostedSettings): String = when {
    !hosted.signedIn -> "未登录"
    hosted.ready -> {
        val voice = HostedVoiceCatalog.displayName(hosted.resolvedVoice)
        if (hosted.estimatedMinutes > 0) {
            "$voice · ${hosted.credits} Credits · 约 ${hosted.estimatedMinutes} 分钟"
        } else {
            "$voice · ${hosted.credits} Credits"
        }
    }
    hosted.estimatedMinutes > 0 ->
        "${hosted.email} · ${hosted.credits} Credits · 约 ${hosted.estimatedMinutes} 分钟"
    else -> "${hosted.email} · ${hosted.credits} Credits"
}

/** 托管服务卡片：收起占单行，展开按未登录/已登录分态，不写解释性副标题。 */
@Composable
internal fun HostedCard(
    hosted: HostedSettings,
    open: Boolean,
    busy: Boolean,
    otpCooldownSec: Int,
    isOnline: Boolean,
    onToggleOpen: () -> Unit,
    actions: HostedActions,
    overlay: OverlayController?,
    onNotice: ((String) -> Unit)? = null,
) {
    SettingsCard {
        Pressable(modifier = Modifier.fillMaxWidth(), onClick = onToggleOpen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(ConfigRowHeight)
                    .padding(horizontal = CardInset),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Radio(on = hosted.ready)
                Spacer(Modifier.width(Spacing.block))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Voca 托管服务",
                        style = if (hosted.ready || open) Type.uiStrong else Type.uiStrongInk3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = hostedSummaryLine(hosted),
                        style = if (open) Type.clockClay else Type.clockInk4,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(Spacing.block))
                if (hosted.ready && isOnline) {
                    Box(Modifier.size(5.dp).background(Palette.clay, CircleShape))
                    Spacer(Modifier.width(5.dp))
                }
                Text(
                    text = when {
                        !isOnline -> "离线"
                        hosted.ready -> "已启用"
                        hosted.signedIn -> "已登录"
                        else -> "未登录"
                    },
                    style = when {
                        !isOnline -> Type.captionDanger
                        hosted.signedIn -> Type.captionInk2
                        else -> Type.captionInk4
                    },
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
            if (!hosted.signedIn) {
                HostedSignInForm(
                    hosted = hosted,
                    busy = busy,
                    otpCooldownSec = otpCooldownSec,
                    actions = actions,
                    overlay = overlay,
                    onNotice = onNotice,
                )
            } else {
                HostedSignedInDetail(
                    hosted = hosted,
                    busy = busy,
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
    actions: HostedActions,
    onRequestRedeem: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    if (hosted.email.isNotBlank()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OptionRowHeight)
                .padding(start = 44.dp, end = CardInset),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("账号", style = Type.captionInk4)
            Spacer(Modifier.width(Spacing.block))
            Text(
                text = hosted.email,
                style = Type.clockInk4,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
            )
        }
    }
    PickerRow(
        label = "音色",
        value = HostedVoiceCatalog.displayName(hosted.resolvedVoice),
        spec = hostedVoiceMenu(hosted.resolvedVoice),
        onPick = actions.onSelectVoice,
    )
    FormBody {
        PaymentMethodField(
            enabled = !busy,
            onOpenRedeem = onRequestRedeem,
        )
        if (hosted.enabled) {
            VocaButton(
                label = "充值 Credits",
                onClick = actions.onTopup,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(OptionRowHeight),
                style = VocaButtonStyle.Primary,
                busy = busy,
            )
            VocaButton(
                label = "切回自带密钥",
                onClick = { actions.onToggleEnabled(false) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(OptionRowHeight),
                style = VocaButtonStyle.Secondary,
                busy = busy,
            )
        } else {
            VocaButton(
                label = "启用托管",
                onClick = { actions.onToggleEnabled(true) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(OptionRowHeight),
                style = VocaButtonStyle.Primary,
                busy = busy,
            )
            VocaButton(
                label = "充值 Credits",
                onClick = actions.onTopup,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(OptionRowHeight),
                style = VocaButtonStyle.Secondary,
                busy = busy,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Pressable(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(Radius.pill),
                resting = Palette.tint,
                enabled = !busy,
                onClick = actions.onRefresh,
            ) {
                Box(Modifier.fillMaxWidth().height(36.dp), contentAlignment = Alignment.Center) {
                    Text("刷新", style = Type.captionInk2)
                }
            }
            Pressable(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(Radius.pill),
                resting = Palette.tint,
                enabled = !busy,
                onClick = actions.onLogout,
            ) {
                Box(Modifier.fillMaxWidth().height(36.dp), contentAlignment = Alignment.Center) {
                    Text("退出", style = Type.captionInk2)
                }
            }
            Pressable(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(Radius.pill),
                resting = Palette.tint,
                enabled = !busy,
                onClick = onRequestDelete,
            ) {
                Box(Modifier.fillMaxWidth().height(36.dp), contentAlignment = Alignment.Center) {
                    Text("删除账号", style = Type.captionDanger)
                }
            }
        }
    }
}

/** 支付方式只读选卡：承接支付宝 AI 付官方标与 Voca 羊皮纸视觉体系，右上角保留兑换码次级入口。 */
@Composable
private fun PaymentMethodField(
    enabled: Boolean,
    onOpenRedeem: () -> Unit,
) {
    val cardShape = RoundedCornerShape(Radius.control)
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("支付方式", style = Type.captionInk3)
            Spacer(Modifier.weight(1f))
            Pressable(
                modifier = Modifier.semantics { role = Role.Button },
                shape = RoundedCornerShape(Radius.chip),
                pressing = Palette.clayTint,
                enabled = enabled,
                onClick = onOpenRedeem,
            ) {
                Text(
                    text = "兑换码",
                    style = Type.captionClay,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(OptionRowHeight)
                .clip(cardShape)
                .background(Palette.paper)
                .border(1.dp, Palette.hairStrong, cardShape)
                .padding(horizontal = Spacing.block),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Radio(on = true)
            Spacer(Modifier.width(10.dp))
            Image(
                painter = painterResource(R.drawable.ic_alipay_aipay),
                contentDescription = "支付宝 AI 付",
                contentScale = ContentScale.Fit,
                modifier = Modifier.height(17.dp),
            )
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(Radius.pill))
                    .background(Palette.clayTint)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text("已选择", style = Type.captionClay)
            }
        }
    }
}
