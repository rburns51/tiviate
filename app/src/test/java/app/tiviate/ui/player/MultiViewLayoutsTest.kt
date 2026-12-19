package app.tiviate.ui.player

import androidx.compose.ui.unit.IntRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV: multi-view layouts are data; their geometry and D-pad are worked out from the rectangles alone. */
class MultiViewLayoutsTest {
    private val all = MultiViewLayouts.ALL
    private val sizes = listOf(1920 to 1080, 1280 to 720, 1279 to 719, 3840 to 2160, 854 to 480)

    @Test
    fun twelveLayoutsFourEachForTwoThreeAndFourChannels() {
        assertEquals(12, all.size)
        assertEquals(12, all.map { it.id }.toSet().size)
        assertEquals(12, all.map { it.label }.toSet().size)
        assertEquals(listOf(2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4), all.map { it.count })
        assertEquals("at most four tiles", MAX_TILES, all.maxOf { it.count })
    }

    @Test(expected = IllegalArgumentException::class)
    fun fiveTilesAreRefused() {
        MultiViewLayout("five", "Five", List(5) { TileArea(it * 10, 0, it * 10 + 10, 10) })
    }

    @Test(expected = IllegalArgumentException::class)
    fun aTileOutsideTheScreenIsRefused() {
        TileArea(50, 0, 61, 10)
    }

    @Test
    fun everyTileIsInsideTheScreenAtAnySize() {
        for (l in all) for ((w, h) in sizes) for (i in 0 until l.count) {
            val r = l.place(i, w, h)
            assertTrue("${l.id} $i at ${w}x$h: $r", r.left >= 0 && r.top >= 0 && r.right <= w && r.bottom <= h && r.width > 0 && r.height > 0)
        }
    }

    @Test
    fun onlyPictureInPictureOverlapsAndThenOnlyOverTheFullPicture() {
        for (l in all) {
            val t = l.tiles
            if (!l.pip) {
                for (a in t.indices) for (b in t.indices) if (a < b) assertFalse("${l.id} $a/$b", t[a].overlaps(t[b]))
                for ((w, h) in sizes) {
                    val px = (0 until l.count).map { l.place(it, w, h) }
                    for (a in px.indices) for (b in px.indices) if (a < b) assertFalse("${l.id} $a/$b at ${w}x$h", px[a].overlaps(px[b]))
                }
            } else {
                assertEquals("${l.id}: the first tile fills the screen", TileArea(0, 0, 60, 60), t[0])
                for (i in 1 until t.size) assertTrue("${l.id} $i sits on the full picture", t[0].contains(t[i]))
                for (a in 1 until t.size) for (b in 1 until t.size) if (a < b) assertFalse("${l.id} corners $a/$b", t[a].overlaps(t[b]))
            }
        }
        assertEquals(listOf("pip_one", "pip_two", "pip_three"), all.filter { it.pip }.map { it.id })
    }

    @Test
    fun layoutsThatFillTheScreenLeaveNoGapAtOddSizes() {
        for (l in all.filter { !it.pip && it.tiles.sumOf { t -> t.area } == 60 * 60 }) for ((w, h) in sizes) {
            assertEquals("${l.id} ${w}x$h", w.toLong() * h, (0 until l.count).sumOf { l.place(it, w, h).let { r -> r.width.toLong() * r.height } })
        }
    }

    @Test
    fun theOlderThreeLayoutsAreDrawnAsBefore() {
        assertEquals(IntRect(960, 540, 1921, 1081), MultiViewLayouts.GRID.place(3, 1921, 1081))
        assertEquals(IntRect(0, 0, 1440, 1080), MultiViewLayouts.BIG_THREE_RIGHT.place(0, 1920, 1080))
        assertEquals(IntRect(1440, 360, 1920, 720), MultiViewLayouts.BIG_THREE_RIGHT.place(2, 1920, 1080))
        assertEquals(IntRect(960, 0, 1920, 1080), MultiViewLayouts.TWO.place(1, 1920, 1080))
    }

    @Test
    fun theSoundStartsOnTheFirstPictureAndOnlyBigFirstPicturesCanBeMadeMain() {
        for (l in all) assertEquals(l.id, 0, l.audio)
        assertEquals(
            listOf("big_small", "pip_one", "big_two_right", "big_two_below", "pip_two", "big3", "big_three_below", "pip_three"),
            all.filter { it.hasMain }.map { it.id },
        )
    }

    @Test
    fun everyTileHasANeighbourInEachDirectionOrStaysPut() {
        for (l in all) for (i in 0 until l.count) for (m in TileMove.entries) {
            val to = l.move(i, m)
            assertTrue("${l.id} $i $m -> $to", to in 0 until l.count)
        }
    }

