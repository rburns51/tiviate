package app.tiviate.ui.player

import app.tiviate.player.SeekInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Sedate TV (round 8): the Pause button shows time behind live only once the viewer paused or rewound. */
class SedateBarRound8Test {

    @Test
    fun aFreshChannelReadsJustPause() {
        // Live, never paused: the stream's own lag (here 19 s) is not "behind".
        val behind = SedateBar.behindMs(SeekInfo(positionMs = 281_000, durationMs = 300_000, live = true, rewound = false))
        assertEquals(0L, behind)
        assertNull(SedateBar.pauseValue(paused = false, archive = false, behindMs = behind, own = "−0:19"))
    }

    @Test
    fun afterAPauseItShowsTheTimeBehind() {
        val behind = SedateBar.behindMs(SeekInfo(positionMs = 280_000, durationMs = 300_000, live = true, rewound = true))
        assertEquals("0:20 behind", SedateBar.pauseValue(paused = false, archive = false, behindMs = behind, own = "−0:20"))
    }

    @Test
    fun backAtLiveItReadsJustPauseAgain() {
        // Back to Live (or another channel) clears the engine's mark, and with it the time.
        val behind = SedateBar.behindMs(SeekInfo(positionMs = 299_000, durationMs = 300_000, live = true, rewound = false))
        assertNull(SedateBar.pauseValue(paused = false, archive = false, behindMs = behind, own = "Live"))
    }

    @Test
    fun pausedOrInTheArchiveTheCardKeepsItsOwnWords() {
        assertEquals("Paused", SedateBar.pauseValue(paused = true, archive = false, behindMs = 20_000, own = "Paused"))
        assertEquals("Catch-up", SedateBar.pauseValue(paused = false, archive = true, behindMs = 0, own = "Catch-up"))
    }
}
