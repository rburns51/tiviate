package app.tiviate.data

import androidx.sqlite.db.SimpleSQLiteQuery
import app.tiviate.core.match.GameMatcher
import app.tiviate.core.match.QualityTag
import app.tiviate.core.match.Seen
import app.tiviate.core.match.SportsDetector
import app.tiviate.core.match.SportsGames
import app.tiviate.core.sports.EspnDays
import app.tiviate.core.sports.EspnJson
import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.League
import app.tiviate.core.sports.Leagues
import app.tiviate.core.sports.Side
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.chunkedIn
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Where ESPN's public scoreboards live (tests point them at a local server). */
object SportsEndpoints {
    @Volatile var espn = "https://site.api.espn.com/apis/site/v2/sports"
    @Volatile var cricket = "https://site.web.api.espn.com/apis/site/v2/sports/cricket/scorepanel"
}

/** The board's day tabs. */
enum class SportsDay(val offset: Int, override val english: String) : Labelled {
    YESTERDAY(-1, "Yesterday"), TODAY(0, "Today"), TOMORROW(1, "Tomorrow"),
}

/** A channel for a game, SHOWING IT ([Seen.SURE]) or MAYBE, and the guide programme that says so (none for a channel's own name). */
data class GameChannel(val channel: ChannelEntity, val seen: Seen, val programme: ProgrammeEntity?)

/**
 * A card: [channels] best first (at most 12), [followed] the ids of its sides the viewer follows, [dayMs] a time on its
 * local day (a game with no set time is on its US-Eastern date).
 */
data class BoardGame(val game: Game, val league: League, val channels: List<GameChannel>, val followed: Set<String>, val dayMs: Long)

/**
 * One day: My teams (their games from yesterday to tomorrow), then a row per picked league with games, live leagues
 * first. [failed]: a league's day couldn't be updated and shows its last games; [seenProgrammes]: guide programmes
 * shown as SHOWING IT, which the guide's own rows leave out.
 */
data class SportsBoard(val mine: List<BoardGame>, val leagues: List<Pair<League, List<BoardGame>>>, val failed: Boolean, val seenProgrammes: Set<Long>)

data class FollowedTeam(val league: String, val teamId: String, val name: String) {
    /** As [AppSettings.sportsTeams] keeps it. */
    val stored: String get() = listOf(league, teamId, name).joinToString("\u001F")
}

/**
 * Scores and fixtures of the viewer's leagues from ESPN's public scoreboards, matched to the playlist's channels.
 * Off by default: until Settings → Sports turns it on nothing at all is sent. Asked only while Sports is on screen
 * (the screen calls [board]); answers stay in memory, per league and US-Eastern day, until stale (see [ttl]).
 */
