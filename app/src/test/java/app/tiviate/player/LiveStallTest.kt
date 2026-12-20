package app.tiviate.player

import app.tiviate.player.LiveStall.Action
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate live-speed (item 6): a live stall carries on from what it has, and reconnects only when nothing arrives. */
class LiveStallTest {
    private val limit = StallAllowance.LIVE_MS

    @Test
    fun whileBytesArriveItWaitsInsteadOfReconnecting() {
        val stall = LiveStall()
        for (t in 0L..44_000L step 1_000) {
            assertEquals("t=$t", Action.NONE, stall.onSample(t, buffering = true, noBytesForMs = 500, limitMs = limit, aheadMs = 0, resumeAtMs = 3_000, canResumeInPlace = false))
        }
        assertEquals("45 s in all: bytes that never become a picture", Action.RECONNECT_TOO_LONG, stall.onSample(45_000, true, 500, limit, 0, 3_000, false))
    }

    @Test
    fun noBytesForTheAllowanceReconnects() {
        val stall = LiveStall()
        assertEquals(Action.NONE, stall.onSample(0, true, noBytesForMs = 2_000, limitMs = limit, aheadMs = 0, resumeAtMs = 3_000, canResumeInPlace = true))
        assertEquals(Action.NONE, stall.onSample(17_000, true, 19_999, limit, 0, 3_000, true))
        assertEquals(Action.RECONNECT_NO_BYTES, stall.onSample(18_000, true, 20_000, limit, 0, 3_000, true))
        // Bytes that stopped while it still played from its buffer: as soon as it waits, it reconnects.
        assertEquals(Action.RECONNECT_NO_BYTES, LiveStall().onSample(0, true, 25_000, limit, 0, 3_000, false))
    }

    @Test
    fun aListThatHoldsEnoughCarriesOnFromTheSamePlaceOnce() {
        val stall = LiveStall()
        assertEquals(Action.NONE, stall.onSample(0, true, 0, limit, aheadMs = 5_000, resumeAtMs = 3_000, canResumeInPlace = true))
        assertEquals("not before 5 s", Action.NONE, stall.onSample(4_000, true, 0, limit, 5_000, 3_000, true))
        assertEquals(Action.RESUME_IN_PLACE, stall.onSample(5_000, true, 0, limit, 5_000, 3_000, true))
        assertEquals("once per pause", Action.NONE, stall.onSample(6_000, true, 0, limit, 5_000, 3_000, true))
        stall.onSample(7_000, buffering = false, 0, limit, 5_000, 3_000, true) // it played again
        stall.onSample(8_000, true, 0, limit, 5_000, 3_000, true)
        assertEquals("a new pause may try again", Action.RESUME_IN_PLACE, stall.onSample(13_000, true, 0, limit, 5_000, 3_000, true))
    }

    @Test
    fun itDoesNotCarryOnWithoutEnoughMediaOrOnAPlainStream() {
        val slow = LiveStall()
        slow.onSample(0, true, 0, limit, 0, 3_000, true)
        assertEquals("still filling up to the resume amount: just slow", Action.NONE, slow.onSample(6_000, true, 0, limit, aheadMs = 3_200, resumeAtMs = 3_000, canResumeInPlace = true))
        val ts = LiveStall()
        ts.onSample(0, true, 0, limit, 0, 3_000, false)
        assertEquals("plain MPEG-TS: a seek would open a new connection", Action.NONE, ts.onSample(6_000, true, 0, limit, 9_000, 3_000, canResumeInPlace = false))
    }
}
