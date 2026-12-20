package app.tiviate.core.match

import org.junit.Assert.assertEquals
import org.junit.Test

class RadarRankTest {

    private fun tier(title: String, vararg categories: String, desc: String? = "About it.", isNew: Boolean = false, live: Boolean = false, sport: Boolean = false) =
        GuideShow(1, "r", 0, 1, title, description = desc, categories = categories.toList(), isNew = isNew, isLive = live).let {
            RadarRank.tier(it, sport, ProgrammeKinds.of(it.categories, hasEpisode = false))
        }

    @Test
    fun liveGamesNewEpisodesAndFilmsFirst() {
        assertEquals(RadarRank.LIVE_GAME, tier("LIVE: NFL\nPatriots at Chiefs", "Sports", live = true, sport = true))
        assertEquals(RadarRank.LIVE_GAME, tier("LIVE: NFL\nPatriots at Chiefs", "Sports", sport = true))
        assertEquals("a game not on now is a show", RadarRank.SHOW, tier("Patriots at Chiefs", "Sports", sport = true))
        assertEquals(RadarRank.NEW_EPISODE, tier("Doctor Who", "Drama", isNew = true))
        assertEquals(RadarRank.MOVIE, tier("Heat", "Movie"))
        assertEquals(RadarRank.SHOW, tier("Bake Off", "Reality"))
    }

    @Test
    fun newsAndTheRestLast() {
        assertEquals(RadarRank.NEWS, tier("Evening News", "News", isNew = true))
        assertEquals("a new talk show is not a new episode", RadarRank.SHOW, tier("Late Talk", "Talk", isNew = true))
        assertEquals(RadarRank.NEWS, tier("Forecast", "Weather"))
        assertEquals(RadarRank.LOW, tier("Sunday Mass", "Religious", isNew = true))
        assertEquals(RadarRank.LOW, tier("Mop", "Shopping"))
        assertEquals(RadarRank.LOW, tier("Council", "Public Affairs"))
        assertEquals(RadarRank.LOW, tier("Untitled", desc = null))
    }

    @Test
    fun oneRowForTheSameShowOnManyStations() {
        val a = GuideShow(1, "a", 100, 200, "NFL Football ᴺᵉʷ\nRavens at Steelers", description = "(HD · 60fps) Game.")
        val b = GuideShow(2, "b", 100, 200, "NFL Football\nRavens at Steelers", description = "Game.")
        assertEquals(RadarRank.key(a), RadarRank.key(b))
        assertEquals(false, RadarRank.key(a) == RadarRank.key(b.copy(startMs = 160)))
    }
}
