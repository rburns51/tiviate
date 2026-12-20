package app.tiviate.player

/**
 * Sedate TV (reddit-fixes, report A): "Reconnect a stalled channel after" a chosen number of seconds.
 *
 * A live channel whose picture has not moved for the chosen wait (loading, or frozen with no new frame shown) is
 * reconnected, whether or not bytes still trickle in. Pure: the engine (and each multi-view tile) feeds one [Sample] a
 * second and acts on the [Decision].
 *
 * - The wait counts from the last frame shown, and only once the channel has shown a frame since its latest (re)start: a
 *   fresh start keeps its own start timeout (the rewind buffer's start, the player's start-up allowance), so a short wait
 *   never fights it.
 * - It never counts while the sample is not [Sample.eligible]: a deliberate pause, rewind or timeshift playing from the
 *   buffer, a recording or a film, the app in the background, or a start still being prepared. Counting starts afresh
 *   when the sample is eligible again.
 * - Before reconnecting, a stream that can carry on in place (a list stream with enough in hand) does so once per stall,
 *   at the latest half way through the wait, so it costs no time.
 * - Back-off: after [BACKOFF_AFTER] reconnects in a row with no clean play between them, the wait doubles at each further
 *   one, up to [MAX_WAIT_MS]; when a reconnect at that longest wait does not help either, it is [Decision.GiveUp] (the
 *   error card, which keeps trying slowly, as for any other lost stream). [CLEAN_RESET_MS] of clean play starts over.
 */
