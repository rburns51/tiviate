package app.tiviate.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.PlayerView
import app.tiviate.data.AppSettings
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient

/**
 * Media3 ExoPlayer tuned for live IPTV on TV boxes: hardware decoding with fallback, fast start,
 * live speed pinned at 1.0×, automatic reconnect with backoff and a stall watchdog.
 * Must be used from the main thread.
 */
@OptIn(UnstableApi::class)
class Media3Engine(
    private val context: Context,
    private val http: OkHttpClient,
    private var settings: AppSettings,

    private val watchdog: StallWatchdog = StallWatchdog(),
) : PlaybackEngine {

    private data class Request(
        val url: String,
        val headers: Map<String, String>,
        val userAgent: String,
        val channelKey: String,
        val forcedMime: String? = null,
        /** The other format (.ts <-> .m3u8) was already tried for this channel. */
        val triedOtherFormat: Boolean = false,
        /** The channel's own link from the playlist (url may be the other format, after a fallback). */
        val originalUrl: String = url,
        /** The stream has played at least once: later errors reconnect to the same link, no format guessing. */
        val played: Boolean = false,
        /** Decided when it first plays: a film (fixed length), not live. A live list that later ends stays live. */
        val film: Boolean = false,
        /** An archive link was checked once its window was known (did the server ignore the archive query?). */
        val archiveChecked: Boolean = false,
        /** Resume point of a film, used for the first connection only. */
        val startAtMs: Long = 0,
        val drm: DrmSpec? = null,
        /** The stream type the playlist states (e.g. DASH for a link without ".mpd"). */
        val manifestMime: String? = null,
        /** Links still to try while nothing has played yet. */
        val alternatives: List<String> = emptyList(),
        val subtitle: ExternalSubtitle? = null,
        /** Sedate TV (playback-fix): the local list a finished recording plays through ([app.tiviate.data.record.RecordingPlayback]). */
        val indexList: String? = null,
        /** Its index was looked for already (found or not): not again on a reconnect. */
        val indexChecked: Boolean = false,
    )

    /** Channels that only played in the other format: later tunes go straight to it (this run of the app). */
    private val workingUrl = HashMap<String, String>()

    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(PlaybackState())
    override val state: StateFlow<PlaybackState> = _state

    private var request: Request? = null

    /** Sound against picture, µs (+ = sound later); read by the audio sink on the playback thread. */
    @Volatile private var audioOffsetUs: Long = settings.audioOffsetMs * 1_000L
    private var surroundChecked = false
    private var subtitlesChecked = false
    /** The channel's tracks as last written to the log: each change once (a report shows what played). */
    private var tracksNoted: String? = null
    /** Rewind live TV (Settings → Playback): the buffer on the device, and which link it holds (or couldn't). */
    private var liveBuffer: LiveBuffer? = null
    private var bufferedLink: String? = null
    private var bufferedLocal: String? = null
    private var unbufferable: String? = null
    /** The rewind buffer is taking a channel in (it holds a connection to the provider). */
    internal val rewindBufferAlive: Boolean get() = liveBuffer?.alive == true
    /** The latest [startBuffer]: an earlier one, left for it, has nothing to say (its empty answer isn't "can't be buffered"). */
    private var bufferStart: Any? = null
    /** An HLS link that listed no sound: started again reading the stream itself instead of trusting its playlist. */
    private var hlsReadStream: String? = null
    private val bufferScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    // Sedate rewind-channels: start. Recent channels the viewer left keep their rewind buffer ([RewindChannels]).
    internal val rewindChannels = RewindChannels(context.cacheDir) { SystemClock.elapsedRealtime() }
    /** The playlist the next [play] comes from (set by PlayerController): kept channels count connections per playlist. */
    var rewindPlaylistId: Long? = null
    /** Each playlist's connection limit and the connections that come first on it (recordings). */
    var rewindLines: (Long?) -> RewindKeepPolicy.Line = { RewindKeepPolicy.Line(limit = null, elsewhere = 0) }
    /** The playlist of what plays now, and of the channel in the rewind buffer. */
    private var requestPlaylist: Long? = null
    private var bufferPlaylist: Long? = null
    /** When the channel in the rewind buffer started playing from it: under 5 s while zapping, it isn't kept. */
    private var bufferPlayingSince = 0L
    private var keptReview: kotlinx.coroutines.Job? = null
    /** The kept channel whose buffer is carrying on after what it kept (frozen, and back on screen). */
    private var resumingLink: String? = null

    private fun keepConfig() = RewindKeepPolicy.Config(settings.rewindChannels, settings.rewindKeepSec * 1_000L)

    /** The channel in the rewind buffer is left (for [next], or for something not buffered): kept when the settings allow. */
    private fun keepLeftChannel(next: String?) {
        val buffer = liveBuffer ?: return
        val link = bufferedLink ?: return
        val local = bufferedLocal ?: return // still filling: nothing to go back in yet
        if (link == next || !settings.liveRewind || settings.rewindChannels <= 0) return
        val watched = SystemClock.elapsedRealtime() - bufferPlayingSince
        if (!rewindChannels.leave(buffer, link, local, bufferPlaylist, watched, requestPlaylist, keepConfig(), rewindLines)) return
        buffer.onFirstBytes = null // Sedate TV (round 6): a kept channel's bytes are not the next start's
        liveBuffer = null
        bufferedLink = null
        bufferedLocal = null
        if (keptReview?.isActive != true) keptReview = bufferScope.launch {
            while (!rewindChannels.isEmpty) {
                kotlinx.coroutines.delay(KEPT_REVIEW_MS)
                rewindChannels.review(keepConfig(), requestPlaylist, rewindLines, liveBuffer?.bytesKept ?: 0L)
            }
        }
    }

    /** Rewind live TV turned on or off (Settings, or its remote button): the channel on screen follows at once. */
    private fun applyRewindSwitch() {
        if (!settings.liveRewind) rewindChannels.clear()
        val r = request ?: return
        if (isFilm() || r.channelKey.startsWith(VOD_KEY) || _state.value.issue != null) return
        if (if (settings.liveRewind) !bufferable(r) else bufferedLink == null) return
        player.stop() // its connection goes first: one-connection accounts
        startCurrent()
        if (settings.liveRewind) {
            handingOver = true // the spinner while the buffer fills
            _state.update { it.copy(isBuffering = true) }
        }
    }
    // Sedate rewind-channels: end.

    /** Reddit (Mi Box S): MPEG-TS streams don't state their frame rate, so "Match refresh rate" measures it. */
    private val frameRateMeter = FrameRateMeter()
    private val tunnelledRate = FrameCountRate()

    /** "Select surround audio track by default": once per channel, switch to a 5.1/7.1 track if there is one. */
    private fun preferSurround(tracks: Tracks) {
        val groups = tracks.groups
        if (groups.none { it.type == C.TRACK_TYPE_AUDIO }) return
        surroundChecked = true
        val current = tracks.selectedFormat(C.TRACK_TYPE_AUDIO)
        if ((current?.channelCount ?: 0) >= 6) return
        for (group in groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                val f = group.getTrackFormat(i)
                if (group.isTrackSupported(i) && f.channelCount >= 6 && (current?.language == null || f.language == current.language)) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i)).build()
                    return
                }
            }
        }
    }

    /** English channels: once per channel, show an English (or unlabelled) subtitle track if the stream has one. */
    private fun englishChannelSubtitles(tracks: Tracks) {
        val audio = tracks.selectedFormat(C.TRACK_TYPE_AUDIO) ?: return
        subtitlesChecked = true
        if (!autoSubtitles(audio.language, settings.englishSubtitles, settings.subtitlesForAll)) return
        // Closed captions only when chosen: they would otherwise cover every US channel that carries them.
        val texts = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) && !isClosedCaptions(g.getTrackFormat(it)) }.map { g to it } }
        val pick = pickSubtitle(texts.map { (g, i) -> g.getTrackFormat(i).language }) ?: return
        val (group, index) = texts[pick]
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index)).build()
    }

    /** Called when a stream ends; returning true means the caller takes over (no reconnect). */
    var onEnded: (() -> Boolean)? = null

    /** The stream failed for good; true = the caller takes over and calls [showIssue] if nothing else plays. */
    var onGiveUp: ((PlaybackIssue, String?) -> Boolean)? = null

    /** The stream started playing (after a connect or reconnect). */
    var onPlaying: (() -> Unit)? = null

    /** The caller is finding another link: the spinner stays although the player is idle. */
    private var handingOver = false

    /** The link the next (re)connection will use. */
    val currentUrl: String? get() = request?.url

    /** How many times a stream connection was (re)opened; lets tests prove the guide never re-tunes. */
    var startCount: Int = 0
        private set
    private var pausedAtMs: Long? = null
    private var boundView: PlayerView? = null

    private val retryRunnable = Runnable {
        // Sedate TV (playback-fix): a file stuck without an error carries on from where it is with one ranged request
        // (a seek in place); rebuilding would probe the whole file again. An error, or live TV, starts again as before.
        val r = request
        if (r != null && r.channelKey.startsWith(VOD_KEY) && r.played && player.playerError == null && player.playbackState != Player.STATE_IDLE) {
            reconnector.onStarted()
            player.seekTo(player.currentPosition)
        } else startCurrent(keepPlace = true)
    }
    private val reconnector: Reconnector = Reconnector(
        watchdog,
        schedule = { delay, issue ->
            _state.update { it.copy(isBuffering = true, retrying = reconnector.attempt, notice = if (issue.longRetry) BUSY_NOTICE else null) }
            diag.reconnect(issue.name) // Sedate playback-diag
            main.postDelayed(retryRunnable, delay)
        },
        giveUp = { issue, detail -> gaveUp(issue, detail) },
    )

    internal fun gaveUp(issue: PlaybackIssue, given: String?) {
        // Sedate TV (dvr-connection): the account is busy and a recording holds one of its connections: the card says so.
        val detail = if (issue == PlaybackIssue.ACCOUNT_BUSY && app.tiviate.data.record.RecordingConnections.any()) app.tiviate.ui.t("A recording is using one of your provider's connections.") else given
        diag.gaveUp(listOfNotNull(issue.title, given).joinToString(": ")) // Sedate playback-diag
        handingOver = true // set before stop(): its idle event must not hide the spinner
        player.stop() // a stalled stream still holds the account's connection
        dropBuffer() // and so does the rewind buffer; "Try again" takes the channel in afresh
        rewindChannels.startFailed(requestPlaylist, null) // Sedate rewind-channels: kept channels on its line let go too
        when {
            onGiveUp?.invoke(issue, detail) != true -> showIssue(issue, detail)
            handingOver -> _state.update { it.copy(isBuffering = true, retrying = 0, notice = null) } // not answered at once: still looking
        }
    }

    /** The error card for [issue]. */
    fun showIssue(issue: PlaybackIssue, detail: String?) {
        handingOver = false
        diag.showedIssue(listOfNotNull(issue.title, detail).joinToString(": ")) // Sedate playback-diag
        // Sedate box-fixes (P1): an error card never sits over another channel's picture.
        if (!pictureShown) { main.removeCallbacks(staleFrameCheck); staleFrameCheck.run() }
        _state.update {
            it.copy(isBuffering = false, isPlaying = false, issue = issue, issueDetail = detail, error = issue.title, notice = null, retrying = 0)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val p = player
            val r = request
            if (r != null && pausedAtMs == null) {
                val now = SystemClock.elapsedRealtime()
                val buffering = p.playbackState == Player.STATE_BUFFERING
                // Sedate TV (playback-fix): a file (recording, film) is "stuck" only while no bytes arrive, and after a minute.
                val file = r.channelKey.startsWith(VOD_KEY)
                val arriving = now - lastBytesAt.get() < BYTES_RECENT_MS
                // Sedate TV (playback-fix): while the rewind buffer or a recording's index is being made ready the old item's
                // state says nothing about the new one (the buffer has its own start timeout): the watchdog waits (report: KCTV
                // to NFL Network sat 60 s, its buffer start restarted every 20 s by this watchdog).
                val preparing = awaitingBuffer(r) || resolving != null
                // Sedate live-speed (item 6): a live channel that played and now waits to load reconnects only when no bytes
                // came for the allowance (LiveStall); a list stream first carries on from what it has. A picture frozen while
                // "playing" is still the watchdog's.
                val liveItem = !file && archiveSpan == null && !isFilm()
                val stallRule = LiveStall.ENABLED && liveItem && r.played
                val chosen = StallReconnectHook.sample(this@Media3Engine, now, p, liveItem && r.played, preparing) // Sedate reddit-fixes (report A)
                if (!preparing && stallRule && !chosen) liveStallSample(now, p, buffering)
                if (!preparing && reconnector.onSample(now, p.isPlaying && !chosen, buffering && !stallRule && !(file && arriving), p.currentPosition)) {
                    app.tiviate.data.EventLog.note("Player", if (buffering) "Stuck loading for ${watchdog.bufferingLimitMs / 1000} s (retry ${reconnector.attempt})" else "Picture stuck for 10 s (retry ${reconnector.attempt})")
                }
                catchUpSample(now, p, r, liveItem) // Sedate live-speed (item 4)
                // Tunnelled video shows frames the app can't check for a frozen picture; a software decoder in use has nothing to fall back to.
                val video = p.videoFormat
                if (video != null && !softwareFirst && !settings.useTunneling) { // Sedate playback-diag: software for any reason (was: fallback or the setting)
                    val counters = p.videoDecoderCounters?.also { it.ensureUpdated() }
                    val shown = counters?.renderedOutputBufferCount?.toLong()
                    // Sedate box-fixes (P2): only a decoder that is given pictures and shows none is frozen.
                    if (shown != null && frozenPicture.onSample(now, p.isPlaying, shown, p.currentPosition, counters.queuedInputBufferCount.toLong()) &&
                        FreezeJudge.decoderToBlame(file, p.currentPosition, itemStartPositionMs, arriving)
                    ) {
                        decoder.froze(now)
                        // Sedate TV (playback-fix): this item only; hardware again for the next one and later on this one.
                        app.tiviate.data.EventLog.note("Player", "The picture stopped while the sound played (${video.sampleMimeType} ${video.width}×${video.height}): software video decoder for this ${if (file) "file" else "channel"}")
                        switchDecoderAndResume() // Sedate live-speed: the same player, new decoders
                    } else if (shown != null && !restartedForPictures && frozenPicture.noPictures(now, p.currentPosition, counters.queuedInputBufferCount.toLong())) {
                        // Sedate box-fixes (P2): no pictures reach the decoder while the sound plays on: once per item, the
                        // channel starts again as Reload does (the decoder stays as it is).
                        restartedForPictures = true
                        app.tiviate.data.EventLog.note("Player", "The picture stopped while the sound played, with no pictures reaching the decoder: starting the ${if (file) "file" else "channel"} again")
                        frozenPicture.reset()
                        retryNow()
                    }
                } else if (decoder.retryHardware(now)) {
                    app.tiviate.data.EventLog.note("Player", "Trying the hardware video decoder again")
                    switchDecoderAndResume()
                }
                if (decoderWatch.sample(now, p, judged)) switchDecoderAndResume() // Sedate reddit-fixes (B1)
                // Sedate TV (playback-fix): a recording on this line next to the viewer's channel proves it carries two connections.
                if (p.isPlaying && !file && requestPlaylist != null && app.tiviate.data.record.RecordingConnections.onPlaylist(requestPlaylist!!)) rewindChannels.proveTwo(requestPlaylist)
                // Tunnelled frames never reach frameRateMeter: count them instead, for "Match refresh rate".
                if (video != null && settings.useTunneling && settings.refreshRateMatch != app.tiviate.data.RefreshRateMatch.OFF && video.frameRate <= 0 && _state.value.frameRate == null) {
                    val shown = p.videoDecoderCounters?.let { it.ensureUpdated(); it.renderedOutputBufferCount.toLong() }
                    if (shown != null) tunnelledRate.onSample(SystemClock.elapsedRealtime(), p.isPlaying, shown)?.let { fps -> _state.update { it.copy(frameRate = fps) } }
                }
            }
            main.postDelayed(this, 1_000)
        }
    }

    private val listener = object : Player.Listener {
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = checkArchiveWindow(timeline)

        override fun onPlaybackStateChanged(playbackState: Int) {
            _state.update { it.copy(isBuffering = playbackState == Player.STATE_BUFFERING || handingOver) }
            // Live TV never "ends": the provider closed the connection (or the HLS list ended), so reconnect
            // instead of leaving a frozen picture with no spinner.
            // Sedate live-speed: an empty player (the rewind buffer's channel change only clears the item) has nothing that ended.
            if (playbackState == Player.STATE_ENDED && request != null && pausedAtMs == null && player.mediaItemCount > 0 && onEnded?.invoke() != true) {
                reconnector.onIssue(PlaybackIssue.NO_CONNECTION, "Stream ended")
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                // Sedate live-speed: a channel with no picture is timed to its first sound.
                if (!player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) noteFirstShown(picture = false)
                reconnector.onPlaying()
                onPlaying?.invoke()
                request?.let {
                    if (!it.played) {
                        // The settings that change what is heard, for a report on a silent channel (TOX3 reports).
                        val how = listOfNotNull(
                            if (settings.liveRewind) "rewind" else null, if (settings.useTunneling) "tunneling" else null,
                            if (settings.stereoUpmix) "stereo upmix enabled" else null,
                            if (settings.audioPassthrough) null else "passthrough off", if (settings.preferSoftwareAudio) "software audio" else null,
                            if (settings.refreshRateMatch != app.tiviate.data.RefreshRateMatch.OFF) "refresh rate match" else null,
                        ).joinToString(", ")
                        app.tiviate.data.EventLog.note("Player", "Playing ${app.tiviate.data.Logs.archiveForm(it.url)}" + if (how.isEmpty()) "" else " ($how)")
                        val film = player.isCurrentMediaItemSeekable && !player.isCurrentMediaItemLive && player.duration != C.TIME_UNSET
                        request = it.copy(played = true, film = film)
                    }
                }
            }
            _state.update {
                it.copy(
                    isPlaying = isPlaying,
                    error = if (isPlaying) null else it.error,
                    issue = if (isPlaying) null else it.issue,
                    retrying = if (isPlaying) 0 else it.retrying,
                    notice = if (isPlaying) null else it.notice,
                )
            }
        }

        // Sedate live-speed: the channel's first picture (timing, and its last picture may go).
        override fun onRenderedFirstFrame() {
            main.removeCallbacks(staleFrameCheck)
            pictureKey = request?.channelKey // Sedate box-fixes (P1)
            noteFirstShown(picture = true)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            _state.update { it.copy(videoWidth = videoSize.width, videoHeight = videoSize.height) }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (!audioChecked && restoreAudio()) Unit else if (settings.preferSurround && !surroundChecked) preferSurround(tracks)
            if (!subtitlesChecked && !restoreSubtitles()) englishChannelSubtitles(tracks)
            if (!tracks.isEmpty) describeTracks(tracks).takeIf { it != tracksNoted }?.let { tracksNoted = it; app.tiviate.data.EventLog.note("Player", "Tracks: $it") }
            // Raima (TOX3, reports #152 #153): HD channels played without sound, no audio track at all. Their HLS playlist names only
            // the video codec, and Media3's quick start believes it. Once per link: start again, reading the stream itself.
            val r = request
            if (r != null && hlsReadStream != r.url && player.currentMediaItem?.localConfiguration?.mimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8 &&
                tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO } && tracks.groups.none { it.type == C.TRACK_TYPE_AUDIO }
            ) {
                hlsReadStream = r.url
                app.tiviate.data.EventLog.note("Player", "No sound track listed: reading the stream itself")
                main.post { startCurrent(keepPlace = true) }
                return
            }
            val video = tracks.selectedFormat(C.TRACK_TYPE_VIDEO)
            val audio = tracks.selectedFormat(C.TRACK_TYPE_AUDIO)
            _state.update {
                it.copy(frameRate = video?.frameRate?.takeIf { f -> f > 0 } ?: it.frameRate, audioLabel = audio?.let(::audioBadge))
            }
        }

        override fun onPlayerError(error: PlaybackException) = handleError(error)
    }

    // --- Sedate TV (live-speed): faster channel change, decoder kept, live catch-up, stalls that resume. ---

    /** The player's own requests: the old connection is closed when a new item or a reconnect is handed over ([CallGate]). */
    private val callGate = CallGate()

    /** Item 3: the software video decoder first (this item froze on hardware, or the setting); read on the playback thread. */
    @Volatile private var softwareFirst = false
    private val decoderChoice = MediaCodecSelector { mimeType, secure, tunneling ->
        if (softwareFirst) SOFTWARE_FIRST.getDecoderInfos(mimeType, secure, tunneling) else MediaCodecUtil.getDecoderInfos(mimeType, secure, tunneling)
    }

    /** Item 6 and item 4. */
    private val liveStall = LiveStall()
    private val catchUp = LiveCatchUp()

    /** Sedate box-fixes (P1): this item's subtitles were turned off after a subtitle track failed (once per item). */
    private var textOffForItem = false

    /** Timing of the latest start (play()): when, the key press before it, video decoders set up since, what was shown yet. */
    private var startedAt = 0L
    private var keyAt: Long? = null
    private var decodersSinceStart = 0
    private var firstShown = true
    /** Sedate TV (splash-ready): the channel whose first picture (or first sound, without video) has shown; null until then. */
    @Volatile var firstShownKey: String? = null
        private set
    private var pictureShown = true
    /** Sedate box-fixes (P1): whose picture is on the surface now (kept through a stop: the view keeps its last frame). */
    private var pictureKey: String? = null
    /** The fast start this item started with (null: the setting's own). */
    private var fastStartMs: Int? = null

    private val decoderCount = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long,
        ) { decodersSinceStart++; decoderWatch.initialized(decoderName, settings.preferSoftwareDecoder, decoder.software) } // Sedate reddit-fixes (B1)
    }

    /** Writes how long the start took, once per play(): to its first picture, or its first sound on a channel without one. */
    private fun noteFirstShown(picture: Boolean) {
        if (picture) pictureShown = true
        if (firstShown) return
        firstShown = true
        firstShownKey = request?.channelKey // Sedate TV (splash-ready)
        val r = request ?: return
        val now = SystemClock.elapsedRealtime()
        val live = !r.channelKey.startsWith(VOD_KEY) && archiveSpan == null
        app.tiviate.data.EventLog.note("Player", ChannelTiming.describe(now - startedAt, keyAt?.let { now - it }, picture, decodersSinceStart == 0, fastStartMs, live))
    }

    /**
     * Item 3: the last channel's picture stays under the spinner while the next one loads (unless "Black screen while
     * switching" is on), but never longer than [STALE_FRAME_MS]: then the screen goes black until the new picture comes.
     */
    private val staleFrameCheck = Runnable {
        if (!pictureShown) boundView?.findViewById<android.view.View>(androidx.media3.ui.R.id.exo_shutter)?.visibility = android.view.View.VISIBLE
    }

    /** Item 5: the surface the video is drawn on, for asking the screen for a frame rate (null with a TextureView). */
    fun videoSurface(): android.view.Surface? =
        (boundView?.videoSurfaceView as? android.view.SurfaceView)?.holder?.surface?.takeIf { it.isValid }

    /** Item 6: one sample a second while a live channel that played is waiting to load (see [LiveStall]). */
    private fun liveStallSample(now: Long, p: ExoPlayer, buffering: Boolean) {
        val r = request ?: return
        val fromBuffer = bufferedLocal != null && bufferedLink == r.url
        // The rewind buffer holds the provider's connection: its bytes count, not the player's reads of local files.
        val noBytesMs = if (fromBuffer) System.currentTimeMillis() - (liveBuffer?.lastBytesMs ?: 0L) else now - lastBytesAt.get()
        val listStream = fromBuffer || p.currentMediaItem?.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8
        val ahead = p.totalBufferedDuration
        when (liveStall.onSample(now, buffering, noBytesMs, watchdog.bufferingLimitMs, ahead, settings.bufferPreset.restartMs.toLong(), listStream && !rewound && pausedAtMs == null)) {
            LiveStall.Action.NONE -> Unit
            LiveStall.Action.RESUME_IN_PLACE -> {
                app.tiviate.data.EventLog.note("Player", "Live: waiting to load with ${ahead / 1000} s in hand: carrying on from the same place, no new connection")
                p.seekTo(p.currentPosition)
            }
            LiveStall.Action.RECONNECT_NO_BYTES -> if (reconnector.onStall()) {
                app.tiviate.data.EventLog.note("Player", "Stuck loading: no data for ${noBytesMs / 1000} s (retry ${reconnector.attempt})")
            }
            LiveStall.Action.RECONNECT_TOO_LONG -> if (reconnector.onStall()) {
                app.tiviate.data.EventLog.note("Player", "Stuck loading for ${LiveStall.HARD_LIMIT_MS / 1000} s although data arrives (retry ${reconnector.attempt})")
            }
        }
    }

    // --- Sedate TV (reddit-fixes, report A): what StallReconnectHook reads and does. ---
    internal val stallReconnect = StallReconnect()
    internal var stallKey: String? = null
    internal var stallStarts = -1
    /** False while the app is in the background (PlayerController.foreground): a hidden picture shows no frames. */
    @Volatile internal var inForeground = true

    internal fun stallFacts(): StallReconnectHook.Facts? {
        val r = request ?: return null
        return StallReconnectHook.Facts(
            r.channelKey, r.url, fromBuffer = bufferedLocal != null && bufferedLink == r.url, paused = pausedAtMs != null, rewound = rewound,
            handingOver = handingOver, decoderMayFix = !decoder.software && !settings.preferSoftwareDecoder && !settings.useTunneling,
            tunnelled = settings.useTunneling, choice = settings.stallReconnect, resumeAtMs = settings.bufferPreset.restartMs.toLong(),
        )
    }

    /** Closes this channel's connection first, then reconnects after the reconnect's pause (one-connection lines). */
    internal fun reconnectClosingFirst(fromBuffer: Boolean, url: String) {
        // The rewind buffer's provider connection may be shared with a recording of this channel: the share opens it again
        // for every reader, so the recording carries on past the gap instead of being cut.
        if (fromBuffer) StreamShare.shared.reopen(url)
        else { val old = callGate.snapshot(); handingOver = true; player.clearMediaItems(); CallGate.close(old) }
        if (!reconnector.onStall()) handingOver = false
    }

    internal fun stallGiveUp() = gaveUp(PlaybackIssue.NO_CONNECTION, Reconnector.STALL_DETAIL)

    // --- Sedate TV (reddit-fixes, report B1): which video decoder plays and why; one swap of a decoder that drops frames. ---
    internal val decoderWatch = DecoderWatch()
    /** Not with "Prefer software video decoder", the freeze rule's software decoder, or tunnelling. */
    private val judged: Boolean get() = !settings.preferSoftwareDecoder && !decoder.software && !settings.useTunneling

    /** Item 4: one sample a second for [LiveCatchUp]; it says the speed. */
    private fun catchUpSample(now: Long, p: ExoPlayer, r: Request, liveItem: Boolean) {
        if (!LiveCatchUp.ENABLED) return
        val measured = liveOffset(p)
        val eligible = liveItem && r.played && pausedAtMs == null && !rewound && !settings.useTunneling && !passthroughSound(p) &&
            (p.playbackParameters.speed == 1f || catchUp.active)
        val kind = measured?.second ?: LiveCatchUp.OffsetKind.LIVE_EDGE
        val step = catchUp.onSample(
            LiveCatchUp.Sample(now, eligible, p.isPlaying, p.playbackState == Player.STATE_BUFFERING, measured?.first, kind,
                floorMs = if (kind == LiveCatchUp.OffsetKind.BUFFER) settings.bufferPreset.restartMs.toLong() else 0L),
        )
        // The sound keeps its pitch: Media3 stretches it (PlaybackParameters' pitch stays 1).
        step.speed?.let { if (p.playbackParameters.speed != it) p.setPlaybackSpeed(it) }
        step.event?.let { app.tiviate.data.EventLog.note("Player", LiveCatchUp.describe(it)) }
    }

    private fun stopCatchUp() {
        val step = catchUp.reset()
        step.speed?.let { player.setPlaybackSpeed(it) }
        if (step.speed != null) app.tiviate.data.EventLog.note("Player", "Live catch-up ended (the viewer paused or moved), back to 1x")
    }

    /** How far behind live it plays: by the stream's clock, the end of its list, or (plain MPEG-TS) the media in hand. */
    private fun liveOffset(p: ExoPlayer): Pair<Long, LiveCatchUp.OffsetKind>? {
        if (!p.isCurrentMediaItemLive) return null
        val edge = p.currentLiveOffset
        if (edge != C.TIME_UNSET) return edge to LiveCatchUp.OffsetKind.LIVE_EDGE
        val duration = p.duration
        if (p.isCurrentMediaItemSeekable && duration != C.TIME_UNSET && duration > 0) return (duration - p.currentPosition).coerceAtLeast(0) to LiveCatchUp.OffsetKind.LIST_END
        return p.totalBufferedDuration to LiveCatchUp.OffsetKind.BUFFER
    }

    /** Dolby or DTS sound going out as it is (passthrough): a speed change would break it, so no catch-up. */
    private fun passthroughSound(p: ExoPlayer): Boolean = settings.audioPassthrough && p.audioFormat?.sampleMimeType in ENCODED_AUDIO

    // --- Sedate TV (playback-fix) ---

    /**
     * The box's own video decoder froze the picture of an item: the software one for that item only (report #240 and the
     * round 3 Streamer diagnosis: "from now on" left every later channel stuttering on software, about 60 dropped frames a second).
     */
    private val decoder = DecoderFallback()

    /** Where the item started playing (its kept place, or 0): a file's start-up allowance counts from here. */
    private var itemStartPositionMs = 0L

    /** When the player last received bytes (any source): a file still receiving them is loading, not stuck. */
    private val lastBytesAt = java.util.concurrent.atomic.AtomicLong(0)
    private val bytesSeen = object : androidx.media3.datasource.TransferListener {
        override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (bytesTransferred > 0) lastBytesAt.set(SystemClock.elapsedRealtime())
            diag.bytes(bytesTransferred) // Sedate playback-diag
        }
    }

    /** Set before the first player is built ([buildPlayer] makes the real one). */
    private var loadControl = ProfileLoadControl(DefaultLoadControl(), BufferProfile.bytesFor(256))

    /** The player's own HTTP client: the app's pool, plus the catch-up end tag and the Drive sign-in for marked requests. */
    private fun playerClient(r: Request): OkHttpClient =
        StreamHttp.of(http).newBuilder() // Sedate TV (round 6): HTTP/1.1, a connection per stream
            .addInterceptor(callGate).addInterceptor(SealCatchupInterceptor()).addInterceptor(ManifestTokenInterceptor())
            // Sedate TV: a recording in the viewer's Google Drive gets a fresh token per request (nothing for any other address).
            .addInterceptor(app.tiviate.data.record.DriveRecordings.playbackAuth(context)).build()

    /** A recording's own file is MPEG-TS (its row id is in the key): said up front, so Media3 does not sniff. */
    private fun recordingMime(r: Request): String? {
        if (!r.channelKey.startsWith("${VOD_KEY}recording:") || r.indexList != null) return null
        val path = r.url.substringBefore('?').lowercase()
        return if (path.endsWith(".ts") || app.tiviate.data.record.DriveRecordings.inDrive(r.url)) MimeTypes.VIDEO_MP2T else null
    }

    /** The rewind buffer is taking [r]'s channel in and has nothing to play yet. */
    private fun awaitingBuffer(r: Request): Boolean = bufferedLink == r.url && bufferedLocal == null && liveBuffer?.alive == true

    /**
     * The viewer's channel shows nothing [BUFFER_STALL_MS] after its buffer started while a kept channel on its line is
     * connected: Robert's proxy stalls rather than refusing, so it counts as a refusal at once. The kept channels let go
     * of their connections (keeping what they have) and the viewer's channel starts again straight away.
     */
    private val bufferStallCheck = Runnable {
        val r = request ?: return@Runnable
        if (!awaitingBuffer(r)) return@Runnable
        // Sedate box-fixes (P3): a start that is getting bytes was not refused; its first segments are only slow (the Rewind
        // buffer's own wait), and starting it again would throw that away and open another connection.
        if ((liveBuffer?.firstBytesMs ?: 0L) > 0L) return@Runnable
        if (!rewindChannels.startStalled(requestPlaylist)) return@Runnable
        app.tiviate.data.EventLog.note("Player", "The new channel was slow to start while a kept channel held a connection: kept channels on this line now keep only what they recorded")
        startBuffer(r, resumeKept = resumingLink == r.url)
    }

    /** Sedate playback-diag: one record per start (app.tiviate.diag); the decoder in use, and why, comes from [wantSoftware]. */
    internal val diag = app.tiviate.diag.PlaybackDiag.forEngine({ app.tiviate.diag.ChannelDecoders.reason(rewindPlaylistId, request?.channelKey, settings.preferSoftwareDecoder, decoder.software) }) {
        // Sedate TV (round 6): Rewind is on for this start when its channel goes through the buffer, ready yet or not
        // (a start that never showed a picture said "Rewind off").
        app.tiviate.diag.EngineFacts(settings.useTunneling, settings.refreshRateMatch.name, settings.liveRewind && request?.let { bufferedLink == it.url } == true, _state.value.frameRate)
    }

    /** Sedate playback-diag: the software video decoder first? A choice made for this channel beats the setting, never a fallback. */
    private fun wantSoftware(): Boolean = app.tiviate.diag.ChannelDecoders.softwareFirst(rewindPlaylistId, request?.channelKey, settings.preferSoftwareDecoder, decoder.software)

    // Declared after the listener/runnables above (and decoder, loadControl): Kotlin initialises properties in order.
    var player: ExoPlayer = buildPlayer(settings)
        private set

    init {
        applyPreferences(settings)
        main.post(tick)
    }

    /**
     * "For all channels" choices: the preferred audio language, and subtitles on (with a language)
     * or off. Per-channel picks are overrides that a channel change clears again.
     */
    private fun applyPreferences(s: AppSettings, keepOverrides: Boolean = false) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .apply { if (!keepOverrides) clearOverrides() }
            .setPreferredAudioLanguages(*listOfNotNull(s.preferredAudioLanguage).toTypedArray())
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !s.subtitlesForAll)
            .setPreferredTextLanguages(*listOfNotNull(s.preferredTextLanguage.takeIf { s.subtitlesForAll }).toTypedArray())
            .setSelectUndeterminedTextLanguage(s.subtitlesForAll)
            // Highest quality by default; "automatic" lets the stream drop to a lower one on a slow connection.
            .setForceHighestSupportedBitrate(s.highestQuality)
            .build()
    }

    // Hardware tunneling bypasses PCM processing. Preserve the user's preference for later.
    private val AppSettings.useTunneling get() = tunneling && !videoTextureView && !stereoUpmix

    private fun buildPlayer(s: AppSettings): ExoPlayer {
        loadControl = ProfileLoadControl(
            DefaultLoadControl.Builder().setBufferDurationsMs(s.bufferPreset.minMs, s.bufferPreset.maxMs, s.bufferPreset.startMs, s.bufferPreset.restartMs)
                .setPrioritizeTimeOverSizeThresholds(true).build(),
            BufferProfile.bytesFor((Runtime.getRuntime().maxMemory() / (1024 * 1024)).toInt()),
            liveStartMs = s.bufferPreset.startMs, // Sedate live-speed (item 1): fast start below this, per line
        ).also { it.profile = loadControl.profile }
        val renderers = object : DefaultRenderersFactory(context) {
            // Audio sync: the picture follows the audio clock, so shifting the reported clock shifts sound against picture.
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink? {
                // Without a Context the sink defaults to PCM only, forcing Dolby/DTS decoding.
                @Suppress("DEPRECATION")
                val builder = if (s.audioPassthrough) DefaultAudioSink.Builder(context) else DefaultAudioSink.Builder()
                if (s.stereoUpmix) {
                    builder.setAudioProcessors(arrayOf(StereoUpmix { rate -> supportsPcm51(context, rate) }))
                }
                val sink = builder.setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                    .build()
                return object : ForwardingAudioSink(sink) {
                    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
                        return shiftAudioClock(super.getCurrentPositionUs(sourceEnded), audioOffsetUs)
                    }
                }
            }

            // Sedate live-speed (item 3): the video decoder is set up to carry over to the next channel (DecoderReuse).
            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
                eventHandler: Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener, allowedVideoJoiningTimeMs: Long,
                out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                val from = out.size
                super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
                ReusableVideoRenderer.replaceIn(out, from, context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs) { f, infos -> decoderWatch.order(f, infos, judged) } // Sedate reddit-fixes (B1)
            }

            // Sedate box-fixes (P1): subtitles that reach the renderer raw (not turned into cues while reading) are decoded the
            // old way instead of failing the whole item (SubtitleSafety).
            override fun buildTextRenderers(
                context: Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: Looper, extensionRendererMode: Int,
                out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                val from = out.size
                super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
                for (i in from until out.size) (out[i] as? androidx.media3.exoplayer.text.TextRenderer)?.experimentalSetLegacyDecodingEnabled(true)
            }
        }
            .setEnableDecoderFallback(true)
            // FFmpeg audio only when the device has no decoder for the track (AC3/DTS on many TV chips).
            .setExtensionRendererMode(if (s.preferSoftwareAudio || softwareAudio) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        // Sedate live-speed (item 3): the decoder order is read each time a decoder is set up, so a switch to or from the
        // software decoder only lets the decoders go (releaseDecoders) instead of building a new player.
        softwareFirst = wantSoftware() // Sedate playback-diag (was: s.preferSoftwareDecoder || decoder.software; s is settings here)
        renderers.setMediaCodecSelector(decoderChoice)

        val trackSelector = DefaultTrackSelector(context).apply {
            setParameters(buildUponParameters().setTunnelingEnabled(s.useTunneling)) // tunnelling needs a SurfaceView
        }
        return ExoPlayer.Builder(context, renderers)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Report #237 (Vontar X3): the video's decoder let go of the screen slower than Media3's 2 s, which ended
            // playback ("Detaching surface timed out") as the picture moved between the guide's preview and fullscreen.
            .setDetachSurfaceTimeoutMs(8_000)
            .build()
            .apply {
                videoChangeFrameRateStrategy = frameRateStrategy(s)
                // shortcut: tunnelled playback reports no frames here, so a TS stream's rate stays unknown with tunnelling on.
                setVideoFrameMetadataListener { presentationTimeUs, _, format, _ ->
                    if (format.frameRate <= 0) frameRateMeter.onFrame(presentationTimeUs)?.let { fps ->
                        if (_state.value.frameRate != fps) _state.update { s -> s.copy(frameRate = fps) }
                    }
                }
                playWhenReady = true
                addListener(listener)
                addAnalyticsListener(decoderCount) // Sedate live-speed: was a video decoder set up for this channel?
                addAnalyticsListener(diag) // Sedate playback-diag
            }
    }

    /**
     * The video asks the screen for its frame rate only with "Match refresh rate" on. Asked by default, Android 14 TVs
     * with QMS (Google TV Streamer) switched the refresh rate on every channel and the picture froze while the sound
     * went on (Reddit: two Streamer viewers, and "A14 QMS: audio plays, video does not").
     */
    // Sedate live-speed (item 5): Media3 never asks by itself any more. RefreshRateMatcher asks, after the channel has
    // played two seconds at full screen, and only as "Match TV refresh rate to video" allows.
    @Suppress("UNUSED_PARAMETER")
    private fun frameRateStrategy(s: AppSettings) = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF

    /** Rebuilds the player when buffer/decoder/tunneling settings change, resuming the current channel. */
    fun reconfigure(newSettings: AppSettings) {
        val needsRebuild = newSettings.bufferPreset != settings.bufferPreset ||
            newSettings.preferSoftwareDecoder != settings.preferSoftwareDecoder ||
            newSettings.preferSoftwareAudio != settings.preferSoftwareAudio ||
            newSettings.audioPassthrough != settings.audioPassthrough ||
            newSettings.stereoUpmix != settings.stereoUpmix ||
            newSettings.tunneling != settings.tunneling ||
            newSettings.videoTextureView != settings.videoTextureView
        val prefsChanged = newSettings.preferredAudioLanguage != settings.preferredAudioLanguage ||
            newSettings.subtitlesForAll != settings.subtitlesForAll ||
            newSettings.preferredTextLanguage != settings.preferredTextLanguage ||
            newSettings.highestQuality != settings.highestQuality
        audioOffsetUs = newSettings.audioOffsetMs * 1_000L
        val rewindSwitched = newSettings.liveRewind != settings.liveRewind // Sedate rewind-channels
        settings = newSettings
        if (rewindSwitched) applyRewindSwitch() // Sedate rewind-channels
        player.videoChangeFrameRateStrategy = frameRateStrategy(newSettings)
        if (!needsRebuild) {
            // Keeps this channel's own picks: a subtitle chosen "for all channels" reset its sound track to the first (GitHub #137).
            if (prefsChanged) applyPreferences(newSettings, keepOverrides = true)
            return
        }
        val place = placeToKeep()
        player.removeListener(listener)
        player.release()
        player = buildPlayer(newSettings)
        applyPreferences(newSettings)
        boundView?.player = player
        if (request != null) startCurrent(keepPlace = true, keptPlaceMs = place)
    }

    /** Where a film or an archive is, read before its player is let go: the new player would only say 0. */
    private fun placeToKeep(): Long? = if (isFilm() && player.playbackState != Player.STATE_ENDED) player.currentPosition else null

    override fun play(
        url: String, headers: Map<String, String>, userAgent: String, channelKey: String, startAtMs: Long, drm: DrmSpec?, manifestMime: String?,
        alternatives: List<String>, subtitle: ExternalSubtitle?, quick: Boolean,
    ) {
        main.removeCallbacks(retryRunnable)
        main.removeCallbacks(bufferStallCheck)
        resolving?.cancel(); resolving = null
        diag.started(channelKey, url, archiveSpan != null) // Sedate playback-diag
        // Sedate live-speed: timing from here (or the key press) to the first picture; the last channel's picture stays at most
        // STALE_FRAME_MS under the spinner.
        val now = SystemClock.elapsedRealtime()
        startedAt = now
        keyAt = ChannelTiming.takeKey(now)
        decodersSinceStart = 0
        firstShown = false
        firstShownKey = null // Sedate TV (splash-ready)
        pictureShown = false
        main.removeCallbacks(staleFrameCheck)
        // Sedate box-fixes (P1): measured against the picture on the surface, not the state (a stop, such as opening the
        // Recordings list, cleared that, and a recording then sat on the last live picture for as long as it failed to start).
        // A recording or film never starts under another item's picture.
        when (StaleFrame.decide(pictureKey, channelKey)) {
            StaleFrame.Action.KEEP -> Unit
            StaleFrame.Action.BLACK_NOW -> staleFrameCheck.run()
            StaleFrame.Action.BLACK_LATER -> main.postDelayed(staleFrameCheck, STALE_FRAME_MS)
        }
        catchUp.reset()
        liveStall.reset()
        request = Request(
            workingUrl[channelKey]?.takeIf { StreamFallback.otherFormat(it) == url } ?: url, headers, userAgent, channelKey,
            originalUrl = url, startAtMs = startAtMs, drm = drm, manifestMime = manifestMime, alternatives = alternatives, subtitle = subtitle,
        )
        // Sedate TV (playback-fix): the software video decoder was for the item before; this one starts on hardware.
        if (decoder.newItem(channelKey) || wantSoftware() != softwareFirst) releaseDecoders() // Sedate live-speed; playback-diag: or this channel's own choice
        // Sedate TV (round 6): a decoder kept from the channel before is not set up again, so the record is told which it is
        // (it said "Decoder: Not known"). A new one, if the video needs it, still replaces this as it is set up.
        else decoderWatch.decoderName?.takeIf { player.videoFormat != null }?.let { diag.decoderKept(it) }
        requestPlaylist = rewindPlaylistId // Sedate rewind-channels
        reconnector.reset()
        reconnector.quick = quick
        pausedAtMs = null
        rewound = false
        applyPreferences(settings) // a new channel starts from the "for all channels" choices
        surroundChecked = false
        audioChecked = false
        subtitlesChecked = false
        tracksNoted = null
        textOffForItem = false // Sedate box-fixes (P1)
        restartedForPictures = false // Sedate box-fixes (P2)
        frameRateMeter.reset()
        tunnelledRate.reset()
        if (player.playbackParameters.speed != 1f) player.setPlaybackSpeed(1f) // a film's speed never carries over
        _state.value = PlaybackState(channelKey = channelKey, isBuffering = true)
        // Sedate TV (playback-fix): a finished recording plays through its own index when it has one (read first, off this thread).
        if (app.tiviate.data.record.RecordingPlayback.candidate(channelKey, url)) resolveIndex() else startCurrent()
    }

    /** Sedate TV (playback-fix): the recording's index is being read (a file's end, or one ranged request to Drive). */
    private var resolving: kotlinx.coroutines.Job? = null

    private fun resolveIndex() {
        val r = request ?: return
        val client = playerClient(r).newBuilder().callTimeout(INDEX_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        val root = java.io.File(context.cacheDir, "recording-play")
        // A recording made before indexes: the list kept from while it recorded (still pointing at this file), if any.
        val legacy = app.tiviate.data.record.RecordingPlayback.idOf(r.channelKey)?.let {
            app.tiviate.data.record.RecordingList(app.tiviate.data.record.RecordingList.dir(app.tiviate.data.record.Recordings.listRoot(context), it)).file
        }
        resolving = bufferScope.launch {
            val list = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                kotlinx.coroutines.withTimeoutOrNull(INDEX_WAIT_MS) {
                    runCatching { app.tiviate.data.record.RecordingPlayback.listFor(r.originalUrl, client, r.headers, r.userAgent, root, legacy) }.getOrNull()
                }
            }
            resolving = null
            if (request?.channelKey != r.channelKey || request?.originalUrl != r.originalUrl) return@launch
            request = request?.let { now ->
                if (list == null) now.copy(indexChecked = true)
                else now.copy(url = list.toURI().toString(), forcedMime = MimeTypes.APPLICATION_M3U8, indexList = list.toURI().toString(), indexChecked = true)
            }
            app.tiviate.data.EventLog.note("Player", if (list != null) "Recording: playing through its index" else "Recording: no index, playing the file as it is")
            startCurrent()
        }
    }

    /** A film keeps its place when reconnecting or resuming after a long pause. */
    // Sedate TV (watch while recording): a recording still being made is a growing (live) list, yet keeps its place like a film.
    private fun isFilm(): Boolean = request?.film == true || archiveSpan != null || request?.let { it.played && it.channelKey.startsWith(VOD_KEY) } == true

    /** [keptPlaceMs]: the place read from the player this one replaces (see [placeToKeep]). */
    private fun startCurrent(keepPlace: Boolean = false, keptPlaceMs: Long? = null) {
        val r = request ?: return
        handingOver = false
        // A film reconnecting mid-way carries on where it was (at its end it starts again, as before).
        val place = if (keepPlace && keptPlaceMs != null) keptPlaceMs
            else if (keepPlace && isFilm() && player.playbackState != Player.STATE_ENDED) player.currentPosition
            else r.startAtMs.takeIf { it > 0 && !r.played }
                // An archive starts at the programme's start: some servers hand it as a list the player reads as live, whose
                // default place is its live end, "now" (GitHub #16, EDEM). 1 ms, not 0: Media3 reads a start of 0 as "no start given".
                ?: 1L.takeIf { archiveSpan != null }
        // (A reconnecting archive stays where it was too: starting over would replay what was seen.)
        startCount++
        rewindChannels.started(requestPlaylist) // Sedate rewind-channels
        main.removeCallbacks(retryRunnable)
        reconnector.onStarted()
        frozenPicture.reset()
        // Sedate TV (playback-fix): the buffer, the stall allowance and the start-up allowance for a frozen picture follow the item.
        val vod = r.channelKey.startsWith(VOD_KEY)
        val profile = BufferProfile.of(vod, r.originalUrl)
        loadControl.profile = profile
        // Sedate live-speed (item 1): a live channel's first start (not a reconnect after it played) starts on less media.
        loadControl.fastStart.begin(if (!vod && archiveSpan == null && !r.played) FastStartPolicy.lineOf(r.url) else null)
        fastStartMs = loadControl.fastStart.startMs(settings.bufferPreset.startMs)
        catchUp.reset().speed?.let { player.setPlaybackSpeed(it) } // Sedate live-speed (item 4)
        liveStall.reset()
        watchdog.bufferingLimitMs = StallAllowance.limitMs(vod)
        itemStartPositionMs = place ?: 0L
        lastBytesAt.set(SystemClock.elapsedRealtime())
        // A player-side client: same pool as the app's, plus the catch-up end tag (see SealCatchupInterceptor).
        val upstream: androidx.media3.datasource.DataSource.Factory = OkHttpDataSource.Factory(playerClient(r))
            .setUserAgent(r.userAgent)
            .setDefaultRequestProperties(r.headers)
            .setTransferListener(bytesSeen)
        // Sedate TV (playback-fix): a recording in Google Drive reads through a small disk cache, so a restart or a seek back
        // reads what came already and a decoder switch does not fetch it again (DriveReadAhead).
        val network = if (app.tiviate.data.record.DriveRecordings.inDrive(r.originalUrl)) DriveReadAhead.factory(context, upstream) else upstream
        // Links go over the network; recordings (file://) and picked files (content://) are read locally.
        // Stalker portal channels are stored as stalker:// links: each connect (and reconnect) asks the portal for a fresh one.
        val dataSource = androidx.media3.datasource.ResolvingDataSource.Factory(androidx.media3.datasource.DefaultDataSource.Factory(context, network).setTransferListener(bytesSeen)) { spec ->
            val proxied = UdpProxy.rewrite(spec.uri.toString(), settings.udpProxy)
            if (proxied != spec.uri.toString()) spec.withUri(android.net.Uri.parse(proxied))
            else if (spec.uri.scheme != app.tiviate.data.stalker.StalkerLinks.SCHEME) spec
            else spec.withUri(android.net.Uri.parse(app.tiviate.data.stalker.StalkerLinks.resolve(spec.uri.toString()) ?: throw java.io.IOException("The portal gave no link for this channel")))
                .withAdditionalHeaders(app.tiviate.data.stalker.StalkerLinks.headers(spec.uri.toString()))
        }
        // Rewind live TV: an ordinary live link plays from the buffer once it has a few seconds (else as usual).
        val local = if (bufferable(r)) bufferedLocal?.takeIf { bufferedLink == r.url && liveBuffer?.alive == true } ?: run { startBuffer(r); return } else null
        // What plays now isn't buffered (an archive, a film, DRM): the buffer of the channel before it lets go of its connection.
        if (local == null) { keepLeftChannel(null); dropBuffer() } // Sedate rewind-channels: kept first, when it may be
        val item = MediaItem.Builder()
            .setUri(local ?: r.url)
            .setMimeType(if (local != null) androidx.media3.common.MimeTypes.APPLICATION_M3U8 else r.forcedMime ?: r.manifestMime ?: StreamType.mimeFromUrl(r.url) ?: recordingMime(r))
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build())
            .apply {
                r.subtitle?.let { s ->
                    val mime = if (s.path.endsWith(".vtt", ignoreCase = true)) androidx.media3.common.MimeTypes.TEXT_VTT else androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
                    setSubtitleConfigurations(
                        listOf(
                            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.fromFile(java.io.File(s.path)))
                                .setMimeType(mime).setLanguage(s.language).setLabel(s.label).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build(),
                        ),
                    )
                }
            }
            .build()
        val live = archiveSpan == null && !r.channelKey.startsWith(VOD_KEY) && StreamType.lengthIsMadeUp(r.url)
        // Sedate TV (playback-fix): a recording's file is MPEG-TS: only the TS reader is tried (no sniffing through the others).
        val extractors = if (recordingMime(r) == MimeTypes.VIDEO_MP2T && item.localConfiguration?.mimeType == MimeTypes.VIDEO_MP2T) TS_ONLY else EXTRACTORS
        val factory = DefaultMediaSourceFactory(if (live) androidx.media3.datasource.DataSource.Factory { LengthUnknown(dataSource.createDataSource()) } else dataSource, extractors)
        // Sedate TV (playback-fix): a file's loads are retried by Media3 itself (a ranged request from where it was) before
        // the watchdog would ever rebuild it.
        if (vod) factory.setLoadErrorHandlingPolicy(FILE_RETRIES)
        r.drm?.let { spec -> val manager = DrmSupport.sessionManager(spec, network); factory.setDrmSessionManagerProvider { manager } }
        // A kind of link this build has no player part for (rtsp://, Smooth Streaming): the error card, not a crash (report #132).
        val source = try {
            if (hlsReadStream == r.url && r.drm == null && item.localConfiguration?.mimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8) {
                androidx.media3.exoplayer.hls.HlsMediaSource.Factory(dataSource).setAllowChunklessPreparation(false)
                    .setExtractorFactory(HlsIgnoringPlaylistCodecs).createMediaSource(item)
            } else factory.createMediaSource(item)
        } catch (e: IllegalStateException) {
            val kind = android.net.Uri.parse(r.url).scheme ?: "?"
            app.tiviate.data.EventLog.problem("Player", "No player for $kind links: ${e.cause?.message ?: e.message}")
            showIssue(PlaybackIssue.UNSUPPORTED_FORMAT, "$kind://")
            return
        }
        // Sedate live-speed: the old item's requests are closed as the new item is handed over (one-connection lines, CallGate).
        val oldCalls = callGate.snapshot()
        if (place != null) player.setMediaSource(source, place) else player.setMediaSource(source, /* resetPosition = */ true)
        CallGate.close(oldCalls)
        player.prepare()
        if (pausedAtMs == null) player.play() else player.pause()
    }

    /** Live (not a film or an archive), a web link with no DRM or DASH, and not already found unbufferable. */
    // A film is known by its key from the start: "it is a film" is otherwise only learnt once it plays, after this is asked.
    private fun bufferable(r: Request): Boolean = settings.liveRewind && !isFilm() && !r.channelKey.startsWith(VOD_KEY) && r.drm == null && unbufferable != r.url &&
        r.manifestMime != androidx.media3.common.MimeTypes.APPLICATION_MPD && (r.url.startsWith("http://") || r.url.startsWith("https://")) &&
        !r.url.substringBefore('?').endsWith(".mpd") && UdpProxy.rewrite(r.url, settings.udpProxy) == r.url

    /** The rewind buffer stops downloading and forgets what it kept: one-connection accounts need the connection back. */
    private fun dropBuffer() {
        if (bufferedLink == null && liveBuffer?.alive != true) return
        liveBuffer?.clear()
        bufferedLink = null
        bufferedLocal = null
    }

    private fun startBuffer(r: Request, resumeKept: Boolean = false) {
        val window = settings.liveRewindMinutes * 60_000L
        // Sedate rewind-channels: the channel left may be kept; the one tuned may be a kept one (connected: it plays at
        // once; frozen: it carries on after what it kept).
        // Sedate box-fixes (P3): the channel tuned is taken back first. Kept the other way round, with one channel kept
        // (A, then B, back to A) keeping B let A go just before it was looked for: A started afresh with no history.
        val taken = rewindChannels.take(r.url, window)
        keepLeftChannel(r.url)
        // A second start while a kept channel is carrying on (a reconnect, "Try again") carries on too: a fresh start would wipe it.
        var resume = resumeKept || (resumingLink == r.url && bufferedLink == r.url && bufferedLocal == null) ||
            // Sedate box-fixes (P3): the channel on screen starting again (its connection lost, "Try again", a reconnect)
            // carries on after what it kept: a fresh start wiped the whole rewind history.
            (bufferedLink == r.url && (liveBuffer?.keptSeconds ?: 0.0) > 0.0)
        taken?.let { (kept, local) ->
            app.tiviate.data.EventLog.note("Player", "Rewind: back on a kept channel (${if (local != null) "still connected" else "frozen"}) with ${kept.keptSeconds.toInt()} s kept")
            if (liveBuffer !== kept) liveBuffer?.clear()
            liveBuffer = kept
            bufferPlaylist = requestPlaylist
            if (local != null) {
                diag.firstData() // Sedate TV (round 6): still connected: its data is there already
                bufferedLink = r.url
                bufferedLocal = local
                bufferPlayingSince = SystemClock.elapsedRealtime()
                startCurrent()
                return
            }
            resume = true
        }
        bufferPlaylist = requestPlaylist
        resumingLink = r.url.takeIf { resume }
        // Sedate rewind-channels: end (and the folder below, and the refusal check in the answer).
        val buffer = liveBuffer?.takeIf { it.windowMs == window } ?: LiveBuffer(rewindChannels.freeDir(null), http, window).also { liveBuffer?.clear(); liveBuffer = it }
        buffer.onFirstBytes = { diag.firstData() } // Sedate TV (round 6): the record's first data is the provider's, not the local list's
        bufferedLink = r.url
        bufferedLocal = null
        // Sedate TV (playback-fix): the previous channel's last picture does not stay under the new one's spinner, and the
        // old list (perhaps a kept channel's, still filling) is no longer read.
        if (player.currentMediaItem != null) {
            handingOver = true // the spinner stays while the buffer fills
            // Sedate live-speed (item 3): the item goes without stop(), which let the video decoder go; its connection is
            // closed at once. The last picture goes after STALE_FRAME_MS if the new one has not come (play()).
            val oldCalls = callGate.snapshot()
            player.clearMediaItems()
            CallGate.close(oldCalls)
            _state.update { it.copy(isBuffering = true) }
        }
        main.removeCallbacks(bufferStallCheck)
        if (rewindChannels.hasConnected(requestPlaylist)) main.postDelayed(bufferStallCheck, BUFFER_STALL_MS)
        val started = Any().also { bufferStart = it }
        bufferScope.launch {
            val local = buffer.start(r.url, r.userAgent, r.headers, keep = resume)
            if (request?.url != r.url) return@launch // another channel meanwhile
            if (bufferStart !== started) return@launch // this channel started again meanwhile: the newer start answers
            // Sedate rewind-channels: refused while kept channels held connections on its line: they let go, and it is tried again.
            if (local == null && rewindChannels.startFailed(requestPlaylist, buffer.lastHttpCode)) return@launch startBuffer(r, resume)
            main.removeCallbacks(bufferStallCheck)
            if (local == null) {
                if (unbufferable != r.url) app.tiviate.data.EventLog.note("Player", "Rewind can't keep this channel (no usable stream for it): playing it without Rewind")
                unbufferable = r.url
            } else { bufferedLocal = local; bufferPlayingSince = SystemClock.elapsedRealtime(); stuckLists = 0 }
            // Sedate box-fixes (P3): where a Rewind start's time goes (the provider's first bytes, then the first segments).
            buffer.startTiming?.let { t ->
                app.tiviate.data.EventLog.note("Player", "Rewind buffer: first data ${t.firstBytesMs} ms after it started, ready after ${t.readyMs} ms with %.1f s in ${t.parts} parts${if (t.resumed) ", ${buffer.keptSeconds.toInt()} s kept in all" else ""}".format(java.util.Locale.US, t.media))
            }
            startCurrent()
        }
    }

    /** Sedate TV (playback-fix): the rewind buffer's list was found stuck this many times in a row on this channel. */
    private var stuckLists = 0

    private fun isPlaylistStuck(error: PlaybackException): Boolean =
        generateSequence<Throwable>(error) { it.cause }.any { it is androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker.PlaylistStuckException }

    /** The box's own sound decoder failed: FFmpeg's from now on, for this run of the app (GitHub #88). */
    private var softwareAudio = false

    private val frozenPicture = FrozenPictureWatch()
    /** Sedate box-fixes (P2): this item was started again once for a picture that stopped with no pictures going in. */
    private var restartedForPictures = false

    /** A new player with the decoders chosen now, carrying on where the stream was. */
    private fun rebuildAndResume() {
        val place = placeToKeep()
        rebuildPlayer()
        startCurrent(keepPlace = true, keptPlaceMs = place)
    }

    /**
     * Sedate live-speed (item 3): the decoder choice changed (software for this item, or hardware again): the same player
     * lets its decoders go, and the item starts again where it was on the decoders chosen now.
     */
    private fun switchDecoderAndResume() {
        val place = placeToKeep()
        releaseDecoders()
        startCurrent(keepPlace = true, keptPlaceMs = place)
    }

    /** stop() resets the renderers, so the next start sets its decoders up afresh through [decoderChoice]. */
    private fun releaseDecoders() {
        softwareFirst = wantSoftware() // Sedate playback-diag
        val oldCalls = callGate.snapshot()
        player.stop()
        CallGate.close(oldCalls)
    }

    /** Sedate TV (playback-fix): a new player with the decoders chosen now (the caller starts what plays). */
    private fun rebuildPlayer() {
        player.removeListener(listener)
        player.release()
        player = buildPlayer(settings)
        applyPreferences(settings)
        boundView?.player = player
    }


    private fun handleError(error: PlaybackException) {
        val r = request ?: return
        // Sedate TV (playback-fix): a recording's index list that fails before playing: the file itself, as before indexes.
        if (r.indexList != null && !r.played) {
            app.tiviate.data.EventLog.note("Player", "Recording: its index did not play (${error.errorCodeName}); playing the file as it is")
            request = r.copy(url = r.originalUrl, indexList = null, forcedMime = null)
            startCurrent()
            return
        }
        // Sedate TV (playback-fix): the rewind buffer's own list stops growing (a feed it cannot cut): the channel plays without Rewind.
        if (bufferedLocal != null && bufferedLink == r.url && isPlaylistStuck(error)) {
            if (++stuckLists >= 2) {
                app.tiviate.data.EventLog.note("Player", "Rewind can't keep this channel (its stream gave nothing usable to keep): playing it without Rewind")
                unbufferable = r.url
                keepLeftChannel(null); dropBuffer()
                stuckLists = 0
                startCurrent()
                return
            }
        }
        // Sedate box-fixes (P1): a subtitle track never stops the picture and sound. Subtitles go off for this item and it plays
        // on from where it was (a second failure with subtitles off is not a subtitle's, and goes on below).
        if (SubtitleSafety.textTrackFailed(error) && !textOffForItem) {
            textOffForItem = true
            app.tiviate.data.EventLog.note("Player", "A subtitle track could not be shown (${app.tiviate.data.Logs.clean(generateSequence<Throwable>(error) { it.cause }.last().message ?: error.errorCodeName)}): subtitles off for this item, playing on")
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            startCurrent(keepPlace = true)
            return
        }
        when {
            audioDecoderFailed(error) && !softwareAudio && !settings.preferSoftwareAudio -> {
                // GitHub #88 (Fire TV Stick 4K Max): MPEG Layer 2 sound that the box's decoder can't take. The same
                // channel again with the software decoder, as "Prefer software audio decoder" would.
                softwareAudio = true
                app.tiviate.data.EventLog.note("Player", "Sound decoder failed (${(error as androidx.media3.exoplayer.ExoPlaybackException).rendererFormat?.sampleMimeType}): software audio from now on")
                rebuildAndResume()
                return
            }
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            // Raima (TOX3, report #166): the HLS playlist describes other tracks than the stream carries, so the player
            // can't match them. Read the stream itself (as for a playlist that lists no sound), before any other link
            // form: the .ts form of these links is refused (403), which then blamed the provider.
            hlsTracksMismatch(error) && hlsReadStream != r.url && r.drm == null &&
                player.currentMediaItem?.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8 -> {
                hlsReadStream = r.url
                app.tiviate.data.EventLog.note("Player", "The playlist's tracks don't match the stream: reading the stream itself")
                startCurrent(keepPlace = true)
                return
            }
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED && r.forcedMime == null && !r.played -> {
                // URL without an extension that is actually HLS: retry once as HLS.
                request = r.copy(forcedMime = MimeTypes.APPLICATION_M3U8)
                startCurrent()
                return
            }
        }
        val status = httpStatus(error)
        val issue = PlaybackIssue.classify(status, error.errorCode)
        // The server doesn't know this link: the next form of it.
        val next = r.alternatives.firstOrNull()
        if (next != null && !r.played && StreamFallback.nextFormWorthTrying(issue)) {
            app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)} failed (${status?.let { "HTTP $it" } ?: error.errorCodeName}); next: ${app.tiviate.data.Logs.archiveForm(next)}")
            request = r.copy(url = next, originalUrl = next, forcedMime = null, alternatives = r.alternatives.drop(1))
            startCurrent()
            return
        }
        // A catch-up link is built from the playlist's own catchup template: swapping the extension
        // produces a URL the provider never promised. On Huawei UWP archives the .ts form of a playseek
        // link 404s unconditionally, so when such a link hiccuped mid-playback the swap abandoned the
        // working stream for a dead one and the reconnect loop kept hitting 404.
        val other = if (r.url.contains("playseek=", ignoreCase = true)) null else StreamFallback.otherFormat(r.url)
        if (other != null && !r.played && StreamFallback.worthTrying(issue, r.triedOtherFormat)) {
            // Logged here too: a report showed only the other form's failure, never why the channel's own link failed.
            app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)} failed (${status?.let { "HTTP $it" } ?: error.errorCodeName}); trying ${app.tiviate.data.Logs.archiveForm(other)}")
            request = r.copy(url = other, forcedMime = null, triedOtherFormat = true)
            workingUrl[r.channelKey] = other // kept only if it plays (cleared below on a second failure)
            startCurrent()
            return
        }
        if (r.triedOtherFormat && !r.played) {
            // The other format failed too: reconnect attempts (and "Try again") use the channel's own link.
            workingUrl.remove(r.channelKey)
            request = r.copy(url = r.originalUrl, forcedMime = null)
        }
        // The deepest cause says where it failed ("Failed to connect to host:port"): a report alone showed no more than the code.
        val cause = generateSequence(error.cause) { it.cause }.lastOrNull()?.let { " — " + app.tiviate.data.Logs.clean(it.message ?: it.javaClass.simpleName) }.orEmpty()
        val what = "${app.tiviate.data.Logs.archiveForm(r.url)}: ${status?.let { "HTTP $it" } ?: error.errorCodeName} (${issue.name}), played=${r.played}$cause"
        // A stream Tiviate can't decode is Tiviate's to fix; dead channels and busy accounts are the provider's.
        if (issue == PlaybackIssue.UNSUPPORTED_FORMAT) app.tiviate.data.EventLog.problem("Player", what) else app.tiviate.data.EventLog.note("Player", what)
        reconnector.onIssue(issue, status?.let { "HTTP $it" } ?: error.errorCodeName, played = r.played)
    }

    override fun togglePause() {
        if (request == null) return
        val paused = pausedAtMs
        if (paused == null) {
            player.pause()
            stopCatchUp() // Sedate live-speed: never faster while paused, nor after it (live then plays behind on purpose)
            pausedAtMs = SystemClock.elapsedRealtime()
            rewound = true // live TV picks up from here, behind the live picture
            _state.update { it.copy(isPaused = true) }
        } else {
            pausedAtMs = null
            _state.update { it.copy(isPaused = false) }
            when {
                isFilm() -> player.play() // a paused film carries on from the same place
                // Long pauses on live streams: rejoin the live edge with a fresh connection.
                SystemClock.elapsedRealtime() - paused > LIVE_REJOIN_MS -> { rewound = false; startCurrent() }
                else -> player.play()
            }
        }
    }

    /** A resync changed the playing channel's link (e.g. a rotated token): later reconnects use it. */
    fun updateUrl(channelKey: String, url: String) {
        val r = request ?: return
        if (r.channelKey != channelKey || r.originalUrl == url) return
        // Playing on the other format: follow the new link in that same format.
        val onFallback = r.url != r.originalUrl
        request = r.copy(url = if (onFallback) StreamFallback.otherFormat(url) ?: url else url, originalUrl = url, forcedMime = null)
    }

    /** Leaves a pause and rejoins the live edge with a fresh connection. */
    fun goLive() {
        if (request == null) return
        stopCatchUp() // Sedate live-speed
        pausedAtMs = null
        rewound = false
        _state.update { it.copy(isPaused = false) }
        startCurrent()
    }

    override fun retryNow() {
        // "Try again" starts over from the best known link, with format guessing allowed again (a recording's index list stays).
        request = request?.let { r ->
            if (r.indexList != null) r.copy(url = r.indexList, forcedMime = MimeTypes.APPLICATION_M3U8, played = false)
            else r.copy(url = workingUrl[r.channelKey] ?: r.originalUrl, forcedMime = null, triedOtherFormat = false, played = false)
        }
        reconnector.reset()
        diag.restarted() // Sedate playback-diag
        _state.update { it.copy(error = null, issue = null, issueDetail = null, isBuffering = true) }
        startCurrent(keepPlace = true)
    }

    /**
     * The archived programme playing (start, stop), or null for live TV. Some providers hand catch-up as a
     * list the player reads as live — the duration it reports then covers the last few segments — so the
     * programme's own span is what the bar measures against.
     */
    @Volatile var archiveSpan: Pair<Long, Long>? = null

    /** The channel's live link while an archive plays: an archive form that is this link plus a query can be ignored. */
    @Volatile var archiveLive: String? = null

    /** The server answered every archive link with live TV (GitHub #31): the caller plays the channel live and says so. */
    var onArchiveIgnored: (() -> Unit)? = null

    /**
     * Once an archive link's window is known (its timeline arrived): did the server ignore the archive query? Then the
     * next form, or the caller takes over. Checked once per link: a growing list (EDEM) changes its window all the time.
     */
    private fun checkArchiveWindow(timeline: androidx.media3.common.Timeline) {
        val r = request ?: return
        val span = archiveSpan ?: return
        if (r.archiveChecked || timeline.isEmpty) return
        val window = timeline.getWindow(player.currentMediaItemIndex.coerceIn(0, timeline.windowCount - 1), androidx.media3.common.Timeline.Window())
        if (window.durationMs == C.TIME_UNSET || window.durationMs <= 0) return // not known yet: the next update
        request = r.copy(archiveChecked = true)
        if (!archiveIgnored(r.url, archiveLive, window.isLive, window.durationMs, span.first, span.second, System.currentTimeMillis())) return
        val next = r.alternatives.firstOrNull()
        app.tiviate.data.EventLog.note("Player", "${app.tiviate.data.Logs.archiveForm(r.url)}: the server sent live TV, not the archive" + (next?.let { "; next: ${app.tiviate.data.Logs.archiveForm(it)}" } ?: ""))
        if (next != null) {
            request = r.copy(url = next, originalUrl = next, forcedMime = null, alternatives = r.alternatives.drop(1))
            startCurrent()
        } else {
            onArchiveIgnored?.invoke()
        }
    }

    override fun seekInfo(): SeekInfo? {
        val p = player
        // An archive knows its own span before the player has parsed anything: the bar is there from the
        // first moment of the stretch, so it does not blink away between one stretch and the next.
        archiveSpan?.let { span ->
            val total = (span.second - span.first).coerceAtLeast(1L)
            return SeekInfo(p.currentPosition.coerceIn(0, total), total, live = false)
        }
        if (request == null || !p.isCurrentMediaItemSeekable) return null
        val duration = p.duration
        if (duration == C.TIME_UNSET || duration <= 0) return null
        val live = p.isCurrentMediaItemLive
        // A live list's last few segments aren't worth a bar; Tiviate's own buffer (Rewind live TV) has one from the start.
        val ownBuffer = bufferedLocal != null && bufferedLink == request?.url || request?.channelKey?.startsWith(VOD_KEY) == true // Sedate TV: a recording in progress
        if (live && duration < MIN_REWIND_MS && !ownBuffer) return null
        return SeekInfo(p.currentPosition.coerceIn(0, duration), duration, live, rewound = live && rewound)
    }

    /** The viewer paused live TV or moved back in it: the bar's Live button and Options → Back to live show. */
    private var rewound = false

    /** Sedate TV (round 8), for tests: the mark [seekInfo] carries as [SeekInfo.rewound], read even before there is a window. */
    internal val rewoundMark: Boolean get() = rewound

    override fun seekTo(positionMs: Long) {
        val info = seekInfo() ?: return
        val target = positionMs.coerceIn(0, info.durationMs)
        // GitHub #105 (RWKomov): something sends an archive back to its start seconds after a jump; the report names the caller.
        val caller = if (target < 1_000 && info.positionMs > 10_000) " from " + Throwable().stackTrace.drop(1).take(4).joinToString(" < ") { "${it.className}.${it.methodName}:${it.lineNumber}" } else ""
        if (archiveSpan != null) app.tiviate.data.EventLog.note("Player", "Archive seek ${info.positionMs / 1000}s → ${target / 1000}s of ${info.durationMs / 1000}s$caller")
        // Forward into the live end of a rewind window: back to the live edge (going back always goes back, even in a short window).
        val toEdge = info.live && target >= info.durationMs - LIVE_EDGE_MS && target > info.positionMs
        if (info.live) rewound = !toEdge
        stopCatchUp() // Sedate live-speed: a move the viewer made
        if (toEdge) player.seekToDefaultPosition() else player.seekTo(target)
    }

    override fun seekBy(deltaMs: Long) {
        seekInfo()?.let { seekTo(it.positionMs + deltaMs) }
    }

    override fun setSpeed(speed: Float) = player.setPlaybackSpeed(speed)

    override val speed: Float get() = player.playbackParameters.speed

    override fun stop() {
        // Callers may arrive from a background coroutine (e.g. after a playlist sync): the player only runs on its own thread.
        if (Looper.myLooper() != player.applicationLooper) { main.post { stop() }; return }
        main.removeCallbacks(retryRunnable)
        main.removeCallbacks(staleFrameCheck) // Sedate live-speed
        stopCatchUp()
        liveStall.reset()
        firstShownKey = null // Sedate TV (splash-ready)
        if (request != null) diag.stopped() // Sedate playback-diag
        request = null
        pausedAtMs = null
        handingOver = false
        val oldCalls = callGate.snapshot() // Sedate live-speed: multi-view's tiles must not open next to this connection
        player.stop()
        CallGate.close(oldCalls)
        player.clearMediaItems()
        _state.value = PlaybackState()
        liveBuffer?.clear()
        rewindChannels.clear() // Sedate rewind-channels: multi-view, Stop, Home
        bufferedLink = null
    }

    override fun release() {
        diag.stopped() // Sedate playback-diag
        main.removeCallbacksAndMessages(null)
        liveBuffer?.clear()
        rewindChannels.clear() // Sedate rewind-channels
        player.removeListener(listener)
        player.release()
    }

    override fun audioTracks(): List<TrackOption> = options(C.TRACK_TYPE_AUDIO)
    override fun textTracks(): List<TrackOption> = options(C.TRACK_TYPE_TEXT)
    override fun videoTracks(): List<TrackOption> = options(C.TRACK_TYPE_VIDEO)

    override fun selectVideo(option: TrackOption?) {
        val builder = player.trackSelectionParameters.buildUpon()
        if (option == null) {
            builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        } else {
            val (group, index) = findTrack(option, C.TRACK_TYPE_VIDEO) ?: return
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
        }
        player.trackSelectionParameters = builder.build()
        restartIfTunneled()
    }

    /** True unless the viewer picked a fixed quality for this channel. */
    fun isAutoQuality(): Boolean = player.trackSelectionParameters.overrides.values.none { it.type == C.TRACK_TYPE_VIDEO }

    override fun stats(): PlaybackStats {
        val v = player.videoFormat
        val a = player.audioFormat
        return PlaybackStats(
            videoCodec = v?.let { codecName(it) },
            width = v?.width?.takeIf { it > 0 } ?: 0,
            height = v?.height?.takeIf { it > 0 } ?: 0,
            frameRate = v?.frameRate?.takeIf { it > 0 } ?: _state.value.frameRate,
            videoBitrate = v?.bitrate?.takeIf { it > 0 },
            audioCodec = a?.let { codecName(it) },
            audioChannels = a?.channelCount?.takeIf { it > 0 } ?: 0,
            sampleRate = a?.sampleRate?.takeIf { it > 0 } ?: 0,
            bufferedMs = player.totalBufferedDuration,
            droppedFrames = player.videoDecoderCounters?.droppedBufferCount ?: 0,
            decoder = decoderWatch.statsLine(v), // Sedate reddit-fixes (B1); round 6: the video playing now, not the one the decoder was set up for
            bandwidthKbps = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(context).bitrateEstimate / 1000,
        )
    }

    private fun codecName(f: Format): String =
        (f.codecs?.substringBefore('.')?.takeIf { it.isNotBlank() } ?: f.sampleMimeType?.substringAfter('/') ?: "?").uppercase(Locale.ROOT)

    override fun selectAudio(option: TrackOption) {
        request?.channelKey?.let { audioPicks[it] = TextPick(option.language, option.label) }
        app.tiviate.data.EventLog.note("Player", "Audio picked: ${option.label}")
        applyAudio(option)
    }

    /** GitHub #134 (zlxyc): the sound track picked on each channel, put back when it plays again, while Tiviate runs. */
    private val audioPicks = HashMap<String, TextPick>()
    private var audioChecked = false

    /** The channel's own sound choice, if it has one; false lets the defaults (surround first, language) decide. */
    private fun restoreAudio(): Boolean {
        val pick = request?.channelKey?.let { audioPicks[it] } ?: return false
        val options = options(C.TRACK_TYPE_AUDIO)
        if (options.isEmpty()) return true // its tracks aren't listed yet: again when they are
        audioChecked = true
        val match = options.firstOrNull { it.language == pick.language && it.label == pick.label } ?: options.firstOrNull { it.language == pick.language }
        if (match != null && !match.selected) applyAudio(match)
        return true
    }

    private fun applyAudio(option: TrackOption) {
        val (group, index) = findTrack(option, C.TRACK_TYPE_AUDIO) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            .build()
        restartIfTunneled()
    }

    /**
     * Tunneled playback can't swap one track in place on many TV chips: playback broke until the channel was changed
     * (Reddit). The stream restarts where it was, keeping the track just chosen (a channel change is what clears it).
     */
    private fun restartIfTunneled() {
        if (settings.useTunneling && request != null) main.post { startCurrent(keepPlace = true) }
    }

    override fun selectText(option: TrackOption?) {
        request?.channelKey?.let { textPicks[it] = option?.let { o -> TextPick(o.language, o.label) } }
        applyText(option)
    }

    /** GitHub #126 (zlxyc): the subtitles picked on each channel (null = off), put back when it plays again, while Tiviate runs. */
    private val textPicks = HashMap<String, TextPick?>()

    private data class TextPick(val language: String?, val label: String)

    /** The channel's own subtitle choice, if it has one; false lets the defaults decide. */
    private fun restoreSubtitles(): Boolean {
        val key = request?.channelKey ?: return false
        if (!textPicks.containsKey(key)) return false
        val pick = textPicks[key]
        val options = options(C.TRACK_TYPE_TEXT)
        if (pick != null && options.isEmpty()) return true // its tracks aren't listed yet: again when they are
        subtitlesChecked = true
        if (pick == null) applyText(null)
        else (options.firstOrNull { it.language == pick.language && it.label == pick.label } ?: options.firstOrNull { it.language == pick.language })?.let(::applyText)
        return true
    }

    private fun applyText(option: TrackOption?) {
        val builder = player.trackSelectionParameters.buildUpon()
        if (option == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            val (group, index) = findTrack(option, C.TRACK_TYPE_TEXT) ?: return
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
        }
        player.trackSelectionParameters = builder.build()
    }

    override fun bindView(view: PlayerView) {
        boundView = view
        view.player = player
    }

    private fun options(type: Int): List<TrackOption> {
        val out = ArrayList<TrackOption>()
        player.currentTracks.groups.forEachIndexed { gi, group ->
            if (group.type != type) return@forEachIndexed
            for (ti in 0 until group.length) {
                if (!group.isTrackSupported(ti)) continue
                val f = group.getTrackFormat(ti)
                val name = f.label ?: if (isClosedCaptions(f)) "CC" else f.language?.let { Locale.forLanguageTag(it).displayLanguage.takeIf(String::isNotBlank) } ?: "Track ${out.size + 1}"
                val label = when (type) {
                    C.TRACK_TYPE_AUDIO -> listOfNotNull(name, audioBadge(f)).joinToString(" · ")
                    C.TRACK_TYPE_VIDEO -> listOfNotNull(
                        "${f.width} × ${f.height}".takeIf { f.width > 0 && f.height > 0 },
                        f.bitrate.takeIf { it > 0 }?.let { "%.1f Mbps".format(Locale.ROOT, it / 1_000_000f) },
                    ).joinToString(" · ").ifBlank { "Track ${out.size + 1}" }
                    else -> name
                }
                out += TrackOption(gi, ti, label, group.isTrackSelected(ti), f.language, trackKey(f))
            }
        }
        return out
    }

    /** Identity of a track format, used to re-find it after the track list changed. */
    private fun trackKey(f: Format): String =
        listOf(f.sampleMimeType, f.codecs, f.language, f.label).joinToString("|") { it ?: "" }

    /**
     * Resolve a picker entry against the *current* tracks. The entry may be old
     * (the list was read when the dialog opened, and tracks come and go as a
     * live stream is parsed), so the positional index is only trusted when it
     * still points at the same format; otherwise the format is searched for.
     */
    private fun findTrack(option: TrackOption, type: Int): Pair<Tracks.Group, Int>? {
        val groups = player.currentTracks.groups
        val direct = groups.getOrNull(option.groupIndex)
        if (direct != null && direct.type == type && option.trackIndex < direct.length &&
            trackKey(direct.getTrackFormat(option.trackIndex)) == option.formatKey
        ) {
            return direct to option.trackIndex
        }
        for (group in groups) {
            if (group.type != type) continue
            for (index in 0 until group.length) {
                if (trackKey(group.getTrackFormat(index)) == option.formatKey) return group to index
            }
        }
        return null
    }

    private fun Tracks.selectedFormat(type: Int): Format? {
        for (group in groups) {
            if (group.type != type) continue
            for (i in 0 until group.length) if (group.isTrackSelected(i)) return group.getTrackFormat(i)
        }
        return null
    }

    private fun httpStatus(error: PlaybackException): Int? {
        var t: Throwable? = error
        while (t != null) {
            if (t is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) return t.responseCode
            t = t.cause
        }
        return null
    }

    companion object {
        private const val LIVE_REJOIN_MS = 30_000L
        /** Live channels get a seek bar only when the provider keeps at least this much to rewind. */
        private const val MIN_REWIND_MS = 2 * 60_000L
        /** Sedate rewind-channels: how often kept channels are looked at (time over, connections, disk). */
        private const val KEPT_REVIEW_MS = 2_000L
        private const val LIVE_EDGE_MS = 10_000L
        private const val BUSY_NOTICE = "Your account is busy on another device — waiting for it to free up…"

        private val EXTRACTORS = DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
            .setConstantBitrateSeekingEnabled(true)
            // Closed captions ride inside the video, and IPTV streams seldom announce them: offer them anyway, as
            // ExoPlayer once did (Reddit, 5 Dec 2026). A channel without any shows nothing when they are chosen.
            .setTsSubtitleFormats(listOf(Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).build()))

        /**
         * Sedate TV (playback-fix): a recording's MPEG-TS file is read by the TS reader alone. Sedate box-fixes (P1): set up
         * as [EXTRACTORS] is, so DVB subtitles are turned into cues while reading (the hand-built reader handed them on raw).
         */
        private val TS_ONLY = SubtitleSafety.TsOnly(
            DefaultExtractorsFactory()
                .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
                .setTsExtractorMode(androidx.media3.extractor.ts.TsExtractor.MODE_SINGLE_PMT)
                .setTsSubtitleFormats(listOf(Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).build())),
        )

        /** Sedate TV (playback-fix): a file's loads are tried again up to 10 times, from where they stopped. */
        private val FILE_RETRIES = androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(10)

        /** How long a recording's index may take to read (Drive: one ranged request) before the file plays as it is. */
        private const val INDEX_WAIT_MS = 6_000L
        /** Bytes within this long count as "still arriving". */
        private const val BYTES_RECENT_MS = 5_000L
        /** No picture this long after the viewer's channel started, with a kept channel connected: they are frozen (8b). */
        private const val BUFFER_STALL_MS = 3_500L
        /** Sedate live-speed: the last channel's picture stays this long at most under the next one's spinner. */
        const val STALE_FRAME_MS = 2_500L
        /** Sound formats that go out as they are with passthrough on (no catch-up then). */
        private val ENCODED_AUDIO = setOf(
            MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC, MimeTypes.AUDIO_AC4, MimeTypes.AUDIO_DTS,
            MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS, MimeTypes.AUDIO_TRUEHD,
        )

        private val SOFTWARE_FIRST = MediaCodecSelector { mimeType, secure, tunneling ->
            MediaCodecUtil.getDecoderInfos(mimeType, secure, tunneling).sortedBy { it.hardwareAccelerated }
        }

        fun audioBadge(f: Format): String? = listOfNotNull(audioCodec(f), audioChannels(f)).joinToString(" ").ifEmpty { null }

        fun audioCodec(f: Format): String? = when (f.sampleMimeType) {
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_AC3 -> "Dolby Digital"
            MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital+"
            MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD -> "DTS"
            MimeTypes.AUDIO_MPEG -> "MP3"
            MimeTypes.AUDIO_MPEG_L2 -> "MP2"
            MimeTypes.AUDIO_OPUS -> "Opus"
            else -> null
        }

        fun audioChannels(f: Format): String? = when (f.channelCount) {
            1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; Format.NO_VALUE -> null; else -> "${f.channelCount}ch"
        }
    }
}

