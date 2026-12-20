package app.tiviate.ui.diag

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import app.tiviate.AppGraph
import app.tiviate.data.db.ChannelEntity
import app.tiviate.diag.ChannelDecoders
import app.tiviate.diag.DecoderVerdict
import app.tiviate.diag.DecoderVerdict.Failure
import app.tiviate.diag.DecoderVerdict.Path
import app.tiviate.player.CallGate
import app.tiviate.player.PlayerController
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sedate TV (playback-diag): "Test This Channel". Plays [channel] for about ten seconds on each video path (the hardware
 * decoder, the software decoder, and the hardware decoder with tunneled playback where this device offers it) in a
 * player of its own, without sound, and compares them ([DecoderVerdict]).
 *
 * The rules it keeps:
 * - one connection to the provider at any time: the app's own player is stopped (its rewind buffer and kept channels
 *   too) and must be idle before the first run; each run's connection is closed (its calls cancelled) before the next
 *   opens, with a short gap;
 * - never beside a recording on the same playlist, never during multi-view, never for a protected (DRM) channel;
 * - at most [TOTAL_MS] in all;
 * - [leave] (Back) stops at once; what played before (live, or a catch-up programme at its place) plays again, at the
 *   volume it had.
 */
@OptIn(UnstableApi::class)
class ChannelTester(private val graph: AppGraph, val channel: ChannelEntity, private val held: Held?) {

    /** What played when the test was opened, to put back afterwards. */
    data class Held(val channel: ChannelEntity, val catchup: PlayerController.CatchupPlay?, val positionMs: Long, val volume: Float?)

    enum class Phase { CHECKING, FREEING, RUNNING, DONE, REFUSED, STOPPING, STOPPED }

    data class RunView(val run: DecoderVerdict.Run, val decoderName: String?, val note: String? = null)

