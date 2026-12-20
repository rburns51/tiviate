package app.tiviate.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {

    @Test
    fun backoffThenGivesUp() {
        val p = RetryPolicy()
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L), (0..4).map { p.nextDelay(it) })
        assertNull(p.nextDelay(5))
    }
}

class PlaybackIssueTest {

    @Test
    fun classifiesHttpStatuses() {
        assertEquals(PlaybackIssue.ACCOUNT_BUSY, PlaybackIssue.classify(httpStatus = 458, errorCode = 0))
        assertEquals(PlaybackIssue.ACCOUNT_BUSY, PlaybackIssue.classify(httpStatus = 407, errorCode = 0))
        assertEquals(PlaybackIssue.ACCOUNT_BUSY, PlaybackIssue.classify(httpStatus = 429, errorCode = 0))
        // The owner's provider answers 400 for channels its upstream can't open (other channels play).
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, PlaybackIssue.classify(httpStatus = 400, errorCode = 0))
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, PlaybackIssue.classify(httpStatus = 404, errorCode = 0))
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, PlaybackIssue.classify(httpStatus = 502, errorCode = 0))
        assertEquals(PlaybackIssue.ACCESS_DENIED, PlaybackIssue.classify(httpStatus = 401, errorCode = 0))
        assertEquals(PlaybackIssue.ACCESS_DENIED, PlaybackIssue.classify(httpStatus = 403, errorCode = 0))
    }

    @Test
    fun classifiesPlayerErrorCodes() {
        assertEquals(PlaybackIssue.NO_CONNECTION, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(PlaybackIssue.NO_CONNECTION, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals(PlaybackIssue.UNSUPPORTED_FORMAT, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertEquals(PlaybackIssue.UNSUPPORTED_FORMAT, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertEquals(PlaybackIssue.UNKNOWN, PlaybackIssue.classify(null, PlaybackException.ERROR_CODE_UNSPECIFIED))
    }

    @Test
    fun onlyAccountBusyUsesTheLongWait() {
        assertTrue(PlaybackIssue.ACCOUNT_BUSY.longRetry)
        assertFalse(PlaybackIssue.CHANNEL_UNAVAILABLE.longRetry)
        val p = RetryPolicy.accountBusy()
        val delays = generateSequence(0) { it + 1 }.map { p.nextDelay(it) }.takeWhile { it != null }.toList().filterNotNull()
        assertTrue(delays.sum() in 80_000L..120_000L)
    }

    @Test
    fun everyIssueHasFriendlyCopy() {
        PlaybackIssue.entries.forEach { assertTrue(it.title.isNotBlank() && it.body.isNotBlank()) }
    }
}

/** Report #240: a decoder that stops showing frames while the sound (the clock) carries on. */
class FrozenPictureWatchTest {

    @Test
    fun framesThatStopWhileTheClockRunsAreFrozen() {
        val w = FrozenPictureWatch(limitMs = 6_000)
        assertFalse(w.onSample(0, playing = true, framesShown = 10, positionMs = 0, framesFed = 20))
        assertFalse(w.onSample(5_000, playing = true, framesShown = 10, positionMs = 5_000, framesFed = 145))
        assertTrue(w.onSample(6_000, playing = true, framesShown = 10, positionMs = 6_000, framesFed = 170))
    }

    /** Sedate box-fixes (P2): no pictures going in (sound only after a disturbed start) is the stream's, not the decoder's. */
    @Test
    fun noPicturesGoingInIsNotAFrozenDecoder() {
        val w = FrozenPictureWatch(limitMs = 6_000)
        assertFalse(w.onSample(0, playing = true, framesShown = 10, positionMs = 0, framesFed = 20))
        assertFalse(w.onSample(6_000, playing = true, framesShown = 10, positionMs = 6_000, framesFed = 20))
        assertFalse(w.onSample(9_000, playing = true, framesShown = 10, positionMs = 9_000, framesFed = 25)) // a trickle
        // Pictures start going in again and none come out: now it is the decoder.
        w.reset()
        assertFalse(w.onSample(10_000, playing = true, framesShown = 10, positionMs = 10_000, framesFed = 25))
        assertTrue(w.onSample(16_000, playing = true, framesShown = 10, positionMs = 16_000, framesFed = 175))
        // A new decoder (its counts start again) starts the watch again.
        assertFalse(w.onSample(17_000, playing = true, framesShown = 10, positionMs = 17_000, framesFed = 3))
    }

    /**
     * Sedate box-fixes (P2): no pictures going in for 12 s while the sound plays on (Streamer, after the network came back:
     * still for minutes until Reload) is told apart, so the channel can start again; a trickle or a pause is not.
     */
    @Test
    fun noPicturesGoingInForTwelveSecondsIsToldApart() {
        val w = FrozenPictureWatch(limitMs = 6_000)
        w.onSample(0, playing = true, framesShown = 10, positionMs = 0, framesFed = 20)
        w.onSample(11_000, playing = true, framesShown = 10, positionMs = 11_000, framesFed = 22)
        assertFalse(w.noPictures(11_000, positionMs = 11_000, framesFed = 22))
        assertFalse("not the decoder's", w.onSample(12_000, playing = true, framesShown = 10, positionMs = 12_000, framesFed = 22))
        assertTrue(w.noPictures(12_000, positionMs = 12_000, framesFed = 22))
        // Pictures going in and none shown is the decoder's case, not this one.
        val fed = FrozenPictureWatch(limitMs = 6_000)
        fed.onSample(0, playing = true, framesShown = 10, positionMs = 0, framesFed = 20)
        fed.onSample(12_000, playing = true, framesShown = 10, positionMs = 12_000, framesFed = 320)
        assertFalse(fed.noPictures(12_000, positionMs = 12_000, framesFed = 320))
        // Paused (the clock still): nothing.
        val paused = FrozenPictureWatch(limitMs = 6_000)
        paused.onSample(0, playing = true, framesShown = 10, positionMs = 0, framesFed = 20)
        paused.onSample(12_000, playing = true, framesShown = 10, positionMs = 500, framesFed = 20)
        assertFalse(paused.noPictures(12_000, positionMs = 500, framesFed = 20))
    }

    @Test
    fun newFramesPauseOrAStoppedClockAreNot() {
        val w = FrozenPictureWatch(limitMs = 6_000)
        w.onSample(0, playing = true, framesShown = 10, positionMs = 0, framesFed = 20)
        assertFalse(w.onSample(7_000, playing = true, framesShown = 11, positionMs = 7_000, framesFed = 200)) // a new frame
        assertFalse(w.onSample(14_000, playing = false, framesShown = 11, positionMs = 7_000, framesFed = 200)) // paused
        w.onSample(20_000, playing = true, framesShown = 11, positionMs = 7_000, framesFed = 200)
        assertFalse(w.onSample(27_000, playing = true, framesShown = 11, positionMs = 7_500, framesFed = 400)) // the whole stream stalled: the watchdog's case
    }
}

class StallWatchdogTest {

    @Test
    fun bufferingOver20sTriggers() {
        val w = StallWatchdog()
        assertFalse(w.onSample(0, isPlaying = false, isBuffering = true, positionMs = 0))
        assertFalse(w.onSample(19_999, isPlaying = false, isBuffering = true, positionMs = 0))
        assertTrue(w.onSample(20_000, isPlaying = false, isBuffering = true, positionMs = 0))
    }

    @Test
    fun frozenPositionOver10sWhilePlayingTriggers() {
        val w = StallWatchdog()
        assertFalse(w.onSample(0, isPlaying = true, isBuffering = false, positionMs = 5_000))
        assertFalse(w.onSample(9_000, isPlaying = true, isBuffering = false, positionMs = 5_000))
        assertTrue(w.onSample(10_000, isPlaying = true, isBuffering = false, positionMs = 5_000))
    }

    @Test
    fun advancingPositionNeverTriggers() {
        val w = StallWatchdog()
        for (t in 0..60_000 step 1_000) assertFalse(w.onSample(t.toLong(), isPlaying = true, isBuffering = false, positionMs = t.toLong()))
    }

    @Test
    fun pausedNeverTriggers() {
        val w = StallWatchdog()
        for (t in 0..60_000 step 1_000) assertFalse(w.onSample(t.toLong(), isPlaying = false, isBuffering = false, positionMs = 42))
    }

    @Test
    fun resetClearsTimers() {
        val w = StallWatchdog()
        w.onSample(0, isPlaying = false, isBuffering = true, positionMs = 0)
        w.reset()
        assertFalse(w.onSample(20_000, isPlaying = false, isBuffering = true, positionMs = 0))
    }

    @Test
    fun triggeringRestartsTheClock() {
        val w = StallWatchdog()
        w.onSample(0, isPlaying = false, isBuffering = true, positionMs = 0)
        assertTrue(w.onSample(20_000, isPlaying = false, isBuffering = true, positionMs = 0))
        assertFalse(w.onSample(21_000, isPlaying = false, isBuffering = true, positionMs = 0))
    }
}

class StreamTypeTest {

    @Test
    fun mimeFromUrlExtension() {
        assertEquals(MimeTypes.APPLICATION_M3U8, StreamType.mimeFromUrl("https://h/live/u/p/6775.m3u8"))
        assertEquals(MimeTypes.APPLICATION_M3U8, StreamType.mimeFromUrl("https://h/index.M3U8?token=abc"))
        assertEquals(MimeTypes.APPLICATION_MPD, StreamType.mimeFromUrl("https://h/manifest.mpd"))
        assertNull(StreamType.mimeFromUrl("http://h/live/u/p/1.ts"))
        assertNull(StreamType.mimeFromUrl("http://h/stream"))
    }

    /** Report #234: live links are opened with no length; files keep theirs for seeking. */
    @Test
    fun liveLinksHaveNoLengthToBelieve() {
        assertTrue(StreamType.lengthIsMadeUp("http://h:8080/u/p/1203"))
        assertTrue(StreamType.lengthIsMadeUp("http://h/live/u/p/1203.ts?token=a.mp4"))
        assertTrue(StreamType.lengthIsMadeUp("https://h/index.m3u8"))
        assertTrue(StreamType.lengthIsMadeUp("stalker://5/live?cmd=ffrt%20http://x/ch/1"))
        assertFalse(StreamType.lengthIsMadeUp("http://h/movie/u/p/77.MKV"))
        assertFalse(StreamType.lengthIsMadeUp("https://h/films/a.mp4?sig=1"))
        assertFalse(StreamType.lengthIsMadeUp("file:///data/user/0/app.tiviate/files/rec/1.ts"))
        assertFalse(StreamType.lengthIsMadeUp("content://media/external/video/5"))
    }

    @Test
    fun looksLikeHlsChecksPlaylistHeader() {
        assertTrue(StreamType.looksLikeHls("﻿#EXTM3U\n#EXT-X-VERSION:4".toByteArray()))
        assertTrue(StreamType.looksLikeHls("  #EXTM3U".toByteArray()))
        assertFalse(StreamType.looksLikeHls(byteArrayOf(0x47, 0x40, 0x11, 0x10)))
    }
}

class ReconnectorTest {

    private val scheduled = mutableListOf<Long>()
    private var gaveUp: PlaybackIssue? = null
    private val r = Reconnector(
        watchdog = StallWatchdog(bufferingLimitMs = 20_000),
        schedule = { delay, _ -> scheduled += delay },
        giveUp = { issue, _ -> gaveUp = issue },
    )

    /** Feeds one buffering sample per second, firing each scheduled reconnect as the engine would. */
    private fun bufferFor(seconds: Int, startMs: Long = 0) {
        var pendingUntil: Long? = null
        for (s in 0..seconds) {
            val now = startMs + s * 1_000L
            if (pendingUntil != null && now >= pendingUntil) {
                pendingUntil = null
                r.onStarted()
            }
            val before = scheduled.size
            r.onSample(now, isPlaying = false, isBuffering = true, positionMs = 0)
            if (scheduled.size > before) pendingUntil = now + scheduled.last()
        }
    }

    @Test
    fun aStreamThatNeverSendsDataEndsInTheErrorCard() {
        bufferFor(seconds = 300)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L), scheduled)
        assertEquals(PlaybackIssue.NO_CONNECTION, gaveUp)
    }

    @Test
    fun errorsAndStallsShareOneBudget() {
        repeat(4) { r.onIssue(PlaybackIssue.NO_CONNECTION, null); r.onStarted() }
        bufferFor(seconds = 25) // one stall: the fifth and last reconnect
        assertNull(gaveUp)
        r.onIssue(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(PlaybackIssue.NO_CONNECTION, gaveUp)
    }

    @Test
    fun playingAgainRestoresTheFullBudget() {
        repeat(5) { r.onIssue(PlaybackIssue.NO_CONNECTION, null); r.onStarted() }
        r.onPlaying()
        r.onIssue(PlaybackIssue.NO_CONNECTION, null)
        assertNull(gaveUp)
        assertEquals(1_000L, scheduled.last())
    }

    /** TOX3 report (#70, "playback often freezes"): a playing channel answered "not found" for a while and was given up after two tries. */
    @Test
    fun aChannelThatWasPlayingGetsTheFullBudgetWhenTheServerSaysNotFound() {
        repeat(5) { r.onIssue(PlaybackIssue.CHANNEL_UNAVAILABLE, null, played = true); r.onStarted() }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L), scheduled)
        assertNull(gaveUp)
        r.onIssue(PlaybackIssue.CHANNEL_UNAVAILABLE, null, played = true)
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, gaveUp)
    }

    @Test
    fun aChannelThatNeverPlayedStillGivesUpSoonWhenNotFound() {
        repeat(2) { r.onIssue(PlaybackIssue.CHANNEL_UNAVAILABLE, null); r.onStarted() }
        r.onIssue(PlaybackIssue.CHANNEL_UNAVAILABLE, null)
        assertEquals(listOf(1_000L, 3_000L), scheduled)
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, gaveUp)
    }

    @Test
    fun aStandInLinkGivesUpAtItsFirstFailureUntilItHasPlayed() {
        r.quick = true
        r.onIssue(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(PlaybackIssue.NO_CONNECTION, gaveUp)
        assertEquals("no reconnect for a copy that never played", emptyList<Long>(), scheduled)

        gaveUp = null
        r.quick = true
        r.onPlaying()
        r.onIssue(PlaybackIssue.NO_CONNECTION, null)
        assertNull("once it has played it gets the normal budget", gaveUp)
        assertEquals(listOf(1_000L), scheduled)

        r.quick = true
        r.reset()
        assertFalse(r.quick)
    }
}

