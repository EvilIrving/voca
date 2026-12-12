package com.voca.speaker.ui.vocab

import com.voca.designsystem.*
import com.voca.designsystem.icon.FluentIcons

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

    AmbientBackdrop(
        topGlowColor = VocaTheme.colors.you,
        topGlowAlpha = 0.18f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .navigationBarsPadding(),
        ) {
            VocaTopBar(
                kind = VocaTopBarKind.Back,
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
                    .padding(horizontal = VocaTheme.space.edge),
            ) {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = card.word,
                    style = VocaTheme.type.display.copy(
                        fontSize = wordFontSize,
                        lineHeight = wordLineHeight,
                        letterSpacing = wordLetterSpacing,
                        fontWeight = FontWeight.Bold,
                        color = VocaTheme.colors.text1,
                    ),
                )

                Spacer(Modifier.height(20.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VocaIconButton(
                        icon = FluentIcons.Speaker,
                        contentDescription = "朗读",
                        kind = VocaIconButtonKind.Solid,
                        size = 46.dp,
                        iconSize = 20.dp,
                        tintOverride = VocaTheme.colors.canvas,
                        fillOverride = VocaTheme.colors.you,
                        onClick = { onSpeak(card) },
                        modifier = Modifier.elevate(VocaTheme.colors.you, alpha = 0.45f, radius = 18.dp),
                    )
                    if (card.phonetic.isNotBlank()) {
                        Text(
                            text = card.phonetic,
                            style = VocaTheme.type.ipa.copy(
                                fontSize = 16.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Medium,
                                color = VocaTheme.colors.text2,
                            ),
                        )
                    }
                }

                Spacer(Modifier.height(24.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VocaMasteryBars(lit = card.mastery.ordinal + 1)
                    Text(
                        text = "${card.mastery.label} · ${card.repeats} 次",
                        style = VocaTheme.type.body.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Medium,
                            color = VocaTheme.colors.text2,
                        ),
                    )
                }

                if (card.meaning.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = card.meaning,
                        style = VocaTheme.type.chatCn.copy(
                            fontSize = 16.sp,
                            lineHeight = 25.sp,
                            color = VocaTheme.colors.text2,
                        ),
                    )
                }

                if (card.example.isNotBlank()) {
                    Spacer(Modifier.height(14.dp))
                    VocaCard(
                        shape = VocaTheme.shapes.bubble,
                        padding = 16.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = sourceMeta,
                            style = VocaTheme.type.sectionLabel,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = vocaHighlighted(
                                text = card.example,
                                highlight = card.highlight.ifBlank { card.word },
                                weight = FontWeight.SemiBold,
                            ),
                            style = VocaTheme.type.chat.copy(
                                fontSize = 15.sp,
                                lineHeight = 24.sp,
                                color = VocaTheme.colors.text1,
                            ),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                VocaCard(
                    shape = VocaTheme.shapes.bubble,
                    padding = 16.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val stageColor = when (card.mastery) {
                        VocabMastery.New -> VocaTheme.colors.coachAccent
                        VocabMastery.Prompted -> VocaTheme.colors.grammar
                        VocabMastery.Mastered -> VocaTheme.colors.you
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        MasteryTimelineRow(
                            dotColor = VocaTheme.colors.coachAccent,
                            label = "已收录",
                            status = card.register.ifBlank { card.entryType.label },
                        )
                        MasteryTimelineRow(
                            dotColor = VocaTheme.colors.grammar,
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
                    .padding(horizontal = VocaTheme.space.edge, vertical = 16.dp),
            ) {
                VocaButton(
                    label = "练这个 · 语块特训",
                    kind = VocaButtonKind.Coach,
                    size = VocaButtonSize.L,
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
                .elevate(dotColor, alpha = 0.60f, radius = 6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = label,
            style = VocaTheme.type.body.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = VocaTheme.colors.text3,
            ),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = status,
            style = VocaTheme.type.label.copy(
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
