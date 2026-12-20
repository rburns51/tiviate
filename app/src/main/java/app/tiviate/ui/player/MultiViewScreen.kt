package app.tiviate.ui.player

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import app.tiviate.AppGraph
import app.tiviate.data.AppSettings
import app.tiviate.data.Parental
import app.tiviate.data.PlaylistChannel
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.db.accountKey
import app.tiviate.player.StreamType
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

private const val TILES = MAX_TILES

enum class TileMove { LEFT, RIGHT, UP, DOWN }

/** 2 × 2, one big and three small, or two side by side (Reddit, dberthia: more layouts). Sedate TV: now data, see [MultiViewLayouts]. */
internal enum class MultiLayout(val spec: MultiViewLayout) { GRID(MultiViewLayouts.GRID), BIG(MultiViewLayouts.BIG_THREE_RIGHT), TWO(MultiViewLayouts.TWO) }

internal fun multiLayout(big: Boolean, two: Boolean): MultiLayout = when {
    two -> MultiLayout.TWO
    big -> MultiLayout.BIG
    else -> MultiLayout.GRID
}

internal fun multiViewMove(selected: Int, move: TileMove, big: Boolean): Int = multiViewMove(selected, move, if (big) MultiLayout.BIG else MultiLayout.GRID)

/** The tile the D-pad moves to (Sedate TV: worked out from the layout's rectangles). */
internal fun multiViewMove(selected: Int, move: TileMove, layout: MultiLayout): Int = layout.spec.move(selected, move)

/** How many pictures a layout shows: two side by side leaves the last two positions closed. */
internal fun multiViewShown(layout: MultiLayout): Int = layout.spec.count

/** Make main picture: the tile at [position] and the big one (position 0) change places. [order] holds a tile per position. */
internal fun multiViewSwap(order: List<Int>, position: Int): List<Int> =
    order.toMutableList().also { it[0] = order[position]; it[position] = order[0] }

/** Where the picture at [position] goes on a [width] × [height] screen. */
internal fun multiViewPlace(layout: MultiLayout, position: Int, width: Int, height: Int): IntRect = layout.spec.place(position, width, height)

/**
 * Up to four channels at once (2 × 2, or one big and three small: Settings → Playback). The selected tile has the sound and a yellow frame. Remote: the
 * D-pad picks a tile, OK chooses its channel, Back shows the selected one fullscreen. Touch: tap a tile to
 * select it, tap it again to choose its channel. Each tile is a small player of its own (at most 720p, so
 * low-end TVs keep up); each one uses one of the provider's connections.
 */
