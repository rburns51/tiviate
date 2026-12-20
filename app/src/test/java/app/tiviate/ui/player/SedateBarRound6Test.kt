package app.tiviate.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV (round 6): the bar's hide timing, the key just after it hid, and Record's list near a programme's end. */
class SedateBarRound6Test {
    private val min = 60_000L

    @Test
    fun theBarWaitsAtLeastFifteenSecondsAfterTheLastKey() {
        assertEquals(15_000L, SedateBar.hideMs(10))
        assertEquals(30_000L, SedateBar.hideMs(30))
    }

    @Test
    fun aKeyJustAfterTheBarHidBringsItBack() {
        assertTrue(SedateBar.reopens(hiddenAtMs = 100_000, nowMs = 100_500))
        assertTrue(SedateBar.reopens(hiddenAtMs = 100_000, nowMs = 100_000 + SedateBar.REOPEN_MS))
        assertFalse("later, the key acts on the video", SedateBar.reopens(hiddenAtMs = 100_000, nowMs = 102_000))
        assertFalse("the bar did not hide by itself", SedateBar.reopens(hiddenAtMs = 0, nowMs = 500))
    }

    @Test
    fun untilItEndsIsOfferedEvenWithMinutesToGoAndTheNextProgramIsFocused() {
        val now = 1_000_000L
        // Round 6: 3 min left; the list had no "Until It Ends" and opened on "1 Hour".
        val (rows, start) = SedateBar.recordChoices(now, stopMs = now + 3 * min, nextStopMs = now + 63 * min, lateMs = 2 * min)
        assertEquals(SedateBar.RecordEnd.Kind.UNTIL_END, rows[0].kind)
        assertEquals(now + 5 * min, rows[0].untilMs)
        assertEquals(SedateBar.RecordEnd.Kind.NEXT_END, rows[1].kind)
        assertEquals(now + 65 * min, rows[1].untilMs)
        assertEquals("focused: to the end of the next program", 1, start)
        assertEquals(5, SedateBar.minutesTo(now, rows[0].untilMs))
    }

    @Test
    fun withTimeLeftItIsUntilItEndsFocusedAndNoNextRow() {
        val now = 1_000_000L
        val (rows, start) = SedateBar.recordChoices(now, stopMs = now + 40 * min, nextStopMs = now + 100 * min, lateMs = 0)
        assertEquals(0, start)
        assertFalse(rows.any { it.kind == SedateBar.RecordEnd.Kind.NEXT_END })
        assertEquals(1 + SedateBar.LONGER.size, rows.size)
    }

    @Test
    fun withoutTheNextProgramInTheGuideOnlyUntilItEnds() {
        val now = 1_000_000L
        val (rows, start) = SedateBar.recordChoices(now, stopMs = now + 4 * min, nextStopMs = null, lateMs = 0)
        assertEquals(0, start)
        assertEquals(SedateBar.RecordEnd.Kind.UNTIL_END, rows[0].kind)
        assertEquals(SedateBar.RecordEnd.Kind.LONGER, rows[1].kind)
    }

    @Test
    fun minutesLeftRoundUp() {
        assertEquals(4, SedateBar.minutesTo(0, 3 * min + 10_000))
        assertEquals(1, SedateBar.minutesTo(0, 5_000))
    }
}
