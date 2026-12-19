package app.tiviate.data.record

import app.tiviate.data.NowNext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * "Record at a time": a channel recorded by the clock, with or without a guide (the channel menu, and Record in the
 * player on a channel the guide says nothing about). Plain arithmetic on java.util.Calendar: Android 7 has no java.time.
 */
object CustomRecording {
    /** Today and the next six days: a week ahead, while the playlist will most likely still have the channel. */
    const val MAX_DAY = 6

    /** The minute steps forward and back by five: nobody books 20:03. */
    const val MINUTE_STEP = 5

    /** The lengths offered, in minutes. */
    val LENGTHS = listOf(15, 30, 45, 60, 90, 120, 180, 240)

    /** An hour: what Record on a channel without a guide has always used. */
    const val DEFAULT_LENGTH = 60

    /** A start as the viewer picks it: [day] days from today, at [hour]:[minute] on the wall clock. */
    data class Start(val day: Int, val hour: Int, val minute: Int)

    /** When the recording starts and stops (milliseconds). */
    data class Slot(val startMs: Long, val stopMs: Long)

    /** The next 5 minute mark after [nowMs]: 20:03 is 20:05, 20:05 is 20:10, 23:58 is tomorrow 0:00. */
    fun defaultStart(nowMs: Long, zone: TimeZone): Start {
        val c = calendar(nowMs, zone)
        val next = (c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)) / MINUTE_STEP * MINUTE_STEP + MINUTE_STEP
        return Start(next / DAY_MINUTES, next % DAY_MINUTES / 60, next % 60)
    }

    /** "Now": today at the last 5 minute mark, which is already past, so [slot] starts it at once. */
    fun nowStart(nowMs: Long, zone: TimeZone): Start {
        val c = calendar(nowMs, zone)
        return Start(0, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE) / MINUTE_STEP * MINUTE_STEP)
    }

    /**
     * When [start] begins and when [lengthMin] minutes later it ends. A start already past means now, with the whole
     * length from now (the viewer asked for that much). The length is real time: on the night the clocks go back,
     * a 2 hour recording from 1:00 records two hours, which the wall clock shows as 1:00 to 2:00.
     */
    fun slot(nowMs: Long, start: Start, lengthMin: Int, zone: TimeZone, dayZeroMs: Long = nowMs): Slot {
        // Days are counted from noon: noon is never inside a daylight-saving jump, so the date comes out right
        // (adding 24 hours would land an hour off on the days the clocks change). [dayZeroMs]: the day the dialog
        // opened, so a dialog left open past midnight still books the date the viewer saw, not a day later.
        val c = calendar(noonOf(dayZeroMs, start.day.coerceIn(0, MAX_DAY), zone), zone).apply {
            // A time the clocks skip (2:30 when they jump from 2:00 to 3:00) comes out as the hour after (3:30).
            set(Calendar.HOUR_OF_DAY, start.hour.coerceIn(0, 23))
            set(Calendar.MINUTE, start.minute.coerceIn(0, 59))
        }
        val from = maxOf(c.timeInMillis, nowMs)
        return Slot(from, from + lengthMin.coerceAtLeast(1) * 60_000L)
    }

    /** True when [slot] starts right away (no later than [nowMs]). */
    fun startsNow(slot: Slot, nowMs: Long): Boolean = slot.startMs <= nowMs

    /** The day one step before or after; it stops at Today and at [MAX_DAY]. */
    fun stepDay(day: Int, delta: Int): Int = (day + delta).coerceIn(0, MAX_DAY)

    /** The hour one step before or after, round the clock (23 then 0). */
    fun stepHour(hour: Int, delta: Int): Int = (hour + delta).mod(24)

    /** The minute 5 before or after, round the hour (55 then 0). */
    fun stepMinute(minute: Int, delta: Int): Int = (minute / MINUTE_STEP * MINUTE_STEP + delta * MINUTE_STEP).mod(60)

    /** The length one step shorter or longer in [LENGTHS]; it stops at the shortest and the longest. */
    fun stepLength(minutes: Int, delta: Int): Int {
        val i = LENGTHS.indexOf(minutes).takeIf { it >= 0 } ?: LENGTHS.indexOf(DEFAULT_LENGTH)
        return LENGTHS[(i + delta).coerceIn(0, LENGTHS.lastIndex)]
    }

    /**
     * [today] and [tomorrow] (translated by the caller), then the date ("Tue 22 Dec") of a later [day]. [day] counts
     * from [dayZeroMs] (the day the dialog opened); the names follow [nowMs], so after midnight they move on.
     */
    fun dayLabel(day: Int, nowMs: Long, zone: TimeZone, locale: Locale, today: String, tomorrow: String, dayZeroMs: Long = nowMs): String {
        val noon = noonOf(dayZeroMs, day, zone)
        return when (noon) {
            noonOf(nowMs, 0, zone) -> today
            noonOf(nowMs, 1, zone) -> tomorrow
            else -> SimpleDateFormat("EEE d MMM", locale).apply { timeZone = zone }.format(Date(noon))
        }
    }

    /**
     * Record in the player asks how long only when the guide truly has nothing on air for the channel: no guide
     * link, or the guide loaded and empty now. Not loaded yet ([nowNext] has no entry) keeps the old one hour, so a
     * channel with a guide is never asked just because its programme was still loading.
     */
    fun asksLength(epgRef: String?, nowNext: Map<String, NowNext>): Boolean =
        epgRef == null || nowNext[epgRef]?.let { it.now == null } == true

    private fun noonOf(nowMs: Long, day: Int, zone: TimeZone): Long = calendar(nowMs, zone).apply {
        set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_MONTH, day)
    }.timeInMillis

    // Locale.ROOT: a Gregorian calendar whatever the TV's language (a Thai TV would get the Buddhist one).
    private fun calendar(ms: Long, zone: TimeZone): Calendar = Calendar.getInstance(zone, Locale.ROOT).apply { timeInMillis = ms }

    private const val DAY_MINUTES = 24 * 60
}
