package com.voca.designsystem

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupPositionProvider
import com.voca.designsystem.icon.FluentIcons

private const val DisabledAlpha = 0.4f

// ─── 外壳槽位 1：AmbientBackdrop ─────────────────────────────────────────────

@Composable
fun AmbientBackdrop(
    modifier: Modifier = Modifier,
    topGlowColor: Color = VocaTheme.colors.ambient1,
    topGlowAlpha: Float = topGlowColor.alpha,
    bottomGlowColor: Color = VocaTheme.colors.ambient2,
    bottomGlowAlpha: Float = bottomGlowColor.alpha,
    content: @Composable BoxScope.() -> Unit,
) {
    val canvas = VocaTheme.colors.canvas
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(canvas)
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

// ─── 外壳槽位 2：TopBarChrome ────────────────────────────────────────────────

enum class VocaTopBarKind { Home, Chat, Back, Close }

@Composable
fun VocaTopBar(
    kind: VocaTopBarKind,
    title: String = "",
    subtitle: String = "",
    onLeadingClick: () -> Unit,
    modifier: Modifier = Modifier,
    onTitleClick: (() -> Unit)? = null,
    trailingIcon: ImageVector? = null,
    trailingDescription: String = "",
    onTrailingClick: (() -> Unit)? = null,
) {
    val colors = VocaTheme.colors
    val type = VocaTheme.type
    val leadIcon = when (kind) {
        VocaTopBarKind.Home, VocaTopBarKind.Chat -> FluentIcons.Menu
        VocaTopBarKind.Back -> FluentIcons.Back
        VocaTopBarKind.Close -> FluentIcons.Dismiss
    }
    val leadDesc = when (kind) {
        VocaTopBarKind.Home, VocaTopBarKind.Chat -> "会话记录"
        VocaTopBarKind.Back -> "返回"
        VocaTopBarKind.Close -> "关闭"
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VocaIconButton(
            icon = leadIcon,
            contentDescription = leadDesc,
            size = 40.dp,
            iconSize = 22.dp,
            tintOverride = colors.text1,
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
                    style = if (kind == VocaTopBarKind.Chat) {
                        type.heading.copy(fontSize = 18.sp, lineHeight = 24.sp)
                    } else {
                        type.heading.copy(fontSize = 20.sp, lineHeight = 26.sp)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = type.label.copy(fontSize = 11.sp, lineHeight = 14.sp, color = colors.text3),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val effectiveTrailIcon = trailingIcon ?: when (kind) {
            VocaTopBarKind.Home -> FluentIcons.Person
            VocaTopBarKind.Chat -> FluentIcons.More
            else -> null
        }
        val effectiveTrailDesc = trailingDescription.ifBlank {
            when (kind) {
                VocaTopBarKind.Home -> "我"
                VocaTopBarKind.Chat -> "更多"
                else -> ""
            }
        }
        if (effectiveTrailIcon != null && onTrailingClick != null) {
            VocaIconButton(
                icon = effectiveTrailIcon,
                contentDescription = effectiveTrailDesc,
                size = 40.dp,
                iconSize = 22.dp,
                tintOverride = colors.text1,
                onClick = onTrailingClick,
            )
        }
    }
}

// ─── 外壳槽位 3：InputBarChrome ──────────────────────────────────────────────

@Composable
fun InputBarChrome(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = VocaTheme.colors
    val shapes = VocaTheme.shapes
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(VocaTheme.size.dock)
            .clip(shapes.dock)
            .background(colors.dockFill)
            .border(1.dp, colors.strokeSoft, shapes.dock)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

// ─── 基础组件 ────────────────────────────────────────────────────────────────

enum class VocaButtonKind { Primary, Secondary, Tint, Coach, Danger }
enum class VocaButtonSize { L, M }

@Composable
fun VocaButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: VocaButtonKind = VocaButtonKind.Primary,
    size: VocaButtonSize = VocaButtonSize.L,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    transparent: Boolean = false,
) {
    val colors = VocaTheme.colors
    val press = VocaTheme.press
    val type = VocaTheme.type
    val height = if (size == VocaButtonSize.L) 56.dp else 40.dp
    val hPad = if (size == VocaButtonSize.L) 24.dp else 16.dp
    val iconSize = if (size == VocaButtonSize.L) 20.dp else 16.dp
    val textStyle = if (size == VocaButtonSize.L) {
        type.uiStrong.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold)
    } else {
        type.uiStrong.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
    val (bg, fg, glowColor) = when (kind) {
        VocaButtonKind.Primary -> Triple(colors.you, colors.onYou, colors.you)
        VocaButtonKind.Secondary -> Triple(colors.surfaceRaised, colors.text1, null)
        VocaButtonKind.Tint -> Triple(colors.youTint, colors.you, null)
        VocaButtonKind.Coach -> Triple(colors.grammar, colors.onYou, colors.grammar)
        VocaButtonKind.Danger -> Triple(colors.dangerTint, colors.danger, null)
    }
    val actualBg = if (transparent) Color.Transparent else bg
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val sink by animateDpAsState(
        targetValue = if (pressed && enabled) press.sink else 0.dp,
        animationSpec = tween(90),
        label = "vocaBtnSink",
    )
    val glowModifier = if (!transparent && enabled && size == VocaButtonSize.L && glowColor != null) {
        Modifier.elevate(glowColor, alpha = 0.28f, radius = 20.dp)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(glowModifier)
            .offset(y = sink)
            .graphicsLayer {
                val s = if (pressed && enabled) press.scale else 1f
                scaleX = s
                scaleY = s
            }
            .height(height)
            .clip(VocaTheme.shapes.pill)
            .background(if (pressed && enabled) actualBg.pressed(press, colors.surfaceRaised) else actualBg)
            .alpha(if (enabled) 1f else 0.42f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled && !busy,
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

enum class VocaIconButtonKind { Plain, Surface, Tint, Solid, Danger }

@Composable
fun VocaIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: VocaIconButtonKind = VocaIconButtonKind.Plain,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
    tintOverride: Color? = null,
    fillOverride: Color? = null,
    enabled: Boolean = true,
) {
    val colors = VocaTheme.colors
    val press = VocaTheme.press
    val (bg, fg) = when (kind) {
        VocaIconButtonKind.Plain -> Color.Transparent to colors.text2
        VocaIconButtonKind.Surface -> colors.surface to colors.text2
        VocaIconButtonKind.Tint -> colors.youTint to colors.you
        VocaIconButtonKind.Solid -> colors.you to colors.onYou
        VocaIconButtonKind.Danger -> colors.dangerTint to colors.danger
    }
    val fill = fillOverride ?: bg
    val tint = tintOverride ?: fg
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val sink by animateDpAsState(
        targetValue = if (pressed && enabled) press.sink else 0.dp,
        animationSpec = tween(90),
        label = "vocaIconSink",
    )
    Box(
        modifier = modifier
            .offset(y = sink)
            .size(size)
            .clip(CircleShape)
            .background(
                if (pressed && enabled) fill.pressed(press, colors.surfaceRaised) else fill,
            )
            .alpha(if (enabled) 1f else DisabledAlpha)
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
fun VocaPill(
    label: String,
    modifier: Modifier = Modifier,
    fill: Color = VocaTheme.colors.surfaceRaised,
    contentColor: Color = VocaTheme.colors.text1,
    borderColor: Color? = null,
    height: Dp = 28.dp,
    horizontalPadding: Dp = 12.dp,
    icon: ImageVector? = null,
    iconTint: Color = contentColor,
    iconSize: Dp = 14.dp,
    textStyle: TextStyle = VocaTheme.type.label.copy(color = contentColor),
    onClick: (() -> Unit)? = null,
) {
    val shape = VocaTheme.shapes.pill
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
fun VocaStatChip(
    label: String,
    icon: ImageVector,
    iconTint: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = VocaTheme.colors
    VocaPill(
        label = label,
        icon = icon,
        iconTint = iconTint,
        iconSize = 15.dp,
        fill = colors.surface,
        contentColor = colors.text1,
        borderColor = colors.strokeSubtle,
        height = 32.dp,
        horizontalPadding = 12.dp,
        textStyle = VocaTheme.type.label.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
fun VocaBadge(
    count: Int,
    modifier: Modifier = Modifier,
    fill: Color = VocaTheme.colors.pronunciation,
) {
    if (count <= 0) return
    val text = if (count > 99) "99" else count.toString()
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
            .clip(VocaTheme.shapes.pill)
            .background(fill)
            .padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = VocaTheme.type.badge,
            maxLines = 1,
        )
    }
}

@Composable
fun VocaSegmented(
    leftLabel: String,
    rightLabel: String,
    leftSelected: Boolean,
    onSelectLeft: () -> Unit,
    onSelectRight: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = VocaTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(VocaTheme.shapes.pill)
            .background(colors.surface)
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
    val colors = VocaTheme.colors
    Box(
        modifier = modifier
            .height(36.dp)
            .clip(VocaTheme.shapes.pill)
            .background(if (selected) colors.you else Color.Transparent)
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
            style = VocaTheme.type.label.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) colors.onYou else colors.text3,
            ),
            maxLines = 1,
        )
    }
}

@Composable
fun VocaCard(
    modifier: Modifier = Modifier,
    fill: Color = VocaTheme.colors.surface,
    borderColor: Color? = VocaTheme.colors.strokeSubtle,
    shape: Shape = VocaTheme.shapes.card,
    padding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        color = fill,
        shape = shape,
        border = borderColor?.let { BorderStroke(1.dp, it) },
    ) {
        Column(
            modifier = Modifier.padding(padding),
            content = content,
        )
    }
}

@Composable
fun VocaDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(VocaTheme.colors.strokeSoft),
    )
}

@Composable
fun VocaField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    isError: Boolean = false,
    focused: Boolean = false,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    monospace: Boolean = false,
    textStyleOverride: TextStyle? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = VocaTheme.colors
    val shapes = VocaTheme.shapes
    val type = VocaTheme.type
    val borderColor = when {
        isError -> colors.danger.copy(alpha = 0.9f)
        focused -> colors.you.copy(alpha = 0.9f)
        else -> colors.strokeSoft
    }
    val borderWidth = if (focused || isError) 1.5.dp else 1.dp
    val style = textStyleOverride ?: (if (monospace) type.mono.copy(fontSize = 15.sp, lineHeight = 20.sp) else type.chat).copy(
        color = colors.text1,
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(shapes.control)
            .background(colors.surface)
            .border(borderWidth, borderColor, shapes.control)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = when {
                    isError -> colors.danger
                    focused -> colors.you
                    else -> colors.text3
                },
                modifier = Modifier.size(20.dp),
            )
        }
        Box(modifier = Modifier.weight(1f), contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = style.copy(color = colors.text4),
                    maxLines = if (singleLine) 1 else Int.MAX_VALUE,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = singleLine,
                minLines = minLines,
                maxLines = maxLines,
                textStyle = style,
                cursorBrush = SolidColor(colors.you),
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
fun VocaCheck(
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = VocaTheme.colors
    Box(
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .then(
                if (checked) {
                    Modifier.background(colors.you)
                } else {
                    Modifier.border(2.dp, colors.text4, CircleShape)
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
                tint = colors.onYou,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
fun VocaSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = VocaTheme.colors
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 23.dp else 3.dp,
        animationSpec = tween(160),
        label = "vocaSwitch",
    )
    Box(
        modifier = modifier
            .size(width = 48.dp, height = 28.dp)
            .clip(VocaTheme.shapes.pill)
            .background(if (checked) colors.you else colors.surfaceElevated)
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
                .background(if (checked) colors.onYou else colors.text3),
        )
    }
}

@Composable
fun VocaMasteryBars(
    lit: Int,
    modifier: Modifier = Modifier,
    total: Int = 3,
) {
    val colors = VocaTheme.colors
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(total) { index ->
            Box(
                modifier = Modifier
                    .size(width = 14.dp, height = 6.dp)
                    .clip(VocaTheme.shapes.xs)
                    .background(if (index < lit) colors.you else colors.strokeMuted),
            )
        }
    }
}

@Composable
fun VocaSheetHeader(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = VocaTheme.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(width = 40.dp, height = 4.dp)
                    .clip(VocaTheme.shapes.xs)
                    .background(colors.text4),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = VocaTheme.type.heading,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            VocaIconButton(
                icon = FluentIcons.Dismiss,
                contentDescription = "关闭",
                kind = VocaIconButtonKind.Surface,
                size = 36.dp,
                iconSize = 18.dp,
                onClick = onClose,
            )
        }
    }
}