/**
 * Audio sync: the picture follows the audio clock, so reporting the clock [offsetUs] ahead shows
 * pictures sooner, which makes the sound come later. Unknown positions pass through.
 */
/** The HLS playlist named tracks the stream doesn't carry (report #166): Media3 can't bind them. */
internal fun hlsTracksMismatch(error: PlaybackException): Boolean =
    generateSequence<Throwable>(error) { it.cause }.any { it.message?.contains("Unable to bind a sample queue to TrackGroup") == true }

/** A decoder of the sound (not the picture) failed to start or to decode (GitHub #88). */
internal fun audioDecoderFailed(error: PlaybackException): Boolean =
    error is androidx.media3.exoplayer.ExoPlaybackException && error.type == androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER &&
        error.rendererFormat?.sampleMimeType?.let(MimeTypes::isAudio) == true

internal fun shiftAudioClock(positionUs: Long, offsetUs: Long): Long =
    if (positionUs == AudioSink.CURRENT_POSITION_NOT_SET) positionUs else (positionUs + offsetUs).coerceAtLeast(0)

private fun isEnglish(language: String?) = language?.lowercase()?.let { it == "en" || it == "eng" || it.startsWith("en-") } == true

/** Subtitles on by default? Only for English sound, when the setting is on and "for all channels" is not deciding. */
/**
 * A server that ignores an archive's query (?utc=, playseek=) answers with its live window, so what plays is "now", not the
 * programme (GitHub #31, Markíza). Only the live link plus a query is judged: dedicated archive paths (timeshift_abs,
 * /timeshift/) can look live and are real archives. A growing list from the programme's start (EDEM) is long enough; a
 * sealed playseek answer comes as a "recording", then a fraction of the programme's length gives it away.
 */
