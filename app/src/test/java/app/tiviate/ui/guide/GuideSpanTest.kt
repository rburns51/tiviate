package app.tiviate.ui.guide

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV: Settings → TV guide → hours across the guide. */
class GuideSpanTest {

    private val min = 60_000L
    private val hour = 60 * min
    private val slot = 30 * min

    @Test
    fun theDefaultIsTheTwoHoursTheGuideAlwaysShowed() {
        assertEquals(120, DEFAULT_TV_GUIDE_MINUTES)
        assertEquals(2 * hour, tvGuideWindowMs(DEFAULT_TV_GUIDE_MINUTES))
        assertEquals("the guide's own default", GuideState(0L, tzOffsetMs = 0).windowMs, tvGuideWindowMs(DEFAULT_TV_GUIDE_MINUTES))
    }

    @Test
    fun theChoicesCycleAndAnUnknownValueFallsBackToTheDefault() {
        assertEquals(listOf(90, 120, 180, 240), TV_GUIDE_SPANS)
        assertEquals(120, nextTvGuideSpan(90))
        assertEquals(180, nextTvGuideSpan(120))
        assertEquals(240, nextTvGuideSpan(180))
        assertEquals(90, nextTvGuideSpan(240))
        assertEquals(90, nextTvGuideSpan(77))
        assertEquals(2 * hour, tvGuideWindowMs(77))
        assertEquals(90 * min, tvGuideWindowMs(90))
        assertEquals(4 * hour, tvGuideWindowMs(240))
    }

    @Test
    fun theHoursAreWrittenTheLocalWay() {
        assertEquals("1.5", spanHours(90, Locale.UK))
        assertEquals("1,5", spanHours(90, Locale.GERMANY))
        assertEquals("2", spanHours(120, Locale.UK))
        assertEquals("4", spanHours(240, Locale.UK))
    }

    @Test
    fun timeAndPixelsConvertBothWaysForEverySpan() {
        val start = 1_792_749_600_000L
        for (minutes in TV_GUIDE_SPANS) {
            val window = tvGuideWindowMs(minutes)
            assertEquals(0f, timeToX(start, start, window, 700f), 0.001f)
            assertEquals(700f, timeToX(start + window, start, window, 700f), 0.001f)
            assertEquals(350f, timeToX(start + window / 2, start, window, 700f), 0.001f)
            assertEquals(start + window / 2, xToTime(350f, start, window, 700f))
            // A tap left of the strip (on the channel) counts as its start.
            assertEquals(start, xToTime(-20f, start, window, 700f))
        }
        // A 30-minute programme is twice as wide at 1.5 hours as at 3 hours.
        val narrow = timeToX(start + slot, start, tvGuideWindowMs(180), 700f)
        val wide = timeToX(start + slot, start, tvGuideWindowMs(90), 700f)
        assertEquals(2f * narrow, wide, 0.001f)
    }

    @Test
    fun programmeTilesFollowTheSpan() {
        val start = 1_792_749_600_000L
        // The same hour-long programme: half the strip at 2 hours, a quarter at 4, two thirds at 1.5.
        assertEquals(0.5f, blockPlace(start, start + hour, start, tvGuideWindowMs(120)).width, 0.001f)
        assertEquals(0.25f, blockPlace(start, start + hour, start, tvGuideWindowMs(240)).width, 0.001f)
        assertEquals(2f / 3f, blockPlace(start, start + hour, start, tvGuideWindowMs(90)).width, 0.001f)
    }

    @Test
    fun theRulerKeepsHalfHoursWhileTheyFitAndWidensItsStepsWhenNot() {
        // A TV's strip is about 690 dp wide with the menus closed.
        assertEquals(slot, rulerStepMs(tvGuideWindowMs(90), 690f, 1f, slot))
        assertEquals(slot, rulerStepMs(tvGuideWindowMs(120), 690f, 1f, slot))
        assertEquals(slot, rulerStepMs(tvGuideWindowMs(240), 690f, 1f, slot)) // 86 dp a half hour
        // Larger text: wider labels.
        assertEquals(hour, rulerStepMs(tvGuideWindowMs(240), 690f, 1.6f, slot))
        // The menus open: a narrow strip.
        assertEquals(hour, rulerStepMs(tvGuideWindowMs(240), 400f, 1f, slot))
        assertEquals(2 * hour, rulerStepMs(tvGuideWindowMs(240), 250f, 1.6f, slot))
        // Never wider than the window itself, even when nothing fits.
        assertEquals(tvGuideWindowMs(90), rulerStepMs(tvGuideWindowMs(90), 20f, 1.6f, slot))
    }

    @Test
    fun rulerStepsAreWholeSlotsSoLabelsStayOnTheHalfHours() {
        for (minutes in TV_GUIDE_SPANS) for (width in listOf(150f, 300f, 690f, 1200f)) for (scale in listOf(0.9f, 1f, 1.15f, 1.3f, 1.6f)) {
            val step = rulerStepMs(tvGuideWindowMs(minutes), width, scale, slot)
            assertEquals(0L, step % slot)
            assertTrue(step <= maxOf(slot, tvGuideWindowMs(minutes)))
        }
    }

    @Test
    fun fastForwardPagesByTheSpanInWholeHours() {
        assertEquals(1, pageHours(tvGuideWindowMs(90)))
        assertEquals(2, pageHours(tvGuideWindowMs(120)))
        assertEquals(3, pageHours(tvGuideWindowMs(180)))
        assertEquals(4, pageHours(tvGuideWindowMs(240)))
    }

    @Test
    fun theGuideStateTakesANewSpanAndKeepsTheFocusInView() {
        val t10 = 1_792_749_600_000L
        val s = GuideState(nowMs = t10 + 40 * min, tzOffsetMs = 0)
        s.windowMs = tvGuideWindowMs(240)
        assertEquals(4 * hour, s.windowMs)
        assertEquals("the view still starts on now's half hour", t10 + 30 * min, s.viewStartMs)
        // Far ahead, then a narrower span: the focused time stays on screen.
        s.jumpHours(30, emptyList())
        s.tapAt(0, s.viewStartMs + 3 * hour + 30 * min, emptyList()) // near the right edge of the 4 hours
        val focus = s.focusTimeMs
        s.windowMs = tvGuideWindowMs(90)
        assertTrue(focus >= s.viewStartMs && focus < s.viewStartMs + s.windowMs)
        // An unchanged span changes nothing.
        val before = s.viewStartMs
        s.windowMs = tvGuideWindowMs(90)
        assertEquals(before, s.viewStartMs)
    }

    @Test
    fun aWiderSpanNearTheEndOfTheGuideStaysInsideIt() {
        val t10 = 1_792_749_600_000L
        val s = GuideState(nowMs = t10, tzOffsetMs = 0)
        s.jumpHours(7 * 24, emptyList()) // as far as the guide goes
        s.windowMs = tvGuideWindowMs(240)
        assertTrue(s.viewStartMs + s.windowMs <= s.maxEndMs)
        assertTrue(s.viewStartMs >= s.minStartMs)
    }
}
