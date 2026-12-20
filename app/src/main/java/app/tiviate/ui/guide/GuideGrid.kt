package app.tiviate.ui.guide

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.testTag
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.tiviate.core.match.ProgrammeKind
import app.tiviate.core.match.ProgrammeKinds
import app.tiviate.core.xmltv.XmltvProgramme
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.GuideHighlight
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.components.minutesLeft

val GUIDE_ROW_HEIGHT = 58.dp

/**
 * A row height that fills [available] with whole rows (discussion #78: 4½ rows showed, the last one cut): one row more
 * than fits at the usual height, each a little lower, as long as a row stays at least 48 dp.
 */
fun wholeRowHeight(available: Dp, usual: Dp = GUIDE_ROW_HEIGHT, smallest: Dp = 48.dp): Dp {
    if (available <= 0.dp) return usual
    var rows = kotlin.math.ceil(available / usual - 0.001f).toInt().coerceAtLeast(1) // an exact fit isn't one row more
    if (available / rows < smallest) rows = (rows - 1).coerceAtLeast(1)
    return available / rows
}
val GUIDE_CHANNEL_WIDTH = 250.dp

/** Minimalist: denser rows (still 48 dp, a phone's touch target) and the least a row may shrink to on a TV. */
val MINIMAL_ROW_HEIGHT = 48.dp
val MINIMAL_SMALLEST_ROW = 40.dp

/** A guide row's usual height for the chosen text size: taller rows for bigger text (discussion #20, Skmlog). */
fun guideRowHeight(fontScale: Float): Dp = (if (Tokens.minimal) MINIMAL_ROW_HEIGHT else GUIDE_ROW_HEIGHT) * fontScale.coerceAtLeast(1f)

/** The guide's text scale: its own size if set (Reddit, dberthia), else the app's. */
fun guideScale(s: app.tiviate.data.AppSettings): Float = (s.guideFontSize ?: s.fontSize).scale

/** Settings → TV guide font size: the app's size, then Small … Largest, then the app's again. */
fun nextGuideFontSize(current: app.tiviate.data.FontSize?): app.tiviate.data.FontSize? =
    if (current == null) app.tiviate.data.FontSize.entries.first() else app.tiviate.data.FontSize.entries.getOrNull(current.ordinal + 1)

/** Draws [content] at the guide's own text size (the app's whole text size is set once, at the root). */
@Composable
fun GuideTextSize(s: app.tiviate.data.AppSettings, content: @Composable () -> Unit) {
    val own = s.guideFontSize
    val d = androidx.compose.ui.platform.LocalDensity.current
    val density = if (own == null || own == s.fontSize) d else androidx.compose.ui.unit.Density(d.density, d.fontScale / s.fontSize.scale * own.scale)
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density, content = content)
}

