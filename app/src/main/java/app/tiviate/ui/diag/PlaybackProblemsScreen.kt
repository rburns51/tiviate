package app.tiviate.ui.diag

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.tiviate.diag.ChannelDecoders
import app.tiviate.diag.PlaybackDiag
import app.tiviate.diag.PlaybackRecord
import app.tiviate.diag.ProblemRules
import app.tiviate.diag.RecordSummary
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ListFocusRoom
import app.tiviate.ui.components.rowCentre
import app.tiviate.ui.minimalTouchTarget
import app.tiviate.ui.organise.DialogFrame
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Sedate TV (playback-diag): "Recent Playback Problems". The flagged playback records, newest first, with the one plain
 * reason and the key numbers; "Show All Playback" lists every record. OK on a row shows the whole record, with "Test This
 * Channel". The decoders chosen for channels are listed at the end (OK removes one). D-pad first; works by touch too.
 */
@Composable
fun PlaybackProblemsScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val records by (PlaybackDiag.store?.records ?: remember { MutableStateFlow(emptyList()) }).collectAsState()
    val chosen by ChannelDecoders.entries.collectAsState()
    var showAll by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<PlaybackRecord?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    val now = remember(records) { System.currentTimeMillis() }
    val summary = remember(records, now) { RecordSummary.of(records, now) }
    val shown = remember(records, showAll) { if (showAll) records else records.filter { ProblemRules.classify(it) != null } }
    LaunchedEffect(Unit) { focusSoon(first) }
    BackHandler { when { open != null -> open = null; confirmClear -> confirmClear = false; else -> nav.back() } }

    Box(Modifier.fillMaxSize().background(Tokens.Background).testTag("playback_problems")) {
        Column(Modifier.fillMaxSize().padding(Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
            Text(t(DiagCopy.PROBLEMS_TITLE), style = TextStyle(color = Tokens.Text, fontSize = if (Tokens.minimal) 22.sp else Tokens.TitleSize, fontWeight = if (Tokens.minimal) FontWeight.Bold else FontWeight.SemiBold))
            Text(
                summary.medianFirstPictureMs?.let { tf(DiagCopy.SUMMARY, summary.starts, seconds(it), summary.problems) } ?: tf(DiagCopy.SUMMARY_NO_PICTURE, summary.starts, summary.problems),
                Modifier.testTag("problems_summary"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize),
            )
            Text(note ?: t(DiagCopy.RECORDS_NOTE), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
                ActionButton(if (showAll) t(DiagCopy.SHOW_PROBLEMS) else t(DiagCopy.SHOW_ALL), { showAll = !showAll }, tag = "problems_toggle", modifier = Modifier.focusRequester(first).minimalTouchTarget())
                ActionButton(t(DiagCopy.CLEAR_RECORDS), { confirmClear = true }, tag = "problems_clear", danger = true, modifier = Modifier.minimalTouchTarget())
            }
            val list = rememberLazyListState()
            LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = ListFocusRoom) {
                if (shown.isEmpty()) item {
                    Text(if (showAll || records.isEmpty()) t(DiagCopy.NO_RECORDS) else t(DiagCopy.NO_PROBLEMS), Modifier.padding(vertical = 12.dp).testTag("problems_empty"),
                        style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                }
                items(shown, key = { it.key }) { r -> RecordRow(r, context) { open = r } }
                if (chosen.isNotEmpty()) {
                    item {
                        Column(Modifier.padding(top = 16.dp)) {
                            Text(t(DiagCopy.CHOSEN_DECODERS), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.Bold))
                            Text(t(DiagCopy.CHOICE_HELP), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                        }
                    }
                    items(chosen, key = { "decoder|${it.playlistId}|${it.stableKey}" }) { e ->
                        ListRow(
                            title = e.name.ifBlank { e.stableKey }, value = t(DiagCopy.choiceName(e.choice)), lines = emptyList(), tag = "problems_decoder_${e.stableKey}",
                        ) { ChannelDecoders.forget(e.playlistId, e.stableKey); note = t(DiagCopy.CHOICE_REMOVED) }
                    }
                }
            }
        }
        open?.let { r ->
            RecordDialog(r, context, onTest = if (r.playlistId != null && r.channelKey != null) {
                {
                    val pl = r.playlistId
                    val key = r.channelKey
                    open = null
                    scope.launch { graph.channels.byKey(pl, key)?.let { openChannelTest(nav, graph, it) } ?: run { note = t(DiagCopy.R_NO_CHANNEL) } }
                }
            } else null, onClose = { open = null })
        }
        if (confirmClear) {
            DialogFrame(t(DiagCopy.CLEAR_RECORDS), "problems_clear_dialog", onDismiss = { confirmClear = false }) {
                Text(t(DiagCopy.CLEAR_CONFIRM), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                val ok = remember { FocusRequester() }
                LaunchedEffect(Unit) { focusSoon(ok) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ActionButton(t(DiagCopy.CANCEL), { confirmClear = false }, tag = "problems_clear_cancel", modifier = Modifier.focusRequester(ok).minimalTouchTarget())
                    ActionButton(t(DiagCopy.CLEAR), { PlaybackDiag.clear(); confirmClear = false; scope.launch { focusSoon(first) } }, tag = "problems_clear_ok", danger = true, modifier = Modifier.minimalTouchTarget())
                }
            }
        }
    }
}

@Composable
private fun RecordRow(r: PlaybackRecord, context: android.content.Context, onClick: () -> Unit) {
    val problem = ProblemRules.classify(r)
    val reason = problem?.let { tf(it.template, *it.args.toTypedArray()) } ?: endedText(r)
    val numbers = listOfNotNull(
        r.firstPictureMs?.let { tf(DiagCopy.ROW_FIRST_PICTURE, seconds(it)) } ?: t(DiagCopy.ROW_NO_PICTURE).takeIf { !r.audioOnly },
        r.droppedFrames.takeIf { it > 0 }?.let { tf(DiagCopy.ROW_DROPPED, it) },
        r.rebuffers.takeIf { it > 0 }?.let { if (it == 1) t(DiagCopy.ROW_PAUSE_ONE) else tf(DiagCopy.ROW_PAUSES, it) },
        r.decoder?.let { decoderText(r) },
    ).joinToString(" · ")
    ListRow(title(r) + "  ·  " + whenText(context, r.atMs), null, listOf(reason, numbers), "problems_row_${r.atMs}", flagged = problem != null, onClick = onClick)
}

@Composable
private fun ListRow(title: String, value: String?, lines: List<String>, tag: String, flagged: Boolean = false, onClick: () -> Unit) {
    FocusSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = if (app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV) 48.dp else Tokens.RowMinHeight).testTag(tag),
        container = if (Tokens.minimal) Color.Transparent else Tokens.Surface,
        shape = if (Tokens.minimal) Tokens.SmallShape else Tokens.Shape,
        scale = 1.01f,
    ) {
        Row(rowCentre().fillMaxWidth().padding(horizontal = if (Tokens.minimal) Tokens.RowPadH else 16.dp, vertical = if (Tokens.minimal) Tokens.RowPadV else 10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                lines.filter { it.isNotBlank() }.forEachIndexed { i, line ->
                    Text(line, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (i == 0 && flagged) Tokens.Danger else Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                }
            }
            value?.let { Text(it, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold)) }
        }
    }
}

