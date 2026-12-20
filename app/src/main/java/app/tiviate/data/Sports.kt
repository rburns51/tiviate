package app.tiviate.data

import app.tiviate.core.match.EventChannels
import app.tiviate.core.match.GuideFiller
import app.tiviate.core.match.GuideShow
import app.tiviate.core.match.Matchup
import app.tiviate.core.match.SportsDetector
import app.tiviate.core.match.SportsGames
import app.tiviate.core.xmltv.XmltvProgramme
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.chunkedIn
import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * A game (or other sport) in the guide and the channels showing it: favourites first, then list order, one per guide channel.
 * [title]: the card's one line ("Patriots at Chiefs" of "LIVE: NFL\nPatriots at Chiefs"). [tier]: [SportsGames]' rank.
 */
data class SportsGame(
    val programme: ProgrammeEntity, val channels: List<ChannelEntity>,
    val title: String = GuideFiller.clean(programme.title), val tier: Int = SportsGames.OTHER,
)

/**
 * Games on now, live games first and the most watched first among them, and those in the next 12 hours by start; and the
 * provider's event channels that carry a game in their name ([events], Reddit: flchamp89), in list order, without the
 * idle ones and those already on a game's card.
 */
data class SportsNow(val onNow: List<SportsGame>, val later: List<SportsGame>, val events: List<ChannelEntity> = emptyList())

/** A guide row as the pure rules in core read it. */
internal fun ProgrammeEntity.show() = GuideShow(
    id, epgRef, startMs, stopMs, title, subtitle, description, category?.split(XmltvProgramme.CATEGORY_SEPARATOR).orEmpty(), isNew, isLive, eventUid,
)

/**
 * Sports from the viewer's own guide (no account, key or online service), on the playlist's visible channels.
 * Kept for five minutes, or until a guide refresh swaps in new programmes.
 */
internal class SportsFinder(private val db: TiviateDatabase, private val clock: () -> Long, private val guideVersion: suspend () -> Long) {

    /** A game and until when it counts as on: its end, or half an hour later when a live game may run over. */
    private class Found(val playlistId: Long, val version: Long, val atMs: Long, val games: List<Pair<SportsGames.Game<ChannelEntity>, Long>>, val rows: Map<Long, ProgrammeEntity>)

    @Volatile private var cache: Found? = null

    // Callers are screens: the reading and sorting below would hold up the main thread on big lists.
    /** [teams]: the names of the viewer's followed teams, whose games come first. */
    suspend fun find(playlistId: Long, teams: List<String> = emptyList()): SportsNow = withContext(Dispatchers.Default) {
        val now = clock()
        val version = guideVersion()
        val found = cache?.takeIf { it.playlistId == playlistId && it.version == version && now - it.atMs < KEEP_MS }
            ?: load(playlistId, now, version).also { cache = it }
        val favorites = db.favorites().observeKeys(playlistId).first().toSet()
        val followed = { g: SportsGames.Game<ChannelEntity> -> SportsGames.follows(Matchup.of(g.shown.title, g.shown.subtitle), teams) }
        val favourite = { c: ChannelEntity -> c.stableKey in favorites }
        fun card(g: SportsGames.Game<ChannelEntity>) = SportsGame(found.rows.getValue(g.show.id), g.channels, g.title, g.tier)
        val onNow = SportsGames.rankOnNow(found.games.filter { (g, end) -> g.shows.any { it.startMs <= now } && end > now }.map { it.first }, followed, favourite).map(::card)
        val later = SportsGames.rankLater(found.games.map { it.first }.filter { g -> g.shows.none { it.startMs <= now } && g.show.startMs < now + WINDOW_MS }, followed, favourite).map(::card)
        SportsNow(onNow, later, events(playlistId, now, onNow.flatMapTo(HashSet()) { g -> g.channels.map { it.id } }))
    }

    /** The provider's event channels: not one whose guide says the event is over, nor one already on a game's card ([shown]). */
    private suspend fun events(playlistId: Long, now: Long, shown: Set<Long>): List<ChannelEntity> {
        val channels = db.channels().eventCandidates(playlistId)
            .filter { EventChannels.isEventGroup(it.groupName) && EventChannels.isEvent(it.name) && it.id !in shown }
        val names = channels.groupBy({ it.epgRef }, { it.name })
        val atNow = chunkedIn(channels.mapNotNull { it.epgRef }.distinct()) { db.epg().programmesFor(it, now, now + 1) }
            .filter { it.startMs <= now }.associateBy { it.epgRef }
        return channels.filter { c -> SportsGames.eventStays(c.epgRef?.let(atNow::get)?.show(), names[c.epgRef].orEmpty()) }.take(EVENTS)
    }

