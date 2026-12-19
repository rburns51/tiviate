package app.tiviate.player

import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV: one provider connection for a plain live link, read by the rewind buffer and the recorder at once. */
class StreamShareTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private val routes = HashMap<String, () -> MockResponse>()
    private val seen = CopyOnWriteArrayList<String>()
    private val share = StreamShare(retryMs = 50, fallBehindMs = 300, capacity = 4)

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
    fun tearDown() = server.shutdown()

    private fun open(url: String): Response = http.newCall(Request.Builder().url(url).build()).execute()

    /** [count] TS-like packets (188 bytes, sync byte first), numbered in their second byte. */
    private fun packets(count: Int, from: Int = 0) = ByteArray(count * 188) { i -> if (i % 188 == 0) 0x47 else ((from + i / 188) and 0x7F).toByte() }

    /** A response that sends [bytes] slowly and then keeps the connection open, as a live channel does. */
    private fun live(bytes: ByteArray) = MockResponse().setBody(Buffer().write(bytes)).throttleBody(188L * 10, 20, java.util.concurrent.TimeUnit.MILLISECONDS)

    private suspend fun StreamShare.Reader.readAll(bytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        withTimeout(10_000) {
            while (out.size() < bytes) {
                val c = read() ?: break
                out.write(c.bytes, 0, c.length)
            }
        }
        return out.toByteArray()
    }

    @Test
    fun aSecondReaderJoinsTheOpenConnectionInsteadOfOpeningAnother() = runBlocking(Dispatchers.IO) {
        routes["/live/1.ts"] = { live(packets(400)) }
        val url = server.url("/live/1.ts").toString()
        assertNull("nothing open yet", share.join(url))
        val first = share.adopt(url, "ua", emptyMap(), http, open(url))
        assertTrue(share.isOpen(url))
        first.readAll(188 * 20)
        val second = share.join(url)!!
        val got = second.readAll(188 * 50)
        assertEquals("one request to the provider", listOf("/live/1.ts"), seen)
        assertEquals("the joiner starts on a packet boundary", 0x47.toByte(), got[0])
        assertTrue("…and stays on them", got.indices.step(188).all { got[it] == 0x47.toByte() })
        first.close()
        second.close()
    }

    @Test
    fun theConnectionStaysWhileOneReaderIsLeftAndClosesWithTheLast() = runBlocking(Dispatchers.IO) {
        routes["/live/2.ts"] = { live(packets(2_000)) }
        val url = server.url("/live/2.ts").toString()
        val buffer = share.adopt(url, "ua", emptyMap(), http, open(url))
        val recorder = share.join(url)!!
        buffer.readAll(188 * 5)
        buffer.close() // the viewer changed channel
        val after = recorder.readAll(188 * 100)
        assertTrue("the recorder goes on reading", after.size >= 188 * 100)
        assertTrue(share.isOpen(url))
        recorder.close()
        withTimeout(2_000) { while (share.isOpen(url)) delay(10) }
        assertFalse("the last reader closes the connection", share.isOpen(url))
        assertEquals(listOf("/live/2.ts"), seen)
    }

    @Test
    fun aDroppedConnectionIsOpenedAgainAndEveryReaderIsToldOnce() = runBlocking(Dispatchers.IO) {
        var calls = 0
        routes["/live/3.ts"] = { calls++; MockResponse().setBody(Buffer().write(packets(10, calls * 10))) }
        val url = server.url("/live/3.ts").toString()
        val a = share.adopt(url, "ua", emptyMap(), http, open(url))
        val b = share.join(url)!!
        val marks = async {
            var n = 0
            withTimeout(10_000) { while (n < 2) { if (a.read()!!.newConnection) n++ } }
            n
        }
        var bMarks = 0
        withTimeout(10_000) { while (bMarks < 2) { if (b.read()!!.newConnection) bMarks++ } }
        assertEquals(2, marks.await())
        assertTrue("reconnected", seen.size >= 3)
        a.close(); b.close()
    }

    @Test
    fun aConnectionThatKeepsFailingEndsForEveryReader() = runBlocking(Dispatchers.IO) {
        var calls = 0
        routes["/live/4.ts"] = { if (calls++ == 0) MockResponse().setBody(Buffer().write(packets(2))) else MockResponse().setResponseCode(503) }
        val url = server.url("/live/4.ts").toString()
        val small = StreamShare(retryMs = 5, maxFailures = 3)
        val a = small.adopt(url, "ua", emptyMap(), http, open(url))
        var ended = false
        withTimeout(10_000) { while (true) { if (a.read() == null) { ended = true; break } } }
        assertTrue(ended)
        assertFalse(small.isOpen(url))
        assertEquals("the first and three more", 4, calls)
    }

    /** A recorder on a stalled USB drive must not hold the viewer's picture: it is let go after a while (and may join again). */
    @Test
    fun aReaderThatFallsBehindIsLetGoAndTheOtherGoesOn() = runBlocking(Dispatchers.IO) {
        routes["/live/5.ts"] = { MockResponse().setBody(Buffer().write(packets(5_000))) }
        val url = server.url("/live/5.ts").toString()
        val fast = share.adopt(url, "ua", emptyMap(), http, open(url))
        val slow = share.join(url)!!
        val got = fast.readAll(188 * 4_000)
        assertTrue("the reader that keeps up gets the stream", got.size >= 188 * 4_000)
        val error = runCatching { withTimeout(5_000) { while (true) slow.read() ?: break } }.exceptionOrNull()
        assertTrue("told it fell behind, was $error", error is StreamShare.FellBehind)
        fast.close()
    }

    @Test
    fun aSecondAdoptOfTheSameLinkClosesItsOwnConnectionAndJoins() = runBlocking(Dispatchers.IO) {
        routes["/live/6.ts"] = { live(packets(400)) }
        val url = server.url("/live/6.ts").toString()
        val a = share.adopt(url, "ua", emptyMap(), http, open(url))
        val extra = open(url)
        val b = share.adopt(url, "ua", emptyMap(), http, extra)
        val got = b.readAll(188 * 10)
        assertArrayEquals(byteArrayOf(0x47), byteArrayOf(got[0]))
        assertEquals("the extra connection was closed, nothing more asked", 2, seen.size)
        a.close(); b.close()
    }

    @Test
    fun theJoinerSkipsToThePacketBoundary() {
        assertEquals(0, StreamShare.skipToPacket(0))
        assertEquals(187, StreamShare.skipToPacket(1))
        assertEquals(1, StreamShare.skipToPacket(187))
        assertEquals(0, StreamShare.skipToPacket(188 * 7))
    }
}
