package com.voca.speaker.ui.component

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.domain.VocabMastery
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Type

/**
 * 夜光背景画布：深底 #0F0F14 叠左上角主氛围光晕与右下角青柠微光，所有夜光页面共用。
 */
@Composable
fun NightAmbientCanvas(
    modifier: Modifier = Modifier,
    topGlowColor: Color = Palette.violet,
    topGlowAlpha: Float = 0.28f,
    bottomGlowColor: Color = Palette.lime,
    bottomGlowAlpha: Float = 0.11f,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Palette.bg)
            .drawBehind {
                if (topGlowAlpha > 0f) {
                    val radius = size.minDimension * 0.65f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                topGlowColor.copy(alpha = topGlowAlpha),
                                topGlowColor.copy(alpha = topGlowAlpha * 0.35f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.08f, size.height * 0.02f),
                            radius = radius,
                        ),
                        radius = radius,
                        center = Offset(size.width * 0.08f, size.height * 0.02f),
                    )
                }
                if (bottomGlowAlpha > 0f) {
                    val radius = size.minDimension * 0.58f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                bottomGlowColor.copy(alpha = bottomGlowAlpha),
                                bottomGlowColor.copy(alpha = bottomGlowAlpha * 0.3f),
                                Color.Transparent,
                            ),
                            center = Offset(size.width * 0.92f, size.height * 0.96f),
                            radius = radius,
                        ),
                        radius = radius,
                        center = Offset(size.width * 0.92f, size.height * 0.96f),
                    )
                }
            },
        content = content,
    )
}

/** 柔和光晕修饰符：与夜光规范 Glow You / Glow Coach / Glow Sound 对齐，不依赖系统阴影裁剪。 */
fun Modifier.nightGlow(
    color: Color,
    alpha: Float = 0.42f,
    radius: Dp = 28.dp,
): Modifier = drawBehind {
    val glowRadius = maxOf(size.width, size.height) * 0.55f + radius.toPx()
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                color.copy(alpha = alpha),
                color.copy(alpha = alpha * 0.32f),
                Color.Transparent,
            ),
            center = center,
            radius = glowRadius,
        ),
        radius = glowRadius,
        center = center,
    )
}

enum class NightButtonKind { Primary, Secondary, Tint, Coach, Danger }
enum class NightButtonSize { L, M }

/**
 * 夜光主按钮（对应组件集 Button）：按压下沉 2dp、亮度压暗 8%，不缩放。
 */
