package app.tiviate.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV's start animation: only while the first screen loads, in the order and timings asked for. */
class SedateSplashTest {
    private val m = SedateSplashMotion

    @Test
    fun itEndsWhenLoadingEnds() {
        assertTrue(m.shows(sedate = true, screen = Screen.Loading))
        assertFalse("the channel is ready: straight to it", m.shows(sedate = true, screen = Screen.Player))
        assertFalse(m.shows(sedate = true, screen = Screen.Welcome))
        assertFalse("Tiviate has no splash", m.shows(sedate = false, screen = Screen.Loading))
    }

    @Test
    fun moonThenShadowThenTriangleThenTv() {
        val start = m.frame(0, animations = true)
        assertEquals(0f, start.moon, 0f)
        assertEquals(0f, start.triangle, 0f)
        val moonDone = m.frame(450, animations = true)
        assertEquals(1f, moonDone.moon, 1e-4f)
        assertEquals(0f, moonDone.shadow, 0f)
        val shadowDone = m.frame(450 + 600, animations = true)
        assertEquals(1f, shadowDone.shadow, 1e-4f)
        assertEquals(0f, shadowDone.triangle, 0f)
        val triangleDone = m.frame(450 + 600 + 350, animations = true)
        assertEquals(1f, triangleDone.triangle, 1e-4f)
        assertEquals(0f, triangleDone.tv, 0f)
        val all = m.frame(m.INTRO_MS, animations = true)
        assertEquals(m.STILL, all)
        assertEquals(2_100L, m.INTRO_MS)
    }

    @Test
    fun afterTheIntroTheTrianglePulsesForAsLongAsLoadingTakes() {
        val half = m.frame(m.INTRO_MS + m.PULSE_MS / 2, animations = true)
        assertEquals(1f, half.pulse, 1e-4f)
        assertEquals(0f, m.frame(m.INTRO_MS + m.PULSE_MS, animations = true).pulse, 1e-4f)
        assertEquals("still pulsing a minute later", 1f, m.frame(m.INTRO_MS + 37 * m.PULSE_MS + m.PULSE_MS / 2, animations = true).pulse, 1e-3f)
    }

    @Test
    fun animationsOffShowsTheStillLogo() {
        assertEquals(m.STILL, m.frame(0, animations = false))
        assertEquals(m.STILL, m.frame(m.INTRO_MS + m.PULSE_MS / 2, animations = false))
    }

    @Test
    fun theShadowEndsWhereTheLogoHasIt() {
        assertEquals(106.548f, m.shadowX(1f), 1e-3f)
        assertTrue("starts clear of the moon", m.shadowX(0f) - m.SHADOW_R > m.MOON_X + m.MOON_R)
    }

    @Test
    fun tvDrawsItselfStrokeByStroke() {
        assertTrue(m.tvSegments(0f).isEmpty())
        val done = m.tvSegments(1f)
        assertEquals("T bar, T stem, two V legs", 4, done.size)
        assertEquals(259.692f, done.last()[2], 1e-3f)
        assertEquals(59.4f, done.last()[3], 1e-3f)
        val early = m.tvSegments(0.1f)
        assertEquals("only the T's bar so far", 1, early.size)
        assertTrue(early[0][2] < 194.208f)
    }

    @Test
    fun theAnimationPlaysOnceToItsEndOverTheFirstScreen() {
        val m = SedateSplashMotion
        assertTrue(m.over(sedate = true, loading = false, played = false))
        assertTrue(m.over(sedate = true, loading = true, played = true))
        assertFalse(m.over(sedate = true, loading = false, played = true))
        assertFalse("Tiviate has no splash", m.over(sedate = false, loading = true, played = false))
        assertTrue(m.holdMs(animations = true) >= m.INTRO_MS)
        org.junit.Assert.assertEquals(0L, m.holdMs(animations = false))
    }
}
