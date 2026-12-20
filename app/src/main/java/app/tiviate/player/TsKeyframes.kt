package app.tiviate.player

/**
 * Sedate TV (playback-fix): finds a keyframe in the video itself, for streams that do not flag one in the MPEG-TS
 * adaptation field (random_access_indicator). The Google TV Streamer diagnosis (round 3, section H) found a 1080p
 * channel that set the flag once and never again, so the rewind buffer never closed a segment and its list stopped.
 *
 * One [AccessUnitScan] reads one picture's PES payload, in as many pieces as it comes in, and decides:
 * - H.264: an IDR slice (NAL type 5) or a recovery point SEI (type 6, payload type 6) is a keyframe; any other slice
 *   (types 1 to 4) is not.
 * - HEVC: an IRAP picture (NAL types 16 to 23) is a keyframe; other slices (0 to 9) are not.
 * - MPEG-2 video: a sequence header (start code 0xB3) is a keyframe; a picture start before it is not.
 * It also notes the parameter sets seen before the keyframe (SPS and PPS for H.264; VPS, SPS and PPS for HEVC; the
 * sequence header for MPEG-2), which a decoder needs to start there.
 */
enum class VideoCodec {
    H264, HEVC, MPEG2, OTHER;

    companion object {
        /** From the PMT's stream_type. */
        fun of(streamType: Int): VideoCodec = when (streamType) {
            0x1B -> H264
            0x24 -> HEVC
            0x01, 0x02 -> MPEG2
            else -> OTHER
        }
    }
}

class AccessUnitScan(private val codec: VideoCodec) {
    enum class Verdict { UNDECIDED, KEY, NOT_KEY }

    var verdict = Verdict.UNDECIDED
        private set

    /** The parameter sets a decoder needs were all seen before the keyframe's slice. */
    var hasParameterSets = false
        private set

    private var zeros = 0
    /** Bytes of the NAL header still to read after a start code (0 = not reading one). */
    private var headerLeft = 0
    private var header0 = 0
    /** Reading an SEI's payload type: the sum so far, or -1 when not reading one. */
    private var seiType = -1
    private var seiPending = false
    private var vps = false
    private var sps = false
    private var pps = false

    /** Reads [length] bytes of the picture's elementary stream (the PES payload, after its header). */
    fun feed(data: ByteArray, from: Int, length: Int): Verdict {
        if (verdict != Verdict.UNDECIDED || codec == VideoCodec.OTHER) return verdict
        val end = from + length
        var i = from
        while (i < end && verdict == Verdict.UNDECIDED) {
            val b = data[i].toInt() and 0xFF
            i++
            if (seiPending) {
                seiType += b
                if (b != 0xFF) {
                    seiPending = false
                    if (seiType == SEI_RECOVERY_POINT) key()
                }
                // A start code ends an SEI too; it is still looked for below.
            }
            if (headerLeft > 0) {
                headerLeft--
                if (headerLeft == (if (codec == VideoCodec.HEVC) 1 else 0)) header0 = b
                if (headerLeft == 0) nal(header0)
                zeros = if (b == 0) 1 else 0
                continue
            }
            when {
                b == 0 -> zeros++
                b == 1 && zeros >= 2 -> {
                    zeros = 0
                    seiPending = false
                    headerLeft = if (codec == VideoCodec.HEVC) 2 else 1
                }
                else -> zeros = 0
            }
        }
        return verdict
    }

    private fun nal(h: Int) {
        when (codec) {
            VideoCodec.H264 -> when (h and 0x1F) {
                5 -> key()
                in 1..4 -> verdict = Verdict.NOT_KEY
                6 -> { seiType = 0; seiPending = true }
                7 -> sps = true
                8 -> pps = true
            }
            VideoCodec.HEVC -> when ((h shr 1) and 0x3F) {
                in 16..23 -> key()
                in 0..9 -> verdict = Verdict.NOT_KEY
                39 -> { seiType = 0; seiPending = true } // prefix SEI (the second header byte was read)
                32 -> vps = true
                33 -> sps = true
                34 -> pps = true
            }
            VideoCodec.MPEG2 -> when (h) {
                0xB3 -> { sps = true; key() }
                0x00 -> verdict = Verdict.NOT_KEY
            }
            VideoCodec.OTHER -> Unit
        }
    }

    private fun key() {
        hasParameterSets = when (codec) {
            VideoCodec.H264 -> sps && pps
            VideoCodec.HEVC -> vps && sps && pps
            VideoCodec.MPEG2 -> sps
            VideoCodec.OTHER -> false
        }
        verdict = Verdict.KEY
    }

    companion object {
        private const val SEI_RECOVERY_POINT = 6

        /** Where the PES payload starts in a packet whose PES header starts at [at]; -1 when it is not a PES header. */
        fun pesPayloadStart(p: ByteArray, at: Int): Int {
            if (at + 9 > p.size || p[at].toInt() != 0 || p[at + 1].toInt() != 0 || p[at + 2].toInt() != 1) return -1
            val start = at + 9 + (p[at + 8].toInt() and 0xFF)
            return if (start <= p.size) start else -1
        }

        /** The adaptation field's random_access_indicator. */
        fun randomAccessFlag(p: ByteArray): Boolean {
            val adaptation = (p[3].toInt() shr 4) and 0x3
            return adaptation and 2 != 0 && (p[4].toInt() and 0xFF) > 0 && p[5].toInt() and 0x40 != 0
        }

        /** Where a packet's payload starts (after the header and any adaptation field). */
        fun payloadStart(p: ByteArray): Int {
            val adaptation = (p[3].toInt() shr 4) and 0x3
            return if (adaptation and 2 != 0) 5 + (p[4].toInt() and 0xFF) else 4
        }
    }
}
