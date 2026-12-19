package app.tiviate.ui.player

import androidx.compose.ui.unit.IntRect
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate TV: a layout change moves each picture from its old place to its new one, and ends exactly on the new layout. */
class MultiViewMotionTest {
    private val grid = TilePlacement(MultiViewLayouts.GRID, listOf(0, 1, 2, 3))
    private val big = TilePlacement(MultiViewLayouts.BIG_THREE_RIGHT, listOf(0, 1, 2, 3))

    @Test
    fun halfWayIsBetweenTheTwoPlaces() {
        assertEquals("at the start it is where it was", IntRect(0, 0, 1440, 1080), tileRectBetween(big, grid, 0, 1920, 1080, 0f))
        assertEquals(IntRect(0, 0, 1200, 810), tileRectBetween(grid, big, 0, 1920, 1080, 0.5f))
        assertEquals(IntRect(0, 0, 1440, 1080), tileRectBetween(grid, big, 0, 1920, 1080, 1f))
    }

    @Test
    fun theEndIsExactlyTheNewLayout() {
        for (from in MultiViewLayouts.ALL) for (to in MultiViewLayouts.ALL) for (tile in 0 until to.count) {
            val a = TilePlacement(from, listOf(0, 1, 2, 3))
            val b = TilePlacement(to, listOf(0, 1, 2, 3))
            assertEquals("${from.id} -> ${to.id} $tile", to.place(tile, 1279, 719), tileRectBetween(a, b, tile, 1279, 719, 1f))
        }
    }

    @Test
    fun aPictureTheOldLayoutDidNotHaveStartsAtItsNewPlace() {
        val two = TilePlacement(MultiViewLayouts.TWO, listOf(0, 1, 2, 3))
        assertEquals(MultiViewLayouts.GRID.place(3, 1920, 1080), tileRectBetween(two, grid, 3, 1920, 1080, 0f))
    }

    @Test
    fun makeMainPictureSlidesTheTwoPicturesPastEachOther() {
        val swapped = TilePlacement(MultiViewLayouts.BIG_THREE_RIGHT, multiViewSwap(listOf(0, 1, 2, 3), 2))
        // Tile 2 was the middle small one and is now the big one.
        assertEquals(MultiViewLayouts.BIG_THREE_RIGHT.place(2, 1920, 1080), tileRectBetween(big, swapped, 2, 1920, 1080, 0f))
        assertEquals(MultiViewLayouts.BIG_THREE_RIGHT.place(0, 1920, 1080), tileRectBetween(big, swapped, 2, 1920, 1080, 1f))
    }
}
