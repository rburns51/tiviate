package app.tiviate.diag

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import app.tiviate.data.db.ChannelEntity
import java.io.File

/**
 * Sedate TV (playback-diag): one record per playback start, kept on this box (see [PlaybackRecord] and [RecordStore]).
 *
 * The main player ([app.tiviate.player.Media3Engine]) holds one [EngineHook] and calls it at a few moments (a start, a
 * reconnect, giving up, a stop); everything else is read from the player's own events. Each multi-view tile's player is
 * followed by [tile]. Nothing is ever sent anywhere by itself.
 */
object PlaybackDiag {
    @Volatile var store: RecordStore? = null
        private set
    @Volatile internal var secret: String = ""
        private set
    @Volatile private var pendingFile: File? = null
    /** The channel the app is playing now (PlayerController.current). */
    @Volatile private var nowPlaying: () -> ChannelEntity? = { null }
    /** False while the app is off screen (PlayerController.foreground). */
    @Volatile private var foreground: () -> Boolean = { true }

    /** Multi-view tiles are playing now (the channel test does not run beside them). */
    val multiViewPlaying: Boolean get() = PlaybackDiagTiles.any

    /** At app start (AppGraph's player): where the records are, and what plays. */
    fun install(context: Context, nowPlaying: () -> ChannelEntity?, foreground: () -> Boolean) {
        this.nowPlaying = nowPlaying
        this.foreground = foreground
        if (store != null) return
        val dir = File(context.filesDir, DIR)
        val s = RecordStore(dir)
        store = s
        secret = readSecret(dir)
        pendingFile = File(dir, PENDING)
        ChannelDecoders.init(dir)
        s.load()
        // A start still open when the app last closed (a crash, a restart): kept as "the app closed".
        val pending = pendingFile
        Thread {
            runCatching {
                if (pending != null && pending.exists()) {
                    RecordCodec.decode(pending.readText().trim())?.let { s.add(it.copy(ended = PlaybackRecord.Ended.APP_CLOSED)) }
                    pending.delete()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** A random value made once per box (private folder), for [Redact.serverTag]. */
    private fun readSecret(dir: File): String = runCatching {
        val f = File(dir, SECRET)
        f.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.length >= 16 } ?: run {
            dir.mkdirs()
            val bytes = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            bytes.joinToString("") { "%02x".format(it) }.also { f.writeText(it) }
        }
    }.getOrDefault("")

    /** The main player's hook; [facts] and [reason] are asked as the engine knows them at that moment. */
    fun forEngine(reason: DecoderChoiceInfo, facts: () -> EngineFacts): EngineHook = EngineHook(reason, facts)

    /** Follows a multi-view tile's player from its first load until it is released. [index]: the tile, from 0. */
    @OptIn(UnstableApi::class)
    fun tile(player: ExoPlayer, channel: ChannelEntity, index: Int? = null) {
        val hook = TileHook(channel, index)
        player.addAnalyticsListener(hook)
    }

    /** What a record knows at its start from the engine's key and link (and, for a channel, the channel playing). */
    internal fun baseFor(engineKey: String, url: String, catchUp: Boolean, now: Long): PlaybackRecord {
        val kind = when {
            engineKey.startsWith("vod:recording:") -> PlaybackRecord.Kind.RECORDING
            engineKey.startsWith("vod:") -> PlaybackRecord.Kind.FILM
            catchUp -> PlaybackRecord.Kind.CATCH_UP
            else -> PlaybackRecord.Kind.LIVE
        }
        val ch = if (kind == PlaybackRecord.Kind.LIVE || kind == PlaybackRecord.Kind.CATCH_UP) nowPlaying() else null
        return PlaybackRecord(
            atMs = now, kind = kind, channel = ch?.name, number = ch?.number, playlistId = ch?.playlistId, channelKey = ch?.stableKey,
            scheme = Redact.scheme(url), linkTag = Redact.serverTag(url, secret), catchUp = catchUp,
        )
    }

    internal fun save(record: PlaybackRecord) {
        store?.add(record)
        clearPending()
    }

    internal fun savePending(record: PlaybackRecord) {
        val f = pendingFile ?: return
        val line = RecordCodec.encode(record)
        Thread { runCatching { f.parentFile?.mkdirs(); f.writeText(line) } }.apply { isDaemon = true }.start()
    }

    private fun clearPending() {
        val f = pendingFile ?: return
        Thread { runCatching { f.delete() } }.apply { isDaemon = true }.start()
    }

    internal fun inForeground(): Boolean = runCatching { foreground() }.getOrDefault(true)

    /** "Send logs": the records as a section of the shared log (already redacted: see [PlaybackRecord]). */
    fun exportSection(): String {
        val s = store ?: return ""
        s.flush()
        return RecordExport.text(s.records.value, System.currentTimeMillis())
    }

    /** Clears every record (the screen's "Clear Playback Records"). */
    fun clear() {
        store?.clear()
        clearPending()
    }

    private const val DIR = "playback-records"
    private const val SECRET = "server-code.key"
    private const val PENDING = "open-start.json"

    /** A start still waiting for its first picture is written to disk at this point, in case the app is closed then. */
    internal const val PENDING_FIRST_MS = 45_000L
    internal const val PENDING_EVERY_MS = 5 * 60_000L
}

/**
 * The player's events for a [PlaybackSession]: shared by the main player and the tiles. Runs on the player's application
 * thread, like every Media3 event.
 */
@OptIn(UnstableApi::class)
abstract class PlayerEvents : AnalyticsListener {
    protected abstract val session: PlaybackSession?
    protected abstract fun reason(): DecoderReason
    private var counters: DecoderCounters? = null
    private var countersBase = 0

    protected fun now() = SystemClock.elapsedRealtime()

    /** The frames shown so far on the current decoder that this session has not counted yet, counted now. */
    protected fun settleFrames(s: PlaybackSession?) {
        val c = counters ?: return
        c.ensureUpdated()
        s?.rendered(c.renderedOutputBufferCount - countersBase)
        countersBase = c.renderedOutputBufferCount
    }

    override fun onVideoEnabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
        counters = decoderCounters
        countersBase = 0
    }

    override fun onVideoDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
        if (counters === decoderCounters) settleFrames(session)
        counters = null
        countersBase = 0
    }

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        session?.decoder(decoderName, hardwareOf(decoderName), reason())
    }

