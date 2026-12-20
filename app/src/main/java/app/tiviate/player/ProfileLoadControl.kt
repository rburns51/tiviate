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
class ProfileLoadControl(
    private val live: DefaultLoadControl,
    private val capBytes: Int,
    // Sedate TV (live-speed): the "Buffer size" setting's start amount, and the fast start of live channels (FastStart.kt).
    private val liveStartMs: Int = DEFAULT_LIVE_START_MS,
    val fastStart: FastStartTracker = FastStartTracker(FastStartPolicy.shared),
    private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) : LoadControl {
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
        if (profile == BufferProfile.LIVE) return live.shouldContinueLoading(parameters).also { fastStart.tick(clock()) }
        val allocated = live.getAllocator(parameters.playerId).totalBytesAllocated
        loading = BufferProfile.keepLoading(parameters.bufferedDurationUs / 1000, allocated, capBytes, loading)
        return loading
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (profile == BufferProfile.LIVE) return liveStart(parameters)
        val allocated = live.getAllocator(parameters.playerId).totalBytesAllocated
        return BufferProfile.mayStart(parameters.bufferedDurationUs / 1000, parameters.rebuffering, allocated, capBytes)
    }

    /**
     * Sedate TV (live-speed, item 1): a live channel's first start waits for [FastStartTracker.startMs] of media (0.5 s at
     * first) instead of the setting's amount. After a pause to load the setting's own resume amount applies, unchanged.
     */
    private fun liveStart(parameters: LoadControl.Parameters): Boolean {
        val now = clock()
        if (parameters.rebuffering) {
            fastStart.onRebuffering(now)
            return live.shouldStartPlayback(parameters)
        }
        val fastMs = fastStart.startMs(liveStartMs)
        val start = if (fastMs == null) live.shouldStartPlayback(parameters)
        else FastStartRule.mayStart(parameters.bufferedDurationUs, parameters.playbackSpeed, fastMs, parameters.targetLiveOffsetUs)
        if (start) fastStart.onStarted(now)
        return start
    }

    companion object {
        /** Media3's own default start amount (a multi-view tile's player). */
        const val DEFAULT_LIVE_START_MS = 1_000
    }
}

/** Sedate TV (live-speed): the start rule of [ProfileLoadControl.liveStart], as Media3's DefaultLoadControl states it. */
object FastStartRule {
    fun mayStart(bufferedUs: Long, speed: Float, startMs: Int, targetLiveOffsetUs: Long): Boolean {
        // Media time played out at the current speed, and never more than half the stream's own target distance from live.
        val playoutUs = if (speed == 1f) bufferedUs else Math.round(bufferedUs.toDouble() / speed)
        var minUs = startMs * 1_000L
        if (targetLiveOffsetUs != androidx.media3.common.C.TIME_UNSET) minUs = minOf(minUs, targetLiveOffsetUs / 2)
        return minUs <= 0 || playoutUs >= minUs
    }
}
