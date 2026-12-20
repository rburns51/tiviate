package app.tiviate.player

import app.tiviate.data.record.KeyframeStart
import app.tiviate.data.record.TsCutIndex
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sedate TV (playback-fix): keyframes found in the video itself. Fixtures: 4 s of 160x90 at 25 fps made with ffmpeg
 * (libx264 main and libx265, a keyframe every second with its parameter sets, AAC sound), in src/test/resources/keyframes.
 */
class TsKeyframesTest {
    private val h264 = File("src/test/resources/keyframes/h264.ts").readBytes()
    private val hevc = File("src/test/resources/keyframes/hevc.ts").readBytes()

    private fun pid(d: ByteArray, at: Int) = ((d[at + 1].toInt() and 0x1F) shl 8) or (d[at + 2].toInt() and 0xFF)
    private fun pusi(d: ByteArray, at: Int) = d[at + 1].toInt() and 0x40 != 0
    private fun flagged(d: ByteArray, at: Int) = AccessUnitScan.randomAccessFlag(d.copyOfRange(at, at + 188))

    /** The video pid: the pid of the packets that ffmpeg flags as keyframes. */
    private fun videoPid(d: ByteArray) = (0 until d.size step 188).first { flagged(d, it) }.let { pid(d, it) }

    /** A copy with every random_access_indicator cleared, as the 1080p channel in the diagnosis sent it. */
    private fun unflagged(d: ByteArray) = d.copyOf().also { c ->
        for (at in 0 until c.size step 188) if ((c[at + 3].toInt() shr 4) and 2 != 0 && (c[at + 4].toInt() and 0xFF) > 0) c[at + 5] = (c[at + 5].toInt() and 0xBF).toByte()
    }

    /** Offsets of the video's keyframe packets (as ffmpeg flagged them). */
    private fun keyframeOffsets(d: ByteArray): List<Int> = (0 until d.size step 188).filter { flagged(d, it) && pid(d, it) == videoPid(d) }

    /** The verdict for the picture starting at packet [at], read across its packets. */
    private fun verdictAt(d: ByteArray, at: Int, codec: VideoCodec): Pair<AccessUnitScan.Verdict, Boolean> {
        val video = pid(d, at)
        val scan = AccessUnitScan(codec)
        var p = at
        var first = true
        while (p < d.size && scan.verdict == AccessUnitScan.Verdict.UNDECIDED) {
            if (pid(d, p) == video) {
                val packet = d.copyOfRange(p, p + 188)
                val payload = AccessUnitScan.payloadStart(packet)
                val from = if (first) AccessUnitScan.pesPayloadStart(packet, payload) else payload
                first = false
                scan.feed(packet, from, 188 - from)
            }
            p += 188
        }
        return scan.verdict to scan.hasParameterSets
    }

    @Test
    fun h264AndHevcKeyframesAreFoundInTheVideoWithTheirParameterSets() {
        for ((data, codec) in listOf(h264 to VideoCodec.H264, hevc to VideoCodec.HEVC)) {
            val keys = keyframeOffsets(data)
            assertEquals("$codec: four keyframes in 4 s", 4, keys.size)
            keys.forEach { assertEquals("$codec at $it", AccessUnitScan.Verdict.KEY to true, verdictAt(data, it, codec)) }
            val video = videoPid(data)
            val others = (0 until data.size step 188).filter { pid(data, it) == video && pusi(data, it) && it !in keys }
            assertTrue(others.size > 50)
            others.forEach { assertEquals("$codec: other pictures at $it", AccessUnitScan.Verdict.NOT_KEY, verdictAt(data, it, codec).first) }
        }
    }

    @Test
    fun anH264RecoveryPointCountsAsAKeyframe() {
        // AUD, then an SEI with payload type 6 (recovery point), then a non-IDR slice.
        val es = byteArrayOf(0, 0, 0, 1, 0x09, 0x10, 0, 0, 1, 0x06, 0x06, 0x01, 0x84.toByte(), 0x80.toByte(), 0, 0, 1, 0x01, 0x9A.toByte())
        val scan = AccessUnitScan(VideoCodec.H264)
        // In two pieces, split inside the SEI.
        scan.feed(es, 0, 11)
        assertEquals(AccessUnitScan.Verdict.KEY, scan.feed(es, 11, es.size - 11))
    }

    @Test
    fun theRewindSegmenterCutsAtKeyframesTheStreamDoesNotFlag() {
        for (data in listOf(h264, hevc)) {
            val segments = ArrayList<Pair<ByteArray, Long>>()
            val s = TsSegmenter(targetUs = 1_000_000) { bytes, us, _ -> segments += bytes to us }
            var at = 0
            while (at < data.size) { val n = minOf(1_000, data.size - at); s.write(unflagged(data), at, n); at += n }
            assertEquals("three whole one-second segments (the last still filling)", List(3) { 1_000_000L }, segments.map { it.second })
            val video = videoPid(data)
            segments.forEach { (bytes, _) ->
                assertEquals(0, pid(bytes, 0))
                // After the tables, the first video packet starts a keyframe.
                val first = (376 until bytes.size step 188).first { pid(bytes, it) == video }
                assertTrue(pusi(bytes, first))
                assertEquals(AccessUnitScan.Verdict.KEY, verdictAt(bytes, first, if (data === hevc) VideoCodec.HEVC else VideoCodec.H264).first)
            }
            assertTrue("nothing lost after the first keyframe", segments.sumOf { it.first.size } > data.size / 2)
        }
    }

