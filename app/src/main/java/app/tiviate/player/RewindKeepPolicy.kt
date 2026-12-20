package app.tiviate.player

/**
 * Sedate TV, rewind across channels: the rules for channels left behind with Rewind live TV on. Up to
 * [Config.channels] recent channels keep their rewind buffer for [Config.keepForMs] after the viewer leaves them, so
 * zapping back still lets the viewer go back in them.
 *
 * A kept channel is [Mode.LIVE] (it stays connected and keeps filling) when its provider line has a connection to
 * spare after the viewer's own channel, recordings and other kept channels; else [Mode.FROZEN]: it keeps what it had,
 * without a connection, and joins live again when the viewer comes back. Recordings always come first. A line that
 * refused an extra connection (or pushed a kept one off as the viewer's channel started) gets frozen channels only for
 * [REFUSED_PAUSE_MS]. The disk cap is shared; the oldest kept channel goes first.
 *
 * Pure: the clock, the lines and the sizes come in, so it is unit-tested ([RewindKeepPolicyTest]). [RewindChannels]
 * does what it decides to the buffers. Not thread-safe: used from the player's thread.
 */
class RewindKeepPolicy(private val now: () -> Long) {
    /** The viewer's settings: how many channels besides the one on screen, and for how long after leaving them. */
    data class Config(val channels: Int, val keepForMs: Long)

    /** A provider line as it stands: its connection limit (null: not known) and the connections that come first on it (recordings). */
    data class Line(val limit: Int?, val elsewhere: Int)

    enum class Mode { LIVE, FROZEN }

    data class Kept(val link: String, val playlistId: Long?, val leftAtMs: Long, val mode: Mode)

    /** [keep]: how the channel just left is kept (null: not kept, the caller lets it go). [drop]: buffers to delete. [freeze]: buffers to disconnect. */
    data class Plan(val keep: Mode? = null, val drop: List<String> = emptyList(), val freeze: List<String> = emptyList())

    /** Oldest first. */
    private val kept = ArrayList<Kept>()
    private val refusedUntil = HashMap<Long?, Long>()
    private val startedAt = HashMap<Long?, Long>()
    /** Sedate TV (playback-fix): lines seen carrying two connections at once in this run (multi-view, a recording next to live). */
    private val provenTwo = HashSet<Long?>()

    /**
     * [playlistId] was seen carrying two connections at once (two multi-view tiles playing, or a recording next to the
     * viewer's channel): with an unknown limit, a kept channel may stay connected on it, and a pause it was given ends.
     */
    fun proveTwo(playlistId: Long?) {
        if (provenTwo.add(playlistId)) refusedUntil.remove(playlistId)
    }

    /**
     * Sedate TV (playback-fix): the viewer's new channel on [playlistId] gave no first picture within a few seconds while
     * kept channels on its line were connected. Robert's proxy never refuses a connection, it stalls, so this counts as a
     * refusal: they are frozen at once (returned; the caller starts the viewer's channel again) and the line keeps only
     * frozen channels for the rest of the run, unless it is later seen carrying two connections ([proveTwo]).
     */
    fun startStalled(playlistId: Long?): List<String> {
        if (kept.none { it.playlistId == playlistId && it.mode == Mode.LIVE }) return emptyList()
        provenTwo.remove(playlistId)
        return refused(playlistId)
    }

    val channels: List<Kept> get() = kept.toList()

    /** [playlistId] refused an extra connection lately: kept channels on it are frozen. */
    fun coolingDown(playlistId: Long?): Boolean = (refusedUntil[playlistId] ?: Long.MIN_VALUE) > now()

    /** The viewer's channel (re)connects on [playlistId]: a kept channel dropped just after was pushed off by the provider. */
    fun started(playlistId: Long?) {
        startedAt[playlistId] = now()
    }

    /**
     * The viewer leaves [link] (on [playlistId]) after [watchedMs], for a channel on [current]. [connected]: its buffer
     * still holds its connection (a stopped one can only be kept frozen).
     */
    fun leave(link: String, playlistId: Long?, watchedMs: Long, connected: Boolean, config: Config, current: Long?, line: (Long?) -> Line): Plan {
        kept.removeAll { it.link == link }
        if (config.channels <= 0 || watchedMs < MIN_WATCHED_MS) return Plan(drop = trimTo(config.channels))
        val mode = if (connected && liveAllowed(playlistId, current, line)) Mode.LIVE else Mode.FROZEN
        kept.add(Kept(link, playlistId, now(), mode))
        return Plan(keep = mode, drop = trimTo(config.channels))
    }

    /** The viewer is back on [link]: its kept buffer, if any, is handed back and no longer counted here. */
    fun take(link: String): Kept? {
        val i = kept.indexOfFirst { it.link == link }
        return if (i < 0) null else kept.removeAt(i)
    }

    /**
     * The viewer's new channel on [playlistId] couldn't start ([httpCode]: the provider's answer, null for none). With
     * kept channels connected on that line, it was the provider refusing one connection too many: they are frozen (the
     * list returned; the caller then tries again) and the line is left alone for a while. A missing link (404, 410) isn't that.
     */
    fun startFailed(playlistId: Long?, httpCode: Int?): List<String> {
        if (httpCode == 404 || httpCode == 410) return emptyList()
        if (kept.none { it.playlistId == playlistId && it.mode == Mode.LIVE }) return emptyList()
        provenTwo.remove(playlistId)
        return refused(playlistId)
    }

