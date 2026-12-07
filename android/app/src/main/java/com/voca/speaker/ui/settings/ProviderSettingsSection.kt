package com.voca.speaker.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.domain.AnalysisCredentials
import com.voca.speaker.domain.AnalysisSettings
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.AssessorProvider
import com.voca.speaker.domain.AssessorSettings
import com.voca.speaker.domain.AuthKind
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.domain.ProviderLine
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import com.voca.speaker.domain.key
import com.voca.speaker.ui.component.Pressable
import com.voca.speaker.ui.component.VocaButton
import com.voca.speaker.ui.component.VocaButtonStyle
import com.voca.speaker.ui.component.VocaTextField
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type

/** 摊开的是哪一行：组 + 组内标识。同组只会摊一家，收起时为空。 */
internal data class OpenLine(val group: ProviderGroup, val key: String)

/**
 * 四组自带密钥供应商折叠卡：直接将四组卡片放入外层纵向滚动列中，保持与其他小节一致的间距。
 */
@Composable
internal fun ProviderSettingsSection(
    settings: AppSettings,
    providers: List<ProviderLine>,
    textProviders: List<TextProvider>,
    open: OpenLine?,
    onOpenChange: (OpenLine?) -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onLoadModels: (String) -> Unit,
    hostedActive: Boolean = false,
    onHostedLocked: (() -> Unit)? = null,
    probingGroup: ProviderGroup? = null,
    onProbeProvider: ((ProviderGroup) -> Unit)? = null,
) {
    // 供应商行只在列表本身变动时按组切分一次，避免滚屏或输入重绘时反复筛选。
    val providersByGroup = remember(providers) { providers.groupBy { it.group } }
    val asrLines = providersByGroup[ProviderGroup.Asr].orEmpty()
    val textLines = providersByGroup[ProviderGroup.Text].orEmpty()
    val ttsLines = providersByGroup[ProviderGroup.Tts].orEmpty()
    val assessorLines = providersByGroup[ProviderGroup.Assessor].orEmpty()
    val textProvidersById = remember(textProviders) { textProviders.associateBy { it.id } }

    fun select(line: ProviderLine) {
        when (line.group) {
            ProviderGroup.Asr -> asrVendorOf(line.key)?.let { vendor ->
                onUpdate { it.copy(asr = it.asr.select(vendor)) }
            }

            ProviderGroup.Text -> onUpdate { it.copy(analysis = it.analysis.select(line.key)) }

            ProviderGroup.Tts -> ttsVendorOf(line.key)?.let { vendor ->
                onUpdate { it.copy(tts = it.tts.select(vendor)) }
            }

            ProviderGroup.Assessor -> assessorOf(line.key)?.let { vendor ->
                onUpdate { it.copy(assessor = it.assessor.select(vendor)) }
            }
        }
    }

    fun clear(line: ProviderLine) {
        when (line.group) {
            ProviderGroup.Asr -> asrVendorOf(line.key)?.let { vendor ->
                onUpdate { it.copy(asr = it.asr.cleared(vendor)) }
            }

            ProviderGroup.Text -> onUpdate { it.copy(analysis = it.analysis.cleared(line.key)) }

            ProviderGroup.Tts -> ttsVendorOf(line.key)?.let { vendor ->
                onUpdate { it.copy(tts = it.tts.cleared(vendor)) }
            }

            ProviderGroup.Assessor -> assessorOf(line.key)?.let { vendor ->
                onUpdate { it.copy(assessor = it.assessor.cleared(vendor)) }
            }
        }
    }

    // 点一行：托管生效时仅提示切回自带密钥，不展开也不改动自带密钥配置；
    // 自带密钥模式下同一行再点收起，换行则摊开这一家，已配置那家顺手设为生效，没配过的保存才切过去。
    fun openRow(line: ProviderLine) {
        if (hostedActive) {
            onHostedLocked?.invoke()
            return
        }
        val target = OpenLine(line.group, line.key)
        if (open == target) {
            onOpenChange(null)
            return
        }
        onOpenChange(target)
        if (line.configured) select(line)
    }

    Group("语音识别", dimmed = hostedActive) {
        ProviderCard(
            lines = asrLines,
            open = open,
            dimmed = hostedActive,
            onTap = ::openRow,
            onClear = ::clear,
            probingGroup = probingGroup,
            onProbe = onProbeProvider,
        ) { line -> asrVendorOf(line.key)?.let { AsrDetail(it, settings.asr, onUpdate) } }
    }
    Group("对话与分析", dimmed = hostedActive) {
        ProviderCard(
            lines = textLines,
            open = open,
            dimmed = hostedActive,
            onTap = ::openRow,
            onClear = ::clear,
            probingGroup = probingGroup,
            onProbe = onProbeProvider,
        ) { line ->
            textProvidersById[line.key]?.let { provider ->
                AnalysisDetail(provider, settings.analysis, onUpdate, onLoadModels)
            }
        }
    }
    Group("语音合成", dimmed = hostedActive) {
        ProviderCard(
            lines = ttsLines,
            open = open,
            dimmed = hostedActive,
            onTap = ::openRow,
            onClear = ::clear,
            probingGroup = probingGroup,
            onProbe = onProbeProvider,
        ) { line -> ttsVendorOf(line.key)?.let { TtsDetail(it, settings.tts, onUpdate) } }
    }
    Group("发音评测", dimmed = hostedActive) {
        ProviderCard(
            lines = assessorLines,
            open = open,
            dimmed = hostedActive,
            onTap = ::openRow,
            onClear = ::clear,
            probingGroup = probingGroup,
            onProbe = onProbeProvider,
        ) { line -> assessorOf(line.key)?.let { AssessorDetail(it, settings.assessor, onUpdate) } }
    }
}

