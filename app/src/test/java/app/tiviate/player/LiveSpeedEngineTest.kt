package app.tiviate.player

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.RefreshRateMatch
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/** Sedate live-speed: the engine side of the five changes (the rules themselves have their own tests). */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class LiveSpeedEngineTest {
    private val log = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val video = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)

    private fun idleUntil(what: String, timeoutMs: Long = 15_000, done: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!done()) {
            assertTrue(what, System.currentTimeMillis() < until)
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** Item 5: Media3 never asks the screen by itself (QMS boxes switched on every channel); RefreshRateMatcher does, later. */
    @Test
    fun media3NeverAsksForAFrameRateByItself() {
        val engine = Media3Engine(context, OkHttpClient(), AppSettings())
        for (mode in RefreshRateMatch.entries) {
            engine.reconfigure(AppSettings(refreshRateMatch = mode, matchRefreshRate = mode != RefreshRateMatch.OFF))
            assertEquals(mode.name, C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, engine.player.videoChangeFrameRateStrategy)
        }
        engine.release()
    }

    /** Item 3: the main player's video renderer sizes adaptive decoders so the next channel can keep them. */
    @Test
    fun theVideoRendererIsTheOneThatKeepsItsDecoder() {
        val engine = Media3Engine(context, OkHttpClient(), AppSettings())
        val renderers = (0 until engine.player.rendererCount).map { engine.player.getRenderer(it) }
        assertTrue(renderers.joinToString { it.javaClass.simpleName }, renderers.any { it is ReusableVideoRenderer })
        assertEquals("one video renderer", 1, renderers.count { it.trackType == C.TRACK_TYPE_VIDEO && it is androidx.media3.exoplayer.video.MediaCodecVideoRenderer })
        engine.release()
    }

    /**
     * Item 3: with Rewind live TV on, a channel change used to stop the player, which let the video decoder go. Now the item
     * is only replaced: the player never goes idle, and the empty moment between the two is not taken for a stream that ended.
     */
    @Test
    fun aRewindChannelChangeReplacesTheItemWithoutStoppingThePlayer() {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(video)).setHeader("Content-Type", "video/mp2t")
                    .throttleBody(64_000, 100, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        server.start()
        val engine = Media3Engine(context, OkHttpClient(), AppSettings(liveRewind = true))
        engine.play(server.url("/live/1.ts").toString(), emptyMap(), "ua", "live1")
        idleUntil("channel 1 plays from its buffer") { engine.player.currentMediaItem?.localConfiguration?.uri?.scheme == "file" }
        val states = ArrayList<Int>()
        engine.player.addListener(object : Player.Listener { override fun onPlaybackStateChanged(s: Int) { states += s } })
        val before = engine.player
        engine.play(server.url("/live/2.ts").toString(), emptyMap(), "ua", "live2")
        assertNotEquals("not stopped", Player.STATE_IDLE, engine.player.playbackState)
        idleUntil("channel 2 plays from its buffer") { engine.player.currentMediaItem?.localConfiguration?.uri?.scheme == "file" }
        assertTrue("the same player", before === engine.player)
        assertTrue("never idle on the way: $states", Player.STATE_IDLE !in states)
        assertEquals("no reconnect for the empty moment", 0, engine.state.value.retrying)
        engine.release()
        server.shutdown()
    }

    /**
     * Items 3 and 6, one-connection lines: the channel being left had stalled (its read blocked). Media3 let go of it only
     * when the read timed out, so its connection stayed open next to the new channel's. Now it is closed at once.
     */
    @Test
    fun aStalledChannelsConnectionIsClosedBeforeTheNextOneOpens() {
        val opened = ConcurrentHashMap<String, Long>()
        val closed = ConcurrentHashMap<String, Long>()
        val server = ServerSocket(0)
        Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                Thread { serve(socket, opened, closed) }.start()
            }
        }.start()
        app.tiviate.data.EventLog.init(context)
        val engine = Media3Engine(context, OkHttpClient(), AppSettings())
        engine.play("http://127.0.0.1:${server.localPort}/live/a.ts", emptyMap(), "ua", "a")
        idleUntil("channel a connected") { opened["/live/a.ts"] != null }
        idleUntil("channel a's few bytes are read, then it stalls", 3_000) { System.currentTimeMillis() - opened.getValue("/live/a.ts") > 1_000 }
        assertTrue("a is still open: ${log.joinToString()} ${app.tiviate.data.EventLog.text().takeLast(1500)}", closed["/live/a.ts"] == null)
        val changedAt = System.currentTimeMillis()
        engine.play("http://127.0.0.1:${server.localPort}/live/b.ts", emptyMap(), "ua", "b")
        idleUntil("channel b connected") { opened["/live/b.ts"] != null }
        idleUntil("a's connection closed", 3_000) { closed["/live/a.ts"] != null }
        val aClosed = closed.getValue("/live/a.ts")
        assertTrue("closed at once (${aClosed - changedAt} ms), not when the 10 s read timed out", aClosed - changedAt < 1_500)
        // The server notices a close a moment after it happens; it was asked for before b connected.
        assertTrue("a closed ${aClosed - opened.getValue("/live/b.ts")} ms after b opened", aClosed <= opened.getValue("/live/b.ts") + 250)
        assertNotNull(engine.currentUrl)
        engine.release()
        server.close()
    }

    /** A tiny stream server: [video]'s first four packets for /live/a.ts then nothing (stalled, kept open); /live/b.ts streams slowly. */
    private fun serve(socket: Socket, opened: MutableMap<String, Long>, closed: MutableMap<String, Long>) {
        val input = socket.getInputStream().bufferedReader()
        val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return socket.close()
        while (input.readLine().let { it != null && it.isNotEmpty() }) Unit
        opened[path] = System.currentTimeMillis()
        log += "open $path"
        // The client closing its end ends this read: that moment is when the connection closed.
        Thread {
            runCatching { while (socket.getInputStream().read() >= 0) Unit }
            closed[path] = System.currentTimeMillis()
            log += "closed $path"
        }.start()
        runCatching {
            val out = socket.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nConnection: close\r\n\r\n".toByteArray())
            if (path.endsWith("a.ts")) {
                // A few packets, too few to find the tracks (Robolectric has no decoders: found tracks end in an error).
                out.write(video, 0, 4 * 188); out.flush()
                Thread.sleep(30_000) // stalled
            } else {
                var at = 0
                while (at < video.size) { val n = minOf(16 * 1024, video.size - at); out.write(video, at, n); out.flush(); at += n; Thread.sleep(100) }
            }
        }
        runCatching { socket.close() }
    }
}
