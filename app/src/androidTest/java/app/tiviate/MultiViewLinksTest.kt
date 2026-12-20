package app.tiviate

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A channel that plays fullscreen plays in a multi-view tile too: the tile opens its link the way the main player does
 * (a Stalker portal's link, the UDP proxy, a live stream's made-up length, a manifest's token, the default User-Agent).
 * Each test plays the channel fullscreen first, then opens multi-view, where it starts in the first tile.
 */
@RunWith(AndroidJUnit4::class)
class MultiViewLinksTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val context get() = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val graph get() = context.graph

    @After
    fun tearDown() {
        scenario?.close()
        runBlocking { graph.settings.update { it.copy(defaultUserAgent = null, udpProxy = null) } }
        fixtures.shutdown()
    }

    private fun tilePlaying(i: Int) = rule.onAllNodes(
        hasTestTag("multiview_tile_$i") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "playing"),
    ).fetchSemanticsNodes().isNotEmpty()

    /** Only this playlist, its first channel fullscreen. */
    private fun playFullscreen(add: suspend () -> Long) {
        runBlocking {
            graph.playlists.playlists.first().forEach { graph.playlists.delete(it.id) }
            val id = add()
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    /** A playlist file on the device with one channel at [link]. */
    private suspend fun localList(link: String): Long {
        val file = java.io.File(context.cacheDir, "multiview-links.m3u")
        file.writeText("#EXTM3U\n#EXTINF:-1 group-title=\"News\",Tile Channel\n$link\n")
        return graph.playlists.addM3uFile("Tile list", android.net.Uri.fromFile(file).toString(), null)
    }

    /**
     * Opens multi-view from the player's options and waits for a tile's own player to play the channel. Sedate TV (ui-fix):
     * the first tile is the main player itself now, so the channel goes into the second tile too (OK on the empty tile,
     * OK on the list's first channel), and that tile's requests are the ones counted.
     */
    private fun firstTilePlays() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        rule.waitUntil(20_000) { tilePlaying(0) }
        Remote.right()
        Remote.ok()
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Tile 2") }
        rule.waitForIdle()
        Thread.sleep(500) // the channels load after the list opens
        Remote.ok()
        rule.waitUntil(20_000) { tilePlaying(1) }
    }

    @Test
    fun aStalkerPortalChannelPlaysInATile() {
        playFullscreen { graph.playlists.addStalker("Portal", fixtures.url("/c/"), "00:1A:79:00:00:01") }
        assertTrue("its link is the portal's", graph.player.current.value!!.streamUrl.startsWith("stalker://"))
        val before = fixtures.stalkerActions.count { it == "create_link" }
        firstTilePlays()
        assertTrue("the tile asked the portal for its own link", fixtures.stalkerActions.count { it == "create_link" } > before)
    }

    /** Settings → UDP proxy: a udp:// link goes through the proxy (here the fixture's live TS link, the rest in its query). */
    @Test
    fun aUdpChannelPlaysThroughTheProxyInATile() {
        runBlocking { graph.settings.update { it.copy(udpProxy = fixtures.url("/live/plain/1.ts") + "?via=") } }
        playFullscreen { localList("udp://@239.0.0.1:1234") }
        firstTilePlays()
    }

    /** Report #234: a live stream with a made-up length plays on one connection, never sent to its "end". */
    @Test
    fun aLiveChannelWithAMadeUpLengthPlaysInATileOnOneConnection() {
        playFullscreen { localList(fixtures.url("/live/madeup/1203")) }
        fixtures.liveRanges.clear()
        firstTilePlays()
        val ranges = fixtures.liveRanges.toList()
        assertTrue("never sent to the stream's end: $ranges", ranges.isNotEmpty() && ranges.all { it == "none" })
    }

    /** The Jio email (16 Dec): the manifest's token goes with every segment in a tile too. */
    @Test
    fun aJioChannelPlaysInATileWithItsTokenOnEverySegment() {
        playFullscreen { graph.playlists.addM3uUrl("Jio", fixtures.url("/jio.m3u"), null, null) }
        fixtures.jioRequests.clear()
        firstTilePlays()
        val requests = fixtures.jioRequests.toList()
        assertTrue("segments asked: $requests", requests.any { it.endsWith(".m4s") })
        assertTrue("every request had the token: $requests", requests.none { it.endsWith("(no token)") })
    }

    /** Settings → User-Agent: a server that serves only that User-Agent plays in a tile too. */
    @Test
    fun theDefaultUserAgentFromSettingsGoesWithATilesRequests() {
        runBlocking { graph.settings.update { it.copy(defaultUserAgent = "MAG200 stbapp") } }
        playFullscreen { localList(fixtures.url("/mag/hls/video/index.m3u8")) }
        firstTilePlays()
    }
}
