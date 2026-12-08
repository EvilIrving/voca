package com.voca.speaker.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.data.hosted.TopupPack
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.LegalContent
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightCard
import com.voca.speaker.ui.component.NightCheck
import com.voca.speaker.ui.component.NightField
import com.voca.speaker.ui.component.NightPill
import com.voca.speaker.ui.component.NightSegmented
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.overlay.OverlayController
import com.voca.speaker.ui.overlay.VocaModal
import com.voca.speaker.ui.profile.formatNightCredits
import com.voca.speaker.ui.theme.Palette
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

private const val ConsentRequiredNotice = "请先勾选用户协议与隐私政策"

/**
 * 夜光设置页顶部账号卡（F4）：
 * 已登录显示邮箱、青柠余额、「官方托管 / 自带密钥」两档切换，开启托管时就地展示音色胶囊；
 * 未登录收成单行入口，点登录走外部路由或内联登录表单。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HostedCard(
    hosted: HostedSettings,
    busy: Boolean,
    otpCooldownSec: Int,
    isOnline: Boolean,
    actions: HostedActions,
    overlay: OverlayController?,
    onOpenLogin: (() -> Unit)? = null,
    onOpenTopup: (() -> Unit)? = null,
    onNotice: ((String) -> Unit)? = null,
) {
    var inlineSignInOpen by rememberSaveable(hosted.signedIn) { mutableStateOf(false) }

    NightCard(modifier = Modifier.fillMaxWidth()) {
        if (!hosted.signedIn) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Voca 账号",
                    style = Type.uiStrong.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                NightButton(
                    label = if (!isOnline) "离线" else "登录",
                    onClick = {
                        if (onOpenLogin != null) {
                            onOpenLogin()
                        } else {
                            inlineSignInOpen = !inlineSignInOpen
                        }
                    },
                    kind = NightButtonKind.Primary,
                    size = NightButtonSize.M,
                    enabled = isOnline && !busy,
                )
            }
            if (inlineSignInOpen && onOpenLogin == null) {
                Spacer(Modifier.height(14.dp))
                InlineHostedSignIn(
                    initialEmail = hosted.email,
                    busy = busy,
                    otpCooldownSec = otpCooldownSec,
                    isOnline = isOnline,
                    actions = actions,
                    overlay = overlay,
                    onNotice = onNotice,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = hosted.email.ifBlank { "Voca 账号" },
                        style = Type.uiStrong.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!isOnline) {
                        Text(
                            text = "离线",
                            style = Type.nightLabel.copy(color = Palette.danger),
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = formatNightCredits(hosted.credits),
                        style = Type.uiStrong.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = Palette.lime,
                        ),
                        maxLines = 1,
                        modifier = if (onOpenTopup != null) {
                            Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = onOpenTopup,
                            )
                        } else {
                            Modifier
                        },
                    )
                }

                NightSegmented(
                    leftLabel = "官方托管",
                    rightLabel = "自带密钥",
                    leftSelected = hosted.enabled,
                    onSelectLeft = { if (!busy && !hosted.enabled) actions.onToggleEnabled(true) },
                    onSelectRight = { if (!busy && hosted.enabled) actions.onToggleEnabled(false) },
                )

                if (hosted.enabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "音色",
                            style = Type.sectionLabel,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            HostedVoiceCatalog.voices.forEach { voice ->
                                val selected = voice.id == hosted.resolvedVoice
                                NightPill(
                                    label = voice.name,
                                    height = 34.dp,
                                    horizontalPadding = 12.dp,
                                    fill = if (selected) Palette.lime else Palette.s2,
                                    contentColor = if (selected) Palette.bg else Palette.text2,
                                    borderColor = if (selected) null else Palette.strokeSoft,
                                    icon = if (selected) FluentIcons.Check else null,
                                    iconSize = 14.dp,
                                    onClick = { if (!busy) actions.onSelectVoice(voice.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineHostedSignIn(
    initialEmail: String,
    busy: Boolean,
    otpCooldownSec: Int,
    isOnline: Boolean,
    actions: HostedActions,
    overlay: OverlayController?,
    onNotice: ((String) -> Unit)?,
) {
    var email by remember(initialEmail) { mutableStateOf(initialEmail) }
    var code by remember { mutableStateOf("") }
    var agreed by rememberSaveable { mutableStateOf(false) }
    var emailFocused by remember { mutableStateOf(false) }
    var codeFocused by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        NightField(
            value = email,
            onValueChange = { email = it },
            placeholder = "邮箱",
            leadingIcon = FluentIcons.Mail,
            focused = emailFocused,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.onFocusChanged { emailFocused = it.hasFocus },
        )
        NightField(
            value = code,
            onValueChange = { code = it.filter(Char::isDigit).take(6) },
            placeholder = "验证码",
            leadingIcon = FluentIcons.Key,
            focused = codeFocused,
            monospace = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.onFocusChanged { codeFocused = it.hasFocus },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NightCheck(checked = agreed, onToggle = { agreed = !agreed })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("同意 ", style = Type.nightBody.copy(fontSize = 13.sp, color = Palette.text3))
                Text(
                    text = LegalContent.UserAgreementTitle,
                    style = Type.nightBody.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Palette.lime),
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            overlay?.show(
                                VocaModal.Document(
                                    title = LegalContent.UserAgreementTitle,
                                    body = LegalContent.UserAgreementBody,
                                ),
                            )
                        },
                    ),
                )
                Text(" 与 ", style = Type.nightBody.copy(fontSize = 13.sp, color = Palette.text3))
                Text(
                    text = LegalContent.PrivacyPolicyTitle,
                    style = Type.nightBody.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Palette.lime),
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            overlay?.show(
                                VocaModal.Document(
                                    title = LegalContent.PrivacyPolicyTitle,
                                    body = LegalContent.PrivacyPolicyBody,
                                ),
                            )
                        },
                    ),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NightButton(
                label = if (otpCooldownSec > 0) "${otpCooldownSec}s" else "发送验证码",
                onClick = {
                    if (!agreed) onNotice?.invoke(ConsentRequiredNotice) else actions.onSendOtp(email)
                },
                kind = NightButtonKind.Secondary,
                size = NightButtonSize.M,
                enabled = !busy && isOnline && otpCooldownSec <= 0,
                modifier = Modifier.weight(1f),
            )
            NightButton(
                label = "登录",
                onClick = {
                    if (!agreed) onNotice?.invoke(ConsentRequiredNotice) else actions.onVerifyOtp(email, code)
                },
                kind = NightButtonKind.Primary,
                size = NightButtonSize.M,
                enabled = !busy && isOnline,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
