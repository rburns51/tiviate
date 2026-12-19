package app.tiviate.ui.library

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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.tiviate.data.VodPlay
import app.tiviate.data.record.DriveFolder
import app.tiviate.data.record.DriveRecordings
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.ListFocusRoom
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.launch

/**
 * Sedate TV: the recordings in the viewer's Google Drive folder, uploaded from this box or any other box signed in to
 * the same Google account. Play streams the file from Drive (seeking asks Drive for the part it needs); Delete moves it
 * to the Drive bin.
 */
@Composable
fun DriveRecordingsScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var files by remember { mutableStateOf<List<DriveFolder.Entry>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val first = remember { FocusRequester() }
    val signedIn = DriveRecordings.signedIn(settings)

    LaunchedEffect(signedIn, reload) {
        if (!signedIn) { files = emptyList(); problem = t("Sign in to Google Drive in Settings → Recording."); return@LaunchedEffect }
        problem = null
        runCatching { DriveRecordings.folder(graph.http, settings).list() }
            .onSuccess { files = it }
            .onFailure { files = emptyList(); problem = DriveRecordings.text(it) }
    }
    LaunchedEffect(files != null) { if (files != null) focusSoon(first) }

    fun play(e: DriveFolder.Entry) {
        val id = e.url.substringAfter("/files/").substringBefore('?')
        nav.push(Screen.VodPlayer(VodPlay(0L, "recording:drive:$id", e.name.substringBeforeLast('.'), null, e.url)))
    }

    val min = Tokens.minimal
    Column(Modifier.fillMaxSize().padding(Tokens.SafeMargin).testTag("drive_recordings_screen"), verticalArrangement = Arrangement.spacedBy(if (min) Tokens.Gap * 1.5f else 14.dp)) {
        Text(t("Recordings in Google Drive"), style = TextStyle(color = Tokens.Text, fontSize = if (min) 22.sp else Tokens.TitleSize, fontWeight = if (min) FontWeight.Bold else FontWeight.SemiBold))
        note?.let { Text(it, Modifier.testTag("drive_recordings_note"), style = TextStyle(color = Tokens.Danger, fontSize = Tokens.CaptionSize)) }
        val list = files
        if (list == null || list.isEmpty()) {
            Column(
                if (min) Modifier.fillMaxWidth().weight(1f) else Modifier,
                verticalArrangement = if (min) Arrangement.spacedBy(Tokens.Gap, Alignment.CenterVertically) else Arrangement.spacedBy(14.dp),
                horizontalAlignment = if (min) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                Text(
                    when {
                        list == null -> t("Looking in your Google Drive…")
                        problem != null -> problem!!
                        else -> t("Nothing in Google Drive yet. Recordings are uploaded when they end.")
                    },
                    modifier = (if (min) Modifier.widthIn(max = 520.dp) else Modifier).testTag("drive_recordings_message"),
                    style = TextStyle(color = if (problem != null) Tokens.Danger else Tokens.TextSecondary, fontSize = Tokens.BodySize, textAlign = if (min) TextAlign.Center else TextAlign.Unspecified),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(if (min) Tokens.Gap else 10.dp)) {
                    ActionButton(t("Back"), { nav.back() }, Modifier.focusRequester(first), tag = "drive_recordings_back")
                    if (problem != null && signedIn) ActionButton(t("Try again"), { files = null; reload++ }, tag = "drive_recordings_retry")
                }
            }
            return@Column
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(if (min) Tokens.Gap else 10.dp), contentPadding = ListFocusRoom) {
            itemsIndexed(list, key = { _, e -> e.url }) { i, e ->
                Column(Modifier.fillMaxWidth().testTag("drive_recording_$i"), verticalArrangement = Arrangement.spacedBy(if (min) 3.dp else 6.dp)) {
                    Text(e.name.substringBeforeLast('.'), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                    val parts = listOfNotNull(
                        e.modifiedMs?.let {
                            android.text.format.DateFormat.getMediumDateFormat(context).format(java.util.Date(it)) + " " +
                                android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it))
                        },
                        e.bytes?.let { android.text.format.Formatter.formatShortFileSize(context, it) },
                    )
                    if (parts.isNotEmpty()) Text(parts.joinToString("  ·  "), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    Row(if (min) Modifier.padding(top = Tokens.Gap * 2 - 3.dp) else Modifier, horizontalArrangement = Arrangement.spacedBy(if (min) Tokens.Gap else 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        ActionButton(t("Play"), { play(e) }, if (i == 0) Modifier.focusRequester(first) else Modifier, primary = true, tag = "drive_recording_play_$i")
                        ActionButton(t("Delete"), {
                            scope.launch {
                                val why = DriveRecordings.deleteFile(context, e.url)
                                note = why?.let { DriveRecordings.text(it) }
                                if (why == null) {
                                    files = files?.filterNot { it.url == e.url }
                                    if (i == 0 || files.isNullOrEmpty()) focusSoon(first)
                                }
                            }
                        }, tag = "drive_recording_delete_$i", danger = true)
                    }
                }
            }
        }
    }
}
