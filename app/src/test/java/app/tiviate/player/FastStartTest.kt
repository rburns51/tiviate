package app.tiviate.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate live-speed (item 1): live channels start on 0.5 s of media, and a line that pauses soon after starting backs off. */
class FastStartTest {
    private val line = "http://provider.example:8080"

    @Test
    fun aLineStartsAtHalfASecondAndStepsUpAfterEachEarlyPause() {
        val policy = FastStartPolicy()
        assertEquals(500, policy.startMs(line, presetStartMs = 1_500))
        assertEquals(FastStartPolicy.Change(line, 500, 1_000), policy.onRebuffer(line, sincePlayingMs = 4_000))
        assertEquals(1_000, policy.startMs(line, 1_500))
        assertEquals(1_500, policy.onRebuffer(line, 9_999)?.toMs)
        assertEquals(2_500, policy.onRebuffer(line, 100)?.toMs)
        assertNull("2.5 s is the top step", policy.onRebuffer(line, 100))
        assertEquals(2_500, policy.startMs(line, 1_500))
    }

    @Test
    fun aPauseAfterTheWindowSaysNothingAboutTheStart() {
        val policy = FastStartPolicy()
        assertNull(policy.onRebuffer(line, sincePlayingMs = 10_000))
        assertNull(policy.onRebuffer(line, sincePlayingMs = 60_000))
        assertEquals(500, policy.startMs(line, 1_500))
    }

    @Test
    fun cleanStartsInARowBringALineBackDownOneStepAtATime() {
        val policy = FastStartPolicy()
        policy.onRebuffer(line, 1_000)
        policy.onRebuffer(line, 1_000) // now 1.5 s
        assertNull(policy.onCleanStart(line))
        assertNull(policy.onCleanStart(line))
        assertEquals(FastStartPolicy.Change(line, 1_500, 1_000), policy.onCleanStart(line))
        // An early pause in between starts the count again.
        policy.onCleanStart(line); policy.onCleanStart(line)
        policy.onRebuffer(line, 1_000) // back to 1.5 s
        policy.onCleanStart(line); policy.onCleanStart(line)
        assertEquals(1_500, policy.startMs(line, 1_500))
        policy.onCleanStart(line)
        assertEquals(1_000, policy.startMs(line, 1_500))
        repeat(3) { policy.onCleanStart(line) }
        assertEquals(500, policy.startMs(line, 1_500))
        repeat(6) { assertNull("never below the first step", policy.onCleanStart(line)) }
    }

    @Test
    fun eachLineIsRememberedOnItsOwn() {
        val policy = FastStartPolicy()
        policy.onRebuffer(line, 1_000)
        assertEquals(1_000, policy.startMs(line, 1_500))
        assertEquals(500, policy.startMs("https://other.example", 1_500))
    }

    @Test
    fun aBufferSetForWeakConnectionsKeepsItsOwnStart() {
        val policy = FastStartPolicy()
        assertEquals(500, policy.startMs(line, presetStartMs = 750)) // Small
        assertEquals(500, policy.startMs(line, presetStartMs = 1_500)) // Medium, the default
        assertNull(policy.startMs(line, presetStartMs = 2_500)) // Large
        assertNull(policy.startMs(line, presetStartMs = 4_000)) // Very large
        assertNull("no line (a local file)", policy.startMs(null, 1_500))
    }

    @Test
    fun theLineIsTheLinksSchemeHostAndPort() {
        assertEquals("http://provider.example:8080", FastStartPolicy.lineOf("http://user:pass@Provider.Example:8080/live/u/p/1.ts?token=1"))
        assertEquals("https://cdn.example", FastStartPolicy.lineOf("https://cdn.example/index.m3u8"))
        assertNull(FastStartPolicy.lineOf("file:///data/live/live.m3u8"))
        assertNull(FastStartPolicy.lineOf("rtsp://camera.example/live"))
        assertNull(FastStartPolicy.lineOf("http://"))
    }

    @Test
    fun theTrackerCountsOnePauseOrOneCleanRunPerStart() {
        val policy = FastStartPolicy()
        val logged = ArrayList<Pair<FastStartPolicy.Change, Boolean>>()
        val tracker = FastStartTracker(policy) { c, raised -> logged += c to raised }
        tracker.begin(line)
        tracker.onRebuffering(500) // before it ever played: nothing to judge
        assertTrue(logged.isEmpty())
        tracker.onStarted(1_000)
        tracker.onStarted(2_000) // the first start counts
        tracker.onRebuffering(5_000)
        tracker.onRebuffering(6_000) // the same pause, asked again and again while it loads
        assertEquals(listOf(FastStartPolicy.Change(line, 500, 1_000) to true), logged)
        assertEquals(1_000, tracker.startMs(1_500))

        // Three clean starts bring it back down; each start is counted once.
        repeat(3) { i ->
            tracker.begin(line)
            tracker.onStarted(100_000L * (i + 1))
            tracker.tick(100_000L * (i + 1) + 5_000) // inside the window: not yet
            tracker.tick(100_000L * (i + 1) + 10_000)
            tracker.tick(100_000L * (i + 1) + 20_000)
        }
        assertEquals(FastStartPolicy.Change(line, 1_000, 500) to false, logged.last())
        assertEquals(2, logged.size)

        // A reconnect after the channel played (begin(null)) uses the setting's own start and judges nothing.
        tracker.begin(null)
        assertNull(tracker.startMs(1_500))
        tracker.onStarted(1); tracker.onRebuffering(2)
        assertEquals(2, logged.size)
    }

    @Test
    fun theStartRuleReadsLikeMedia3s() {
        assertFalse(FastStartRule.mayStart(bufferedUs = 400_000, speed = 1f, startMs = 500, targetLiveOffsetUs = C.TIME_UNSET))
        assertTrue(FastStartRule.mayStart(500_000, 1f, 500, C.TIME_UNSET))
        // At 1.05x the same media plays out a little shorter.
        assertFalse(FastStartRule.mayStart(510_000, 1.05f, 500, C.TIME_UNSET))
        // Never more than half the stream's own distance from live.
        assertTrue(FastStartRule.mayStart(400_000, 1f, 1_000, targetLiveOffsetUs = 800_000))
        assertTrue(FastStartRule.mayStart(0, 1f, 0, C.TIME_UNSET))
    }
}
