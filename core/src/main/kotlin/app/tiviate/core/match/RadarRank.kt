package app.tiviate.core.match

import app.tiviate.core.match.SportsDetector.fold

/** Which of Radar's many shows fill its few places: a live game, a new episode, a film, then the rest. */
object RadarRank {
    const val LIVE_GAME = 0
    const val NEW_EPISODE = 1
    const val MOVIE = 2
    const val SHOW = 3
    const val NEWS = 4
    const val LOW = 5

    private val LOW_CATEGORIES = listOf("religious", "religion", "shopping", "consumer", "public affairs", "community").map(::fold)
    private val NEWS_CATEGORIES = listOf("news", "newsmagazine", "weather").map(::fold).toSet()
    private val TALK = fold("talk")

    /**
     * [show]'s tier, lower first. [sport]: the sports rules call it sport (by category, or on a sports channel).
     * [kinds]: its [ProgrammeKinds].
     */
    fun tier(show: GuideShow, sport: Boolean, kinds: Set<ProgrammeKind>): Int {
        val folded = show.categories.map(::fold)
        val game = Matchup.of(show.title, show.subtitle) != null || SportsGames.espnId(show.eventUid) != null
        val news = folded.any { it in NEWS_CATEGORIES }
        return when {
            sport && game && (show.isLive || SportsGames.liveByTitle(show.title)) -> LIVE_GAME
            folded.any { c -> LOW_CATEGORIES.any(c::contains) } -> LOW
            show.isNew && !news && folded.none { it.contains(TALK) } -> NEW_EPISODE
            ProgrammeKind.MOVIES in kinds -> MOVIE
            news -> NEWS
            !show.description.isNullOrBlank() -> SHOW
            else -> LOW
        }
    }

    /** The same show on many stations is one row: its title (without the "New" mark) and start. */
    fun key(show: GuideShow): Pair<String, Long> = fold(GuideFiller.clean(show.title)) to show.startMs
}
