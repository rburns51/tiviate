package app.tiviate.player

import app.tiviate.player.DecoderJudge.Action
import app.tiviate.player.DecoderJudge.Decoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate reddit-fixes (B1): a decoder that drops frames is swapped once, and the better one is remembered per kind of video. */
class DecoderJudgeTest {
    private val hd = DecoderJudge.keyOf("video/avc", 1920, 1080)!!
    private val sd = DecoderJudge.keyOf("video/mpeg2", 720, 576)!!

    /** Plays [seconds] at 50 fps, dropping [dropPerSecond] of them, on [decoder]; returns what was decided. */
    private class Box(val judge: DecoderJudge = DecoderJudge()) {
        var now = 0L
        var dropped = 0L
        var shown = 0L
        fun play(seconds: Int, key: String?, decoder: Decoder, dropPerSecond: Int, clean: Boolean = true, otherExists: Boolean = true): List<Action> =
            (1..seconds).map {
                now += 1_000
                if (clean) { dropped += dropPerSecond; shown += 50 - dropPerSecond }
                judge.onSample(now, key, decoder, clean, dropped, shown, otherExists)
            }.filter { it != Action.None }
    }

    @Test
    fun aSmoothDecoderIsLeftAlone() {
        val b = Box()
        assertTrue(b.play(120, hd, Decoder.HARDWARE, dropPerSecond = 1).isEmpty())
        assertNull(b.judge.want(hd))
    }

    @Test
    fun aChoppyHardwareDecoderIsSwappedOnceAndTheBetterOneKept() {
        val b = Box()
        val first = b.play(30, hd, Decoder.HARDWARE, dropPerSecond = 15)
        val trial = first.single() as Action.TryOther
        assertEquals(Decoder.SOFTWARE, trial.to)
        assertEquals(0.3f, trial.share, 0.01f)
        assertEquals(Decoder.SOFTWARE, b.judge.want(hd))
        // The software decoder drops far fewer: it is kept for this kind of video.
        val settled = b.play(30, hd, Decoder.SOFTWARE, dropPerSecond = 2).single() as Action.Settle
        assertEquals(Decoder.SOFTWARE, settled.keep)
        assertTrue(b.judge.decided(hd))
        // Never again for this kind, however it plays.
        assertTrue(b.play(120, hd, Decoder.SOFTWARE, dropPerSecond = 40).isEmpty())
    }

    @Test
    fun aTrialThatDoesNotHelpGoesBackAndStaysThere() {
        val b = Box()
        b.play(30, hd, Decoder.HARDWARE, dropPerSecond = 10)
        val settled = b.play(30, hd, Decoder.SOFTWARE, dropPerSecond = 9).single() as Action.Settle
        assertEquals(Decoder.HARDWARE, settled.keep)
        assertEquals(Decoder.HARDWARE, b.judge.want(hd))
        assertTrue(b.play(120, hd, Decoder.HARDWARE, dropPerSecond = 10).isEmpty())
    }

    @Test
    fun theStartAndLoadingDoNotCount() {
        val b = Box()
        // A burst of drops right after a start and while loading, then smooth play.
        assertTrue(b.play(4, hd, Decoder.HARDWARE, dropPerSecond = 40).isEmpty())
        assertTrue(b.play(10, hd, Decoder.HARDWARE, dropPerSecond = 40, clean = false).isEmpty())
        assertTrue(b.play(60, hd, Decoder.HARDWARE, dropPerSecond = 1).isEmpty())
    }

    @Test
    fun aFewDropsAreNotEnough() {
        val b = Box()
        // 0.5 a second: 10 in a window, under the minimum even though the share is small anyway.
        assertTrue(b.play(60, hd, Decoder.HARDWARE, dropPerSecond = 0).isEmpty())
        val judge = DecoderJudge(windowMs = 20_000, settleMs = 0)
        var dropped = 0L
        var shown = 0L
        for (s in 1..25) { if (s % 2 == 0) dropped++; shown += 5; judge.onSample(s * 1_000L, hd, Decoder.HARDWARE, true, dropped, shown, true).let { assertEquals(Action.None, it) } }
    }

    @Test
    fun withoutAnotherDecoderNothingIsTried() {
        val b = Box()
        assertTrue(b.play(60, sd, Decoder.HARDWARE, dropPerSecond = 20, otherExists = false).isEmpty())
        assertNull(b.judge.want(sd))
    }

    @Test
    fun eachKindOfVideoIsJudgedOnItsOwnAndATrialCarriesOverToTheNextChannel() {
        val b = Box()
        b.play(30, hd, Decoder.HARDWARE, dropPerSecond = 20) // trial started on 1080p H.264
        // The viewer changed channel to SD MPEG-2 before the trial ended: judged separately.
        assertTrue(b.play(40, sd, Decoder.HARDWARE, dropPerSecond = 0).isEmpty())
        // A later 1080p H.264 channel starts on the trial decoder and finishes the trial.
        assertEquals(Decoder.SOFTWARE, b.judge.want(hd))
        val settled = b.play(30, hd, Decoder.SOFTWARE, dropPerSecond = 3).single() as Action.Settle
        assertEquals(Decoder.SOFTWARE, settled.keep)
    }

    @Test
    fun countsThatStartAgainAreNotMisread() {
        val judge = DecoderJudge(windowMs = 10_000, settleMs = 0)
        assertEquals(Action.None, judge.onSample(1_000, hd, Decoder.HARDWARE, true, 500, 1_000, true))
        // The renderer started counting from 0 again (a new decoder): a fresh window, not a negative one.
        for (s in 2..12) assertEquals(Action.None, judge.onSample(s * 1_000L, hd, Decoder.HARDWARE, true, 0, (s - 2) * 50L, true))
    }

    @Test
    fun decoderNamesSayTheirKind() {
        assertTrue(DecoderKind.software("c2.android.avc.decoder"))
        assertTrue(DecoderKind.software("OMX.google.h264.decoder"))
        assertTrue(DecoderKind.software("ffmpegVideo"))
        assertFalse(DecoderKind.software("c2.mtk.avc.decoder"))
        assertFalse(DecoderKind.software("OMX.amlogic.avc.decoder.awesome2"))
        assertEquals("30%", DecoderJudge.percent(0.3f))
    }
}
