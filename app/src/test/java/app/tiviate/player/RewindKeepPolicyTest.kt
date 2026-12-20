package app.tiviate.player

import app.tiviate.player.RewindKeepPolicy.Config
import app.tiviate.player.RewindKeepPolicy.Line
import app.tiviate.player.RewindKeepPolicy.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV, rewind across channels: which channels left behind keep their rewind buffer, connected or frozen, and for how long. */
class RewindKeepPolicyTest {
    private var clock = 1_000_000L
    private val policy = RewindKeepPolicy { clock }
    private val two = Config(channels = 2, keepForMs = 5 * 60_000L)
    /** A line whose limit nobody knows and that nothing else uses. */
    private val open: (Long?) -> Line = { Line(limit = null, elsewhere = 0) }

    init {
        // Sedate TV (playback-fix): an unknown limit stays connected only on a line proven to carry two connections.
        policy.proveTwo(1); policy.proveTwo(2)
    }

    private fun leave(link: String, watchedMs: Long = 60_000, playlist: Long? = 1, current: Long? = 1, config: Config = two, line: (Long?) -> Line = open) =
        policy.leave(link, playlist, watchedMs, connected = true, config = config, current = current, line = line)

    @Test
    fun offByDefaultNothingIsKept() {
        val plan = leave("a", config = Config(channels = 0, keepForMs = 60_000))
        assertNull(plan.keep)
        assertTrue(policy.channels.isEmpty())
    }

    @Test
    fun aChannelWatchedLessThanFiveSecondsWhileZappingIsNeverKept() {
        assertNull(leave("a", watchedMs = 4_999).keep)
        assertEquals(Mode.LIVE, leave("b", watchedMs = 5_000).keep)
        assertEquals(listOf("b"), policy.channels.map { it.link })
    }

    @Test
    fun theOldestKeptChannelGoesFirstWhenThereAreTooMany() {
        leave("a"); clock += 1_000
        leave("b"); clock += 1_000
        val plan = leave("c")
        assertEquals(listOf("a"), plan.drop)
        assertEquals(listOf("b", "c"), policy.channels.map { it.link })
    }

    @Test
    fun aChannelIsDroppedOnceItsKeepTimeIsOver() {
        leave("a")
        clock += 5 * 60_000L - 1
        assertTrue(policy.review(two, current = 1, line = open, bytes = { 0 }, currentBytes = 0, capBytes = Long.MAX_VALUE).drop.isEmpty())
        clock += 1
        assertEquals(listOf("a"), policy.review(two, current = 1, line = open, bytes = { 0 }, currentBytes = 0, capBytes = Long.MAX_VALUE).drop)
        assertTrue(policy.channels.isEmpty())
    }

    @Test
    fun turningTheSettingDownDropsTheOldestKeptChannels() {
        leave("a"); clock += 1_000
        leave("b")
        val plan = policy.review(Config(channels = 1, keepForMs = two.keepForMs), current = 1, line = open, bytes = { 0 }, currentBytes = 0, capBytes = Long.MAX_VALUE)
        assertEquals(listOf("a"), plan.drop)
        assertEquals(listOf("b"), policy.channels.map { it.link })
    }

    @Test
    fun takingAChannelBackHandsItOverAndForgetsIt() {
        leave("a")
        assertEquals("a", policy.take("a")?.link)
        assertNull(policy.take("a"))
        assertTrue(policy.channels.isEmpty())
    }

    @Test
    fun aOneConnectionLineKeepsWhatWasBufferedWithoutStayingConnected() {
        val one: (Long?) -> Line = { Line(limit = 1, elsewhere = 0) }
        assertEquals("the viewer's new channel takes the only connection", Mode.FROZEN, leave("a", line = one).keep)
    }

