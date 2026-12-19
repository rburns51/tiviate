package app.tiviate.ui.guide

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV: holding Left or Right in the TV guide jumps a day. */
class GuideDaysTest {

    private val min = 60_000L
    private val hour = 60 * min
    private val day = 24 * hour
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")
    private val newYork: TimeZone = TimeZone.getTimeZone("America/New_York")

    private fun at(tz: TimeZone, year: Int, month: Int, date: Int, h: Int, m: Int = 0): Long =
        Calendar.getInstance(tz).apply { clear(); set(year, month - 1, date, h, m) }.timeInMillis

    // --- The hold -------------------------------------------------------------------------------------------------

    @Test
    fun aShortPressStepsOnceAsBefore() {
        val hold = DayHold(jumpsDays = true)
        assertEquals(HoldStep.Step, hold.onDown(repeatCount = 0, downTime = 1_000, eventTime = 1_000))
        hold.onUp()
        assertEquals(HoldStep.Step, hold.onDown(repeatCount = 0, downTime = 1_200, eventTime = 1_200))
    }

    @Test
    fun theRemotesRepeatsBeforeTheThresholdDoNothing() {
        val hold = DayHold(jumpsDays = true)
        hold.onDown(0, 1_000, 1_000)
        // A remote repeating fast (every 50 ms from 400 ms): dozens of repeats, none of them a jump or a step.
        var t = 1_400L
        while (t < 1_000 + DAY_HOLD_MS) {
            assertEquals("repeat at ${t - 1_000} ms", HoldStep.None, hold.onDown(((t - 1_400) / 50 + 1).toInt(), 1_000, t))
            t += 50
        }
    }

    @Test
    fun theThresholdIsWellPastTheRemotesOwnRepeatDelayAndTheLongPress() {
        // Android starts repeating a held key after 500 ms (and LongPressDetector's long press is 500 ms too).
        assertTrue(DAY_HOLD_MS >= 2 * 500)
        assertTrue(DAY_HOLD_AGAIN_MS >= 500)
    }

    @Test
    fun holdingPastTheThresholdJumpsOnceThenAgainWhileStillHeld() {
        val hold = DayHold(jumpsDays = true)
        hold.onDown(0, 1_000, 1_000)
        assertEquals(HoldStep.Jump, hold.onDown(20, 1_000, 1_000 + DAY_HOLD_MS))
        assertEquals(HoldStep.None, hold.onDown(21, 1_000, 1_000 + DAY_HOLD_MS + 50))
        assertEquals(HoldStep.None, hold.onDown(22, 1_000, 1_000 + DAY_HOLD_MS + DAY_HOLD_AGAIN_MS - 1))
        assertEquals(HoldStep.Jump, hold.onDown(23, 1_000, 1_000 + DAY_HOLD_MS + DAY_HOLD_AGAIN_MS))
        hold.onUp()
        // A new press starts again with a single step.
        assertEquals(HoldStep.Step, hold.onDown(0, 9_000, 9_000))
        assertEquals(HoldStep.None, hold.onDown(1, 9_000, 9_500))
    }

    @Test
    fun repeatsOfAPressThatBeganElsewhereNeverJump() {
        // Right pressed in the player opened the guide and is still held: its repeats arrive here with a down time the
        // guide never saw start (fix/archive-held-right-opens-guide handles the player's side of the same press).
        val hold = DayHold(jumpsDays = true)
        assertEquals(HoldStep.None, hold.onDown(12, 1_000, 1_000 + DAY_HOLD_MS + 5_000))
        assertFalse(hold.owns(1_000))
        // Also after an earlier press of the guide's own.
        hold.onDown(0, 500, 500); hold.onUp()
        assertEquals(HoldStep.None, hold.onDown(30, 1_000, 1_000 + 3 * DAY_HOLD_MS))
    }

    @Test
    fun aPressAnotherHandlerStartedCanBeAdopted() {
        // Left on what is on now: the groups column's long press moved back one programme; held on, it jumps a day.
        val hold = DayHold(jumpsDays = true)
        hold.adopt(1_000)
        assertTrue(hold.owns(1_000))
        assertEquals(HoldStep.None, hold.onDown(10, 1_000, 1_600))
        assertEquals(HoldStep.Jump, hold.onDown(15, 1_000, 1_000 + DAY_HOLD_MS))
    }

    // --- The jump -------------------------------------------------------------------------------------------------

    @Test
    fun aJumpKeepsTheTimeOfDay() {
        val focus = at(utc, 2026, 12, 19, 20, 30)
        val to = dayJump(focus, forward = true, dataFromMs = focus - 2 * day, dataToMs = focus + 5 * day, minMs = focus - day, maxMs = focus + 7 * day, tz = utc)
        assertEquals(DayJump.To(focus + day), to)
        val back = dayJump(focus, forward = false, dataFromMs = focus - 2 * day, dataToMs = focus + 5 * day, minMs = focus - 2 * day, maxMs = focus + 7 * day, tz = utc)
        assertEquals(DayJump.To(focus - day), back)
    }

