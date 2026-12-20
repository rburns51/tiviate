package app.tiviate.diag

import app.tiviate.diag.PlaybackRecord.Ended
import app.tiviate.diag.ProblemRules.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Sedate playback-diag: each reason a start is a problem, and each case that is not one. */
class ProblemRulesTest {
    private fun played(vararg changes: (PlaybackRecord) -> PlaybackRecord): PlaybackRecord =
        changes.fold(PlaybackRecord(atMs = 1_000, kind = PlaybackRecord.Kind.LIVE, firstDataMs = 300, firstPictureMs = 900, firstSoundMs = 950,
            renderedFrames = 1500, playedMs = 60_000, totalMs = 61_000, ended = Ended.CHANNEL_CHANGED)) { r, f -> f(r) }

    @Test
    fun aCleanStartIsNoProblem() = assertNull(ProblemRules.classify(played()))

    @Test
    fun noPictureAfter45SecondsIsAProblem() {
        val r = played({ it.copy(firstPictureMs = null, firstSoundMs = null, totalMs = 46_000, ended = Ended.STOPPED, playedMs = 0) })
        val p = ProblemRules.classify(r)!!
        assertEquals(Reason.NO_PICTURE, p.reason)
        assertEquals("No picture after 46 seconds.", p.text)
    }

    @Test
    fun aRadioChannelIsJudgedByItsSound() {
        val silent = played({ it.copy(audioOnly = true, firstPictureMs = null, firstSoundMs = null, totalMs = 50_000, renderedFrames = 0) })
        assertEquals("No sound after 50 seconds.", ProblemRules.classify(silent)!!.text)
        val radio = played({ it.copy(audioOnly = true, firstPictureMs = null, firstSoundMs = 700, renderedFrames = 0) })
        assertNull("a radio channel with sound has no picture to wait for", ProblemRules.classify(radio))
    }

    @Test
    fun anErrorIsAProblemWithItsText() {
        val p = ProblemRules.classify(played({ it.copy(ended = Ended.ERROR, errorText = "Can't reach the stream: HTTP 503") }))!!
        assertEquals(Reason.ERROR, p.reason)
        assertEquals("Stopped with an error: Can't reach the stream: HTTP 503", p.text)
        assertEquals("Stopped with an error.", ProblemRules.classify(played({ it.copy(ended = Ended.ERROR) }))!!.text)
        // An error before any picture is an error, also within seconds.
        assertEquals(Reason.ERROR, ProblemRules.classify(played({ it.copy(ended = Ended.ERROR, firstPictureMs = null, totalMs = 3_000) }))!!.reason)
    }

    @Test
    fun heavyFrameDropsAreAProblem() {
        val p = ProblemRules.classify(played({ it.copy(droppedFrames = 144, renderedFrames = 756, playedMs = 30_000) }))!!
        assertEquals(Reason.DROPPED_FRAMES, p.reason)
        assertEquals("Dropped 16% of video frames.", p.text)
    }

    @Test
    fun fewOrShortDropsAreNot() {
        assertNull("15 frames in 30 s", ProblemRules.classify(played({ it.copy(droppedFrames = 15, renderedFrames = 885, playedMs = 30_000) })))
        assertNull("under the ratio", ProblemRules.classify(played({ it.copy(droppedFrames = 60, renderedFrames = 3000) })))
        assertNull("too short to judge", ProblemRules.classify(played({ it.copy(droppedFrames = 60, renderedFrames = 100, playedMs = 5_000) })))
    }

    @Test
    fun repeatedOrLongRebufferingIsAProblem() {
        val p = ProblemRules.classify(played({ it.copy(rebuffers = 3, rebufferMs = 6_000) }))!!
        assertEquals(Reason.REBUFFERING, p.reason)
        assertEquals("Paused to load 3 times, 6 seconds in total.", p.text)
        assertEquals("Paused to load once for 25 seconds.", ProblemRules.classify(played({ it.copy(rebuffers = 1, rebufferMs = 25_000) }))!!.text)
        assertNull("two short pauses", ProblemRules.classify(played({ it.copy(rebuffers = 2, rebufferMs = 4_000) })))
    }

    @Test
    fun aDeliberateStopWithinSecondsIsNotAFailedStart() {
        assertNull(ProblemRules.classify(played({ it.copy(firstPictureMs = null, firstSoundMs = null, ended = Ended.STOPPED, totalMs = 3_000, playedMs = 0) })))
    }

    @Test
    fun aChannelChangedBeforeItsPictureIsChangedNotFailedUnlessItWaitedOver45Seconds() {
        val quick = played({ it.copy(firstPictureMs = null, firstSoundMs = null, ended = Ended.CHANNEL_CHANGED, totalMs = 12_000, playedMs = 0) })
        assertNull(ProblemRules.classify(quick))
        val long = quick.copy(totalMs = 47_000)
        assertEquals(Reason.NO_PICTURE, ProblemRules.classify(long)!!.reason)
    }

    @Test
    fun leavingTheAppBeforeThePictureIsNotAFailure() {
        assertNull(ProblemRules.classify(played({ it.copy(firstPictureMs = null, firstSoundMs = null, ended = Ended.BACKGROUND, totalMs = 8_000, playedMs = 0) })))
        assertNull(ProblemRules.classify(played({ it.copy(ended = Ended.BACKGROUND) })))
    }

    @Test
    fun theOrderOfReasonsIsFixed() {
        // An error that also dropped frames is shown as the error.
        val both = played({ it.copy(ended = Ended.ERROR, droppedFrames = 500, renderedFrames = 500) })
        assertEquals(Reason.ERROR, ProblemRules.classify(both)!!.reason)
        // Dropped frames come before pauses to load.
        val drops = played({ it.copy(droppedFrames = 500, renderedFrames = 500, rebuffers = 5) })
        assertEquals(Reason.DROPPED_FRAMES, ProblemRules.classify(drops)!!.reason)
    }

    @Test
    fun theSummaryCountsTheLastDay() {
        val now = 10 * RecordSummary.DAY_MS
        val records = listOf(
            played({ it.copy(atMs = now - 1_000, firstPictureMs = 800) }),
            played({ it.copy(atMs = now - 2_000, firstPictureMs = 1_200, ended = Ended.ERROR) }),
            played({ it.copy(atMs = now - 3_000, firstPictureMs = 3_000) }),
            played({ it.copy(atMs = now - 4_000, firstPictureMs = null, firstSoundMs = null, totalMs = 2_000, ended = Ended.STOPPED) }),
            played({ it.copy(atMs = now - RecordSummary.DAY_MS - 1, firstPictureMs = 99_000) }),
        )
        assertEquals(RecordSummary(starts = 4, medianFirstPictureMs = 1_200, problems = 1), RecordSummary.of(records, now))
        assertEquals(RecordSummary(0, null, 0), RecordSummary.of(emptyList(), now))
    }
}
