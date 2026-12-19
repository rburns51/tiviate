package app.tiviate.player

import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate TV, rewind across channels: recordings hold their connections before any kept channel. */
class RewindLinesTest {
    private val now = 10_000_000L
    private fun recording(playlistId: Long, status: String, startMs: Long, stopMs: Long = now + 60 * 60_000L) =
        RecordingEntity(playlistId = playlistId, stableKey = "k", channelName = "c", title = "t", startMs = startMs, stopMs = stopMs, status = status)

    @Test
    fun runningAndImminentRecordingsOnTheSameAccountCount() {
        // Playlists 1 and 2 share one Xtream login; 3 is another account.
        val accounts = mapOf(1L to "a|u", 2L to "a|u", 3L to "b|u")
        val recordings = listOf(
            recording(1, RecordingStatus.RECORDING, now - 60_000),
            recording(2, RecordingStatus.SCHEDULED, now + 30_000), // in half a minute: already counts
            recording(2, RecordingStatus.SCHEDULED, now + 10 * 60_000), // later: not yet
            recording(3, RecordingStatus.RECORDING, now - 60_000),
            recording(1, RecordingStatus.RECORDING, now - 2 * 60 * 60_000L, stopMs = now - 1), // over
        )
        assertEquals(2, RewindLines.recordingsOn("a|u", recordings, accounts, now))
        assertEquals(1, RewindLines.recordingsOn("b|u", recordings, accounts, now))
        assertEquals(0, RewindLines.recordingsOn("playlist:9", recordings, accounts, now))
    }
}