internal fun archiveIgnored(
    formUrl: String, liveUrl: String?, isLive: Boolean, windowMs: Long, programmeStartMs: Long, programmeEndMs: Long, nowMs: Long,
): Boolean {
    if (liveUrl == null || formUrl == liveUrl || formUrl.substringBefore('?') != liveUrl.substringBefore('?')) return false
    val age = nowMs - programmeStartMs
    if (age < 10 * 60_000 || windowMs <= 0) return false
    if (isLive) return windowMs < age / 2
    // A recording much shorter than the programme: live TV only when Tiviate sealed the list (a playseek link,
    // SealCatchupInterceptor); any other short recording is a short archive and plays.
    val sealed = formUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true) && Regex("""[?&]playseek=""").containsMatchIn(formUrl)
    return sealed && windowMs < (programmeEndMs - programmeStartMs) / 4
}

/**
 * One log line on a channel's tracks: "*" on the ones playing, "(can't play)" on those this device can't decode. A report
 * then shows why a channel is silent or keeps one language (TOX3 reports, 5-6 Dec 2026).
 */
internal fun describeTracks(tracks: Tracks): String {
    fun of(type: Int): List<String> = tracks.groups.filter { it.type == type }.flatMap { g ->
        (0 until g.length).map { i ->
            val f = g.getTrackFormat(i)
            val mime = f.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT) ?: "?"
            val about = when (type) {
                C.TRACK_TYPE_VIDEO -> listOfNotNull(mime, "${f.width}×${f.height}".takeIf { f.width > 0 && f.height > 0 })
                C.TRACK_TYPE_AUDIO -> listOfNotNull(Media3Engine.audioCodec(f) ?: mime, Media3Engine.audioChannels(f), f.language)
                else -> listOf(f.language ?: mime)
            }
            (about + listOfNotNull("*".takeIf { g.isTrackSelected(i) }, "(can't play)".takeIf { !g.isTrackSupported(i) })).joinToString(" ")
        }
    }
    val subtitles = of(C.TRACK_TYPE_TEXT)
    return listOfNotNull(
        "video " + of(C.TRACK_TYPE_VIDEO).joinToString(", ").ifEmpty { "none" },
        "audio " + of(C.TRACK_TYPE_AUDIO).joinToString(", ").ifEmpty { "none" },
        subtitles.takeIf { it.isNotEmpty() }?.let { "subtitles " + it.joinToString(", ") },
    ).joinToString("; ")
}

