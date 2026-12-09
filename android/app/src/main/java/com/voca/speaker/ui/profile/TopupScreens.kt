package com.voca.speaker.ui.profile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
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
import com.voca.speaker.domain.ActiveAutoRenewal
import com.voca.speaker.domain.ActiveSubscription
import com.voca.speaker.domain.AutoRenewalPackOption
import com.voca.speaker.domain.HostedBillingState
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.SubscriptionPlanOption
import com.voca.speaker.ui.chat.TopupSuccessKind
import com.voca.speaker.ui.component.NightAmbientCanvas
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightCard
import com.voca.speaker.ui.component.NightField
import com.voca.speaker.ui.component.NightPill
import com.voca.speaker.ui.component.NightSegmented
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

@Composable
fun TopupScreen(
    credits: Long,
    trialAvailable: Boolean,
    busy: Boolean,
    billing: HostedBillingState = HostedBillingState(),
    onDismiss: () -> Unit,
    onCheckout: (TopupPack) -> Unit,
    onRedeem: (String) -> Unit,
    onSubscribe: (planId: String) -> Unit = {},
    onModifySubscription: (action: String, targetPlanId: String) -> Unit = { _, _ -> },
    onSignAutoRenewal: (packId: String, triggerCredits: Long) -> Unit = { _, _ -> },
    onDisableAutoRenewal: () -> Unit = {},
) {
    val showSubscriptionTab = billing.subscriptionEnabled || billing.subscription?.isLive == true
    val showAutoRenewalCard = billing.autoRenewalEnabled || billing.autoRenewal?.isActive == true
    val visiblePacks = remember(trialAvailable) {
        if (trialAvailable) AllTopupPacks else AllTopupPacks.filterNot { it.pack == TopupPack.Trial }
    }
    var payAsYouGoTab by rememberSaveable { mutableStateOf(true) }
    val effectivePayAsYouGo = !showSubscriptionTab || payAsYouGoTab
    var selectedPack by rememberSaveable { mutableStateOf(TopupPack.Basic) }
    val activeSpec = visiblePacks.firstOrNull { it.pack == selectedPack } ?: visiblePacks.first()

    val subPlans = billing.subscriptionPlans.ifEmpty { HostedBillingState.DefaultSubscriptionPlans }
    val activeSub = billing.subscription?.takeIf { it.isLive }
    var selectedPlanId by rememberSaveable { mutableStateOf(subPlans.first().id) }
    val selectedPlan = subPlans.firstOrNull { it.id == selectedPlanId } ?: subPlans.first()
    val currentSubPlan = activeSub?.let { s -> subPlans.firstOrNull { it.id == s.planId } }

    var showRedeem by rememberSaveable { mutableStateOf(false) }
    var redeemCode by rememberSaveable { mutableStateOf("") }
    var redeemFocused by remember { mutableStateOf(false) }

    val scrollState = rememberScrollState()
    var autoRenewalScrollNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(autoRenewalScrollNonce) {
        if (autoRenewalScrollNonce > 0) {
            withFrameNanos { }
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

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
                title = if (showSubscriptionTab) "充值与订阅" else "充值",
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
                    text = formatNightCredits(credits),
                    style = Type.nightMetric.copy(
                        fontSize = 52.sp,
                        lineHeight = 58.sp,
                        letterSpacing = (-1.04).sp,
                        fontWeight = FontWeight.Bold,
                        color = Palette.lime,
                    ),
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Credits · ≈ ${HostedSettings.estimateMinutes(credits)} 分钟",
                        style = Type.nightBody.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = Palette.text3,
                        ),
                    )
                    if (billing.subscriptionCredits > 0L) {
                        Text(
                            text = "月卡 ${formatNightCredits(billing.subscriptionCredits)} · 永久 ${formatNightCredits(billing.permanentCredits)}",
                            style = Type.nightLabel.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = Palette.text4,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))

                if (showSubscriptionTab) {
                    NightSegmented(
                        leftLabel = "按量充值",
                        rightLabel = "连续订阅",
                        leftSelected = effectivePayAsYouGo,
                        onSelectLeft = { payAsYouGoTab = true },
                        onSelectRight = { payAsYouGoTab = false },
                    )
                    Spacer(Modifier.height(14.dp))
                }

                if (effectivePayAsYouGo) {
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

                        if (showAutoRenewalCard) {
                            AutoRenewalCard(
                                active = billing.autoRenewal,
                                packs = billing.autoRenewalPacks.ifEmpty { HostedBillingState.DefaultAutoRenewalPacks },
                                thresholds = billing.autoRenewalThresholds.ifEmpty { HostedBillingState.DefaultAutoRenewalThresholds },
                                busy = busy,
                                onSign = onSignAutoRenewal,
                                onDisable = onDisableAutoRenewal,
                                onExpanded = { autoRenewalScrollNonce += 1 },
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
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (activeSub != null) {
                            ActiveSubscriptionCard(
                                sub = activeSub,
                                busy = busy,
                                onCancel = { onModifySubscription("cancel", "") },
                                onRevertCancel = { onModifySubscription("revert_cancel", "") },
                            )
                        }
                        subPlans.forEach { plan ->
                            val isCurrent = activeSub != null && activeSub.planId == plan.id
                            val cardTag = when {
                                isCurrent -> "当前"
                                else -> plan.tag
                            }
                            PackCard(
                                name = plan.name,
                                creditsLabel = "${formatNightCredits(plan.creditsPerCycle)} Credits/月 · ≈ ${formatDurationBrief(plan.estimatedMinutes)}",
                                price = "¥${formatCompactYuan(plan.priceYuan)}/月",
                                tag = cardTag,
                                selected = plan.id == selectedPlan.id,
                                onClick = { selectedPlanId = plan.id },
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
                if (effectivePayAsYouGo) {
                    NightButton(
                        label = if (busy) "处理中" else "支付宝支付 ${activeSpec.price}",
                        onClick = { onCheckout(activeSpec.pack) },
                        kind = NightButtonKind.Primary,
                        size = NightButtonSize.L,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    val cta = resolveSubscriptionCta(activeSub, currentSubPlan, selectedPlan, busy)
                    NightButton(
                        label = cta.label,
                        onClick = {
                            when (cta.action) {
                                "subscribe" -> onSubscribe(selectedPlan.id)
                                "upgrade" -> onModifySubscription("upgrade", selectedPlan.id)
                                "downgrade" -> onModifySubscription("downgrade", selectedPlan.id)
                            }
                        },
                        kind = NightButtonKind.Primary,
                        size = NightButtonSize.L,
                        enabled = !busy && cta.enabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

internal data class SubscriptionCta(
    val label: String,
    val action: String,
    val enabled: Boolean,
)

internal fun resolveSubscriptionCta(
    activeSub: ActiveSubscription?,
    currentPlan: SubscriptionPlanOption?,
    selectedPlan: SubscriptionPlanOption,
    busy: Boolean,
): SubscriptionCta {
    if (busy) return SubscriptionCta("处理中", "", false)
    val compactPrice = formatCompactYuan(selectedPlan.priceYuan)
    if (activeSub == null) {
        return SubscriptionCta("支付宝签约并支付 ¥$compactPrice/月", "subscribe", true)
    }
    if (activeSub.status == "PAST_DUE") {
        return SubscriptionCta("账单待处理", "", false)
    }
    if (activeSub.planId == selectedPlan.id) {
        return SubscriptionCta("当前方案生效中", "", false)
    }
    val curCents = currentPlan?.unitAmountCents ?: 0L
    return if (selectedPlan.unitAmountCents > curCents) {
        SubscriptionCta("升级至${selectedPlan.name} · ¥$compactPrice/月", "upgrade", true)
    } else {
        SubscriptionCta("下周期切换${selectedPlan.name} · ¥$compactPrice/月", "downgrade", true)
    }
}

@Composable
private fun ActiveSubscriptionCard(
    sub: ActiveSubscription,
    busy: Boolean,
    onCancel: () -> Unit,
    onRevertCancel: () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val progress = if (sub.periodCredits > 0L) {
        (sub.remainingCredits.toFloat() / sub.periodCredits.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val statusColor = when {
        sub.status == "PAST_DUE" -> Palette.danger
        sub.cancelAtPeriodEnd -> Palette.amber
        else -> Palette.lime
    }
    val statusText = when {
        sub.status == "PAST_DUE" -> "宽限中"
        sub.cancelAtPeriodEnd -> "待取消"
        else -> "生效中"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Palette.lime.copy(alpha = 0.08f))
            .border(1.2.dp, statusColor.copy(alpha = 0.55f), shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = sub.planName.ifBlank { "连续月卡" },
                style = Type.uiStrong.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            NightPill(
                label = statusText,
                fill = statusColor.copy(alpha = 0.16f),
                contentColor = statusColor,
                height = 24.dp,
                horizontalPadding = 10.dp,
                textStyle = Type.badge,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(Palette.s2),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(Palette.lime),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val dateText = if (sub.currentPeriodEndSec > 0L) {
                val md = formatShortMonthDay(sub.currentPeriodEndSec)
                if (sub.cancelAtPeriodEnd) "$md 到期" else "$md 续费"
            } else {
                ""
            }
            Text(
                text = buildString {
                    append("${formatNightCredits(sub.remainingCredits)} / ${formatNightCredits(sub.periodCredits)}")
                    if (dateText.isNotEmpty()) append(" · $dateText")
                },
                style = Type.nightLabel.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = Palette.text3,
                ),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val isPastDue = sub.status == "PAST_DUE"
            if (!isPastDue && sub.cancelAtPeriodEnd) {
                NightButton(
                    label = "恢复续订",
                    onClick = onRevertCancel,
                    kind = NightButtonKind.Tint,
                    size = NightButtonSize.M,
                    enabled = !busy,
                )
            } else {
                Text(
                    text = if (isPastDue) "立即取消" else "到期取消",
                    style = Type.nightLabel.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isPastDue) Palette.danger else Palette.text3,
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !busy, role = Role.Button, onClick = onCancel)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }

        if (sub.pendingPlanName.isNotBlank()) {
            NightPill(
                label = "下期切换 ${sub.pendingPlanName}",
                fill = Palette.s2,
                contentColor = Palette.lavender,
                height = 24.dp,
                horizontalPadding = 10.dp,
                textStyle = Type.badge,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutoRenewalCard(
    active: ActiveAutoRenewal?,
    packs: List<AutoRenewalPackOption>,
    thresholds: List<Long>,
    busy: Boolean,
    onSign: (packId: String, triggerCredits: Long) -> Unit,
    onDisable: () -> Unit,
    onExpanded: () -> Unit = {},
) {
    val isActive = active != null && active.isActive
    var expanded by rememberSaveable(isActive) { mutableStateOf(false) }
    var pickedThreshold by rememberSaveable(active?.triggerCredits) {
        mutableStateOf(active?.triggerCredits?.takeIf { it in thresholds } ?: 100L)
    }
    var pickedPackId by rememberSaveable(active?.packId) {
        mutableStateOf(active?.packId?.takeIf { id -> packs.any { it.id == id } } ?: packs.first().id)
    }
    val pickedPack = packs.firstOrNull { it.id == pickedPackId } ?: packs.first()

    NightCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = {
                            val next = !expanded
                            expanded = next
                            if (next) onExpanded()
                        },
                    ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "余额自动续购",
                            style = Type.uiStrong.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold),
                            maxLines = 1,
                        )
                        NightPill(
                            label = if (isActive) "已开启" else "未开启",
                            fill = if (isActive) Palette.lime.copy(alpha = 0.16f) else Palette.s2,
                            contentColor = if (isActive) Palette.lime else Palette.text3,
                            height = 22.dp,
                            horizontalPadding = 8.dp,
                            textStyle = Type.badge,
                        )
                    }
                    if (active != null && active.isActive) {
                        Text(
                            text = "≤ ${formatNightCredits(active.triggerCredits)} Credits · 自动续 ¥${formatCompactYuan(active.priceYuan)} (${formatNightCredits(active.grantCredits)})",
                            style = Type.nightLabel.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = Palette.text3,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = if (expanded) "收起" else if (isActive) "调整" else "开启",
                    style = Type.nightLabel.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Palette.lime,
                    ),
                )
            }

            if (expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "触发水位",
                        style = Type.sectionLabel,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        thresholds.forEach { level ->
                            val on = level == pickedThreshold
                            NightPill(
                                label = "≤ ${formatNightCredits(level)}",
                                height = 34.dp,
                                horizontalPadding = 12.dp,
                                fill = if (on) Palette.lime else Palette.s2,
                                contentColor = if (on) Palette.bg else Palette.text2,
                                borderColor = if (on) null else Palette.strokeSoft,
                                onClick = { pickedThreshold = level },
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "续购档位",
                        style = Type.sectionLabel,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        packs.forEach { pack ->
                            val on = pack.id == pickedPack.id
                            NightPill(
                                label = "¥${formatCompactYuan(pack.priceYuan)} · ${formatNightCredits(pack.credits)}",
                                height = 34.dp,
                                horizontalPadding = 12.dp,
                                fill = if (on) Palette.lime else Palette.s2,
                                contentColor = if (on) Palette.bg else Palette.text2,
                                borderColor = if (on) null else Palette.strokeSoft,
                                onClick = { pickedPackId = pack.id },
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isActive) {
                        NightButton(
                            label = "关闭",
                            onClick = onDisable,
                            kind = NightButtonKind.Secondary,
                            size = NightButtonSize.M,
                            enabled = !busy,
                        )
                    }
                    NightButton(
                        label = if (isActive) "更新自动续购" else "支付宝签约自动续购",
                        onClick = { onSign(pickedPack.id, pickedThreshold) },
                        kind = NightButtonKind.Tint,
                        size = NightButtonSize.M,
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    )
                }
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
                    text = name,
                    style = Type.uiStrong.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (tag != null) {
                    NightPill(
                        label = tag,
                        fill = if (tag == "当前") Palette.lime else Palette.pink,
                        contentColor = Palette.bg,
                        height = 22.dp,
                        horizontalPadding = 8.dp,
                        textStyle = Type.badge,
                    )
                }
            }
            Text(
                text = creditsLabel,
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
            text = price,
            style = Type.nightMetric.copy(
                fontSize = 20.sp,
                lineHeight = 26.sp,
                letterSpacing = (-0.2).sp,
                fontWeight = FontWeight.Bold,
                color = if (selected) Palette.lime else Palette.text1,
            ),
            maxLines = 1,
        )
    }
}

@Composable
fun TopupSuccessScreen(
    addedCredits: Long,
    totalCredits: Long,
    kind: TopupSuccessKind = TopupSuccessKind.Pack,
    detail: String = "",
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
            val heroText = when (kind) {
                TopupSuccessKind.AutoRenewal -> "已开启"
                else -> "+${formatNightCredits(addedCredits)}"
            }
            val subText = when (kind) {
                TopupSuccessKind.AutoRenewal -> "余额自动续购"
                TopupSuccessKind.Subscription -> detail.ifBlank { "连续月卡已生效" }
                TopupSuccessKind.Pack -> "Credits"
            }
            Text(
                text = heroText,
                style = if (kind == TopupSuccessKind.AutoRenewal) {
                    Type.nightTitle.copy(fontSize = 44.sp, lineHeight = 52.sp, color = Palette.lime)
                } else {
                    Type.nightMetric.copy(color = Palette.lime)
                },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = subText,
                style = Type.nightBody.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.text3,
                ),
            )
            if (kind == TopupSuccessKind.AutoRenewal && detail.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                NightPill(
                    label = detail,
                    fill = Palette.s2,
                    contentColor = Palette.lavender,
                    height = 28.dp,
                    horizontalPadding = 12.dp,
                )
            }
            Spacer(Modifier.height(24.dp))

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

private fun formatCompactYuan(raw: String): String =
    raw.trim().removeSuffix(".00").removeSuffix(".0")

private fun formatDurationBrief(minutes: Long): String = when {
    minutes >= 120L && minutes % 60L == 0L -> "${minutes / 60L} 小时"
    minutes >= 120L -> String.format(java.util.Locale.US, "%.1f 小时", minutes / 60.0)
    else -> "$minutes 分钟"
}