    private suspend fun load(playlistId: Long, now: Long, version: Long): Found {
        val from = now - WINDOW_MS
        val to = now + WINDOW_MS
        // Categories are told apart here: SQL can't fold accents ("Fútbol") or split a programme's several categories.
        val sportCategories = db.epg().categoriesBetween(playlistId, from, to, now - SportsGames.GRACE_MS)
            .filter { SportsDetector.mayBeSportCategory(it.split(SEP)) }
        // 900 categories and the query's 42 other arguments stay under SQLite's 999 (Fire OS 7).
        val rows = sportCategories.chunked(900).ifEmpty { listOf(emptyList()) }
            .flatMap { db.epg().programmesRaw(candidates(playlistId, it, from, to, now - SportsGames.GRACE_MS)) }
            .distinctBy { it.id }
        val favorites = db.favorites().observeKeys(playlistId).first().toSet()
        val order = compareBy<ChannelEntity>({ it.stableKey !in favorites }, { it.sortIndex })
        val byRef = chunkedIn(rows.map { it.epgRef }.distinct()) { db.channels().byEpgRefs(playlistId, it) }.groupBy { it.epgRef }
        val names = byRef.mapValues { (_, cs) -> cs.map { it.name } }
        // A title alone counts on sports channels only: each programme is read once, each channel's name once.
        val sportsChannel = HashMap<Long, Boolean>()
        val hits = rows.mapNotNull { p ->
            val show = p.show()
            if (GuideFiller.isFiller(p.title, p.description, names[p.epgRef].orEmpty(), show.categories)) return@mapNotNull null
            val verdict = SportsDetector.verdict(p.title, show.categories, p.isLive)
            if (verdict == SportsDetector.Verdict.NO) return@mapNotNull null
            byRef[p.epgRef].orEmpty()
                .filter { verdict == SportsDetector.Verdict.YES || sportsChannel.getOrPut(it.id) { SportsDetector.isSportsChannel(it.name, it.groupName) } }
                .sortedWith(order).takeIf { it.isNotEmpty() }?.let { show to it }
        }
        // Guides that mark nothing live: their games are not put under the studio shows of guides that do.
        val games = SportsGames.merge(hits, order, { it.epgRef.orEmpty() }, noLiveFlags = rows.none { it.isLive })
        return Found(playlistId, version, now, games.map { it to end(it, now, names) }, rows.associateBy { it.id })
    }

    /**
     * Until when [game] counts as on: its last programme's end; a live game that ends within the next few minutes (or
     * ended in the last half hour) stays half an hour more while its channel shows only a placeholder after it.
     */
    private suspend fun end(game: SportsGames.Game<ChannelEntity>, now: Long, names: Map<String?, List<String>>): Long {
        val stop = game.shows.maxOf { it.stopMs }
        if (game.tier != SportsGames.LIVE_GAME || stop > now + KEEP_MS || stop <= now - SportsGames.GRACE_MS) return stop
        return game.shows.filter { it.stopMs > now - SportsGames.GRACE_MS }.maxOf { s ->
            val next = db.epg().programmesFor(listOf(s.epgRef), s.stopMs, s.stopMs + SportsGames.GRACE_MS).firstOrNull { it.startMs >= s.stopMs }
            if (SportsGames.inGrace(s, next?.show(), names[s.epgRef].orEmpty(), s.stopMs)) s.stopMs + SportsGames.GRACE_MS else s.stopMs
        }
    }

    /**
     * Step 2: what starts in [from, to) on the playlist's visible channels and runs past [now], with one of the sport
     * [categories], or with a title that may be a game or name a league on a channel that may be a sports one.
     * SportsDetector decides, channel by channel: these words only narrow the rows down.
     */
    private fun candidates(playlistId: Long, categories: List<String>, from: Long, to: Long, now: Long) = SimpleSQLiteQuery(
        """SELECT p.* FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
           WHERE p.startMs >= ? AND p.startMs < ? AND p.stopMs > ?
             AND p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = ? AND ${ChannelQuery.VISIBLE})
             AND (p.category IN (${categories.joinToString { "?" }}) OR (
               p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = ? AND (${CHANNEL_LIKE.joinToString(" OR ") { "c.name LIKE ? OR c.groupName LIKE ?" }}))
               AND (${TITLE_LIKE.joinToString(" OR ") { "p.title LIKE ?" }})))
           ORDER BY p.startMs""",
        (listOf<Any>(from, to, now, playlistId) + categories + playlistId + CHANNEL_LIKE.flatMap { listOf("%$it%", "%$it%") } + TITLE_LIKE.map { "%$it%" })
            .toTypedArray(),
    )

    private companion object {
        const val WINDOW_MS = 12 * 3_600_000L
        const val KEEP_MS = 5 * 60_000L
        const val EVENTS = 100
        const val SEP = XmltvProgramme.CATEGORY_SEPARATOR
        /** In sports channels' names or groups ("Sky Sports", "ESPN2", "beIN"…). */
        val CHANNEL_LIKE = listOf("sport", "espn", "bein", "dazn", "tsn")
        /** In titles of games ("A v B", "A - B"…) or naming a league. */
        val TITLE_LIKE = listOf(
            " v ", " v. ", " vs ", " vs. ", " @ ", " at ", " x ", " - ", " – ", " / ",
            "nfl", "nba", "nhl", "mlb", "ufc", "f1", "formula 1", "motogp", "darts", "premier league", "laliga", "la liga",
            "serie a", "bundesliga", "ligue 1", "champions league", "ipl",
        )
    }
}
