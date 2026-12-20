package app.tiviate.player

/**
 * Sedate TV (live-speed): how long a channel change takes, from the key press (or, without one, the engine's play call) to
 * the first picture, written to the event log once per change so the box can be measured before and after.
 * The player screen marks the key with [keyPressed]; the engine takes it with [takeKey] when the channel starts.
 */
object ChannelTiming {
    /** A key press older than this when the channel starts belongs to something else. */
    const val KEY_MAX_AGE_MS = 5_000L

    @Volatile private var keyAt = 0L

    /** A channel key was pressed (a zap, a number, OK in the list). A press just before keeps the first one's time. */
    fun keyPressed(nowMs: Long = android.os.SystemClock.elapsedRealtime(), keepIfWithinMs: Long = 0) {
        if (keepIfWithinMs > 0 && nowMs - keyAt in 0 until keepIfWithinMs) return
        keyAt = nowMs
    }

    /** The key press that led to this start, if recent (taken once). */
    fun takeKey(nowMs: Long): Long? = keyAt.takeIf { it > 0 && nowMs - it in 0..KEY_MAX_AGE_MS }.also { keyAt = 0 }

    /**
     * The event-log line. [pictureMs]: from the play call to the first picture (or the first sound, [picture] false, on a
     * channel without video). [keyMs]: from the key press. [decoderKept]: no new video decoder was set up for it.
     */
    fun describe(pictureMs: Long, keyMs: Long?, picture: Boolean, decoderKept: Boolean?, startMs: Int?, live: Boolean): String = buildString {
        append(if (picture) "First picture " else "First sound (no picture in this stream) ")
        append(pictureMs).append(" ms after the channel was started")
        if (keyMs != null) append(", ").append(keyMs).append(" ms after the key")
        if (picture && decoderKept != null) append(if (decoderKept) "; video decoder kept" else "; new video decoder")
        if (live) append("; started on ").append(startMs?.let { String.format(java.util.Locale.ROOT, "%.1f s of media", it / 1000f) } ?: "the Buffer size setting's amount")
    }
}