@Composable
fun MultiViewScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val tiles = remember { mutableStateListOf<TileChoice?>(*arrayOfNulls(TILES)) }
    // The tile at each position on screen. Make main picture and another layout only move pictures: each tile keeps
    // its player, so its stream stays open instead of being opened again next to the old one.
    val order = remember { mutableStateListOf(*Array(TILES) { it }) }
    var selected by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf(false) }
    val root = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    // Each provider account's max_connections, asked once per visit.
    val limits = remember { mutableMapOf<String, Int?>() }
    // One pick at a time, each counting the ones before it (asking a limit can take seconds); a newer pick or
    // Empty for a tile replaces one still waiting.
    val pickLock = remember { Mutex() }
    val picks = remember { arrayOfNulls<Job>(TILES) }
    // Sedate TV: the layout is data (MultiViewLayouts), remembered in Settings; the first frame already has it.
    val layout by produceState(MultiViewLayouts.of(graph.settings.latest)) { graph.settings.screenSettings.collect { value = MultiViewLayouts.of(it) } }
    var choosingLayout by remember { mutableStateOf(false) }
    // Sedate TV: the layouts in a bar along the bottom. It shows as multi-view opens and hides after eight seconds.
    val sedate = app.tiviate.BuildConfig.SEDATE
    var bar by remember { mutableStateOf(if (sedate) LayoutBarState().peek() else LayoutBarState()) }
    LaunchedEffect(bar.shown, bar.touch) { if (bar.shown) { delay(LAYOUT_BAR_MS); bar = bar.hide() } }
    // Sedate TV: the tile with the sound. Moving to another picture takes the sound along once that picture has a
    // channel; over an empty one (and while its channel is chosen) the sound stays where it was.
    var audioTile by remember { mutableIntStateOf(0) }
    // A tile that stopped trying (Sedate TV #41) takes OK as "try again"; each press is a new number for that tile.
    val stopped = remember { mutableStateListOf(*Array(TILES) { false }) }
    val retryAsks = remember { mutableStateListOf(*Array(TILES) { 0 }) }
    val playlistUa by produceState<String?>(null) {
        value = graph.settings.settings.first().activePlaylistId?.let { graph.playlists.get(it)?.userAgent }
    }
    // Sedate TV (ui-fix): the tile showing the main player (see the start below), or null.
    var mainTile by remember { mutableStateOf<Int?>(null) }
    // A channel for a tile, within the connections; a newer pick for the same tile replaces one still waiting.
    fun pick(slot: Int, c: ChannelEntity) {
        picks[slot]?.cancel()
        picks[slot] = scope.launch {
            pickLock.withLock {
                val choice = withinLimit(graph, c, tiles.filterIndexed { i, _ -> i != slot }.filterNotNull(), limits)
                ensureActive() // replaced meanwhile
                tiles[slot] = choice
                // Sedate TV (ui-fix): the main picture's tile changes the main player's channel.
                if (slot == mainTile) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { graph.player.tune(c, playlistUa) }
            }
        }
    }
    // A locked channel waits for the PIN, as in the main player; the tile stays as it was until it is right.
    fun pickOrAsk(slot: Int, c: ChannelEntity) {
        if (!multiViewNeedsPin(graph.settings.latest, graph.player.unlocked.value, c)) return pick(slot, c)
        picks[slot]?.cancel()
        graph.player.pinRequest.value = { pick(slot, c) }
    }
    // The default User-Agent and the UDP proxy from Settings, for the tiles' links.
    val prefs by produceState(graph.settings.latest) { graph.settings.screenSettings.collect { value = it } }
    // Sedate base (multi-view parental lock + stops when hidden): Home or the TV's sleep locks again, as for the main
    // player. A tile showing a locked channel then stays stopped on return until the PIN is given again.
    val unlocked by graph.player.unlocked.collectAsState()
    fun tileLocked(n: Int): Boolean = tiles[n]?.let { tc -> multiViewNeedsPin(prefs, unlocked, tc.playing?.channel ?: tc.picked) } ?: false
    // The same, read straight from the player at the moment of return (no recomposition runs while hidden).
    fun tileLockedNow(n: Int): Boolean =
        tiles[n]?.let { tc -> multiViewNeedsPin(graph.settings.latest, graph.player.unlocked.value, tc.playing?.channel ?: tc.picked) } ?: false
    LifecycleStartEffect(Unit) {
        if ((0 until TILES).any { tileLockedNow(it) } && graph.player.pinRequest.value == null) graph.player.pinRequest.value = {}
        onStopOrDispose { }
    }

    // Sedate TV (ui-fix): the channel on screen stays in the first tile as the main player itself, still playing: no
    // second connection, no reconnect, no old frame (Google TV Streamer, 12/19). [mainTile] is the tile it shows in;
    // null when an archive programme was playing (the first tile then opens the channel live, as before).
    val holes = remember { mutableStateMapOf<Int, androidx.compose.ui.geometry.Rect>() }
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    // The tiles' own players, so Back can let go of their streams before the main player opens another.
    val tilePlayers = remember { mutableMapOf<Int, ExoPlayer>() }
    val engineState by graph.player.engine.state.collectAsState()
    // The main picture has the sound only while its tile is selected (applied again when the player changes inside).
    LaunchedEffect(mainTile, selected, audioTile, order.toList(), engineState) {
        mainTile?.let { m -> graph.player.setMainVolume(if (if (sedate) audioTile == m else order.getOrNull(selected) == m) 1f else 0f) }
    }
    DisposableEffect(Unit) { onDispose { graph.player.setMainVolume(1f) } }
    // Back from Home or the TV's sleep: the main player opens its channel again, as the player screen does (the tiles
    // open theirs in Tile).
    LifecycleStartEffect(Unit) {
        if (mainTile?.let { tiles[it] } != null) graph.player.resumeAfterHidden()
        onStopOrDispose { }
    }

    // The channel on screen starts in the first tile (from the playlist it was playing from).
    LaunchedEffect(Unit) {
        val current = graph.player.current.value
        val from = graph.player.playingFrom.value
        if (current != null && graph.player.catchup.value == null) mainTile = 0 else graph.player.stop()
        if (tiles[0] == null && current != null) {
            val playing = from ?: graph.playlists.get(current.playlistId)?.let { PlaylistChannel(current, it) }
            tiles[0] = TileChoice(current, playing, from?.let { tf("Playing from %s", it.playlist.name) })
        }
        // Sports → Watch in multi-view: the game's channel in the next tile (within the account's connections).
        graph.multiViewExtra.value?.let { extra ->
            graph.multiViewExtra.value = null
            if (extra.stableKey != current?.stableKey || extra.playlistId != current?.playlistId) {
                if (multiViewNeedsPin(graph.settings.latest, graph.player.unlocked.value, extra)) graph.player.pinRequest.value = { pick(1, extra) }
                else tiles[1] = withinLimit(graph, extra, tiles.filterIndexed { i, _ -> i != 1 }.filterNotNull(), limits)
            }
        }
        focusSoon(root)
    }
    if (LocalFormFactor.current == FormFactor.PHONE) {
        DisposableEffect(Unit) {
            val activity = context as? Activity
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            onDispose { activity?.let { app.tiviate.ui.phone.Rotation.free(it) } }
        }
    }
    // Back: the main picture full screen (Sedate box-fixes P2, MultiViewExit). The main player's channel kept playing the
    // whole time, so it simply grows to fill the screen: no connection opened, none dropped. The tiles let go of their
    // streams first, their connections closed at once (TileCalls). Only a big picture the viewer made from another tile,
    // or an emptied main picture, has the main player open a channel, after the tiles have closed theirs.
    fun leave() {
        val exit = MultiViewExit.of(order.toList(), tiles.map { it != null }, mainTile?.takeIf { tiles[it] != null }, layout.hasMain)
        val closed = TileCalls.stopAll(tilePlayers.values.toList())
        val channel = exit?.takeIf { it.tune }?.let { tiles[it.tile]?.picked }
        app.tiviate.data.EventLog.note(
            "Multi-view",
            "Back: ${if (channel != null) "the big picture's channel opens full screen" else "the main picture full screen"}; tiles stopped, $closed open connection(s) closed",
        )
        nav.back()
        channel?.let { graph.player.tune(it, playlistUa) }
    }
    BackHandler(enabled = !picking && !choosingLayout) { if (bar.hasKeys) bar = bar.hide() else leave() }
    LaunchedEffect(selected, order.toList(), tiles.toList()) {
        val under = order[selected]
        if (tiles[under] != null) audioTile = under
        // The picture with the sound was emptied or left the layout: the sound goes to the selected one, else to any.
        else if (tiles[audioTile] == null || order.indexOf(audioTile) >= layout.count) (0 until layout.count).map { order[it] }.firstOrNull { tiles[it] != null }?.let { audioTile = it }
    }
    // One big and three small: a small tile's channel swaps into the big one (an imd-tv idea). Also straight from the
    // tile: hold OK, or on a touch screen a double tap or a long press (discussion #122, AlexYangYH).
    fun makeMain(i: Int): Boolean {
        if (!layout.hasMain || i == 0 || tiles[order[i]] == null) return false
        val m = mainTile
        if (layout.pip && m != null && (order[0] == m || order[i] == m)) {
            // Sedate TV (ui-fix): a corner picture can't sit over the main player's picture (it is drawn under the screen),
            // so in these layouts the main player stays the full picture and the two channels change places instead.
            val other = if (order[0] == m) order[i] else order[0]
            val a = tiles[m]
            val b = tiles[other]
            tiles[other] = a
            tiles[m] = b
            b?.picked?.let { graph.player.tune(it, playlistUa) }
            selected = 0
            return true
        }
        multiViewSwap(order, i).forEachIndexed { position, tile -> order[position] = tile }
        selected = 0
        return true
    }
    val okPress = remember { app.tiviate.ui.components.LongPressDetector() }
    // OK on a tile: try a stopped one again, else its channel list.
    fun okOn(position: Int) {
        val n = order[position]
        if (stopped[n]) retryAsks[n] = retryAsks[n] + 1 else picking = true
    }
    // Another layout: the tiles that stay on screen keep their players (and streams); the sound stays where it was
    // when that picture is still there, else it goes to the layout's own sound tile.
    fun chooseLayout(to: MultiViewLayout) {
        choosingLayout = false
        bar = if (bar.shown) bar.peek() else bar
        // Sedate TV (ui-fix): in a corner layout the main player's tile is the full picture (see makeMain).
        mainTile?.let { m -> order.indexOf(m).takeIf { to.pip && it > 0 }?.let { at -> multiViewSwap(order, at).forEachIndexed { position, tile -> order[position] = tile }; if (selected == at) selected = 0 else if (selected == 0) selected = at } }
        if (selected >= to.count) selected = to.audio
        graph.appScope.launch { graph.settings.update { MultiViewLayouts.choose(it, to) } }
        root.requestFocusSafely()
    }

    Column(
        // Sedate TV (ui-fix): black all around, with a hole where the main player's picture shows through.
        Modifier.fillMaxSize()
            .onGloballyPositioned { origin = it.positionInRoot() }
            .backgroundWithHole(androidx.compose.ui.graphics.Color.Black, { mainTile?.takeIf { tiles[it] != null && order.indexOf(it) < layout.count }?.let { holes[it] }?.translate(-origin) })
            .testTag("multiview_screen")
            .focusRequester(root)
            .onKeyEvent { e ->
                if (picking || choosingLayout) return@onKeyEvent false
                val code = e.nativeKeyEvent.keyCode
                // The layout bar has the D-pad: Left and Right step through the layouts, OK takes one, Up puts it away.
                if (bar.hasKeys) {
                    if (e.type == KeyEventType.KeyDown) when (code) {
                        AndroidKeyEvent.KEYCODE_DPAD_LEFT -> bar = bar.step(-1)
                        AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> bar = bar.step(1)
                        AndroidKeyEvent.KEYCODE_DPAD_UP -> bar = bar.hide()
                        AndroidKeyEvent.KEYCODE_DPAD_DOWN -> bar = bar.copy(touch = bar.touch + 1)
                        AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER -> bar.focus?.let { chooseLayout(it) }
                        else -> return@onKeyEvent false
                    }
                    return@onKeyEvent code in setOf(AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.KEYCODE_DPAD_RIGHT, AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_DPAD_DOWN, AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER)
                }
                if (code == AndroidKeyEvent.KEYCODE_DPAD_CENTER || code == AndroidKeyEvent.KEYCODE_ENTER) {
                    when (okPress.onKey(e.nativeKeyEvent)) {
                        app.tiviate.ui.components.KeyAction.Short -> okOn(selected)
                        app.tiviate.ui.components.KeyAction.Long -> if (!makeMain(selected)) picking = true
                        app.tiviate.ui.components.KeyAction.None -> Unit
                    }
                    return@onKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (code) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> { selected = layout.move(selected, TileMove.LEFT); true }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> { selected = layout.move(selected, TileMove.RIGHT); true }
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> { selected = layout.move(selected, TileMove.UP); true }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        // Sedate TV: Down from a picture with none under it opens the layout bar.
                        val to = layout.move(selected, TileMove.DOWN)
                        if (sedate && to == selected) bar = bar.open(layout) else selected = to
                        true
                    }
                    else -> false
                }
            }
            .focusable(),
    ) {
        // Every tile is a child of this one layout, in tile order whatever its position, so a swap or another layout
        // only moves and resizes its picture. Positions the layout doesn't have stay closed (no players, no connections).
        val shown = layout.count
        // Sedate TV: a short move from the old places to the new ones (off with Settings → Animations).
        val motion = rememberTileMotion(layout, order.toList())
        Layout(
            content = {
                for (n in 0 until TILES) {
                    val i = order.indexOf(n)
                    if (i < shown) key(n) {
                        Tile(
                            choice = tiles[n], index = i, selected = i == selected, audible = if (sedate) n == audioTile else i == selected, http = graph.http, settings = prefs, locked = tileLocked(n), lockedNow = { tileLockedNow(n) },
                            texture = layout.pip, retryAsk = retryAsks[n], onStopped = { stopped[n] = it },
                            main = n == mainTile, mainState = if (n == mainTile) engineState else null,
                            onHole = { r -> if (r == null) holes.remove(n) else holes[n] = r },
                            onPlayer = { p -> if (p == null) tilePlayers.remove(n) else tilePlayers[n] = p },
                            modifier = Modifier.layoutId(i).pointerInput(i) {
                                detectTapGestures(onDoubleTap = { makeMain(i) }, onLongPress = { makeMain(i) }) { if (selected == i) okOn(i) else selected = i }
                            },
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxSize().testTag(
                when (layout) {
                    MultiViewLayouts.TWO -> "multiview_two"
                    MultiViewLayouts.BIG_THREE_RIGHT -> "multiview_big"
                    else -> "multiview_layout_${layout.id}"
                },
            ),
        ) { children, constraints ->
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            // Position 0 first: corner pictures are drawn over the full one.
            val placed = children.sortedBy { it.layoutId as Int }.map { child ->
                val position = child.layoutId as Int
                val at = motion.place(order[position], position, w, h)
                child.measure(Constraints.fixed(at.width, at.height)) to at
            }
            this.layout(w, h) { placed.forEach { (p, at) -> p.place(at.left, at.top) } }
        }
    }
    if (tiles.all { it == null } && !picking) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(t("OK: choose a channel for the selected tile"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
        }
    }
    if (sedate) Box(Modifier.fillMaxSize()) {
        MultiViewLayoutBar(bar, layout, Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp)) { chooseLayout(it) }
    }
    val tv = LocalFormFactor.current == FormFactor.TV
    if (picking && sedate && tv) {
        // Sedate TV: the channel list in a side panel, on the side away from the picture (MultiViewChannelPicker).
        val n = order[selected]
        val spot = layout.place(selected, 1000, 1000)
        fun close() { picking = false; root.requestFocusSafely() }
        MultiViewChannelPicker(
            number = selected + 1, current = tiles[n]?.picked, from = tiles[audioTile]?.picked,
            onRight = (spot.left + spot.right) / 2 < 500,
            inPictures = (0 until layout.count).filter { it != selected }.mapNotNull { pos -> tiles[order[pos]]?.picked?.id?.let { it to pos + 1 } }.toMap(),
            onMakeMain = if (layout.hasMain && selected != 0 && tiles[n] != null) { { makeMain(selected); close() } } else null,
            onEmpty = if (tiles[n] != null) { { picks[n]?.cancel(); if (n == mainTile) graph.player.stop(); tiles[n] = null; close() } } else null, // ui-fix: the main picture lets go of its stream
            onLayout = { close(); bar = bar.open(layout) },
            onPick = { c -> close(); pickOrAsk(n, c) },
            onDismiss = { close() },
        )
    }
    if (picking && !(sedate && tv)) {
        // Reddit (Tiareid1): thousands of channels in one list, from which playlist? The list opens on all channels of
        // the tile's playlist as before; Back goes up to that playlist's groups, then to the playlists.
        var at by remember(selected) { mutableStateOf<PickAt?>(null) }
        LaunchedEffect(selected) {
            val pid = tiles[order[selected]]?.picked?.playlistId ?: graph.settings.settings.first().activePlaylistId
            at = pid?.let { graph.playlists.get(it) }?.let { PickAt.Channels(it, null) }
        }
        val playlists by produceState(emptyList<PlaylistEntity>()) { value = graph.playlists.playlists.first().filter { it.enabled } }
        val list by produceState<List<Any>>(emptyList(), at) {
            value = when (val a = at) {
                null -> emptyList()
                PickAt.Playlists -> playlists
                is PickAt.Groups -> graph.channels.groups(a.playlist.id).first()
                is PickAt.Channels -> if (a.group == null) graph.db.channels().allInPlaylist(a.playlist.id).filter { !it.hidden }
                    else graph.channels.list(a.playlist.id, app.tiviate.data.Category.Group(a.group))
            }
        }
        val channels = list.filterIsInstance<ChannelEntity>()
        fun up() {
            at = when (val a = at) {
                is PickAt.Channels -> PickAt.Groups(a.playlist)
                is PickAt.Groups -> if (playlists.size > 1) PickAt.Playlists else null
                else -> null
            }
            if (at == null) { picking = false; root.requestFocusSafely() }
        }
        // Sedate TV (ui-fix): the actions (layout, main picture, empty) sit in a short fixed section above the playlists,
        // groups or channels, one Up from the tile's channel, so they never move the list (Streamer, 12/19).
        val actions = buildList {
            add(Choice(t("Layout"), false) { picking = false; if (sedate) { bar = bar.open(layout); root.requestFocusSafely() } else choosingLayout = true })
            if (layout.hasMain && selected != 0 && tiles[order[selected]] != null) add(Choice(t("Make main picture"), false) {
                makeMain(selected)
                picking = false
                root.requestFocusSafely()
            })
            if (tiles[order[selected]] != null) add(Choice(t("Empty this tile"), false) {
                picks[order[selected]]?.cancel()
                if (order[selected] == mainTile) graph.player.stop() // Sedate TV (ui-fix): the main picture lets go of its stream
                tiles[order[selected]] = null; picking = false; root.requestFocusSafely()
            })
        }
        ChoiceDialog(
            listOfNotNull(
                tf("Tile %d", selected + 1),
                (at as? PickAt.Groups)?.playlist?.name ?: (at as? PickAt.Channels)?.playlist?.name,
                (at as? PickAt.Channels)?.let { it.group ?: t("All channels") },
            ).joinToString(" · "),
            buildList {
                list.filterIsInstance<PlaylistEntity>().forEach { p -> add(Choice(p.name, p.id == tiles[order[selected]]?.picked?.playlistId) { at = PickAt.Groups(p) }) }
                (at as? PickAt.Groups)?.let { g ->
                    add(Choice(t("All channels"), false) { at = PickAt.Channels(g.playlist, null) })
                    list.filterIsInstance<app.tiviate.data.db.CategoryRow>().forEach { r ->
                        add(Choice("${r.shownName} (${r.count})", r.name == tiles[order[selected]]?.picked?.groupName) { at = PickAt.Channels(g.playlist, r.name) })
                    }
                }
                channels.forEach { c ->
                    add(
                        Choice(c.name, c.id == tiles[order[selected]]?.picked?.id) {
                            picking = false
                            root.requestFocusSafely()
                            pickOrAsk(order[selected], c)
                        },
                    )
                }
            },
            empty = t("Loading channels…"),
            tag = "multiview_picker",
            message = if (at is PickAt.Channels) t("Back: the groups, then your playlists") else null,
            onDismiss = { picking = false },
            pinned = actions,
        )
        BackHandler { up() }
    }
    if (choosingLayout) {
        MultiViewLayoutPicker(layout, onPick = { chooseLayout(it) }, onDismiss = { choosingLayout = false; root.requestFocusSafely() })
    }
}

/** Where a tile's channel list is: the playlists, a playlist's groups, or a group's channels (null: all of them). */
private sealed interface PickAt {
    data object Playlists : PickAt
    data class Groups(val playlist: PlaylistEntity) : PickAt
    data class Channels(val playlist: PlaylistEntity, val group: String?) : PickAt
}

/** A tile's channel, the row whose stream it plays (null: none, its account has no free connection) and a note. */
private data class TileChoice(val picked: ChannelEntity, val playing: PlaylistChannel?, val note: String? = null)

/** A tile's channel asks for the parental PIN first: it, or its group, is locked and the PIN wasn't entered yet. */
internal fun multiViewNeedsPin(settings: AppSettings, unlocked: Boolean, channel: ChannelEntity): Boolean =
    !unlocked && Parental.locked(settings, channel)

/**
 * Keeps the tiles within each provider account's connections (other tiles plus running recordings against
 * max_connections): the channel's own account when it has room, else the same channel from an account that
 * has (when "Play from another playlist" is on), else no stream. Unknown limits never block.
 */
private suspend fun withinLimit(graph: AppGraph, c: ChannelEntity, others: List<TileChoice>, limits: MutableMap<String, Int?>): TileChoice {
    val playlists = graph.db.playlists().all().associateBy { it.id }
    val now = System.currentTimeMillis()
    val recording = graph.db.recordings().observeActive().first().filter { it.status == RecordingStatus.RECORDING && it.stopMs > now }
    val open = others.mapNotNull { it.playing?.playlist?.accountKey } + recording.mapNotNull { playlists[it.playlistId]?.accountKey }
    suspend fun limit(p: PlaylistEntity): Int? =
        if (p.accountKey in limits) limits[p.accountKey]
        else graph.playlists.xtreamAccount(p.id)?.maxConnections?.takeIf { it > 0 }.also { limits[p.accountKey] = it }
    suspend fun free(p: PlaylistEntity) = limit(p)?.let { max -> open.count { it == p.accountKey } < max } ?: true
    val own = playlists[c.playlistId] ?: return TileChoice(c, null)
    if (free(own)) return TileChoice(c, PlaylistChannel(c, own))
    val s = graph.settings.settings.first()
    val copy = if (!s.failoverToOtherPlaylists) null else graph.channels.elsewhere(c)
        .firstOrNull { (graph.player.unlocked.value || !Parental.locked(s, it.channel)) && free(it.playlist) }
    return copy?.let { TileChoice(c, it, tf("Playing from %s", it.playlist.name)) }
        ?: TileChoice(c, null, tf("Connections: %d/%d", open.count { it == own.accountKey }, limit(own) ?: 0))
}

@OptIn(UnstableApi::class)
@Composable
private fun Tile(
    choice: TileChoice?, index: Int, selected: Boolean,
    /** This tile has the sound (Sedate TV: the picture listened to last, until another with a channel is chosen). */
    audible: Boolean, http: OkHttpClient, settings: AppSettings, locked: Boolean, lockedNow: () -> Boolean,
    /** Sedate TV: draw through a TextureView, for layouts where pictures sit on top of each other. */
    texture: Boolean = false,
    /** Sedate TV (#41): goes up by one each time OK asks this tile to try again. */
    retryAsk: Int = 0,
    /** Sedate TV (#41): the tile stopped trying (true) or plays or tries again (false). */
    onStopped: (Boolean) -> Unit = {},
    /** Sedate TV (ui-fix): this tile shows the main player (no player of its own), whose state is [mainState]. */
    main: Boolean = false,
    mainState: app.tiviate.player.PlaybackState? = null,
    /** Sedate TV (ui-fix): where the main player's picture goes (in root coordinates), or null. */
    onHole: (androidx.compose.ui.geometry.Rect?) -> Unit = {},
    /** Sedate TV (ui-fix): the tile's own player, or null when it has none. */
    onPlayer: (ExoPlayer?) -> Unit = {},
    modifier: Modifier,
) {
    val context = LocalContext.current
    val stream = choice?.playing
    var playing by remember { mutableStateOf(false) }
    val position by rememberUpdatedState(index) // the tile keeps its player when it moves
    // Keyed by row: the same stable key from another account is another stream.
    var failed by remember(stream?.channel?.id) { mutableStateOf(false) }
    // The device ran out of video decoders (a TV box often has one or two): no use blaming the provider (Reddit, JoaoMelo71).
    var noDecoder by remember(stream?.channel?.id) { mutableStateOf(false) }
    // Sedate TV (#41): three tries by itself (after 4, 8 and 16 s), then a refresh icon; OK tries again (TileRetry).
    val retry = remember(stream?.channel?.id) { TileRetry() }
    var gaveUp by remember(stream?.channel?.id) { mutableStateOf(false) }
    var nextTry by remember(stream?.channel?.id) { mutableStateOf<Long?>(null) }
    var tries by remember(stream?.channel?.id) { mutableIntStateOf(0) }
    val player = remember(stream?.channel?.id, main) {
        if (main) null else stream?.let { tilePlayer(context, http, TileSource.userAgent(it.channel, it.playlist, settings), it.channel, settings.udpProxy) }
    }
    DisposableEffect(player) { onPlayer(player); onDispose { onPlayer(null) } }
    // Sedate TV (ui-fix): the main picture's state is the main player's.
    val pictureOn = if (main) mainState?.isPlaying == true else playing
    // False while Tiviate is off screen (Home, the TV's sleep, another app): then nothing may open the tile's stream again.
    var shown by remember { mutableStateOf(true) }
    val isLocked by rememberUpdatedState(lockedNow)
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (isPlaying) { failed = false; noDecoder = false; gaveUp = false; retry.playing(android.os.SystemClock.elapsedRealtime()) }
            }
            override fun onPlayerError(error: PlaybackException) {
                failed = true
                noDecoder = error.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                val wait = retry.failed(error.errorCode, android.os.SystemClock.elapsedRealtime())
                gaveUp = wait == null
                nextTry = wait
                tries++
                app.tiviate.data.EventLog.note("Multi-view", "tile ${position + 1} (${choice?.picked?.name}): ${error.errorCodeName}")
            }
            // Live TV never "ends": the provider closed the connection, so open it again.
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && shown && !isLocked()) player?.let { it.seekToDefaultPosition(); it.prepare(); it.play() }
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener); player?.release(); playing = false }
    }
    // Off screen the tile lets go of its stream, its decoder and its sound, as the main player does (many provider
    // accounts allow only one connection); on screen it plays, after a return at the live edge. A channel picked
    // just before Home waits here too.
    LifecycleStartEffect(player) {
        shown = true
        // Back on screen: a fresh start, also for a tile that had stopped trying.
        retry.reset(); gaveUp = false
        if (!isLocked()) player?.let { if (it.playbackState == Player.STATE_IDLE) { it.seekToDefaultPosition(); it.prepare() }; it.play() }
        onStopOrDispose { shown = false; player?.stop() }
    }
    // Locked again while hidden: the tile waits; once the PIN is given it opens its stream, at the live edge.
    // Only on the change from locked to unlocked: a tile made while hidden still waits for the return (above).
    var wasLocked by remember(player) { mutableStateOf(locked) }
    LaunchedEffect(player, locked) {
        if (wasLocked && !locked && player != null && shown && player.playbackState == Player.STATE_IDLE) { player.seekToDefaultPosition(); player.prepare(); player.play() }
        wasLocked = locked
    }
    // A tile that failed tries again a little later (providers drop extra connections now and then), three times; not
    // while Tiviate is hidden, nor while the tile waits for the PIN.
    LaunchedEffect(player, tries, shown, locked) {
        val wait = nextTry
        if (player != null && failed && !gaveUp && wait != null && shown && !locked) {
            delay(wait)
            if (shown && !isLocked() && player.playbackState == Player.STATE_IDLE) { player.prepare(); player.play() }
        }
    }
    // Sedate TV (ui-fix): a stream that opens but never gives a picture raises no error (Media3 quietly tries again, every
    // 20 s on the Streamer, where tile 2 stayed black for good). With no picture for [TILE_NO_PICTURE_MS] the tile counts
    // a failure: it says so, tries again a little later, then stops and waits for OK, as for any other error.
    LaunchedEffect(player, playing, tries, shown, locked) {
        if (player == null || playing || !shown || locked || gaveUp) return@LaunchedEffect
        delay(TILE_NO_PICTURE_MS)
        if (playing || failed || gaveUp || player.playbackState == Player.STATE_IDLE) return@LaunchedEffect
        player.stop()
        failed = true
        noDecoder = false
        val wait = retry.failed(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, android.os.SystemClock.elapsedRealtime())
        gaveUp = wait == null
        nextTry = wait
        tries++
        app.tiviate.data.EventLog.note("Multi-view", "tile ${position + 1} (${choice?.picked?.name}): no picture in ${TILE_NO_PICTURE_MS / 1000} s")
    }
    // OK on a tile that stopped: one try now, two more after it if that fails.
    LaunchedEffect(retryAsk) {
        if (player != null && retry.retryNow()) {
            gaveUp = false
            nextTry = null
            if (shown && !isLocked()) { player.seekToDefaultPosition(); player.prepare(); player.play() }
        }
    }
    TileStallWatch(player, shown && !locked && !gaveUp, settings.stallReconnect, index, choice?.picked?.name) { failed = true; gaveUp = true } // Sedate reddit-fixes
    val showRetry = gaveUp && choice != null && player != null
    LaunchedEffect(showRetry) { onStopped(showRetry) }
    LaunchedEffect(player, audible) { player?.volume = if (audible) 1f else 0f }
    Box(
        modifier.padding(2.dp)
            .then(if (selected) Modifier.border(if (Tokens.minimal) Tokens.FocusBorder else 3.dp, Tokens.Selector) else Modifier)
            // Minimalist: an empty tile shows its edges.
            .then(if (Tokens.minimal && !selected && choice == null) Modifier.border(1.dp, Tokens.Outline) else Modifier)
            .testTag("multiview_tile_$index")
            .semantics { stateDescription = if (pictureOn) "playing" else "" },
    ) {
        // Sedate TV (ui-fix): the main player's picture shows through a hole in multi-view's black, here.
        if (main && choice != null) VideoSlot(app.tiviate.data.DisplayMode.FIT, 100, Modifier.fillMaxSize().testTag("multiview_main_picture"), onBounds = { onHole(it) })
        if (main) DisposableEffect(Unit) { onDispose { onHole(null) } }
        if (player != null) {
            // Pictures on top of each other (corner layouts) need a TextureView: SurfaceViews ignore the drawing order.
            // Switching it rebuilds only the view; the player and its stream stay.
            key(texture) {
                AndroidView(
                    factory = {
                        (if (texture) android.view.LayoutInflater.from(it).inflate(app.tiviate.R.layout.player_view_texture, null) as PlayerView else PlayerView(it))
                            .apply { useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; setShutterBackgroundColor(android.graphics.Color.BLACK) }
                    },
                    update = { it.player = player },
                    onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (showRetry) TileStopped(Modifier)
        // Sedate TV (ui-fix): starting, or waiting for the stream: a spinner, not a black tile.
        else if (choice != null && !pictureOn && !failed && (player != null || main && mainState?.error == null)) app.tiviate.ui.components.Spinner(if (Tokens.minimal) 28.dp else 36.dp, Modifier.align(Alignment.Center))
        Text(
            when {
                choice == null -> t("Empty · OK to choose a channel")
                showRetry -> choice.picked.name
                failed && noDecoder -> tf("%s · this device can't play another picture at once", choice.picked.name)
                failed || main && mainState?.error != null -> tf("%s · can't play (connection limit?)", choice.picked.name)
                else -> listOfNotNull(choice.picked.name, choice.note).joinToString(" · ")
            },
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(if (choice == null) Alignment.Center else Alignment.TopStart).padding(if (Tokens.minimal) 6.dp else 8.dp)
                .background(Tokens.Scrim, Tokens.SmallShape).padding(horizontal = if (Tokens.minimal) 6.dp else 8.dp, vertical = if (Tokens.minimal) 3.dp else 4.dp),
            style = TextStyle(color = if (selected) Tokens.Selector else Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium),
        )
        // The picture with the sound says so. Sedate box-fixes (P4): also while it is the selected one (the sound
        // follows the selection, so with "not the selected one" the mark almost never showed).
        if (audible && choice != null) {
            val sound = t("Sound")
            androidx.tv.material3.Icon(
                androidx.compose.material.icons.Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = sound, tint = Tokens.Text,
                modifier = Modifier.align(Alignment.TopEnd).padding(if (Tokens.minimal) 6.dp else 8.dp).background(Tokens.Scrim, Tokens.SmallShape).padding(4.dp).size(16.dp).testTag("multiview_sound_$index"),
            )
        }
    }
}

/**
 * Sedate TV (#41): a tile that stopped trying: a refresh icon and how to try again. Sedate TV (ui-fix): as much of it as
 * the picture has room for ([stoppedHint]), so it reads in the small corner pictures too, at 720p and 1080p alike.
 */
@Composable
private fun TileStopped(modifier: Modifier) {
    val phone = LocalFormFactor.current == FormFactor.PHONE
    val first = if (phone) t("Not playing. Tap to try again.") else t("Not playing. Press OK to try again.")
    val hold = t("Hold OK for the channel list.")
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val style = TextStyle(fontSize = Tokens.CaptionSize, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        val textWidth = StoppedHintSize.textWidth(maxWidth.value).coerceAtLeast(40f)
        val kind = remember(maxWidth, maxHeight, first, hold, phone, density.fontScale) {
            val px = with(density) { textWidth.dp.roundToPx() }
            val a = measurer.measure(first, style, constraints = Constraints(maxWidth = px))
            val b = measurer.measure(hold, style, maxLines = 1)
            with(density) {
                stoppedHint(StoppedHintSize.room(maxHeight.value), a.size.height.toDp().value, a.lineCount, b.size.height.toDp().value, !phone && b.size.width <= px)
            }
        }
        val tight = kind == StoppedHint.TEXT_ONLY
        Column(
            modifier.align(Alignment.Center)
                .padding((if (tight) StoppedHintSize.TIGHT_OUTER_DP else StoppedHintSize.OUTER_DP).dp)
                .background(Tokens.Scrim, Tokens.SmallShape)
                .padding(horizontal = (if (tight) StoppedHintSize.TIGHT_PAD_DP else StoppedHintSize.PAD_H_DP).dp, vertical = (if (tight) StoppedHintSize.TIGHT_PAD_DP else StoppedHintSize.PAD_V_DP).dp)
                .testTag("multiview_tile_stopped"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(StoppedHintSize.GAP_DP.dp),
        ) {
            if (!tight) androidx.tv.material3.Icon(
                androidx.compose.material.icons.Icons.Rounded.Refresh, contentDescription = null, tint = Tokens.Text,
                modifier = Modifier.padding(top = 2.dp).size(24.dp),
            )
            Text(
                first,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = style.copy(color = Tokens.Text),
            )
            // Robert, 12/19: say how to change the channel too, since OK no longer opens the list on a stopped tile.
            if (kind == StoppedHint.FULL) Text(
                hold,
                modifier = Modifier.testTag("multiview_tile_stopped_hold"),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = style.copy(color = Tokens.TextSecondary),
            )
        }
    }
}

/** A light player for one tile: at most 720p, FFmpeg sound for AC3/DTS, starts at once. */
@OptIn(UnstableApi::class)
private fun tilePlayer(context: Context, http: OkHttpClient, userAgent: String, channel: ChannelEntity, udpProxy: String?): ExoPlayer {
    val selector = DefaultTrackSelector(context).apply { setParameters(buildUponParameters().setMaxVideoSize(1280, 720)) }
    val gate = app.tiviate.player.CallGate() // Sedate box-fixes (P2): see TileCalls
    val sources = TileSource.mediaSources(context, http, userAgent, channel, udpProxy, gate)
    return ExoPlayer.Builder(context, DefaultRenderersFactory(context).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true))
        .setMediaSourceFactory(sources)
        .setTrackSelector(selector)
        // Sedate live-speed: each tile starts on less media too, backing off per line like the main player (FastStart.kt).
        .setLoadControl(app.tiviate.player.ProfileLoadControl(androidx.media3.exoplayer.DefaultLoadControl(), TILE_CAP_BYTES).also { it.fastStart.begin(app.tiviate.player.FastStartPolicy.lineOf(channel.streamUrl)) })
        .build()
        .apply {
            val mime = app.tiviate.player.DrmSupport.mime(channel.manifestType) ?: StreamType.mimeFromUrl(channel.streamUrl)
            setMediaItem(MediaItem.Builder().setUri(channel.streamUrl).setMimeType(mime).build())
            volume = 0f
            playWhenReady = true // prepared by its Tile once Tiviate is on screen
            app.tiviate.diag.PlaybackDiag.tile(this, channel) // Sedate playback-diag: a record for the tile
            TileCalls.register(this, gate)
        }
}

/** Sedate live-speed: unused by a live tile's load control (it only bounds a film's buffer), given for completeness. */
private const val TILE_CAP_BYTES = 32 * 1024 * 1024

private fun FocusRequester.requestFocusSafely() { runCatching { requestFocus() } }

/** Sedate TV (ui-fix): how long a tile may go without a picture before it counts as failed (the main player's stall limit). */
private const val TILE_NO_PICTURE_MS = 20_000L
