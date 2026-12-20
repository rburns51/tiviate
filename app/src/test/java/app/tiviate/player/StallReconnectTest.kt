package app.tiviate.player

import app.tiviate.player.StallReconnect.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate reddit-fixes (report A): the decisions behind "Reconnect a stalled channel after". */
class StallReconnectTest {
    /** A player fed one sample a second: [frames] go up while the picture moves. */
    private class Feed(val policy: StallReconnect = StallReconnect(), var base: Long? = 10_000L) {
        var now = 0L
        var frames = 0L
        var position = 0L
        val decisions = ArrayList<Pair<Long, Decision>>()

        fun tick(moving: Boolean, buffering: Boolean = !moving, eligible: Boolean = true, resumable: Boolean = false, countFrames: Boolean = true, allowResume: Boolean = base != null): Decision {
            now += 1_000
            if (moving) { frames += 25; position += 1_000 }
            val d = policy.onSample(base, StallReconnect.Sample(now, eligible, frames.takeIf { countFrames }, position, buffering, resumable), allowResume)
            if (d != Decision.None) decisions += now to d
            return d
        }

        fun play(seconds: Int) = repeat(seconds) { tick(moving = true) }
        fun stall(seconds: Int, buffering: Boolean = true) = repeat(seconds) { tick(moving = false, buffering = buffering) }
        fun reconnects() = decisions.count { it.second is Decision.Reconnect }
    }

    @Test
    fun aStartThatShowedNoFrameYetKeepsItsOwnTimeout() {
        val f = Feed()
        f.stall(40) // never a frame since the start: the start's own rules decide
        assertTrue(f.decisions.isEmpty())
        assertFalse(f.policy.armed)
    }

    @Test
    fun reconnectsOnceThePictureStoodStillForTheChosenWait() {
        val f = Feed(base = 10_000)
        f.play(5)
        f.stall(9)
        assertEquals(0, f.reconnects())
        val d = f.tick(moving = false) as Decision.Reconnect
        assertEquals(10_000L, d.stalledMs)
        assertEquals(10_000L, d.waitMs)
        assertEquals(1, d.inARow)
        assertEquals("loading", d.reason)
        // Counting starts again from the reconnect's first frame: nothing more while it shows none.
        f.stall(30)
        assertEquals(1, f.reconnects())
    }

    @Test
    fun aFrozenPictureCountsLikeLoading() {
        val f = Feed(base = 5_000)
        f.play(3)
        f.stall(5, buffering = false)
        assertEquals("frozen picture", (f.decisions.single().second as Decision.Reconnect).reason)
    }

    @Test
    fun pauseRewindOrBackgroundNeverCountAndCountingStartsAgainAfter() {
        val f = Feed(base = 10_000)
        f.play(3)
        f.stall(8)
        repeat(60) { f.tick(moving = false, eligible = false) } // a deliberate pause, a rewind, the app hidden
        assertTrue(f.decisions.isEmpty())
        f.stall(10) // the first eligible sample starts the count again (from 0)
        assertEquals(0, f.reconnects())
        f.stall(1)
        assertEquals(1, f.reconnects())
    }

    @Test
    fun carriesOnInPlaceFirstWhenItCostsNoTime() {
        val f = Feed(base = 10_000)
        f.play(3)
        repeat(10) { f.tick(moving = false, resumable = true) }
        assertEquals(Decision.ResumeInPlace, f.decisions[0].second)
        assertEquals(8_000L, f.decisions[0].first) // 5 s after the last frame (at 3 s)
        assertTrue(f.decisions[1].second is Decision.Reconnect) // still at 10 s: the attempt did not delay it
        assertEquals(13_000L, f.decisions[1].first)
    }

    @Test
    fun aShortWaitTriesInPlaceHalfWay() {
        val f = Feed(base = 5_000)
        f.play(2)
        repeat(5) { f.tick(moving = false, resumable = true) }
        assertEquals(listOf(Decision.ResumeInPlace::class, Decision.Reconnect::class), f.decisions.map { it.second::class })
        assertEquals(5_000L, f.decisions[0].first) // 2.5 s after the last frame, at the next sample
        assertEquals(7_000L, f.decisions[1].first)
    }