    @Test
    fun everyTileCanBeReachedFromEveryOtherWithTheDpad() {
        for (l in all) for (start in 0 until l.count) {
            val seen = mutableSetOf(start)
            var edge = listOf(start)
            while (edge.isNotEmpty()) edge = edge.flatMap { i -> TileMove.entries.map { l.move(i, it) } }.filter { seen.add(it) }
            assertEquals("${l.id} from $start", (0 until l.count).toSet(), seen)
        }
    }

    @Test
    fun theDpadNeverGoesDiagonally() {
        val g = MultiViewLayouts.GRID
        assertEquals(1, g.move(0, TileMove.RIGHT))
        assertEquals(2, g.move(0, TileMove.DOWN))
        assertEquals("the edge stays put", 0, g.move(0, TileMove.LEFT))
        assertEquals(0, g.move(0, TileMove.UP))
        val big = MultiViewLayouts.BIG_THREE_RIGHT
        assertEquals("Right from the big one: the top small one", 1, big.move(0, TileMove.RIGHT))
        assertEquals(0, big.move(0, TileMove.UP))
        assertEquals(0, big.move(0, TileMove.DOWN))
        assertEquals(0, big.move(3, TileMove.LEFT))
    }

    @Test
    fun theNewLayoutsMoveAsTheyLook() {
        val row = MultiViewLayouts.THREE_ROW
        assertEquals(listOf(1, 2, 2), listOf(0, 1, 2).map { row.move(it, TileMove.RIGHT) })
        assertEquals(1, row.move(1, TileMove.UP))
        val stacked = MultiViewLayouts.STACKED
        assertEquals(1, stacked.move(0, TileMove.DOWN))
        assertEquals(0, stacked.move(1, TileMove.UP))
        assertEquals(1, stacked.move(1, TileMove.RIGHT))
        val below = MultiViewLayouts.BIG_THREE_BELOW
        assertEquals("Down from the big one: the first below", 1, below.move(0, TileMove.DOWN))
        assertEquals(0, below.move(3, TileMove.UP))
        assertEquals(3, below.move(2, TileMove.RIGHT))
        val twoRight = MultiViewLayouts.BIG_TWO_RIGHT
        assertEquals(1, twoRight.move(0, TileMove.RIGHT))
        assertEquals(2, twoRight.move(1, TileMove.DOWN))
        assertEquals(0, twoRight.move(2, TileMove.LEFT))
    }

    @Test
    fun cornerPicturesGoToEachOtherBeforeTheFullPicture() {
        val one = MultiViewLayouts.PIP_ONE
        assertEquals(1, one.move(0, TileMove.RIGHT))
        assertEquals(1, one.move(0, TileMove.DOWN))
        assertEquals(0, one.move(0, TileMove.LEFT))
        assertEquals(0, one.move(1, TileMove.UP))
        assertEquals(0, one.move(1, TileMove.LEFT))
        assertEquals(1, one.move(1, TileMove.RIGHT))
        val two = MultiViewLayouts.PIP_TWO
        assertEquals(2, two.move(1, TileMove.RIGHT))
        assertEquals(1, two.move(2, TileMove.LEFT))
        assertEquals(0, two.move(2, TileMove.UP))
        assertEquals(1, two.move(0, TileMove.LEFT))
        assertEquals(2, two.move(0, TileMove.RIGHT))
        val three = MultiViewLayouts.PIP_THREE
        assertEquals(1, three.move(0, TileMove.DOWN))
        assertEquals(listOf(2, 3), listOf(1, 2).map { three.move(it, TileMove.RIGHT) })
        assertEquals(0, three.move(2, TileMove.UP))
    }

    @Test
    fun theChosenLayoutIsRememberedAndOlderSettingsStillCount() {
        assertEquals(MultiViewLayouts.PIP_TWO, MultiViewLayouts.chosen("pip_two", big = true, two = true))
        assertEquals(MultiViewLayouts.TWO, MultiViewLayouts.chosen(null, big = true, two = true))
        assertEquals(MultiViewLayouts.BIG_THREE_RIGHT, MultiViewLayouts.chosen(null, big = true, two = false))
        assertEquals(MultiViewLayouts.GRID, MultiViewLayouts.chosen(null, big = false, two = false))
        assertEquals("a layout from a later version falls back", MultiViewLayouts.GRID, MultiViewLayouts.chosen("hexagon", big = false, two = false))
        assertNotNull(MultiViewLayouts.byId("big3"))
    }

    @Test
    fun settingsStepsThroughAllTwelveAndRoundAgain() {
        var l = all[0]
        val seen = mutableListOf<String>()
        repeat(12) { seen += l.id; l = MultiViewLayouts.after(l) }
        assertEquals(all.map { it.id }, seen)
        assertEquals(all[0], l)
    }
}
