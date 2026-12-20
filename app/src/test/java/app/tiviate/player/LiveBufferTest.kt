package app.tiviate.player

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rewind live TV (Tevium idea, 0.7.4): the live stream kept on the device as an HLS list the player can go back in. */
class LiveBufferTest {
    private val server = MockWebServer()
    private val dir = Files.createTempDirectory("live").toFile()
    private val video = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }
    private val routes = HashMap<String, () -> MockResponse>()
    /** Every path asked for, in order. */
    private val seen = CopyOnWriteArrayList<String>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                seen.add(path)
                return routes[path]?.invoke() ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        dir.deleteRecursively()
    }

    // On a Windows host the list is replaced by delete-then-rename, so a read can find no file for a moment: "not yet".
    private fun playlist(): String = runCatching { File(dir, "live.m3u8").readText() }.getOrDefault("")

    private fun waitFor(what: String, ms: Long = 10_000, check: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!check()) {
            assertTrue("waited for $what", System.currentTimeMillis() < until)
            Thread.sleep(50)
        }
    }

    @Test
    fun aPlainLiveStreamBecomesALocalListOfTwoSecondSegments() = runBlocking {
        // 12 s of stream, then the connection stays open (a live channel never ends by itself).
        routes["/live/1.ts"] = { MockResponse().setBody(Buffer().write(video.reduce(ByteArray::plus))).setHeader("Content-Type", "video/mp2t") }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000)
        val local = buffer.start(server.url("/live/1.ts").toString(), "Tiviate-test", emptyMap())
        assertTrue(local!!.startsWith("file:") && local.endsWith("live.m3u8"))
        waitFor("five segments") { playlist().split("#EXTINF").size - 1 >= 5 }
        val text = playlist()
        assertTrue(text.startsWith("#EXTM3U"))
        assertTrue("live: no end", "#EXT-X-ENDLIST" !in text)
        // Sedate box-fixes (P3): the first two close after 1 s each (TsSegmenter.START_RAMP), then 2 s as before.
        assertEquals(listOf("1.000", "1.000", "2.000", "2.000", "2.000"), Regex("""#EXTINF:([\d.]+),""").findAll(text).map { it.groupValues[1] }.toList().take(5))
        buffer.stop()
    }

    /**
     * The stream's clock starts over inside one connection (a restreamer switching source, a looping slate). The
     * segment across the jump claimed about 26.5 h: the window then dropped all but two segments, and the list's
     * target duration became 95444 s (an HLS player waits about that long between reloads of a live list).
     */
    @Test
    fun aClockThatStartsOverMidConnectionKeepsTheHistoryAndASaneList() = runBlocking {
        val twice = video.reduce(ByteArray::plus).let { it + it }
        routes["/live/twice.ts"] = { MockResponse().setBody(Buffer().write(twice)).setHeader("Content-Type", "video/mp2t") }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000)
        buffer.start(server.url("/live/twice.ts").toString(), "Tiviate-test", emptyMap())
        waitFor("eleven segments cut") { "seg_10.ts" in playlist() }
        buffer.stop()
        val text = playlist()
        assertEquals("the target duration stays about 2 s", "2", Regex("""#EXT-X-TARGETDURATION:(\d+)""").find(text)!!.groupValues[1])
        assertTrue("the earlier segments are kept", "#EXT-X-MEDIA-SEQUENCE:0\n" in text && "seg_0.ts" in text)
        assertEquals("the player is told the clock starts over", 1, Regex("#EXT-X-DISCONTINUITY\n").findAll(text).count())
        // (seg_7, not seg_6: the start ramp made the first 2 s two segments.)
        assertTrue("…at the segment after the jump", "#EXT-X-DISCONTINUITY\n#EXTINF:2.000,\nseg_7.ts" in text)
    }

    @Test
    fun onlyTheChosenWindowIsKeptOnTheDevice() = runBlocking {
        routes["/live/2.ts"] = { MockResponse().setBody(Buffer().write(video.reduce(ByteArray::plus))).setHeader("Content-Type", "video/mp2t") }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 4_000)
        buffer.start(server.url("/live/2.ts").toString(), "Tiviate-test", emptyMap())
        var kept = 0
        waitFor("the window moving on, its old segments deleted") {
            val text = playlist()
            kept = text.split("#EXTINF").size - 1
            "MEDIA-SEQUENCE:0\n" !in text && kept == dir.listFiles()!!.count { it.name.endsWith(".ts") }
        }
        buffer.stop()
        assertTrue("about 4 s kept: $kept", kept in 2..3)
    }

    /** At 20 Mbps two hours are about 18 GB: the buffer keeps no more than its byte cap, dropping the oldest first. */
    @Test
    fun noMoreThanTheByteCapIsKeptOnTheDevice() = runBlocking {
        val stream = video.reduce(ByteArray::plus)
        routes["/live/cap.ts"] = { MockResponse().setBody(Buffer().write(stream)).setHeader("Content-Type", "video/mp2t") }
        val cap = stream.size / 2L // about three of the six 2-second segments
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000, maxBytes = cap)
        buffer.start(server.url("/live/cap.ts").toString(), "Tiviate-test", emptyMap())
        waitFor("the fifth segment") { "seg_4.ts" in playlist() }
        buffer.stop()
        val kept = dir.listFiles()!!.filter { it.name.endsWith(".ts") }
        val listed = Regex("""seg_\d+\.ts""").findAll(playlist()).map { it.value }.toList()
        assertEquals("what is listed is what is kept", listed.sorted(), kept.map { it.name }.sorted())
        assertTrue("kept ${kept.sumOf { it.length() }} bytes, cap $cap", kept.sumOf { it.length() } <= cap)
        assertTrue("the newest stays", "seg_4.ts" in listed)
    }

    /** A run the system killed left its segments behind: the next start removes them, and nothing outside its folder. */
    @Test
    fun aStartRemovesAKilledRunsLeftoversAndNothingOutsideItsFolder() = runBlocking {
        val root = Files.createTempDirectory("cache").toFile()
        try {
            val own = File(root, "live").apply { mkdirs() }
            val leftover = File(own, "seg_812.ts").apply { writeBytes(video[0]) }
            val outside = File(root, "seg_1.ts").apply { writeText("someone else's") }
            routes["/live/left.ts"] = { MockResponse().setBody(Buffer().write(video.reduce(ByteArray::plus))).setHeader("Content-Type", "video/mp2t") }
            val buffer = LiveBuffer(own, OkHttpClient(), windowMs = 60_000)
            assertTrue(buffer.start(server.url("/live/left.ts").toString(), "Tiviate-test", emptyMap()) != null)
            buffer.stop()
            assertTrue("the leftover is gone", !leftover.exists())
            assertEquals("someone else's", outside.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun anHlsStreamHasItsSegmentsCopiedWithTheirLengths() = runBlocking {
        routes["/hls/index.m3u8"] = {
            MockResponse().setBody("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:4.000,\ns0.ts\n#EXTINF:4.000,\ns1.ts\n#EXTINF:3.500,\ns2.ts\n")
        }
        (0..2).forEach { n -> routes["/hls/s$n.ts"] = { MockResponse().setBody(Buffer().write(video[n])) } }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000)
        assertTrue(buffer.start(server.url("/hls/index.m3u8").toString(), "Tiviate-test", emptyMap()) != null)
        waitFor("three segments") { playlist().split("#EXTINF").size - 1 == 3 }
        assertEquals(listOf("4.000", "4.000", "3.500"), Regex("""#EXTINF:([\d.]+),""").findAll(playlist()).map { it.groupValues[1] }.toList())
        buffer.stop()
    }

    private fun hlsList(vararg sequences: Long): String =
        "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:${sequences.first()}\n" + sequences.joinToString("") { "#EXTINF:2.000,\ns$it.ts\n" }

    private fun segmentsIn(text: String) = text.split("#EXTINF").size - 1

    /** The source's encoder restarts (or fails over) and its list starts again from 0: Rewind keeps going, marked as a jump. */
    @Test
    fun anHlsListThatStartsAgainFromZeroKeepsFilling() = runBlocking {
        val list = AtomicReference(hlsList(500, 501, 502))
        routes["/hls/restart.m3u8"] = { MockResponse().setBody(list.get()) }
        (listOf(500L, 501, 502) + (0L..2)).forEach { n -> routes["/hls/s$n.ts"] = { MockResponse().setBody(Buffer().write(video[(n % 3).toInt()])) } }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000)
        assertTrue(buffer.start(server.url("/hls/restart.m3u8").toString(), "Tiviate-test", emptyMap()) != null)
        waitFor("the first three segments") { segmentsIn(playlist()) == 3 }
        list.set(hlsList(0, 1, 2))
        waitFor("the three after the restart") { segmentsIn(playlist()) == 6 }
        val text = playlist()
        assertEquals("one jump, before the first new segment", 1, text.split("#EXT-X-DISCONTINUITY\n").size - 1)
        assertTrue(text.indexOf("#EXT-X-DISCONTINUITY\n") < text.indexOf("seg_3."))
        Thread.sleep(2_500) // the same new list read again: nothing twice
        assertEquals(6, segmentsIn(playlist()))
        buffer.stop()
    }

    /** A lagging server answers a list a little older than the last one: nothing is copied twice and no jump is marked. */
    @Test
    fun aSlightlyOlderHlsListIsNotARestart() = runBlocking {
        val list = AtomicReference(hlsList(500, 501, 502))
        routes["/hls/stale.m3u8"] = { MockResponse().setBody(list.get()) }
        (497L..503).forEach { n -> routes["/hls/s$n.ts"] = { MockResponse().setBody(Buffer().write(video[(n % 3).toInt()])) } }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000)
        assertTrue(buffer.start(server.url("/hls/stale.m3u8").toString(), "Tiviate-test", emptyMap()) != null)
        waitFor("the first three segments") { segmentsIn(playlist()) == 3 }
        list.set(hlsList(497, 498, 499))
        Thread.sleep(2_500)
        assertEquals("an older list adds nothing", 3, segmentsIn(playlist()))
        list.set(hlsList(501, 502, 503))
        waitFor("the next new segment") { segmentsIn(playlist()) == 4 }
        Thread.sleep(1_500)
        val text = playlist()
        assertEquals(4, segmentsIn(text))
        assertTrue("no jump marked", "#EXT-X-DISCONTINUITY\n" !in text)
        buffer.stop()
    }

    /** Report #178 (0.9.0 crash): a ".m3u8" link that streams video was read whole as a playlist, 272 MB, out of memory. */
    @Test
    fun anM3u8LinkThatStreamsVideoIsBufferedAsAStream() = runBlocking {
        routes["/live/index.m3u8"] = {
            MockResponse().setBody(Buffer().write(video.reduce(ByteArray::plus))).setHeader("Content-Type", "application/vnd.apple.mpegurl")
        }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000)
        assertTrue(buffer.start(server.url("/live/index.m3u8").toString(), "Tiviate-test", emptyMap())!!.endsWith("live.m3u8"))
        waitFor("segments cut from the stream") { playlist().split("#EXTINF").size - 1 >= 3 }
        buffer.stop()
    }

    @Test
    fun aLinkThatDoesNotPlayGivesNoList() = runBlocking {
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000)
        assertNull("the channel then plays as usual", buffer.start(server.url("/missing.ts").toString(), "Tiviate-test", emptyMap()))
    }

    /** A quick channel change: the first channel giving up late must not stop the next channel's buffer. */
    @Test
    fun aChannelThatGivesUpAfterAZapDoesNotStopTheNextOne() = runBlocking {
        // Channel A trickles in far too slowly to ever have two segments; channel B streams as usual.
        routes["/zap/a.ts"] = { MockResponse().setBody(Buffer().write(video[0])).throttleBody(1_024, 250, TimeUnit.MILLISECONDS) }
        routes["/zap/b.ts"] = { MockResponse().setBody(Buffer().write(video.reduce(ByteArray::plus))).setHeader("Content-Type", "video/mp2t") }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000, startTimeoutMs = 1_500)
        val a = async(Dispatchers.IO) { buffer.start(server.url("/zap/a.ts").toString(), "Tiviate-test", emptyMap()) }
        waitFor("channel A connected") { "/zap/a.ts" in seen }
        val local = buffer.start(server.url("/zap/b.ts").toString(), "Tiviate-test", emptyMap())
        assertNull("channel A never became ready", a.await())
        assertTrue("channel B has its local list: $local", local != null && local.endsWith("live.m3u8"))
        delay(500)
        assertTrue("channel B is still being taken in after channel A gave up", buffer.alive)
        assertTrue("channel B's segments are there", playlist().split("#EXTINF").size - 1 >= 2)
        buffer.stop()
    }

    /** After a channel change the old HLS channel stops at once: nothing more fetched, nothing of it in the new list. */
    @Test
    fun afterAZapTheOldHlsChannelFetchesAndWritesNothingMore() = runBlocking {
        val mark = "CHANNEL-A".toByteArray()
        routes["/zapa/index.m3u8"] = {
            MockResponse().setBody("#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n" + (0..5).joinToString("") { "#EXTINF:2.000,\ns$it.ts\n" })
        }
        (0..5).forEach { n -> routes["/zapa/s$n.ts"] = { MockResponse().setBody(Buffer().write(mark + video[n % 3])).setBodyDelay(700, TimeUnit.MILLISECONDS) } }
        routes["/zapb/b.ts"] = { MockResponse().setBody(Buffer().write(video.reduce(ByteArray::plus))).setHeader("Content-Type", "video/mp2t") }
        fun channelASegments() = seen.count { it.startsWith("/zapa/s") }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000)
        val a = async(Dispatchers.IO) { buffer.start(server.url("/zapa/index.m3u8").toString(), "Tiviate-test", emptyMap()) }
        waitFor("channel A's first segment asked for") { channelASegments() >= 1 }
        val inFlight = channelASegments()
        val local = buffer.start(server.url("/zapb/b.ts").toString(), "Tiviate-test", emptyMap())
        assertTrue("channel B has its local list: $local", local != null)
        // Longer than one of channel A's segments takes, so a late one would have landed by now.
        delay(1_500)
        assertEquals("no channel A segment asked for after the change", inFlight, channelASegments())
        val fromA = dir.listFiles()!!.filter { it.isFile && it.readBytes().let { b -> b.size >= mark.size && b.copyOf(mark.size).contentEquals(mark) } }
        assertEquals("no channel A segment in channel B's folder", emptyList<String>(), fromA.map { it.name })
        val listed = Regex("^seg_\\S+$", RegexOption.MULTILINE).findAll(playlist()).map { it.value }.toList()
        assertTrue("channel B's list has its own segments: $listed", listed.size >= 2 && listed.all { File(dir, it).exists() })
        assertTrue("channel B is still being taken in", buffer.alive)
        assertNull("channel A was left before it was ready", a.await())
        buffer.stop()
    }

    /**
     * Sedate box-fixes (P3): a channel sent at its own pace (no head start from the provider) is ready to play about 2 s
     * after its first keyframe (two 1 s segments), not after two whole 2 s segments; the start's timing is told.
     */
    @Test
    fun aStreamSentInRealTimeIsReadyAfterAboutTwoSeconds() = runBlocking {
        val stream = video.reduce(ByteArray::plus) // 12 s
        val perSecond = stream.size / 12L
        routes["/live/rt.ts"] = {
            MockResponse().setBody(Buffer().write(stream)).setHeader("Content-Type", "video/mp2t").throttleBody(perSecond / 10, 100, TimeUnit.MILLISECONDS)
        }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000)
        val started = System.currentTimeMillis()
        val local = buffer.start(server.url("/live/rt.ts").toString(), "Tiviate-test", emptyMap())
        val readyMs = System.currentTimeMillis() - started
        assertTrue(local != null)
        // 2 s of media arrive in about 2 s (the stream opens on a keyframe); before, 4 s of media were needed first.
        assertTrue("ready after $readyMs ms", readyMs in 1_500L..3_300L)
        val t = buffer.startTiming!!
        assertTrue("first data told: $t", t.firstBytesMs in 0L..1_000L && buffer.firstBytesMs > 0)
        assertEquals(2, t.parts)
        assertEquals(2.0, t.media, 0.05)
        buffer.stop()
    }
}
