package app.tiviate.data.record

import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import app.tiviate.TiviateApp
import app.tiviate.data.EventLog
import app.tiviate.data.backup.Backup
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A finished recording on its way to the viewer's Google Drive, against [FakeDrive] (nothing here talks to Google):
 * the work, its state through a lost network and a restart, the box's copy, playing from Drive with Range and a token
 * that runs out, deleting, and the failure a viewer sees.
 */
@RunWith(AndroidJUnit4::class)
class DriveUploadWorkerTest {
    private val app = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val dao get() = app.graph.db.recordings()
    private val drive = FakeDrive().start()
    private val oldApi = DriveEndpoints.api
    private val oldOauth = DriveEndpoints.oauth
    private val bookFile get() = File(app.noBackupFilesDir, "drive-uploads.json")

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        DriveEndpoints.api = drive.api
        DriveEndpoints.oauth = drive.api
        bookFile.delete()
        DriveRecordings.forgetBookForTests()
        // Pieces of 256 KiB (Google's smallest), so a recording of a few hundred KB goes in several; no real waits.
        DriveRecordings.testing = (256 * 1024) to { _: Long -> }
        runBlocking {
            app.graph.settings.update {
                it.copy(
                    recDrive = true, recDriveRefresh = "refresh-test-only", recDriveClient = "client-test-only", recDriveKeepLocal = false,
                    syncDriveClientId = "client-test-only", syncDriveClientSecret = "secret-test-only",
                )
            }
        }
    }

    @After
    fun tearDown() {
        DriveTokens.forget()
        DriveEndpoints.api = oldApi
        DriveEndpoints.oauth = oldOauth
        runCatching { drive.shutdown() }
        bookFile.delete()
        DriveRecordings.forgetBookForTests()
        DriveRecordings.testing = null
        runBlocking {
            app.graph.settings.update { it.copy(recDrive = false, recDriveRefresh = null, recDriveClient = null, syncDriveClientId = null, syncDriveClientSecret = null, recDriveKeepLocal = false) }
        }
    }

    private fun recording(size: Int = 3 * 256 * 1024 + 1000): Pair<Long, File> = runBlocking {
        val dir = Recordings.folder(app, null)
        val file = File(dir, "Aurora News - Show - ${System.nanoTime()}.ts").apply { writeBytes(ByteArray(size) { (it % 97).toByte() }) }
        val id = dao.insert(RecordingEntity(playlistId = 1, stableKey = "k", channelName = "Aurora News", title = "Show", startMs = 1, stopMs = 2, status = RecordingStatus.DONE, path = file.path, bytes = file.length()))
        id to file
    }

    private fun run(id: Long, attempt: Int = 0): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<DriveUploadWorker>(app).setInputData(workDataOf(DriveUploadWorker.KEY_ID to id)).setRunAttemptCount(attempt).build().doWork()
    }

    private fun state(id: Long) = DriveRecordings.book(app).get(id)
    private fun row(id: Long) = runBlocking { dao.get(id) }

    @Test
    fun aFinishedRecordingIsQueuedOnlyWhileUploadsAreOnAndSignedIn() {
        val (id, _) = recording(1000)
        runBlocking { DriveRecordings.onFinished(app, id) }
        assertEquals(DriveUpload.WAITING, state(id)?.state)
        val work = WorkManager.getInstance(app).getWorkInfosForUniqueWork(DriveRecordings.workName(id)).get().single()
        assertEquals(WorkInfo.State.ENQUEUED, work.state)
        assertTrue("it waits for a network", work.constraints.requiredNetworkType == androidx.work.NetworkType.CONNECTED)

        val (off, _) = recording(1000)
        runBlocking { app.graph.settings.update { it.copy(recDrive = false) }; DriveRecordings.onFinished(app, off) }
        assertNull(state(off))
        // A download (a film) stays on the box.
        val film = runBlocking { dao.insert(RecordingEntity(playlistId = 1, stableKey = "m", channelName = "Film", title = "F", startMs = 1, stopMs = 1, status = RecordingStatus.DONE, path = "/x.mp4", url = "http://p/f.mp4")) }
        runBlocking { app.graph.settings.update { it.copy(recDrive = true) }; DriveRecordings.onFinished(app, film) }
        assertNull(state(film))
    }

    @Test
    fun onceDriveHasTheWholeFileTheBoxCopyGoesAndItPlaysFromDrive() {
        val (id, file) = recording()
        val bytes = file.readBytes()
        assertEquals(ListenableWorker.Result.success(), run(id))
        val made = drive.recordings().single()
        assertArrayEquals(bytes, made.bytes)
        assertEquals(file.name, made.name)
        assertEquals(DriveFolder.FOLDER_NAME, drive.folder()!!.name)
        assertFalse("the box's copy is gone", file.exists())
        val r = row(id)!!
        assertEquals(drive.api + "/drive/v3/files/${made.id}?alt=media", r.path)
        assertEquals(DriveUpload.MOVED, state(id)?.state)
        assertNull(state(id)?.session)

        // The player: only a marker header; its client adds a token per request, renews it when Google refuses it, and seeks with Range.
        val s = runBlocking { app.graph.settings.settings.first() }
        val headers = DriveRecordings.headersFor(app.graph.http, s, r.path!!)
        assertEquals(mapOf(DriveFolder.MARKER to "1"), headers)
        val client = OkHttpClient.Builder().addInterceptor(DriveRecordings.playbackAuth(app)).build()
        val source = OkHttpDataSource.Factory(client).setDefaultRequestProperties(headers).createDataSource()
        fun read(from: Long, length: Int): ByteArray {
            source.open(DataSpec.Builder().setUri(r.path!!).setPosition(from).setLength(length.toLong()).build())
            val out = ByteArray(length)
            var n = 0
            while (n < length) { val k = source.read(out, n, length - n); if (k < 0) break; n += k }
            source.close()
            return out.copyOf(n)
        }
        assertArrayEquals(bytes.copyOfRange(100, 150), read(100, 50))
        val first = drive.bearers.last()
        drive.expireAll() // an hour later, mid-recording
        assertArrayEquals(bytes.copyOfRange(600_000, 600_200), read(600_000, 200))
        assertNotEquals(first, drive.bearers.last())
        assertEquals(listOf("bytes=100-149", "bytes=600000-600199"), drive.ranges.takeLast(2))

        // No other address gets the marker or a token.
        assertTrue(DriveRecordings.headersFor(app.graph.http, s, "http://provider.example/live/1.ts").isEmpty())
        assertTrue(DriveRecordings.headersFor(app.graph.http, s, file.toURI().toString()).isEmpty())

        // Delete in Recordings: the file goes to the Drive bin, then the row.
        assertNull(runBlocking { DriveRecordings.deleteRecording(app, id) })
        assertTrue(drive.recordings().isEmpty())
        assertTrue(made.trashed)
        assertNull(row(id))
        assertNull(state(id))
    }

    @Test
    fun aCopyBeingWatchedStaysUntilPlaybackEndsThenGoes() {
        // Sedate TV (dvr-storage): replaces "Keep a copy on this device", which Robert removed (Google Drive or This box only).
        val (id, file) = recording(1000)
        AutoDeleteRunner.playing += id
        try {
            assertEquals(ListenableWorker.Result.success(), run(id))
            assertTrue("not removed under the viewer", file.exists())
            assertEquals(file.path, row(id)?.path)
            assertEquals(DriveUpload.UPLOADED, state(id)?.state)
            assertEquals(LiveUploader.md5Of(file), state(id)?.md5)
        } finally {
            AutoDeleteRunner.playing -= id
        }
        // Playback ended: the work runs again, checks Drive's copy once more, and the box copy goes.
        assertEquals(ListenableWorker.Result.success(), run(id))
        assertFalse(file.exists())
        assertEquals(DriveUpload.MOVED, state(id)?.state)
        assertEquals(1, drive.recordings().size)
    }

    @Test
    fun automaticDeletionRemovesTheDriveCopyToo() = runBlocking {
        val (id, _) = recording(1000)
        assertEquals(ListenableWorker.Result.success(), run(id))
        assertEquals(1, drive.recordings().size)
        assertNull(DriveRecordings.deleteRecording(app, id)) // what AutoDeleteRunner now calls for each removal
        assertTrue(drive.recordings().isEmpty())
        assertNull(row(id))
    }

    @Test
    fun aLostNetworkWaitsAndARestartCarriesOnFromWhereGoogleIs() {
        val (id, file) = recording()
        // The network goes after the first piece arrived, and stays away for this try.
        drive.onRequest = { if (it.method == "PUT" && drive.pieceStarts.size >= 1 && it.getHeader("Content-Range")?.startsWith("bytes */") == false) drive.busy.set(1000) }
        val first = run(id)
        assertEquals("tried again later, when there is a network", ListenableWorker.Result.retry(), first)
        val waiting = state(id)!!
        assertEquals(DriveUpload.WAITING, waiting.state)
        assertNotNull("it says why it waits", waiting.reason)
        assertNotNull("the session is kept", waiting.session)
        assertTrue(file.exists())
        assertEquals(file.path, row(id)?.path)

        // The app closes and the box restarts: the state comes back from its file.
        DriveRecordings.forgetBookForTests()
        DriveTokens.forget()
        assertEquals(waiting.session, state(id)?.session)
        drive.onRequest = null
        drive.busy.set(0)
        val posts = drive.log.count { it.startsWith("POST /upload") }
        assertEquals(ListenableWorker.Result.success(), run(id, attempt = 1))
        assertEquals("the same upload session", posts, drive.log.count { it.startsWith("POST /upload") })
        assertEquals("the first piece was not sent again", 1, drive.pieceStarts.count { it == 0L })
        assertEquals(DriveUpload.MOVED, state(id)?.state)
        assertEquals(1, drive.recordings().size)
    }

    @Test
    fun withNoWayToGoogleItKeepsWaitingHoweverLongItTakes() {
        val (id, file) = recording(1000)
        drive.shutdown()
        assertEquals(ListenableWorker.Result.retry(), run(id, attempt = 50))
        assertEquals(DriveUpload.WAITING, state(id)?.state)
        assertEquals("Google Drive could not be reached.", state(id)?.reason)
        assertTrue(file.exists())
    }

    @Test
    fun aFullDriveFailsPlainlyKeepsTheBoxCopyAndTryAgainWorks() {
        drive.full = true
        val (id, file) = recording(1000)
        assertEquals(ListenableWorker.Result.failure(), run(id))
        assertEquals(DriveUpload.FAILED, state(id)?.state)
        assertEquals("Your Google Drive is full.", state(id)?.reason)
        assertTrue(file.exists())
        drive.full = false
        DriveRecordings.enqueue(app, id)
        assertEquals(DriveUpload.WAITING, state(id)?.state)
        assertEquals(ListenableWorker.Result.success(), run(id))
        assertEquals(DriveUpload.MOVED, state(id)?.state)
    }

    @Test
    fun signedOutTheRecordingStaysOnTheBoxAndSaysWhy() {
        val (id, file) = recording(1000)
        DriveRecordings.enqueue(app, id)
        runBlocking { app.graph.settings.update { it.copy(recDriveRefresh = null) } }
        run(id)
        assertEquals(DriveUpload.FAILED, state(id)?.state)
        assertEquals("SIGNED_OUT", state(id)?.problem)
        assertTrue(file.exists())
        assertTrue(drive.recordings().isEmpty())
    }

    @Test
    fun choosingThisBoxOnlyStopsWithoutAFailureAndLeavesNothingInDrive() {
        val (id, file) = recording(1000)
        DriveRecordings.enqueue(app, id)
        runBlocking { app.graph.settings.update { it.copy(recDrive = false) } }
        assertEquals(ListenableWorker.Result.success(), run(id))
        assertNull(state(id))
        assertTrue(file.exists())
        assertTrue(drive.recordings().isEmpty())
    }

    @Test
    fun aRecordingInDriveCantBeDeletedWhileSignedOutSoItIsNotLostFromSight() {
        val (id, _) = recording(1000)
        assertEquals(ListenableWorker.Result.success(), run(id))
        runBlocking { app.graph.settings.update { it.copy(recDriveRefresh = null) } }
        val why = runBlocking { DriveRecordings.deleteRecording(app, id) }
        assertEquals("Sign in to Google Drive in Settings → Recording.", DriveRecordings.text(why!!))
        assertNotNull(row(id))
        assertEquals(1, drive.recordings().size)
    }

    @Test
    fun theDriveScreenDeletesAFileAndTheRecordingThatPlayedFromIt() {
        val (id, _) = recording(1000)
        run(id)
        val url = row(id)!!.path!!
        val listed = runBlocking { DriveRecordings.folder(app.graph.http, app.graph.settings.settings.first()).list() }
        assertEquals(listOf(url), listed.map { it.url })
        assertNull(runBlocking { DriveRecordings.deleteFile(app, url) })
        assertTrue(drive.recordings().isEmpty())
        assertNull(row(id))
    }

    @Test
    fun signingOutAsAnUploadStartsStopsItAndCancelsTheHalfMadeFile() {
        val (id, file) = recording()
        drive.onRequest = { if (it.method == "POST" && it.path!!.startsWith("/upload")) runBlocking { app.graph.settings.update { s -> s.copy(recDriveRefresh = null) } } }
        run(id)
        assertEquals("SIGNED_OUT", state(id)?.problem)
        assertNull(state(id)?.session)
        assertTrue(drive.recordings().isEmpty())
        assertTrue("the half-made upload was cancelled", drive.log.any { it.startsWith("DELETE /upload") })
        assertTrue(file.exists())
    }

    @Test
    fun signingOutLaterInTheUploadNeverRemovesTheBoxCopy() {
        val (id, file) = recording()
        drive.onRequest = { if (it.method == "PUT" && drive.pieceStarts.size == 2) runBlocking { app.graph.settings.update { s -> s.copy(recDriveRefresh = null) } } }
        run(id)
        assertTrue(file.exists())
        assertEquals(file.path, row(id)?.path)
        assertNotEquals(DriveUpload.MOVED, state(id)?.state)
    }

    @Test
    fun noTokenOrSessionLeavesTheDeviceOrReachesTheLog() = runBlocking {
        val (id, _) = recording()
        drive.onRequest = { if (it.method == "PUT" && drive.pieceStarts.size >= 1) drive.busy.set(1000) }
        run(id) // waiting, with a session in the book
        val json = Backup(app.graph.db, app.graph.settings, "test").toJson()
        assertFalse("no refresh token in a backup", json.contains("refresh-test-only"))
        assertFalse(json.contains("sync_rec_drive"))
        val log = EventLog.text()
        assertFalse(log.contains("refresh-test-only") || log.contains("access-") || log.contains("upload_id"))
        val book = bookFile.readText()
        assertTrue("the session is kept to carry on", book.contains("upload_id"))
        assertFalse("but never a token", book.contains("refresh-test-only") || book.contains("access-"))
    }

    // --- Sedate TV (dvr-storage): through the worker and the app's own hooks ---

    @Test
    fun aRecordingUploadsWhileItIsStillRecording() {
        val dir = Recordings.folder(app, null)
        val file = File(dir, "Live - ${System.nanoTime()}.ts").apply { writeBytes(ByteArray(0)) }
        val id = runBlocking { dao.insert(RecordingEntity(playlistId = 1, stableKey = "k", channelName = "Live", title = "Now", startMs = 1, stopMs = Long.MAX_VALUE, status = RecordingStatus.RECORDING, path = file.path)) }
        val sentWhileRecording = java.util.concurrent.atomic.AtomicInteger()
        val ended = java.util.concurrent.atomic.AtomicBoolean()
        drive.onRequest = { if (it.method == "PUT" && it.getHeader("Content-Range")?.endsWith("/*") == true && !ended.get()) sentWhileRecording.incrementAndGet() }
        val recorder = Thread {
            repeat(12) { i -> file.appendBytes(ByteArray(128 * 1024) { b -> ((i * 7 + b) % 251).toByte() }); Thread.sleep(40) }
            Thread.sleep(400)
            ended.set(true)
            runBlocking { dao.setFile(id, file.path, file.length()); dao.setStatus(id, RecordingStatus.DONE) }
        }
        recorder.start()
        val bytes = runBlocking {
            val r = run(id)
            assertEquals(ListenableWorker.Result.success(), r)
            recorder.join()
            1
        }
        assertEquals(1, bytes)
        assertTrue("pieces went up while it recorded (${sentWhileRecording.get()})", sentWhileRecording.get() >= 2)
        val made = drive.recordings().single()
        assertEquals(12 * 128 * 1024, made.bytes.size)
        assertFalse(file.exists())
        assertEquals(DriveUpload.MOVED, state(id)?.state)
    }

    @Test
    fun deletingARecordingMidUploadEndsItsSessionInDrive() {
        val (id, file) = recording()
        drive.onRequest = { if (it.method == "PUT" && drive.pieceStarts.size >= 1) drive.busy.set(1000) }
        run(id)
        val session = state(id)?.session
        assertTrue(session != null && session.contains("upload_id"))
        drive.onRequest = null
        drive.busy.set(0)
        runBlocking { Recordings.delete(app, id) }
        val until = System.currentTimeMillis() + 5_000
        while (drive.log.none { it.startsWith("DELETE /upload") } && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("its half-made upload was ended", drive.log.any { it.startsWith("DELETE /upload") })
        assertFalse(file.exists())
        assertTrue(drive.recordings().isEmpty())
    }

    @Test
    fun deletingFromDriveRetriesARecordingThatStoppedBecauseDriveWasFull() {
        val (kept, _) = recording(1000)
        assertEquals(ListenableWorker.Result.success(), run(kept))
        drive.full = true
        val (full, file) = recording(1000)
        assertEquals(ListenableWorker.Result.failure(), run(full))
        assertEquals("FULL", state(full)?.problem)
        drive.full = false
        assertNull(runBlocking { DriveRecordings.deleteRecording(app, kept) })
        val work = WorkManager.getInstance(app).getWorkInfosForUniqueWork(DriveRecordings.workName(full)).get()
        assertTrue("queued again", work.any { it.state == WorkInfo.State.ENQUEUED })
        assertEquals(DriveUpload.WAITING, state(full)?.state)
        assertEquals(ListenableWorker.Result.success(), run(full))
        assertFalse(file.exists())
    }

    @Test
    fun theWholeStateComesBackFromItsFileAfterAPowerCut() {
        val u = DriveUpload(
            DriveUpload.UPLOADING, reason = null, url = null, fileKey = null, session = "https://www.googleapis.com/upload/x?upload_id=1", sent = 8_388_608, total = 0,
            account = "abc", token = "tok", folder = "f1", fileId = null, finalTotal = 99_000_000, knownLengthOnly = true, problem = null, md5 = null,
            mismatches = 1, failures = 3, lastTryMs = 1234,
        )
        DriveRecordings.book(app).update(77) { u }
        DriveRecordings.forgetBookForTests()
        assertEquals(u, DriveRecordings.book(app).get(77))
        assertFalse(File(bookFile.path + ".new").exists())
    }

    @Test
    fun startingARecordingWhileSignedOutMarksItOnThisBoxOnly() = runBlocking {
        app.graph.settings.update { it.copy(recDriveRefresh = null) }
        val id = dao.insert(RecordingEntity(playlistId = 1, stableKey = "k", channelName = "Live", title = "Now", startMs = 1, stopMs = 2, status = RecordingStatus.RECORDING))
        DriveRecordings.onStarted(app, id)
        assertEquals(DriveUpload.FAILED, state(id)?.state)
        assertEquals("SIGNED_OUT", state(id)?.problem)
        // Signed in again: it is queued.
        app.graph.settings.update { it.copy(recDriveRefresh = "refresh-test-only") }
        DriveRecordings.retry(app, RecordingStorage.Trigger.SIGNED_IN)
        assertEquals(DriveUpload.WAITING, state(id)?.state)
    }
}
