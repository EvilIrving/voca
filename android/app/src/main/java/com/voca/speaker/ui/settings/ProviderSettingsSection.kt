package com.voca.speaker.ui.settings

import com.voca.designsystem.*
import com.voca.designsystem.icon.FluentIcons

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.audio.VoiceAuditionPlayer
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.data.analysis.TextProviderCatalog
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.AssessorProvider
import com.voca.speaker.domain.AuthKind
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.domain.ProviderLine
import com.voca.speaker.domain.TtsVendor
import com.voca.speaker.domain.TtsVoiceCatalog

internal fun ProviderGroup.displayTitle(): String = when (this) {
    ProviderGroup.Asr -> "语音识别"
    ProviderGroup.Text -> "对话与分析"
    ProviderGroup.Tts -> "语音合成"
    ProviderGroup.Assessor -> "发音评测"
}

private fun ProviderGroup.displayIcon(): ImageVector = when (this) {
    ProviderGroup.Asr -> FluentIcons.Mic
    ProviderGroup.Text -> FluentIcons.Brain
    ProviderGroup.Tts -> FluentIcons.Speaker
    ProviderGroup.Assessor -> FluentIcons.Sparkle
}

private fun AsrVendor.shortLabel(): String = label.removeSuffix("语音识别")

private fun TtsVendor.shortLabel(): String = label.removeSuffix("语音合成")

private fun AssessorProvider.shortLabel(): String = when (this) {
    AssessorProvider.None -> label
    AssessorProvider.Azure -> "微软 Azure"
    AssessorProvider.Tencent -> "腾讯智聆"
    AssessorProvider.Xfyun -> "讯飞"
}

private fun TextProvider.shortLabel(): String = label.removeSuffix("端点")

/**
 * F4 四组自带密钥服务概览卡：每组一行，展示当前生效供应商与模型/音色，托管生效时整体降淡。
 */
@Composable
internal fun ProviderSummaryCard(
    providers: List<ProviderLine>,
    hostedActive: Boolean,
    onHostedLocked: () -> Unit,
    onOpenGroup: (ProviderGroup) -> Unit,
) {
    val byGroup = remember(providers) { providers.groupBy { it.group } }
    VocaCard(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (hostedActive) Modifier.alpha(SettingsDisabledAlpha) else Modifier),
        padding = 0.dp,
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            ProviderGroup.entries.forEach { group ->
                val lines = byGroup[group].orEmpty()
                val activeLine = lines.firstOrNull { it.active && it.configured }
                    ?: lines.firstOrNull { it.configured }
                val ready = activeLine != null
                val summary = if (activeLine != null) {
                    val shortName = activeLine.name
                        .removeSuffix("语音识别")
                        .removeSuffix("语音合成")
                        .removeSuffix("端点")
                    if (activeLine.detail.isNotBlank() && activeLine.detail != Unpicked) {
                        "$shortName · ${activeLine.detail}"
                    } else {
                        shortName
                    }
                } else {
                    Unpicked
                }
                VocaProviderRow(
                    icon = group.displayIcon(),
                    groupTitle = group.displayTitle(),
                    value = summary,
                    ready = ready,
                    onClick = {
                        if (hostedActive) onHostedLocked() else onOpenGroup(group)
                    },
                )
            }
        }
    }
}

@Composable
private fun VocaProviderRow(
    icon: ImageVector,
    groupTitle: String,
    value: String,
    ready: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (ready) VocaTheme.colors.youTint else VocaTheme.colors.surfaceElevated),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (ready) VocaTheme.colors.you else VocaTheme.colors.text3,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = groupTitle,
                style = VocaTheme.type.uiStrong.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = VocaTheme.type.mono.copy(fontSize = 12.sp, color = VocaTheme.colors.text3),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .then(if (ready) Modifier.elevate(VocaTheme.colors.you, alpha = 0.7f, radius = 6.dp) else Modifier)
                    .clip(CircleShape)
                    .background(if (ready) VocaTheme.colors.you else VocaTheme.colors.text4),
            )
            Text(
                text = if (ready) "已配置" else "未配置",
                style = VocaTheme.type.label.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = VocaTheme.colors.text3,
                ),
                maxLines = 1,
            )
        }
    }
}

/**
 * 服务详情页（F5）：按四组服务渲染供应商胶囊、凭据输入、模型或音色清单、清除按钮以及测试连接与保存动作。
 */
