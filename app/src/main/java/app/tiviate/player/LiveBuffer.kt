package app.tiviate.player

import app.tiviate.data.record.Hls
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Rewind live TV (Settings → Playback, off by default; a Tevium idea): Tiviate itself takes the live stream into
 * short segments on the device and the player plays them as a live HLS list, so the seek bar reaches back
 * [windowMs] on any channel. A plain MPEG-TS stream is cut at its keyframes ([TsSegmenter]); an HLS one has its
 * segments copied as they come. It is the one connection to the provider, as before. Encrypted HLS isn't buffered.
 */
class LiveBuffer(
    internal val dir: File, http: OkHttpClient, val windowMs: Long, private val startTimeoutMs: Long = START_TIMEOUT_MS, private val maxBytes: Long = MAX_BYTES,
    // Sedate TV (dvr-connection): a plain stream's connection is shared with a recording of the same channel.
    private val share: StreamShare = StreamShare.shared,
) {
    private class Segment(val sequence: Long, val file: File, val durationUs: Long, val discontinuity: Boolean, val bytes: Long)

    /**
     * One [start]: its own job and connection. After a quick channel change the old one may still be finishing, so it
     * can never stop, mark dead or write into a newer one, and its connection is closed at once (one-connection providers).
     */
    private class Run(val job: Job) {
        @Volatile var alive = true
        @Volatile var cancelled = false
        @Volatile var call: Call? = null
        /** Sedate TV (dvr-connection): this run's place on a shared connection; leaving it keeps a recording's going. */
        @Volatile var reader: StreamShare.Reader? = null

        fun cancel() {
            cancelled = true
            alive = false
            job.cancel()
            // Cancelling the job doesn't end a blocking read; cancelling the call does.
            call?.cancel()
            reader?.close()
        }
    }

    /** Sedate TV (round 6): HTTP/1.1 only, a connection of its own per channel ([StreamHttp]). */
    private val http: OkHttpClient = StreamHttp.of(http)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val segments = ArrayDeque<Segment>()
    private var nextSequence = 0L
    private var keptBytes = 0L
    /** The most the segments may take on the device in this run: see [start]. */
    private var byteCap = maxBytes
    private var droppedDiscontinuities = 0
    private var init: String? = null
    private var newConnection = false
    @Volatile private var current: Run? = null

    /** Still taking the stream in (false once it stopped for good: the engine then starts it again). */
    val alive: Boolean get() = current?.alive == true

    // Sedate rewind-channels (RewindChannels keeps buffers of channels left behind): start of the additions.
    /** A kept channel's buffer: a dropped connection stops it (frozen) instead of reconnecting next to the viewer's channel. */
    @Volatile var background = false
    /** The provider's answer to the latest request that failed in the latest start (null: none, or no answer). */
    @Volatile var lastHttpCode: Int? = null
        private set
    /** Sedate TV (playback-fix): when the latest segment was added (wall clock); a kept channel with none for long is frozen. */
    @Volatile var lastAddedMs: Long = System.currentTimeMillis()
        private set
    /** Sedate TV (live-speed): when the provider last sent bytes (wall clock); the player reconnects only after none for long. */
    @Volatile var lastBytesMs: Long = System.currentTimeMillis()
        private set
    /** What the segments take on the device now. */
    val bytesKept: Long get() = synchronized(lock) { keptBytes }
    /**
     * Sedate box-fixes (P3): when the latest start's first bytes came (wall clock; 0: none yet). The engine's "no picture
     * while a kept channel is connected" rule counts a start that gets bytes as accepted, however slow its first segments.
     */
    @Volatile var firstBytesMs: Long = 0L
        private set
    /** Sedate TV (round 6): told once per start when its first bytes come (the playback record's first data). */
    @Volatile var onFirstBytes: (() -> Unit)? = null
    /** Sedate box-fixes (P3): how the latest start went, for the event log (null until it is ready). */
    @Volatile var startTiming: StartTiming? = null
        private set
    /** The media kept now, in seconds (what the seek bar can reach back). */
    val keptSeconds: Double get() = synchronized(lock) { segments.sumOf { it.durationUs } / 1e6 }

    /** [firstBytesMs] and [readyMs] after the start; [media]: seconds in the [parts] the player starts on; [resumed]: kept history carried on. */
    data class StartTiming(val firstBytesMs: Long, val readyMs: Long, val media: Double, val parts: Int, val resumed: Boolean)
    // Sedate rewind-channels: end of the additions.

    /**
     * Starts taking [url] in; the local list once [READY] segments are there, or null when it can't (the channel then plays as usual).
     * [keep] (Sedate rewind-channels): a stopped buffer of the same channel carries on after what it kept, past a marked gap.
     */
    suspend fun start(url: String, userAgent: String, headers: Map<String, String>, keep: Boolean = false): String? {
        val run = Run(Job(scope.coroutineContext[Job]))
        lastHttpCode = null
        lastAddedMs = System.currentTimeMillis() // Sedate TV (playback-fix)
        lastBytesMs = lastAddedMs // Sedate TV (live-speed)
        firstBytesMs = 0L // Sedate box-fixes (P3)
        startTiming = null
        val startedAt = lastAddedMs
        val resume = synchronized(lock) {
            current?.cancel()
            current = run
            (keep && segments.isNotEmpty()).also { resume ->
                if (resume) {
                    newConnection = true
                } else {
                    segments.clear()
                    nextSequence = 0
                    keptBytes = 0
                    droppedDiscontinuities = 0
                    init = null
                    newConnection = false
                }
            }
        }
        if (!resume) dir.deleteRecursively()
        if (!(dir.mkdirs() || dir.isDirectory) || dir.usableSpace < MIN_FREE) {
            stop(run)
            return null
        }
        // A long window of a sharp channel is many GB (two hours at 20 Mbps, about 18): at most half of what was free,
        // and never over [maxBytes]; the oldest go first, as for the window, so on a full box it is just shorter.
        synchronized(lock) { byteCap = minOf(maxBytes, (dir.usableSpace + keptBytes) / 2) }
        val ready = CompletableDeferred<Boolean>()
        var added = 0 // this start's own segments: a resumed buffer plays once new ones are there
        var addedUs = 0L
        scope.launch(run.job) {
            try {
                fill(run, url, userAgent, headers) { us ->
                    addedUs += us
                    if (++added == READY) {
                        val now = System.currentTimeMillis()
                        startTiming = StartTiming(if (firstBytesMs > 0) firstBytesMs - startedAt else -1, now - startedAt, addedUs / 1e6, added, resume)
                        ready.complete(true)
                    }
                }
            } catch (e: IOException) {
                // Can't be reached, or stopped for good.
            } finally {
                run.alive = false
                ready.complete(false)
            }
        }.invokeOnCompletion { ready.complete(false) } // also when it was left before it began
        if (withTimeoutOrNull(startTimeoutMs) { ready.await() } != true || current !== run) {
            stop(run)
            return null
        }
        return File(dir, PLAYLIST).toURI().toString()
    }

    /** Stops taking the stream in; [clear] also deletes what was kept. */
    fun stop() {
        synchronized(lock) { current.also { current = null } }?.cancel()
    }

    /** Stops [run] only: a newer start isn't touched. */
    private fun stop(run: Run) {
        synchronized(lock) { if (current === run) current = null }
        run.cancel()
    }

    fun clear() {
        stop()
        dir.deleteRecursively()
    }

    private suspend fun fill(run: Run, url: String, userAgent: String, headers: Map<String, String>, onAdded: (Long) -> Unit) {
        // Sedate TV (dvr-connection): a recording of this channel already has its connection open: no second one.
        share.join(url)?.let { return fillPlain(run, it, onAdded) }
        val first = get(run, url, userAgent, headers)
        val source = first.body.source()
        source.request(16)
        val head = source.buffer.snapshot(minOf(16L, source.buffer.size).toInt()).utf8()
        val claimsHls = url.substringBefore('?').endsWith(".m3u8") || first.header("Content-Type").orEmpty().contains("mpegurl", ignoreCase = true)
        // Report #178: a ".m3u8" link that streams video (TS packets start with 'G', 0x47) isn't a list; read as one it
        // grew to 272 MB and ran out of memory. A list is also never read past 2 MB.
        val hls = Hls.isPlaylist(head) || (claimsHls && !head.startsWith("G"))
        if (hls) fillHls(run, url, first.use { playlistText(it) }, userAgent, headers, onAdded)
        else fillPlain(run, share.adopt(url, userAgent, headers, http, first), onAdded) // Sedate TV (dvr-connection): shared
    }

    private fun playlistText(response: Response): String {
        val source = response.body.source()
        if (source.request(MAX_PLAYLIST_BYTES + 1)) throw java.io.IOException("Not a playlist: over 2 MB")
        return source.buffer.readUtf8()
    }

    /**
     * Sedate TV (dvr-connection): a plain stream is read from its shared connection ([StreamShare]), which opens it again
     * when it drops (8 drops in a row end it, as before) and stays open for a recording when this run leaves it.
     */
    private suspend fun fillPlain(run: Run, reader: StreamShare.Reader, onAdded: (Long) -> Unit) {
        // The connection is the share's now: leaving it must not cut it (a recording may be reading it).
        run.call = null
        run.reader = reader
        reader.reopen = { !background } // Sedate rewind-channels
        if (run.cancelled) reader.close()
        try {
            var segmenter: TsSegmenter? = null
            while (true) {
                coroutineContext.ensureActive()
                val chunk = reader.read() ?: throw IOException("The channel kept stopping")
                lastBytesMs = System.currentTimeMillis() // Sedate TV (live-speed)
                if (firstBytesMs == 0L && current === run) { firstBytesMs = lastBytesMs; onFirstBytes?.invoke() } // Sedate box-fixes (P3); round 6
                // Each connection gets its own cutter: the stream's clock may start over, so the next segment says so.
                // Sedate rewind-channels: a kept channel isn't followed onto a new connection.
                if (background && segmenter != null && chunk.newConnection) throw IOException("Kept channel: not reconnected")
                if (segmenter == null || chunk.newConnection) {
                    synchronized(lock) { if (current === run) newConnection = segments.isNotEmpty() }
                    // Sedate box-fixes (P3): the first segments of each connection close early (TsSegmenter.START_RAMP).
                    segmenter = TsSegmenter(TARGET_US, TsSegmenter.START_RAMP) { data, us, jumped -> if (add(run, data, "ts", us, jumped)) onAdded(us) }
                }
                segmenter.write(chunk.bytes, chunk.offset, chunk.length)
            }
        } finally {
            reader.close()
        }
    }

    private suspend fun fillHls(run: Run, url: String, firstText: String, userAgent: String, headers: Map<String, String>, onAdded: (Long) -> Unit) {
        var playlistUrl = url
        var text = firstText
        if (Hls.isMaster(text)) {
            // TOX3 reports (Go3 Sport HD): kept without its separate sound, the channel played silent with no language
            // to pick. Such a channel plays as usual, without Rewind.
            if (Hls.separateAudio(text)) throw IOException("Separate audio isn't kept")
            playlistUrl = Hls.bestVariant(text, url) ?: throw IOException("No variant")
            text = get(run, playlistUrl, userAgent, headers).use { it.body.string() }
        }
        var last = -1L
        var failures = 0
        while (true) {
            coroutineContext.ensureActive()
            val media = Hls.media(text, playlistUrl)
            if (media.encrypted) throw IOException("Encrypted streams aren't kept")
            media.init?.let { uri ->
                if (init == null) {
                    val data = get(run, uri, userAgent, headers).use { it.body.bytes() }
                    synchronized(lock) { if (current === run) { File(dir, "init.mp4").writeBytes(data); init = "init.mp4" } }
                }
            }
            // The source's numbering started over (its encoder restarted, or another server took over): left as it was,
            // every new segment counted as already kept and Rewind froze for good. Only a list that ends far behind the
            // last one kept counts; a lagging server answering a slightly older list is still skipped.
            val newest = media.segments.lastOrNull()?.sequence
            if (newest != null && last >= 0 && newest < last - maxOf(RESTART_GAP, media.segments.size.toLong())) {
                last = -1
                synchronized(lock) { if (current === run) newConnection = segments.isNotEmpty() }
            }
            for (s in media.segments) {
                coroutineContext.ensureActive()
                if (s.sequence <= last) continue
                last = s.sequence
                val data = runCatching { get(run, s.uri, userAgent, headers).use { it.body.bytes() } }.getOrNull() ?: continue
                lastBytesMs = System.currentTimeMillis() // Sedate TV (live-speed)
                if (firstBytesMs == 0L && current === run) { firstBytesMs = lastBytesMs; onFirstBytes?.invoke() } // Sedate box-fixes (P3); round 6
                if (add(run, data, if (media.init != null) "m4s" else "ts", s.durationMs * 1000)) onAdded(s.durationMs * 1000)
            }
            if (media.ended) return
            delay((media.targetDurationMs / 2).coerceIn(1_000, 6_000))
            text = try {
                get(run, playlistUrl, userAgent, headers).use { it.body.string() }.also { failures = 0 }
            } catch (e: IOException) {
                if (background || ++failures > MAX_FAILURES) throw e // Sedate rewind-channels: a kept channel isn't asked again
                text
            }
        }
    }

    /**
     * A new segment; the oldest go once the rest still fill the window (or while over the byte cap or storage runs short); then the list.
     * False (nothing written) when [run] is no longer the current one.
     * [clockJumped]: the stream's clock jumped just before it, inside the connection, so the player is told as for a new one.
     */
    private fun add(run: Run, data: ByteArray, extension: String, durationUs: Long, clockJumped: Boolean = false): Boolean = synchronized(lock) {
        if (current !== run) return false
        val sequence = nextSequence++
        val file = File(dir, "seg_$sequence.$extension").apply { writeBytes(data) }
        segments.addLast(Segment(sequence, file, durationUs, newConnection || (clockJumped && segments.isNotEmpty()), data.size.toLong()))
        keptBytes += data.size
        lastAddedMs = System.currentTimeMillis()
        newConnection = false
        var total = segments.sumOf { it.durationUs }
        while (segments.size > READY && (total - segments.first().durationUs >= windowMs * 1000 || keptBytes > byteCap || dir.usableSpace < RESERVE)) {
            val old = segments.removeFirst()
            total -= old.durationUs
            keptBytes -= old.bytes
            if (old.discontinuity) droppedDiscontinuities++
            old.file.delete()
        }
        writePlaylist()
        true
    }

    private fun writePlaylist() {
        val target = maxOf(1, segments.maxOf { Math.ceil(it.durationUs / 1e6).toInt() })
        val text = buildString {
            append("#EXTM3U\n#EXT-X-VERSION:").append(if (init != null) 6 else 3).append('\n')
            append("#EXT-X-TARGETDURATION:").append(target).append('\n')
            append("#EXT-X-MEDIA-SEQUENCE:").append(segments.first().sequence).append('\n')
            append("#EXT-X-DISCONTINUITY-SEQUENCE:").append(droppedDiscontinuities).append('\n')
            init?.let { append("#EXT-X-MAP:URI=\"").append(it).append("\"\n") }
            for (s in segments) {
                if (s.discontinuity) append("#EXT-X-DISCONTINUITY\n")
                append(String.format(Locale.US, "#EXTINF:%.3f,\n", s.durationUs / 1e6)).append(s.file.name).append('\n')
            }
        }
        // Replaced whole, so the player never reads half a list.
        val tmp = File(dir, "$PLAYLIST.tmp").apply { writeText(text) }
        val list = File(dir, PLAYLIST)
        if (!tmp.renameTo(list)) { list.delete(); tmp.renameTo(list) }
    }

    private fun get(run: Run, url: String, userAgent: String, headers: Map<String, String>): Response {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        // A run reads one response at a time, so its latest call is the only one that can still be open.
        val call = http.newCall(request)
        run.call = call
        if (run.cancelled) call.cancel()
        val response = call.execute()
        if (!response.isSuccessful) {
            if (current === run) lastHttpCode = response.code // Sedate rewind-channels: a refusal is told from a missing link
            response.close()
            throw IOException("HTTP ${response.code}")
        }
        return response
    }

    companion object {
        private const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024
        const val PLAYLIST = "live.m3u8"
        /** Segments before the player starts. */
        private const val READY = 2
        private const val TARGET_US = 2_000_000L
        private const val START_TIMEOUT_MS = 20_000L
        private const val MAX_FAILURES = 8
        private const val RETRY_MS = 3_000L
        private const val WORKING_BYTES = 1_000_000L
        /** An HLS list whose newest segment is this many (or a list's length) behind the last one kept has started over. */
        private const val RESTART_GAP = 10L
        /** Not started with less free; the oldest go early below [RESERVE]. */
        private const val MIN_FREE = 300L * 1024 * 1024
        private const val RESERVE = 200L * 1024 * 1024
        /** The byte cap's ceiling: two hours of a typical 8 Mbps HD channel. */
        internal const val MAX_BYTES = 8L * 1024 * 1024 * 1024
    }
}