private fun asrVendorOf(key: String): AsrVendor? = AsrVendor.entries.firstOrNull { it.key == key }

private fun ttsVendorOf(key: String): TtsVendor? = TtsVendor.entries.firstOrNull { it.key == key }

private fun assessorOf(key: String): AssessorProvider? = AssessorProvider.entries.firstOrNull { it.key == key }

/**
 * 一组那几家。收起只画生效那 1 行，摊开画同组全部几家，行与行之间一道半透明细线；
 * 摊开那家的详条直接接在它自己那一行下面，与下一家之间仍有细线。
 */
@Composable
private fun ProviderCard(
    lines: List<ProviderLine>,
    open: OpenLine?,
    dimmed: Boolean = false,
    onTap: (ProviderLine) -> Unit,
    onClear: (ProviderLine) -> Unit,
    probingGroup: ProviderGroup? = null,
    onProbe: ((ProviderGroup) -> Unit)? = null,
    detail: @Composable (ProviderLine) -> Unit,
) {
    val group = lines.firstOrNull()?.group
    val expanded = !dimmed && open != null && open.group == group
    val shown = if (expanded) lines else lines.filter { it.active }.ifEmpty { lines.take(1) }
    SettingsCard {
        shown.forEachIndexed { index, line ->
            // 每行按标识分组，摊开的详条与它的草稿跟着这一家走，换一家看不串。
            key(line.key) {
                if (index > 0) CardRule()
                ProviderRow(
                    line = line,
                    open = expanded && open.key == line.key,
                    dimmed = dimmed,
                    // 收着的那一行只是一份摘要，清除得摊开同组才有，画板 10 帧上就没有这一枚。
                    clearable = expanded && line.configured,
                    // 连通性测试只落在当前生效且已配置的那一家，避免测试目标与选中状态错位。
                    probeable = expanded && line.active && line.configured && onProbe != null,
                    probing = probingGroup == line.group,
                    onTap = { onTap(line) },
                    onProbe = { onProbe?.invoke(line.group) },
                    onClear = { onClear(line) },
                )
                if (expanded && open.key == line.key) detail(line)
            }
        }
    }
}

@Composable
private fun CardRule() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = CardInset)
            .height(1.dp)
            .background(Palette.hairSoft),
    )
}

