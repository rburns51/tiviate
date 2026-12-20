package app.tiviate

import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.EventLog
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sedate TV (splash-ready): on a cold start the start animation stays until the channel shows its picture (silent
 * meanwhile) or the guide is filled, then fades and says why in the event log. Sedate builds only (-Psedate).
 * No Compose semantics here: the animation runs every frame, so the test reads the player and the log instead.
 */
@RunWith(AndroidJUnit4::class)
class SedateSplashReadyTest {
    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val line = Regex("Start: Start animation shown for ([0-9.]+) s, ended: ([a-z ]+)")

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun <T> onMain(block: () -> T): T {
        var out: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { out = block() }
        @Suppress("UNCHECKED_CAST") return out as T
    }

    private fun startWith(fullscreen: Boolean) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Main", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = fullscreen, guideScreen = true) }
        }
    }

    /** Waits for the fade's log line; meanwhile, while the channel plays under the animation, it must be silent. */
    private fun awaitFade(silent: Boolean = true): Pair<Double, String> {
        val before = line.findAll(EventLog.text()).count()
        val until = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < until) {
            val (volume, playing) = onMain { graph.player.mainVolume() to graph.player.engine.state.value.isPlaying }
            val found = line.findAll(EventLog.text()).drop(before).firstOrNull()
            if (found != null) return found.groupValues[1].toDouble() to found.groupValues[2]
            if (silent && playing && volume != null) assertEquals("heard under the start animation", 0f, volume, 0f)
            Thread.sleep(30)
        }
        throw AssertionError("the start animation never faded")
    }

    @Test
    fun fullscreenStartWaitsForThePictureSilentlyThenGivesTheSoundBack() {
        assumeTrue(BuildConfig.SEDATE)
        startWith(fullscreen = true)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val (seconds, why) = awaitFade()
        assertTrue("shown $seconds s", seconds >= 2.5 && seconds <= 6.5)
        assertTrue("ended: $why", why == "ready" || why == "maximum" || why == "error")
        if (why == "ready") assertTrue(onMain { graph.player.firstPictureShown() })
        assertEquals("the viewer's volume is back", 1f, onMain { graph.player.mainVolume() } ?: 1f, 0f)
    }

    @Test
    fun guideStartWaitsForTheGuide() {
        assumeTrue(BuildConfig.SEDATE)
        startWith(fullscreen = false)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val (seconds, why) = awaitFade()
        assertEquals("ready", why)
        assertTrue("shown $seconds s", seconds >= 2.5 && seconds < 6.0)
        assertEquals("nothing was silenced", 1f, onMain { graph.player.mainVolume() } ?: 1f, 0f)
    }

    @Test
    fun aChannelLinkKeepsTheOldTiming() {
        assumeTrue(BuildConfig.SEDATE)
        startWith(fullscreen = true)
        val channel = runBlocking { graph.channels.byNumber(graph.settings.settings.first().activePlaylistId!!, 1)!! }
        graph.openChannel.value = channel.playlistId to channel.stableKey
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val (seconds, why) = awaitFade(silent = false)
        assertEquals("not applicable", why)
        assertTrue("shown $seconds s", seconds >= 2.5 && seconds < 4.0)
    }
}
