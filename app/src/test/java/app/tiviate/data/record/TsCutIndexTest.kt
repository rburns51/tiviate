package app.tiviate.data.record

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV (watch while recording): a recording's file cut into playable byte ranges, without changing it. */
class TsCutIndexTest {
    /** 12 s of H.264 in MPEG-TS, a keyframe every second from 1.4 s, each one just after a PAT and a PMT. */
    private val stream = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)

    private data class Piece(val offset: Long, val length: Long, val us: Long, val discontinuity: Boolean, val tables: ByteArray)

    private fun cut(feed: (TsCutIndex) -> Unit): List<Piece> {
        val pieces = ArrayList<Piece>()
        val index = TsCutIndex(targetUs = 4_000_000) { o, l, us, d, t -> pieces += Piece(o, l, us, d, t) }
        feed(index)
        return pieces
    }

    @Test
    fun theFileIsCutAtKeyframesIntoPiecesOfAboutFourSecondsThatFollowEachOther() {
        // Written in odd sizes, as a connection delivers it.
        val pieces = cut { index ->
            var at = 0
            while (at < stream.size) { val n = minOf(1000 + at % 777, stream.size - at); index.write(stream, at, n); at += n }
            index.finish()
        }
        assertEquals(3, pieces.size)
        assertEquals("the first starts at the first keyframe", 3L * 188, pieces[0].offset)
        assertEquals(listOf(4_000_000L, 4_000_000L), pieces.take(2).map { it.us })
        assertTrue("the last ends with the file's last frame: ${pieces[2].us}", pieces[2].us in 3_500_000L..4_000_000L)
        pieces.zipWithNext().forEach { (a, b) -> assertEquals("one follows the other", a.offset + a.length, b.offset) }
        assertEquals("to the end of the file", stream.size.toLong(), pieces.last().offset + pieces.last().length)
        assertFalse(pieces.any { it.discontinuity })
        // Each piece starts on a keyframe packet of the video, and carries the stream's PAT and PMT.
        pieces.forEach { p ->
            assertEquals(0x47.toByte(), stream[p.offset.toInt()])
            assertEquals(256, ((stream[p.offset.toInt() + 1].toInt() and 0x1F) shl 8) or (stream[p.offset.toInt() + 2].toInt() and 0xFF))
            assertEquals(376, p.tables.size)
            assertEquals("PAT first", 0, ((p.tables[1].toInt() and 0x1F) shl 8) or (p.tables[2].toInt() and 0xFF))
        }
    }

    /** A dropped connection may leave half a packet in the file: no piece includes it, and the next is marked. */
    @Test
    fun aNewConnectionAfterHalfAPacketStartsAMarkedPieceAfterIt() {
        val half = 100
        val firstPart = stream.copyOfRange(0, 188 * 600 + half)
        val pieces = cut { index ->
            index.write(firstPart, 0, firstPart.size)
            index.newConnection()
            index.write(stream, 0, stream.size)
            index.finish()
        }
        val second = firstPart.size.toLong()
        val before = pieces.filter { it.offset < second }
        val after = pieces.filter { it.offset >= second }
        assertTrue(before.isNotEmpty() && after.isNotEmpty())
        assertTrue("no piece holds the half packet", before.all { it.offset + it.length <= 188L * 600 })
        assertTrue("the new connection's first piece is marked", after.first().discontinuity)
        assertEquals(second + 3 * 188, after.first().offset)
    }

    @Test
    fun aRecordingThatGoesOnCountsFromWhereTheFileWas() {
        val pieces = ArrayList<Long>()
        val index = TsCutIndex(startOffset = 1_000_000) { o, _, _, _, _ -> pieces += o }
        index.write(stream, 0, stream.size)
        index.finish()
        assertEquals(1_000_000L + 3 * 188, pieces.first())
    }

    @Test
    fun aStreamWithoutTablesGivesNoPiecesAndNoError() {
        val noise = ByteArray(188 * 200) { if (it % 188 == 0) 0x47 else 0x11 }
        assertTrue(cut { it.write(noise, 0, noise.size); it.finish() }.isEmpty())
    }
}
