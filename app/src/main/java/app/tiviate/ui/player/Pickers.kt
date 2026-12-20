package app.tiviate.ui.player

import app.tiviate.ui.components.ListFocusRoom
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.height
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.player.PlaybackEngine
import app.tiviate.player.PlaybackStats
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.coverWindow
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import app.tiviate.ui.t

data class Choice(val label: String, val selected: Boolean, val onClick: () -> Unit)

/** An on/off row under the choices, e.g. "Use this language for all channels". */
data class ToggleChoice(val label: String, val checked: Boolean, val onToggle: (Boolean) -> Unit)

/** A list of choices with the current one ticked, and an optional "for all channels" switch. */
@Composable
fun ChoiceDialog(
    title: String, choices: List<Choice>, toggle: ToggleChoice? = null, empty: String? = null, tag: String = "choice_dialog",
    /** A few words under the title (a warning, say). */
    message: String? = null,
    /** Phones: a tap above the sheet or dragging it down closes it (Back is the owner's, as on TV). */
    onDismiss: (() -> Unit)? = null,
    /** Minimalist: a thin line above this choice, between two kinds of choices (multi-view: actions, then channels). */
    dividerBefore: Int = -1,
    /**
     * Sedate TV (ui-fix): a few actions in a short fixed section above the list (multi-view: Layout, Make main picture,
     * Empty this tile). They never scroll away; one Up from the ticked row reaches them, and Down comes back to it.
     */
    pinned: List<Choice> = emptyList(),
) {
    val first = remember { FocusRequester() }
    val ticked = choices.indexOfFirst { it.selected }
    // Nothing ticked: the first row (an empty multi-view tile: OK picks the first channel); the first action only while
    // the list is still empty.
    val startPinned = pinned.isNotEmpty() && choices.isEmpty()
    val start = ticked.coerceAtLeast(0)
    val tickedRow = remember { FocusRequester() }
    val lastPinned = remember { FocusRequester() }
    // Up from the ticked row goes to the actions until the viewer moves in the list (then Up is the row above, as always).
    var upToActions by remember { mutableStateOf(true) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Focus once the choices are there (multi-view's channels load after the list opens, GitHub #38; an "Empty" row
    // can be there before them), with the ticked row scrolled into the list first: a row far down isn't composed.
    LaunchedEffect(choices.size, start) {
        // Nothing to choose: the switch takes the remote, not the screen behind the dialog (Reddit, 5 Dec 2026).
        if (choices.isEmpty() && pinned.isEmpty()) { if (toggle != null) focusSoon(first); return@LaunchedEffect }
        listState.scrollToItem((start - 2).coerceAtLeast(0))
        focusSoon(first)
    }
    val body: @Composable (Modifier) -> Unit = { listModifier ->
            Text(title, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            message?.let { Text(it, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize)) }
            if (pinned.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 6.dp)) {
                pinned.forEachIndexed { i, c ->
                    val last = i == pinned.lastIndex
                    ChoiceRow(
                        c.label, false,
                        Modifier
                            .then(if (startPinned && i == 0) Modifier.focusRequester(first) else Modifier)
                            .then(if (last) Modifier.focusRequester(lastPinned) else Modifier)
                            .then(
                                if (!last || startPinned || choices.isEmpty()) Modifier
                                else Modifier.onPreviewKeyEvent { e ->
                                    // Down from the actions: back to the ticked row, where the list still is.
                                    if (upToActions && e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown) runCatching { tickedRow.requestFocus() }.isSuccess else false
                                },
                            )
                            .testTag("choice_${c.label}"),
                        c.onClick,
                    )
                }
            }
            if (pinned.isNotEmpty() && choices.isNotEmpty()) Box(Modifier.fillMaxWidth().padding(start = Tokens.RowPadH).height(1.dp).background(Tokens.Outline).testTag("choice_pinned_line"))
            if (choices.isEmpty() && empty != null) Text(empty, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            LazyColumn(listModifier, state = listState, verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 6.dp), contentPadding = ListFocusRoom) {
                itemsIndexed(choices, key = { i, c -> "$i-${c.label}" }) { i, c ->
                    val divider = Tokens.minimal && i > 0 && i == dividerBefore
                    val isTicked = i == ticked
                    ChoiceRow(
                        c.label, c.selected,
                        (if (divider) Modifier.drawBehind { drawLine(Tokens.Outline, androidx.compose.ui.geometry.Offset(Tokens.RowPadH.toPx(), 0f), androidx.compose.ui.geometry.Offset(size.width, 0f), 1.dp.toPx()) }.padding(top = 6.dp) else Modifier)
                            .then(if (i == start && !startPinned) Modifier.focusRequester(first) else Modifier)
                            .then(
                                if (pinned.isEmpty()) Modifier
                                else if (isTicked) Modifier.focusRequester(tickedRow).onPreviewKeyEvent { e ->
                                    if (upToActions && e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp) runCatching { lastPinned.requestFocus() }.isSuccess else false
                                }
                                // Another row took the focus: the viewer moves in the list now.
                                else Modifier.onFocusChanged { if (it.isFocused) upToActions = false },
                            )
                            .testTag("choice_${c.label}"),
                        c.onClick,
                    )
                }
            }
            toggle?.let { t ->
                var checked by remember(t.checked) { mutableStateOf(t.checked) }
                FocusSurface(
                    onClick = { checked = !checked; t.onToggle(checked) },
                    // Minimalist: a plain row like the choices, under a thin line (no filled panel) that starts at the text.
                    modifier = Modifier.fillMaxWidth()
                        .then(if (Tokens.minimal) Modifier.drawBehind { drawLine(Tokens.Outline, androidx.compose.ui.geometry.Offset(Tokens.RowPadH.toPx(), 0f), androidx.compose.ui.geometry.Offset(size.width, 0f), 1.dp.toPx()) } else Modifier)
                        .padding(top = 6.dp).then(if (choices.isEmpty()) Modifier.focusRequester(first) else Modifier).testTag("picker_toggle"),
                    container = if (Tokens.minimal) androidx.compose.ui.graphics.Color.Transparent else Tokens.Raised,
                    scale = 1.02f,
                    shape = if (Tokens.minimal) Tokens.RowShape else Tokens.Shape,
                ) {
                    Row(Modifier.fillMaxWidth().then(minimalRow()), verticalAlignment = Alignment.CenterVertically) {
                        Text(t.label, modifier = Modifier.weight(1f), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                        Text(if (checked) t("On") else t("Off"), style = TextStyle(color = if (checked) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                    }
                }
            }
    }
    if (app.tiviate.ui.components.usesBottomSheets()) {
        app.tiviate.ui.components.BottomSheet(onDismiss, tag) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp)) { body(Modifier.weight(1f, fill = false)) }
        }
        return
    }
    // A slow TV's screen behind can take the focus after the dialog asked for it, leaving nothing highlighted and the
    // remote stuck (GitHub #67, the crash question over the guide): for its first seconds the dialog takes it back.
    var holdsFocus by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        repeat(20) {
            delay(250)
            if (!holdsFocus && (choices.isNotEmpty() || toggle != null)) runCatching { first.requestFocus() }
        }
    }
    // Minimalist: the scrim covers the whole screen also when the dialog opens from a pane (Settings), and the list is
    // centred on the screen, inside its safe area.
    Box(Modifier.fillMaxSize().then(if (Tokens.minimal) Modifier.coverWindow() else Modifier).background(Tokens.ScrimSoft).testTag(tag), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(560.dp).background(Tokens.Surface, Tokens.Shape).padding(if (Tokens.minimal) 16.dp else 24.dp)
                .onFocusChanged { holdsFocus = it.hasFocus }
                // The arrows stay in the list (Reddit: Left took the focus out, onto the screen behind); OK and Back close it.
                .focusProperties {
                    onExit = {
                        if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Left || requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Right ||
                            requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Up || requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Down
                        ) cancelFocusChange()
                    }
                }
                .focusGroup(),
            verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp),
        ) {
            body(Modifier.heightIn(max = 420.dp))
        }
    }
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val minimal = Tokens.minimal
    FocusSurface(onClick = onClick, modifier = modifier.fillMaxWidth(), scale = 1.02f, shape = if (minimal) Tokens.RowShape else Tokens.Shape) {
        Row(Modifier.fillMaxWidth().then(minimalRow()), verticalAlignment = Alignment.CenterVertically) {
            // Minimalist: the chosen one also reads in the accent colour, beside its tick.
            Text(label, modifier = Modifier.weight(1f), style = TextStyle(color = if (minimal && selected) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize))
            if (selected) Text("✓", style = TextStyle(color = Tokens.Cyan, fontSize = if (minimal) Tokens.BodySize else Tokens.HeadingSize, fontWeight = FontWeight.Bold))
        }
    }
}