/**
 * 一家一行：单选点、家名、第二行的模型号或端点、行尾的状态字。
 * 单选点填实是生效那家；已配置的行尾带清除，生效那家展开时另附连通性测试。
 */
@Composable
private fun ProviderRow(
    line: ProviderLine,
    open: Boolean,
    dimmed: Boolean = false,
    clearable: Boolean,
    probeable: Boolean,
    probing: Boolean,
    onTap: () -> Unit,
    onProbe: () -> Unit,
    onClear: () -> Unit,
) {
    val active = line.active && !dimmed
    Pressable(
        modifier = Modifier.fillMaxWidth(),
        pressing = if (dimmed) Color.Transparent else Palette.tint,
        onClick = onTap,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(ConfigRowHeight)
                .then(if (dimmed) Modifier.alpha(SettingsDisabledAlpha) else Modifier)
                .padding(horizontal = CardInset),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Radio(on = active)
            Spacer(Modifier.width(Spacing.block))
            Column(Modifier.weight(1f)) {
                Text(
                    text = line.name,
                    style = if (active || open) Type.uiStrong else Type.uiStrongInk3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = line.detail,
                        style = if (open) Type.clockClay else Type.clockInk4,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (open) FluentIcons.ChevUp else FluentIcons.ChevDown,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = if (open) Palette.clayDeep else Palette.ink4,
                    )
                }
            }
            Spacer(Modifier.width(if (probeable) Spacing.cardInner else Spacing.block))
            if (line.configured) {
                Box(Modifier.size(5.dp).background(Palette.clay, CircleShape))
                Spacer(Modifier.width(5.dp))
            }
            Text(
                text = if (line.configured) "已配置" else "未配置",
                style = if (line.configured) Type.captionInk2 else Type.captionInk4,
            )
            if (probeable) {
                Spacer(Modifier.width(Spacing.cardInner))
                val label = if (probing) "测试中" else "测试"
                Pressable(
                    modifier = Modifier.semantics { role = Role.Button },
                    shape = RoundedCornerShape(Radius.pill),
                    resting = Palette.tint,
                    enabled = !probing,
                    onClick = onProbe,
                ) {
                    Text(
                        text = label,
                        style = Type.captionClay,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            if (clearable) {
                Spacer(Modifier.width(if (probeable) 6.dp else Spacing.block))
                Pressable(
                    modifier = Modifier.size(24.dp),
                    shape = CircleShape,
                    contentDescription = "清除这一家的凭据",
                    onClick = onClear,
                ) {
                    Icon(
                        imageVector = FluentIcons.Dismiss,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = Palette.ink4,
                    )
                }
            }
        }
    }
}

/** 十八的圈，选中的那一格填一粒九的陶土点。 */
@Composable
internal fun Radio(on: Boolean) {
    Box(
        modifier = Modifier
            .size(18.dp)
            .background(Palette.card, CircleShape)
            .border(1.dp, if (on) Palette.clay else Palette.hairStrong, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (on) Box(Modifier.size(9.dp).background(Palette.clay, CircleShape))
    }
}

/** 语音识别展开详情：未配置时按各供应商声明的凭据字段就地铺表单，已配置时无额外表单。 */
@Composable
private fun AsrDetail(
    vendor: AsrVendor,
    asr: AsrSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    if (asr.ready(vendor)) return
    val fields = vendor.fields
    val drafts = rememberDrafts(remember(vendor, asr) { vendor.readFields(asr) })
    FormBody {
        fields.forEach { field ->
            EditField(field.label, drafts[field.key].orEmpty(), secret = field.secret) {
                drafts[field.key] = it
            }
        }
        SaveButton { onUpdate { it.copy(asr = it.asr.apply(vendor, drafts)) } }
    }
}

/** 语音合成展开详情：已配置只展示音色选择，未配置就地填写凭据与默认音色。 */
@Composable
private fun TtsDetail(
    vendor: TtsVendor,
    tts: TtsSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    if (!tts.ready(vendor)) {
        TtsKeyForm(vendor, tts, onUpdate)
        return
    }
    val voice = currentVoice(tts, vendor)
    PickerRow(
        label = "音色",
        value = voiceName(vendor, voice),
        spec = voiceMenu(vendor, voice),
        onPick = { picked -> onUpdate { it.copy(tts = it.tts.withVoice(vendor, picked).selectIfReady(vendor)) } },
    )
}

@Composable
private fun AssessorDetail(
    vendor: AssessorProvider,
    assessor: AssessorSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    val fields = vendor.fields
    if (assessor.ready(vendor) || fields.isEmpty()) return
    val drafts = rememberDrafts(
        remember(vendor, assessor) { fields.associate { it.key to it.read(assessor) } },
    )
    FormBody {
        fields.forEach { field ->
            EditField(field.label, drafts.getValue(field.key), secret = field.secret) {
                drafts[field.key] = it
            }
        }
        SaveButton {
            onUpdate { it.copy(assessor = it.assessor.apply(vendor, drafts)) }
        }
    }
}

@Composable
private fun AnalysisDetail(
    provider: TextProvider,
    analysis: AnalysisSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onLoadModels: (String) -> Unit,
) {
    val own = analysis.of(provider.id)
    if (!own.ready || (provider.custom && (own.endpoint.isBlank() || own.model.isBlank()))) {
        AnalysisForm(provider, own, onUpdate, onLoadModels)
        return
    }
    PickerRow(
        label = "模型",
        value = own.model.ifBlank { Unpicked },
        spec = modelChoices(provider, own.model),
        onOpen = { onLoadModels(provider.id) },
        onPick = { picked ->
            onUpdate { it.withAnalysisModel(provider, picked) ?: it }
        },
    )
}

/** 没配过的那家就地铺凭据：密钥必填，自定义端点还多端点、模型与鉴权落点，最后一行陶土实心的保存。 */
@Composable
private fun AnalysisForm(
    provider: TextProvider,
    own: AnalysisCredentials,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onLoadModels: (String) -> Unit,
) {
    val seed = remember(provider.id, own) { own }
    var key by remember(seed) { mutableStateOf(own.apiKey) }
    var endpoint by remember(seed) { mutableStateOf(own.endpoint) }
    var model by remember(seed) { mutableStateOf(own.model) }
    var name by remember(seed) { mutableStateOf(own.authName.ifBlank { provider.auth.name }) }
    var prefix by remember(seed) { mutableStateOf(own.authPrefix.ifBlank { provider.auth.prefix }) }
    var kind by remember(seed) { mutableStateOf(own.authKind ?: provider.auth.kind) }
    FormBody {
        if (provider.custom) {
            EditField("端点", endpoint) { endpoint = it }
        }
        EditField("密钥", key, secret = true) { key = it }
        if (provider.custom) {
            EditField("模型", model) { model = it }
            AuthKindChips(kind) { kind = it }
            if (kind != AuthKind.Bearer) {
                EditField(if (kind == AuthKind.Header) "请求头" else "查询参数", name) { name = it }
            }
            if (kind == AuthKind.Header) {
                EditField("前缀", prefix) { prefix = it }
            }
        } else if (provider.models.isNotEmpty()) {
            PickerField(
                label = "模型",
                value = model.ifBlank { Unpicked },
                spec = modelChoices(provider, model),
                onOpen = { onLoadModels(provider.id) },
                onPick = { model = it },
            )
        }
        SaveButton {
            onUpdate {
                it.withAnalysisCredentials(
                    provider = provider,
                    apiKey = key,
                    model = model,
                    endpoint = endpoint,
                    authKind = kind,
                    authName = name,
                    authPrefix = prefix,
                )
            }
        }
    }
}

/** 一家语音合成供应商的凭据与音色表单，字段列表来自领域模型，界面不写供应商分支。 */
@Composable
private fun TtsKeyForm(
    vendor: TtsVendor,
    tts: TtsSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
) {
    val fields = vendor.fields
    val drafts = rememberDrafts(remember(vendor, tts) { vendor.readFields(tts) })
    var voice by remember(vendor, tts) { mutableStateOf(currentVoice(tts, vendor)) }
    FormBody {
        fields.forEach { field ->
            EditField(field.label, drafts[field.key].orEmpty(), secret = field.secret) {
                drafts[field.key] = it
            }
        }
        PickerField(
            label = "音色",
            value = voiceName(vendor, voice),
            spec = voiceMenu(vendor, voice),
            onPick = { voice = it },
        )
        SaveButton { onUpdate { it.copy(tts = it.tts.apply(vendor, drafts, voice)) } }
    }
}

/** 表单那一栏：卡片内缩十四，字段之间隔十二。 */
@Composable
internal fun FormBody(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = CardInset, end = CardInset, bottom = CardInset),
        verticalArrangement = Arrangement.spacedBy(Spacing.block),
        content = content,
    )
}

