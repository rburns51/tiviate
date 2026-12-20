package app.tiviate.ui.organise

import app.tiviate.ui.minimalTouchTarget
import app.tiviate.ui.components.ListFocusRoom
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import androidx.compose.material.icons.rounded.VerticalAlignBottom
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.tv.material3.Text
import app.tiviate.data.Category
import app.tiviate.data.ChannelSort
import app.tiviate.data.db.GroupRow
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.rowCentre
import app.tiviate.ui.player.categoryLabel
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.theme.Tokens
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import app.tiviate.ui.t
import app.tiviate.ui.tf

@Composable
private fun ManagerFrame(title: String, hint: String, tag: String, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    val nav = LocalNavigator.current
    BackHandler { nav.back() }
    Column(Modifier.fillMaxSize().background(Tokens.Background).padding(Tokens.SafeMargin).testTag(tag), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
        Text(title, style = TextStyle(color = Tokens.Text, fontSize = if (Tokens.minimal) 22.sp else Tokens.TitleSize, fontWeight = if (Tokens.minimal) FontWeight.Bold else FontWeight.SemiBold))
        Text(hint, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) { actions() }
        content()
    }
}

/** Minimalist: compact square-ish manager rows, 48 dp tall at least on touch screens. Classic: unchanged. */
@Composable
private fun Modifier.managerRow(): Modifier =
    if (!Tokens.minimal) this
    else heightIn(min = if (app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV) 48.dp else Tokens.RowMinHeight)

/** A phone or tablet being touched: a tapped row keeps the focus without any fill, so its value stays in the accent colour. */
@Composable
private fun touchScreen(): Boolean = app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV &&
    androidx.compose.ui.platform.LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Touch

private val managerPadH get() = if (Tokens.minimal) Tokens.RowPadH else 16.dp
private val managerPadV get() = if (Tokens.minimal) Tokens.RowPadV else 10.dp
private val managerShape get() = if (Tokens.minimal) Tokens.SmallShape else Tokens.Shape

/** Minimalist: a thin line in the gap above a list row, as between Settings rows, starting where the row's text does. Classic: nothing. */
private fun Modifier.managerDivider(show: Boolean): Modifier =
    if (!show || !Tokens.minimal) this
    else drawBehind { val y = -2.dp.toPx(); drawLine(Tokens.Outline, androidx.compose.ui.geometry.Offset(managerPadH.toPx(), y), androidx.compose.ui.geometry.Offset(size.width, y), 1.dp.toPx()) }

/** Show or hide channels of a group ("Manage visibility"), or put them in your own order ("Reorder channels"). */
@Composable
fun ManageChannelsScreen(playlistId: Long, category: Category, reorder: Boolean) {
    if (reorder) ReorderChannels(playlistId, category) else ChannelVisibility(playlistId, category)
}

