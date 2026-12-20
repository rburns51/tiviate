package app.tiviate.player

import app.tiviate.player.LiveCatchUp.Event
import app.tiviate.player.LiveCatchUp.OffsetKind
import app.tiviate.player.LiveCatchUp.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate live-speed (item 4): after a pause to load, live TV plays a little faster until it is back where it was. */
class LiveCatchUpTest {
    private var now = 0L
    private val c = LiveCatchUp()

    private fun sample(offset: Long?, playing: Boolean = true, buffering: Boolean = false, eligible: Boolean = true, kind: OffsetKind = OffsetKind.LIVE_EDGE, floor: Long = 0): LiveCatchUp.Step {
        now += 1_000
        return c.onSample(LiveCatchUp.Sample(now, eligible, playing, buffering, offset, kind, floor))
    }

    /** Plays steadily [behind] ms from live, then pauses to load for [stallS] seconds. */
    private fun steadyThenStall(behind: Long, stallS: Int) {
        repeat(3) { assertNull(sample(behind).speed) }
        repeat(stallS) { assertNull(sample(behind + 1_000L * it, playing = false, buffering = true).speed) }
    }

    /** Plays on at whatever speed was asked, the distance shrinking by (speed - 1) a second; the steps until 1x. */
    private fun runUntilOne(startOffset: Long, maxSteps: Int = 400): List<LiveCatchUp.Step> {
        var offset = startOffset
        var speed = c.currentSpeed
        val steps = ArrayList<LiveCatchUp.Step>()
        repeat(maxSteps) {
            offset -= ((speed - 1f) * 1_000).toLong()
            val s = sample(offset)
            steps += s
            s.speed?.let { speed = it }
            if (s.event is Event.Ended) return steps
        }
        return steps
    }

    @Test
    fun noPauseNoCatchUp() {
        repeat(30) { assertNull(sample(3_000).speed) }
        assertEquals(1f, c.currentSpeed)
    }

    @Test
    fun afterAPauseItEasesInPlaysFasterAndEasesBackToExactlyOne() {
        steadyThenStall(behind = 3_000, stallS = 4)
        val start = sample(7_000) // plays again 4 s further behind
        assertEquals(Event.Started(4_000, LiveCatchUp.GENTLE, OffsetKind.LIVE_EDGE), start.event)
        assertEquals(1.01f, start.speed)
        val steps = runUntilOne(7_000)
        val speeds = steps.mapNotNull { it.speed }
        assertEquals("eases in by 0.01 a second", listOf(1.02f, 1.03f), speeds.take(2))
        assertTrue("never above 1.03 for a small lag", speeds.all { it <= 1.03f })
        assertEquals("the last step is exactly 1", 1f, speeds.last())
        assertEquals(listOf(1.02f, 1.01f, 1f), speeds.takeLast(3))
        val end = steps.last().event as Event.Ended
        assertEquals(Reason.CAUGHT_UP, end.reason)
        assertTrue("about 4 s made up at 3 %: two minutes or so, not the cap", end.afterMs in 100_000..170_000)
    }

    @Test
    fun farBehindItGoesAtFivePercent() {
        steadyThenStall(behind = 2_000, stallS = 8)
        val start = sample(10_000)
        assertEquals(LiveCatchUp.FAST, (start.event as Event.Started).speed)
        val speeds = runUntilOne(10_000).mapNotNull { it.speed }
        assertEquals(1.05f, speeds.max())
        assertEquals(1f, speeds.last())
    }

    @Test
    fun aSmallLagOrAHugeOneIsLeftAlone() {
        steadyThenStall(behind = 3_000, stallS = 2)
        assertNull("0.8 s behind: not worth it", sample(3_800).event)
        repeat(5) { assertNull(sample(3_800).speed) }
        steadyThenStall(behind = 3_800, stallS = 2)
        assertNull("80 s behind is the stream's clock jumping, not a pause", sample(83_800).event)
        assertEquals(1f, c.currentSpeed)
    }

    @Test
    fun pausingOrGoingBackStopsItAtOnce() {
        steadyThenStall(behind = 3_000, stallS = 4)
        sample(7_000)
        sample(6_990)
        val stop = sample(6_970, eligible = false) // the viewer paused, rewound, or passthrough sound came on
        assertEquals(1f, stop.speed)
        assertEquals(Reason.NOT_ELIGIBLE, (stop.event as Event.Ended).reason)
        repeat(10) { assertNull("not again by itself", sample(9_000, eligible = false).speed) }
    }

    @Test
    fun anotherPauseToLoadDropsTo1xAndAimsForTheFirstDistanceAfterwards() {
        steadyThenStall(behind = 3_000, stallS = 4)
        sample(7_000)
        sample(6_990)
        val stall = sample(6_990, playing = false, buffering = true)
        assertEquals(1f, stall.speed)
        assertEquals(Reason.STALLED, (stall.event as Event.Ended).reason)
        sample(8_000, playing = false, buffering = true)
        val again = sample(9_000)
        assertEquals("measured from the distance before the first pause", 6_000L, (again.event as Event.Started).lagMs)
    }

