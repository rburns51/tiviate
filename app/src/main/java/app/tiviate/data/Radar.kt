package app.tiviate.data

import app.tiviate.core.match.ProgrammeKind
import app.tiviate.core.match.ProgrammeKinds
import app.tiviate.core.xmltv.XmltvProgramme
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.chunkedIn
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Radar: programmes that started in the last half hour (newest first) and those starting in the next two hours.
 * [favorites]: the playlist's favourite channel keys, for "Favorites only" (Discussion 151). [favoritesExtra]: the shows
 * only the favourites' own query found, past the row limit; with the switch off they stay out, so Radar is as before.
 */
data class RadarNow(
    val started: List<ProgrammeHit>, val soon: List<ProgrammeHit>,
    private val kinds: Map<Long, Set<ProgrammeKind>> = emptyMap(), private val favorites: Set<String> = emptySet(),
    private val favoritesExtra: Set<Long> = emptySet(),
) {
    /** Whether the playlist has favourites at all: with none, "Favorites only" says how to add some. */
    val hasFavorites: Boolean get() = favorites.isNotEmpty()

    /**
     * Only [kind]'s programmes (null: all), on favourite channels when [favoritesOnly], at most [SHOWN] of each list: a kind
     * changes at once, without asking the database again. The cap comes last, so a favourite far down a busy list stays.
     */
    fun of(kind: ProgrammeKind?, favoritesOnly: Boolean = false): RadarNow {
        fun keep(list: List<ProgrammeHit>) = list.filter {
            (if (favoritesOnly) it.channel.stableKey in favorites else it.programme.id !in favoritesExtra) &&
                (kind == null || kind in kinds[it.programme.id].orEmpty())
        }.take(SHOWN)
        return RadarNow(keep(started), keep(soon), kinds, favorites, favoritesExtra)
    }

    /** How many programmes [of] shows for [kind]. */
    fun count(kind: ProgrammeKind?, favoritesOnly: Boolean = false): Int = of(kind, favoritesOnly).let { it.started.size + it.soon.size }

    private companion object { const val SHOWN = 60 }
}

/**
 * GitHub #77 (selivanoff2009, an OTT Navigator idea): across the playlist's visible channels, from the viewer's own guide.
 * One channel per guide channel (favourites first, then list order).
 */
internal class RadarFinder(private val db: TiviateDatabase, private val clock: () -> Long, private val limit: Int = ROWS) {

    suspend fun find(playlistId: Long, kind: ProgrammeKind?): RadarNow = find(playlistId).of(kind)

    /** Every kind, each programme's kinds kept for [RadarNow.of]. */
    suspend fun find(playlistId: Long): RadarNow = withContext(Dispatchers.Default) {
        val now = clock()
        val favorites = db.favorites().observeKeys(playlistId).first().toSet()
        val all = programmes(playlistId, now, favoritesOnly = false)
        // A long playlist fills the row limit before the end of the two hours: the favourites' shows are asked for on their
        // own then, so "Favorites only" still finds one starting late on a channel far down the list.
        val extra = if (all.size < limit || favorites.isEmpty()) emptyList()
        else all.mapTo(HashSet()) { it.id }.let { seen -> programmes(playlistId, now, favoritesOnly = true).filter { it.id !in seen } }
        val rows = if (extra.isEmpty()) all else (all + extra).sortedBy { it.startMs }
        val kinds = rows.associate { it.id to ProgrammeKinds.of(it.category?.split(XmltvProgramme.CATEGORY_SEPARATOR).orEmpty(), it.episode != null) }
        val order = compareBy<ChannelEntity>({ it.stableKey !in favorites }, { it.sortIndex })
        val byRef = chunkedIn(rows.map { it.epgRef }.distinct()) { db.channels().byEpgRefs(playlistId, it) }.groupBy { it.epgRef }
        val hits = rows.mapNotNull { p -> byRef[p.epgRef]?.minWithOrNull(order)?.let { ProgrammeHit(p, it) } }
            .distinctBy { it.programme.epgRef to it.programme.startMs } // one guide listed twice
        RadarNow(
            started = hits.filter { it.programme.startMs <= now }.sortedByDescending { it.programme.startMs },
            soon = hits.filter { it.programme.startMs > now },
            kinds = kinds,
            favorites = favorites,
            favoritesExtra = extra.mapTo(HashSet()) { it.id },
        )
    }

    /** The visible channels' programmes in the Radar window, by start; [favoritesOnly]: the favourite channels' only. */
    private suspend fun programmes(playlistId: Long, now: Long, favoritesOnly: Boolean) = db.epg().programmesRaw(
        SimpleSQLiteQuery(
            """SELECT p.* FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
               WHERE p.startMs >= ? AND p.startMs < ? AND p.stopMs > ?
                 AND p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = ? AND ${ChannelQuery.VISIBLE}${if (favoritesOnly) FAVORITE else ""})
               ORDER BY p.startMs LIMIT $limit""",
            arrayOf<Any>(now - STARTED_MS, now + SOON_MS, now, playlistId),
        ),
    )

    private companion object {
        const val STARTED_MS = 30 * 60_000L
        const val SOON_MS = 2 * 3_600_000L
        const val ROWS = 4000
        const val FAVORITE = " AND EXISTS (SELECT 1 FROM favorite f WHERE f.playlistId = c.playlistId AND f.stableKey = c.stableKey)"
    }
}
