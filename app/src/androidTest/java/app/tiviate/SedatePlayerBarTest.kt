package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import app.tiviate.data.db.RecordingStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sedate TV's fullscreen bar on a TV, with the remote: Advanced unfolds in its own place and folds by itself, Sleep
 * Timer and Record lift their lists above the button, and the one line shows the rewind. `-e shots true` also saves
 * pictures to /sdcard/sedate-bar.
 */
@RunWith(AndroidJUnit4::class)
class SedatePlayerBarTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val ui get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    @Before
    fun setUp() {
        assumeTrue(BuildConfig.SEDATE)
        app.tiviate.ui.player.forcedOldOptionsPanel = false
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        app.tiviate.ui.player.forcedOldOptionsPanel = true
        scenario?.close()
        if (::fixtures.isInitialized) fixtures.shutdown()
    }

    private fun <T> onMain(block: () -> T): T {
        var out: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { out = block() }
        @Suppress("UNCHECKED_CAST") return out as T
    }

    private fun launch(list: String, rewind: Boolean = false) {
        runBlocking {
            // An earlier test's playlist (its server is gone) must not be the one the app starts on.
            graph.playlists.playlists.first().forEach { graph.playlists.delete(it.id) }
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url(list), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, wrapLists = false, liveRewind = rewind, panelTimeoutSec = 0, lastChannelKey = null, lastChannelPlaylistId = null) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(20_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    private fun shot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("shots") != "true") return
        rule.waitForIdle()
        Thread.sleep(900)
        ui.executeShellCommand("mkdir -p /sdcard/sedate-bar").close()
        ui.executeShellCommand("screencap -p /sdcard/sedate-bar/$name.png").close()
        Thread.sleep(700)
    }

    private fun exists(tag: String) = rule.onAllNodesWithTagExists(tag)
    private fun focused(tag: String) = runCatching { rule.onNodeWithTag(tag).assertIsFocused() }.isSuccess

    private fun openBar() {
        Remote.down()
        rule.waitUntil(5_000) { exists("sedate_bar") }
        rule.waitUntil(5_000) { focused("option_playpause") }
    }

    /** Right (or Left) along the bar until [tag] has the focus. */
    private fun goTo(tag: String, left: Boolean = false) {
        repeat(24) {
            if (focused(tag)) return
            if (left) Remote.left() else Remote.right()
            rule.waitForIdle()
        }
        throw AssertionError("could not reach $tag")
    }

    @Test
    fun theBarOpensOnPauseWithTheHiddenButtonsGone() {
        launch("/list.m3u")
        openBar()
        shot("1-bar")
        assertTrue(exists("option_record"))
        for (tag in listOf("option_exit", "option_zoom", "option_channels", "option_search", "option_settings")) assertFalse(tag, exists(tag))
        assertFalse("no second bar", exists("seek_bar"))
    }

    @Test
    fun advancedUnfoldsInItsPlaceAndFoldsFiveSecondsAfterTheFocusLeaves() {
        launch("/list.m3u")
        openBar()
        goTo("option_advanced")
        shot("2-advanced-folded")
        Remote.ok()
        rule.waitUntil(5_000) { focused("option_reload") }
        assertFalse("Advanced gives its place to its buttons", exists("option_advanced"))
        Remote.right(2)
        shot("3-advanced-open")
        // On one of them it stays, however long.
        Thread.sleep(6_000)
        assertFalse(exists("option_advanced"))
        // Off them for more than five seconds: folded, Advanced is back.
        goTo("option_sleep", left = true)
        Thread.sleep(3_000)
        assertFalse("not yet", exists("option_advanced"))
        rule.waitUntil(6_000) { exists("option_advanced") }
        assertTrue("the focus stays where the viewer is", focused("option_sleep"))
        // Back folds at once, with the focus on Advanced.
        goTo("option_advanced")
        Remote.ok()
        rule.waitUntil(5_000) { focused("option_reload") }
        Remote.back()
        rule.waitUntil(5_000) { focused("option_advanced") }
        assertTrue("the bar is still up", exists("sedate_bar"))
    }

    @Test
    fun sleepTimerIsAListAboveItsButton() {
        launch("/list.m3u")
        openBar()
        goTo("option_sleep")
        Remote.ok()
        rule.waitUntil(5_000) { focused("sleep_off") }
        shot("4-sleep")
        Remote.down(2)
        rule.waitUntil(3_000) { focused("sleep_30") }
        Remote.ok()
        rule.waitUntil(5_000) { !exists("sleep_popup") }
        assertTrue("the bar is still up", exists("sedate_bar"))
        rule.waitUntil(5_000) { focused("option_sleep") }
        assertEquals(30, graph.player.sleepMinutes.value)
        // Back closes the list and nothing else.
        Remote.ok()
        rule.waitUntil(5_000) { exists("sleep_popup") }
        Remote.back()
        rule.waitUntil(5_000) { !exists("sleep_popup") }
        assertTrue(exists("sedate_bar"))
        onMain { graph.player.setSleepTimer(null) }
    }

    @Test
    fun recordAsksHowLongAndARunningRecordingIsNotStoppedByOneOk() {
        launch("/list.m3u")
        openBar()
        goTo("option_record")
        Remote.ok()
        // The lowest row has the focus: to the programme's end. Longer ends are above it, four rows in view.
        rule.waitUntil(5_000) { focused("record_0") }
        shot("5-record")
        assertFalse("the longest is out of view", exists("record_120"))
        // Up walks the longer ends one by one; the list scrolls to show each.
        for (m in listOf(5, 10, 15, 30, 60, 90, 120)) {
            Remote.up()
            rule.waitUntil(5_000) { focused("record_$m") }
        }
        shot("5b-record-top")
        Remote.back()
        rule.waitUntil(5_000) { !exists("record_popup") }
        assertTrue(exists("sedate_bar"))
        assertTrue("nothing was booked", runBlocking { graph.db.recordings().observeAll().first() }.isEmpty())

        // A recording of this channel that runs (the test channel's own can't be recorded on the emulator).
        val ch = graph.player.current.value!!
        val now = System.currentTimeMillis()
        val before = now + 30 * 60_000
        val id = runBlocking {
            graph.db.recordings().insert(
                app.tiviate.data.db.RecordingEntity(
                    playlistId = ch.playlistId, stableKey = ch.stableKey, channelName = ch.name, title = "Show", startMs = now, stopMs = before, status = RecordingStatus.RECORDING,
                ),
            )
        }
        fun row() = runBlocking { graph.db.recordings().get(id) }!!
        // OK on Record: the lowest row, the one focused, keeps it going.
        rule.waitUntil(5_000) { focused("option_record") }
        Thread.sleep(500)
        Remote.ok()
        rule.waitUntil(5_000) { focused("recording_keep") }
        shot("6-recording")
        Remote.ok()
        rule.waitUntil(5_000) { !exists("recording_popup") }
        assertEquals(RecordingStatus.RECORDING, row().status)
        assertEquals(before, row().stopMs)
        // Two up is "Add 5 Min".
        Remote.ok()
        rule.waitUntil(5_000) { focused("recording_keep") }
        Remote.up(2)
        rule.waitUntil(3_000) { focused("recording_add_5") }
        Remote.ok()
        rule.waitUntil(5_000) { row().stopMs == before + 5 * 60_000 }
        assertEquals(RecordingStatus.RECORDING, row().status)
        // One up is "Stop Recording".
        rule.waitUntil(5_000) { !exists("recording_popup") }
        Remote.ok()
        rule.waitUntil(5_000) { focused("recording_keep") }
        Remote.up()
        rule.waitUntil(3_000) { focused("recording_stop") }
        Remote.ok()
        rule.waitUntil(15_000) { row().status != RecordingStatus.RECORDING }
        runBlocking { app.tiviate.data.record.Recordings.delete(ApplicationProvider.getApplicationContext(), id) }
    }

    @Test
    fun behindLiveTheOneLineShowsItAndBackToLiveSitsAfterPause() {
        launch("/livets.m3u", rewind = true)
        rule.waitUntil(20_000) { onMain { graph.player.engine.seekInfo() }?.let { it.live && it.durationMs >= 4_000 } == true }
        openBar()
        assertFalse("live: nothing says behind", exists("behind_live"))
        assertFalse(exists("option_live"))
        Remote.ok() // Pause
        rule.waitUntil(10_000) { exists("option_live") && exists("behind_live") }
        assertTrue(exists("live_tick"))
        assertTrue(exists("rewind_held"))
        shot("7-paused")
        Remote.right()
        assertTrue("Back to Live is the next button", focused("option_live"))
        Remote.ok()
        rule.waitUntil(10_000) { !exists("option_live") }
        rule.waitUntil(5_000) { focused("option_playpause") }
    }
}
