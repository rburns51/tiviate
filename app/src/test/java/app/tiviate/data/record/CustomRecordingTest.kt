package app.tiviate.data.record

import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.record.CustomRecording.Start
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Record at a time": the start and stop of a recording booked by the clock, and the dialog's steps. */
class CustomRecordingTest {
    // New York has daylight saving: 8 March 2026 the clocks jump from 2:00 to 3:00, 1 November they go back from 2:00 to 1:00.
    private val zoneId = ZoneId.of("America/New_York")
    private val zone = TimeZone.getTimeZone(zoneId)
    private fun at(month: Int, day: Int, h: Int, m: Int, s: Int = 0) = ZonedDateTime.of(2026, month, day, h, m, s, 0, zoneId).toInstant().toEpochMilli()
    private val hour = 3_600_000L
    private val minute = 60_000L

    @Test
    fun theDefaultStartIsTheNextFiveMinuteMark() {
        assertEquals(Start(0, 20, 5), CustomRecording.defaultStart(at(12, 18, 20, 3), zone))
        assertEquals("a mark already reached moves on", Start(0, 20, 10), CustomRecording.defaultStart(at(12, 18, 20, 5), zone))
        assertEquals(Start(0, 21, 0), CustomRecording.defaultStart(at(12, 18, 20, 59, 59), zone))
        assertEquals("late at night it is tomorrow at midnight", Start(1, 0, 0), CustomRecording.defaultStart(at(12, 18, 23, 58), zone))
        assertEquals(Start(1, 0, 0), CustomRecording.defaultStart(at(12, 18, 23, 55), zone))
    }

    @Test
    fun aLaterTimeTodayAndTomorrow() {
        val now = at(12, 18, 20, 3)
        assertEquals(CustomRecording.Slot(at(12, 18, 21, 0), at(12, 18, 22, 0)), CustomRecording.slot(now, Start(0, 21, 0), 60, zone))
        assertEquals(CustomRecording.Slot(at(12, 19, 6, 15), at(12, 19, 6, 30)), CustomRecording.slot(now, Start(1, 6, 15), 15, zone))
        // The default start, 2 minutes before midnight: tomorrow at 0:00, two minutes from now.
        val late = at(12, 18, 23, 58)
        val slot = CustomRecording.slot(late, CustomRecording.defaultStart(late, zone), 30, zone)
        assertEquals(at(12, 19, 0, 0), slot.startMs)
        assertEquals(2 * minute, slot.startMs - late)
    }

    @Test
    fun theEndCanBeAfterMidnight() {
        val slot = CustomRecording.slot(at(12, 18, 20, 3), Start(0, 23, 30), 90, zone)
        assertEquals(at(12, 18, 23, 30), slot.startMs)
        assertEquals(at(12, 19, 1, 0), slot.stopMs)
        // The last day ahead too, into the month after.
        val newYear = CustomRecording.slot(at(12, 26, 9, 0), Start(6, 22, 0), 240, zone)
        assertEquals(ZonedDateTime.of(2027, 1, 2, 2, 0, 0, 0, zoneId).toInstant().toEpochMilli(), newYear.stopMs)
    }

    @Test
    fun aStartAlreadyPastTodayStartsNowForTheWholeLength() {
        val now = at(12, 18, 20, 3)
        val slot = CustomRecording.slot(now, Start(0, 19, 0), 30, zone)
        assertEquals(CustomRecording.Slot(now, now + 30 * minute), slot)
        assertTrue(CustomRecording.startsNow(slot, now))
        // "Now" in the dialog is today's last 5 minute mark: already past, so it starts at once.
        val nowStart = CustomRecording.nowStart(now, zone)
        assertEquals(Start(0, 20, 0), nowStart)
        assertEquals(now, CustomRecording.slot(now, nowStart, 60, zone).startMs)
        assertFalse(CustomRecording.startsNow(CustomRecording.slot(now, Start(0, 20, 5), 60, zone), now))
    }

