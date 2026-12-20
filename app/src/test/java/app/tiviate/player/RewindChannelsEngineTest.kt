package app.tiviate.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import java.time.Duration
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/** Sedate TV, rewind across channels, in the player: zapping back to a kept channel, the five-second rule, the switch. */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class RewindChannelsEngineTest {
    private val server = MockWebServer()
    private val video = (0..2).map { java.io.File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
    private var engine: Media3Engine? = null
    private val slowAsked = java.util.concurrent.atomic.AtomicInteger()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.path!!.startsWith("/slow/")) {
                    slowAsked.incrementAndGet()
                    // Sedate box-fixes (P3): bytes from the start, but slowly: its first segments take several seconds.
                    MockResponse().setBody(okio.Buffer().write(video)).setHeader("Content-Type", "video/mp2t")
                        .throttleBody(800, 100, java.util.concurrent.TimeUnit.MILLISECONDS)
                } else if (request.path!!.startsWith("/live/")) {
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

    // Sedate TV (playback-fix): these lines have shown they carry two connections (else kept channels stay frozen).
    private fun engine(settings: AppSettings, provenTwo: Boolean = true) =
        Media3Engine(ApplicationProvider.getApplicationContext(), okhttp3.OkHttpClient(), settings).also { engine = it; if (provenTwo) it.rewindChannels.proveTwo(1) }

    /** Plays channel [n] and waits until the player has its local list. */
    private fun tune(e: Media3Engine, n: Int): String {
        val before = e.player.currentMediaItem
        e.rewindPlaylistId = 1
        e.play(url(n), emptyMap(), "ua", "live$n")
        val until = System.currentTimeMillis() + 15_000
        // The channel before goes on playing from its own list until this one's is ready.
        while (playing(e)?.startsWith("file:") != true || e.player.currentMediaItem === before) {
            assertTrue("waited for channel $n to play from its buffer", System.currentTimeMillis() < until)
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()
        }
        return playing(e)!!
    }

    private fun watch(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    /** Sedate TV (playback-fix): a line not known to carry two connections keeps the channel left frozen: what it has, no connection. */
    @Test
    fun onALineNotKnownToCarryTwoTheChannelLeftKeepsWhatItHasWithoutAConnection() {
        val e = engine(AppSettings(liveRewind = true, rewindChannels = 1), provenTwo = false)
        tune(e, 1)
        watch(6)
        tune(e, 2)
        assertEquals(listOf(url(1)), e.rewindChannels.keptLinks)
        assertTrue("the channel left no longer takes its stream in", e.rewindChannels.buffer(url(1))?.alive != true)
    }

    @Test
    fun zappingBackToAKeptChannelPlaysItsBufferAtOnce() {
        val e = engine(AppSettings(liveRewind = true, rewindChannels = 1))
        val a = tune(e, 1)
        watch(6)
        val b = tune(e, 2)
        assertNotEquals("the new channel has its own folder", a, b)
        assertEquals(listOf(url(1)), e.rewindChannels.keptLinks)
        assertTrue("the channel left is still taken in", e.rewindChannels.buffer(url(1))!!.alive)
        // Back to the first channel: its own list, at once, with what it kept.
        e.rewindPlaylistId = 1
        e.play(url(1), emptyMap(), "ua", "live1")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(a, playing(e))
        assertTrue(e.rewindBufferAlive)
        // The second channel was watched for under five seconds: it isn't kept.
        assertTrue(e.rewindChannels.keptLinks.isEmpty())
    }

    /** One connection: the channel left keeps what it had without its connection; back on it, it joins live after a marked gap. */
    @Test
    fun onAOneConnectionLineTheChannelLeftIsFrozenAndJoinsLiveAgainOnReturn() {
        val e = engine(AppSettings(liveRewind = true, rewindChannels = 1))
        e.rewindLines = { RewindKeepPolicy.Line(limit = 1, elsewhere = 0) }
        val a = tune(e, 1)
        watch(6)
        tune(e, 2)
        assertEquals(RewindKeepPolicy.Mode.FROZEN, e.rewindChannels.mode(url(1)))
        val frozen = e.rewindChannels.buffer(url(1))!!
        assertFalse("its connection is gone", frozen.alive)
        val list = java.io.File(java.net.URI(a))
        val kept = list.readLines().filter { it.startsWith("seg_") }
        assertTrue(kept.size >= 2)
        val back = tune(e, 1)
        assertEquals("its own list again", a, back)
        val lines = list.readLines()
        assertTrue("what it had is still there to go back in", lines.containsAll(kept))
        val lastKept = lines.indexOf(kept.last())
        val firstNew = lines.withIndex().firstOrNull { (i, l) -> i > lastKept && l.startsWith("seg_") }?.index ?: error("no new segment in\n${lines.joinToString("\n")}\nkept $kept")
        assertTrue("then a marked gap and live again", "#EXT-X-DISCONTINUITY" in lines.subList(lastKept, firstNew))
        assertTrue(e.rewindBufferAlive)
    }

    @Test
    fun aChannelWatchedForUnderFiveSecondsIsNotKept() {
        val e = engine(AppSettings(liveRewind = true, rewindChannels = 1))
        tune(e, 1)
        watch(4)
        tune(e, 2)
        assertTrue(e.rewindChannels.keptLinks.isEmpty())
    }

    @Test
    fun offByDefault() {
        val e = engine(AppSettings(liveRewind = true))
        tune(e, 1)
        watch(30)
        tune(e, 2)
        assertTrue(e.rewindChannels.keptLinks.isEmpty())
    }

    @Test
    fun stoppingThePlayerLetsGoOfTheKeptChannels() {
        val e = engine(AppSettings(liveRewind = true, rewindChannels = 2))
        tune(e, 1)
        watch(6)
        tune(e, 2)
        val kept = e.rewindChannels.buffer(url(1))!!
        e.stop() // multi-view, Stop, Home
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(e.rewindChannels.keptLinks.isEmpty())
        assertFalse(kept.alive)
    }

    /** The remote's "Rewind live TV on or off": off plays the channel on screen straight from the provider, and back on goes through the buffer again. */
    @Test
    fun theSwitchTakesEffectOnTheChannelOnScreen() {
        val on = AppSettings(liveRewind = true, rewindChannels = 1)
        val e = engine(on)
        tune(e, 1)
        watch(6)
        tune(e, 2)
        e.reconfigure(on.copy(liveRewind = false))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the provider's link", url(2), playing(e))
        assertFalse(e.rewindBufferAlive)
        assertTrue("kept channels go too", e.rewindChannels.keptLinks.isEmpty())
        e.reconfigure(on)
        assertTrue("the spinner shows while the buffer fills", e.state.value.isBuffering)
        val until = System.currentTimeMillis() + 15_000
        while (playing(e)?.startsWith("file:") != true) {
            assertTrue("back through the buffer", System.currentTimeMillis() < until)
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(e.rewindBufferAlive)
    }

    /**
     * Sedate box-fixes (P3): the "no picture 3.5 s after its buffer started while a kept channel is connected" rule took a
     * channel that was getting its bytes but had not closed its first segments yet for a refusal: it froze the kept
     * channel and started the new one again (another connection, its progress thrown away). Bytes mean it was accepted.
     */
    @Test
    fun aSlowButAcceptedStartIsNotTakenForARefusal() {
        app.tiviate.data.EventLog.init(ApplicationProvider.getApplicationContext())
        val e = engine(AppSettings(liveRewind = true, rewindChannels = 1))
        tune(e, 1)
        watch(6)
        e.rewindPlaylistId = 1
        e.play(server.url("/slow/3.ts").toString(), emptyMap(), "ua", "slow3")
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) { Thread.sleep(50); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        assertEquals("one connection for the new channel", 1, slowAsked.get())
        assertTrue("the kept channel is still connected", e.rewindChannels.buffer(url(1))?.alive == true)
        assertFalse(app.tiviate.data.EventLog.text().contains("slow to start while a kept channel"))
    }

    /**
     * Sedate box-fixes (P3): with one channel kept, A then B (both watched) then back to A: B was kept first, and keeping
     * only one let A go just before it was looked for, so A started afresh with none of its history (Streamer, 12/19).
     */
    @Test
    fun backToTheChannelBeforeWithOneKeptFindsItsHistory() {
        val e = engine(AppSettings(liveRewind = true, rewindChannels = 1))
        val a = tune(e, 1)
        watch(6)
        tune(e, 2)
        watch(6)
        e.rewindPlaylistId = 1
        e.play(url(1), emptyMap(), "ua", "live1")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("A's own list, at once", a, playing(e))
        assertEquals("B is the one kept now", listOf(url(2)), e.rewindChannels.keptLinks)
    }
}
