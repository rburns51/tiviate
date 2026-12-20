package app.tiviate.diag

import java.util.concurrent.atomic.AtomicLong

/**
 * Sedate TV (playback-diag): the counting for one playback start, fed by the player's events ([PlayerEvents]) and the
 * engine's own few calls. Pure (times are passed in, from the monotonic clock), so its rules are JVM tests:
 * - a pause to load counts only after the first picture (or first sound on a radio channel), while the viewer has not
 *   paused, and not when the viewer moved in the stream (a seek);
 * - "played" is the time actually playing.
 */
class PlaybackSession(
    /** What is known when it starts: time, kind, channel, link scheme and code, catch-up. */
    val base: PlaybackRecord,
    /** Monotonic clock at the start. */
    val startedAt: Long,
) {
    private val firstBytesAt = AtomicLong(-1)
    private val bytes = AtomicLong(0)

    var firstPictureAt: Long? = null; private set
    var firstSoundAt: Long? = null; private set
    private var bufferedAtPicture: Long? = null

    var decoder: String? = null; private set
    var hardware: Boolean? = null; private set
    var reason: DecoderReason? = null; private set
    private var fellBack = false

    private var container: String? = null
    private var videoCodec: String? = null
    private var audioCodec: String? = null
    private var width: Int? = null
    private var height: Int? = null
    private var frameRate: Float? = null
    private var declaredBps: Int? = null
    var hasVideo: Boolean? = null; private set

    var dropped = 0; private set
    var rendered = 0; private set
    var rebuffers = 0; private set
    private var rebufferMs = 0L
    private var rebufferSince: Long? = null
    private var reconnects = 0
    private val reconnectReasons = LinkedHashSet<String>()
    var errorText: String? = null; private set

    private var playWhenReady = true
    private var buffering = false
    /** The viewer moved in the stream: the loading that follows, until it plays again, is not a pause to load. */
    private var seeking = false
    private var playingSince: Long? = null
    private var playedMs = 0L

    /** Bytes reached the player (any thread). */
    fun bytes(count: Int, now: Long) {
        if (count <= 0) return
        firstBytesAt.compareAndSet(-1, now)
        bytes.addAndGet(count.toLong())
    }

    /** Sedate TV (round 6): the provider's first bytes came (to the Rewind buffer, which the player then reads locally). */
    fun firstData(now: Long) { firstBytesAt.compareAndSet(-1, now) }

    fun decoder(name: String, hardware: Boolean?, reason: DecoderReason) {
        decoder = name
        this.hardware = hardware
        this.reason = reason
        if (reason == DecoderReason.FALLBACK) fellBack = true
    }

    fun video(codec: String?, width: Int?, height: Int?, frameRate: Float?, bitrate: Int?, container: String?) {
        hasVideo = true
        videoCodec = codec ?: videoCodec
        this.width = width?.takeIf { it > 0 } ?: this.width
        this.height = height?.takeIf { it > 0 } ?: this.height
        this.frameRate = frameRate?.takeIf { it > 0 } ?: this.frameRate
        declaredBps = bitrate?.takeIf { it > 0 } ?: declaredBps
        if (this.container == null) this.container = container
    }

    fun audio(codec: String?, container: String?) {
        audioCodec = codec ?: audioCodec
        if (this.container == null) this.container = container
    }

    /** The tracks are known: [video] false means a radio channel (no picture is expected). */
    fun tracks(video: Boolean) { hasVideo = video }

    fun container(name: String?) { if (name != null) container = name }

    fun frameRate(fps: Float?) { if (frameRate == null && fps != null && fps > 0) frameRate = fps }

    fun firstPicture(now: Long, bufferedMs: Long?) {
        if (firstPictureAt != null) return
        firstPictureAt = now
        bufferedAtPicture = bufferedMs
    }

    fun firstSound(now: Long) { if (firstSoundAt == null) firstSoundAt = now }

    private val shown: Boolean get() = firstPictureAt != null || (hasVideo == false && firstSoundAt != null)

    fun dropped(count: Int) { if (count > 0) dropped += count }

    fun rendered(count: Int) { if (count > 0) rendered += count }

    fun playWhenReady(play: Boolean, now: Long) {
        playWhenReady = play
        if (!play) endRebuffer(now)
        else if (buffering) startRebuffer(now)
    }

    /** [state]: the player's state (Player.STATE_IDLE 1, BUFFERING 2, READY 3, ENDED 4). */
    fun state(state: Int, now: Long) {
        buffering = state == STATE_BUFFERING
        if (buffering) startRebuffer(now) else {
            endRebuffer(now)
            if (state == STATE_READY) seeking = false
        }
    }

    fun seek(now: Long) {
        seeking = true
        endRebuffer(now)
    }

    fun isPlaying(playing: Boolean, now: Long) {
        if (playing) { if (playingSince == null) playingSince = now }
        else playingSince?.let { playedMs += now - it; playingSince = null }
    }

    fun reconnect(reason: String) {
        reconnects++
        reconnectReasons += reason
    }

    /** The engine gave up (it then shows the error card or tries another source). */
    fun gaveUp(text: String?) { errorText = Redact.text(text) ?: errorText ?: "" }

    val failed: Boolean get() = errorText != null

    private fun startRebuffer(now: Long) {
        if (!shown || !playWhenReady || seeking || rebufferSince != null) return
        rebufferSince = now
        rebuffers++
    }

    private fun endRebuffer(now: Long) {
        rebufferSince?.let { rebufferMs += now - it }
        rebufferSince = null
    }

    /** The record, as it stands at [now]. Changes nothing: a record of a start still playing can be taken and it goes on. */
    fun finish(now: Long, ended: PlaybackRecord.Ended, facts: EngineFacts?): PlaybackRecord {
        val rebufferTotal = rebufferMs + (rebufferSince?.let { now - it } ?: 0L)
        val played = playedMs + (playingSince?.let { now - it } ?: 0L)
        val dataAt = firstBytesAt.get().takeIf { it >= 0 }
        val measured = dataAt?.let { at -> (now - at).takeIf { it >= MEASURE_MIN_MS }?.let { ms -> (bytes.get() * 8 / ms).toInt() } }
        val end = if (failed && ended == PlaybackRecord.Ended.CHANNEL_CHANGED) PlaybackRecord.Ended.ERROR else ended
        return base.copy(
            container = container, videoCodec = videoCodec, audioCodec = audioCodec, width = width, height = height,
            frameRate = frameRate ?: facts?.frameRate?.takeIf { it > 0 },
            bitrateKbps = declaredBps?.let { it / 1000 } ?: measured, bitrateMeasured = declaredBps == null && measured != null,
            decoder = decoder, hardware = hardware, decoderReason = reason, fellBack = fellBack,
            tunnelling = facts?.tunnelling ?: base.tunnelling, frameRateMatch = facts?.frameRateMatch ?: base.frameRateMatch,
            rewind = facts?.rewind ?: base.rewind,
            firstDataMs = dataAt?.let { it - startedAt }, firstPictureMs = firstPictureAt?.let { it - startedAt },
            firstSoundMs = firstSoundAt?.let { it - startedAt }, audioOnly = hasVideo == false, bufferedAtPictureMs = bufferedAtPicture,
            droppedFrames = dropped, renderedFrames = rendered, rebuffers = rebuffers, rebufferMs = rebufferTotal,
            reconnects = reconnects, reconnectReasons = reconnectReasons.joinToString(", ").ifEmpty { null },
            ended = end, errorText = errorText?.ifEmpty { null }, playedMs = played, totalMs = now - startedAt,
        )
    }

    companion object {
        const val STATE_BUFFERING = 2
        const val STATE_READY = 3
        /** The bitrate is measured from the bytes only over at least this long. */
        const val MEASURE_MIN_MS = 5_000L
    }
}

