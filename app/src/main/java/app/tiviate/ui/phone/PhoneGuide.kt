package app.tiviate.ui.phone

import app.tiviate.ui.minimalTouchTarget
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
import kotlin.math.abs
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import androidx.tv.material3.Text
import app.tiviate.data.AppSettings
import app.tiviate.data.db.ChannelEntity
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.rememberNow
import app.tiviate.ui.guide.FocusBlock
import app.tiviate.ui.guide.FollowCustomGroup
import app.tiviate.ui.guide.GUIDE_ROW_HEIGHT
import app.tiviate.ui.guide.GuideHeader
import app.tiviate.ui.guide.GuideRow
import app.tiviate.ui.guide.GuideState
import app.tiviate.ui.guide.GuideViewModel
import app.tiviate.ui.guide.NowLine
import app.tiviate.ui.guide.dayLabel
import app.tiviate.ui.guide.groupEntries
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens

private val LOGO_COLUMN = 72.dp

/**
 * The TV guide on a phone: a narrow column of logos and a timeline that is dragged sideways; channels
 * scroll up and down. Tap a programme for its details, tap a logo to watch that channel.
 */
@Composable
fun PhoneGuide(modifier: Modifier = Modifier.fillMaxSize(), embedded: Boolean = false) {
    val settings by LocalGraph.current.settings.screenSettings.collectAsStateWithLifecycle(AppSettings())
    app.tiviate.ui.guide.GuideTextSize(settings) { PhoneGuideBody(modifier, embedded) }
}

