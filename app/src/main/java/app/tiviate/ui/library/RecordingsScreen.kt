package app.tiviate.ui.library

import app.tiviate.ui.components.ListFocusRoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.flow.first as kotlinFirst
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.tiviate.data.VodPlay
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.record.Recordings
import app.tiviate.data.record.RecordingsLibraryStore
import app.tiviate.data.record.RecordingsList
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.player.clock
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.launch

/**
 * Recordings: the ones to come, the one running, and the finished ones to watch or delete. Sedate TV adds an order
 * (remembered), Keep (no rule deletes it), select mode for deleting several at once (Select, or hold OK on a recording),
 * and the lines saying what automatic deletion removed ([RecordingsLibraryUi]).
 */
@Composable
fun RecordingsScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val recordings by remember { graph.db.recordings().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val first = remember { FocusRequester() }
    val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(graph.settings.latest)
    val sort = RecordingsList.Sort.parse(settings.recordingsSort)
    val shown = remember(recordings, sort) { RecordingsList.sorted(recordings, sort) }
    val wontFit = rememberWontFit(recordings) // Sedate TV (dvr-storage): booked recordings that may not fit on the box
    val library by RecordingsLibraryStore.version.collectAsStateWithLifecycle()
    val kept = remember(library) { RecordingsLibraryStore.kept(context) }
    val notices = remember(library) { RecordingsLibraryStore.notices(context) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    var confirming by remember { mutableStateOf(false) }
    // Each row's focus, so it stays on the same recording as select mode starts and ends, and after a question.
    val rowFocus = remember { HashMap<Long, FocusRequester>() }
    fun focusOf(id: Long) = rowFocus.getOrPut(id) { FocusRequester() }
    var focusTo by remember { mutableStateOf<FocusRequester?>(null) }
    var focusedId by remember { mutableStateOf<Long?>(null) }
    val deleteFocus = remember { FocusRequester() }
    val selectFocus = remember { FocusRequester() }
    LaunchedEffect(recordings.isNotEmpty()) { if (shown.isNotEmpty()) focusSoon(focusOf(shown.first().id)) else focusSoon(first) }
    LaunchedEffect(focusTo) { focusTo?.let { focusSoon(it); focusTo = null } }
    LaunchedEffect(recordings) { selected = RecordingsList.stillSelected(selected, recordings) }

    fun startSelect(r: RecordingEntity?) {
        selecting = true
        selected = if (r != null) RecordingsList.toggle(emptySet(), r) else emptySet()
        focusTo = focusOf(r?.id ?: shown.firstOrNull(RecordingsList::selectable)?.id ?: return)
    }
    fun endSelect() {
        selecting = false
        selected = emptySet()
        focusTo = (focusedId ?: shown.firstOrNull()?.id)?.let(::focusOf) ?: selectFocus
    }
    androidx.activity.compose.BackHandler(enabled = selecting && !confirming) { endSelect() }

    fun play(r: RecordingEntity) {
        val path = r.path ?: return
        nav.push(Screen.VodPlayer(VodPlay(r.playlistId, "recording:${r.id}", "${r.title} · ${r.channelName}", null, recordingUrl(path))))
    }
    // Sedate TV: why a Delete of a recording in Google Drive could not go ahead.
    var driveNote by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }

    // Sedate TV (watch while recording): a recording in progress plays from its start through its growing list.
    fun playGrowing(r: RecordingEntity, list: File) =
        nav.push(Screen.VodPlayer(VodPlay(r.playlistId, "recording:${r.id}", "${r.title} · ${r.channelName}", null, list.toURI().toString(), startAtMs = 1)))

    Column(Modifier.fillMaxSize().padding(Tokens.SafeMargin).testTag("recordings_screen"), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap * 1.5f else 14.dp)) {
        // The order and Select sit beside the title; on an upright phone they wrap under it.
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(t("Recordings"), Modifier.padding(end = 12.dp), style = TextStyle(color = Tokens.Text, fontSize = if (Tokens.minimal) 22.sp else Tokens.TitleSize, fontWeight = if (Tokens.minimal) FontWeight.Bold else FontWeight.SemiBold))
            if (recordings.isNotEmpty() && !confirming) RecordingsBar(
                sortLabel = t(sort.english),
                onSort = { graph.appScope.launch { graph.settings.update { it.copy(recordingsSort = RecordingsList.Sort.parse(it.recordingsSort).next().name) } } },
                selecting = selecting, selectedCount = selected.size,
                onSelect = { startSelect(null) },
                onSelectAll = { selected = RecordingsList.toggleAll(selected, recordings) },
                onDelete = { confirming = true },
                onCancel = { endSelect() },
                deleteFocus = deleteFocus, selectFocus = selectFocus,
            )
        }
        if (recordings.isNotEmpty()) DriveRecordingsButton()
        driveNote?.let { Text(it, Modifier.testTag("recordings_drive_note"), style = TextStyle(color = Tokens.Danger, fontSize = Tokens.CaptionSize)) }
        AutoDeletedLines(notices, System.currentTimeMillis(), context)
        if (confirming) {
            BulkDeleteConfirm(
                count = selected.size,
                onDelete = {
                    val ids = selected.toList()
                    confirming = false
                    selecting = false
                    selected = emptySet()
                    focusedId = null
                    // On the app's scope: leaving the screen must not stop the deletes halfway.
                    graph.appScope.launch {
                        ids.forEach { app.tiviate.data.record.DriveRecordings.deleteRecording(context, it) } // a recording in Drive goes to the Drive bin too
                        RecordingsLibraryStore.forgetKept(context, graph.db.recordings().observeAll().kotlinFirst().mapTo(HashSet()) { it.id })
                    }
                    focusTo = selectFocus
                },
                onCancel = { confirming = false; focusTo = deleteFocus },
            )
            return@Column
        }
        if (recordings.isEmpty()) {
            // Minimalist: the message block sits in the middle of the screen.
            val min = Tokens.minimal
            Column(
                if (min) Modifier.fillMaxWidth().weight(1f) else Modifier,
                verticalArrangement = if (min) Arrangement.spacedBy(Tokens.Gap, Alignment.CenterVertically) else Arrangement.spacedBy(14.dp),
                horizontalAlignment = if (min) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                Text(
                    t("Nothing recorded yet. In the TV guide, long-press OK on a programme and pick Record; while watching, open the options and pick Record."),
                    style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize, textAlign = if (min) TextAlign.Center else TextAlign.Unspecified),
                    modifier = if (min) Modifier.widthIn(max = 520.dp) else Modifier,
                )
                // Minimalist: 12 dp between the message and the button (the column's own gap is 6 dp).
                ActionButton(t("Back"), { nav.back() }, (if (min) Modifier.padding(top = 12.dp - Tokens.Gap) else Modifier).focusRequester(first))
                DriveRecordingsButton()
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp), contentPadding = ListFocusRoom) {
            itemsIndexed(shown, key = { _, r -> r.id }) { i, r ->
                val moving = if (ThemeState.animations) Modifier.animateItem() else Modifier
                if (selecting) {
                    SelectRow(i, r, r.id in selected, kept = r.id in kept, enabled = RecordingsList.selectable(r), modifier = moving.focusRequester(focusOf(r.id)).onFocusChanged { if (it.hasFocus) focusedId = r.id }) {
                        selected = RecordingsList.toggle(selected, r)
                    }
                    return@itemsIndexed
                }
                Column(moving.fillMaxWidth().testTag("recording_$i").onFocusChanged { if (it.hasFocus) focusedId = r.id }, verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 3.dp else 6.dp)) {
                    // Sedate box-fixes (P4): without the guide's raised "New" (recordings made before it was left out).
                    Text(app.tiviate.data.record.GuideTitle.plain(r.title), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                    val time = android.text.format.DateFormat.getMediumDateFormat(context).format(java.util.Date(r.startMs)) + " " +
                        android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(r.startMs))
                    val size = if (r.bytes > 0) "  ·  " + android.text.format.Formatter.formatShortFileSize(context, r.bytes) else ""
                    Text("${r.channelName}  ·  $time${if (r.url == null) "  ·  " + clock(r.stopMs - r.startMs) else ""}$size", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    Text(recordingWaiting(r, statusLabel(r)) + if (r.id in kept) "  ·  " + t("Kept") else "", style = TextStyle(color = if (r.status == RecordingStatus.FAILED) Tokens.Danger else Tokens.Cyan, fontSize = Tokens.CaptionSize))
                    DriveUploadLine(r, i, focused = focusedId == r.id) // Sedate TV (dvr-storage): one status line
                    if (r.status == RecordingStatus.SCHEDULED) WontFitLine(r, i, wontFit)
                    // Minimalist: the status line keeps Tokens.Gap * 2 from the buttons (the column's own gap is 3 dp).
                    Row(if (Tokens.minimal) Modifier.padding(top = Tokens.Gap * 2 - 3.dp) else Modifier, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        val firstModifier = Modifier.focusRequester(focusOf(r.id))
                        // Sedate box-fixes (P4): Play is filled (amber) on the row the focus is in only: on every row the
                        // next row's filled Play looked like the focus.
                        val lead = focusedId == r.id
                        // Holding OK (a long touch) on a recording starts select mode with it ticked.
                        val hold: (() -> Unit)? = if (RecordingsList.selectable(r)) ({ startSelect(r) }) else null
                        when (r.status) {
                            RecordingStatus.DONE -> RecordingButton(t("Play"), { play(r) }, hold, firstModifier, primary = lead, tag = "recording_play_$i")
                            RecordingStatus.RECORDING -> {
                                // Sedate TV: Play while it records, once its first seconds are written (r.bytes changes every few seconds).
                                val growing = if (r.url == null) remember(r.id, r.bytes) { app.tiviate.data.record.RecordingList.playable(Recordings.listRoot(context), r.id) } else null
                                growing?.let { ActionButton(t("Play"), { playGrowing(r, it) }, firstModifier, primary = lead, tag = "recording_play_$i") }
                                ActionButton(if (r.url != null) t("Stop download") else t("Stop recording"), { graph.appScope.launch { Recordings.stop(context, r.id) } }, if (growing == null) firstModifier else Modifier, tag = "recording_stop_$i")
                            }
                            RecordingStatus.SCHEDULED -> RecordingButton(t("Cancel"), { graph.appScope.launch { Recordings.stop(context, r.id) } }, hold, firstModifier, tag = "recording_cancel_$i")
                        }
                        // Keep: no automatic deletion rule removes it (downloads are never removed by the rules).
                        if (r.status == RecordingStatus.DONE && r.url == null) {
                            val isKept = r.id in kept
                            RecordingButton(if (isKept) t("Don't keep") else t("Keep"), { RecordingsLibraryStore.setKept(context, r.id, !isKept) }, hold, tag = "recording_keep_$i")
                        }
                        DriveUploadButton(r, i)
                        if (r.status != RecordingStatus.RECORDING) {
                            RecordingButton(t("Delete"), { graph.appScope.launch { driveNote = app.tiviate.data.record.DriveRecordings.deleteRecording(context, r.id)?.let { app.tiviate.data.record.DriveRecordings.text(it) } } }, hold, if (r.status == RecordingStatus.DONE || r.status == RecordingStatus.SCHEDULED) Modifier else firstModifier, tag = "recording_delete_$i", danger = true)
                        }
                    }
                }
            }
        }
    }
}

