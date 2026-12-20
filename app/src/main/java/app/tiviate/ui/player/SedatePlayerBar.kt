package app.tiviate.ui.player

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.data.NowNext
import app.tiviate.data.db.ChannelEntity
import app.tiviate.player.PlaybackEngine
import app.tiviate.player.PlaybackState
import app.tiviate.player.SeekInfo
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.Clock
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.minutesLeft
import app.tiviate.ui.components.progressOf
import app.tiviate.ui.components.rememberNow
import app.tiviate.ui.search.headingCase
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tests: true keeps the older options panel on a TV (phones still have it), so the tests written for it go on testing
 * it. The test runner sets it; the bar's own tests turn it off.
 */
@Volatile var forcedOldOptionsPanel: Boolean = false

/** One row of the small list a bar button lifts above itself (Recent, Sleep Timer, Record). */
data class BarChoice(
    val tag: String,
    val title: String,
    /** Quiet words at the row's end (a time), or [SedateBar.TICK] beside the choice in use. */
    val mark: String? = null,
    /** Accent words before the title (a channel's number). */
    val lead: String? = null,
    /** A second line under the title (what is on). */
    val detail: String? = null,
    val onClick: () -> Unit,
)

/**
 * The list a bar button opens above itself, so the viewer stays in the bar. [fromBottom]: the first row is the lowest and
 * the one focused, the rest are reached with Up, four in view (Record: "Until It Ends" lowest, longer times above it).
 */
data class BarPopup(val tag: String, val rows: List<BarChoice>, val fromBottom: Boolean = false, val start: Int = 0, val title: String? = null)

/** Sedate TV's fullscreen bar on a TV: which buttons show, in what order, and where the progress line's marks sit. */
internal object SedateBar {
    const val ADVANCED = "option_advanced"
    const val RECENT = "option_recent"

    /** "Advanced" folds away once the focus has been off its buttons for this long. */
    const val FOLD_MS = 5_000L

    /** Sedate TV (round 6): a key this soon after the bar hid by itself brings the bar back instead of acting behind it. */
    const val REOPEN_MS = 1_200L

    /** Sedate TV (round 6): the smallest a button's words get to fit, as a part of their size. */
    const val LABEL_SHRINK = 0.78f

    /**
     * How long the bar waits after the last key: "Close the channel list and options after" ([settingSec]; 0 never), the
     * same time the channel list waits (round 8; it was at least 15 s for the bar alone).
     */
    fun hideMs(settingSec: Int): Long = app.tiviate.data.PanelTimeout.shown(settingSec, sedate = true) * 1_000L

    /** True when a key at [nowMs] came within [REOPEN_MS] of the bar hiding by itself at [hiddenAtMs] (0: it did not). */
    fun reopens(hiddenAtMs: Long, nowMs: Long): Boolean = hiddenAtMs > 0 && nowMs - hiddenAtMs in 0..REOPEN_MS

    /** Rows of a from-the-bottom list in view at once. */
    const val ROWS_IN_VIEW = 4

    /** The minutes Record offers past the programme's end, and to add to a recording that runs. */
    val LONGER = listOf(5, 10, 15, 30, 60, 90, 120)

    /**
     * The buttons that may show: [available] without the [hidden] ones. With no TV guide to open (its side menu is the
     * other way to Settings), Settings and Channels show even when hidden, so no box is left without a way to them.
     */
    private fun shown(available: List<String>, hidden: Set<String>): List<String> {
        val kept = if ("option_guide" !in available) setOf("option_settings", "option_channels") else emptySet()
        return available.filter { it !in hidden || it in kept }
    }

    /** The buttons inside "Advanced", in the viewer's order. */
    fun members(available: List<String>, order: List<String>, hidden: Set<String>, advanced: Set<String>): List<String> =
        shown(available, hidden).filter { it in advanced }.sortedBy { optionOrder(order, it) }