internal fun autoSubtitles(audioLanguage: String?, enabled: Boolean, forAll: Boolean): Boolean =
    enabled && !forAll && isEnglish(audioLanguage)

internal fun isClosedCaptions(f: Format): Boolean =
    listOf(f.sampleMimeType, f.codecs).any { it == MimeTypes.APPLICATION_CEA608 || it == MimeTypes.APPLICATION_CEA708 }

/** Which subtitle track: English first, then one without a language; none otherwise. */
internal fun pickSubtitle(languages: List<String?>): Int? =
    languages.indexOfFirst(::isEnglish).takeIf { it >= 0 } ?: languages.indexOfFirst { it == null || it == "und" }.takeIf { it >= 0 }

/**
 * Media3 reads an HLS segment for only the codecs its playlist names: AAC sound in a playlist that names only the video is
 * left out (Raima's TOX3, reports #152 #153). For the second try on such a link, the segments are read for what they hold.
 */
private object HlsIgnoringPlaylistCodecs : androidx.media3.exoplayer.hls.HlsExtractorFactory by androidx.media3.exoplayer.hls.HlsExtractorFactory.DEFAULT {
    override fun createExtractor(
        uri: android.net.Uri, format: androidx.media3.common.Format, muxedCaptionFormats: List<androidx.media3.common.Format>?,
        timestampAdjuster: androidx.media3.common.util.TimestampAdjuster, responseHeaders: Map<String, List<String>>,
        sniffingExtractorInput: androidx.media3.extractor.ExtractorInput, playerId: androidx.media3.exoplayer.analytics.PlayerId,
    ) = androidx.media3.exoplayer.hls.HlsExtractorFactory.DEFAULT.createExtractor(
        uri, format.buildUpon().setCodecs(null).build(), muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId,
    )
}

/**
 * A live stream opened as it comes, its length unknown (report #234). With a length, Media3's TS reader jumps to the stream's
 * "end" to measure it: a second connection, which a live server answers with the stream from its start, and Media3 skips
 * through that until the watchdog starts over, every 20 s, with no error. VLC never asks for the end.
 */
@OptIn(UnstableApi::class)
private class LengthUnknown(private val upstream: androidx.media3.datasource.DataSource) : androidx.media3.datasource.DataSource by upstream {
    override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
        upstream.open(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }
}
