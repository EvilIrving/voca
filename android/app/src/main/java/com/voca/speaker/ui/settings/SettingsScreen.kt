package com.voca.speaker.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.voca.speaker.BuildConfig
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.CheckInWeeks
import com.voca.speaker.domain.LegalContent
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.domain.ProviderLine
import com.voca.speaker.domain.monthLabels
import com.voca.speaker.domain.readout
import com.voca.speaker.domain.summary
import com.voca.speaker.ui.component.Pressable
import com.voca.speaker.ui.component.VocaBackButton
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.overlay.OverlayController
import com.voca.speaker.ui.overlay.VocaModal
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type

/** 卡片内缩十四，行与行之间那道细线也从这里起。 */
internal val CardInset = 14.dp

/**
 * 设置页。顶部托管服务卡与下方四组自带密钥各占一张卡：收着只留生效那 1 行，点开在卡内铺开同组全部几家，
 * 谁被选中谁生效。已配置那家摊开只剩可挑的那一项与行尾清除，没配过的就地铺凭据与保存，
 * 边填边算草稿，按下保存才落盘。底下是打卡热力图、系统提示词与全局记忆。
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    providers: List<ProviderLine>,
    textProviders: List<TextProvider>,
    checkIn: CheckInWeeks,
    memory: String,
    defaultPrompt: String,
    defaultMemory: String,
    onDismiss: () -> Unit,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onUpdateMemory: (String) -> Unit,
    onLoadModels: (String) -> Unit,
    hostedBusy: Boolean = false,
    hostedActions: HostedActions = HostedActions(),
    trialTopupAvailable: Boolean = true,
    overlay: OverlayController? = null,
    otpCooldownSec: Int = 0,
    isOnline: Boolean = true,
    onOpenFeedback: (() -> Unit)? = null,
    onUploadDiagLog: (() -> Unit)? = null,
    onCheckUpdate: (() -> Unit)? = null,
    onNotice: ((String) -> Unit)? = null,
    probingGroup: ProviderGroup? = null,
    onProbeProvider: ((ProviderGroup) -> Unit)? = null,
) {
    var open by remember { mutableStateOf<OpenLine?>(null) }
    var hostedOpen by remember { mutableStateOf(false) }
    val hostedActive = settings.hosted.ready

    // 开启托管后四组自带密钥全部让位，收起已摊开的自带密钥表单，避免误操作。
    LaunchedEffect(hostedActive) {
        if (hostedActive) open = null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.paper)
            .windowInsetsPadding(WindowInsets.statusBars),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.screen)
                .height(44.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VocaBackButton(onClick = onDismiss)
            Spacer(Modifier.width(4.dp))
            Text("设置", style = Type.display, modifier = Modifier.weight(1f))
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.screen),
            verticalArrangement = Arrangement.spacedBy(Spacing.cardInner),
        ) {
            Group("账号") {
                HostedCard(
                    hosted = settings.hosted,
                    open = hostedOpen,
                    busy = hostedBusy,
                    otpCooldownSec = otpCooldownSec,
                    isOnline = isOnline,
                    trialTopupAvailable = trialTopupAvailable,
                    onToggleOpen = {
                        val next = !hostedOpen
                        hostedOpen = next
                        if (next) open = null
                    },
                    actions = hostedActions,
                    overlay = overlay,
                    onNotice = onNotice,
                )
            }
            ProviderSettingsSection(
                settings = settings,
                providers = providers,
                textProviders = textProviders,
                open = if (hostedActive) null else open,
                hostedActive = hostedActive,
                onHostedLocked = { onNotice?.invoke(HostedLockedNotice) },
                onOpenChange = { next ->
                    hostedOpen = false
                    open = next
                },
                onUpdate = onUpdate,
                onLoadModels = onLoadModels,
                probingGroup = probingGroup,
                onProbeProvider = onProbeProvider,
            )
            Group("打卡统计") { CheckInCard(checkIn) }
            Group("系统提示词") {
                ProseCard(
                    text = settings.prompt,
                    action = "编辑提示词",
                    onEdit = {
                        overlay?.show(
                            VocaModal.TextEditor(
                                title = "系统提示词",
                                initialText = settings.prompt,
                                singleLine = false,
                                confirmLabel = "保存",
                                secondaryLabel = "恢复默认",
                                onSecondary = { defaultPrompt },
                                onConfirm = { text -> onUpdate { it.copy(prompt = text) } },
                            ),
                        )
                    },
                )
            }
            Group("全局记忆") {
                ProseCard(
                    text = memory,
                    action = "编辑记忆",
                    onEdit = {
                        overlay?.show(
                            VocaModal.TextEditor(
                                title = "全局记忆",
                                initialText = memory,
                                singleLine = false,
                                confirmLabel = "保存",
                                secondaryLabel = "恢复默认",
                                onSecondary = { defaultMemory },
                                onConfirm = onUpdateMemory,
                            ),
                        )
                    },
                )
            }
            Group("关于") {
                SettingsAboutList(
                    overlay = overlay,
                    onOpenFeedback = onOpenFeedback,
                    onUploadDiagLog = onUploadDiagLog,
                    onCheckUpdate = onCheckUpdate,
                )
            }
            Spacer(Modifier.height(Spacing.sheet))
        }
    }
}

/** 一节是一行轴标加一张卡，节与节之间隔八个。 */
@Composable
internal fun Group(
    title: String,
    dimmed: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.cardInner),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(18.dp)
                .then(if (dimmed) Modifier.alpha(SettingsDisabledAlpha) else Modifier),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(title, style = Type.sectionLabel)
        }
        content()
    }
}

