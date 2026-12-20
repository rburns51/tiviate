package app.tiviate.ui

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV (splash-ready): the start animation stays up until the channel shows a picture and the guide is filled. */
class SedateSplashReadyTest {
    private val p = SedateSplashPolicy
    private val keep = SplashDecision.Keep
    private fun fade(end: SplashEnd) = SplashDecision.Fade(end)

    @Test
    fun theLimitsAreTheOnesAskedFor() {
        assertEquals(2_500L, p.MIN_MS)
        assertEquals(6_000L, p.MAX_MS)
        assertTrue("never shorter than the animation used to play", p.MIN_MS >= SedateSplashMotion.holdMs(animations = true))
    }

    @Test
    fun neverFadesBeforeTheMinimumEvenWhenEverythingIsReady() {
        assertEquals(keep, p.decide(0, pictureReady = true, guideReady = true, applicable = true))
        assertEquals(keep, p.decide(2_499, pictureReady = true, guideReady = true, applicable = true))
        assertEquals(fade(SplashEnd.READY), p.decide(2_500, pictureReady = true, guideReady = true, applicable = true))
    }

    @Test
    fun waitsForBothThePictureAndTheGuide() {
        assertEquals(keep, p.decide(3_000, pictureReady = true, guideReady = false, applicable = true))
        assertEquals(keep, p.decide(3_000, pictureReady = false, guideReady = true, applicable = true))
        assertEquals(fade(SplashEnd.READY), p.decide(3_000, pictureReady = true, guideReady = true, applicable = true))
    }

    @Test
    fun fadesAtTheMaximumWhateverIsStillLoading() {
        assertEquals(keep, p.decide(5_999, pictureReady = false, guideReady = false, applicable = true))
        assertEquals(fade(SplashEnd.MAXIMUM), p.decide(6_000, pictureReady = false, guideReady = false, applicable = true))
        assertEquals(fade(SplashEnd.MAXIMUM), p.decide(60_000, pictureReady = false, guideReady = true, applicable = true))
    }

    @Test
    fun readyAtTheMaximumCountsAsReady() {
        assertEquals(fade(SplashEnd.READY), p.decide(6_000, pictureReady = true, guideReady = true, applicable = true))
    }

    @Test
    fun notApplicableBehavesAsBeforeAndFadesAtTheMinimum() {
        assertEquals(keep, p.decide(1_000, pictureReady = false, guideReady = false, applicable = false))
        assertEquals(fade(SplashEnd.NOT_APPLICABLE), p.decide(2_500, pictureReady = false, guideReady = false, applicable = false))
        assertEquals("an error card is not waited on when the hold does not apply", keep, p.decide(1_000, false, false, applicable = false, failed = true))
    }

    @Test
    fun anErrorFadesAtOnceSoTheCardIsSeen() {
        assertEquals(fade(SplashEnd.ERROR), p.decide(400, pictureReady = false, guideReady = false, applicable = true, failed = true))
        assertEquals(fade(SplashEnd.ERROR), p.decide(4_000, pictureReady = false, guideReady = true, applicable = true, failed = true))
    }

    @Test
    fun aDialogFadesAtOnce() {
        assertEquals(fade(SplashEnd.DIALOG), p.decide(100, pictureReady = false, guideReady = false, applicable = true, dialog = true))
        assertEquals("without the hold, as before: the dialog is drawn over the animation", keep, p.decide(100, false, false, applicable = false, dialog = true))
    }

    @Test
    fun aKeyEndsTheHoldButOnlyAfterTheMinimum() {
        assertEquals(keep, p.decide(1_000, pictureReady = false, guideReady = false, applicable = true, keyPressed = true))
        assertEquals(fade(SplashEnd.KEY), p.decide(2_500, pictureReady = false, guideReady = false, applicable = true, keyPressed = true))
        assertEquals("ready wins over the key", fade(SplashEnd.READY), p.decide(3_000, true, true, applicable = true, keyPressed = true))
    }

    @Test
    fun negativeClockIsTreatedAsTheStart() {
        assertEquals(keep, p.decide(-50, pictureReady = true, guideReady = true, applicable = true))
    }

    @Test
    fun startingOnTheGuideWaitsForTheGuideOnly() {
        val plan = p.plan(opening = false, phoneLayout = false, portrait = false, startFullscreen = false, guideScreen = true, resumeOnPhone = false)!!
        assertEquals(Screen.Guide, plan.screen)
        assertTrue(plan.guide)
        assertFalse("the guide plays nothing by itself at start", plan.picture)
    }

    @Test
    fun startingFullscreenWaitsForThePictureOnly() {
        val full = p.plan(opening = false, phoneLayout = false, portrait = false, startFullscreen = true, guideScreen = true, resumeOnPhone = false)!!
        assertEquals(Screen.Player, full.screen)
        assertTrue(full.picture)
        assertFalse(full.guide)
        val noGuide = p.plan(opening = false, phoneLayout = false, portrait = false, startFullscreen = false, guideScreen = false, resumeOnPhone = false)!!
        assertEquals(Screen.Player, noGuide.screen)
        assertTrue(noGuide.picture)
    }

    @Test
    fun aChannelOrTitleLinkShowsItsOwnScreen() {
        assertNull(p.plan(opening = true, phoneLayout = false, portrait = false, startFullscreen = true, guideScreen = true, resumeOnPhone = false))
        assertNull(p.plan(opening = true, phoneLayout = false, portrait = false, startFullscreen = false, guideScreen = true, resumeOnPhone = false))
    }

    @Test
    fun phones() {
        assertNull("the Live screen waits for a tap", p.plan(opening = false, phoneLayout = true, portrait = true, startFullscreen = false, guideScreen = true, resumeOnPhone = false))
        val resumes = p.plan(opening = false, phoneLayout = true, portrait = true, startFullscreen = false, guideScreen = true, resumeOnPhone = true)!!
        assertTrue(resumes.picture)
        assertFalse(resumes.guide)
        val sideways = p.plan(opening = false, phoneLayout = true, portrait = false, startFullscreen = false, guideScreen = true, resumeOnPhone = false)!!
        assertTrue("held sideways the player opens and plays", sideways.picture)
    }

    @Test
    fun backHomeAndVolumeKeepTheirUsualJob() {
        assertEquals(SedateSplashPolicy.KeyEffect.PASS_AND_END, p.keyEffect(KeyEvent.KEYCODE_BACK))
        for (code in listOf(KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_POWER)) {
            assertEquals("key $code", SedateSplashPolicy.KeyEffect.PASS, p.keyEffect(code))
        }
        for (code in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_1)) {
            assertEquals("key $code", SedateSplashPolicy.KeyEffect.TAKE_AND_END, p.keyEffect(code))
        }
    }

    @Test
    fun theLogLineSaysHowLongAndWhy() {
        assertEquals("Start animation shown for 3.2 s, ended: ready", p.logLine(3_240, SplashEnd.READY))
        assertEquals("Start animation shown for 6.0 s, ended: maximum", p.logLine(6_000, SplashEnd.MAXIMUM))
        assertEquals("Start animation shown for 2.5 s, ended: not applicable", p.logLine(2_500, SplashEnd.NOT_APPLICABLE))
    }
}
