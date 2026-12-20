package app.tiviate.ui.player

import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.player.CallGate
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Sedate box-fixes (P2): Back from multi-view returns to the main picture, opening nothing while it still plays. */
@RunWith(AndroidJUnit4::class)
class MultiViewExitTest {
    private val identity = listOf(0, 1, 2, 3)

    @Test
    fun backWithTheFocusOnTileTwoReturnsToTheMainPlayersChannelWithoutTuning() {
        // Round 4: "Full screen with a corner picture", main player in tile 0, NFL CHANNEL in tile 1, focus on tile 1.
        assertEquals(MultiViewExit(0, tune = false), MultiViewExit.of(identity, listOf(true, true, false, false), mainTile = 0, hasMain = true))
        // A grid has no big picture: the main player's tile is the main picture.
        assertEquals(MultiViewExit(0, tune = false), MultiViewExit.of(identity, listOf(true, true, true, true), mainTile = 0, hasMain = false))
        // The main player can sit in another tile than the first (a corner layout keeps it full size).
        assertEquals(MultiViewExit(2, tune = false), MultiViewExit.of(listOf(2, 1, 0, 3), listOf(true, true, true, false), mainTile = 2, hasMain = true))
    }

    @Test
    fun aTileMadeTheMainPictureIsTheOneShownFullScreen() {
        // One big and three small: Make main picture on tile 1 moved it to the big position; the main player is small now.
        assertEquals(MultiViewExit(1, tune = true), MultiViewExit.of(listOf(1, 0, 2, 3), listOf(true, true, true, false), mainTile = 0, hasMain = true))
    }

    @Test
    fun anEmptiedMainPictureFallsBackToAChannelOnScreen() {
        // The main picture was emptied (the main player stopped): the first picture with a channel opens.
        assertEquals(MultiViewExit(1, tune = true), MultiViewExit.of(identity, listOf(false, true, true, false), mainTile = null, hasMain = true))
        // An archive programme was playing (no main tile): the first tile opened it live as a tile.
        assertEquals(MultiViewExit(0, tune = true), MultiViewExit.of(identity, listOf(true, false, false, false), mainTile = null, hasMain = false))
        assertNull(MultiViewExit.of(identity, listOf(false, false, false, false), mainTile = null, hasMain = true))
    }

    /** The tiles' connections are closed when multi-view closes, even a read blocked on a stalled stream. */
    @Test
    fun leavingClosesTheTilesConnectionsAtOnce() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody(okio.Buffer().write(ByteArray(64 * 1024))).throttleBody(1024, 60, TimeUnit.SECONDS))
        server.start()
        val gate = CallGate()
        val client = OkHttpClient.Builder().addInterceptor(gate).readTimeout(60, TimeUnit.SECONDS).build()
        val ended = CountDownLatch(1)
        var failure: Throwable? = null
        Thread {
            try {
                client.newCall(Request.Builder().url(server.url("/live/tile2.ts")).build()).execute().use { it.body.source().readByteArray() }
            } catch (e: IOException) { failure = e } finally { ended.countDown() }
        }.start()
        server.takeRequest(5, TimeUnit.SECONDS)
        Thread.sleep(300)
        val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        TileCalls.register(player, gate)
        val started = System.nanoTime()
        assertEquals("one open connection closed", 1, TileCalls.stopAll(listOf(player)))
        assertTrue("the blocked read ended", ended.await(2, TimeUnit.SECONDS))
        assertTrue("at once: ${(System.nanoTime() - started) / 1_000_000} ms", System.nanoTime() - started < TimeUnit.SECONDS.toNanos(2))
        assertTrue(failure is IOException)
        player.release()
        server.shutdown()
    }
}
