package app.tiviate.player

/**
 * Sedate TV (live-speed, item 4): after live TV paused to load and came back further behind live than it was, it plays a
 * little faster (1.03x, or 1.05x when far behind; the sound keeps its pitch) until the lag is made up, then exactly 1x.
 *
 * Pure: the engine feeds one [Sample] a second and applies the speed it returns. It never runs while the viewer paused or
 * went back (rewind, timeshift), for recordings, films and archives, with passthrough sound or tunnelling (the engine
 * says so through [Sample.eligible]). It stops at once when the stream's clock jumps, when it does not gain, or when it
 * pauses to load again, and gives up after [maxMs]. Speed changes go in small steps so there is no audible jump.
 * Turn it off with [ENABLED].
 */
class LiveCatchUp(
    private val minLagMs: Long = MIN_LAG_MS,
    private val maxMs: Long = MAX_MS,
    private val jumpMs: Long = JUMP_MS,
) {
    /**
     * [offsetMs]: how far behind live playback is now, by [kind] (null when it cannot be told). [floorMs]: never catch up
     * closer than this (for [OffsetKind.BUFFER], the setting's resume amount, so catching up never empties the buffer).
     */
    data class Sample(
        val nowMs: Long,
        val eligible: Boolean,
        val playing: Boolean,
        val buffering: Boolean,
        val offsetMs: Long?,
        val kind: OffsetKind = OffsetKind.LIVE_EDGE,
        val floorMs: Long = 0,
    )

    /** How "behind live" is measured: the stream's own clock, the end of its list, or (plain MPEG-TS) the media in hand. */
    enum class OffsetKind { LIVE_EDGE, LIST_END, BUFFER }

    enum class Reason { CAUGHT_UP, TOO_LONG, NOT_ELIGIBLE, STALLED, CLOCK_JUMPED, NOT_GAINING, NO_LIVE_EDGE }

    sealed interface Event {
        data class Started(val lagMs: Long, val speed: Float, val kind: OffsetKind) : Event
        data class Ended(val reason: Reason, val afterMs: Long, val leftMs: Long?) : Event
    }

    /** What to do after a sample: the speed to set (null: leave it) and what happened, for the event log. */
    data class Step(val speed: Float?, val event: Event? = null)

    private enum class Phase { IDLE, STALLED, CATCHING, EASING }

    private var phase = Phase.IDLE
    /** How far behind live it played before the pause to load (the most recent steady sample). */
    private var steadyOffset: Long? = null
    private var baseline: Long? = null
    private var target = 0L
    private var goal = 1f
    private var speed = 1f
    private var startedAt = 0L
    private var lastOffset = 0L
    private var lastAt = 0L
    private var notGaining = 0
    private var kind = OffsetKind.LIVE_EDGE

    /** The speed it is asking for now (1 when idle). */
    val currentSpeed: Float get() = speed

    val active: Boolean get() = phase == Phase.CATCHING || phase == Phase.EASING

    /** A new item, a reconnect, a seek: everything is forgotten and the speed is 1. */
    fun reset(): Step {
        val wasActive = speed != 1f
        phase = Phase.IDLE
        steadyOffset = null
        baseline = null
        speed = 1f
        goal = 1f
        notGaining = 0
        return Step(if (wasActive) 1f else null)
    }

    fun onSample(s: Sample): Step {
        if (!ENABLED) return Step(null)
        return when (phase) {
            Phase.IDLE -> idle(s)
            Phase.STALLED -> stalled(s)
            Phase.CATCHING, Phase.EASING -> catching(s)
        }
    }

    private fun idle(s: Sample): Step {
        if (!s.eligible) { steadyOffset = null; return Step(null) }
        if (s.buffering) {
            val before = steadyOffset ?: return Step(null) // it never played steadily: nothing to measure against
            baseline = before
            phase = Phase.STALLED
            return Step(null)
        }
        if (s.playing && s.offsetMs != null) { steadyOffset = s.offsetMs; kind = s.kind }
        return Step(null)
    }

    private fun stalled(s: Sample): Step {
        if (!s.eligible) return forget()
        if (s.buffering || !s.playing) return Step(null)
        val base = baseline ?: return forget()
        val offset = s.offsetMs ?: return forget()
        if (s.kind != kind) return forget() // measured another way now: not comparable
        val from = maxOf(base, s.floorMs)
        val lag = offset - from
        if (lag < minLagMs || lag > MAX_LAG_MS) {
            // Not behind enough to bother, or so far that it is a jump of the stream's clock rather than a pause.
            phase = Phase.IDLE
            baseline = null
            steadyOffset = offset
            return Step(null)
        }
        phase = Phase.CATCHING
        target = from + TOLERANCE_MS
        goal = if (lag >= BIG_LAG_MS) FAST else GENTLE
        speed = 1f + STEP
        startedAt = s.nowMs
        lastOffset = offset
        lastAt = s.nowMs
        notGaining = 0
        return Step(speed, Event.Started(lag, goal, kind))
    }

    private fun catching(s: Sample): Step {
        if (!s.eligible) return stop(Reason.NOT_ELIGIBLE, s, null)
        if (s.buffering) {
            // Paused to load again: 1x at once, and the original distance from live is still the aim when it plays again.
            val ended = stop(Reason.STALLED, s, null)
            phase = Phase.STALLED
            return ended
        }
        val offset = s.offsetMs ?: return stop(Reason.NO_LIVE_EDGE, s, null)
        if (s.kind != kind) return stop(Reason.NO_LIVE_EDGE, s, offset)
        val dt = (s.nowMs - lastAt).coerceAtLeast(1)
        // Playing at [speed] takes (speed - 1) x dt off the distance; anything far from that is the stream's clock jumping.
        val expected = lastOffset - ((speed - 1f) * dt).toLong()
        if (kotlin.math.abs(offset - expected) > jumpMs) return stop(Reason.CLOCK_JUMPED, s, offset)
        notGaining = if (offset > lastOffset + NOT_GAINING_SLACK_MS) notGaining + 1 else 0
        lastOffset = offset
        lastAt = s.nowMs
        if (notGaining >= NOT_GAINING_SAMPLES) return stop(Reason.NOT_GAINING, s, offset)
        if (phase == Phase.CATCHING) {
            when {
                offset <= target -> phase = Phase.EASING
                s.nowMs - startedAt >= maxMs -> phase = Phase.EASING
                else -> {
                    speed = minOf(goal, round2(speed + STEP))
                    return Step(speed)
                }
            }
        }
        // Easing back to 1x, one step a sample; the last step is exactly 1.
        speed = round2(speed - STEP)
        if (speed > 1f) return Step(speed)
        val reason = if (offset <= target + TOLERANCE_MS) Reason.CAUGHT_UP else Reason.TOO_LONG
        return finish(reason, s, offset)
    }

    private fun stop(reason: Reason, s: Sample, offset: Long?): Step = finish(reason, s, offset)

    private fun finish(reason: Reason, s: Sample, offset: Long?): Step {
        val after = s.nowMs - startedAt
        val left = offset?.let { (it - (baseline ?: it)).coerceAtLeast(0) }
        phase = Phase.IDLE
        speed = 1f
        goal = 1f
        if (reason != Reason.STALLED) baseline = null
        steadyOffset = if (reason == Reason.CAUGHT_UP || reason == Reason.TOO_LONG) offset else null
        return Step(1f, Event.Ended(reason, after, left))
    }

    private fun forget(): Step {
        phase = Phase.IDLE
        baseline = null
        steadyOffset = null
        return Step(null)
    }

    private fun round2(f: Float) = Math.round(f * 100f) / 100f

    companion object {
        /** Off: live TV always plays at 1x, as before. */
        const val ENABLED = true
        const val GENTLE = 1.03f
        const val FAST = 1.05f
        /** Change of speed per second while easing in and out. */
        const val STEP = 0.01f
        /** Less behind than this after a pause to load: left alone. */
        const val MIN_LAG_MS = 1_000L
        /** From this far behind it goes at [FAST]. */
        const val BIG_LAG_MS = 6_000L
        /** More than this "behind" is a jump of the stream's clock, not a pause: not chased. */
        const val MAX_LAG_MS = 60_000L
        /** Never more than three minutes at the faster speed (at 1.05x that makes up 9 s). */
        const val MAX_MS = 180_000L
        /** A distance that moves this much more than the speed explains is a jump or a wrap of the stream's clock. */
        const val JUMP_MS = 5_000L
        /** Caught up when within this of where it was. */
        const val TOLERANCE_MS = 300L
        const val NOT_GAINING_SLACK_MS = 500L
        const val NOT_GAINING_SAMPLES = 3

        fun describe(e: Event): String = when (e) {
            is Event.Started -> String.format(java.util.Locale.ROOT, "Live catch-up: %.1f s further behind live after a pause to load, playing at %.2fx (measured by %s)", e.lagMs / 1000f, e.speed, e.kind.name.lowercase().replace('_', ' '))
            is Event.Ended -> String.format(java.util.Locale.ROOT, "Live catch-up ended after %.0f s (%s)%s, back to 1x", e.afterMs / 1000f, e.reason.name.lowercase().replace('_', ' '),
                e.leftMs?.let { String.format(java.util.Locale.ROOT, ", %.1f s still behind", it / 1000f) }.orEmpty())
        }
    }
}