    override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        session?.video(Codecs.video(format.sampleMimeType, format.codecs), format.width, format.height, format.frameRate,
            format.bitrate.takeIf { it > 0 } ?: format.averageBitrate.takeIf { it > 0 } ?: format.peakBitrate, Codecs.container(null, format.containerMimeType))
    }

    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        session?.audio(Codecs.audio(format.sampleMimeType, format.channelCount), Codecs.container(null, format.containerMimeType))
    }

    override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: Tracks) {
        if (tracks.isEmpty) return
        session?.tracks(tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO })
    }

    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
        session?.firstPicture(now(), eventTime.totalBufferedDurationMs)
    }

    override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
        session?.firstSound(now())
    }

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
        session?.dropped(droppedFrames)
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        session?.state(state, now())
    }

    override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) {
        session?.playWhenReady(playWhenReady, now())
    }

    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
        session?.isPlaying(isPlaying, now())
    }

    override fun onPositionDiscontinuity(eventTime: AnalyticsListener.EventTime, oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) session?.seek(now())
    }

    override fun onEvents(player: Player, events: AnalyticsListener.Events) {
        if (events.contains(AnalyticsListener.EVENT_TRACKS_CHANGED)) {
            session?.container(Codecs.container(player.currentMediaItem?.localConfiguration?.mimeType, null))
        }
    }

    companion object {
        /** Hardware or software, from the system's decoder list (the name alone when it is not listed). */
        fun hardwareOf(name: String): Boolean? = runCatching {
            listOf("video/avc", "video/hevc", "video/mpeg2", "video/av01", "video/x-vnd.on2.vp9", "video/dolby-vision")
                .firstNotNullOfOrNull { mime -> MediaCodecUtil.getDecoderInfos(mime, false, false).firstOrNull { it.name == name }?.hardwareAccelerated }
        }.getOrNull() ?: DecoderNames.isHardware(name)
    }
}

/** The main player's hook: [app.tiviate.player.Media3Engine] calls these, on its main thread (except [bytes]). */
@OptIn(UnstableApi::class)
class EngineHook internal constructor(private val choice: DecoderChoiceInfo, private val facts: () -> EngineFacts) : PlayerEvents() {
    @Volatile override var session: PlaybackSession? = null
        private set
    private val main = Handler(Looper.getMainLooper())
    private val pendingSave = Runnable { savePendingNow() }

    override fun reason(): DecoderReason = runCatching { choice.decoderReason() }.getOrDefault(DecoderReason.DEFAULT)

    /** A new start (Media3Engine.play): the one before ends as a channel change. */
    fun started(engineKey: String, url: String, catchUp: Boolean) {
        end(PlaybackRecord.Ended.CHANNEL_CHANGED)
        val start = now()
        session = PlaybackSession(PlaybackDiag.baseFor(engineKey, url, catchUp, System.currentTimeMillis()), start)
        main.removeCallbacks(pendingSave)
        main.postDelayed(pendingSave, PlaybackDiag.PENDING_FIRST_MS)
    }

    /** "Try again" on the error card: the same channel, a new record. */
    fun restarted() {
        val base = session?.base ?: lastBase ?: return
        end(PlaybackRecord.Ended.STOPPED)
        session = PlaybackSession(base.copy(atMs = System.currentTimeMillis()), now())
        main.removeCallbacks(pendingSave)
        main.postDelayed(pendingSave, PlaybackDiag.PENDING_FIRST_MS)
    }

    /** Bytes reached the player (its loading thread). */
    fun bytes(count: Int) { session?.bytes(count, now()) }

