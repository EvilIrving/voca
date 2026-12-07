package com.voca.speaker.ui.review

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.domain.DiffMark
import com.voca.speaker.domain.DiffSpan
import com.voca.speaker.domain.PronunciationReview
import com.voca.speaker.domain.Register
import com.voca.speaker.domain.ShadowState
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.diffSentence
import com.voca.speaker.ui.component.FloatingPanel
import com.voca.speaker.ui.component.VocaIconButton
import com.voca.speaker.ui.component.Pressable
import com.voca.speaker.ui.component.SectionLabel
import com.voca.speaker.ui.component.SoftCard
import com.voca.speaker.ui.component.WordChip
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type

/** 抽屉外面那层遮罩：十八百分比的黑，压暗纸面但不吞掉下面的字。 */
private val Scrim = Color(0x2E141413)

/** 逐词差异的两套样式：原句改动词以警示红配删除线标出，改写句对应词以鼠尾草中粗标出，与上方语法分色呼应。 */
private val OriginalChangedSpan = SpanStyle(
    color = Palette.danger,
    textDecoration = TextDecoration.LineThrough,
)
private val RewriteChangedSpan = SpanStyle(
    color = Palette.olive,
    fontWeight = FontWeight.Medium,
)

@Composable
fun ReviewSheet(
    turn: Turn,
    onDismiss: () -> Unit,
    onSaveToVocab: () -> Unit,
    onContinue: () -> Unit,
    onReplay: () -> Unit = {},
    onSpeak: (String) -> Unit = {},
    shadowState: ShadowState = ShadowState.Idle,
    onStartShadow: (String) -> Unit = {},
    onStopShadow: () -> Unit = {},
    onCancelShadow: () -> Unit = {},
) {
    val review = turn.review ?: return
    DisposableEffect(turn.id) {
        onDispose { onCancelShadow() }
    }
    var register by remember(turn.id) { mutableStateOf(Register.Idiomatic) }
    val rewrite = review.rewrites.firstOrNull { it.register == register } ?: review.rewrites.firstOrNull()
    val diff = remember(review.original, rewrite?.text) {
        rewrite?.text?.let { diffSentence(review.original, it) }
    }
    val originalText = remember(diff, review.original) {
        if (diff != null && diff.hasDiff) diffAnnotated(diff.original, OriginalChangedSpan)
        else AnnotatedString(review.original)
    }
    val rewriteText = remember(diff, rewrite?.text) {
        val text = rewrite?.text.orEmpty()
        if (diff != null && diff.hasDiff) diffAnnotated(diff.rewrite, RewriteChangedSpan)
        else AnnotatedString(text)
    }
    val grammarNote = review.grammar.note.trim()
    // 高度由内容撑开，短的一轮就矮、按钮贴着底；长到屏高九成就停住，多的部分在抽屉里滚动。
    val maxSheetHeight = LocalConfiguration.current.screenHeightDp.dp * 0.9f

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        // 遮罩只接住划过纸面外的点击，底色保持不变，也没有按压反馈。
        Pressable(
            modifier = Modifier.fillMaxSize(),
            resting = Scrim,
            pressing = Scrim,
            onClick = onDismiss,
        ) {}
        FloatingPanel(
            shape = RoundedCornerShape(topStart = Radius.sheet, topEnd = Radius.sheet),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.screen),
            ) {
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("本轮评测", style = Type.display, modifier = Modifier.weight(1f))
                    VocaIconButton(
                        icon = FluentIcons.Dismiss,
                        contentDescription = "关闭",
                        onClick = onDismiss,
                    )
                }
                Spacer(Modifier.height(14.dp))
                SoftCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlayDot(onReplay)
                        Spacer(Modifier.width(Spacing.block))
                        Text(
                            text = originalText,
                            style = Type.prose,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Spacer(Modifier.height(20.dp))
                ScoreRow(
                    pronunciation = review.pronunciation?.let { it.score to it.note },
                    grammarScore = review.grammar.score,
                )
                if (grammarNote.isNotEmpty()) {
                    // 语法讲解不限字数，离开半宽分数列放到通栏淡绿底卡上，保证长段落读起来不局促。
                    Spacer(Modifier.height(14.dp))
                    SoftCard(
                        color = Palette.oliveTint,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = grammarNote,
                            style = Type.promptProse,
                        )
                    }
                }

                review.pronunciation?.let { pronunciation ->
                    val issue = pronunciation.phonemes.firstOrNull()
                    if (issue != null) {
                        Spacer(Modifier.height(22.dp))
                        SectionLabel(FluentIcons.Mic, "音素建议")
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WordChip("${issue.word}  ${issue.phonetic}")
                            Spacer(Modifier.width(Spacing.block))
                            Text(issue.note, style = Type.caption, modifier = Modifier.weight(1f))
                        }
                    }
                }

                if (rewrite != null) {
                    Spacer(Modifier.height(22.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Register.entries.forEach { entry ->
                            RegisterTab(
                                label = entry.label,
                                selected = entry == register,
                                onClick = {
                                    if (register != entry) {
                                        onCancelShadow()
                                        register = entry
                                    }
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    val shadowRecording = shadowState is ShadowState.Recording && shadowState.targetText == rewrite.text
                    val shadowAssessing = shadowState is ShadowState.Assessing && shadowState.targetText == rewrite.text
                    val shadowResult = (shadowState as? ShadowState.Result)
                        ?.takeIf { it.targetText == rewrite.text }
                        ?.review
                    SoftCard(modifier = Modifier.fillMaxWidth()) {
                        Column {
                            Text(rewriteText, style = Type.prose)
                            Spacer(Modifier.height(4.dp))
                            Text(rewrite.gloss, style = Type.caption)
                            Spacer(Modifier.height(10.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(Spacing.block),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                // 朗读键压在 tint 的改写卡上，底色的台阶在这里落到 hair，按下才看得出来。
                                Pressable(
                                    modifier = Modifier.size(28.dp),
                                    shape = RoundedCornerShape(Radius.chip),
                                    pressing = Palette.hair,
                                    onClick = { onSpeak(rewrite.text) },
                                ) {
                                    Icon(
                                        FluentIcons.Speaker,
                                        contentDescription = "朗读改写",
                                        modifier = Modifier.size(18.dp),
                                        tint = Palette.ink3,
                                    )
                                }
                                ShadowPill(
                                    recording = shadowRecording,
                                    assessing = shadowAssessing,
                                    onClick = {
                                        if (shadowRecording) onStopShadow() else onStartShadow(rewrite.text)
                                    },
                                )
                            }
                            if (shadowResult != null) {
                                Spacer(Modifier.height(10.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .background(Palette.hairSoft),
                                )
                                Spacer(Modifier.height(10.dp))
                                ShadowResultBlock(shadowResult)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(22.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.block),
                ) {
                    OutlinedAction(
                        label = "继续对话",
                        onClick = onContinue,
                    )
                    OutlinedAction(
                        label = "收进生词本",
                        primary = true,
                        onClick = onSaveToVocab,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ShadowPill(
    recording: Boolean,
    assessing: Boolean,
    onClick: () -> Unit,
) {
    val label = when {
        recording -> "停止"
        assessing -> "评测中"
        else -> "跟读"
    }
    val resting = when {
        recording -> Palette.clay
        assessing -> Palette.hair
        else -> Palette.card
    }
    val contentColor = when {
        recording -> Color.White
        assessing -> Palette.ink3
        else -> Palette.ink2
    }
    Pressable(
        shape = RoundedCornerShape(Radius.pill),
        resting = resting,
        pressing = if (recording) Palette.clayDeep else Palette.hair,
        border = if (recording || assessing) null else BorderStroke(1.dp, Palette.hairSoft),
        enabled = !assessing,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                FluentIcons.Mic,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = contentColor,
            )
            Text(
                text = label,
                style = Type.caption.copy(color = contentColor, fontWeight = FontWeight.Medium),
            )
        }
    }
}

@Composable
private fun ShadowResultBlock(review: PronunciationReview) {
    val scoreColor = when {
        review.score >= 85 -> Palette.olive
        review.score >= 70 -> Palette.clayDeep
        else -> Palette.danger
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "${review.score} 分",
                style = Type.mono.copy(color = scoreColor, fontWeight = FontWeight.Medium),
            )
            if (review.note.isNotBlank()) {
                Text(text = review.note, style = Type.caption)
            }
        }
        val issue = review.phonemes.firstOrNull()
        if (issue != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WordChip("${issue.word}  ${issue.phonetic}")
                Spacer(Modifier.width(Spacing.block))
                Text(issue.note, style = Type.caption, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun PlayDot(onClick: () -> Unit) {
    Pressable(
        modifier = Modifier.size(32.dp),
        shape = CircleShape,
        border = BorderStroke(1.dp, Palette.hairStrong),
        onClick = onClick,
    ) {
        Icon(
            FluentIcons.Play,
            contentDescription = "复听原文",
            modifier = Modifier.size(12.dp),
            tint = Palette.ink,
        )
    }
}

@Composable
private fun ScoreRow(pronunciation: Pair<Int, String>?, grammarScore: Int) {
    Row(modifier = Modifier.fillMaxWidth()) {
        if (pronunciation != null) {
            ScoreColumn(
                label = "发音",
                score = pronunciation.first,
                note = pronunciation.second,
                color = Palette.clayDeep,
                modifier = Modifier.weight(1f),
            )
        }
        ScoreColumn(
            label = "语法",
            score = grammarScore,
            note = "",
            color = Palette.olive,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ScoreColumn(
    label: String,
    score: Int,
    note: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(label, style = Type.caption)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text("$score", style = Type.prose.copy(fontSize = 27.sp, lineHeight = 30.sp, color = color))
            Spacer(Modifier.width(4.dp))
            Text("分", style = Type.caption, modifier = Modifier.padding(bottom = 5.dp))
        }
        if (note.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(note, style = Type.caption)
        }
    }
}

private fun diffAnnotated(spans: List<DiffSpan>, changedStyle: SpanStyle): AnnotatedString =
    buildAnnotatedString {
        spans.forEach { span ->
            if (span.mark == DiffMark.Changed) {
                withStyle(changedStyle) { append(span.text) }
            } else {
                append(span.text)
            }
        }
    }

@Composable
private fun RegisterTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Pressable(
        shape = RoundedCornerShape(Radius.pill),
        resting = if (selected) Palette.clay else Palette.card,
        border = if (selected) null else BorderStroke(1.dp, Palette.hairSoft),
        onClick = onClick,
    ) {
        Text(
            text = label,
            style = Type.caption.copy(color = if (selected) Color.White else Palette.ink3),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun OutlinedAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
) {
    Pressable(
        modifier = modifier,
        shape = RoundedCornerShape(Radius.pill),
        resting = if (primary) Palette.clay else Palette.card,
        border = if (primary) null else BorderStroke(1.dp, Palette.hairSoft),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .then(if (primary) Modifier.fillMaxWidth() else Modifier)
                .padding(horizontal = 18.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = Type.uiStrong.copy(color = if (primary) Color.White else Palette.ink2),
            )
        }
    }
}
