package app.tiviate.diag

import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Sedate TV (playback-diag): the playback records, in one small file in the app's private folder (one record per line).
 * Not in the database on purpose: nothing here needs a schema, and a damaged file costs only the damaged lines.
 *
 * Kept: the newest [MAX_COUNT] records and none older than [MAX_AGE_MS], and never more than about [MAX_BYTES] on disk.
 * Every read and write runs on one background thread, in order; [records] is what the screen shows, newest first.
 */
class RecordStore(
    private val dir: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "playback-records").apply { isDaemon = true } },
) {
    private val file get() = File(dir, FILE)
    private val _records = MutableStateFlow<List<PlaybackRecord>>(emptyList())
    /** Newest first. Empty until the file has been read (at once after [load]). */
    val records: StateFlow<List<PlaybackRecord>> = _records

    /** Lines written since the file was last trimmed. */
    private var appended = 0

    /** Reads the file (once, at start); a damaged or half-written line is skipped and the file written again without it. */
    fun load() = io.execute {
        val read = readFile()
        val kept = trim(read.records, now())
        if (kept.size != read.records.size || read.damaged) writeAll(kept)
        _records.value = kept.asReversed().toList()
    }

    fun add(record: PlaybackRecord) = io.execute {
        val list = (_records.value.asReversed() + record).sortedBy { it.atMs }
        runCatching {
            dir.mkdirs()
            file.appendText(RecordCodec.encode(record) + "\n")
            appended++
        }
        val kept = trim(list, now())
        // Trimmed on disk now and then (not on every start): when over the count or the size.
        if (kept.size != list.size || appended >= TRIM_EVERY || file.length() > MAX_BYTES) { writeAll(kept); appended = 0 }
        _records.value = kept.asReversed().toList()
    }

    /** "Clear Playback Records". */
    fun clear() = io.execute {
        runCatching { file.delete() }
        appended = 0
        _records.value = emptyList()
    }

    /** Waits until every write asked for so far is done (tests, and the log export). */
    fun flush() {
        val done = java.util.concurrent.CountDownLatch(1)
        io.execute { done.countDown() }
        done.await(5, java.util.concurrent.TimeUnit.SECONDS)
    }

    private data class Read(val records: List<PlaybackRecord>, val damaged: Boolean)

    private fun readFile(): Read {
        val f = file
        if (!f.exists()) return Read(emptyList(), false)
        // A file far over the limit (damaged, or written by something else) is read only at its end.
        val text = runCatching {
            if (f.length() <= MAX_BYTES * 2) f.readText()
            else java.io.RandomAccessFile(f, "r").use { raf ->
                raf.seek(f.length() - MAX_BYTES)
                val bytes = ByteArray(MAX_BYTES.toInt())
                raf.readFully(bytes)
                String(bytes, Charsets.UTF_8).substringAfter('\n')
            }
        }.getOrNull() ?: return Read(emptyList(), true)
        var damaged = f.length() > MAX_BYTES * 2
        val out = ArrayList<PlaybackRecord>()
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            val r = RecordCodec.decode(line)
            if (r == null) damaged = true else out += r
        }
        return Read(out.sortedBy { it.atMs }, damaged)
    }

    /** Written to a new file first and then moved over the old one: a kill half-way leaves the old file whole. */
    private fun writeAll(records: List<PlaybackRecord>) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "$FILE.tmp")
            tmp.writeText(records.joinToString("") { RecordCodec.encode(it) + "\n" })
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }

    companion object {
        const val FILE = "records.jsonl"
        const val MAX_COUNT = 300
        const val MAX_AGE_MS = 14 * 24 * 60 * 60_000L
        const val MAX_BYTES = 1_000_000L
        private const val TRIM_EVERY = 50

        /**
         * The records to keep, oldest first: none older than [MAX_AGE_MS] (or dated in the future by more than a day, a clock
         * that was wrong), at most [MAX_COUNT], and the newest ones that fit in [MAX_BYTES].
         */
        fun trim(records: List<PlaybackRecord>, nowMs: Long, maxCount: Int = MAX_COUNT, maxAgeMs: Long = MAX_AGE_MS, maxBytes: Long = MAX_BYTES): List<PlaybackRecord> {
            val recent = records.filter { nowMs - it.atMs <= maxAgeMs && it.atMs - nowMs <= RecordSummary.DAY_MS }.sortedBy { it.atMs }.takeLast(maxCount)
            var bytes = 0L
            val kept = ArrayList<PlaybackRecord>()
            for (r in recent.asReversed()) {
                bytes += RecordCodec.encode(r).toByteArray(Charsets.UTF_8).size + 1
                if (bytes > maxBytes) break
                kept += r
            }
            return kept.asReversed()
        }
    }
}
