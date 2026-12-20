package app.tiviate.data.record

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.CRC32

/**
 * Sedate TV (playback-fix): a finished recording's cut index, kept INSIDE its MPEG-TS file, so the file and its index can
 * never go out of step (one file to upload, list, delete and check against Drive, as before).
 *
 * While it records, a recording is cut into playable pieces ([TsCutIndex], [RecordingList]); a player that goes through
 * those pieces starts at a keyframe and seeks with one request (it started in 1.5 s on the Google TV Streamer, where the
 * raw file froze). When it ends, the pieces (byte ranges, lengths in time, the clock jumps, and the PAT and PMT each one
 * needs) are written after the last packet as MPEG-TS null packets (pid 0x1FFF), which every demuxer skips: the file
 * plays everywhere as before. The last packet ends with a footer ([MAGIC], the index's length and its CRC-32), so a
 * player reads the file's last few kilobytes (one ranged request for a file in Drive) and builds an HLS list from them.
 *
 * Pure (no Android): built and read in JVM tests.
 */
data class RecordingIndex(val pieces: List<Piece>, val maps: List<ByteArray>) {
    /** [map]: index into [maps] of the tables to read first (-1: none, the piece holds its own). */
    data class Piece(val offset: Long, val length: Long, val durationUs: Long, val discontinuity: Boolean, val map: Int)

    val durationUs: Long get() = pieces.sumOf { it.durationUs }
    /** Where the recording's own bytes end (the index starts there). */
    val mediaEnd: Long get() = pieces.maxOfOrNull { it.offset + it.length } ?: 0L