    /**
     * The bar's buttons, left to right. Folded, "Advanced" is one button; [open], its buttons stand in its place and it is
     * gone. With nothing inside, there is no "Advanced".
     */
    fun tiles(available: List<String>, order: List<String>, hidden: Set<String>, advanced: Set<String>, open: Boolean): List<String> {
        val inside = members(available, order, hidden, advanced)
        val bar = shown(available, hidden).filter { it !in advanced && it != ADVANCED } +
            if (inside.isNotEmpty() && ADVANCED !in hidden) listOf(ADVANCED) else emptyList()
        return bar.sortedBy { optionOrder(order, it) }.flatMap { if (it == ADVANCED && open) inside else listOf(it) }
    }

    /** A button's name in the bar: three are shortened to stay on one line, all read in title case. */
    fun title(tag: String, title: String): String = when (tag) {
        "option_exit" -> t("Exit")
        "option_channel" -> t("This Channel")
        "option_pip" -> t("Mini Picture")
        else -> headingCase(title)
    }

    private val CASED_VALUES = setOf("option_playpause", "option_favorite", "option_sleep", "option_stats", "option_record", "option_audio", "option_subtitles", RECENT, ADVANCED)

    /** The small line under a button's name; the app's own words in title case, a channel's or a track's name as it is. */
    fun value(tag: String, value: String?): String? = if (tag in CASED_VALUES) value?.let { headingCase(it) } else value

    /**
     * The one progress line: [play] is where the viewer is. Behind live, [live] is where live TV is and [held] where the
     * rewind's oldest picture is (the pale band runs from there to [live]). All as parts of the line, 0 to 1.
     */
    data class Line(val play: Float, val live: Float? = null, val held: Float? = null, val behindMs: Long = 0, val head: Boolean = false)

    /** Live TV during the programme [startMs] to [stopMs]; [seek] is the rewind window, null without one. */
    fun line(startMs: Long, stopMs: Long, nowMs: Long, seek: SeekInfo?): Line {
        val live = progressOf(startMs, stopMs, nowMs)
        val behind = behindMs(seek)
        if (behind == 0L || stopMs <= startMs) return Line(live)
        val span = (stopMs - startMs).toFloat()
        fun at(ms: Long) = ((ms - startMs) / span).coerceIn(0f, 1f)
        return Line(play = at(nowMs - behind), live = live, held = at(nowMs - seek!!.durationMs), behindMs = behind, head = true)
    }

    /** Live TV with nothing in the guide: the line is the rewind window itself, live at its end. */
    fun line(seek: SeekInfo?): Line? {
        if (seek == null || !seek.live || seek.durationMs <= 0) return null
        val behind = behindMs(seek)
        return Line(play = (seek.positionMs.toFloat() / seek.durationMs).coerceIn(0f, 1f), live = 1f, held = 0f, behindMs = behind, head = true)
    }

    /** A programme from the archive: where the viewer is in it. */
    fun archiveLine(seek: SeekInfo?, totalMs: Long): Line =
        Line(play = if (seek == null || totalMs <= 0) 0f else (seek.positionMs.toFloat() / totalMs).coerceIn(0f, 1f), head = seek != null)

    /**
     * How far behind live the viewer is; 0 at the live edge or with no rewind. Only once the viewer paused or moved
     * back ([SeekInfo.rewound]): a live stream plays a little behind its end by itself, and that is not "behind".
     */
    fun behindMs(seek: SeekInfo?): Long =
        if (seek == null || !seek.live || !seek.rewound) 0 else (seek.durationMs - seek.positionMs).coerceAtLeast(0)

    /**
     * Sedate TV (round 8): the small line under Pause. How far behind live, only once the viewer paused or rewound this
     * channel ([behindMs] is 0 otherwise, and again after Back to Live or another channel); nothing else, so the button
     * reads just "Pause" (it showed the stream's own few seconds behind its end, "−0:19"). Paused, or in the archive, the
     * card keeps its own words ([own]).
     */
    fun pauseValue(paused: Boolean, archive: Boolean, behindMs: Long, own: String?): String? = when {
        paused || archive -> own
        behindMs > 0 -> tf("%s behind", clock(behindMs))
        else -> null
    }

