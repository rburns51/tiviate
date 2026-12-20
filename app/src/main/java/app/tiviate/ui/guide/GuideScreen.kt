package app.tiviate.ui.guide

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.PlayCircle
import app.tiviate.ui.player.backgroundWithHole
import app.tiviate.ui.player.VideoSlot
import android.text.format.DateUtils
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.tv.material3.Text
import app.tiviate.data.AppSettings
import app.tiviate.data.Category
import app.tiviate.data.DisplayMode
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.LocalScreenActive
import app.tiviate.ui.Screen
import app.tiviate.ui.components.KeyAction
import app.tiviate.ui.organise.ChannelSheet
import app.tiviate.ui.organise.SheetTarget
import app.tiviate.ui.components.LongPressDetector
import app.tiviate.ui.components.Clock
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ProgressLine
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.progressOf
import app.tiviate.ui.components.minutesLeft
import app.tiviate.ui.components.rememberNow
import app.tiviate.ui.player.VideoSurface
import app.tiviate.ui.player.categoryLabel
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.components.RemoteImage
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.animateScrollBy
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import app.tiviate.ui.t
import app.tiviate.ui.tf

@Composable
fun GuideScreen() {
    val settings by LocalGraph.current.settings.screenSettings.collectAsStateWithLifecycle(AppSettings())
    GuideTextSize(settings) { GuideScreenBody() }
}

