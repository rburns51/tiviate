package app.tiviate.core.match

import app.tiviate.core.match.SportsDetector.fold

/** A programme as the sports and Radar rules read it, without the database. */
data class GuideShow(
    val id: Long,
    val epgRef: String,
    val startMs: Long,
    val stopMs: Long,
    val title: String,
    val subtitle: String? = null,
    val description: String? = null,
    val categories: List<String> = emptyList(),
    val isNew: Boolean = false,
    val isLive: Boolean = false,
    val eventUid: String? = null,
)

/**
 * One game however many channels show it, and which games come first: live games, then live events, then the rest.
 * Pure rules: SportsFinder and Radar give them the guide's rows.
 */
object SportsGames {
    /** A live game whose time is up stays this long while its channel shows only a placeholder: it may be in overtime. */
    const val GRACE_MS = 30 * 60_000L

    /** Tiers, first shown first. */
    const val LIVE_GAME = 0
    const val LIVE_EVENT = 1
    const val GAME = 2
    const val STUDIO = 3
    const val OTHER = 4

    /** Words that say nothing about which team a side is. */
    private val COMMON = setOf("fc", "cf", "afc", "the", "of", "de", "la", "club", "city", "united", "state", "st", "university", "live", "new", "lady")
    private val WOMEN = setOf("women", "womens", "wnba", "ladies")
    private val NOT_A_COMPETITION = setOf("live", "new", "now", "on")
    private val TALK = listOf("news", "newsmagazine", "talk", "sports talk", "weather").map(::fold).toSet()
    private val LIVE = fold("live")

    /** A studio, talk or news programme by its categories. */
    fun isTalk(categories: List<String>): Boolean = categories.any { fold(it) in TALK }

    /** "LIVE: NFL", "Live Premier League…": the title says it is live. */
    fun liveByTitle(title: String): Boolean = fold(GuideFiller.firstLine(title)).startsWith(LIVE)

    private val ESPN_ID = Regex("""(?:^|~)e:(\d+)$""")

    /** ESPN's id for the game in a guide's event id ("401873139" of "s:20~l:28~e:401873139"); null for other kinds ("e:<uuid>"). */
    fun espnId(eventUid: String?): String? = eventUid?.let { ESPN_ID.find(it.trim())?.groupValues?.get(1) }

    /**
     * How high [show] (sport) goes in "on now": a live game; a live event without teams (golf, racing); a game or a new
     * showing not marked live; a studio or news programme; the rest (repeats, documentaries). [noLiveFlags]: the guide marks
     * nothing live, so its games count as live games (they would otherwise all sit under the studio shows of guides that do).
     */
    fun tier(show: GuideShow, noLiveFlags: Boolean): Int = tier(Read(show), noLiveFlags)

    private fun tier(r: Read, noLiveFlags: Boolean): Int {
        val s = r.show
        val live = s.isLive || liveByTitle(s.title)
        // "Inter - Milan" counts as a game here too, as it did before (sport is already decided). An event id says game only
        // when it is a scoreboard's: ESPN+ gives its studio shows ids too ("LIVE: ESPN FC Daily").
        val game = r.matchup != null || espnId(s.eventUid) != null || SportsDetector.isMatchup(GuideFiller.clean(s.title), sportsChannel = true)
        val talk = isTalk(s.categories)
        return when {
            live && game -> LIVE_GAME
            s.isLive && !talk -> LIVE_EVENT
            talk -> STUDIO
            game || s.isNew -> if (noLiveFlags) LIVE_GAME else GAME
            else -> OTHER
        }
    }

    /** True when [a] and [b] are one game on two channels: the same id, or the same two sides at overlapping times. */
    fun sameGame(a: GuideShow, b: GuideShow): Boolean = same(Read(a), Read(b))

    private fun same(a: Read, b: Read): Boolean {
        if (a.show.eventUid != null && b.show.eventUid != null) return a.show.eventUid == b.show.eventUid
        // A replay ("The Match" on a club's channel) is not the live game it shows.
        if (a.show.isLive != b.show.isLive) return false
        val ma = a.sides ?: return false
        val mb = b.sides ?: return false
        if (a.league != null && b.league != null && a.women != b.women) return false
        val shorter = minOf(a.show.stopMs - a.show.startMs, b.show.stopMs - b.show.startMs)
        val overlap = minOf(a.show.stopMs, b.show.stopMs) - maxOf(a.show.startMs, b.show.startMs)
        if (overlap <= 0 || overlap * 2 < shorter) return false
        return (side(ma.first, mb.first) && side(ma.second, mb.second)) || (side(ma.first, mb.second) && side(ma.second, mb.first))
    }

