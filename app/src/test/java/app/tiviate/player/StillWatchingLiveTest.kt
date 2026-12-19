package app.tiviate.player

import app.tiviate.player.StillWatchingLive.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StillWatchingLiveTest {

    private val hour = 3_600_000L
    private val minute = 60_000L
    private val start = 50_000_000L

    private fun step(hours: Int, last: Long, now: Long, askedAt: Long? = null, counting: Boolean = true) =
        StillWatchingLive.step(hours, counting, last, now, askedAt, hourMs = hour, countdownMs = minute)

    @Test
    fun offNeverAsksOrStops() {
        assertEquals(Step.IDLE, step(0, start, start + 100 * hour))
        assertEquals(Step.IDLE, step(0, start, start + 100 * hour, askedAt = start + hour))
    }

    @Test
    fun asksExactlyAtTheChosenHours() {
        assertEquals(Step.IDLE, step(2, start, start + 2 * hour - 1))
        assertEquals(Step.ASK, step(2, start, start + 2 * hour))
        assertEquals(Step.ASK, step(6, start, start + 6 * hour))
        assertEquals(Step.IDLE, step(6, start, start + 5 * hour))
    }

    @Test
    fun nothingCountsWhenNoLiveChannelPlaysOnScreen() {
        assertEquals(Step.IDLE, step(2, start, start + 10 * hour, counting = false))
        assertEquals(Step.IDLE, step(2, start, start + 10 * hour, askedAt = start + 2 * hour, counting = false))
    }

    @Test
    fun stopsWhenTheCountdownEndsUnanswered() {
        val asked = start + 2 * hour
        assertEquals(Step.ASK, step(2, start, asked + minute - 1, askedAt = asked))
        assertEquals(Step.STOP, step(2, start, asked + minute, askedAt = asked))
        // The device slept through the countdown and nothing woke it with a key: still stops.
        assertEquals(Step.STOP, step(2, start, asked + 8 * hour, askedAt = asked))
    }

    @Test
    fun aKeyDuringTheCountdownAnswersIt() {
        val asked = start + 2 * hour
        assertEquals(Step.IDLE, step(2, asked + 10_000, asked + 20_000, askedAt = asked))
        // The key that woke a sleeping device counts as the answer even though the minute is long over.
        assertEquals(Step.IDLE, step(2, asked + 3 * hour, asked + 3 * hour, askedAt = asked))
        // Input from before the question is no answer.
        assertEquals(Step.STOP, step(2, asked - 1, asked + minute, askedAt = asked))
    }

    @Test
    fun theQuestionWaitsForTheAnsweringKeysRelease() {
        val asked = start + 2 * hour
        val pressed = asked + 10_000
        // Back reaches the app only on its release: the question must still be up then to take it, or Back
        // would also act on the screen behind (open the guide, or close Tiviate).
        assertEquals(Step.WAIT, StillWatchingLive.step(2, true, pressed, pressed + 300, asked, hourMs = hour, countdownMs = minute, open = true))
        // Never a stop while the answer is on its way, even with the minute over.
        assertEquals(Step.WAIT, StillWatchingLive.step(2, true, asked + minute - 1, asked + minute + 500, asked, hourMs = hour, countdownMs = minute, open = true))
        // A press that never reached the question (a tap beside the buttons): it closes a moment later.
        assertEquals(Step.IDLE, StillWatchingLive.step(2, true, pressed, pressed + 1_000, asked, hourMs = hour, countdownMs = minute, open = true))
        // Answered (the question closed itself on the release): counting starts again.
        assertEquals(Step.IDLE, StillWatchingLive.step(2, true, pressed, pressed + 300, asked, hourMs = hour, countdownMs = minute, open = false))
    }

    @Test
    fun aClockGoingBackNeverStops() {
        assertEquals(Step.IDLE, step(2, start, start - 5 * hour))
        assertEquals(Step.IDLE, step(2, start, start - 1, askedAt = start + hour))
    }

    @Test
    fun waitsUntilTheQuestionIsDue() {
        assertEquals(2 * hour, StillWatchingLive.waitMs(2, start, start, hourMs = hour))
        assertEquals(hour, StillWatchingLive.waitMs(2, start, start + hour, hourMs = hour))
        // Overdue or a clock that went back: a short look again, never a negative or endless wait.
        assertEquals(250L, StillWatchingLive.waitMs(2, start, start + 3 * hour, hourMs = hour))
        assertEquals(2 * hour, StillWatchingLive.waitMs(2, start, start - hour, hourMs = hour))
        // Tests shorten an hour to a few milliseconds.
        assertEquals(250L, StillWatchingLive.waitMs(2, 0, 0, hourMs = 10))
    }

    @Test
    fun countdownSecondsRoundUpAndStopAtZero() {
        assertEquals(60, StillWatchingLive.secondsLeft(start, start, minute))
        assertEquals(60, StillWatchingLive.secondsLeft(start + 1, start, minute))
        assertEquals(1, StillWatchingLive.secondsLeft(start + minute - 1, start, minute))
        assertEquals(0, StillWatchingLive.secondsLeft(start + minute, start, minute))
        assertEquals(0, StillWatchingLive.secondsLeft(start + 5 * minute, start, minute))
        assertEquals(60, StillWatchingLive.secondsLeft(start - 5, start, minute))
    }

    @Test
    fun countsOnlyForALiveChannelInViewWithNothingElseAsking() {
        assertTrue(StillWatchingLive.counts(channelOn = true, multiView = false, inPip = false, onScreen = true, otherDialog = false))
        assertFalse("no channel (films, recordings, stopped)", StillWatchingLive.counts(false, false, false, true, false))
        assertFalse("multi-view", StillWatchingLive.counts(true, true, false, true, false))
        assertFalse("picture-in-picture", StillWatchingLive.counts(true, false, true, true, false))
        assertFalse("background playback", StillWatchingLive.counts(true, false, false, false, false))
        assertFalse("another question showing", StillWatchingLive.counts(true, false, false, true, true))
    }

    @Test
    fun theChoicesStartWithOff() {
        assertEquals(listOf(0, 2, 3, 4, 6), StillWatchingLive.HOURS)
        assertEquals(if (app.tiviate.BuildConfig.SEDATE) 4 else 0, app.tiviate.data.AppSettings().stillWatchingLiveHours)
    }
}
