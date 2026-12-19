package app.tiviate.ui.guide

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** Discussion #78: the TV guide shows whole rows, never a last row cut in half. */
class WholeRowHeightTest {

    @Test
    fun fourAndAHalfRowsBecomeFiveSlightlyLowerOnes() {
        // 4.5 rows of 58 dp: five rows of 52.2 dp fit exactly.
        assertEquals(52.2f, wholeRowHeight(261.dp).value, 0.01f)
    }

    @Test
    fun aRowNeverGoesBelow48DpSoOneFewerTallerRowIsUsed() {
        // 2.07 rows: three would be 40 dp, so two rows of 60 dp.
        assertEquals(60f, wholeRowHeight(120.dp).value, 0.01f)
    }

    @Test
    fun anExactFitKeepsTheUsualHeight() {
        assertEquals(58f, wholeRowHeight((58 * 5).dp).value, 0.01f)
    }

    @Test
    fun biggerTextGetsTallerRows() {
        // Discussion #20 (Skmlog): the largest text, closer to TiviMate's, needs rows it fits in.
        app.tiviate.ui.theme.ThemeState.minimal = false // Classic's rows (Sedate TV starts in Minimalist)
        assertEquals(58f, guideRowHeight(app.tiviate.data.FontSize.SMALL.scale).value, 0.01f)
        assertEquals(58f, guideRowHeight(app.tiviate.data.FontSize.MEDIUM.scale).value, 0.01f)
        assertEquals(92.8f, guideRowHeight(app.tiviate.data.FontSize.LARGEST.scale).value, 0.01f)
    }

    @Test
    fun nothingMeasuredYetKeepsTheUsualHeight() {
        assertEquals(58f, wholeRowHeight(0.dp).value, 0.01f)
    }
}