    @Test
    fun aJumpOverTheClockChangeKeepsTheWallClockTime() {
        // New York goes back an hour on 1 November 2026: the next day at 20:30 is 25 hours later.
        val focus = at(newYork, 2026, 10, 31, 20, 30)
        val r = dayJump(focus, true, focus - day, focus + 5 * day, focus - day, focus + 7 * day, newYork)
        assertEquals(DayJump.To(at(newYork, 2026, 11, 1, 20, 30)), r)
        assertEquals(25 * hour, (r as DayJump.To).focusMs - focus)
    }

    @Test
    fun theJumpStopsWhereTheGuideDataEnds() {
        val focus = at(utc, 2026, 12, 19, 20, 0)
        // Listings run until tomorrow 06:00: tomorrow evening would be empty space.
        assertEquals(DayJump.End(forward = true), dayJump(focus, true, focus - day, focus + 10 * hour, focus - day, focus + 7 * day, utc))
        // Listings begin this morning: yesterday evening would be empty too.
        assertEquals(DayJump.End(forward = false), dayJump(focus, false, focus - 12 * hour, focus + 3 * day, focus - 7 * day, focus + 7 * day, utc))
        // No listings at all.
        assertEquals(DayJump.End(forward = true), dayJump(focus, true, null, null, focus - day, focus + 7 * day, utc))
    }

    @Test
    fun theJumpAlsoStopsAtTheGuidesOwnLimits() {
        val focus = at(utc, 2026, 12, 19, 20, 0)
        // Data for longer than the guide keeps ("Keep past programmes for" one day; seven days ahead).
        assertEquals(DayJump.End(forward = false), dayJump(focus, false, focus - 9 * day, focus + 9 * day, focus - 12 * hour, focus + 7 * day, utc))
        assertEquals(DayJump.End(forward = true), dayJump(focus, true, focus - 9 * day, focus + 9 * day, focus - day, focus + 20 * hour, utc))
        // Exactly at the ends: the first moment kept is allowed, the end itself is not.
        assertEquals(DayJump.To(focus - day), dayJump(focus, false, focus - day, focus + day, focus - day, focus + 7 * day, utc))
        assertEquals(DayJump.End(forward = true), dayJump(focus, true, focus - day, focus + day, focus - day, focus + 7 * day, utc))
    }

    // --- The label ------------------------------------------------------------------------------------------------

    @Test
    fun daysFromTodayCountsCalendarDays() {
        val now = at(utc, 2026, 12, 19, 23, 50)
        assertEquals(0, daysFromToday(at(utc, 2026, 12, 19, 0, 5), now, utc))
        assertEquals(1, daysFromToday(at(utc, 2026, 12, 20, 0, 5), now, utc))
        assertEquals(-1, daysFromToday(at(utc, 2026, 12, 18, 23, 59), now, utc))
        assertEquals(2, daysFromToday(at(utc, 2026, 12, 21, 20, 0), now, utc))
        // Across the year and a clock change.
        assertEquals(13, daysFromToday(at(utc, 2027, 1, 1, 9, 0), now, utc))
        val ny = at(newYork, 2026, 10, 31, 23, 0)
        assertEquals(1, daysFromToday(at(newYork, 2026, 11, 1, 23, 30), ny, newYork))
    }

    @Test
    fun theLabelNamesNearbyDaysAndDatesFurtherOff() {
        val now = at(utc, 2026, 12, 19, 21, 0)
        val names = mapOf(0 to "Today", 1 to "Tomorrow", -1 to "Yesterday")
        fun label(ms: Long) = dayJumpLabel(ms, now, utc, Locale.UK, "EEEE d MMMM") { names[it] }
        assertEquals("Tomorrow", label(now + day))
        assertEquals("Yesterday", label(now - day))
        assertEquals("Today", label(now))
        assertEquals("Monday 21 December", label(now + 2 * day))
        assertEquals("Thursday 17 December", label(now - 2 * day))
    }

    @Test
    fun aHeldKeyScrollsProgrammeByProgrammeAndNeverJumpsADay() {
        val hold = DayHold()
        org.junit.Assert.assertEquals(HoldStep.Step, hold.onDown(0, 1_000, 1_000))
        org.junit.Assert.assertEquals(HoldStep.Step, hold.onDown(1, 1_000, 1_500))
        org.junit.Assert.assertEquals(HoldStep.Step, hold.onDown(30, 1_000, 4_000))
        org.junit.Assert.assertEquals("a press the guide never saw start", HoldStep.None, DayHold().onDown(3, 500, 900))
    }
}