@Composable
private fun ChannelVisibility(playlistId: Long, category: Category) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val items = remember(playlistId, category) { graph.channels.page(playlistId, category, includeHidden = true) }.collectAsLazyPagingItems()
    val first = remember { FocusRequester() }
    LaunchedEffect(items.itemCount > 0) { if (items.itemCount > 0) focusSoon(first) }
    ManagerFrame(
        tf("Manage visibility · %s", categoryLabel(category)),
        t("OK shows or hides a channel. Hidden channels disappear from the lists, the guide and zapping."),
        "manage_visibility",
        actions = {
            ActionButton(t("Show all"), {
                scope.launch { graph.channels.setHidden(playlistId, graph.channels.list(playlistId, category, includeHidden = true).map { it.stableKey }, false) }
            }, tag = "visibility_show_all", modifier = Modifier.minimalTouchTarget())
            ActionButton(t("Hide all"), {
                scope.launch { graph.channels.setHidden(playlistId, graph.channels.list(playlistId, category, includeHidden = true).map { it.stableKey }, true) }
            }, tag = "visibility_hide_all", modifier = Modifier.minimalTouchTarget())
            ActionButton(t("Invert"), {
                scope.launch {
                    val (hidden, shown) = graph.channels.list(playlistId, category, includeHidden = true).partition { it.hidden }
                    graph.channels.setHidden(playlistId, hidden.map { it.stableKey }, false)
                    graph.channels.setHidden(playlistId, shown.map { it.stableKey }, true)
                }
            }, tag = "visibility_invert", modifier = Modifier.minimalTouchTarget())
        },
    ) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = ListFocusRoom) {
            items(count = items.itemCount, key = items.itemKey { it.id }) { i ->
                val ch = items[i]
                FocusSurface(
                    onClick = { ch?.let { c -> scope.launch { graph.channels.setHidden(playlistId, listOf(c.stableKey), !c.hidden) } } },
                    modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().managerRow().testTag("visibility_$i"),
                    container = Color.Transparent,
                    shape = managerShape,
                    scale = 1.01f,
                ) {
                    Row(rowCentre().fillMaxWidth().padding(horizontal = managerPadH, vertical = managerPadV), verticalAlignment = Alignment.CenterVertically) {
                        Text("${ch?.number ?: ""}", modifier = Modifier.padding(end = 16.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                        Text(ch?.name.orEmpty(), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (ch?.hidden == true) Tokens.TextSecondary else Tokens.Text, fontSize = Tokens.BodySize))
                        Text(if (ch?.hidden == true) t("Hidden") else t("Shown"), style = TextStyle(color = if (ch?.hidden == true) Tokens.TextSecondary else Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                    }
                }
            }
        }
    }
}

@Composable
private fun ReorderChannels(playlistId: Long, category: Category) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val list = remember { mutableStateListOf<Pair<String, String>>() }
    var loads by remember { mutableStateOf(0) }
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(playlistId, category, loads) {
        list.clear()
        // Global favorites gather several playlists: the key names the playlist too (Juan Carlos).
        list.addAll(graph.channels.list(playlistId, category).map { (if (category == Category.AllFavorites) "${it.playlistId}|${it.stableKey}" else it.stableKey) to "${it.number}  ${it.name}" })
    }
    ManagerFrame(
        if (category == Category.Favorites) t("Manage Favorites") else tf("Reorder channels · %s", categoryLabel(category)),
        if (removing) t("OK removes a channel from Favorites; OK again puts it back.") else t("OK picks a channel; Up/Down move it; Left/Right send it to the top or bottom; OK again puts it down."),
        "reorder_channels",
        actions = {
            if (category == Category.Favorites) {
                ActionButton(if (removing) t("Reorder") else t("Remove favorites"), { removing = !removing; loads++ }, tag = "favorites_remove_mode", modifier = Modifier.minimalTouchTarget())
            }
            // Back to the playlist's own order (provider groups and All channels).
            if (category == Category.All || category is Category.Group) {
                ActionButton(t("Reset order"), { scope.launch { graph.channels.resetOrder(playlistId, category); loads++ } }, tag = "reorder_reset", modifier = Modifier.minimalTouchTarget())
            }
        },
    ) {
        if (removing) {
            FavoriteRemoval(playlistId, list.toList())
        } else {
            ReorderList(list, onDrop = { ordered ->
                scope.launch {
                    if (category == Category.AllFavorites) {
                        graph.channels.reorderGlobalFavorites(ordered.map { (key, _) -> key.substringBefore('|').toLong() to key.substringAfter('|') })
                        return@launch
                    }
                    graph.channels.reorder(playlistId, category, ordered.map { it.first })
                    if (category == Category.All || category is Category.Group) graph.settings.update { it.copy(channelSort = ChannelSort.MANUAL) }
                }
            })
        }
    }
}

/** Manage Favorites → "Remove favorites": OK takes channels out one after another; they stay listed so OK can undo. */
@Composable
private fun FavoriteRemoval(playlistId: Long, rows: List<Pair<String, String>>) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val removed = remember { mutableStateListOf<String>() }
    val first = remember { FocusRequester() }
    LaunchedEffect(rows.isNotEmpty()) { if (rows.isNotEmpty()) focusSoon(first) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = ListFocusRoom) {
        itemsIndexed(rows, key = { _, r -> r.first }) { i, (key, label) ->
            val gone = key in removed
            FocusSurface(
                onClick = { scope.launch { graph.channels.toggleFavorite(playlistId, key); if (gone) removed.remove(key) else removed.add(key) } },
                modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().managerRow().testTag("favorite_remove_$i"),
                container = Color.Transparent,
                shape = managerShape,
                scale = 1.01f,
            ) {
                Row(rowCentre().fillMaxWidth().padding(horizontal = managerPadH, vertical = managerPadV), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (gone) Tokens.TextSecondary else Tokens.Text, fontSize = Tokens.BodySize))
                    Text(if (gone) t("Removed") else t("Favorite"), style = TextStyle(color = if (gone) Tokens.TextSecondary else Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                }
            }
        }
    }
}

/** Reddit (dberthia): the groups whose [name] has [query] in it, any case; all of them for an empty query. */
internal fun <T> matching(items: List<T>, query: String, name: (T) -> String): List<T> =
    query.trim().let { q -> if (q.isEmpty()) items else items.filter { name(it).contains(q, ignoreCase = true) } }

/** The filter box above a group list; Hide all, Show all and Invert then act on the groups it lets through. */
@Composable
private fun GroupFilter(value: String, onChange: (String) -> Unit, tag: String) {
    app.tiviate.ui.components.TvTextField(
        t("Search"), value, onChange, Modifier.fillMaxWidth(), tag = tag,
        keyboardType = androidx.compose.ui.text.input.KeyboardType.Text, clearable = true,
    )
}

/** Reorder rows (name to label) of the shown groups: hidden ones stayed in the list (Reddit, Jack2102 and WillingObscurity). */
internal fun groupReorderRows(groups: List<GroupRow>): List<Pair<String, String>> =
    groups.filterNot { it.hidden }.map { it.name to (it.label ?: it.name) }