    @Test
    fun noMoreThanSixDaysAhead() {
        val now = at(12, 18, 20, 3)
        assertEquals(at(12, 24, 21, 0), CustomRecording.slot(now, Start(6, 21, 0), 60, zone).startMs)
        assertEquals("a day past the limit is the last day", at(12, 24, 21, 0), CustomRecording.slot(now, Start(9, 21, 0), 60, zone).startMs)
        assertEquals("a day before today is today", at(12, 18, 21, 0), CustomRecording.slot(now, Start(-1, 21, 0), 60, zone).startMs)
        assertEquals(6, CustomRecording.stepDay(6, 1))
        assertEquals(0, CustomRecording.stepDay(0, -1))
        assertEquals(5, CustomRecording.stepDay(4, 1))
    }

    @Test
    fun theDayTheClocksGoForward() {
        val saturday = at(3, 7, 20, 0)
        // The same time tomorrow is 23 hours away, not 24.
        assertEquals(at(3, 8, 20, 0), CustomRecording.slot(saturday, Start(1, 20, 0), 60, zone).startMs)
        assertEquals(23 * hour, CustomRecording.slot(saturday, Start(1, 20, 0), 60, zone).startMs - saturday)
        // Across the jump the length is real time: 2 hours from 1:30 ends at 4:30 on the clock.
        val night = CustomRecording.slot(saturday, Start(1, 1, 30), 120, zone)
        assertEquals(at(3, 8, 1, 30), night.startMs)
        assertEquals(at(3, 8, 4, 30), night.stopMs)
        assertEquals(2 * hour, night.stopMs - night.startMs)
        // 2:30 never happens that night: it is the hour after.
        assertEquals(at(3, 8, 3, 30), CustomRecording.slot(saturday, Start(1, 2, 30), 60, zone).startMs)
        // Days after the change keep their own times.
        assertEquals(at(3, 13, 20, 0), CustomRecording.slot(saturday, Start(6, 20, 0), 60, zone).startMs)
    }

