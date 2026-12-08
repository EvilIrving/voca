package com.voca.speaker.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.voca.speaker.domain.AnalysisStatus
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.Turn
import com.voca.speaker.ui.component.NightScoreChip
import com.voca.speaker.ui.component.Pressable
import com.voca.speaker.ui.component.ScoreChipKind
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette

/** 动作条的六枚，顺序与核心交互保持一致。 */
enum class MessageCommand { Speak, Translate, Save, Copy, Retry, Delete }

/** 一枚动作：图形、无障碍读出来的动作词，以及能不能点。 */
data class MessageAction(
    val command: MessageCommand,
    val icon: ImageVector,
    val label: String,
    val enabled: Boolean = true,
)

/**
 * 生成动作条要读到的那点状态，全部从这一轮自己身上取。
 * [retryable] 由调用方按同一轮里用户那句的分析状态算出，重新分析只在还有东西可评时亮起。
 */
data class MessageActionsState(
    val text: String = "",
    val saved: Boolean = false,
    val expanded: Boolean = false,
    val translating: Boolean = false,
    val retryable: Boolean = false,
)

/**
 * 六枚常驻：译文展开时换词，翻译还没回来或没有正文时压到四成，
 * 重新分析跟着 [MessageActionsState.retryable] 亮灭。顺序保持不变，不随状态增减。
 */
fun messageActions(state: MessageActionsState): List<MessageAction> = listOf(
    MessageAction(MessageCommand.Speak, FluentIcons.Speaker, "朗读"),
    MessageAction(
        command = MessageCommand.Translate,
        icon = FluentIcons.Translate,
        label = if (state.expanded) "收起译文" else "翻译",
        enabled = state.text.isNotBlank() && !state.translating,
    ),
    MessageAction(
        command = MessageCommand.Save,
        icon = FluentIcons.Bookmark,
        label = if (state.saved) "取消收藏" else "收进生词本",
    ),
    MessageAction(
        command = MessageCommand.Copy,
        icon = FluentIcons.Copy,
        label = "复制原文",
        enabled = state.text.isNotBlank(),
    ),
    MessageAction(
        command = MessageCommand.Retry,
        icon = FluentIcons.Sync,
        label = "重新分析",
        enabled = state.retryable,
    ),
    MessageAction(MessageCommand.Delete, FluentIcons.Delete, "删除"),
)

/**
 * 重试落在同一轮里用户那句上：有评测对象的是用户说的话，助手那句没有发音与语法可评。
 * 只认紧挨在助手那句前面的一位，隔了别的轮就不算同一轮：那一轮被整条删掉时
 * 更早的用户句不是这句的提问者，重试过去会评错人。
 */
internal fun retryTargetOf(turns: List<Turn>, echoTurnId: String): String? {
    val index = turns.indexOfLast { it.id == echoTurnId }
    if (index <= 0) return null
    val user = turns[index - 1].takeIf { it.speaker == Speaker.User } ?: return null
    val needs = user.analysis == AnalysisStatus.Failed || user.analysis == AnalysisStatus.None
    return user.id.takeIf { needs }
}

/** 复制只取正文：译文是正文下面那一行辅助，贴出去要的是能直接用的话。 */
internal fun copiedText(turn: Turn): String = turn.text

object MessageActionsSpec {
    /** 夜光动作条：32dp 圆形图标钮，17dp 图形，6dp 间距。 */
    val Button = 32.dp
    val Icon = 17.dp
    val Gap = 6.dp
    val Radius = 16.dp

    /** 动作条与气泡之间的垂直呼吸距离。 */
    val BubbleGap = 6.dp
}

/**
 * 陪练气泡下方常驻动作条：32dp 夜光圆钮，朗读态青柠微光高亮；
 * 若本轮有可收语块，右侧顺势跟上青柠浅底的 `+ chunk` 芯片供单点入库。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessageActionBar(
    actions: List<MessageAction>,
    onPick: (MessageCommand) -> Unit,
    modifier: Modifier = Modifier,
    reading: Boolean = false,
    saved: Boolean = false,
    chunks: List<String> = emptyList(),
    onQuickSaveChunk: ((String) -> Unit)? = null,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(MessageActionsSpec.Gap),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        actions.forEach { action ->
            val activeSpeak = action.command == MessageCommand.Speak && reading
            val activeSave = action.command == MessageCommand.Save && saved
            val highlighted = activeSpeak || activeSave
            val restingFill = if (highlighted) Palette.limeTint else Color.Transparent
            val tint = when {
                highlighted -> Palette.lime
                action.command == MessageCommand.Delete -> Palette.text4
                else -> Palette.text3
            }
            Pressable(
                modifier = Modifier.size(MessageActionsSpec.Button),
                shape = CircleShape,
                resting = restingFill,
                enabled = action.enabled,
                contentDescription = action.label,
                onClick = { onPick(action.command) },
            ) {
                Icon(
                    imageVector = action.icon,
                    contentDescription = null,
                    modifier = Modifier.size(MessageActionsSpec.Icon),
                    tint = tint,
                )
            }
        }
        if (onQuickSaveChunk != null) {
            chunks.forEach { chunk ->
                NightScoreChip(
                    kind = ScoreChipKind.Chunk,
                    label = chunk,
                    onClick = { onQuickSaveChunk(chunk) },
                )
            }
        }
    }
}
