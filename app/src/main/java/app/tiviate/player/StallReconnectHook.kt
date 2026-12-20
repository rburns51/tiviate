package app.tiviate.player

import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.tiviate.data.StallReconnectWait

/**
 * Sedate TV (reddit-fixes, report A): applies [StallReconnect] to [Media3Engine]'s live channel, once a second from its
 * tick. Kept out of the engine so its own code changes by one line there.
 */
@OptIn(UnstableApi::class)
internal object StallReconnectHook {
    /** What the engine knows about the item playing now. */
    data class Facts(
        val channelKey: String,
        val url: String,
        val fromBuffer: Boolean,
        val paused: Boolean,
        val rewound: Boolean,
        val handingOver: Boolean,
        /** The hardware decoder plays and the frozen-picture fallback to software may still act. */
        val decoderMayFix: Boolean,
        val tunnelled: Boolean,
        val choice: StallReconnectWait,
        val resumeAtMs: Long,
    )

    /**
     * One sample. [liveThatPlayed]: a live channel (not a film, an archive or a recording) that has played. True when the
     * setting decides for this channel now (a chosen wait or Off, after the first frame of its latest start): the engine's
     * Automatic rules ([LiveStall] and the watchdog's frozen-picture reconnect) then stay out of the way.
     */
    fun sample(engine: Media3Engine, nowMs: Long, p: ExoPlayer, liveThatPlayed: Boolean, preparing: Boolean): Boolean {
        val f = engine.stallFacts() ?: return false
        val policy = engine.stallReconnect
        // A new channel starts over; a new connection on the same one waits for its first frame (the back-off is kept).
        if (f.channelKey != engine.stallKey) { engine.stallKey = f.channelKey; policy.reset() }
        if (engine.startCount != engine.stallStarts) { engine.stallStarts = engine.startCount; policy.onStarted() }
        if (f.choice == StallReconnectWait.AUTOMATIC || !liveThatPlayed) return false
        val buffering = p.playbackState == Player.STATE_BUFFERING
        val listStream = f.fromBuffer || p.currentMediaItem?.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8
        val frames = if (p.videoFormat == null || f.tunnelled) null
            else p.videoDecoderCounters?.let { it.ensureUpdated(); (it.renderedOutputBufferCount + it.skippedOutputBufferCount).toLong() }
        val eligible = !preparing && !f.paused && !f.rewound && engine.inForeground && !f.handingOver && p.mediaItemCount > 0
        // A picture frozen while the sound plays on is first the decoder's to fix (software decoder): a short wait waits for it.
        val base = f.choice.waitMs?.let { if (!buffering && f.decoderMayFix && frames != null) maxOf(it, DECODER_FIRST_MS) else it }
        val sample = StallReconnect.Sample(
            nowMs, eligible, frames, p.currentPosition, buffering,
            canResumeInPlace = listStream && p.totalBufferedDuration >= f.resumeAtMs + LiveStall.RESUME_MARGIN_MS,
        )
        when (val d = policy.onSample(base, sample, allowResume = true)) {
            StallReconnect.Decision.None -> Unit
            StallReconnect.Decision.ResumeInPlace -> {
                app.tiviate.data.EventLog.note("Player", "Live: the picture stopped with ${p.totalBufferedDuration / 1000} s in hand: carrying on from the same place, no new connection")
                p.seekTo(p.currentPosition)
            }
            is StallReconnect.Decision.Reconnect -> {
                app.tiviate.data.EventLog.note("Player", StallReconnect.describe(d, f.choice.waitMs ?: d.waitMs))
                engine.reconnectClosingFirst(f.fromBuffer, f.url)
            }
            is StallReconnect.Decision.GiveUp -> {
                app.tiviate.data.EventLog.note("Player", StallReconnect.describe(d))
                engine.stallGiveUp()
            }
        }
        return policy.armed && sample.eligible
    }

    /** The frozen-picture fallback acts after about 6 s; a picture frozen with the sound playing waits this long first. */
    const val DECODER_FIRST_MS = 8_000L
}
