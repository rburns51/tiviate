package app.tiviate.ui.player

import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.data.Category
import app.tiviate.data.NowNext
import app.tiviate.data.db.CategoryRow
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ProgressLine
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.components.progressOf
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Where the picker is: the playlists, a playlist's groups, or the channels of one group (or of all, or the favourites). */
internal sealed interface PickerAt {
    data object Playlists : PickerAt
    data class Groups(val playlist: PlaylistEntity) : PickerAt
    data class Channels(val playlist: PlaylistEntity, val category: Category, val label: String) : PickerAt
}

/** Back, or Left from a list: one step up, null when the picker closes. A single playlist has no playlists step. */
internal fun pickerUp(at: PickerAt?, playlists: Int): PickerAt? = when (at) {
    is PickerAt.Channels -> PickerAt.Groups(at.playlist)
    is PickerAt.Groups -> if (playlists > 1) PickerAt.Playlists else null
    else -> null
}

/** The picker opens on the group of the picture's channel ([from]); with none, on the playlist's groups. */
internal fun pickerStart(playlist: PlaylistEntity, from: ChannelEntity?): PickerAt =
    from?.groupName?.takeIf { from.playlistId == playlist.id }?.let { PickerAt.Channels(playlist, Category.Group(it), it) } ?: PickerAt.Groups(playlist)

/** Lists longer than this show no "on now" lines: asking the guide for thousands of channels at once held the list up. */
private const val NOW_LINES = 400

/**
 * Sedate TV: the channel for a multi-view picture, in a panel on the side away from that picture, so it stays in
 * view. It opens on the group of the picture's channel with that channel under the focus. On top: a search box with
 * the microphone, as in Search. "Groups" heads every channel list, and Left or Back goes there too; Back from the
 * groups closes the panel (or goes to the playlists when there are several).
 */
