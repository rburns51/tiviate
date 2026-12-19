package app.tiviate.player

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV, rewind across channels: what [RewindChannels] needs from one [LiveBuffer]. */
class LiveBufferKeepTest {
    private val server = MockWebServer()
    private val dir = Files.createTempDirectory("live").toFile()
    private val video = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
    private val routes = HashMap<String, () -> MockResponse>()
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

    private fun playlist(): String = runCatching { File(dir, "live.m3u8").readText() }.getOrDefault("")
    private fun segments(): List<String> = playlist().lines().filter { it.startsWith("seg_") }

    private fun waitFor(what: String, ms: Long = 10_000, check: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!check()) {
            assertTrue("waited for $what", System.currentTimeMillis() < until)
            Thread.sleep(50)
        }
    }

    /**
     * A frozen channel (kept without its connection) the viewer comes back to: what it had stays, the new stream follows
     * after a gap the player is told about, and the list it hands back starts only once new segments are there.
     */
    @Test
    fun aStoppedBufferResumedKeepsWhatItHadAndMarksTheGap() = runBlocking {
        routes["/live/1.ts"] = { MockResponse().setBody(Buffer().write(video)).setHeader("Content-Type", "video/mp2t") }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 10 * 60_000)
        assertTrue(buffer.start(server.url("/live/1.ts").toString(), "ua", emptyMap()) != null)
        waitFor("five segments") { segments().size >= 5 }
        buffer.stop()
        assertFalse(buffer.alive)
        val before = segments()
        assertTrue(buffer.bytesKept > 0)
        val local = buffer.start(server.url("/live/1.ts").toString(), "ua", emptyMap(), keep = true)
        assertTrue(local != null)
        val after = playlist().lines()
        assertTrue("the old segments are still there", after.containsAll(before))
        val firstNew = after.indexOfFirst { it.startsWith("seg_") && it !in before }
        assertTrue("new segments follow", firstNew > 0)
        assertEquals("the gap is marked", "#EXT-X-DISCONTINUITY", after[firstNew - 2])
        assertTrue("at least two new segments before it plays", segments().count { it !in before } >= 2)
        buffer.clear()
    }

    /** A kept channel never reconnects: on a one-connection line it would push the viewer's channel off. A drop freezes it. */
    @Test
    fun aBufferInTheBackgroundStopsInsteadOfReconnecting() = runBlocking {
        routes["/live/1.ts"] = { MockResponse().setBody(Buffer().write(video)).setHeader("Content-Type", "video/mp2t") }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 10 * 60_000)
        assertTrue(buffer.start(server.url("/live/1.ts").toString(), "ua", emptyMap()) != null)
        buffer.background = true
        // The 12 s of stream end: the connection is gone.
        waitFor("the buffer to stop") { !buffer.alive }
        Thread.sleep(4_000) // longer than the reconnect pause
        assertEquals("one connection, never opened again", 1, seen.count { it == "/live/1.ts" })
        assertTrue("what it had stays", segments().size >= 5)
        buffer.clear()
    }

    /** The provider's answer to a start that failed, so a refusal can be told from a missing link. */
    @Test
    fun aRefusedStartKeepsTheProvidersAnswer() = runBlocking {
        routes["/live/1.ts"] = { MockResponse().setResponseCode(403) }
        val buffer = LiveBuffer(dir, OkHttpClient(), windowMs = 60_000)
        assertNull(buffer.start(server.url("/live/1.ts").toString(), "ua", emptyMap()))
        assertEquals(403, buffer.lastHttpCode)
        routes["/live/1.ts"] = { MockResponse().setBody(Buffer().write(video)).setHeader("Content-Type", "video/mp2t") }
        assertTrue(buffer.start(server.url("/live/1.ts").toString(), "ua", emptyMap()) != null)
        assertNull("a start that worked has no failure", buffer.lastHttpCode)
        buffer.clear()
    }
}
