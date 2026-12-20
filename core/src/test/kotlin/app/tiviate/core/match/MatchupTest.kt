package app.tiviate.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MatchupTest {

    private fun sides(title: String, subtitle: String? = null) = Matchup.of(title, subtitle)?.let { it.first to it.second }

    @Test
    fun theSidesFromTheLastLineWithASeparator() {
        assertEquals("Patriots" to "Chiefs", sides("LIVE: NFLᴺᵉʷ\nPatriots at Chiefs"))
        assertEquals("Baltimore Ravens" to "Pittsburgh Steelers", sides("NFL Football ᴺᵉʷ\nBaltimore Ravens at Pittsburgh Steelers"))
        assertEquals("Arsenal" to "Manchester United", sides("Premier League ᴺᵉʷ\nArsenal v Manchester United"))
        assertEquals("Lakers" to "Celtics", sides("Lakers @ Celtics"))
        assertEquals("Inter" to "Milan", sides("Inter vs. Milan"))
        assertEquals("Wolves" to "Argonauts", sides("LIVE: NCAA Women's Basketball\nWolves at Argonauts"))
    }

    @Test
    fun prefixesAndTailsAreLeftOut() {
        assertEquals("Liverpool" to "Tottenham Hotspur", sides("Premier League: Liverpool v Tottenham Hotspur"))
        assertEquals(
            "New England Patriots" to "Kansas City Chiefs",
            sides("Monday Night Football with Peyton and Eli: New England Patriots at Kansas City Chiefs"),
        )
        assertEquals("Leeds" to "Hull", sides("Leeds v Hull - Round 3"))
        assertEquals("Leeds" to "Hull", sides("Leeds v Hull (Replay)"))
        assertEquals("Arsenal" to "Chelsea", sides("Arsenal v Chelsea: Highlights"))
    }

    @Test
    fun theSubtitleWhenTheTitleHasNone() {
        assertEquals("Chiefs" to "Raiders", sides("NFL Football", "Chiefs at Raiders"))
        assertEquals("Bills" to "Jets", sides("Bills at Jets", "Chiefs at Raiders"))
    }

    @Test
    fun noMatchup() {
        assertNull(sides("Sky Sports News"))
        assertNull(sides("Inter - Milan"))
        assertNull(sides("Event at"))
        assertNull(sides("NFL Live"))
    }

    @Test
    fun theLeagueLine() {
        assertEquals("LIVE: NCAA Women's Basketball", Matchup.leagueLine("LIVE: NCAA Women's Basketballᴺᵉʷ\nWolves at Argonauts"))
        assertEquals("Premier League", Matchup.leagueLine("Premier League: Liverpool v Tottenham Hotspur"))
        assertNull(Matchup.leagueLine("Arsenal v Chelsea"))
    }
}
