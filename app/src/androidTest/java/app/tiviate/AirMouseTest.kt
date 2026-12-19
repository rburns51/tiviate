package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TOX3 report #70 (6 Dec 2026): "please add air mouse control". On a TV box an air mouse clicks where its pointer is;
 * what the remote's OK does, a click does too. Checked by trying every screen with `input mouse tap` first.
 */
@RunWith(AndroidJUnit4::class)
class AirMouseTest {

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

    private fun inTheGuide() {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("Beacon Sports Show 3") }
        rule.waitForIdle()
    }

    private fun text(s: String) = rule.onAllNodes(hasText(s), useUnmergedTree = true).onFirst()

    /** A click on a field (the playlist address, a login, Search) starts typing, as OK does: it only lit the field up. */
    @Test
    fun aClickOnATextFieldStartsTyping() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_screen") }
        rule.waitForIdle()
        Remote.ok() // "M3U link"
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("field_url") }
        rule.waitForIdle()
        Mouse.click(rule.onNodeWithTag("field_url"))
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("field_url_input").assertIsFocused() }.isSuccess }
    }

    /** The TV guide ignored clicks on TVs: one now picks a programme, a second plays it (as on a tablet). */
    @Test
    fun inTheGuideAClickPicksAProgrammeAndASecondPlaysIt() {
        inTheGuide()
        // The same spot twice, as a viewer clicks (the details above then show the same title).
        val spot = Mouse.centre(text("Beacon Sports Show 3"))
        Mouse.clickAt(spot)
        rule.waitForIdle()
        Mouse.clickAt(spot)
        rule.waitUntil(5_000) { graph.player.current.value?.name == "Beacon Sports" }
    }

    @Test
    fun aClickOnThisChannelListsItsProgrammesAndAClickOnOnePlaysIt() {
        inTheGuide()
        Mouse.click(text("Channel schedule"))
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_channel_programmes") && rule.textExists("Aurora News Show 2") }
        rule.waitForIdle()
        // A programme before it is picked by a click; a click on the one on air (the channel playing) is OK: fullscreen.
        fun inList(s: String) = rule.onAllNodes(hasText(s) and hasAnyAncestor(hasTestTag("guide_channel_programmes")), useUnmergedTree = true).onFirst()
        Mouse.click(inList("Aurora News Show 2"))
        rule.waitUntil(3_000) { rule.onAllNodes(hasText("Aurora News Show 2"), useUnmergedTree = true).fetchSemanticsNodes().size > 1 } // in the details too
        Mouse.click(inList("Aurora News Show 3"))
        rule.waitForIdle()
        Mouse.click(inList("Aurora News Show 3"))
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_screen") && rule.onAllNodesWithTagExists("player_screen") }
    }
}