    /** "5 min", "1 hour", "1 hour 30 min", "2 hours": a length in the lists, in words (the caller sets the case). */
    fun length(minutes: Int): String {
        val hours = when (val h = minutes / 60) { 0 -> null; 1 -> t("1 hour"); else -> tf("%d hours", h) }
        val rest = (minutes % 60).takeIf { it > 0 || hours == null }?.let { tf("%d min", it) }
        return listOfNotNull(hours, rest).joinToString(" ")
    }

    /**
     * Sedate TV (round 8): the mark beside the choice in use, as the app's other lists tick theirs. The Sleep Timer list
     * said "Set" beside Off, which read as an action.
     */
    const val TICK = "✓"

    /** The Sleep Timer step the viewer chose last (the timer is the app's, so this is too): the list ticks it. */
    var sleepStep: Int? = null

    /**
     * Record's list with the programme on air ending at [untilMs]: "Until it ends" lowest, the longer ends above it.
     * Each pair is the minutes past the end (0 = until it ends) and the time the recording would stop.
     */
    fun recordEnds(untilMs: Long): List<Pair<Int, Long>> = listOf(0 to untilMs) + LONGER.map { it to untilMs + it * 60_000L }

    /** Sedate TV (round 6): the programme on air ends this soon, so Record also offers to go on to the end of the next one. */
    const val NEXT_WITHIN_MS = 10 * 60_000L

    /** One row of Record's list for the programme on air: [kind] says which words it shows; [untilMs] the stop time. */
    data class RecordEnd(val kind: Kind, val untilMs: Long, val minutes: Int = 0) {
        enum class Kind { UNTIL_END, NEXT_END, LONGER }
    }

    /**
     * Sedate TV (round 6): Record's list when the guide knows when the programme on air ends ([stopMs], after [nowMs]):
     * "Until It Ends" always (round 6 left it out under 5 min to go), "Until the Next Program Ends" when it ends within
     * [NEXT_WITHIN_MS] and the guide knows the next one ([nextStopMs]), then the longer ends. Each stop gets [lateMs]
     * ("Keep recording after the end"). [start] is the row focused: the next programme when this one is nearly over.
     */
    fun recordChoices(nowMs: Long, stopMs: Long, nextStopMs: Long?, lateMs: Long): Pair<List<RecordEnd>, Int> {
        val end = stopMs + lateMs
        val next = nextStopMs?.takeIf { stopMs - nowMs <= NEXT_WITHIN_MS && it > stopMs }?.plus(lateMs)
        val rows = listOf(RecordEnd(RecordEnd.Kind.UNTIL_END, end)) +
            listOfNotNull(next?.let { RecordEnd(RecordEnd.Kind.NEXT_END, it) }) +
            LONGER.map { RecordEnd(RecordEnd.Kind.LONGER, end + it * 60_000L, it) }
        return rows to if (next != null) 1 else 0
    }

    /** Minutes from [nowMs] to [untilMs], rounded up ("4 min" with 3 min 10 s to go), at least 1. */
    fun minutesTo(nowMs: Long, untilMs: Long): Int = (((untilMs - nowMs).coerceAtLeast(0) + 59_999) / 60_000).toInt().coerceAtLeast(1)
}

private const val STEP_MS = 10_000L
private val TileShape = RoundedCornerShape(6.dp)
private val PanelShape = RoundedCornerShape(9.dp)
private val Edge = 18.dp

/**
 * Sedate TV, fullscreen on a TV (Down, Menu or a long OK): what is on, one progress line that also shows the rewind, and
 * a row of buttons. "Advanced" unfolds its buttons in its own place; Recent, Sleep Timer and Record lift a small list
 * above themselves ([popups], by the button's tag) so the viewer never leaves the bar. Every other button runs its
 * [OptionItem].
 */
