package com.voca.speaker.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.domain.LegalContent
import com.voca.speaker.ui.component.NightAmbientCanvas
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightCheck
import com.voca.speaker.ui.component.NightField
import com.voca.speaker.ui.component.NightPill
import com.voca.speaker.ui.component.NightTopBar
import com.voca.speaker.ui.component.NightTopBarKind
import com.voca.speaker.ui.component.nightGlow
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.OutfitFamily
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Type
import java.util.Locale

private enum class OnboardingStep {
    Welcome,
    ChooseService,
    EmailLogin,
    VerifyCode,
}

/**
 * 首装引导流程（A1 欢迎 -> A2 选服务 -> A3 邮箱登录 -> A4 验证码）。
 * 登录态一旦就绪即自动完成引导，避免停留在验证页。
 */
@Composable
fun OnboardingFlow(
    hostedBusy: Boolean,
    otpCooldownSec: Int,
    isOnline: Boolean,
    signedIn: Boolean,
    onSendOtp: (String) -> Unit,
    onVerifyOtp: (String, String) -> Unit,
    onOpenDocument: (title: String, body: String) -> Unit,
    onChooseByok: () -> Unit,
    onComplete: () -> Unit,
) {
    var step by rememberSaveable { mutableStateOf(OnboardingStep.Welcome) }
    var emailReturnStep by rememberSaveable { mutableStateOf(OnboardingStep.ChooseService) }
    var useHosted by rememberSaveable { mutableStateOf(true) }
    var email by rememberSaveable { mutableStateOf("") }
    var agreed by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(signedIn, step) {
        if (signedIn && (step == OnboardingStep.EmailLogin || step == OnboardingStep.VerifyCode)) {
            onComplete()
        }
    }

    BackHandler(enabled = step != OnboardingStep.Welcome) {
        step = when (step) {
            OnboardingStep.Welcome -> OnboardingStep.Welcome
            OnboardingStep.ChooseService -> OnboardingStep.Welcome
            OnboardingStep.EmailLogin -> emailReturnStep
            OnboardingStep.VerifyCode -> OnboardingStep.EmailLogin
        }
    }

    AnimatedContent(
        targetState = step,
        transitionSpec = {
            val forward = targetState.ordinal >= initialState.ordinal
            if (forward) {
                (slideInHorizontally { it / 4 } + fadeIn(tween(220))) togetherWith
                    (slideOutHorizontally { -it / 5 } + fadeOut(tween(180)))
            } else {
                (slideInHorizontally { -it / 4 } + fadeIn(tween(220))) togetherWith
                    (slideOutHorizontally { it / 5 } + fadeOut(tween(180)))
            }
        },
        label = "onboardingStep",
    ) { current ->
        when (current) {
            OnboardingStep.Welcome -> WelcomeStep(
                onStart = { step = OnboardingStep.ChooseService },
                onLogin = {
                    emailReturnStep = OnboardingStep.Welcome
                    step = OnboardingStep.EmailLogin
                },
            )

            OnboardingStep.ChooseService -> ChooseServiceStep(
                useHosted = useHosted,
                onSelectHosted = { useHosted = it },
                onBack = { step = OnboardingStep.Welcome },
                onContinue = {
                    if (useHosted) {
                        emailReturnStep = OnboardingStep.ChooseService
                        step = OnboardingStep.EmailLogin
                    } else {
                        onChooseByok()
                    }
                },
            )

            OnboardingStep.EmailLogin -> EmailLoginStep(
                email = email,
                agreed = agreed,
                busy = hostedBusy,
                isOnline = isOnline,
                onEmailChange = { email = it },
                onToggleAgreed = { agreed = !agreed },
                onOpenAgreement = {
                    onOpenDocument(LegalContent.UserAgreementTitle, LegalContent.UserAgreementBody)
                },
                onOpenPrivacy = {
                    onOpenDocument(LegalContent.PrivacyPolicyTitle, LegalContent.PrivacyPolicyBody)
                },
                onBack = { step = emailReturnStep },
                onSend = { validEmail ->
                    onSendOtp(validEmail)
                    step = OnboardingStep.VerifyCode
                },
            )

            OnboardingStep.VerifyCode -> VerifyCodeStep(
                email = email.trim(),
                busy = hostedBusy,
                otpCooldownSec = otpCooldownSec,
                isOnline = isOnline,
                onBack = { step = OnboardingStep.EmailLogin },
                onResend = { onSendOtp(email.trim()) },
                onSubmitCode = { code -> onVerifyOtp(email.trim(), code) },
            )
        }
    }
}

