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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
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

private const val TILES = 4

enum class TileMove { LEFT, RIGHT, UP, DOWN }

/** 2 × 2, one big and three small, or two side by side (Reddit, dberthia: more layouts). */
internal enum class MultiLayout { GRID, BIG, TWO }

internal fun multiLayout(big: Boolean, two: Boolean): MultiLayout = when {
    two -> MultiLayout.TWO
    big -> MultiLayout.BIG
    else -> MultiLayout.GRID
}

internal fun multiViewMove(selected: Int, move: TileMove, big: Boolean): Int = multiViewMove(selected, move, if (big) MultiLayout.BIG else MultiLayout.GRID)

/** The tile the D-pad moves to: in 2 × 2, with one big tile (0) left and three small (1-3) down the right, or two side by side. */
internal fun multiViewMove(selected: Int, move: TileMove, layout: MultiLayout): Int = when (layout) {
    MultiLayout.BIG -> when (move) {
        TileMove.LEFT -> 0
        TileMove.RIGHT -> if (selected == 0) 1 else selected
        TileMove.UP -> if (selected >= 2) selected - 1 else selected
        TileMove.DOWN -> if (selected in 1..2) selected + 1 else selected
    }
    MultiLayout.TWO -> when (move) {
        TileMove.LEFT -> 0
        TileMove.RIGHT -> 1
        TileMove.UP, TileMove.DOWN -> selected
    }
    MultiLayout.GRID -> when (move) {
        TileMove.LEFT -> if (selected % 2 == 1) selected - 1 else selected
        TileMove.RIGHT -> if (selected % 2 == 0) selected + 1 else selected
        TileMove.UP -> if (selected >= 2) selected - 2 else selected
        TileMove.DOWN -> if (selected < 2) selected + 2 else selected
    }
}

/** How many pictures a layout shows: two side by side leaves the last two positions closed. */
internal fun multiViewShown(layout: MultiLayout): Int = if (layout == MultiLayout.TWO) 2 else TILES

/** Make main picture: the tile at [position] and the big one (position 0) change places. [order] holds a tile per position. */
internal fun multiViewSwap(order: List<Int>, position: Int): List<Int> =
    order.toMutableList().also { it[0] = order[position]; it[position] = order[0] }

