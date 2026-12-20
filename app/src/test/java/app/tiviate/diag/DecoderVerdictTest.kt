package app.tiviate.diag

import app.tiviate.diag.DecoderVerdict.Failure
import app.tiviate.diag.DecoderVerdict.Kind
import app.tiviate.diag.DecoderVerdict.Path
import app.tiviate.diag.DecoderVerdict.Run
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate playback-diag: which decoder "Test This Channel" names best, and when it recommends no change. */
class DecoderVerdictTest {
    private fun ok(path: Path, first: Long = 1_200, rendered: Int = 250, dropped: Int = 0, rebuffers: Int = 0) =
        Run(path, null, first, rendered, dropped, rebuffers, gotData = true, framesCounted = path != Path.HARDWARE_TUNNELED)

    @Test
    fun clearlyFewerDroppedFramesWins() {
        val r = DecoderVerdict.decide(listOf(ok(Path.HARDWARE), ok(Path.SOFTWARE, dropped = 60, rendered = 190)), false, 2, Path.SOFTWARE)
        assertEquals(DecoderVerdict.Result(Kind.BEST, Path.HARDWARE), r)
    }

    @Test
    fun theBestThatIsAlreadyInUseIsSaidSo() {
        val r = DecoderVerdict.decide(listOf(ok(Path.HARDWARE), ok(Path.SOFTWARE, dropped = 60, rendered = 190)), false, 2, Path.HARDWARE)
        assertEquals(DecoderVerdict.Result(Kind.ALREADY_BEST, Path.HARDWARE), r)
    }

    @Test
    fun aSmallDifferenceRecommendsNoChange() {
        val r = DecoderVerdict.decide(listOf(ok(Path.HARDWARE, first = 1_000, dropped = 2), ok(Path.SOFTWARE, first = 1_900, dropped = 6)), false, 2, Path.HARDWARE)
        assertEquals(Kind.NO_CHANGE, r.kind)
        // Two points of ratio but under ten frames: still too small.
        assertEquals(Kind.NO_CHANGE, DecoderVerdict.decide(listOf(ok(Path.HARDWARE, rendered = 100), ok(Path.SOFTWARE, rendered = 92, dropped = 8)), false, 2, Path.HARDWARE).kind)
        // One more pause to load is the network as likely as the decoder.
        assertEquals(Kind.NO_CHANGE, DecoderVerdict.decide(listOf(ok(Path.HARDWARE), ok(Path.SOFTWARE, rebuffers = 1)), false, 2, Path.HARDWARE).kind)
    }

    @Test
    fun pausesAndThenStartTimeDecideWhenFramesAreEqual() {
        assertEquals(Path.SOFTWARE, DecoderVerdict.decide(listOf(ok(Path.HARDWARE, rebuffers = 2), ok(Path.SOFTWARE)), false, 2, Path.HARDWARE).best)
        assertEquals(Path.HARDWARE, DecoderVerdict.decide(listOf(ok(Path.HARDWARE, first = 900), ok(Path.SOFTWARE, first = 3_100)), false, 2, Path.HARDWARE).best)
    }

    @Test
    fun aFailedDecoderLosesToOneThatPlayed() {
        val r = DecoderVerdict.decide(listOf(Run(Path.HARDWARE, Failure.DECODER, gotData = true), ok(Path.SOFTWARE, dropped = 30)), false, 2, Path.HARDWARE)
        assertEquals(DecoderVerdict.Result(Kind.BEST, Path.SOFTWARE), r)
    }

    @Test
    fun nothingFromTheProviderIsAStreamProblemNotADecoderVerdict() {
        val r = DecoderVerdict.decide(listOf(Run(Path.HARDWARE, Failure.NO_DATA)), false, 2, Path.HARDWARE)
        assertEquals(Kind.STREAM_PROBLEM, r.kind)
        assertEquals(Kind.STREAM_PROBLEM, DecoderVerdict.decide(listOf(Run(Path.HARDWARE, Failure.STREAM_ERROR, gotData = true), Run(Path.SOFTWARE, Failure.FORMAT, gotData = true)), false, 2, Path.HARDWARE).kind)
    }

    @Test
    fun dataThatNoDecoderCouldShowIsSaidSo() {
        val r = DecoderVerdict.decide(listOf(Run(Path.HARDWARE, Failure.DECODER, gotData = true), Run(Path.SOFTWARE, Failure.NO_PICTURE, gotData = true)), false, 2, Path.HARDWARE)
        assertEquals(Kind.ALL_FAILED, r.kind)
    }

    @Test
    fun anAudioOnlyChannelHasNoVideoToTest() {
        assertEquals(Kind.NO_VIDEO, DecoderVerdict.decide(emptyList(), true, 2, Path.HARDWARE).kind)
    }

    @Test
    fun aDeviceWithOneDecoderShowsItsNumbersOnly() {
        val r = DecoderVerdict.decide(listOf(ok(Path.HARDWARE, dropped = 100)), false, 1, Path.HARDWARE)
        assertEquals(DecoderVerdict.Result(Kind.ONLY_ONE, Path.HARDWARE), r)
        assertEquals(Kind.ONLY_ONE, DecoderVerdict.decide(listOf(ok(Path.SOFTWARE)), false, 1, Path.HARDWARE).kind)
    }

    @Test
    fun tunneledPlaybackIsShownButNeverCompared() {
        val runs = listOf(ok(Path.HARDWARE, first = 2_000), ok(Path.SOFTWARE, first = 2_100), ok(Path.HARDWARE_TUNNELED, first = 300))
        assertEquals(Kind.NO_CHANGE, DecoderVerdict.decide(runs, false, 2, Path.HARDWARE).kind)
    }
}
