package app.tiviate.ui.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV: holding Up or Down in the TV guide flies through the channels, faster the longer it is held. */
class GuideFlightTest {

    private val page = 7

    /** Drives a hold frame by frame ([frameMs] apart) for [holdMs]; returns the rows moved on each frame. */
    private fun fly(holdMs: Long, frameMs: Long = 16, start: Long = 10_000): List<Int> {
        val f = GuideFlight()
        f.start(start)
        val out = ArrayList<Int>()
        var t = start
        while (t + frameMs - start <= holdMs) {
            t += frameMs
            out += f.advance(t, page)
        }
        return out
    }

    @Test
    fun aShortPressMovesNothingMoreThanThePressItself() {
        assertEquals(0, fly(holdMs = 340).sum())
    }

    @Test
    fun theFirstFlyingRowComesAsSoonAsTheHoldStarts() {
        val f = GuideFlight()
        f.start(0)
        assertEquals(0, f.advance(349, page))
        assertFalse(f.flying)
        assertEquals(1, f.advance(352, page))
        assertTrue(f.flying)
    }

    @Test
    fun itStartsAtReadingPace() {
        // It begins at 10 rows a second: the first fifth of a second of flying moves only a few rows.
        assertEquals(FlightCurve.SLOW_ROWS_PER_S, FlightCurve.rowsPerSecond(FlightCurve.START_MS, page), 0.01f)
        val rows = fly(holdMs = 550).sum()
        assertTrue("rows=$rows", rows in 2..5)
    }

    @Test
    fun theSpeedRisesSmoothlyAndNeverDrops() {
        var last = 0f
        var biggestJump = 0f
        for (ms in 350L..6_000L step 10) {
            val v = FlightCurve.rowsPerSecond(ms, page)
            assertTrue("speed fell at $ms ms", v >= last - 1e-3f)
            if (ms > 350) biggestJump = maxOf(biggestJump, v - last)
            last = v
        }
        // No jolt: within 10 ms the speed never rises by more than about two rows a second.
        assertTrue("jump=$biggestJump", biggestJump < 2.5f)
    }

    @Test
    fun afterAboutASecondItReachesItsTopSpeed() {
        // A page every 80 ms would be 87.5 rows a second with 7 rows on screen: the cap holds it at 50.
        assertEquals(FlightCurve.MAX_ROWS_PER_S, FlightCurve.rowsPerSecond(FlightCurve.FULL_MS, page), 0.01f)
        assertEquals(FlightCurve.MAX_ROWS_PER_S, FlightCurve.rowsPerSecond(2_500, page), 0.01f)
    }

    @Test
    fun heldLongerItNeverGoesPastTheReadableSpeed() {
        // Sedate TV (ui-fix): the first version doubled after 3 s, to about 175 rows a second, too fast to read the number.
        for (ms in 350L..20_000L step 50) assertTrue("at $ms ms", FlightCurve.rowsPerSecond(ms, page) <= FlightCurve.MAX_ROWS_PER_S + 1e-3f)
        for (rows in listOf(4, 7, 12, 40)) assertEquals(FlightCurve.MAX_ROWS_PER_S, FlightCurve.rowsPerSecond(9_000, rows), 0.01f)
        assertTrue(FlightCurve.MAX_ROWS_PER_S in 40f..60f)
    }

    @Test
    fun aGuideShowingThreeRowsFliesAPageEveryEightyMilliseconds() {
        // Fewer rows on screen than the cap allows: a page every 80 ms, as before.
        assertEquals(3 * 1_000f / 80f, FlightCurve.rowsPerSecond(FlightCurve.FULL_MS, 3), 0.01f)
    }

    @Test
    fun fiveSecondsCoversHundredsOfRowsNotDozens() {
        // The old hold covered 74 rows in five seconds on the emulator; the guide-polish curve about 400 (too fast to read).
        val rows = fly(holdMs = 5_000).sum()
        assertTrue("rows=$rows", rows in 180..240)
    }

    @Test
    fun thePaceIsTheSameAtThirtyFramesASecondAsAtSixty() {
        val at60 = fly(holdMs = 3_000, frameMs = 16).sum()
        val at30 = fly(holdMs = 3_000, frameMs = 33).sum()
        assertTrue("60fps=$at60 30fps=$at30", kotlin.math.abs(at60 - at30) <= 3)
    }

    @Test
    fun aStalledFrameDoesNotLeapAhead() {
        val f = GuideFlight()
        f.start(0)
        f.advance(1_500, page) // flying at full speed
        val after = f.advance(2_500, page) // a whole second with no frame
        assertTrue("rows=$after", after <= (FlightCurve.rowsPerSecond(2_500, page) * FlightCurve.MAX_FRAME_MS / 1_000f).toInt() + 1)
    }

    @Test
    fun itStopsExactlyWhenReleased() {
        val f = GuideFlight()
        f.start(0)
        var t = 0L
        while (t < 2_000) { t += 16; f.advance(t, page) }
        f.stop()
        assertFalse(f.flying)
        for (i in 1..50) assertEquals(0, f.advance(t + i * 16, page))
        assertEquals(0f, f.speed(t + 100, page))
    }

    @Test
    fun aNewHoldStartsSlowAgain() {
        val f = GuideFlight()
        f.start(0)
        f.advance(3_000, page)
        f.stop()
        f.start(5_000)
        assertEquals(0, f.advance(5_200, page))
        assertEquals(FlightCurve.SLOW_ROWS_PER_S, f.speed(5_350, page), 0.01f)
    }

    @Test
    fun aGuideShowingFewRowsStillFliesAtLeastAtReadingPace() {
        assertTrue(FlightCurve.rowsPerSecond(FlightCurve.FULL_MS, pageRows = 0) >= FlightCurve.SLOW_ROWS_PER_S)
    }
}