@Composable
private fun PhoneGuideBody(modifier: Modifier, embedded: Boolean) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val haptics = LocalHapticFeedback.current
    val vm: GuideViewModel = viewModel(factory = GuideViewModel.factory(graph))
    val category by vm.category.collectAsStateWithLifecycle()
    val playlist by vm.playlist.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val groups by vm.groups.collectAsStateWithLifecycle()
    val customGroups by vm.customGroups.collectAsStateWithLifecycle()
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(AppSettings())
    val showCatchup = app.tiviate.ui.guide.rememberShowCatchup(playlist?.id, settings.showCatchupGroup)
    val reminders = remember(settings.reminders) { app.tiviate.data.Reminders.keys(settings) }
    val recordings by remember { graph.db.recordings().observeActive() }.collectAsStateWithLifecycle(emptyList())
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val playing by graph.player.current.collectAsStateWithLifecycle()
    FollowCustomGroup(category, customGroups) { vm.selectCategory(it) }
    val items = vm.channels.collectAsLazyPagingItems()
    val now = rememberNow(30_000)
    LifecycleStartEffect(Unit) {
        vm.open()
        onStopOrDispose { }
    }
    var details by remember { mutableStateOf<Pair<ChannelEntity, FocusBlock>?>(null) }
    fun watch(ch: ChannelEntity) {
        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        vm.tune(ch)
        if (!embedded) nav.replaceAll(Screen.Player) // below the video: it plays right there
    }

    Column(modifier.background(Tokens.Background).testTag("phone_guide")) {
        var pickingPlaylist by remember { mutableStateOf(false) }
        if (pickingPlaylist) PlaylistPicker(playlists, playlist?.id, { vm.switchPlaylist(it.id) }) { pickingPlaylist = false }
        GroupChips(
            all = remember(groups, playlists, playlist?.id, customGroups, settings.showAllChannels, settings.showFavoritesGroup, settings.showRecentGroup, settings.favoritesOnly, showCatchup) {
                groupEntries(groups, playlists, playlist?.id, customGroups, settings.showAllChannels, settings.showFavoritesGroup, settings.showRecentGroup, settings.favoritesOnly, showCatchup)
            },
            selected = category,
            onPick = { vm.selectCategory(it) },
            onSwitch = { vm.switchPlaylist(it.id) },
            playlistName = playlist?.name,
            // Below the video the Live screen switches playlists above the views; here (the TV guide tab) the chip stays.
            onPlaylists = if (!embedded && playlists.count { it.enabled } > 1) ({ pickingPlaylist = true }) else null,
            playlistsElsewhere = embedded,
            sections = settings.playlistSections, playlists = playlists, activeId = playlist?.id,
        )
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // About an hour and a half fits a phone held upright (Settings → TV guide changes it); wider screens show twice that.
            val windowMs = phoneGuideWindowMs(settings.phoneGuideMinutes, wide = maxWidth >= 600.dp)
            val state = remember(windowMs) { GuideState(System.currentTimeMillis(), windowMs = windowMs) }
            val archiveDays by remember(playlist?.id) { playlist?.id?.let { graph.db.channels().archiveDays(it) } ?: kotlinx.coroutines.flow.flowOf(0) }
                .collectAsStateWithLifecycle(0)
            LaunchedEffect(state, settings.epgPastDays, archiveDays) { state.pastDays = maxOf(settings.epgPastDays, archiveDays) }
            var viewStart by remember(state) { mutableLongStateOf(state.viewStartMs) }
            // Dragged pixels short of a step: read only while drawing, so sliding doesn't recompose the rows.
            var slidePx by remember(state) { mutableFloatStateOf(0f) }
            val slide = remember(state) { { slidePx } }
            val stripWidth = maxWidth - LOGO_COLUMN
            val stripPx = with(LocalDensity.current) { stripWidth.toPx() }
            val logoPx = with(LocalDensity.current) { LOGO_COLUMN.toPx() }
            val listState = rememberLazyListState()
            val first = listState.firstVisibleItemIndex
            val visibleRefs = (first until minOf(first + 14, items.itemCount)).mapNotNull { if (it < items.itemCount) items.peek(it)?.epgRef else null }
            val slot = state.floorToSlot(viewStart)
            LaunchedEffect(slot, visibleRefs) { vm.ensureProgrammes(visibleRefs, slot - state.slotMs, slot + windowMs + state.slotMs) }
            LaunchedEffect(category) { listState.scrollToItem(0) }
            // Open on the playing channel, like the TV guide does: the phone guide otherwise always
            // started at the top of the list, including every time the bottom bar switched to it.
            // The state resets when the guide leaves the composition, so re-entering the tab
            // repositions on the channel playing at that moment.
            var positioned by remember { mutableStateOf(false) }
            LaunchedEffect(items.loadState.refresh, items.itemCount) {
                if (positioned || items.itemCount == 0) return@LaunchedEffect
                val found = vm.rowOf(playing)
                // Counted again after the query: the list can empty while it runs (a playlist update), and
                // coerceIn(0, -1) then threw (report #231).
                val count = items.itemCount
                if (count == 0) return@LaunchedEffect
                val row = found.coerceIn(0, count - 1)
                // Hop to main: the Room query resumes on a db thread, and scrolling forces a remeasure
                // that must run there (Compose test: SnapshotStateObserver multithreaded access).
                if (row > 0) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { listState.scrollToItem((row - 2).coerceAtLeast(0)) } // a couple of rows of context above
                positioned = true
            }

            Column(Modifier.fillMaxSize()) {
                // The day in the header's corner, above the logos: its own row took a row of channels from a phone.
                GuideHeader(viewStart, windowMs, state.slotMs, stripWidth, dayLabel(viewStart, now), channelWidth = LOGO_COLUMN, slide = slide, nowMs = now)
                Box(
                    Modifier.fillMaxSize()
                        // Dragging sideways moves through time; up and down is the list's own scrolling. Which one is decided
                        // at the start: once sideways, the moves are taken before the list sees them (the Initial pass), so a
                        // finger drifting up or down no longer turns it into scrolling (GitHub #123, trmdi).
                        .pointerInput(stripPx, windowMs) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                val slop = viewConfiguration.touchSlop
                                var sideways = false
                                var totalX = 0f
                                var totalY = 0f
                                while (true) {
                                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    val delta = change.positionChange()
                                    if (!sideways) {
                                        if (change.isConsumed) break // the list took it
                                        totalX += delta.x
                                        totalY += delta.y
                                        if (abs(totalY) > slop && abs(totalY) >= abs(totalX)) break // up or down: the list scrolls
                                        if (abs(totalX) <= slop) continue
                                        sideways = true
                                    }
                                    change.consume()
                                    // Redrawing every row on every drag frame is too slow on low-end phones: the rows move
                                    // in 2-minute steps and only slide in between (GitHub #89: it moved by jumps).
                                    slidePx = state.drag(slidePx + delta.x, stripPx, app.tiviate.ui.guide.SLIDE_STEP_MS)
                                    viewStart = state.viewStartMs
                                }
                                if (sideways) slidePx = 0f
                            }
                        },
                ) {
                    // Now has gone off the screen: the button back to it shows, and the list keeps room under it so no row
                    // stays hidden beneath (it covered the last rows, and showed after the smallest drag).
                    val nowGone = now < viewStart || now >= viewStart + windowMs
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag("phone_guide_rows"), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = if (nowGone) 76.dp else 0.dp)) {
                        items(count = items.itemCount, key = items.itemKey { it.id }, contentType = { "row" }) { i ->
                            val channel = items[i]
                            val rowList = channel?.epgRef?.let { vm.programmes[it] }.orEmpty()
                            val guideLoaded = channel?.epgRef?.let { vm.programmes.containsKey(it) } ?: true
                            val empty = remember(rowList, viewStart, windowMs) { state.emptyBlocks(rowList, viewStart - app.tiviate.ui.guide.SLIDE_STEP_MS, viewStart + windowMs + app.tiviate.ui.guide.SLIDE_STEP_MS) }
                            Box(
                                Modifier.fillMaxWidth().testTag("phone_guide_row_$i").pointerInput(channel?.id, viewStart, rowList) {
                                    detectTapGestures { pos ->
                                        val ch = channel ?: return@detectTapGestures
                                        haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                                        if (pos.x < logoPx) { watch(ch); return@detectTapGestures }
                                        val at = viewStart + ((pos.x - logoPx) / stripPx * windowMs).toLong()
                                        details = ch to state.blockAt(rowList, at)
                                    }
                                },
                            ) {
                                GuideRow(
                                    channel = channel,
                                    programmes = rowList,
                                    emptyBlocks = empty,
                                    viewStartMs = viewStart,
                                    windowMs = windowMs,
                                    nowMs = now,
                                    stripWidth = stripWidth,
                                    isPlaying = channel != null && channel.sameAs(playing),
                                    showNumber = false,
                                    focused = null,
                                    highlight = settings.guideHighlight,
                                    channelWidth = LOGO_COLUMN,
                                    reminders = reminders,
                                    recordings = recordings,
                                    rowHeight = app.tiviate.ui.guide.guideRowHeight(app.tiviate.ui.guide.guideScale(settings)),
                                    slide = slide,
                                    genreColours = settings.genreColours,
                                    guideLoaded = guideLoaded,
                                    compact = true,
                                )
                            }
                        }
                    }
                    // The time now: one line over the rows, straight and unbroken from the bubble down (owner, 15 Dec). Behind them
                    // it showed only in the gaps between tiles, in pieces.
                    NowLine(viewStart, windowMs, now, stripWidth, channelWidth = LOGO_COLUMN, slide = slide)
                    if (items.itemCount == 0) {
                        Text(t("No channels here yet"), modifier = Modifier.align(Alignment.Center), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                    }
                    // Moved away from now: a small button back to it, over the grid's corner.
                    if (nowGone) {
                        app.tiviate.ui.components.FocusSurface(
                            onClick = { state.backToNow(System.currentTimeMillis(), emptyList()); viewStart = state.viewStartMs },
                            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).height(if (Tokens.minimal) 48.dp else 44.dp).testTag("phone_guide_now"),
                            container = Tokens.Cyan, shape = Tokens.PillShape, scale = 1f,
                        ) {
                            Row(Modifier.align(Alignment.Center).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Schedule, contentDescription = null, tint = Tokens.Background, modifier = Modifier.size(18.dp))
                                Text(t("Now"), style = TextStyle(color = Tokens.Background, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
                            }
                        }
                    }
                }
            }
        }
        if (!embedded) PhoneBottomBar(PhoneTab.GUIDE)
    }
    details?.let { (ch, block) ->
        ProgrammeDetails(ch, block, now, onWatch = {
            details = null
            // A programme that already aired plays from the archive when the channel has one.
            if (block.stopMs <= System.currentTimeMillis() && vm.playCatchup(ch, block)) {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                if (!embedded) nav.replaceAll(Screen.Player)
            } else {
                watch(ch)
            }
        }, onClose = { details = null })
    }
}

