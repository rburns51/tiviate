package app.tiviate.data.record

import app.tiviate.player.AccessUnitScan
import app.tiviate.player.VideoCodec
import java.io.ByteArrayOutputStream

/**
 * Sedate TV (playback-fix): a recording's file starts where a decoder can start. A live stream is joined wherever it
 * happens to be, often in the middle of a group of pictures; played from its first byte, the Google TV Streamer's
 * hardware decoder showed one frame and then nothing for 8 to 15 s (round 3 diagnosis, section G).
 *
 * Bytes are held until the first video keyframe that comes with its parameter sets (H.264: SPS, PPS and an IDR or a
 * recovery point; HEVC: VPS, SPS, PPS and an IRAP picture; MPEG-2: a sequence header). Then the file gets the stream's
 * PAT and PMT, the keyframe's packets and everything after it. Other streams (the sound) start at their own next PES
 * start after that point, so they begin on a whole frame, in step with the picture.
 *
 * Nothing is ever lost for want of a keyframe: when none comes within [maxBytes] or [maxWaitMs], or the stream has no
 * video, or no tables at all, everything held is written as it came ([timedOut] says so). [start] begins again (a new
 * connection). Packets are found by their sync byte, as the other cutters do; what is not a whole packet is passed on.
 */
class KeyframeStart(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Int = MAX_BYTES,
    private val maxWaitMs: Long = MAX_WAIT_MS,
    private val out: (ByteArray, Int, Int) -> Unit,
) {
    private val held = ByteArrayOutputStream()
    private val packet = ByteArray(PACKET)
    private var filled = 0
    private var startedAt = -1L
    private var open = false
    private var pat: ByteArray? = null
    private var pmt: ByteArray? = null
    private var pmtPid = -1
    private var videoPid = -1
    private var codec = VideoCodec.OTHER
    private var pmtSeen = false
    private var scan: AccessUnitScan? = null
    /** The held bytes from the picture being read (its first packet); everything before it is dropped if it is a keyframe. */
    private var scanFrom = -1
    private var scanPackets = 0
    /** Streams other than the video, after the keyframe: each starts at its own next PES start. */
    private val started = HashSet<Int>()

    /** The first keyframe was found (true) or the wait ran out ([timedOut]); either way bytes now pass through. */
    var passing = false
        private set
    var timedOut = false
        private set

    /** A new connection: wait for a keyframe again. */
    fun start() {
        flushHeld()
        held.reset()
        filled = 0
        startedAt = -1
        open = false
        passing = false
        timedOut = false
        pat = null; pmt = null; pmtPid = -1; videoPid = -1; codec = VideoCodec.OTHER; pmtSeen = false
        scan = null; scanFrom = -1; scanPackets = 0
        started.clear()
    }

    fun write(data: ByteArray, from: Int, length: Int) {
        if (startedAt < 0) startedAt = clock()
        if (open) { passOn(data, from, length); return }
        var at = from
        val end = from + length
        while (at < end && !open) {
            if (filled == 0) {
                val sync = at
                while (at < end && data[at] != SYNC) at++
                if (at > sync) held.write(data, sync, at - sync) // not in a packet: kept as it came, for a timeout
                if (at == end) break
            }
            val n = minOf(PACKET - filled, end - at)
            System.arraycopy(data, at, packet, filled, n)
            filled += n
            at += n
            if (filled == PACKET) {
                filled = 0
                val offset = held.size()
                held.write(packet, 0, PACKET)
                read(packet, offset)
            }
        }
        if (open) {
            if (at < end) passOn(data, at, end - at)
            return
        }
        if (held.size() >= maxBytes || clock() - startedAt >= maxWaitMs || (pmtSeen && videoPid < 0)) giveUp()
    }

    /** The recording ends while still waiting: what was held is written (a short recording keeps every byte). */
    fun finish() {
        if (!open) flushHeld()
    }

    private fun flushHeld() {
        if (open || held.size() == 0) return
        val bytes = held.toByteArray()
        if (filled > 0) out(bytes, 0, bytes.size).also { out(packet, 0, filled); filled = 0 } else out(bytes, 0, bytes.size)
        held.reset()
    }

    private fun giveUp() {
        timedOut = !(pmtSeen && videoPid < 0)
        flushHeld()
        open = true
        passing = true
    }

    /** After the keyframe: the video passes; another stream's packets pass from its next PES start. */
    private fun passOn(data: ByteArray, from: Int, length: Int) {
        if (timedOut) { out(data, from, length); return }
        var at = from
        val end = from + length
        while (at < end) {
            if (filled == 0 && data[at] != SYNC) {
                // Out of step: passed as it came (the same bytes a plain recording would have written).
                val sync = at
                while (at < end && data[at] != SYNC) at++
                out(data, sync, at - sync)
                if (at == end) return
            }
            val n = minOf(PACKET - filled, end - at)
            System.arraycopy(data, at, packet, filled, n)
            filled += n
            at += n
            if (filled == PACKET) {
                filled = 0
                if (keep(packet)) out(packet, 0, PACKET)
            }
        }
    }

    /** Whether a packet after the keyframe goes in: tables and video always; another stream from its next PES start. */
    private fun keep(p: ByteArray): Boolean {
        val pid = pid(p)
        if (pid == videoPid || pid == 0 || pid == pmtPid || pid == NULL_PID || pid in started) return true
        if (p[1].toInt() and 0x40 != 0) { started += pid; return true }
        return false
    }

    private fun read(p: ByteArray, offset: Int) {
        val pid = pid(p)
        val start = p[1].toInt() and 0x40 != 0
        val payload = AccessUnitScan.payloadStart(p)
        if (payload >= PACKET) return
        when {
            pid == 0 && start -> if (readPat(p, payload)) pat = p.copyOf()
            pid == pmtPid && start -> if (readPmt(p, payload)) { pmt = p.copyOf(); pmtSeen = true }
            pid == videoPid && start -> {
                scan = null
                val es = AccessUnitScan.pesPayloadStart(p, payload)
                if (es < 0) return
                val s = AccessUnitScan(codec)
                scan = s; scanFrom = offset; scanPackets = 1
                verdict(s.feed(p, es, PACKET - es))
            }
            pid == videoPid && scan != null -> {
                scanPackets++
                verdict(scan!!.feed(p, payload, PACKET - payload).takeIf { scanPackets < MAX_SCAN_PACKETS } ?: AccessUnitScan.Verdict.NOT_KEY)
            }
        }
    }

    private fun verdict(v: AccessUnitScan.Verdict) {
        val s = scan ?: return
        when (v) {
            AccessUnitScan.Verdict.UNDECIDED -> return
            AccessUnitScan.Verdict.NOT_KEY -> scan = null
            AccessUnitScan.Verdict.KEY -> {
                scan = null
                if (s.hasParameterSets) begin()
            }
        }
    }

    /** The keyframe: the tables, then the held bytes from its first packet (other streams' only from their next PES start). */
    private fun begin() {
        val a = pat ?: return
        val m = pmt ?: return
        val bytes = held.toByteArray()
        held.reset()
        open = true
        passing = true
        out(a, 0, PACKET)
        out(m, 0, PACKET)
        var at = scanFrom
        while (at < bytes.size) {
            if (bytes[at] != SYNC) { at++; continue } // a stray byte between packets: dropped, as a demuxer would
            if (at + PACKET > bytes.size) { out(bytes, at, bytes.size - at); break }
            val p = bytes.copyOfRange(at, at + PACKET)
            if (keep(p)) out(p, 0, PACKET)
            at += PACKET
        }
    }

    private fun pid(p: ByteArray) = ((p[1].toInt() and 0x1F) shl 8) or (p[2].toInt() and 0xFF)

    private fun readPat(p: ByteArray, payload: Int): Boolean {
        val section = payload + 1 + (p[payload].toInt() and 0xFF)
        if (section + 8 > PACKET) return false
        var i = section + 8
        val end = minOf(section + 3 + (((p[section + 1].toInt() and 0x0F) shl 8) or (p[section + 2].toInt() and 0xFF)) - 4, PACKET - 4)
        while (i + 4 <= end) {
            val program = ((p[i].toInt() and 0xFF) shl 8) or (p[i + 1].toInt() and 0xFF)
            if (program != 0) { pmtPid = ((p[i + 2].toInt() and 0x1F) shl 8) or (p[i + 3].toInt() and 0xFF); return true }
            i += 4
        }
        return true
    }

    private fun readPmt(p: ByteArray, payload: Int): Boolean {
        val section = payload + 1 + (p[payload].toInt() and 0xFF)
        if (section + 12 > PACKET) return false
        val end = minOf(section + 3 + (((p[section + 1].toInt() and 0x0F) shl 8) or (p[section + 2].toInt() and 0xFF)) - 4, PACKET)
        var i = section + 12 + (((p[section + 10].toInt() and 0x0F) shl 8) or (p[section + 11].toInt() and 0xFF))
        while (i + 5 <= end) {
            val type = p[i].toInt() and 0xFF
            val pid = ((p[i + 1].toInt() and 0x1F) shl 8) or (p[i + 2].toInt() and 0xFF)
            val c = VideoCodec.of(type)
            if (c != VideoCodec.OTHER) { videoPid = pid; codec = c; return true }
            i += 5 + (((p[i + 3].toInt() and 0x0F) shl 8) or (p[i + 4].toInt() and 0xFF))
        }
        return true
    }

    companion object {
        const val PACKET = 188
        private const val SYNC = 0x47.toByte()
        private const val NULL_PID = 0x1FFF
        private const val MAX_SCAN_PACKETS = 64
        /** About 10 s of a sharp channel: no keyframe by then, and it is written as it came. */
        const val MAX_BYTES = 12 * 1024 * 1024
        const val MAX_WAIT_MS = 10_000L
    }
}