/**
 * A list row's inner padding. Classic: 16 × 12 as before. Minimalist: the compact Tokens row (40 dp on TV; at least
 * 48 dp on phones and tablets so it stays easy to tap).
 */
@Composable
internal fun minimalRow(classicH: androidx.compose.ui.unit.Dp = 16.dp, classicV: androidx.compose.ui.unit.Dp = 12.dp): Modifier =
    if (!Tokens.minimal) Modifier.padding(horizontal = classicH, vertical = classicV)
    else Modifier
        .heightIn(min = if (app.tiviate.ui.LocalFormFactor.current == app.tiviate.ui.FormFactor.TV) Tokens.RowMinHeight else 48.dp)
        .padding(horizontal = Tokens.RowPadH, vertical = Tokens.RowPadV)

/** Live numbers about the stream, top left; refreshed once a second while shown. */
@Composable
fun StatsOverlay(engine: PlaybackEngine) {
    var stats by remember { mutableStateOf(engine.stats()) }
    LaunchedEffect(engine) {
        while (true) {
            delay(1_000)
            stats = engine.stats()
        }
    }
    Box(Modifier.fillMaxSize().padding(Tokens.SafeMargin), contentAlignment = Alignment.TopStart) {
        Column(Modifier.background(Tokens.Scrim, Tokens.Shape).padding(if (Tokens.minimal) 12.dp else 16.dp).testTag("stats_overlay"), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 4.dp)) {
            statsLines(stats).forEach { (k, v) ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(k, modifier = Modifier.width(120.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    Text(v, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
                }
            }
        }
    }
}

fun statsLines(s: PlaybackStats): List<Pair<String, String>> = buildList {
    add(t("Video") to listOfNotNull(
        s.videoCodec,
        "${s.width} × ${s.height}".takeIf { s.width > 0 },
        s.frameRate?.let { "%.2f fps".format(it) },
        s.videoBitrate?.let { "%.1f Mbps".format(it / 1_000_000f) },
    ).joinToString(" · ").ifEmpty { "—" })
    add(t("Audio") to listOfNotNull(
        s.audioCodec,
        when (s.audioChannels) { 0 -> null; 1 -> "mono"; 2 -> "stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "${s.audioChannels} ch" },
        s.sampleRate.takeIf { it > 0 }?.let { "${it / 1000} kHz" },
    ).joinToString(" · ").ifEmpty { "—" })
    add(t("Buffer") to "%.1f s".format(s.bufferedMs / 1000f))
    add(t("Dropped") to "${s.droppedFrames} frames")
    s.decoder?.let { add(t("Decoder") to it) } // Sedate reddit-fixes (B1)
    add(t("Connection") to if (s.bandwidthKbps > 0) "%.1f Mbps".format(s.bandwidthKbps / 1000f) else "—")
}
