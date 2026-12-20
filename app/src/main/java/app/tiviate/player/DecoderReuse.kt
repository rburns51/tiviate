package app.tiviate.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Sedate TV (live-speed, item 3): the video decoder carries over from one channel to the next.
 *
 * Why it was made anew: the rewind buffer's channel change stopped the player (stop() resets the renderers, which lets the
 * decoder go), a decoder switch built a whole new player, and a decoder set up for a 720p channel cannot take a 1080p one,
 * because Media3 sizes it for the first channel only. Now a channel change only replaces the item (the decoder is flushed
 * and kept), a decoder switch only lets the decoders go, and on a box whose decoder can change size on the fly
 * ("adaptive") it is set up for at least [MIN_WIDTH]x[MIN_HEIGHT], so SD, 720p and 1080p channels (and the ad breaks
 * inside them) all reuse it. Media3 itself still decides each time whether the decoder can be kept (same kind of video,
 * fits its size), and lets it go on a change of surface it cannot follow. Turn the size part off with [RAISE_MAX_SIZE].
 */
object DecoderReuse {
    const val RAISE_MAX_SIZE = true
    const val MIN_WIDTH = 1920
    const val MIN_HEIGHT = 1080

    /** The size to set an adaptive decoder up for: at least 1080p when the box says it can decode that. */
    fun maxSize(adaptive: Boolean, width: Int, height: Int, supported: (Int, Int) -> Boolean): Pair<Int, Int> {
        if (!RAISE_MAX_SIZE || !adaptive || width <= 0 || height <= 0) return width to height
        // A portrait picture keeps its orientation.
        val (minW, minH) = if (height > width) MIN_HEIGHT to MIN_WIDTH else MIN_WIDTH to MIN_HEIGHT
        if (width >= minW && height >= minH) return width to height
        val w = maxOf(width, minW)
        val h = maxOf(height, minH)
        return if (supported(w, h)) w to h else width to height
    }
}

/** The video renderer of [Media3Engine]'s player, with [DecoderReuse.maxSize] (multi-view tiles keep Media3's own). */
@OptIn(UnstableApi::class)
internal class ReusableVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
    /** Sedate reddit-fixes (B1): the decoders to try for a video, in order (null: Media3's own). */
    private val order: ((Format, List<MediaCodecInfo>) -> List<MediaCodecInfo>)? = null,
) : MediaCodecVideoRenderer(builder) {
    override fun getDecoderInfos(mediaCodecSelector: MediaCodecSelector, format: Format, requiresSecureDecoder: Boolean): List<MediaCodecInfo> {
        val infos = super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder)
        return order?.let { runCatching { it(format, infos) }.getOrNull() } ?: infos
    }

    override fun getCodecMaxValues(codecInfo: MediaCodecInfo, format: Format, streamFormats: Array<out Format>): CodecMaxValues {
        val base = super.getCodecMaxValues(codecInfo, format, streamFormats)
        val (w, h) = DecoderReuse.maxSize(codecInfo.adaptive, base.width, base.height) { width, height ->
            codecInfo.isVideoSizeAndRateSupportedV21(width, height, Format.NO_VALUE.toDouble())
        }
        if (w == base.width && h == base.height) return base
        val input = getCodecMaxInputSize(codecInfo, format.buildUpon().setWidth(w).setHeight(h).build())
        return CodecMaxValues(w, h, if (input == Format.NO_VALUE) base.inputSize else maxOf(base.inputSize, input))
    }

    companion object {
        /** Media3's default for how many dropped frames make one report. */
        private const val MAX_DROPPED_FRAMES_TO_NOTIFY = 50

        /**
         * Puts this renderer in place of Media3's plain video renderer in [out] (the one [DefaultRenderersFactory]
         * just added, from [from] on), set up the same way.
         */
        fun replaceIn(
            out: ArrayList<Renderer>, from: Int, context: Context, adapters: androidx.media3.exoplayer.mediacodec.MediaCodecAdapter.Factory,
            selector: MediaCodecSelector, fallback: Boolean, handler: Handler, listener: VideoRendererEventListener, joiningMs: Long,
            order: ((Format, List<MediaCodecInfo>) -> List<MediaCodecInfo>)? = null,
        ) {
            val i = (from until out.size).firstOrNull { out[it].javaClass == MediaCodecVideoRenderer::class.java } ?: return
            out[i] = ReusableVideoRenderer(
                MediaCodecVideoRenderer.Builder(context).setCodecAdapterFactory(adapters).setMediaCodecSelector(selector)
                    .setAllowedJoiningTimeMs(joiningMs).setEnableDecoderFallback(fallback).setEventHandler(handler)
                    .setEventListener(listener).setMaxDroppedFramesToNotify(MAX_DROPPED_FRAMES_TO_NOTIFY),
                order,
            )
        }
    }
}
