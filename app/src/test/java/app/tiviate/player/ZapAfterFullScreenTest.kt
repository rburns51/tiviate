package app.tiviate.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import java.time.Duration
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/**
 * Sedate TV (round 6): the guide's preview, full screen, then quick channel changes. On the box the first four changes after
 * full screen showed no picture for 12 to 13 s while the proxy sent data within 1 to 3 s: every stream (the channel being
 * watched, the kept Rewind channel, the one being left) shared one HTTP/2 connection, and the new channel waited behind the
 * others' bytes. Streams now use HTTP/1.1, a connection each ([StreamHttp]); the records also say Rewind was on and when the
 * first data came (they said "Rewind off" and no first data).
 */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class ZapAfterFullScreenTest {
    private val server = MockWebServer()
    private val video = (0..2).map { java.io.File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
    private var engine: Media3Engine? = null

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.path!!.startsWith("/live/")) {
                    MockResponse().setBody(okio.Buffer().write(video + video + video + video)).setHeader("Content-Type", "video/mp2t")
                        .throttleBody(16_000, 100, java.util.concurrent.TimeUnit.MILLISECONDS)
                } else MockResponse().setResponseCode(404)
        }
        server.start()
    }

    @After
    fun tearDown() {
        engine?.release()
        server.shutdown()
    }

    private fun url(n: Int) = server.url("/live/$n.ts").toString()
    private fun playing(e: Media3Engine): String? = e.player.currentMediaItem?.localConfiguration?.uri?.toString()

    /** Plays channel [n] and waits until the player plays it from its Rewind buffer. */
    private fun tune(e: Media3Engine, n: Int, started: () -> Unit = {}) {
        val before = e.player.currentMediaItem
        e.rewindPlaylistId = 1
        e.play(url(n), emptyMap(), "ua", "live$n")
        started()
        val until = System.currentTimeMillis() + 15_000
        while (playing(e)?.startsWith("file:") != true || e.player.currentMediaItem === before) {
            assertTrue("channel $n started from its buffer", System.currentTimeMillis() < until)
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun watch(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    @Test
    fun previewThenFullScreenThenQuickZapsEachStartWithRewindOnAndFirstData() {
        val e = Media3Engine(ApplicationProvider.getApplicationContext(), okhttp3.OkHttpClient(), AppSettings(liveRewind = true, rewindChannels = 1))
            .also { engine = it; it.rewindChannels.proveTwo(1) }
        // The guide's preview, then full screen (the same start goes on), watched long enough to be kept.
        tune(e, 1)
        watch(7)
        // Quick changes, as on the box: each starts from its own buffer, and its record tells the truth.
        for (n in 2..4) {
            // Round 6: a start still waiting for its first picture was recorded as "Rewind off".
            tune(e, n) { assertTrue("channel $n: Rewind on from the start", e.diag.snapshot()!!.rewind) }
            val record = e.diag.snapshot()
            assertNotNull(record)
            assertTrue("channel $n: the record says Rewind on", record!!.rewind)
            assertNotNull("channel $n: the record has the first data", record.firstDataMs)
            watch(1)
        }
        assertEquals("the first channel is the one kept", listOf(url(1)), e.rewindChannels.keptLinks)
    }

    @Test
    fun streamsUseHttp1SoNoChannelWaitsBehindAnother() {
        val shared = okhttp3.OkHttpClient()
        assertEquals(listOf(Protocol.HTTP_1_1), StreamHttp.of(shared).protocols)
        assertTrue("the app's other requests keep HTTP/2", Protocol.HTTP_2 in shared.protocols)
        val once = StreamHttp.of(shared)
        assertTrue("already HTTP/1.1: the same client", StreamHttp.of(once) === once)
        assertEquals("the dispatcher and pool stay shared", shared.connectionPool, once.connectionPool)
    }
}
