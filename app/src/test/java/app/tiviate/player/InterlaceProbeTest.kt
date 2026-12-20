package app.tiviate.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate reddit-fixes (B1): interlaced video is recognised from the stream's own set-up (headers made with ffmpeg). */
class InterlaceProbeTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // x264 with +ildct+ilme (field coding): frame_mbs_only_flag 0; and a plain progressive encode.
    private val interlacedSps = hex("67f40015919b282821f89c0440000003004000000c87c50a6580")
    private val progressiveSps = hex("67f4000d919b28283f6022000003000200000300641e28532c")
    // MPEG-2 sequence header and extension, 720x576, interlaced and progressive.
    private val interlacedMpeg2 = hex("000001b32d024013ffffe018000001b5148200010000")
    private val progressiveMpeg2 = hex("000001b32d024013ffffe018000001b5148a00010000")

    @Test
    fun h264FieldCodingIsInterlaced() {
        assertEquals(true, InterlaceProbe.h264(interlacedSps))
        assertEquals(false, InterlaceProbe.h264(progressiveSps))
        // With a start code, as Media3 keeps it in the format.
        assertEquals(true, InterlaceProbe.h264(hex("00000001") + interlacedSps))
        assertEquals(false, InterlaceProbe.h264(hex("000001") + progressiveSps))
    }

    @Test
    fun mpeg2ProgressiveSequenceBit() {
        assertEquals(true, InterlaceProbe.mpeg2(interlacedMpeg2))
        assertEquals(false, InterlaceProbe.mpeg2(progressiveMpeg2))
        assertNull("no sequence extension: MPEG-1 style", InterlaceProbe.mpeg2(hex("000001b32d024013ffffe018")))
    }

    @Test
    fun fromTheFormatAndUnknownForOthers() {
        val h264 = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setInitializationData(listOf(hex("00000001") + interlacedSps)).build()
        assertTrue(InterlaceProbe.of(h264)!!)
        val mpeg2 = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_MPEG2).setInitializationData(listOf(progressiveMpeg2)).build()
        assertFalse(InterlaceProbe.of(mpeg2)!!)
        assertNull(InterlaceProbe.of(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build()))
        assertNull("not an SPS", InterlaceProbe.h264(hex("68ce3880")))
        assertNull(InterlaceProbe.h264(ByteArray(0)))
        assertEquals("1080i", InterlaceProbe.label(1080, true))
        assertEquals("720p", InterlaceProbe.label(720, false))
    }
}
