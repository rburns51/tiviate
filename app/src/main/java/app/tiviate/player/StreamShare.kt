package app.tiviate.player

import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.coroutineContext

/**
 * Sedate TV (dvr-connection): one provider connection for a plain live link (MPEG-TS over HTTP), read by the rewind
 * buffer and the recorder at once. Many IPTV lines allow a single connection, and recording the channel being watched
 * used to open a second one.
 *
 * Whoever opens a link first hands its connection over ([adopt]); anyone else asking for the same link while it is open
 * reads the same bytes ([join]). The connection stays while one reader is left: the viewer can change channel and the
 * recording goes on, without a gap and without a new connection. A dropped connection is opened again here (every
 * reader is told, so the rewind buffer can mark a discontinuity), and after [maxFailures] drops in a row it ends for all.
 *
 * A reader that stops taking bytes (a stalled USB drive) holds the others for [fallBehindMs] at most, then it is let go
 * with [FellBehind] and may [join] again. A reader alone is never let go: then only it waits.
 */
class StreamShare(
    private val retryMs: Long = RETRY_MS,
    private val maxFailures: Int = MAX_FAILURES,
    private val fallBehindMs: Long = FALL_BEHIND_MS,
    private val capacity: Int = CAPACITY,
) {
    /** Bytes as they came; [newConnection]: the first bytes of a connection opened again after a drop; [atMs]: when they came. */
    class Chunk(val bytes: ByteArray, val offset: Int, val length: Int, val newConnection: Boolean, val atMs: Long)

    /** This reader couldn't keep up and was let go; the connection goes on for the others. */
    class FellBehind : IOException("Fell behind the live stream")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val streams = HashMap<String, Stream>()

    /** A connection is open (or being opened again) for [url]. */
    fun isOpen(url: String): Boolean = synchronized(lock) { streams[url] != null }

    /**
     * Sedate TV (reddit-fixes): closes [url]'s connection now, so it is opened again after the usual pause, for every reader
     * (a recording reading it carries on past the gap, as after a drop). The old connection is closed before the new one is
     * opened. False when none is open.
     */
    fun reopen(url: String): Boolean = synchronized(lock) { streams[url] }?.reopen() ?: false

    /** Reads the connection already open for [url], from the next whole packet; null when none is. */
    fun join(url: String): Reader? = synchronized(lock) { streams[url]?.add() }

    /**
     * Shares [first], a connection to [url] the caller has just opened and not read from (it may have peeked). When
     * [url] is already open, [first] is closed and the caller joins that one. [clock] stamps each chunk; [pause] waits
     * before a dropped connection is opened again.
     */
    fun adopt(
        url: String, userAgent: String, headers: Map<String, String>, http: OkHttpClient, first: Response,
        clock: () -> Long = System::currentTimeMillis, pause: suspend (Long) -> Unit = { delay(it) },
    ): Reader {
        val stream = synchronized(lock) {
            streams[url]?.let { open ->
                first.close()
                return open.add()
            }
            Stream(url, userAgent, headers, http, clock, pause).also { streams[url] = it }
        }
        val reader = synchronized(lock) { stream.add() }
        stream.job = scope.launch { stream.pump(first) }
        return reader
    }

    /** One reader of a shared connection. Close it when done: the last one closes the connection. */
    inner class Reader internal constructor(private val stream: Stream, internal var skip: Int) : Closeable {
        internal val queue = Channel<Chunk>(capacity)
        internal var reconnected = false
        /** Sedate rewind-channels: false while this reader is a kept channel, which is never opened again after a drop. */
        @Volatile var reopen: () -> Boolean = { true }

        /** The next bytes; null once the connection ended for good. Throws [FellBehind] when this reader was let go. */
        suspend fun read(): Chunk? = queue.receiveCatching().let { r ->
            r.getOrNull() ?: r.exceptionOrNull()?.let { throw it }
        }

        override fun close() = stream.remove(this)
    }

    internal inner class Stream(
        private val url: String, private val userAgent: String, private val headers: Map<String, String>, private val http: OkHttpClient,
        private val clock: () -> Long, private val pause: suspend (Long) -> Unit,
    ) {
        private val readers = ArrayList<Reader>()
        /** Bytes handed out on this connection: a reader that joins starts at the next packet boundary. */
        private var position = 0L
        var job: Job? = null
        @Volatile private var call: Call? = null
        @Volatile private var ended = false
        /** Sedate TV (reddit-fixes): the response being read, so [reopen] can close it (the first one has no [call] here). */
        @Volatile private var reading: Response? = null

        fun reopen(): Boolean {
            val r = reading ?: return false
            call?.cancel()
            runCatching { r.close() }
            return true
        }

        /** Under [lock]. */
        fun add(): Reader = Reader(this, skipToPacket(position)).also { readers += it }

        fun remove(reader: Reader) {
            val last = synchronized(lock) {
                if (!readers.remove(reader)) return
                readers.isEmpty().also { if (it) end() }
            }
            reader.queue.close()
            if (last) { job?.cancel(); call?.cancel() }
        }

        /** Under [lock]: no one can join any more. */
        private fun end() {
            ended = true
            if (streams[url] === this) streams.remove(url)
        }

        suspend fun pump(first: Response) {
            var response: Response? = first
            var failures = 0
            var opened = 0
            try {
                while (true) {
                    coroutineContext.ensureActive()
                    if (ended) return
                    val r = response ?: runCatching { get() }.getOrNull()
                    response = null
                    var got = 0L
                    if (r != null) {
                        if (opened++ > 0) synchronized(lock) { position = 0; readers.forEach { it.reconnected = true; it.skip = 0 } }
                        reading = r // Sedate TV (reddit-fixes)
                        try {
                            val input = r.body.byteStream()
                            while (true) {
                                coroutineContext.ensureActive()
                                val bytes = ByteArray(CHUNK)
                                val n = input.read(bytes)
                                if (n < 0) break
                                if (n == 0) continue
                                got += n
                                handOut(bytes, n)
                                if (ended) return
                            }
                        } catch (e: IOException) {
                            // Dropped: opened again below.
                        } catch (e: IllegalStateException) {
                            // Sedate TV (reddit-fixes): closed by reopen() while reading: opened again below.
                        } finally {
                            reading = null
                            r.close()
                        }
                    }
                    if (ended) return
                    // Sedate rewind-channels: only kept channels are left reading: the connection is not opened again for them.
                    if (synchronized(lock) { readers.isNotEmpty() && readers.none { it.reopen() } }) return
                    failures = if (got > WORKING_BYTES) 1 else failures + 1
                    if (failures > maxFailures) return
                    pause(retryMs)
                }
            } finally {
                response?.close()
                val left = synchronized(lock) { end(); readers.toList().also { readers.clear() } }
                left.forEach { it.queue.close() } // read() then answers null: the stream ended
            }
        }

        private suspend fun handOut(bytes: ByteArray, n: Int) {
            val now = clock()
            val sends = synchronized(lock) {
                position += n
                readers.mapNotNull { reader ->
                    val skip = reader.skip
                    if (skip >= n) { reader.skip -= n; return@mapNotNull null }
                    reader.skip = 0
                    val chunk = Chunk(bytes, skip, n - skip, reader.reconnected, now)
                    reader.reconnected = false
                    reader to chunk
                }
            }
            for ((reader, chunk) in sends) {
                if (reader.queue.trySend(chunk).isSuccess) continue
                val alone = synchronized(lock) { readers.size <= 1 }
                val sent = if (alone) runCatching { reader.queue.send(chunk) }.isSuccess
                    else withTimeoutOrNull(fallBehindMs) { runCatching { reader.queue.send(chunk) }.isSuccess } ?: false
                if (!sent && synchronized(lock) { readers.remove(reader) }) reader.queue.close(FellBehind())
            }
        }

        private fun get(): Response {
            val request = Request.Builder().url(url).header("User-Agent", userAgent).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            val c = http.newCall(request)
            call = c
            if (ended) c.cancel()
            val response = c.execute()
            if (!response.isSuccessful) {
                response.close()
                throw IOException("HTTP ${response.code}")
            }
            return response
        }
    }

    companion object {
        /** The app's one hub: the rewind buffer and the recorder find each other's connections here. */
        val shared = StreamShare()

        const val PACKET = 188
        private const val CHUNK = 64 * 1024
        /** About 8 MB per reader before it holds the others (a few seconds of a sharp channel). */
        private const val CAPACITY = 128
        private const val FALL_BEHIND_MS = 10_000L
        private const val MAX_FAILURES = 8
        private const val RETRY_MS = 3_000L
        /** A connection that delivered this much counted as working: the failure count starts again. */
        private const val WORKING_BYTES = 1_000_000L

        /** Bytes to skip after [position] to reach the next MPEG-TS packet. */
        fun skipToPacket(position: Long): Int = ((PACKET - position % PACKET) % PACKET).toInt()
    }
}
