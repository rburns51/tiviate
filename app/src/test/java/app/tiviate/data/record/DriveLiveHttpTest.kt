package app.tiviate.data.record

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.backup.DriveAuth
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * Sedate TV (dvr-storage): the upload while recording through the real HTTP client ([DriveFolder]) against [FakeDrive]
 * (a local server standing in for Google; nothing here talks to Google). Checks what goes on the wire: an unknown
 * total until the end, Google's answers (308 with or without Range, 401, 403, 404, 429 with Retry-After), a sign-in
 * page in the way, a name that won't resolve and a socket that stalls.
 */
@RunWith(AndroidJUnit4::class)
class DriveLiveHttpTest {
    @get:Rule val tmp = TemporaryFolder()
    private val drive = FakeDrive().start()
    private val http = OkHttpClient()
    private val clock = VClock()
    private val ranges = CopyOnWriteArrayList<String>()
    private val lengths = CopyOnWriteArrayList<String?>()

    private fun folder(stallMs: Long = 120_000, api: String = drive.api) =
        DriveFolder(http, DriveTokens(DriveAuth(http, "client-test-only", "secret-test-only", drive.api, DriveAuth.FILE_SCOPE), "refresh-test-only"), api, chunkBytes = 256 * 1024, stallMs = stallMs)

    private fun record(seconds: Long = 20) = GrowingRecording(tmp.newFile(), clock, 100_000, seconds * 1000)

    private fun upload(host: FakeHost, store: MemoryStore = MemoryStore(), f: DriveFolder = folder()): LiveOutcome = runBlocking {
        val before = drive.onRequest
        drive.onRequest = { r ->
            before?.invoke(r)
            if (r.method == "PUT") ranges += r.getHeader("Content-Range").orEmpty()
            if (r.method == "POST" && r.path!!.startsWith("/upload")) lengths += r.getHeader("X-Upload-Content-Length")
        }
        var out: LiveOutcome
        var n = 0
        do {
            out = LiveUploader(f, host, store, clock, Semaphore(1), 256 * 1024L, 64 * 1024L, 1_000).run()
            if (out is LiveOutcome.Later) clock.t += LiveUploader.nextRunDelayMs(store.saved!!)
        } while (out is LiveOutcome.Later && ++n < 30)
        out
    }

    private fun assertWhole(host: FakeHost) {
        val files = drive.recordings()
        assertEquals(1, files.size)
        assertArrayEquals(host.finalBytes, files.single().bytes)
        assertFalse(host.rec.file.exists())
    }

    @After
    fun tearDown() {
        DriveTokens.forget()
        runCatching { drive.shutdown() }
    }

    @Test
    fun onTheWireTheTotalIsUnknownUntilTheLastPiece() {
        val host = FakeHost(record())
        assertTrue(upload(host) is LiveOutcome.Moved)
        assertWhole(host)
        assertEquals("no length when the session starts", listOf<String?>(null), lengths)
        val pieces = ranges.filter { !it.startsWith("bytes */") }
        assertTrue(pieces.size > 4)
        // While it records the total is "*"; once it ended, every piece names it (the tail may be one piece or two).
        val unknown = pieces.takeWhile { it.endsWith("/*") }
        assertTrue(unknown.size >= 4)
        pieces.drop(unknown.size).forEach { assertTrue(it, it.endsWith("/2000000")) }
        assertTrue(pieces.size - unknown.size <= 2)
        assertTrue(host.movedTo!!.contains("/drive/v3/files/"))
    }

    @Test
    fun aTokenThatRunsOutMidUploadIsRenewedAndTheSameSessionGoesOn() {
        val host = FakeHost(record())
        var n = 0
        val f = folder()
        drive.onRequest = { r -> if (r.method == "PUT" && ++n == 3) drive.expireAll() }
        val out = runBlocking { LiveUploader(f, host, MemoryStore(), clock, Semaphore(1), 256 * 1024L, 64 * 1024L, 1_000).run() }
        assertTrue(out is LiveOutcome.Moved)
        assertEquals(1, drive.log.count { it.startsWith("POST /upload") })
        assertTrue(drive.bearers.toSet().size >= 2)
        assertWhole(host)
    }

