package app.tiviate

import android.view.KeyEvent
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
import app.tiviate.data.Parental
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Multi-view and parental control: a locked channel in a tile asks for the PIN, as it does fullscreen. */
@RunWith(AndroidJUnit4::class)
class MultiViewParentalTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var playlistId = 0L

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            playlistId = id
            // Beacon Sports (channel 2) is locked with PIN 2468; the app starts on Aurora News.
            val beacon = graph.db.channels().allInPlaylist(id).first { it.name == "Beacon Sports" }
            graph.settings.update {
                it.copy(
                    activePlaylistId = id, startFullscreen = true,
                    pinHash = Parental.hash("2468"), lockedChannels = setOf(Parental.channelKey(beacon)),
                )
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        runBlocking { graph.settings.update { it.copy(pinHash = null, lockedChannels = emptySet(), lockedGroups = emptySet()) } }
        scenario.close()
        fixtures.shutdown()
    }

    private fun tilePlaying(i: Int) = rule.onAllNodes(
        hasTestTag("multiview_tile_$i") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "playing"),
    ).fetchSemanticsNodes().isNotEmpty()

    private fun tileShows(i: Int, text: String) = rule.onAllNodes(
        hasTestTag("multiview_tile_$i") and hasAnyDescendant(hasText(text, substring = true)), useUnmergedTree = true,
    ).fetchSemanticsNodes().isNotEmpty()

    private fun focused(tag: String) = runCatching { rule.onNodeWithTag(tag, useUnmergedTree = true).assertIsFocused() }.isSuccess

    private fun pinDialog() = rule.onAllNodesWithTagExists("pin_dialog")

    private fun openMultiView() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        rule.waitUntil(15_000) { tilePlaying(0) } // Aurora News, the channel that was on screen
    }

    /** OK on the selected tile, then Beacon Sports with the D-pad and OK, as a viewer would. */
    private fun pickBeaconWithTheRemote() {
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Beacon Sports") }
        rule.waitForIdle()
        repeat(10) { if (!focused("choice_Beacon Sports")) { Remote.down(); rule.waitForIdle() } }
        assertTrue(focused("choice_Beacon Sports"))
        Remote.ok()
    }

    private fun enterPin(vararg keys: Int) = keys.forEach { Remote.press(it) }

    /** Nothing of Beacon Sports in the tile for a while: no player, no name. */
    private fun assertTileStaysEmpty(i: Int) {
        repeat(10) {
            Thread.sleep(200)
            assertFalse("tile ${i + 1} plays the locked channel without the PIN", tilePlaying(i) || tileShows(i, "Beacon Sports"))
        }
    }

    @Test
    fun aLockedChannelInATilePlaysOnlyWithTheRightPin() {
        openMultiView()
        Remote.right() // tile 2
        rule.waitForIdle()
        pickBeaconWithTheRemote()
        rule.waitUntil(5_000) { pinDialog() }
        assertTileStaysEmpty(1)

        enterPin(KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_1) // wrong
        rule.waitUntil(2_000) { rule.textExists("Wrong PIN") }
        assertTileStaysEmpty(1)

        enterPin(KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_8)
        rule.waitUntil(15_000) { !pinDialog() && tilePlaying(1) && tileShows(1, "Beacon Sports") }
        assertTrue("the first tile kept playing", tilePlaying(0))

        // The remote still works on multi-view: Down to tile 4, which takes the locked channel without asking again.
        rule.waitForIdle()
        Remote.down()
        rule.waitForIdle()
        pickBeaconWithTheRemote()
        rule.waitUntil(15_000) { tilePlaying(3) && tileShows(3, "Beacon Sports") }
        assertFalse("unlocked until the app leaves the screen", pinDialog())
    }

    @Test
    fun backOnThePinLeavesTheTileAsItWasAndTheRemoteKeepsWorking() {
        openMultiView()
        Remote.right() // tile 2
        rule.waitForIdle()
        pickBeaconWithTheRemote()
        rule.waitUntil(5_000) { pinDialog() }

        Remote.back()
        rule.waitUntil(3_000) { !pinDialog() }
        assertTrue("Back closed the PIN only, not multi-view", rule.onAllNodesWithTagExists("multiview_screen"))
        assertTileStaysEmpty(1)
        assertTrue(tilePlaying(0))

        // The focus is back on multi-view: OK opens the same tile's list, Left and OK the first tile's.
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Tile 2") }
        Remote.back() // groups
        rule.waitForIdle()
        Remote.back() // closed
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("multiview_picker") }
        rule.waitForIdle()
        Remote.left()
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Tile 1") }
    }

    /** Sports → Watch in multi-view with a locked game channel: the PIN first, then the tile. */
    @Test
    fun watchInMultiViewAsksForThePinOfALockedChannel() {
        val beacon = runBlocking { graph.db.channels().allInPlaylist(playlistId).first { it.name == "Beacon Sports" } }
        graph.multiViewExtra.value = beacon
        openMultiView()
        rule.waitUntil(5_000) { pinDialog() }
        assertTileStaysEmpty(1)
        enterPin(KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_8)
        rule.waitUntil(15_000) { !pinDialog() && tilePlaying(1) && tileShows(1, "Beacon Sports") }
        rule.waitForIdle()
        Remote.right() // the remote works: tile 2 is selected, OK opens its list
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Tile 2") }
    }
}