    @Test
    fun aStreamWithoutKeyframesStillGetsSegmentsSoTheListNeverStops() {
        // Every keyframe turned into "no keyframe": only the first one is flagged, as the KCTV feed did.
        val video = videoPid(h264)
        val keys = keyframeOffsets(h264)
        val d = unflagged(h264).also { c ->
            for (k in keys.drop(1)) {
                // Corrupt the IDR's NAL type in the ES so no picture after the first is a keyframe.
                val p = c.copyOfRange(k, k + 188)
                val payload = AccessUnitScan.payloadStart(p)
                val es = AccessUnitScan.pesPayloadStart(p, payload)
                for (i in es until 185) if (c[k + i].toInt() == 0 && c[k + i + 1].toInt() == 0 && c[k + i + 2].toInt() == 1 && c[k + i + 3].toInt() and 0x1F == 5) c[k + i + 3] = ((c[k + i + 3].toInt() and 0xE0) or 1).toByte()
            }
            c[keys[0] + 5] = (c[keys[0] + 5].toInt() or 0x40).toByte()
        }
        assertTrue(video > 0)
        val segments = ArrayList<Long>()
        val s = TsSegmenter(targetUs = 500_000) { _, us, _ -> segments += us }
        s.write(d, 0, d.size)
        assertTrue("segments keep coming, each at most three targets long: $segments", segments.size >= 2 && segments.all { it <= 1_600_000 })
    }

    @Test
    fun theRecordingsCutIndexFindsUnflaggedKeyframes() {
        val pieces = ArrayList<Long>()
        val index = TsCutIndex(targetUs = 1_000_000) { offset, _, _, _, _ -> pieces += offset }
        val d = unflagged(h264)
        index.write(d, 0, d.size)
        index.finish()
        assertEquals("each piece starts at a keyframe ffmpeg made", keyframeOffsets(h264).map { it.toLong() }, pieces)
    }

    // --- The recording's first byte (KeyframeStart) ---

    private fun startAtKeyframe(d: ByteArray, from: Int, chunk: Int = 777, clock: () -> Long = { 0L }, maxBytes: Int = KeyframeStart.MAX_BYTES): Pair<ByteArray, KeyframeStart> {
        val out = ByteArrayOutputStream()
        val gate = KeyframeStart(clock, maxBytes = maxBytes) { b, o, n -> out.write(b, o, n) }
        var at = from
        while (at < d.size) { val n = minOf(chunk, d.size - at); gate.write(d, at, n); at += n }
        gate.finish()
        return out.toByteArray() to gate
    }

    @Test
    fun aRecordingJoinedMidPictureGroupStartsAtTheNextKeyframeWithItsTablesAndSoundInStep() {
        for ((data, codec) in listOf(h264 to VideoCodec.H264, hevc to VideoCodec.HEVC)) for (flags in listOf(true, false)) {
            val d = if (flags) data else unflagged(data)
            val keys = keyframeOffsets(data)
            // Joined mid-packet, between the first and second keyframe.
            val join = keys[0] + (keys[1] - keys[0]) / 2 + 57
            val (out, gate) = startAtKeyframe(d, join)
            assertTrue(gate.passing); assertFalse(gate.timedOut)
            assertEquals("$codec: PAT first", 0, pid(out, 0))
            val video = videoPid(data)
            assertEquals("$codec: the video starts at the keyframe", video, pid(out, 376))
            assertEquals(AccessUnitScan.Verdict.KEY to true, verdictAt(out, 376, codec))
            // Everything from the keyframe on is there, except other streams' packets before their next PES start.
            val rest = d.copyOfRange(keys[1], d.size)
            assertTrue(out.size - 376 <= rest.size && out.size - 376 > rest.size - 188 * 20)
            assertEquals(0, out.size % 188)
            val firstOther = (376 until out.size step 188).first { pid(out, it) != video && pid(out, it) != 0 && pid(out, it) < 0x1FFF && pid(out, it) != pid(out, 188) }
            assertTrue("$codec: the sound starts on a PES start", pusi(out, firstOther))
        }
    }

    @Test
    fun withoutAnyKeyframeTheRecordingIsWrittenAnywayWhenTheWaitRunsOut() {
        // The first picture group's P-frames only, joined mid-packet: no keyframe ever comes.
        val keys = keyframeOffsets(h264)
        val part = h264.copyOfRange(keys[0] + 188 * 40 + 13, keys[1])
        var now = 0L
        val (out, gate) = startAtKeyframe(part, 0, chunk = 1_000, clock = { now += 400; now }, maxBytes = 2_000)
        assertTrue(gate.timedOut)
        assertTrue("every byte is kept", out.contentEquals(part))
        // And a short recording that ends while waiting keeps every byte too.
        val (short, g2) = startAtKeyframe(part, 0)
        assertFalse(g2.passing)
        assertTrue(short.contentEquals(part))
    }
}
