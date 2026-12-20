package app.tiviate.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Sedate live-speed: the channel-change timing written to the event log. */
class ChannelTimingTest {
    @Test
    fun aRecentKeyIsTakenOnce() {
        ChannelTiming.keyPressed(nowMs = 10_000)
        assertEquals(10_000L, ChannelTiming.takeKey(10_800))
        assertNull("taken once", ChannelTiming.takeKey(10_900))
        ChannelTiming.keyPressed(nowMs = 20_000)
        assertNull("too old: it belongs to something else", ChannelTiming.takeKey(20_000 + ChannelTiming.KEY_MAX_AGE_MS + 1))
    }

    @Test
    fun aZapKeepsItsPressAcrossTheTuneThatFollows() {
        ChannelTiming.keyPressed(nowMs = 50_000) // the zap press
        ChannelTiming.keyPressed(nowMs = 50_250, keepIfWithinMs = 1_000) // its tune, 250 ms later
        assertEquals(50_000L, ChannelTiming.takeKey(50_300))
        ChannelTiming.keyPressed(nowMs = 60_000, keepIfWithinMs = 1_000) // OK in the list: no zap before it
        assertEquals(60_000L, ChannelTiming.takeKey(60_100))
    }

    @Test
    fun theLineSaysWhatWasMeasured() {
        assertEquals(
            "First picture 812 ms after the channel was started, 1062 ms after the key; video decoder kept; started on 0.5 s of media",
            ChannelTiming.describe(812, 1_062, picture = true, decoderKept = true, startMs = 500, live = true),
        )
        assertEquals(
            "First sound (no picture in this stream) 640 ms after the channel was started; started on the Buffer size setting's amount",
            ChannelTiming.describe(640, null, picture = false, decoderKept = true, startMs = null, live = true),
        )
        assertEquals("First picture 2000 ms after the channel was started; new video decoder", ChannelTiming.describe(2_000, null, true, false, null, live = false))
    }
}