/** Time ruler over the programme columns: one label per slot. */
@Composable
fun GuideHeader(viewStartMs: Long, windowMs: Long, slotMs: Long, stripWidth: Dp, dayLabel: String, channelWidth: Dp = GUIDE_CHANNEL_WIDTH, slide: (() -> Float)? = null, nowMs: Long? = null) {
    // The time now in a bubble over the now line.
    val nowX = nowMs?.takeIf { it >= viewStartMs && it < viewStartMs + windowMs }?.let { stripWidth * ((it - viewStartMs).toFloat() / windowMs) }
    // A dragged guide stops anywhere (20:02: the phone, or a TV with a touch screen or air mouse): the labels stay on the
    // half hours; one partly scrolled away is left out.
    val first = viewStartMs + Math.floorMod(-(viewStartMs + java.util.TimeZone.getDefault().getOffset(viewStartMs)), slotMs)
    val slots = generateSequence(first) { it + slotMs }.takeWhile { it < viewStartMs + windowMs }.toList()
    Row(Modifier.fillMaxWidth().height(if (Tokens.minimal) 30.dp else 36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(dayLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(channelWidth).padding(start = if (channelWidth < 120.dp) 6.dp else 16.dp), style = TextStyle(color = Tokens.Cyan, fontSize = if (channelWidth < 120.dp) Tokens.CaptionSize else Tokens.BodySize, fontWeight = FontWeight.SemiBold))
        Layout(
            content = {
                for (t in slots) Text(formatTime(t), maxLines = 1, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
                if (nowX != null && nowMs != null) {
                    Text(
                        formatTime(nowMs), maxLines = 1,
                        // Minimalist: plain accent text, no filled bubble.
                        modifier = (if (Tokens.minimal) Modifier else Modifier.background(Tokens.Cyan, Tokens.PillShape).padding(horizontal = 9.dp, vertical = 2.dp)).testTag("guide_now_time"),
                        style = TextStyle(color = if (Tokens.minimal) Tokens.Cyan else Tokens.Background, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold),
                    )
                }
            },
            modifier = Modifier.width(stripWidth).fillMaxHeight().clipToBounds().slide(slide),
        ) { items, c ->
            // Measured, not guessed: a label is left out when it would touch the bubble or the label before it (a narrow
            // guide with the menus open, a long time format).
            val loose = c.copy(minWidth = 0, minHeight = 0)
            val labels = items.take(slots.size).map { it.measure(loose) }
            val bubble = items.getOrNull(slots.size)?.measure(loose)
            val strip = stripWidth.roundToPx()
            val gap = 8.dp.roundToPx()
            // Centred on the now line, kept inside the strip at its edges.
            val bubbleX = if (bubble != null && nowX != null) (nowX.roundToPx() - bubble.width / 2).coerceIn(0, (strip - bubble.width).coerceAtLeast(0)) else 0
            layout(c.maxWidth, c.maxHeight) {
                var free = Int.MIN_VALUE
                labels.forEachIndexed { i, p ->
                    val x = (stripWidth * ((slots[i] - viewStartMs).toFloat() / windowMs)).roundToPx() + gap
                    val clearOfBubble = bubble == null || x + p.width + gap <= bubbleX || x >= bubbleX + bubble.width + gap
                    // Whole or not at all: one running off the right edge read "6:0" on a phone.
                    if (clearOfBubble && x >= free && x + p.width <= strip) {
                        p.place(x, (c.maxHeight - p.height) / 2)
                        free = x + p.width + gap
                    }
                }
                bubble?.place(bubbleX, (c.maxHeight - bubble.height) / 2)
            }
        }
    }
}

/**
 * One guide row: channel cell plus the programmes intersecting the visible window. Only the focused
 * row receives a non-null [focused] block, so moving left/right recomposes a single row.
 */
@Composable
fun GuideRow(
    channel: ChannelEntity?,
    programmes: List<ProgrammeEntity>,
    viewStartMs: Long,
    windowMs: Long,
    nowMs: Long,
    stripWidth: Dp,
    isPlaying: Boolean,
    showNumber: Boolean,
    focused: FocusBlock?,
    highlight: GuideHighlight = GuideHighlight.ON_AIR,
    emptyBlocks: List<FocusBlock> = emptyList(),
    channelWidth: Dp = GUIDE_CHANNEL_WIDTH,
    /** Programmes with a reminder ([app.tiviate.data.Reminders.key]): a bell before the title. */
    reminders: Set<String> = emptySet(),
    /** Recordings booked or under way: their programmes get a red dot before the title (Reddit: avoid booking twice). */
    recordings: List<app.tiviate.data.db.RecordingEntity> = emptyList(),
    /** Settings → Playback → Try catch-up even when the playlist says nothing about it (PR #39). */
    guessCatchup: Boolean = false,
    /** The row's place in a group that counts from 1 (discussion #56); null shows the channel's own number. */
    number: Int? = null,
    /** The TV guide fits whole rows on screen ([wholeRowHeight]); the phone guide keeps the usual height. */
    rowHeight: Dp = GUIDE_ROW_HEIGHT,
    /** The phone guide: pixels dragged short of a [SLIDE_STEP_MS] step, drawn as a slide without recomposing the row. */
    slide: (() -> Float)? = null,
    /** Settings → Colour shows by genre: a coloured edge on each show. */
    genreColours: Boolean = false,
    /** False while this channel's guide is still loading: the strip stays empty rather than saying "No guide". */
    guideLoaded: Boolean = true,
    /** Phones: short shows stay plain tiles and the line under a title says one thing ([ProgrammeBlock]). */
    compact: Boolean = false,
    /** Minimalist, while the tabs above have the remote: the selected row and show drawn as merely selected, not focused. */
    quiet: Boolean = false,
    /** Sedate TV (guide polish): false while flying fast through the channels; the logo's tile stands in for it. */
    logos: Boolean = true,
    /** Sedate TV (guide polish): picks a loading row's placeholder shape while its channel is still being read. */
    seed: Long = 0L,
) {
    GuideProbe.row(channel?.epgRef, guideLoaded, focused != null)
    Row(
        Modifier.fillMaxWidth().height(rowHeight).padding(vertical = if (Tokens.minimal) 1.dp else 2.dp)
            // The selected row: one big yellow frame around the channel and its programmes (drawn over them).
            .then(if (focused != null) Modifier.border(if (quiet) 1.dp else 3.dp, if (quiet) Tokens.Selector.copy(alpha = 0.35f) else Tokens.Selector, Tokens.SmallShape).testTag("guide_selected_row") else Modifier),
    ) {
        ChannelCell(channel, isPlaying, showNumber, rowFocused = focused != null, width = channelWidth, number = number, quiet = quiet, logo = logos)
        Box(Modifier.width(stripWidth).fillMaxHeight().clipToBounds().slide(slide)) {
            val viewEnd = viewStartMs + windowMs
            val edge = if (slide == null) 0L else SLIDE_STEP_MS // sliding brings up to a step either side into view
            val type = channel?.let { app.tiviate.core.catchup.Catchup.effectiveType(it.catchupType, it.catchupSource, guessCatchup) }
            val archive = channel != null && (type != null || !channel.catchupSource.isNullOrBlank())
            fun replay(startMs: Long, stopMs: Long) =
                archive && app.tiviate.core.catchup.Catchup.available(type, channel!!.catchupSource, channel.catchupDays, startMs, stopMs, nowMs)
            // Nothing in view and no archive: one quiet "No guide" row instead of a "No information" block every half hour.
            // A channel with an archive keeps its half-hour slots (catch-up by time, each with its replay mark), and so does
            // the selected row once the viewer moves off now: the slot they are on must show.
            val inView = programmes.any { it.stopMs > viewStartMs - edge && it.startMs < viewEnd + edge }
            val onNow = focused == null || (focused.startMs <= nowMs && nowMs < focused.stopMs)
            // Sedate TV (guide polish): a row still loading (its channel or its programmes) shows calm placeholder blocks in its
            // own shape, never "No information"; when the programmes arrive they settle in over the placeholders (GuidePlaceholder.kt).
            // (A row given programmes without its channel, as tests do, draws them.)
            val look = stripLook(channelKnown = channel != null || programmes.isNotEmpty(), loaded = channel == null || guideLoaded, inView = inView, archive = archive, onNow = onNow)
            val loading = look == StripLook.LOADING
            val appear = remember(channel?.id) { androidx.compose.animation.core.Animatable(if (loading) 0f else 1f) }
            val settling by remember { androidx.compose.runtime.derivedStateOf { appear.value < 1f } }
            val animate = app.tiviate.ui.theme.ThemeState.animations
            if (loading || settling) {
                androidx.compose.runtime.LaunchedEffect(loading, animate) {
                    when {
                        loading -> appear.snapTo(0f)
                        animate -> appear.animateTo(1f, tween(GuideMotion.APPEAR_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                        else -> appear.snapTo(1f)
                    }
                }
                StripPlaceholder(seed = channel?.id ?: seed, alpha = { 1f - appear.value })
            }
            if (loading) return@Box
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = appear.value; translationX = (1f - appear.value) * GuideMotion.APPEAR_SLIDE_DP * density }) {
            if (look == StripLook.NO_GUIDE) {
                NoGuideRow(focused != null, hint = channelWidth >= 120.dp, quiet = quiet) // phones (logos only) are tapped, not OK'd
                return@Box
            }
            // Owner, 15 Dec (a kids channel listing a show every 5 minutes): shows side by side too short for a title are
            // one tile, named after the one on now (or the first), "+N" for the rest. The selected one is never folded in.
            val titleRoomMs = (if (compact) 60f else 36f) / stripWidth.value * windowMs
            val inStrip = programmes.filter { it.stopMs > viewStartMs - edge && it.startMs < viewEnd + edge }
            fun short(q: ProgrammeEntity) = q.stopMs - q.startMs < titleRoomMs && !(focused?.programme?.id == q.id && focused.programme != null)
            var i = 0
            while (i < inStrip.size) {
                val p = inStrip[i]
                var last = i
                if (short(p)) while (last + 1 < inStrip.size && short(inStrip[last + 1]) && inStrip[last + 1].startMs <= inStrip[last].stopMs + 60_000L) last++
                if (last > i) {
                    val run = inStrip.subList(i, last + 1)
                    val named = run.firstOrNull { it.startMs <= nowMs && nowMs < it.stopMs } ?: run.first()
                    ProgrammeBlock(
                        named.title, run.first().startMs, run.last().stopMs, viewStartMs, windowMs, stripWidth, nowMs, focused = false, highlight = highlight,
                        compact = compact, slide = slide, cluster = formatTime(named.startMs) + "  +" + (run.size - 1),
                    )
                    i = last + 1
                    continue
                }
                val isFocused = focused?.programme?.id == p.id && focused.programme != null
                val reminded = channel != null && reminders.isNotEmpty() && app.tiviate.data.Reminders.key(channel.playlistId, channel.stableKey, p.startMs) in reminders
                // One on air is recorded from the moment it was booked, so the times overlap rather than match.
                val recorded = channel != null && recordings.any { it.playlistId == channel.playlistId && it.stableKey == channel.stableKey && it.title == p.title && it.startMs < p.stopMs && it.stopMs > p.startMs }
                val genre = if (genreColours) remember(p.id) { genreColor(p.category, p.episode) } else null
                ProgrammeBlock(
                    app.tiviate.ui.components.withoutGuideNewMark(p.title, p.isNew), p.startMs, p.stopMs, viewStartMs, windowMs, stripWidth, nowMs, isFocused, highlight = highlight, replay = replay(p.startMs, p.stopMs), reminded = reminded, recorded = recorded,
                    episode = p.episode, isNew = p.isNew, genre = genre, compact = compact, slide = slide, quiet = quiet,
                )
                i++
            }
            // Nothing scheduled: "No information" blocks, so the row never ends in a gap.
            for (e in emptyBlocks) {
                if (focused != null && focused.programme == null && focused.startMs == e.startMs) continue
                ProgrammeBlock(t("No information"), e.startMs, e.stopMs, viewStartMs, windowMs, stripWidth, nowMs, focused = false, empty = true, replay = replay(e.startMs, e.stopMs), compact = compact, slide = slide)
            }
            if (focused != null && focused.programme == null && focused.stopMs > viewStartMs && focused.startMs < viewEnd) {
                ProgrammeBlock(
                    t("No information"), focused.startMs, focused.stopMs, viewStartMs, windowMs, stripWidth, nowMs, focused = true, empty = true,
                    replay = replay(focused.startMs, focused.stopMs), quiet = quiet,
                )
            }
            }
        }
    }
}

/** The strip of a channel with no guide: one quiet dashed row; on the selected row it takes the focus look. */
@Composable
private fun NoGuideRow(focused: Boolean, hint: Boolean, quiet: Boolean = false) {
    val outline = Tokens.Outline
    Box(
        Modifier
            .fillMaxSize()
            .padding(end = if (Tokens.minimal) 2.dp else 3.dp)
            .clip(Tokens.SmallShape)
            .then(
                if (focused && quiet) Modifier.background(Tokens.Selected).testTag("guide_focused")
                else if (focused) Modifier.background(if (Tokens.minimal) Tokens.Focused else FOCUSED.compositeOver(Tokens.Background)).border(1.5.dp, Tokens.Selector, Tokens.SmallShape).testTag("guide_focused")
                else Modifier.background(Tokens.Background).drawBehind { dashedOutline(outline) },
            )
            .padding(horizontal = if (Tokens.minimal) 8.dp else 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(if (hint) t("No guide") + " · " + t("OK plays the channel") else t("No guide"), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (focused) Tokens.Text else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal))
    }
}

/** [first], then [extra] only when all of it fits after it: a line never ends in a cut-off "· S0…". */
@Composable
private fun WholeOrNothingAfter(first: @Composable () -> Unit, extra: @Composable () -> Unit) {
    Layout({ first(); extra() }) { items, c ->
        val a = items[0].measure(c.copy(minWidth = 0))
        val b = items.getOrNull(1)?.measure(Constraints())
        val fits = b != null && a.width + b.width <= c.maxWidth
        layout(a.width + (if (fits) b!!.width else 0), maxOf(a.height, if (fits) b!!.height else 0)) {
            a.place(0, 0)
            if (fits) b!!.place(a.width, 0)
        }
    }
}

private val nowLineColor get() = Tokens.Cyan

/** Show names a size above the lines under them, easy to read from the sofa. */
private val TITLE_SIZE = 14.sp

/** A show this close to starting says "Starts in 7 min". */
private const val SOON_MS = 15 * 60_000L

/** Settings → Colour shows by genre: the edge colour for a show's first matching kind, or null. */
internal fun genreColor(category: String?, episode: String?): Color? {
    if (category == null && episode == null) return null
    val kinds = ProgrammeKinds.of(category?.split(XmltvProgramme.CATEGORY_SEPARATOR).orEmpty(), episode != null)
    return GENRES.firstOrNull { it.first in kinds }?.second
}

/** In order: a show that is both sport and series is sport. Settings explains the colours. */
private val GENRES = listOf(
    ProgrammeKind.SPORTS to Color(0xFFFF9A3C),
    ProgrammeKind.NEWS to Color(0xFF3B8BFF),
    ProgrammeKind.KIDS to Color(0xFFFFC23D),
    ProgrammeKind.DOCUMENTARIES to Color(0xFF2BC2A8),
    ProgrammeKind.MOVIES to Color(0xFFB06CFF),
    ProgrammeKind.SERIES to Color(0xFFFF5FA2),
)

/** "34 min left", "1 h 34 min left", "2 h left". */
internal fun timeLeft(minutes: Int): String = when {
    minutes < 60 -> tf("%d min left", minutes)
    minutes % 60 == 0 -> tf("%d h left", minutes / 60)
    else -> tf("%d h %d min left", minutes / 60, minutes % 60)
}

/** The playing channel: three green bars bouncing like a sound meter; read only while drawing, so the row isn't recomposed. */
@Composable
internal fun PlayingBars(tag: String = "guide_playing") {
    val bounce = rememberInfiniteTransition(label = "playing")
    val bars = listOf(Triple(0.3f, 1f, 520), Triple(1f, 0.35f, 410), Triple(0.45f, 0.9f, 630)).map { (from, to, ms) ->
        bounce.animateFloat(from, to, infiniteRepeatable(tween(ms), RepeatMode.Reverse), label = "bar")
    }
    val color = Tokens.Live
    val playing = t("Playing")
    Canvas(Modifier.size(16.dp).testTag(tag).semantics { contentDescription = playing }) {
        val w = size.width / 5
        bars.forEachIndexed { i, bar ->
            val h = size.height * bar.value
            drawRoundRect(color, topLeft = androidx.compose.ui.geometry.Offset(i * 2 * w, size.height - h), size = androidx.compose.ui.geometry.Size(w, h), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w / 2))
        }
    }
}

/** The on-air bar: a track inset 12 dp inside [from]..[to] (the tile's part in view), 4 dp above the bottom. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.progressBar(progress: Float, from: Float, to: Float, track: Color, fill: Color) {
    val inset = 12.dp.toPx()
    val length = to - from - 2 * inset
    if (length < 24.dp.toPx()) return // a sliver: no room for a bar
    // Minimalist: a 2 dp bar closer to the bottom, so the lower rows keep room for both lines.
    val h = (if (Tokens.minimal) 2.dp else 3.dp).toPx()
    val top = androidx.compose.ui.geometry.Offset(from + inset, size.height - (if (Tokens.minimal) 3.dp else 4.dp).toPx() - h)
    val r = androidx.compose.ui.geometry.CornerRadius(h / 2)
    drawRoundRect(track, topLeft = top, size = androidx.compose.ui.geometry.Size(length, h), cornerRadius = r)
    drawRoundRect(fill, topLeft = top, size = androidx.compose.ui.geometry.Size(length * progress, h), cornerRadius = r)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.dashedOutline(color: Color) {
    val w = 1.dp.toPx()
    drawRoundRect(
        color, topLeft = androidx.compose.ui.geometry.Offset(w / 2, w / 2), size = size.copy(width = size.width - w, height = size.height - w),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius((if (Tokens.minimal) 4.dp else 10.dp).toPx() - w / 2),
        style = androidx.compose.ui.graphics.drawscope.Stroke(w, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))),
    )
}

@Composable
private fun ChannelCell(channel: ChannelEntity?, isPlaying: Boolean, showNumber: Boolean, rowFocused: Boolean, width: Dp = GUIDE_CHANNEL_WIDTH, number: Int? = null, quiet: Boolean = false, logo: Boolean = true) {
    val logoOnly = width < 120.dp // phones: a narrow column with just the logo
    Row(
        Modifier
            .width(width)
            .fillMaxHeight()
            .padding(end = if (Tokens.minimal) 2.dp else 4.dp)
            .clip(Tokens.SmallShape)
            // Minimalist: the selected row's cell keeps the usual fill, so the logo's initials tile (Raised) still shows on it.
            .background(if (rowFocused && !Tokens.minimal) Tokens.Raised else Tokens.Surface)
            // The playing channel: a green edge on the left.
            .then(if (isPlaying) Modifier.drawBehind { drawRect(Tokens.Live, size = size.copy(width = 3.dp.toPx())) } else Modifier)
            .padding(horizontal = if (logoOnly) 6.dp else if (Tokens.minimal) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (logoOnly) Arrangement.Center else Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 10.dp),
    ) {
        // Sedate TV (guide polish): a channel still being read shows a placeholder, not an empty cell.
        if (channel == null) { if (!logoOnly) ChannelCellPlaceholder(if (Tokens.minimal) 32.dp else 40.dp); return@Row }
        if (logoOnly) {
            Box(contentAlignment = Alignment.BottomEnd) {
                ChannelLogo(channel, 40.dp)
                if (isPlaying) Box(Modifier.offset(x = 6.dp, y = 4.dp)) { PlayingBars() }
            }
            return@Row
        }
        if (showNumber) Text("${number ?: channel.number}", modifier = Modifier.width(34.dp), style = TextStyle(color = if (isPlaying) Tokens.Live else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
        // Minimalist: a smaller logo for the lower rows.
        // Sedate TV (guide polish): fetched logos fade in; flying fast, the logo's own tile stands in for it.
        if (logo) ChannelLogo(channel, if (Tokens.minimal) 32.dp else 40.dp, fadeMs = if (app.tiviate.ui.theme.ThemeState.animations) GuideMotion.LOGO_MS else 0)
        else LogoTile(if (Tokens.minimal) 32.dp else 40.dp)
        Text(
            // "Two-line channel names" in the guide too, where long names were cut (Reddit, Habsforthewin).
            channel.name, modifier = Modifier.weight(1f), maxLines = if (app.tiviate.ui.theme.ThemeState.twoLineNames) 2 else 1, overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = if (rowFocused && !quiet) Tokens.Selector else Tokens.Text,
                fontSize = Tokens.CaptionSize,
                fontWeight = if (rowFocused) FontWeight.SemiBold else FontWeight.Medium,
            ),
        )
        app.tiviate.ui.player.ArchiveMark(channel)
        if (isPlaying) PlayingBars()
    }
}

/** A programme tile in the strip, as parts of the strip's width: where it starts (before 0 when it began earlier),
 *  its whole length, the part scrolled away on the left, and the part in view. */
internal data class BlockPlace(val start: Float, val width: Float, val hidden: Float, val visible: Float)

/**
 * GitHub #89: the tile is laid out at its whole length and only moved while the guide scrolls, so its title isn't
 * measured and shortened again on every frame; the title moves along the part scrolled away, staying in view.
 */
internal fun blockPlace(startMs: Long, stopMs: Long, viewStartMs: Long, windowMs: Long): BlockPlace {
    val from = maxOf(startMs, viewStartMs)
    val to = minOf(stopMs, viewStartMs + windowMs)
    val w = windowMs.toFloat()
    return BlockPlace((startMs - viewStartMs) / w, (stopMs - startMs) / w, (from - startMs) / w, (to - from).coerceAtLeast(0) / w)
}

/** A sliver narrower than this shows no title: a lone "…" says nothing (GitHub #89). [compact]: a phone needs more room for words. */
internal fun showsTitle(visibleDp: Float, compact: Boolean = false): Boolean = visibleDp >= if (compact) 60f else 36f

@Composable
private fun ProgrammeBlock(
    title: String,
    startMs: Long,
    stopMs: Long,
    viewStartMs: Long,
    windowMs: Long,
    stripWidth: Dp,
    nowMs: Long,
    focused: Boolean,
    empty: Boolean = false,
    highlight: GuideHighlight = GuideHighlight.ON_AIR,
    /** Already aired and in the channel's archive: OK plays it (catch-up). */
    replay: Boolean = false,
    reminded: Boolean = false,
    recorded: Boolean = false,
    episode: String? = null,
    isNew: Boolean = false,
    /** Settings → Colour shows by genre: the edge colour, or null. */
    genre: Color? = null,
    compact: Boolean = false,
    /** The phone guide's slide ([GuideRow]): read while placing and drawing, never recomposing. */
    slide: (() -> Float)? = null,
    /** Several short shows in one tile ([GuideRow]): the line under the title ("6:11 pm  +3"); no progress bar of its own. */
    cluster: String? = null,
    /** Minimalist, while the tabs have the remote: the focused show drawn as merely selected ([GuideRow]). */
    quiet: Boolean = false,
) {
    GuideProbe.tile()
    val place = blockPlace(startMs, stopMs, viewStartMs, windowMs)
    val hidden = stripWidth * place.hidden
    val past = stopMs <= nowMs
    val live = startMs <= nowMs && nowMs < stopMs
    val bg = when {
        focused && quiet -> Tokens.Selected
        // Minimalist: the focused show in the accent focus tint, clearer than the faint yellow one.
        focused && Tokens.minimal -> Tokens.Focused
        focused -> FOCUSED.compositeOver(Tokens.Background)
        empty -> Tokens.Background // a gap in the guide: a quiet dashed outline
        live && highlight == GuideHighlight.ON_AIR -> Color(0xFF0F1A2E)
        else -> Tokens.Surface
    }
    val played = if (live && !empty && cluster == null) ((nowMs - startMs).toFloat() / (stopMs - startMs).coerceAtLeast(1)).coerceIn(0f, 1f) else 0f
    // "Progress only": the elapsed part of the programme on air is shaded instead.
    val elapsed = if (!focused && highlight == GuideHighlight.PROGRESS) played else 0f
    // On air: a thin progress bar along the bottom of the part in view, filled by how much has played.
    val progress = if (highlight == GuideHighlight.ON_AIR) played else 0f
    val shown = stripWidth * place.visible
    val accent = Tokens.Cyan
    val outline = Tokens.Outline
    // GitHub #89 (trmdi: "the first column of tiles always shakes"): where the strip's left edge falls in this tile, with the
    // slide in between steps. The title, the bar and the genre edge stick to it every frame; worked out once a step they
    // moved with the tile and jumped back at each step.
    fun androidx.compose.ui.unit.Density.edgePx(): Float = (-(slide?.invoke() ?: 0f) - (stripWidth * place.start).toPx()).coerceAtLeast(0f)
    Box(
        Modifier
            .offset(x = stripWidth * place.start)
            // GitHub #98: wider than the strip (a long programme), its width was cut to the strip's and the row ended early.
            .wrapContentWidth(Alignment.Start, unbounded = true)
            .width(stripWidth * place.width)
            .fillMaxHeight()
            .padding(end = if (Tokens.minimal) 2.dp else 3.dp)
            .clip(Tokens.SmallShape)
            .background(bg)
            .drawBehind {
                val edge = edgePx()
                if (elapsed > 0f) drawRect(ELAPSED, size = size.copy(width = size.width * elapsed))
                if (progress > 0f) progressBar(progress, from = edge, to = minOf(size.width, edge + stripWidth.toPx()), track = outline, fill = accent)
                if (empty && !focused) dashedOutline(outline)
                // Not on a sliver with no title (a show that just ended): a lone coloured bar says nothing.
                if (showsTitle(shown.value)) genre?.let { drawRect(it, topLeft = androidx.compose.ui.geometry.Offset(edge, 0f), size = size.copy(width = 3.dp.toPx())) }
            }
            .then(if (focused && quiet) Modifier.testTag("guide_focused") else if (focused) Modifier.border(1.5.dp, Tokens.Selector, Tokens.SmallShape).testTag("guide_focused") else Modifier)
            // With a progress bar, the words are centred in the part above it: on the lowest rows they never touch it.
            .padding(
                start = if (Tokens.minimal) 8.dp else 10.dp, end = if (Tokens.minimal) 8.dp else 10.dp,
                bottom = if (progress > 0f) (if (Tokens.minimal) 5.dp else 7.dp) else 0.dp,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        // As wide as the part in view: a title too long ends in "…" there, not cut mid-letter at the strip's edge.
        if (showsTitle((stripWidth * place.visible).value, compact)) Column(Modifier.offset { androidx.compose.ui.unit.IntOffset(edgePx().toInt(), 0) }.widthIn(max = (shown - 23.dp).coerceAtLeast(0.dp))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
        if (recorded && !empty) {
            androidx.tv.material3.Icon(
                androidx.compose.material.icons.Icons.Rounded.FiberManualRecord, contentDescription = t("Recording scheduled"),
                tint = Tokens.Danger, modifier = Modifier.padding(end = 6.dp).size(12.dp).testTag("programme_recording"),
            )
        }
        if (replay || reminded) {
            androidx.tv.material3.Icon(
                if (replay) androidx.compose.material.icons.Icons.Rounded.History else androidx.compose.material.icons.Icons.Rounded.Notifications,
                contentDescription = if (replay) t("Catch-up") else t("Reminder set"),
                tint = Tokens.Cyan, modifier = Modifier.padding(end = 6.dp).size(14.dp),
            )
        }
        if (isNew && !empty) {
            Text(
                t("New"), maxLines = 1,
                // Minimalist: plain accent text, no tinted pill.
                modifier = if (Tokens.minimal) Modifier.padding(end = 6.dp) else Modifier.padding(end = 6.dp).background(Tokens.Cyan.copy(alpha = 0.2f), Tokens.PillShape).padding(horizontal = 6.dp),
                // Minimalist: the same mark as NewBadge (accent SemiBold at the caption size).
                style = if (Tokens.minimal) TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold) else TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize * 0.85f, fontWeight = FontWeight.Bold),
            )
        }
        Text(
            title,
            maxLines = if (app.tiviate.ui.theme.ThemeState.twoLineTitles) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = when {
                    empty -> Tokens.TextSecondary
                    past && !focused -> Tokens.TextSecondary
                    else -> Tokens.Text
                },
                fontSize = if (empty) Tokens.CaptionSize else TITLE_SIZE,
                fontWeight = if (focused && !quiet && Tokens.minimal) FontWeight.Bold else if (focused || live) FontWeight.SemiBold else FontWeight.Normal,
            ),
        )
        }
        // Under a one-line title (GitHub #89): on air, the time left; starting soon, in how long; otherwise when it starts
        // and ends; then the episode.
        if (!empty && !app.tiviate.ui.theme.ThemeState.twoLineTitles) {
            val soon = startMs > nowMs && startMs - nowMs <= SOON_MS
            val times = cluster ?: when {
                // Phones say one thing: the rest was cut off ("2 min left · ends 5:…").
                compact && live -> timeLeft(minutesLeft(stopMs, nowMs))
                compact && soon -> tf("Starts in %s", tf("%d min", minutesLeft(startMs, nowMs)))
                compact -> formatTime(startMs)
                live -> timeLeft(minutesLeft(stopMs, nowMs)) + " · " + tf("ends %s", formatTime(stopMs))
                soon -> tf("Starts in %s", tf("%d min", minutesLeft(startMs, nowMs))) + " · " + tf("ends %s", formatTime(stopMs))
                else -> formatTime(startMs) + " – " + formatTime(stopMs)
            }
            val style = TextStyle(color = when { cluster != null -> Tokens.TextSecondary; live -> Tokens.Cyan; soon -> Tokens.Text; else -> Tokens.TextSecondary }, fontSize = Tokens.CaptionSize, fontWeight = if (Tokens.minimal) FontWeight.Normal else FontWeight.Medium)
            WholeOrNothingAfter(
                { Text(times, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style) },
                { episode?.takeIf { it.isNotBlank() && !compact }?.let { Text(" · $it", maxLines = 1, softWrap = false, style = style) } },
            )
        }
        }
    }
}

