package app.tiviate.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.ui.player.SedateBar
import java.time.Duration
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/**
 * Sedate TV (round 8): the Pause button shows time behind live only after the viewer paused or rewound this channel, and
 * reads just "Pause" again after Back to Live or on another channel. The engine's "rewound" mark is what the bar reads.
 */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PauseBehindLiveTest {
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
    private fun idle(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private fun tune(e: Media3Engine, n: Int) {
        val before = e.player.currentMediaItem
        e.rewindPlaylistId = 1
        e.play(url(n), emptyMap(), "ua", "live$n")
        val until = System.currentTimeMillis() + 15_000
        while (playing(e)?.startsWith("file:") != true || e.player.currentMediaItem === before) {
            assertTrue("channel $n started from its buffer", System.currentTimeMillis() < until)
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun rewound(e: Media3Engine) = e.rewoundMark

    @Test
    fun timeBehindShowsOnlyAfterAPauseUntilLiveOrAnotherChannel() {
        val e = Media3Engine(ApplicationProvider.getApplicationContext(), okhttp3.OkHttpClient(), AppSettings(liveRewind = true, rewindChannels = 0))
            .also { engine = it }
        tune(e, 1)
        idle(3)
        // A fresh channel: a live stream plays a little behind its end by itself, and that is not "behind".
        assertTrue(!rewound(e))
        assertEquals(null, SedateBar.pauseValue(paused = false, archive = false, behindMs = SedateBar.behindMs(e.seekInfo()), own = "−0:19"))

        e.togglePause()
        idle(2)
        assertTrue("paused: behind live from here on", rewound(e))
        e.togglePause() // play on, behind live
        idle(1)
        assertTrue("playing on after the pause stays behind live", rewound(e))

        e.goLive()
        idle(1)
        assertTrue("Back to Live: just \"Pause\" again", !rewound(e))

        e.togglePause()
        idle(1)
        assertTrue(rewound(e))
        tune(e, 2)
        assertTrue("another channel starts at live", !rewound(e))
        assertNotEquals(true, e.state.value.isPaused)
    }
}