/** GitHub #89 (trmdi): the time across the phone guide; fewer minutes make every programme's tile wider. */
internal fun phoneGuideWindowMs(minutes: Int, wide: Boolean): Long = minutes * 60_000L * (if (wide) 2 else 1)

private val PHONE_GUIDE_MINUTES = listOf(60, 90, 120, 180)

/** Settings: 1 h, 1½ h, 2 h, 3 h, then 1 h again. */
internal fun nextPhoneGuideMinutes(current: Int): Int = PHONE_GUIDE_MINUTES.getOrNull(PHONE_GUIDE_MINUTES.indexOf(current) + 1) ?: PHONE_GUIDE_MINUTES.first()

/** A programme's sheet with Watch, Remind me and Record (the phone guide and "This channel"). */
@Composable
internal fun ProgrammeDetails(ch: ChannelEntity, block: FocusBlock, now: Long, onWatch: () -> Unit, onClose: () -> Unit) {
    val graph = LocalGraph.current
    val haptics = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(AppSettings())
    val reminders = remember(settings.reminders) { app.tiviate.data.Reminders.keys(settings) }
    // Already being recorded (or booked): the button cancels it, as in the TV's programme menu.
    val active by remember { graph.db.recordings().observeActive() }.collectAsStateWithLifecycle(emptyList())
    val booked = block.programme?.let { p -> active.firstOrNull { it.playlistId == ch.playlistId && it.stableKey == ch.stableKey && it.stopMs >= p.stopMs && it.title == p.title } }
    // Record series: the rule for this show on this channel, if there is one.
    val seriesRules = settings.seriesRecordings.mapNotNull(app.tiviate.data.record.SeriesRecordings.Rule::parse)
        .filter { r -> r.playlistId == ch.playlistId && r.stableKey == ch.stableKey && block.programme?.title?.equals(r.title, ignoreCase = true) == true }
    var askSeries by remember { mutableStateOf(false) }
    if (askSeries) block.programme?.let { p ->
        fun add(skip: Boolean) {
            askSeries = false
            onClose()
            graph.appScope.launch {
                graph.settings.update { it.copy(seriesRecordings = it.seriesRecordings + app.tiviate.data.record.SeriesRecordings.Rule(ch.playlistId, ch.stableKey, p.title, skip).stored) }
                app.tiviate.data.record.SeriesRecordings.bookDue(context)
            }
        }
        app.tiviate.ui.player.ChoiceDialog(
            t("Record series"),
            listOf(app.tiviate.ui.player.Choice(t("Every airing"), false) { add(false) }, app.tiviate.ui.player.Choice(t("Skip repeats"), false) { add(true) }),
            message = t("Records the show each time the guide lists it on this channel. Skip repeats leaves out episodes recorded before."),
            tag = "series_record_dialog", onDismiss = { askSeries = false },
        )
        return
    }
    ProgrammeSheet(ch, block, now, onWatch = onWatch, onClose = onClose, reminded = block.programme?.let { app.tiviate.data.Reminders.key(ch.playlistId, ch.stableKey, it.startMs) in reminders },
        recording = booked != null,
        series = if (!settings.recordingAllowed) null else seriesRules.isNotEmpty(),
        onSeries = {
            if (seriesRules.isEmpty()) askSeries = true
            else graph.appScope.launch { graph.settings.update { s -> s.copy(seriesRecordings = s.seriesRecordings - seriesRules.map { it.stored }.toSet()) } }
        },
        onRemind = { p ->
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            scope.launch { app.tiviate.data.Reminders.toggle(context, graph.settings, ch, p.title, p.startMs) }
        },
        onRecord = if (!settings.recordingAllowed) null else { p ->
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            onClose()
            // The app's scope: closing the sheet ends this one's, which cancelled the recording before it started.
            graph.appScope.launch {
                if (booked != null) app.tiviate.data.record.Recordings.stop(context, booked.id)
                else app.tiviate.data.record.Recordings.schedule(context, ch, p.title, maxOf(p.startMs, System.currentTimeMillis()), p.stopMs + app.tiviate.data.record.Recordings.lateMs(settings))
            }
        })
}

