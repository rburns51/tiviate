package app.tiviate.diag

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate playback-diag: the records file stays small, survives damage, and clears. */
class RecordStoreTest {
    private val dir: File = Files.createTempDirectory("records").toFile()
    private val now = 100L * RecordSummary.DAY_MS
    private val direct = Executor { it.run() }

    @After
    fun cleanUp() { dir.deleteRecursively() }

    private fun record(at: Long, channel: String = "News One") = PlaybackRecord(atMs = at, kind = PlaybackRecord.Kind.LIVE, channel = channel, firstPictureMs = 900, totalMs = 10_000)

    @Test
    fun recordsComeBackNewestFirstAfterARestart() {
        val store = RecordStore(dir, { now }, direct)
        store.load()
        (1..5).forEach { store.add(record(now - it * 1_000L, "Ch $it")) }
        assertEquals(listOf("Ch 1", "Ch 2", "Ch 3", "Ch 4", "Ch 5"), store.records.value.map { it.channel })
        val again = RecordStore(dir, { now }, direct).also { it.load() }
        assertEquals(store.records.value, again.records.value)
    }

    @Test
    fun keepsTheNewest300() {
        val store = RecordStore(dir, { now }, direct).also { it.load() }
        (1..340).forEach { store.add(record(now - (400 - it) * 1_000L, "Ch $it")) }
        assertEquals(300, store.records.value.size)
        assertEquals("Ch 340", store.records.value.first().channel)
        assertEquals("Ch 41", store.records.value.last().channel)
        assertEquals(300, RecordStore(dir, { now }, direct).also { it.load() }.records.value.size)
    }

    @Test
    fun dropsRecordsOlderThan14DaysAndClockErrors() {
        val kept = RecordStore.trim(listOf(record(now - 15 * RecordSummary.DAY_MS), record(now - 13 * RecordSummary.DAY_MS), record(now + 2 * RecordSummary.DAY_MS)), now)
        assertEquals(listOf(now - 13 * RecordSummary.DAY_MS), kept.map { it.atMs })
    }

    @Test
    fun staysUnderAMegabyte() {
        val big = (1..300).map { record(now - it * 1_000L, "x".repeat(5_000)) }
        val kept = RecordStore.trim(big, now)
        val bytes = kept.sumOf { RecordCodec.encode(it).length + 1 }
        assertTrue("$bytes", bytes <= RecordStore.MAX_BYTES)
        assertTrue(kept.size in 150..299)
        assertEquals("the newest are the ones kept", now - 1_000L, kept.last().atMs)
    }

    @Test
    fun aDamagedOrHalfWrittenFileLosesOnlyTheDamagedLines() {
        val good = RecordCodec.encode(record(now - 2_000))
        val half = RecordCodec.encode(record(now - 1_000)).take(40)
        File(dir, RecordStore.FILE).writeText("$good\nnot json at all\n{\"v\":1,\"kind\":\"NOPE\"}\n\u0000\u0000\n$half")
        val store = RecordStore(dir, { now }, direct).also { it.load() }
        assertEquals(listOf(now - 2_000), store.records.value.map { it.atMs })
        assertEquals("the file was written again without them", good + "\n", File(dir, RecordStore.FILE).readText())
        store.add(record(now))
        assertEquals(2, RecordStore(dir, { now }, direct).also { it.load() }.records.value.size)
    }

    @Test
    fun aMissingFolderOrFileIsNoRecords() {
        val store = RecordStore(File(dir, "not/yet"), { now }, direct).also { it.load() }
        assertEquals(emptyList<PlaybackRecord>(), store.records.value)
        store.add(record(now))
        assertEquals(1, store.records.value.size)
    }

    @Test
    fun clearEmptiesTheFileAndTheList() {
        val store = RecordStore(dir, { now }, direct).also { it.load() }
        store.add(record(now))
        store.clear()
        assertEquals(emptyList<PlaybackRecord>(), store.records.value)
        assertEquals(emptyList<PlaybackRecord>(), RecordStore(dir, { now }, direct).also { it.load() }.records.value)
    }

    @Test
    fun writesWaitForTheBackgroundThread() {
        val queued = ArrayList<Runnable>()
        val store = RecordStore(dir, { now }, Executor { queued += it })
        store.load()
        store.add(record(now))
        assertTrue("nothing written on the caller's thread", !File(dir, RecordStore.FILE).exists() && store.records.value.isEmpty())
        queued.toList().forEach { it.run() }
        assertEquals(1, store.records.value.size)
        assertTrue(File(dir, RecordStore.FILE).readText().isNotBlank())
    }
}
