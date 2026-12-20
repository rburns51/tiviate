package app.tiviate.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV (playback-fix): the decoder, stall and buffer rules from the Google TV Streamer diagnosis. */
class PlaybackRulesTest {

    @Test
    fun theSoftwareDecoderIsForTheItemThatFrozeOnly() {
        val d = DecoderFallback()
        assertFalse("a fresh start (the app's) is on hardware", d.software)
        assertFalse(d.newItem("vod:recording:1"))
        d.froze(0)
        assertTrue(d.software)
        assertFalse("the same item again keeps it", d.newItem("vod:recording:1"))
        assertTrue("the next item goes back to hardware (the decoder changes)", d.newItem("live:nfl"))
        assertFalse(d.software)
        assertFalse("nothing to change when it was already on hardware", d.newItem("live:kctv"))
    }

    @Test
    fun hardwareIsTriedAgainOnTheSameItemAfterAWhileAndLessOftenEachTimeItFreezes() {
        val d = DecoderFallback(retryAfterMs = 180_000, maxRetryMs = 600_000)
        d.newItem("live:a")
        d.froze(1_000)
        assertFalse(d.retryHardware(1_000 + 179_999))
        assertTrue(d.retryHardware(1_000 + 180_000))
        assertFalse(d.software)
        d.froze(500_000)
        assertFalse("twice as long the second time", d.retryHardware(500_000 + 359_999))
        assertTrue(d.retryHardware(500_000 + 360_000))
        d.froze(1_000_000)
        assertFalse(d.retryHardware(1_000_000 + 599_999))
        assertTrue("never longer than the cap", d.retryHardware(1_000_000 + 600_000))
        // A new item starts the wait from the beginning.
        d.froze(2_000_000); d.newItem("live:b"); d.froze(3_000_000)
        assertTrue(d.retryHardware(3_000_000 + 180_000))
    }

    @Test
    fun aSlowFirstFrameOfAFileIsNeverTheDecodersFault() {
        // Live TV: as before, a frozen picture is the decoder's.
        assertTrue(FreezeJudge.decoderToBlame(file = false, positionMs = 6_000, startedAtMs = 0, bytesArriving = false))
        // A file still starting (bytes arriving, within the start-up allowance): not the decoder.
        assertFalse(FreezeJudge.decoderToBlame(file = true, positionMs = 15_000, startedAtMs = 0, bytesArriving = true))
        // Counted from where it started (a resumed recording at 40 min).
        assertFalse(FreezeJudge.decoderToBlame(file = true, positionMs = 2_415_000, startedAtMs = 2_400_000, bytesArriving = true))
        // No bytes arriving: the network's, whatever the time.
        assertFalse(FreezeJudge.decoderToBlame(file = true, positionMs = 600_000, startedAtMs = 0, bytesArriving = false))
        // Well past the start with bytes arriving and still no picture: the decoder really can't; software is the last resort.
        assertTrue(FreezeJudge.decoderToBlame(file = true, positionMs = 20_000, startedAtMs = 0, bytesArriving = true))
    }

    @Test
    fun aFileMayStallForAMinuteLiveTvForTwentySeconds() {
        assertEquals(60_000L, StallAllowance.limitMs(file = true))
        assertEquals(20_000L, StallAllowance.limitMs(file = false))
        val w = StallWatchdog()
        w.bufferingLimitMs = StallAllowance.limitMs(true)
        assertFalse(w.onSample(0, false, true, 0))
        assertFalse("20 s: a file is not stuck yet", w.onSample(20_000, false, true, 0))
        assertTrue(w.onSample(60_000, false, true, 0))
    }

    @Test
    fun bytesStillArrivingKeepAFileFromCountingAsStuck() {
        // The engine passes "buffering" only while no bytes arrive for a file: the clock starts again each time they do.
        val w = StallWatchdog(bufferingLimitMs = 60_000)
        var t = 0L
        repeat(100) { assertFalse(w.onSample(t, false, isBuffering = it % 10 != 0, positionMs = 0)); t += 1_000 }
    }

    @Test
    fun filesFromTheNetworkGetTheirOwnBufferLiveTvKeepsTheSetting() {
        assertEquals(BufferProfile.NETWORK_FILE, BufferProfile.of(vod = true, mediaUrl = "https://www.googleapis.com/drive/v3/files/x?alt=media"))
        assertEquals(BufferProfile.NETWORK_FILE, BufferProfile.of(vod = true, mediaUrl = "http://provider/movie/1.mkv"))
        assertEquals("a recording on the box starts at once", BufferProfile.LIVE, BufferProfile.of(vod = true, mediaUrl = "file:///storage/x.ts"))
        assertEquals(BufferProfile.LIVE, BufferProfile.of(vod = false, mediaUrl = "http://provider/live/1.ts"))
    }

    @Test
    fun aNetworkFileStartsAfterFiveSecondsResumesAfterTenAndKeepsTwoMinutesWithinMemory() {
        val cap = BufferProfile.bytesFor(heapLimitMb = 256)
        assertEquals("a 2 GB box: 64 MB", 64 * 1024 * 1024, cap)
        assertEquals(32 * 1024 * 1024, BufferProfile.bytesFor(64))
        assertEquals(96 * 1024 * 1024, BufferProfile.bytesFor(1024))
        assertFalse(BufferProfile.mayStart(4_999, rebuffering = false, allocatedBytes = 0, capBytes = cap))
        assertTrue(BufferProfile.mayStart(5_000, rebuffering = false, allocatedBytes = 0, capBytes = cap))
        assertFalse(BufferProfile.mayStart(9_999, rebuffering = true, allocatedBytes = 0, capBytes = cap))
        assertTrue(BufferProfile.mayStart(10_000, rebuffering = true, allocatedBytes = 0, capBytes = cap))
        assertTrue("a full buffer starts whatever its length", BufferProfile.mayStart(1_000, rebuffering = true, allocatedBytes = cap, capBytes = cap))
        assertTrue(BufferProfile.keepLoading(119_999, 0, cap, loadingNow = false))
        assertTrue("between two minutes and the most, it carries on", BufferProfile.keepLoading(130_000, 0, cap, loadingNow = true))
        assertFalse("…or stays stopped", BufferProfile.keepLoading(130_000, 0, cap, loadingNow = false))
        assertFalse(BufferProfile.keepLoading(150_000, 0, cap, loadingNow = true))
        assertFalse("memory first", BufferProfile.keepLoading(1_000, cap, cap, loadingNow = true))
    }
}
