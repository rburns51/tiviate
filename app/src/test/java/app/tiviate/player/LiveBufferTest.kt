package app.tiviate.player

import java.io.File
import java.nio.file.Files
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

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = routes[request.requestUrl!!.encodedPath]?.invoke() ?: MockResponse().setResponseCode(404)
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
        assertEquals(List(5) { "2.000" }, Regex("""#EXTINF:([\d.]+),""").findAll(text).map { it.groupValues[1] }.toList().take(5))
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
        assertTrue("…at the segment after the jump", "#EXT-X-DISCONTINUITY\n#EXTINF:2.000,\nseg_6.ts" in text)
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
}
