package app.tiviate.data.record

import java.util.concurrent.ConcurrentHashMap

/**
 * Sedate TV (dvr-connection): the provider connections running recordings hold, so the player can tell the viewer
 * plainly when changing channel would need one the account doesn't have, instead of knocking the recording off
 * (many providers drop the older connection when a new one opens).
 *
 * The limit is the account's own (Xtream max_connections), asked when the recording starts; an unknown limit never
 * blocks. Recordings of one link share one connection ([app.tiviate.player.StreamShare]).
 */
object RecordingConnections {
    data class Held(val playlistId: Long, val url: String, val limit: Int?)

    private val held = ConcurrentHashMap<Long, Held>()

    fun hold(recordingId: Long, playlistId: Long, url: String, limit: Int?) { held[recordingId] = Held(playlistId, url, limit) }

    fun release(recordingId: Long) { held.remove(recordingId) }

    /** Sedate TV (playback-fix): a recording holds a connection of [playlistId] now. */
    fun onPlaylist(playlistId: Long): Boolean = held.values.any { it.playlistId == playlistId }

    /** Some recording holds a connection now. */
    fun any(): Boolean = held.isNotEmpty()

    /** True when playing [url] of [playlistId] needs a connection the recordings leave none of. See [blocks]. */
    fun blocks(playlistId: Long, url: String, joinable: Boolean): Boolean = blocks(held.values, playlistId, url, joinable)

    /**
     * [joinable]: playing [url] would read a recording's own connection (Rewind is on and that link is open), so it
     * needs none of its own.
     */
    internal fun blocks(held: Collection<Held>, playlistId: Long, url: String, joinable: Boolean): Boolean {
        val mine = held.filter { it.playlistId == playlistId }
        val limit = mine.mapNotNull { it.limit }.filter { it > 0 }.minOrNull() ?: return false
        if (joinable && mine.any { it.url == url }) return false
        return mine.map { it.url }.distinct().size >= limit
    }

    /** The one plain sentence the viewer is told. */
    fun message(limit: Int?): String =
        if (limit == 1) "Your provider allows one connection, and a recording is using it."
        else "Your provider's connections are all in use by recordings."

    /** The smallest known limit of [playlistId]'s recordings. */
    fun limit(playlistId: Long): Int? = held.values.filter { it.playlistId == playlistId }.mapNotNull { it.limit }.filter { it > 0 }.minOrNull()
}
