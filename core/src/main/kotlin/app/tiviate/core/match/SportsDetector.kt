package app.tiviate.core.match

import java.text.Normalizer

/**
 * Tells sport from the rest of the viewer's own TV guide, offline. A category naming a sport (in many languages)
 * decides; without one, a "Team A v Team B" title or a league's name counts on a sports channel only.
 */
object SportsDetector {

    // Declared before the word lists: they are folded with these.
    private val MARKS = Regex("""\p{Mn}+""")
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val LETTER_DIGIT = Regex("""(?<=\p{L})(?=\p{N})|(?<=\p{N})(?=\p{L})""")

    private val SPORTS = words(
        "sport", "sports", "football", "soccer", "fussball", "futbol", "calcio", "voetbal", "futebol",
        "deporte", "deportes", "esporte", "esportes", "desporto", "spor", "спорт", "футбол", "رياضة",
        "cricket", "tennis", "rugby", "hockey", "basketball", "baseball", "nfl", "nba", "nhl", "mlb", "motorsport", "motorsports",
        "f1", "motogp", "boxing", "mma", "ufc", "wrestling", "golf", "cycling", "darts", "snooker",
    )
    private val LEAGUES = words(
        "nfl", "nba", "nhl", "mlb", "ufc", "f1", "formula 1", "motogp", "darts", "premier league", "laliga", "la liga",
        "serie a", "bundesliga", "ligue 1", "champions league", "ipl",
    )
    private val FILMS = words("film", "films", "movie", "movies", "cinema")
    private val SERIES = words("serie", "series")
    private val SERIE_A = fold("serie a")
    // "Sky Sports", "BT Sport", "TNT Sports", "Fox Sports"… are found by "sport(s)".
    private val SPORTS_CHANNELS = words("sport", "sports", "espn", "bein", "dazn", "eurosport", "tsn", "supersport")
    private val FILLERS = words("no event", "no events", "off air", "tba", "to be announced", "check back", "coming up")

    private val VERSUS = Regex("""\S\s+(?:vs?\.?|@|at|x)\s+\S""", RegexOption.IGNORE_CASE)
    private val DASH = Regex("""\S\s+[-–/]\s+\S""")
    /** Words that only say "against" or "live", left out of [gameKey]. */
    private val KEY_NOISE = setOf("v", "vs", "at", "x", "live")

    /**
     * True for sport. A placeholder title ("No event", "TBA"…) never is, nor anything a category calls a film or series.
     * Without a sport category: a matchup or a league in the title, on a channel whose name or group is a sports one.
     */
    fun isSport(title: String, categories: List<String>, channelName: String?, groupName: String?): Boolean = when (verdict(title, categories)) {
        Verdict.NO -> false
        Verdict.YES -> true
        Verdict.ON_SPORTS_CHANNEL -> isSportsChannel(channelName, groupName)
    }

    /** What a programme says by itself, read once for all the channels it is on ([isSport] in two steps). */
    enum class Verdict { NO, YES, ON_SPORTS_CHANNEL }

    /**
     * [live]: the guide marks it `<live/>`. Some guides call every recurring programme a series, games too
     * ("Sports, Football, Series"): with a sport category, a matchup or the live mark still makes it sport.
     */
    fun verdict(title: String, categories: List<String>, live: Boolean = false): Verdict {
        val words = fold(title)
        if (FILLERS.foundIn(words)) return Verdict.NO
        val folded = categories.map(::fold)
        if (folded.any(::saysFilm)) return Verdict.NO
        val sport = folded.any(::namesSport)
        if (folded.any(::saysSeries)) return if (sport && (live || Matchup.of(title, null) != null)) Verdict.YES else Verdict.NO
        if (sport) return Verdict.YES
        return if (isMatchup(title, sportsChannel = true) || LEAGUES.foundIn(words)) Verdict.ON_SPORTS_CHANNEL else Verdict.NO
    }

    /** A placeholder by its title anywhere ("No event", "TBA", "Off air"…). */
    fun isFillerTitle(title: String): Boolean = FILLERS.foundIn(fold(title))

    /** A sports channel by its name or group ("Sky Sports", "ESPN2", a "beIN" group). */
    fun isSportsChannel(channelName: String?, groupName: String?): Boolean =
        SPORTS_CHANNELS.foundIn(fold("${channelName.orEmpty()} ${groupName.orEmpty()}"))

    /** True when one programme's [categories] name a sport and none says film or series. */
    fun isSportCategory(categories: List<String>): Boolean =
        categories.map(::fold).let { c -> c.none(::saysFilm) && c.none(::saysSeries) && c.any(::namesSport) }

    /** As [isSportCategory], but a series may still be a game: [verdict] decides with the title. */
    fun mayBeSportCategory(categories: List<String>): Boolean = categories.map(::fold).let { c -> c.none(::saysFilm) && c.any(::namesSport) }

    /** "A v B", "A vs. B", "A @ B", "A at B", "A x B"; on a sports channel also "A - B", "A – B" and "A / B". */
    fun isMatchup(title: String, sportsChannel: Boolean): Boolean =
        VERSUS.containsMatchIn(title) || (sportsChannel && DASH.containsMatchIn(title))

    /** The same for one game however a guide writes it: "LIVE: Arsenal vs. Chelsea" → "arsenal chelsea". */
    fun gameKey(title: String): String = NameNormalizer.normalize(title).split(' ').filterNot { it in KEY_NOISE }.joinToString(" ")

    private fun namesSport(category: String) = SPORTS.foundIn(category) || LEAGUES.foundIn(category)

    // "Serie A" is a league, not a series.
    private fun saysFilm(category: String) = FILMS.foundIn(category)

    private fun saysSeries(category: String) = SERIES.foundIn(category.replace(SERIE_A, " "))

    /** " espn 2 fussball ": lower case, no accents, ß as ss, digits apart from letters, spaced for whole-word checks. */
    internal fun fold(text: String): String {
        val plain = MARKS.replace(Normalizer.normalize(text.lowercase().replace("ß", "ss"), Normalizer.Form.NFD), "")
        return " " + LETTER_DIGIT.replace(NON_WORD.replace(plain, " ").trim(), " ") + " "
    }

    private fun words(vararg list: String) = list.map(::fold)

    private fun List<String>.foundIn(folded: String) = any { folded.contains(it) }
}
