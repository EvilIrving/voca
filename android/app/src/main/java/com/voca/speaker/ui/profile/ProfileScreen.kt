package com.voca.speaker.ui.profile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.data.SessionRecord
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.CheckInWeeks
import com.voca.speaker.domain.HostedBillingState
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.domain.VocabMastery
import com.voca.speaker.domain.currentStreakDays
import com.voca.speaker.domain.readout
import com.voca.speaker.domain.totalHoursFormatted
import com.voca.speaker.ui.component.NightAmbientCanvas
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightPill
import com.voca.speaker.ui.component.NightTopBar
import com.voca.speaker.ui.component.NightTopBarKind
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Type
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 「我」页面（F1）：连续打卡、26×7 练习热力墙、四项真数、托管额度横幅以及设置与全局记忆入口。
 */
@Composable
fun ProfileScreen(
    checkIn: CheckInWeeks,
    sessions: List<SessionRecord>,
    vocab: List<VocabCard>,
    settings: AppSettings,
    billing: HostedBillingState = HostedBillingState(),
    memoryUpdatedAt: Long,
    onDismiss: () -> Unit,
    onOpenTopup: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenLogin: () -> Unit,
) {
    val nowMs = remember { System.currentTimeMillis() }
    val streak = remember(checkIn, nowMs) { checkIn.currentStreakDays(nowMs) }
    val totalHours = remember(checkIn) { checkIn.totalHoursFormatted() }
    val totalRounds = remember(sessions) { sessions.sumOf { it.rounds } }
    val avgPronunciation = remember(sessions) {
        val scores = sessions.mapNotNull { it.pronunciationAvg }
        if (scores.isEmpty()) "—" else scores.average().roundToInt().toString()
    }
    val masteredCount = remember(vocab) { vocab.count { it.mastery == VocabMastery.Mastered } }
    val memoryLabel = remember(memoryUpdatedAt, nowMs) { formatMemoryTimestamp(memoryUpdatedAt, nowMs) }

    NightAmbientCanvas(
        topGlowColor = Palette.amber,
        topGlowAlpha = 0.22f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Back,
                title = "",
                onLeadingClick = onDismiss,
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
            ) {
                Spacer(Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = FluentIcons.Fire,
                        contentDescription = null,
                        tint = Palette.amber,
                        modifier = Modifier.size(44.dp),
                    )
                    Text(
                        text = streak.toString(),
                        style = Type.nightMetric,
                    )
                    Text(
                        text = "天",
                        style = Type.uiStrong.copy(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = Palette.text3,
                        ),
                    )
                }

                Spacer(Modifier.height(22.dp))
                ProfileHeatmap(checkIn = checkIn)

                Spacer(Modifier.height(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StatTile(
                            value = totalHours,
                            label = "小时",
                            valueColor = Palette.text1,
                            modifier = Modifier.weight(1f),
                        )
                        StatTile(
                            value = totalRounds.toString(),
                            label = "回合",
                            valueColor = Palette.text1,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StatTile(
                            value = avgPronunciation,
                            label = "平均发音",
                            valueColor = Palette.pink,
                            modifier = Modifier.weight(1f),
                        )
                        StatTile(
                            value = masteredCount.toString(),
                            label = "主动语块",
                            valueColor = Palette.lime,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))
                CreditsBanner(
                    signedIn = settings.hosted.signedIn,
                    credits = settings.hosted.credits,
                    estimatedMinutes = settings.hosted.estimatedMinutes,
                    billing = billing,
                    onTopup = onOpenTopup,
                    onLogin = onOpenLogin,
                )

                Spacer(Modifier.height(14.dp))
                ProfileNavRow(
                    icon = FluentIcons.Settings,
                    label = "设置",
                    value = null,
                    onClick = onOpenSettings,
                )
                ProfileNavRow(
                    icon = FluentIcons.Brain,
                    label = "全局记忆",
                    value = memoryLabel,
                    onClick = onOpenMemory,
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ProfileHeatmap(checkIn: CheckInWeeks) {
    var picked by remember(checkIn) { mutableStateOf<Pair<Int, Int>?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val cols = CheckInWeeks.Columns
            val rows = CheckInWeeks.Rows
            val gap = 3.dp
            val cell = ((maxWidth - gap * (cols - 1)) / cols).coerceAtLeast(4.dp)
            val totalHeight = cell * rows + gap * (rows - 1)

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(totalHeight)
                    .pointerInput(checkIn, cell) {
                        detectTapGestures { at ->
                            val step = (cell + gap).toPx()
                            val col = (at.x / step).toInt()
                            val row = (at.y / step).toInt()
                            if (col in checkIn.weeks.indices && row in checkIn.weeks[col].indices) {
                                picked = if (picked == col to row) null else col to row
                            }
                        }
                    },
            ) {
                val step = (cell + gap).toPx()
                val side = cell.toPx()
                val corner = CornerRadius(2.5.dp.toPx())
                checkIn.weeks.forEachIndexed { col, days ->
                    days.forEachIndexed { row, day ->
                        drawRoundRect(
                            color = Palette.heat[day.level.ordinal],
                            topLeft = Offset(col * step, row * step),
                            size = Size(side, side),
                            cornerRadius = corner,
                        )
                    }
                }
                picked?.let { (col, row) ->
                    val ring = 1.5.dp.toPx()
                    drawRoundRect(
                        color = Palette.text1,
                        topLeft = Offset(col * step - ring / 2f, row * step - ring / 2f),
                        size = Size(side + ring, side + ring),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                        style = Stroke(width = ring),
                    )
                }
            }
        }

        picked?.let { (col, row) ->
            val day = checkIn.weeks.getOrNull(col)?.getOrNull(row)
            if (day != null) {
                Text(
                    text = day.readout(),
                    style = Type.mono.copy(color = Palette.text2),
                )
            }
        }
    }
}

@Composable
private fun StatTile(
    value: String,
    label: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(Palette.s1)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = value,
            style = Type.nightMetric.copy(
                fontSize = 28.sp,
                lineHeight = 34.sp,
                letterSpacing = (-0.56).sp,
                fontWeight = FontWeight.Bold,
                color = valueColor,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = label,
            style = Type.nightLabel.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = Palette.text3,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun CreditsBanner(
    signedIn: Boolean,
    credits: Long,
    estimatedMinutes: Long,
    billing: HostedBillingState,
    onTopup: () -> Unit,
    onLogin: () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    val activeSub = billing.subscription?.takeIf { it.isLive }
    val activeAuto = billing.autoRenewal?.takeIf { it.isActive }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Palette.lime.copy(alpha = 0.08f))
            .border(1.dp, Palette.lime.copy(alpha = 0.40f), shape)
            .padding(start = 18.dp, top = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (signedIn) {
                    Text(
                        text = formatNightCredits(credits),
                        style = Type.nightMetric.copy(
                            fontSize = 26.sp,
                            lineHeight = 32.sp,
                            letterSpacing = (-0.52).sp,
                            fontWeight = FontWeight.Bold,
                            color = Palette.lime,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Credits · ≈ $estimatedMinutes 分钟",
                        style = Type.nightLabel.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Palette.text3,
                        ),
                        maxLines = 1,
                    )
                } else {
                    Text(
                        text = "Voca 账号",
                        style = Type.nightHeading.copy(fontSize = 18.sp, color = Palette.text1),
                        maxLines = 1,
                    )
                    Text(
                        text = "未登录",
                        style = Type.nightLabel.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Palette.text3,
                        ),
                        maxLines = 1,
                    )
                }
            }
            NightButton(
                label = if (signedIn) "充值" else "登录",
                onClick = if (signedIn) onTopup else onLogin,
                kind = NightButtonKind.Primary,
                size = NightButtonSize.M,
            )
        }
        if (signedIn && (activeSub != null || activeAuto != null)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (activeSub != null) {
                    val subLabel = buildString {
                        append(activeSub.planName.ifBlank { "连续月卡" })
                        if (activeSub.cancelAtPeriodEnd) {
                            append(" · 待取消")
                        } else if (activeSub.currentPeriodEndSec > 0L) {
                            append(" · ")
                            append(formatShortMonthDay(activeSub.currentPeriodEndSec))
                            append(" 续费")
                        }
                    }
                    NightPill(
                        label = subLabel,
                        fill = Palette.s2,
                        contentColor = if (activeSub.cancelAtPeriodEnd) Palette.amber else Palette.lime,
                        height = 24.dp,
                        horizontalPadding = 10.dp,
                        textStyle = Type.badge,
                        onClick = onTopup,
                    )
                }
                if (activeAuto != null) {
                    NightPill(
                        label = "≤ ${activeAuto.triggerCredits} 续 ¥${activeAuto.priceYuan.removeSuffix(".00")}",
                        fill = Palette.s2,
                        contentColor = Palette.lavender,
                        height = 24.dp,
                        horizontalPadding = 10.dp,
                        textStyle = Type.badge,
                        onClick = onTopup,
                    )
                }
            }
        }
    }
}

