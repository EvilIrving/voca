package com.voca.speaker.ui.vocab

import com.voca.designsystem.*
import com.voca.designsystem.icon.FluentIcons

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.data.startOfLocalDay
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.domain.VocabFilter
import com.voca.speaker.domain.vocabPage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private const val SNAP_TRANSLATION_DP = 40f
private const val SNAP_VELOCITY_DPS = 650f
private const val FULL_SWIPE_FRACTION = 0.75f
private const val FULL_SWIPE_VELOCITY_DPS = 1000f
private val DELETE_BLOCK_WIDTH = 80.dp

// 筛选条展示顺序与夜光 E1 画板对齐：全部在前，今天与待复习跟在后面。
private val FilterOrder = listOf(VocabFilter.All, VocabFilter.Today, VocabFilter.Due)

@Composable
fun VocabScreen(
    cards: List<VocabCard>,
    onDismiss: () -> Unit,
    onSpeak: (VocabCard) -> Unit = {},
    onDelete: (String) -> Unit = {},
    onRestore: (VocabCard) -> Unit = {},
    onShowUndo: (String, () -> Unit) -> Unit = { _, _ -> },
    onStartBlindTest: () -> Unit = {},
    onOpenDetail: (VocabCard) -> Unit = {},
) {
    var filter by remember { mutableStateOf(VocabFilter.All) }
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var openId by remember { mutableStateOf<String?>(null) }

    var undoCard by remember { mutableStateOf<VocabCard?>(null) }
    val scope = rememberCoroutineScope()
    var undoJob by remember { mutableStateOf<Job?>(null) }

    fun performUndo(target: VocabCard) {
        if (undoCard?.id != target.id) return
        undoJob?.cancel()
        undoJob = null
        undoCard = null
        onRestore(target)
    }

    fun scheduleDelete(card: VocabCard) {
        if (openId == card.id) openId = null
        onDelete(card.word)
        undoCard = card
        undoJob?.cancel()
        undoJob = scope.launch {
            delay(5_000L)
            if (undoCard?.id == card.id) undoCard = null
        }
        onShowUndo("已删除") { performUndo(card) }
    }

    val todayStartMs = startOfLocalDay(System.currentTimeMillis())
    val page = remember(cards, todayStartMs, filter, query) {
        vocabPage(
            cards = cards,
            todayStart = todayStartMs,
            filter = filter,
            query = query,
        )
    }

    AmbientBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            VocaTopBar(
                kind = VocaTopBarKind.Back,
                title = "语块",
                onLeadingClick = onDismiss,
                trailingIcon = FluentIcons.Search,
                trailingDescription = "搜索",
                onTrailingClick = {
                    if (searchOpen) {
                        searchOpen = false
                        query = ""
                    } else {
                        searchOpen = true
                    }
                },
            )

            AnimatedVisibility(
                visible = searchOpen || query.isNotEmpty(),
                enter = expandVertically(VocaMotion.popupSizeSpec) + fadeIn(VocaMotion.popupProgressSpec),
                exit = shrinkVertically(VocaMotion.popupSizeSpec) + fadeOut(VocaMotion.popupProgressSpec),
            ) {
                VocaField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "搜索词或音标",
                    leadingIcon = FluentIcons.Search,
                    singleLine = true,
                    trailing = if (query.isNotEmpty()) {
                        {
                            VocaIconButton(
                                icon = FluentIcons.Dismiss,
                                contentDescription = "清空搜索",
                                size = 32.dp,
                                iconSize = 16.dp,
                                tintOverride = VocaTheme.colors.text3,
                                onClick = { query = "" },
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.padding(
                        start = VocaTheme.space.edge,
                        end = VocaTheme.space.edge,
                        top = 6.dp,
                        bottom = 6.dp,
                    ),
                )
            }

            if (cards.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                BlindTestHeroBanner(
                    dueCount = page.counts.due,
                    onStartBlindTest = onStartBlindTest,
                    modifier = Modifier.padding(horizontal = VocaTheme.space.edge),
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.padding(horizontal = VocaTheme.space.edge),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterOrder.forEach { option ->
                    val selected = filter == option
                    VocaPill(
                        label = "${option.label} ${page.counts[option]}",
                        fill = if (selected) VocaTheme.colors.text1 else VocaTheme.colors.surface,
                        contentColor = if (selected) VocaTheme.colors.canvas else VocaTheme.colors.text2,
                        height = 34.dp,
                        horizontalPadding = 14.dp,
                        textStyle = VocaTheme.type.label.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        onClick = { filter = option },
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = VocaTheme.space.edge,
                    end = VocaTheme.space.edge,
                    top = 12.dp,
                    bottom = VocaTheme.space.edge,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (page.sections.isEmpty()) {
                    item(key = "empty", contentType = "empty") {
                        Text(
                            text = emptyHint(query, filter),
                            style = VocaTheme.type.body.copy(color = VocaTheme.colors.text3),
                            modifier = Modifier.padding(top = VocaTheme.space.edge),
                        )
                    }
                }
                page.sections.forEach { section ->
                    item(key = "label-${section.bucket.name}", contentType = "label") {
                        Text(section.bucket.label, style = VocaTheme.type.sectionLabel)
                    }
                    items(
                        items = section.cards,
                        key = { "card-${it.id}" },
                        contentType = { "card" },
                    ) { card ->
                        SwipeableChunkCard(
                            card = card,
                            isOpen = openId == card.id,
                            onOpen = { openId = card.id },
                            onClose = { if (openId == card.id) openId = null },
                            onDelete = { scheduleDelete(card) },
                            onSpeak = onSpeak,
                            onOpenDetail = onOpenDetail,
                        )
                    }
                }
            }
        }
    }
}

/** 空结果的说明：带搜索时把当前档位名一起说出来，不然筛选在「今天」而命中在「待复习」时说不清为什么空。 */
internal fun emptyHint(query: String, filter: VocabFilter): String = when {
    query.isNotBlank() -> "${filter.label}里没有匹配的词"
    filter == VocabFilter.Today -> "今天还没有新词"
    filter == VocabFilter.Due -> "没有待复习的词"
    else -> "还没有生词，对话里出现的地道搭配会自己进来"
}

/** 例句中把目标语块标为青柠高亮，不区分大小写。 */
@Composable
internal fun vocaHighlighted(
    text: String,
    highlight: String,
    weight: FontWeight = FontWeight.Medium,
): AnnotatedString = buildAnnotatedString {
    val needle = highlight.trim()
    val start = if (needle.isEmpty()) -1 else text.indexOf(needle, ignoreCase = true)
    if (start < 0) {
        append(text)
        return@buildAnnotatedString
    }
    append(text.substring(0, start))
    withStyle(SpanStyle(color = VocaTheme.colors.you, fontWeight = weight)) {
        append(text.substring(start, start + needle.length))
    }
    append(text.substring(start + needle.length))
}

@Composable
private fun BlindTestHeroBanner(
    dueCount: Int,
    onStartBlindTest: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = VocaTheme.shapes.card
    val title = if (dueCount > 0) "待复习 $dueCount" else "语块盲测"
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(VocaTheme.colors.pronunciation.copy(alpha = 0.10f))
            .border(1.dp, VocaTheme.colors.pronunciation.copy(alpha = 0.35f), shape)
            .padding(start = 18.dp, top = 14.dp, end = 14.dp, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = FluentIcons.Flash,
            contentDescription = null,
            tint = VocaTheme.colors.pronunciation,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = title,
            style = VocaTheme.type.uiStrong.copy(
                fontSize = 16.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Bold,
                color = VocaTheme.colors.text1,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        PinkMediumButton(label = "盲测", onClick = onStartBlindTest)
    }
}

@Composable
private fun PinkMediumButton(
    label: String,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val sink by animateDpAsState(
        targetValue = if (pressed) 2.dp else 0.dp,
        animationSpec = tween(90),
        label = "pinkBtnSink",
    )
    val fill = if (pressed) {
        VocaTheme.colors.pronunciation.copy(
            red = VocaTheme.colors.pronunciation.red * 0.92f,
            green = VocaTheme.colors.pronunciation.green * 0.92f,
            blue = VocaTheme.colors.pronunciation.blue * 0.92f,
        )
    } else {
        VocaTheme.colors.pronunciation
    }
    Box(
        modifier = Modifier
            .offset(y = sink)
            .height(40.dp)
            .clip(VocaTheme.shapes.pill)
            .background(fill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = VocaTheme.type.uiStrong.copy(
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = VocaTheme.colors.canvas,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun SwipeableChunkCard(
    card: VocabCard,
    isOpen: Boolean,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    onDelete: () -> Unit,
    onSpeak: (VocabCard) -> Unit,
    onOpenDetail: (VocabCard) -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val deleteWidthPx = with(density) { DELETE_BLOCK_WIDTH.toPx() }
    val offsetAnim = remember { Animatable(0f) }
    var cardWidthPx by remember { mutableFloatStateOf(0f) }

    var dragBase by remember { mutableFloatStateOf(0f) }
    var dragDelta by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }

    LaunchedEffect(isOpen) {
        if (!isOpen && (offsetAnim.value != 0f || dragging)) {
            dragging = false
            dragDelta = 0f
            offsetAnim.animateTo(0f, spring(stiffness = 600f, dampingRatio = 1f))
        }
    }

    val shape = VocaTheme.shapes.card

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .onSizeChanged { cardWidthPx = it.width.toFloat() }
            .pointerInput(card.id) {
                val tracker = VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    dragBase = offsetAnim.value
                    dragDelta = 0f
                    scope.launch { offsetAnim.stop() }
                    tracker.resetTracking()

                    var horizontal = false
                    var vertical = false
                    val slopPx = 10.dp.toPx()

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break

                        val dx = change.position.x - down.position.x
                        val dy = change.position.y - down.position.y

                        if (!horizontal && !vertical) {
                            val ax = abs(dx)
                            val ay = abs(dy)
                            if (max(ax, ay) >= slopPx) {
                                if (ax > ay) {
                                    horizontal = true
                                    dragging = true
                                } else {
                                    vertical = true
                                    if (isOpen) onClose()
                                }
                            }
                        }

                        if (horizontal) {
                            dragDelta = dx
                            tracker.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                        }
                    }

                    if (!horizontal) return@awaitEachGesture

                    val currentOffset = (dragBase + dragDelta).coerceIn(-deleteWidthPx * 1.5f, 0f)
                    val translationDp = currentOffset / density.density
                    val velocityDpPerSec = tracker.calculateVelocity().x / density.density
                    val cardWidthDp = cardWidthPx / density.density

                    val magnitude = abs(translationDp)
                    val speed = if (velocityDpPerSec < 0) abs(velocityDpPerSec) else 0f

                    when {
                        magnitude >= cardWidthDp * FULL_SWIPE_FRACTION || speed >= FULL_SWIPE_VELOCITY_DPS -> {
                            dragging = false
                            dragDelta = 0f
                            onDelete()
                        }
                        magnitude >= SNAP_TRANSLATION_DP || speed >= SNAP_VELOCITY_DPS -> {
                            dragging = false
                            dragDelta = 0f
                            onOpen()
                            scope.launch {
                                offsetAnim.snapTo(currentOffset)
                                offsetAnim.animateTo(-deleteWidthPx, spring(stiffness = 600f, dampingRatio = 1f))
                            }
                        }
                        else -> {
                            dragging = false
                            dragDelta = 0f
                            onClose()
                            scope.launch {
                                offsetAnim.snapTo(currentOffset)
                                offsetAnim.animateTo(0f, spring(stiffness = 600f, dampingRatio = 1f))
                            }
                        }
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(VocaTheme.colors.danger),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Column(
                modifier = Modifier
                    .width(DELETE_BLOCK_WIDTH)
                    .fillMaxHeight()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = onDelete,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) {
                Icon(
                    imageVector = FluentIcons.Delete,
                    contentDescription = "删除",
                    tint = VocaTheme.colors.canvas,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "删除",
                    style = VocaTheme.type.label.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VocaTheme.colors.canvas,
                    ),
                )
            }
        }

        val displayOffset = if (dragging) {
            (dragBase + dragDelta).coerceIn(-deleteWidthPx * 1.5f, 0f)
        } else {
            offsetAnim.value
        }

        Surface(
            color = VocaTheme.colors.surface,
            shape = shape,
            border = BorderStroke(1.dp, VocaTheme.colors.strokeSubtle),
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(displayOffset.roundToInt(), 0) }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    if (isOpen) onClose() else onOpenDetail(card)
                },
        ) {
            ChunkCardContent(card = card, onSpeak = onSpeak)
        }
    }
}

@Composable
private fun ChunkCardContent(
    card: VocabCard,
    onSpeak: (VocabCard) -> Unit,
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = card.word,
                    style = VocaTheme.type.heading.copy(
                        fontSize = 20.sp,
                        lineHeight = 26.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = VocaTheme.colors.text1,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (card.phonetic.isNotBlank()) {
                    Text(
                        text = card.phonetic,
                        style = VocaTheme.type.ipa.copy(
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Normal,
                            color = VocaTheme.colors.text3,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            VocaIconButton(
                icon = FluentIcons.Speaker,
                contentDescription = "朗读",
                size = 32.dp,
                iconSize = 16.dp,
                fillOverride = VocaTheme.colors.surfaceElevated,
                tintOverride = VocaTheme.colors.text2,
                onClick = { onSpeak(card) },
            )
        }
        if (card.meaning.isNotBlank()) {
            Text(
                text = card.meaning,
                style = VocaTheme.type.body.copy(
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Normal,
                    color = VocaTheme.colors.text2,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (card.example.isNotBlank()) {
            Text(
                text = vocaHighlighted(
                    text = card.example,
                    highlight = card.highlight.ifBlank { card.word },
                    weight = FontWeight.Medium,
                ),
                style = VocaTheme.type.body.copy(
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    color = VocaTheme.colors.text3,
                ),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(2.dp))
        VocaMasteryBars(lit = card.mastery.ordinal + 1)
    }
}
