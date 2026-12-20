package app.tiviate.player

import app.tiviate.player.RewindKeepPolicy.Config
import app.tiviate.player.RewindKeepPolicy.Line
import app.tiviate.player.RewindKeepPolicy.Mode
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV, rewind across channels: kept buffers, connected or frozen, with real buffers on a local server. */
class RewindChannelsTest {
    private val server = MockWebServer()
    private val root = Files.createTempDirectory("rewind").toFile()
    private val video = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
    private val seen = CopyOnWriteArrayList<String>()
    private var clock = 1_000_000L
    private val channels = RewindChannels(root) { clock }
    private val config = Config(channels = 2, keepForMs = 60_000)
    private val open: (Long?) -> Line = { Line(limit = null, elsewhere = 0) }

    init {
        channels.proveTwo(1) // Sedate TV (playback-fix): these lines have shown they carry two connections
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen.add(request.requestUrl!!.encodedPath)
                // A live channel: a slow, steady stream (about 4 s of it a second), so it is still connected while the test looks.
                return MockResponse().setBody(Buffer().write(video + video + video + video)).setHeader("Content-Type", "video/mp2t")
                    .throttleBody(16_000, 100, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        channels.clear()
        server.shutdown()
        root.deleteRecursively()
    }

    private fun url(n: Int) = server.url("/live/$n.ts").toString()

    /** A buffer playing channel [n], as the engine has it. */
    private fun playing(n: Int, current: LiveBuffer? = null): Pair<LiveBuffer, String> = runBlocking {
        val buffer = LiveBuffer(channels.freeDir(current), OkHttpClient(), windowMs = 10 * 60_000)
        buffer to buffer.start(url(n), "ua", emptyMap())!!
    }

    @Test
    fun aKeptChannelGoesOnFillingAndPlaysAtOnceWhenTheViewerComesBack() {
        val (a, local) = playing(1)
        assertTrue(channels.leave(a, url(1), local, 1, watchedMs = 30_000, current = 1, config = config, line = open))
        assertEquals(Mode.LIVE, channels.mode(url(1)))
        val (b, _) = playing(2)
        assertNotEquals("each buffer has its own folder", a.dir, b.dir)
        val before = a.bytesKept
        Thread.sleep(1_500)
        assertTrue("still filling in the background", a.alive && a.bytesKept > before)
        val back = channels.take(url(1), 10 * 60_000)
        assertNotNull(back)
        assertTrue(back!!.first === a)
        assertEquals("its list plays at once", local, back.second)
        assertFalse(a.background)
        assertTrue(channels.isEmpty)
        a.clear(); b.clear()
    }

    @Test
    fun onAOneConnectionLineTheChannelLeftKeepsItsFilesWithoutItsConnection() {
        val (a, local) = playing(1)
        val requests = seen.size
        assertTrue(channels.leave(a, url(1), local, 1, watchedMs = 30_000, current = 1, config = config, line = { Line(limit = 1, elsewhere = 0) }))
        assertEquals(Mode.FROZEN, channels.mode(url(1)))
        assertFalse("its connection is gone before the next channel opens one", a.alive)
        Thread.sleep(500)
        assertEquals("never opened again", requests, seen.size)
        assertTrue(File(a.dir, "live.m3u8").exists())
        val back = channels.take(url(1), 10 * 60_000)!!
        assertNull("frozen: started again with what it kept", back.second)
        a.clear()
    }

    @Test
    fun aChannelWatchedLessThanFiveSecondsIsLeftToTheCaller() {
        val (a, local) = playing(1)
        assertFalse(channels.leave(a, url(1), local, 1, watchedMs = 2_000, current = 1, config = config, line = open))
        assertTrue(channels.isEmpty)
        a.clear()
    }

    @Test
    fun aRefusedStartFreezesTheConnectedChannelsOnThatLine() {
        val (a, local) = playing(1)
        channels.leave(a, url(1), local, 1, watchedMs = 30_000, current = 1, config = config, line = open)
        assertTrue("try the viewer's channel again", channels.startFailed(1, 458))
        assertFalse(a.alive)
        assertEquals(Mode.FROZEN, channels.mode(url(1)))
        assertFalse("nothing more to free", channels.startFailed(1, 458))
    }

    @Test
    fun timeOverDeletesTheKeptChannelAndItsFolder() {
        val (a, local) = playing(1)
        channels.leave(a, url(1), local, 1, watchedMs = 30_000, current = 1, config = config, line = open)
        clock += 60_000
        channels.review(config, current = 1, line = open, currentBytes = 0)
        assertTrue(channels.isEmpty)
        assertFalse(a.alive)
        assertFalse(a.dir.exists())
    }

    @Test
    fun aKeptChannelPushedOffAsTheViewersChannelStartsIsFrozenAndTheLineIsLeftAlone() {
        val (a, local) = playing(1)
        channels.leave(a, url(1), local, 1, watchedMs = 30_000, current = 1, config = config, line = open)
        channels.started(1)
        a.stop() // the provider closed it: a kept channel doesn't reconnect
        channels.review(config, current = 1, line = open, currentBytes = 0)
        assertEquals(Mode.FROZEN, channels.mode(url(1)))
        // The next channel left on that line is frozen from the start.
        val (b, localB) = playing(2, current = a)
        channels.leave(b, url(2), localB, 1, watchedMs = 30_000, current = 1, config = config, line = open)
        assertEquals(Mode.FROZEN, channels.mode(url(2)))
    }

    @Test
    fun turningTheSettingOffDropsThemAll() {
        val (a, local) = playing(1)
        channels.leave(a, url(1), local, 1, watchedMs = 30_000, current = 1, config = config, line = open)
        channels.clear()
        assertTrue(channels.isEmpty)
        assertFalse(a.dir.exists())
    }
}
