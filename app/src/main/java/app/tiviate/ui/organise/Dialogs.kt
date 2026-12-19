package app.tiviate.ui.organise

import app.tiviate.ui.minimalTouchTarget
import app.tiviate.ui.components.ListFocusRoom
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.data.GuideChoice
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.CustomGroupEntity
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.player.tryFocus
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.tiviate.ui.t
import app.tiviate.ui.tf

@Composable
fun DialogFrame(title: String, tag: String, width: Int = 620, onDismiss: (() -> Unit)? = null, content: @Composable () -> Unit) {
    if (app.tiviate.ui.components.usesBottomSheets()) {
        app.tiviate.ui.components.BottomSheet(onDismiss, tag) {
            Column(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 12.dp)) {
                Text(title, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
                content()
            }
        }
        return
    }
    Box(Modifier.fillMaxSize().background(Tokens.ScrimSoft).testTag(tag), contentAlignment = Alignment.Center) {
        Column(Modifier.width(width.dp).background(Tokens.Surface, Tokens.Shape).padding(if (Tokens.minimal) 16.dp else 24.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 12.dp)) {
            Text(title, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            content()
        }
    }
}

/** A name to type (rename a channel or group, create a group). */
@Composable
fun TextInputDialog(title: String, label: String, initial: String, onSave: (String) -> Unit, onCancel: () -> Unit, tag: String = "text_dialog") {
    var value by remember { mutableStateOf(initial) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }
    // Back cancels (on a TV it went to the screen behind and left it, the dialog still open).
    androidx.activity.compose.BackHandler(onBack = onCancel)
    DialogFrame(title, tag, onDismiss = onCancel) {
        TvTextField(label, value, { value = it }, Modifier.focusRequester(first), tag = "${tag}_field")
        Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
            ActionButton(t("Save"), { onSave(value) }, primary = true, tag = "${tag}_save", modifier = Modifier.minimalTouchTarget())
            ActionButton(t("Cancel"), onCancel, modifier = Modifier.minimalTouchTarget())
        }
    }
}

/** Pick the guide channel for [channel] by hand, or go back to automatic matching. */
@Composable
fun AssignGuideDialog(channel: ChannelEntity, onDismiss: (() -> Unit)? = null, onDone: () -> Unit) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(channel.name) }
    var choices by remember { mutableStateOf<List<GuideChoice>>(emptyList()) }
    val first = remember { FocusRequester() }
    // What's on now on each guide channel, to tell look-alikes apart (an imd-tv idea).
    var onNow by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(query) {
        delay(250)
        choices = graph.channels.guideChannels(channel.playlistId, query)
        onNow = graph.channels.nowNext(choices.map { it.ref }).mapNotNull { (ref, nn) -> nn.now?.title?.let { ref to it } }.toMap()
    }
    LaunchedEffect(Unit) { focusSoon(first) }
    DialogFrame(tf("Guide for %s", channel.name), "assign_guide_dialog", width = 760, onDismiss = onDismiss) {
        TvTextField(t("Search the guide"), query, { query = it }, Modifier.focusRequester(first), tag = "assign_guide_search")
        LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 4.dp), contentPadding = ListFocusRoom) {
            item(key = "auto") {
                Row(t("Automatic (match by name)"), channel.epgOverride == null) {
                    scope.launch { graph.channels.assignGuide(channel, null); onDone() }
                }
            }
            item(key = "none") {
                Row(t("No guide"), channel.epgOverride == app.tiviate.data.sync.EpgLinker.NO_GUIDE) {
                    scope.launch { graph.channels.noGuide(channel); onDone() }
                }
            }
            items(choices, key = { it.ref }) { c ->
                Row(listOfNotNull(c.name, onNow[c.ref]?.let { tf("Now: %s", it) }, c.xmltvId, c.sourceName).joinToString("  ·  "), c.ref == channel.epgRef) {
                    scope.launch { graph.channels.assignGuide(channel, c.ref); onDone() }
                }
            }
        }
        if (choices.isEmpty()) Text(t("Nothing in the guide matches."), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
    }
}

/** Add channels to one of the viewer's own groups, or make a new one. */
@Composable
fun AddToGroupDialog(playlistId: Long, keys: List<String>, onDismiss: (() -> Unit)? = null, onDone: (String?) -> Unit) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val groups by graph.channels.customGroups(playlistId).collectAsState(initial = emptyList<CustomGroupEntity>())
    var creating by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }
    // Back from "New group": the list is shown again with nothing focused; New group… takes the focus back.
    var backFromNew by remember { mutableStateOf(false) }
    LaunchedEffect(backFromNew) {
        if (!backFromNew) return@LaunchedEffect
        repeat(60) { if (first.tryFocus()) { backFromNew = false; return@LaunchedEffect }; kotlinx.coroutines.delay(16) }
        backFromNew = false
    }
    if (creating) {
        TextInputDialog(t("New group"), t("Group name"), "", onSave = { name ->
            scope.launch {
                val id = graph.channels.createCustomGroup(playlistId, name)
                if (id != null) graph.channels.addToCustomGroup(id, keys)
                onDone(name.trim().takeIf { id != null })
            }
        }, onCancel = { creating = false; backFromNew = true }, tag = "new_group_dialog")
        return
    }
    DialogFrame(t("Add to group"), "add_to_group_dialog", onDismiss = onDismiss) {
        LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 4.dp), contentPadding = ListFocusRoom) {
            item(key = "new") { Row(t("New group…"), false, Modifier.focusRequester(first)) { creating = true } }
            items(groups, key = { it.id }) { g ->
                Row(g.name, false) { scope.launch { graph.channels.addToCustomGroup(g.id, keys); onDone(g.name) } }
            }
        }
    }
}

@Composable
private fun Row(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    // Minimalist: a compact square-ish row (48 dp on touch screens); the current choice in accent text with its tick.
    val minimal = Tokens.minimal
    val touch = app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV
    FocusSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().then(if (minimal) Modifier.heightIn(min = if (touch) 48.dp else Tokens.RowMinHeight) else Modifier).testTag("row_$label"),
        shape = if (minimal) Tokens.RowShape else Tokens.Shape, scale = 1.02f,
    ) {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().then(if (minimal) Modifier.align(Alignment.CenterStart) else Modifier).padding(horizontal = if (minimal) Tokens.RowPadH else 16.dp, vertical = if (minimal) Tokens.RowPadV else 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (minimal && selected) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize))
            if (selected) Text("✓", style = TextStyle(color = Tokens.Cyan, fontSize = if (minimal) Tokens.BodySize else Tokens.HeadingSize, fontWeight = FontWeight.Bold))
        }
    }
}