@Composable
private fun GuideScreenBody() {
    GuideProbe.screen()
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    val vm: GuideViewModel = viewModel(factory = GuideViewModel.factory(graph))
    val scope = rememberCoroutineScope()

    val ready by vm.ready.collectAsStateWithLifecycle()
    val category by vm.category.collectAsStateWithLifecycle()
    val groups by vm.groups.collectAsStateWithLifecycle()
    val current by graph.player.current.collectAsStateWithLifecycle()
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(AppSettings())
    val reminders = remember(settings.reminders) { app.tiviate.data.Reminders.keys(settings) }
    val recordings by remember { graph.db.recordings().observeActive() }.collectAsStateWithLifecycle(emptyList())
    // Sedate TV (ui-fix): each row knows which list it came from, so the old group's rows are never taken for the new group's.
    val items = vm.guideRows.collectAsLazyPagingItems()

    val now = rememberNow(30_000)
    val state = remember { GuideState(System.currentTimeMillis(), windowMs = tvGuideWindowMs(graph.settings.latest.tvGuideMinutes)) }
    var tick by remember { mutableIntStateOf(0) } // bumps after every GuideState change
    var initialised by remember(category) { mutableStateOf(false) }
    LaunchedEffect(ready) { if (!ready) initialised = false }
    var details by remember { mutableStateOf<FocusBlock?>(null) }
    // Opened from the playing video: Back returns to it instead of asking to exit (GitHub #63).
    val backToVideo = remember { GuideLaunch.fromVideo }
    LaunchedEffect(Unit) { GuideLaunch.fromVideo = false }
    // Back from Movies & Series (opened from the menu) comes back to the menu, on Movies & Series (a viewer's email).
    var side by remember { mutableStateOf(if (GuideLaunch.menuOnLibrary) SideNav.RAIL else SideNav.GRID) }
    var railStart by remember { mutableStateOf(if (GuideLaunch.menuOnLibrary) RailItem.LIBRARY else RailItem.TV) }
    LaunchedEffect(Unit) { GuideLaunch.menuOnLibrary = false }
    LaunchedEffect(side) { if (side == SideNav.GRID) railStart = RailItem.TV }
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val playlist by vm.playlist.collectAsStateWithLifecycle()
    val showCatchup = rememberShowCatchup(playlist?.id, settings.showCatchupGroup)
    val archiveDays by remember(playlist?.id) { playlist?.id?.let { graph.db.channels().archiveDays(it) } ?: kotlinx.coroutines.flow.flowOf(0) }
        .collectAsStateWithLifecycle(0)
    LaunchedEffect(settings.epgPastDays, archiveDays) { state.pastDays = maxOf(settings.epgPastDays, archiveDays) }
    // Sedate TV: Settings → TV guide → time across the guide.
    LaunchedEffect(settings.tvGuideMinutes) { state.windowMs = tvGuideWindowMs(settings.tvGuideMinutes); tick++ }
    val libraryCount by remember(playlist?.id) { graph.library.shownCount(playlist?.id) }
        .collectAsStateWithLifecycle(0)
    // Profiles: a kids profile has no Movies & Series here; the side menu names who is watching.
    val kids by graph.profiles.kidsOn.collectAsStateWithLifecycle(false)
    val profileList by graph.profiles.observe().collectAsStateWithLifecycle(emptyList())
    val activeProfile = profileList.firstOrNull { it.id == settings.activeProfileId }
    val hasGuide by remember(playlist?.id) { playlist?.id?.let { graph.db.channels().hasGuide(it) } ?: kotlinx.coroutines.flow.flowOf(false) }
        .collectAsStateWithLifecycle(false)
    val leftPress = remember { LongPressDetector() }
    val okPress = remember { LongPressDetector() }
    // "This channel" (GitHub issue #5): the tabs above the guide (Up from the top row) and one channel's programmes.
    var tabsFocused by remember { mutableStateOf(false) }
    var listView by remember { mutableStateOf(false) }
    var listChannel by remember { mutableStateOf<app.tiviate.data.db.ChannelEntity?>(null) }
    var listIndex by remember { mutableIntStateOf(-1) }
    var archiveStart by remember { mutableStateOf(false) }
    val programmeList = rememberLazyListState()
    var sheet by remember { mutableStateOf<SheetTarget?>(null) }
    // GitHub #70: the side menu's playlist entry opens the playlists to choose from.
    var pickingPlaylist by remember { mutableStateOf(false) }
    // OK on a show still to come: a small card to be reminded, record it, or watch the channel now.
    var upcoming by remember { mutableStateOf<Pair<app.tiviate.data.db.ChannelEntity, app.tiviate.data.db.ProgrammeEntity>?>(null) }
    val customGroups by vm.customGroups.collectAsStateWithLifecycle()
    val shownGroups = remember(groups) { groups.associate { it.name to it.shownName } } // Sedate TV (ui-fix): renamed groups
    FollowCustomGroup(category, customGroups) { vm.selectCategory(it) }
    val listState = rememberLazyListState()
    val gridFocus = remember { FocusRequester() }
    var browsing by remember { mutableStateOf<Category?>(null) }

    /** Leaving the groups column right after moving: show (and keep) the group the viewer stopped on. */
    fun commitBrowse() {
        val c = browsing ?: return
        browsing = null
        if (c != category) {
            vm.selectCategory(c)
            state.focusRow(0, emptyList())
            scope.launch { listState.scrollToItem(0) }
            tick++
        }
    }
    // Every start (first open, or back from the TV home screen) refreshes the guide and its preview.
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val logoPx = with(androidx.compose.ui.platform.LocalDensity.current) { 80.dp.roundToPx() }
    LaunchedEffect(playlist?.id) { playlist?.id?.let { vm.prefetchLogos(appContext, logoPx) } }
    LifecycleStartEffect(Unit) {
        vm.open()
        state.backToNow(System.currentTimeMillis(), (if (state.row < items.itemCount) items.peek(state.row)?.channel else null)?.epgRef?.let { vm.programmes[it] }.orEmpty())
        tick++
        onStopOrDispose { }
    }
    fun visibleRows() = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)

    fun channelAt(row: Int) = if (row in 0 until items.itemCount) items.peek(row)?.channel else null
    fun rowProgrammes(row: Int) = channelAt(row)?.epgRef?.let { vm.programmes[it] }.orEmpty()

    // Sedate TV (guide polish): where the list is heading while a scroll runs ([0], -1 when none; [1] counts the scrolls),
    // so presses in quick succession aim from there, never from a half-scrolled place, and the list ends on whole rows.
    val scrollAim = remember { intArrayOf(-1, 0) }

    /** Whole rows the grid shows (the last one on screen is usually cut off), or 0 before it is laid out. */
    fun pageRows(): Int {
        val info = listState.layoutInfo
        val rowPx = info.visibleItemsInfo.firstOrNull()?.size ?: return 0
        if (rowPx <= 0) return 0
        return ((info.viewportEndOffset - info.viewportStartOffset + rowPx / 4) / rowPx).coerceAtLeast(1)
    }

    /**
     * Keeps the focus row in view, at least [margin] rows from the edges. Sedate TV (guide polish): with [glideMs] the list
     * glides there (short and eased after a press, [linear] at a steady pace while flying); Settings → Animations off, at once.
     */
    fun keepRowVisible(glideMs: Int = 0, margin: Int = 0, linear: Boolean = false) {
        val fully = pageRows()
        if (fully == 0) return
        val first = if (scrollAim[0] >= 0) scrollAim[0] else listState.firstVisibleItemIndex
        val m = margin.coerceIn(0, (fully - 1) / 2)
        val target = when {
            state.row < first + m -> state.row - m
            state.row >= first + fully - m -> state.row - fully + 1 + m
            else -> return
        }.coerceAtLeast(0)
        val id = ++scrollAim[1]
        scrollAim[0] = target
        scope.launch {
            try {
                val from = listState.firstVisibleItemIndex
                val rowPx = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0
                if (glideMs > 0 && app.tiviate.ui.theme.ThemeState.animations && rowPx > 0 && kotlin.math.abs(target - from) <= fully) {
                    val px = (target - from) * rowPx - listState.firstVisibleItemScrollOffset
                    val easing = if (linear) androidx.compose.animation.core.LinearEasing else androidx.compose.animation.core.FastOutSlowInEasing
                    listState.animateScrollBy(px.toFloat(), androidx.compose.animation.core.tween<Float>(glideMs, easing = easing))
                }
                listState.scrollToItem(target) // whole rows at the end (or at once)
            } finally {
                if (scrollAim[1] == id) scrollAim[0] = -1
            }
        }
    }

    // An empty group (no favourites yet, Recent cleared, a group gone after a refresh) still gets the
    // focus, so the remote works: Left opens the groups, OK and Menu respond.
    val loadedEmpty = ready && items.itemCount == 0 &&
        items.loadState.refresh is androidx.paging.LoadState.NotLoading && items.loadState.append.endOfPaginationReached
    LaunchedEffect(loadedEmpty, category) {
        if (loadedEmpty && !initialised) {
            initialised = true
            if (side == SideNav.GRID) focusSoon(gridFocus)
        }
    }

    // Open on the playing channel with the programme on air focused.
    // Sedate TV (ui-fix): only once the rows shown are this group's: right after a switch Paging still shows the old
    // group's, and opening on those left the header on the old group's first channel (Google TV Streamer, 12/19).
    val anchor = remember { FocusAnchor() }
    LaunchedEffect(ready, category) {
        if (!ready) return@LaunchedEffect
        snapshotFlow { !initialised && items.itemCount > 0 && items.itemSnapshotList.items.firstOrNull()?.gen == vm.listGen }.first { it }
        val row = vm.initialRow.coerceIn(0, items.itemCount - 1)
        anchor.forget()
        state.focusRow(row, rowProgrammes(row))
        listState.scrollToItem((row - 2).coerceAtLeast(0))
        initialised = true
        tick++
        if (side == SideNav.GRID) focusSoon(gridFocus) // while browsing groups the focus stays there
    }

    /** The guide links of the rows from the top of the list (the day jump's rows around the focus). */
    fun visibleRefs(): List<String> {
        val firstRow = listState.firstVisibleItemIndex
        return (firstRow until minOf(firstRow + 12, items.itemCount)).mapNotNull { channelAt(it)?.epgRef }
    }
    // Sedate TV (splash-ready): the start animation waits until the first page of rows and their programmes are on screen.
    val openedNow by androidx.compose.runtime.rememberUpdatedState(initialised) // a new state per group: read the latest
    LaunchedEffect(Unit) {
        if (app.tiviate.ui.SedateStartHold.guideReady) return@LaunchedEffect
        snapshotFlow {
            val empty = ready && items.itemCount == 0 && items.loadState.refresh is androidx.paging.LoadState.NotLoading && items.loadState.append.endOfPaginationReached
            empty || (openedNow && listState.layoutInfo.visibleItemsInfo.isNotEmpty() && visibleRefs().all { vm.programmes.containsKey(it) })
        }.first { it }
        app.tiviate.ui.SedateStartHold.guideShown()
    }

    // Sedate TV (guide polish): a held Up or Down flies through the channels (GuideFlight.kt; the hold itself is further down).
    var flying by remember { mutableStateOf(false) }
    var flyingFast by remember { mutableStateOf(false) }
    val travel = remember { intArrayOf(1) } // the way the focus last moved: +1 down, -1 up

    // Load programmes for the rows on screen and the window being shown. Keyed on the rows' guide
    // links too: after login the guide opens before its data arrives, and channels get linked later.
    // Sedate TV (guide polish): worked out outside composition (reading the scroll here redrew the whole screen on every
    // move): the rows on screen, a page ahead in the direction of travel and two behind, in one query (GuideLoading.kt).
    LaunchedEffect(Unit) {
        snapshotFlow {
            tick // the time in view moves with GuideState
            val first = listState.firstVisibleItemIndex
            val shown = listState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
            val rows = loadRows(first, shown, items.itemCount, travel[0], ahead = 2 * shown, behind = 2, flyingFast = flyingFast)
            // The rows on screen are urgent; the ones ahead load a page at a time (GuideLoadQueue.want).
            val urgent = rows.take(shown).mapNotNull { channelAt(it)?.epgRef }.size
            LoadAsk(rows.mapNotNull { channelAt(it)?.epgRef }, urgent, shown, state.viewStartMs, state.windowMs)
        }.collect { a -> vm.ensureProgrammes(a.refs, a.fromMs, a.fromMs + a.windowMs, urgent = a.urgent, minBatch = a.minBatch) }
    }

    // Sedate TV (ui-fix): the logos where the focus is heading are decoded ahead (a page behind, two ahead), a few times a
    // second while moving, so rows where a flight or a run of presses lands show their logos at once (they filled in
    // late on the Streamer). The size is the one ChannelLogo asks for in the guide's rows.
    val warmPx = with(androidx.compose.ui.platform.LocalDensity.current) {
        ((if (Tokens.minimal) 32.dp else 40.dp) * (if (app.tiviate.ui.theme.ThemeState.bigLogos) 1.2f else 1f)).roundToPx() * 2
    }
    LaunchedEffect(Unit) {
        snapshotFlow { tick; state.row to travel[0] }.conflate().collect { (row, dir) ->
            val page = pageRows().coerceAtLeast(1)
            val around = warmRows(row, dir, page, items.itemCount)
            vm.warmLogos(appContext, around.mapNotNull { channelAt(it) }, warmPx)
            kotlinx.coroutines.delay(WARM_EVERY_MS)
        }
    }

    // When the focused row's programmes arrive after the focus was set, snap onto the real programme.
    // Sedate TV (ui-fix): also when the programme held is not this row's (it was picked while the row showed another channel).
    LaunchedEffect(category) {
        snapshotFlow { tick; channelAt(state.row)?.epgRef?.let { vm.programmes[it] } }.collect { focusedRowProgrammes ->
            if (focusedRowProgrammes != null && focusNeedsRepick(state.focused, focusedRowProgrammes) && initialised) {
                state.focusRow(state.row, focusedRowProgrammes)
                tick++
            }
        }
    }

    // Sedate TV (ui-fix): the list changed under the focus (Recent reordered after OK, a playlist reload): the focus follows
    // its channel, or takes the row's new channel, so the header, the highlight and OK always mean the same channel.
    LaunchedEffect(category) {
        snapshotFlow {
            val row = state.row
            val item = if (row in 0 until items.itemCount) items.peek(row) else null
            FocusProbe(tick, row, item?.gen ?: -1, item?.channel?.let(::guideChannelKey), items.itemCount)
        }.collect {
            if (!initialised) return@collect
            val gen = items.itemSnapshotList.items.firstOrNull()?.gen ?: return@collect
            if (gen != vm.listGen) return@collect // the old group's rows, shown for a moment after a switch
            val fix = anchor.check(gen, state.row, { r -> channelAt(r)?.let(::guideChannelKey) }) { key ->
                items.itemSnapshotList.indexOfFirst { it != null && guideChannelKey(it.channel) == key }.takeIf { it >= 0 }
            }
            if (applyFocusFix(fix, state, ::rowProgrammes)) {
                if (fix is FocusFix.Follow) keepRowVisible(margin = 1)
                GuideProbe.focusRow = state.row
                tick++
            }
        }
    }

    // Another playlist: the focus starts again on its first channel. It kept the last playlist's show, which the header
    // then showed beside the new playlist's channel.
    val shownPlaylist = playlist?.id
    val lastPlaylist = remember { arrayOfNulls<Long>(1) }
    LaunchedEffect(shownPlaylist) {
        val before = lastPlaylist[0]
        lastPlaylist[0] = shownPlaylist
        if (before == null || shownPlaylist == null || before == shownPlaylist || !initialised) return@LaunchedEffect
        state.focusRow(0, emptyList())
        listState.scrollToItem(0)
        tick++
    }

    // A guide left open keeps up with the clock (until the viewer moves in time).
    LaunchedEffect(now) {
        if (initialised && state.keepUpWith(System.currentTimeMillis(), rowProgrammes(state.row))) tick++
    }

    // Holding Up/Down steps on its own, faster the longer it is held. The remote's uneven repeats were what made a long
    // scroll stutter. At the top the hold just stops (a single Up there goes to the tabs, but a hold shouldn't jump into them).
    // Sedate TV (guide polish): the press moves one row; held, it flies frame by frame along FlightCurve (from 10 rows a
    // second to a page every 80 ms after about a second), keeps the highlight one row from the edge, and stops the moment
    // the key goes up.
    val flight = remember { GuideFlight() }
    val flightJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val lastRepeat = remember { longArrayOf(0L, 0L) } // [0]: the hold's last key repeat, [1]: when it went down
    val lastPress = remember { longArrayOf(0L) } // Sedate TV (ui-fix): when Up or Down was last pressed

    /** Moves the focus [delta] rows, stopping at the ends; false when it could not move. */
    fun moveRows(delta: Int): Boolean {
        val rows = items.itemCount
        // An empty group (or the list still loading): nothing to step through (95 crash reports, 0.8.0).
        if (rows == 0) return false
        val to = (state.row + delta).coerceIn(0, rows - 1)
        if (to == state.row) return false
        travel[0] = if (delta < 0) -1 else 1
        state.keepUpWith(System.currentTimeMillis(), rowProgrammes(state.row))
        state.moveRow(to - state.row, rows, rowProgrammes(to))
        GuideProbe.focusRow = state.row
        tick++
        return true
    }

    /** The key went up: the flight stops exactly where it is. */
    fun land() {
        flightJob[0]?.cancel()
        flightJob[0] = null
        flight.stop()
        if (flying) {
            flying = false
            flyingFast = false
        }
    }

    fun fly(direction: Int) {
        land()
        // Sedate TV (ui-fix): presses faster than the glide (14 a second on the Streamer) jump the list at once and keep a
        // row of margin, so the highlight stays on screen and in step instead of trailing behind a glide that restarts.
        val pressAt = android.os.SystemClock.uptimeMillis()
        val since = pressAt - lastPress[0]
        lastPress[0] = pressAt
        if (moveRows(direction)) {
            val first = listState.firstVisibleItemIndex
            val inView = state.row in first until first + pageRows().coerceAtLeast(1)
            keepRowVisible(glideMs = PressScroll.glideMs(since, GuideMotion.ROW_MS, inView), margin = PressScroll.margin(since))
        }
        val started = android.os.SystemClock.uptimeMillis()
        flight.start(started)
        lastRepeat[0] = started
        lastRepeat[1] = started
        flightJob[0] = scope.launch {
            while (true) {
                androidx.compose.runtime.withFrameMillis { }
                val now = android.os.SystemClock.uptimeMillis()
                // No key repeats for a while: the key went up where the guide could not see it (a dialog took the keys).
                val quietMs = if (lastRepeat[0] == lastRepeat[1]) 1_200L else 600L
                if (now - lastRepeat[0] > quietMs) { land(); break }
                val page = pageRows().coerceAtLeast(1)
                val n = flight.advance(now, page)
                if (n == 0) continue
                val speed = flight.speed(now, page)
                flying = true
                flyingFast = speed > FAST_ROWS_PER_S
                if (!moveRows(direction * n)) continue // at an end: it waits there for the key to go up
                // Slow enough to see each row: a steady glide from one to the next; faster, the list keeps up at once.
                keepRowVisible(glideMs = if (speed < 20f) (1_000f / speed).toInt().coerceIn(40, 120) else 0, margin = 1, linear = true)
            }
        }
    }

    fun openSheet() {
        val pid = playlist?.id ?: return
        sheet = SheetTarget(channelAt(state.row)?.playlistId ?: pid, channelAt(state.row), category, state.focused?.programme?.title, state.focused?.programme?.startMs, state.focused?.programme?.stopMs)
    }

    /** OK on [block] of [channel]: what aired plays from the archive, fullscreen (true); otherwise the channel live. */
    fun okOn(channel: app.tiviate.data.db.ChannelEntity, block: FocusBlock?): Boolean {
        val nowMs = System.currentTimeMillis()
        // A programme that already aired plays from the channel's archive (catch-up), fullscreen.
        // (Also where the guide has no information: that half hour of the archive.)
        if (block != null && block.stopMs <= nowMs && !settings.alwaysExternalPlayer && vm.playCatchup(channel, block)) {
            nav.back()
            return true
        }
        // Other programmes play the channel live; a programme's description is in the long-OK menu.
        when {
            channel.sameAs(current) -> nav.back() // already playing (Global favorites: the same key in another playlist is not): go fullscreen, no reconnect
            settings.alwaysExternalPlayer -> vm.openOutside(channel) // Sedate reddit-fixes (B2): the controller hands it over
            else -> vm.tune(channel) // preview it here; a second OK goes fullscreen
        }
        return false
    }

    fun onOk() {
        val channel = channelAt(state.row) ?: return
        val block = state.focused
        val nowMs = System.currentTimeMillis()
        // A show still to come (the owner: OK played what was on instead of offering a reminder).
        block?.programme?.takeIf { it.startMs > nowMs }?.let { upcoming = channel to it; return }
        val live = block == null || (block.startMs <= nowMs && nowMs < block.stopMs)
        if (okOn(channel, block)) return
        if (!live) {
            state.backToNow(nowMs, rowProgrammes(state.row))
            tick++
        }
    }

    val listProgrammes = rememberChannelProgrammes(if (listView) listChannel else null, settings.epgPastDays, now, settings.catchupGuess)
    // Sedate TV (guide polish): what the details above the grid show, taken when the focus settles (a moment after a
    // press, and after a hold lets go); only the details read it, so moving through the guide never redraws the top.
    // Sedate TV (ui-fix): it starts from what is known about the row the guide opens on (the playing channel, and its
    // programme when the guide has it), so coming back from full screen never flashes "No programme information".
    val settled = remember {
        mutableStateOf(graph.player.current.value?.let { c ->
            SettledFocus(c, c.epgRef?.let { vm.programmes[it] }?.takeIf { it.isNotEmpty() }?.let { state.blockAt(it, System.currentTimeMillis()) }, false)
        })
    }
    val shownList by androidx.compose.runtime.rememberUpdatedState(listProgrammes)
    val opened by androidx.compose.runtime.rememberUpdatedState(initialised)
    LaunchedEffect(Unit) {
        snapshotFlow { Triple(tick, flying, shownList to listIndex) }.collectLatest { (_, moving, _) ->
            if (moving) return@collectLatest
            kotlinx.coroutines.delay(DETAILS_SETTLE_MS)
            val channel = if (listView) listChannel else channelAt(state.row)
            // Not open yet, or the row not loaded: the details keep what they show (no empty header in between).
            if (!listView && (!opened || channel == null)) return@collectLatest
            val listed = shownList.getOrNull(listIndex)?.takeIf { listView }
            settled.value = SettledFocus(channel, listed?.let { FocusBlock(it.startMs, it.stopMs, it) } ?: state.focused.takeIf { !listView }, listView)
        }
    }
    // Sedate box-fixes (P4): an empty group (no favourites yet) has no channel to tell about; the details kept the
    // playing channel's ("ABC 2 ATLANTA GA (WSB)" over an empty Favorites, Google TV Streamer, 12/19).
    LaunchedEffect(loadedEmpty, listView) { if (loadedEmpty && !listView) settled.value = SettledFocus(null, null, false) }
    // The list starts on what is on now and keeps the selected programme in view.
    LaunchedEffect(listProgrammes) {
        if (listView && listIndex < 0 && listProgrammes.isNotEmpty()) {
            val onAir = onAirIndex(listProgrammes, System.currentTimeMillis())
            listIndex = if (archiveStart) (onAir - 1).coerceAtLeast(0) else onAir // the archive opens on what aired last
        }
    }
    LaunchedEffect(listIndex, listView) { if (listView && listIndex >= 0) runCatching { programmeList.animateScrollToItem((listIndex - 2).coerceAtLeast(0)) } /* report #156 */ }

    fun openList(channel: app.tiviate.data.db.ChannelEntity? = channelAt(state.row)) {
        listChannel = channel
        listIndex = -1
        listView = true
    }

    // Player options → Archive: straight to the playing channel's programmes.
    LaunchedEffect(Unit) {
        val key = GuideLaunch.archiveOf ?: return@LaunchedEffect
        GuideLaunch.archiveOf = null
        graph.player.current.value?.takeIf { it.stableKey == key }?.let { tabsFocused = false; archiveStart = true; openList(it) }
    }

    fun listSheet() {
        val p = listProgrammes.getOrNull(listIndex)
        val ch = listChannel ?: return
        sheet = SheetTarget(ch.playlistId, ch, category, p?.title, p?.startMs, p?.stopMs)
    }

    // The tabs above the guide and "This channel": Up and Down move, OK plays (what aired from the archive), long OK: menu.
    fun handleListKey(native: AndroidKeyEvent): Boolean {
        val code = native.keyCode
        if (!tabsFocused && (code == AndroidKeyEvent.KEYCODE_DPAD_CENTER || code == AndroidKeyEvent.KEYCODE_ENTER)) {
            when (okPress.onKey(native)) {
                KeyAction.Short -> listProgrammes.getOrNull(listIndex)?.let { p -> listChannel?.let { okOn(it, FocusBlock(p.startMs, p.stopMs, p)) } }
                KeyAction.Long -> listSheet()
                KeyAction.None -> Unit
            }
            return true
        }
        if (native.action != AndroidKeyEvent.ACTION_DOWN) return false
        when (code) {
            AndroidKeyEvent.KEYCODE_DPAD_UP -> when {
                tabsFocused -> Unit
                listIndex <= 0 -> tabsFocused = true
                else -> listIndex--
            }
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> when {
                tabsFocused -> tabsFocused = false
                listIndex < listProgrammes.lastIndex -> listIndex++
            }
            AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER -> tabsFocused = false
            AndroidKeyEvent.KEYCODE_DPAD_LEFT -> if (tabsFocused) listView = false
            // The tabs sit above the top row: This channel is the one in the preview (GitHub issue #7), not that row's.
            AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> if (tabsFocused && !listView) openList(current ?: channelAt(state.row))
            AndroidKeyEvent.KEYCODE_MENU -> if (!tabsFocused) listSheet()
            AndroidKeyEvent.KEYCODE_GUIDE -> if (listView) nav.back() else openList()
            else -> return false
        }
        tick++
        return true
    }

    // Sedate TV: a held Left or Right jumps a day (GuideDays.kt); a short press moves one programme as before.
    val leftHold = remember { DayHold() }
    val rightHold = remember { DayHold() }
    var dayNote by remember { mutableStateOf<String?>(null) }
    var dayNoteShown by remember { mutableIntStateOf(0) }
    LaunchedEffect(dayNoteShown) { if (dayNote != null) { kotlinx.coroutines.delay(1_600); dayNote = null } }
    val dayPattern = remember { runCatching { android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), "EEEEdMMMM") }.getOrDefault("EEEE d MMMM") }

    fun jumpDay(forward: Boolean) {
        val refs = (listOfNotNull(channelAt(state.row)?.epgRef) + visibleRefs()).distinct()
        scope.launch {
            val range = vm.guideRange(refs)
            val tz = java.util.TimeZone.getDefault()
            when (val r = dayJump(state.focusTimeMs, forward, range?.first, range?.second, state.minStartMs, state.maxEndMs, tz)) {
                is DayJump.To -> {
                    // Same row, same time of day, the view moved by the same amount so the grid looks as it did.
                    state.panBy(r.focusMs - state.focusTimeMs)
                    state.tapAt(state.row, r.focusMs, rowProgrammes(state.row))
                    keepRowVisible()
                    tick++
                    dayNote = dayJumpLabel(r.focusMs, System.currentTimeMillis(), tz, java.util.Locale.getDefault(), dayPattern) { days ->
                        when (days) { 0 -> t("Today"); 1 -> t("Tomorrow"); -1 -> t("Yesterday"); else -> null }
                    }
                }
                is DayJump.End -> dayNote = if (r.forward) t("The guide has no programmes that far ahead.") else t("The guide has no programmes that far back.")
            }
            dayNoteShown++
        }
    }

    /** Left or Right moving in time: the press steps, the hold jumps a day. True when the key was used. */
    fun timeKey(native: AndroidKeyEvent, hold: DayHold, forward: Boolean): Boolean {
        when (native.action) {
            AndroidKeyEvent.ACTION_DOWN -> when (hold.onDown(native.repeatCount, native.downTime, native.eventTime)) {
                HoldStep.Step -> {
                    state.keepUpWith(System.currentTimeMillis(), rowProgrammes(state.row))
                    state.moveTime(if (forward) +1 else -1, rowProgrammes(state.row))
                    keepRowVisible()
                    tick++
                }
                HoldStep.Jump -> jumpDay(forward)
                HoldStep.None -> Unit
            }
            AndroidKeyEvent.ACTION_UP -> {
                val owned = hold.owns(native.downTime)
                hold.onUp()
                return owned
            }
        }
        return true
    }

    fun handleKey(native: AndroidKeyEvent): Boolean {
        if (tabsFocused || listView) return handleListKey(native)
        // Sedate TV: Right moves in time by press, and jumps a day by hold.
        if (native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_RIGHT) return timeKey(native, rightHold, forward = true)
        // A held Left that is counting towards a day goes on counting, wherever the focus has got to.
        if (native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT && leftHold.owns(native.downTime)) {
            if (native.action == AndroidKeyEvent.ACTION_UP) leftPress.onKey(native)
            timeKey(native, leftHold, forward = false)
            return true
        }
        // Left on the programme on air opens the groups column; a long Left (or Left elsewhere) moves in time.
        if (native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT) {
            state.keepUpWith(System.currentTimeMillis(), rowProgrammes(state.row)) // what is on air right now, as for Right
            if (!state.leftOpensGroups(System.currentTimeMillis())) {
                timeKey(native, leftHold, forward = false)
                return true
            }
            // "Left goes back to aired programmes" (Settings): on a channel with an archive, a long Left opens the groups.
            val toArchive = settings.leftToArchive &&
                channelAt(state.row)?.let { app.tiviate.core.catchup.Catchup.supported(app.tiviate.core.catchup.Catchup.effectiveType(it.catchupType, it.catchupSource, settings.catchupGuess), it.catchupSource) } == true
            val back = { state.moveTime(-1, rowProgrammes(state.row)); keepRowVisible(); tick++ }
            when (leftPress.onKey(native)) {
                KeyAction.Short -> if (toArchive) back() else { side = SideNav.GROUPS }
                KeyAction.Long -> if (toArchive) { side = SideNav.GROUPS } else { back(); leftHold.adopt(native.downTime) }
                KeyAction.None -> Unit
            }
            return true
        }
        // OK: preview / fullscreen / details; long OK: the channel and programme menu.
        if (native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER || native.keyCode == AndroidKeyEvent.KEYCODE_ENTER) {
            when (okPress.onKey(native)) {
                KeyAction.Short -> onOk()
                KeyAction.Long -> openSheet()
                KeyAction.None -> Unit
            }
            return true
        }
        // Repeats of a held Up/Down are ignored: the hold below steps on its own (faster and
        // smoother than the remote's uneven repeats, which restarted the scroll each time).
        val upOrDown = native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_UP || native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_DOWN
        if (native.action == AndroidKeyEvent.ACTION_UP && upOrDown) {
            land()
            return true
        }
        if (native.action != AndroidKeyEvent.ACTION_DOWN) return false
        // Sedate TV (guide polish): a repeat only says the key is still held (nothing else to redraw).
        if (upOrDown && native.repeatCount > 0) {
            lastRepeat[0] = android.os.SystemClock.uptimeMillis()
            return true
        }
        val rows = items.itemCount
        state.keepUpWith(System.currentTimeMillis(), rowProgrammes(state.row)) // Up/Down land on what is on now
        when (native.keyCode) {
            // Up on the top row: the tabs above the guide.
            // Up on the top row: the tabs above the guide (GitHub #5); a hold that reaches the top just stops there.
            AndroidKeyEvent.KEYCODE_DPAD_UP -> if (native.repeatCount == 0) { if (state.row == 0) tabsFocused = true else fly(-1) }
            AndroidKeyEvent.KEYCODE_DPAD_DOWN -> if (native.repeatCount == 0) {
                // "Loop lists": Down on the last row goes back to the first (Up on the first stays the tabs' key, GitHub #5).
                if (settings.wrapLists && rows > 1 && state.row == rows - 1) {
                    state.focusRow(0, rowProgrammes(0))
                    scope.launch { listState.scrollToItem(0) }
                } else fly(+1)
            }
            AndroidKeyEvent.KEYCODE_CHANNEL_UP, AndroidKeyEvent.KEYCODE_PAGE_UP ->
                visibleRows().let { n -> state.moveRow(-n, rows, rowProgrammes((state.row - n).coerceAtLeast(0))) }
            AndroidKeyEvent.KEYCODE_CHANNEL_DOWN, AndroidKeyEvent.KEYCODE_PAGE_DOWN ->
                visibleRows().let { n -> state.moveRow(n, rows, rowProgrammes((state.row + n).coerceAtMost(rows - 1))) }
            AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD, AndroidKeyEvent.KEYCODE_MEDIA_NEXT -> state.jumpHours(pageHours(state.windowMs), rowProgrammes(state.row))
            AndroidKeyEvent.KEYCODE_MEDIA_REWIND, AndroidKeyEvent.KEYCODE_MEDIA_PREVIOUS -> state.jumpHours(-pageHours(state.windowMs), rowProgrammes(state.row))
            AndroidKeyEvent.KEYCODE_MENU -> { openSheet(); return true }
            // The Guide key: this channel's programmes; again: back to the video.
            AndroidKeyEvent.KEYCODE_GUIDE -> { openList(); tick++; return true }
            else -> return false
        }
        keepRowVisible(glideMs = GuideMotion.ROW_MS)
        GuideProbe.focusRow = state.row
        tick++
        return true
    }

    // Back closes what is open; on the bare guide it leaves the app (after a second press unless turned off).
    var lastBackAt by remember { mutableStateOf(0L) }
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toast) { if (toast != null) { kotlinx.coroutines.delay(2_000); toast = null } }
    BackHandler(enabled = LocalScreenActive.current) {
        when {
            upcoming != null -> upcoming = null
            sheet != null -> sheet = null
            pickingPlaylist -> pickingPlaylist = false
            details != null -> details = null
            side == SideNav.RAIL -> side = SideNav.GROUPS
            side == SideNav.GROUPS -> { commitBrowse(); side = SideNav.GRID }
            listView || tabsFocused -> { listView = false; tabsFocused = false; tick++ }
            // Moved back (or ahead) in time: Back returns to what is on now first.
            !state.followsNow -> { state.backToNow(System.currentTimeMillis(), rowProgrammes(state.row)); tick++ }
            backToVideo -> nav.back()
            // "Back in the TV guide returns to the channel" (Settings, GitHub #63): Back goes between the video and the guide.
            settings.guideBackToVideo && current != null -> nav.replaceAll(app.tiviate.ui.Screen.Player)
            !settings.confirmExit || System.currentTimeMillis() - lastBackAt < 2_000 -> activity?.finish()
            else -> {
                lastBackAt = System.currentTimeMillis()
                toast = app.tiviate.ui.ts("Press Back again to exit", "guide_exit")
            }
        }
    }
    LaunchedEffect(details, side, sheet, upcoming) { if (details == null && sheet == null && upcoming == null && side == SideNav.GRID && initialised) focusSoon(gridFocus) }
    // The group browsed to is saved once the groups column closes (not on every move).
    LaunchedEffect(side) { if (side == SideNav.GRID) vm.rememberGroup() }

    // Overlay mode: the guide sits over the full-screen video instead of next to a preview window.
    if (settings.guideOverlay) {
        VideoSlot(settings.displayModeFor(current?.let { "${it.playlistId}:${it.stableKey}" }), settings.zoomPercent, Modifier.fillMaxSize())
    }
    var previewRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    // The preview's bounds are on-screen; the guide column starts further right while the groups are open.
    var guideOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    // Moving through the groups shows that group's channels after a short pause (no OK needed).
    LaunchedEffect(browsing) {
        val c = browsing ?: return@LaunchedEffect
        kotlinx.coroutines.delay(300)
        if (c != category) {
            vm.selectCategory(c, save = false)
            state.focusRow(0, emptyList())
            listState.scrollToItem(0)
            tick++
        }
    }
    // The side menu and groups sit beside the guide and push it right, so the channels stay in view.
    Row(Modifier.fillMaxSize()) {
    if (side != SideNav.GRID) {
        Row(Modifier.fillMaxHeight().background(Tokens.Background)) {
            if (side == SideNav.RAIL) {
                NavRail(
                    onSearch = { side = SideNav.GRID; nav.push(Screen.Search) },
                    onTv = { side = SideNav.GROUPS },
                    onSettings = { side = SideNav.GRID; nav.push(Screen.Settings) },
                    onLibrary = if (libraryCount > 0 && !kids) ({ side = SideNav.GRID; GuideLaunch.menuOnLibrary = true; nav.push(Screen.Library) }) else null,
                    onRecordings = { side = SideNav.GRID; nav.push(Screen.Recordings) },
                    onSports = if (settings.showSports && (hasGuide || settings.sportsScores)) ({ side = SideNav.GRID; nav.push(Screen.Sports) }) else null,
                    onRadar = if (hasGuide && !kids) ({ side = SideNav.GRID; nav.push(Screen.Radar) }) else null,
                    playlistName = playlist?.name,
                    onPlaylists = if (playlists.count { it.enabled } > 1) ({ pickingPlaylist = true }) else null,
                    profileName = if (settings.profiles) activeProfile?.name ?: t("Profiles") else null,
                    onProfile = { graph.askProfile.value = true },
                    focusFirst = railStart,
                )
            }
            GroupsColumn(
                playlistName = playlist?.name,
                playlistKind = when (playlist?.type) {
                    app.tiviate.data.db.PlaylistType.M3U_URL -> t("M3U link")
                    app.tiviate.data.db.PlaylistType.M3U_FILE -> t("Local file")
                    app.tiviate.data.db.PlaylistType.XTREAM -> t("Xtream Codes")
                    app.tiviate.data.db.PlaylistType.STALKER -> t("Stalker portal")
                    null -> null
                },
                entries = remember(groups, playlists, playlist?.id, customGroups, settings.showAllChannels, settings.showFavoritesGroup, settings.showRecentGroup, settings.favoritesOnly, showCatchup, settings.playlistSections) {
                    groupEntries(groups, playlists, playlist?.id, customGroups, settings.showAllChannels, settings.showFavoritesGroup, settings.showRecentGroup, settings.favoritesOnly, showCatchup)
                        .let { if (settings.playlistSections) groupTree(it, playlists, playlist?.id) else it }
                },
                selected = category,
                onPick = { picked ->
                    browsing = null
                    side = SideNav.GRID
                    if (picked != category) {
                        vm.selectCategory(picked)
                        state.focusRow(0, emptyList())
                        scope.launch { listState.scrollToItem(0) }
                        tick++
                    }
                },
                onSwitch = { p -> browsing = null; side = SideNav.GRID; vm.switchPlaylist(p.id) },
                onLeft = { side = SideNav.RAIL },
                onRight = { commitBrowse(); side = SideNav.GRID },
                onBrowse = { browsing = it },
                onHold = { c -> playlist?.id?.let { sheet = SheetTarget(it, null, c) } },
                active = side == SideNav.GROUPS,
            )
        }
    }
    Column(
        Modifier.weight(1f).fillMaxHeight()
            .onGloballyPositioned { guideOrigin = it.positionInRoot() }
            .then(
                if (settings.guideOverlay) Modifier.background(Tokens.Background.copy(alpha = 0.82f))
                else Modifier.backgroundWithHole(Tokens.Background, { previewRect?.translate(-guideOrigin) }, cornerRadius = if (Tokens.minimal) Tokens.Radius else 10.dp),
            )
            .testTag("guide_screen"),
    ) {
        // Top: live preview of the playing channel and details of the focused programme.
        // "Smaller video preview in the TV guide" leaves more rows of the guide in view (Reddit, 5 Dec 2026).
        val top = if (settings.guideSmallPreview) 0.25f else 0.4f
        Row(Modifier.fillMaxWidth().weight(top).padding(start = Tokens.SafeMargin, end = Tokens.SafeMargin, top = 24.dp, bottom = if (Tokens.minimal) 8.dp else 12.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            if (!settings.guideOverlay) Box(Modifier.fillMaxHeight().aspectRatio(16f / 9f).testTag("guide_preview"), contentAlignment = Alignment.Center) {
                val playback by graph.player.engine.state.collectAsStateWithLifecycle()
                VideoSlot(DisplayMode.FIT, 100, Modifier.fillMaxSize(), onBounds = { previewRect = it })
                when {
                    // Nothing playing yet: a play sign until the viewer picks a channel.
                    playback.channelKey == null -> androidx.tv.material3.Icon(
                        androidx.compose.material.icons.Icons.Rounded.PlayCircle, contentDescription = null,
                        tint = Tokens.TextSecondary, modifier = Modifier.size(56.dp),
                    )
                    playback.issue != null -> Text(t(playback.issue!!.title), modifier = Modifier.padding(16.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    playback.isBuffering -> app.tiviate.ui.components.Spinner(32.dp)
                }
                // Discussion #107: the playing channel's picture quality, as the info bar shows it.
                if (playback.videoHeight > 0 && playback.issue == null) {
                    // Sedate TV: the frame rate beside it, in the box full screen flashes too.
                    if (app.tiviate.BuildConfig.SEDATE) app.tiviate.ui.player.QualityBox(playback, Modifier.align(Alignment.BottomEnd).padding(8.dp), tag = "guide_preview_quality")
                    else Text(
                        app.tiviate.ui.player.resolutionLabel(playback.videoHeight),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Tokens.Scrim, Tokens.SmallShape)
                            .padding(horizontal = 8.dp, vertical = 2.dp).testTag("guide_preview_quality"),
                        style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
                    )
                }
            }
            // Sedate TV (guide polish): the details follow the focus once it settles (a moment after a press, and after a
            // hold lets go), in a scope of their own, so moving through the guide never redraws the top of the screen.
            SettledDetails(settled, Modifier.weight(1f)) { f, m ->
                // Sedate box-fixes (P4): an empty group: no details at all.
                if (f != null && f.channel == null && f.block == null && !f.list) { Box(m); return@SettledDetails }
                val waiting = f == null || !f.list && f.channel?.epgRef?.let { !vm.programmes.containsKey(it) } == true
                FocusDetails(f?.block, f?.channel, now, m, description = !settings.guideSmallPreview, loading = waiting)
            }
            Clock(TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Medium))
        }

        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(1f - top).padding(horizontal = if (Tokens.minimal) 8.dp else 12.dp)
                // One holder takes the keys for the grid and "This channel" alike (the guide's own key handling).
                .focusRequester(gridFocus).focusable().onKeyEvent { handleKey(it.nativeKeyEvent) },
        ) {
            val stripWidth = maxWidth - GUIDE_CHANNEL_WIDTH
            val viewStart = withTick(tick) { state.viewStartMs }
            Column(Modifier.fillMaxSize()) {
                // Clicks (an air mouse, a tablet): a tab does what Left and Right do on the tabs; a programme is picked, a second click is OK.
                GuideTabs(listView, tabsFocused) { list ->
                    if (!list) listView = false else if (!listView) openList(current ?: channelAt(state.row))
                    tabsFocused = false
                    tick++
                }
                if (listView) {
                    ChannelProgrammes(listChannel, listProgrammes, now, listIndex.takeIf { !tabsFocused }, programmeList, guessCatchup = settings.catchupGuess, modifier = Modifier.fillMaxSize()) { p ->
                        val i = listProgrammes.indexOf(p)
                        if (i == listIndex && !tabsFocused) listChannel?.let { okOn(it, FocusBlock(p.startMs, p.stopMs, p)) } else listIndex = i
                        tabsFocused = false
                        tick++
                    }
                    return@Column
                }
                val rulerStep = rulerStepMs(state.windowMs, stripWidth.value, androidx.compose.ui.platform.LocalDensity.current.fontScale, state.slotMs)
                GuideHeader(viewStart, state.windowMs, rulerStep, stripWidth, dayLabel(viewStart, now) + "  ·  " + categoryLabel(category), nowMs = now)
                // Touch screens (a tablet held sideways) and pointers (an air mouse on a TV box, TOX3 report #70; TVs once
                // ignored them): drag sideways through time, up and down through channels; a click picks, a second plays.
                val stripPx = with(androidx.compose.ui.platform.LocalDensity.current) { stripWidth.toPx() }
                val channelPx = with(androidx.compose.ui.platform.LocalDensity.current) { GUIDE_CHANNEL_WIDTH.toPx() }
                Box(
                    Modifier.fillMaxSize().then(
                        Modifier.pointerInput(stripPx) {
                            var pending = 0f
                            detectHorizontalDragGestures(onDragEnd = { pending = 0f }) { change, dx ->
                                change.consume()
                                pending += dx
                                val ms = (-pending / stripPx * state.windowMs).toLong()
                                if (kotlin.math.abs(ms) >= 2 * 60_000L) { // a redraw per 2 minutes, not per frame
                                    pending = 0f
                                    state.panBy(ms)
                                    tick++
                                }
                            }
                        },
                    ),
                ) {
                    // Read once here: rows that are not focused get the same inputs as before and skip redrawing.
                    val focusedRow = withTick(tick) { state.row }
                    val focusedBlock = withTick(tick) { state.focused }
                    // Minimalist: while the tabs above have the remote, the grid's selection is drawn quieter (only the selected row gets it).
                    val gridQuiet = Tokens.minimal && tabsFocused
                    val windowMs = state.windowMs
                    NowLine(viewStart, state.windowMs, now, stripWidth) // under the rows: shows between tiles, behind no words
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                    val rowHeight = wholeRowHeight(maxHeight, usual = guideRowHeight(guideScale(settings)), smallest = (if (Tokens.minimal) MINIMAL_SMALLEST_ROW else 48.dp) * guideScale(settings).coerceAtLeast(1f))
                    // Sedate TV (guide polish): a new text size changes the rows' height; the focus stays in view.
                    LaunchedEffect(rowHeight) { kotlinx.coroutines.delay(50); keepRowVisible() }
                    // Sedate TV (ui-fix): the benchmark's view of which rows are on screen (at least half of them) (nothing runs unless it is on).
                    LaunchedEffect(Unit) {
                        snapshotFlow { listState.layoutInfo.let { info -> info.visibleItemsInfo.filter { it.offset + it.size / 2 in info.viewportStartOffset..info.viewportEndOffset }.let { v -> (v.firstOrNull()?.index ?: -1) to (v.lastOrNull()?.index ?: -1) } } }
                            .collect { (a, b) -> if (GuideProbe.on) GuideProbe.shown(a, b) }
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(count = items.itemCount, key = { i -> channelAt(i)?.id ?: -i.toLong() - 1 }, contentType = { "row" }) { i ->
                            val channel = items[i]?.channel
                            val isFocusedRow = i == focusedRow
                            val rowList = channel?.epgRef?.let { vm.programmes[it] }.orEmpty()
                            val guideLoaded = channel?.epgRef?.let { vm.programmes.containsKey(it) } ?: true
                            val empty = remember(rowList, viewStart, windowMs) { state.emptyBlocks(rowList, viewStart, viewStart + windowMs) }
                            Box(
                                Modifier.pointerInput(i, viewStart, rowList) {
                                    // A tap selects the programme under the finger; tapping it again plays (like OK).
                                    detectTapGestures { pos ->
                                        val at = xToTime(pos.x - channelPx, viewStart, windowMs, stripPx)
                                        val block = state.blockAt(rowList, at)
                                        tabsFocused = false
                                        if (i == state.row && state.focused == block) onOk() else { state.tapAt(i, at, rowList); tick++ }
                                    }
                                },
                            ) {
                            GuideRow(
                                channel = channel,
                                programmes = rowList,
                                emptyBlocks = empty,
                                viewStartMs = viewStart,
                                windowMs = state.windowMs,
                                nowMs = now,
                                stripWidth = stripWidth,
                                isPlaying = channel != null && channel.sameAs(current),
                                showNumber = settings.showChannelNumbers,
                                focused = if (isFocusedRow) focusedBlock else null,
                                highlight = settings.guideHighlight,
                                reminders = reminders,
                                recordings = recordings,
                                guessCatchup = settings.catchupGuess,
                                number = if (app.tiviate.data.numbersFromOne(category, settings.numberEachGroup, settings.numberFavorites)) i + 1 else null,
                                rowHeight = rowHeight,
                                genreColours = settings.genreColours,
                                guideLoaded = guideLoaded,
                                quiet = isFocusedRow && gridQuiet,
                                logos = !flyingFast,
                                seed = i.toLong(),
                            )
                            }
                        }
                    }
                    }
                    GuideDayBadge(dayNote, Modifier.align(Alignment.TopCenter).padding(top = 12.dp))
                    GuideFlyingLabel(flying, Modifier.align(Alignment.Center).padding(start = GUIDE_CHANNEL_WIDTH)) {
                        tick.let { // read here: following the focus redraws only the label
                            channelAt(state.row)?.let { c ->
                                val fromOne = app.tiviate.data.numbersFromOne(category, settings.numberEachGroup, settings.numberFavorites)
                                FlyingInfo(
                                    number = if (fromOne) "${state.row + 1}" else c.number.toString(),
                                    name = c.name,
                                    // Sedate TV (ui-fix): in All channels (and Favorites, Recent) the group says where in the list the viewer is.
                                    group = c.groupName?.takeIf { it.isNotBlank() && category !is Category.Group }?.let { shownGroups[it] ?: it },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
    details?.let { ProgrammeDetailsDialog(it) { details = null } }
    upcoming?.let { (ch, p) ->
        UpcomingChoices(ch, p, onClose = { upcoming = null }, onMessage = { toast = it }) {
            upcoming = null
            // Watch now: what OK did before, the channel live, and the guide back on now.
            if (!okOn(ch, FocusBlock(p.startMs, p.stopMs, p))) { state.backToNow(System.currentTimeMillis(), rowProgrammes(state.row)); tick++ }
        }
    }
    if (pickingPlaylist) {
        app.tiviate.ui.player.ChoiceDialog(
            t("Playlists"),
            playlists.filter { it.enabled }.map { p ->
                app.tiviate.ui.player.Choice(p.name, p.id == playlist?.id) {
                    pickingPlaylist = false
                    side = SideNav.GRID
                    if (p.id != playlist?.id) { browsing = null; vm.switchPlaylist(p.id) }
                }
            },
            tag = "playlist_picker", onDismiss = { pickingPlaylist = false },
        )
    }
    sheet?.let { t ->
        ChannelSheet(
            t, onClose = { sheet = null }, onDescription = state.focused?.let { b -> { details = b } }, onMessage = { toast = it },
            // Any channel's programmes as a list (GitHub issue #7).
            onProgrammes = t.channel?.let { c -> { tabsFocused = false; openList(c) } },
        )
    }
    toast?.let { app.tiviate.ui.player.Toast(it) }
}

/** OK on a show still to come (the guide, Radar): be reminded, record it (not on a kids profile), or watch the channel now. */
@Composable
internal fun UpcomingChoices(
    ch: app.tiviate.data.db.ChannelEntity, p: app.tiviate.data.db.ProgrammeEntity,
    onClose: () -> Unit, onMessage: (String) -> Unit, onWatch: () -> Unit,
) {
    val graph = LocalGraph.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings by graph.settings.settings.collectAsState(initial = app.tiviate.data.AppSettings())
    val kids by graph.profiles.kidsOn.collectAsState(initial = false)
    val active by remember { graph.db.recordings().observeActive() }.collectAsState(initial = emptyList())
    val now = System.currentTimeMillis()
    val reminded = app.tiviate.data.Reminders.key(ch.playlistId, ch.stableKey, p.startMs) in app.tiviate.data.Reminders.keys(settings)
    val booked = active.firstOrNull { it.playlistId == ch.playlistId && it.stableKey == ch.stableKey && it.stopMs >= p.stopMs && it.title == p.title }
    val choices = buildList {
        add(app.tiviate.ui.player.Choice(if (reminded) t("Cancel reminder") else t("Remind me"), false) {
            onClose()
            graph.appScope.launch {
                val set = app.tiviate.data.Reminders.toggle(context, graph.settings, ch, p.title, p.startMs)
                onMessage(if (set) tf("Reminder set for %s", dayLabel(p.startMs, now) + " " + android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(p.startMs))) else t("Reminder cancelled"))
            }
        })
        if (settings.recordingAllowed && !kids) add(app.tiviate.ui.player.Choice(if (booked != null) t("Cancel recording") else t("Record"), false) {
            onClose()
            graph.appScope.launch {
                if (booked != null) {
                    app.tiviate.data.record.Recordings.stop(context, booked.id)
                    onMessage(t("Recording cancelled"))
                } else {
                    app.tiviate.data.record.Recordings.schedule(context, ch, p.title, p.startMs, p.stopMs + app.tiviate.data.record.Recordings.lateMs(settings))
                    onMessage(t("Recording scheduled"))
                }
            }
        })
        add(app.tiviate.ui.player.Choice(t("Watch now"), false, onWatch))
    }
    app.tiviate.ui.player.ChoiceDialog(
        p.title, choices, tag = "upcoming_choices", onDismiss = onClose,
        message = dayLabel(p.startMs, now) + " · " + formatTime(p.startMs) + " – " + formatTime(p.stopMs) + " · " + ch.name,
    )
}

/** Sedate TV (ui-fix): what the focus check watches: the focus row, its channel and the list it came from. */
private data class FocusProbe(val tick: Int, val row: Int, val gen: Int, val key: String?, val count: Int)

/** Sedate TV (guide polish): what the guide asks the loader for. */
private data class LoadAsk(val refs: List<String>, val urgent: Int, val minBatch: Int, val fromMs: Long, val windowMs: Long)

/** Sedate TV (guide polish): how long the focus rests before the details above the grid follow it. */
private const val DETAILS_SETTLE_MS = 80L

/** Sedate TV (guide polish): faster than this (rows a second) a hold loads no programmes and shows logo tiles. */
private const val FAST_ROWS_PER_S = 25f

/** Sedate TV (ui-fix): how often the logos ahead are warmed while the focus moves. */
private const val WARM_EVERY_MS = 150L

/** Sedate TV (guide polish): the focus the details show, taken when it settled. */
private class SettledFocus(val channel: app.tiviate.data.db.ChannelEntity?, val block: FocusBlock?, val list: Boolean)

/** Sedate TV (guide polish): [content] redraws when the focus settles ([focus] is read here, in a scope of its own). */
@Composable
private fun SettledDetails(focus: androidx.compose.runtime.State<SettledFocus?>, modifier: Modifier, content: @Composable (SettledFocus?, Modifier) -> Unit) {
    content(focus.value, modifier)
}

/** Reads a value while depending on [tick], so the composable refreshes after GuideState changes. */
@Composable
private inline fun <T> withTick(@Suppress("UNUSED_PARAMETER") tick: Int, block: () -> T): T = block()

internal fun dayLabel(ms: Long, now: Long): String = when {
    DateUtils.isToday(ms) -> t("Today")
    DateUtils.isToday(ms - DateUtils.DAY_IN_MILLIS) -> t("Tomorrow")
    DateUtils.isToday(ms + DateUtils.DAY_IN_MILLIS) -> t("Yesterday")
    else -> java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(java.util.Date(ms))
}

@Composable
/** [description]: off beside the smaller preview, where not even one line of it fits. */
private fun FocusDetails(block: FocusBlock?, channel: app.tiviate.data.db.ChannelEntity?, now: Long, modifier: Modifier, description: Boolean = true, loading: Boolean = false) {
    val p = block?.programme
    // Sedate TV (guide polish): the channel's programmes are still on their way: a quiet placeholder, not "No programme information".
    val waiting = loading && p == null
    val live = block != null && block.startMs <= now && now < block.stopMs
    // The card only where the details keep room beside it: with the side menu and groups open the guide is narrow,
    // and a card at full size squeezed the title and times into one letter a line.
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxHeight()) {
    // Minimalist: no card at all; the details take the whole width and the time left is a line of accent text.
    // Minimalist's narrower side menu leaves a sliver here while it is open: too narrow to read, so nothing is drawn.
    if (Tokens.minimal && maxWidth < 180.dp) return@BoxWithConstraints
    val card = !Tokens.minimal && (block != null || channel != null) && maxWidth - maxHeight * 0.87f - 20.dp >= 240.dp
    // Minimalist: the programme's picture alone (no ring, no card), where the card would have fitted; none without one.
    val picture = p?.iconUrl?.takeIf { Tokens.minimal && maxWidth - maxHeight * 0.87f - 20.dp >= 240.dp }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            channel?.name?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold)) }
            if (waiting) {
                androidx.compose.foundation.layout.Box(Modifier.padding(top = 4.dp).width(240.dp).height(20.dp).background(Tokens.Raised.copy(alpha = 0.6f), Tokens.SmallShape))
            } else Text(p?.let { app.tiviate.ui.components.withoutGuideNewMark(it.title, it.isNew) } ?: t("No programme information"), maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            if (block != null && !waiting) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${formatTime(block.startMs)} – ${formatTime(block.stopMs)}" + (p?.episode?.let { "  ·  $it" } ?: ""),
                        // Minimalist: one line, ellipsised, so a long episode never squeezes out the time left after it.
                        modifier = if (Tokens.minimal) Modifier.weight(1f, fill = false) else Modifier,
                        maxLines = if (Tokens.minimal) 1 else Int.MAX_VALUE,
                        overflow = if (Tokens.minimal) TextOverflow.Ellipsis else TextOverflow.Clip,
                        style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize),
                    )
                    if (p?.isNew == true) app.tiviate.ui.components.NewBadge()
                    if (Tokens.minimal && live) Text(tf("%d min left", minutesLeft(block.stopMs, now)), maxLines = 1, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                }
                // No room for the card: the time left as a line under the times, as before.
                if (live && !card && Tokens.minimal) {
                    ProgressLine(progressOf(block.startMs, block.stopMs, now), Modifier.fillMaxWidth(), height = 2.dp)
                } else if (live && !card) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ProgressLine(progressOf(block.startMs, block.stopMs, now), Modifier.weight(1f))
                        Text(tf("%d min left", minutesLeft(block.stopMs, now)), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    }
                }
            }
            // Discussion #132 (dav-hofmann): as much of it as the space below holds, not four lines with room left under them.
            p?.description?.takeIf { description }?.let { Text(it, modifier = Modifier.weight(1f, fill = false).testTag("guide_description"), overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize)) }
        }
        // Design 4: the time left as a ring on a card, over the programme's picture or the channel's logo.
        if (card) {
            TimeCard(p?.iconUrl, channel, block?.takeIf { live }?.let { progressOf(it.startMs, it.stopMs, now) to minutesLeft(it.stopMs, now) })
        } else if (picture != null) {
            Box(Modifier.fillMaxHeight().aspectRatio(0.87f, matchHeightConstraintsFirst = true).clip(Tokens.Shape)) {
                RemoteImage(picture, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().testTag("guide_programme_icon"))
            }
        }
    }
    }
}

