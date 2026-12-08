package com.voca.speaker.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.voca.speaker.domain.PracticeMode
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type

/** 禁用的元素不另加灰，只把内容降到四成，底色与描边都保持原样。 */
private const val DisabledAlpha = 0.4f

/**
 * 按压底色的唯一一份定义：卡片与透明底转 s2（tint），浅底加深一档，实底压暗，
 * s2 再按下去落到分割线层。涟漪、按压阴影、缩放三样一律不用。
 */
fun pressedTone(resting: Color): Color = when (resting) {
    Palette.clay -> Palette.clayDeep
    Palette.clayTint -> Palette.clayTintPressed
    Palette.tint -> Palette.hair
    Palette.s3 -> Palette.line
    Palette.danger -> Color(0xFFD9464B)
    Palette.lavender -> Color(0xFFB39FF0)
    else -> Palette.tint
}

/**
 * 全仓唯一一套按压反馈：按下只换一层底色，底色由静息色按 [pressedTone] 推出来，调用点不用各挑一次。
 * 按压态只在绘制阶段读，不触发重组；点击语义关掉涟漪，由 [VocaTheme] 那边统一掐断。
 * 禁用时底色与描边不动，内容降到四成透明度，可点语义一并撤掉。
 */
@Composable
fun Pressable(
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    resting: Color = Color.Transparent,
    pressing: Color = pressedTone(resting),
    border: BorderStroke? = null,
    enabled: Boolean = true,
    contentDescription: String? = null,
    contentAlignment: Alignment = Alignment.Center,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val held = interaction.collectIsPressedAsState()
    Box(
        modifier = modifier
            .clip(shape)
            .then(if (border != null) Modifier.border(border, shape) else Modifier)
            .drawBehind { drawRect(if (held.value) pressing else resting) }
            .then(
                if (onLongClick == null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = enabled,
                        onClick = onClick,
                    )
                } else {
                    // 长按走同一套：底色照旧由按压态换，读数给无障碍标签，涟漪一样不出现。
                    Modifier.combinedClickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = enabled,
                        onLongClickLabel = longClickLabel,
                        onLongClick = onLongClick,
                        onClick = onClick,
                    )
                },
            )
            .then(
                if (contentDescription == null) Modifier
                else Modifier.semantics { this.contentDescription = contentDescription },
            ),
        contentAlignment = contentAlignment,
    ) {
        Box(Modifier.then(if (enabled) Modifier else Modifier.alpha(DisabledAlpha))) { content() }
    }
}

@Composable
fun VocaIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    iconSize: Dp = 20.dp,
    enabled: Boolean = true,
    tint: Color = Palette.text2,
    container: Color = Color.Transparent,
    borderColor: Color? = null,
) {
    Pressable(
        modifier = modifier.size(size),
        shape = CircleShape,
        resting = container,
        border = borderColor?.let { BorderStroke(1.dp, it) },
        enabled = enabled,
        onClick = onClick,
    ) {
        Icon(icon, contentDescription, modifier = Modifier.size(iconSize), tint = tint)
    }
}

@Composable
fun SectionLabel(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = Palette.text3)
        Spacer(Modifier.width(Spacing.iconText))
        Text(text, style = Type.nightLabel.copy(color = Palette.text3))
    }
}

@Composable
fun SoftCard(
    modifier: Modifier = Modifier,
    color: Color = Palette.s1,
    radius: Dp = Radius.card,
    content: @Composable () -> Unit,
) {
    Surface(
        color = color,
        shape = RoundedCornerShape(radius),
        border = BorderStroke(1.dp, Palette.strokeSubtle),
        modifier = modifier,
    ) {
        Box(Modifier.padding(14.dp)) { content() }
    }
}

@Composable
fun FlagChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Pressable(
        shape = RoundedCornerShape(Radius.pill),
        resting = if (selected) Palette.lime else Palette.s1,
        border = if (selected) null else BorderStroke(1.dp, Palette.strokeSoft),
        onClick = onClick,
    ) {
        Text(
            text = label,
            style = Type.nightLabel.copy(
                color = if (selected) Palette.bg else Palette.text2,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            ),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

fun highlighted(text: String, highlight: String): AnnotatedString = buildAnnotatedString {
    val start = text.indexOf(highlight, ignoreCase = true)
    if (start < 0) {
        append(text)
        return@buildAnnotatedString
    }
    append(text.substring(0, start))
    withStyle(SpanStyle(color = Palette.lime, fontWeight = FontWeight.SemiBold)) {
        append(text.substring(start, start + highlight.length))
    }
    append(text.substring(start + highlight.length))
}

// 浮层阴影：夜光深底向外柔和扩散，高度与颜色集中收敛在此处。
private val FloatingShadow = Shadow(
    radius = 16.dp,
    color = Palette.shade,
    offset = DpOffset(0.dp, 4.dp),
)

/** 阴影向外铺开的距离。弹窗的窗口会把越界的绘制裁掉，Pop 里的浮层要先用它让出这块。 */
val FloatingShadowInset = FloatingShadow.radius + FloatingShadow.offset.y

/**
 * 浮层的统一外壳：深灰浮层底、给定圆角、柔和暗影与 8% 细描边。
 * 半屏面板与下拉菜单都走它；页面内的卡片、气泡、列表行一律不投影。
 */
@Composable
fun FloatingPanel(
    shape: Shape,
    modifier: Modifier = Modifier,
    color: Color = Palette.s2,
    content: @Composable () -> Unit,
) {
    Surface(
        color = color,
        shape = shape,
        border = BorderStroke(1.dp, Palette.strokeSoft),
        modifier = modifier.dropShadow(shape, FloatingShadow),
        content = content,
    )
}

/** 六种练习模式的唯一视觉映射：空舞台玩法卡、会话抽屉与新会话面板共用，避免各处重复分支。 */
internal fun practiceModeVisual(mode: PracticeMode): Pair<ImageVector, Color> = when (mode) {
    PracticeMode.Free -> FluentIcons.Chats to Palette.lime
    PracticeMode.ChunkDrill -> FluentIcons.Target to Palette.lavender
    PracticeMode.BlindRecall -> FluentIcons.Flash to Palette.pink
    PracticeMode.Diagnostic -> FluentIcons.Scan to Palette.amber
    PracticeMode.Ielts -> FluentIcons.Ielts to Palette.lavender
    PracticeMode.ScriptPause -> FluentIcons.Clip to Palette.pink
}