    /** The index as null packets to add after the file's last packet. */
    fun trailer(): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(VERSION)
        varint(body, maps.size.toLong())
        maps.forEach { varint(body, it.size.toLong()); body.write(it) }
        varint(body, pieces.size.toLong())
        var end = 0L
        for (p in pieces) {
            varint(body, p.offset - end) // usually 0: one piece follows another
            varint(body, p.length)
            varint(body, p.durationUs)
            varint(body, ((p.map + 1).toLong() shl 1) or if (p.discontinuity) 1 else 0)
            end = p.offset + p.length
        }
        val blob = body.toByteArray()
        val crc = CRC32().apply { update(blob) }.value
        val footer = MAGIC + int32(blob.size.toLong()) + int32(crc)
        val payload = blob + ByteArray(((PAYLOAD - (blob.size + footer.size) % PAYLOAD) % PAYLOAD)) { 0xFF.toByte() } + footer
        val out = ByteArrayOutputStream(payload.size / PAYLOAD * PACKET)
        var cc = 0
        for (at in payload.indices step PAYLOAD) {
            out.write(byteArrayOf(SYNC, 0x1F, 0xFF.toByte(), (0x10 or (cc++ and 0xF)).toByte()))
            out.write(payload, at, PAYLOAD)
        }
        return out.toByteArray()
    }

    /** An HLS list that plays [mediaUri] through its pieces; [mapUri] names the file each table set was written to. */
    fun playlist(mediaUri: String, mapUri: (Int) -> String): String = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n")
        append("#EXT-X-TARGETDURATION:").append(maxOf(1, pieces.maxOfOrNull { Math.ceil(it.durationUs / 1e6).toInt() } ?: 1)).append('\n')
        append("#EXT-X-MEDIA-SEQUENCE:0\n")
        var map = -1
        var first = true
        for (p in pieces) {
            val newMap = p.map != map && p.map >= 0
            if (!first && (p.discontinuity || newMap)) append("#EXT-X-DISCONTINUITY\n")
            if (newMap) append("#EXT-X-MAP:URI=\"").append(mapUri(p.map)).append("\"\n")
            map = p.map
            first = false
            append(String.format(Locale.US, "#EXTINF:%.3f,\n", p.durationUs / 1e6))
            append("#EXT-X-BYTERANGE:").append(p.length).append('@').append(p.offset).append('\n')
            append(mediaUri).append('\n')
        }
        append("#EXT-X-ENDLIST\n")
    }

    companion object {
        private const val PACKET = 188
        private const val PAYLOAD = 184
        private const val SYNC = 0x47.toByte()
        private const val VERSION = 1
        val MAGIC = "SDTVIDX1".toByteArray(Charsets.US_ASCII)
        private const val FOOTER = 16
        /** The file's tail a player reads first: enough for about 3 hours of pieces; a longer index is read with a second request. */
        const val TAIL_BYTES = 64 * 1024

        /**
         * The index of [list], a finished [RecordingList] ("list.m3u8" with its byte ranges), whose table files are read
         * with [readMap]. Null when it has nothing to index (an fMP4 recording, or no piece).
         */
        fun fromList(list: String, readMap: (String) -> ByteArray?): RecordingIndex? {
            val pieces = ArrayList<Piece>()
            val maps = ArrayList<ByteArray>()
            val mapIndex = HashMap<String, Int>()
            var map = -1
            var discontinuity = false
            var duration = -1L
            var range: Pair<Long, Long>? = null
            for (raw in list.lineSequence()) {
                val line = raw.trim()
                when {
                    line.startsWith("#EXT-X-MAP:") -> {
                        if (line.contains("BYTERANGE")) return null // an fMP4 recording's init section: not a TS file
                        val name = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1) ?: return null
                        map = mapIndex.getOrPut(name) { maps += (readMap(name) ?: return null); maps.size - 1 }
                    }
                    line == "#EXT-X-DISCONTINUITY" -> discontinuity = true
                    line.startsWith("#EXTINF:") -> duration = ((line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: return null) * 1e6).toLong()
                    line.startsWith("#EXT-X-BYTERANGE:") -> {
                        val v = line.substringAfter(':')
                        range = (v.substringAfter('@').toLongOrNull() ?: return null) to (v.substringBefore('@').toLongOrNull() ?: return null)
                    }
                    line.isEmpty() || line.startsWith("#") -> Unit
                    else -> {
                        val (offset, length) = range ?: return null
                        if (duration < 0) return null
                        pieces += Piece(offset, length, duration, discontinuity, map)
                        discontinuity = false; duration = -1; range = null
                    }
                }
            }
            return if (pieces.isEmpty()) null else RecordingIndex(pieces, maps)
        }

        /**
         * How much of the file's end holds the index, from its last [PACKET] bytes; null when the file has none (an older
         * recording). Includes the footer's packet.
         */
        fun trailerLength(lastPacket: ByteArray): Long? {
            if (lastPacket.size < PACKET) return null
            val p = lastPacket.copyOfRange(lastPacket.size - PACKET, lastPacket.size)
            if (p[0] != SYNC || ((p[1].toInt() and 0x1F) shl 8 or (p[2].toInt() and 0xFF)) != 0x1FFF) return null
            val f = PACKET - FOOTER
            if (!p.copyOfRange(f, f + 8).contentEquals(MAGIC)) return null
            val blob = readInt32(p, f + 8)
            if (blob <= 0 || blob > 64L * 1024 * 1024) return null
            return (blob + FOOTER + PAYLOAD - 1) / PAYLOAD * PACKET
        }

        /** The index from the file's last bytes ([tail] holds at least [trailerLength] of them); null when missing or damaged. */
        fun read(tail: ByteArray): RecordingIndex? = runCatching {
            val length = trailerLength(tail) ?: return null
            if (tail.size < length) return null
            val packets = tail.copyOfRange((tail.size - length).toInt(), tail.size)
            val payload = ByteArrayOutputStream()
            for (at in packets.indices step PACKET) {
                if (packets[at] != SYNC) return null
                payload.write(packets, at + 4, PAYLOAD)
            }
            val all = payload.toByteArray()
            val f = all.size - FOOTER
            val size = readInt32(all, f + 8).toInt()
            val blob = all.copyOfRange(0, size)
            if (CRC32().apply { update(blob) }.value != readInt32(all, f + 12)) return null
            val r = Reader(blob)
            if (r.byte() != VERSION) return null
            val maps = List(r.varint().toInt()) { r.bytes(r.varint().toInt()) }
            var end = 0L
            val pieces = List(r.varint().toInt()) {
                val offset = end + r.varint()
                val length = r.varint()
                val us = r.varint()
                val flags = r.varint()
                end = offset + length
                Piece(offset, length, us, flags and 1L == 1L, ((flags shr 1) - 1).toInt())
            }
            if (pieces.any { it.map >= maps.size || it.length <= 0 }) return null
            RecordingIndex(pieces, maps)
        }.getOrNull()

        private fun varint(out: ByteArrayOutputStream, value: Long) {
            var v = value
            require(v >= 0)
            while (v >= 0x80) { out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
            out.write(v.toInt())
        }

        private fun int32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

        private fun readInt32(b: ByteArray, at: Int): Long =
            ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)

        private class Reader(val b: ByteArray) {
            var at = 0
            fun byte(): Int = b[at++].toInt() and 0xFF
            fun bytes(n: Int): ByteArray = b.copyOfRange(at, at + n).also { at += n }
            fun varint(): Long {
                var shift = 0
                var v = 0L
                while (true) {
                    val x = byte()
                    v = v or ((x and 0x7F).toLong() shl shift)
                    if (x and 0x80 == 0) return v
                    shift += 7
                    require(shift < 64)
                }
            }
        }
    }
}