@Composable
private fun SaveButton(onSave: () -> Unit) {
    VocaButton(
        label = "保存",
        onClick = onSave,
        modifier = Modifier
            .fillMaxWidth()
            .height(OptionRowHeight),
        style = VocaButtonStyle.Primary,
    )
}

/**
 * 只挑不填的项，与行同高：左边写这一项的名字，右边是挑好的那个值与开合箭头。
 * 用在已配置那家的展开处，与卡片里那些行一条线对齐。
 */
@Composable
internal fun PickerRow(
    label: String,
    value: String,
    spec: MenuSpec,
    startPadding: androidx.compose.ui.unit.Dp = 44.dp,
    onOpen: () -> Unit = {},
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Pressable(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                open = !open
                if (open) onOpen()
            },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(OptionRowHeight)
                    .padding(start = startPadding, end = CardInset),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = Type.captionInk4)
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = value,
                        style = Type.ui,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = if (open) FluentIcons.ChevUp else FluentIcons.ChevDown,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = if (open) Palette.clayDeep else Palette.ink4,
                    )
                }
            }
        }
        if (open) {
            ModelMenu(spec, onPick = { onPick(it); open = false }, onDismiss = { open = false })
        }
    }
}

/** 只挑不填的项，表单里那一格：标签在上，四十四高的浅底框里写值与箭头。 */
@Composable
private fun PickerField(
    label: String,
    value: String,
    spec: MenuSpec,
    onOpen: () -> Unit = {},
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label, style = Type.captionInk3)
        Spacer(Modifier.height(6.dp))
        Box {
            Pressable(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(Radius.control),
                resting = Palette.tint,
                onClick = {
                    open = !open
                    if (open) onOpen()
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(OptionRowHeight)
                        .padding(horizontal = Spacing.block),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = value,
                        style = Type.ui,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (open) FluentIcons.ChevUp else FluentIcons.ChevDown,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = if (open) Palette.clayDeep else Palette.ink4,
                    )
                }
            }
            if (open) {
                ModelMenu(spec, onPick = { onPick(it); open = false }, onDismiss = { open = false })
            }
        }
    }
}

@Composable
private fun rememberDrafts(seed: Map<String, String>): SnapshotStateMap<String, String> =
    remember(seed) { mutableStateMapOf<String, String>().apply { putAll(seed) } }

@Composable
internal fun EditField(
    label: String,
    value: String,
    secret: Boolean = false,
    onChange: (String) -> Unit,
) {
    Column {
        Text(label, style = Type.captionInk3)
        Spacer(Modifier.height(6.dp))
        VocaTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            secret = secret,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AuthKindChips(selected: AuthKind, onPick: (AuthKind) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AuthKind.entries.forEach { kind ->
            val on = kind == selected
            Pressable(
                shape = RoundedCornerShape(Radius.chip),
                resting = if (on) Palette.clayTint else Palette.tint,
                onClick = { onPick(kind) },
            ) {
                Box(Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) {
                    Text(
                        text = kind.label(),
                        style = Type.caption.copy(color = if (on) Palette.clayDeep else Palette.ink3),
                    )
                }
            }
        }
    }
}
