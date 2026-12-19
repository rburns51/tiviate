package app.tiviate

import android.view.WindowManager
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import app.tiviate.player.StillWatchingLive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * "Ask if you are still watching" on live TV (Settings → Playback, off by default): a TV left on at night stops
 * holding the provider's connection. An "hour" is one second here and the countdown three.
 */
@RunWith(AndroidJUnit4::class)
class StillWatchingLiveTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
        StillWatchingLive.hourMs = 3_600_000L
        StillWatchingLive.countdownMs = 60_000L
    }

    /** Fullscreen on the fixture playlist's first channel, asking after [hours] "hours". */
    private fun watch(hours: Int) {
        StillWatchingLive.hourMs = 1_000L
        StillWatchingLive.countdownMs = 3_000L
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, stillWatchingLiveHours = hours) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
    }

    private fun screenKeptOn(): Boolean {
        var on = false
        scenario?.onActivity { on = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0 }
        return on
    }

    @Test
    fun anyKeyAnswersTheQuestionAndTheChannelPlaysOn() {
        watch(hours = 2)
        val channel = graph.player.current.value
        assertNotNull(channel)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("live_still_watching") }
        assertTrue("the countdown shows", rule.textExists("The channel stops in 3 s") || rule.textExists("The channel stops in 2 s") || rule.textExists("The channel stops in 1 s"))
        Remote.down() // any key, not only OK on "Keep watching"
        rule.waitUntil(2_000) { !rule.onAllNodesWithTagExists("live_still_watching") }
        // The key only answered: nothing opened behind the question, and the same channel plays on.
        rule.waitForIdle()
        assertFalse(rule.onAllNodesWithTagExists("options_panel"))
        assertFalse(rule.onAllNodesWithTagExists("channel_panel"))
        assertEquals(channel?.stableKey, graph.player.current.value?.stableKey)
        assertTrue(graph.player.engine.state.value.isPlaying)
        assertFalse(graph.player.idleStopped.value)
        // The clock started again: the question comes back after the next idle "hours", not at once.
        Thread.sleep(1_000)
        assertFalse(rule.onAllNodesWithTagExists("live_still_watching"))
        // OK on "Keep watching" answers too.
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("live_still_watching") }
        Remote.ok()
        rule.waitUntil(2_000) { !rule.onAllNodesWithTagExists("live_still_watching") }
        assertTrue(graph.player.engine.state.value.isPlaying)
    }

    /** Back reaches the app only on its release; held here past the question's 250 ms tick, as a slow thumb does. */
    private fun slowBack() {
        val ui = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        val downAt = android.os.SystemClock.uptimeMillis()
        fun key(action: Int) = android.view.KeyEvent(downAt, android.os.SystemClock.uptimeMillis(), action, android.view.KeyEvent.KEYCODE_BACK, 0, 0, -1, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD)
        ui.injectInputEvent(key(android.view.KeyEvent.ACTION_DOWN), true)
        Thread.sleep(450)
        ui.injectInputEvent(key(android.view.KeyEvent.ACTION_UP), true)
        Thread.sleep(200)
    }

    @Test
    fun backOnlyAnswersTheQuestion() {
        watch(hours = 2)
        val channel = graph.player.current.value
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("live_still_watching") }
        slowBack()
        rule.waitUntil(2_000) { !rule.onAllNodesWithTagExists("live_still_watching") }
        rule.waitForIdle()
        // Back's release went to the question, not to the player: no guide, Tiviate still open, same channel.
        assertFalse("Back only answered, the guide didn't open", rule.onAllNodesWithTagExists("guide_screen"))
        var finishing = true
        scenario?.onActivity { finishing = it.isFinishing }
        assertFalse(finishing)
        assertEquals(channel?.stableKey, graph.player.current.value?.stableKey)
        assertTrue(graph.player.engine.state.value.isPlaying)
    }

    @Test
    fun noAnswerStopsTheStreamAndAKeyBringsItBack() {
        watch(hours = 2)
        val channel = graph.player.current.value
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("live_still_watching") }
        rule.waitUntil(6_000) { rule.onAllNodesWithTagExists("live_idle_stopped") }
        rule.waitForIdle()
        // The stream is released (the provider's connection is free) and the TV may sleep.
        assertNull(graph.player.current.value)
        assertNull(graph.player.engine.state.value.channelKey)
        assertTrue(graph.player.idleStopped.value)
        assertFalse("the screen may sleep", screenKeptOn())
        // Nothing counts while stopped: no question over the note.
        Thread.sleep(3_000)
        assertFalse(rule.onAllNodesWithTagExists("live_still_watching"))
        Remote.right() // any key
        rule.waitUntil(10_000) { graph.player.engine.state.value.isPlaying }
        rule.waitUntil(2_000) { !rule.onAllNodesWithTagExists("live_idle_stopped") }
        assertEquals(channel?.stableKey, graph.player.current.value?.stableKey)
        assertFalse(graph.player.idleStopped.value)
        rule.waitForIdle()
        assertFalse("Right only woke it, the guide didn't open", rule.onAllNodesWithTagExists("guide_screen"))
        assertTrue("playing again keeps the screen on", screenKeptOn())
    }

    @Test
    fun offAsksNothing() {
        watch(hours = 0)
        Thread.sleep(8_000) // well past "2 hours" and the countdown
        rule.waitForIdle()
        assertFalse(rule.onAllNodesWithTagExists("live_still_watching"))
        assertFalse(rule.onAllNodesWithTagExists("live_idle_stopped"))
        assertTrue(graph.player.engine.state.value.isPlaying)
        assertNotNull(graph.player.current.value)
    }
}
