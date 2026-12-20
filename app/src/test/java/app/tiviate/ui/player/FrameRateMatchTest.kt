package app.tiviate.ui.player

import app.tiviate.data.RefreshRateMatch
import app.tiviate.ui.player.FrameRateMatch.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate live-speed (item 5): which display mode a channel's frame rate asks for. */
class FrameRateMatchTest {
    private fun mode(id: Int, hz: Float, w: Int = 3840, h: Int = 2160) = DisplayModeInfo(id, w, h, hz)
    private val tv = listOf(mode(1, 60f), mode(2, 59.94f), mode(3, 50f), mode(4, 24f), mode(5, 23.976f), mode(6, 30f), mode(7, 25f), mode(8, 60f, 1920, 1080), mode(9, 50f, 1920, 1080))
    private val at60 = tv[0]

    @Test
    fun measuredRatesAreReadAsTheStandardOnes() {
        assertEquals(25f, FrameRateMatch.standardRate(25.03f))
        assertEquals(59.94f, FrameRateMatch.standardRate(59.9f))
        assertEquals(23.976f, FrameRateMatch.standardRate(23.98f))
        assertEquals(24f, FrameRateMatch.standardRate(24f))
        assertNull("15 fps is none of them", FrameRateMatch.standardRate(15f))
        assertNull(FrameRateMatch.standardRate(null))
        assertNull(FrameRateMatch.standardRate(0f))
    }

    @Test
    fun aScreenAlreadyAtAMultipleIsLeftAlone() {
        assertNull("30 fps on 60 Hz", FrameRateMatch.pick(tv, at60, 30f))
        assertNull("59.94 on 60 Hz", FrameRateMatch.pick(tv, at60, 59.94f))
        assertNull("29.97 on 60 Hz", FrameRateMatch.pick(tv, at60, 29.97f))
        assertNull("25 on 50 Hz", FrameRateMatch.pick(tv, tv[2], 25f))
        assertTrue(FrameRateMatch.suits(24f, 23.976f))
        assertFalse(FrameRateMatch.suits(60f, 25f))
        assertFalse(FrameRateMatch.suits(60f, 24f))
    }

    @Test
    fun eachFamilyGetsItsModeAtTheSameResolution() {
        assertEquals("25 fps: 50 Hz, the higher of 25 and 50", 3, FrameRateMatch.pick(tv, at60, 25f)?.id)
        assertEquals("50 fps", 3, FrameRateMatch.pick(tv, at60, 50f)?.id)
        assertEquals("23.976: its exact mode before 24 Hz", 5, FrameRateMatch.pick(tv, at60, 23.976f)?.id)
        assertEquals("24", 4, FrameRateMatch.pick(tv, at60, 24f)?.id)
        assertEquals("30 fps from 50 Hz: 60, not 30", 1, FrameRateMatch.pick(tv, tv[2], 30f)?.id)
        assertEquals("1080p screen: its own 50 Hz mode", 9, FrameRateMatch.pick(tv, tv[7], 25f)?.id)
        val with120 = tv + mode(10, 120f)
        assertEquals("24 fps: 120 Hz is a whole multiple too, and the higher", 10, FrameRateMatch.pick(with120, at60, 24f)?.id)
    }

    @Test
    fun aScreenWithOneRefreshRateIsNeverAsked() {
        val single = listOf(mode(1, 60f), mode(2, 50f, 1920, 1080))
        assertNull(FrameRateMatch.pick(single, single[0], 25f))
        assertEquals(Decision.Nothing("the screen has one refresh rate"), FrameRateMatch.decide(RefreshRateMatch.ALWAYS, 34, true, true, single, single[0], 25f))
    }

    @Test
    fun theSettingTheScreenAndTheAndroidVersionDecideHow() {
        assertEquals(Decision.Nothing("off"), FrameRateMatch.decide(RefreshRateMatch.OFF, 34, true, true, tv, at60, 25f))
        assertEquals(Decision.Nothing("not full screen"), FrameRateMatch.decide(RefreshRateMatch.ALWAYS, 34, true, false, tv, at60, 25f))
        assertEquals(Decision.Nothing("frame rate not known"), FrameRateMatch.decide(RefreshRateMatch.ALWAYS, 34, true, true, tv, at60, null))
        assertEquals(Decision.Nothing("the screen already suits it"), FrameRateMatch.decide(RefreshRateMatch.SEAMLESS, 34, true, true, tv, at60, 30f))
        assertEquals(Decision.Seamless(25f, tv[2]), FrameRateMatch.decide(RefreshRateMatch.SEAMLESS, 31, true, true, tv, at60, 25.02f))
        assertEquals(Decision.Seamless(23.976f, tv[4]), FrameRateMatch.decide(RefreshRateMatch.SEAMLESS, 30, true, true, tv, at60, 23.976f))
        assertEquals(Decision.Nothing("only when seamless needs Android 11"), FrameRateMatch.decide(RefreshRateMatch.SEAMLESS, 29, true, true, tv, at60, 25f))
        assertEquals(Decision.Nothing("only when seamless needs the standard video view"), FrameRateMatch.decide(RefreshRateMatch.SEAMLESS, 34, false, true, tv, at60, 25f))
        assertEquals("Always switches the window, on any version", Decision.Switch(tv[2]), FrameRateMatch.decide(RefreshRateMatch.ALWAYS, 24, false, true, tv, at60, 25f))
    }

    @Test
    fun theOldSwitchMeansAlways() {
        assertEquals(RefreshRateMatch.OFF, RefreshRateMatch.fromStored(null, null))
        assertEquals(RefreshRateMatch.OFF, RefreshRateMatch.fromStored(null, false))
        assertEquals("the switch was on: it switched the display mode", RefreshRateMatch.ALWAYS, RefreshRateMatch.fromStored(null, true))
        assertEquals("the new choice wins", RefreshRateMatch.SEAMLESS, RefreshRateMatch.fromStored("SEAMLESS", true))
        assertEquals(RefreshRateMatch.OFF, RefreshRateMatch.fromStored("OFF", true))
        assertEquals("an unknown name", RefreshRateMatch.ALWAYS, RefreshRateMatch.fromStored("FUTURE", true))
    }
}
