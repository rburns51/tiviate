package app.tiviate.ui.phone

import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Close
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.data.Category
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.guide.GroupEntry
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens

enum class PhoneTab { LIVE, GUIDE, LIBRARY, SERIES, SEARCH, SETTINGS }

/** What the Live screen shows below the video (GitHub issue #5: watching while browsing). */
enum class PhoneView { CHANNELS, PROGRAMMES, GUIDE }

object PhoneHomeView {
    var current by mutableStateOf(PhoneView.CHANNELS)
    /** Whose programmes "This channel" lists (GitHub issue #6); null: the channel playing. */
    var programmesOf by mutableStateOf<app.tiviate.data.db.ChannelEntity?>(null)

    fun showProgrammes(channel: app.tiviate.data.db.ChannelEntity?) {
        programmesOf = channel
        current = PhoneView.PROGRAMMES
    }
}

/** Live, Guide, Search and Settings, at the bottom of the phone screens. [onHome]: on the Live screen, Live and TV guide only switch what is below the video. */
@Composable
fun PhoneBottomBar(selected: PhoneTab, onHome: Boolean = false) {
    val nav = LocalNavigator.current
    Row(
        Modifier.fillMaxWidth().background(Tokens.Surface).padding(horizontal = 8.dp, vertical = 6.dp).testTag("phone_bottom_bar"),
        horizontalArrangement = Arrangement.SpaceAround,
    ) {
        BarItem(Icons.Rounded.LiveTv, t("Live"), selected == PhoneTab.LIVE, "tab_live") {
            PhoneHomeView.current = PhoneView.CHANNELS
            if (!onHome) nav.replaceAll(Screen.Player)
        }
        // The guide opens below the video, which keeps playing; Settings → General → Show the TV guide off: no tab (discussion #42).
        val graph = app.tiviate.ui.LocalGraph.current
        val guideOn by graph.settings.screenSettings.map { it.guideScreen }.collectAsState(initial = true)
        if (guideOn || selected == PhoneTab.GUIDE) {
            BarItem(Icons.Rounded.CalendarMonth, t("TV guide"), selected == PhoneTab.GUIDE, "tab_guide") {
                PhoneHomeView.current = PhoneView.GUIDE
                if (!onHome) nav.replaceAll(Screen.Player)
            }
        }
        // Movies & Series: Xtream accounts that have them.
        val pid by graph.settings.screenSettings.map { it.activePlaylistId }.collectAsState(initial = null)
        val library by remember(pid) { graph.library.shownCount(pid) }.collectAsState(initial = 0)
        if (library > 0 || selected == PhoneTab.LIBRARY) {
            BarItem(Icons.Rounded.Movie, t("Movies"), selected == PhoneTab.LIBRARY, "tab_library") {
                app.tiviate.ui.library.LibraryTab.series = false
                if (selected != PhoneTab.LIBRARY) { nav.replaceAll(Screen.Player); nav.push(Screen.Library) }
            }
        }
        // Series beside Movies (report #159, sofiane): the same Movies & Series screen, on its Series tab.
        val series by remember(pid) { graph.library.shownSeriesCount(pid) }.collectAsState(initial = 0)
        if (series > 0 || selected == PhoneTab.SERIES) {
            BarItem(Icons.Rounded.Tv, t("Series"), selected == PhoneTab.SERIES, "tab_series") {
                app.tiviate.ui.library.LibraryTab.series = true
                if (selected != PhoneTab.SERIES) { nav.replaceAll(Screen.Player); nav.push(Screen.Library) }
            }
        }
        // Tabs like the others (owner, 15 Dec: the bar stays on Search and Settings): lit there, and Back goes to Live.
        BarItem(Icons.Rounded.Search, t("Search"), selected == PhoneTab.SEARCH, "tab_search") {
            if (selected != PhoneTab.SEARCH) { nav.replaceAll(Screen.Player); nav.push(Screen.Search) }
        }
        BarItem(Icons.Rounded.Settings, t("Settings"), selected == PhoneTab.SETTINGS, "tab_settings") {
            if (selected != PhoneTab.SETTINGS) { nav.replaceAll(Screen.Player); nav.push(Screen.Settings) }
        }
    }
}

