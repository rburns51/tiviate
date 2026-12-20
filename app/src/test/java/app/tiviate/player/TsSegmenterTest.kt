package app.tiviate.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rewind live TV (Tevium idea, 0.7.4): a live MPEG-TS stream cut into HLS segments on the device. */
class TsSegmenterTest {
    /** The test stream: 12 s of 25 fps video, a keyframe every second (the emulator tests' HLS fixture, joined). */
    private val stream = (0..2).flatMap { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes().toList() }.toByteArray()

    /** The segments: bytes, length, and whether the clock jumped before it. */
    private fun cut(data: ByteArray, chunk: Int): List<Triple<ByteArray, Long, Boolean>> {
        val out = ArrayList<Triple<ByteArray, Long, Boolean>>()
        val segmenter = TsSegmenter(targetUs = 2_000_000) { bytes, durationUs, jumped -> out += Triple(bytes, durationUs, jumped) }
        var at = 0
        while (at < data.size) {
            val n = minOf(chunk, data.size - at)
            segmenter.write(data, at, n)
            at += n
        }
        return out
    }

    private fun pid(packet: ByteArray, at: Int) = ((packet[at + 1].toInt() and 0x1F) shl 8) or (packet[at + 2].toInt() and 0xFF)

    /** A copy of [data] whose video PTS are moved by [ticks] (90 kHz), round the 33-bit clock as a real stream does. */
    private fun shifted(data: ByteArray, ticks: Long): ByteArray = data.copyOf().also { d ->
        for (at in 0 until d.size step 188) {
            if (pid(d, at) != 256 || d[at + 1].toInt() and 0x40 == 0) continue
            val payload = at + if ((d[at + 3].toInt() shr 4) and 2 != 0) 5 + (d[at + 4].toInt() and 0xFF) else 4
            val b = (payload + 9 until payload + 14).map { d[it].toLong() and 0xFF }
            val old = ((b[0] shr 1) and 0x07 shl 30) or (b[1] shl 22) or ((b[2] shr 1) shl 15) or (b[3] shl 7) or (b[4] shr 1)
            val pts = (old + ticks) and ((1L shl 33) - 1)
            d[payload + 9] = ((b[0].toInt() and 0xF1) or ((pts shr 29).toInt() and 0x0E)).toByte()
            d[payload + 10] = (pts shr 22).toByte()
            d[payload + 11] = (((pts shr 14).toInt() and 0xFE) or 1).toByte()
            d[payload + 12] = (pts shr 7).toByte()
            d[payload + 13] = (((pts shl 1).toInt() and 0xFE) or 1).toByte()
        }
    }

    @Test
    fun aStreamIsCutAtKeyframesEveryTwoSecondsWithItsOwnTables() {
        val segments = cut(stream, chunk = 1_000) // any size: packets cross the writes
        assertEquals("12 s: five whole 2-second segments, the last 2 s still being filled", List(5) { 2_000_000L }, segments.map { it.second })
        for ((bytes, _) in segments) {
            assertEquals(0, bytes.size % 188)
            assertEquals("each starts with the PAT…", 0, pid(bytes, 0))
            assertEquals("…and the PMT, so it plays on its own", 4096, pid(bytes, 188))
            assertEquals("then the video, at a keyframe", 256, pid(bytes, 376))
            assertTrue((bytes[379].toInt() shr 5) and 1 == 1 && bytes[381].toInt() and 0x40 != 0)
        }
    }

    /**
     * Crash reports (0.8.0, Xiaomi MiTV, AZW GTKing): a table packet whose lengths point past its 188 bytes ended Rewind
     * live TV with ArrayIndexOutOfBounds. Such a packet is skipped, and the stream's good tables stay in use.
     */
    @Test
    fun aBrokenTablePacketIsSkipped() {
        val patAt = (0 until stream.size step 188).first { pid(stream, it) == 0 }
        val pmtPid = pid(stream, patAt + 188) // ffmpeg writes the PMT right after the PAT
        fun table(pid: Int, adaptation: Int?, pointer: Int) = ByteArray(188) { 0xFF.toByte() }.also { p ->
            p[0] = 0x47; p[1] = (0x40 or (pid shr 8)).toByte(); p[2] = pid.toByte()
            p[3] = (if (adaptation != null) 0x30 else 0x10).toByte()
            if (adaptation != null) p[4] = adaptation.toByte() else p[4] = pointer.toByte()
        }
        val brokenPmt = table(pmtPid, adaptation = null, pointer = 250) // its section would start past the packet
        val brokenPat = table(0, adaptation = 183, pointer = 0) // its adaptation field fills the packet
        val after = patAt + 188 * 2 // the PMT's pid is known from here on
        val withBroken = stream.copyOfRange(0, after) + brokenPmt + brokenPat + stream.copyOfRange(after, stream.size)
        val segments = cut(withBroken, chunk = 1_000)
        assertEquals(List(5) { 2_000_000L }, segments.map { it.second })
        assertTrue("each segment opens with the good PAT and PMT", segments.all { pid(it.first, 0) == 0 && pid(it.first, 188) == pmtPid && it.first[188 + 4].toInt() != 250.toByte().toInt() })
    }