class SportsScores(
    private val db: TiviateDatabase,
    http: OkHttpClient,
    private val settings: SettingsStore,
    private val guideVersion: suspend () -> Long,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> TimeZone = TimeZone::getDefault,
    private val country: () -> String = { Locale.getDefault().country },
) {
    // An unreachable ESPN must not keep Sports on "Loading…" for long.
    private val http = http.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()

    private class Fetched(val atMs: Long, val games: List<Game>, val ok: Boolean)
    private class Matched(val atMs: Long, val channels: List<GameChannel>)

    /** By "league|yyyyMMdd". */
    private val fetched = ConcurrentHashMap<String, Fetched>()
    /** By "gameId|state", for [matchedFor] (playlist, guide version). */
    private val matched = HashMap<String, Matched>()
    private var matchedFor: Triple<Long, Long, Boolean>? = null
    // One board at a time, so two refreshes never ask for the same days.
    private val lock = Mutex()

    /** The board for [day], or null while scores are off (then nothing is asked). Without [playlistId] no channels are looked up. */
    suspend fun board(playlistId: Long?, day: SportsDay): SportsBoard? = withContext(Dispatchers.IO) {
        val s = settings.settings.first()
        if (!s.sportsScores) return@withContext null
        lock.withLock { build(s, playlistId, day) }
    }

    /** A game's page (hold OK → Game details, an imd-tv idea): ESPN's summary, asked only now; null while scores are off or when it can't be had. */
    suspend fun details(game: Game): GameDetails? = withContext(Dispatchers.IO) {
        if (!settings.settings.first().sportsScores || game.league == Leagues.CRICKET_INTL) return@withContext null
        runCatching {
            http.newCall(Request.Builder().url("${SportsEndpoints.espn}/${game.league}/summary?event=${game.id}").build()).execute().use { r ->
                check(r.isSuccessful) { "HTTP ${r.code}" }
                GameDetails.parse(r.body.string())
            }
        }.getOrNull()
    }

    /** Follows [side] of [game] in every competition of its family ([Leagues.family]), or stops; true when it is now followed. */
    suspend fun toggleFollow(game: Game, side: Side): Boolean {
        val id = side.id ?: return false
        val family = Leagues.family(game.league)
        var following = false
        settings.update { s ->
            val same = followed(s).filter { Leagues.family(it.league) == family && it.teamId == id }.mapTo(HashSet()) { it.stored }
            following = same.isEmpty()
            s.copy(sportsTeams = if (following) s.sportsTeams + FollowedTeam(game.league, id, side.name).stored else s.sportsTeams - same)
        }
        return following
    }

    private suspend fun build(s: AppSettings, playlistId: Long?, day: SportsDay): SportsBoard {
        val now = clock()
        val tz = zone()
        val picked = leagues(s, country()).let { ids -> Leagues.ALL.filter { it.id in ids } }
        val follows = followed(s)
        fun midnight(days: Int) = Calendar.getInstance(tz).run {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_MONTH, days)
            timeInMillis
        }
        val dayDates = EspnDays.covering(midnight(day.offset), midnight(day.offset + 1))
        val allDates = EspnDays.covering(midnight(-1), midnight(2)) // My teams: yesterday to tomorrow
        val followLeagues = followLeagues(follows)
        val failed = refresh((picked.flatMap { l -> dayDates.map { "${l.id}|$it" } } + followLeagues.flatMap { l -> allDates.map { "$l|$it" } }).distinct(), now)

        val local = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = tz }
        val days = SportsDay.entries.associateWith { local.format(Date(midnight(it.offset))) }
        // A game with no set time, or a tournament, is dated midnight in New York: its day is that date wherever the viewer is.
        fun dayOf(g: Game) = if (g.timeValid && !g.allDay) local.format(Date(g.startMs)) else EspnDays.covering(g.startMs, g.startMs + 1).first()
        fun on(g: Game, d: SportsDay) = dayOf(g) == days[d] || (d == SportsDay.TODAY && g.state == GameState.LIVE)
        // A Test or a race weekend comes back for every date it spans: once, as last told.
        fun games(league: String, dates: List<String>) =
            dates.mapNotNull { fetched["$league|$it"] }.sortedByDescending { it.atMs }.flatMap { it.games }.distinctBy { it.id }

        val followedIds = follows.mapTo(HashSet()) { Leagues.family(it.league) to it.teamId }
        fun followedIn(g: Game) = listOfNotNull(g.home?.id, g.away?.id).filterTo(LinkedHashSet()) { (Leagues.family(g.league) to it) in followedIds }
        val mine = if (follows.isEmpty()) emptyList() else (picked.map { it.id } + followLeagues).distinct()
            .flatMap { games(it, allDates) }.distinctBy { it.id }
            .filter { g -> followedIn(g).isNotEmpty() && SportsDay.entries.any { on(g, it) } }
            .sortedWith(ORDER)
        val rows = picked.mapNotNull { l -> games(l.id, dayDates).filter { on(it, day) }.sortedWith(ORDER).takeIf { it.isNotEmpty() }?.let { l to it } }
            .sortedBy { (_, games) -> games.none { it.state == GameState.LIVE } }

        val toMatch = (mine + rows.flatMap { it.second }).distinctBy { it.id }.filter { matchable(it, now) }
        val channels = playlistId?.let { match(it, toMatch, now, s.sportsBestQuality) }.orEmpty()
        fun card(g: Game) = BoardGame(g, league(g), channels[g.id].orEmpty(), followedIn(g), local.parse(dayOf(g))!!.time + 12 * HOUR)
        return SportsBoard(
            mine = mine.map(::card),
            leagues = rows.map { (l, games) -> l to games.map(::card) },
            failed = failed,
            seenProgrammes = channels.values.flatten().filter { it.seen == Seen.SURE }.mapNotNullTo(HashSet()) { it.programme?.id },
        )
    }

    /** Asks for the stale ones of [keys] ("league|yyyyMMdd"), 4 at a time. True when one of [keys] couldn't be updated. */
    private suspend fun refresh(keys: List<String>, now: Long): Boolean {
        val today = EspnDays.covering(now, now + 1).first()
        val stale = keys.filter { k -> fetched[k].let { it == null || now - it.atMs >= ttl(it, k.substringAfter('|'), today, now) } }
        for (batch in stale.chunked(4)) {
            val results = coroutineScope { batch.map { k -> async { k to runCatching { fetch(k, now) } } }.awaitAll() }
            for ((k, r) in results) fetched[k] = Fetched(now, r.getOrNull() ?: fetched[k]?.games.orEmpty(), r.isSuccess)
            // Unreachable (offline, blocked): the rest would each wait for their timeout too.
            if (results.any { it.second.exceptionOrNull() is IOException }) break
        }
        return keys.any { fetched[it]?.ok != true }
    }

    /**
     * A league's day is asked again after a minute when its last request failed or a game is on (or about to start),
     * after 6 hours once past, else after 15 minutes. A tournament on all week has nothing to update by the minute.
     */
    private fun ttl(f: Fetched, date: String, today: String, now: Long): Long = when {
        !f.ok -> MIN
        f.games.any { (it.state == GameState.LIVE && !it.allDay) || (it.state == GameState.PRE && it.timeValid && it.startMs - now <= 15 * MIN) } -> MIN
        date < today -> 6 * HOUR
        else -> 15 * MIN
    }

    private fun fetch(key: String, now: Long): List<Game> {
        val league = key.substringBefore('|')
        val date = key.substringAfter('|')
        val panel = league == Leagues.CRICKET_INTL
        // limit=1000 cuts a college football day to 25 games; 300 keeps them all.
        val url = if (panel) "${SportsEndpoints.cricket}?dates=$date"
            else "${SportsEndpoints.espn}/$league/scoreboard?dates=$date&limit=300${Leagues.byId(league)?.query.orEmpty()}"
        return http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            EspnJson.games(r.body.source(), league, now, if (panel) Leagues.CRICKET_CLASSES else null)
        }
    }

    /** The channels for each of [games] (by id): kept 10 minutes per game and state, while the playlist, guide and order stay the same. */
    private suspend fun match(playlistId: Long, games: List<Game>, now: Long, bestQuality: Boolean): Map<String, List<GameChannel>> {
        val version = guideVersion()
        if (matchedFor != Triple(playlistId, version, bestQuality)) {
            matched.clear()
            matchedFor = Triple(playlistId, version, bestQuality)
        }
        matched.values.removeAll { now - it.atMs >= 10 * MIN }
        val todo = games.filter { "${it.id}|${it.state}" !in matched }
        if (todo.isNotEmpty()) {
            val found = channelsFor(playlistId, todo, now, bestQuality)
            for (g in todo) matched["${g.id}|${g.state}"] = Matched(now, found[g.id].orEmpty())
        }
        return games.associate { it.id to matched.getValue("${it.id}|${it.state}").channels }
    }

    /**
     * The guide, providers' event channels and the feed's networks, merged: one entry per guide channel, SHOWING IT first
     * ([bestQuality]: then 4K before FHD, HD and SD, so the best copy of a guide channel is the one kept), at most 12.
     */
    private suspend fun channelsFor(playlistId: Long, games: List<Game>, now: Long, bestQuality: Boolean): Map<String, List<GameChannel>> {
        val found = HashMap<String, MutableList<GameChannel>>()
        fun add(g: Game, c: ChannelEntity, seen: Seen, p: ProgrammeEntity? = null) {
            found.getOrPut(g.id) { ArrayList() } += GameChannel(c, seen, p)
        }

        // The guide: what is on now for live games; for later ones (a query per half-hour of kick-off) what starts around it.
        val hits = ArrayList<Triple<Game, ProgrammeEntity, Seen>>()
        // Programmes that carry the game's own ESPN id ("s:20~l:28~e:401873139"): exact, before any guess by names.
        val exact = HashSet<Long>()
        val slots = HashSet<Triple<String, Long, Long>>()
        val (live, later) = games.partition { it.state == GameState.LIVE }
        for (group in listOf(live).filter { it.isNotEmpty() } + later.groupBy { it.startMs / (30 * MIN) }.values) {
            val onNow = group.first().state == GameState.LIVE
            val from = if (onNow) now - 12 * HOUR else group.minOf { it.startMs } - 120 * MIN
            val to = if (onNow) now else group.maxOf { it.startMs + league(it).lateMin * MIN }
            val until = if (onNow) now else group.minOf { it.startMs } + 20 * MIN
            val ids = group.filter { g -> g.id.isNotEmpty() && g.id.all(Char::isDigit) }.associateBy { it.id }
            val byId = ids.keys.chunked(400).flatMap { db.epg().programmesRaw(byEventId(playlistId, from, to, until, it)) }.distinctBy { it.id }
            for (p in byId) {
                val g = ids[SportsGames.espnId(p.eventUid)] ?: continue
                exact += p.id
                hits += Triple(g, p, Seen.SURE)
                // Now the game's real slot is known: the same game under other names there is SURE too ("NFL Football" on the
                // local stations, "New England Patriots at Kansas City Chiefs").
                if (!slots.add(Triple(g.id, p.startMs, p.stopMs))) continue
                val show = p.show()
                db.epg().programmesRaw(guide(playlistId, p.startMs - 120 * MIN, p.stopMs, p.startMs, MATCHUPS))
                    .filter { o -> o.id != p.id && SportsGames.sameGame(o.show(), show) }
                    .forEach { o -> hits += Triple(g, o, Seen.SURE) }
            }
            val terms = group.flatMap { GameMatcher.terms(it, league(it)) }.distinct()
            // 400 terms (800 arguments) stay under SQLite's 999 on Fire OS 7.
            val rows = terms.chunked(400).flatMap { db.epg().programmesRaw(guide(playlistId, from, to, until, it)) }.distinctBy { it.id }
            for (p in rows) for (g in group) {
                val fits = onNow || (p.startMs in g.startMs - 120 * MIN..g.startMs + league(g).lateMin * MIN && p.stopMs > g.startMs + 20 * MIN)
                if (fits) GameMatcher.programme(g, league(g), p.title, p.subtitle)?.let { hits += Triple(g, p, it) }
            }
        }
        val byRef = chunkedIn(hits.map { it.second.epgRef }.distinct()) { db.channels().byEpgRefs(playlistId, it) }.groupBy { it.epgRef }
        for ((g, p, seen) in hits) byRef[p.epgRef].orEmpty().forEach { add(g, it, seen, p) }

        // Providers' event channels named after the game ("NFL 05: Saints @ Bengals"): live, or starting within 6 hours.
        for (g in games) {
            if (g.state != GameState.LIVE && g.startMs - now > 6 * HOUR) continue
            for (side in listOfNotNull(g.home, g.away)) {
                // A college team's shortest name is its mascot ("Bulldogs"), which other schools share: its own name instead.
                val pool = if (league(g).guesses) side.names else listOf(side.short)
                val fts = pool.filter { n -> n.count(Char::isLetter) >= 3 }.minByOrNull { it.length }?.let(ChannelRepository::ftsQuery) ?: continue
                db.channels().search(playlistId, fts, limit = 50).filter { GameMatcher.channelNamesGame(g, it.name) }.forEach { add(g, it, Seen.SURE) }
            }
        }

        // The feed's networks: their own channels are a guess, left out when their guide has another game then (CBS and FOX are regional).
        val byNetwork = HashMap<String, List<ChannelEntity>>()
        for (g in games) for (network in g.networks) {
            val candidates = byNetwork.getOrPut(network) {
                GameMatcher.networkTerms(network).mapNotNull(ChannelRepository::ftsQuery).distinct()
                    .flatMap { db.channels().searchShortest(playlistId, it) }.distinctBy { it.id }
                    .filter { GameMatcher.network(network, it.name) }
            }
            if (candidates.isEmpty()) continue
            val confirmed = hits.filter { it.first.id == g.id && it.third == Seen.SURE }.mapTo(HashSet()) { it.second.id }
            val at = if (g.state == GameState.LIVE) now else g.startMs + 20 * MIN
            val onAt = chunkedIn(candidates.mapNotNull { it.epgRef }.distinct()) { db.epg().programmesFor(it, at, at + 1) }.associateBy { it.epgRef }
            for (c in candidates) {
                val p = c.epgRef?.let(onAt::get)
                val another = p != null && p.id !in confirmed && (SportsDetector.isMatchup(p.title, sportsChannel = false) || p.subtitle?.let { SportsDetector.isMatchup(it, sportsChannel = false) } == true) &&
                    GameMatcher.programme(g, league(g), p.title, p.subtitle) == null
                if (!another) add(g, c, Seen.MAYBE)
            }
        }

        val favorites = db.favorites().observeKeys(playlistId).first().toSet()
        return found.mapValues { (_, list) ->
            list.sortedWith(
                compareBy({ it.seen != Seen.SURE }, { it.programme?.id !in exact }, { if (bestQuality) -QualityTag.rank(it.channel.name) else 0 }, { it.channel.stableKey !in favorites }, { it.channel.sortIndex }),
            )
                .distinctBy { it.channel.epgRef ?: "#${it.channel.id}" }.take(12)
        }
    }

    /** Programmes on the playlist's visible channels that start in [[from], [to]], are still on at [until] and carry one of the ESPN [ids]. */
    private fun byEventId(playlistId: Long, from: Long, to: Long, until: Long, ids: List<String>) = SimpleSQLiteQuery(
        """SELECT p.* FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
           WHERE p.startMs >= ? AND p.startMs <= ? AND p.stopMs > ?
             AND p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = ? AND ${ChannelQuery.VISIBLE})
             AND p.eventUid IS NOT NULL AND (${ids.joinToString(" OR ") { "p.eventUid LIKE ?" }})""",
        (listOf<Any>(from, to, until, playlistId) + ids.map { "%e:$it" }).toTypedArray(),
    )

    /** Programmes on the playlist's visible channels that start in [[from], [to]], are still on at [until] and name one of [terms]. */
    private fun guide(playlistId: Long, from: Long, to: Long, until: Long, terms: List<String>) = SimpleSQLiteQuery(
        """SELECT p.* FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
           WHERE p.startMs >= ? AND p.startMs <= ? AND p.stopMs > ?
             AND p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = ? AND ${ChannelQuery.VISIBLE})
             AND (${terms.joinToString(" OR ") { "p.title LIKE ? OR p.subtitle LIKE ?" }})""",
        (listOf<Any>(from, to, until, playlistId) + terms.flatMap { listOf(it, it) }).toTypedArray(),
    )

    companion object {
        private const val SEP = "\u001F"
        private const val MIN = 60_000L
        private const val HOUR = 3_600_000L
        /** A title or sub-title with two sides, whatever their names ([SportsGames.sameGame] decides). */
        private val MATCHUPS = listOf("% at %", "% v %", "% v. %", "% vs %", "% vs. %", "% @ %")
        /** Live, then coming up, then finished; each by start. */
        private val ORDER = compareBy<Game>({ if (it.state == GameState.LIVE) 0 else if (it.state == GameState.PRE) 1 else 2 }, { it.startMs })

        fun followed(s: AppSettings): List<FollowedTeam> = s.sportsTeams.mapNotNull { e ->
            e.split(SEP).takeIf { it.size == 3 }?.let { (league, id, name) -> FollowedTeam(league, id, name) }
        }.sortedBy { it.name }

        fun leagues(s: AppSettings, country: String): Set<String> = s.sportsLeagues ?: Leagues.defaults(country)

        private fun league(g: Game) = Leagues.byId(g.league)!!

        /** Live, or later within 48 hours (the Tomorrow tab reaches that far); never by a made-up time ("TBD"). */
        private fun matchable(g: Game, now: Long) = g.timeValid && (g.state == GameState.LIVE || (g.state == GameState.PRE && g.startMs - now <= 48 * HOUR))

        /**
         * A club is fetched in its league, its country's cups and Europe (ESPN keeps its id in all of them); another team in its league.
         * shortcut: a club followed from a European game is fetched in Europe (and the leagues picked) only, as its own league isn't
         * known; keep the club's home league with the follow if viewers miss its league games.
         */
        private fun followLeagues(follows: List<FollowedTeam>): List<String> = follows.flatMap { f ->
            val country = f.league.substringAfter('/').substringBefore('.')
            listOf(f.league) + if (Leagues.family(f.league) != "soccer") emptyList() else Leagues.ALL.map { it.id }.filter { id ->
                id.startsWith("soccer/uefa.") || (id.startsWith("soccer/$country.") && !id.last().isDigit())
            }
        }.distinct().filter { Leagues.byId(it) != null }
    }
}
