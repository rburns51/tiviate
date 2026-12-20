package app.tiviate.ui.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV: which guide rows load, in what order, what is dropped, and what a row shows while it waits. */
class GuideLoadingTest {

    private val hour = 3_600_000L

    // --- The rows to load -------------------------------------------------------------------------------------------

    @Test
    fun theRowsOnScreenComeFirstThenAPageAheadThenALittleBehind() {
        assertEquals(listOf(10, 11, 12, 13, 14, 15, 16, 9, 8), loadRows(10, 3, 100, direction = 1, ahead = 4, behind = 2, flyingFast = false))
    }

    @Test
    fun goingUpLooksAheadAbove() {
        assertEquals(listOf(10, 11, 12, 9, 8, 7, 6, 13, 14), loadRows(10, 3, 100, direction = -1, ahead = 4, behind = 2, flyingFast = false))
    }

    @Test
    fun flyingFastLoadsNothingUntilTheHoldSlowsOrLetsGo() {
        assertEquals(emptyList<Int>(), loadRows(10, 3, 100, direction = 1, ahead = 4, behind = 2, flyingFast = true))
    }

    @Test
    fun theEndsOfTheListAreRespected() {
        assertEquals(listOf(0, 1, 2, 3, 4), loadRows(0, 3, 5, direction = 1, ahead = 4, behind = 2, flyingFast = false))
        assertEquals(listOf(3, 4, 2, 1, 0), loadRows(3, 3, 5, direction = -1, ahead = 4, behind = 2, flyingFast = false))
        assertEquals(emptyList<Int>(), loadRows(0, 3, 0, direction = 1, ahead = 4, behind = 2, flyingFast = false))
    }

    // --- The queue --------------------------------------------------------------------------------------------------

    @Test
    fun manyRowsLoadInOneQueryWithAMarginOfTime() {
        val q = GuideLoadQueue()
        q.want(listOf("a", "b", "c"), 10 * hour, 12 * hour)
        val b = q.next()!!
        assertEquals(listOf("a", "b", "c"), b.refs)
        assertEquals(8 * hour, b.fromMs)
        assertEquals(16 * hour, b.toMs)
        assertNull("nothing else to do", q.next())
        q.done(b)
        assertTrue(q.isCovered("b", 10 * hour, 12 * hour))
    }

    @Test
    fun loadedRowsAreNotQueriedAgainWhileTheirTimeIsCovered() {
        val q = GuideLoadQueue()
        q.want(listOf("a", "b"), 10 * hour, 12 * hour)
        q.done(q.next()!!)
        q.want(listOf("a", "b", "c"), 11 * hour, 13 * hour) // moved one row and an hour: only c is new
        assertEquals(listOf("c"), q.next()!!.refs)
        q.want(listOf("a"), 15 * hour, 17 * hour) // scrolled past the margin: a again
        assertEquals(listOf("a"), q.next()!!.refs)
    }

    @Test
    fun rowsOnTheirWayAreNotAskedForTwice() {
        val q = GuideLoadQueue()
        q.want(listOf("a", "b"), 10 * hour, 12 * hour)
        q.next()!!
        q.want(listOf("a", "b", "c"), 10 * hour, 12 * hour)
        assertEquals(listOf("c"), q.next()!!.refs)
    }

    @Test
    fun rowsThatFlewPastBeforeTheirTurnAreNeverQueried() {
        val q = GuideLoadQueue()
        q.want(listOf("r1", "r2", "r3"), 10 * hour, 12 * hour)
        val first = q.next()!! // running
        q.want(listOf("r4", "r5", "r6"), 10 * hour, 12 * hour) // flew on
        q.want(listOf("r7", "r8", "r9"), 10 * hour, 12 * hour) // and on, before the first query came back
        q.done(first)
        assertEquals(listOf("r7", "r8", "r9"), q.next()!!.refs)
        assertNull(q.next())
        assertFalse(q.isCovered("r5", 10 * hour, 12 * hour))
    }

    @Test
    fun rowsAheadLoadAPageAtATimeNotOneAPress() {
        val q = GuideLoadQueue()
        val rows = (0 until 40).map { "r$it" }
        // 5 rows on screen, 10 ahead: the first press loads them all.
        q.want(rows.subList(0, 15), 10 * hour, 12 * hour, urgent = 5, minBatch = 5)
        q.done(q.next()!!)
        // Each press moves one row: the screen stays loaded and fewer than 5 rows ahead are missing, so nothing is queried.
        for (press in 1..4) {
            q.want(rows.subList(press, press + 15), 10 * hour, 12 * hour, urgent = 5, minBatch = 5)
            assertNull("press $press", q.next())
        }
        // The fifth press leaves 5 rows ahead missing: one query loads them together.
        q.want(rows.subList(5, 20), 10 * hour, 12 * hour, urgent = 5, minBatch = 5)
        assertEquals(rows.subList(15, 20), q.next()!!.refs)
    }

