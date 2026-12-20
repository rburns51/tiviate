package app.tiviate.ui.diag

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import app.tiviate.diag.ChannelDecoders
import app.tiviate.diag.DecoderVerdict
import app.tiviate.diag.DecoderVerdict.Kind
import app.tiviate.diag.DecoderVerdict.Path
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.minimalTouchTarget
import app.tiviate.ui.organise.DialogFrame
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.launch

/**
 * Sedate TV (playback-diag): "Test This Channel" on screen: the picture being tested, which run is playing, then a short
 * table and the verdict, with "Use the Best Decoder for This Channel" and, where "Prefer software video decoder" covers
 * it, "Use It for All Channels". Back stops the test at any moment and puts back what played before.
 */
@OptIn(UnstableApi::class)
@Composable
fun ChannelTestScreen(playlistId: Long, stableKey: String) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    // The test opened by openChannelTest; a screen recreated without one (it cannot know what played) starts its own.
    val tester by produceState(ChannelTests.current?.takeIf { it.channel.playlistId == playlistId && it.channel.stableKey == stableKey }, playlistId, stableKey) {
        if (value == null) value = graph.channels.byKey(playlistId, stableKey)?.let { ChannelTester(graph, it, null).also { t -> ChannelTests.current = t } }
    }
    val leave: () -> Unit = {
        val current = tester
        if (current != null) current.leave { if (ChannelTests.current === current) ChannelTests.current = null; nav.back() } else nav.back()
    }
    BackHandler { leave() }
    val test = tester ?: run {
        Box(Modifier.fillMaxSize().background(Tokens.Background))
        return
    }
    LaunchedEffect(test) { test.start() }
    // Left without Back (the app left the screen): the test's connection still goes.
    DisposableEffect(test) { onDispose { test.leave { } } }
    val state by test.state.collectAsState()
    val player by test.player.collectAsState()
    var confirmAll by remember { mutableStateOf<Boolean?>(null) }
    var saved by remember { mutableStateOf<String?>(null) }
    val firstButton = remember { FocusRequester() }
    val phone = LocalFormFactor.current == FormFactor.PHONE
    val finished = state.phase == ChannelTester.Phase.DONE || state.phase == ChannelTester.Phase.REFUSED
    LaunchedEffect(finished) { focusSoon(firstButton) }

    Box(Modifier.fillMaxSize().background(Tokens.Background).testTag("channel_test")) {
        Column(Modifier.fillMaxSize().padding(Tokens.SafeMargin).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
            Text(t(DiagCopy.TEST_THIS_CHANNEL), style = TextStyle(color = Tokens.Text, fontSize = if (Tokens.minimal) 22.sp else Tokens.TitleSize, fontWeight = if (Tokens.minimal) FontWeight.Bold else FontWeight.SemiBold))
            Text("${test.channel.number}  ${test.channel.name}", Modifier.testTag("channel_test_name"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            Text(t(DiagCopy.TEST_INTRO), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            // The picture under test (its own player, without sound).
            Box(Modifier.then(if (phone) Modifier.fillMaxWidth() else Modifier.width(400.dp)).aspectRatio(16f / 9f).background(androidx.compose.ui.graphics.Color.Black, Tokens.SmallShape)) {
                player?.let { p ->
                    AndroidView(
                        factory = { PlayerView(it).apply { useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; setShutterBackgroundColor(android.graphics.Color.BLACK) } },
                        update = { it.player = p }, onRelease = { it.player = null }, modifier = Modifier.fillMaxSize(),
                    )
                }
                if (!finished && state.phase != ChannelTester.Phase.STOPPED) app.tiviate.ui.components.Spinner(28.dp, Modifier.align(Alignment.Center))
            }
            Text(statusText(state), Modifier.testTag("channel_test_status"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
            if (state.runs.isNotEmpty() || state.skipped.isNotEmpty()) ResultTable(state)
            val verdict = state.verdict
            if (verdict != null) {
                Text(verdictText(verdict), Modifier.testTag("channel_test_verdict"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                if (state.runs.any { it.run.path == Path.HARDWARE_TUNNELED }) Text(t(DiagCopy.TUNNEL_NOTE), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            }
            saved?.let { Text(it, Modifier.testTag("channel_test_saved"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize)) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val best = verdict?.best?.takeIf { verdict.kind == Kind.BEST && it != Path.HARDWARE_TUNNELED }
                var focusGiven = false
                fun Modifier.firstFocus(): Modifier = if (focusGiven) this else { focusGiven = true; focusRequester(firstButton) }
                if (best != null && saved == null) ActionButton(t(DiagCopy.USE_BEST), {
                    ChannelDecoders.set(test.channel.playlistId, test.channel.stableKey, test.channel.name, if (best == Path.SOFTWARE) ChannelDecoders.Choice.SOFTWARE else ChannelDecoders.Choice.HARDWARE)
                    saved = tf(DiagCopy.SAVED_CHANNEL, t(DiagCopy.path(best)).lowercase())
                }, primary = true, tag = "channel_test_use_best", modifier = Modifier.firstFocus().minimalTouchTarget())
                // "For all channels" only where the existing setting covers it: it turns Prefer software video decoder on or off.
                val forAll = verdict?.best?.takeIf { (verdict.kind == Kind.BEST || verdict.kind == Kind.ALREADY_BEST) && it != Path.HARDWARE_TUNNELED }
                if (forAll != null && (forAll == Path.SOFTWARE) != graph.settings.latest.preferSoftwareDecoder) {
                    ActionButton(t(DiagCopy.USE_FOR_ALL), { confirmAll = forAll == Path.SOFTWARE }, tag = "channel_test_use_all", modifier = Modifier.firstFocus().minimalTouchTarget())
                }
                if (finished || state.phase == ChannelTester.Phase.STOPPED) ActionButton(t(DiagCopy.TEST_AGAIN), { saved = null; test.start() }, tag = "channel_test_again", modifier = Modifier.firstFocus().minimalTouchTarget())
                ActionButton(t(DiagCopy.DONE), { leave() }, tag = "channel_test_done", modifier = Modifier.firstFocus().minimalTouchTarget())
            }
        }
        confirmAll?.let { software ->
            DialogFrame(t(DiagCopy.USE_FOR_ALL), "channel_test_all_dialog", onDismiss = { confirmAll = null }) {
                Text(t(if (software) DiagCopy.ALL_CONFIRM_SOFTWARE else DiagCopy.ALL_CONFIRM_HARDWARE), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                val cancel = remember { FocusRequester() }
                LaunchedEffect(Unit) { focusSoon(cancel) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ActionButton(t(DiagCopy.CANCEL), { confirmAll = null }, tag = "channel_test_all_cancel", modifier = Modifier.focusRequester(cancel).minimalTouchTarget())
                    ActionButton(t(DiagCopy.USE_FOR_ALL), {
                        scope.launch { graph.settings.update { it.copy(preferSoftwareDecoder = software) } }
                        confirmAll = null
                        saved = t(DiagCopy.SAVED_ALL)
                    }, primary = true, tag = "channel_test_all_ok", modifier = Modifier.minimalTouchTarget())
                }
            }
            BackHandler { confirmAll = null }
        }
    }
}

@Composable
private fun ResultTable(state: ChannelTester.State) {
    val cell = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize)
    val head = cell.copy(color = Tokens.TextSecondary, fontWeight = FontWeight.SemiBold)
    val weights = listOf(0.28f, 0.14f, 0.14f, 0.12f, 0.14f, 0.18f)
    @Composable
    fun line(values: List<String>, style: TextStyle, tag: String) {
        Row(Modifier.fillMaxWidth().testTag(tag)) { values.forEachIndexed { i, v -> Text(v, Modifier.weight(weights[i]), style = style) } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("channel_test_table")) {
        line(listOf(t(DiagCopy.COL_PATH), t(DiagCopy.COL_FIRST), t(DiagCopy.COL_FRAMES), t(DiagCopy.COL_DROPPED), t(DiagCopy.COL_PAUSES), t(DiagCopy.COL_RESULT)), head, "channel_test_head")
        state.runs.forEach { v ->
            val r = v.run
            val counted = r.framesCounted
            line(
                listOf(
                    t(DiagCopy.path(r.path)) + (v.decoderName?.let { "\n$it" } ?: ""),
                    r.firstPictureMs?.let { seconds(it) } ?: "-",
                    if (counted) r.rendered.toString() else t(DiagCopy.NOT_COUNTED),
                    if (counted) r.dropped.toString() else t(DiagCopy.NOT_COUNTED),
                    r.rebuffers.toString(),
                    r.failure?.let { t(DiagCopy.failure(it)) } ?: t(DiagCopy.RESULT_OK),
                ),
                cell, "channel_test_row_${r.path.name.lowercase()}",
            )
        }
        state.skipped.forEach { (path, why) -> Text(t(DiagCopy.path(path)) + ": " + tf(why, t(DiagCopy.path(path)).lowercase()), style = cell.copy(color = Tokens.TextSecondary)) }
    }
}

private fun statusText(s: ChannelTester.State): String = when (s.phase) {
    ChannelTester.Phase.CHECKING, ChannelTester.Phase.FREEING -> t(DiagCopy.WAITING_LINE)
    ChannelTester.Phase.RUNNING -> tf(DiagCopy.TESTING, s.index, s.planned, s.path?.let { t(DiagCopy.path(it)) } ?: "")
    ChannelTester.Phase.STOPPING -> t(DiagCopy.STOPPING)
    ChannelTester.Phase.STOPPED -> t(DiagCopy.V_CANCELLED)
    ChannelTester.Phase.REFUSED -> s.message?.let { t(it) } ?: ""
    ChannelTester.Phase.DONE -> ""
}

private fun verdictText(v: DecoderVerdict.Result): String = when (v.kind) {
    Kind.BEST -> tf(DiagCopy.V_BEST, t(DiagCopy.path(v.best ?: Path.HARDWARE)).lowercase())
    Kind.ALREADY_BEST -> tf(DiagCopy.V_ALREADY, t(DiagCopy.path(v.best ?: Path.HARDWARE)).lowercase())
    Kind.NO_CHANGE -> t(DiagCopy.V_NO_CHANGE)
    Kind.ONLY_ONE -> t(DiagCopy.V_ONLY_ONE)
    Kind.STREAM_PROBLEM -> t(DiagCopy.V_STREAM)
    Kind.ALL_FAILED -> t(DiagCopy.V_ALL_FAILED)
    Kind.NO_VIDEO -> t(DiagCopy.V_NO_VIDEO)
}