    /**
     * One side is the other: a word in common that names a team (or a short form of one, "Man" of "Manchester"), or all of
     * one's words in the other ("Ravens" in "Baltimore Ravens").
     */
    private fun side(a: Set<String>, b: Set<String>): Boolean =
        a.any { it !in COMMON && it in b } || (a.isNotEmpty() && b.containsAll(a)) || (b.isNotEmpty() && a.containsAll(b)) ||
            a.any { x -> x !in COMMON && b.any { y -> y !in COMMON && shortFor(x, y) } }

    private fun shortFor(x: String, y: String) = minOf(x.length, y.length) >= 3 && x != y && (x.startsWith(y) || y.startsWith(x))

    /**
     * True when one of [teams] (the viewer's followed teams' names) plays in [matchup]: all the name's words in a side,
     * or the same last word of at least 4 letters ("Kansas City Chiefs" and "Chiefs").
     */
    fun follows(matchup: Matchup?, teams: List<String>): Boolean {
        if (matchup == null || teams.isEmpty()) return false
        val sides = listOf(matchup.firstWords, matchup.secondWords)
        return teams.any { team ->
            val words = Matchup.words(team)
            words.isNotEmpty() && sides.any { s -> s.containsAll(words) || (words.last().length >= 4 && s.last() == words.last()) }
        }
    }

    /** A game: its programmes (the best placed channel's first), its channels and its [tier]. */
    class Game<C>(val shows: List<GuideShow>, val channels: List<C>, val tier: Int) {
        val show: GuideShow get() = shows.first()

        /** The programme that says who plays, for the card. */
        val shown: GuideShow by lazy { shows.firstOrNull { Matchup.of(it.title, it.subtitle) != null } ?: show }

        /** The card's title on one line: the matchup's line, else the title's lines joined. */
        val title: String by lazy { Matchup.oneLine(shown.title, shown.subtitle) }
    }

    /**
     * One [Game] per game: the same event id, else the same two sides at overlapping times ([sameGame]), else (no
     * matchup) the same title at the same start. [entries]: each programme with its channels, in [order]; the programme on
     * the best placed channel stands for the game, its channels are all of theirs, one per guide channel ([ref]).
     */
    fun <C> merge(entries: List<Pair<GuideShow, List<C>>>, order: Comparator<C>, ref: (C) -> String, noLiveFlags: Boolean): List<Game<C>> {
        val sorted = entries.filter { it.second.isNotEmpty() }.sortedWith(compareBy(order) { it.second.first() })
        val reads = sorted.map { Read(it.first) }
        // Each programme joins every earlier one it is the same game as; a game is a set of joined programmes (union-find),
        // so the order the channels come in does not split one game in two.
        val root = IntArray(reads.size) { it }
        val uids = HashMap<Int, MutableSet<String>>()
        val members = HashMap<Int, MutableList<Int>>()
        fun find(i: Int): Int { var r = i; while (root[r] != r) { root[r] = root[root[r]]; r = root[r] }; return r }
        fun join(i: Int, j: Int) {
            val a = find(i)
            val b = find(j)
            if (a == b) return
            val (keep, gone) = if (a < b) a to b else b to a
            root[gone] = keep
            uids.remove(gone)?.let { uids.getOrPut(keep) { HashSet() }.addAll(it) }
            members.remove(gone)?.let { members.getOrPut(keep) { ArrayList() }.addAll(it) }
        }
        // Two games with their own ids never become one.
        fun apart(i: Int, j: Int): Boolean {
            val a = uids[find(i)].orEmpty()
            val b = uids[find(j)].orEmpty()
            return a.isNotEmpty() && b.isNotEmpty() && a.none(b::contains)
        }
        val byUid = HashMap<String, Int>()
        val byKey = HashMap<Pair<String, Long>, Int>()
        val byWord = HashMap<String, MutableList<Int>>()
        // The same id first, so a game's liveness is known before others are compared with it.
        for ((i, r) in reads.withIndex()) {
            members[i] = arrayListOf(i)
            r.show.eventUid?.let { uid -> uids[i] = hashSetOf(uid); byUid[uid]?.let { join(i, it) } ?: run { byUid[uid] = i } }
        }
        for ((i, r) in reads.withIndex()) {
            val sides = r.sides
            if (sides == null) {
                byKey[r.key]?.let { if (!apart(i, it)) join(i, it) } ?: run { byKey[r.key] = i }
                continue
            }
            val stems = r.stems
            val seen = HashSet<Int>()
            for (j in stems.flatMap { byWord[it].orEmpty() }) {
                val other = find(j)
                if (other == find(i) || !seen.add(other) || apart(i, j)) continue
                // A programme not marked live joins a live game only by its id (above): a replay is not the game.
                val group = members[other].orEmpty()
                val live = members[find(i)].orEmpty().any { reads[it].show.isLive }
                if (group.any { reads[it].show.isLive } == live && group.any { same(r, reads[it]) }) join(i, other)
            }
            stems.forEach { byWord.getOrPut(it) { ArrayList() } += i }
        }
        return reads.indices.groupBy(::find).values.map { idx ->
            Game(
                idx.map { reads[it].show }, idx.flatMap { sorted[it].second }.sortedWith(order).distinctBy(ref),
                idx.minOf { tier(reads[it], noLiveFlags) },
            )
        }
    }

