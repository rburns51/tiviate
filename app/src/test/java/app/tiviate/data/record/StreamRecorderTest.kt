package app.tiviate.data.record

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamRecorderTest {
    private val server = MockWebServer()
    private val routes = HashMap<String, (RecordedRequest) -> MockResponse>()
    private var now = 0L
    private val recorder = StreamRecorder(OkHttpClient(), clock = { now }, pause = { now += it })

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                routes[request.requestUrl?.encodedPath.orEmpty()]?.invoke(request) ?: MockResponse().setResponseCode(404)
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun body(text: String, type: String = "application/octet-stream") = MockResponse().setBody(text).setHeader("Content-Type", type)

    private fun record(path: String, untilMs: Long): Pair<String, String> {
        val out = ByteArrayOutputStream()
        var ext = ""
        runBlocking { recorder.record(server.url(path).toString(), "Tiviate-test", emptyMap(), untilMs, { e -> ext = e; out }) }
        return ext to out.toString(Charsets.UTF_8)
    }

    @Test
    fun aPlainStreamIsReopenedWhenItDropsUntilTheEndTime() {
        routes["/live/1.ts"] = { body("TSDATA", "video/mp2t") } // each connection ends after a few bytes
        val (ext, data) = record("/live/1.ts", untilMs = 7_000)
        assertEquals("ts", ext)
        assertEquals("three connections (0 s, 3 s, 6 s)", "TSDATA".repeat(3), data)
    }

    /** A box just woken has no Wi-Fi for a moment, or the server answers 503: the first connection is tried again too. */
    @Test
    fun aRecordingWhoseFirstConnectionFailsTriesAgain() {
        var calls = 0
        routes["/live/2.ts"] = { if (++calls == 1) MockResponse().setResponseCode(503) else body("TSDATA", "video/mp2t") }
        val result = runCatching { record("/live/2.ts", untilMs = 4_000) }.getOrElse { it }
        assertEquals("503 at 0 s, the stream at 3 s", "ts" to "TSDATA", result)
    }

    @Test
    fun anHlsRecordingWhoseVariantFailsFirstTriesAgain() {
        routes["/h/master.m3u8"] = { body("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nv.m3u8\n") }
        var calls = 0
        routes["/h/v.m3u8"] = { if (++calls == 1) MockResponse().setResponseCode(503) else body("#EXTM3U\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST\n") }
        routes["/h/a.ts"] = { body("[a]") }
        val result = runCatching { record("/h/master.m3u8", untilMs = 60_000) }.getOrElse { it }
        assertEquals("ts" to "[a]", result)
    }

    /** A channel that never answers still fails, with the server's own error, after as many tries as a dropped stream gets. */
    @Test
    fun aFirstConnectionThatKeepsFailingFailsWithTheRealError() {
        var calls = 0
        routes["/live/3.ts"] = { calls++; MockResponse().setResponseCode(503) }
        val error = runCatching { record("/live/3.ts", untilMs = 600_000) }.exceptionOrNull()
        assertEquals("HTTP 503", error?.message)
        assertEquals("the first try and 8 more", 9, calls)
    }

    @Test
    fun aFirstConnectionStopsTryingAtTheRecordingsEnd() {
        var calls = 0
        routes["/live/4.ts"] = { calls++; MockResponse().setResponseCode(503) }
        val error = runCatching { record("/live/4.ts", untilMs = 5_000) }.exceptionOrNull()
        assertEquals("HTTP 503", error?.message)
        assertEquals("at 0 s, 3 s and 6 s, then the programme is over", 3, calls)
    }

    /** A refusal (a dead channel, a wrong login) is not passing: it fails at once, without more requests to the provider. */
    @Test
    fun aFirstConnectionThatIsRefusedFailsAtOnce() {
        for (code in listOf(401, 403, 404, 410)) {
            var calls = 0
            routes["/live/$code.ts"] = { calls++; MockResponse().setResponseCode(code) }
            now = 0
            val error = runCatching { record("/live/$code.ts", untilMs = 600_000) }.exceptionOrNull()
            assertEquals("HTTP $code", error?.message)
            assertEquals("$code: one request", 1, calls)
            assertEquals("$code: no waiting", 0L, now)
        }
    }

    /** 429 (too many connections for now) is passing too. (OkHttp itself already asks once more after a 408.) */
    @Test
    fun aFirstConnectionAskedToWaitTriesAgain() {
        var calls = 0
        routes["/live/5.ts"] = { if (++calls == 1) MockResponse().setResponseCode(429) else body("TSDATA", "video/mp2t") }
        assertEquals("429 at 0 s, the stream at 3 s", "ts" to "TSDATA", record("/live/5.ts", untilMs = 4_000))
    }

    @Test
    fun hlsFollowsTheBestVariantAndAppendsSegmentsOnce() {
        routes["/hls/master.m3u8"] = {
            body("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=200000\nlow/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nhigh/index.m3u8\n")
        }
        var refresh = 0
        routes["/hls/high/index.m3u8"] = {
            refresh++
            // A live window that moves on by one segment, then ends.
            if (refresh == 1) body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:10\n#EXTINF:4,\ns10.ts\n#EXTINF:4,\ns11.ts\n")
            else body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:11\n#EXTINF:4,\ns11.ts\n#EXTINF:4,\ns12.ts\n#EXT-X-ENDLIST\n")
        }
        listOf(10, 11, 12).forEach { n -> routes["/hls/high/s$n.ts"] = { body("[$n]") } }
        val (ext, data) = record("/hls/master.m3u8", untilMs = 60_000)
        assertEquals("ts", ext)
        assertEquals("[10][11][12]", data)
    }

    @Test
    fun fmp4SegmentsStartWithTheirInitSection() {
        routes["/v/index.m3u8"] = { body("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4,\na.m4s\n#EXT-X-ENDLIST\n") }
        routes["/v/init.mp4"] = { body("<init>") }
        routes["/v/a.m4s"] = { body("<a>") }
        val (ext, data) = record("/v/index.m3u8", untilMs = 60_000)
        assertEquals("mp4", ext)
        assertEquals("<init><a>", data)
    }

    @Test
    fun encryptedStreamsAreRefused() {
        routes["/e/index.m3u8"] = { body("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\na.ts\n") }
        val error = runCatching { record("/e/index.m3u8", untilMs = 60_000) }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("encrypted"))
    }

    /** TOX3 reports (Go3 Sport HD): the sound in lists of its own; the video variant alone made a silent recording. */
    @Test
    fun aStreamWhoseSoundComesSeparatelyIsRefusedNotRecordedSilent() {
        routes["/s/master.m3u8"] = {
            body("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",LANGUAGE=\"lt\",NAME=\"LT\",URI=\"lt.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"a\"\nvideo.m3u8\n")
        }
        routes["/s/video.m3u8"] = { body("#EXTM3U\n#EXTINF:4,\nv.ts\n#EXT-X-ENDLIST\n") }
        routes["/s/v.ts"] = { body("[v]") }
        val error = runCatching { record("/s/master.m3u8", untilMs = 60_000) }.exceptionOrNull()
        assertTrue("refused with a reason, was $error", error?.message.orEmpty().contains("sound"))
    }

    @Test
    fun separateSoundIsToldFromSoundInTheVariantAndFromSubtitleLists() {
        assertTrue(Hls.separateAudio("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"lt.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nv.m3u8\n"))
        // No URI: the language is in the variant's own segments.
        org.junit.Assert.assertFalse(Hls.separateAudio("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Main\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\"\nv.m3u8\n"))
        org.junit.Assert.assertFalse(Hls.separateAudio("#EXTM3U\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",URI=\"en.m3u8\"\n#EXT-X-STREAM-INF:BANDWIDTH=1,SUBTITLES=\"s\"\nv.m3u8\n"))
    }

    @Test
    fun playlistParsing() {
        val m = Hls.media("#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:5\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nhttp://cdn/x.ts?t=1\n#EXTINF:6,\ny.ts\n", "http://h/a/list.m3u8?token=9")
        assertEquals(listOf(5L to "http://cdn/x.ts?t=1", 6L to "http://h/a/y.ts"), m.segments.map { it.sequence to it.uri })
        assertEquals(6_000L, m.targetDurationMs)
        assertEquals("http://h/a/high.m3u8", Hls.bestVariant("#EXT-X-STREAM-INF:BANDWIDTH=5\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=50\nhigh.m3u8", "http://h/a/m.m3u8"))
    }

    /** A download (0.7.4): [open] starts the file again each time it's called, as a new FileOutputStream does. */
    private fun download(path: String): Pair<String, String> {
        val out = ByteArrayOutputStream()
        var ext = ""
        runBlocking { recorder.download(server.url(path).toString(), "Tiviate-test", emptyMap(), { e -> ext = e; out.reset(); out }) }
        return ext to out.toString(Charsets.UTF_8)
    }

    private val film = "0123456789".repeat(1_000)

    @Test
    fun aFilmIsSavedWholeWithItsOwnExtension() {
        routes["/movie/u/p/5.mkv"] = { body(film) }
        assertEquals("mkv" to film, download("/movie/u/p/5.mkv"))
    }

    @Test
    fun aDroppedDownloadGoesOnWhereItStopped() {
        val asked = ArrayList<String?>()
        routes["/movie/u/p/6.mp4"] = { req ->
            asked += req.getHeader("Range")
            val from = req.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
            if (from == null) body(film).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
            else body(film.substring(from)).setResponseCode(206).setHeader("Content-Range", "bytes $from-${film.length - 1}/${film.length}")
        }
        assertEquals("mp4" to film, download("/movie/u/p/6.mp4"))
        assertEquals(2, asked.size)
        assertTrue("the second asks for the rest", asked[1]!!.startsWith("bytes=") && asked[1] != "bytes=0-")
    }

    @Test
    fun aServerThatCannotResumeSendsItAllAgainAndTheFileStartsOver() {
        var calls = 0
        routes["/movie/u/p/7.mp4"] = { if (++calls == 1) body(film).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) else body(film) }
        assertEquals("mp4" to film, download("/movie/u/p/7.mp4"))
    }

    @Test
    fun anHlsFilmEndsWithItsLastSegment() {
        routes["/movie/u/p/8.m3u8"] = { body("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:4,\na.ts\n#EXTINF:4,\nb.ts\n#EXT-X-ENDLIST\n") }
        routes["/movie/u/p/a.ts"] = { body("[a]") }
        routes["/movie/u/p/b.ts"] = { body("[b]") }
        assertEquals("ts" to "[a][b]", download("/movie/u/p/8.m3u8"))
    }
}
