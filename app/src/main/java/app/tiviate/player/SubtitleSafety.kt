package app.tiviate.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.TsExtractor

/**
 * Sedate box-fixes (P1): a subtitle track (DVB subtitles, teletext, a format this build has no reader for) never stops
 * the picture and sound.
 *
 * Round 4 on the Streamer: the older Drive recordings, read by the TS reader alone, handed raw DVB subtitle samples to
 * Media3's text renderer, which no longer decodes them the old way ("Legacy decoding is disabled"): every start failed
 * as soon as the English subtitles were chosen. Three layers keep that from happening again:
 * 1. [TsOnly] reads a recording with the TS reader alone, yet lets Media3 set it up to turn subtitles into cues while
 *    reading, as the full set of readers does.
 * 2. The text renderer also decodes subtitles the old way (Media3Engine.buildTextRenderers), should any path still hand
 *    it raw samples.
 * 3. A failure that is the subtitle track's own ([textTrackFailed]) turns subtitles off for the item and plays on.
 */
@OptIn(UnstableApi::class)
object SubtitleSafety {
    /** True when [error] came from a subtitle track: the renderer said so, or the cause is a subtitle decoder's. */
    fun textTrackFailed(error: PlaybackException): Boolean {
        val exo = error as? ExoPlaybackException
        if (exo != null && exo.type == ExoPlaybackException.TYPE_RENDERER) {
            val mime = exo.rendererFormat?.sampleMimeType
            if (mime != null && (MimeTypes.isText(mime) || MimeTypes.getTrackType(mime) == C.TRACK_TYPE_TEXT)) return true
            if (exo.rendererName?.contains("Text", ignoreCase = true) == true) return true
        }
        return generateSequence<Throwable>(error) { it.cause }.take(8).any { t ->
            t is androidx.media3.extractor.text.SubtitleDecoderException ||
                t.message?.let { m -> m.contains("Legacy decoding is disabled") || m.contains("x-media3-cues") } == true
        }
    }

    /**
     * The TS reader alone (a recording's file: no sniffing through the other readers), set up as [DefaultExtractorsFactory]
     * sets up its own: Media3's media source passes the subtitle parser here, and it reaches the TS reader.
     * The old form built the TsExtractor by hand and dropped that, so DVB subtitles came out raw.
     */
    class TsOnly(private val inner: DefaultExtractorsFactory) : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> = inner.createExtractors().filterIsInstance<TsExtractor>().toTypedArray<Extractor>()

        override fun createExtractors(uri: android.net.Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> = createExtractors()

        override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
            inner.setSubtitleParserFactory(subtitleParserFactory)
            return this
        }

        @Deprecated("Media3's own name")
        override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
            @Suppress("DEPRECATION")
            inner.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
            return this
        }

        override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory {
            inner.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies)
            return this
        }
    }
}

/**
 * Sedate box-fixes (P1): what happens to the picture left on the screen when [next] starts. [shown] is whose picture is on
 * the surface (null: none since the app started). The same item keeps it (a reconnect); a recording or film blacks it out
 * at once; another channel keeps it for a moment under the spinner (live-speed's STALE_FRAME_MS), then black.
 */
object StaleFrame {
    enum class Action { KEEP, BLACK_NOW, BLACK_LATER }

    fun decide(shown: String?, next: String): Action = when {
        shown == null || shown == next -> Action.KEEP
        next.startsWith(VOD_KEY) || shown.startsWith(VOD_KEY) -> Action.BLACK_NOW
        else -> Action.BLACK_LATER
    }
}
