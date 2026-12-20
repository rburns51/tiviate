package app.tiviate

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.performClick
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** GitHub #38: in a long playlist, multi-view's channel list must have a row focused, so the remote can pick one. */
@RunWith(AndroidJUnit4::class)
class MultiViewPickerTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Big", fixtures.url("/big.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val deep = graph.channels.byNumber(id, 350)!!
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, lastChannelKey = deep.stableKey) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Big 350" && graph.player.engine.state.value.isPlaying }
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

    private fun focused(tag: String) = runCatching { rule.onNodeWithTag(tag, useUnmergedTree = true).assertIsFocused() }.isSuccess

    @Test
    fun theChannelListFocusesTheTilesChannelAndTheRemotePicksOne() {
        Remote.down()
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        rule.waitUntil(15_000) { tilePlaying(0) } // Big 350, the channel that was on screen

        Remote.ok() // the list for that tile: its channel, far down, is the focused row
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("multiview_picker") && focused("choice_Big 350") }
        Remote.back() // up to the playlist's groups (Reddit, Tiareid1)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("All channels") }
        Remote.back() // one playlist: Back again closes the list
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("multiview_picker") }

        Remote.right() // an empty tile: the first channel is focused, and OK picks it
        Remote.ok()
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("multiview_picker") && focused("choice_Big 1") }
        Remote.ok()
        rule.waitUntil(15_000) { tilePlaying(1) }
    }

    /** Reddit (Tiareid1): a channel from another playlist for a tile, through the playlists and that playlist's groups. */
    @Test
    fun backLeadsToTheGroupsAndTheOtherPlaylists() {
        runBlocking {
            val second = graph.playlists.addM3uUrl("Second", fixtures.url("/flussonic.m3u"), null, null)
            graph.playlists.sync(second).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        }
        Remote.down()
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        Remote.right() // an empty tile
        Remote.ok()
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Big 1") && rule.textExists("Back: the groups") }
        Remote.back()
        rule.waitUntil(3_000) { rule.textExists("All channels") && !rule.textExists("Big 1") }
        Remote.back()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("choice_Second") && rule.onAllNodesWithTagExists("choice_Big") }
        rule.onNodeWithTag("choice_Second", useUnmergedTree = true).activate()
        rule.waitUntil(5_000) { rule.textExists("Россия (1)") }
        rule.onNode(androidx.compose.ui.test.hasText("Россия (1)"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("choice_НТВ HD") }
        rule.onNodeWithTag("choice_НТВ HD", useUnmergedTree = true).activate()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("multiview_picker") }
    }

    /** Reddit (JoaoMelo71, Xiaomi TV Box S): after picking the first tile's channel with the remote, the other tiles were out of reach. */
    @Test
    fun afterAPickTheRemoteMovesOnToTheNextTile() {
        Remote.down()
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        rule.waitUntil(15_000) { tilePlaying(0) }

        Remote.ok() // the first tile's list, on its channel
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("multiview_picker") && focused("choice_Big 350") }
        Remote.down() // another channel for it (Sedate TV, ui-fix: Up from the tile's channel reaches the tile's actions)
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("multiview_picker") }
        rule.waitForIdle()

        Remote.right() // the next tile
        Remote.ok()
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Tile 2") }
        Remote.ok()
        rule.waitUntil(15_000) { tilePlaying(1) }
    }
}
