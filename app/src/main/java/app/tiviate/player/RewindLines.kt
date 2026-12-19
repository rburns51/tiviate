package app.tiviate.player

import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.accountKey
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Sedate TV, rewind across channels: what [RewindKeepPolicy] needs to know of each playlist's provider account. Its
 * connection limit (Xtream's max_connections, asked once per run of the app, only once a channel is kept) and the
 * connections recordings hold on it: one running, or about to start, comes before any kept channel. Read on the
 * player's thread without waiting: what isn't known yet counts as unknown.
 */
class RewindLines(
    private val db: TiviateDatabase,
    private val askLimit: suspend (playlistId: Long) -> Int?,
    private val scope: CoroutineScope,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var recordings: List<RecordingEntity> = emptyList()
    @Volatile private var accounts: Map<Long, String> = emptyMap()
    private val limits = ConcurrentHashMap<String, Int>()
    private val asked = ConcurrentHashMap.newKeySet<String>()

    init {
        scope.launch {
            db.recordings().observeActive().collect {
                accounts = db.playlists().all().associate { p: PlaylistEntity -> p.id to p.accountKey }
                recordings = it
            }
        }
    }

    fun line(playlistId: Long?): RewindKeepPolicy.Line {
        if (playlistId == null) return RewindKeepPolicy.Line(limit = null, elsewhere = 0)
        val account = accounts[playlistId] ?: "playlist:$playlistId"
        if (asked.add(account)) scope.launch {
            if (playlistId !in accounts) accounts = db.playlists().all().associate { p -> p.id to p.accountKey }
            askLimit(playlistId)?.takeIf { it > 0 }?.let { limits[accounts[playlistId] ?: account] = it }
        }
        return RewindKeepPolicy.Line(limits[account], recordingsOn(account, recordings, accounts, wallClock()))
    }

    companion object {
        /** A recording this close to its start already counts: its connection comes first. */
        const val RECORDING_LEAD_MS = 60_000L

        /** Recordings that hold (or are about to take) a connection on [account]. */
        fun recordingsOn(account: String, recordings: List<RecordingEntity>, accounts: Map<Long, String>, nowMs: Long): Int =
            recordings.count { r ->
                (accounts[r.playlistId] ?: "playlist:${r.playlistId}") == account && r.stopMs > nowMs &&
                    (r.status == RecordingStatus.RECORDING || (r.status == RecordingStatus.SCHEDULED && r.startMs - nowMs <= RECORDING_LEAD_MS))
            }
    }
}