internal const val SettingsDisabledAlpha = 0.4f
private const val HostedLockedNotice = "已启用托管服务，请先切回自带密钥"

@Composable
internal fun SettingsCard(fill: Color = Palette.card, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = fill,
        shape = RoundedCornerShape(Radius.vocabCard),
        border = BorderStroke(1.dp, Palette.hairSoft),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(content = content)
    }
}

/** 一段整块交出去的中文叙述：角色提示词与全局记忆共用这张卡，点一下进编辑台。 */
@Composable
private fun ProseCard(text: String, action: String, onEdit: () -> Unit) {
    SettingsCard(fill = Palette.paper) {
        Pressable(modifier = Modifier.fillMaxWidth(), onClick = onEdit) {
            Column(Modifier.padding(horizontal = CardInset, vertical = 12.dp)) {
                // 提示词是所有会话共享的那一段，记忆是跨会话留下来的那一段，都是建连接时整段带走。
                Text(
                    text = text,
                    style = Type.promptProse,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = FluentIcons.Edit,
                        contentDescription = null,
                        tint = Palette.clayDeep,
                        modifier = Modifier.size(13.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(text = action, style = Type.captionClay)
                }
            }
        }
    }
}

private data class SettingsRowItem(
    val label: String,
    val value: String? = null,
    val onClick: (() -> Unit)?,
)

/** 标准纵向平铺设置列表：与上方分组共用纸面卡与缩进细边线，不另造底栏形态。 */
@Composable
private fun SettingsAboutList(
    overlay: OverlayController?,
    onOpenFeedback: (() -> Unit)?,
    onUploadDiagLog: (() -> Unit)?,
    onCheckUpdate: (() -> Unit)?,
) {
    val version = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    val rows = buildList {
        if (onOpenFeedback != null) add(SettingsRowItem("意见反馈", onClick = onOpenFeedback))
        if (onUploadDiagLog != null) add(SettingsRowItem("上传诊断日志", onClick = onUploadDiagLog))
        add(
            SettingsRowItem(
                label = if (onCheckUpdate != null) "检查更新" else "版本",
                value = version,
                onClick = onCheckUpdate,
            ),
        )
        add(
            SettingsRowItem(
                label = LegalContent.UserAgreementTitle,
                onClick = {
                    overlay?.show(
                        VocaModal.Document(
                            title = LegalContent.UserAgreementTitle,
                            body = LegalContent.UserAgreementBody,
                        ),
                    )
                },
            ),
        )
        add(
            SettingsRowItem(
                label = LegalContent.PrivacyPolicyTitle,
                onClick = {
                    overlay?.show(
                        VocaModal.Document(
                            title = LegalContent.PrivacyPolicyTitle,
                            body = LegalContent.PrivacyPolicyBody,
                        ),
                    )
                },
            ),
        )
    }
    SettingsCard {
        rows.forEachIndexed { index, item ->
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = CardInset)
                        .height(1.dp)
                        .background(Palette.hairSoft),
                )
            }
            SettingsActionRow(item = item)
        }
    }
}