    /**
     * A connected kept channel lost its connection (it is frozen now). Just after the viewer's channel started (or just
     * after it was left), the provider pushed it off: the line allows no more, so the others on it are frozen too (returned).
     */
    fun lost(link: String): List<String> {
        val i = kept.indexOfFirst { it.link == link }
        if (i < 0) return emptyList()
        val k = kept[i]
        kept[i] = k.copy(mode = Mode.FROZEN)
        val t = now()
        val pushedOff = t - k.leftAtMs <= PUSHED_OFF_MS || (startedAt[k.playlistId]?.let { t - it <= PUSHED_OFF_MS } ?: false)
        return if (pushedOff) refused(k.playlistId) else emptyList()
    }

    /**
     * Every few seconds: channels past their time or over the count go; connected ones over their line's connections
     * (a recording started) are frozen, oldest first; then, while all buffers together are over [capBytes], the oldest
     * kept channel goes ([bytes] per kept link, [currentBytes] for the viewer's channel, which is never dropped here).
     */
    fun review(config: Config, current: Long?, line: (Long?) -> Line, bytes: (String) -> Long, currentBytes: Long, capBytes: Long): Plan {
        val t = now()
        val drop = ArrayList<String>()
        kept.removeAll { k -> (t - k.leftAtMs >= config.keepForMs).also { if (it) drop += k.link } }
        drop += trimTo(config.channels)
        val freeze = ArrayList<String>()
        for (playlistId in kept.filter { it.mode == Mode.LIVE }.map { it.playlistId }.distinct()) {
            val room = liveRoom(playlistId, current, line(playlistId))
            for (i in kept.indices) {
                val k = kept[i]
                if (k.playlistId != playlistId || k.mode != Mode.LIVE) continue
                // The newest connected ones keep their place: the oldest is frozen first.
                val live = kept.count { it.playlistId == playlistId && it.mode == Mode.LIVE }
                if (live <= room) break
                kept[i] = k.copy(mode = Mode.FROZEN)
                freeze += k.link
            }
        }
        var total = currentBytes + kept.sumOf { bytes(it.link) }
        while (total > capBytes && kept.isNotEmpty()) {
            val old = kept.removeAt(0)
            total -= bytes(old.link)
            drop += old.link
        }
        return Plan(drop = drop, freeze = freeze)
    }

    /** Everything goes (the player stopped, Rewind was turned off). */
    fun clear(): List<String> = kept.map { it.link }.also { kept.clear() }

    /** A connected kept channel that stopped taking its stream in (reconnecting, erroring, no new part): frozen, never reconnected. */
    fun stalled(link: String): Boolean {
        val i = kept.indexOfFirst { it.link == link && it.mode == Mode.LIVE }
        if (i < 0) return false
        kept[i] = kept[i].copy(mode = Mode.FROZEN)
        return true
    }

    private fun refused(playlistId: Long?): List<String> {
        refusedUntil[playlistId] = now() + REFUSED_PAUSE_MS
        val froze = ArrayList<String>()
        for (i in kept.indices) {
            val k = kept[i]
            if (k.playlistId == playlistId && k.mode == Mode.LIVE) {
                kept[i] = k.copy(mode = Mode.FROZEN)
                froze += k.link
            }
        }
        return froze
    }

    /** One more connected channel on [playlistId] fits next to the viewer's, the recordings and the ones already kept. */
    private fun liveAllowed(playlistId: Long?, current: Long?, line: (Long?) -> Line): Boolean =
        kept.count { it.playlistId == playlistId && it.mode == Mode.LIVE } < liveRoom(playlistId, current, line(playlistId))

    /** How many kept channels on [playlistId] may hold a connection. An unknown limit is tried, but never next to a recording. */
    private fun liveRoom(playlistId: Long?, current: Long?, l: Line): Int {
        if (coolingDown(playlistId)) return 0
        // Sedate TV (playback-fix, Robert: the new channel always wins): an unknown limit keeps channels frozen unless this
        // line has shown it carries two connections at once in this run.
        val limit = l.limit ?: return if (l.elsewhere == 0 && playlistId in provenTwo) Int.MAX_VALUE else 0
        // The viewer's channel: on this line, or not known (counted, to be safe).
        val viewer = if (current == null || current == playlistId) 1 else 0
        return (limit - l.elsewhere - viewer).coerceAtLeast(0)
    }

    private fun trimTo(count: Int): List<String> {
        val drop = ArrayList<String>()
        while (kept.size > count.coerceAtLeast(0)) drop += kept.removeAt(0).link
        return drop
    }

    companion object {
        /** A channel watched for less than this while zapping is never kept. */
        const val MIN_WATCHED_MS = 5_000L
        /** A kept channel that drops this soon after the viewer's channel started was pushed off by the provider. */
        const val PUSHED_OFF_MS = 20_000L
        /**
         * How long a line that refused an extra connection (or stalled the viewer's channel) gets frozen channels only:
         * Sedate TV (playback-fix) made it the rest of the run (it was 30 min); proving two connections ends it.
         */
        const val REFUSED_PAUSE_MS = Long.MAX_VALUE / 4
        /** Settings: "Channels kept for rewind" (0 = off, the default). */
        val CHANNEL_CHOICES = listOf(0, 1, 2, 3)
        /** Settings: "Keep for", in seconds. */
        val KEEP_FOR_SECONDS = listOf(30, 60, 120, 300, 600, 900)
        const val DEFAULT_KEEP_FOR_SECONDS = 300
    }
}
