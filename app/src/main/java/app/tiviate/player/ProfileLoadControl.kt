package app.tiviate.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl

/**
 * Sedate TV (playback-fix): live TV loads as the "Buffer size" setting says ([live]); a file from the network uses
 * [BufferProfile.NETWORK_FILE]. The player is built once, so the profile is chosen per item through [profile], set
 * before each item is prepared. Everything else (the allocator, the back buffer) is the live control's.
 */
@OptIn(UnstableApi::class)
class ProfileLoadControl(private val live: DefaultLoadControl, private val capBytes: Int) : LoadControl {
    @Volatile var profile: BufferProfile = BufferProfile.LIVE
    @Volatile private var loading = false

    // Every call the player makes goes to the live control (Kotlin's "by" does not pass on Java's default methods).
    override fun onPrepared(playerId: androidx.media3.exoplayer.analytics.PlayerId) = live.onPrepared(playerId)
    override fun onTracksSelected(
        parameters: LoadControl.Parameters, trackGroups: androidx.media3.exoplayer.source.TrackGroupArray,
        trackSelections: Array<out androidx.media3.exoplayer.trackselection.ExoTrackSelection?>,
    ) = live.onTracksSelected(parameters, trackGroups, trackSelections)
    override fun onStopped(playerId: androidx.media3.exoplayer.analytics.PlayerId) = live.onStopped(playerId)
    override fun onReleased(playerId: androidx.media3.exoplayer.analytics.PlayerId) = live.onReleased(playerId)
    override fun getAllocator(playerId: androidx.media3.exoplayer.analytics.PlayerId) = live.getAllocator(playerId)
    override fun getBackBufferDurationUs(playerId: androidx.media3.exoplayer.analytics.PlayerId) = live.getBackBufferDurationUs(playerId)
    override fun retainBackBufferFromKeyframe(playerId: androidx.media3.exoplayer.analytics.PlayerId) = live.retainBackBufferFromKeyframe(playerId)
    override fun shouldContinuePreloading(
        playerId: androidx.media3.exoplayer.analytics.PlayerId, timeline: androidx.media3.common.Timeline,
        mediaPeriodId: androidx.media3.exoplayer.source.MediaSource.MediaPeriodId, bufferedDurationUs: Long,
    ) = live.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (profile == BufferProfile.LIVE) return live.shouldContinueLoading(parameters)
        val allocated = live.getAllocator(parameters.playerId).totalBytesAllocated
        loading = BufferProfile.keepLoading(parameters.bufferedDurationUs / 1000, allocated, capBytes, loading)
        return loading
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (profile == BufferProfile.LIVE) return live.shouldStartPlayback(parameters)
        val allocated = live.getAllocator(parameters.playerId).totalBytesAllocated
        return BufferProfile.mayStart(parameters.bufferedDurationUs / 1000, parameters.rebuffering, allocated, capBytes)
    }
}
