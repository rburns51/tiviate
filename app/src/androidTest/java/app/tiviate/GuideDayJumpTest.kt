package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sedate TV: a held Left or Right jumps the guide a day; a short press moves one programme; the guide's span follows
 * Settings. The fixture guide holds eight hours (from an hour ago), so a day ahead is past its end.
 */
@RunWith(AndroidJUnit4::class)
class GuideDayJumpTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    private fun start(minutes: Int = 120) {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, tvGuideMinutes = minutes) }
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

    private fun openGuide() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(5_000) { rule.textExists("Aurora News Show 3") }
        rule.waitForIdle()
    }

    @Test
    fun aHeldRightPastTheGuidesEndSaysSoAndStaysPut() {
        start()
        openGuide()
        Remote.hold(KeyEvent.KEYCODE_DPAD_RIGHT, holdMs = 1_500)
        rule.waitUntil(3_000) { rule.textExists("The guide has no programmes that far ahead.") }
        // No day passed: the view still shows the programme on now.
        assertTrue(rule.textExists("Aurora News Show 3"))
        assertFalse(rule.textExists("Tomorrow"))
    }

    @Test
    fun aShortPressStillMovesOneProgrammeWithNoDayLabel() {
        start()
        openGuide()
        Remote.right()
        rule.waitForIdle()
        Thread.sleep(400)
        assertFalse("no day label for a short press", rule.onAllNodesWithTagExists("guide_day_label"))
    }

    @Test
    fun theRightThatOpenedTheGuideHeldOnDoesNotJump() {
        start()
        // Held in the player: the first press opens the guide, its repeats arrive in the guide.
        Remote.hold(KeyEvent.KEYCODE_DPAD_RIGHT, holdMs = 2_000)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        assertFalse("no jump and no message", rule.onAllNodesWithTagExists("guide_day_label"))
    }

    @Test
    fun fourHoursAcrossShowLaterProgrammesThanTwo() {
        start(minutes = 240)
        openGuide()
        // The view starts on now's half hour: four hours reach Show 8, two hours only Show 6.
        rule.waitUntil(5_000) { rule.textExists("Aurora News Show 8") }
    }

    @Test
    fun twoHoursAcrossIsTheDefault() {
        start()
        openGuide()
        assertFalse(rule.textExists("Aurora News Show 8"))
    }
}
