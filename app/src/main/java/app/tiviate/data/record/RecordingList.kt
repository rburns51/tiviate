package app.tiviate.data.record

import java.io.File
import java.util.Locale

/**
 * Sedate TV (watch while recording): a growing HLS list beside a recording that is still being made, so the player can
 * open it from Recordings, play it from its start and seek up to what is written so far. The recording itself stays
 * one ordinary file, unchanged; the list only points into it by byte ranges (an EVENT list: pieces are only added).
 * When the recording ends the list says so (EXT-X-ENDLIST) and the player plays to the end as for any file.
 *
 * A plain MPEG-TS recording is cut by [TsCutIndex]; each piece comes with the stream's PAT and PMT as a small file of
 * its own (EXT-X-MAP), so the player can start reading at any piece. An HLS recording keeps its source's segments.
 * Pieces are listed only once the bytes are in the file: [flush] is called first.
 */
class RecordingList(private val dir: File) {
    /** Writes what the recorder still holds in memory to the file. */
    var flush: () -> Unit = {}

    private var media: String? = null
    private val entries = StringBuilder()
    private var targetSeconds = 1
    private var maps = 0
    private var lastTables: ByteArray? = null
    private var nextDiscontinuity = false
    private var ended = false
    private var cutter: TsCutIndex? = null

    val file: File get() = File(dir, LIST)

    /**
     * The recording's file is open at [mediaUri]; [startOffset] bytes were already in it (a recording cut short goes on):
     * the list kept from then goes on too, after a discontinuity.
     */
    fun start(mediaUri: String, startOffset: Long = 0) {
        media = mediaUri
        if (startOffset > 0 && file.isFile) {
            val kept = runCatching { file.readText() }.getOrDefault("")
            val body = kept.substringAfter("#EXT-X-MEDIA-SEQUENCE:0\n", "").substringBefore(ENDLIST)
            if (body.isNotEmpty()) {
                entries.append(body)
                targetSeconds = Regex("""#EXT-X-TARGETDURATION:(\d+)""").find(kept)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                maps = dir.listFiles()?.count { it.name.startsWith("tables_") } ?: 0
                nextDiscontinuity = true
            }
        } else {
            dir.deleteRecursively()
        }
        dir.mkdirs()
        cutter = TsCutIndex(startOffset = startOffset) { offset, length, us, discontinuity, tables -> piece(offset, length, us, discontinuity, tables) }
    }

    /** Bytes of a plain MPEG-TS recording, as they go into the file. */
    fun plain(data: ByteArray, from: Int, length: Int) = cutter?.write(data, from, length)

    /** The plain stream's connection was opened again. */
    fun newConnection() = cutter?.newConnection()

    /** An HLS recording's fMP4 init section, at [offset] of the file. */
    fun init(offset: Long, length: Long) {
        entries.append("#EXT-X-MAP:URI=\"").append(media).append("\",BYTERANGE=\"").append(length).append('@').append(offset).append("\"\n")
    }

    /** An HLS recording's segment, copied to [offset] of the file. */
    fun segment(offset: Long, length: Long, durationUs: Long) {
        if (length <= 0) return
        add(offset, length, durationUs, discontinuity = false)
    }

    /** The recording ended (done, stopped or failed): the list says so and the player can play to its end. */
    fun finish() {
        if (ended || media == null) return
        cutter?.finish()
        ended = true
        if (entries.isEmpty()) return // nothing was ever playable: no list
        runCatching { flush() }
        write()
    }

