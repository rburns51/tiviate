package app.tiviate

import android.app.UiAutomation
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import app.tiviate.player.StillWatchingLive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** "Still watching?" on a phone (-e phone true): a tap answers, and a tap brings a stopped channel back. */
@RunWith(AndroidJUnit4::class)
class PhoneStillWatchingLiveTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private var fixtures: FixtureServer? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val ui get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        ui.setRotation(UiAutomation.ROTATION_FREEZE_0)
        val server = FixtureServer().start().also { fixtures = it }
        // "Hours" of a second, a countdown of a few seconds.
        StillWatchingLive.hourMs = 1_000L
        StillWatchingLive.countdownMs = 4_000L
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", server.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = false, stillWatchingLiveHours = 2) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_channel_0") }
    }

    @After
    fun tearDown() {
        if (fixtures == null) return
        StillWatchingLive.hourMs = 3_600_000L
        StillWatchingLive.countdownMs = 60_000L
        runBlocking { graph.settings.update { it.copy(stillWatchingLiveHours = 0) } }
        ui.setRotation(UiAutomation.ROTATION_UNFREEZE)
        scenario?.close()
        fixtures?.shutdown()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(600)
        ui.executeShellCommand("mkdir -p /sdcard/tiviate-phone").close()
        ui.executeShellCommand("screencap -p /sdcard/tiviate-phone/$name.png").close()
        Thread.sleep(300)
    }

    @Test
    fun aTapAnswersAndATapBringsAStoppedChannelBack() {
        rule.onNodeWithTag("phone_channel_0").performClick()
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        val channel = graph.player.current.value
        // Asked after two idle "hours"; a tap on Keep watching answers and the channel plays on.
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("live_still_watching") }
        rule.onNodeWithTag("choice_Keep watching").performClick()
        rule.waitUntil(2_000) { !rule.onAllNodesWithTagExists("live_still_watching") }
        assertEquals(channel?.stableKey, graph.player.current.value?.stableKey)
        assertTrue(graph.player.engine.state.value.isPlaying)

        // Asked again; no answer: the stream stops and a note says so.
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("live_still_watching") }
        shot("still-watching-prompt")
        rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("live_idle_stopped") }
        assertNull(graph.player.current.value)
        assertTrue(graph.player.idleStopped.value)
        shot("still-watching-stopped")
        rule.onNodeWithTag("choice_Keep watching").performClick()
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitUntil(2_000) { !rule.onAllNodesWithTagExists("live_idle_stopped") }
        assertEquals(channel?.stableKey, graph.player.current.value?.stableKey)
        assertFalse(graph.player.idleStopped.value)
    }
}
