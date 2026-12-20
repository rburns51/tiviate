package app.tiviate.player

/**
 * Sedate TV (reddit-fixes, report B1): a video decoder that says it can play a channel but drops many frames (choppy,
 * stuttering) is swapped for the other one once, and the better one is remembered for that kind of video (codec and
 * picture size) for the rest of the app run.
 *
 * - Frames are counted only while the channel plays cleanly: not loading, not in the first [SETTLE_MS] after a start, a
 *   decoder change or a load. A start drops a few frames on every box.
 * - Over each [WINDOW_MS] of clean play, more than [BAD_SHARE] of the frames dropped (and at least [MIN_DROPPED]) is bad.
 * - Bad on the decoder in use, with another decoder on the box for that video: the other one is tried ([Action.TryOther]).
 *   It is measured the same way, and kept only if it drops clearly fewer ([BETTER_BY]); otherwise the first comes back.
 *   Either way the choice is fixed for that kind of video until the app restarts: never back and forth.
 * - A later channel of the same kind starts on the remembered decoder ([want]), so nothing is tried twice.
 *
 * Pure: the engine samples it once a second. Kinds are keyed by [key].
 */
class DecoderJudge(
    private val windowMs: Long = WINDOW_MS,
    private val settleMs: Long = SETTLE_MS,
) {
    enum class Decoder { HARDWARE, SOFTWARE }

    sealed interface Action {
        data object None : Action
        /** Switch to [to] for this video; [share] of the frames dropped on the decoder in use. */
        data class TryOther(val to: Decoder, val share: Float) : Action
        /** The trial is over: [keep] is the decoder this kind of video plays on from now on (switch if it is not in use). */
        data class Settle(val keep: Decoder, val tried: Float, val before: Float) : Action
    }

    private class Trial(val from: Decoder, val fromShare: Float)

    /** The decoder each kind of video plays on for this app run, once decided. */
    private val remembered = HashMap<String, Decoder>()
    private val trials = HashMap<String, Trial>()

    private var key: String? = null
    private var decoder: Decoder? = null
    private var cleanSince: Long? = null
    private var windowStart: Long? = null
    private var baseDropped = 0L
    private var baseShown = 0L

    /** The decoder [key] plays on, when it was decided in this run (a trial in progress counts as its trial decoder). */
    fun want(key: String): Decoder? = remembered[key] ?: trials[key]?.let { other(it.from) }

    /** Decided for this kind of video already (no trial left). */
    fun decided(key: String): Boolean = key in remembered

    /** A new start, a seek or a decoder change: the counts begin again after [settleMs]. */
    fun restart() {
        cleanSince = null
        windowStart = null
    }

    /**
     * [key]: the kind of video ([keyOf]); null without video. [decoder]: the one in use. [clean]: playing and not loading.
     * [dropped], [shown]: the renderer's running counts. [otherExists]: the box has a decoder of the other kind for it.
     */
    fun onSample(nowMs: Long, key: String?, decoder: Decoder?, clean: Boolean, dropped: Long, shown: Long, otherExists: Boolean): Action {
        if (key == null || decoder == null) { this.key = null; restart(); return Action.None }
        if (key != this.key || decoder != this.decoder) {
            this.key = key
            this.decoder = decoder
            restart()
        }
        if (!clean) { restart(); return Action.None }
        val since = cleanSince ?: nowMs.also { cleanSince = it }
        if (nowMs - since < settleMs) return Action.None
        val start = windowStart
        if (start == null || dropped < baseDropped || shown < baseShown) {
            // The counts start here (or the renderer started counting again).
            windowStart = nowMs
            baseDropped = dropped
            baseShown = shown
            return Action.None
        }
        if (nowMs - start < windowMs) return Action.None
        val d = dropped - baseDropped
        val s = shown - baseShown
        windowStart = nowMs
        baseDropped = dropped
        baseShown = shown
        val share = if (d + s > 0) d.toFloat() / (d + s) else 0f
        val bad = d >= MIN_DROPPED && share > BAD_SHARE
        val trial = trials[key]
        if (trial != null && decoder != trial.from) {
            // The other decoder has had its window: keep the better one for good.
            trials.remove(key)
            val keep = if (share <= trial.fromShare * BETTER_BY) decoder else trial.from
            remembered[key] = keep
            return Action.Settle(keep, share, trial.fromShare)
        }
        if (!bad || key in remembered || key in trials || !otherExists) return Action.None
        trials[key] = Trial(decoder, share)
        return Action.TryOther(other(decoder), share)
    }

    private fun other(d: Decoder) = if (d == Decoder.HARDWARE) Decoder.SOFTWARE else Decoder.HARDWARE

    companion object {
        const val WINDOW_MS = 20_000L
        const val SETTLE_MS = 5_000L
        /** More than this share of frames dropped over a window is choppy. */
        const val BAD_SHARE = 0.10f
        const val MIN_DROPPED = 20L
        /** The tried decoder is kept only if it drops at most this fraction of what the first one did. */
        const val BETTER_BY = 0.5f

        /** The kind of video: its codec and picture size ("video/avc 1920x1080"). */
        fun keyOf(mime: String?, width: Int, height: Int): String? = mime?.let { "$it ${width}x$height" }

        fun percent(share: Float): String = "${(share * 100).toInt()}%"
    }
}

/** Sedate TV (reddit-fixes, report B1): which kind of decoder a decoder's name is, for the log and the stats. */
object DecoderKind {
    /** True for Android's own software decoders and FFmpeg; a box's hardware decoders have other names. */
    fun software(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.startsWith("c2.google.") || n.contains("ffmpeg") || n.contains(".sw.")
    }
}