/** The same for Movies or Series; films without a group are [other] (key ""). */
internal fun libraryReorderRows(groups: List<app.tiviate.data.db.LibraryGroup>, other: String): List<Pair<String, String>> =
    groups.filterNot { it.hidden }.map { it.name.orEmpty() to (it.name ?: other) }

/** Provider groups: show or hide them, give them your own order. */
@Composable
fun ManageGroupsScreen(playlistId: Long) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val groups by graph.channels.allGroups(playlistId).collectAsState(initial = emptyList<GroupRow>())
    var reorder by remember { mutableStateOf(false) }
    val list = remember { mutableStateListOf<Pair<String, String>>() }
    LaunchedEffect(reorder) { if (reorder) { list.clear(); list.addAll(groupReorderRows(groups)) } }
    val first = remember { FocusRequester() }
    var filter by remember { mutableStateOf("") }
    val shown = remember(groups, filter) { matching(groups, filter) { it.label ?: it.name } }
    LaunchedEffect(groups.isNotEmpty(), reorder) { if (groups.isNotEmpty() && !reorder) focusSoon(first) }
    ManagerFrame(
        t("Manage groups"),
        if (reorder) t("OK picks a group; Up/Down move it; Left/Right send it to the top or bottom; OK again puts it down.") else t("OK shows or hides a group."),
        "manage_groups",
        actions = {
            ActionButton(if (reorder) t("Show or hide groups") else t("Reorder groups"), { reorder = !reorder }, tag = "groups_mode", modifier = Modifier.minimalTouchTarget())
            if (reorder) ActionButton(t("Reset order"), { scope.launch { graph.channels.resetGroupOrder(playlistId); reorder = false } }, tag = "groups_reset", modifier = Modifier.minimalTouchTarget())
            if (!reorder) {
                ActionButton(t("Hide all"), { scope.launch { graph.channels.setGroupsHidden(playlistId, shown.map { it.name }, true) } }, tag = "groups_hide_all", modifier = Modifier.minimalTouchTarget())
                ActionButton(t("Show all"), {
                    scope.launch {
                        graph.channels.setGroupsHidden(playlistId, shown.map { it.name }, false)
                        // Groups that weren't loaded ("Don't load hidden groups") come with a reload.
                        if (shown.any { it.hidden && it.count == 0 }) graph.appScope.launch { graph.playlists.sync(playlistId).collect { } }
                    }
                }, tag = "groups_show_all", modifier = Modifier.minimalTouchTarget())
                ActionButton(t("Invert"), {
                    scope.launch {
                        val (hidden, visible) = shown.partition { it.hidden }
                        graph.channels.setGroupsHidden(playlistId, hidden.map { it.name }, false)
                        graph.channels.setGroupsHidden(playlistId, visible.map { it.name }, true)
                        if (hidden.any { it.count == 0 }) graph.appScope.launch { graph.playlists.sync(playlistId).collect { } }
                    }
                }, tag = "groups_invert", modifier = Modifier.minimalTouchTarget())
            }
        },
    ) {
        if (reorder) {
            ReorderList(list, onDrop = { ordered -> scope.launch { graph.channels.reorderGroups(playlistId, ordered.map { it.first }) } })
        } else {
            GroupFilter(filter, { filter = it }, "groups_filter")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = ListFocusRoom) {
                itemsIndexed(shown, key = { _, g -> g.name }) { i, g ->
                    FocusSurface(
                        onClick = {
                            scope.launch {
                                graph.channels.setGroupHidden(playlistId, g.name, !g.hidden)
                                // Not loaded ("Don't load hidden groups"): its channels come with a reload.
                                if (g.hidden && g.count == 0) graph.appScope.launch { graph.playlists.sync(playlistId).collect { } }
                            }
                        },
                        modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().managerRow().testTag("group_row_$i"),
                        container = Color.Transparent,
                        shape = managerShape,
                        scale = 1.01f,
                    ) {
                        Row(rowCentre().fillMaxWidth().padding(horizontal = managerPadH, vertical = managerPadV), verticalAlignment = Alignment.CenterVertically) {
                            Text((g.label ?: g.name) + "  ·  ${g.count}", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (g.hidden) Tokens.TextSecondary else Tokens.Text, fontSize = Tokens.BodySize))
                            Text(if (g.hidden) t("Hidden") else t("Shown"), style = TextStyle(color = if (g.hidden) Tokens.TextSecondary else Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                        }
                    }
                }
            }
        }
    }
}