/** A programme's details over the bottom of the guide, with Watch. */
@Composable
private fun ProgrammeSheet(
    channel: ChannelEntity, block: FocusBlock, now: Long, onWatch: () -> Unit, onClose: () -> Unit,
    reminded: Boolean? = null, onRemind: (app.tiviate.data.db.ProgrammeEntity) -> Unit = {},
    /** Null when recording is turned off (Settings → Recording): no Record button. */
    onRecord: ((app.tiviate.data.db.ProgrammeEntity) -> Unit)? = null,
    recording: Boolean = false,
    /** Record series: null when recording is off; true while this show is recorded as a series. */
    series: Boolean? = null,
    onSeries: () -> Unit = {},
) {
    app.tiviate.ui.components.BottomSheet(onClose, "phone_programme_scrim") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp).testTag("phone_programme_sheet"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val p = block.programme
            Text(channel.name, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
            Text(p?.title ?: t("No programme information"), maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${formatTime(block.startMs)} – ${formatTime(block.stopMs)}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                if (p?.isNew == true) app.tiviate.ui.components.NewBadge()
            }
            p?.description?.let { Text(it, maxLines = 6, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize)) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionButton(t("Watch"), onWatch, primary = true, tag = "phone_watch", modifier = Modifier.minimalTouchTarget())
                // Still to come: a reminder shortly before it starts.
                if (p != null && p.startMs > System.currentTimeMillis() && reminded != null) {
                    ActionButton(if (reminded) t("Cancel reminder") else t("Remind me"), { onRemind(p) }, tag = "phone_remind", modifier = Modifier.minimalTouchTarget())
                }
                if (p != null && onRecord != null && p.stopMs > System.currentTimeMillis()) ActionButton(if (recording) t("Cancel recording") else t("Record"), { onRecord(p) }, tag = "phone_record", modifier = Modifier.minimalTouchTarget())
                ActionButton(t("Close"), onClose, modifier = Modifier.minimalTouchTarget())
            }
            if (p != null && series != null) ActionButton(if (series) t("Stop recording the series") else t("Record series"), onSeries, tag = "phone_record_series", modifier = Modifier.minimalTouchTarget())
        }
    }
}