class StallReconnect(
    private val cleanResetMs: Long = CLEAN_RESET_MS,
    private val maxWaitMs: Long = MAX_WAIT_MS,
    private val backoffAfter: Int = BACKOFF_AFTER,
) {
    /**
     * One sample. [framesShown]: frames the video renderer put out (shown, or skipped while no screen takes them), or null
     * when they can't be counted (no video track, tunnelled playback): then the play position moving counts instead.
     * [canResumeInPlace]: a list stream with more in hand than it needs to carry on, and nothing the viewer did in the way.
     */
    data class Sample(
        val nowMs: Long,
        val eligible: Boolean,
        val framesShown: Long?,
        val positionMs: Long,
        val buffering: Boolean,
        val canResumeInPlace: Boolean = false,
    )

    sealed interface Decision {
        data object None : Decision
        /** Carry on from the same place with what is in hand (no new connection). */
        data object ResumeInPlace : Decision
        /** Reconnect now: the picture has not moved for [stalledMs]; [waitMs] is the wait that applied. */
        data class Reconnect(val stalledMs: Long, val waitMs: Long, val inARow: Int, val reason: String) : Decision
        /** Reconnecting does not help: show the error card. */
        data class GiveUp(val stalledMs: Long, val inARow: Int) : Decision
    }

    /** The channel showed a frame since its latest (re)start: until then the start's own rules apply. */
    var armed = false
        private set
    private var lastFrames: Long? = null
    private var lastPosition: Long? = null
    /** When the picture last moved (or when counting started again); null while not counting. */
    private var movedAt: Long? = null
    private var resumedThisStall = false
    /** Automatic reconnects in a row, and whether the last one already used the longest wait. */
    var inARow = 0
        private set
    private var lastWasLongest = false
    /** Since when the play has been clean (moving and not loading); null while it is not. */
    private var cleanSince: Long? = null

    /** The wait that applies now, for a chosen [baseMs]. */
    fun waitFor(baseMs: Long): Long {
        if (inARow < backoffAfter) return baseMs
        var w = baseMs
        repeat(inARow - backoffAfter + 1) { w = (w * 2).coerceAtMost(maxWaitMs) }
        return w.coerceAtMost(maxOf(maxWaitMs, baseMs))
    }

    /** A (re)start opened a connection: wait for its first frame before counting again. Back-off is kept. */
    fun onStarted() {
        armed = false
        lastFrames = null
        lastPosition = null
        movedAt = null
        resumedThisStall = false
        cleanSince = null
    }

    /** A new channel, or the viewer's own Reload or Try again: everything starts over. */
    fun reset() {
        onStarted()
        inARow = 0
        lastWasLongest = false
    }

    /**
     * [baseMs]: the chosen wait, or null when the setting is Automatic or Off (then this only keeps its counts and never
     * reconnects). [allowResume]: carrying on in place may be suggested (Off still allows it: it opens no connection).
     */
    fun onSample(baseMs: Long?, s: Sample, allowResume: Boolean = baseMs != null): Decision {
        if (!s.eligible) {
            // Paused, rewound, in the background, preparing: nothing counts, and counting starts again from the return.
            movedAt = null
            lastFrames = null
            lastPosition = null
            cleanSince = null
            resumedThisStall = false
            return Decision.None
        }
        val moved = progressed(s)
        if (moved) {
            armed = true
            movedAt = s.nowMs
            resumedThisStall = false
        }
        val since = movedAt ?: s.nowMs.also { movedAt = it }
        // Clean play for long enough: the reconnects so far helped, the back-off starts over.
        if (moved && !s.buffering) {
            val clean = cleanSince ?: s.nowMs.also { cleanSince = it }
            if (s.nowMs - clean >= cleanResetMs) { inARow = 0; lastWasLongest = false }
        } else cleanSince = null
        if (!armed) return Decision.None
        val stalled = s.nowMs - since
        if (stalled <= 0L) return Decision.None
        val wait = baseMs?.let(::waitFor)
        if (allowResume && s.buffering && s.canResumeInPlace && !resumedThisStall && stalled >= resumeAfter(wait)) {
            resumedThisStall = true
            return Decision.ResumeInPlace
        }
        if (wait == null || stalled < wait) return Decision.None
        // Counting starts again from the reconnect's own first frame.
        onStarted()
        if (lastWasLongest) {
            val n = inARow
            inARow = 0
            lastWasLongest = false
            return Decision.GiveUp(stalled, n)
        }
        inARow++
        lastWasLongest = wait >= maxWaitMs
        return Decision.Reconnect(stalled, wait, inARow, if (s.buffering) "loading" else "frozen picture")
    }

    private fun resumeAfter(waitMs: Long?): Long = if (waitMs == null) LiveStall.RESUME_AFTER_MS else minOf(LiveStall.RESUME_AFTER_MS, waitMs / 2)

    private fun progressed(s: Sample): Boolean {
        val frames = s.framesShown
        if (frames != null) {
            val before = lastFrames
            lastFrames = frames
            lastPosition = s.positionMs
            return before != null && frames != before
        }
        val before = lastPosition
        lastPosition = s.positionMs
        lastFrames = null
        return before != null && s.positionMs - before >= POSITION_STEP_MS
    }

    companion object {
        /** Clean play this long starts the back-off over. */
        const val CLEAN_RESET_MS = 30_000L
        /** The longest wait the back-off reaches. */
        const val MAX_WAIT_MS = 60_000L
        /** Reconnects in a row at the chosen wait before it starts to grow. */
        const val BACKOFF_AFTER = 3
        /** Without countable frames, the position moving this much in a second counts as a moving picture. */
        const val POSITION_STEP_MS = 500L

        /** The setting's help line (Settings > Playback). */
        const val CAPTION = "When a live channel's picture has not moved for this long, it reconnects by itself. Automatic waits as long as data still arrives. Off never reconnects by itself, so use Reload."

        /** The event-log line for an automatic reconnect. */
        fun describe(d: Decision.Reconnect, chosenMs: Long): String =
            "Reconnecting by itself: no new picture for ${d.stalledMs / 1000} s (${d.reason}); " +
                "waited ${d.waitMs / 1000} s (setting ${chosenMs / 1000} s), reconnect ${d.inARow} in a row"

        fun describe(d: Decision.GiveUp): String =
            "Not reconnecting again by itself: ${d.inARow} reconnects in a row did not bring the picture back; showing the error"
    }
}