/** Vertical line marking the current time across the programme columns: put it before (under) the rows. */
@Composable
fun NowLine(viewStartMs: Long, windowMs: Long, nowMs: Long, stripWidth: Dp, channelWidth: Dp = GUIDE_CHANNEL_WIDTH, slide: (() -> Float)? = null) {
    if (nowMs < viewStartMs || nowMs >= viewStartMs + windowMs) return
    val x = channelWidth + stripWidth * ((nowMs - viewStartMs).toFloat() / windowMs)
    Box(Modifier.fillMaxSize()) {
        // Drawn under the rows: tiles are opaque, so it shows only in the gaps between them, never through words.
        Box(Modifier.offset(x = x).slide(slide).width(2.dp).fillMaxHeight().background(nowLineColor))
    }
}

private val ELAPSED = Color(0xFF16263D)

/** The selected programme: a yellow tint under the yellow frame. */
private val FOCUSED get() = Tokens.Selector.copy(alpha = 0.14f)

/** The phone guide moves its rows in steps this long; drags in between only slide them ([GuideState.drag]). */
internal const val SLIDE_STEP_MS = 2 * 60_000L

private fun Modifier.slide(by: (() -> Float)?): Modifier = if (by == null) this else graphicsLayer { translationX = by() }

/** Sedate TV (guide polish): the grey tile a logo sits on, the same size as [ChannelLogo] draws it. */
@Composable
private fun LogoTile(baseSize: Dp) {
    val size = if (app.tiviate.ui.theme.ThemeState.bigLogos) baseSize * 1.2f else baseSize
    Box(Modifier.size(size).clip(Tokens.LogoShape).background(Tokens.Raised))
}