    data class State(
        val phase: Phase = Phase.CHECKING,
        /** Running: which run (from 1), of how many planned, on which path. */
        val index: Int = 0,
        val planned: Int = 1,
        val path: Path? = null,
        val runs: List<RunView> = emptyList(),
        /** Paths not tested, with why (English, shown through t()). */
        val skipped: List<Pair<Path, String>> = emptyList(),
        val verdict: DecoderVerdict.Result? = null,
        /** A refusal or why it stopped (English). */
        val message: String? = null,
        /** The decoder the channel uses now in normal playback. */
        val current: Path = Path.HARDWARE,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** The test's own player while a run plays (the screen shows its picture). */
    val player = MutableStateFlow<ExoPlayer?>(null)

    private var job: Job? = null
    private var gate: CallGate? = null
    private var restored = false

    /** Starts a test (again, after one finished: "Test Again"). */
    fun start() {
        if (job?.isActive == true) return
        _state.value = State()
        job = graph.appScope.launch {
            try {
                run()
            } finally {
                withContext(NonCancellable) { closePlayer() }
            }
        }
    }

    /**
     * Back or Done, at any moment: a run's connection is closed at once, then after a short gap what played before the
     * test plays again (at the volume it had), and [onDone] runs (the screen closes).
     */
    fun leave(onDone: () -> Unit) {
        if (leaving) return
        leaving = true
        val j = job
        val running = j?.isActive == true
        if (running) _state.update { it.copy(phase = Phase.STOPPING) }
        closePlayer()
        j?.cancel()
        graph.appScope.launch {
            j?.join()
            if (running) delay(GAP_MS)
            restore()
            onDone()
        }
    }

    private var leaving = false

    private suspend fun run() {
        val context = graph.appContext
        val prefersSoftware = graph.settings.latest.preferSoftwareDecoder
        val current = if (ChannelDecoders.softwareFirst(channel.playlistId, channel.stableKey, prefersSoftware, false)) Path.SOFTWARE else Path.HARDWARE
        _state.update { it.copy(current = current) }
        refusal()?.let { refuse(it); return }
        val playlist = runCatching { graph.channels.playlist(channel.playlistId) }.getOrNull()
        val ua = if (playlist != null) app.tiviate.ui.player.TileSource.userAgent(channel, playlist, graph.settings.latest)
            else channel.userAgent ?: graph.settings.latest.defaultUserAgent ?: app.tiviate.data.sync.HttpClients.defaultUserAgent

        // The line: the app's player (and its rewind buffer and kept channels) lets go, and the test waits until it has.
        _state.update { it.copy(phase = Phase.FREEING) }
        graph.player.stop()
        val engine = graph.player.engine
        val until = SystemClock.elapsedRealtime() + FREE_WAIT_MS
        while (engine.state.value.channelKey != null || engine.rewindBufferAlive) {
            if (SystemClock.elapsedRealtime() > until) { refuse(DiagCopy.R_LINE_BUSY); return }
            delay(100)
        }
        delay(GAP_MS)

        val deadline = SystemClock.elapsedRealtime() + TOTAL_MS
        // Sedate TV (round 6): the number of runs is settled before the first, so the counter's total never changes (it read
        // "1 of 2" and then "2 of 3"). The tunneled run is planned when the box has a tunneling decoder for a usual live TV
        // format; after the first run it is skipped when the channel's own format has none.
        val plan = ArrayList(listOf(Path.HARDWARE, Path.SOFTWARE))
        if (TUNNEL_MIMES.any { m -> runCatching { MediaCodecUtil.getDecoderInfos(m, false, true) }.getOrDefault(emptyList()).any { it.hardwareAccelerated && it.tunneling } }) plan += Path.HARDWARE_TUNNELED
        var mime: String? = null
        var audioOnly = false
        var decoders = 2
        var i = 0
        while (i < plan.size) {
            val path = plan[i]
            val left = deadline - SystemClock.elapsedRealtime()
            if (left < MIN_RUN_MS) {
                plan.drop(i).forEach { p -> _state.update { it.copy(skipped = it.skipped + (p to DiagCopy.NOT_TESTED_TIME)) } }
                break
            }
            if (mime != null && !available(mime, path)) {
                _state.update { it.copy(skipped = it.skipped + (path to DiagCopy.NOT_ON_DEVICE)) }
                i++; continue
            }
            _state.update { it.copy(phase = Phase.RUNNING, index = i + 1, planned = plan.size, path = path) }
            val outcome = runOnce(context, path, left, ua)
            if (outcome.stop != null) { refuse(outcome.stop); return }
            mime = mime ?: outcome.videoMime
            if (outcome.audioOnly) { audioOnly = true; break }
            if (outcome.run != null) _state.update { it.copy(runs = it.runs + RunView(outcome.run, outcome.decoderName)) }
            else _state.update { it.copy(skipped = it.skipped + (path to DiagCopy.NOT_ON_DEVICE)) }
            // Nothing at all from the provider on the first run: the next would not tell anything about decoders.
            if (i == 0 && outcome.run != null && !outcome.run.gotData) break
            if (i == 0 && mime != null) {
                val infos = runCatching { MediaCodecUtil.getDecoderInfos(mime, false, false) }.getOrDefault(emptyList())
                decoders = listOf(infos.any { it.hardwareAccelerated }, infos.any { !it.hardwareAccelerated }).count { it }
            }
            i++
            if (i < plan.size) delay(GAP_MS)
        }
        val runs = _state.value.runs.map { it.run }
        val verdict = DecoderVerdict.decide(runs, audioOnly, decoders, current)
        _state.update { it.copy(phase = Phase.DONE, verdict = verdict) }
    }

    private fun refusal(): String? {
        if (app.tiviate.player.DrmSupport.of(channel) != null) return DiagCopy.R_PROTECTED
        if (app.tiviate.diag.PlaybackDiag.multiViewPlaying) return DiagCopy.R_MULTIVIEW
        if (app.tiviate.data.record.RecordingConnections.onPlaylist(channel.playlistId)) return DiagCopy.R_RECORDING
        val key = graph.player.engine.state.value.channelKey
        if (key != null && key.startsWith("vod:")) return DiagCopy.R_FILM
        return null
    }

    private fun refuse(message: String) = _state.update { it.copy(phase = Phase.REFUSED, message = message) }

    private fun available(mime: String, path: Path): Boolean {
        val infos = runCatching { MediaCodecUtil.getDecoderInfos(mime, false, path == Path.HARDWARE_TUNNELED) }.getOrDefault(emptyList())
        return when (path) {
            Path.HARDWARE -> infos.any { it.hardwareAccelerated }
            Path.SOFTWARE -> infos.any { !it.hardwareAccelerated }
            Path.HARDWARE_TUNNELED -> infos.any { it.hardwareAccelerated && it.tunneling }
        }
    }

    private class Outcome(val run: DecoderVerdict.Run?, val decoderName: String?, val videoMime: String?, val audioOnly: Boolean = false, val stop: String? = null)

    /** One run: until the first picture (at most [START_LIMIT_MS]), then [MEASURE_MS] of playing, within [leftMs]. */
    private suspend fun runOnce(context: Context, path: Path, leftMs: Long, ua: String): Outcome {
        val watch = RunWatch()
        val p = buildPlayer(context, path, ua)
        p.addAnalyticsListener(watch)
        player.value = p
        val started = SystemClock.elapsedRealtime()
        watch.started = started
        p.prepare()
        val end = started + leftMs
        val startLimit = minOf(started + START_LIMIT_MS, end)
        try {
            while (true) {
                delay(TICK_MS)
                val now = SystemClock.elapsedRealtime()
                if (app.tiviate.data.record.RecordingConnections.onPlaylist(channel.playlistId)) return Outcome(null, null, null, stop = DiagCopy.R_RECORDING_STARTED)
                if (graph.player.engine.state.value.channelKey != null) return Outcome(null, null, null, stop = DiagCopy.R_OTHER_PLAYBACK)
                if (watch.hasVideo == false) return Outcome(null, null, watch.videoMime, audioOnly = true)
                // No decoder of this kind for the format: this path does not exist here.
                if (watch.videoMime != null && !available(watch.videoMime!!, path)) return Outcome(null, null, watch.videoMime)
                if (watch.failure != null) break
                if (watch.firstPictureAt == null && now >= startLimit) {
                    watch.failure = if (watch.gotData) Failure.NO_PICTURE else Failure.NO_DATA
                    break
                }
                val first = watch.firstPictureAt
                if (first != null && (now - first >= MEASURE_MS || now >= end)) break
            }
        } finally {
            watch.settle()
        }
        val run = DecoderVerdict.Run(
            path = path, failure = watch.failure, firstPictureMs = watch.firstPictureAt?.let { it - started },
            rendered = watch.rendered, dropped = watch.dropped, rebuffers = watch.rebuffers, rebufferMs = watch.rebufferMs(SystemClock.elapsedRealtime()),
            framesCounted = path != Path.HARDWARE_TUNNELED, decoder = watch.decoderName, gotData = watch.gotData,
        )
        closePlayer()
        return Outcome(run, watch.decoderName, watch.videoMime)
    }

    private fun buildPlayer(context: Context, path: Path, ua: String): ExoPlayer {
        val hardware = path != Path.SOFTWARE
        val selector = MediaCodecSelector { mime, secure, tunneling ->
            val all = MediaCodecUtil.getDecoderInfos(mime, secure, tunneling)
            if (!MimeTypes.isVideo(mime)) all else all.filter { it.hardwareAccelerated == hardware }
        }
        val renderers = DefaultRenderersFactory(context).setMediaCodecSelector(selector).setEnableDecoderFallback(false)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val trackSelector = DefaultTrackSelector(context).apply { setParameters(buildUponParameters().setTunnelingEnabled(path == Path.HARDWARE_TUNNELED)) }
        val g = CallGate().also { gate = it }
        val sources = app.tiviate.ui.player.TileSource.mediaSources(context, graph.http.newBuilder().addInterceptor(g).build(), ua, channel, graph.settings.latest.udpProxy)
        return ExoPlayer.Builder(context, renderers).setMediaSourceFactory(sources).setTrackSelector(trackSelector).build().apply {
            val mime = app.tiviate.player.DrmSupport.mime(channel.manifestType) ?: app.tiviate.player.StreamType.mimeFromUrl(channel.streamUrl)
            setMediaItem(MediaItem.Builder().setUri(channel.streamUrl).setMimeType(mime).build())
            volume = 0f // the test plays without sound
            playWhenReady = true
        }
    }

    /** The run's player goes, and its connection with it (the calls are cancelled at once, not when a read times out). */
    private fun closePlayer() {
        val p = player.value
        player.value = null
        gate?.let { CallGate.close(it.snapshot()) }
        gate = null
        runCatching { p?.stop() }
        runCatching { p?.release() }
    }

    /** What played before the test plays again (once). */
    private suspend fun restore() {
        if (restored) return
        restored = true
        val h = held ?: return
        if (graph.player.engine.state.value.channelKey != null || !graph.player.foreground) return // something else plays, or the app left the screen
        val ua = runCatching { graph.channels.playlist(h.channel.playlistId)?.userAgent }.getOrNull()
        val c = h.catchup
        if (c != null) {
            val playlist = runCatching { graph.channels.playlist(h.channel.playlistId) }.getOrNull()
            if (graph.player.playCatchup(h.channel, playlist, c.title, c.startMs, c.stopMs)) {
                if (h.positionMs > 1_000) {
                    delay(500)
                    graph.player.engine.seekTo(h.positionMs)
                }
            } else graph.player.tune(h.channel, ua)
        } else graph.player.tune(h.channel, ua)
        h.volume?.let { graph.player.setMainVolume(it) }
    }

    /** One run's counts, from the test player's events (main thread). */
    private class RunWatch : AnalyticsListener {
        var started = 0L
        var gotData = false
        var hasVideo: Boolean? = null
        var videoMime: String? = null
        var firstPictureAt: Long? = null
        var failure: Failure? = null
        var decoderName: String? = null
        var dropped = 0
        var rendered = 0
        var rebuffers = 0
        private var rebufferTotal = 0L
        private var rebufferSince: Long? = null
        private var counters: DecoderCounters? = null

        fun rebufferMs(now: Long) = rebufferTotal + (rebufferSince?.let { now - it } ?: 0L)

        fun settle() {
            counters?.let { it.ensureUpdated(); rendered = it.renderedOutputBufferCount }
        }

        override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo, mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData) {
            if (loadEventInfo.bytesLoaded > 0) gotData = true
        }

        override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
            gotData = true
            videoMime = format.sampleMimeType ?: videoMime
        }