/** Groups of Movies or of Series ([series]): hidden ones leave the rows, the grid and search. */
@Composable
fun ManageLibraryGroupsScreen(playlistId: Long, series: Boolean) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val groups by remember(playlistId, series) { graph.library.groups(playlistId, series) }.collectAsState(initial = emptyList())
    // Reorder groups (Reddit, WillingObscurity): the same list as the TV groups'; films without a group are "Other" (key "").
    var reorder by remember { mutableStateOf(false) }
    // Lock groups (WillingObscurity again): their titles ask for the PIN, as a locked TV group's channels do.
    var locking by remember { mutableStateOf(false) }
    val settings by graph.settings.screenSettings.collectAsState(initial = graph.settings.latest)
    var pinFor by remember { mutableStateOf<(() -> Unit)?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    fun toggleLock(name: String?) {
        val key = app.tiviate.data.Parental.libraryGroupKey(playlistId, series, name)
        val locked = key in settings.lockedGroups
        val change = { scope.launch { graph.settings.update { it.copy(lockedGroups = if (locked) it.lockedGroups - key else it.lockedGroups + key) } }; Unit }
        when {
            settings.pinHash == null -> note = t("Set a PIN first: Settings → Parental control")
            locked && !graph.player.unlocked.value -> pinFor = change
            else -> change()
        }
    }
    pinFor?.let { then ->
        app.tiviate.ui.components.PinDialog(t("Enter the PIN"), onPin = { pin ->
            app.tiviate.data.Parental.matches(settings, pin).also { if (it) { graph.player.unlock(); pinFor = null; then() } }
        }, onCancel = { pinFor = null })
    }
    val list = remember { mutableStateListOf<Pair<String, String>>() }
    val other = t("Other")
    LaunchedEffect(reorder) { if (reorder) { list.clear(); list.addAll(libraryReorderRows(groups, other)) } }
    val first = remember { FocusRequester() }
    LaunchedEffect(groups.isNotEmpty(), reorder) { if (groups.isNotEmpty() && !reorder) focusSoon(first) }
    fun setHidden(names: List<String?>, hidden: Boolean) { scope.launch { graph.library.setGroupsHidden(playlistId, series, names, hidden) } }
    var filter by remember { mutableStateOf("") }
    val shown = remember(groups, filter, other) { matching(groups, filter) { it.name ?: other } }
    ManagerFrame(
        t("Manage groups"),
        when {
            reorder -> t("OK picks a group; Up/Down move it; Left/Right send it to the top or bottom; OK again puts it down.")
            locking -> note ?: t("OK locks or unlocks a group: its titles ask for the PIN.")
            else -> t("OK shows or hides a group.")
        },
        "manage_library_groups",
        actions = {
            ActionButton(if (reorder) t("Show or hide groups") else t("Reorder groups"), { reorder = !reorder; locking = false }, tag = "library_groups_mode", modifier = Modifier.minimalTouchTarget())
            if (!reorder) ActionButton(if (locking) t("Show or hide groups") else t("Lock groups"), { locking = !locking; note = null }, tag = "library_groups_lock_mode", modifier = Modifier.minimalTouchTarget())
            if (reorder) ActionButton(t("Reset order"), { scope.launch { graph.library.resetGroupOrder(playlistId, series); reorder = false } }, tag = "library_groups_reset", modifier = Modifier.minimalTouchTarget())
            if (!reorder && !locking) {
                ActionButton(t("Hide all"), { setHidden(shown.map { it.name }, true) }, tag = "library_groups_hide_all", modifier = Modifier.minimalTouchTarget())
                ActionButton(t("Show all"), { setHidden(shown.map { it.name }, false) }, tag = "library_groups_show_all", modifier = Modifier.minimalTouchTarget())
            }
        },
    ) {
        if (reorder) {
            val names = groups.map { it.name }
            ReorderList(list, onDrop = { ordered -> scope.launch { graph.library.reorderGroups(playlistId, series, ordered.map { (key, _) -> names.firstOrNull { it.orEmpty() == key } }) } })
            return@ManagerFrame
        }
        GroupFilter(filter, { filter = it }, "library_groups_filter")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = ListFocusRoom) {
            itemsIndexed(shown, key = { _, g -> g.name?.let { "g:$it" } ?: "other" }) { i, g ->
                val locked = app.tiviate.data.Parental.libraryGroupKey(playlistId, series, g.name) in settings.lockedGroups
                FocusSurface(
                    onClick = { if (locking) toggleLock(g.name) else setHidden(listOf(g.name), !g.hidden) },
                    modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().managerRow().testTag("library_group_row_$i"),
                    container = Color.Transparent,
                    shape = managerShape,
                    scale = 1.01f,
                ) {
                    Row(rowCentre().fillMaxWidth().padding(horizontal = managerPadH, vertical = managerPadV), verticalAlignment = Alignment.CenterVertically) {
                        Text((g.name ?: t("Other")) + "  ·  ${g.count}", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (g.hidden) Tokens.TextSecondary else Tokens.Text, fontSize = Tokens.BodySize))
                        if (locking) Text(if (locked) t("Locked") else t("Not locked"), modifier = Modifier.testTag("library_group_lock_$i"), style = TextStyle(color = if (locked) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                        else Text(if (g.hidden) t("Hidden") else t("Shown"), style = TextStyle(color = if (g.hidden) Tokens.TextSecondary else Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                    }
                }
            }
        }
    }
}

/**
 * A list you put in order with the remote: OK picks a row, Up/Down move it, Left/Right send it to
 * the top/bottom, OK again drops it and [onDrop] gets the new order. Items are (key, label).
 */
@Composable
fun ReorderList(items: SnapshotStateList<Pair<String, String>>, onDrop: (List<Pair<String, String>>) -> Unit, tag: String = "reorder_list") {
    var picked by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Phones and tablets have no Up/Down keys: the picked row gets ▲ / ▼ to tap instead.
    val touch = app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV
    LaunchedEffect(items.isNotEmpty()) { if (items.isNotEmpty()) focusSoon(first) }
    fun move(from: Int, to: Int) {
        if (from == to || from !in items.indices) return
        val item = items.removeAt(from)
        items.add(to.coerceIn(0, items.size), item)
        scope.launch { listState.scrollToItem((to - 3).coerceAtLeast(0)) }
    }
    LazyColumn(state = listState, modifier = Modifier.testTag(tag), verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = ListFocusRoom) {
        itemsIndexed(items, key = { _, it -> it.first }) { i, (key, label) ->
            val isPicked = picked == key
            FocusSurface(
                onClick = {
                    if (isPicked) { picked = null; onDrop(items.toList()) } else picked = key
                },
                modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier)
                    .managerDivider(i > 0)
                    .fillMaxWidth()
                    .managerRow()
                    // Minimalist: the picked row is outlined in the accent instead of filled.
                    .then(if (isPicked && Tokens.minimal) Modifier.border(Tokens.FocusBorder, Tokens.Cyan, managerShape) else Modifier)
                    .testTag("reorder_$i")
                    .onPreviewKeyEvent { e ->
                        if (!isPicked || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val at = items.indexOfFirst { it.first == key }
                        when (e.key) {
                            Key.DirectionUp -> { move(at, at - 1); true }
                            Key.DirectionDown -> { move(at, at + 1); true }
                            Key.DirectionLeft -> { move(at, 0); true }
                            Key.DirectionRight -> { move(at, items.lastIndex); true }
                            else -> false
                        }
                    },
                container = if (isPicked) (if (Tokens.minimal) Tokens.Selected else Tokens.Raised) else Color.Transparent,
                // Minimalist: the picked row keeps its accent tint while focused, so it reads as picked up, not just focused.
                focusedContainer = if (isPicked && Tokens.minimal) Tokens.Selected else Tokens.Focused,
                shape = managerShape,
                scale = 1.01f,
            ) {
                Row(rowCentre().fillMaxWidth().padding(horizontal = managerPadH, vertical = managerPadV), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                    if (isPicked && touch) {
                        // Reddit (opolanin26): to the top or the bottom in one tap, as Left/Right do on a TV.
                        listOf(
                            Triple("", t("Move to the top"), Int.MIN_VALUE), Triple("▲", t("Move up"), -1),
                            Triple("▼", t("Move down"), 1), Triple("", t("Move to the bottom"), Int.MAX_VALUE),
                        ).forEach { (arrow, description, step) ->
                            Box(
                                Modifier.size(if (Tokens.minimal) 48.dp else 44.dp).clip(CircleShape)
                                    .clickable {
                                        val at = items.indexOfFirst { it.first == key }
                                        move(at, when (step) { Int.MIN_VALUE -> 0; Int.MAX_VALUE -> items.lastIndex; else -> at + step })
                                    }
                                    .semantics { contentDescription = description }
                                    .testTag(when (step) { Int.MIN_VALUE -> "reorder_top"; Int.MAX_VALUE -> "reorder_bottom"; -1 -> "reorder_up"; else -> "reorder_down" }),
                                contentAlignment = Alignment.Center,
                            ) {
                                when (step) {
                                    Int.MIN_VALUE -> androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.Rounded.VerticalAlignTop, contentDescription = null, tint = Tokens.Cyan)
                                    Int.MAX_VALUE -> androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.Rounded.VerticalAlignBottom, contentDescription = null, tint = Tokens.Cyan)
                                    else -> Text(arrow, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.HeadingSize))
                                }
                            }
                        }
                    } else if (isPicked) {
                        Text(t("Moving ↕"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                    }
                }
            }
        }
    }
}

/** Names of the fullscreen option cards, for the "Option cards" setting. */
val OPTION_CARD_TITLES = mapOf(
    "option_channels" to "Channels", "option_guide" to "TV guide", "option_library" to "Movies & Series", "option_recordings" to "Recordings", "option_exit" to "Exit Tiviate", "option_archive" to "Archive", "option_playpause" to "Pause / Back to live", "option_previous" to "Last channel",
    "option_audio" to "Audio", "option_speed" to "Speed", "option_subtitles" to "Subtitles", "option_display" to "Display", "option_zoom" to "Zoom",
    "option_quality" to "Quality", "option_audio_sync" to "Audio sync", "option_stats" to "Stats", "option_sleep" to "Sleep timer", "option_screen_off" to "Screen off",
    "option_record" to "Record", "option_multiview" to "Multi-view", "option_favorite" to "Favorite", "option_channel" to "Channel options", "option_pip" to "Picture-in-picture",
    "option_external" to "Other player", "option_search" to "Search", "option_settings" to "Settings", "option_reload" to "Reload", "option_test_channel" to "Test this channel",
)

/** Which option cards show in the fullscreen options, and in what order. */
/** Sedate TV's bar on a TV has three more buttons than the option cards, and a place for each: the bar, Advanced, or hidden. */
private val BAR_TITLES = OPTION_CARD_TITLES + mapOf("option_recent" to "Recent", "option_advanced" to "Advanced", "option_sources" to "Sources", "option_playpause" to "Pause / Back to Live")

/** The next place for a bar button on OK: the bar, then inside Advanced, then hidden. Advanced itself is shown or hidden. */
internal fun nextBarPlace(tag: String, advanced: Set<String>, hidden: Set<String>): Pair<Set<String>, Set<String>> = when {
    tag == "option_advanced" -> advanced to (if (tag in hidden) hidden - tag else hidden + tag)
    tag in hidden -> (advanced - tag) to (hidden - tag)
    tag in advanced -> (advanced - tag) to (hidden + tag)
    else -> (advanced + tag) to hidden
}

/** Sedate TV on a TV: where each button of the fullscreen bar is (the bar, inside Advanced, hidden), and their order. */
@Composable
private fun BarButtonsScreen() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsState(initial = app.tiviate.data.AppSettings())
    var reorder by remember { mutableStateOf(false) }
    fun title(tag: String) = app.tiviate.ui.player.SedateBar.title(tag, t(BAR_TITLES[tag] ?: tag))
    val list = remember { mutableStateListOf<Pair<String, String>>() }
    LaunchedEffect(reorder) { if (reorder) { list.clear(); list.addAll(settings.barCards.map { it to title(it) }) } }
    val first = remember { FocusRequester() }
    LaunchedEffect(reorder) { if (!reorder) focusSoon(first) }
    ManagerFrame(
        t("Option cards"),
        if (reorder) t("OK picks a card; Up/Down move it; Left/Right send it to the start or end; OK again puts it down.") else t("OK moves a button: in the bar, inside Advanced, or hidden."),
        "option_cards",
        actions = { ActionButton(if (reorder) t("Show or hide cards") else t("Change the order"), { reorder = !reorder }, tag = "cards_mode", modifier = Modifier.minimalTouchTarget()) },
    ) {
        if (reorder) {
            ReorderList(list, onDrop = { ordered -> scope.launch { graph.settings.update { it.copy(barCards = ordered.map { p -> p.first }) } } })
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = ListFocusRoom) {
                itemsIndexed(settings.barCards, key = { _, t -> t }) { i, tag ->
                    val hidden = tag in settings.barHidden
                    val place = if (hidden) t("Hidden") else if (tag in settings.barAdvanced) t("In Advanced") else t("In the bar")
                    FocusSurface(
                        onClick = { scope.launch { graph.settings.update { val (a, h) = nextBarPlace(tag, it.barAdvanced, it.barHidden); it.copy(barAdvanced = a, barHidden = h) } } },
                        modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).managerDivider(i > 0).fillMaxWidth().managerRow().testTag("card_row_$tag"),
                        container = Color.Transparent,
                        shape = managerShape,
                        scale = 1.01f,
                    ) {
                        Row(rowCentre().fillMaxWidth().padding(horizontal = managerPadH, vertical = managerPadV), verticalAlignment = Alignment.CenterVertically) {
                            Text(title(tag), modifier = Modifier.weight(1f), style = TextStyle(color = if (hidden) Tokens.TextSecondary else Tokens.Text, fontSize = Tokens.BodySize))
                            Text(place, style = TextStyle(color = if (hidden) Tokens.TextSecondary else Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun OptionCardsScreen() {
    if (app.tiviate.BuildConfig.SEDATE && app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.PHONE && !app.tiviate.ui.player.forcedOldOptionsPanel) { BarButtonsScreen(); return }
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsState(initial = app.tiviate.data.AppSettings())
    var reorder by remember { mutableStateOf(false) }
    val list = remember { mutableStateListOf<Pair<String, String>>() }
    LaunchedEffect(reorder) { if (reorder) { list.clear(); list.addAll(settings.optionCards.map { it to t(OPTION_CARD_TITLES[it] ?: it) }) } }
    val first = remember { FocusRequester() }
    LaunchedEffect(reorder) { if (!reorder) focusSoon(first) }
    ManagerFrame(
        t("Option cards"),
        if (reorder) t("OK picks a card; Up/Down move it; Left/Right send it to the start or end; OK again puts it down.") else t("OK shows or hides a card in the fullscreen options (Down / Menu)."),
        "option_cards",
        actions = { ActionButton(if (reorder) t("Show or hide cards") else t("Change the order"), { reorder = !reorder }, tag = "cards_mode", modifier = Modifier.minimalTouchTarget()) },
    ) {
        if (reorder) {
            ReorderList(list, onDrop = { ordered -> scope.launch { graph.settings.update { it.copy(optionCards = ordered.map { p -> p.first }) } } })
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = ListFocusRoom) {
                itemsIndexed(settings.optionCards, key = { _, t -> t }) { i, tag ->
                    val hidden = tag in settings.hiddenOptionCards
                    // Minimalist: the value turns to the text colour while the row is focused, as in Settings.
                    var focused by remember { mutableStateOf(false) }
                    val touched = touchScreen()
                    FocusSurface(
                        onClick = { scope.launch { graph.settings.update { it.copy(hiddenOptionCards = if (hidden) it.hiddenOptionCards - tag else it.hiddenOptionCards + tag) } } },
                        modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).managerDivider(i > 0).fillMaxWidth().managerRow().testTag("card_row_$tag")
                            .then(if (Tokens.minimal) Modifier.onFocusChanged { focused = it.hasFocus } else Modifier),
                        container = Color.Transparent,
                        shape = managerShape,
                        scale = 1.01f,
                    ) {
                        Row(rowCentre().fillMaxWidth().padding(horizontal = managerPadH, vertical = managerPadV), verticalAlignment = Alignment.CenterVertically) {
                            Text(t(OPTION_CARD_TITLES[tag] ?: tag), modifier = Modifier.weight(1f), style = TextStyle(color = if (hidden) Tokens.TextSecondary else Tokens.Text, fontSize = Tokens.BodySize))
                            Text(if (hidden) t("Hidden") else t("Shown"), style = TextStyle(color = if (Tokens.minimal && focused && !touched) Tokens.Text else if (hidden) Tokens.TextSecondary else Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Settings → Remote buttons: the remote's buttons, each given its own action in fullscreen for a press, a double press
 * and a hold. Advanced mode (behind a warning) adds OK, the arrows and CH±; holding Back for 5 seconds anywhere brings
 * the normal keys back.
 */
@Composable
fun RemoteButtonsScreen() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsState(initial = app.tiviate.data.AppSettings())
    val buttons = app.tiviate.ui.player.RemoteButtons
    val keys = (if (settings.remoteAdvanced) buttons.ADVANCED_KEYS else emptyList()) + buttons.KEYS
    val rows = remember { (buttons.ADVANCED_KEYS + buttons.KEYS).associate { it.first to FocusRequester() } }
    val advancedRow = remember { FocusRequester() }
    var picking by remember { mutableStateOf<Int?>(null) } // the button whose presses are listed
    var kind by remember { mutableStateOf<app.tiviate.ui.player.RemotePress.Kind?>(null) } // the press whose action is picked
    var warning by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { focusSoon(rows.getValue(buttons.KEYS.first().first)) }
    fun actionsOf(s: app.tiviate.data.AppSettings, k: app.tiviate.ui.player.RemotePress.Kind) = when (k) {
        app.tiviate.ui.player.RemotePress.Kind.SINGLE -> s.buttonActions
        app.tiviate.ui.player.RemotePress.Kind.DOUBLE -> s.buttonDoubleActions
        app.tiviate.ui.player.RemotePress.Kind.LONG -> s.buttonLongActions
    }
    val kinds = listOf(
        app.tiviate.ui.player.RemotePress.Kind.SINGLE to "Press",
        app.tiviate.ui.player.RemotePress.Kind.DOUBLE to "Double press",
        app.tiviate.ui.player.RemotePress.Kind.LONG to "Hold",
    )
    fun choose(code: Int, k: app.tiviate.ui.player.RemotePress.Kind, action: String?) {
        scope.launch {
            graph.settings.update {
                val m = actionsOf(it, k).let { m -> if (action == null) m - code else m + (code to action) }
                when (k) {
                    app.tiviate.ui.player.RemotePress.Kind.SINGLE -> it.copy(buttonActions = m)
                    app.tiviate.ui.player.RemotePress.Kind.DOUBLE -> it.copy(buttonDoubleActions = m)
                    app.tiviate.ui.player.RemotePress.Kind.LONG -> it.copy(buttonLongActions = m)
                }
            }
        }
        kind = null // back to the button's presses
    }
    fun closeAll() { picking?.let { scope.launch { focusSoon(rows.getValue(it)) } }; picking = null; kind = null }
    Box(Modifier.fillMaxSize()) {
        ManagerFrame(
            t("Remote buttons"),
            t("Give the remote's buttons your own action in fullscreen: for a press, a double press and a hold. Hold Back for 5 seconds on any screen to bring back the normal keys."),
            "remote_buttons",
            actions = {
                ActionButton(t("Restore defaults"), {
                    scope.launch { graph.settings.update { it.copy(buttonActions = emptyMap(), buttonDoubleActions = emptyMap(), buttonLongActions = emptyMap(), remoteAdvanced = false) } }
                }, tag = "buttons_reset", modifier = Modifier.minimalTouchTarget())
            },
        ) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = ListFocusRoom) {
                item(key = "advanced") {
                    // Minimalist: flat like the button rows under it, not a filled panel.
                    androidx.compose.runtime.CompositionLocalProvider(app.tiviate.ui.components.LocalRowContainer provides (if (Tokens.minimal) Color.Transparent else null)) {
                    app.tiviate.ui.components.ToggleRow(
                        t("Advanced: OK, the arrows and CH± too"), settings.remoteAdvanced,
                        {
                            if (settings.remoteAdvanced) scope.launch { graph.settings.update { buttons.restoreNormalKeys(it) } }
                            else warning = true
                        },
                        modifier = Modifier.focusRequester(advancedRow), tag = "remote_advanced",
                    )
                    }
                }
                itemsIndexed(keys, key = { _, k -> k.first }) { _, (code, label) ->
                    val set = kinds.mapNotNull { (k, name) -> actionsOf(settings, k)[code]?.let { "${t(name)}: ${t(buttons.label(it))}" } }
                    var focused by remember { mutableStateOf(false) }
                    val touched = touchScreen()
                    FocusSurface(
                        onClick = { picking = code },
                        // Every button row follows the Advanced row, so each has a line above it in Minimalist.
                        modifier = Modifier.focusRequester(rows.getValue(code)).managerDivider(true).fillMaxWidth().managerRow().testTag("button_row_$code")
                            .then(if (Tokens.minimal) Modifier.onFocusChanged { focused = it.hasFocus } else Modifier),
                        container = Color.Transparent,
                        shape = managerShape,
                        scale = 1.01f,
                    ) {
                        Row(rowCentre().fillMaxWidth().padding(horizontal = managerPadH, vertical = managerPadV), verticalAlignment = Alignment.CenterVertically) {
                            Text(t(label), modifier = Modifier.weight(1f), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                            Text(
                                set.joinToString("  ·  ").ifEmpty { t("Default") },
                                // Minimalist: the value in plain accent text, as on the other screens.
                                style = TextStyle(color = if (Tokens.minimal && focused && !touched) Tokens.Text else if (Tokens.minimal || set.isNotEmpty()) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.BodySize, fontWeight = if (Tokens.minimal) FontWeight.Normal else FontWeight.SemiBold),
                            )
                        }
                    }
                }
            }
        }
        // After the frame's own Back (leave the screen): the newest handler wins, so a press's list closes one step at a
        // time instead of leaving for Settings (Reddit, Cool_Preference4053).
        BackHandler(enabled = picking != null || warning) { if (warning) warning = false else if (kind != null) kind = null else closeAll() }
        val code = picking
        val k = kind
        when {
            warning -> app.tiviate.ui.player.ChoiceDialog(
                title = t("Advanced mode"),
                message = t("OK, the arrows and CH± move you around Tiviate. If you give them other actions in fullscreen, you may not be able to get around as before. Hold Back for 5 seconds on any screen to bring back the normal keys."),
                choices = listOf(
                    app.tiviate.ui.player.Choice(t("Turn on"), false) { warning = false; scope.launch { graph.settings.update { it.copy(remoteAdvanced = true) } } },
                    app.tiviate.ui.player.Choice(t("Cancel"), true) { warning = false },
                ),
                tag = "remote_advanced_warning",
                onDismiss = { warning = false },
            )
            code != null && k == null -> app.tiviate.ui.player.ChoiceDialog(
                title = t(keys.firstOrNull { it.first == code }?.second ?: ""),
                choices = kinds.map { (kk, name) ->
                    app.tiviate.ui.player.Choice("${t(name)}: ${t(buttons.label(actionsOf(settings, kk)[code]))}", false) { kind = kk }
                },
                tag = "button_presses",
                onDismiss = { closeAll() },
            )
            code != null && k != null -> {
                val current = actionsOf(settings, k)[code]
                app.tiviate.ui.player.ChoiceDialog(
                    title = "${t(keys.firstOrNull { it.first == code }?.second ?: "")} · ${t(kinds.first { it.first == k }.second)}",
                    choices = listOf(app.tiviate.ui.player.Choice(t("Default"), current == null) { choose(code, k, null) }) +
                        buttons.ACTIONS.map { (a, l) -> app.tiviate.ui.player.Choice(t(l), current == a) { choose(code, k, a) } },
                    tag = "button_actions",
                    onDismiss = { kind = null },
                )
            }
        }
    }
}