/** Where the picture at [position] goes on a [width] × [height] screen: 2 × 2, one big (3/4 wide) and three small, or two halves. */
internal fun multiViewPlace(layout: MultiLayout, position: Int, width: Int, height: Int): IntRect = when (layout) {
    MultiLayout.GRID -> IntRect(width * (position % 2) / 2, height * (position / 2) / 2, width * (position % 2 + 1) / 2, height * (position / 2 + 1) / 2)
    MultiLayout.BIG -> if (position == 0) IntRect(0, 0, width * 3 / 4, height)
        else IntRect(width * 3 / 4, height * (position - 1) / 3, width, height * position / 3)
    MultiLayout.TWO -> IntRect(width * position / 2, 0, width * (position + 1) / 2, height)
}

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
    val layout by produceState(MultiLayout.GRID) { graph.settings.screenSettings.collect { value = multiLayout(it.multiViewBig, it.multiViewTwo) } }
    val big = layout == MultiLayout.BIG
    val playlistUa by produceState<String?>(null) {
        value = graph.settings.settings.first().activePlaylistId?.let { graph.playlists.get(it)?.userAgent }
    }
    // A channel for a tile, within the connections; a newer pick for the same tile replaces one still waiting.
    fun pick(slot: Int, c: ChannelEntity) {
        picks[slot]?.cancel()
        picks[slot] = scope.launch {
            pickLock.withLock {
                val choice = withinLimit(graph, c, tiles.filterIndexed { i, _ -> i != slot }.filterNotNull(), limits)
                ensureActive() // replaced meanwhile
                tiles[slot] = choice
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

    // The channel on screen starts in the first tile (from the playlist it was playing from); the main player rests meanwhile.
    LaunchedEffect(Unit) {
        val current = graph.player.current.value
        val from = graph.player.playingFrom.value
        graph.player.stop()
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
    // Back: the selected channel fullscreen (the main player takes over).
    fun leave() {
        val channel = (tiles[order[selected]] ?: tiles.firstOrNull { it != null })?.picked
        nav.back()
        channel?.let { graph.player.tune(it, playlistUa) }
    }
    BackHandler(enabled = !picking) { leave() }
    // One big and three small: a small tile's channel swaps into the big one (an imd-tv idea). Also straight from the
    // tile: hold OK, or on a touch screen a double tap or a long press (discussion #122, AlexYangYH).
    fun makeMain(i: Int): Boolean {
        if (!big || i == 0 || tiles[order[i]] == null) return false
        multiViewSwap(order, i).forEachIndexed { position, tile -> order[position] = tile }
        selected = 0
        return true
    }
    val okPress = remember { app.tiviate.ui.components.LongPressDetector() }

    Column(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).testTag("multiview_screen")
            .focusRequester(root)
            .onKeyEvent { e ->
                if (picking) return@onKeyEvent false
                val code = e.nativeKeyEvent.keyCode
                if (code == AndroidKeyEvent.KEYCODE_DPAD_CENTER || code == AndroidKeyEvent.KEYCODE_ENTER) {
                    when (okPress.onKey(e.nativeKeyEvent)) {
                        app.tiviate.ui.components.KeyAction.Short -> picking = true
                        app.tiviate.ui.components.KeyAction.Long -> if (!makeMain(selected)) picking = true
                        app.tiviate.ui.components.KeyAction.None -> Unit
                    }
                    return@onKeyEvent true
                }
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (code) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> { selected = multiViewMove(selected, TileMove.LEFT, layout); true }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> { selected = multiViewMove(selected, TileMove.RIGHT, layout); true }
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> { selected = multiViewMove(selected, TileMove.UP, layout); true }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> { selected = multiViewMove(selected, TileMove.DOWN, layout); true }
                    else -> false
                }
            }
            .focusable(),
    ) {
        // Every tile is a child of this one layout, in tile order whatever its position, so a swap or another layout
        // only moves and resizes its picture. Two side by side: positions 2 and 3 stay closed (no players, no connections).
        val shown = multiViewShown(layout)
        Layout(
            content = {
                for (n in 0 until TILES) {
                    val i = order.indexOf(n)
                    if (i < shown) key(n) {
                        Tile(
                            choice = tiles[n], index = i, selected = i == selected, http = graph.http, settings = prefs, locked = tileLocked(n), lockedNow = { tileLockedNow(n) },
                            modifier = Modifier.layoutId(i).pointerInput(i) {
                                detectTapGestures(onDoubleTap = { makeMain(i) }, onLongPress = { makeMain(i) }) { if (selected == i) picking = true else selected = i }
                            },
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxSize().then(
                when (layout) {
                    MultiLayout.TWO -> Modifier.testTag("multiview_two")
                    MultiLayout.BIG -> Modifier.testTag("multiview_big")
                    MultiLayout.GRID -> Modifier
                },
            ),
        ) { children, constraints ->
            val placed = children.map { child ->
                val at = multiViewPlace(layout, child.layoutId as Int, constraints.maxWidth, constraints.maxHeight)
                child.measure(Constraints.fixed(at.width, at.height)) to at
            }
            this.layout(constraints.maxWidth, constraints.maxHeight) { placed.forEach { (p, at) -> p.place(at.left, at.top) } }
        }
    }
    if (tiles.all { it == null } && !picking) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(t("OK: choose a channel for the selected tile"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
        }
    }
    if (picking) {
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
        // Minimalist: a line between the actions (layout, main picture, empty) and the playlists, groups or channels.
        var actionCount = 0
        ChoiceDialog(
            listOfNotNull(
                tf("Tile %d", selected + 1),
                (at as? PickAt.Groups)?.playlist?.name ?: (at as? PickAt.Channels)?.playlist?.name,
                (at as? PickAt.Channels)?.let { it.group ?: t("All channels") },
            ).joinToString(" · "),
            buildList {
                // The layout from here too, not only in Settings: on the list the picker opens with.
                val opening = at.let { it == null || it is PickAt.Channels && it.group == null }
                fun layoutChoice(to: MultiLayout, label: String) = add(Choice(label, false) {
                    graph.appScope.launch { graph.settings.update { it.copy(multiViewBig = to == MultiLayout.BIG, multiViewTwo = to == MultiLayout.TWO) } }
                    if (to == MultiLayout.TWO && selected > 1) selected = 0
                    picking = false
                    root.requestFocusSafely()
                })
                if (opening && layout != MultiLayout.GRID) layoutChoice(MultiLayout.GRID, t("Four equal pictures"))
                if (opening && layout != MultiLayout.BIG) layoutChoice(MultiLayout.BIG, t("One big picture and three small"))
                if (opening && layout != MultiLayout.TWO) layoutChoice(MultiLayout.TWO, t("Two pictures side by side"))
                if (big && selected != 0 && tiles[order[selected]] != null) add(Choice(t("Make main picture"), false) {
                    makeMain(selected)
                    picking = false
                    root.requestFocusSafely()
                })
                if (tiles[order[selected]] != null) add(Choice(t("Empty"), false) {
                    picks[order[selected]]?.cancel()
                    tiles[order[selected]] = null; picking = false; root.requestFocusSafely()
                })
                actionCount = size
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
            dividerBefore = actionCount,
        )
        BackHandler { up() }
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
private fun Tile(choice: TileChoice?, index: Int, selected: Boolean, http: OkHttpClient, settings: AppSettings, locked: Boolean, lockedNow: () -> Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val stream = choice?.playing
    var playing by remember { mutableStateOf(false) }
    val position by rememberUpdatedState(index) // the tile keeps its player when it moves
    // Keyed by row: the same stable key from another account is another stream.
    var failed by remember(stream?.channel?.id) { mutableStateOf(false) }
    // The device ran out of video decoders (a TV box often has one or two): no use blaming the provider (Reddit, JoaoMelo71).
    var noDecoder by remember(stream?.channel?.id) { mutableStateOf(false) }
    val player = remember(stream?.channel?.id) {
        stream?.let { tilePlayer(context, http, TileSource.userAgent(it.channel, it.playlist, settings), it.channel, settings.udpProxy) }
    }
    // False while Tiviate is off screen (Home, the TV's sleep, another app): then nothing may open the tile's stream again.
    var shown by remember { mutableStateOf(true) }
    val isLocked by rememberUpdatedState(lockedNow)
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying; if (isPlaying) failed = false }
            override fun onPlayerError(error: PlaybackException) {
                failed = true
                noDecoder = error.errorCode in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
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
    // A tile that failed tries again every few seconds (providers drop extra connections now and then).
    LaunchedEffect(player, failed, shown, locked) {
        if (player != null && failed && shown && !locked) { delay(4_000); if (shown && !isLocked()) { player.prepare(); player.play() } }
    }
    LaunchedEffect(player, selected) { player?.volume = if (selected) 1f else 0f }
    Box(
        modifier.padding(2.dp)
            .then(if (selected) Modifier.border(if (Tokens.minimal) Tokens.FocusBorder else 3.dp, Tokens.Selector) else Modifier)
            // Minimalist: an empty tile shows its edges.
            .then(if (Tokens.minimal && !selected && choice == null) Modifier.border(1.dp, Tokens.Outline) else Modifier)
            .testTag("multiview_tile_$index")
            .semantics { stateDescription = if (playing) "playing" else "" },
    ) {
        if (player != null) {
            AndroidView(
                factory = { PlayerView(it).apply { useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; setShutterBackgroundColor(android.graphics.Color.BLACK) } },
                update = { it.player = player },
                modifier = Modifier.fillMaxSize(),
            )
        }
        Text(
            when {
                choice == null -> t("Empty · OK to choose a channel")
                failed && noDecoder -> tf("%s · this device can't play another picture at once", choice.picked.name)
                failed -> tf("%s · can't play (connection limit?)", choice.picked.name)
                else -> listOfNotNull(choice.picked.name, choice.note).joinToString(" · ")
            },
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(if (choice == null) Alignment.Center else Alignment.TopStart).padding(if (Tokens.minimal) 6.dp else 8.dp)
                .background(Tokens.Scrim, Tokens.SmallShape).padding(horizontal = if (Tokens.minimal) 6.dp else 8.dp, vertical = if (Tokens.minimal) 3.dp else 4.dp),
            style = TextStyle(color = if (selected) Tokens.Selector else Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium),
        )
    }
}

/** A light player for one tile: at most 720p, FFmpeg sound for AC3/DTS, starts at once. */
@OptIn(UnstableApi::class)
private fun tilePlayer(context: Context, http: OkHttpClient, userAgent: String, channel: ChannelEntity, udpProxy: String?): ExoPlayer {
    val selector = DefaultTrackSelector(context).apply { setParameters(buildUponParameters().setMaxVideoSize(1280, 720)) }
    val sources = TileSource.mediaSources(context, http, userAgent, channel, udpProxy)
    return ExoPlayer.Builder(context, DefaultRenderersFactory(context).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true))
        .setMediaSourceFactory(sources)
        .setTrackSelector(selector)
        .build()
        .apply {
            val mime = app.tiviate.player.DrmSupport.mime(channel.manifestType) ?: StreamType.mimeFromUrl(channel.streamUrl)
            setMediaItem(MediaItem.Builder().setUri(channel.streamUrl).setMimeType(mime).build())
            volume = 0f
            playWhenReady = true // prepared by its Tile once Tiviate is on screen
        }
}

private fun FocusRequester.requestFocusSafely() { runCatching { requestFocus() } }
