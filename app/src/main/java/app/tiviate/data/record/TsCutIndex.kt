package app.tiviate.data.record

/**
 * Sedate TV (watch while recording): finds where a recording's MPEG-TS file can be cut into playable pieces, without
 * changing a byte of it. It reads the bytes as they are written and reports each piece as a byte range of the file:
 * from one keyframe of the video (the first stream when there is no video) to the next one at least [targetUs] later,
 * with its length in time from the PTS and the stream's PAT and PMT, which the player needs to start reading there.
 *
 * Like the rewind buffer's cutter ([app.tiviate.player.TsSegmenter]), a jump in the stream's clock (over 1 s back or
 * 10 s forward) ends the piece at the last good time and the next one is marked as a [discontinuity]. A connection
 * opened again ([newConnection]) does the same; the partial packet a dropped connection may leave in the file is
 * left out of every piece.
 */
class TsCutIndex(
    private val targetUs: Long = 4_000_000,
    startOffset: Long = 0,
    private val onPiece: (offset: Long, length: Long, durationUs: Long, discontinuity: Boolean, tables: ByteArray) -> Unit,
) {
    private val packet = ByteArray(PACKET)
    private var filled = 0
    /** The file offset of the next byte written, and of the packet being filled. */
    private var offset = startOffset
    private var packetStart = startOffset
    /** End of the last whole packet. */
    private var lastEnd = startOffset
    private var pat: ByteArray? = null
    private var pmt: ByteArray? = null
    private var pmtPid = -1
    private var mainPid = -1
    private var keyframes = false
    // Sedate TV (playback-fix): keyframes found in the video itself when the stream does not flag them.
    private var mainCodec = app.tiviate.player.VideoCodec.OTHER
    private var scan: app.tiviate.player.AccessUnitScan? = null
    private var scanPts = -1L
    private var scanAt = -1L
    private var scanPackets = 0

    /** The piece being found: where it starts, its first and furthest PTS, and its tables. */
    private var pieceStart = -1L
    private var startPts = -1L
    private var reachedTicks = 0L
    private var pieceTables: ByteArray? = null
    private var lastPts = -1L
    private var jumped = false

    fun write(data: ByteArray, from: Int, length: Int) {
        var at = from
        val end = from + length
        while (at < end) {
            if (filled == 0) {
                // Out of step (a byte lost): on to the next sync byte; what is skipped is in no piece.
                while (at < end && data[at] != SYNC) { at++; offset++ }
                if (at == end) return
                packetStart = offset
            }
            val n = minOf(PACKET - filled, end - at)
            System.arraycopy(data, at, packet, filled, n)
            filled += n
            at += n
            offset += n
            if (filled == PACKET) {
                filled = 0
                read(packet, packetStart)
                lastEnd = packetStart + PACKET
            }
        }
    }

    /** The bytes that follow come from a new connection: what was found so far ends, a partial packet is dropped. */
    fun newConnection() {
        close()
        filled = 0
        jumped = true
        lastPts = -1
        // The new connection may carry other tables (another server, another encoder).
        pat = null; pmt = null; pmtPid = -1; mainPid = -1; keyframes = false; scan = null
    }

    /** The recording ends: the piece being found is reported up to the last whole packet. */
    fun finish() = close()

    private fun close() {
        if (pieceStart >= 0 && reachedTicks > 0 && lastEnd > pieceStart) {
            onPiece(pieceStart, lastEnd - pieceStart, reachedTicks * 100 / 9, jumped, pieceTables!!)
            jumped = false
        }
        pieceStart = -1
    }

    private fun read(p: ByteArray, at: Long) {
        if (p[0] != SYNC) return
        val pid = ((p[1].toInt() and 0x1F) shl 8) or (p[2].toInt() and 0xFF)
        val start = p[1].toInt() and 0x40 != 0
        val payload = app.tiviate.player.AccessUnitScan.payloadStart(p)
        if (payload >= PACKET) return
        when {
            pid == 0 && start -> if (readPat(p, payload)) pat = p.copyOf()
            pid == pmtPid && start -> if (readPmt(p, payload)) pmt = p.copyOf()
            pid == mainPid && start && payload + 14 <= PACKET -> {
                decide(app.tiviate.player.AccessUnitScan.Verdict.NOT_KEY)
                pts(p, payload)?.let { pts ->
                    track(pts, at)
                    val flagged = app.tiviate.player.AccessUnitScan.randomAccessFlag(p)
                    val es = app.tiviate.player.AccessUnitScan.pesPayloadStart(p, payload)
                    if (flagged || mainCodec == app.tiviate.player.VideoCodec.OTHER || es < 0) {
                        picture(pts, at, flagged)
                    } else {
                        // The picture's first packet is already in the file: a piece may still start there once it is known.
                        val s = app.tiviate.player.AccessUnitScan(mainCodec)
                        scan = s; scanPts = pts; scanAt = at; scanPackets = 1
                        decide(s.feed(p, es, PACKET - es))
                    }
                }
            }
            pid == mainPid && scan != null -> {
                scanPackets++
                val v = scan!!.feed(p, payload, PACKET - payload)
                decide(if (v == app.tiviate.player.AccessUnitScan.Verdict.UNDECIDED && scanPackets >= MAX_SCAN_PACKETS) app.tiviate.player.AccessUnitScan.Verdict.NOT_KEY else v)
            }
        }
    }

    private fun decide(v: app.tiviate.player.AccessUnitScan.Verdict) {
        if (scan == null || v == app.tiviate.player.AccessUnitScan.Verdict.UNDECIDED) return
        scan = null
        picture(scanPts, scanAt, v == app.tiviate.player.AccessUnitScan.Verdict.KEY)
    }

    /** A picture at [at]: a piece may start there (a keyframe, any picture before one was seen, or a piece far too long). */
    private fun picture(pts: Long, at: Long, key: Boolean) {
        if (key) keyframes = true
        val overlong = pieceStart >= 0 && signed(pts - startPts) * 100 / 9 >= targetUs * MAX_WITHOUT_KEY
        if (key || !keyframes || overlong) cutAt(pts, at)
    }

    private fun track(pts: Long, at: Long) {
        val step = if (lastPts < 0) 0 else signed(pts - lastPts)
        lastPts = pts
        if (pieceStart < 0) return
        if (step < -MAX_BACK_TICKS || step > MAX_GAP_TICKS) {
            // The clock jumped: the piece ends before this packet, at the last good time.
            lastEnd = at
            close()
            jumped = true
        } else {
            reachedTicks = maxOf(reachedTicks, signed(pts - startPts))
        }
    }

    private fun cutAt(pts: Long, at: Long) {
        val a = pat ?: return
        val m = pmt ?: return
        if (pieceStart >= 0) {
            val elapsedTicks = signed(pts - startPts)
            if (elapsedTicks * 100 / 9 < targetUs) return
            reachedTicks = elapsedTicks
            lastEnd = at
            close()
        }
        pieceStart = at
        pieceTables = a + m
        startPts = pts
        reachedTicks = 0
    }

    private fun signed(ticks: Long): Long = ((ticks and PTS_MASK) xor HALF) - HALF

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
        var first = -1
        while (i + 5 <= end) {
            val type = p[i].toInt() and 0xFF
            val pid = ((p[i + 1].toInt() and 0x1F) shl 8) or (p[i + 2].toInt() and 0xFF)
            if (first < 0) first = pid
            if (type in VIDEO_TYPES) { mainPid = pid; mainCodec = app.tiviate.player.VideoCodec.of(type); return true }
            i += 5 + (((p[i + 3].toInt() and 0x0F) shl 8) or (p[i + 4].toInt() and 0xFF))
        }
        mainPid = first
        mainCodec = app.tiviate.player.VideoCodec.OTHER
        return true
    }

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
        const val MAX_SCAN_PACKETS = 64
        const val MAX_WITHOUT_KEY = 3
        val VIDEO_TYPES = setOf(0x01, 0x02, 0x10, 0x1B, 0x24, 0x42, 0xD2)
    }
}
