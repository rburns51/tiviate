package app.tiviate.data.record

import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.backup.DriveAuth
import java.io.File
import java.io.IOException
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
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * (Started from the overnight branch feat/recordings-google-drive; adapted to uploads that outlive the app.)
 * Recordings in the viewer's own Google Drive, against [FakeDrive] (nothing here talks to Google): resumable uploads
 * that survive a dropped connection, listing, playing with Range and a token that runs out, and every refusal.
 */
@RunWith(AndroidJUnit4::class)
class DriveFolderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val drive = FakeDrive().start()
    private val http = OkHttpClient()
    private val waits = ArrayList<Long>()
    private val piece = 256 * 1024

    private fun auth() = DriveAuth(http, "client-test-only", "secret-test-only", drive.api, DriveAuth.FILE_SCOPE)
    private fun folder(refresh: String? = "refresh-test-only", chunk: Int = piece) =
        DriveFolder(http, DriveTokens(auth(), refresh), drive.api, chunkBytes = chunk) { waits += it }

    private fun recording(name: String = "News - Ten - 2026-11-20 21-00.ts", size: Int = 3 * 256 * 1024 + 1000): File =
        tmp.newFile(name).apply { writeBytes(ByteArray(size) { (it % 251).toByte() }) }

    private fun problemOf(block: suspend () -> Unit): DriveProblem =
        try { runBlocking { block() }; fail("expected a DriveException"); throw AssertionError() } catch (e: DriveException) { e.problem }

    @After
    fun tearDown() {
        DriveTokens.forget()
        runCatching { drive.shutdown() }
    }

    @Test
    fun aRecordingGoesUpInPiecesIntoTheAppsOwnFolder() = runBlocking {
        val file = recording()
        val seen = ArrayList<Long>()
        val url = folder().upload(file, file.name) { seen += it }
        val made = drive.recordings().single()
        assertEquals(file.name, made.name)
        assertArrayEquals("the same bytes", file.readBytes(), made.bytes)
        assertEquals("marked as the app's own", "recording", made.appProperties["tiviate"])
        assertEquals("video/mp2t", made.mime)
        assertEquals(DriveFolder.FOLDER_NAME, drive.folder()!!.name)
        assertEquals(drive.api + "/drive/v3/files/${made.id}?alt=media", url)
        // Four pieces of at most 256 KiB, each announced with its place in the whole.
        val pieces = drive.log.filter { it.startsWith("PUT /upload/drive/v3/files") }
        assertEquals(4, pieces.size)
        assertEquals(file.length(), seen.last())
        assertTrue("progress only goes forward", seen.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(waits.isEmpty())
    }

    @Test
    fun aDroppedConnectionMidUploadCarriesOnFromWhatGoogleHas() = runBlocking {
        val file = recording()
        // Pieces of 512 KiB: half of one arrives before each drop, and Google keeps 256 KiB of it.
        drive.dropPieces.set(2)
        folder(chunk = 2 * piece).upload(file, file.name)
        assertArrayEquals("whole and in order", file.readBytes(), drive.recordings().single().bytes)
        // Each drop: wait, ask Google how much it has ("bytes */total"), send from there: not from the first byte,
        // and not from where the lost piece began.
        assertEquals(2, drive.statusAsks.get())
        assertEquals(listOf(0L, 256L * 1024, 512L * 1024), drive.pieceStarts)
        assertEquals("one upload session for the whole file", 1, drive.log.count { it.startsWith("POST /upload/drive/v3/files") })
        assertEquals("a wait before each new try; progress starts the waits again from 1 s", listOf(1000L, 1000L), waits)
    }

    @Test
    fun aCopyTheSystemStoppedResumesInTheSameSessionNextTime() {
        val file = recording()
        val memory = UploadMemory.InMemory()
        var stopAt = 300_000L
        try {
            runBlocking { folder().upload(file, file.name, memory) { if (it >= stopAt) throw UploadStopped() } }
            fail("stopped")
        } catch (e: UploadStopped) {
            assertFalse(e.byViewer)
        }
        assertTrue(drive.recordings().isEmpty())
        stopAt = Long.MAX_VALUE
        val before = drive.log.size
        runBlocking { folder().upload(file, file.name, memory) }
        val after = drive.log.drop(before)
        assertEquals("no new session", 0, after.count { it.startsWith("POST /upload") })
        assertEquals("it asked first how far it got", 1, drive.statusAsks.get())
        assertTrue("and did not start again from the first byte", drive.pieceStarts.count { it == 0L } == 1)
        assertArrayEquals(file.readBytes(), drive.recordings().single().bytes)
    }

    @Test
    fun aCopyTheViewerStoppedCancelsItsUploadAndLeavesNothing() {
        val file = recording()
        val memory = UploadMemory.InMemory()
        try {
            runBlocking { folder().upload(file, file.name, memory) { if (it >= 300_000L) throw UploadStopped(byViewer = true) } }
            fail("stopped")
        } catch (e: UploadStopped) {
            assertTrue(e.byViewer)
        }
        assertTrue(drive.log.any { it.startsWith("DELETE /upload/drive/v3/files") })
        assertTrue(drive.recordings().isEmpty())
        // Next time starts a new session (the old one is gone).
        val before = drive.log.count { it.startsWith("POST /upload") }
        runBlocking { folder().upload(file, file.name, memory) }
        assertEquals(before + 1, drive.log.count { it.startsWith("POST /upload") })
    }

    @Test
    fun aBusyServerIsWaitedForLongerEachTimeThenGivenUp() {
        val file = recording(size = 1000)
        runBlocking { folder().check() }
        drive.busy.set(2)
        runBlocking { folder().upload(file, file.name) }
        assertEquals(1, drive.recordings().size)
        waits.clear()
        drive.busy.set(100)
        val p = problemOf { folder().upload(recording("Other.ts", 1000), "Other.ts") }
        assertEquals(DriveProblem.SERVER, p)
        assertTrue("trying again may work", DriveException(p, "").retry)
        assertEquals("1, 2, 4… seconds, at most a minute", listOf(1000L, 2000L, 4000L, 8000L, 16000L, 32000L), waits.take(6))
    }

    @Test
    fun twoRecordingsWithTheSameNameAreBothKeptAndNothingIsReplaced() = runBlocking {
        val a = recording("Same.ts", 1000)
        val first = folder().upload(a, "Same.ts")
        a.writeBytes(ByteArray(2000) { 7 })
        val second = folder().upload(a, "Same.ts")
        assertNotEquals(first, second)
        assertEquals(listOf(1000, 2000), drive.recordings().map { it.bytes.size }.sorted())
    }

    @Test
    fun listingShowsOnlyTheAppsFolderNewestFirstAcrossPages() = runBlocking {
        drive.pageSize = 2
        val f = folder()
        repeat(5) { f.upload(recording("R$it.ts", 1000 + it), "R$it.ts") }
        drive.foreign("Not ours.ts")
        val listed = folder().list()
        assertEquals(5, listed.size)
        assertTrue(listed.none { it.name == "Not ours.ts" })
        assertEquals(listOf(1000L, 1001L, 1002L, 1003L, 1004L), listed.map { it.bytes }.sortedBy { it })
        assertTrue(listed.all { f.owns(it.url) && it.modifiedMs != null })
        assertTrue("several pages were asked for", drive.log.count { it.contains("pageToken") } >= 2)
    }

    @Test
    fun anEmptyDriveMakesTheFolderOnceAndFindsItAgain() = runBlocking {
        assertEquals(emptyList<DriveFolder.Entry>(), folder().list())
        assertEquals(emptyList<DriveFolder.Entry>(), folder().list())
        assertEquals("one folder, found the second time", 1, drive.files.values.count { it.mime == FakeDrive.FOLDER })
    }

    @Test
    fun deleteMovesOnlyTheAppsOwnFilesToTheBin() = runBlocking {
        val f = folder()
        val url = f.upload(recording(size = 1000), "A.ts")
        assertEquals(1000L, f.size(url))
        f.delete(url)
        assertTrue(drive.recordings().isEmpty())
        assertTrue("in the bin, not gone for good", drive.files.values.any { it.name == "A.ts" && it.trashed })
        assertNull("a file in the bin has no size", f.size(url))
        f.delete(url) // already gone: fine
        val other = drive.foreign("Theirs.ts")
        // Google hides it from this sign-in, so it is "not found" and stays as it is.
        f.delete(drive.api + "/drive/v3/files/${other.id}?alt=media")
        assertFalse(other.trashed)
        assertEquals(DriveProblem.NOT_FOUND, problemOf { f.delete("https://example.com/drive/v3/files/x?alt=media") })
    }

    @Test
    fun aFileWithoutTheAppsMarkIsNeverDeleted() = runBlocking {
        val f = folder()
        f.check()
        val unmarked = FakeDrive.FakeFile("plain1", "Plain.ts", listOf(drive.folder()!!.id), "video/mp2t", emptyMap(), ByteArray(5))
        drive.files[unmarked.id] = unmarked
        assertEquals(DriveProblem.NOT_OURS, problemOf { f.delete(drive.api + "/drive/v3/files/plain1?alt=media") })
        assertFalse(unmarked.trashed)
    }

    @Test
    fun theTokenGoesOnlyToGoogleAndOnlyForDriveFileAddresses() {
        val f = folder()
        assertTrue(f.owns(drive.api + "/drive/v3/files/abc_D-1?alt=media"))
        assertFalse(f.owns("https://evil.example/drive/v3/files/abc?alt=media"))
        assertFalse(f.owns(drive.api + "/drive/v3/files/abc/../../x?alt=media"))
        assertFalse(f.owns(drive.api + "/other/abc"))
        assertFalse(f.owns("file:///sdcard/x.ts"))
        assertEquals("the player gets only a marker: the token is added per request", setOf(DriveFolder.MARKER), f.authHeaders().keys)
    }

    @Test
    fun playingAsksForRangesAndATokenThatRanOutIsRenewedMidPlayback() {
        val file = recording(size = 400_000)
        val url = runBlocking { folder().upload(file, file.name) }
        val client = http.newBuilder().addInterceptor(folder().playbackAuth()).build()
        // As the player does: the store's headers (only a marker) on every request for the recording.
        val source = OkHttpDataSource.Factory(client).setDefaultRequestProperties(folder().authHeaders()).createDataSource()

        fun read(from: Long, length: Int): ByteArray {
            source.open(DataSpec.Builder().setUri(url).setPosition(from).setLength(length.toLong()).build())
            val out = ByteArray(length)
            var got = 0
            while (got < length) { val n = source.read(out, got, length - got); if (n < 0) break; got += n }
            source.close()
            return out.copyOf(got)
        }
        assertArrayEquals(file.readBytes().copyOfRange(1000, 1500), read(1000, 500))
        val firstToken = drive.bearers.last()
        // An hour later (the film is long): Google refuses the token; a new one is fetched and the same request goes again.
        drive.expireAll()
        assertArrayEquals(file.readBytes().copyOfRange(300_000, 300_100), read(300_000, 100))
        val (refused, renewed) = drive.bearers.takeLast(2)
        assertEquals("the old token was tried and refused", firstToken, refused)
        assertNotEquals("the same request went again with a new one", firstToken, renewed)
        assertEquals(listOf("bytes=1000-1499", "bytes=300000-300099"), drive.ranges.toList())
    }

    @Test
    fun aTokenAboutToRunOutIsRenewedBeforeItIsUsed() = runBlocking {
        drive.tokenLife = 30 // less than the minute kept in hand
        val f = folder()
        f.check()
        val calls = drive.log.count { it == "POST /token" }
        f.list()
        assertEquals("asked again rather than sent a token about to run out", calls + 1, drive.log.count { it == "POST /token" })
    }

    @Test
    fun aFullDriveSaysSoAtOnceAndIsNotTriedAgain() {
        drive.full = true
        assertEquals(DriveProblem.FULL, problemOf { folder().upload(recording(size = 1000), "A.ts") })
        assertFalse(DriveException(DriveProblem.FULL, "").retry)
        assertTrue(waits.isEmpty())
        // Full halfway through: the same.
        drive.full = false
        val file = recording("B.ts")
        assertEquals(DriveProblem.FULL, problemOf { folder().upload(file, file.name) { if (it > 300_000) drive.full = true } })
    }

    @Test
    fun signedOutRevokedAndAWrongKeyEachSayWhatToDo() {
        assertEquals(DriveProblem.SIGNED_OUT, problemOf { folder(refresh = null).check() })
        assertEquals("no network call without a sign-in", 0, drive.log.size)
        assertEquals(DriveProblem.KEY, problemOf { DriveFolder(http, DriveTokens(null, "refresh-test-only"), drive.api).check() })
        drive.revoked = true
        assertEquals(DriveProblem.REVOKED, problemOf { folder().check() })
        assertEquals(DriveProblem.REVOKED, problemOf { folder(refresh = "some-other-refresh").list() })
        assertFalse(DriveException(DriveProblem.REVOKED, "").retry)
        drive.revoked = false
        drive.apiOff = true
        assertEquals(DriveProblem.API_OFF, problemOf { folder().check() })
    }

    @Test
    fun accessWithdrawnBetweenCopiesSaysSoAndIsNotTriedAgain() {
        val f = folder()
        runBlocking { f.upload(recording(size = 1000), "A.ts") }
        // The viewer removed the app in their Google account: the token in hand is refused, and so is a new one.
        drive.revoked = true
        drive.expireAll()
        assertEquals(DriveProblem.REVOKED, problemOf { f.upload(recording("B.ts", 1000), "B.ts") })
        assertTrue(waits.isEmpty())
    }

    @Test
    fun noNetworkIsAFailureThatMayPass() {
        drive.shutdown()
        val p = problemOf { folder().check() }
        assertEquals(DriveProblem.NETWORK, p)
        assertTrue(DriveException(p, "").retry)
    }

    @Test
    fun theDeviceSignInAsksOnlyForFilesTheAppMakes() = runBlocking {
        val code = auth().start()
        assertEquals("https://www.googleapis.com/auth/drive.file", drive.scopeAsked)
        assertNull("not yet", auth().poll(code))
        assertEquals("refresh-test-only", auth().poll(code))
        // Sync's own sign-in is unchanged: its hidden app folder only.
        DriveAuth(http, "c", "s", drive.api).start()
        assertEquals("https://www.googleapis.com/auth/drive.appdata", drive.scopeAsked)
    }

    @Test
    fun googlesErrorAnswersMeanTheRightThing() {
        val f = folder()
        fun body(reason: String) = """{"error":{"code":403,"errors":[{"reason":"$reason","message":"x"}]}}"""
        assertEquals(DriveProblem.FULL, f.failure(403, body("storageQuotaExceeded")).problem)
        assertEquals(DriveProblem.LIMIT, f.failure(403, body("userRateLimitExceeded")).problem)
        assertEquals(DriveProblem.DAILY_LIMIT, f.failure(403, body("uploadLimitExceeded")).problem)
        assertEquals(DriveProblem.LIMIT, f.failure(429, "").problem)
        assertEquals(DriveProblem.API_OFF, f.failure(403, body("accessNotConfigured")).problem)
        assertEquals(DriveProblem.NOT_OURS, f.failure(403, body("appNotAuthorizedToFile")).problem)
        assertEquals(DriveProblem.SERVER, f.failure(500, "<html>").problem)
        assertEquals(DriveProblem.NOT_FOUND, f.failure(404, "").problem)
        // The message holds the status and Google's reason word only.
        assertEquals("HTTP 403 storageQuotaExceeded", f.failure(403, body("storageQuotaExceeded")).message)
    }

    @Test
    fun anUploadAddressPointingElsewhereIsNotFollowed() {
        val other = FakeDrive().start()
        try {
            drive.server.dispatcher.let { real ->
                drive.server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                    override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                        if (request.method == "POST" && request.path!!.startsWith("/upload")) okhttp3.mockwebserver.MockResponse().setResponseCode(200).setHeader("Location", other.server.url("/upload/drive/v3/files?upload_id=x"))
                        else real.dispatch(request)
                }
            }
            assertEquals(DriveProblem.SERVER, problemOf { folder().upload(recording(size = 1000), "A.ts") })
            assertEquals("nothing went to the other address", 0, other.server.requestCount)
        } finally {
            other.shutdown()
        }
    }

    @Test
    fun aDriveLinkFromAPlaylistNeverGetsTheTokenAndTheMarkerIsNeverSent() {
        val other = drive.foreign("Shared film.ts")
        val client = http.newBuilder().addInterceptor(folder(refresh = null).playbackAuth()).build()
        // No marker: a playlist's own Drive link (with its own key) goes out exactly as it was, also while signed out.
        client.newCall(okhttp3.Request.Builder().url(drive.api + "/drive/v3/files/${other.id}?alt=media&key=k").build()).execute().close()
        assertEquals(null, drive.bearers.last())
        // The marker on an address that isn't Drive's: dropped, and nothing added.
        val elsewhere = FakeDrive().start()
        try {
            http.newBuilder().addInterceptor(folder().playbackAuth()).build()
                .newCall(okhttp3.Request.Builder().url(elsewhere.server.url("/drive/v3/files/x?alt=media")).header(DriveFolder.MARKER, "1").build()).execute().close()
            val seen = elsewhere.server.takeRequest()
            assertEquals(null, seen.getHeader("Authorization"))
            assertEquals(null, seen.getHeader(DriveFolder.MARKER))
        } finally {
            elsewhere.shutdown()
        }
    }

    @Test
    fun googleSayingItHasEveryByteButNoFileDoesNotSpin() {
        val real = drive.server.dispatcher
        drive.server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                val range = request.getHeader("Content-Range").orEmpty()
                if (request.method == "PUT" && range.isNotEmpty()) {
                    request.body.readByteArray()
                    val total = range.substringAfter('/')
                    return okhttp3.mockwebserver.MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-${total.toLong() - 1}")
                }
                return real.dispatch(request)
            }
        }
        val p = kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(10_000) { try { folder().upload(recording(size = 1000), "A.ts"); null } catch (e: DriveException) { e.problem } } }
        assertEquals(DriveProblem.SERVER, p)
        assertEquals("waited and gave up, not a busy loop", 6, waits.size)
    }

    @Test
    fun aCopyTriedAgainAfterItsUploadFinishedDoesNotUploadTwice() = runBlocking {
        val file = recording(size = 1000)
        val memory = UploadMemory.InMemory()
        val first = folder().upload(file, file.name, memory)
        // The check afterwards failed (the network), so the work runs again.
        val second = folder().upload(file, file.name, memory)
        assertEquals(first, second)
        assertEquals(1, drive.recordings().size)
        assertEquals(1, drive.log.count { it.startsWith("POST /upload") })
    }

    @Test
    fun aBusyServerMidUploadIsWaitedForAndTheCopyCarriesOn() = runBlocking {
        val file = recording()
        val f = folder()
        // Once, as the second piece arrives: busy for that piece and the next question.
        val once = java.util.concurrent.atomic.AtomicBoolean()
        drive.onRequest = { if (it.method == "PUT" && drive.pieceStarts.size == 1 && once.compareAndSet(false, true)) drive.busy.set(2) }
        f.upload(file, file.name)
        assertArrayEquals(file.readBytes(), drive.recordings().single().bytes)
        assertEquals("1 s, then 2 s, then on", listOf(1000L, 2000L), waits)
    }

    @Test
    fun aRefusalThatWontPassIsNotTriedAgain() {
        val f = folder()
        assertEquals(DriveProblem.REFUSED, f.failure(403, """{"error":{"code":403,"errors":[{"reason":"domainPolicy"}]}}""").problem)
        assertFalse(DriveException(DriveProblem.REFUSED, "").retry)
        assertEquals(DriveProblem.DAILY_LIMIT, f.failure(403, """{"error":{"code":403,"errors":[{"reason":"uploadLimitExceeded"}]}}""").problem)
        val daily = DriveException(DriveProblem.DAILY_LIMIT, "")
        assertTrue("the work tries again much later", daily.retry)
        assertFalse("but not within the same copy", daily.soon)
    }

    @Test
    fun aMissingLocalFileIsNotANetworkProblem() {
        val file = recording(size = 1000)
        file.delete()
        try { runBlocking { folder().upload(file, "A.ts") }; fail() } catch (e: IOException) { assertTrue(e is LocalFileGone) }
    }

    // --- Sedate TV: uploads that outlive the app ---

    @Test
    fun anUploadCarriesOnAfterARestartWithTheSessionKeptInTheBook() {
        val file = recording()
        val bookFile = File(tmp.root, "drive-uploads.json")
        val book = DriveUploadBook(bookFile)
        book.update(7) { DriveUpload(DriveUpload.UPLOADING) }
        try {
            runBlocking { folder().upload(file, file.name, book.memory(7)) { if (it >= 300_000L) throw UploadStopped() } }
            fail("stopped")
        } catch (e: UploadStopped) {
            assertFalse(e.byViewer)
        }
        assertNotNull("the session is in the file", book.get(7)?.session)
        assertTrue("and Google confirmed part of it", book.get(7)!!.sent > 0)
        // The app closes, the box restarts: a new book read from the file, a new Drive client, no token in memory.
        DriveTokens.forget()
        val again = DriveUploadBook(bookFile)
        assertEquals(book.get(7), again.get(7))
        val posts = drive.log.count { it.startsWith("POST /upload") }
        val url = runBlocking { folder().upload(file, file.name, again.memory(7)) }
        assertEquals("no new upload session", posts, drive.log.count { it.startsWith("POST /upload") })
        assertEquals("it asked Google how far it got", 1, drive.statusAsks.get())
        assertEquals("the first byte was sent only once", 1, drive.pieceStarts.count { it == 0L })
        assertArrayEquals(file.readBytes(), drive.recordings().single().bytes)
        assertEquals(url, again.get(7)?.url)
        assertNull("the session is forgotten once the file is there", again.get(7)?.session)
        assertFalse("no token in the file", bookFile.readText().contains("access-"))
    }

    @Test
    fun aSessionGoogleNoLongerHasStartsOverFromTheFirstByte() {
        val file = recording()
        val memory = UploadMemory.InMemory()
        try { runBlocking { folder().upload(file, file.name, memory) { if (it >= 300_000L) throw UploadStopped() } } } catch (e: UploadStopped) { }
        drive.loseSessions()
        runBlocking { folder().upload(file, file.name, memory) }
        assertEquals(2, drive.log.count { it.startsWith("POST /upload") })
        assertArrayEquals(file.readBytes(), drive.recordings().single().bytes)
    }

    @Test
    fun aKeptSessionIsUsedOnlyForTheSameFile() {
        val file = recording()
        val book = DriveUploadBook(File(tmp.root, "b.json"))
        book.update(1) { DriveUpload(DriveUpload.UPLOADING) }
        try { runBlocking { folder().upload(file, file.name, book.memory(1)) { if (it >= 300_000L) throw UploadStopped() } } } catch (e: UploadStopped) { }
        // The file changed meanwhile (another length): its old session is not used for it.
        file.appendBytes(ByteArray(5000))
        runBlocking { folder().upload(file, file.name, book.memory(1)) }
        assertEquals(0, drive.statusAsks.get())
        assertArrayEquals(file.readBytes(), drive.recordings().single().bytes)
    }

    @Test
    fun theQrCodeOpensTheAddressWithTheCodeWhenGoogleGivesOne() = runBlocking {
        val plain = auth().start()
        assertEquals("without one, the QR code is the address itself", plain.url, plain.qrUrl)
        drive.completeUrl = true
        val full = auth().start()
        assertTrue(full.qrUrl.endsWith("/device?user_code=TEST-CODE"))
        assertEquals("TEST-CODE", full.userCode)
    }

    @Test
    fun aRefusedSignInKeepsTheMessageSyncShowedBefore() = runBlocking {
        drive.revoked = true
        try { auth().accessToken("refresh-test-only"); fail() } catch (e: app.tiviate.data.backup.DriveAuthRefused) {
            assertEquals("invalid_grant", e.error)
            assertEquals("HTTP 400", e.message)
        }
    }
}
