package app.tiviate.player

/**
 * Sedate TV (playback-fix): the rules from the Google TV Streamer diagnosis (round 3), as pure classes so each one is a
 * plain JVM test ([PlaybackRulesTest]). [Media3Engine] applies them.
 */

/**
 * Which video decoder an item plays on. The box's own (hardware) decoder is always tried first. When it freezes the
 * picture of one item (channel or file) the software decoder takes over for THAT item only: the next item, and the next
 * start of the app, start on hardware again. On the Streamer the software decoder dropped about 60 frames a second at
 * 720p, so even on the same item hardware is tried again after [retryAfterMs] (doubling each time it freezes again, up
 * to [maxRetryMs]).
 */
class DecoderFallback(private val retryAfterMs: Long = 3 * 60_000L, private val maxRetryMs: Long = 30 * 60_000L) {
    private var item: String? = null
    private var since = 0L
    private var wait = retryAfterMs

    /** The software decoder is in use for the current item. */
    var software = false
        private set

    /** A new item starts: true when the decoder changes (software is let go). */
    fun newItem(key: String): Boolean {
        if (key == item) return false
        item = key
        wait = retryAfterMs
        return software.also { software = false }
    }

    /** The hardware decoder froze the picture of the current item: software for it from [nowMs]. */
    fun froze(nowMs: Long) {
        if (software) return
        software = true
        since = nowMs
    }

    /** True when it is time to try hardware again on the same item (the decoder changes back). */
    fun retryHardware(nowMs: Long): Boolean {
        if (!software || nowMs - since < wait) return false
        software = false
        wait = (wait * 2).coerceAtMost(maxRetryMs)
        return true
    }
}

/**
 * When a frozen picture means the decoder, not the stream. For live TV, as before: no new frame for [FrozenPictureWatch]'s
 * limit while the sound moved on. For a file (a recording or a film) the first picture may take a while: it gets a
 * start-up allowance until playback has moved [startupMs] past where it started, and a freeze while no bytes are
 * arriving is the network's (the stall watchdog handles it), never the decoder's.
 */
object FreezeJudge {
    const val FILE_STARTUP_MS = 20_000L

    fun decoderToBlame(file: Boolean, positionMs: Long, startedAtMs: Long, bytesArriving: Boolean, startupMs: Long = FILE_STARTUP_MS): Boolean {
        if (!file) return true
        if (!bytesArriving) return false
        return positionMs - startedAtMs >= startupMs
    }
}

/** How long loading may stall before the stream is treated as stuck. */
object StallAllowance {
    /** Live TV: 20 s, as before. */
    const val LIVE_MS = 20_000L
    /** A recording or a film: a minute, and only while no bytes arrive. */
    const val FILE_MS = 60_000L

    fun limitMs(file: Boolean) = if (file) FILE_MS else LIVE_MS
}

/**
 * The buffer an item plays with. Live TV keeps the viewer's "Buffer size" setting. A file from the network (a recording
 * in Google Drive, a film) starts after [START_MS], resumes after [RESUME_MS] and keeps [KEEP_MS] ahead, bounded by
 * memory ([bytesFor]), so a stall of the connection shorter than that never reaches the screen.
 */
enum class BufferProfile {
    LIVE, NETWORK_FILE;

    companion object {
        const val START_MS = 5_000
        const val RESUME_MS = 10_000
        const val KEEP_MS = 120_000
        const val KEEP_MAX_MS = 150_000

        /** [vod]: a film or recording key; [url]: what the player reads (a recording's list reads its segments from [mediaUrl]). */
        fun of(vod: Boolean, mediaUrl: String): BufferProfile =
            if (vod && (mediaUrl.startsWith("http://") || mediaUrl.startsWith("https://"))) NETWORK_FILE else LIVE

        /** The most a network file's buffer may hold: a quarter of the app's heap, between 32 and 96 MB (a 2 GB box: 64). */
        fun bytesFor(heapLimitMb: Int): Int = (heapLimitMb / 4).coerceIn(32, 96) * 1024 * 1024

        /** Whether to keep loading a network file: up to [KEEP_MAX_MS] ahead and the byte cap; below [KEEP_MS] it resumes. */
        fun keepLoading(bufferedMs: Long, allocatedBytes: Int, capBytes: Int, loadingNow: Boolean): Boolean = when {
            allocatedBytes >= capBytes -> false
            bufferedMs < KEEP_MS -> true
            bufferedMs >= KEEP_MAX_MS -> false
            else -> loadingNow
        }

        /** Whether a network file may start (or start again after running dry). */
        fun mayStart(bufferedMs: Long, rebuffering: Boolean, allocatedBytes: Int, capBytes: Int): Boolean =
            bufferedMs >= (if (rebuffering) RESUME_MS else START_MS) || allocatedBytes >= capBytes
    }
}
