package app.tiviate.ui.player

import androidx.media3.exoplayer.ExoPlayer
import app.tiviate.player.CallGate
import java.util.Collections
import java.util.WeakHashMap

/**
 * Sedate box-fixes (P2): what Back from multi-view shows full screen.
 *
 * Round 4 on the Streamer: Back with the focus on tile 2 came out on tile 2's channel. The main player was told to open
 * that channel while tile 2's own connection was still open (two more connections to it), the proxy marked the source
 * bad, the main channel was dropped, the screen stayed black for 27 s, and the start then landed on the software decoder.
 *
 * Now Back returns to the main picture: the main player's channel, which kept playing the whole time, so nothing is
 * opened and nothing reconnects. Only when the viewer made another tile the main picture (in a layout with a big
 * picture whose tile is not the main player's), or the main picture was emptied, does the main player open a channel,
 * and only after every tile has let go of its connection.
 */
internal data class MultiViewExit(val tile: Int, val tune: Boolean) {
    companion object {
        /**
         * [order]: the tile at each position (position 0 is the big picture in layouts that have one, [hasMain]);
         * [filled]: whether each tile has a channel; [mainTile]: the tile showing the main player, if any.
         * Null: no channel anywhere (Back only leaves).
         */
        fun of(order: List<Int>, filled: List<Boolean>, mainTile: Int?, hasMain: Boolean): MultiViewExit? {
            val big = order.firstOrNull()?.takeIf { hasMain && filled.getOrElse(it) { false } }
            if (big != null) return MultiViewExit(big, tune = big != mainTile)
            if (mainTile != null && filled.getOrElse(mainTile) { false }) return MultiViewExit(mainTile, tune = false)
            val first = order.firstOrNull { filled.getOrElse(it) { false } } ?: return null
            return MultiViewExit(first, tune = true)
        }
    }
}

/**
 * Sedate box-fixes (P2): each tile player's own requests, so leaving multi-view closes their connections at once (a stop
 * alone lets Media3 close them on its own thread, after a blocked read times out: up to 10 s next to the new one).
 */
internal object TileCalls {
    private val gates: MutableMap<ExoPlayer, CallGate> = Collections.synchronizedMap(WeakHashMap())

    fun register(player: ExoPlayer, gate: CallGate) { gates[player] = gate }

    /** Stops [players] and closes every connection they still hold; how many were open. */
    fun stopAll(players: Collection<ExoPlayer>): Int = players.sumOf { p ->
        val open = gates[p]?.snapshot().orEmpty()
        p.stop()
        CallGate.close(open)
    }
}
