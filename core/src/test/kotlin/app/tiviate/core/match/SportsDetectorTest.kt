package app.tiviate.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SportsDetectorTest {

    private fun sport(title: String, vararg categories: String, channel: String? = "Some Channel", group: String? = null) =
        SportsDetector.isSport(title, categories.toList(), channel, group)

    @Test
    fun aMatchupOnASportsChannelIsSport() {
        assertTrue(sport("Arsenal v Chelsea", channel = "Beacon Sports"))
        assertTrue("an ESPN channel, number attached", sport("Lakers at Celtics", channel = "ESPN2", group = "USA"))
        assertTrue("a dash only counts on sports channels", sport("Inter - Milan", channel = "Sport 1"))
        assertTrue("the group says sports", sport("Flamengo x Palmeiras", channel = "Canal 7", group = "BR | Sports"))
    }

    @Test
    fun aMatchupElsewhereNeedsASportCategory() {
        assertFalse(sport("Arsenal v Chelsea", channel = "Cobalt Movies", group = "Entertainment"))
        assertFalse(sport("Inter - Milan", channel = "Rai 1"))
        assertTrue(sport("Inter - Milan", "Calcio", channel = "Rai 1"))
    }

    @Test
    fun sportCategoriesInManyLanguages() {
        for (category in listOf("Fußball", "Fussball", "Deportes", "Спорт", "Fútbol", "Sports", "Motorsport", "Serie A")) {
            assertTrue(category, sport("Bundesliga am Samstag", category, channel = "Das Erste"))
        }
        assertFalse("whole words only", sport("Rush hour", "Transport", channel = "Das Erste"))
    }

    @Test
    fun filmsAndFillersAreNeverGames() {
        assertFalse(sport("Kramer vs. Kramer", "Movie", channel = "Beacon Sports", group = "Sports"))
        assertFalse(sport("Goal!", "Film", "Football", channel = "Beacon Sports"))
        assertFalse("one category saying both", sport("Goal!", "Sports film", channel = "Beacon Sports"))
        assertFalse(sport("No Event Scheduled", "Sports", channel = "beIN Sports 4"))
        assertFalse(sport("To Be Announced", channel = "Sky Sports Main Event"))
    }

    @Test
    fun aLeagueInTheTitleCountsOnSportsChannelsOnly() {
        assertTrue(sport("Formula 1: Qualifying", channel = "Sky Sports F1"))
        assertTrue(sport("NFL RedZone", channel = "DAZN 1"))
        assertFalse(sport("Formula 1: Qualifying", channel = "Channel 4"))
    }

    @Test
    fun theSameGameHasOneKeyHoweverTheGuideWritesIt() {
        assertEquals(SportsDetector.gameKey("Arsenal v Chelsea"), SportsDetector.gameKey("LIVE: Arsenal vs. Chelsea"))
        assertTrue(SportsDetector.isMatchup("Lakers @ Celtics", sportsChannel = false))
        assertFalse(SportsDetector.isMatchup("Inter - Milan", sportsChannel = false))
    }

    /** Some guides call every recurring programme a series, games too: a matchup or the live mark still says game. */
    @Test
    fun aGameCalledASeriesIsStillSport() {
        assertTrue(sport("NFL Football\nNew England Patriots at Kansas City Chiefs", "Sports", "Football", "Series", channel = "ABC 2"))
        assertEquals(SportsDetector.Verdict.YES, SportsDetector.verdict("PGA Tour Golf", listOf("Sports", "Series"), live = true))
        assertFalse(sport("NFL Films Presents", "Sports", "Series", channel = "ABC 2"))
        assertFalse(sport("Ted Lasso", "Comedy", "Series", channel = "Beacon Sports"))
        assertTrue(SportsDetector.mayBeSportCategory(listOf("Sports", "Series")))
        assertFalse(SportsDetector.isSportCategory(listOf("Sports", "Series")))
    }
}