@Composable
fun NightButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: NightButtonKind = NightButtonKind.Primary,
    size: NightButtonSize = NightButtonSize.L,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    transparent: Boolean = false,
) {
    val height = if (size == NightButtonSize.L) 56.dp else 40.dp
    val hPad = if (size == NightButtonSize.L) 24.dp else 16.dp
    val iconSize = if (size == NightButtonSize.L) 20.dp else 16.dp
    val textStyle = if (size == NightButtonSize.L) {
        Type.uiStrong.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold)
    } else {
        Type.uiStrong.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
    val (bg, fg, glowColor) = when (kind) {
        NightButtonKind.Primary -> Triple(Palette.lime, Palette.bg, Palette.lime)
        NightButtonKind.Secondary -> Triple(Palette.s2, Palette.text1, null)
        NightButtonKind.Tint -> Triple(Palette.limeTint, Palette.lime, null)
        NightButtonKind.Coach -> Triple(Palette.lavender, Palette.bg, Palette.lavender)
        NightButtonKind.Danger -> Triple(Palette.dangerTint, Palette.danger, null)
    }
    val actualBg = if (transparent) Color.Transparent else bg
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val sink by animateDpAsState(
        targetValue = if (pressed && enabled) 2.dp else 0.dp,
        animationSpec = tween(90),
        label = "nightBtnSink",
    )
    val glowModifier = if (!transparent && enabled && size == NightButtonSize.L && glowColor != null) {
        Modifier.nightGlow(glowColor, alpha = 0.28f, radius = 20.dp)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(glowModifier)
            .offset(y = sink)
            .height(height)
            .clip(RoundedCornerShape(Radius.pill))
            .background(if (pressed && enabled) darken(actualBg, 0.08f) else actualBg)
            .alpha(if (enabled) 1f else 0.42f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = hPad),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(iconSize),
                )
            }
            Text(
                text = label,
                style = textStyle.copy(color = fg),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

enum class NightIconButtonKind { Plain, Surface, Tint, Solid, Danger }

@Composable
fun NightIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: NightIconButtonKind = NightIconButtonKind.Plain,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
    tintOverride: Color? = null,
    fillOverride: Color? = null,
    enabled: Boolean = true,
) {
    val (bg, fg) = when (kind) {
        NightIconButtonKind.Plain -> Color.Transparent to Palette.text2
        NightIconButtonKind.Surface -> Palette.s1 to Palette.text2
        NightIconButtonKind.Tint -> Palette.limeTint to Palette.lime
        NightIconButtonKind.Solid -> Palette.lime to Palette.bg
        NightIconButtonKind.Danger -> Palette.dangerTint to Palette.danger
    }
    val fill = fillOverride ?: bg
    val tint = tintOverride ?: fg
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val sink by animateDpAsState(
        targetValue = if (pressed && enabled) 2.dp else 0.dp,
        animationSpec = tween(90),
        label = "nightIconSink",
    )
    Box(
        modifier = modifier
            .offset(y = sink)
            .size(size)
            .clip(CircleShape)
            .background(
                when {
                    !pressed || !enabled -> fill
                    fill == Color.Transparent -> Palette.s2
                    else -> darken(fill, 0.08f)
                },
            )
            .alpha(if (enabled) 1f else 0.4f)
            .semantics { this.contentDescription = contentDescription }
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
fun NightPill(
    label: String,
    modifier: Modifier = Modifier,
    fill: Color = Palette.s2,
    contentColor: Color = Palette.text1,
    borderColor: Color? = null,
    height: Dp = 28.dp,
    horizontalPadding: Dp = 12.dp,
    icon: ImageVector? = null,
    iconTint: Color = contentColor,
    iconSize: Dp = 14.dp,
    textStyle: TextStyle = Type.nightLabel.copy(color = contentColor),
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(Radius.pill)
    val baseModifier = modifier
        .height(height)
        .clip(shape)
        .background(fill)
        .then(if (borderColor != null) Modifier.border(1.dp, borderColor, shape) else Modifier)
        .then(
            if (onClick != null) {
                Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
            } else {
                Modifier
            },
        )
        .padding(horizontal = horizontalPadding)
    Row(
        modifier = baseModifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(iconSize),
            )
        }
        if (label.isNotEmpty()) {
            Text(
                text = label,
                style = textStyle.copy(color = contentColor),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun NightStatChip(
    label: String,
    icon: ImageVector,
    iconTint: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    NightPill(
        label = label,
        icon = icon,
        iconTint = iconTint,
        iconSize = 15.dp,
        fill = Palette.s1,
        contentColor = Palette.text1,
        borderColor = Palette.strokeSubtle,
        height = 32.dp,
        horizontalPadding = 12.dp,
        textStyle = Type.nightLabel.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
fun NightBadge(
    count: Int,
    modifier: Modifier = Modifier,
    fill: Color = Palette.pink,
) {
    if (count <= 0) return
    val text = if (count > 99) "99" else count.toString()
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(fill)
            .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = Type.badge,
            maxLines = 1,
        )
    }
}

@Composable
fun NightSegmented(
    leftLabel: String,
    rightLabel: String,
    leftSelected: Boolean,
    onSelectLeft: () -> Unit,
    onSelectRight: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Palette.s1)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SegmentTab(
            label = leftLabel,
            selected = leftSelected,
            onClick = onSelectLeft,
            modifier = Modifier.weight(1f),
        )
        SegmentTab(
            label = rightLabel,
            selected = !leftSelected,
            onClick = onSelectRight,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SegmentTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) Palette.lime else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = Type.nightLabel.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) Palette.bg else Palette.text3,
            ),
            maxLines = 1,
        )
    }
}