    @Test
    fun theDayTheClocksGoBack() {
        val saturday = at(10, 31, 20, 0)
        assertEquals(25 * hour, CustomRecording.slot(saturday, Start(1, 20, 0), 60, zone).startMs - saturday)
        val night = CustomRecording.slot(saturday, Start(1, 0, 30), 120, zone)
        assertEquals(at(10, 31, 0, 30).plusDays(1), night.startMs)
        assertEquals(2 * hour, night.stopMs - night.startMs)
        // 1:30 happens twice that night: either is a real 1:30, and the recording keeps its length.
        val twice = CustomRecording.slot(saturday, Start(1, 1, 30), 60, zone)
        val first = ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, zoneId).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
        val second = ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, zoneId).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        assertTrue(twice.startMs == first || twice.startMs == second)
        assertEquals(hour, twice.stopMs - twice.startMs)
    }

    private fun Long.plusDays(days: Long): Long = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(this), zoneId).plusDays(days).toInstant().toEpochMilli()

    @Test
    fun aZoneWithoutDaylightSaving() {
        val kolkata = TimeZone.getTimeZone("Asia/Kolkata")
        val now = ZonedDateTime.of(2026, 12, 18, 23, 50, 0, 0, ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
        assertEquals(Start(0, 23, 55), CustomRecording.defaultStart(now, kolkata))
        assertEquals("tomorrow at midnight is ten minutes away", 10 * minute, CustomRecording.slot(now, Start(1, 0, 0), 60, kolkata).startMs - now)
        assertEquals(24 * hour + 10 * minute, CustomRecording.slot(now, Start(2, 0, 0), 60, kolkata).startMs - now)
    }

    @Test
    fun hourMinuteAndLengthSteps() {
        assertEquals(0, CustomRecording.stepHour(23, 1))
        assertEquals(23, CustomRecording.stepHour(0, -1))
        assertEquals(0, CustomRecording.stepMinute(55, 1))
        assertEquals(55, CustomRecording.stepMinute(0, -1))
        assertEquals("an odd minute snaps to the 5 minute steps", 10, CustomRecording.stepMinute(7, 1))
        assertEquals(90, CustomRecording.stepLength(60, 1))
        assertEquals(45, CustomRecording.stepLength(60, -1))
        assertEquals("the shortest stays", 15, CustomRecording.stepLength(15, -1))
        assertEquals("the longest stays", 240, CustomRecording.stepLength(240, 1))
        assertEquals("an unknown length steps from an hour", 90, CustomRecording.stepLength(7, 1))
        assertEquals(CustomRecording.LENGTHS.first(), 15)
        assertEquals(CustomRecording.LENGTHS.last(), 240)
        assertTrue(CustomRecording.DEFAULT_LENGTH in CustomRecording.LENGTHS)
    }

    @Test
    fun dayLabels() {
        val now = at(12, 18, 20, 3) // a Friday
        fun label(day: Int) = CustomRecording.dayLabel(day, now, zone, Locale.UK, "Today", "Tomorrow")
        assertEquals("Today", label(0))
        assertEquals("Tomorrow", label(1))
        assertEquals("Sun 20 Dec", label(2))
        assertEquals("Thu 24 Dec", label(6))
        // Late in the evening a zone behind UTC is still on its own date.
        assertEquals("Sun 20 Dec", CustomRecording.dayLabel(2, at(12, 18, 23, 59), zone, Locale.UK, "Today", "Tomorrow"))
    }

    @Test
    fun theBookingStartsExactlyWhenAsked() {
        val now = at(12, 18, 20, 3)
        // A custom time has no early minutes: the worker waits until the very minute chosen.
        assertEquals(57 * minute, Recordings.startDelayMs(at(12, 18, 21, 0), now, 0))
        // A guide booking starts its early minutes before.
        assertEquals(52 * minute, Recordings.startDelayMs(at(12, 18, 21, 0), now, 5 * minute))
        assertEquals("a start already here waits for nothing", 0, Recordings.startDelayMs(now, now, 0))
    }

    @Test
    fun aChannelNameMakesASafeFileName() {
        val r = RecordingEntity(playlistId = 1, stableKey = "k", channelName = "News/24: \"HD\"", title = "News/24: \"HD\"", startMs = at(12, 18, 21, 0), stopMs = at(12, 18, 22, 0), status = RecordingStatus.SCHEDULED)
        val name = Recordings.fileName(r)
        assertFalse(name, Regex("""[\\/:*?"<>|]""").containsMatchIn(name))
        assertTrue(name, name.startsWith("News_24_ _HD_ - News_24_ _HD_ - "))
    }

    @Test
    fun aDialogLeftOpenPastMidnightKeepsTheDayItWasOpenedOn() {
        // Opened at 23:58: the default is tomorrow at 0:00. OK is pressed at 0:00:30, the next day.
        val opened = at(12, 18, 23, 58)
        val pressed = at(12, 19, 0, 0, 30)
        val start = CustomRecording.defaultStart(opened, zone)
        val slot = CustomRecording.slot(pressed, start, 30, zone, dayZeroMs = opened)
        assertEquals("the midnight chosen, already here: it starts now, not a day later", pressed, slot.startMs)
        // A later day keeps its date too: Sunday 20 December, chosen on Friday evening.
        assertEquals(at(12, 20, 21, 0), CustomRecording.slot(pressed, Start(2, 21, 0), 60, zone, dayZeroMs = opened).startMs)
        // Its name follows the clock: Sunday is now tomorrow, and the day the dialog opened is a date.
        fun label(day: Int) = CustomRecording.dayLabel(day, pressed, zone, Locale.UK, "Today", "Tomorrow", dayZeroMs = opened)
        assertEquals("Tomorrow", label(2))
        assertEquals("Today", label(1))
        assertEquals("Fri 18 Dec", label(0))
    }

    @Test
    fun theRecordCardAsksHowLongOnlyWhenTheGuideTrulyHasNothingOnAir() {
        val onAir = app.tiviate.data.db.ProgrammeEntity(sourceId = 1, epgRef = "a", generation = 1, startMs = 0, stopMs = Long.MAX_VALUE, title = "Show")
        assertTrue("no guide at all", CustomRecording.asksLength(null, emptyMap()))
        assertTrue("the guide has nothing now", CustomRecording.asksLength("a", mapOf("a" to app.tiviate.data.NowNext(null, null))))
        assertFalse("a programme on air", CustomRecording.asksLength("a", mapOf("a" to app.tiviate.data.NowNext(onAir, null))))
        // The player has not loaded the guide yet: Record does what it always did, rather than ask.
        assertFalse("not loaded yet", CustomRecording.asksLength("a", emptyMap()))
    }
}
