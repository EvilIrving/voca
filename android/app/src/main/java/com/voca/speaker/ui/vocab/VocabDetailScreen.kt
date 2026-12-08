package com.voca.speaker.ui.vocab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.domain.VocabMastery
import com.voca.speaker.domain.entryType
import com.voca.speaker.ui.component.NightAmbientCanvas
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightCard
import com.voca.speaker.ui.component.NightIconButton
import com.voca.speaker.ui.component.NightIconButtonKind
import com.voca.speaker.ui.component.NightMasteryBars
import com.voca.speaker.ui.component.NightTopBar
import com.voca.speaker.ui.component.NightTopBarKind
import com.voca.speaker.ui.component.nightGlow
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun VocabDetailScreen(
    card: VocabCard,
    onDismiss: () -> Unit,
    onSpeak: (VocabCard) -> Unit,
    onPracticeChunk: (VocabCard) -> Unit,
    onDelete: (VocabCard) -> Unit,
) {
    val dateLabel = remember(card.lastSeenAt) { formatMonthDay(card.lastSeenAt) }
    val sourceMeta = remember(card.register, dateLabel) {
        listOf(card.register.trim(), dateLabel)
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
            .ifEmpty { card.entryType.label }
    }
    val wordFontSize = if (card.word.length <= 16) 52.sp else 44.sp
    val wordLineHeight = if (card.word.length <= 16) 52.sp else 46.sp
    val wordLetterSpacing = if (card.word.length <= 16) (-1.04).sp else (-0.88).sp

    NightAmbientCanvas(
        topGlowColor = Palette.lime,
        topGlowAlpha = 0.18f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .navigationBarsPadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Back,
                title = "",
                onLeadingClick = onDismiss,
                trailingIcon = FluentIcons.Delete,
                trailingDescription = "删除语块",
                onTrailingClick = {
                    onDelete(card)
                    onDismiss()
                },
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.screen),
            ) {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = card.word,
                    style = Type.nightDisplay.copy(
                        fontSize = wordFontSize,
                        lineHeight = wordLineHeight,
                        letterSpacing = wordLetterSpacing,
                        fontWeight = FontWeight.ExtraBold,
                        color = Palette.text1,
                    ),
                )

                Spacer(Modifier.height(20.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NightIconButton(
                        icon = FluentIcons.Speaker,
                        contentDescription = "朗读",
                        kind = NightIconButtonKind.Solid,
                        size = 46.dp,
                        iconSize = 20.dp,
                        tintOverride = Palette.bg,
                        fillOverride = Palette.lime,
                        onClick = { onSpeak(card) },
                        modifier = Modifier.nightGlow(Palette.lime, alpha = 0.45f, radius = 18.dp),
                    )
                    if (card.phonetic.isNotBlank()) {
                        Text(
                            text = card.phonetic,
                            style = Type.mono.copy(
                                fontSize = 16.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Medium,
                                color = Palette.text2,
                            ),
                        )
                    }
                }

                Spacer(Modifier.height(24.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NightMasteryBars(mastery = card.mastery)
                    Text(
                        text = "${card.mastery.label} · ${card.repeats} 次",
                        style = Type.nightBody.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Medium,
                            color = Palette.text2,
                        ),
                    )
                }

                if (card.meaning.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = card.meaning,
                        style = Type.nightChat.copy(
                            fontSize = 16.sp,
                            lineHeight = 23.sp,
                            fontWeight = FontWeight.Medium,
                            color = Palette.text2,
                        ),
                    )
                }

                if (card.example.isNotBlank()) {
                    Spacer(Modifier.height(14.dp))
                    NightCard(
                        radius = 22.dp,
                        padding = 16.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = sourceMeta,
                            style = Type.sectionLabel,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = nightHighlighted(
                                text = card.example,
                                highlight = card.highlight.ifBlank { card.word },
                                weight = FontWeight.Bold,
                            ),
                            style = Type.nightChat.copy(
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                fontWeight = FontWeight.Medium,
                                color = Palette.text1,
                            ),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                NightCard(
                    radius = 22.dp,
                    padding = 16.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val stageColor = when (card.mastery) {
                        VocabMastery.New -> Palette.violet
                        VocabMastery.Prompted -> Palette.lavender
                        VocabMastery.Mastered -> Palette.lime
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        MasteryTimelineRow(
                            dotColor = Palette.violet,
                            label = "已收录",
                            status = card.register.ifBlank { card.entryType.label },
                        )
                        MasteryTimelineRow(
                            dotColor = Palette.lavender,
                            label = "复现 ${card.repeats} 次",
                            status = dateLabel.ifEmpty { "待复习" },
                        )
                        MasteryTimelineRow(
                            dotColor = stageColor,
                            label = "当前阶段",
                            status = card.mastery.label,
                        )
                    }
                }

                Spacer(Modifier.height(20.dp))
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.screen, vertical = 16.dp),
            ) {
                NightButton(
                    label = "练这个 · 语块特训",
                    kind = NightButtonKind.Coach,
                    size = NightButtonSize.L,
                    onClick = { onPracticeChunk(card) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun MasteryTimelineRow(
    dotColor: Color,
    label: String,
    status: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .nightGlow(dotColor, alpha = 0.60f, radius = 6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = label,
            style = Type.nightBody.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = Palette.text3,
            ),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = status,
            style = Type.nightLabel.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = dotColor,
            ),
        )
    }
}

private fun formatMonthDay(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return SimpleDateFormat("M 月 d 日", Locale.CHINA).format(Date(epochMs))
}
