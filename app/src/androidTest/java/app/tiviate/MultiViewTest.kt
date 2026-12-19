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
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Multi-view with the remote: the channel on screen plus a second one, then the selected one fullscreen. */
@RunWith(AndroidJUnit4::class)
class MultiViewTest {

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

    @Test
    fun twoChannelsAtOnceThenTheSelectedOneFullscreen() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        rule.waitUntil(15_000) { tilePlaying(0) } // the channel that was on screen
        org.junit.Assert.assertTrue("the main player rests meanwhile", !graph.player.engine.state.value.isPlaying)

        Remote.right() // the tile beside it
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Beacon Sports") }
        rule.onNodeWithTag("choice_Beacon Sports", useUnmergedTree = true).activate()
        rule.waitUntil(15_000) { tilePlaying(1) && tilePlaying(0) }
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-multiview.png").close()
        Thread.sleep(800)

        Remote.back() // the selected tile (Beacon Sports) fullscreen
        rule.waitUntil(15_000) {
            !rule.onAllNodesWithTagExists("multiview_screen") && graph.player.current.value?.name == "Beacon Sports" && graph.player.engine.state.value.isPlaying
        }
    }

    /** 0.7.4 (Tevium idea): one big picture and three small ones down the right, when turned on. */
    /** The layout from Multiview itself: OK on a tile, then the layout. */
    @Test
    fun theLayoutSwitchesFromTheTileMenu() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") && !rule.onAllNodesWithTagExists("multiview_big") }
        rule.waitForIdle()
        Remote.ok()
        // Sedate TV: one "Layout" entry opens the drawn layout picker.
        rule.waitUntil(5_000) { rule.textExists("Layout") }
        rule.onNodeWithTag("choice_Layout", useUnmergedTree = true).activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_layout_picker") }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv-multiview-layout.png").close(); Thread.sleep(800)
        rule.onNodeWithTag("layout_big3").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_big") }
        runBlocking { graph.settings.update { it.copy(multiViewBig = false, multiViewLayout = null) } }
    }

    @Test
    fun oneBigPictureAndThreeSmall() {
        runBlocking { graph.settings.update { it.copy(multiViewBig = true) } }
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_big") }
        rule.waitUntil(15_000) { tilePlaying(0) }
        Remote.right() // the top small one
        Remote.down() // the middle one
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Tile 3") && rule.textExists("Beacon Sports") }
        rule.onNodeWithTag("choice_Beacon Sports", useUnmergedTree = true).activate()
        rule.waitUntil(15_000) { tilePlaying(2) && tilePlaying(0) }
        // Discussion #122: holding OK on a small picture makes it the big one, without the menu.
        rule.waitForIdle()
        Remote.hold(android.view.KeyEvent.KEYCODE_DPAD_CENTER) // held as a remote holds it (repeats past the 500 ms the app waits for)
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasTestTag("multiview_tile_0") and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText("Beacon Sports", substring = true)), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        org.junit.Assert.assertFalse("no menu on a held OK", rule.onAllNodesWithTagExists("multiview_picker"))
    }

    /** Reddit (dberthia): more layouts; two pictures side by side, the right one chosen with Right and OK. */
    @Test
    fun twoPicturesSideBySide() {
        runBlocking { graph.settings.update { it.copy(multiViewTwo = true) } }
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_two") }
        rule.waitUntil(15_000) { tilePlaying(0) }
        Remote.right() // the right-hand picture
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Tile 2") && rule.textExists("Beacon Sports") }
        rule.onNodeWithTag("choice_Beacon Sports", useUnmergedTree = true).activate()
        rule.waitUntil(15_000) { tilePlaying(0) && tilePlaying(1) }
        org.junit.Assert.assertTrue("no third picture", !rule.onAllNodesWithTagExists("multiview_tile_2"))
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/multiview_two.png").close(); Thread.sleep(800)
        runBlocking { graph.settings.update { it.copy(multiViewTwo = false) } }
    }
}
