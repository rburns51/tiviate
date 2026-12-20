package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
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
import kotlin.math.abs

/** Reddit (Mi Box S, 3 Dec): "Match refresh rate" did nothing on live MPEG-TS streams, which don't state a frame rate. */
@RunWith(AndroidJUnit4::class)
class RefreshRateTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    @Test
    fun aTsStreamThatDoesNotStateItsFrameRateStillGetsOne() {
        val id = runBlocking {
            val id = graph.playlists.addM3uUrl("TS", fixtures.url("/ts.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            id
        }
        runBlocking { graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, matchRefreshRate = true, refreshRateMatch = app.tiviate.data.RefreshRateMatch.SEAMLESS) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        // The test stream is 25 fps; only its frames say so.
        val got = runCatching { rule.waitUntil(10_000) { graph.player.engine.state.value.frameRate?.let { abs(it - 25f) < 0.01f } == true } }
        if (got.isFailure) {
            val stats = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().let { i -> var s: app.tiviate.player.PlaybackStats? = null; i.runOnMainSync { s = graph.player.engine.stats() }; s }
            org.junit.Assert.fail("frame rate ${graph.player.engine.state.value.frameRate}, stats $stats")
        }
    }
}
