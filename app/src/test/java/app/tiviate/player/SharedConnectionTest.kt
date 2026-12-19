package app.tiviate.player

import app.tiviate.data.record.RecordingList
import app.tiviate.data.record.StreamRecorder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sedate TV (dvr-connection): recording the channel being watched with Rewind on uses the one connection the rewind
 * buffer already has, in every order, and the recording goes on when the viewer leaves the channel.
 */
class SharedConnectionTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    private val dir = Files.createTempDirectory("live").toFile()
    private val lists = Files.createTempDirectory("lists").toFile()
    private val share = StreamShare()
    /** 12 s of TS, sent at about 4x real time and then again, as a live channel that keeps going. */
    private val video = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
    private val seen = CopyOnWriteArrayList<String>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                seen.add(path)
                return if (path.startsWith("/live/")) MockResponse().setBody(Buffer().write(video + video + video)).setHeader("Content-Type", "video/mp2t")
                    .throttleBody(32 * 1024, 200, TimeUnit.MILLISECONDS)
                else MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        dir.deleteRecursively()
        lists.deleteRecursively()
    }

    private fun playlist(): String = runCatching { File(dir, "live.m3u8").readText() }.getOrDefault("")

    private fun segments() = playlist().split("#EXTINF").size - 1

    private suspend fun waitFor(what: String, ms: Long = 15_000, check: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!check()) {
            assertTrue("waited for $what", System.currentTimeMillis() < until)
            delay(50)
        }
    }

    private fun recorder() = StreamRecorder(http, share = share)

    @Test
    fun recordingTheChannelBeingWatchedOpensNoSecondConnection() = runBlocking(Dispatchers.IO) {
        val url = server.url("/live/news.ts").toString()
        val buffer = LiveBuffer(dir, http, windowMs = 60_000, share = share)
        assertTrue(buffer.start(url, "ua", emptyMap()) != null)
        val out = ByteArrayOutputStream()
        val list = RecordingList(RecordingList.dir(lists, 1)).also { it.start("file:/r/news.ts") }
        val bytes = recorder().record(url, "ua", emptyMap(), untilMs = System.currentTimeMillis() + 3_000, open = { out }, list = list)
        assertTrue("recorded: $bytes", bytes > 100_000 && out.size().toLong() == bytes)
        assertEquals("the recording starts on a packet", 0x47.toByte(), out.toByteArray()[0])
        assertEquals("one connection to the provider", listOf("/live/news.ts"), seen)
        assertTrue("the rewind buffer kept going", buffer.alive)
        buffer.stop()
    }

    @Test
    fun theRecordingGoesOnWhenTheViewerChangesChannel() = runBlocking(Dispatchers.IO) {
        val url = server.url("/live/sport.ts").toString()
        val buffer = LiveBuffer(dir, http, windowMs = 60_000, share = share)
        buffer.start(url, "ua", emptyMap())
        val out = ByteArrayOutputStream()
        val recording = async { recorder().record(url, "ua", emptyMap(), untilMs = System.currentTimeMillis() + 4_000, open = { out }) }
        waitFor("the recording to begin") { out.size() > 50_000 }
        // The viewer changes channel: the buffer lets go of the recorded channel's connection.
        val other = server.url("/live/films.ts").toString()
        assertTrue(buffer.start(other, "ua", emptyMap()) != null)
        val atChange = out.size()
        val total = recording.await()
        assertTrue("the recording went on after the change: $atChange then $total", total > atChange + 50_000)
        assertEquals("each channel connected once; the recording kept its connection", listOf("/live/sport.ts", "/live/films.ts"), seen)
        buffer.stop()
        waitFor("the recorded channel's connection to close") { !share.isOpen(url) }
    }

    @Test
    fun watchingAChannelBeingRecordedJoinsTheRecordingsConnection() = runBlocking(Dispatchers.IO) {
        val url = server.url("/live/music.ts").toString()
        val out = ByteArrayOutputStream()
        val recording = async { recorder().record(url, "ua", emptyMap(), untilMs = System.currentTimeMillis() + 5_000, open = { out }) }
        waitFor("the recording to begin") { out.size() > 10_000 }
        val buffer = LiveBuffer(dir, http, windowMs = 60_000, share = share)
        assertTrue("the channel plays from the buffer", buffer.start(url, "ua", emptyMap()) != null)
        recording.await()
        assertEquals("one connection", listOf("/live/music.ts"), seen)
        // The recording ended; the viewer still watches on the same connection.
        val before = segments()
        waitFor("the buffer to go on after the recording") { segments() > before }
        assertEquals(listOf("/live/music.ts"), seen)
        buffer.stop()
    }
}