@Composable
fun NightCard(
    modifier: Modifier = Modifier,
    fill: Color = Palette.s1,
    borderColor: Color? = Palette.strokeSubtle,
    radius: Dp = Radius.card,
    padding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        color = fill,
        shape = RoundedCornerShape(radius),
        border = borderColor?.let { BorderStroke(1.dp, it) },
    ) {
        Column(
            modifier = Modifier.padding(padding),
            content = content,
        )
    }
}

@Composable
fun NightDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Palette.text1.copy(alpha = 0.08f)),
    )
}

@Composable
fun NightField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    isError: Boolean = false,
    focused: Boolean = false,
    singleLine: Boolean = true,
    monospace: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
) {
    val borderColor = when {
        isError -> Palette.danger.copy(alpha = 0.9f)
        focused -> Palette.lime.copy(alpha = 0.9f)
        else -> Palette.strokeSoft
    }
    val borderWidth = if (focused || isError) 1.5.dp else 1.dp
    val style = (if (monospace) Type.mono.copy(fontSize = 15.sp, lineHeight = 20.sp) else Type.nightChat).copy(
        color = Palette.text1,
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(RoundedCornerShape(Radius.control))
            .background(Palette.s1)
            .border(borderWidth, borderColor, RoundedCornerShape(Radius.control))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = when {
                    isError -> Palette.danger
                    focused -> Palette.lime
                    else -> Palette.text3
                },
                modifier = Modifier.size(20.dp),
            )
        }
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = style.copy(color = Palette.text4),
                    maxLines = if (singleLine) 1 else Int.MAX_VALUE,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = singleLine,
                textStyle = style,
                cursorBrush = SolidColor(Palette.lime),
                visualTransformation = visualTransformation,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (trailing != null) trailing()
    }
}

@Composable
fun NightCheck(
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .then(
                if (checked) {
                    Modifier.background(Palette.lime)
                } else {
                    Modifier.border(2.dp, Palette.text4, CircleShape)
                },
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Checkbox,
                onClick = onToggle,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Icon(
                imageVector = FluentIcons.Check,
                contentDescription = null,
                tint = Palette.bg,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
fun NightSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 23.dp else 3.dp,
        animationSpec = tween(160),
        label = "nightSwitch",
    )
    Box(
        modifier = modifier
            .size(width = 48.dp, height = 28.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (checked) Palette.lime else Palette.s3)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Switch,
                onClick = { onCheckedChange(!checked) },
            ),
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset, y = 3.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(if (checked) Palette.bg else Palette.text3),
        )
    }
}

/** 语块掌握度三格：待激活亮 1 格，提示后用出亮 2 格，主动用出 3 格全亮。 */
@Composable
fun NightMasteryBars(
    mastery: VocabMastery,
    modifier: Modifier = Modifier,
) {
    val lit = when (mastery) {
        VocabMastery.New -> 1
        VocabMastery.Prompted -> 2
        VocabMastery.Mastered -> 3
    }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { index ->
            Box(
                modifier = Modifier
                    .size(width = 14.dp, height = 6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (index < lit) Palette.lime else Palette.text1.copy(alpha = 0.12f)),
            )
        }
    }
}

@Composable
fun NightSheetHeader(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(width = 40.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Palette.text4),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = Type.nightHeading,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            NightIconButton(
                icon = FluentIcons.Dismiss,
                contentDescription = "关闭",
                kind = NightIconButtonKind.Surface,
                size = 36.dp,
                iconSize = 18.dp,
                onClick = onClose,
            )
        }
    }
}

enum class NightTopBarKind { Home, Chat, Back, Close }

