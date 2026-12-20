package app.tiviate.diag

/**
 * Sedate TV (playback-diag): "Test This Channel" played the channel for about ten seconds on each video path; this says
 * which decoder did best, or that the difference is too small to change anything. Pure (DecoderVerdictTest).
 *
 * Only the hardware and the software decoder are compared. The hardware decoder with tunneled playback is shown for
 * information: its frames cannot be counted by the app, so it is never named best.
 */
object DecoderVerdict {
    enum class Path { HARDWARE, SOFTWARE, HARDWARE_TUNNELED }

    enum class Failure {
        /** Nothing arrived from the provider. */
        NO_DATA,
        /** The provider answered with an error, or the connection broke. */
        STREAM_ERROR,
        /** The stream's format cannot be read on this device. */
        FORMAT,
        /** The decoder could not be set up or failed while decoding. */
        DECODER,
        /** Data arrived and the decoder was set up, but no picture came in time. */
        NO_PICTURE,
    }

    data class Run(
        val path: Path,
        val failure: Failure? = null,
        val firstPictureMs: Long? = null,
        val rendered: Int = 0,
        val dropped: Int = 0,
        val rebuffers: Int = 0,
        val rebufferMs: Long = 0,
        /** Frames can be counted (not with tunneled playback). */
        val framesCounted: Boolean = true,
        val decoder: String? = null,
        /** Data reached the player at all. */
        val gotData: Boolean = false,
    ) {
        val ok: Boolean get() = failure == null && firstPictureMs != null
        val dropRatio: Double get() = if (rendered + dropped <= 0) 0.0 else dropped.toDouble() / (rendered + dropped)
    }

    enum class Kind {
        /** [Result.best] did clearly better than the decoder this channel uses now. */
        BEST,
        /** [Result.best] did clearly better, and this channel already uses it. */
        ALREADY_BEST,
        /** Both played and the difference is too small to matter: no change is recommended. */
        NO_CHANGE,
        /** This device has one decoder for the stream's format: its numbers, no comparison. */
        ONLY_ONE,
        /** Nothing played on any decoder and no picture data arrived: a provider or stream problem, not a decoder verdict. */
        STREAM_PROBLEM,
        /** Data arrived, but no decoder could show it. */
        ALL_FAILED,
        /** The channel has no video. */
        NO_VIDEO,
    }

    data class Result(val kind: Kind, val best: Path? = null)

    /** A difference in the share of dropped frames that matters: two points, and at least [DROP_MIN_FRAMES] frames. */
    const val DROP_RATIO_MARGIN = 0.02
    const val DROP_MIN_FRAMES = 10
    /** Pauses to load: two more in ten seconds is a real difference (one can be the network). */
    const val REBUFFER_MARGIN = 2
    /** Time to the first picture: two seconds or more. */
    const val FIRST_PICTURE_MARGIN_MS = 2_000L

    /**
     * [runs]: every run made; [audioOnly]: the stream turned out to have no video; [decoders]: how many video decoders the
     * device has for the stream's format (1: only one to test); [current]: what the channel uses now (hardware or software).
     */
    fun decide(runs: List<Run>, audioOnly: Boolean, decoders: Int, current: Path): Result {
        if (audioOnly) return Result(Kind.NO_VIDEO)
        val compared = runs.filter { it.path != Path.HARDWARE_TUNNELED }
        val ok = compared.filter { it.ok }
        if (ok.isEmpty()) {
            val anyData = runs.any { it.gotData && it.failure != Failure.NO_DATA && it.failure != Failure.STREAM_ERROR && it.failure != Failure.FORMAT }
            return Result(if (anyData) Kind.ALL_FAILED else Kind.STREAM_PROBLEM)
        }
        if (decoders <= 1 || compared.size == 1) return Result(Kind.ONLY_ONE, ok.first().path)
        val best = when {
            ok.size == 1 -> ok.single()
            else -> better(ok[0], ok[1]) ?: return Result(Kind.NO_CHANGE)
        }
        return Result(if (best.path == current) Kind.ALREADY_BEST else Kind.BEST, best.path)
    }

    /** The clearly better of two runs that both played, or null when the difference does not matter. */
    fun better(a: Run, b: Run): Run? {
        if (a.framesCounted && b.framesCounted) {
            val ratio = a.dropRatio - b.dropRatio
            val frames = a.dropped - b.dropped
            if (kotlin.math.abs(ratio) >= DROP_RATIO_MARGIN && kotlin.math.abs(frames) >= DROP_MIN_FRAMES) return if (ratio < 0) a else b
        }
        val pauses = a.rebuffers - b.rebuffers
        if (kotlin.math.abs(pauses) >= REBUFFER_MARGIN) return if (pauses < 0) a else b
        val first = (a.firstPictureMs ?: Long.MAX_VALUE) - (b.firstPictureMs ?: Long.MAX_VALUE)
        if (kotlin.math.abs(first) >= FIRST_PICTURE_MARGIN_MS) return if (first < 0) a else b
        return null
    }
}