@Composable
fun SedateOptionsBar(
    channel: ChannelEntity?,
    info: NowNext?,
    playback: PlaybackState,
    showNumber: Boolean,
    requestInfo: (String) -> Unit,
    options: List<OptionItem>,
    order: List<String>,
    hidden: Set<String>,
    advanced: Set<String>,
    popups: Map<String, BarPopup>,
    focusTag: String,
    engine: PlaybackEngine,
    catchup: app.tiviate.player.PlayerController.CatchupPlay? = null,
    number: Int? = null,
    source: String? = null,
    wrap: Boolean = false,
    onUse: (tag: String) -> Unit = {},
    /** A key was pressed in one of the lists (they are windows of their own): the bar's idle clock starts again. */
    onActivity: () -> Unit = {},
    /** Sedate TV (round 6): buttons that stay in their place with nothing to do yet (Last Channel), drawn faint. */
    dimmed: Set<String> = emptySet(),
    /** Sedate TV (round 6): the focused button, so the bar comes back on it after hiding by itself. */
    onFocused: (tag: String) -> Unit = {},
) {
    val available = options.map { it.tag }
    val inside = SedateBar.members(available, order, hidden, advanced)
    // Back from a picker one of the Advanced buttons opened: they are still unfolded, with that button focused.
    var open by remember { mutableStateOf(focusTag in inside) }
    val tags = SedateBar.tiles(available, order, hidden, advanced, open)
    val byTag = options.associateBy { it.tag }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    fun requester(tag: String) = requesters.getOrPut(tag) { FocusRequester() }
    var focusedTag by remember { mutableStateOf<String?>(null) }
    var popup by remember { mutableStateOf<String?>(null) }
    val first = focusTag.takeIf { it in tags } ?: "option_playpause".takeIf { it in tags } ?: tags.firstOrNull()
    // The button the focus should go to next (the row is scrolled to it first: a button out of view is not there to focus).
    var wanted by remember { mutableStateOf(first) }
    val rowState = rememberLazyListState((tags.indexOf(first) - 3).coerceAtLeast(0))
    val scope = rememberCoroutineScope()

    LaunchedEffect(channel?.epgRef) { channel?.epgRef?.let(requestInfo) }
    LaunchedEffect(wanted, tags) {
        val tag = wanted ?: return@LaunchedEffect
        val i = tags.indexOf(tag)
        if (i < 0) return@LaunchedEffect
        if (rowState.layoutInfo.visibleItemsInfo.none { it.index == i }) rowState.scrollToItem((i - 3).coerceAtLeast(0))
        focusSoon(requester(tag))
        wanted = null
    }
    // GitHub #82: "Back to Live" removes its own button; the focus would stay on nothing and the remote do nothing.
    LaunchedEffect(tags) { if (focusedTag != null && focusedTag !in tags && wanted == null) wanted = "option_playpause".takeIf { it in tags } ?: tags.firstOrNull() }
    // Advanced stays unfolded while the viewer is on one of its buttons (or in a list one of them opened).
    LaunchedEffect(open, focusedTag, popup) {
        if (open && popup == null && focusedTag !in inside) {
            delay(SedateBar.FOLD_MS)
            open = false
        }
    }
    BackHandler(enabled = open) { open = false; wanted = SedateBar.ADVANCED }

    val rise = remember { Animatable(if (ThemeState.animations) 1f else 0f) }
    LaunchedEffect(Unit) { rise.animateTo(0f, tween(260)) }
    val density = LocalDensity.current
    val now = rememberNow()
    // Sedate TV (round 6): one reading of the rewind for the line and the Pause button, so their "behind" times agree (they
    // were read apart and differed by about 5 s).
    var seek by remember { mutableStateOf(engine.seekInfo()) }
    LaunchedEffect(engine) { while (true) { seek = engine.seekInfo(); delay(500) } }
    val behind = SedateBar.behindMs(seek)

    Box(Modifier.fillMaxSize().testTag("options_panel"), contentAlignment = Alignment.BottomStart) {
        Box(Modifier.fillMaxWidth().height(300.dp).background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.5f)))))
        Column(
            Modifier.fillMaxWidth().padding(start = Tokens.SafeMargin, end = Tokens.SafeMargin, bottom = Tokens.SafeMargin)
                .graphicsLayer { translationY = rise.value * with(density) { 20.dp.toPx() }; alpha = 1f - rise.value }
                .background(Tokens.Scrim, PanelShape).padding(vertical = Edge).testTag("sedate_bar"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            channel?.let {
                BarInfo(it, info, playback, showNumber, now, source, catchup, number, engine, onActivity, Modifier.padding(horizontal = Edge), seek, onSeekChanged = { seek = engine.seekInfo() })
            }
            val fontScale = density.fontScale
            val tileHeight = maxOf(57.dp, 28.dp + 30.dp * fontScale)
            val tileWidth = 93.dp * maxOf(1f, fontScale)
            Box(Modifier.fillMaxWidth()) {
                LazyRow(
                    state = rowState,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    contentPadding = PaddingValues(horizontal = Edge, vertical = 4.dp),
                    modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { e ->
                        val last = tags.lastIndex
                        val at = tags.indexOf(focusedTag)
                        val target = when {
                            !wrap || last < 1 || e.type != KeyEventType.KeyDown || e.nativeKeyEvent.repeatCount != 0 -> null
                            e.key == Key.DirectionRight && at == last -> 0
                            e.key == Key.DirectionLeft && at == 0 -> last
                            else -> null
                        } ?: return@onPreviewKeyEvent false
                        scope.launch { rowState.scrollToItem(target); wanted = tags[target] }
                        true
                    },
                ) {
                    itemsIndexed(tags, key = { _, tag -> tag }) { _, tag ->
                        val o = byTag[tag]
                        val title = if (tag == SedateBar.ADVANCED) t("Advanced") else SedateBar.title(tag, o?.title ?: tag)
                        val value = when {
                            tag == SedateBar.ADVANCED -> tf("%d more", inside.size)
                            tag == "option_playpause" -> SedateBar.pauseValue(playback.isPaused, catchup != null, behind, o?.value)
                            else -> o?.value
                        }
                        Box(if (ThemeState.animations) Modifier.animateItem() else Modifier) {
                            FocusSurface(
                                onClick = {
                                    onUse(tag)
                                    when {
                                        tag == SedateBar.ADVANCED -> { open = true; wanted = inside.firstOrNull() }
                                        tag in popups -> popup = tag
                                        else -> o?.onClick?.invoke()
                                    }
                                },
                                modifier = Modifier.focusRequester(requester(tag)).onFocusChanged { if (it.isFocused) { focusedTag = tag; onFocused(tag) } }
                                    .width(tileWidth).height(tileHeight).testTag(tag),
                                container = Tokens.Raised.copy(alpha = 0.92f),
                                shape = TileShape,
                            ) {
                                Column(
                                    Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 4.dp).graphicsLayer { alpha = if (tag in dimmed) 0.45f else 1f },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                                ) {
                                    // Paused: the button reads "Play", so it shows the play glyph.
                                    Icon(if (tag == "option_playpause" && playback.isPaused) Icons.Rounded.PlayArrow else optionIcon(tag), contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(17.dp))
                                    // Sedate TV (round 6): a long name or value shrinks a little to fit ("Test This Cha..."), the same
                                    // way on every button; only past the smallest size does it end in "...".
                                    BarLabel(title, TextStyle(color = Tokens.Text, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center))
                                    SedateBar.value(tag, value)?.let {
                                        BarLabel(it, TextStyle(color = Tokens.Cyan, fontSize = 10.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center))
                                    }
                                }
                            }
                            val list = popups[tag]
                            if (popup == tag && list != null) BarList(list, tileHeight, onClose = { popup = null }, onActivity = onActivity)
                        }
                    }
                }
                // The row runs on past the panel's edge: a fade says there is more that way.
                val fade = Color.Black.copy(alpha = 0.9f)
                if (rowState.canScrollBackward) Box(Modifier.align(Alignment.CenterStart).width(27.dp).height(tileHeight + 8.dp).background(Brush.horizontalGradient(listOf(fade, Color.Transparent))))
                if (rowState.canScrollForward) Box(Modifier.align(Alignment.CenterEnd).width(54.dp).height(tileHeight + 8.dp).background(Brush.horizontalGradient(listOf(Color.Transparent, fade))))
            }
        }
    }
}

