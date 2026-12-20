package app.tiviate.data.record

import app.tiviate.player.StreamShare
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.coroutineContext

/** Just enough of HLS to record a live stream: pick the best variant, then follow its segments. */
internal object Hls {
    data class Segment(val sequence: Long, val uri: String, val durationMs: Long = 0)
    data class Media(val segments: List<Segment>, val targetDurationMs: Long, val ended: Boolean, val init: String?, val encrypted: Boolean) {
        /** fMP4 segments (with an init section) make an .mp4 file; MPEG-TS segments a .ts file. */
        val extension: String get() = if (init != null) "mp4" else "ts"
    }

    fun isPlaylist(text: String) = text.trimStart().startsWith("#EXTM3U")
    fun isMaster(text: String) = text.contains("#EXT-X-STREAM-INF")

    /** The sound in lists of its own (an audio EXT-X-MEDIA with a URI): the variant's segments alone have none. */
    fun separateAudio(text: String) = text.lineSequence().map { it.trim() }.any { it.startsWith("#EXT-X-MEDIA:") && it.contains("TYPE=AUDIO") && it.contains("URI=") }

    /** The variant with the highest BANDWIDTH (the first one when none says). */
    fun bestVariant(text: String, base: String): String? {
        var best: String? = null
        var bestRate = -1L
        var pending: Long? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-STREAM-INF") -> pending = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0
                line.isEmpty() || line.startsWith("#") -> Unit
                pending != null -> {
                    if (pending > bestRate) { bestRate = pending; best = resolve(base, line) }
                    pending = null
                }
            }
        }
        return best
    }

    fun media(text: String, base: String): Media {
        var sequence = 0L
        var target = 6_000L
        var ended = false
        var init: String? = null
        var encrypted = false
        val segments = ArrayList<Segment>()
        var inSegment = false
        var duration = 0L
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0
                line.startsWith("#EXT-X-TARGETDURATION:") -> target = ((line.substringAfter(':').trim().toDoubleOrNull() ?: 6.0) * 1000).toLong()
                line.startsWith("#EXT-X-ENDLIST") -> ended = true
                line.startsWith("#EXT-X-MAP:") -> init = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)?.let { resolve(base, it) }
                line.startsWith("#EXT-X-KEY:") -> encrypted = !line.contains("METHOD=NONE")
                line.startsWith("#EXTINF") -> {
                    inSegment = true
                    duration = ((line.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0) * 1000).toLong()
                }
                line.isEmpty() || line.startsWith("#") -> Unit
                inSegment -> {
                    segments += Segment(sequence + segments.size, resolve(base, line), duration)
                    inSegment = false
                }
            }
        }
        return Media(segments, target, ended, init, encrypted)
    }

    fun resolve(base: String, ref: String): String = runCatching { URI(base).resolve(ref.replace(" ", "%20")).toString() }.getOrDefault(ref)
}

/**
 * Saves a live stream to a file until [record]'s end time: a plain (MPEG-TS) stream as it arrives, or an
 * HLS playlist segment by segment. A dropped connection is reopened; the file then simply goes on.
 */