    @Test
    fun aMissingRowOnScreenLoadsAtOnce() {
        val q = GuideLoadQueue()
        q.want(listOf("a", "b", "c", "d"), 10 * hour, 12 * hour, urgent = 2, minBatch = 3)
        assertEquals(listOf("a", "b", "c", "d"), q.next()!!.refs)
        q.want(listOf("x", "a", "b"), 10 * hour, 12 * hour, urgent = 1, minBatch = 3) // the top row on screen is new
        assertEquals(listOf("x"), q.next()!!.refs)
    }

    @Test
    fun aLongWindowIsSplitIntoBatches() {
        val q = GuideLoadQueue(maxBatch = 2)
        q.want(listOf("a", "b", "c"), 10 * hour, 12 * hour)
        assertEquals(listOf("a", "b"), q.next()!!.refs)
        assertEquals(listOf("c"), q.next()!!.refs)
        assertNull(q.next())
    }

    @Test
    fun aFailedQueryCanBeTriedAgain() {
        val q = GuideLoadQueue()
        q.want(listOf("a"), 10 * hour, 12 * hour)
        q.failed(q.next()!!)
        q.want(listOf("a"), 10 * hour, 12 * hour)
        assertEquals(listOf("a"), q.next()!!.refs)
    }

    @Test
    fun memoryStaysBoundedAndTheRowsOnScreenAreKept() {
        val q = GuideLoadQueue(capacity = 4)
        for (i in 0 until 10 step 2) {
            q.want(listOf("r$i", "r${i + 1}"), 10 * hour, 12 * hour)
            q.done(q.next()!!)
        }
        assertEquals(4, q.size)
        assertTrue(q.isCovered("r8", 10 * hour, 12 * hour))
        assertTrue(q.isCovered("r9", 10 * hour, 12 * hour))
        assertFalse("the oldest went first", q.isCovered("r0", 10 * hour, 12 * hour))
    }

    @Test
    fun theDroppedRowsAreReportedSoTheyCanBeCleared() {
        val q = GuideLoadQueue(capacity = 2)
        q.want(listOf("a", "b"), 10 * hour, 12 * hour)
        q.done(q.next()!!)
        q.want(listOf("c"), 10 * hour, 12 * hour)
        assertEquals(listOf("a"), q.done(q.next()!!))
    }

    @Test
    fun aRowWantedAgainIsKeptOverOlderOnes() {
        val q = GuideLoadQueue(capacity = 2)
        q.want(listOf("a", "b"), 10 * hour, 12 * hour)
        q.done(q.next()!!)
        q.want(listOf("a"), 10 * hour, 12 * hour) // back on screen
        q.want(listOf("c"), 10 * hour, 12 * hour)
        assertEquals(listOf("b"), q.done(q.next()!!))
    }

    @Test
    fun aRefreshReloadsEveryLoadedRowByItsOwnTime() {
        val q = GuideLoadQueue()
        q.want(listOf("a", "b"), 10 * hour, 12 * hour)
        q.done(q.next()!!)
        q.want(listOf("c"), 20 * hour, 22 * hour)
        q.done(q.next()!!)
        assertEquals(mapOf((8 * hour to 16 * hour) to listOf("a", "b"), (18 * hour to 26 * hour) to listOf("c")), q.loadedByRange())
    }

    // --- What a row shows -------------------------------------------------------------------------------------------

    @Test
    fun aRowStillLoadingNeverSaysNoInformation() {
        assertEquals(StripLook.LOADING, stripLook(channelKnown = true, loaded = false, inView = false, archive = false, onNow = true))
        assertEquals(StripLook.LOADING, stripLook(channelKnown = false, loaded = true, inView = false, archive = false, onNow = true))
    }

    @Test
    fun noGuideOnlyOnceTheRowIsKnownToHaveNothing() {
        assertEquals(StripLook.NO_GUIDE, stripLook(channelKnown = true, loaded = true, inView = false, archive = false, onNow = true))
    }

    @Test
    fun anArchiveOrTheFocusOffInTimeKeepsTheSlots() {
        assertEquals(StripLook.PROGRAMMES, stripLook(channelKnown = true, loaded = true, inView = false, archive = true, onNow = true))
        assertEquals(StripLook.PROGRAMMES, stripLook(channelKnown = true, loaded = true, inView = false, archive = false, onNow = false))
        assertEquals(StripLook.PROGRAMMES, stripLook(channelKnown = true, loaded = true, inView = true, archive = false, onNow = true))
    }

    @Test
    fun placeholderBlocksFillTheStripWithNoSlivers() {
        for (seed in 0L..500L) {
            val blocks = placeholderBlocks(seed)
            assertEquals(0f, blocks.first().first, 1e-6f)
            var end = 0f
            for ((start, width) in blocks) {
                assertEquals("seed $seed: blocks touch", end, start, 1e-4f)
                assertTrue("seed $seed: width $width", width >= 0.16f - 1e-4f)
                end = start + width
            }
            assertEquals(1f, end, 1e-4f)
        }
    }

    @Test
    fun aRowKeepsTheSamePlaceholderWhileItWaits() {
        assertEquals(placeholderBlocks(42), placeholderBlocks(42))
        assertTrue((0L..20L).map { placeholderBlocks(it) }.toSet().size > 10)
    }
}
