package app.tiviate.ui.guide

import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate TV (ui-fix): quick presses keep the guide's highlight on screen; logos are warmed where the focus is heading. */
class GuidePressScrollTest {

    @Test
    fun aPressAtANormalPaceGlides() {
        assertEquals(160, PressScroll.glideMs(400, 160, focusInView = true))
        assertEquals(0, PressScroll.margin(400))
        // The first press of all (nothing before it).
        assertEquals(160, PressScroll.glideMs(Long.MAX_VALUE / 2, 160, focusInView = true))
    }

    @Test
    fun quickPressesJumpAndKeepARowOfMargin() {
        // 14 presses a second, as measured on the Google TV Streamer: 71 ms apart.
        assertEquals(0, PressScroll.glideMs(71, 160, focusInView = true))
        assertEquals(1, PressScroll.margin(71))
        assertEquals(0, PressScroll.glideMs(219, 160, focusInView = true))
        assertEquals(160, PressScroll.glideMs(220, 160, focusInView = true))
    }

    @Test
    fun aFocusAlreadyOffScreenNeverWaitsForAGlide() {
        assertEquals(0, PressScroll.glideMs(1_000, 160, focusInView = false))
    }

    @Test
    fun warmRowsAreNearestFirstAndMostlyAhead() {
        val rows = warmRows(row = 100, direction = 1, page = 3, count = 1_000)
        assertEquals(100, rows.first())
        assertEquals(listOf(100, 101, 99, 102, 98, 103, 97, 104, 105, 106), rows)
        val up = warmRows(row = 100, direction = -1, page = 3, count = 1_000)
        assertEquals(listOf(100, 99, 101, 98, 102, 97, 103, 96, 95, 94), up)
    }

    @Test
    fun warmRowsStayInsideTheList() {
        assertEquals(listOf(0, 1, 2), warmRows(row = 0, direction = -1, page = 2, count = 4).sorted())
        assertEquals(listOf(8, 9), warmRows(row = 9, direction = 1, page = 1, count = 10).sorted())
        assertEquals(emptyList<Int>(), warmRows(row = 5, direction = 1, page = 3, count = 0))
        assertEquals(emptyList<Int>(), warmRows(row = 12, direction = 1, page = 3, count = 10))
    }
}