    @Test
    fun backsOffAfterThreeReconnectsThenShowsTheErrorCard() {
        val f = Feed(base = 5_000)
        val waits = ArrayList<Long>()
        repeat(8) {
            f.play(2) // the picture comes back for a moment each time, never 30 s of clean play
            val before = f.decisions.size
            while (f.decisions.size == before) f.tick(moving = false)
            when (val d = f.decisions.last().second) {
                is Decision.Reconnect -> waits += d.waitMs
                is Decision.GiveUp -> waits += -1
                else -> error("unexpected $d")
            }
            if (waits.last() == -1L) return@repeat
        }
        assertEquals(listOf(5_000L, 5_000L, 5_000L, 10_000L, 20_000L, 40_000L, 60_000L, -1L), waits.take(8))
    }

    @Test
    fun thirtySecondsBacksOffToOneMinuteThenGivesUp() {
        val p = StallReconnect()
        assertEquals(30_000L, p.waitFor(30_000))
        val f = Feed(p, base = 30_000)
        val seen = ArrayList<Decision>()
        while (seen.size < 5) {
            f.play(2)
            val before = f.decisions.size
            while (f.decisions.size == before) f.tick(moving = false)
            seen += f.decisions.last().second
        }
        assertEquals(listOf(30_000L, 30_000L, 30_000L, 60_000L), seen.take(4).map { (it as Decision.Reconnect).waitMs })
        assertTrue(seen[4] is Decision.GiveUp)
    }

    @Test
    fun thirtySecondsOfCleanPlayStartsTheBackOffOver() {
        val f = Feed(base = 5_000)
        repeat(4) { f.play(2); f.stall(30) }
        assertEquals(10_000L, (f.decisions.last().second as Decision.Reconnect).waitMs)
        f.play(31)
        f.stall(5)
        val d = f.decisions.last().second as Decision.Reconnect
        assertEquals(5_000L, d.waitMs)
        assertEquals(1, d.inARow)
    }

    @Test
    fun loadingWhileFramesStillCountIsNotCleanPlay() {
        val f = Feed(base = 5_000)
        repeat(4) { f.play(2); f.stall(30) }
        repeat(40) { f.tick(moving = true, buffering = true) } // moving but loading on and off: not clean
        f.stall(10)
        assertEquals(20_000L.coerceAtMost(f.policy.waitFor(5_000)), f.policy.waitFor(5_000))
        assertTrue(f.policy.inARow >= 4)
    }

    @Test
    fun automaticAndOffNeverReconnectButMayCarryOnInPlace() {
        val off = Feed(base = null)
        off.play(3)
        repeat(120) { off.tick(moving = false, resumable = true, allowResume = true) }
        assertEquals(listOf(Decision.ResumeInPlace), off.decisions.map { it.second })
        val auto = Feed(base = null)
        auto.play(3)
        repeat(120) { auto.tick(moving = false, resumable = true, allowResume = false) }
        assertTrue(auto.decisions.isEmpty())
    }

    @Test
    fun withoutCountableFramesThePositionMovingCounts() {
        val f = Feed(base = 10_000)
        repeat(5) { f.tick(moving = true, countFrames = false) } // radio, or tunnelled video
        assertTrue(f.policy.armed)
        repeat(10) { f.tick(moving = false, countFrames = false) }
        assertEquals(1, f.reconnects())
    }

    @Test
    fun aNewStartWaitsForItsFirstFrameAndKeepsTheBackOff() {
        val f = Feed(base = 5_000)
        repeat(3) { f.play(2); f.stall(5) }
        assertEquals(3, f.policy.inARow)
        f.policy.onStarted()
        assertFalse(f.policy.armed)
        assertEquals(3, f.policy.inARow)
        f.policy.reset()
        assertEquals(0, f.policy.inARow)
    }

    @Test
    fun theLogLineSaysWhyAndTheWaitUsed() {
        val line = StallReconnect.describe(Decision.Reconnect(12_000, 10_000, 4, "loading"), 5_000)
        assertTrue(line, line.contains("no new picture for 12 s (loading)"))
        assertTrue(line, line.contains("waited 10 s (setting 5 s)"))
        assertTrue(line, line.contains("reconnect 4 in a row"))
        assertFalse(line.contains("—"))
    }
}
