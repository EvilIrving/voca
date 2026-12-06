package com.voca.speaker.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type

enum class VocaButtonStyle { Primary, Secondary, Danger }

/** 危险按钮按压态深一档：pressedTone 对未登记色默认回退浅灰，危险实底需显式变暗。 */
private val DangerPressed = Color(0xFF8C3F2E)
private val PillShape = RoundedCornerShape(Radius.pill)
private val TextFieldShape = RoundedCornerShape(Radius.control)
private const val DisabledContentAlpha = 0.4f

@Composable
fun VocaButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: VocaButtonStyle = VocaButtonStyle.Primary,
    enabled: Boolean = true,
    busy: Boolean = false,
) {
    val resting = when (style) {
        VocaButtonStyle.Primary -> Palette.clay
        VocaButtonStyle.Secondary -> Palette.tint
        VocaButtonStyle.Danger -> Palette.danger
    }
    val pressing = when (style) {
        VocaButtonStyle.Primary -> pressedTone(Palette.clay)
        VocaButtonStyle.Secondary -> pressedTone(Palette.tint)
        VocaButtonStyle.Danger -> DangerPressed
    }
    val labelStyle = when (style) {
        VocaButtonStyle.Primary -> Type.uiStrongOnDark
        VocaButtonStyle.Secondary -> Type.uiStrongInk2
        VocaButtonStyle.Danger -> Type.uiStrongOnDark
    }
    val interactive = enabled && !busy
    Pressable(
        modifier = modifier
            .heightIn(min = 40.dp)
            .semantics { role = Role.Button },
        shape = PillShape,
        resting = resting,
        pressing = pressing,
        enabled = interactive,
        onClick = onClick,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Suppress("DEPRECATION")
@Composable
fun VocaTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 10,
    secret: Boolean = false,
    enabled: Boolean = true,
    textStyle: TextStyle = Type.uiInk,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    focusRequester: FocusRequester? = null,
) {
    // singleLine 为真时 BasicTextField 要求 minLines/maxLines 均为 1，提前收敛防止调用方误传崩溃。
    val safeMinLines = if (singleLine) 1 else minLines.coerceAtLeast(1)
    val safeMaxLines = if (singleLine) 1 else maxLines.coerceAtLeast(safeMinLines)
    val placeholderStyle = remember(textStyle) { textStyle.copy(color = Palette.ink4) }
    val cursorBrush = remember { SolidColor(Palette.clay) }
    val visualTransformation = remember(secret) {
        if (secret) PasswordVisualTransformation() else VisualTransformation.None
    }

    Surface(
        color = Palette.tint,
        shape = TextFieldShape,
        border = BorderStroke(1.dp, Palette.hairSoft),
        modifier = modifier.defaultMinSize(minHeight = 44.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = singleLine,
            minLines = safeMinLines,
            maxLines = safeMaxLines,
            textStyle = textStyle,
            cursorBrush = cursorBrush,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .then(if (enabled) Modifier else Modifier.alpha(DisabledContentAlpha))
                .padding(horizontal = Spacing.block, vertical = 12.dp),
            decorationBox = { inner ->
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
                ) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        Text(
                            text = placeholder,
                            style = placeholderStyle,
                            maxLines = safeMaxLines,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
fun VocaBackButton(
    onClick: () -> Unit,
    contentDescription: String = "返回对话",
    modifier: Modifier = Modifier,
) {
    Pressable(
        modifier = modifier
            .size(36.dp)
            .semantics { role = Role.Button },
        shape = CircleShape,
        contentDescription = contentDescription,
        onClick = onClick,
    ) {
        Icon(
            imageVector = FluentIcons.ArrowLeft,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = Palette.ink2,
        )
    }
}

/**
 * 锚点浮层定位器：优先贴在锚点下方并右对齐，下方放不下时自动翻到锚点上方，
 * 水平与垂直方向均按 [edgeMarginPx] 收进窗口可视区；三项锚点坐标全为 0 时直接读取 Compose 的 [anchorBounds]。
 */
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
fun VocaEmptyState(
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.screen, vertical = Spacing.sheet),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = text,
            style = Type.uiInk4,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(Spacing.block))
            VocaButton(
                label = actionLabel,
                onClick = onAction,
                style = VocaButtonStyle.Secondary,
            )
        }
    }
}
