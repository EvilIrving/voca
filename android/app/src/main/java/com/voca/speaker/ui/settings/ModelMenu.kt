package com.voca.speaker.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.voca.speaker.data.analysis.TextModel
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.domain.AnalysisCredentials
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.AuthKind
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import com.voca.speaker.domain.TtsVoiceCatalog
import com.voca.speaker.ui.component.FloatingShadowInset
import com.voca.speaker.ui.component.VocaAnchorPositionProvider
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Type
import com.voca.speaker.ui.theme.VocaMotion
import com.voca.speaker.ui.theme.rememberPrefersReducedMotion

/** 配置行固定五十四；选项行不管带不带副行都固定四十四。 */
internal val ConfigRowHeight = 54.dp
internal val OptionRowHeight = 44.dp

/** 下拉与配置行同宽，压在后续行之上。 */
internal val MenuWidth = 320.dp
private val MenuMaxHeight = 340.dp

data class MenuOption(
    val id: String,
    val label: String = id,
    val note: String? = null,
    val group: String = "",
)

data class MenuSpec(val options: List<MenuOption>, val selected: String)

/** 音色下拉：清单来自对应合成供应商的静态目录，名字作行名、风格词作副行。 */
fun voiceMenu(vendor: TtsVendor, selected: String): MenuSpec = MenuSpec(
    options = TtsVoiceCatalog.voices(vendor).map {
        MenuOption(id = it.id, label = it.name, note = it.style, group = it.group)
    },
    selected = selected,
)

fun hostedVoiceMenu(selected: String): MenuSpec = MenuSpec(
    options = HostedVoiceCatalog.voices.map {
        MenuOption(id = it.id, label = it.name, note = it.style, group = it.group)
    },
    selected = selected,
)

fun voiceName(vendor: TtsVendor, id: String): String = TtsVoiceCatalog.displayName(vendor, id)

fun currentVoice(tts: TtsSettings, vendor: TtsVendor): String = tts.voiceOf(vendor)

internal const val Unpicked = "未选择"

private fun tokens(value: Int): String = when {
    value >= 1_000_000 -> "${value / 1_000_000}M"
    value >= 1_000 -> "${value / 1_000}K"
    else -> value.toString()
}

private fun metaLine(model: TextModel): String? = buildList {
    if (model.context > 0) add("${tokens(model.context)} 上下文")
    if (model.maxOutput > 0) add("${tokens(model.maxOutput)} 输出")
    if (model.thinking) add("思考")
}.joinToString(" · ").ifBlank { null }

/** F5 模型列表单行元信息：上下文、输出上限与发布日期拼成紧凑真数。 */
internal fun compactModelMeta(model: TextModel): String? = buildList {
    if (model.context > 0) add(tokens(model.context))
    if (model.maxOutput > 0) add("输出 ${tokens(model.maxOutput)}")
    if (!model.releaseDate.isNullOrBlank()) add(model.releaseDate.take(7))
    if (model.thinking) add("思考")
}.joinToString(" · ").ifBlank { null }

internal fun modelChoices(provider: TextProvider, selected: String): MenuSpec = MenuSpec(
    options = provider.models.map { MenuOption(id = it.id, note = metaLine(it)) },
    selected = selected,
)

fun AppSettings.withAnalysisCredentials(
    provider: TextProvider,
    apiKey: String,
    model: String,
    endpoint: String,
    authKind: AuthKind?,
    authName: String,
    authPrefix: String,
): AppSettings {
    val current = analysis.of(provider.id)
    val next = AnalysisCredentials(
        apiKey = apiKey.trim(),
        model = model.trim().ifBlank { current.model },
        endpoint = if (provider.custom) endpoint.trim() else "",
        authKind = if (provider.custom) authKind else null,
        authName = if (provider.custom) authName.trim() else "",
        authPrefix = if (provider.custom) authPrefix.trim() else "",
    )
    return copy(analysis = analysis.amend(provider.id) { next }.selectIfReady(provider.id))
}

fun AppSettings.withAnalysisModel(provider: TextProvider, modelId: String): AppSettings? {
    if (provider.models.none { it.id == modelId }) return null
    return copy(analysis = analysis.amend(provider.id) { it.copy(model = modelId) }.selectIfReady(provider.id))
}

internal fun AuthKind.label(): String = when (this) {
    AuthKind.Bearer -> "Bearer"
    AuthKind.Header -> "请求头"
    AuthKind.Query -> "查询参数"
}

@Composable
fun ModelMenu(spec: MenuSpec, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val inset = FloatingShadowInset
    val gap = with(LocalDensity.current) { (4.dp - inset).roundToPx() }
    val shape = RoundedCornerShape(Radius.card)
    Popup(
        popupPositionProvider = remember(gap) { VocaAnchorPositionProvider(gapPx = gap) },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        val reducedMotion = rememberPrefersReducedMotion()
        val reveal = remember { Animatable(if (reducedMotion) 1f else 0f) }
        LaunchedEffect(Unit) {
            if (!reducedMotion) {
                reveal.animateTo(1f, animationSpec = VocaMotion.popupProgressSpec)
            }
        }
        Box(
            Modifier
                .padding(inset)
                .graphicsLayer {
                    val p = reveal.value.coerceIn(0f, 1f)
                    val s = VocaMotion.PopupStartScale + (1f - VocaMotion.PopupStartScale) * p
                    scaleX = s
                    scaleY = s
                    alpha = p
                    transformOrigin = TransformOrigin(0.5f, 0f)
                },
        ) {
            Column(
                modifier = Modifier
                    .width(MenuWidth)
                    .clip(shape)
                    .background(Palette.s1)
                    .border(1.dp, Palette.strokeSoft, shape)
                    .padding(6.dp)
                    .heightIn(max = MenuMaxHeight)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                spec.options.forEachIndexed { index, option ->
                    val newGroup = option.group.isNotBlank() &&
                        option.group != spec.options.getOrNull(index - 1)?.group
                    if (newGroup) {
                        Text(
                            text = option.group,
                            style = Type.nightLabel.copy(fontSize = 11.sp, color = Palette.text4),
                            modifier = Modifier.padding(start = 10.dp, top = 6.dp, bottom = 2.dp),
                        )
                    }
                    MenuRow(option, option.id == spec.selected, onPick)
                }
            }
        }
    }
}

@Composable
private fun MenuRow(option: MenuOption, selected: Boolean, onPick: (String) -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OptionRowHeight)
            .clip(shape)
            .background(if (selected) Palette.lime.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.RadioButton,
                onClick = { onPick(option.id) },
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(
                text = option.label,
                style = Type.uiStrong.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (selected) Palette.lime else Palette.text1,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            option.note?.let {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = it,
                    style = Type.nightLabel.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = Palette.text3,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = FluentIcons.Check,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = Palette.lime,
            )
        }
    }
}
