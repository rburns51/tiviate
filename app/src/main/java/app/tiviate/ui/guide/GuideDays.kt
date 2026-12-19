package app.tiviate.ui.guide

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/*
 * Sedate TV: hold Left or Right in the TV guide to jump a day (same time of day, same channel row).
 * Pure Kotlin, unit-tested in GuideDaysTest; GuideScreen feeds it the keys and draws the result.
 */

/**
 * How long Left or Right must be held before the guide jumps a day. Android starts repeating a held key after 500 ms
 * (the long press is 500 ms too), so this is twice that: a press that merely runs a little long stays one step.
 * It is measured from the press's own down time, never by counting repeats, so a remote that repeats fast can't
 * reach it sooner.
 */
const val DAY_HOLD_MS = 1_000L

/** Still held after a jump: another day each time this passes. */
const val DAY_HOLD_AGAIN_MS = 800L

enum class HoldStep { None, Step, Jump }

/**
 * One press of Left or Right in the guide: the press itself steps one programme as before; the remote's repeats while it
 * is held do nothing until [thresholdMs], then each jumps a day ([everyMs] apart). Repeats of a press the guide never
 * saw begin (Right held in the player that opened the guide) are ignored.
 */
class DayHold(
    private val thresholdMs: Long = DAY_HOLD_MS, private val everyMs: Long = DAY_HOLD_AGAIN_MS,
    /** Off (Robert, 12/19): a held Left or Right scrolls programme by programme, as it always did; it does not jump a day. */
    private val jumpsDays: Boolean = false,
) {
    private var press = NONE
    private var jumps = 0

    /** True while the press that went down at [downTime] is the one being counted. */
    fun owns(downTime: Long): Boolean = press != NONE && press == downTime

    fun onDown(repeatCount: Int, downTime: Long, eventTime: Long): HoldStep {
        if (repeatCount == 0) {
            press = downTime
            jumps = 0
            return HoldStep.Step
        }
        if (!owns(downTime)) return HoldStep.None
        if (!jumpsDays) return HoldStep.Step
        val due = thresholdMs + jumps * everyMs
        if (eventTime - downTime < due) return HoldStep.None
        jumps++
        return HoldStep.Jump
    }

    /** A press another handler started (the groups column's long Left) counts from now on, from its own down time. */
    fun adopt(downTime: Long) {
        press = downTime
        jumps = 0
    }

    fun onUp() {
        press = NONE
        jumps = 0
    }

    private companion object { const val NONE = Long.MIN_VALUE }
}

sealed interface DayJump {
    /** Move the focus to [focusMs]. */
    data class To(val focusMs: Long) : DayJump
    /** Nothing that far: the guide stays where it is and says so. */
    data class End(val forward: Boolean) : DayJump
}

/** [ms] moved a whole day on the wall clock of [tz] (23 or 25 hours across a clock change). */
fun shiftDay(ms: Long, forward: Boolean, tz: TimeZone): Long =
    Calendar.getInstance(tz).apply { timeInMillis = ms; add(Calendar.DAY_OF_MONTH, if (forward) 1 else -1) }.timeInMillis

/**
 * A day on from [focusMs], or back. Allowed only where the guide has listings ([dataFromMs], [dataToMs]: the earliest
 * start and latest end stored for the rows around the focus, null with none) and inside the guide's own limits
 * ([minMs], [maxMs]: the past days kept and the week ahead); otherwise [DayJump.End] instead of empty space.
 */
fun dayJump(focusMs: Long, forward: Boolean, dataFromMs: Long?, dataToMs: Long?, minMs: Long, maxMs: Long, tz: TimeZone): DayJump {
    if (dataFromMs == null || dataToMs == null) return DayJump.End(forward)
    val target = shiftDay(focusMs, forward, tz)
    val from = maxOf(dataFromMs, minMs)
    val to = minOf(dataToMs, maxMs)
    return if (target in from until to) DayJump.To(target) else DayJump.End(forward)
}

/** Calendar days from today (in [tz]) to [ms]: 0 today, 1 tomorrow, -1 yesterday. */
fun daysFromToday(ms: Long, nowMs: Long, tz: TimeZone): Int {
    fun dayNumber(t: Long): Long {
        val c = Calendar.getInstance(tz).apply { timeInMillis = t }
        // Midnight as if in UTC: whole days apart whatever the clock changes in between.
        val u = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)) }
        return Math.floorDiv(u.timeInMillis, 24 * 60 * 60_000L)
    }
    return (dayNumber(ms) - dayNumber(nowMs)).toInt()
}

/**
 * The brief label after a jump: [nearby] names today, tomorrow and yesterday (translated by the caller; null for any
 * other day), else the date written with [pattern] ("EEEE d MMMM": "Monday 21 December").
 */
fun dayJumpLabel(ms: Long, nowMs: Long, tz: TimeZone, locale: Locale, pattern: String, nearby: (Int) -> String?): String =
    nearby(daysFromToday(ms, nowMs, tz))
        ?: java.text.SimpleDateFormat(pattern, locale).apply { timeZone = tz }.format(java.util.Date(ms))
