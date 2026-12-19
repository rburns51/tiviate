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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A channel number being typed, or a CH+ that has not tuned yet, is dropped when the viewer presses Stop or leaves
 * the player: it used to tune a moment later anyway, with the sound playing behind Settings.
 */
@RunWith(AndroidJUnit4::class)
class PendingTuneTest {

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
            // Stop without the guide: the player stays on screen, so only Stop itself can drop what was pending.
            // The red button opens Settings (opaque: live TV stops there).
            graph.settings.update {
                it.copy(
                    activePlaylistId = id, startFullscreen = true, guideScreen = false, playInSettings = false,
                    buttonActions = mapOf(KeyEvent.KEYCODE_PROG_RED to "option_settings"),
                )
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        assertEquals("Aurora News", current())
    }

    @After
    fun tearDown() {
        scenario.close()
        fixtures.shutdown()
    }

    private fun current() = graph.player.current.value?.name

    /** Longer than the number entry's pause (1.55 s) and the zap's (250 ms). */
    private fun waitPastPendingTune() = Thread.sleep(2_500)

    @Test
    fun stopDropsATypedNumber() {
        Remote.press(KeyEvent.KEYCODE_3)
        rule.waitUntil(1_000) { rule.onAllNodesWithTagExists("number_entry") }
        Remote.press(KeyEvent.KEYCODE_MEDIA_STOP)
        rule.waitForIdle()
        org.junit.Assert.assertFalse("the typed number leaves the screen with Stop", rule.onAllNodesWithTagExists("number_entry"))
        waitPastPendingTune()
        rule.waitForIdle()
        assertNull("nothing tunes after Stop", current())
        assertNull("the engine plays nothing", graph.player.engine.state.value.channelKey)
    }

    @Test
    fun stopDropsAPendingZap() {
        Remote.press(KeyEvent.KEYCODE_CHANNEL_UP)
        Remote.press(KeyEvent.KEYCODE_MEDIA_STOP)
        waitPastPendingTune()
        rule.waitForIdle()
        assertNull("nothing tunes after Stop", current())
        assertNull("the engine plays nothing", graph.player.engine.state.value.channelKey)
    }

    @Test
    fun openingSettingsDropsATypedNumber() {
        Remote.press(KeyEvent.KEYCODE_3)
        Remote.press(KeyEvent.KEYCODE_PROG_RED)
        // Under the test rule the screens change only when the rule lets frames run: without this wait Settings
        // came up after the number had already tuned on the player, and the test proved nothing.
        rule.waitUntil(1_000) { rule.onAllNodesWithTagExists("settings_screen") }
        waitPastPendingTune()
        rule.waitForIdle()
        assertNull("nothing plays behind Settings", current())
        assertNull("the engine plays nothing", graph.player.engine.state.value.channelKey)
        // Back on the player, the channel that was on comes back, not the number typed before leaving.
        Remote.back()
        rule.waitUntil(10_000) { current() != null }
        assertEquals("Aurora News", current())
    }
}
