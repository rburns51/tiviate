package app.tiviate.player

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate live-speed: a stalled stream's connection is closed at once when the player moves on (one-connection lines). */
class CallGateTest {
    @Test
    fun aReadBlockedOnAStalledStreamEndsAtOnceAndNewCallsAreNotTouched() {
        val server = MockWebServer()
        // A few bytes, then nothing for a minute: the read blocks, as on a stalled provider.
        server.enqueue(MockResponse().setBody(okio.Buffer().write(ByteArray(64 * 1024))).throttleBody(1024, 60, TimeUnit.SECONDS))
        server.enqueue(MockResponse().setBody("next"))
        server.start()
        val gate = CallGate()
        val client = OkHttpClient.Builder().addInterceptor(gate).readTimeout(60, TimeUnit.SECONDS).build()
        val ended = CountDownLatch(1)
        var failure: Throwable? = null
        val reader = Thread {
            try {
                client.newCall(Request.Builder().url(server.url("/live/1.ts")).build()).execute().use { it.body.source().readByteArray() }
            } catch (e: IOException) { failure = e } finally { ended.countDown() }
        }
        reader.start()
        server.takeRequest(5, TimeUnit.SECONDS)
        Thread.sleep(300) // reading, blocked
        val old = gate.snapshot()
        assertEquals(1, old.size)
        // The next item's call, made after the snapshot, is not among the old ones.
        val next = client.newCall(Request.Builder().url(server.url("/live/2.ts")).build())
        val started = System.nanoTime()
        assertEquals(1, CallGate.close(old))
        assertTrue("the blocked read ended at once", ended.await(2, TimeUnit.SECONDS))
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2_000)
        assertTrue("it failed as cancelled: $failure", failure is IOException)
        assertEquals("next", next.execute().use { it.body.string() })
        server.shutdown()
    }
}
