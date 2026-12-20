package app.tiviate.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Sedate TV (round 6): Stats said "1080p" on a 576p channel: the decoder was kept from the 1080 channel before. */
@RunWith(AndroidJUnit4::class)
class StatsDecoderLineTest {
    private fun video(height: Int) = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(height * 16 / 9).setHeight(height).build()

    @Test
    fun theLineIsAboutTheVideoPlayingNowNotTheOneTheDecoderWasSetUpFor() {
        val watch = DecoderWatch()
        watch.order(video(1080), emptyList(), judged = false)
        watch.initialized("c2.box.avc.decoder", setting = false, froze = false)
        // The next channel, 576 lines, plays on the same decoder.
        val line = watch.statsLine(video(576))!!
        assertEquals("c2.box.avc.decoder · hardware · 576 lines, scan not known", line)
        assertEquals("c2.box.avc.decoder · hardware · 1080 lines, scan not known", watch.statsLine(video(1080)))
    }

    @Test
    fun theScanIsSaidInWords() {
        assertEquals("576i, interlaced", InterlaceProbe.describe(576, true))
        assertEquals("720p, progressive", InterlaceProbe.describe(720, false))
        assertEquals("1080 lines, scan not known", InterlaceProbe.describe(1080, null))
    }
}