    @Test
    fun aFullDriveMidUploadKeepsTheBoxCopy() {
        val host = FakeHost(record())
        var n = 0
        drive.onRequest = { r -> if (r.method == "PUT" && ++n == 3) drive.full = true }
        val f = folder()
        val store = MemoryStore()
        val out = runBlocking { LiveUploader(f, host, store, clock, Semaphore(1), 256 * 1024L, 64 * 1024L, 1_000).run() }
        assertEquals(LiveOutcome.BoxOnly(DriveProblem.FULL), out)
        assertTrue(host.rec.file.exists())
        assertTrue(drive.recordings().isEmpty())
    }

    @Test
    fun aRevokedSignInStopsQuietly() {
        val host = FakeHost(record())
        var n = 0
        drive.onRequest = { r -> if (r.method == "PUT" && ++n == 2) { drive.revoked = true; drive.expireAll() } }
        val out = runBlocking { LiveUploader(folder(), host, MemoryStore(), clock, Semaphore(1), 256 * 1024L, 64 * 1024L, 1_000).run() }
        assertEquals(LiveOutcome.BoxOnly(DriveProblem.REVOKED), out)
        assertTrue(host.rec.file.exists())
    }

    @Test
    fun aSessionGoogleForgotIsStartedAgainAndOnlyOneFileIsMade() {
        val host = FakeHost(record())
        var n = 0
        drive.onRequest = { r -> if (r.method == "PUT" && ++n == 4) drive.loseSessions() }
        assertTrue(upload(host) is LiveOutcome.Moved)
        assertEquals(2, drive.log.count { it.startsWith("POST /upload") })
        assertWhole(host)
    }

    @Test
    fun aRetryAfterFromGoogleIsReadAndWaitedFor() {
        val host = FakeHost(record(seconds = 5))
        drive.retryAfter = 7
        drive.throttle.set(1)
        assertTrue(upload(host) is LiveOutcome.Moved)
        assertTrue(clock.sleeps.toString(), clock.sleeps.contains(7_000L))
        assertWhole(host)
    }

    @Test
    fun aSignInPageInTheWayCountsAsNoNetworkYet() {
        drive.captive.set(1)
        try {
            runBlocking { folder().folderId() }
            fail("expected a DriveException")
        } catch (e: DriveException) {
            assertEquals(DriveProblem.NETWORK, e.problem)
        }
        val host = FakeHost(record(seconds = 5))
        drive.captive.set(2)
        assertTrue(upload(host) is LiveOutcome.Moved)
        assertWhole(host)
    }

    @Test
    fun aNameThatWillNotResolveCountsAsNoNetwork() {
        try {
            runBlocking { folder(api = "http://drive.invalid").folderId() }
            fail("expected a DriveException")
        } catch (e: DriveException) {
            assertEquals(DriveProblem.NETWORK, e.problem)
        }
    }

    @Test
    fun aSocketThatStallsIsGivenUpOnAndTheUploadCarriesOn() {
        val host = FakeHost(record(seconds = 5))
        drive.stall.set(1)
        val started = System.nanoTime()
        assertTrue(upload(host, f = folder(stallMs = 700)) is LiveOutcome.Moved)
        assertTrue("given up on within seconds", System.nanoTime() - started < 20_000_000_000L)
        assertWhole(host)
    }

    @Test
    fun aRenamedFolderIsStillTheRecordingsFolderAndATrashedOneIsMadeAgain() = runBlocking {
        val f = folder()
        val id = f.folderId()
        val made = drive.folder()!!
        val renamed = FakeDrive.FakeFile(made.id, "My shows", made.parents, made.mime, made.appProperties)
        drive.files[made.id] = renamed
        assertEquals(id, folder().folderId())
        drive.files[made.id]!!.trashed = true
        val again = folder().folderId()
        assertTrue(again != id)
        assertNull(drive.files.values.firstOrNull { it.id == again && it.trashed })
    }

    @Test
    fun theChecksumAndTheMarkAreReadBack() = runBlocking {
        val host = FakeHost(record(seconds = 5))
        val store = MemoryStore()
        host.playing = true
        assertTrue(upload(host, store) is LiveOutcome.Confirmed)
        val f = folder()
        val meta = f.meta(store.saved!!.fileId!!)!!
        assertEquals(LiveUploader.md5Of(host.rec.file), meta.md5)
        assertEquals(host.rec.file.length(), meta.size)
        assertEquals(listOf(meta.id), f.byToken(store.saved!!.token!!).map { it.id })
        f.remove(meta.id)
        assertTrue(f.byToken(store.saved!!.token!!).isEmpty())
        assertTrue(f.meta(meta.id)!!.trashed)
    }
}