class StreamRecorder(
    http: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    // Sedate TV (dvr-connection): a plain stream's connection is shared with the rewind buffer of the channel watched.
    private val share: StreamShare = StreamShare.shared,
    /** Sedate TV: the end as it stands now, later than the one it started with once the viewer has made the recording longer. */
    private val later: (Long) -> Long = { it },
) {
    /** Sedate TV (round 6): HTTP/1.1 only, a connection of its own per stream (app.tiviate.player.StreamHttp). */
    private val http: OkHttpClient = app.tiviate.player.StreamHttp.of(http)

    /**
     * Records [url] until [untilMs]. [open] creates the file once the format is known ("ts" or "mp4");
     * [onProgress] gets the bytes written so far. Returns the bytes written.
     * [list]: Sedate TV (watch while recording), the growing list beside the file, told where each playable piece is.
     */
    suspend fun record(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        untilMs: Long,
        open: (extension: String) -> OutputStream,
        onProgress: (Long) -> Unit = {},
        list: RecordingList? = null,
    ): Long = withContext(Dispatchers.IO) {
        // Sedate TV (dvr-connection): the viewer's rewind buffer already has this channel's connection open: no second one.
        share.join(url)?.let { return@withContext recordShared(url, it, untilMs, open, onProgress, list) }
        // A box just woken may not have its network yet, or the server answers 503 for a moment: a scheduled
        // recording would fail before it began, so the first connection is retried like a dropped one.
        val first = retried(untilMs) { get(url, userAgent, headers) }
        val source = first.body.source()
        val head = try {
            source.request(16)
            source.buffer.snapshot(minOf(16L, source.buffer.size).toInt()).utf8()
        } catch (e: Exception) {
            first.close()
            throw e
        }
        val hls = url.substringBefore('?').endsWith(".m3u8") || first.header("Content-Type").orEmpty().contains("mpegurl", ignoreCase = true) || Hls.isPlaylist(head)
        if (hls) {
            val text = first.use { it.body.string() }
            recordHls(url, text, userAgent, headers, untilMs, open, onProgress, retryStart = true, list = list)
        } else {
            recordShared(url, share.adopt(url, userAgent, headers, http, first, clock, pause), untilMs, open, onProgress, list)
        }
    }

    /**
     * Sedate TV (dvr-connection): saves a plain stream read from its shared connection ([StreamShare]) until [untilMs].
     * The connection is opened again there when it drops (8 drops in a row end the recording, as before); when the
     * viewer leaves the channel it stays open for the recording. Let go for falling behind (a stalled drive), the
     * recording joins again: a short gap, no lost recording.
     */
    private suspend fun recordShared(
        url: String, joined: StreamShare.Reader, untilMs: Long, open: (String) -> OutputStream, onProgress: (Long) -> Unit, list: RecordingList?,
    ): Long {
        var reader = joined
        var out: OutputStream? = null
        var total = 0L
        // Sedate TV (playback-fix): the file starts at a keyframe with its tables (KeyframeStart), and so does each new
        // connection's part; nothing is lost when no keyframe comes (it is written as it came).
        val gate = KeyframeStart(clock) { b, from, n ->
            val o = out ?: open("ts").also { o -> out = o; list?.flush = { o.flush() } }
            o.write(b, from, n)
            list?.plain(b, from, n)
            total += n
        }
        try {
            while (clock() < later(untilMs)) {
                coroutineContext.ensureActive()
                val chunk = try {
                    // Waits a moment at most, so the end time is kept even while the provider sends nothing.
                    withTimeoutOrNull(WAIT_MS) { reader.read() ?: ENDED } ?: continue
                } catch (e: StreamShare.FellBehind) {
                    reader = share.join(url) ?: throw IOException("The stream kept stopping")
                    gate.start()
                    list?.newConnection()
                    continue
                }
                if (chunk === ENDED) throw IOException("The stream kept stopping")
                if (chunk.atMs >= later(untilMs)) break
                if (chunk.newConnection) { gate.start(); list?.newConnection() }
                gate.write(chunk.bytes, chunk.offset, chunk.length)
                onProgress(total)
            }
        } finally {
            reader.close()
            try { gate.finish() } finally { out?.close() }
        }
        return total
    }

    /**
     * Saves a film or an episode whole (Downloads, 0.7.4): a file to its end, going on where a dropped connection
     * stopped (or from the start again when the server can't), or an HLS playlist to its last segment.
     * [open] is called again when the file has to start over. Returns the bytes written.
     */
    suspend fun download(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        open: (extension: String) -> OutputStream,
        onProgress: (Long) -> Unit = {},
    ): Long = withContext(Dispatchers.IO) {
        val first = get(url, userAgent, headers)
        val source = first.body.source()
        source.request(16)
        val head = source.buffer.snapshot(minOf(16L, source.buffer.size).toInt()).utf8()
        val hls = url.substringBefore('?').endsWith(".m3u8") || first.header("Content-Type").orEmpty().contains("mpegurl", ignoreCase = true) || Hls.isPlaylist(head)
        if (hls) {
            val text = first.use { it.body.string() }
            recordHls(url, text, userAgent, headers, Long.MAX_VALUE, open, onProgress) // a film's playlist ends
        } else {
            downloadPlain(url, first, userAgent, headers, open, onProgress)
        }
    }

    private suspend fun downloadPlain(
        url: String, first: Response, userAgent: String, headers: Map<String, String>,
        open: (String) -> OutputStream, onProgress: (Long) -> Unit,
    ): Long {
        val ext = url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it in FILE_TYPES } ?: "mp4"
        val size = first.body.contentLength() // -1 when the server doesn't say
        var out = open(ext)
        var total = 0L
        var response: Response? = first
        var failures = 0
        val buffer = ByteArray(64 * 1024)
        try {
            while (true) {
                coroutineContext.ensureActive()
                val r = response ?: runCatching { get(url, userAgent, headers + ("Range" to "bytes=$total-")) }.getOrNull()
                response = null
                if (r != null) {
                    // Asked for the rest but sent it all: the file starts over.
                    if (total > 0 && r.code != 206) {
                        out.close()
                        out = open(ext)
                        total = 0
                    }
                    var ended = false
                    val before = total
                    try {
                        val input = r.body.byteStream()
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) { ended = true; break }
                            out.write(buffer, 0, n)
                            total += n
                            onProgress(total)
                        }
                    } catch (e: IOException) {
                        // Connection dropped: asked again for the rest below.
                    } finally {
                        r.close()
                    }
                    if (ended && (size < 0 || total >= size)) return total
                    if (total - before > RESET_AFTER_BYTES) failures = 0 // it was working: only drops in a row count
                }
                if (++failures > MAX_FAILURES) throw IOException("The download kept stopping")
                pause(RETRY_MS)
            }
        } finally {
            out.close()
        }
    }

    /** [retryStart]: the variant's list is retried like a later refresh (recordings; a download fails at once, as before). */
    private suspend fun recordHls(
        url: String, firstText: String, userAgent: String, headers: Map<String, String>, untilMs: Long,
        open: (String) -> OutputStream, onProgress: (Long) -> Unit, retryStart: Boolean = false, list: RecordingList? = null,
    ): Long {
        var playlistUrl = url
        var text = firstText
        if (Hls.isMaster(text)) {
            // TOX3 reports (Go3 Sport HD): taken from the video variant alone, the recording had no sound.
            if (Hls.separateAudio(text)) throw IOException(app.tiviate.ui.t("This channel sends its sound separately, which can't be recorded yet"))
            playlistUrl = Hls.bestVariant(text, url) ?: throw IOException("The stream has no playable variant")
            text = if (retryStart) retried(untilMs) { getText(playlistUrl, userAgent, headers) } else getText(playlistUrl, userAgent, headers)
        }
        var out: OutputStream? = null
        var total = 0L
        var lastSequence = -1L
        var failures = 0
        try {
            while (true) {
                coroutineContext.ensureActive()
                val media = Hls.media(text, playlistUrl)
                if (media.encrypted) throw IOException("This stream is encrypted and can't be recorded")
                val o = out ?: open(media.extension).also { o ->
                    out = o
                    list?.flush = { o.flush() }
                    media.init?.let { total += copy(it, userAgent, headers, o); list?.init(0, total) }
                }
                for (segment in media.segments) {
                    if (segment.sequence <= lastSequence) continue
                    if (clock() >= later(untilMs)) return total
                    val at = total
                    total += runCatching { copy(segment.uri, userAgent, headers, o) }.getOrElse { 0L }
                    list?.segment(at, total - at, segment.durationMs * 1000) // Sedate TV (watch while recording)
                    lastSequence = segment.sequence
                    onProgress(total)
                }
                if (media.ended || clock() >= later(untilMs)) return total
                pause((media.targetDurationMs / 2).coerceIn(1_000, 6_000))
                text = try {
                    getText(playlistUrl, userAgent, headers).also { failures = 0 }
                } catch (e: IOException) {
                    if (++failures > MAX_FAILURES) throw e
                    text
                }
            }
        } finally {
            out?.close()
        }
    }

    /**
     * Runs [attempt] until it succeeds, [RETRY_MS] apart, as often as a dropped stream is reopened. After that, or
     * once [untilMs] has passed, its last error is thrown: a channel that never answers still fails with the real reason.
     * Only a network error or a passing answer (5xx, 408, 429) is retried: a refusal such as 401, 403, 404 or 410 fails at once.
     */
    private suspend fun <T> retried(untilMs: Long, attempt: () -> T): T {
        var failures = 0
        while (true) {
            coroutineContext.ensureActive()
            try {
                return attempt()
            } catch (e: IOException) {
                if ((e is HttpStatusException && !e.passing) || ++failures > MAX_FAILURES || clock() >= later(untilMs)) throw e
            }
            pause(RETRY_MS)
        }
    }

    private fun copy(url: String, userAgent: String, headers: Map<String, String>, out: OutputStream): Long =
        get(url, userAgent, headers).use { r -> r.body.byteStream().copyTo(out) }

    private fun getText(url: String, userAgent: String, headers: Map<String, String>): String = get(url, userAgent, headers).use { it.body.string() }

    private fun get(url: String, userAgent: String, headers: Map<String, String>): Response {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val response = http.newCall(request).execute()
        if (!response.isSuccessful) {
            response.close()
            throw HttpStatusException(response.code)
        }
        return response
    }

    private companion object {
        /** A film's own file type, kept for the saved file; anything else is saved as .mp4. */
        val FILE_TYPES = setOf("mp4", "mkv", "avi", "ts", "mov", "m4v", "webm", "flv", "wmv", "mpg", "mpeg")
        const val MAX_FAILURES = 8
        const val RETRY_MS = 3_000L
        /** A connection that delivered this much counts as working (the failure count starts again). */
        const val RESET_AFTER_BYTES = 1_000_000L
        /** Sedate TV (dvr-connection): how long a shared recording waits for bytes before it looks at the clock again. */
        const val WAIT_MS = 1_000L
        /** The shared connection ended for good. */
        val ENDED = StreamShare.Chunk(ByteArray(0), 0, 0, false, 0)
    }
}

/** A server's answer other than success ("HTTP 404"): [passing] when trying again later may work (5xx, 408, 429). */
internal class HttpStatusException(val code: Int) : IOException("HTTP $code") {
    val passing: Boolean get() = code >= 500 || code == 408 || code == 429
}
