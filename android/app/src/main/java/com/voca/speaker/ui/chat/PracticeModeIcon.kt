package com.voca.speaker.ui.chat

import androidx.compose.ui.graphics.vector.ImageVector
import com.voca.designsystem.icon.FluentIcons
import com.voca.speaker.domain.PracticeMode

/** 练习模式图标映射；颜色统一从 [PracticeMode.tone] 经皮肤令牌取得。 */
internal fun practiceModeIcon(mode: PracticeMode): ImageVector = when (mode) {
    PracticeMode.Free -> FluentIcons.Chats
    PracticeMode.ChunkDrill -> FluentIcons.Target
    PracticeMode.BlindRecall -> FluentIcons.Flash
    PracticeMode.Diagnostic -> FluentIcons.Scan
    PracticeMode.Ielts -> FluentIcons.Ielts
    PracticeMode.ScriptPause -> FluentIcons.Clip
}