/** The whole record, with "Test This Channel" for a channel. */
@Composable
private fun RecordDialog(r: PlaybackRecord, context: android.content.Context, onTest: (() -> Unit)?, onClose: () -> Unit) {
    DialogFrame(t(DiagCopy.PLAYBACK_RECORD), "problems_record", width = 760, onDismiss = onClose) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { focusSoon(first) }
        Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            recordLines(r, context).forEach { (label, value) ->
                Row(Modifier.fillMaxWidth()) {
                    Text(label, Modifier.weight(0.3f), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    Text(value, Modifier.weight(0.7f), style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onTest != null) ActionButton(t(DiagCopy.TEST_THIS_CHANNEL), onTest, tag = "problems_record_test", modifier = Modifier.focusRequester(first).minimalTouchTarget())
            ActionButton(t(DiagCopy.DONE), onClose, tag = "problems_record_done", modifier = (if (onTest == null) Modifier.focusRequester(first) else Modifier).minimalTouchTarget())
        }
    }
}

/** Label and value for each part of a record. */
private fun recordLines(r: PlaybackRecord, context: android.content.Context): List<Pair<String, String>> {
    val nk = t(DiagCopy.NOT_KNOWN)
    fun ms(v: Long?) = v?.let { seconds(it) } ?: nk
    return listOfNotNull(
        t(DiagCopy.L_TIME) to whenText(context, r.atMs),
        t(DiagCopy.L_WHAT) to listOfNotNull(title(r), t(DiagCopy.kind(r.kind)), r.tile?.let { tf(DiagCopy.TILE, it) }, t(DiagCopy.CATCH_UP).takeIf { r.catchUp && r.kind != PlaybackRecord.Kind.CATCH_UP }).distinct().joinToString(" · "),
        t(DiagCopy.L_LINK) to (r.scheme?.let { s -> r.linkTag?.let { tf(DiagCopy.LINK_TEXT, s, it) } ?: s } ?: nk),
        t(DiagCopy.L_FORMAT) to listOfNotNull(r.container, r.videoCodec, r.audioCodec).joinToString(" · ").ifEmpty { nk },
        t(DiagCopy.L_PICTURE) to listOfNotNull(
            if (r.width != null && r.height != null) "${r.width} × ${r.height}" else null,
            r.frameRate?.let { "%.2f fps".format(java.util.Locale.ROOT, it) },
            when (r.interlaced) { true -> t(DiagCopy.INTERLACED); false -> t(DiagCopy.PROGRESSIVE); null -> t(DiagCopy.SCAN_UNKNOWN) },
        ).joinToString(" · "),
        t(DiagCopy.L_BITRATE) to (r.bitrateKbps?.let { tf(if (r.bitrateMeasured) DiagCopy.MEASURED else DiagCopy.DECLARED, it) } ?: nk),
        t(DiagCopy.L_DECODER) to (r.decoder?.let { listOfNotNull(decoderText(r), r.decoderReason?.let { t(DiagCopy.reason(it)) }, t(DiagCopy.FELL_BACK).takeIf { r.fellBack }).joinToString(" · ") } ?: nk),
        t(DiagCopy.L_SETTINGS) to listOfNotNull(
            t(if (r.tunnelling) DiagCopy.TUNNELING_ON else DiagCopy.TUNNELING_OFF),
            r.frameRateMatch?.let { m -> tf(DiagCopy.MATCH, app.tiviate.data.RefreshRateMatch.entries.firstOrNull { it.name == m }?.let { t(it.english) } ?: m) },
            t(if (r.rewind) DiagCopy.REWIND_ON else DiagCopy.REWIND_OFF),
        ).joinToString(" · "),
        t(DiagCopy.L_START) to tf(DiagCopy.START_TEXT, ms(r.firstDataMs), ms(r.firstPictureMs), ms(r.firstSoundMs), ms(r.bufferedAtPictureMs)),
        t(DiagCopy.L_DURING) to tf(DiagCopy.DURING_TEXT, r.droppedFrames, r.droppedFrames + r.renderedFrames, r.rebuffers, seconds(r.rebufferMs), r.reconnects) +
            (r.reconnectReasons?.let { "\n" + tf(DiagCopy.RECONNECT_WHY, it) } ?: ""),
        t(DiagCopy.L_ENDED) to tf(DiagCopy.PLAYED_FOR, endedText(r), seconds(r.playedMs)) + (r.errorText?.let { "\n$it" } ?: ""),
        ProblemRules.classify(r)?.let { t(DiagCopy.L_PROBLEM) to tf(it.template, *it.args.toTypedArray()) },
    )
}

private fun title(r: PlaybackRecord): String =
    r.channel?.let { name -> r.number?.let { "$it  $name" } ?: name } ?: t(DiagCopy.kind(r.kind))

private fun endedText(r: PlaybackRecord): String =
    if (r.firstPictureMs == null && r.firstSoundMs == null && r.ended != PlaybackRecord.Ended.ERROR) t(DiagCopy.NEVER_STARTED) + " · " + t(DiagCopy.ended(r.ended))
    else t(DiagCopy.ended(r.ended))

private fun decoderText(r: PlaybackRecord): String =
    r.decoder.orEmpty() + when (r.hardware) { true -> " (" + t(DiagCopy.HARDWARE) + ")"; false -> " (" + t(DiagCopy.SOFTWARE) + ")"; null -> "" }

internal fun seconds(ms: Long): String = tf(DiagCopy.SECONDS, ms / 1000.0)

private fun whenText(context: android.content.Context, atMs: Long): String =
    android.text.format.DateUtils.formatDateTime(context, atMs,
        android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_ABBREV_MONTH)
