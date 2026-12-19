package app.tiviate.player

import java.io.ByteArrayOutputStream

/**
 * Cuts a live MPEG-TS stream into HLS segments (Rewind live TV, 0.7.4): at a keyframe of the video (the first stream
 * when there is no video) once [targetUs] have passed, with the time its PTS say. Each segment starts with the
 * stream's PAT and PMT, so it plays on its own after a seek. Packets before the first keyframe are dropped.
 * A segment that starts after the stream's clock jumped is reported with `discontinuity` true.
 */
class TsSegmenter(
    private val targetUs: Long = 2_000_000,
    private val onSegment: (bytes: ByteArray, durationUs: Long, discontinuity: Boolean) -> Unit,
) {
    private val packet = ByteArray(PACKET)
    private var filled = 0
    private var pat: ByteArray? = null
    private var pmt: ByteArray? = null
    private var pmtPid = -1
    private var mainPid = -1
    private var current: ByteArrayOutputStream? = null
    private var startPts = -1L
    /** The latest PTS of the main stream, and how far the current segment has reached past [startPts] (90 kHz ticks). */
    private var lastPts = -1L
    private var reachedTicks = 0L
    /** The current segment starts after a clock jump. */
    private var jumped = false
    /** Seen at least once: then only keyframes start a segment. */
    private var keyframes = false

    fun write(data: ByteArray, offset: Int, length: Int) {
        var at = offset
        val end = offset + length
        while (at < end) {
            if (filled == 0) {
                // Find the next sync byte (a stream joined mid-packet, or a lost byte).
                while (at < end && data[at] != SYNC) at++
                if (at == end) return
            }
            val n = minOf(PACKET - filled, end - at)
            System.arraycopy(data, at, packet, filled, n)
            filled += n
            at += n
            if (filled == PACKET) {
                filled = 0
                packet(packet)
            }
        }
    }

    private fun packet(p: ByteArray) {
        val pid = ((p[1].toInt() and 0x1F) shl 8) or (p[2].toInt() and 0xFF)
        val start = p[1].toInt() and 0x40 != 0
        val adaptation = (p[3].toInt() shr 4) and 0x3
        val payload = if (adaptation and 2 != 0) 5 + (p[4].toInt() and 0xFF) else 4
        // A table is kept only when it fits its packet: broken ones pointed past the 188 bytes (crash reports, 0.8.0).
        if (payload < PACKET) when {
            pid == 0 && start -> if (readPat(p, payload)) pat = p.copyOf()
            pid == pmtPid && start -> if (readPmt(p, payload)) pmt = p.copyOf()
            pid == mainPid && start && payload + 14 <= PACKET -> pts(p, payload)?.let { pts ->
                val keyframe = adaptation and 2 != 0 && (p[4].toInt() and 0xFF) > 0 && p[5].toInt() and 0x40 != 0
                if (keyframe) keyframes = true
                track(pts)
                if (keyframe || !keyframes) cutAt(pts)
            }
        }
        current?.write(p, 0, PACKET)
    }

    /**
     * Follows the clock. A restreamer that switches source, an encoder restart or a looping slate makes it start over
     * or leap inside one connection; measured across that, one segment claimed up to 2^33 ticks (about 26.5 h), which
     * emptied the rewind history and the list's target duration. Frames are a fraction of a second apart, and B-frames
     * put a frame at most a few frames back, so a step back of over 1 s or forward of over 10 s is a jump: the segment
     * ends at the last good time, and the next starts at the next keyframe, on the new clock. A small step across the
     * 33-bit wrap is an ordinary step.
     */
    private fun track(pts: Long) {
        val step = if (lastPts < 0) 0 else signed(pts - lastPts)
        lastPts = pts
        val segment = current ?: return
        if (step < -MAX_BACK_TICKS || step > MAX_GAP_TICKS) {
            if (reachedTicks > 0) onSegment(segment.toByteArray(), reachedTicks * 100 / 9, jumped)
            current = null
            jumped = true
        } else {
            reachedTicks = maxOf(reachedTicks, signed(pts - startPts))
        }
    }

    /** A segment may start here: the one being filled ends when it is long enough. */
    private fun cutAt(pts: Long) {
        val tables = listOfNotNull(pat, pmt)
        if (tables.size < 2) return
        val segment = current
        if (segment != null) {
            val elapsedUs = signed(pts - startPts) * 100 / 9
            if (elapsedUs < targetUs) return
            onSegment(segment.toByteArray(), elapsedUs, jumped)
            jumped = false
        }
        current = ByteArrayOutputStream().also { out -> tables.forEach { out.write(it, 0, PACKET) } }
        startPts = pts
        reachedTicks = 0
    }

    /** [ticks] read round the 33-bit clock: from -2^32 to 2^32 - 1. */
    private fun signed(ticks: Long): Long = ((ticks and PTS_MASK) xor HALF) - HALF

    /** Finds the PMT's pid; false when the table doesn't fit its packet. */
    private fun readPat(p: ByteArray, payload: Int): Boolean {
        val section = payload + 1 + (p[payload].toInt() and 0xFF) // after the pointer field
        if (section + 8 > PACKET) return false
        var at = section + 8
        val end = minOf(section + 3 + (((p[section + 1].toInt() and 0x0F) shl 8) or (p[section + 2].toInt() and 0xFF)) - 4, PACKET - 4)
        while (at + 4 <= end) {
            val program = ((p[at].toInt() and 0xFF) shl 8) or (p[at + 1].toInt() and 0xFF)
            if (program != 0) { pmtPid = ((p[at + 2].toInt() and 0x1F) shl 8) or (p[at + 3].toInt() and 0xFF); return true }
            at += 4
        }
        return true
    }

    /** Finds the main (video) stream's pid; false when the table doesn't fit its packet. */
    private fun readPmt(p: ByteArray, payload: Int): Boolean {
        val section = payload + 1 + (p[payload].toInt() and 0xFF)
        if (section + 12 > PACKET) return false
        val end = minOf(section + 3 + (((p[section + 1].toInt() and 0x0F) shl 8) or (p[section + 2].toInt() and 0xFF)) - 4, PACKET)
        var at = section + 12 + (((p[section + 10].toInt() and 0x0F) shl 8) or (p[section + 11].toInt() and 0xFF))
        var first = -1
        while (at + 5 <= end) {
            val type = p[at].toInt() and 0xFF
            val pid = ((p[at + 1].toInt() and 0x1F) shl 8) or (p[at + 2].toInt() and 0xFF)
            if (first < 0) first = pid
            if (type in VIDEO_TYPES) { mainPid = pid; return true }
            at += 5 + (((p[at + 3].toInt() and 0x0F) shl 8) or (p[at + 4].toInt() and 0xFF))
        }
        mainPid = first
        return true
    }

    /** The PES header's PTS (90 kHz), or null. */
    private fun pts(p: ByteArray, at: Int): Long? {
        if (p[at].toInt() != 0 || p[at + 1].toInt() != 0 || p[at + 2].toInt() != 1 || p[at + 7].toInt() and 0x80 == 0) return null
        val b = (at + 9 until at + 14).map { p[it].toLong() and 0xFF }
        return ((b[0] shr 1) and 0x07 shl 30) or (b[1] shl 22) or ((b[2] shr 1) shl 15) or (b[3] shl 7) or (b[4] shr 1)
    }

    private companion object {
        const val PACKET = 188
        const val SYNC = 0x47.toByte()
        const val PTS_MASK = (1L shl 33) - 1
        const val HALF = 1L shl 32
        const val MAX_BACK_TICKS = 90_000L
        const val MAX_GAP_TICKS = 900_000L
        /** MPEG-1/2, MPEG-4 part 2, H.264, H.265, AVS2/3. */
        val VIDEO_TYPES = setOf(0x01, 0x02, 0x10, 0x1B, 0x24, 0x42, 0xD2)
    }
}
