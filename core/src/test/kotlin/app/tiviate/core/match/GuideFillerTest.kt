package app.tiviate.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideFillerTest {

    private fun filler(title: String, description: String? = null, channel: String = "Some Channel", vararg categories: String) =
        GuideFiller.isFiller(title, description, listOf(channel), categories.toList())

    @Test
    fun placeholdersByTheirFirstLine() {
        for (t in listOf(
            "Event Ended", "No Event Today", "No Events", "No Match Today", "Signing Off", "SIGN OFF", "Off Air",
            "Next Event in 6 hours\nSabres at Penguins", "Next Match: Arsenal v Chelsea", "Kickoff in 4 hours\nRams at Seahawks",
            "Upcoming - MLB Network Strike Zone", "To Be Announced", "TBA", "Paid Programming", "Paid Program", "Check Back Later",
            "ÉVENT ENDED", "Next Event in 2 daysᴺᵉʷ\nSabres at Penguins",
        )) assertTrue(t, filler(t))
    }

    @Test
    fun gamesAndShowsAreNot() {
        for (t in listOf(
            "LIVE: NFLᴺᵉʷ\nPatriots at Chiefs", "NFL Football ᴺᵉʷ\nBaltimore Ravens at Pittsburgh Steelers", "Eventing: Olympia",
            "The Next Episode", "Signing Day Special", "Premier League: Liverpool v Tottenham Hotspur",
        )) assertFalse(t, filler(t, "A game."))
    }

    @Test
    fun infomercialsByCategory() {
        assertTrue(filler("Amazing Mop", "Buy it now.", "Channel", "Shopping"))
        assertTrue(filler("Better Sleep", "Call now.", "Channel", "Consumer"))
        assertFalse("whole category only", filler("Shopping Mall Cops", "A comedy.", "Channel", "Comedy about shopping"))
    }

    @Test
    fun slotChannelsRepeatTheirNameEverywhere() {
        assertTrue(filler("NFL REPLAY 5", "NFL REPLAY 5", "NFL REPLAY 5", "Sports"))
        assertTrue(filler("Serie A Highlights", "SERIE A HIGHLIGHTS", "SERIE A HIGHLIGHTS"))
        assertTrue(filler("NOR - NORRIS (MCLAREN)", "NOR - NORRIS (MCLAREN)", "NOR - NORRIS (MCLAREN)"))
        // The channel's name as a title with a real description is a real show.
        assertFalse(filler("Sky Sports News", "The latest sports news.", "SKY SPORTS NEWS"))
        assertFalse(filler("NFL Network", "NFL Network", "NFL NETWORK 2"))
        assertFalse("no description says nothing", filler("NFL Network", null, "NFL Network"))
    }

    @Test
    fun theTitleAsShown() {
        assertEquals("LIVE: NFL\nPatriots at Chiefs", GuideFiller.clean(" LIVE: NFLᴺᵉʷ \n\n Patriots at Chiefs "))
        assertEquals("NFL Football", GuideFiller.firstLine("NFL Football ᴺᵉʷ\nBaltimore Ravens at Pittsburgh Steelers"))
    }
}