@Composable
private fun WelcomeStep(
    onStart: () -> Unit,
    onLogin: () -> Unit,
) {
    val pulse = rememberInfiniteTransition(label = "welcomeOrb")
    val ringScale by pulse.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "ringScale",
    )

    NightAmbientCanvas(
        topGlowColor = Palette.violet,
        topGlowAlpha = 0.36f,
        bottomGlowColor = Palette.lime,
        bottomGlowAlpha = 0.16f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 18.dp),
        ) {
            Text(
                text = "Voca",
                style = Type.nightHeading.copy(
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Palette.text1,
                ),
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(
                    modifier = Modifier
                        .size(300.dp)
                        .graphicsLayer {
                            scaleX = ringScale
                            scaleY = ringScale
                        },
                ) {
                    drawCircle(
                        color = Palette.lime.copy(alpha = 0.10f),
                        radius = size.minDimension / 2f,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    drawCircle(
                        color = Palette.lime.copy(alpha = 0.18f),
                        radius = 115.dp.toPx(),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                    drawCircle(
                        color = Palette.violet.copy(alpha = 0.50f),
                        radius = 80.dp.toPx(),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(104.dp)
                        .nightGlow(Palette.lime, alpha = 0.65f, radius = 44.dp)
                        .clip(CircleShape)
                        .background(Palette.lime),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = FluentIcons.Mic,
                        contentDescription = null,
                        tint = Palette.bg,
                        modifier = Modifier.size(40.dp),
                    )
                }

                StickerPill(
                    label = "I slept badly",
                    fill = Palette.lime,
                    contentColor = Palette.bg,
                    rotation = -8f,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(x = (-92).dp, y = (-96).dp),
                )
                StickerPill(
                    label = "发音 92",
                    fill = Palette.pink,
                    contentColor = Palette.bg,
                    icon = FluentIcons.Sparkle,
                    rotation = 10f,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(x = 96.dp, y = (-104).dp),
                )
                StickerPill(
                    label = "12 天",
                    fill = Palette.s2,
                    contentColor = Palette.text1,
                    icon = FluentIcons.Fire,
                    iconTint = Palette.amber,
                    rotation = 7f,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(x = (-98).dp, y = 98.dp),
                )
                StickerPill(
                    label = "get a chance to",
                    fill = Palette.lavender,
                    contentColor = Palette.bg,
                    icon = FluentIcons.Add,
                    rotation = -6f,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(x = 68.dp, y = 110.dp),
                )
            }

            Text(
                text = buildAnnotatedString {
                    append("Talk.\nMess up.\n")
                    withStyle(SpanStyle(color = Palette.lime)) {
                        append("Get better.")
                    }
                },
                style = TextStyle(
                    fontFamily = OutfitFamily,
                    fontSize = 44.sp,
                    lineHeight = 46.sp,
                    letterSpacing = (-0.88).sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Palette.text1,
                ),
            )

            Spacer(Modifier.height(24.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                NightButton(
                    label = "开始说话",
                    onClick = onStart,
                    kind = NightButtonKind.Primary,
                    size = NightButtonSize.L,
                    modifier = Modifier.fillMaxWidth(),
                )
                NightButton(
                    label = "登录",
                    onClick = onLogin,
                    kind = NightButtonKind.Secondary,
                    size = NightButtonSize.L,
                    transparent = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun StickerPill(
    label: String,
    fill: Color,
    contentColor: Color,
    rotation: Float,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color = contentColor,
) {
    NightPill(
        label = label,
        fill = fill,
        contentColor = contentColor,
        height = 36.dp,
        horizontalPadding = 14.dp,
        icon = icon,
        iconTint = iconTint,
        iconSize = 16.dp,
        textStyle = Type.nightLabel.copy(
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
        ),
        modifier = modifier.graphicsLayer { rotationZ = rotation },
    )
}

@Composable
private fun ChooseServiceStep(
    useHosted: Boolean,
    onSelectHosted: (Boolean) -> Unit,
    onBack: () -> Unit,
    onContinue: () -> Unit,
) {
    NightAmbientCanvas {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Back,
                title = "",
                onLeadingClick = onBack,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
            ) {
                Spacer(Modifier.height(14.dp))
                Text(text = "选择服务", style = Type.nightTitle)
                Spacer(Modifier.height(24.dp))
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    ServiceOptionCard(
                        selected = useHosted,
                        icon = FluentIcons.Cloud,
                        title = "官方托管",
                        tag = "送 200 Credits",
                        rows = listOf(
                            "登录" to "邮箱",
                            "计费" to "1,000 Credits ≈ 90 分钟",
                            "起步价" to "¥0.90",
                        ),
                        onClick = { onSelectHosted(true) },
                    )
                    ServiceOptionCard(
                        selected = !useHosted,
                        icon = FluentIcons.Key,
                        title = "自带密钥",
                        tag = null,
                        rows = listOf(
                            "服务" to "识别 · 对话 · 合成 · 评测",
                            "密钥" to "本机加密",
                            "中转" to "无",
                        ),
                        onClick = { onSelectHosted(false) },
                    )
                }
                Spacer(Modifier.height(20.dp))
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                NightButton(
                    label = "继续",
                    onClick = onContinue,
                    kind = NightButtonKind.Primary,
                    size = NightButtonSize.L,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ServiceOptionCard(
    selected: Boolean,
    icon: ImageVector,
    title: String,
    tag: String?,
    rows: List<Pair<String, String>>,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(28.dp)
    val fill = if (selected) Palette.lime.copy(alpha = 0.08f) else Palette.s1
    val borderColor = if (selected) Palette.lime.copy(alpha = 0.9f) else Palette.text1.copy(alpha = 0.07f)
    val borderWidth = if (selected) 1.5.dp else 1.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) Modifier.nightGlow(Palette.lime, alpha = 0.16f, radius = 20.dp) else Modifier,
            )
            .clip(shape)
            .background(fill)
            .border(borderWidth, borderColor, shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(if (selected) Palette.lime else Palette.s3),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) Palette.bg else Palette.text2,
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = title,
                style = Type.nightHeading.copy(fontSize = 20.sp),
                modifier = Modifier.weight(1f),
            )
            NightCheck(checked = selected, onToggle = onClick)
        }

        if (tag != null) {
            NightPill(
                label = tag,
                fill = Palette.pink,
                contentColor = Palette.bg,
                height = 28.dp,
                icon = FluentIcons.Gift,
                iconSize = 14.dp,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEach { (label, value) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = label,
                        style = Type.nightBody.copy(color = Palette.text3),
                    )
                    Text(
                        text = value,
                        style = Type.nightBody.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = Palette.text2,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun EmailLoginStep(
    email: String,
    agreed: Boolean,
    busy: Boolean,
    isOnline: Boolean,
    onEmailChange: (String) -> Unit,
    onToggleAgreed: () -> Unit,
    onOpenAgreement: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onBack: () -> Unit,
    onSend: (String) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    var emailError by remember { mutableStateOf(false) }
    var consentError by remember { mutableStateOf(false) }

    fun submit() {
        val trimmed = email.trim()
        val validEmail = trimmed.contains("@") && trimmed.indexOf('@') in 1 until trimmed.lastIndex
        emailError = !validEmail
        consentError = !agreed
        if (validEmail && agreed && !busy && isOnline) {
            onSend(trimmed)
        }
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
                title = "",
                onLeadingClick = onBack,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Spacer(Modifier.height(10.dp))
                Text(text = "登录", style = Type.nightTitle)
                Spacer(Modifier.height(6.dp))

                NightField(
                    value = email,
                    onValueChange = {
                        onEmailChange(it)
                        if (emailError) emailError = false
                    },
                    placeholder = "邮箱",
                    leadingIcon = FluentIcons.Mail,
                    focused = focused,
                    isError = emailError,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.onFocusChanged { focused = it.hasFocus },
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NightCheck(
                        checked = agreed,
                        onToggle = {
                            onToggleAgreed()
                            consentError = false
                        },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val baseColor = if (consentError) Palette.danger else Palette.text3
                        Text(
                            text = "同意 ",
                            style = Type.nightBody.copy(fontSize = 13.sp, color = baseColor),
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    onToggleAgreed()
                                    consentError = false
                                },
                            ),
                        )
                        Text(
                            text = LegalContent.UserAgreementTitle,
                            style = Type.nightBody.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = Palette.lime,
                            ),
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = onOpenAgreement,
                            ),
                        )
                        Text(
                            text = " 与 ",
                            style = Type.nightBody.copy(fontSize = 13.sp, color = baseColor),
                        )
                        Text(
                            text = LegalContent.PrivacyPolicyTitle,
                            style = Type.nightBody.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = Palette.lime,
                            ),
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = onOpenPrivacy,
                            ),
                        )
                    }
                }

                NightButton(
                    label = when {
                        !isOnline -> "离线"
                        busy -> "发送中"
                        else -> "发送验证码"
                    },
                    onClick = ::submit,
                    kind = NightButtonKind.Primary,
                    size = NightButtonSize.L,
                    enabled = !busy && isOnline,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun VerifyCodeStep(
    email: String,
    busy: Boolean,
    otpCooldownSec: Int,
    isOnline: Boolean,
    onBack: () -> Unit,
    onResend: () -> Unit,
    onSubmitCode: (String) -> Unit,
) {
    var code by rememberSaveable { mutableStateOf("") }
    var lastSubmitted by remember { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    LaunchedEffect(code, busy, isOnline) {
        if (code.length < 6) {
            lastSubmitted = null
        } else if (code.length == 6 && !busy && isOnline && code != lastSubmitted) {
            lastSubmitted = code
            onSubmitCode(code)
        }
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
                title = "",
                onLeadingClick = onBack,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
            ) {
                Spacer(Modifier.height(10.dp))
                Text(text = "输入验证码", style = Type.nightTitle)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = email,
                    style = Type.nightBody.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = Palette.text3,
                    ),
                )
                Spacer(Modifier.height(28.dp))

                Box(modifier = Modifier.fillMaxWidth()) {
                    // 隐藏输入框承接数字键盘输入与系统验证码自动填充，视觉呈现交给下方 6 格。
                    BasicTextField(
                        value = code,
                        onValueChange = { raw ->
                            val filtered = raw.filter(Char::isDigit).take(6)
                            code = filtered
                        },
                        enabled = !busy,
                        singleLine = true,
                        cursorBrush = SolidColor(Color.Transparent),
                        textStyle = TextStyle(color = Color.Transparent, fontSize = 1.sp),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (code.length == 6 && !busy && isOnline) {
                                    lastSubmitted = code
                                    onSubmitCode(code)
                                }
                            },
                        ),
                        modifier = Modifier
                            .matchParentSize()
                            .alpha(0f)
                            .focusRequester(focusRequester),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { runCatching { focusRequester.requestFocus() } },
                            ),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        for (index in 0 until 6) {
                            val digit = code.getOrNull(index)?.toString().orEmpty()
                            val focusedCell = index == code.length && code.length < 6 && !busy
                            CodeCell(
                                digit = digit,
                                focused = focusedCell,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(24.dp))

                if (otpCooldownSec > 0) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = Palette.text3)) {
                                append("重新发送 ")
                            }
                            withStyle(SpanStyle(color = Palette.text2)) {
                                append(formatOtpCooldown(otpCooldownSec))
                            }
                        },
                        style = Type.nightBody.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    )
                } else {
                    Text(
                        text = if (!isOnline) "离线" else "重新发送",
                        style = Type.nightBody.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isOnline && !busy) Palette.lime else Palette.text4,
                        ),
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = isOnline && !busy,
                            role = Role.Button,
                            onClick = onResend,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeCell(
    digit: String,
    focused: Boolean,
    modifier: Modifier = Modifier,
) {
    val filled = digit.isNotEmpty()
    val shape = RoundedCornerShape(16.dp)
    val bg = if (filled) Palette.s2 else Palette.s1
    val borderColor = if (focused) Palette.lime else Palette.strokeSoft
    val borderWidth = if (focused) 1.5.dp else 1.dp

    Box(
        modifier = modifier
            .height(58.dp)
            .then(
                if (focused) Modifier.nightGlow(Palette.lime, alpha = 0.25f, radius = 14.dp) else Modifier,
            )
            .clip(shape)
            .background(bg)
            .border(borderWidth, borderColor, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (filled) {
            Text(
                text = digit,
                style = Type.nightHeading.copy(
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = Palette.text1,
                ),
            )
        } else if (focused) {
            val blink = rememberInfiniteTransition(label = "otpCaret")
            val caretAlpha by blink.animateFloat(
                initialValue = 1f,
                targetValue = 0.15f,
                animationSpec = infiniteRepeatable(
                    animation = tween(550),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "caretAlpha",
            )
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(24.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(Palette.lime.copy(alpha = caretAlpha)),
            )
        }
    }
}

private fun formatOtpCooldown(seconds: Int): String {
    val clamped = seconds.coerceAtLeast(0)
    val mins = clamped / 60
    val secs = clamped % 60
    return String.format(Locale.US, "%d:%02d", mins, secs)
}
