package app.tiviate.data.record

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Sedate TV (dvr-storage): a recording uploading to Google Drive while it records, against [ScriptedDrive] on a virtual
 * clock (pure JVM, nothing talks to Google). Pieces here are 256 KiB (Google's smallest) and the recording 100 kB/s,
 * so a 30 s recording goes up in about a dozen pieces. Every test ends by checking the invariants: the box copy goes only
 * when Drive's copy has the same size and MD5, never two files for one recording, nothing of the recording lost.
 */
class LiveUploaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val clock = VClock()
    private val chunk = 256 * 1024L
    private val lag = 64 * 1024L

    private fun recording(seconds: Long = 30, rate: Long = 100_000) = GrowingRecording(tmp.newFile(), clock, rate, seconds * 1000)

    private fun uploader(drive: LiveDrive, host: LiveHost, store: LiveStore, gate: Semaphore = Semaphore(1)) =
        LiveUploader(drive, host, store, clock, gate, chunk, lag, pollMs = 1_000)

    /**
     * Runs the upload the way its work does: a run that ends [LiveOutcome.Later] runs again after WorkManager's backoff
     * (the clock moves on, the recording keeps growing); a killed app runs it again from the saved state.
     */
    private fun runToEnd(drive: () -> LiveDrive, host: FakeHost, store: MemoryStore, maxRuns: Int = 200): LiveOutcome = runBlocking {
        repeat(maxRuns) {
            val out = try { uploader(drive(), host, store).run() } catch (e: ScriptedDrive.Killed) { null }
            when (out) {
                null, LiveOutcome.AccountChanged -> {}
                is LiveOutcome.Later -> { clock.t += LiveUploader.nextRunDelayMs(store.saved!!) }
                else -> return@runBlocking out
            }
        }
        error("did not finish")
    }

    private fun runToEnd(drive: ScriptedDrive, host: FakeHost, store: MemoryStore = MemoryStore()) = runToEnd({ drive }, host, store)

    /** One live file in Drive, byte for byte the box file as it was when the box copy went. */
    private fun assertOneWholeCopy(drive: ScriptedDrive, host: FakeHost) {
        val live = drive.live()
        assertEquals("one file in Drive for one recording", 1, live.size)
        assertNotNull("the box copy went", host.finalBytes)
        assertArrayEquals(host.finalBytes, live.single().bytes)
        assertFalse(host.rec.file.exists())
        assertTrue(host.movedTo!!.endsWith(live.single().id))
    }

    // --- Pieces and offsets ---

    @Test
    fun whileItRecordsWholePiecesGoUpBehindTheEndAndTheLastOneNamesTheTotal() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        val lengthsSeen = ArrayList<Pair<Long, Long>>() // (piece end, file length when sent)
        drive.onSend = { c -> lengthsSeen += (c.offset + c.length) to rec.file.length(); null }
        val out = runToEnd(drive, host)
        assertTrue(out is LiveOutcome.Moved)
        assertOneWholeCopy(drive, host)
        val whileRecording = drive.sends.filter { it.total == null }
        assertTrue("most of it went up while recording", whileRecording.size >= 8)
        whileRecording.forEach { assertEquals("a whole number of 256 KiB pieces", 0L, it.length % LiveUploader.STEP) }
        lengthsSeen.zip(drive.sends).filter { it.second.total == null }.forEach { (seen, _) -> assertTrue("at least the lag behind the end", seen.second - seen.first >= lag) }
        val last = drive.sends.last()
        assertEquals(3_000_000L, last.total)
        assertEquals("only the tail was left at the end", 3_000_000L, last.offset + last.length)
        assertTrue(last.length <= chunk)
        assertEquals("the pieces follow each other with no gap or overlap", drive.sends.map { it.offset }, drive.sends.runningFold(0L) { a, c -> a + c.length }.dropLast(1))
    }

    @Test
    fun googleKeepingLessThanWasSentIsBelievedAndTheRestIsSentAgain() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.n == 3) ScriptedDrive.Fault.ShortRange(c.offset + 100_000) else null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertEquals("the next piece starts where Google said", drive.sends[2].offset + 100_000, drive.sends[3].offset)
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun aResumeIncompleteWithNoRangeStartsAgainFromTheFirstByte() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.n == 4) ScriptedDrive.Fault.NoRange else null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertEquals(0L, drive.sends[4].offset)
        assertEquals("in the same session", 1, drive.calls.count { it.second == "start" })
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun googleClaimingBytesItWasNeverSentIsNotTrusted() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.n == 2) ScriptedDrive.Fault.Beyond(5_000_000) else null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertEquals("a fresh session", 2, drive.calls.count { it.second == "start" })
        assertTrue("the doubtful one was ended", drive.cancelled.isNotEmpty())
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun theUnknownTotalRefusedMeansItUploadsOnceTheRecordingEnds() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock).apply { refuseUnknownTotal = true }
        val store = MemoryStore()
        assertTrue(runToEnd(drive, host, store) is LiveOutcome.Moved)
        assertTrue(store.saved!!.knownLengthOnly)
        assertTrue("after the end, every piece named the total", drive.sends.drop(1).all { it.total == 3_000_000L })
        assertOneWholeCopy(drive, host)
    }

    // --- Network ---

    @Test
    fun aConnectionLostMidPieceAsksGoogleAndCarriesOn() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.n == 3 || c.n == 6) ScriptedDrive.Fault.Drop(keep = 100_000) else null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertTrue(drive.calls.count { it.second == "ask" } >= 2)
        assertEquals(1, drive.calls.count { it.second == "start" })
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun wifiOffForAnHourThenBackFinishesWithoutLosingAByteAndWithoutHammering() {
        val rec = recording(seconds = 3 * 3600, rate = 1_000) // 3 h at 1 kB/s, so pieces still come
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (clock.t in 1_800_000L until 5_400_000L) ScriptedDrive.Fault.Fail(DriveException(DriveProblem.NETWORK, "no route")) else null }
        drive.onAsk = { if (clock.t in 1_800_000L until 5_400_000L) ScriptedDrive.Fault.Fail(DriveException(DriveProblem.NETWORK, "no route")) else null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertOneWholeCopy(drive, host)
        assertEquals(10_800_000L, host.finalBytes!!.size.toLong())
        val inOutage = drive.attemptsBetween(1_800_000L, 5_400_000L)
        assertTrue("at most 20 tries in the hour without network ($inOutage)", inOutage <= 20)
    }

    @Test
    fun googleDownForHoursCostsAFewTriesAnHourNotABusyLoop() {
        val rec = recording(seconds = 60)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock).apply { down = DriveException(DriveProblem.SERVER, "HTTP 503") }
        val store = MemoryStore()
        runBlocking {
            while (clock.t < 6 * 3_600_000L) {
                val out = uploader(drive, host, store).run()
                assertTrue(out is LiveOutcome.Later)
                clock.t += LiveUploader.nextRunDelayMs(store.saved!!)
            }
        }
        val first = drive.attemptsBetween(0, 3_600_000L)
        assertTrue("first hour: $first tries", first <= 20)
        for (h in 1 until 6) {
            val n = drive.attemptsBetween(h * 3_600_000L, (h + 1) * 3_600_000L)
            assertTrue("hour $h: $n tries", n <= 6)
        }
        assertTrue("the recording itself is whole on the box", rec.file.length() == 6_000_000L)
        // Google back: it finishes.
        drive.down = null
        assertTrue(runToEnd(drive, host, store) is LiveOutcome.Moved)
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun retryAfterIsHonouredAndWaitsHaveJitterAndACap() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.n == 2) ScriptedDrive.Fault.Fail(DriveException(DriveProblem.LIMIT, "HTTP 429", retryAfterMs = 90_000)) else null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertTrue(clock.sleeps.contains(90_000L))
        assertEquals(1_500L, LiveUploader.delayMs(1, null, 0.5))
        assertEquals(1_000L, LiveUploader.delayMs(1, null, 0.0))
        assertEquals(10 * 60_000L, LiveUploader.delayMs(30, null, 1.0))
        assertEquals(5 * 60 * 60_000L, LiveUploader.retryDelayMs(40))
        assertEquals(60 * 60_000L, LiveUploader.nextRunDelayMs(DriveUpload(DriveUpload.WAITING, failures = 99)))
        assertEquals(60_000L, LiveUploader.nextRunDelayMs(DriveUpload(DriveUpload.WAITING, failures = 4)))
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun anUploadSlowerThanTheRecordingFallsBehindAndSimplyFinishesAfterwards() {
        val rec = recording(seconds = 60, rate = 100_000)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock).apply { uplink = 40_000 } // 40 kB/s up, 100 kB/s recorded
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertTrue("it finished well after the programme", clock.t > 120_000)
        assertEquals("the recording was never held back", 6_000_000L, host.finalBytes!!.size.toLong())
        assertOneWholeCopy(drive, host)
    }

    // --- Google ---

    @Test
    fun aSessionGoogleForgotStartsAgainFromTheBoxFile() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.n == 5) { drive.loseSessions(); null } else null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertEquals(2, drive.calls.count { it.second == "start" })
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun aFullDriveKeepsTheBoxCopyStopsTryingAndCarriesOnLaterInTheSameSession() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        val store = MemoryStore()
        drive.onSend = { c -> if (c.n == 4) { drive.full = true; ScriptedDrive.Fault.Fail(DriveException(DriveProblem.FULL, "HTTP 403")) } else null }
        val out = runToEnd(drive, host, store)
        assertEquals(LiveOutcome.BoxOnly(DriveProblem.FULL), out)
        assertEquals(DriveUpload.FAILED, store.saved!!.state)
        assertEquals("FULL", store.saved!!.problem)
        assertNotNull("the session is kept for later", store.saved!!.session)
        assertTrue(rec.file.exists())
        assertEquals("no hammering: it stopped at the first refusal", 4, drive.sends.size)
        // Room in Drive again (a trigger runs it): it goes on from where Google is.
        drive.full = false
        drive.onSend = null
        clock.t += 120_000
        assertTrue(runToEnd(drive, host, store) is LiveOutcome.Moved)
        assertEquals(1, drive.calls.count { it.second == "start" })
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun aSignInTakenBackStopsQuietlyAndKeepsTheBoxCopy() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        val store = MemoryStore()
        drive.onSend = { c -> if (c.n == 3) { drive.revoked = true; null } else null }
        assertEquals(LiveOutcome.BoxOnly(DriveProblem.REVOKED), runToEnd(drive, host, store))
        assertTrue(rec.file.exists())
        assertNull(host.movedTo)
        assertEquals("REVOKED", store.saved!!.problem)
    }

    @Test
    fun aMismatchNeverRemovesTheBoxCopyIsRetriedOnceThenReported() {
        val rec = recording(seconds = 10)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock).apply { corrupt = 1 }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertEquals("the bad copy went to the bin", 1, drive.files.values.count { it.trashed })
        assertOneWholeCopy(drive, host)

        val rec2 = recording(seconds = 10)
        val host2 = FakeHost(rec2)
        val drive2 = ScriptedDrive(clock).apply { corrupt = 99 }
        val store = MemoryStore()
        assertEquals(LiveOutcome.BoxOnly(DriveProblem.MISMATCH), runToEnd(drive2, host2, store))
        assertTrue("the box copy stays", rec2.file.exists())
        assertNull(host2.movedTo)
        assertTrue("nothing wrong is left in Drive", drive2.live().isEmpty())
        assertEquals(2, store.saved!!.mismatches)
        assertEquals("retried once from scratch, then reported", 2, drive2.calls.count { it.second == "start" })
    }

    @Test
    fun aSizeThatDoesNotMatchNeverRemovesTheBoxCopy() {
        val rec = recording(seconds = 10)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock).apply { sizeOff = 1 }
        val store = MemoryStore()
        assertEquals(LiveOutcome.BoxOnly(DriveProblem.MISMATCH), runToEnd(drive, host, store))
        assertTrue("the box copy stays", rec.file.exists())
        assertNull(host.movedTo)
        assertTrue(drive.live().isEmpty())
    }

    @Test
    fun aChecksumGoogleHasNotWorkedOutYetIsWaitedFor() {
        val rec = recording(seconds = 10)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock).apply { md5Late = 2 }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun anAnswerLostAfterTheLastPieceGivesOneFileNotTwo() {
        val rec = recording(seconds = 10)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.total != null) ScriptedDrive.Fault.LoseAnswer else null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun aFileMadeByALostAnswerIsFoundByItsMarkWhenTheSessionIsGoneToo() {
        val rec = recording(seconds = 10)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.total != null) { ScriptedDrive.Fault.LoseAnswer } else null }
        drive.onAsk = { drive.loseSessions(); null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertEquals("no second upload of it", 1, drive.calls.count { it.second == "start" })
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun theFolderDeletedInDriveIsMadeAgainAndTheRecordingGoesUpWhole() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.total != null && drive.folders.size == 1) { drive.trashFolder(); null } else null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertEquals(2, drive.folders.size)
        assertOneWholeCopy(drive, host)
    }

    // --- Device ---

    @Test
    fun anAppKilledMidPieceCarriesOnFromWhereGoogleIsInTheSameSession() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        val store = MemoryStore()
        drive.onSend = { c -> if (c.n == 4 || c.n == 9) ScriptedDrive.Fault.Kill(keep = 131_072) else null }
        assertTrue(runToEnd({ drive }, host, store) is LiveOutcome.Moved)
        assertEquals("the same session after each kill", 1, drive.calls.count { it.second == "start" })
        assertEquals("the piece after a kill starts where Google is", drive.sends[3].offset + 131_072, drive.sends[4].offset)
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun aRebootWithSeveralUploadsWaitingCarriesEachOnFromItsSavedState() {
        val drive = ScriptedDrive(clock)
        val recs = List(3) { recording(seconds = 20) }
        val hosts = recs.map { FakeHost(it) }
        val stores = List(3) { MemoryStore() }
        // Each gets part of the way, then the box goes off (the runs die).
        var sendsLeft = 4
        drive.onSend = { if (--sendsLeft < 0) ScriptedDrive.Fault.Kill(0) else null }
        runBlocking { hosts.indices.forEach { i -> sendsLeft = 4; runCatching { uploader(drive, hosts[i], stores[i]).run() } } }
        stores.forEach { assertNotNull(it.saved!!.session) }
        drive.onSend = null
        clock.t += 3_600_000 // back an hour later; the recordings ended meanwhile
        hosts.indices.forEach { i -> assertTrue(runToEnd(drive, hosts[i], stores[i]) is LiveOutcome.Moved) }
        assertEquals(3, drive.calls.count { it.second == "start" })
        assertEquals(3, drive.live().size)
        hosts.forEach { h -> assertTrue(drive.live().any { it.bytes.contentEquals(h.finalBytes) }) }
    }

    @Test
    fun twoRecordingsAtOnceSendOnePieceAtATimeAndBothFinish() {
        val drive = ScriptedDrive(clock)
        val a = FakeHost(recording(seconds = 20))
        val b = FakeHost(recording(seconds = 20))
        val gate = Semaphore(1)
        val outs = arrayOfNulls<LiveOutcome>(2)
        runBlocking {
            launch { outs[0] = uploader(drive, a, MemoryStore(), gate).run() }
            launch { outs[1] = uploader(drive, b, MemoryStore(), gate).run() }
        }
        assertTrue(outs.all { it is LiveOutcome.Moved })
        assertEquals("one piece on the way at a time", 1, drive.mostInFlight)
        assertEquals(2, drive.live().size)
    }

    @Test
    fun memoryStaysBoundedByOneSmallBuffer() {
        val rec = recording(seconds = 60)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        val big = LiveUploader(drive, host, MemoryStore(), clock, Semaphore(1), chunk = 8 * 1024 * 1024L, lag = lag, pollMs = 1_000)
        assertTrue(runBlocking { big.run() } is LiveOutcome.Moved)
        assertTrue("8 MiB pieces read ${drive.largestRead} bytes at once", drive.largestRead <= FileSlice.BUFFER)
    }

    @Test
    fun theRecordingFailingPartWayUploadsWhatWasSavedAndAnEmptyOneLeavesNothing() {
        val rec = recording(seconds = 60)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.n == 5) { rec.endMs = clock.t; null } else null } // the stream died; it ends with what it has
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertOneWholeCopy(drive, host)
        assertTrue(host.finalBytes!!.size < 6_000_000)

        val empty = FakeHost(recording(seconds = 0))
        val drive2 = ScriptedDrive(clock)
        val store = MemoryStore()
        assertEquals(LiveOutcome.Dropped, runToEnd(drive2, empty, store))
        assertNull(store.saved)
        assertTrue(drive2.live().isEmpty())
    }

    @Test
    fun aRecordingResumedAfterAStreamDropStillMatchesItsFinalFile() {
        val rec = recording(seconds = 40)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        var trimmed = false
        host.onIdle = {
            // The stream went away: the recorder trims the last partial packet and later writes on after a gap.
            if (!trimmed && clock.t > 15_000) {
                trimmed = true
                val keep = rec.file.length() / 188 * 188 - 188 + 50 // up to one packet, partly written
                java.io.RandomAccessFile(rec.file, "rw").use { it.setLength(keep / 188 * 188) }
                rec.file.appendBytes(ByteArray(188 * 3) { 0x47 })
            }
        }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertTrue(trimmed)
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun aBoxFileShorterThanWhatGoogleHoldsStartsAgainFromScratch() {
        val rec = recording(seconds = 30)
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        var cut = false
        drive.onSend = { c ->
            if (c.n == 6 && !cut) { cut = true; java.io.RandomAccessFile(rec.file, "rw").use { it.setLength(100_000) } }
            null
        }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun aUsbDriveUnpluggedAtTheEndKeepsDrivesCopyAndTriesAgainLater() {
        val rec = recording(seconds = 10)
        val host = object : LiveHost by FakeHost(rec) {
            var away = false
            override suspend fun file() = if (away) null else rec.file
        }
        val drive = ScriptedDrive(clock)
        val store = MemoryStore()
        drive.onSend = { c -> if (c.total != null) { host.away = true; null } else null }
        val out = runBlocking { uploader(drive, host, store).run() }
        assertEquals(LiveOutcome.BoxOnly(DriveProblem.NOT_FOUND), out)
        assertEquals(1, drive.files.size)
        assertFalse(drive.files.values.single().trashed)
        assertTrue(RecordingStorage.due(mapOf(1L to store.saved!!), RecordingStorage.Trigger.APP_START, clock.now()).contains(1L))
    }

    @Test
    fun aClockThatJumpsDoesNotDisturbTheUpload() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        drive.onSend = { c -> if (c.n == 3) clock.wallShift = -2 * 86_400_000L; if (c.n == 6) clock.wallShift = 5 * 86_400_000L; null }
        assertTrue(runToEnd(drive, host) is LiveOutcome.Moved)
        assertOneWholeCopy(drive, host)
    }

    // --- The viewer ---

    @Test
    fun deletingTheRecordingWhileItUploadsEndsTheSessionAndLeavesNothingInDrive() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        val store = MemoryStore()
        drive.onSend = { c -> if (c.n == 4) { host.gone = true; null } else null }
        assertEquals(LiveOutcome.Dropped, runToEnd(drive, host, store))
        assertEquals(1, drive.cancelled.size)
        assertTrue(drive.live().isEmpty())
        assertNull(store.saved)
    }

    @Test
    fun deletedWhileGoogleIsUnreachableTheLeftoversAreCleanedLater() = runBlocking {
        val drive = ScriptedDrive(clock)
        val u = DriveUpload(DriveUpload.UPLOADING, session = "s9", token = "t1", fileId = null)
        drive.sessions["s9"] = ScriptedDrive.S("s9", "f", "n", "t1", null)
        drive.down = DriveException(DriveProblem.NETWORK, "offline")
        assertTrue(runCatching { LiveUploader.discard(drive, u) }.isFailure)
        drive.down = null
        LiveUploader.discard(drive, u)
        assertEquals(listOf("s9"), drive.cancelled)
        assertTrue(RecordingStorage.due(mapOf(7L to u.copy(state = DriveUpload.DISCARD)), RecordingStorage.Trigger.APP_START, 0).contains(7L))
    }

    @Test
    fun switchingToThisBoxOnlyMidUploadEndsItAndKeepsTheBoxCopy() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        val store = MemoryStore()
        drive.onSend = { c -> if (c.n == 3) { host.wanted = false; null } else null }
        assertEquals(LiveOutcome.Dropped, runToEnd(drive, host, store))
        assertTrue(rec.file.exists())
        assertTrue(drive.live().isEmpty())
        assertEquals(1, drive.cancelled.size)
        assertNull(store.saved)
    }

    @Test
    fun signingOutMidUploadKeepsTheBoxCopyAndSaysWhy() {
        val rec = recording()
        val host = FakeHost(rec)
        val drive = ScriptedDrive(clock)
        val store = MemoryStore()
        drive.onSend = { c -> if (c.n == 3) { host.account = null; null } else null }
        assertEquals(LiveOutcome.BoxOnly(DriveProblem.SIGNED_OUT), runToEnd(drive, host, store))
        assertTrue(rec.file.exists())
        assertEquals(1, drive.cancelled.size)
        assertEquals("SIGNED_OUT", store.saved!!.problem)
    }

    @Test
    fun anotherGoogleAccountMidUploadNeverGetsTheRestOfTheOldSession() {
        val rec = recording()
        val host = FakeHost(rec)
        val a = ScriptedDrive(clock, "A")
        val b = ScriptedDrive(clock, "B")
        val store = MemoryStore()
        a.onSend = { c -> if (c.n == 3) { host.account = "B"; null } else null }
        val out = runToEnd({ if (host.account == "A") a else b }, host, store)
        assertTrue(out is LiveOutcome.Moved)
        assertEquals("A's session got no piece after the switch", 3, a.sends.size)
        assertTrue("A's half-made upload was ended", a.cancelled.isNotEmpty())
        assertTrue("A has no file of it", a.live().isEmpty())
        assertEquals("B got the whole recording from the first byte", 0L, b.sends.first().offset)
        assertOneWholeCopy(b, host)
        assertEquals("B", store.saved!!.account)
    }

    @Test
    fun aCopyBeingWatchedIsRemovedOnlyWhenPlaybackEndsAndOnlyIfDriveStillHasIt() {
        val rec = recording(seconds = 10)
        val host = FakeHost(rec).apply { playing = true }
        val drive = ScriptedDrive(clock)
        val store = MemoryStore()
        assertTrue(runToEnd(drive, host, store) is LiveOutcome.Confirmed)
        assertEquals(DriveUpload.UPLOADED, store.saved!!.state)
        assertTrue("not under the viewer", rec.file.exists())
        // Playback ended, but the viewer deleted the file in Drive meanwhile: the box copy stays, and it goes up again.
        host.playing = false
        drive.files.values.single().trashed = true
        assertTrue(runToEnd(drive, host, store) is LiveOutcome.Moved)
        assertEquals(1, drive.live().size)
        assertOneWholeCopy(drive, host)
    }

    @Test
    fun choosingThisBoxOnlyLaterKeepsADriveCopyThatWasAlreadyConfirmed() = runBlocking {
        val rec = recording(seconds = 10)
        val host = FakeHost(rec).apply { playing = true }
        val drive = ScriptedDrive(clock)
        val store = MemoryStore()
        assertTrue(uploader(drive, host, store).run() is LiveOutcome.Confirmed)
        host.wanted = false
        assertTrue(uploader(drive, host, store).run() is LiveOutcome.Confirmed)
        assertEquals(1, drive.live().size)
        assertTrue(rec.file.exists())
    }
}
