package app.tiviate.ui.player

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.tiviate.data.StallReconnectWait
import app.tiviate.player.StallReconnect
import kotlinx.coroutines.delay

/**
 * Sedate TV (reddit-fixes, report A): "Reconnect a stalled channel after" for one multi-view tile's own player. A tile that
 * has played and whose picture then stands still for the chosen wait lets go of its connection, then opens it again. With
 * Automatic or Off a tile keeps its own rules as before (errors and "no picture" are still handled by the tile).
 *
 * [active]: the tile is on screen and not waiting for the PIN or for OK after it stopped trying. [onGiveUp]: reconnecting
 * did not help; the tile stops and shows its retry icon (OK tries again).
 */
@OptIn(UnstableApi::class)
@Composable
internal fun TileStallWatch(player: ExoPlayer?, active: Boolean, wait: StallReconnectWait, tile: Int, name: String?, onGiveUp: () -> Unit) {
    val on by rememberUpdatedState(active)
    val giveUp by rememberUpdatedState(onGiveUp)
    LaunchedEffect(player, wait) {
        val base = wait.waitMs ?: return@LaunchedEffect
        val p = player ?: return@LaunchedEffect
        val policy = StallReconnect()
        var played = false
        var item = p.currentMediaItem
        while (true) {
            delay(1_000)
            if (p.currentMediaItem !== item) { item = p.currentMediaItem; played = false; policy.reset() }
            if (p.isPlaying) played = true
            val eligible = on && played && p.playWhenReady && p.playbackState != Player.STATE_IDLE
            val frames = if (p.videoFormat == null) null
                else p.videoDecoderCounters?.let { it.ensureUpdated(); (it.renderedOutputBufferCount + it.skippedOutputBufferCount).toLong() }
            val sample = StallReconnect.Sample(android.os.SystemClock.elapsedRealtime(), eligible, frames, p.currentPosition, p.playbackState == Player.STATE_BUFFERING)
            when (val d = policy.onSample(base, sample, allowResume = false)) {
                is StallReconnect.Decision.Reconnect -> {
                    app.tiviate.data.EventLog.note("Multi-view", "tile ${tile + 1} ($name): " + StallReconnect.describe(d, base))
                    // The old connection goes first (one-connection lines), then the tile opens it again at the live edge.
                    p.stop()
                    delay(RECONNECT_PAUSE_MS)
                    if (on) { p.seekToDefaultPosition(); p.prepare(); p.play() }
                }
                is StallReconnect.Decision.GiveUp -> {
                    app.tiviate.data.EventLog.note("Multi-view", "tile ${tile + 1} ($name): " + StallReconnect.describe(d))
                    p.stop()
                    giveUp()
                }
                else -> Unit
            }
        }
    }
}

/** A tile's pause between letting go of its connection and opening it again. */
private const val RECONNECT_PAUSE_MS = 1_000L
