package com.voca.speaker.ui.profile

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.data.hosted.TopupPack
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.ui.component.NightAmbientCanvas
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightField
import com.voca.speaker.ui.component.NightPill
import com.voca.speaker.ui.component.NightTopBar
import com.voca.speaker.ui.component.NightTopBarKind
import com.voca.speaker.ui.component.nightGlow
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Type

private data class PackSpec(
    val pack: TopupPack,
    val name: String,
    val creditsLabel: String,
    val price: String,
    val tag: String?,
)

private val AllTopupPacks = listOf(
    PackSpec(
        pack = TopupPack.Trial,
        name = "体验口语",
        creditsLabel = "150 Credits · ≈ 13 分钟",
        price = "¥0.90",
        tag = "尝鲜",
    ),
    PackSpec(
        pack = TopupPack.Basic,
        name = "基础口语",
        creditsLabel = "1,000 Credits · ≈ 90 分钟",
        price = "¥10",
        tag = null,
    ),
    PackSpec(
        pack = TopupPack.Pro,
        name = "进阶口语",
        creditsLabel = "3,000 Credits · ≈ 4.5 小时",
        price = "¥27",
        tag = "9 折",
    ),
    PackSpec(
        pack = TopupPack.Max,
        name = "畅学口语",
        creditsLabel = "10,000 Credits · ≈ 15 小时",
        price = "¥85",
        tag = "85 折",
    ),
)

/**
 * 充值页（F2）：余额与折算分钟、四档额度包直选、内联兑换码与底部支付宝支付动作。
 */
@Composable
fun TopupScreen(
    credits: Long,
    trialAvailable: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onCheckout: (TopupPack) -> Unit,
    onRedeem: (String) -> Unit,
) {
    val visiblePacks = remember(trialAvailable) {
        if (trialAvailable) AllTopupPacks else AllTopupPacks.filterNot { it.pack == TopupPack.Trial }
    }
    var selectedPack by rememberSaveable { mutableStateOf(TopupPack.Basic) }
    val activeSpec = visiblePacks.firstOrNull { it.pack == selectedPack } ?: visiblePacks.first()

    var showRedeem by rememberSaveable { mutableStateOf(false) }
    var redeemCode by rememberSaveable { mutableStateOf("") }
    var redeemFocused by remember { mutableStateOf(false) }

    fun submitRedeem() {
        val cleaned = redeemCode.trim()
        if (cleaned.isNotEmpty() && !busy) {
            onRedeem(cleaned)
            redeemCode = ""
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
                title = "充值",
                onLeadingClick = onDismiss,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = formatNightCredits(credits),
                    style = Type.nightDisplay.copy(
                        fontSize = 56.sp,
                        lineHeight = 62.sp,
                        letterSpacing = (-1.12).sp,
                        color = Palette.lime,
                    ),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Credits · ≈ ${HostedSettings.estimateMinutes(credits)} 分钟",
                    style = Type.nightBody.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = Palette.text3,
                    ),
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                Spacer(Modifier.height(22.dp))

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    visiblePacks.forEach { spec ->
                        PackCard(
                            spec = spec,
                            selected = spec.pack == activeSpec.pack,
                            onClick = { selectedPack = spec.pack },
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = { showRedeem = !showRedeem },
                            ),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = FluentIcons.Gift,
                            contentDescription = null,
                            tint = Palette.text2,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "兑换码",
                            style = Type.nightBody.copy(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Palette.text2,
                            ),
                        )
                    }

                    if (showRedeem) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NightField(
                                value = redeemCode,
                                onValueChange = { redeemCode = it },
                                placeholder = "输入兑换码",
                                leadingIcon = FluentIcons.Gift,
                                focused = redeemFocused,
                                monospace = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { submitRedeem() }),
                                modifier = Modifier
                                    .weight(1f)
                                    .onFocusChanged { redeemFocused = it.hasFocus },
                            )
                            NightButton(
                                label = "兑换",
                                onClick = ::submitRedeem,
                                kind = NightButtonKind.Tint,
                                size = NightButtonSize.M,
                                enabled = !busy && redeemCode.isNotBlank(),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
            ) {
                NightButton(
                    label = if (busy) "处理中" else "支付宝支付 ${activeSpec.price}",
                    onClick = { onCheckout(activeSpec.pack) },
                    kind = NightButtonKind.Primary,
                    size = NightButtonSize.L,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun PackCard(
    spec: PackSpec,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val fill = if (selected) Palette.lime.copy(alpha = 0.08f) else Palette.s1
    val borderColor = if (selected) Palette.lime.copy(alpha = 0.9f) else Palette.text1.copy(alpha = 0.07f)
    val borderWidth = if (selected) 1.5.dp else 1.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) Modifier.nightGlow(Palette.lime, alpha = 0.18f, radius = 18.dp) else Modifier,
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
            .padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = spec.name,
                    style = Type.nightHeading.copy(fontSize = 16.sp, lineHeight = 22.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (spec.tag != null) {
                    NightPill(
                        label = spec.tag,
                        fill = Palette.pink,
                        contentColor = Palette.bg,
                        height = 22.dp,
                        horizontalPadding = 8.dp,
                        textStyle = Type.badge,
                    )
                }
            }
            Text(
                text = spec.creditsLabel,
                style = Type.nightLabel.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Palette.text3,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = spec.price,
            style = Type.nightHeading.copy(
                fontSize = 22.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.ExtraBold,
                color = if (selected) Palette.lime else Palette.text1,
            ),
            maxLines = 1,
        )
    }
}

