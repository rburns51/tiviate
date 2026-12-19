package app.tiviate

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import app.tiviate.player.PlaybackIssue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * "Can't reach the stream" says Tiviate keeps trying automatically. It gave up for good once the card came up (31 s of
 * reconnects); now the card presses Try again by itself, after 15 s, then 30 s, never while a connection is being tried.
 */
@RunWith(AndroidJUnit4::class)
class KeepTryingCardTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/unreachable.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun cardUp() = rule.onAllNodesWithTagExists("error_card") && graph.player.engine.state.value.issue == PlaybackIssue.NO_CONNECTION

    /**
     * While the card shows, nothing starts until its [pauseMs] is nearly over; just after it, the card has started one new
     * connection. Effect delays run on the test's clock, which only moves with frames: it is moved on instead of waiting.
     */
    private fun triesAgainAfter(pauseMs: Long) {
        rule.waitUntil(60_000) { cardUp() }
        val starts = graph.player.engine.startCount
        rule.mainClock.advanceTimeBy(pauseMs - 2_000)
        assertEquals("no connection while the card waits", starts, graph.player.engine.startCount)
        assertTrue("the card is still up", cardUp())
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitUntil(5_000) { graph.player.engine.startCount > starts }
        assertEquals("exactly one new connection", starts + 1, graph.player.engine.startCount)
    }

    @Test
    fun theCantReachCardTriesAgainByItselfSlowerEachTime() {
        triesAgainAfter(15_000)
        triesAgainAfter(30_000) // the card came back: 30 s now, not 15 s again
    }
}