/** How much of the programme has played, as a ring: a faint track and the accent part. */
@Composable
private fun TimeRing(played: Float, modifier: Modifier, stroke: androidx.compose.ui.unit.Dp) {
    val accent = Tokens.Cyan
    androidx.compose.foundation.Canvas(modifier) {
        val w = stroke.toPx()
        val topLeft = androidx.compose.ui.geometry.Offset(w / 2, w / 2)
        val arc = androidx.compose.ui.geometry.Size(size.width - w, size.height - w)
        drawArc(Color.White.copy(alpha = 0.18f), 0f, 360f, false, topLeft, arc, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
        drawArc(accent, -90f, 360f * played.coerceIn(0f, 1f), false, topLeft, arc, style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
    }
}

/**
 * The card beside the details: the programme's picture (GitHub #97: whole, not cropped; GitHub #102: no taller than
 * the video beside it), else the channel's logo; on the programme airing now, a ring of how much has played and the
 * minutes left. One shape for both, so moving between channels with and without pictures doesn't shift the details.
 */
@Composable
private fun TimeCard(pictureUrl: String?, channel: app.tiviate.data.db.ChannelEntity?, left: Pair<Float, Int>?) {
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.fillMaxHeight().aspectRatio(0.87f, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(16.dp)).background(Tokens.Surface),
    ) {
        if (pictureUrl != null) {
            RemoteImage(pictureUrl, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().testTag("guide_programme_icon"))
        } else if (channel != null) {
            app.tiviate.ui.components.ChannelLogo(
                channel, if (left != null) 28.dp else 56.dp,
                Modifier.align(if (left != null) Alignment.TopStart else Alignment.Center).padding(10.dp),
            )
        }
        left?.let { (played, minutes) ->
            if (pictureUrl != null) {
                // On a picture: a small badge in its corner (the owner: the big ring in the middle covered the poster).
                Row(
                    Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Color.Black.copy(alpha = 0.72f), Tokens.PillShape)
                        .padding(start = 5.dp, end = 10.dp, top = 5.dp, bottom = 5.dp).testTag("guide_time_ring"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TimeRing(played, Modifier.size(20.dp), stroke = 3.dp)
                    Text(tf("%d min", minutes), maxLines = 1, style = TextStyle(color = Tokens.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold))
                }
            } else {
                // A plain card (the channel's logo): the ring big in the middle.
                val ring = (maxHeight * 0.55f).coerceIn(44.dp, 84.dp)
                Box(Modifier.align(Alignment.Center).size(ring).testTag("guide_time_ring"), contentAlignment = Alignment.Center) {
                    TimeRing(played, Modifier.fillMaxSize(), stroke = 6.dp)
                    Text(tf("%d min", minutes), maxLines = 1, style = TextStyle(color = Tokens.Text, fontSize = (ring.value * 0.19f).sp, fontWeight = FontWeight.ExtraBold))
                }
            }
        }
    }
}

@Composable
private fun ProgrammeDetailsDialog(block: FocusBlock, onClose: () -> Unit) = ProgrammeDetailsDialog(block.programme, block.startMs, block.stopMs, onClose)

/** A programme's picture, title, times and whole description, over the screen; also the channel list's Right (GitHub #127). */
@Composable
internal fun ProgrammeDetailsDialog(p: app.tiviate.data.db.ProgrammeEntity?, startMs: Long, stopMs: Long, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }
    Box(Modifier.fillMaxSize().background(Tokens.Scrim).testTag("programme_details"), contentAlignment = Alignment.Center) {
        Column(Modifier.width(620.dp).background(Tokens.Surface, Tokens.Shape).padding(if (Tokens.minimal) 16.dp else 28.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp)) {
            p?.iconUrl?.let { RemoteImage(it, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(240.dp).background(Tokens.Raised, Tokens.SmallShape)) }
            Text(p?.let { app.tiviate.ui.components.withoutGuideNewMark(it.title, it.isNew) } ?: t("No programme information"), style = TextStyle(color = Tokens.Text, fontSize = if (Tokens.minimal) Tokens.HeadingSize else Tokens.TitleSize, fontWeight = FontWeight.SemiBold))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${formatTime(startMs)} – ${formatTime(stopMs)}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                if (p?.isNew == true) app.tiviate.ui.components.NewBadge()
            }
            p?.description?.let { Text(it, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize)) }
            // Minimalist: Close a little further from the text (12 dp in all).
            FocusSurface(onClick = onClose, modifier = Modifier.then(if (Tokens.minimal) Modifier.padding(top = Tokens.Gap) else Modifier).focusRequester(first), container = Tokens.Raised, shape = if (Tokens.minimal) Tokens.PillShape else Tokens.Shape) {
                Text(t("Close"), modifier = if (Tokens.minimal) Modifier.padding(horizontal = 16.dp, vertical = 7.dp) else Modifier.padding(horizontal = 22.dp, vertical = 12.dp), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

/** A one-shot request from the player: open the guide on this channel's archive ("This channel", what aired last). */
object GuideLaunch {
    var archiveOf: String? = null
    /** The guide was opened from the playing video (not by backing out of it): Back returns there. */
    var fromVideo = false

    /** Movies & Series was opened from the side menu: coming back opens the menu on it. */
    var menuOnLibrary = false
}
