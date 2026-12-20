package app.tiviate.data.record

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Sedate TV (playback-fix): the cut index lives inside the recording's own file, so the upload, a mismatch, the box copy's
 * removal, a deletion and automatic deletion all handle one file, and the copy in Drive always carries the index that
 * belongs to its bytes. The recording is sealed (its index added) before the upload sees it end, as [RecordingWorker] does.
 */
class RecordingIndexUploadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val clock = VClock()

    /** A recording whose index is added the moment it ends, before the uploader can see it ended. */
    private inner class SealingHost(val inner: FakeHost) : LiveHost by inner {
        var trailer: ByteArray? = null
        override suspend fun recording(): LiveHost.Rec {
            val s = inner.recording()
            if (s == LiveHost.Rec.ENDED && trailer == null) {
                val len = inner.rec.file.length() / 188 * 188
                java.io.RandomAccessFile(inner.rec.file, "rw").use { it.setLength(len) }
                val index = RecordingIndex((0 until len / 188_000).map { RecordingIndex.Piece(it * 188_000, 188_000, 4_000_000, false, 0) }, listOf(ByteArray(376) { 0x47 }))
                trailer = index.trailer().also { inner.rec.file.appendBytes(it) }
            }
            return s
        }
    }

    private fun run(drive: ScriptedDrive, host: LiveHost, store: MemoryStore = MemoryStore()): LiveOutcome = runBlocking {
        repeat(200) {
            when (val out = LiveUploader(drive, host, store, clock, Semaphore(1), 256 * 1024L, 64 * 1024L, pollMs = 1_000).run()) {
                is LiveOutcome.Later -> clock.t += LiveUploader.nextRunDelayMs(store.saved!!)
                LiveOutcome.AccountChanged -> {}
                else -> return@runBlocking out
            }
        }
        error("did not finish")
    }

    @Test
    fun theCopyInDriveCarriesTheIndexAndPlaysThroughIt() {
        val rec = GrowingRecording(tmp.newFile("r.ts"), clock, 100_000, 30_000)
        val fake = FakeHost(rec)
        val host = SealingHost(fake)
        val drive = ScriptedDrive(clock)
        assertTrue(run(drive, host) is LiveOutcome.Moved)
        val copy = drive.live().single()
        assertArrayEquals("Drive has the box file with its index, byte for byte", fake.finalBytes, copy.bytes)
        val tail = copy.bytes.copyOfRange(copy.bytes.size - RecordingIndex.TAIL_BYTES, copy.bytes.size)
        val index = RecordingIndex.read(tail)
        assertNotNull("the index reads from the copy's last bytes", index)
        assertEquals(RecordingIndex.read(host.trailer!!)!!.pieces, index!!.pieces)
        assertEquals("one file in Drive: no separate index to keep in step", 1, drive.files.size)
    }

    @Test
    fun aMismatchedCopyIsReplacedWholeIndexIncluded() {
        val rec = GrowingRecording(tmp.newFile("r.ts"), clock, 100_000, 10_000)
        val fake = FakeHost(rec)
        val host = SealingHost(fake)
        val drive = ScriptedDrive(clock).apply { corrupt = 1 }
        assertTrue(run(drive, host) is LiveOutcome.Moved)
        val copy = drive.live().single()
        assertArrayEquals(fake.finalBytes, copy.bytes)
        assertNotNull(RecordingIndex.read(copy.bytes.copyOfRange(copy.bytes.size - host.trailer!!.size, copy.bytes.size)))
    }

    @Test
    fun deletingInDriveBinsTheOneFileAndNothingIsLeftBehind() = runBlocking {
        val rec = GrowingRecording(tmp.newFile("r.ts"), clock, 100_000, 10_000)
        val host = SealingHost(FakeHost(rec))
        val drive = ScriptedDrive(clock)
        assertTrue(run(drive, host) is LiveOutcome.Moved)
        // The viewer's Delete (and automatic deletion, which removes the same row and file) bins the recording's file.
        drive.remove(drive.live().single().id)
        assertTrue(drive.live().isEmpty())
        assertTrue("no other file of it anywhere", drive.files.values.all { it.trashed })
    }
}