    /**
     * "On now", first first: by tier; in a tier a followed team's game ([followed]), one on a favourite channel ([favourite]),
     * one on more channels (a game on 160 stations before an obscure one), the latest to start, then by title.
     */
    fun <C> rankOnNow(games: List<Game<C>>, followed: (Game<C>) -> Boolean, favourite: (C) -> Boolean): List<Game<C>> =
        games.sortedWith(compareBy<Game<C>> { it.tier }.then(tieBreak(followed, favourite)))

    /** "Later": by start; at the same start as [rankOnNow]. */
    fun <C> rankLater(games: List<Game<C>>, followed: (Game<C>) -> Boolean, favourite: (C) -> Boolean): List<Game<C>> =
        games.sortedWith(compareBy<Game<C>>({ it.show.startMs }, { it.tier }).then(tieBreak(followed, favourite)))

    private fun <C> tieBreak(followed: (Game<C>) -> Boolean, favourite: (C) -> Boolean) = compareBy<Game<C>>(
        { !followed(it) }, { g -> g.channels.none(favourite) }, { -it.channels.size }, { -it.show.startMs }, { it.title },
    )

    /**
     * True when [show], over by less than [GRACE_MS] at [now], may still be on: [next], what its channel shows in the
     * half hour after it, is a placeholder or missing.
     */
    fun inGrace(show: GuideShow, next: GuideShow?, channelNames: Collection<String>, now: Long): Boolean =
        show.stopMs <= now && now - show.stopMs < GRACE_MS &&
            (next == null || GuideFiller.isFiller(next.title, next.description, channelNames, next.categories))

    /** A provider's event channel stays unless its programme at the moment, [now], is a placeholder ("Event Ended"). */
    fun eventStays(now: GuideShow?, channelNames: Collection<String>): Boolean =
        now == null || !GuideFiller.isFiller(now.title, now.description, channelNames, now.categories)

    /** What the rules read from a programme, once. */
    private class Read(val show: GuideShow) {
        val matchup = Matchup.of(show.title, show.subtitle)
        val sides = matchup?.let { it.firstWords.toSet() to it.secondWords.toSet() }
        val league = Matchup.leagueLine(show.title)?.let { l ->
            Matchup.words(l).filter { it !in NOT_A_COMPETITION }.ifEmpty { null }
        }
        val women = league.orEmpty().any { it in WOMEN }
        val key = SportsDetector.gameKey(GuideFiller.clean(show.title)) to show.startMs
        /** The sides' team words' first three letters, to find the programmes worth comparing. */
        val stems = sides?.let { (it.first + it.second).filter { w -> w !in COMMON }.map { w -> w.take(3) }.distinct() }.orEmpty()
    }
}