@Composable
fun NightTopBar(
    kind: NightTopBarKind,
    title: String = "",
    subtitle: String = "",
    onLeadingClick: () -> Unit,
    modifier: Modifier = Modifier,
    onTitleClick: (() -> Unit)? = null,
    trailingIcon: ImageVector? = null,
    trailingDescription: String = "",
    onTrailingClick: (() -> Unit)? = null,
) {
    val leadIcon = when (kind) {
        NightTopBarKind.Home, NightTopBarKind.Chat -> FluentIcons.Menu
        NightTopBarKind.Back -> FluentIcons.Back
        NightTopBarKind.Close -> FluentIcons.Dismiss
    }
    val leadDesc = when (kind) {
        NightTopBarKind.Home, NightTopBarKind.Chat -> "会话记录"
        NightTopBarKind.Back -> "返回"
        NightTopBarKind.Close -> "关闭"
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NightIconButton(
            icon = leadIcon,
            contentDescription = leadDesc,
            size = 40.dp,
            iconSize = 22.dp,
            tintOverride = Palette.text1,
            onClick = onLeadingClick,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .then(
                    if (onTitleClick != null) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onTitleClick,
                        )
                    } else {
                        Modifier
                    },
                ),
        ) {
            if (title.isNotBlank()) {
                Text(
                    text = title,
                    style = if (kind == NightTopBarKind.Chat) {
                        Type.nightHeading.copy(fontSize = 18.sp, lineHeight = 22.sp)
                    } else {
                        Type.nightHeading.copy(fontSize = 20.sp, lineHeight = 24.sp)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = Type.nightLabel.copy(fontSize = 11.sp, lineHeight = 14.sp, color = Palette.text3),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val effectiveTrailIcon = trailingIcon ?: when (kind) {
            NightTopBarKind.Home -> FluentIcons.Person
            NightTopBarKind.Chat -> FluentIcons.More
            else -> null
        }
        val effectiveTrailDesc = trailingDescription.ifBlank {
            when (kind) {
                NightTopBarKind.Home -> "我"
                NightTopBarKind.Chat -> "更多"
                else -> ""
            }
        }
        if (effectiveTrailIcon != null && onTrailingClick != null) {
            NightIconButton(
                icon = effectiveTrailIcon,
                contentDescription = effectiveTrailDesc,
                size = 40.dp,
                iconSize = 22.dp,
                tintOverride = Palette.text1,
                onClick = onTrailingClick,
            )
        }
    }
}

/** 波形条：单 Canvas 绘制，不进组合树，支持实时电平或试听进度切分。 */
@Composable
fun NightWaveBars(
    levels: List<Float>,
    modifier: Modifier = Modifier,
    activeColor: Color = Palette.lime,
    inactiveColor: Color = Palette.text4,
    progressRatio: Float = 1f,
    barWidth: Dp = 3.dp,
    barGap: Dp = 3.dp,
) {
    Canvas(modifier = modifier) {
        if (levels.isEmpty()) return@Canvas
        val count = levels.size
        val bw = barWidth.toPx()
        val gap = barGap.toPx()
        val totalW = count * bw + (count - 1) * gap
        val startX = ((size.width - totalW) / 2f).coerceAtLeast(0f)
        val cutIndex = (count * progressRatio.coerceIn(0f, 1f)).toInt()
        val minH = 3.dp.toPx()
        val corner = CornerRadius(bw / 2f, bw / 2f)
        for (i in 0 until count) {
            val h = (levels[i].coerceIn(0.08f, 1f) * size.height).coerceAtLeast(minH)
            val x = startX + i * (bw + gap)
            val y = (size.height - h) / 2f
            drawRoundRect(
                color = if (i < cutIndex) activeColor else inactiveColor,
                topLeft = Offset(x, y),
                size = Size(bw, h),
                cornerRadius = corner,
            )
        }
    }
}

/** 分数三档色：≥85 青柠，70–84 琥珀，<70 红（对应夜光规范 SessionRow）。 */
fun nightScoreColor(score: Int): Color = when {
    score >= 85 -> Palette.lime
    score >= 70 -> Palette.amber
    else -> Palette.danger
}

private fun darken(color: Color, factor: Float): Color {
    if (color.alpha == 0f) return color
    val scale = (1f - factor).coerceIn(0f, 1f)
    return color.copy(
        red = color.red * scale,
        green = color.green * scale,
        blue = color.blue * scale,
    )
}