// Equal shares of the bar: six entries (with Series) still fit a narrow phone; a long label ends in "…".
@Composable
private fun RowScope.BarItem(icon: ImageVector, label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    FocusSurface(onClick = onClick, modifier = Modifier.weight(1f).testTag(tag), container = Color.Transparent, shape = Tokens.SmallShape, scale = 1f) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = if (selected) Tokens.Cyan else Tokens.TextSecondary, modifier = Modifier.size(24.dp))
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (selected) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
        }
    }
}

/**
 * The groups as a row of chips to swipe through; the selected one is filled. With several playlists the row starts with
 * the active one's name, a tap lists them all ([onPlaylists], GitHub #70), and the "Playlist: …" chips at the end go.
 */
@Composable
fun GroupChips(
    all: List<GroupEntry>, selected: Category, onPick: (Category) -> Unit, onSwitch: (PlaylistEntity) -> Unit,
    playlistName: String? = null, onPlaylists: (() -> Unit)? = null,
    /** Settings → Appearance → "Playlists as sections": the Groups sheet lists them as sections ([app.tiviate.ui.guide.groupTree]). */
    sections: Boolean = false, playlists: List<PlaylistEntity> = emptyList(), activeId: Long? = null,
    /** The playlists are switched above (the Live screen's [PlaylistSwitcher]): no playlist chips in this row. */
    playlistsElsewhere: Boolean = false,
) {
    val entries = if (onPlaylists != null || playlistsElsewhere) all.filter { it !is GroupEntry.SwitchPlaylist } else all
    val sheet = remember(all, sections, playlists, activeId) { if (sections) app.tiviate.ui.guide.groupTree(all, playlists, activeId) else all }
    val counts = app.tiviate.ui.player.groupCountsShown()
    val state = rememberLazyListState()
    val selectedIndex = entries.indexOfFirst { it is GroupEntry.Pick && it.category == selected }
    // Report #156: Compose can throw "entered drag with non-zero pending scroll" here; the row just stays where it is.
    LaunchedEffect(selectedIndex) { if (selectedIndex > 0) runCatching { state.animateScrollToItem((selectedIndex - 1).coerceAtLeast(0)) } }
    var listOpen by remember { mutableStateOf(false) }
    // Beside the row, not in it: the phone's sheet is drawn in the layout, and inside the row it would be squeezed to nothing.
    val nav = LocalNavigator.current
    if (listOpen) GroupsSheet(
        sheet, selected, counts, { listOpen = false; onPick(it) }, { listOpen = false; onSwitch(it) },
        // Reddit (opolanin26): rearranging them is a tap away (Manage groups → Reorder groups).
        onManage = activeId?.let { id -> { listOpen = false; nav.push(Screen.ManageGroups(id)) } },
    ) { listOpen = false }
    Row(Modifier.fillMaxWidth().background(Tokens.Background), verticalAlignment = Alignment.CenterVertically) {
        // Pinned before the groups: scrolling them to the open group never hides it.
        if (onPlaylists != null) {
            val name = playlistName ?: t("Playlists")
            Pill((if (name.length > 16) name.take(15) + "…" else name) + "  ▾", false, Modifier.padding(start = 12.dp).testTag("phone_playlist_chip"), onPlaylists)
        }
        // Report #151, owner 11 Dec: with 200+ groups swiping is a chore; Groups lists them all, with a search.
        FocusSurface(
            onClick = { listOpen = true },
            modifier = Modifier.padding(start = 12.dp).height(48.dp).border(1.dp, Tokens.Raised, Tokens.PillShape).testTag("phone_groups_list"),
            container = Color.Transparent, shape = Tokens.PillShape, scale = 1f,
        ) {
            Row(Modifier.align(Alignment.Center).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.AutoMirrored.Rounded.List, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(20.dp))
                Text(t("Groups"), maxLines = 1, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
            }
        }
        LazyRow(
            state = state,
            modifier = Modifier.weight(1f).testTag("phone_group_chips"),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(entries) { i, e ->
                val isSelected = i == selectedIndex
                val label = when (e) {
                    is GroupEntry.Pick -> e.label + (e.count?.takeIf { counts }?.let { "  $it" } ?: "")
                    is GroupEntry.SwitchPlaylist -> tf("Playlist: %s", e.playlist.name)
                    is GroupEntry.Header -> e.playlist?.name ?: t("All playlists") // sections are only in the sheet
                }
                Pill(label, isSelected) { when (e) { is GroupEntry.Pick -> onPick(e.category); is GroupEntry.SwitchPlaylist -> onSwitch(e.playlist); is GroupEntry.Header -> Unit } }
            }
        }
    }
}

