package app.tiviate

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Multi-view keeps its streams open when the pictures only move: making a small picture the big one, or another
 * layout from the tile menu, must not open the channels again (a provider with one connection per tile can refuse
 * the second one, and every picture would buffer again).
 */
@RunWith(AndroidJUnit4::class)
class MultiViewSwapTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, multiViewBig = false, multiViewTwo = false) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
        runBlocking { graph.settings.update { it.copy(multiViewBig = false, multiViewTwo = false, multiViewLayout = null) } }
    }

    private fun tilePlaying(i: Int) = rule.onAllNodes(
        hasTestTag("multiview_tile_$i") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "playing"),
    ).fetchSemanticsNodes().isNotEmpty()

    /** How often each fixture channel's stream was opened (the master playlist is asked for once per player). */
    private fun opens() = (0..1).associateWith { ch -> fixtures.requests.count { it == "/hls/master.m3u8?ch=$ch" } }

    /** Into multi-view, then Beacon Sports in the tile right of the first one (the first one has the channel on screen). */
    private fun twoTilesPlaying() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        rule.waitUntil(15_000) { tilePlaying(0) }
        Remote.right()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Tile 2") && rule.textExists("Beacon Sports") }
        rule.onNodeWithTag("choice_Beacon Sports", useUnmergedTree = true).activate()
        rule.waitUntil(15_000) { tilePlaying(0) && tilePlaying(1) }
        Thread.sleep(1_000)
    }

    @Test
    fun holdingOkOnASmallPictureKeepsBothStreams() {
        runBlocking { graph.settings.update { it.copy(multiViewBig = true) } }
        twoTilesPlaying()
        org.junit.Assert.assertTrue(rule.onAllNodesWithTagExists("multiview_big"))
        val before = opens()

        rule.waitForIdle()
        Remote.hold(android.view.KeyEvent.KEYCODE_DPAD_CENTER) // the small picture (Beacon Sports) becomes the big one
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasTestTag("multiview_tile_0") and hasAnyDescendant(hasText("Beacon Sports", substring = true)), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        rule.waitUntil(15_000) { tilePlaying(0) && tilePlaying(1) }
        Thread.sleep(2_000) // time for any stream opened again to ask the server
        assertEquals("the swap moved the pictures without opening their streams again", before, opens())
    }

    @Test
    fun anotherLayoutFromTheTileMenuKeepsTheStreams() {
        twoTilesPlaying()
        val mainStops = java.util.concurrent.atomic.AtomicInteger()
        val watcher = graph.appScope.launch { graph.player.engine.state.collect { if (it.channelKey == null) mainStops.incrementAndGet() } }
        org.junit.Assert.assertTrue(!rule.onAllNodesWithTagExists("multiview_big"))
        val before = opens()

        Remote.left() // the first tile's menu, whose list starts at the top (the layouts)
        rule.waitForIdle()
        Remote.ok()
        // Sedate TV: one "Layout" entry opens the drawn layout picker.
        rule.waitUntil(10_000) { rule.textExists("Layout") }
        rule.onNodeWithTag("choice_Layout", useUnmergedTree = true).activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_layout_picker") }
        rule.onNodeWithTag("layout_big3").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_big") }
        rule.waitUntil(15_000) { tilePlaying(0) && tilePlaying(1) }
        Thread.sleep(2_000)
        // Sedate TV (ui-fix): the first tile is the main player, which opens the 12 s test stream again by itself each time
        // it ends (live TV never ends), so only the tile's own stream is counted; the main player must never have stopped.
        assertEquals("the layout changed without opening the streams again", before[1], opens()[1])
        watcher.cancel()
        assertEquals("the main player kept playing", 0, mainStops.get())
    }
}
