package app.tiviate.player

/**
 * Sedate TV (live-speed, item 1): a live channel starts on less buffered media than the "Buffer size" setting asks for,
 * then the buffer grows to its normal size while it plays. A line (stream host) that pauses to load soon after such a
 * start waits for more next time, stepwise along [ladderMs], for the rest of the app run; a run of clean starts brings it
 * back down one step. Only the START threshold changes: the threshold after a pause to load (resume) stays the setting's.
 *
 * Pure and thread-safe (the player's load control asks from its playback thread). Turn it off with [ENABLED].
 */
class FastStartPolicy(
    private val ladderMs: List<Int> = LADDER_MS,
    val windowMs: Long = REBUFFER_WINDOW_MS,
    private val cleanStartsToStepDown: Int = CLEAN_STARTS_TO_STEP_DOWN,
) {
    private class Line { var step = 0; var clean = 0 }

    private val lines = HashMap<String, Line>()

    /** What a step change says, for the event log. */
    data class Change(val line: String, val fromMs: Int, val toMs: Int)

    /**
     * How much buffered media [line] waits for before it starts, or null when the setting's own start applies (no line,
     * fast start off, or a "Buffer size" the viewer set above [MAX_PRESET_START_MS] for a weak connection).
     */
    @Synchronized
    fun startMs(line: String?, presetStartMs: Int): Int? {
        if (!ENABLED || line == null || presetStartMs > MAX_PRESET_START_MS) return null
        return ladderMs[lines[line]?.step ?: 0]
    }

    /** [line] paused to load [sincePlayingMs] after it started: within the window the next start waits one step longer. */
    @Synchronized
    fun onRebuffer(line: String, sincePlayingMs: Long): Change? {
        if (!ENABLED || sincePlayingMs >= windowMs) return null
        val l = lines.getOrPut(line) { Line() }
        l.clean = 0
        if (l.step >= ladderMs.lastIndex) return null
        val from = ladderMs[l.step]
        l.step++
        return Change(line, from, ladderMs[l.step])
    }

    /** [line] played through the window without a pause to load. After enough of these in a row it steps back down. */
    @Synchronized
    fun onCleanStart(line: String): Change? {
        val l = lines[line] ?: return null
        if (l.step == 0) return null
        if (++l.clean < cleanStartsToStepDown) return null
        l.clean = 0
        val from = ladderMs[l.step]
        l.step--
        return Change(line, from, ladderMs[l.step])
    }

    companion object {
        /** Off: every live start waits for the "Buffer size" setting's own amount, as before. */
        const val ENABLED = true
        /** Buffered media before the first picture: 0.5 s first, then 1, 1.5 and 2.5 s on a line that pauses soon after starting. */
        val LADDER_MS = listOf(500, 1_000, 1_500, 2_500)
        /** A pause to load this soon after the start counts against the start threshold. */
        const val REBUFFER_WINDOW_MS = 10_000L
        /** Clean starts in a row before a line steps back down. */
        const val CLEAN_STARTS_TO_STEP_DOWN = 3
        /** Buffer sizes starting later than Medium's 1.5 s (Large, Very large) were chosen for weak connections: kept as set. */
        const val MAX_PRESET_START_MS = 1_500

        /** The app run's memory of every line (the main player and the multi-view tiles share it). */
        val shared = FastStartPolicy()

        /** The event-log line for a step change ([raised]: after a pause to load; else after clean starts). */
        fun describe(change: Change, raised: Boolean): String {
            fun s(ms: Int) = String.format(java.util.Locale.ROOT, "%.1f s", ms / 1000f)
            return if (raised) "Fast start: ${change.line} paused to load soon after starting; its channels now wait for ${s(change.toMs)} of media (was ${s(change.fromMs)})"
            else "Fast start: ${change.line} started cleanly $CLEAN_STARTS_TO_STEP_DOWN times; its channels wait for ${s(change.toMs)} again (was ${s(change.fromMs)})"
        }

        /** The line a link belongs to: its scheme, host and port. Null for local files (they need no fast start). */
        fun lineOf(url: String): String? {
            val scheme = url.substringBefore("://", "").lowercase()
            if (scheme != "http" && scheme != "https") return null
            val authority = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
            return if (authority.isEmpty()) null else "$scheme://${authority.lowercase()}"
        }
    }
}

/**
 * One player's starts, told to [FastStartPolicy]: when each start played, whether it paused to load within the window
 * (once per start), or went through it cleanly. Called from the player's playback thread and the main thread.
 */
class FastStartTracker(
    private val policy: FastStartPolicy,
    private val log: (FastStartPolicy.Change, Boolean) -> Unit = { c, raised -> app.tiviate.data.EventLog.note("Player", FastStartPolicy.describe(c, raised)) },
) {
    private var line: String? = null
    private var playingSince: Long? = null
    private var settled = false

    /** A new item starts ([line] null: not a live channel, the setting's own start applies). */
    @Synchronized
    fun begin(line: String?) {
        this.line = line
        playingSince = null
        settled = false
    }

    @Synchronized
    fun startMs(presetStartMs: Int): Int? = policy.startMs(line, presetStartMs)

    /** The player decided to start playing (not after a pause to load). */
    @Synchronized
    fun onStarted(nowMs: Long) {
        if (playingSince == null) playingSince = nowMs
    }

    /** The player is waiting to load again after it played. */
    @Synchronized
    fun onRebuffering(nowMs: Long) {
        val l = line ?: return
        val since = playingSince ?: return
        if (settled) return
        settled = true
        policy.onRebuffer(l, nowMs - since)?.let { log(it, true) }
    }

    /** Called often while loading: a start that got through the window cleanly counts once. */
    @Synchronized
    fun tick(nowMs: Long) {
        val l = line ?: return
        val since = playingSince ?: return
        if (settled || nowMs - since < policy.windowMs) return
        settled = true
        policy.onCleanStart(l)?.let { log(it, false) }
    }
}
