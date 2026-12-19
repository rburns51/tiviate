package app.tiviate.data.record

import app.tiviate.data.record.RecordingConnections.Held
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV (dvr-connection): when a recording holds the account's only connection, the viewer is told. */
class RecordingConnectionsTest {
    private val news = "http://p.example/live/u/p/1.ts"
    private val sport = "http://p.example/live/u/p/2.ts"

    @Test
    fun anotherChannelOnAOneConnectionAccountWouldKnockTheRecordingOff() {
        val held = listOf(Held(1, news, 1))
        assertTrue(RecordingConnections.blocks(held, 1, sport, joinable = true))
        assertFalse("another account is free", RecordingConnections.blocks(held, 2, sport, joinable = true))
    }

    @Test
    fun theRecordedChannelItselfPlaysOnTheRecordingsConnectionWhenRewindIsOn() {
        val held = listOf(Held(1, news, 1))
        assertFalse(RecordingConnections.blocks(held, 1, news, joinable = true))
        assertTrue("without Rewind it would need a second connection", RecordingConnections.blocks(held, 1, news, joinable = false))
    }

    @Test
    fun anUnknownLimitNeverBlocksAndSpareConnectionsAreUsed() {
        assertFalse(RecordingConnections.blocks(listOf(Held(1, news, null)), 1, sport, joinable = true))
        assertFalse(RecordingConnections.blocks(listOf(Held(1, news, 2)), 1, sport, joinable = true))
        assertTrue(RecordingConnections.blocks(listOf(Held(1, news, 2), Held(1, sport, 2)), 1, "http://p.example/3.ts", joinable = true))
        assertFalse("two recordings of one link share its connection", RecordingConnections.blocks(listOf(Held(1, news, 2), Held(1, news, 2)), 1, sport, joinable = true))
    }

    @Test
    fun theSentenceIsPlain() {
        assertEquals("Your provider allows one connection, and a recording is using it.", RecordingConnections.message(1))
        assertEquals("Your provider's connections are all in use by recordings.", RecordingConnections.message(3))
    }
}