        override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) { gotData = true }

        override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: Tracks) {
            if (tracks.isEmpty) return
            gotData = true
            hasVideo = tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
            if (videoMime == null) videoMime = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.getTrackFormat(0)?.sampleMimeType
        }

        override fun onVideoEnabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) { counters = decoderCounters }

        override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            this.decoderName = decoderName
        }

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            if (firstPictureAt == null) firstPictureAt = SystemClock.elapsedRealtime()
        }

        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) { dropped += droppedFrames }

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            val now = SystemClock.elapsedRealtime()
            if (state == Player.STATE_BUFFERING && firstPictureAt != null && rebufferSince == null) { rebufferSince = now; rebuffers++ }
            else if (state != Player.STATE_BUFFERING) { rebufferSince?.let { rebufferTotal += now - it }; rebufferSince = null }
        }

        override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
            failure = failureOf(error.errorCode, gotData)
        }
    }

    companion object {
        const val TOTAL_MS = 45_000L
        const val MEASURE_MS = 10_000L
        const val START_LIMIT_MS = 15_000L
        const val MIN_RUN_MS = 6_000L
        const val GAP_MS = 1_500L
        const val FREE_WAIT_MS = 5_000L
        private const val TICK_MS = 100L

        /** The video formats live TV comes in, for planning the tunneled run before the channel's own is known. */
        private val TUNNEL_MIMES = listOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265, MimeTypes.VIDEO_MPEG2)

        /** A player error as a run's failure: the decoder's own, the format's, or the stream's (no data at all: [Failure.NO_DATA]). */
        fun failureOf(code: Int, gotData: Boolean): Failure = when (code) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> Failure.DECODER
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> Failure.FORMAT
            else -> if (gotData) Failure.STREAM_ERROR else Failure.NO_DATA
        }
    }
}