class FormatFallbackTest {

    @Test
    fun tsAndHlsLinksSwapKeepingTheQuery() {
        assertEquals("http://h/live/u/p/42.m3u8", StreamFallback.otherFormat("http://h/live/u/p/42.ts"))
        assertEquals("http://h/live/u/p/42.ts", StreamFallback.otherFormat("http://h/live/u/p/42.m3u8"))
        assertEquals("http://h/a/42.m3u8?token=x", StreamFallback.otherFormat("http://h/a/42.ts?token=x"))
        assertNull("no known extension", StreamFallback.otherFormat("http://h/play/42"))
        assertNull(StreamFallback.otherFormat("http://h/movie.mp4"))
    }

    @Test
    fun onlyFormatProblemsTryTheOtherFormatAndOnlyOnce() {
        assertTrue(StreamFallback.worthTrying(PlaybackIssue.CHANNEL_UNAVAILABLE, alreadyTried = false))
        assertTrue(StreamFallback.worthTrying(PlaybackIssue.UNSUPPORTED_FORMAT, alreadyTried = false))
        assertTrue(StreamFallback.worthTrying(PlaybackIssue.UNKNOWN, alreadyTried = false))
        assertFalse("once per channel", StreamFallback.worthTrying(PlaybackIssue.CHANNEL_UNAVAILABLE, alreadyTried = true))
        assertFalse(StreamFallback.worthTrying(PlaybackIssue.ACCOUNT_BUSY, alreadyTried = false))
        assertFalse(StreamFallback.worthTrying(PlaybackIssue.ACCESS_DENIED, alreadyTried = false))
        assertFalse(StreamFallback.worthTrying(PlaybackIssue.NO_CONNECTION, alreadyTried = false))
    }

