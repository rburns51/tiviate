package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Tiviate 0.9.1 on a TV remote. */
@RunWith(AndroidJUnit4::class)
class Release091Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun start(font: app.tiviate.data.FontSize = app.tiviate.data.FontSize.MEDIUM) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, fontSize = font) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    private fun focused(tag: String) = runCatching { rule.onNodeWithTag(tag).assertIsFocused() }.isSuccess

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(600)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/$name.png").close()
        Thread.sleep(600)
    }

    /** The owner's TV: Right along Radar's kinds moved the whole page left, cutting off "All" and "Just started". */
    @Test
    fun radarKindsMoveTheFocusWithoutShiftingThePage() {
        start(app.tiviate.data.FontSize.LARGEST)
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") && focused("rail_tv") }
        rule.downToRail("rail_radar")
        Remote.ok()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("radar_screen") && focused("radar_started_0") }
        rule.waitForIdle()
        shot("radar_all")
        val before = rule.onNodeWithTag("radar_started_0").getUnclippedBoundsInRoot().left
        Remote.left()
        // Left can land on "Favorites only", the switch above "All" (with the largest text it is level with the first
        // row): Down from it is "All". Otherwise Up only until "All": past it, Up goes on to the switch.
        rule.waitForIdle()
        if (focused("radar_favorites_only")) { Remote.down(); rule.waitForIdle() }
        repeat(7) { if (!focused("radar_kind_0")) { Remote.up(); rule.waitForIdle() } }
        rule.waitUntil(3_000) { focused("radar_kind_0") }
        for (kind in 1..6) {
            Remote.down()
            rule.waitUntil(3_000) { focused("radar_kind_$kind") }
            rule.waitForIdle()
            if (kind == 2 || kind == 6) shot("radar_kind_$kind")
            assertEquals("kind $kind", before, rule.onNodeWithTag("radar_started_0").getUnclippedBoundsInRoot().left)
        }
    }
}
