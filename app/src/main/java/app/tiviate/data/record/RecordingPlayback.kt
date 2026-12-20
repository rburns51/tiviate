package app.tiviate.data.record

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Sedate TV (playback-fix): a finished recording plays through its own cut index ([RecordingIndex]) when it has one: an
 * HLS list of byte ranges of the same file, on the box (file://) or in Google Drive (one ranged request reads the index
 * from the end of the file first). It then starts at a keyframe and seeks with one request, as a recording still being
 * made already did. A recording without an index (made before this, or by another app) plays as before.
 *
 * The lists and their table files go to a small folder in the app's cache, kept per recording and cleaned as they age.
 */
object RecordingPlayback {
    private const val KEY = "vod:recording:"

    /** A finished recording's file that may have an index: an MPEG-TS file on the box, or a recording in Drive. */
    fun candidate(channelKey: String, url: String): Boolean {
        if (!channelKey.startsWith(KEY)) return false
        val path = url.substringBefore('?').lowercase()
        if (path.endsWith(".m3u8")) return false // a recording in progress already plays through its growing list
        return (url.startsWith("file:") && path.endsWith(".ts")) || DriveRecordings.inDrive(url)
    }

    /** The recording's row id, from the player's key ("vod:recording:42"). */
    fun idOf(channelKey: String): Long? = channelKey.removePrefix(KEY).takeIf { channelKey.startsWith(KEY) }?.toLongOrNull()

    /**
     * The local list to play [url] through, or null (no index, or it can't be read now: the file plays as it is).
     * [http] carries the Drive sign-in for marked requests ([headers]). [legacy]: a list kept from its recording (24 h).
     * Blocking: call off the main thread.
     */
    fun listFor(url: String, http: OkHttpClient, headers: Map<String, String>, userAgent: String, cacheRoot: File, legacy: File?): File? {
        val local = url.startsWith("file:")
        val file = if (local) runCatching { File(java.net.URI(url)) }.getOrNull()?.takeIf { it.isFile } ?: return null else null
        val key = hash(if (file != null) "$url|${file.length()}|${file.lastModified()}" else url)
        val dir = File(cacheRoot, key)
        val list = File(dir, "list.m3u8")
        if (list.isFile) return list.also { dir.setLastModified(System.currentTimeMillis()) }
        val index = (if (file != null) readLocal(file) else readRemote(url, http, headers, userAgent))
        if (index == null) {
            // A recording made before indexes: its list from while it recorded, when still kept and pointing at this file.
            return legacy?.takeIf { l -> l.isFile && runCatching { l.readText() }.getOrDefault("").let { it.contains("#EXT-X-ENDLIST") && it.contains(url) } }
        }
        cleanUp(cacheRoot)
        dir.mkdirs()
        index.maps.forEachIndexed { i, m -> File(dir, "tables_$i.ts").writeBytes(m) }
        val tmp = File(dir, "list.m3u8.tmp").apply { writeText(index.playlist(url) { "tables_$it.ts" }) }
        if (!tmp.renameTo(list)) return null
        return list
    }

    /** The index at the end of a file on the box. */
    fun readLocal(file: File): RecordingIndex? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val size = raf.length()
            if (size < 188) return null
            val last = ByteArray(188).also { raf.seek(size - 188); raf.readFully(it) }
            val length = RecordingIndex.trailerLength(last) ?: return null
            if (length > size) return null
            val tail = ByteArray(length.toInt()).also { raf.seek(size - length); raf.readFully(it) }
            RecordingIndex.read(tail)
        }
    }.getOrNull()

    /** The index at the end of a recording in Drive: its last [RecordingIndex.TAIL_BYTES] in one request (two for a very long one). */
    fun readRemote(url: String, http: OkHttpClient, headers: Map<String, String>, userAgent: String): RecordingIndex? = runCatching {
        fun get(range: String): Pair<ByteArray, Long?>? {
            val request = Request.Builder().url(url).header("User-Agent", userAgent).header("Range", range).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            http.newCall(request).execute().use { r ->
                // A server that ignores the range sends the whole file: not read (it would be the whole recording).
                if (r.code != 206) return null
                val total = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                return r.body.bytes() to total
            }
        }
        val (tail, total) = get("bytes=-${RecordingIndex.TAIL_BYTES}") ?: return null
        val length = RecordingIndex.trailerLength(tail) ?: return null
        if (length <= tail.size) return RecordingIndex.read(tail)
        val size = total ?: return null
        val (more, _) = get("bytes=${size - length}-${size - 1}") ?: return null
        RecordingIndex.read(more)
    }.getOrNull()

    /** Lists not used for a week go; at most 30 are kept. */
    private fun cleanUp(root: File) {
        val dirs = root.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() } ?: return
        val now = System.currentTimeMillis()
        dirs.forEachIndexed { i, d -> if (i >= 30 || now - d.lastModified() > 7 * 24 * 60 * 60_000L) d.deleteRecursively() }
    }

    private fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
}