@Composable
fun ProviderDetailScreen(
    group: ProviderGroup,
    settings: AppSettings,
    textProviders: List<TextProvider>,
    probing: Boolean,
    onDismiss: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onLoadModels: (String) -> Unit,
    onProbe: (ProviderGroup) -> Unit,
    onNotice: (String) -> Unit,
) {
    when (group) {
        ProviderGroup.Asr -> AsrDetailScreen(
            settings = settings,
            probing = probing,
            onDismiss = onDismiss,
            onUpdate = onUpdate,
            onProbe = { onProbe(ProviderGroup.Asr) },
            onNotice = onNotice,
        )

        ProviderGroup.Text -> TextDetailScreen(
            settings = settings,
            textProviders = textProviders.ifEmpty { TextProviderCatalog.all },
            probing = probing,
            onDismiss = onDismiss,
            onUpdate = onUpdate,
            onLoadModels = onLoadModels,
            onProbe = { onProbe(ProviderGroup.Text) },
            onNotice = onNotice,
        )

        ProviderGroup.Tts -> TtsDetailScreen(
            settings = settings,
            probing = probing,
            onDismiss = onDismiss,
            onUpdate = onUpdate,
            onProbe = { onProbe(ProviderGroup.Tts) },
            onNotice = onNotice,
        )

        ProviderGroup.Assessor -> AssessorDetailScreen(
            settings = settings,
            probing = probing,
            onDismiss = onDismiss,
            onUpdate = onUpdate,
            onProbe = { onProbe(ProviderGroup.Assessor) },
            onNotice = onNotice,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AsrDetailScreen(
    settings: AppSettings,
    probing: Boolean,
    onDismiss: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onProbe: () -> Unit,
    onNotice: (String) -> Unit,
) {
    var selected by remember { mutableStateOf(settings.asr.provider ?: AsrVendor.entries.first()) }
    val drafts = remember(selected, settings.asr) {
        mutableStateMapOf<String, String>().apply { putAll(selected.readFields(settings.asr)) }
    }
    val configured = settings.asr.ready(selected)

    fun persist(): Boolean {
        val next = settings.asr.apply(selected, drafts)
        if (!next.ready(selected)) return false
        onUpdate { it.copy(asr = it.asr.apply(selected, drafts)) }
        return true
    }

    ProviderDetailScaffold(
        title = ProviderGroup.Asr.displayTitle(),
        probing = probing,
        onDismiss = onDismiss,
        onProbe = {
            if (persist()) onProbe() else onNotice("请先填写完整凭据")
        },
        onSave = {
            if (persist()) {
                onNotice("已保存")
                onDismiss()
            } else {
                onNotice("请先填写完整凭据")
            }
        },
    ) {
        ProviderPillWrap {
            AsrVendor.entries.forEach { vendor ->
                ProviderChoicePill(
                    label = vendor.shortLabel(),
                    selected = vendor == selected,
                    onClick = { selected = vendor },
                )
            }
        }

        selected.fields.forEach { field ->
            CredentialInput(
                label = field.label,
                value = drafts[field.key].orEmpty(),
                secret = field.secret,
                onValueChange = { drafts[field.key] = it },
            )
        }

        Text(text = "模型", style = VocaTheme.type.sectionLabel)
        VocaCard(modifier = Modifier.fillMaxWidth(), padding = 6.dp) {
            SelectionListRow(
                primary = selected.defaultModel,
                secondary = selected.label,
                selected = true,
                monospacePrimary = true,
                onClick = {},
            )
        }

        if (configured) {
            ClearProviderButton(
                onClick = {
                    onUpdate { it.copy(asr = it.asr.cleared(selected)) }
                    onNotice("已清除配置")
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TextDetailScreen(
    settings: AppSettings,
    textProviders: List<TextProvider>,
    probing: Boolean,
    onDismiss: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onLoadModels: (String) -> Unit,
    onProbe: () -> Unit,
    onNotice: (String) -> Unit,
) {
    var selectedId by remember {
        mutableStateOf(
            textProviders.firstOrNull { it.id == settings.analysis.provider }?.id
                ?: textProviders.firstOrNull()?.id.orEmpty(),
        )
    }
    val provider = textProviders.firstOrNull { it.id == selectedId } ?: textProviders.first()
    val own = settings.analysis.of(provider.id)
    var apiKey by remember(provider.id, own) { mutableStateOf(own.apiKey) }
    var endpoint by remember(provider.id, own) { mutableStateOf(own.endpoint) }
    var model by remember(provider.id, own) { mutableStateOf(own.model) }
    var authKind by remember(provider.id, own) { mutableStateOf(own.authKind ?: provider.auth.kind) }
    var authName by remember(provider.id, own) { mutableStateOf(own.authName.ifBlank { provider.auth.name }) }
    var authPrefix by remember(provider.id, own) { mutableStateOf(own.authPrefix.ifBlank { provider.auth.prefix }) }

    LaunchedEffect(provider.id) {
        if (!provider.custom) onLoadModels(provider.id)
    }

    val configured = own.ready

    fun persist(): Boolean {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isBlank()) return false
        if (provider.custom && endpoint.trim().isBlank()) return false
        onUpdate {
            it.withAnalysisCredentials(
                provider = provider,
                apiKey = trimmedKey,
                model = model,
                endpoint = endpoint,
                authKind = authKind,
                authName = authName,
                authPrefix = authPrefix,
            )
        }
        return true
    }

    ProviderDetailScaffold(
        title = ProviderGroup.Text.displayTitle(),
        probing = probing,
        onDismiss = onDismiss,
        onProbe = {
            if (persist()) onProbe() else onNotice("请先填写完整凭据")
        },
        onSave = {
            if (persist()) {
                onNotice("已保存")
                onDismiss()
            } else {
                onNotice("请先填写完整凭据")
            }
        },
    ) {
        ProviderPillWrap {
            textProviders.forEach { item ->
                ProviderChoicePill(
                    label = item.shortLabel(),
                    selected = item.id == provider.id,
                    onClick = { selectedId = item.id },
                )
            }
        }

        if (provider.custom) {
            CredentialInput(
                label = "端点",
                value = endpoint,
                secret = false,
                leadingIcon = FluentIcons.Globe,
                onValueChange = { endpoint = it },
            )
        }

        CredentialInput(
            label = "密钥",
            value = apiKey,
            secret = true,
            onValueChange = { apiKey = it },
        )

        if (provider.custom) {
            CredentialInput(
                label = "模型",
                value = model,
                secret = false,
                leadingIcon = FluentIcons.Brain,
                onValueChange = { model = it },
            )
            ProviderPillWrap {
                AuthKind.entries.forEach { kind ->
                    ProviderChoicePill(
                        label = kind.label(),
                        selected = kind == authKind,
                        onClick = { authKind = kind },
                    )
                }
            }
            if (authKind != AuthKind.Bearer) {
                CredentialInput(
                    label = if (authKind == AuthKind.Header) "请求头" else "查询参数",
                    value = authName,
                    secret = false,
                    onValueChange = { authName = it },
                )
            }
            if (authKind == AuthKind.Header) {
                CredentialInput(
                    label = "前缀",
                    value = authPrefix,
                    secret = false,
                    onValueChange = { authPrefix = it },
                )
            }
        } else if (provider.models.isNotEmpty()) {
            Text(text = "模型", style = VocaTheme.type.sectionLabel)
            VocaCard(modifier = Modifier.fillMaxWidth(), padding = 6.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    provider.models.forEach { item ->
                        SelectionListRow(
                            primary = item.id,
                            secondary = compactModelMeta(item),
                            selected = item.id == model,
                            monospacePrimary = true,
                            onClick = { model = item.id },
                        )
                    }
                }
            }
        }

        if (configured) {
            ClearProviderButton(
                onClick = {
                    onUpdate { it.copy(analysis = it.analysis.cleared(provider.id)) }
                    onNotice("已清除配置")
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TtsDetailScreen(
    settings: AppSettings,
    probing: Boolean,
    onDismiss: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onProbe: () -> Unit,
    onNotice: (String) -> Unit,
) {
    var selected by remember { mutableStateOf(settings.tts.provider ?: TtsVendor.entries.first()) }
    val drafts = remember(selected, settings.tts) {
        mutableStateMapOf<String, String>().apply { putAll(selected.readFields(settings.tts)) }
    }
    var selectedVoice by remember(selected, settings.tts) {
        mutableStateOf(currentVoice(settings.tts, selected))
    }
    val voices = remember(selected) { TtsVoiceCatalog.voices(selected) }
    val configured = settings.tts.ready(selected)
    val context = LocalContext.current
    val audition = remember { VoiceAuditionPlayer(context) }
    val auditionState by audition.state.collectAsState()
    DisposableEffect(Unit) { onDispose { audition.release() } }
    LaunchedEffect(selected) { audition.stop() }

    fun persist(): Boolean {
        val next = settings.tts.apply(selected, drafts, selectedVoice)
        if (!next.ready(selected)) return false
        onUpdate { it.copy(tts = it.tts.apply(selected, drafts, selectedVoice)) }
        return true
    }

    ProviderDetailScaffold(
        title = ProviderGroup.Tts.displayTitle(),
        probing = probing,
        onDismiss = onDismiss,
        onProbe = {
            if (persist()) onProbe() else onNotice("请先填写完整凭据")
        },
        onSave = {
            if (persist()) {
                onNotice("已保存")
                onDismiss()
            } else {
                onNotice("请先填写完整凭据")
            }
        },
    ) {
        ProviderPillWrap {
            TtsVendor.entries.forEach { vendor ->
                ProviderChoicePill(
                    label = vendor.shortLabel(),
                    selected = vendor == selected,
                    onClick = { selected = vendor },
                )
            }
        }

        selected.fields.forEach { field ->
            CredentialInput(
                label = field.label,
                value = drafts[field.key].orEmpty(),
                secret = field.secret,
                onValueChange = { drafts[field.key] = it },
            )
        }

        Text(text = "音色", style = VocaTheme.type.sectionLabel)
        VocaCard(modifier = Modifier.fillMaxWidth(), padding = 6.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                voices.forEach { voice ->
                    val key = VoiceAuditionPlayer.keyOf(selected.key, voice.id)
                    val active = auditionState.activeKey == key
                    val loading = active && auditionState.loading
                    SelectionListRow(
                        primary = voice.name,
                        secondary = voice.style.ifBlank { null },
                        selected = voice.id == selectedVoice,
                        monospacePrimary = false,
                        onClick = { selectedVoice = voice.id },
                        trailing = {
                            VocaIconButton(
                                icon = if (active) FluentIcons.Stop else FluentIcons.Speaker,
                                contentDescription = if (active) "停止试听" else "试听",
                                size = 34.dp,
                                iconSize = 18.dp,
                                tintOverride = when {
                                    loading -> VocaTheme.colors.text3
                                    active -> VocaTheme.colors.you
                                    else -> VocaTheme.colors.text2
                                },
                                onClick = {
                                    val candidate = settings.tts.apply(selected, drafts, voice.id)
                                    val fallback = candidate.takeIf { it.ready(selected) }
                                    audition.toggle(
                                        vendorKey = selected.key,
                                        voiceId = voice.id,
                                        fallbackSettings = fallback,
                                        onNotice = onNotice,
                                    )
                                },
                            )
                        },
                    )
                }
            }
        }

        if (configured) {
            ClearProviderButton(
                onClick = {
                    onUpdate { it.copy(tts = it.tts.cleared(selected)) }
                    onNotice("已清除配置")
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssessorDetailScreen(
    settings: AppSettings,
    probing: Boolean,
    onDismiss: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onProbe: () -> Unit,
    onNotice: (String) -> Unit,
) {
    val vendors = remember { AssessorProvider.entries.filterNot { it == AssessorProvider.None } }
    var selected by remember {
        mutableStateOf(
            settings.assessor.resolvedProvider.takeIf { it != AssessorProvider.None } ?: vendors.first(),
        )
    }
    val drafts = remember(selected, settings.assessor) {
        mutableStateMapOf<String, String>().apply {
            selected.fields.forEach { field -> put(field.key, field.read(settings.assessor)) }
        }
    }
    val configured = settings.assessor.ready(selected)

    fun persist(): Boolean {
        val next = settings.assessor.apply(selected, drafts)
        if (!next.ready(selected)) return false
        onUpdate { it.copy(assessor = it.assessor.apply(selected, drafts)) }
        return true
    }

    ProviderDetailScaffold(
        title = ProviderGroup.Assessor.displayTitle(),
        probing = probing,
        onDismiss = onDismiss,
        onProbe = {
            if (persist()) onProbe() else onNotice("请先填写完整凭据")
        },
        onSave = {
            if (persist()) {
                onNotice("已保存")
                onDismiss()
            } else {
                onNotice("请先填写完整凭据")
            }
        },
    ) {
        ProviderPillWrap {
            vendors.forEach { vendor ->
                ProviderChoicePill(
                    label = vendor.shortLabel(),
                    selected = vendor == selected,
                    onClick = { selected = vendor },
                )
            }
        }

        selected.fields.forEach { field ->
            CredentialInput(
                label = field.label,
                value = drafts[field.key].orEmpty(),
                secret = field.secret,
                onValueChange = { drafts[field.key] = it },
            )
        }

        if (configured) {
            ClearProviderButton(
                onClick = {
                    onUpdate { it.copy(assessor = it.assessor.cleared(selected)) }
                    onNotice("已清除配置")
                },
            )
        }
    }
}

@Composable
private fun ProviderDetailScaffold(
    title: String,
    probing: Boolean,
    onDismiss: () -> Unit,
    onProbe: () -> Unit,
    onSave: () -> Unit,
    content: @Composable () -> Unit,
) {
    AmbientBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            VocaTopBar(
                kind = VocaTopBarKind.Back,
                title = title,
                onLeadingClick = onDismiss,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Spacer(Modifier.height(2.dp))
                content()
                Spacer(Modifier.height(12.dp))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VocaButton(
                    label = if (probing) "测试中" else "测试连接",
                    onClick = onProbe,
                    kind = VocaButtonKind.Secondary,
                    size = VocaButtonSize.L,
                    icon = FluentIcons.Plug,
                    enabled = !probing,
                    modifier = Modifier.weight(1f),
                )
                VocaButton(
                    label = "保存",
                    onClick = onSave,
                    kind = VocaButtonKind.Primary,
                    size = VocaButtonSize.L,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderPillWrap(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

@Composable
private fun ProviderChoicePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    VocaPill(
        label = label,
        height = 36.dp,
        horizontalPadding = 14.dp,
        fill = if (selected) VocaTheme.colors.you else VocaTheme.colors.surface,
        contentColor = if (selected) VocaTheme.colors.canvas else VocaTheme.colors.text2,
        borderColor = if (selected) null else VocaTheme.colors.strokeSoft,
        icon = if (selected) FluentIcons.Check else null,
        iconSize = 14.dp,
        textStyle = VocaTheme.type.label.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) VocaTheme.colors.canvas else VocaTheme.colors.text2,
        ),
        onClick = onClick,
    )
}

@Composable
private fun CredentialInput(
    label: String,
    value: String,
    secret: Boolean,
    onValueChange: (String) -> Unit,
    leadingIcon: ImageVector = FluentIcons.Key,
) {
    var focused by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    VocaField(
        value = value,
        onValueChange = onValueChange,
        placeholder = label,
        leadingIcon = leadingIcon,
        focused = focused,
        monospace = true,
        visualTransformation = if (secret && !revealed) {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        trailing = if (secret) {
            {
                VocaIconButton(
                    icon = FluentIcons.Eye,
                    contentDescription = if (revealed) "隐藏密钥" else "显示密钥",
                    size = 32.dp,
                    iconSize = 18.dp,
                    tintOverride = if (revealed) VocaTheme.colors.you else VocaTheme.colors.text3,
                    onClick = { revealed = !revealed },
                )
            }
        } else {
            null
        },
        modifier = Modifier.onFocusChanged { focused = it.hasFocus },
    )
}

@Composable
private fun SelectionListRow(
    primary: String,
    secondary: String?,
    selected: Boolean,
    monospacePrimary: Boolean,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val shape = VocaTheme.shapes.control
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(shape)
            .background(if (selected) VocaTheme.colors.you.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = primary,
                style = VocaTheme.type.uiStrong.copy(
                    fontFamily = if (monospacePrimary) MonoFamily else VocaTheme.type.uiStrong.fontFamily,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (selected) VocaTheme.colors.you else VocaTheme.colors.text1,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!secondary.isNullOrBlank()) {
                Text(
                    text = secondary,
                    style = VocaTheme.type.label.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = VocaTheme.colors.text3,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = FluentIcons.Check,
                contentDescription = null,
                tint = VocaTheme.colors.you,
                modifier = Modifier.size(18.dp),
            )
        }
        trailing?.invoke()
    }
}

@Composable
private fun ClearProviderButton(onClick: () -> Unit) {
    VocaButton(
        label = "清除配置",
        onClick = onClick,
        kind = VocaButtonKind.Danger,
        size = VocaButtonSize.M,
        icon = FluentIcons.Delete,
        modifier = Modifier.fillMaxWidth(),
    )
}