@Composable
private fun SettingsActionRow(item: SettingsRowItem) {
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = CardInset, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.label,
                style = Type.uiInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (item.value != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = item.value,
                    style = Type.clockInk4,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.onClick != null) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = FluentIcons.ChevRight,
                    contentDescription = null,
                    tint = Palette.ink4,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
    if (item.onClick != null) {
        Pressable(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { role = Role.Button },
            onClick = item.onClick,
        ) {
            content()
        }
    } else {
        content()
    }
}

/**
 * 打卡热力图：一列一周、一行一个日子，行首是周一；左边一列十个宽的周标只标一三五，
 * 上面一行月份只在跨月那一列起字。格宽由卡片可用宽度除出来，182 个方块在一个 Canvas 里画完；
 * 点中某一格就把底下那行换成那天的日期与时长，不足一分钟写秒，并在格上套一圈墨色细边。
 */
@Composable
private fun CheckInCard(stats: CheckInWeeks) {
    var picked by remember(stats) { mutableStateOf<Pair<Int, Int>?>(null) }
    SettingsCard {
        Column(Modifier.padding(horizontal = CardInset, vertical = 12.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val axisWidth = 10.dp
                val gap = 3.dp
                val cell = (maxWidth - axisWidth - gap * CheckInWeeks.Columns) / CheckInWeeks.Columns
                val pitch = cell + gap
                Column {
                    Box(Modifier.fillMaxWidth().height(12.dp)) {
                        stats.monthLabels().forEach { entry ->
                            Text(
                                text = entry.label,
                                style = Type.heatAxis,
                                maxLines = 1,
                                modifier = Modifier.offset(x = axisWidth + gap + pitch * entry.column),
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Row {
                        Box(Modifier.width(axisWidth).height(cell * CheckInWeeks.Rows + gap * (CheckInWeeks.Rows - 1))) {
                            CheckInWeekdays.forEach { (row, label) ->
                                Text(
                                    text = label,
                                    style = Type.heatAxis,
                                    maxLines = 1,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.width(axisWidth).offset(y = pitch * row - 1.dp),
                                )
                            }
                        }
                        Spacer(Modifier.width(gap))
                        Canvas(
                            Modifier
                                .width(cell * CheckInWeeks.Columns + gap * (CheckInWeeks.Columns - 1))
                                .height(cell * CheckInWeeks.Rows + gap * (CheckInWeeks.Rows - 1))
                                .pointerInput(stats) {
                                    detectTapGestures { at ->
                                        val step = (cell + gap).toPx()
                                        val column = (at.x / step).toInt()
                                        val row = (at.y / step).toInt()
                                        if (column in 0 until CheckInWeeks.Columns && row in 0 until CheckInWeeks.Rows) {
                                            picked = if (picked == column to row) null else column to row
                                        }
                                    }
                                },
                        ) {
                            val step = (cell + gap).toPx()
                            val side = cell.toPx()
                            val corner = CornerRadius(2.dp.toPx())
                            stats.weeks.forEachIndexed { column, days ->
                                days.forEachIndexed { row, day ->
                                    drawRoundRect(
                                        color = Palette.heat[day.level.ordinal],
                                        topLeft = Offset(column * step, row * step),
                                        size = Size(side, side),
                                        cornerRadius = corner,
                                    )
                                }
                            }
                            picked?.let { (column, row) ->
                                val ring = 1.dp.toPx()
                                drawRoundRect(
                                    color = Palette.ink,
                                    topLeft = Offset(column * step - ring, row * step - ring),
                                    size = Size(side + ring * 2, side + ring * 2),
                                    cornerRadius = CornerRadius(3.dp.toPx()),
                                    style = Stroke(width = ring),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = picked?.let { (column, row) -> stats.weeks[column][row].readout() } ?: stats.summary(),
                        style = Type.clock.copy(color = if (picked != null) Palette.ink2 else Palette.ink4),
                    )
                }
            }
        }
    }
}

/** 周标只标一、三、五三行，七行都写反而更读不出来。 */
private val CheckInWeekdays = listOf(0 to "一", 2 to "三", 4 to "五")