/** A row in select mode: one focusable line, OK ticks it. One still recording is shown but can't be ticked. */
@Composable
private fun SelectRow(i: Int, r: RecordingEntity, checked: Boolean, kept: Boolean, enabled: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    val content: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(horizontal = Tokens.RowPadH, vertical = Tokens.RowPadV), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (enabled) Tick(checked) else androidx.compose.foundation.layout.Spacer(Modifier.width(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(r.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (enabled) Tokens.Text else Tokens.TextSecondary, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                Text(statusLabel(r) + if (kept) "  ·  " + t("Kept") else "", style = TextStyle(color = if (r.status == RecordingStatus.FAILED) Tokens.Danger else Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            }
        }
    }
    if (!enabled) Box(modifier.fillMaxWidth().testTag("recording_$i")) { content() }
    else FocusSurface(onToggle, modifier.fillMaxWidth().testTag("recording_$i").semantics { this.selected = checked }, shape = Tokens.RowShape, scale = 1.01f) { content() }
}

@Composable
private fun statusLabel(r: RecordingEntity): String = when (r.status) {
    RecordingStatus.SCHEDULED -> t("Scheduled")
    RecordingStatus.RECORDING -> if (r.url != null) t("● Downloading") else t("● Recording")
    RecordingStatus.DONE -> if (r.url != null) t("Downloaded") else t("Recorded")
    RecordingStatus.CANCELLED -> t("Cancelled")
    else -> r.error?.let { tf("Failed: %s", it) } ?: t("Failed")
}
