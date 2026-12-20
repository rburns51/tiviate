package app.tiviate.data

import app.tiviate.ui.player.SedateBar
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate TV (round 8): "Close the channel list and options after" starts at 15 s, and the bar and the list obey it alike. */
class PanelTimeoutTest {

    @Test
    fun sedateChoicesStartAtFifteenSecondsAndKeepNever() {
        assertEquals(listOf(15, 20, 30, 0), PanelTimeout.choices(sedate = true))
        assertEquals(15, PanelTimeout.default(sedate = true))
        // OK steps through them and goes round.
        assertEquals(20, PanelTimeout.next(15, sedate = true))
        assertEquals(30, PanelTimeout.next(20, sedate = true))
        assertEquals(0, PanelTimeout.next(30, sedate = true))
        assertEquals(15, PanelTimeout.next(0, sedate = true))
    }

    @Test
    fun aShorterStoredValueIsReadAndShownAsFifteen() {
        assertEquals(15, PanelTimeout.shown(10, sedate = true))
        assertEquals(15, PanelTimeout.shown(1, sedate = true))
        assertEquals(0, PanelTimeout.shown(0, sedate = true))
        assertEquals(20, PanelTimeout.shown(20, sedate = true))
        // From the stored 10 the next choice is the one after 15.
        assertEquals(20, PanelTimeout.next(10, sedate = true))
    }

    @Test
    fun otherBuildsKeepTheirChoices() {
        assertEquals(listOf(0, 10, 20, 30), PanelTimeout.choices(sedate = false))
        assertEquals(10, PanelTimeout.default(sedate = false))
        assertEquals(10, PanelTimeout.shown(10, sedate = false))
        assertEquals(20, PanelTimeout.next(10, sedate = false))
    }

    @Test
    fun theBarWaitsExactlyTheChosenTime() {
        // Round 6 kept the bar up at least 15 s whatever the setting said; now the setting itself starts at 15 s.
        assertEquals(15_000L, SedateBar.hideMs(15))
        assertEquals(20_000L, SedateBar.hideMs(20))
        assertEquals(30_000L, SedateBar.hideMs(30))
        assertEquals(15_000L, SedateBar.hideMs(10))
    }
}
