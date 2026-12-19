package app.tiviate.data.record

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/**
 * Sedate TV (watch while recording): Media3's own HLS player reads the growing list. The recording here has its PAT and
 * PMT only at the very start (as a real one may), so a player that starts at a later piece only finds the video through
 * the tables the list gives it (EXT-X-MAP).
 */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class RecordingListPlaybackTest {
    private val root = Files.createTempDirectory("rec").toFile()
    private val players = ArrayList<ExoPlayer>()

    @After
    fun tearDown() {
        players.forEach { it.release() }
        root.deleteRecursively()
    }

    /** The fixture's 12 s with every PAT and PMT after the first ones taken out. */
    private fun recording(): File {
        val stream = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
        val kept = java.io.ByteArrayOutputStream()
        val seen = HashSet<Int>()
        for (i in 0 until stream.size / 188) {
            val pid = ((stream[i * 188 + 1].toInt() and 0x1F) shl 8) or (stream[i * 188 + 2].toInt() and 0xFF)
            if ((pid == 0 || pid == 4096) && !seen.add(pid)) continue
            kept.write(stream, i * 188, 188)
        }
        return File(root, "News - Ten (5).ts").apply { writeBytes(kept.toByteArray()) }
    }

    private fun player(list: File, startMs: Long): ExoPlayer {
        val p = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        players += p
        p.setMediaItem(MediaItem.Builder().setUri(android.net.Uri.fromFile(list)).setMimeType(MimeTypes.APPLICATION_M3U8).build(), startMs)
        p.prepare()
        p.play()
        return p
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

    private fun ExoPlayer.hasVideo() = currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }

    @Test
    fun aRecordingStillBeingMadePlaysFromItsStartAndCanBeSeekedUpToWhatIsWritten() {
        val file = recording()
        val bytes = file.readBytes()
        val list = RecordingList(RecordingList.dir(root, 5))
        list.start(file.toURI().toString())
        list.plain(bytes, 0, bytes.size) // two whole pieces so far; the third is still being cut

        val fromStart = player(list.file, startMs = 1)
        waitFor("the video", fromStart) { fromStart.hasVideo() }
        val window = fromStart.currentTimeline.getWindow(0, Timeline.Window())
        assertTrue("it is still growing", window.isLive)
        assertTrue("it can be seeked", window.isSeekable)
        assertEquals("what is written so far", 8_000L, window.durationMs)
        assertTrue("from its start: ${fromStart.currentPosition}", fromStart.currentPosition < 2_000)

        // A player that starts in the second piece: the file has no PAT there.
        val later = player(list.file, startMs = 5_000)
        waitFor("the video of the second piece", later) { later.hasVideo() && later.playbackState != Player.STATE_IDLE }
        assertTrue("it starts there: ${later.currentPosition}", later.currentPosition >= 4_000)

        // The recording ends: the list says so and is no longer live.
        list.finish()
        val done = player(list.file, startMs = 1)
        waitFor("the finished list", done) { !done.currentTimeline.isEmpty && done.currentTimeline.getWindow(0, Timeline.Window()).let { !it.isPlaceholder && it.durationMs != C.TIME_UNSET } }
        val w = done.currentTimeline.getWindow(0, Timeline.Window())
        assertFalse(w.isLive)
        assertTrue("about 12 s: ${w.durationMs}", w.durationMs in 11_500L..12_100L)
    }
}