    @Test
    fun aKnownLimitIsSharedWithTheViewersChannelAndTheOtherKeptOnes() {
        val three: (Long?) -> Line = { Line(limit = 3, elsewhere = 0) }
        val config = Config(channels = 3, keepForMs = 60_000)
        assertEquals(Mode.LIVE, leave("a", config = config, line = three).keep)
        assertEquals(Mode.LIVE, leave("b", config = config, line = three).keep)
        assertEquals("viewer + a + b fill three", Mode.FROZEN, leave("c", config = config, line = three).keep)
        // A channel from another playlist doesn't count against this line.
        assertEquals(Mode.LIVE, leave("d", playlist = 2, current = 1, config = config, line = three).keep)
    }

    @Test
    fun recordingsComeBeforeKeptChannels() {
        var recording = 0
        val two2: (Long?) -> Line = { Line(limit = 2, elsewhere = recording) }
        assertEquals(Mode.LIVE, leave("a", line = two2).keep)
        // A recording starts on the same line: the kept channel lets go of its connection, and keeps what it has.
        recording = 1
        val plan = policy.review(two, current = 1, line = two2, bytes = { 0 }, currentBytes = 0, capBytes = Long.MAX_VALUE)
        assertEquals(listOf("a"), plan.freeze)
        assertTrue(plan.drop.isEmpty())
        assertEquals(Mode.FROZEN, policy.channels.single().mode)
        // While it records, a new kept channel is frozen from the start.
        assertEquals(Mode.FROZEN, leave("b", line = two2).keep)
    }

    @Test
    fun anUnknownLimitWithARecordingRunningNeverAddsAConnection() {
        assertEquals(Mode.FROZEN, leave("a", line = { Line(limit = null, elsewhere = 1) }).keep)
    }

    @Test
    fun aRefusedConnectionFreezesTheLineAndItIsLeftAloneForAWhile() {
        leave("a"); leave("b", playlist = 2)
        // The viewer's new channel on playlist 1 was refused while "a" was connected.
        assertEquals(listOf("a"), policy.startFailed(1, httpCode = 403))
        assertEquals(Mode.FROZEN, policy.channels.first { it.link == "a" }.mode)
        assertEquals("another playlist is not touched", Mode.LIVE, policy.channels.first { it.link == "b" }.mode)
        assertTrue(policy.coolingDown(1))
        assertEquals("not tried again during the pause", Mode.FROZEN, leave("c").keep)
        // Sedate TV (playback-fix): the pause is the rest of the run, unless the line later carries two connections.
        clock += 12 * 60 * 60_000L
        assertTrue(policy.coolingDown(1))
        assertEquals(Mode.FROZEN, leave("d").keep)
        policy.proveTwo(1)
        assertFalse(policy.coolingDown(1))
        assertEquals(Mode.LIVE, leave("e").keep)
    }

    // --- Sedate TV (playback-fix): the viewer's new channel always wins ---

    @Test
    fun anUnknownLimitKeepsTheLeftChannelFrozenUntilTheLineHasCarriedTwoConnections() {
        val fresh = RewindKeepPolicy { clock }
        assertEquals(Mode.FROZEN, fresh.leave("a", 1, 60_000, connected = true, config = two, current = 1, line = open).keep)
        fresh.proveTwo(1) // two multi-view tiles played, or a recording ran next to live
        assertEquals(Mode.LIVE, fresh.leave("b", 1, 60_000, connected = true, config = two, current = 1, line = open).keep)
        assertEquals("another line is not proven by it", Mode.FROZEN, fresh.leave("c", 2, 60_000, connected = true, config = two, current = 2, line = open).keep)
    }

    @Test
    fun aLineThatStallsInsteadOfRefusingFreezesTheKeptChannelsForTheRestOfTheRun() {
        leave("a"); leave("b", playlist = 2)
        // The viewer's channel on playlist 1 shows no picture within a few seconds (the proxy stalls, it never says no).
        assertEquals(listOf("a"), policy.startStalled(1))
        assertEquals(Mode.FROZEN, policy.channels.first { it.link == "a" }.mode)
        assertEquals("another playlist is not touched", Mode.LIVE, policy.channels.first { it.link == "b" }.mode)
        clock += 24 * 60 * 60_000L
        assertEquals("one stall is enough: no second chance in this run", Mode.FROZEN, leave("c").keep)
        // Nothing connected on the line: a slow start is just slow, nothing to freeze.
        assertTrue(policy.startStalled(1).isEmpty())
        // Only proof of two connections lifts it.
        policy.proveTwo(1)
        assertEquals(Mode.LIVE, leave("d").keep)
    }

