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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Right held in an archived programme skips ahead to its end, where the channel carries on live. The same held
 * Right used to open the guide on its next repeat; only a fresh press of Right does that now.
 */
@RunWith(AndroidJUnit4::class)
class ArchiveHeldRightTest {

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

    @Test
    fun heldRightReachingLiveDoesNotOpenTheGuide() {
        // Aurora News keeps an archive: three minutes of it from two hours ago.
        val channel = graph.player.current.value!!
        val playlist = runBlocking { graph.playlists.get(channel.playlistId) }
        val start = System.currentTimeMillis() - 2 * 3_600_000L
        rule.runOnUiThread { org.junit.Assert.assertTrue(graph.player.playCatchup(channel, playlist, "Aired", start, start + 180_000L)) }
        rule.waitUntil(15_000) { graph.player.catchup.value != null && graph.player.engine.state.value.isPlaying }
        // The archive's own stream, ready to skip in (the live one's isPlaying may still have been true above).
        rule.waitUntil(15_000) {
            var seekable = false
            rule.runOnUiThread { seekable = graph.player.engine.seekInfo() != null && graph.player.engine.state.value.channelKey?.contains("@") == true }
            seekable
        }
        rule.waitForIdle()

        // Held until the archive has ended and the channel plays live, with repeats still coming.
        Remote.hold(KeyEvent.KEYCODE_DPAD_RIGHT, holdMs = 3_000)
        rule.waitForIdle()
        assertNull("the archive ended: live again", graph.player.catchup.value)
        assertFalse("the held Right did not open the guide", rule.onAllNodesWithTagExists("guide_screen"))

        // A fresh press does what Right does on live TV.
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
    }
}
