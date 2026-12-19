package app.tiviate.data.record

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A recording whose stream goes away for longer than the recorder's own retries (the box's network drops, the provider
 * stops answering) waits for it and carries on in the same file until the programme's end. The stream is a local test
 * server; the clock is the test's own, so minutes pass at once.
 */
class RecordingResumeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private var now = 1_000_000L
    private val pause: suspend (Long) -> Unit = { now += it }
    private val asked = AtomicInteger()
    private val a = ByteArray(188 * 10) { 'A'.code.toByte() }
    private val b = ByteArray(188 * 10) { 'B'.code.toByte() }

    @After
    fun tearDown() = server.shutdown()

    /** The stream: [a] at first, then away (503) for requests up to [awayUntil], then [b]. */
    private fun stream(awayUntil: Int, away: () -> MockResponse = { MockResponse().setResponseCode(503) }) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (val n = asked.incrementAndGet()) {
                1 -> MockResponse().setHeader("Content-Type", "video/mp2t").setBody(Buffer().write(a).write(ByteArray(50) { 'x'.code.toByte() })) // ends mid-packet
                in 2..awayUntil -> away()
                else -> MockResponse().setHeader("Content-Type", "video/mp2t").setBody(Buffer().write(b))
            }
        }
        server.start()
    }

    /** As the recording worker does: one file, added to after a drop, cut back to whole packets first. */
    private class Target(val dir: File) {
        var file: File? = null
        var drops = 0
        val open: (String) -> OutputStream = { ext ->
            val going = file?.takeIf { it.isFile && it.length() > 0 }
            if (going != null) FileOutputStream(going, true).buffered() else File(dir, "rec.$ext").also { file = it }.outputStream().buffered()
        }
        suspend fun onDrop(e: IOException) { drops++; file?.let { Recordings.trimToPackets(it) } }
    }

    private fun record(untilMs: Long, target: Target, online: () -> Boolean = { true }) = runBlocking {
        RecordingResume.untilTheEnd(untilMs, clock = { now }, online = { online() }, pause = pause, onDrop = target::onDrop) {
            StreamRecorder(OkHttpClient(), clock = { now }, pause = pause).record(server.url("/live.ts").toString(), "UA", emptyMap(), untilMs, target.open)
        }
    }

    @Test
    fun aStreamAwayForMinutesIsWaitedForAndTheRecordingGoesOnInTheSameFile() {
        stream(awayUntil = 60) // about three minutes of a refusing server
        val target = Target(tmp.root)
        record(now + 30 * 60_000, target)
        val bytes = target.file!!.readBytes()
        assertTrue("it waited at least once", target.drops >= 1)
        assertTrue("what came before is kept whole, without its partial packet", bytes.copyOfRange(0, a.size).contentEquals(a))
        assertTrue("what came after is added to it", bytes.size > a.size && bytes.drop(a.size).all { it == 'B'.code.toByte() })
        assertEquals("whole packets only", 0, bytes.size % 188)
        assertEquals("one file for the whole recording", 1, tmp.root.listFiles()!!.count { it.extension == "ts" })
    }

    @Test
    fun whileTheBoxHasNoNetworkItWaitsWithoutAskingTheServer() {
        stream(awayUntil = 9) // the recorder's own retries, then back
        val target = Target(tmp.root)
        var offlineChecks = 0
        // The network is away for the first five looks.
        record(now + 30 * 60_000, target) { ++offlineChecks > 5 }
        assertTrue(offlineChecks > 5)
        assertTrue(target.file!!.readBytes().any { it == 'B'.code.toByte() })
    }

    @Test
    fun aStreamThatNeverComesBackEndsAtTheProgrammesEndWithWhatWasSaved() {
        stream(awayUntil = Int.MAX_VALUE)
        val target = Target(tmp.root)
        val end = now + 10 * 60_000
        try {
            record(end, target)
            fail("it ends with the failure, as before")
        } catch (e: IOException) {
            assertTrue(RecordingResume.passing(e))
        }
        assertTrue("it kept trying until the end", now >= end - RecordingResume.END_MARGIN_MS)
        assertTrue(target.file!!.readBytes().copyOfRange(0, a.size).contentEquals(a))
    }

    @Test
    fun aRefusalEndsTheRecordingAtOnceAsBefore() {
        stream(awayUntil = Int.MAX_VALUE) { MockResponse().setResponseCode(403) }
        val target = Target(tmp.root)
        val start = now
        try { record(now + 30 * 60_000, target); fail() } catch (e: IOException) { assertFalse(RecordingResume.passing(e)) }
        // The recorder's own reconnects can't tell a refusal from a drop; the first new connection can, and it ends there.
        assertEquals("one wait at most", 1, target.drops)
        assertTrue(now - start < 2 * 60_000)
    }

    @Test
    fun whatCountsAsAFailureThatMayPass() {
        assertTrue(RecordingResume.passing(IOException("The stream kept stopping")))
        assertTrue(RecordingResume.passing(java.net.UnknownHostException("h")))
        assertTrue(RecordingResume.passing(java.net.SocketTimeoutException()))
        assertTrue(RecordingResume.passing(IOException("x", java.net.ConnectException())))
        assertTrue(RecordingResume.passing(HttpStatusException(503)))
        assertTrue(RecordingResume.passing(HttpStatusException(429)))
        assertFalse(RecordingResume.passing(HttpStatusException(404)))
        assertFalse(RecordingResume.passing(HttpStatusException(401)))
        assertFalse(RecordingResume.passing(IOException("This stream is encrypted and can't be recorded")))
        assertFalse(RecordingResume.passing(IOException("No space left on device")))
    }

    @Test
    fun theViewerStoppingItIsNeverTurnedIntoAWait() {
        val target = Target(tmp.root)
        try {
            runBlocking {
                RecordingResume.untilTheEnd(now + 60_000, clock = { now }, online = { true }, pause = pause, onDrop = target::onDrop) { throw StoppedByViewer() }
            }
            fail()
        } catch (e: StoppedByViewer) {
            assertEquals(0, target.drops)
        }
    }
}
