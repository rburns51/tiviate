package app.tiviate.data

import app.tiviate.core.match.GuideFiller
import app.tiviate.core.match.GuideShow
import app.tiviate.core.match.ProgrammeKind
import app.tiviate.core.match.ProgrammeKinds
import app.tiviate.core.match.RadarRank
import app.tiviate.core.match.SportsDetector
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.chunkedIn
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Radar: programmes that started in the last half hour (newest first) and those starting in the next two hours, one row
 * for a show on many stations. [favorites]: the playlist's favourite channel keys, for "Favorites only" (Discussion 151).
 * [favoritesExtra]: the shows only the favourites' own query found, past the row limit; with the switch off they stay out,
 * so Radar is as before. [tiers]: each row's [RadarRank] tier; [carriers]: how many guide channels show it.
 */
data class RadarNow(
    val started: List<ProgrammeHit>, val soon: List<ProgrammeHit>,
    private val kinds: Map<Long, Set<ProgrammeKind>> = emptyMap(), private val favorites: Set<String> = emptySet(),
    private val favoritesExtra: Set<Long> = emptySet(),
    private val tiers: Map<Long, Int> = emptyMap(), private val carriers: Map<Long, Int> = emptyMap(),
) {
    /** Whether the playlist has favourites at all: with none, "Favorites only" says how to add some. */
    val hasFavorites: Boolean get() = favorites.isNotEmpty()

    /** How many guide channels show [hit]'s programme at that time. */
    fun carriers(hit: ProgrammeHit): Int = carriers[hit.programme.id] ?: 1

    /** [hit]'s [RadarRank] tier. */
    fun tier(hit: ProgrammeHit): Int = tiers[hit.programme.id] ?: RadarRank.LOW

    /**
     * Only [kind]'s programmes (null: all), on favourite channels when [favoritesOnly], at most [SHOWN] of each list: a kind
     * changes at once, without asking the database again. The [SHOWN] are the favourites' shows, then the best by
     * [RadarRank] and by how many channels show them; they keep the list's own order (newest first, then by start).
     */
    fun of(kind: ProgrammeKind?, favoritesOnly: Boolean = false): RadarNow {
        fun keep(list: List<ProgrammeHit>, started: Boolean): List<ProgrammeHit> {
            val all = list.filter {
                (if (favoritesOnly) it.channel.stableKey in favorites else it.programme.id !in favoritesExtra) &&
                    (kind == null || kind in kinds[it.programme.id].orEmpty())
            }
            if (all.size <= SHOWN) return all
            val chosen = all.sortedWith(
                compareBy<ProgrammeHit>(
                    { it.channel.stableKey !in favorites }, { tier(it) }, { -carriers(it) },
                    { if (started) -it.programme.startMs else it.programme.startMs },
                ),
            ).take(SHOWN).mapTo(HashSet()) { it.programme.id }
            return all.filter { it.programme.id in chosen }
        }
        return RadarNow(keep(started, true), keep(soon, false), kinds, favorites, favoritesExtra, tiers, carriers)
    }

    /** How many programmes [of] shows for [kind]. */
    fun count(kind: ProgrammeKind?, favoritesOnly: Boolean = false): Int = of(kind, favoritesOnly).let { it.started.size + it.soon.size }

    private companion object { const val SHOWN = 60 }
}

/**
 * GitHub #77 (selivanoff2009, an OTT Navigator idea): across the playlist's visible channels, from the viewer's own guide.
 * One row per show and start however many stations carry it, on the best placed of them (favourites first, then list
 * order); placeholders ("Signing Off", "Paid Programming", infomercials) left out.
 */
internal class RadarFinder(private val db: TiviateDatabase, private val clock: () -> Long, private val limit: Int = ROWS) {

    suspend fun find(playlistId: Long, kind: ProgrammeKind?): RadarNow = find(playlistId).of(kind)

    /** Every kind, each programme's kinds kept for [RadarNow.of]. */
    suspend fun find(playlistId: Long): RadarNow = withContext(Dispatchers.Default) {
        val now = clock()
        val favorites = db.favorites().observeKeys(playlistId).first().toSet()
        val all = programmes(playlistId, now, favoritesOnly = false)
        // A very long playlist could still fill the row limit before the end of the two hours: the favourites' shows are
        // asked for on their own then, so "Favorites only" still finds one starting late on a channel far down the list.
        val extra = if (all.size < limit || favorites.isEmpty()) emptyList()
        else all.mapTo(HashSet()) { it.id }.let { seen -> programmes(playlistId, now, favoritesOnly = true).filter { it.id !in seen } }
        val extraIds = extra.mapTo(HashSet()) { it.id }
        val rows = if (extra.isEmpty()) all else (all + extra).sortedBy { it.startMs }
        val order = compareBy<ChannelEntity>({ it.stableKey !in favorites }, { it.sortIndex })
        val byRef = chunkedIn(rows.map { it.epgRef }.distinct()) { db.channels().byEpgRefs(playlistId, it) }.groupBy { it.epgRef }
        val hits = rows.mapNotNull { p -> byRef[p.epgRef]?.minWithOrNull(order)?.let { ProgrammeHit(p, it) } }
            .distinctBy { it.programme.epgRef to it.programme.startMs } // one guide listed twice
        // The same show on many stations is one row (the description differs by quality labels, so the title and start).
        val shows = HashMap<Long, GuideShow>()
        val groups = hits.mapNotNull { h ->
            val show = h.programme.show().also { shows[h.programme.id] = it }
            if (GuideFiller.isFiller(show.title, show.description, byRef[show.epgRef].orEmpty().map { it.name }, show.categories)) null
            else RadarRank.key(show) to h
        }.groupBy({ it.first }, { it.second }).values
        val carriers = HashMap<Long, Int>()
        val extraRows = HashSet<Long>()
        val kept = groups.map { same ->
            same.minWith(compareBy(order) { it.channel }).also { h ->
                carriers[h.programme.id] = same.size
                // Off, the switch hides a row only when every station's copy came from the favourites' own query.
                if (same.all { it.programme.id in extraIds }) extraRows += h.programme.id
            }
        }.sortedBy { it.programme.startMs }
        val kinds = kept.associate { it.programme.id to ProgrammeKinds.of(shows.getValue(it.programme.id).categories, it.programme.episode != null) }
        val tiers = kept.associate { h ->
            val show = shows.getValue(h.programme.id)
            val verdict = SportsDetector.verdict(show.title, show.categories, show.isLive)
            val sport = verdict == SportsDetector.Verdict.YES ||
                (verdict == SportsDetector.Verdict.ON_SPORTS_CHANNEL && SportsDetector.isSportsChannel(h.channel.name, h.channel.groupName))
            h.programme.id to RadarRank.tier(show, sport, kinds.getValue(h.programme.id))
        }
        RadarNow(
            started = kept.filter { it.programme.startMs <= now }.sortedByDescending { it.programme.startMs },
            soon = kept.filter { it.programme.startMs > now },
            kinds = kinds,
            favorites = favorites,
            favoritesExtra = extraRows,
            tiers = tiers,
            carriers = carriers,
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
        /** About three times the busiest half hour and two hours measured on a 2,400 channel guide (4,641 rows). */
        const val ROWS = 12_000
        const val FAVORITE = " AND EXISTS (SELECT 1 FROM favorite f WHERE f.playlistId = c.playlistId AND f.stableKey = c.stableKey)"
    }
}
