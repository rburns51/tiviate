package app.tiviate.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.record.RecordingList
import app.tiviate.data.sync.HttpClients
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/** Sedate TV (watch while recording): the app's player opens a recording still being made, as Recordings does. */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class GrowingRecordingEngineTest {
    private val root = Files.createTempDirectory("rec").toFile()
    private val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())

    @After
    fun tearDown() {
        engine.release()
        root.deleteRecursively()
    }

    private fun waitFor(what: String, ms: Long = 15_000, check: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (!check()) {
            assertNull("no error while waiting for $what", engine.state.value.issue)
            assertTrue("waited for $what", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test
    fun aRecordingInProgressHasASeekBarFromItsStartEvenWhenShort() {
        val stream = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
        val media = File(root, "rec.ts").apply { writeBytes(stream) }
        val list = RecordingList(RecordingList.dir(root, 3))
        list.start(media.toURI().toString())
        list.plain(stream, 0, stream.size)
        val short = 8_000L
        // As Recordings opens it: a recording's key, from its start.
        engine.play(list.file.toURI().toString(), emptyMap(), "Tiviate", "${VOD_KEY}recording:3", startAtMs = 1)
        waitFor("the seek bar") { engine.seekInfo() != null }
        val info = engine.seekInfo()!!
        assertTrue("still growing", info.live)
        assertEquals("8 s written: a bar although live lists under 2 min get none", short, info.durationMs)
        assertTrue("from its start: ${info.positionMs}", info.positionMs < 2_000)
    }

    /** Forward past what is written: the player goes to near the newest part (as live TV's edge), not beyond it. */
    @Test
    fun goingForwardPastWhatIsWrittenStopsNearItsNewestPart() {
        val stream = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
        // 36 s written over three connections (the stream's clock starts over each time).
        val media = File(root, "rec.ts").apply { writeBytes(stream + stream + stream) }
        val list = RecordingList(RecordingList.dir(root, 4))
        list.start(media.toURI().toString())
        repeat(3) { if (it > 0) list.newConnection(); list.plain(stream, 0, stream.size) }
        engine.play(list.file.toURI().toString(), emptyMap(), "Tiviate", "${VOD_KEY}recording:4", startAtMs = 1)
        waitFor("the seek bar") { engine.seekInfo() != null }
        val duration = engine.seekInfo()!!.durationMs
        assertTrue("about 32 s listed: $duration", duration in 30_000L..36_000L)
        engine.seekTo(10 * 60_000L)
        waitFor("near the newest part") { engine.seekInfo()!!.positionMs >= duration - 16_000 }
        assertTrue(engine.seekInfo()!!.positionMs <= engine.seekInfo()!!.durationMs)
    }
}