    @Test
    fun aKeptChannelThatStopsTakingItsStreamInIsFrozenNotReconnected() {
        leave("a")
        assertTrue(policy.stalled("a"))
        assertEquals(Mode.FROZEN, policy.channels.single().mode)
        assertFalse("already frozen", policy.stalled("a"))
    }

    @Test
    fun aFailedStartWithNothingKeptOnTheLineIsNotARefusal() {
        leave("b", playlist = 2)
        assertTrue(policy.startFailed(1, httpCode = 403).isEmpty())
        assertFalse(policy.coolingDown(1))
        // A link that is simply gone is not the provider refusing a connection.
        leave("a")
        assertTrue(policy.startFailed(1, httpCode = 404).isEmpty())
        assertFalse(policy.coolingDown(1))
    }

    @Test
    fun aKeptChannelPushedOffRightAfterTheViewersChannelStartedMeansOneConnection() {
        leave("a"); leave("b")
        clock += 10_000
        policy.started(1)
        clock += 3_000
        assertEquals("the other kept channel on the line lets go too", listOf("b"), policy.lost("a"))
        assertTrue(policy.coolingDown(1))
        assertTrue(policy.channels.all { it.mode == Mode.FROZEN })
    }

    @Test
    fun aKeptChannelThatDropsLongAfterwardsIsJustFrozen() {
        leave("a"); leave("b")
        clock += 2 * 60_000L
        assertTrue(policy.lost("a").isEmpty())
        assertFalse(policy.coolingDown(1))
        assertEquals(Mode.FROZEN, policy.channels.first { it.link == "a" }.mode)
        assertEquals(Mode.LIVE, policy.channels.first { it.link == "b" }.mode)
    }

    @Test
    fun aChannelLeftAfterItsBufferStoppedIsKeptFrozen() {
        assertEquals(Mode.FROZEN, policy.leave("a", 1, 60_000, connected = false, config = two, current = 1, line = open).keep)
    }

    @Test
    fun theDiskCapIsSharedAndTheOldestKeptChannelGoesFirst() {
        leave("a"); clock += 1_000
        leave("b")
        val sizes = mapOf("a" to 400L, "b" to 400L)
        // The viewer's own channel (300) plus both kept (800) is over 1000: the oldest goes, the rest fits.
        val plan = policy.review(two, current = 1, line = open, bytes = { sizes.getValue(it) }, currentBytes = 300, capBytes = 1_000)
        assertEquals(listOf("a"), plan.drop)
        assertEquals(listOf("b"), policy.channels.map { it.link })
        // Still over with only the viewer's channel and "b": "b" goes too; the viewer's own channel is never dropped here.
        assertEquals(listOf("b"), policy.review(two, current = 1, line = open, bytes = { sizes.getValue(it) }, currentBytes = 700, capBytes = 1_000).drop)
    }

    @Test
    fun clearForgetsEverything() {
        leave("a"); leave("b")
        assertEquals(setOf("a", "b"), policy.clear().toSet())
        assertTrue(policy.channels.isEmpty())
    }

    @Test
    fun theKeepForChoicesRunFromThirtySecondsToFifteenMinutes() {
        assertEquals(30, RewindKeepPolicy.KEEP_FOR_SECONDS.first())
        assertEquals(15 * 60, RewindKeepPolicy.KEEP_FOR_SECONDS.last())
        assertEquals(RewindKeepPolicy.KEEP_FOR_SECONDS.sorted(), RewindKeepPolicy.KEEP_FOR_SECONDS)
        assertEquals(listOf(0, 1, 2, 3), RewindKeepPolicy.CHANNEL_CHOICES)
    }
}
