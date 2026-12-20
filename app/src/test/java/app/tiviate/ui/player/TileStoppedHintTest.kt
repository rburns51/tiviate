package app.tiviate.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate TV (ui-fix): the stopped tile's hint fits every layout's pictures. Sizes in dp on a 960 x 540 dp TV screen. */
class TileStoppedHintTest {

    // 12 sp caption lines are about 16 dp tall.
    private val line = 16f

    private fun hint(widthDp: Float, heightDp: Float, firstLines: Int, holdWidthDp: Float = 170f) = stoppedHint(
        StoppedHintSize.room(heightDp), firstLines * line, firstLines, line, holdWidthDp <= StoppedHintSize.textWidth(widthDp),
    )

    @Test
    fun aQuarterOfTheScreenHasRoomForAll() {
        assertEquals(StoppedHint.FULL, hint(480f, 270f, firstLines = 1))
    }

    @Test
    fun aSmallPictureBesideABigOneStillHasRoomForAll() {
        // One big and three small: 240 x 180 dp. The first sentence takes two lines there.
        assertEquals(StoppedHint.FULL, hint(240f, 180f, firstLines = 2))
    }

    @Test
    fun aCornerPictureKeepsTheFirstSentenceOnly() {
        // Full screen with a corner picture: 240 x 135 dp.
        assertEquals(StoppedHint.TEXT_ONLY, hint(240f, 135f, firstLines = 2))
    }

    @Test
    fun aMiddleSizedPictureDropsTheSecondLine() {
        assertEquals(StoppedHint.NO_HOLD, hint(240f, 160f, firstLines = 2))
    }

    @Test
    fun theSmallestCornerPictureKeepsTheFirstSentenceOnly() {
        // Three in the corners: 224 x 126 dp.
        assertEquals(StoppedHint.TEXT_ONLY, hint(224f, 126f, firstLines = 2))
    }

    @Test
    fun aSecondLineTooWideForTheTileIsLeftOut() {
        assertEquals(StoppedHint.NO_HOLD, hint(200f, 400f, firstLines = 2, holdWidthDp = 180f))
    }

    @Test
    fun aFirstSentenceOnThreeLinesNeverGetsTheIcon() {
        assertEquals(StoppedHint.TEXT_ONLY, hint(150f, 400f, firstLines = 3))
    }

    @Test
    fun theRoomLeavesTheChannelNameClear() {
        assertEquals(126f - 60f, StoppedHintSize.room(126f), 0.01f)
        assertEquals(224f - 16f - 24f, StoppedHintSize.textWidth(224f), 0.01f)
    }
}