/** Sedate TV (round 6): one line of a bar button, shrunk step by step down to [SedateBar.LABEL_SHRINK] of its size to fit. */
@Composable
private fun BarLabel(text: String, style: TextStyle) {
    val max = style.fontSize
    androidx.compose.foundation.text.BasicText(
        text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis,
        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = max * SedateBar.LABEL_SHRINK, maxFontSize = max, stepSize = 0.25.sp),
    )
}

/** Logo, number and name, the programme with its times, the clock over the minutes left, the one line, and what is next. */
@Composable
private fun BarInfo(
    channel: ChannelEntity, info: NowNext?, playback: PlaybackState, showNumber: Boolean, now: Long, source: String?,
    catchup: app.tiviate.player.PlayerController.CatchupPlay?, number: Int?, engine: PlaybackEngine, onActivity: () -> Unit, modifier: Modifier,
    seek: SeekInfo?, onSeekChanged: () -> Unit,
) {
    val current = info?.now
    val quiet = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(15.dp)) {
            ChannelLogo(channel, 52.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                // "Show playlist and group name"
                source?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = quiet) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (showNumber) Text("${number ?: channel.number}", style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Bold))
                    Text(channel.name, modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = 21.sp, fontWeight = FontWeight.Bold))
                    if (ThemeState.showStreamBadges) streamLine(playback)?.let { Text(it, maxLines = 1, style = quiet.copy(fontWeight = FontWeight.Medium), modifier = Modifier.testTag("stream_badges")) }
                }
                val times = when {
                    catchup != null -> "${formatTime(catchup.startMs)} – ${formatTime(catchup.stopMs)}" to (catchup.title ?: t("Catch-up"))
                    current != null -> "${formatTime(current.startMs)} – ${formatTime(current.stopMs)}" to current.title
                    else -> null
                }
                if (times == null) Text(t("No programme information"), style = TextStyle(color = Tokens.TextSecondary, fontSize = 13.sp))
                else Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(times.first, maxLines = 1, style = TextStyle(color = Tokens.TextSecondary, fontSize = 13.sp))
                    Text(times.second, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold))
                }
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Clock(TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
                if (catchup == null && current != null) Text(tf("%d min left", minutesLeft(current.stopMs, now)), style = quiet)
            }
        }
        val line = when {
            catchup != null -> SedateBar.archiveLine(seek, (catchup.stopMs - catchup.startMs).coerceAtLeast(1))
            current != null -> SedateBar.line(current.startMs, current.stopMs, now, seek)
            else -> SedateBar.line(seek)
        }
        if (line != null) BarLine(line, seekable = seek != null, engine = engine, onUse = { onActivity(); onSeekChanged() })
        val next = if (catchup == null) info?.next else null
        val behind = when {
            catchup != null -> seek?.let { "${clock(it.positionMs)} / ${clock((catchup.stopMs - catchup.startMs).coerceAtLeast(0))}" }
            line != null && line.behindMs > 0 -> tf("%s behind live", clock(line.behindMs))
            else -> null
        }
        if (next != null || behind != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(next?.let { tf("Next: %s  %s", formatTime(it.startMs), it.title) } ?: "", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = quiet)
            behind?.let { Text(it, maxLines = 1, style = quiet.copy(color = Tokens.Cyan, fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(start = 12.dp).testTag("behind_live")) }
        }
    }
}