@Composable
internal fun MultiViewChannelPicker(
    /** The picture's number, from 1. */
    number: Int,
    /** The picture's channel, if it has one. */
    current: ChannelEntity?,
    /** With an empty picture: a channel whose group the picker opens on (the one with the sound). */
    from: ChannelEntity?,
    /** The panel's side: the right when the picture is on the left half. */
    onRight: Boolean,
    /** The channels in the other pictures, by row id, with their picture's number. */
    inPictures: Map<Long, Int>,
    onMakeMain: (() -> Unit)?,
    onEmpty: (() -> Unit)?,
    onLayout: () -> Unit,
    onPick: (ChannelEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    var at by remember { mutableStateOf<PickerAt?>(null) }
    var query by remember { mutableStateOf("") }
    val playlists by produceState(emptyList<PlaylistEntity>()) { value = graph.playlists.playlists.first().filter { it.enabled } }
    LaunchedEffect(Unit) {
        val start = current ?: from
        val pid = start?.playlistId ?: graph.settings.settings.first().activePlaylistId
        at = pid?.let { graph.playlists.get(it) }?.let { pickerStart(it, start) }
    }
    // What the list shows: the search's channels while words are typed, else where the picker is.
    val rows by produceState<List<Any>?>(null, at, query) {
        val q = query.trim()
        value = if (q.isNotEmpty()) {
            delay(300) // typing
            val first = (at as? PickerAt.Channels)?.playlist?.id ?: (at as? PickerAt.Groups)?.playlist?.id
            playlists.sortedByDescending { it.id == first }.flatMap { graph.channels.searchChannels(it.id, q) }
        } else when (val a = at) {
            null -> null
            PickerAt.Playlists -> playlists
            is PickerAt.Groups -> graph.channels.groups(a.playlist.id).first()
            is PickerAt.Channels -> graph.channels.list(a.playlist.id, a.category)
        }
    }
    val searching = query.isNotBlank()
    val channels = rows.orEmpty().filterIsInstance<ChannelEntity>()
    val nowOn by produceState(emptyMap<String, NowNext>(), channels) {
        value = if (channels.size > NOW_LINES) emptyMap() else graph.channels.nowNext(channels.mapNotNull { it.epgRef })
    }
    fun up() {
        if (searching) { query = ""; return }
        at = pickerUp(at, playlists.size) ?: return onDismiss()
    }
    BackHandler { up() }

    // The same speech recognizer as Search, where the device has one.
    val speech = remember {
        android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    }
    val canSpeak = remember { context.packageManager.resolveActivity(speech, 0) != null }
    val listen = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { query = it }
    }

    // The row the focus opens on: the picture's channel, its group, its playlist; else the first.
    val start = current ?: from
    val target = rows.orEmpty().indexOfFirst { r ->
        when (r) {
            is ChannelEntity -> r.id == start?.id
            is CategoryRow -> r.name != null && r.name == start?.groupName
            is PlaylistEntity -> r.id == start?.playlistId
            else -> false
        }
    }.coerceAtLeast(0)
    val listState = rememberLazyListState()
    val first = remember { FocusRequester() }
    // Sedate TV (ui-fix): one Up from the picture's channel reaches the actions, and Down from them comes back, with the
    // list where it was, until the viewer moves in the list.
    val actions = remember { FocusRequester() }
    var upToActions by remember(at) { mutableStateOf(true) }
    fun Modifier.upDown(onChannel: Boolean): Modifier = onPreviewKeyEvent { e ->
        val code = e.nativeKeyEvent.keyCode
        if (!upToActions || e.type != KeyEventType.KeyDown) false
        else if (onChannel && code == AndroidKeyEvent.KEYCODE_DPAD_UP) runCatching { actions.requestFocus() }.isSuccess
        else if (!onChannel && code == AndroidKeyEvent.KEYCODE_DPAD_DOWN && current != null && target >= 0) runCatching { first.requestFocus() }.isSuccess
        else false
    }
    // The list's own head rows come before the data rows (see the LazyColumn below).
    val head = if (searching) 0 else when (at) { is PickerAt.Channels -> 1; is PickerAt.Groups -> 2; else -> 0 }
    LaunchedEffect(at, rows != null, searching) {
        if (rows == null || searching) return@LaunchedEffect
        runCatching { listState.scrollToItem((head + target - 2).coerceAtLeast(0)) }
        focusSoon(first)
    }

    val entering = remember { MutableTransitionState(false).apply { targetState = true } }
    Box(Modifier.fillMaxSize()) {
        // The pictures stay in view, dimmed a little; a tap outside the panel closes it.
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss))
        AnimatedVisibility(
            entering,
            modifier = Modifier.align(if (onRight) Alignment.CenterEnd else Alignment.CenterStart),
            enter = if (ThemeState.animations) slideInHorizontally(tween(240)) { if (onRight) it / 3 else -it / 3 } + fadeIn(tween(240)) else fadeIn(tween(0)),
            exit = fadeOut(tween(0)),
        ) {
            Column(
                Modifier.width(520.dp).fillMaxHeight().background(Tokens.Background.copy(alpha = 0.96f)).testTag("multiview_picker")
                    .clickable(remember { MutableInteractionSource() }, indication = null) { }
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(tf("Tile %d", number), style = TextStyle(color = Tokens.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold))
                    current?.let { Text(it.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize)) }
                }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    TvTextField(
                        "", query, { query = it }, Modifier.fillMaxWidth(), tag = "multiview_search", hint = t("Channel name"), keyboardType = KeyboardType.Text,
                        onSearch = { }, clearable = true, pill = true, leadingIcon = Icons.Rounded.Search, endRoom = if (canSpeak) 56.dp else 0.dp,
                    )
                    if (canSpeak) {
                        val voice = t("Voice search")
                        FocusSurface(
                            onClick = { runCatching { listen.launch(speech) } },
                            modifier = Modifier.padding(end = 7.dp).size(44.dp).testTag("multiview_voice").semantics { contentDescription = voice },
                            shape = CircleShape, container = Tokens.Raised, scale = 1.08f,
                        ) { Icon(Icons.Rounded.Mic, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.align(Alignment.Center).size(22.dp)) }
                    }
                }
                Row(Modifier.upDown(onChannel = false), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton(t("Layout"), onLayout, Modifier.focusRequester(actions), tag = "choice_Layout")
                    onMakeMain?.let { ActionButton(t("Make main picture"), it, tag = "choice_Make main picture") }
                    onEmpty?.let { ActionButton(t("Empty this tile"), it, tag = "choice_Empty") }
                }
                val a = at
                LazyColumn(
                    // Left from the list goes up, as Back does: to the groups, then the playlists.
                    Modifier.weight(1f).fillMaxWidth().onPreviewKeyEvent { e ->
                        val left = e.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_LEFT
                        if (left && e.type == KeyEventType.KeyDown && !searching && pickerUp(at, playlists.size) != null) { up(); true } else false
                    },
                    state = listState, verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 6.dp)) {
                    if (searching) {
                        if (rows != null && channels.isEmpty()) item { Note(tf("Nothing found for “%s”", query.trim())) }
                    } else if (a is PickerAt.Channels) {
                        // Where this list is, and the way back to the groups, as the list's first row.
                        item(key = "up") {
                            PickerRow(onClick = { up() }, tag = "multiview_groups") {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(20.dp))
                                Text(t("Groups"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                                Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                                Text("${channels.size}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                            }
                        }
                    } else if (a is PickerAt.Groups) {
                        item(key = "favorites") { PickerRow(onClick = { at = PickerAt.Channels(a.playlist, Category.Favorites, t("Favorites")) }, tag = "choice_Favorites") { RowName(t("Favorites"), false) } }
                        item(key = "all") { PickerRow(onClick = { at = PickerAt.Channels(a.playlist, Category.All, t("All channels")) }, tag = "choice_All channels") { RowName(t("All channels"), false) } }
                    }
                    if (rows == null) item { Note(t("Loading channels…")) }
                    itemsIndexed(rows.orEmpty()) { i, row ->
                        val onChannel = !searching && i == target && row is ChannelEntity && row.id == current?.id
                        val focus = (if (!searching && i == target) Modifier.focusRequester(first) else Modifier)
                            .then(if (onChannel) Modifier.upDown(onChannel = true) else Modifier.onFocusChanged { if (it.isFocused) upToActions = false })
                        when (row) {
                            is PlaylistEntity -> PickerRow(onClick = { at = PickerAt.Groups(row) }, tag = "choice_${row.name}", modifier = focus) { RowName(row.name, row.id == start?.playlistId) }
                            is CategoryRow -> PickerRow(
                                onClick = { (at as? PickerAt.Groups)?.let { g -> row.name?.let { at = PickerAt.Channels(g.playlist, Category.Group(it), row.shownName ?: it) } } },
                                tag = "choice_${row.shownName} (${row.count})", modifier = focus,
                            ) {
                                RowName(row.shownName.orEmpty(), row.name == start?.groupName)
                                Text("${row.count}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                            }
                            is ChannelEntity -> PickerRow(onClick = { onPick(row) }, tag = "choice_${row.name}", modifier = focus) {
                                ChannelLogo(row, 34.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (row.id == current?.id) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                                    row.epgRef?.let { nowOn[it]?.now }?.let { p ->
                                        Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                                        ProgressLine(progressOf(p.startMs, p.stopMs, System.currentTimeMillis()), Modifier.padding(top = 3.dp), height = 2.dp)
                                    }
                                }
                                // A channel already in another picture says which.
                                (if (row.id == current?.id) number else inPictures[row.id])?.let { n ->
                                    Text(tf("In picture %d", n), modifier = Modifier.background(Tokens.Raised, Tokens.SmallShape).padding(horizontal = 7.dp, vertical = 2.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                                }
                            }
                        }
                    }
                }
                Text(
                    if (searching) t("Back: clear the search") else when (a) {
                        is PickerAt.Channels -> t("Left or Back: the groups")
                        is PickerAt.Groups -> if (playlists.size > 1) t("Left or Back: your playlists") else t("Back: close")
                        else -> t("Back: close")
                    },
                    modifier = Modifier.testTag("multiview_picker_hint"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                )
            }
        }
    }
}

@Composable
private fun PickerRow(onClick: () -> Unit, tag: String, modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    FocusSurface(onClick = onClick, modifier = modifier.fillMaxWidth().testTag(tag), shape = Tokens.RowShape, container = Color.Transparent, scale = 1f) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = if (Tokens.minimal) 8.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), content = content,
        )
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.RowName(name: String, current: Boolean) = Text(
    name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
    style = TextStyle(color = if (current) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold),
)

@Composable
private fun Note(text: String) = Text(text, modifier = Modifier.padding(12.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
