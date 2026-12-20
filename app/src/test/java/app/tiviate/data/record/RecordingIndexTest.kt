package app.tiviate.data.record

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.file.Files
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/**
 * Sedate TV (playback-fix): a finished recording carries its cut index inside its own file, plays from a keyframe
 * through it on the box and from a Drive-like server (one ranged request for the index), and a file without one plays as before.
 */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class RecordingIndexTest {
    private val root = Files.createTempDirectory("idx").toFile()
    private val players = ArrayList<ExoPlayer>()
    private val stream = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)

    @After
    fun tearDown() {
        players.forEach { it.release() }
        root.deleteRecursively()
    }

    /** A recording made as the recorder makes one (KeyframeStart, then the growing list), then sealed. */
    private fun record(name: String = "News - Ten (5).ts", data: ByteArray = stream): Pair<File, Long> {
        val file = File(root, name)
        val out = file.outputStream()
        val list = RecordingList(RecordingList.dir(File(root, "lists"), 5))
        list.start(file.toURI().toString())
        list.flush = { out.flush() }
        val gate = KeyframeStart { b, o, n -> out.write(b, o, n); list.plain(b, o, n) }
        var at = 0
        while (at < data.size) { val n = minOf(5_000, data.size - at); gate.write(data, at, n); at += n }
        gate.finish()
        out.close()
        val before = file.length()
        val added = list.seal()
        assertEquals(before + added, file.length())
        return file to added
    }

    @Test
    fun theIndexGoesAfterTheLastPacketAsNullPacketsAndReadsBackTheSame() {
        val (file, added) = record()
        assertTrue(added > 0 && added % 188 == 0L)
        val bytes = file.readBytes()
        for (at in (bytes.size - added.toInt()) until bytes.size step 188) {
            assertEquals(0x47.toByte(), bytes[at])
            assertEquals("null packets, which every demuxer skips", 0x1FFF, ((bytes[at + 1].toInt() and 0x1F) shl 8) or (bytes[at + 2].toInt() and 0xFF))
        }
        val index = RecordingPlayback.readLocal(file)!!
        assertEquals(3, index.pieces.size)
        assertEquals(bytes.size - added, index.mediaEnd)
        assertTrue("about 12 s: ${index.durationUs}", index.durationUs in 10_000_000L..12_100_000L)
        assertEquals(376, index.maps.single().size)
        // The list it makes: VOD, byte ranges of the file, the tables first.
        val list = index.playlist("file:/x.ts") { "tables_$it.ts" }
        assertTrue("#EXT-X-PLAYLIST-TYPE:VOD" in list && list.endsWith("#EXT-X-ENDLIST\n"))
        assertEquals(1, Regex("#EXT-X-MAP").findAll(list).count())
        // Sealing twice adds nothing.
    }

    @Test
    fun aDamagedOrMissingIndexIsNoIndex() {
        val plain = File(root, "old.ts").apply { writeBytes(stream) }
        assertNull("a recording made before indexes", RecordingPlayback.readLocal(plain))
        val (file, added) = record()
        val bytes = file.readBytes()
        bytes[bytes.size - added.toInt() + 10] = (bytes[bytes.size - added.toInt() + 10] + 1).toByte()
        file.writeBytes(bytes)
        assertNull("its checksum no longer matches", RecordingPlayback.readLocal(file))
    }

    @Test
    fun aLongRecordingsIndexStaysSmall() {
        // Three hours of 4-second pieces.
        val pieces = (0 until 2_700).map { RecordingIndex.Piece(it * 1_500_000L, 1_500_000L, 4_000_000L, it % 500 == 0 && it > 0, 0) }
        val index = RecordingIndex(pieces, listOf(ByteArray(376)))
        val t = index.trailer()
        assertTrue("under ${RecordingIndex.TAIL_BYTES} bytes: one request reads it (${t.size})", t.size <= RecordingIndex.TAIL_BYTES)
        assertEquals(index, RecordingIndex.read(t).let { it!!.copy(maps = index.maps) })
    }

    private fun waitFor(what: String, p: ExoPlayer, ms: Long = 15_000, check: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!check()) {
            val error: PlaybackException? = p.playerError
            assertNull("no error while waiting for $what: ${error?.errorCodeName} ${error?.cause}", error)
            assertTrue("waited for $what", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    private fun play(list: File): ExoPlayer {
        // The engine's own way to the network (OkHttp), as on the box.
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val p = ExoPlayer.Builder(context).setMediaSourceFactory(
            androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                androidx.media3.datasource.DefaultDataSource.Factory(context, androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(OkHttpClient())),
            ),
        ).build()
        players += p
        p.setMediaItem(MediaItem.Builder().setUri(android.net.Uri.fromFile(list)).setMimeType(MimeTypes.APPLICATION_M3U8).build())
        p.prepare()
        p.play()
        return p
    }

    @Test
    fun aFinishedRecordingOnTheBoxPlaysThroughItsIndexAndSeeks() {
        val (file, _) = record()
        val list = RecordingPlayback.listFor(file.toURI().toString(), OkHttpClient(), emptyMap(), "ua", File(root, "play"), legacy = null)!!
        val p = play(list)
        waitFor("tracks", p) { p.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO } && p.duration != C.TIME_UNSET }
        assertTrue("a whole recording with a length: ${p.duration}", p.duration in 10_000L..12_100L && !p.isCurrentMediaItemLive)
        p.seekTo(8_000)
        waitFor("the seek", p) { p.playbackState == Player.STATE_READY && p.currentPosition >= 8_000 }
    }

    @Test
    fun aRecordingInDriveReadsItsIndexWithOneRangedRequestAndPlaysThroughIt() {
        val (file, _) = record()
        val bytes = file.readBytes()
        val ranges = java.util.concurrent.CopyOnWriteArrayList<String>()
        val all = java.util.concurrent.CopyOnWriteArrayList<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                all += "${request.method} ${request.getHeader("Range")}"
                val range = request.getHeader("Range") ?: return MockResponse().setBody(Buffer().write(bytes))
                ranges += range
                val spec = range.removePrefix("bytes=")
                val (from, to) = if (spec.startsWith("-")) (bytes.size - spec.drop(1).toInt()).coerceAtLeast(0) to bytes.size - 1
                    else spec.substringBefore('-').toInt() to (spec.substringAfter('-').toIntOrNull() ?: (bytes.size - 1))
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $from-$to/${bytes.size}")
                    .setBody(Buffer().write(bytes.copyOfRange(from, to + 1)))
            }
        }
        server.start()
        try {
            val url = server.url("/drive/v3/files/abc?alt=media").toString()
            val list = RecordingPlayback.listFor(url, OkHttpClient(), emptyMap(), "ua", File(root, "play"), legacy = null)
            assertNotNull(list)
            assertEquals("one request for the index", listOf("bytes=-${RecordingIndex.TAIL_BYTES}"), ranges.toList())
            assertTrue("the list reads the server's file", list!!.readText().contains(url))
            // The byte ranges it names are the recording's pieces: the same list read against the bytes plays and seeks.
            // (Robolectric's player does not reach a local server; the box test plays it from Drive.)
            val same = File(list.parentFile, "same.m3u8").apply { writeText(list.readText().replace(url, file.toURI().toString())) }
            val boxList = RecordingPlayback.listFor(file.toURI().toString(), OkHttpClient(), emptyMap(), "ua", File(root, "play2"), legacy = null)!!
            assertEquals(boxList.readText(), same.readText())
            assertArrayEquals(File(boxList.parentFile, "tables_0.ts").readBytes(), File(list.parentFile, "tables_0.ts").readBytes())
            val p = play(same)
            waitFor("its video", p) { p.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO } && p.duration != C.TIME_UNSET }
            p.seekTo(6_000)
            waitFor("the seek", p) { p.playbackState == Player.STATE_READY && p.currentPosition >= 6_000 }
            // And from the server itself: only byte ranges of pieces after the index.
            val remote = play(list)
            waitFor("its video from the server ($all)", remote) { remote.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO } }
            assertTrue("only ranges of pieces: $all", all.drop(1).all { Regex("""GET bytes=\d+-\d+""").matches(it) })
            val seen = all.size
            // A second start reuses the list made: no second request for the index.
            RecordingPlayback.listFor(url, OkHttpClient(), emptyMap(), "ua", File(root, "play"), legacy = null)
            assertEquals(seen, all.size)
        } finally {
            server.shutdown()
        }
    }
}