    @Test
    fun aStreamJoinedMidPacketFindsItsFeet() {
        val joined = ByteArray(77) { 0x11 } + stream.copyOfRange(188 * 3 + 50, stream.size)
        val segments = cut(joined, chunk = 4_096)
        assertTrue(segments.isNotEmpty())
        assertTrue(segments.all { it.second == 2_000_000L && pid(it.first, 0) == 0 })
    }

    @Test
    fun aClockThatWrapsRoundMidStreamKeepsTwoSecondSegments() {
        // The 33-bit PTS clock (about 26.5 h) wraps about 4 s into this copy: a small step forward, not a jump.
        val segments = cut(shifted(stream, (1L shl 33) - 500_000), chunk = 1_000)
        assertEquals(List(5) { 2_000_000L }, segments.map { it.second })
        assertTrue("no jump", segments.none { it.third })
    }

    /**
     * A restreamer that switches source, an encoder restart or a looping slate starts the clock over inside one
     * connection. The segment across the jump claimed up to 2^33 ticks (about 26.5 h), which emptied the rewind
     * history and put a 95444-second target duration in the local list.
     */
    @Test
    fun aClockThatStartsOverMidConnectionMakesNoHugeSegment() = assertJumpHandled(stream + stream)

    @Test
    fun aClockThatLeapsForwardMidConnectionMakesNoHugeSegment() = assertJumpHandled(stream + shifted(stream, 3_600L * 90_000))

    private fun assertJumpHandled(data: ByteArray) {
        val segments = cut(data, chunk = 1_000)
        val lengths = segments.map { it.second }
        assertTrue("no segment is longer than a few targets: $lengths", lengths.all { it in 1..10_000_000L })
        // 24 s in all: 10 s cut before the jump, the 1.96 s up to its last frame, then 10 s more (the last 2 s still filling).
        assertEquals(List(5) { 2_000_000L } + 1_960_000L + List(5) { 2_000_000L }, lengths)
        assertEquals("the first segment on the new clock says so", listOf(6), segments.indices.filter { segments[it].third })
        assertTrue("and starts at a keyframe, with its tables", pid(segments[6].first, 0) == 0 && segments[6].first[381].toInt() and 0x40 != 0)
    }

    // --- Sedate box-fixes (P3): the start ramp. ---

    private fun cutWithRamp(data: ByteArray): List<Triple<ByteArray, Long, Boolean>> {
        val out = ArrayList<Triple<ByteArray, Long, Boolean>>()
        val segmenter = TsSegmenter(2_000_000, TsSegmenter.START_RAMP) { bytes, durationUs, jumped -> out += Triple(bytes, durationUs, jumped) }
        var at = 0
        while (at < data.size) { val n = minOf(1_000, data.size - at); segmenter.write(data, at, n); at += n }
        return out
    }

    private fun startsAtKeyframe(bytes: ByteArray): Boolean {
        val video = (0 until bytes.size step 188).first { pid(bytes, it) == 256 }
        return (bytes[video + 3].toInt() shr 5) and 1 == 1 && bytes[video + 5].toInt() and 0x40 != 0
    }

    /** A keyframe every second: the first two segments are 1 s each (the player starts on 2 s, not 4 s), then 2 s again. */
    @Test
    fun theFirstSegmentsCloseEarlyThenGrowBackToTwoSeconds() {
        val segments = cutWithRamp(stream)
        assertEquals(listOf(1_000_000L, 1_000_000L, 2_000_000L, 2_000_000L, 2_000_000L, 2_000_000L), segments.map { it.second })
        assertTrue("the first starts at a keyframe, with its tables", pid(segments[0].first, 0) == 0 && startsAtKeyframe(segments[0].first))
    }

    /**
     * A keyframe every 5 s (round 4: 13 to 20 s channel starts, two whole segments of up to three targets each): the first
     * segment still starts at a keyframe and closes about 1 s later, the next 1.5 s later, so the player starts on 2.5 s.
     */
    @Test
    fun sparseKeyframesStillGiveAQuickFirstSegment() {
        val sparse = File("src/test/resources/segmenter/gop5s.ts").readBytes()
        val segments = cutWithRamp(sparse)
        val lengths = segments.map { it.second }
        assertEquals("1 s, 1.5 s, 2 s, then up to the next keyframe (5 s after the first): $lengths", listOf(1_000_000L, 1_500_000L, 2_000_000L), lengths.take(3))
        assertTrue("never before a keyframe", startsAtKeyframe(segments[0].first))
        // Without the ramp, the same stream gave the player nothing for 10 s (two 5 s segments).
        assertEquals(5_000_000L, cut(sparse, chunk = 1_000).first().second)
    }

    /** With a ramp, the pictures before the first keyframe are left out (the old way started on any picture). */
    @Test
    fun aJoinedStreamWaitsForItsFirstKeyframe() {
        // Join the 1 s GOP stream 0.4 s in: the first keyframe is 0.6 s later.
        val firstVideo = (0 until stream.size step 188).filter { pid(stream, it) == 256 && stream[it + 1].toInt() and 0x40 != 0 }
        val joinAt = firstVideo[10] // the 11th picture, 0.4 s in at 25 fps
        val segments = cutWithRamp(stream.copyOfRange(0, 188 * 3) + stream.copyOfRange(joinAt, stream.size))
        assertTrue(startsAtKeyframe(segments[0].first))
        assertEquals(1_000_000L, segments[0].second)
    }
}