/** "1080p · 30 fps · AAC Stereo", or null before the stream has said. */
private fun streamLine(p: PlaybackState): String? = buildList {
    if (p.videoHeight > 0) add(resolutionLabel(p.videoHeight))
    p.frameRate?.let { add("${"%.0f".format(it)} fps") }
    p.audioLabel?.let { add(it) }
}.joinToString(" · ").ifEmpty { null }

/**
 * The one line. Live: how far the programme is. Behind live: the accent runs to where the viewer is and ends in a dot,
 * a white tick marks live, and a pale band shows what the rewind holds. With the line focused, Left and Right move
 * 10 seconds, faster the longer they are held (as the old seek bar did).
 */
@Composable
private fun BarLine(line: SedateBar.Line, seekable: Boolean, engine: PlaybackEngine, onUse: () -> Unit) {
    val scope = rememberCoroutineScope()
    var holding by remember { mutableStateOf<Job?>(null) }
    var heldSince by remember { mutableLongStateOf(0L) }
    fun jump(deltaMs: Long) { engine.seekBy(deltaMs); onUse() }
    fun holdStep(): Long = when (SystemClock.elapsedRealtime() - heldSince) {
        in Long.MIN_VALUE..1_500 -> STEP_MS
        in 1_500..4_000 -> 30_000L
        in 4_000..9_000 -> 60_000L
        in 9_000..16_000 -> 3 * 60_000L
        else -> 10 * 60_000L
    }
    fun startHold(direction: Int) {
        jump(direction * STEP_MS)
        heldSince = SystemClock.elapsedRealtime()
        holding?.cancel()
        holding = scope.launch { while (true) { delay(300); jump(direction * holdStep()) } }
    }
    fun stopHold() { holding?.cancel(); holding = null }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val moving = ThemeState.animations
    val play by animateFloatAsState(line.play, tween(if (moving) 400 else 0), label = "play")
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(18.dp)
            .then(
                if (!seekable) Modifier else Modifier
                    .onKeyEvent { e ->
                        when (e.key) {
                            // KeyUp matters here: it is what ends a held arrow's stepping.
                            Key.DirectionLeft, Key.DirectionRight -> {
                                if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) startHold(if (e.key == Key.DirectionLeft) -1 else 1)
                                else if (e.type == KeyEventType.KeyUp) stopHold()
                                true
                            }
                            Key.DirectionUp, Key.DirectionDown -> { if (e.type == KeyEventType.KeyDown) stopHold(); false }
                            else -> false
                        }
                    }
                    .focusable(interactionSource = interaction),
            )
            .then(if (focused) Modifier.border(1.5.dp, Tokens.Selector, TileShape) else Modifier)
            .padding(horizontal = if (focused) 6.dp else 0.dp)
            .testTag("seek_line"),
        contentAlignment = Alignment.CenterStart,
    ) {
        val width = maxWidth
        Box(Modifier.fillMaxWidth().height(3.dp).background(Tokens.Outline, CircleShape))
        Box(Modifier.width(width * play).height(3.dp).background(Tokens.Cyan, CircleShape))
        val live = line.live
        val held = line.held
        if (live != null && held != null && live > held) {
            Box(Modifier.offset(x = width * held).width(width * (live - held)).height(7.dp).background(Color.White.copy(alpha = 0.3f), CircleShape).testTag("rewind_held"))
        }
        if (line.head) {
            val halo = if (!moving) 0.25f else {
                val breathing = rememberInfiniteTransition(label = "head")
                val a by breathing.animateFloat(0.3f, 0.08f, infiniteRepeatable(tween(1_200), RepeatMode.Reverse), label = "halo")
                a
            }
            val dot = if (focused) 12.dp else 10.dp
            Box(Modifier.offset(x = (width * play - (dot + 6.dp) / 2).coerceAtLeast(0.dp)).size(dot + 6.dp).background(Tokens.Cyan.copy(alpha = halo), CircleShape), contentAlignment = Alignment.Center) {
                Box(Modifier.size(dot).background(Tokens.Cyan, CircleShape))
            }
        }
        if (live != null) Box(Modifier.offset(x = (width * live - 1.dp).coerceAtLeast(0.dp)).width(1.5.dp).height(10.dp).background(Tokens.Text, CircleShape).testTag("live_tick"))
    }
}

