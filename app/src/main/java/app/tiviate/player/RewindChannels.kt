package app.tiviate.player

import java.io.File

/**
 * Sedate TV, rewind across channels: the rewind buffers of recent channels the viewer left, around the engine's own
 * buffer for the channel on screen. [RewindKeepPolicy] decides; this does it to the [LiveBuffer]s: a connected kept
 * channel goes on filling in the background (and never reconnects), a frozen one keeps its files without a connection,
 * a dropped one is deleted. Each buffer has its own folder in the cache ([freeDir]). Used from the player's thread.
 */
class RewindChannels(private val root: File, now: () -> Long) {
    private val policy = RewindKeepPolicy(now)

    private class Entry(val buffer: LiveBuffer, val local: String)

    private val entries = HashMap<String, Entry>()

    init {
        // Kept channels' folders left by a killed run (the first folder is cleared by the buffer that uses it).
        Thread { DIRS.drop(1).forEach { File(root, it).deleteRecursively() } }.start()
    }

    /** The kept channels' links, oldest first. */
    val keptLinks: List<String> get() = policy.channels.map { it.link }

    fun mode(link: String): RewindKeepPolicy.Mode? = policy.channels.firstOrNull { it.link == link }?.mode

    val isEmpty: Boolean get() = entries.isEmpty()

    /** The buffer [link] is kept in, for tests. */
    internal fun buffer(link: String): LiveBuffer? = entries[link]?.buffer

    /** A folder for a new buffer: not [current]'s and no kept channel's. */
    fun freeDir(current: LiveBuffer?): File =
        DIRS.map { File(root, it) }.first { d -> d != current?.dir && entries.values.none { it.buffer.dir == d } }

    /**
     * The viewer leaves [link], playing from [buffer] as [local], after [watchedMs], for a channel on [current]. True when it
     * is kept (the buffer is this class's now); false: the caller does with it as before.
     */
    fun leave(
        buffer: LiveBuffer, link: String, local: String, playlistId: Long?, watchedMs: Long, current: Long?,
        config: RewindKeepPolicy.Config, line: (Long?) -> RewindKeepPolicy.Line,
    ): Boolean {
        entries.remove(link)?.takeIf { it.buffer !== buffer }?.buffer?.clear()
        val plan = policy.leave(link, playlistId, watchedMs, buffer.alive, config, current, line)
        apply(plan)
        when (plan.keep) {
            null -> return false
            RewindKeepPolicy.Mode.LIVE -> buffer.background = true
            RewindKeepPolicy.Mode.FROZEN -> buffer.stop() // what it has stays; the connection goes before the next channel opens one
        }
        entries[link] = Entry(buffer, local)
        return true
    }

    /**
     * The viewer is back on [link]: its kept buffer and, while still connected, its list to play at once (null: frozen, to
     * be started again with keep). A buffer of another window length (the setting changed) is let go.
     */
    fun take(link: String, windowMs: Long): Pair<LiveBuffer, String?>? {
        policy.take(link)
        val e = entries.remove(link) ?: return null
        if (e.buffer.windowMs != windowMs) {
            e.buffer.clear()
            return null
        }
        e.buffer.background = false
        return e.buffer to e.local.takeIf { e.buffer.alive }
    }

    /** The viewer's channel (re)connects on [playlistId]. */
    fun started(playlistId: Long?) = policy.started(playlistId)

    /** The viewer's channel couldn't start; true when kept channels on its line were connected and are frozen now (start it again). */
    fun startFailed(playlistId: Long?, httpCode: Int?): Boolean = policy.startFailed(playlistId, httpCode).also { freeze(it) }.isNotEmpty()

    /** Sedate TV (playback-fix): the viewer's channel on [playlistId] is slow to start while kept ones are connected: they are frozen. */
    fun startStalled(playlistId: Long?): Boolean = policy.startStalled(playlistId).also { freeze(it) }.isNotEmpty()

    /** Sedate TV (playback-fix): a kept channel on [playlistId] holds a connection now. */
    fun hasConnected(playlistId: Long?): Boolean = policy.channels.any { it.playlistId == playlistId && it.mode == RewindKeepPolicy.Mode.LIVE }

    /** Sedate TV (playback-fix): [playlistId] carried two connections at once ([RewindKeepPolicy.proveTwo]). */
    fun proveTwo(playlistId: Long?) = policy.proveTwo(playlistId)

    /** Every few seconds while channels are kept: connections lost, time over, recordings, the shared disk cap. */
    fun review(config: RewindKeepPolicy.Config, current: Long?, line: (Long?) -> RewindKeepPolicy.Line, currentBytes: Long, nowMs: Long = System.currentTimeMillis()) {
        for (k in policy.channels) {
            if (k.mode == RewindKeepPolicy.Mode.LIVE && entries[k.link]?.buffer?.alive != true) freeze(policy.lost(k.link))
            // Sedate TV (playback-fix): connected but no new part for a while (reconnecting, a stuck feed): frozen, its connection closed.
            else if (k.mode == RewindKeepPolicy.Mode.LIVE && entries[k.link]?.buffer?.let { nowMs - it.lastAddedMs > KEPT_STALL_MS } == true && policy.stalled(k.link)) freeze(listOf(k.link))
        }
        val ours = currentBytes + entries.values.sumOf { it.buffer.bytesKept }
        val cap = minOf(LiveBuffer.MAX_BYTES, (root.usableSpace + ours) / 2)
        apply(policy.review(config, current, line, { entries[it]?.buffer?.bytesKept ?: 0L }, currentBytes, cap))
    }

    /** Everything goes: the player stopped (multi-view, Stop, the app closing) or Rewind live TV was turned off. */
    fun clear() {
        policy.clear()
        entries.values.forEach { it.buffer.clear() }
        entries.clear()
    }

    private fun apply(plan: RewindKeepPolicy.Plan) {
        plan.drop.forEach { entries.remove(it)?.buffer?.clear() }
        freeze(plan.freeze)
    }

    private fun freeze(links: List<String>) = links.forEach { entries[it]?.buffer?.stop() }

    companion object {
        /** The channel on screen plus up to three kept: one folder each. */
        val DIRS = listOf("live", "live1", "live2", "live3")
        /** Sedate TV (playback-fix): a connected kept channel with no new part for this long is frozen. */
        const val KEPT_STALL_MS = 15_000L
    }
}