    /** Sedate TV (round 6): the channel before's video decoder goes on for this start (not set up again). */
    fun decoderKept(name: String) { session?.decoder(name, hardwareOf(name), reason()) }

    /** Sedate TV (round 6): the provider's first bytes reached the Rewind buffer (any thread). */
    fun firstData() { session?.firstData(now()) }

    /** Tests: the record of the start under way as it stands, with the engine's facts (Rewind on or off). */
    internal fun snapshot(): PlaybackRecord? = session?.finish(now(), PlaybackRecord.Ended.STOPPED, safeFacts())

    /** A reconnect was scheduled; [why] is the issue's name. */
    fun reconnect(why: String) { session?.reconnect(plainReason(why)) }

    /** The engine gave up on the link (an error card or another source follows). */
    fun gaveUp(text: String?) { session?.gaveUp(text) }

    /** The error card is on screen: this start ended in an error. */
    fun showedIssue(text: String?) {
        session?.gaveUp(text)
        end(PlaybackRecord.Ended.ERROR)
    }

    /** Stop (the viewer, a screen without video, the app leaving the screen) or the engine's release. */
    fun stopped() {
        end(if (PlaybackDiag.inForeground()) PlaybackRecord.Ended.STOPPED else PlaybackRecord.Ended.BACKGROUND)
    }

    private var lastBase: PlaybackRecord? = null

    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
        val first = session?.firstPictureAt == null
        super.onRenderedFirstFrame(eventTime, output, renderTimeMs)
        if (first && session != null) { main.removeCallbacks(pendingSave); main.postDelayed(pendingSave, 2_000) }
    }

    private fun savePendingNow() {
        val s = session ?: return
        settleFrames(s)
        PlaybackDiag.savePending(s.finish(now(), PlaybackRecord.Ended.APP_CLOSED, safeFacts()))
        main.postDelayed(pendingSave, PlaybackDiag.PENDING_EVERY_MS)
    }

    private fun safeFacts(): EngineFacts? = runCatching { facts() }.getOrNull()

    private fun end(ended: PlaybackRecord.Ended) {
        val s = session ?: return
        session = null
        main.removeCallbacks(pendingSave)
        settleFrames(s)
        lastBase = s.base
        PlaybackDiag.save(s.finish(now(), ended, safeFacts()))
    }

    companion object {
        /** A reconnect's reason in plain words, from the issue's name. */
        fun plainReason(issue: String): String = when (issue) {
            "NO_CONNECTION" -> "no data or connection lost"
            "CHANNEL_UNAVAILABLE" -> "channel unavailable"
            "ACCOUNT_BUSY" -> "account busy"
            "ACCESS_DENIED" -> "access denied"
            "UNSUPPORTED_FORMAT" -> "format not supported"
            "DRM_REFUSED" -> "protection refused"
            else -> "other error"
        }
    }
}

/** One multi-view tile: a record from its first load to its release (or a new channel in it). */
@OptIn(UnstableApi::class)
internal class TileHook(private val channel: ChannelEntity, private val index: Int?) : PlayerEvents() {
    override var session: PlaybackSession? = null

    override fun reason(): DecoderReason = DecoderReason.DEFAULT

    private fun begin() {
        if (session != null) return
        val base = PlaybackRecord(
            atMs = System.currentTimeMillis(), kind = PlaybackRecord.Kind.TILE, channel = channel.name, number = channel.number,
            playlistId = channel.playlistId, channelKey = channel.stableKey, tile = index?.plus(1),
            scheme = Redact.scheme(channel.streamUrl), linkTag = Redact.serverTag(channel.streamUrl, PlaybackDiag.secret),
        )
        session = PlaybackSession(base, now())
        PlaybackDiagTiles.add(this)
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        if (state == Player.STATE_BUFFERING || state == Player.STATE_READY) begin()
        super.onPlaybackStateChanged(eventTime, state)
    }

    override fun onLoadStarted(eventTime: AnalyticsListener.EventTime, loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo, mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData, retryCount: Int) {
        begin()
    }

    override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo, mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData) {
        session?.bytes(loadEventInfo.bytesLoaded.toInt().coerceAtLeast(1), now())
    }

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: androidx.media3.common.PlaybackException) {
        session?.gaveUp(error.errorCodeName)
    }

    override fun onPlayerReleased(eventTime: AnalyticsListener.EventTime) {
        val s = session ?: return PlaybackDiagTiles.remove(this)
        session = null
        settleFrames(s)
        PlaybackDiagTiles.remove(this)
        PlaybackDiag.save(s.finish(now(), if (s.failed && s.firstPictureAt == null) PlaybackRecord.Ended.ERROR else PlaybackRecord.Ended.STOPPED, null))
    }

}

/** The multi-view tiles being followed now. */
internal object PlaybackDiagTiles {
    private val set = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<TileHook, Boolean>())
    fun add(h: TileHook) { set.add(h) }
    fun remove(h: TileHook) { set.remove(h) }
    val any: Boolean get() = set.isNotEmpty()
}