/**
 * 支付成功页（F3）：到账数字、最新余额与折算分钟、回到主舞台动作。
 */
@Composable
fun TopupSuccessScreen(
    addedCredits: Long,
    totalCredits: Long,
    onDone: () -> Unit,
) {
    NightAmbientCanvas(
        topGlowColor = Palette.lime,
        topGlowAlpha = 0.28f,
        bottomGlowColor = Palette.lime,
        bottomGlowAlpha = 0.22f,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val confetti = listOf(
                Triple(Offset(size.width * 0.14f, size.height * 0.25f), 6.dp.toPx(), Palette.lime),
                Triple(Offset(size.width * 0.84f, size.height * 0.23f), 5.dp.toPx(), Palette.pink),
                Triple(Offset(size.width * 0.22f, size.height * 0.53f), 4.5.dp.toPx(), Palette.lavender),
                Triple(Offset(size.width * 0.81f, size.height * 0.54f), 5.5.dp.toPx(), Palette.amber),
                Triple(Offset(size.width * 0.50f, size.height * 0.19f), 3.5.dp.toPx(), Palette.lime),
            )
            confetti.forEach { (center, radius, color) ->
                val glowR = radius * 3.2f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(color.copy(alpha = 0.55f), Color.Transparent),
                        center = center,
                        radius = glowR,
                    ),
                    radius = glowR,
                    center = center,
                )
                drawCircle(color = color, radius = radius, center = center)
            }
            val sqSize = 18.dp.toPx()
            val sqCenter = Offset(size.width * 0.31f, size.height * 0.22f)
            rotate(degrees = 30f, pivot = sqCenter) {
                drawRoundRect(
                    color = Palette.lavender,
                    topLeft = Offset(sqCenter.x - sqSize / 2f, sqCenter.y - sqSize / 2f),
                    size = Size(sqSize, sqSize),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .nightGlow(Palette.lime, alpha = 0.55f, radius = 24.dp)
                    .clip(CircleShape)
                    .background(Palette.lime),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = FluentIcons.Check,
                    contentDescription = null,
                    tint = Palette.bg,
                    modifier = Modifier.size(24.dp),
                )
            }

            Spacer(Modifier.height(22.dp))
            Text(
                text = "+${formatNightCredits(addedCredits)}",
                style = Type.nightDisplay.copy(color = Palette.lime),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Credits",
                style = Type.nightBody.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.text3,
                ),
            )
            Spacer(Modifier.height(28.dp))

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Palette.s1)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "余额",
                    style = Type.nightLabel.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = Palette.text3,
                    ),
                )
                Text(
                    text = "${formatNightCredits(totalCredits)} · ≈ ${HostedSettings.estimateMinutes(totalCredits)} 分钟",
                    style = Type.nightLabel.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Palette.text1,
                    ),
                )
            }

            Spacer(Modifier.weight(1.2f))

            NightButton(
                label = "回去说话",
                icon = FluentIcons.Mic,
                onClick = onDone,
                kind = NightButtonKind.Primary,
                size = NightButtonSize.L,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
