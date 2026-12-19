package app.tiviate.ui.player

import androidx.compose.ui.unit.IntRect
import org.junit.Assert.assertEquals
import org.junit.Test

/** Multi-view moves pictures, not players: which tile sits where, and where each position is drawn. */
class MultiViewPlaceTest {

    @Test
    fun makeMainPictureSwapsTheTwoPositionsOnly() {
        assertEquals(listOf(2, 1, 0, 3), multiViewSwap(listOf(0, 1, 2, 3), 2))
        assertEquals("and back again", listOf(0, 1, 2, 3), multiViewSwap(multiViewSwap(listOf(0, 1, 2, 3), 2), 2))
        assertEquals(listOf(0, 2, 3, 1), multiViewSwap(listOf(1, 2, 3, 0), 3))
    }

    @Test
    fun twoSideBySideShowsTwoTheOthersFour() {
        assertEquals(4, multiViewShown(MultiLayout.GRID))
        assertEquals(4, multiViewShown(MultiLayout.BIG))
        assertEquals(2, multiViewShown(MultiLayout.TWO))
    }

    @Test
    fun theGridIsFourQuarters() {
        val at = (0 until 4).map { multiViewPlace(MultiLayout.GRID, it, 1921, 1081) }
        assertEquals(IntRect(0, 0, 960, 540), at[0])
        assertEquals(IntRect(960, 0, 1921, 540), at[1])
        assertEquals(IntRect(0, 540, 960, 1081), at[2])
        assertEquals(IntRect(960, 540, 1921, 1081), at[3])
    }

    @Test
    fun oneBigOnTheLeftAndThreeSmallDownTheRight() {
        val at = (0 until 4).map { multiViewPlace(MultiLayout.BIG, it, 1920, 1080) }
        assertEquals(IntRect(0, 0, 1440, 1080), at[0])
        assertEquals(IntRect(1440, 0, 1920, 360), at[1])
        assertEquals(IntRect(1440, 360, 1920, 720), at[2])
        assertEquals(IntRect(1440, 720, 1920, 1080), at[3])
    }

    @Test
    fun twoHalves() {
        assertEquals(IntRect(0, 0, 960, 1080), multiViewPlace(MultiLayout.TWO, 0, 1920, 1080))
        assertEquals(IntRect(960, 0, 1920, 1080), multiViewPlace(MultiLayout.TWO, 1, 1920, 1080))
    }

    @Test
    fun theScreenIsCoveredWithoutGapsOrOverlap() {
        for (layout in MultiLayout.values()) {
            val at = (0 until multiViewShown(layout)).map { multiViewPlace(layout, it, 1279, 719) }
            assertEquals(layout.name, 1279L * 719, at.sumOf { it.width.toLong() * it.height })
            for (a in at.indices) for (b in at.indices) if (a < b) assertEquals("$layout $a/$b", false, at[a].overlaps(at[b]))
        }
    }
}