/** The list a button lifts above itself. A window of its own, so the arrows stay inside it; Back closes it. */
@Composable
private fun BarList(list: BarPopup, above: Dp, onClose: () -> Unit, onActivity: () -> Unit) {
    val density = LocalDensity.current
    val offset = with(density) { IntOffset(-6.dp.roundToPx(), -(above + 6.dp).roundToPx()) }
    Popup(alignment = Alignment.BottomStart, offset = offset, onDismissRequest = onClose, properties = PopupProperties(focusable = true)) {
        val first = remember { FocusRequester() }
        val state = rememberLazyListState()
        // A new window gives its focus to its topmost row once it is the one in front: the starting row is asked for
        // again then (Record starts on its lowest row).
        val inFront = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(inFront) {
            focusSoon(first)
            if (list.fromBottom) state.scrollToItem(0)
        }
        val rise = remember { Animatable(if (ThemeState.animations) 1f else 0f) }
        LaunchedEffect(Unit) { rise.animateTo(0f, tween(180)) }
        val twoLines = list.rows.any { it.detail != null }
        val rowHeight = (if (twoLines) 42.dp else 32.dp) * maxOf(1f, density.fontScale)
        val gap = 5.dp
        Column(
            Modifier.width(if (twoLines) 255.dp else 225.dp)
                .graphicsLayer { translationY = rise.value * with(density) { 10.dp.toPx() }; alpha = 1f - rise.value }
                .background(Tokens.Surface, PanelShape).border(1.dp, Tokens.Outline, PanelShape).padding(8.dp)
                .onPreviewKeyEvent { onActivity(); false }.testTag(list.tag),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            list.title?.let { Text(it, maxLines = 1, style = TextStyle(color = Tokens.TextSecondary, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(start = 4.dp, bottom = 2.dp)) }
            @Composable
            fun row(i: Int, c: BarChoice) {
                FocusSurface(
                    onClick = { onClose(); c.onClick() },
                    modifier = (if (i == list.start) Modifier.focusRequester(first) else Modifier).fillMaxWidth().height(rowHeight).testTag(c.tag),
                    container = Tokens.Raised,
                    shape = TileShape,
                    scale = 1f,
                ) {
                    Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        c.lead?.let { Text(it, maxLines = 1, style = TextStyle(color = Tokens.Cyan, fontSize = 11.5.sp, fontWeight = FontWeight.Bold), modifier = Modifier.width(34.dp)) }
                        Column(Modifier.weight(1f)) {
                            Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold))
                            c.detail?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = 10.sp)) }
                        }
                        c.mark?.let { Text(it, maxLines = 1, style = if (it == SedateBar.TICK) TextStyle(color = Tokens.Cyan, fontSize = 13.sp, fontWeight = FontWeight.Bold) else TextStyle(color = Tokens.TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Medium)) }
                    }
                }
            }
            if (list.fromBottom) {
                // The longer times are above: a small arrow says so while there are some out of view.
                Box(Modifier.fillMaxWidth().height(10.dp), contentAlignment = Alignment.Center) {
                    if (state.canScrollForward) Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = null, tint = Tokens.TextSecondary, modifier = Modifier.size(14.dp))
                }
                val inView = minOf(SedateBar.ROWS_IN_VIEW, list.rows.size)
                LazyColumn(state = state, reverseLayout = true, verticalArrangement = Arrangement.spacedBy(gap), modifier = Modifier.height(rowHeight * inView + gap * (inView - 1))) {
                    itemsIndexed(list.rows, key = { _, c -> c.tag }) { i, c -> row(i, c) }
                }
            } else {
                list.rows.forEachIndexed { i, c -> row(i, c) }
            }
        }
    }
}
