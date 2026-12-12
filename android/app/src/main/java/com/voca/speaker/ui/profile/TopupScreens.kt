package com.voca.speaker.ui.profile

import com.voca.designsystem.*
import com.voca.designsystem.icon.FluentIcons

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

    val scrollState = rememberScrollState()

    fun submitRedeem() {
        val cleaned = redeemCode.trim()
        if (cleaned.isNotEmpty() && !busy) {
            onRedeem(cleaned)
            redeemCode = ""
        }
    }

    AmbientBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            VocaTopBar(
                kind = VocaTopBarKind.Back,
                title = "充值",
                onLeadingClick = onDismiss,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp),
            ) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = formatCredits(credits),
                    style = VocaTheme.type.metric.copy(
                        fontSize = 52.sp,
                        lineHeight = 58.sp,
                        letterSpacing = (-1.04).sp,
                        fontWeight = FontWeight.Bold,
                        color = VocaTheme.colors.you,
                    ),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Credits · ≈ ${HostedSettings.estimateMinutes(credits)} 分钟",
                    style = VocaTheme.type.body.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = VocaTheme.colors.text3,
                    ),
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                Spacer(Modifier.height(18.dp))

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    visiblePacks.forEach { spec ->
                        PackCard(
                            name = spec.name,
                            creditsLabel = spec.creditsLabel,
                            price = spec.price,
                            tag = spec.tag,
                            selected = spec.pack == activeSpec.pack,
                            onClick = { selectedPack = spec.pack },
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(VocaTheme.shapes.correction)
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
                            tint = VocaTheme.colors.text2,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "兑换码",
                            style = VocaTheme.type.body.copy(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = VocaTheme.colors.text2,
                            ),
                        )
                    }

                    if (showRedeem) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            VocaField(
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
                            VocaButton(
                                label = "兑换",
                                onClick = ::submitRedeem,
                                kind = VocaButtonKind.Tint,
                                size = VocaButtonSize.M,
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
                VocaButton(
                    label = if (busy) "处理中" else "支付宝支付 ${activeSpec.price}",
                    onClick = { onCheckout(activeSpec.pack) },
                    kind = VocaButtonKind.Primary,
                    size = VocaButtonSize.L,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun PackCard(
    name: String,
    creditsLabel: String,
    price: String,
    tag: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = VocaTheme.shapes.card
    val fill = if (selected) VocaTheme.colors.you.copy(alpha = 0.08f) else VocaTheme.colors.surface
    val borderColor = if (selected) VocaTheme.colors.you.copy(alpha = 0.9f) else VocaTheme.colors.text1.copy(alpha = 0.07f)
    val borderWidth = if (selected) 1.5.dp else 1.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) Modifier.elevate(VocaTheme.colors.you, alpha = 0.18f, radius = 18.dp) else Modifier,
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
                    text = name,
                    style = VocaTheme.type.uiStrong.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (tag != null) {
                    VocaPill(
                        label = tag,
                        fill = VocaTheme.colors.pronunciation,
                        contentColor = VocaTheme.colors.canvas,
                        height = 22.dp,
                        horizontalPadding = 8.dp,
                        textStyle = VocaTheme.type.badge,
                    )
                }
            }
            Text(
                text = creditsLabel,
                style = VocaTheme.type.label.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = VocaTheme.colors.text3,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = price,
            style = VocaTheme.type.metric.copy(
                fontSize = 20.sp,
                lineHeight = 26.sp,
                letterSpacing = (-0.2).sp,
                fontWeight = FontWeight.Bold,
                color = if (selected) VocaTheme.colors.you else VocaTheme.colors.text1,
            ),
            maxLines = 1,
        )
    }
}

@Composable
fun TopupSuccessScreen(
    addedCredits: Long,
    totalCredits: Long,
    onDone: () -> Unit,
) {
    AmbientBackdrop(
        topGlowColor = VocaTheme.colors.you,
        topGlowAlpha = 0.28f,
        bottomGlowColor = VocaTheme.colors.you,
        bottomGlowAlpha = 0.22f,
    ) {
        val colors = VocaTheme.colors
        Canvas(modifier = Modifier.fillMaxSize()) {
            val confetti = listOf(
                Triple(Offset(size.width * 0.14f, size.height * 0.25f), 6.dp.toPx(), colors.you),
                Triple(Offset(size.width * 0.84f, size.height * 0.23f), 5.dp.toPx(), colors.pronunciation),
                Triple(Offset(size.width * 0.22f, size.height * 0.53f), 4.5.dp.toPx(), colors.grammar),
                Triple(Offset(size.width * 0.81f, size.height * 0.54f), 5.5.dp.toPx(), colors.warning),
                Triple(Offset(size.width * 0.50f, size.height * 0.19f), 3.5.dp.toPx(), colors.you),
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
                    color = colors.grammar,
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
                    .elevate(VocaTheme.colors.you, alpha = 0.55f, radius = 24.dp)
                    .clip(CircleShape)
                    .background(VocaTheme.colors.you),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = FluentIcons.Check,
                    contentDescription = null,
                    tint = VocaTheme.colors.canvas,
                    modifier = Modifier.size(24.dp),
                )
            }

            Spacer(Modifier.height(22.dp))
            Text(
                text = "+${formatCredits(addedCredits)}",
                style = VocaTheme.type.metric.copy(color = VocaTheme.colors.you),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Credits",
                style = VocaTheme.type.body.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = VocaTheme.colors.text3,
                ),
            )
            Spacer(Modifier.height(24.dp))

            Row(
                modifier = Modifier
                    .clip(VocaTheme.shapes.control)
                    .background(VocaTheme.colors.surface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "余额",
                    style = VocaTheme.type.label.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = VocaTheme.colors.text3,
                    ),
                )
                Text(
                    text = "${formatCredits(totalCredits)} · ≈ ${HostedSettings.estimateMinutes(totalCredits)} 分钟",
                    style = VocaTheme.type.label.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VocaTheme.colors.text1,
                    ),
                )
            }

            Spacer(Modifier.weight(1.2f))

            VocaButton(
                label = "回去说话",
                icon = FluentIcons.Mic,
                onClick = onDone,
                kind = VocaButtonKind.Primary,
                size = VocaButtonSize.L,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