/**
 * The Live screen's playlist, between the video and Channels · This channel · TV guide (owner, 15 Dec: it hid among
 * the groups, and only on Channels): its name; a tap lists the playlists.
 */
@Composable
fun PlaylistSwitcher(name: String, onClick: () -> Unit) {
    // First in the row of views (owner, 15 Dec): a chip like them, the name kept short.
    FocusSurface(
        onClick = onClick,
        // Minimalist: an outlined chip like the views beside it, no fill.
        modifier = Modifier.height(48.dp).widthIn(max = 150.dp).then(if (Tokens.minimal) Modifier.border(1.dp, Tokens.Outline, Tokens.PillShape) else Modifier).testTag("phone_playlist_chip"),
        container = if (Tokens.minimal) Color.Transparent else Tokens.Surface, shape = Tokens.PillShape, scale = 1f,
    ) {
        Row(Modifier.align(Alignment.Center).padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Rounded.PlaylistPlay, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(18.dp))
            Text(name, modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
            Icon(Icons.Rounded.ExpandMore, contentDescription = t("Playlists"), tint = Tokens.TextSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

/** The phone's playlist chooser (GitHub #70): every enabled playlist, the active one ticked. */
@Composable
fun PlaylistPicker(playlists: List<PlaylistEntity>, activeId: Long?, onPick: (PlaylistEntity) -> Unit, onDismiss: () -> Unit) {
    app.tiviate.ui.player.ChoiceDialog(
        t("Playlists"),
        playlists.filter { it.enabled }.map { p -> app.tiviate.ui.player.Choice(p.name, p.id == activeId) { onDismiss(); if (p.id != activeId) onPick(p) } },
        tag = "playlist_picker", onDismiss = onDismiss,
    )
}

/** A chip; the selected one is filled (Minimalist: outlined in the accent, its words in the accent). */
@Composable
private fun Pill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val minimal = Tokens.minimal
    FocusSurface(
        onClick = onClick,
        modifier = modifier.height(48.dp).then(
            if (minimal) Modifier.border(1.dp, if (selected) Tokens.Cyan else Tokens.Outline, Tokens.PillShape)
            else if (selected) Modifier else Modifier.border(1.dp, Tokens.Raised, Tokens.PillShape),
        ), // 48 dp: the touch-target minimum
        container = if (selected && !minimal) Tokens.Cyan else Color.Transparent,
        shape = Tokens.PillShape,
        scale = 1f,
    ) {
        Text(
            label, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = if (minimal) 12.dp else 16.dp),
            style = TextStyle(color = if (selected && minimal) Tokens.Cyan else if (selected) Tokens.Background else Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
        )
    }
}

/** Channels · This channel · TV guide: what the Live screen shows below the video. */
@Composable
fun ViewChips(selected: PhoneView, guide: Boolean = true, leading: (@Composable () -> Unit)? = null, onSearch: (() -> Unit)? = null) {
    // Owner, 15 Dec: the playlist first, then the views, then search. The ends stay put; the views between them
    // slide sideways when a language's words (or a small phone) don't leave room for all three.
    Row(Modifier.fillMaxWidth().background(Tokens.Background).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        leading?.invoke()
        Row(Modifier.weight(1f).horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((view, label, tag) in listOf(
                Triple(PhoneView.CHANNELS, t("Channels"), "phone_view_channels"),
                Triple(PhoneView.PROGRAMMES, t("Channel schedule"), "phone_view_programmes"),
                Triple(PhoneView.GUIDE, t("TV guide"), "phone_view_guide").takeIf { guide || selected == PhoneView.GUIDE },
            ).filterNotNull()) {
                // The view on screen slides into sight: TV guide, picked, sat past the edge where nobody saw it.
                val bring = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
                if (view == selected) androidx.compose.runtime.LaunchedEffect(selected) { runCatching { bring.bringIntoView() } }
                Pill(label, view == selected, Modifier.testTag(tag).then(if (view == selected) Modifier.bringIntoViewRequester(bring) else Modifier)) {
                    if (view == PhoneView.PROGRAMMES) PhoneHomeView.showProgrammes(null) else PhoneHomeView.current = view
                }
            }
        }
        // Owner, 15 Dec: finding a channel right here, the video still playing above.
        if (onSearch != null) RoundIcon(Icons.Rounded.Search, t("Search"), "phone_channel_search", onSearch)
    }
}

/** A round 48 dp button with an icon (the touch-target minimum), outlined like the chips beside it. */
@Composable
private fun RoundIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tag: String, onClick: () -> Unit) {
    FocusSurface(
        onClick = onClick, modifier = Modifier.size(48.dp).border(1.dp, Tokens.Raised, CircleShape).testTag(tag),
        container = Color.Transparent, shape = CircleShape, scale = 1f,
    ) { Icon(icon, contentDescription = label, tint = Tokens.Text, modifier = Modifier.align(Alignment.Center).size(22.dp)) }
}

/** The Live screen's channel search, in place of Channels · This channel · TV guide: the field, and ✕ to close it. */
@Composable
fun ChannelSearchBar(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val field = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { app.tiviate.ui.player.focusSoon(field) }
    Row(Modifier.fillMaxWidth().background(Tokens.Background).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            app.tiviate.ui.components.TvTextField(
                "", query, onQuery, Modifier.fillMaxWidth().focusRequester(field), tag = "phone_channel_search_field", hint = t("Channel name"),
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Text, clearable = true, pill = true, leadingIcon = Icons.Rounded.Search,
            )
        }
        RoundIcon(Icons.Rounded.Close, t("Close"), "phone_channel_search_close", onClose)
    }
}

/** Every group one under the other, with a search at the top, in a sheet over most of the screen (report #151). */
@Composable
private fun GroupsSheet(
    entries: List<GroupEntry>, selected: Category, counts: Boolean,
    onPick: (Category) -> Unit, onSwitch: (PlaylistEntity) -> Unit, onManage: (() -> Unit)? = null, onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    // Playlists as sections: a tap on the open one closes it, and opens it again.
    val tree = entries.any { it is GroupEntry.Header }
    var open by remember { mutableStateOf(true) }
    fun label(e: GroupEntry) = when (e) {
        is GroupEntry.Pick -> e.label
        is GroupEntry.SwitchPlaylist -> if (tree) e.playlist.name else tf("Playlist: %s", e.playlist.name)
        is GroupEntry.Header -> e.playlist?.name ?: t("All playlists")
    }
    // A search looks through every group, without the section titles.
    val shown = remember(entries, query, open) {
        if (query.isBlank()) (if (open) entries else app.tiviate.ui.guide.closeSection(entries))
        else entries.filter { it !is GroupEntry.Header && label(it).contains(query.trim(), ignoreCase = true) }
    }
    // Its own window over the whole screen: drawn in the list below the video, it covered only half the screen.
    androidx.compose.ui.window.Dialog(onDismiss, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    app.tiviate.ui.components.BottomSheet(onDismiss, "phone_groups_dialog") {
        // Minimalist: the title, the search field and the "All playlists" title start where the rows' text does.
        val textStart = if (Tokens.minimal) Tokens.RowPadH else 0.dp
        Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = textStart), verticalAlignment = Alignment.CenterVertically) {
                Text(t("Groups"), modifier = Modifier.weight(1f), style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
                onManage?.let { manage ->
                    FocusSurface(onClick = manage, container = Color.Transparent, shape = Tokens.SmallShape, scale = 1f, modifier = Modifier.then(if (Tokens.minimal) Modifier.heightIn(min = 48.dp) else Modifier).testTag("phone_groups_manage")) {
                        Text(t("Manage groups"), modifier = Modifier.then(if (Tokens.minimal) Modifier.align(Alignment.Center) else Modifier).padding(horizontal = 10.dp, vertical = 8.dp), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                    }
                }
            }
            app.tiviate.ui.components.TvTextField(
                t("Search"), query, { query = it }, tag = "phone_groups_search",
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Text, imeAction = androidx.compose.ui.text.input.ImeAction.Search, clearable = true,
                modifier = if (Tokens.minimal) Modifier.padding(horizontal = textStart) else Modifier,
            )
            if (shown.isEmpty()) Text(tf("Nothing found for “%s”", query.trim()), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 4.dp)) {
                items(shown.size) { i ->
                    val e = shown[i]
                    if (e is GroupEntry.Header && e.playlist == null) {
                        Text(label(e), modifier = Modifier.padding(start = if (Tokens.minimal) Tokens.RowPadH else 16.dp, top = 6.dp).testTag("phone_groups_header_all"),
                            style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                        return@items
                    }
                    val isSelected = e is GroupEntry.Pick && e.category == selected
                    val count = (e as? GroupEntry.Pick)?.count?.takeIf { counts }
                    val section = tree && query.isBlank() && e !is GroupEntry.Pick
                    // Minimalist: a thin line between rows, from the text to the row's end (as in the long-press menu).
                    val prev = shown.getOrNull(i - 1)
                    val divider = Tokens.minimal && prev != null && !(prev is GroupEntry.Header && prev.playlist == null)
                    FocusSurface(
                        onClick = {
                            when (e) {
                                is GroupEntry.Pick -> onPick(e.category)
                                is GroupEntry.SwitchPlaylist -> onSwitch(e.playlist)
                                is GroupEntry.Header -> open = !open
                            }
                        },
                        // A section's groups sit a little in from its title.
                        modifier = Modifier.padding(start = if (tree && query.isBlank() && e is GroupEntry.Pick) 16.dp else 0.dp).fillMaxWidth()
                            // Minimalist: compact square-ish rows, still 48 dp tall for a finger.
                            .then(if (Tokens.minimal) Modifier.heightIn(min = 48.dp) else Modifier)
                            .then(if (divider) Modifier.drawBehind { val y = -1.dp.toPx(); drawLine(Tokens.Outline, androidx.compose.ui.geometry.Offset(Tokens.RowPadH.toPx(), y), androidx.compose.ui.geometry.Offset(size.width - Tokens.RowPadH.toPx(), y), 1.dp.toPx()) } else Modifier)
                            .testTag(if (e is GroupEntry.Header) "phone_groups_header_${e.playlist?.id}" else "choice_${label(e)}"),
                        shape = if (Tokens.minimal) Tokens.RowShape else Tokens.Shape,
                        scale = 1f,
                    ) {
                        Row(Modifier.fillMaxWidth().then(if (Tokens.minimal) Modifier.align(Alignment.CenterStart) else Modifier).padding(horizontal = if (Tokens.minimal) Tokens.RowPadH else 16.dp, vertical = if (Tokens.minimal) Tokens.RowPadV else 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(label(e), modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = TextStyle(color = if (isSelected) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = if (isSelected || section) FontWeight.SemiBold else FontWeight.Normal))
                            count?.let { Text("$it", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)) }
                            if (isSelected) Text("  ✓", style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.Bold))
                            // ^ open, v closed (the others open by switching to them).
                            if (section) Icon(
                                if (e is GroupEntry.Header && open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null, tint = Tokens.TextSecondary, modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }
    }
    }
}