    @Test
    fun aJumpOfTheStreamsClockIsNotChased() {
        steadyThenStall(behind = 3_000, stallS = 4)
        sample(7_000)
        sample(6_990)
        val jump = sample(40_000) // timestamps jumped (or wrapped): the target moved
        assertEquals(1f, jump.speed)
        assertEquals(Reason.CLOCK_JUMPED, (jump.event as Event.Ended).reason)
        repeat(5) { assertNull(sample(40_000).speed) }
    }

    @Test
    fun aDistanceThatKeepsGrowingIsNotChased() {
        steadyThenStall(behind = 3_000, stallS = 4)
        sample(7_000)
        sample(7_700)
        sample(8_400)
        val step = sample(9_100)
        assertEquals(Reason.NOT_GAINING, (step.event as Event.Ended).reason)
        assertEquals(1f, step.speed)
    }

    @Test
    fun itGivesUpAfterThreeMinutesAndEasesOut() {
        steadyThenStall(behind = 2_000, stallS = 30) // 30 s behind: more than three minutes at 5 % can make up
        sample(32_000)
        val steps = runUntilOne(32_000)
        val end = steps.last().event as Event.Ended
        assertEquals(Reason.TOO_LONG, end.reason)
        assertTrue(end.afterMs in LiveCatchUp.MAX_MS..LiveCatchUp.MAX_MS + 10_000)
        assertTrue("it says how much is left", (end.leftMs ?: 0) > 15_000)
        assertEquals(1f, steps.last().speed)
    }

    @Test
    fun noMeasureNoCatchUp() {
        steadyThenStall(behind = 3_000, stallS = 4)
        sample(7_000)
        val lost = sample(null)
        assertEquals(1f, lost.speed)
        assertEquals(Reason.NO_LIVE_EDGE, (lost.event as Event.Ended).reason)
        // A stream that never told its distance never starts.
        val other = LiveCatchUp()
        repeat(3) { now += 1_000; other.onSample(LiveCatchUp.Sample(now, true, true, false, null)) }
        repeat(3) { now += 1_000; other.onSample(LiveCatchUp.Sample(now, true, false, true, null)) }
        now += 1_000
        assertNull(other.onSample(LiveCatchUp.Sample(now, true, true, false, 9_000)).event)
    }

    @Test
    fun withPlainMpegTsItNeverEatsIntoTheResumeAmount() {
        // Measured by the media in hand: 2 s before the pause, 8 s after (the server sent what it held back).
        repeat(3) { sample(2_000, kind = OffsetKind.BUFFER, floor = 3_000) }
        repeat(3) { sample(0, playing = false, buffering = true, kind = OffsetKind.BUFFER, floor = 3_000) }
        val start = sample(8_000, kind = OffsetKind.BUFFER, floor = 3_000)
        assertEquals("aims for the 3 s resume amount, not the 2 s before", 5_000L, (start.event as Event.Started).lagMs)
        // Without a backlog it came back at the resume amount: nothing to make up.
        val d = LiveCatchUp()
        repeat(3) { now += 1_000; d.onSample(LiveCatchUp.Sample(now, true, true, false, 1_500, OffsetKind.BUFFER, 3_000)) }
        repeat(3) { now += 1_000; d.onSample(LiveCatchUp.Sample(now, true, false, true, 0, OffsetKind.BUFFER, 3_000)) }
        now += 1_000
        assertNull(d.onSample(LiveCatchUp.Sample(now, true, true, false, 3_200, OffsetKind.BUFFER, 3_000)).event)
    }

    @Test
    fun aNewItemResetsTheSpeed() {
        steadyThenStall(behind = 3_000, stallS = 4)
        sample(7_000)
        assertEquals(1f, c.reset().speed)
        assertNull("already 1: nothing to set", c.reset().speed)
        repeat(5) { assertNull(sample(9_000).speed) }
    }

    @Test
    fun theLogLinesArePlainSentences() {
        assertEquals("Live catch-up: 4.0 s further behind live after a pause to load, playing at 1.03x (measured by live edge)",
            LiveCatchUp.describe(Event.Started(4_000, 1.03f, OffsetKind.LIVE_EDGE)))
        assertEquals("Live catch-up ended after 130 s (caught up), back to 1x", LiveCatchUp.describe(Event.Ended(Reason.CAUGHT_UP, 130_000, null)))
        assertTrue(LiveCatchUp.describe(Event.Ended(Reason.TOO_LONG, 180_000, 12_000)).endsWith(", 12.0 s still behind, back to 1x"))
    }
}
