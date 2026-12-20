package app.tiviate.player

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil

/**
 * Sedate TV (reddit-fixes, report B1): whether a channel's video is interlaced (1080i, 576i), read from the codec set-up
 * the stream carries. Many IPTV channels are; a decoder that does not deinterlace shows them combed or juddery, and
 * Media3 has no deinterlacer of its own. Said in the event log and the stats so a report tells us.
 *
 * H.264: the sequence parameter set's frame_mbs_only_flag (0: fields or field pairs can occur). MPEG-2: the sequence
 * extension's progressive_sequence (0: interlaced frames can occur). Other codecs (HEVC carries interlace in rare SEI
 * messages): unknown (null).
 */
@OptIn(UnstableApi::class)
object InterlaceProbe {
    fun of(format: Format): Boolean? {
        val data = format.initializationData.firstOrNull() ?: return null
        return when (format.sampleMimeType) {
            MimeTypes.VIDEO_H264 -> h264(data)
            MimeTypes.VIDEO_MPEG2 -> mpeg2(data)
            else -> null
        }
    }

    /** [data]: an SPS NAL unit, after a start code or not. */
    fun h264(data: ByteArray): Boolean? = runCatching {
        val header = nalHeader(data) ?: return null
        if (data[header].toInt() and 0x1F != NalUnitUtil.H264_NAL_UNIT_TYPE_SPS) return null
        !NalUnitUtil.parseSpsNalUnit(data, header, data.size).frameMbsOnlyFlag
    }.getOrNull()

    /** [data]: the MPEG-2 sequence header, with its sequence extension (start code 00 00 01 B5, extension id 1). */
    fun mpeg2(data: ByteArray): Boolean? {
        var i = 0
        while (i + 5 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1 && (data[i + 3].toInt() and 0xFF) == 0xB5 &&
                (data[i + 4].toInt() and 0xF0) == 0x10
            ) {
                val progressive = (data[i + 5].toInt() shr 3) and 1
                return progressive == 0
            }
            i++
        }
        return null
    }

    /** The NAL header's index: after a 3 or 4 byte start code, or 0 when there is none. */
    private fun nalHeader(data: ByteArray): Int? {
        if (data.size >= 4 && data[0].toInt() == 0 && data[1].toInt() == 0 && data[2].toInt() == 0 && data[3].toInt() == 1) return 4.takeIf { it < data.size }
        if (data.size >= 3 && data[0].toInt() == 0 && data[1].toInt() == 0 && data[2].toInt() == 1) return 3.takeIf { it < data.size }
        return 0.takeIf { data.isNotEmpty() }
    }

    /** "1080i" or "720p" style, for the log and the stats; the plain size when unknown. */
    fun label(height: Int, interlaced: Boolean?): String = when (interlaced) {
        true -> "${height}i"
        false -> "${height}p"
        null -> "$height lines"
    }

    /** Sedate TV (round 6): [label] with the scan in words, for the stats ("576i, interlaced", "720 lines, scan not known"). */
    fun describe(height: Int, interlaced: Boolean?): String = label(height, interlaced) + when (interlaced) {
        true -> ", interlaced"
        false -> ", progressive"
        null -> ", scan not known"
    }
}
