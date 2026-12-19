package app.tiviate.ui.library

import app.tiviate.ui.components.ListFocusRoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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

/** Recordings: the ones to come, the one running, and the finished ones to watch or delete. */
@Composable
fun RecordingsScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val recordings by remember { graph.db.recordings().observeAll() }.collectAsStateWithLifecycle(emptyList())
    val first = remember { FocusRequester() }
    LaunchedEffect(recordings.isNotEmpty()) { focusSoon(first) }

    fun play(r: RecordingEntity) {
        val path = r.path ?: return
        nav.push(Screen.VodPlayer(VodPlay(r.playlistId, "recording:${r.id}", "${r.title} · ${r.channelName}", null, File(path).toURI().toString())))
    }

    // Sedate TV (watch while recording): a recording in progress plays from its start through its growing list.
    fun playGrowing(r: RecordingEntity, list: File) =
        nav.push(Screen.VodPlayer(VodPlay(r.playlistId, "recording:${r.id}", "${r.title} · ${r.channelName}", null, list.toURI().toString(), startAtMs = 1)))

    Column(Modifier.fillMaxSize().padding(Tokens.SafeMargin).testTag("recordings_screen"), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap * 1.5f else 14.dp)) {
        Text(t("Recordings"), style = TextStyle(color = Tokens.Text, fontSize = if (Tokens.minimal) 22.sp else Tokens.TitleSize, fontWeight = if (Tokens.minimal) FontWeight.Bold else FontWeight.SemiBold))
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
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp), contentPadding = ListFocusRoom) {
            itemsIndexed(recordings, key = { _, r -> r.id }) { i, r ->
                Column(Modifier.fillMaxWidth().testTag("recording_$i"), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 3.dp else 6.dp)) {
                    Text(r.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                    val time = android.text.format.DateFormat.getMediumDateFormat(context).format(java.util.Date(r.startMs)) + " " +
                        android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(r.startMs))
                    val size = if (r.bytes > 0) "  ·  " + android.text.format.Formatter.formatShortFileSize(context, r.bytes) else ""
                    Text("${r.channelName}  ·  $time${if (r.url == null) "  ·  " + clock(r.stopMs - r.startMs) else ""}$size", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    Text(statusLabel(r), style = TextStyle(color = if (r.status == RecordingStatus.FAILED) Tokens.Danger else Tokens.Cyan, fontSize = Tokens.CaptionSize))
                    // Minimalist: the status line keeps Tokens.Gap * 2 from the buttons (the column's own gap is 3 dp).
                    Row(if (Tokens.minimal) Modifier.padding(top = Tokens.Gap * 2 - 3.dp) else Modifier, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        val firstModifier = if (i == 0) Modifier.focusRequester(first) else Modifier
                        when (r.status) {
                            RecordingStatus.DONE -> ActionButton(t("Play"), { play(r) }, firstModifier, primary = true, tag = "recording_play_$i")
                            RecordingStatus.RECORDING -> {
                                // Sedate TV: Play while it records, once its first seconds are written (r.bytes changes every few seconds).
                                val growing = if (r.url == null) remember(r.id, r.bytes) { app.tiviate.data.record.RecordingList.playable(Recordings.listRoot(context), r.id) } else null
                                growing?.let { ActionButton(t("Play"), { playGrowing(r, it) }, firstModifier, primary = true, tag = "recording_play_$i") }
                                ActionButton(if (r.url != null) t("Stop download") else t("Stop recording"), { graph.appScope.launch { Recordings.stop(context, r.id) } }, if (growing == null) firstModifier else Modifier, tag = "recording_stop_$i")
                            }
                            RecordingStatus.SCHEDULED -> ActionButton(t("Cancel"), { graph.appScope.launch { Recordings.stop(context, r.id) } }, firstModifier, tag = "recording_cancel_$i")
                        }
                        if (r.status != RecordingStatus.RECORDING) {
                            ActionButton(t("Delete"), { graph.appScope.launch { Recordings.delete(context, r.id) } }, if (r.status == RecordingStatus.DONE || r.status == RecordingStatus.SCHEDULED) Modifier else firstModifier, tag = "recording_delete_$i", danger = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun statusLabel(r: RecordingEntity): String = when (r.status) {
    RecordingStatus.SCHEDULED -> t("Scheduled")
    RecordingStatus.RECORDING -> if (r.url != null) t("● Downloading") else t("● Recording")
    RecordingStatus.DONE -> if (r.url != null) t("Downloaded") else t("Recorded")
    RecordingStatus.CANCELLED -> t("Cancelled")
    else -> r.error?.let { tf("Failed: %s", it) } ?: t("Failed")
}
