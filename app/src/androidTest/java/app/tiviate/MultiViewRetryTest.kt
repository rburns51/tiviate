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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sedate TV (#41): a multi-view tile whose stream fails tries again by itself three times, then stops and shows a
 * refresh icon; it does not try again by itself after that, and OK on the tile tries again.
 */
@RunWith(AndroidJUnit4::class)
class MultiViewRetryTest {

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
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, multiViewBig = false, multiViewTwo = false, multiViewLayout = null) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.failStreams = false
        fixtures.shutdown()
    }

    private fun tilePlaying(i: Int) = rule.onAllNodes(
        hasTestTag("multiview_tile_$i") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "playing"),
    ).fetchSemanticsNodes().isNotEmpty()

    private fun tileStopped(i: Int) = rule.onAllNodes(
        hasTestTag("multiview_tile_$i") and hasAnyDescendant(hasTestTag("multiview_tile_stopped")), useUnmergedTree = true,
    ).fetchSemanticsNodes().isNotEmpty()

    /** The tile's errors the app noted so far. */
    private fun errors() = app.tiviate.data.EventLog.text().lines().count { "tile 2 (Beacon Sports)" in it }

    @Test
    fun aFailedTileTriesThreeTimesThenWaitsForOk() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_multiview").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_screen") }
        rule.waitUntil(15_000) { tilePlaying(0) }

        val before = errors()
        fixtures.failStreams = true // the provider refuses every stream
        Remote.right()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("multiview_picker") && rule.textExists("Beacon Sports") }
        rule.onNodeWithTag("choice_Beacon Sports", useUnmergedTree = true).activate()
        // The first try and three more (after 4, 8 and 16 s; Media3 also retries inside each one), then the icon.
        rule.waitUntil(150_000) { tileStopped(1) }
        org.junit.Assert.assertEquals("one failure per try: the first and three more", before + 4, errors())

        fixtures.failStreams = false // a connection is free again, but the tile no longer tries by itself
        Thread.sleep(20_000)
        rule.waitForIdle()
        org.junit.Assert.assertTrue("still waiting for OK", tileStopped(1) && !tilePlaying(1))
        org.junit.Assert.assertEquals(before + 4, errors())

        Remote.ok() // the tile is still the selected one
        rule.waitUntil(30_000) { tilePlaying(1) }
        org.junit.Assert.assertFalse("the icon goes", tileStopped(1))
        org.junit.Assert.assertFalse("OK tried again; it did not open the channel list", rule.onAllNodesWithTagExists("multiview_picker"))
    }
}
