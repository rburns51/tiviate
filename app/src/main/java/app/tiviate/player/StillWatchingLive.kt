package app.tiviate.player

import android.os.SystemClock

/**
 * "Ask if you are still watching" for live TV (Settings → Playback, off by default). A TV switched off while the box
 * plays on holds one of the provider's connections and uses data all night: after the chosen hours without a key
 * press or a touch, Tiviate asks, and a question nobody answers within a minute stops the channel.
 *
 * Times are on [SystemClock.elapsedRealtime]: it never jumps with the wall clock (time zone, daylight saving, a
 * network time fix) and keeps counting while the device sleeps.
 */
object StillWatchingLive {
    /** The choices in Settings, in hours; 0 = off. */
    val HOURS = listOf(0, 2, 3, 4, 6)

    /** One "hour" and the question's countdown; tests shorten them (as they point Reports.relay at the fixture server). */
    @Volatile var hourMs = 3_600_000L
    @Volatile var countdownMs = 60_000L

    /** The last key press or touch that reached Tiviate. A plain field: written on every key, it must cost nothing. */
    @Volatile var lastInputMs = 0L
        private set

    /** Called for every key and touch the activity receives (and only there: automatic tunes are not the viewer). */
    fun noteInput() {
        lastInputMs = SystemClock.elapsedRealtime()
    }

    fun now(): Long = SystemClock.elapsedRealtime()

    /** WAIT: answered by a key whose release is still to come; the question stays up to take it. */
    enum class Step { IDLE, ASK, WAIT, STOP }

    /** How long a press may wait for its release before the question closes anyway (repeats of a held key renew it). */
    const val ANSWER_GRACE_MS = 1_000L

    /**
     * What is due now. [askedAtMs]: when the question appeared, null while it is not showing. [lastInputMs] is never
     * earlier than the moment live TV started counting (the caller passes the later of the two). [open]: the question
     * is still on screen. Back reaches the app only on its release, so a question that closed on the press would leave
     * that release to the screen behind (the guide opens, or Tiviate closes).
     */
    fun step(hours: Int, counting: Boolean, lastInputMs: Long, nowMs: Long, askedAtMs: Long?, hourMs: Long = this.hourMs, countdownMs: Long = this.countdownMs, open: Boolean = false): Step {
        if (hours <= 0 || !counting) return Step.IDLE
        // A clock that went back (elapsedRealtime restarts only with the device): count again from now, never stop.
        if (nowMs < lastInputMs) return Step.IDLE
        if (askedAtMs != null) {
            // Answered: a key or a touch after the question appeared. The question itself closes on the key's release.
            if (lastInputMs > askedAtMs) return if (open && nowMs - lastInputMs < ANSWER_GRACE_MS) Step.WAIT else Step.IDLE
            return if (nowMs - askedAtMs >= countdownMs) Step.STOP else Step.ASK
        }
        return if (nowMs - lastInputMs >= hours * hourMs) Step.ASK else Step.IDLE
    }

    /** How long to wait before looking again while nothing is due: until the question would be, a quarter second at least. */
    fun waitMs(hours: Int, lastInputMs: Long, nowMs: Long, hourMs: Long = this.hourMs): Long {
        val limit = hours * hourMs
        val idle = (nowMs - lastInputMs).coerceAtLeast(0)
        return (limit - idle).coerceIn(250L, limit.coerceAtLeast(250L))
    }

    /** Whole seconds left on the question's countdown, rounded up (it shows 1 until it ends). */
    fun secondsLeft(nowMs: Long, askedAtMs: Long, countdownMs: Long = this.countdownMs): Int {
        val left = (countdownMs - (nowMs - askedAtMs)).coerceIn(0, countdownMs)
        return ((left + 999) / 1_000).toInt()
    }

    /**
     * Whether the idle time counts: a live channel (or its archive) plays on screen. Not in multi-view (it has its own
     * players and stops this one), not in picture-in-picture or in the background (nobody could see the question, and
     * the viewer chose to keep it playing there), and not under another question (a reminder, the PIN).
     */
    fun counts(channelOn: Boolean, multiView: Boolean, inPip: Boolean, onScreen: Boolean, otherDialog: Boolean): Boolean =
        channelOn && !multiView && !inPip && onScreen && !otherDialog
}