internal fun formatShortMonthDay(epochSec: Long): String {
    if (epochSec <= 0L) return ""
    val date = Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault()).toLocalDate()
    return String.format(Locale.US, "%02d/%02d", date.monthValue, date.dayOfMonth)
}

@Composable
private fun ProfileNavRow(
    icon: ImageVector,
    label: String,
    value: String?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(Palette.s3),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Palette.text2,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            text = label,
            style = Type.uiStrong.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
            )
        }
        Icon(
            imageVector = FluentIcons.ChevR,
            contentDescription = null,
            tint = Palette.text4,
            modifier = Modifier.size(18.dp),
        )
    }
}

/** 格式化全局记忆更新时间：当日写「今天 HH:mm」，昨日写「昨天 HH:mm」，更早写月日，未写过返回「默认」。 */
fun formatMemoryTimestamp(
    updatedAtMs: Long,
    nowMs: Long = System.currentTimeMillis(),
): String {
    if (updatedAtMs <= 0L) return "默认"
    val zone = ZoneId.systemDefault()
    val updated = Instant.ofEpochMilli(updatedAtMs).atZone(zone)
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val date = updated.toLocalDate()
    val hhmm = String.format(Locale.US, "%02d:%02d", updated.hour, updated.minute)
    return when (date) {
        today -> "今天 $hhmm"
        today.minusDays(1) -> "昨天 $hhmm"
        else -> "${date.monthValue} 月 ${date.dayOfMonth} 日"
    }
}

internal fun formatNightCredits(credits: Long): String =
    NumberFormat.getIntegerInstance(Locale.US).format(credits.coerceAtLeast(0L))
