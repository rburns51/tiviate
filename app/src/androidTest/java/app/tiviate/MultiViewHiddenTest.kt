package app.tiviate

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Multi-view while Tiviate is off screen (Home, the TV's sleep, another app): the tiles let go of the provider's
 * connections and their sound, as the main player does, and play again when Tiviate comes back.
 */
@RunWith(AndroidJUnit4::class)
class MultiViewHiddenTest {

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
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
    }

    private fun tilePlaying(i: Int) = rule.onAllNodes(
        hasTestTag("multiview_tile_$i") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "playing"),
    ).fetchSemanticsNodes().isNotEmpty()

    /** This app's sound outputs that Android reports as started (dumpsys audio, "players"). */
    private fun soundsPlaying(): Int {
        val out = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys audio")
            .let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { r -> r.readText() } }
        val uid = android.os.Process.myUid()
        return out.lines().count { "u/pid:$uid/" in it && "state:started" in it }
    }

    /** Multi-view with the channel on screen in tile 1 and Beacon Sports in tile 2, which stays selected. */
    private fun twoTiles() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        rule.waitUntil(15_000) { tilePlaying(0) }
        Remote.right()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Beacon Sports") }
        rule.onNodeWithTag("choice_Beacon Sports", useUnmergedTree = true).activate()
        rule.waitUntil(15_000) { tilePlaying(0) && tilePlaying(1) }
    }

    /** OK opens the selected tile's list (titled "Tile n"); one playlist, so two Backs close it again. */
    private fun assertSelectedTile(n: Int) {
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Tile $n") }
        Remote.back()
        rule.waitUntil(3_000) { rule.textExists("All channels") }
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("multiview_picker") }
    }

    @Test
    fun theTilesStopWhileTiviateIsHiddenAndPlayAgainWhenItComesBack() {
        twoTiles()
        // Android's own list of sound outputs, where the emulator reports it (one per tile, the unselected one at volume 0).
        val soundsBefore = soundsPlaying()
        android.util.Log.i("MultiViewHiddenTest", "sound outputs started before Home: $soundsBefore")

        scenario.moveToState(Lifecycle.State.CREATED) // Home: Tiviate leaves the screen
        Thread.sleep(3_000) // a request already on its way may still arrive
        val before = fixtures.hlsRequests.get()
        // The 12 s test stream ends and each playing tile opens it again (live TV "never ends"), so a tile that
        // keeps playing asks for it at least once in this time.
        Thread.sleep(26_000)
        assertEquals("no tile fetches its stream while Tiviate is hidden", before, fixtures.hlsRequests.get())
        if (soundsBefore >= 2) assertEquals("no tile's sound plays while Tiviate is hidden", 0, soundsPlaying())

        scenario.moveToState(Lifecycle.State.RESUMED) // back, without a key press
        rule.waitUntil(15_000) { tilePlaying(0) && tilePlaying(1) }
        assertTrue("the tiles fetch their streams again", fixtures.hlsRequests.get() > before)
        // Sedate TV (ui-fix): tile 1 is the main player itself, which plays again too.
        assertTrue("the main player plays again in tile 1", graph.player.engine.state.value.isPlaying)
        assertSelectedTile(2) // the selection is kept
        Remote.left() // and the D-pad still moves between the tiles
        assertSelectedTile(1)
    }

    /**
     * Home during the few seconds a failed tile waits before trying again, with the tile's channel list open: nothing
     * opens the stream while hidden, and back on screen the tiles play again with the list still open.
     */
    @Test
    fun aFailedTileDoesNotTryAgainWhileTiviateIsHidden() {
        twoTiles()
        fixtures.failStreams = true
        Remote.ok() // tile 2's channel list stays open over Home
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") }
        // The stream ends within 12 s; opening it again now fails, and the tile waits to try again.
        rule.waitUntil(20_000) { rule.textExists("can't play") }

        scenario.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(500) // short: the tile tries again 4 s after it failed
        val before = fixtures.hlsRequests.get()
        Thread.sleep(12_000) // a tile trying again every 4 s would ask at least twice
        assertEquals("a failed tile doesn't try again while Tiviate is hidden", before, fixtures.hlsRequests.get())

        fixtures.failStreams = false
        scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitUntil(20_000) { tilePlaying(0) && tilePlaying(1) }
        assertTrue("the channel list is still open", rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Tile 2"))
    }
}
