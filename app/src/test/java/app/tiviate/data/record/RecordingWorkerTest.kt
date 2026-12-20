package app.tiviate.data.record

import app.tiviate.BuildConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import app.tiviate.TiviateApp
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A recording whose run was cut short (the system closed the app, an update, a restart) is run again by WorkManager:
 * it goes on in the same file, or ends with what it saved, and never stays "Recording" for ever.
 */
@RunWith(AndroidJUnit4::class)
class RecordingWorkerTest {
    private val app = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val dao get() = app.graph.db.recordings()
    private val server = MockWebServer()
    private val later = ByteArray(188 * 20) { 'B'.code.toByte() }
    private var playlistId = 0L
    /** A recording the viewer stops as soon as the channel is asked for it (the run ends without waiting for its time). */
    private var stopWhenAsked: Long? = null

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                stopWhenAsked?.let { Recordings.stopping += it }
                return MockResponse().setBody(Buffer().write(later)).setHeader("Content-Type", "video/mp2t")
            }
        }
        server.start()
        runBlocking {
            playlistId = app.graph.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "http://h/p.m3u"))
            app.graph.db.channels().insertAll(
                listOf(
                    ChannelEntity(
                        playlistId = playlistId, stableKey = "news", number = 1, name = "News", groupName = null,
                        logoUrl = null, streamUrl = server.url("/live.ts").toString(), tvgId = null, tvgName = null,
                        userAgent = null, referrer = null, epgRef = null, logoFallback = null, catchupDays = null,
                        sortIndex = 1, syncStamp = 1,
                    ),
                ),
            )
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
        Recordings.running.clear()
    }

    /** The part saved before the app was closed: whole packets and the half-written start of one more. */
    private fun earlierPart(): File =
        File(Recordings.folder(app, null), "News - Ten - part.ts").apply { writeBytes(ByteArray(188 * 10 + 50) { 'A'.code.toByte() }) }

    private fun cutShort(stopMs: Long, path: String?, status: String = RecordingStatus.RECORDING): Long = runBlocking {
        dao.insert(
            RecordingEntity(
                playlistId = playlistId, stableKey = "news", channelName = "News", title = "Ten",
                startMs = System.currentTimeMillis() - 60_000, stopMs = stopMs, status = status, path = path, bytes = 188L * 10,
            ),
        )
    }

    private fun runAgain(id: Long): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<RecordingWorker>(app).setInputData(workDataOf(RecordingWorker.KEY_ID to id)).build().doWork()
    }

    private fun row(id: Long) = runBlocking { dao.get(id)!! }

    @Test
    fun aRecordingCutShortGoesOnInTheSameFile() {
        val part = earlierPart()
        val id = cutShort(stopMs = System.currentTimeMillis() + 3_600_000, path = part.path)
        stopWhenAsked = id
        runAgain(id)
        val r = row(id)
        assertEquals("the channel was asked again", 1, server.requestCount)
        assertEquals("stopped by the viewer, it keeps what it has", RecordingStatus.DONE, r.status)
        assertEquals("the same file", part.path, r.path)
        val bytes = part.readBytes()
        assertArrayEquals("what was saved stays, without its partial last packet", ByteArray(188 * 10) { 'A'.code.toByte() }, bytes.copyOfRange(0, 188 * 10))
        assertTrue("the rest is added after it", bytes.size > 188 * 10 && bytes.drop(188 * 10).all { it == 'B'.code.toByte() })
        assertEquals(bytes.size.toLong(), r.bytes)
        // Sedate box-fixes (P4): stopped an hour early, the list shows its real length, not the planned one.
        assertTrue("ends when it was stopped: ${r.stopMs - System.currentTimeMillis()} ms", r.stopMs <= System.currentTimeMillis())
    }

    @Test
    fun aRecordingCutShortAfterItsEndKeepsWhatItSaved() {
        val part = earlierPart()
        val saved = cutShort(stopMs = System.currentTimeMillis() - 1_000, path = part.path)
        runAgain(saved)
        assertEquals(RecordingStatus.DONE, row(saved).status)
        assertEquals(part.length(), row(saved).bytes)

        val nothing = cutShort(stopMs = System.currentTimeMillis() - 1_000, path = null)
        runAgain(nothing)
        assertEquals("nothing saved: failed, not recording", RecordingStatus.FAILED, row(nothing).status)
    }

    @Test
    fun stoppingARecordingWhoseRunWasCutShortEndsIt() = runBlocking {
        val saved = cutShort(stopMs = System.currentTimeMillis() + 3_600_000, path = earlierPart().path)
        Recordings.stop(app, saved)
        assertEquals("what was saved is kept and can be deleted", RecordingStatus.DONE, row(saved).status)
        assertTrue("its length ends where its file was last written", row(saved).stopMs <= System.currentTimeMillis())

        val nothing = cutShort(stopMs = System.currentTimeMillis() + 3_600_000, path = null)
        Recordings.stop(app, nothing)
        assertEquals(RecordingStatus.CANCELLED, row(nothing).status)
    }

    @Test
    fun aFinishedOrCalledOffRecordingRunAgainIsLeftAlone() {
        val part = earlierPart()
        val done = cutShort(stopMs = System.currentTimeMillis() + 60_000, path = part.path, status = RecordingStatus.DONE)
        val cancelled = cutShort(stopMs = System.currentTimeMillis() + 60_000, path = null, status = RecordingStatus.CANCELLED)
        runAgain(done)
        runAgain(cancelled)
        assertEquals(RecordingStatus.DONE, row(done).status)
        assertEquals("its file is not touched", 188L * 10 + 50, part.length())
        assertEquals(RecordingStatus.CANCELLED, row(cancelled).status)
        assertEquals("nothing was asked of the channel", 0, server.requestCount)
    }

    @Test
    fun anEarlierFileThatCannotBeWrittenToEndsTheRecordingWithWhatWasSaved() {
        val part = earlierPart()
        val id = cutShort(stopMs = System.currentTimeMillis() + 3_600_000, path = part.path)
        assertTrue(part.setReadOnly())
        try {
            runAgain(id)
        } finally {
            part.setWritable(true)
        }
        val r = row(id)
        assertEquals("not left recording", RecordingStatus.DONE, r.status)
        assertEquals("what was saved stays", 188L * 10 + 50, part.length())
        assertEquals(part.length(), r.bytes)
        assertEquals("nothing was asked of the channel", 0, server.requestCount)
    }

    @Test
    fun aRunWhoseWorkerIsStillRunningHereIsLeftToIt() = runBlocking {
        val part = earlierPart()
        val id = cutShort(stopMs = System.currentTimeMillis() + 3_600_000, path = part.path)
        Recordings.running += id
        runAgain(id)
        assertEquals("the second worker did nothing", RecordingStatus.RECORDING, row(id).status)
        assertTrue("nor shortened its time", row(id).stopMs > System.currentTimeMillis())
        assertEquals("its file is not touched", 188L * 10 + 50, part.length())
        assertEquals("nothing was asked of the channel", 0, server.requestCount)
        assertTrue("running here", id in Recordings.running)

        Recordings.stop(app, id)
        assertEquals("Stop leaves the row to its running worker", RecordingStatus.RECORDING, row(id).status)
        assertTrue("which ends at its next progress", id in Recordings.stopping)
        Recordings.stopping -= id
    }

    @Test
    fun aRecordingCutShortThatCannotGoOnKeepsTheReason() {
        val id = runBlocking {
            dao.insert(
                RecordingEntity(
                    playlistId = playlistId, stableKey = "gone", channelName = "Gone", title = "Ten",
                    startMs = System.currentTimeMillis() - 60_000, stopMs = System.currentTimeMillis() + 3_600_000, status = RecordingStatus.RECORDING,
                ),
            )
        }
        runAgain(id)
        assertEquals(RecordingStatus.FAILED, row(id).status)
        // The reason is kept as the viewer reads it: Sedate TV's wording ends with a full stop.
        assertEquals("The channel is no longer in the playlist" + if (BuildConfig.SEDATE) "." else "", row(id).error)
    }
}