@Composable
fun VocaWaveBars(
    levels: List<Float>,
    modifier: Modifier = Modifier,
    activeColor: Color = VocaTheme.colors.you,
    inactiveColor: Color = VocaTheme.colors.text4,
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Pressable(
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    resting: Color = Color.Transparent,
    pressing: Color = resting.pressed(VocaTheme.press, VocaTheme.colors.surfaceRaised),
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

val FloatingShadowInset: Dp = 20.dp

@Composable
fun FloatingPanel(
    shape: Shape,
    modifier: Modifier = Modifier,
    color: Color = VocaTheme.colors.surfaceRaised,
    content: @Composable () -> Unit,
) {
    val colors = VocaTheme.colors
    val shadow = remember(colors.shadowFloat) {
        Shadow(
            radius = 16.dp,
            color = colors.shadowFloat,
            offset = DpOffset(0.dp, 4.dp),
        )
    }
    Surface(
        color = color,
        shape = shape,
        border = BorderStroke(1.dp, colors.strokeSoft),
        modifier = modifier.dropShadow(shape, shadow),
        content = content,
    )
}

class VocaAnchorPositionProvider(
    private val anchorBottomPx: Int = 0,
    private val anchorRightPx: Int = 0,
    private val anchorTopPx: Int = 0,
    private val gapPx: Int = 0,
    private val edgeMarginPx: Int = 0,
) : PopupPositionProvider {

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val useExplicit = anchorBottomPx > 0 || anchorRightPx > 0 || anchorTopPx > 0
        val top = if (useExplicit) anchorTopPx else anchorBounds.top
        val bottom = if (useExplicit) anchorBottomPx else anchorBounds.bottom
        val right = if (useExplicit) anchorRightPx else anchorBounds.right

        val availWidth = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val marginX = edgeMarginPx.coerceIn(0, availWidth / 2)
        val x = (right - popupContentSize.width).coerceIn(marginX, availWidth - marginX)

        val availHeight = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val marginY = edgeMarginPx.coerceIn(0, availHeight / 2)
        val maxY = availHeight - marginY
        val below = bottom + gapPx
        val y = if (below <= maxY) {
            below.coerceAtLeast(marginY)
        } else {
            (top - gapPx - popupContentSize.height).coerceIn(marginY, maxY)
        }
        return IntOffset(x, y)
    }
}

@Composable
fun highlighted(
    text: String,
    highlight: String,
    highlightColor: Color = VocaTheme.colors.you,
): AnnotatedString = buildAnnotatedString {
    val start = text.indexOf(highlight, ignoreCase = true)
    if (start < 0) {
        append(text)
        return@buildAnnotatedString
    }
    append(text.substring(0, start))
    withStyle(SpanStyle(color = highlightColor, fontWeight = FontWeight.SemiBold)) {
        append(text.substring(start, start + highlight.length))
    }
    append(text.substring(start + highlight.length))
}