    /**
     * Sedate TV (playback-fix): the finished recording's index goes after its last packet ([RecordingIndex]), so it
     * plays from a keyframe and seeks in one request, on this box or from Google Drive. Called once the recorder has
     * closed the file and before the row says it is done (an upload then sends the file with its index). Returns the
     * bytes added (0 when there is nothing to index or it was already there). A plain .ts file only.
     */
    fun seal(): Long {
        finish()
        val uri = media ?: return 0
        if (sealed || entries.isEmpty()) return 0
        sealed = true
        val f = runCatching { java.io.File(java.net.URI(uri)) }.getOrNull()?.takeIf { it.isFile && it.extension.equals("ts", ignoreCase = true) } ?: return 0
        val index = RecordingIndex.fromList(file.readText()) { name -> File(dir, name).takeIf { it.isFile }?.readBytes() } ?: return 0
        // A file shorter than its pieces (trimmed after a drop) is left alone.
        if (f.length() < index.mediaEnd) return 0
        // Whole packets after the last piece stay; a partial one goes (it is in no piece and plays as nothing).
        val keep = index.mediaEnd + (f.length() - index.mediaEnd) / 188 * 188
        val trailer = index.trailer()
        java.io.RandomAccessFile(f, "rw").use { raf ->
            raf.setLength(keep)
            raf.seek(keep)
            raf.write(trailer)
            raf.fd.sync()
        }
        return trailer.size.toLong()
    }

    private var sealed = false

    private fun piece(offset: Long, length: Long, durationUs: Long, discontinuity: Boolean, tables: ByteArray) {
        if (!sameTables(tables, lastTables)) {
            val name = "tables_${maps++}.ts"
            File(dir, name).writeBytes(tables)
            lastTables = tables
            // The tables come before the piece's discontinuity tag is read, so a new MAP always starts its own run.
            if (entries.isNotEmpty()) nextDiscontinuity = true
            pendingMap = name
        }
        add(offset, length, durationUs, discontinuity)
    }

    private var pendingMap: String? = null

    /** The same PAT and PMT: only their continuity counters (which count up every time they are sent) may differ. */
    private fun sameTables(a: ByteArray, b: ByteArray?): Boolean =
        b != null && a.size == b.size && a.indices.all { i -> if (i % 188 == 3) (a[i].toInt() and 0xF0) == (b[i].toInt() and 0xF0) else a[i] == b[i] }

    private fun add(offset: Long, length: Long, durationUs: Long, discontinuity: Boolean) {
        if (discontinuity || nextDiscontinuity) entries.append("#EXT-X-DISCONTINUITY\n")
        nextDiscontinuity = false
        pendingMap?.let { entries.append("#EXT-X-MAP:URI=\"").append(it).append("\"\n") }
        pendingMap = null
        targetSeconds = maxOf(targetSeconds, Math.ceil(durationUs / 1e6).toInt())
        entries.append(String.format(Locale.US, "#EXTINF:%.3f,\n", durationUs / 1e6))
        entries.append("#EXT-X-BYTERANGE:").append(length).append('@').append(offset).append('\n')
        entries.append(media).append('\n')
        // The bytes first, then the list that points at them.
        runCatching { flush() }
        write()
    }

    private fun write() {
        val text = buildString {
            append("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-PLAYLIST-TYPE:EVENT\n")
            append("#EXT-X-TARGETDURATION:").append(targetSeconds).append('\n')
            append("#EXT-X-MEDIA-SEQUENCE:0\n")
            append(entries)
            if (ended) append(ENDLIST)
        }
        dir.mkdirs()
        // Replaced whole, so the player never reads half a list.
        val tmp = File(dir, "$LIST.tmp").apply { writeText(text) }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object {
        const val LIST = "list.m3u8"
        private const val ENDLIST = "#EXT-X-ENDLIST\n"

        /** Where recording [id]'s list is kept while it records (and a day after). */
        fun dir(root: File, id: Long) = File(root, id.toString())

        /** The list of recording [id], once it has something to play (it is first written with its first piece). */
        fun playable(root: File, id: Long): File? = File(dir(root, id), LIST).takeIf { it.isFile }

        /** Lists of recordings no longer running, left from over [ageMs] ago (a player may still read a fresh one). */
        fun cleanUp(root: File, running: Set<Long>, nowMs: Long, ageMs: Long = 24 * 60 * 60_000L) {
            root.listFiles()?.forEach { d ->
                val id = d.name.toLongOrNull()
                if (id == null || (id !in running && nowMs - d.lastModified() > ageMs)) d.deleteRecursively()
            }
        }
    }
}
