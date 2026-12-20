package app.tiviate.player

/**
 * Sedate TV (live-speed, item 6): what to do while a live channel that has played is waiting to load.
 *
 * - While bytes keep arriving it waits: the connection works, it is only slow. A new connection is opened only when no
 *   bytes arrived for the stall allowance ([StallAllowance.LIVE_MS], 20 s), or when it has waited [hardLimitMs] in all
 *   (bytes that never become a picture).
 * - Before that, a list stream (HLS, or the rewind buffer's own list) that holds more media than it needs to carry on yet
 *   still waits is moved on from the same place once ([Action.RESUME_IN_PLACE]): the player reads again what it has,
 *   without a new connection to the provider. A plain MPEG-TS stream cannot do that (a seek opens a new connection), so
 *   it only waits.
 *
 * Pure: the engine feeds one sample a second. Turn it off with [ENABLED] (the old rule: 20 s of loading, bytes or not).
 */
class LiveStall(
    private val resumeAfterMs: Long = RESUME_AFTER_MS,
    private val hardLimitMs: Long = HARD_LIMIT_MS,
) {
    enum class Action { NONE, RESUME_IN_PLACE, RECONNECT_NO_BYTES, RECONNECT_TOO_LONG }

    private var since: Long? = null
    private var resumed = false

    /**
     * [noBytesForMs]: how long since the stream last delivered bytes. [aheadMs]: media in hand ahead of the picture.
     * [resumeAtMs]: how much the player waits for before carrying on (the setting's resume amount).
     * [canResumeInPlace]: a list stream the viewer is not paused or rewound in.
     */
    fun onSample(nowMs: Long, buffering: Boolean, noBytesForMs: Long, limitMs: Long, aheadMs: Long, resumeAtMs: Long, canResumeInPlace: Boolean): Action {
        if (!buffering) { reset(); return Action.NONE }
        val start = since ?: nowMs.also { since = it }
        if (noBytesForMs >= limitMs) { reset(); return Action.RECONNECT_NO_BYTES }
        if (nowMs - start >= hardLimitMs) { reset(); return Action.RECONNECT_TOO_LONG }
        if (canResumeInPlace && !resumed && nowMs - start >= resumeAfterMs && aheadMs >= resumeAtMs + RESUME_MARGIN_MS) {
            resumed = true
            return Action.RESUME_IN_PLACE
        }
        return Action.NONE
    }

    fun reset() {
        since = null
        resumed = false
    }

    companion object {
        /** Off: the stall watchdog as before (a reconnect after 20 s of loading, bytes or not). */
        const val ENABLED = true
        /** Loading this long with enough media in hand: carry on from the same place (once per pause). */
        const val RESUME_AFTER_MS = 5_000L
        /** More media in hand than the resume amount by this much counts as "enough to carry on". */
        const val RESUME_MARGIN_MS = 500L
        /** Waiting this long in all reconnects even while bytes arrive. */
        const val HARD_LIMIT_MS = 45_000L
    }
}
