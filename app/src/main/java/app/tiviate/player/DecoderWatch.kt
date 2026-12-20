package app.tiviate.player

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

/**
 * Sedate TV (reddit-fixes, report B1): the engine's video decoder choice, said and judged.
 *
 * - Which decoder plays and why goes to the event log each time one is set up, and to the stats ("Decoder"), with
 *   whether the video is interlaced ([InterlaceProbe]). A report then says what happened.
 * - [DecoderJudge] swaps a decoder that drops many frames for the other one once, and the better one is kept for that
 *   codec and size for the app run ([order] puts it first when the decoder is set up).
 *
 * Not while "Prefer software video decoder" is on (the viewer chose), while the picture-freeze rule has put this item on
 * software ([DecoderFallback] wins), or with tunnelled playback (its frames cannot be counted).
 */
@OptIn(UnstableApi::class)
internal class DecoderWatch(private val judge: DecoderJudge = DecoderJudge()) {
    /** The video the decoder was last set up for (playback thread), and whether it is interlaced. */
    @Volatile private var format: Format? = null
    @Volatile private var interlaced: Boolean? = null
    @Volatile var decoderName: String? = null
        private set
    @Volatile var why: String = ""
        private set
    /** Mime types the box has both a hardware and a software decoder for (asked once each). */
    private val both = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /**
     * The decoders to try for [format] (playback thread, as the decoder is set up): [infos] in Media3's order (the
     * software ones first when the setting or the freeze rule says so), then the decoder judged better first.
     */
    fun order(format: Format, infos: List<MediaCodecInfo>, judged: Boolean): List<MediaCodecInfo> {
        this.format = format
        interlaced = InterlaceProbe.of(format)
        if (!judged) return infos
        val key = DecoderJudge.keyOf(format.sampleMimeType, format.width, format.height) ?: return infos
        return when (judge.want(key)) {
            DecoderJudge.Decoder.SOFTWARE -> infos.sortedBy { it.hardwareAccelerated }
            DecoderJudge.Decoder.HARDWARE -> infos.sortedBy { !it.hardwareAccelerated }
            null -> infos
        }
    }

    /** A video decoder was set up: say which and why. [setting]: "Prefer software video decoder"; [froze]: the freeze rule's. */
    fun initialized(name: String, setting: Boolean, froze: Boolean) {
        decoderName = name
        val f = format
        val key = f?.let { DecoderJudge.keyOf(it.sampleMimeType, it.width, it.height) }
        val software = DecoderKind.software(name)
        why = when {
            setting -> "Prefer software video decoder is on"
            froze -> "the picture froze on the box's own decoder"
            key != null && judge.decided(key) -> "kept for this kind of video in this run: it dropped fewer frames"
            key != null && judge.want(key) != null -> "trying it: the other decoder dropped many frames"
            software -> "the box has no hardware decoder that takes this video"
            else -> "the box's own decoder first"
        }
        judge.restart()
        val what = f?.let { "${it.sampleMimeType} ${it.width}×${it.height}, ${InterlaceProbe.label(it.height, interlaced)}" } ?: "video"
        app.tiviate.data.EventLog.note("Player", "Video decoder: $name (${if (software) "software" else "hardware"}) for $what; $why")
    }

    /**
     * The stats line: the decoder, its kind and the picture's lines and scan ("576i, interlaced"). Sedate TV (round 6): read
     * from [current], the video playing now; a decoder kept across channels was set up for the channel before (a 576p
     * channel said "1080p").
     */
    fun statsLine(current: Format? = null): String? {
        val name = decoderName ?: return null
        val f = current ?: format
        val scan = f?.takeIf { it.height > 0 }?.let { InterlaceProbe.describe(it.height, if (f === format) interlaced else InterlaceProbe.of(it)) }
        return listOfNotNull(name, if (DecoderKind.software(name)) "software" else "hardware", scan).joinToString(" · ")
    }

    /** One sample a second; true when the decoder should change now (the caller lets the decoders go and resumes). */
    fun sample(nowMs: Long, p: ExoPlayer, judged: Boolean): Boolean {
        val video = p.videoFormat
        val name = decoderName
        if (!judged || video == null || name == null) { judge.restart(); return false }
        val key = DecoderJudge.keyOf(video.sampleMimeType, video.width, video.height)
        val counters = p.videoDecoderCounters?.also { it.ensureUpdated() }
        val clean = p.isPlaying && p.playbackState == Player.STATE_READY
        val decoder = if (DecoderKind.software(name)) DecoderJudge.Decoder.SOFTWARE else DecoderJudge.Decoder.HARDWARE
        val other = video.sampleMimeType?.let { m -> both.getOrPut(m) { hasBoth(m) } } ?: false
        return when (val a = judge.onSample(nowMs, key, decoder, clean, counters?.droppedBufferCount?.toLong() ?: 0, counters?.renderedOutputBufferCount?.toLong() ?: 0, other)) {
            DecoderJudge.Action.None -> false
            is DecoderJudge.Action.TryOther -> {
                app.tiviate.data.EventLog.note("Player", "The $name decoder dropped ${DecoderJudge.percent(a.share)} of frames on ${video.sampleMimeType} ${video.width}×${video.height}: trying the ${a.to.name.lowercase()} decoder once")
                true
            }
            is DecoderJudge.Action.Settle -> {
                app.tiviate.data.EventLog.note(
                    "Player",
                    "Decoder trial for ${video.sampleMimeType} ${video.width}×${video.height}: ${DecoderJudge.percent(a.tried)} dropped against ${DecoderJudge.percent(a.before)}; " +
                        "the ${a.keep.name.lowercase()} decoder is kept for this kind of video until the app restarts",
                )
                a.keep != decoder
            }
        }
    }

    private fun hasBoth(mime: String): Boolean = runCatching {
        val infos = MediaCodecUtil.getDecoderInfos(mime, false, false)
        infos.any { it.hardwareAccelerated } && infos.any { !it.hardwareAccelerated }
    }.getOrDefault(false)
}
