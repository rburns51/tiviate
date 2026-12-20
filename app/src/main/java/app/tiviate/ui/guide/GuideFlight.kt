package app.tiviate.ui.guide

/*
 * Sedate TV: holding Up or Down in the TV guide flies through the channels. Pure Kotlin, unit-tested in GuideFlightTest;
 * GuideScreen starts it on the key going down, asks it each frame how many rows to move, and stops it on the key going up.
 */

/**
 * How fast a held Up or Down moves, by how long it has been held. Measured on the emulator with 2,500 channels: the old
 * hold reached about 15 rows a second and stayed there, so a playlist of thousands took minutes to cross.
 *
 * - A press shorter than [START_MS] moves one row and nothing more (the press itself moves it).
 * - From [START_MS] the speed starts at [SLOW_ROWS_PER_S], slow enough to read each channel as it passes, and rises
 *   along a smoothstep (no jolt where it starts or where it levels off) to a page every [PAGE_EVERY_MS] by [FULL_MS].
 * - Sedate TV (ui-fix): it never goes faster than [MAX_ROWS_PER_S]. The first version doubled again after three seconds,
 *   to about 175 rows a second, where the big channel number on screen was a blur. At 50 rows a second its tens digit
 *   changes five times a second (each shows for 200 ms, about one glance) and its hundreds digit every two seconds, so
 *   the viewer can read where they are and let go in time; crossing 2,400 channels takes under a minute, and Channel
 *   Up or Down (a page) and the groups are there for longer jumps.
 */
object FlightCurve {
    /** Android repeats a held key after 400 to 500 ms; flying starts a little before, so a hold feels immediate. */
    const val START_MS = 350L
    const val SLOW_ROWS_PER_S = 10f
    const val PAGE_EVERY_MS = 80f
    const val FULL_MS = 1_400L
    /** Sedate TV (ui-fix): the top speed, in rows a second (see above). */
    const val MAX_ROWS_PER_S = 50f

    /**
     * Frames further apart than this (a pause for garbage collection) move no further than one this long would. 100 ms
     * keeps the pace on a slow box drawing 10 frames a second (at 50 ms the emulator, recording its screen, flew at half speed).
     */
    const val MAX_FRAME_MS = 100L

    /** The speed of a hold [heldMs] long, in rows a second, for a guide showing [pageRows] rows. */
    fun rowsPerSecond(heldMs: Long, pageRows: Int): Float {
        if (heldMs < START_MS) return 0f
        val page = pageRows.coerceAtLeast(1) * 1_000f / PAGE_EVERY_MS
        val top = page.coerceIn(SLOW_ROWS_PER_S, MAX_ROWS_PER_S)
        val first = smoothstep((heldMs - START_MS).toFloat() / (FULL_MS - START_MS))
        return SLOW_ROWS_PER_S + (top - SLOW_ROWS_PER_S) * first
    }

    internal fun smoothstep(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }
}

/**
 * One hold of Up or Down. [start] when the key goes down (the press itself has already moved one row), [advance] once a
 * frame for the rows to move since the last frame, [stop] when the key goes up: after that it never moves again.
 */
class GuideFlight {
    private var downAt = NONE
    private var lastAt = NONE
    private var carry = 0f
    private var began = false

    /** True from the moment the hold starts moving rows until [stop]. */
    val flying: Boolean get() = downAt != NONE && began

    fun start(nowMs: Long) {
        downAt = nowMs
        lastAt = nowMs
        carry = 0f
        began = false
    }

    fun stop() {
        downAt = NONE
        began = false
        carry = 0f
    }

    /** The speed now, in rows a second (0 when not held or not flying yet). */
    fun speed(nowMs: Long, pageRows: Int): Float = if (downAt == NONE) 0f else FlightCurve.rowsPerSecond(nowMs - downAt, pageRows)

    /** Whole rows to move at [nowMs]; the fraction left over carries to the next frame, so the pace is even. */
    fun advance(nowMs: Long, pageRows: Int): Int {
        if (downAt == NONE) return 0
        val held = nowMs - downAt
        if (held < FlightCurve.START_MS) {
            lastAt = nowMs
            return 0
        }
        val from = maxOf(lastAt, downAt + FlightCurve.START_MS, nowMs - FlightCurve.MAX_FRAME_MS)
        if (!began) {
            began = true
            carry += 1f // the first flying row comes at once, like the remote's first repeat
        }
        val mid = (from + nowMs) / 2
        carry += FlightCurve.rowsPerSecond(mid - downAt, pageRows) * (nowMs - from).coerceAtLeast(0) / 1_000f
        lastAt = nowMs
        val rows = carry.toInt()
        carry -= rows
        return rows
    }

    private companion object {
        const val NONE = Long.MIN_VALUE
    }
}
