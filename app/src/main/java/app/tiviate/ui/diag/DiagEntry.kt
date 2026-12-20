package app.tiviate.ui.diag

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.tiviate.AppGraph
import app.tiviate.data.db.ChannelEntity
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Navigator
import app.tiviate.ui.Screen
import app.tiviate.ui.settings.NavRow
import app.tiviate.ui.settings.SettingsMemory
import app.tiviate.ui.settings.pageRow
import app.tiviate.ui.t
import kotlinx.coroutines.launch

/**
 * Sedate TV (playback-diag): the ONE way in to "Test This Channel", for every entry point (channel options, the records
 * screen, Settings, and later the "Advanced" entry another session is building). [channel] null tests the channel playing
 * now, or else the last one played.
 *
 * What plays at this moment is noted first, so the test can put it back exactly (live, or a catch-up programme at its
 * place, at the same volume) when it is left.
 */
fun openChannelTest(nav: Navigator, graph: AppGraph, channel: ChannelEntity?) {
    val held = holdWhatPlays(graph)
    graph.appScope.launch {
        val target = channel ?: graph.player.current.value ?: lastChannel(graph)
        if (target == null) { graph.player.notices.tryEmit(DiagCopy.R_NO_CHANNEL); return@launch }
        ChannelTests.current = ChannelTester(graph, target, held)
        nav.push(Screen.ChannelTest(target.playlistId, target.stableKey))
    }
}

/** The channel the app last played (Settings keeps it for the next start). */
suspend fun lastChannel(graph: AppGraph): ChannelEntity? {
    val s = graph.settings.latest
    val key = s.lastChannelKey ?: return null
    val playlist = s.lastChannelPlaylistId ?: return null
    return runCatching { graph.channels.byKey(playlist, key) }.getOrNull()
}

/** What plays now (a live channel, or a programme from its archive), to play again after the test; null when nothing plays. */
internal fun holdWhatPlays(graph: AppGraph): ChannelTester.Held? {
    val player = graph.player
    val channel = player.current.value ?: return null
    val engine = player.engine
    val key = engine.state.value.channelKey ?: return null
    if (key.startsWith("vod:")) return null
    val catchup = player.catchup.value
    return ChannelTester.Held(channel, catchup, if (catchup != null) engine.player.currentPosition else 0L, player.mainVolume())
}

/** The test open now (the screen takes it; one at a time). */
internal object ChannelTests {
    var current: ChannelTester? = null
}

/**
 * Settings, Playback, Advanced (Sedate TV: the Playback category's Advanced group; other builds: the Advanced group of
 * Playback): "Test This Channel" and "Recent Playback Problems". Provisional place: see the round 5 report on moving
 * them to the "Advanced" entry at the far left.
 */
@Composable
internal fun PlaybackDiagSettingsRows() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val current by graph.player.current.collectAsState()
    val canTest = current != null || graph.settings.latest.lastChannelKey != null
    NavRow(
        t(DiagCopy.TEST_THIS_CHANNEL), { SettingsMemory.openedFrom = "test_channel"; openChannelTest(nav, graph, null) },
        tag = "setting_test_channel", caption = if (canTest) t(DiagCopy.TEST_HELP) else t(DiagCopy.TEST_HELP_NONE), modifier = pageRow("test_channel"),
    )
    NavRow(
        t(DiagCopy.PROBLEMS_TITLE), { SettingsMemory.openedFrom = "playback_problems"; nav.push(Screen.PlaybackProblems) },
        tag = "setting_playback_problems", caption = t(DiagCopy.PROBLEMS_HELP), modifier = pageRow("playback_problems"),
    )
}