/** What the engine knows about how it plays now (read when a record is finished). */
data class EngineFacts(
    val tunnelling: Boolean = false,
    val frameRateMatch: String? = null,
    val rewind: Boolean = false,
    /** The frame rate the engine measured, for streams that do not state it. */
    val frameRate: Float? = null,
)

/** Short codec and container names for a record. */
object Codecs {
    fun video(mime: String?, codecs: String?): String? = when {
        mime == null -> codecs?.substringBefore('.')?.uppercase(java.util.Locale.ROOT)
        mime.endsWith("/avc") -> "H.264"
        mime.endsWith("/hevc") -> "H.265"
        mime.endsWith("/mpeg2") -> "MPEG-2"
        mime.endsWith("/av01") -> "AV1"
        mime.endsWith("/x-vnd.on2.vp9") -> "VP9"
        mime.endsWith("/dolby-vision") -> "Dolby Vision"
        else -> mime.substringAfter('/').uppercase(java.util.Locale.ROOT)
    }

    fun audio(mime: String?, channels: Int?): String? {
        val name = when (mime) {
            null -> return null
            "audio/mp4a-latm" -> "AAC"
            "audio/ac3" -> "Dolby Digital"
            "audio/eac3", "audio/eac3-joc" -> "Dolby Digital Plus"
            "audio/ac4" -> "AC-4"
            "audio/vnd.dts", "audio/vnd.dts.hd" -> "DTS"
            "audio/mpeg" -> "MP3"
            "audio/mpeg-L2" -> "MP2"
            "audio/opus" -> "Opus"
            else -> mime.substringAfter('/').uppercase(java.util.Locale.ROOT)
        }
        val ch = when (channels) { 1 -> " mono"; 2 -> " stereo"; 6 -> " 5.1"; 8 -> " 7.1"; null, 0, -1 -> ""; else -> " ${channels}ch" }
        return name + ch
    }

    fun container(itemMime: String?, formatContainer: String?): String? = when {
        itemMime == "application/x-mpegURL" -> "HLS"
        itemMime == "application/dash+xml" -> "DASH"
        itemMime == "application/vnd.ms-sstr+xml" -> "Smooth Streaming"
        formatContainer == "video/mp2t" -> "MPEG-TS"
        formatContainer == "video/mp4" || formatContainer == "audio/mp4" -> "MP4"
        formatContainer == "video/x-matroska" || formatContainer == "video/webm" -> "Matroska"
        formatContainer == null -> null
        else -> formatContainer.substringAfter('/').uppercase(java.util.Locale.ROOT)
    }
}

/** Software or hardware, from a decoder's name, when the system's list does not say. Null: not known. */
object DecoderNames {
    fun isHardware(name: String): Boolean? {
        val n = name.lowercase(java.util.Locale.ROOT)
        return when {
            n.startsWith("omx.google.") || n.startsWith("c2.android.") || n.startsWith("omx.ffmpeg.") || "ffmpeg" in n ||
                n.startsWith("lib") || n.contains(".sw.") || n.endsWith(".sw") -> false
            n.startsWith("omx.") || n.startsWith("c2.") -> true
            else -> null
        }
    }
}