    /** GitHub #31: an archive's next form can be on another server, so a "denied" from the first says nothing about it. */
    @Test
    fun anArchivesNextFormIsTriedWhateverTheFirstAnswered() {
        assertTrue(StreamFallback.nextFormWorthTrying(PlaybackIssue.ACCESS_DENIED))
        assertTrue(StreamFallback.nextFormWorthTrying(PlaybackIssue.NO_CONNECTION))
        assertTrue(StreamFallback.nextFormWorthTrying(PlaybackIssue.CHANNEL_UNAVAILABLE))
        assertTrue(StreamFallback.nextFormWorthTrying(PlaybackIssue.UNKNOWN))
        assertFalse("a busy account stays busy", StreamFallback.nextFormWorthTrying(PlaybackIssue.ACCOUNT_BUSY))
    }
}

class KeepTryingTest {

    @Test
    fun pausesGrowThenSettleAtFiveMinutes() {
        val k = KeepTrying()
        val pauses = (1..7).map { k.pauseMs("1:a").also { _ -> k.tried("1:a") } }
        assertEquals(listOf(15_000L, 30_000L, 60_000L, 120_000L, 300_000L, 300_000L, 300_000L), pauses)
    }

    /** A TV left on the card must not reconnect all night (and hold a one-connection account): it stops after ~30 min. */
    @Test
    fun itStopsAfterAboutHalfAnHourOfPauses() {
        val k = KeepTrying()
        val pauses = generateSequence { k.pauseMs("1:a")?.also { k.tried("1:a") } }.take(50).toList()
        assertEquals(9, pauses.size)
        assertEquals(28 * 60_000L + 45_000L, pauses.sum())
        assertNull("no more tries for this channel", k.pauseMs("1:a"))
        assertEquals("another channel gets its own tries", 15_000L, k.pauseMs("1:b"))
        k.reset()
        assertEquals(15_000L, k.pauseMs("1:a"))
    }

    @Test
    fun theCardComingBackForTheSameChannelKeepsTheStep() {
        val k = KeepTrying()
        assertEquals(15_000L, k.pauseMs("1:a"))
        assertEquals("asking again (the card shown again, the app back on screen) doesn't move on", 15_000L, k.pauseMs("1:a"))
        k.tried("1:a")
        assertEquals(30_000L, k.pauseMs("1:a"))
        assertEquals("another channel starts over", 15_000L, k.pauseMs("1:b"))
        k.tried("1:b")
        k.tried("1:b")
        assertEquals(60_000L, k.pauseMs("1:b"))
        k.reset()
        assertEquals("the channel played: starts over", 15_000L, k.pauseMs("1:b"))
    }

    @Test
    fun onlyTheCardThatPromisesItRetriesByItself() {
        assertEquals(listOf(PlaybackIssue.NO_CONNECTION), PlaybackIssue.entries.filter { KeepTrying.applies(it) })
    }
}
