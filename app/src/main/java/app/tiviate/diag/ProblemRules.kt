package app.tiviate.diag

/**
 * Sedate TV (playback-diag): which playback records are problems, and the one plain reason shown for each. Pure: every
 * rule and every exception has its own JVM test (ProblemRulesTest).
 *
 * A start is a problem when:
 * - it showed no picture (or, for a radio channel, no sound) after [NO_PICTURE_MS] of waiting;
 * - it ended in an error;
 * - it dropped at least [DROP_RATIO] of its video frames, counted over at least [DROP_MIN_FRAMES] dropped frames and
 *   [DROP_MIN_PLAYED_MS] of playing;
 * - it paused to load [REBUFFER_COUNT] times or more, or for [REBUFFER_TOTAL_MS] or more in all.
 *
 * Not problems: a start stopped by the viewer (or by another channel, or by leaving the app) before its first picture
 * after less than [NO_PICTURE_MS] of waiting; time paused by the viewer, which the records never count as loading; and
 * pauses to load caused by the viewer moving in the stream.
 */
object ProblemRules {
    const val NO_PICTURE_MS = 45_000L
    const val DROP_RATIO = 0.05
    const val DROP_MIN_FRAMES = 50
    const val DROP_MIN_PLAYED_MS = 20_000L
    const val REBUFFER_COUNT = 3
    const val REBUFFER_TOTAL_MS = 20_000L

    enum class Reason { NO_PICTURE, ERROR, DROPPED_FRAMES, REBUFFERING }

    /** [template] is the English sentence (translated where shown, with [args]); [text] is it filled in, in English. */
    data class Problem(val reason: Reason, val template: String, val args: List<Any> = emptyList()) {
        val text: String get() = template.format(java.util.Locale.ROOT, *args.toTypedArray())
    }

    /** The first rule [r] breaks, in the order above; null when it played as it should. */
    fun classify(r: PlaybackRecord): Problem? {
        val shown = if (r.audioOnly) r.firstSoundMs else r.firstPictureMs
        if (shown == null && r.ended != PlaybackRecord.Ended.ERROR && r.totalMs >= NO_PICTURE_MS) {
            return Problem(Reason.NO_PICTURE, if (r.audioOnly) Copy.NO_SOUND else Copy.NO_PICTURE, listOf(r.totalMs / 1000))
        }
        if (r.ended == PlaybackRecord.Ended.ERROR) {
            return if (r.errorText.isNullOrBlank()) Problem(Reason.ERROR, Copy.ERROR_PLAIN) else Problem(Reason.ERROR, Copy.ERROR, listOf(r.errorText))
        }
        if (shown == null) return null // stopped or changed before it had waited long: not a failed start
        val frames = r.droppedFrames + r.renderedFrames
        if (r.droppedFrames >= DROP_MIN_FRAMES && r.playedMs >= DROP_MIN_PLAYED_MS && frames > 0 && r.droppedFrames.toDouble() / frames >= DROP_RATIO) {
            return Problem(Reason.DROPPED_FRAMES, Copy.DROPPED, listOf(percent(r.droppedFrames, frames)))
        }
        if (r.rebuffers >= REBUFFER_COUNT || r.rebufferMs >= REBUFFER_TOTAL_MS) {
            return Problem(Reason.REBUFFERING, if (r.rebuffers == 1) Copy.REBUFFERED_ONCE else Copy.REBUFFERED, if (r.rebuffers == 1) listOf(r.rebufferMs / 1000) else listOf(r.rebuffers, r.rebufferMs / 1000))
        }
        return null
    }

    /** A share of frames as a whole percent, at least 1 when any were dropped. */
    fun percent(dropped: Int, frames: Int): Int = if (frames <= 0 || dropped <= 0) 0 else ((dropped * 100.0 / frames).toInt()).coerceAtLeast(1)

    /** The English sentences (shown through t() and tf() by the screen). */
    object Copy {
        const val NO_PICTURE = "No picture after %d seconds."
        const val NO_SOUND = "No sound after %d seconds."
        const val ERROR = "Stopped with an error: %s"
        const val ERROR_PLAIN = "Stopped with an error."
        const val DROPPED = "Dropped %d%% of video frames."
        const val REBUFFERED = "Paused to load %1\$d times, %2\$d seconds in total."
        const val REBUFFERED_ONCE = "Paused to load once for %d seconds."

    }
}

/** The summary line over the records: starts in the last 24 hours, their median time to the first picture, how many were problems. */
data class RecordSummary(val starts: Int, val medianFirstPictureMs: Long?, val problems: Int) {
    companion object {
        const val DAY_MS = 24 * 60 * 60_000L

        fun of(records: List<PlaybackRecord>, nowMs: Long): RecordSummary {
            val day = records.filter { nowMs - it.atMs in 0..DAY_MS }
            val times = day.mapNotNull { it.firstPictureMs }.sorted()
            val median = when {
                times.isEmpty() -> null
                times.size % 2 == 1 -> times[times.size / 2]
                else -> (times[times.size / 2 - 1] + times[times.size / 2]) / 2
            }
            return RecordSummary(day.size, median, day.count { ProblemRules.classify(it) != null })
        }
    }
}
