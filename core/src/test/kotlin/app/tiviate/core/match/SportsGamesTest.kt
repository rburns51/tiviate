package app.tiviate.core.match

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SportsGamesTest {

    private val min = 60_000L

    private fun show(
        id: Long, title: String, start: Long = 0, minutes: Long = 120, ref: String = "r$id", uid: String? = null,
        live: Boolean = false, isNew: Boolean = false, vararg categories: String = arrayOf("Sports"),
    ) = GuideShow(id, ref, start * min, (start + minutes) * min, title, categories = categories.toList(), isLive = live, isNew = isNew, eventUid = uid)

    @Test
    fun theSameGameHoweverEachGuideWritesIt() {
        assertTrue(SportsGames.sameGame(show(1, "LIVE: NFLᴺᵉʷ\nPatriots at Chiefs"), show(2, "NFL Football\nNew England Patriots at Kansas City Chiefs")))
        assertTrue("either order", SportsGames.sameGame(show(1, "Chiefs v Patriots"), show(2, "Patriots at Chiefs")))
        assertTrue("half the shorter one overlaps", SportsGames.sameGame(show(1, "Arsenal v Chelsea", start = 0), show(2, "Arsenal v Chelsea", start = 30, minutes = 120)))
        assertTrue("a short form", SportsGames.sameGame(show(1, "LIVE: PPV\nArsenal v. Man United"), show(2, "Premier League\nArsenal v Manchester United")))
        assertTrue("the same id", SportsGames.sameGame(show(1, "Game", uid = "e:1"), show(2, "Other", uid = "e:1")))
    }

    @Test
    fun notTheSameGame() {
        assertFalse("different ids", SportsGames.sameGame(show(1, "Argonauts at Wolves", uid = "e:1"), show(2, "Argonauts at Wolves", uid = "e:2")))
        assertFalse(
            "men and women",
            SportsGames.sameGame(show(1, "LIVE: NCAA Men's Basketball\nArgonauts at Wolves"), show(2, "LIVE: NCAA Women's Basketball\nWolves at Argonauts")),
        )
        assertFalse("too little overlap", SportsGames.sameGame(show(1, "Arsenal v Chelsea", start = 0), show(2, "Arsenal v Chelsea", start = 90)))
        assertFalse("one side only", SportsGames.sameGame(show(1, "Arsenal v Chelsea"), show(2, "Arsenal v Fulham")))
        assertFalse("common words do not count", SportsGames.sameGame(show(1, "Manchester City v Leeds United"), show(2, "Bristol City v Southend United")))
        assertFalse("no matchup", SportsGames.sameGame(show(1, "Golf"), show(2, "Golf")))
    }

    @Test
    fun tiers() {
        assertEquals(SportsGames.LIVE_GAME, SportsGames.tier(show(1, "Patriots at Chiefs", live = true), noLiveFlags = false))
        assertEquals(SportsGames.LIVE_GAME, SportsGames.tier(show(1, "LIVE: NFL\nPatriots at Chiefs"), noLiveFlags = false))
        assertEquals(SportsGames.LIVE_GAME, SportsGames.tier(show(1, "LIVE: NFL", uid = "e:1"), noLiveFlags = false))
        assertEquals(SportsGames.LIVE_EVENT, SportsGames.tier(show(1, "PGA Tour Golf", live = true), noLiveFlags = false))
        assertEquals(SportsGames.STUDIO, SportsGames.tier(show(1, "Sky Sports News", live = true, categories = arrayOf("Sports", "News")), noLiveFlags = false))
        assertEquals(SportsGames.GAME, SportsGames.tier(show(1, "Patriots at Chiefs"), noLiveFlags = false))
        assertEquals(SportsGames.GAME, SportsGames.tier(show(1, "Darts", isNew = true), noLiveFlags = false))
        assertEquals("a dash on a sport programme", SportsGames.GAME, SportsGames.tier(show(1, "Inter - Milan"), noLiveFlags = false))
        assertEquals(SportsGames.OTHER, SportsGames.tier(show(1, "Classic Darts"), noLiveFlags = false))
        // A guide without live marks: its games are not put under other guides' studio shows.
        assertEquals(SportsGames.LIVE_GAME, SportsGames.tier(show(1, "Patriots at Chiefs"), noLiveFlags = true))
    }

    private val byName = compareBy<String> { it }

    @Test
    fun mergingKeepsEveryChannelOncePerGuideChannel() {
        val games = SportsGames.merge(
            listOf(
                show(1, "NFL Football\nNew England Patriots at Kansas City Chiefs", ref = "abc", live = true) to listOf("b abc"),
                show(2, "LIVE: NFLᴺᵉʷ\nPatriots at Chiefs", ref = "team", uid = "e:9", live = true) to listOf("a team", "c team"),
                show(3, "Next Event in 1 hour\nPatriots at Chiefs", ref = "x", start = 400) to listOf("d x"),
                show(4, "Golf", ref = "golf") to listOf("e golf"),
                show(5, "Golf", ref = "golf2") to listOf("f golf2"),
                show(6, "Golf", ref = "golf3", start = 30) to listOf("g golf3"),
            ),
            byName, { it.substringAfter(' ') }, noLiveFlags = false,
        )
        // One channel per guide channel: "c team" shows the same guide as "a team".
        assertEquals(listOf(listOf("a team", "b abc"), listOf("d x"), listOf("e golf", "f golf2"), listOf("g golf3")), games.map { it.channels })
        assertEquals("the best placed channel's programme", 2L, games[0].show.id)
        assertEquals("Patriots at Chiefs", games[0].title)
        assertEquals(SportsGames.LIVE_GAME, games[0].tier)
    }

    @Test
    fun differentIdsStayApartEvenWithTheSameSides() {
        val games = SportsGames.merge(
            listOf(
                show(1, "LIVE: NCAA Men's Basketball\nArgonauts at Wolves", uid = "e:1") to listOf("a"),
                show(2, "LIVE: NCAA Women's Basketball\nWolves at Argonauts", uid = "e:2") to listOf("b"),
                show(3, "Argonauts at Wolves") to listOf("c"),
            ),
            byName, { it }, noLiveFlags = false,
        )
        assertEquals(listOf(listOf("a", "c"), listOf("b")), games.map { it.channels })
    }

    @Test
    fun rankingOnNow() {
        fun game(title: String, tier: Int, channels: List<String>, start: Long = 0) =
            SportsGames.Game(listOf(show(1, title, start = start)), channels, tier)
        val obscure = game("A at B", 0, listOf("x"))
        val popular = game("C at D", 0, (1..160).map { "local $it" })
        val fav = game("E at F", 0, listOf("fav"))
        val followed = game("Ravens at Steelers", 0, listOf("y"))
        val studio = game("Sports Desk", 3, listOf("fav", "z"))
        val later = game("G at H", 0, listOf("w"), start = 10)
        val teams = listOf("Pittsburgh Steelers")
        val ranked = SportsGames.rankOnNow(
            listOf(studio, obscure, popular, fav, followed, later),
            followed = { SportsGames.follows(Matchup.of(it.show.title, null), teams) }, favourite = { it == "fav" },
        )
        assertEquals(listOf("Ravens at Steelers", "E at F", "C at D", "G at H", "A at B", "Sports Desk"), ranked.map { it.title })
    }

    @Test
    fun followedTeamsByName() {
        val m = Matchup.of("NFL Football\nBaltimore Ravens at Pittsburgh Steelers", null)
        assertTrue(SportsGames.follows(m, listOf("Ravens")))
        assertTrue(SportsGames.follows(m, listOf("Pittsburgh Steelers")))
        assertTrue("the same last word", SportsGames.follows(Matchup.of("Ravens at Steelers", null), listOf("Pittsburgh Steelers")))
        assertFalse(SportsGames.follows(m, listOf("Kansas City Chiefs")))
        assertFalse("a short last word is not enough", SportsGames.follows(Matchup.of("Leeds v Hull", null), listOf("Bury FC")))
        assertFalse(SportsGames.follows(null, listOf("Ravens")))
    }

    @Test
    fun overtimeGrace() {
        val now = 200 * min
        val game = show(1, "Patriots at Chiefs", start = 0, minutes = 190)
        val names = listOf("NFL 1")
        assertTrue(SportsGames.inGrace(game, null, names, now))
        assertTrue(SportsGames.inGrace(game, show(2, "Event Ended", start = 190), names, now))
        assertFalse("a real programme follows", SportsGames.inGrace(game, show(2, "NFL Live", start = 190), names, now))
        assertFalse("too long ago", SportsGames.inGrace(game, null, names, 230 * min))
        assertFalse("not over", SportsGames.inGrace(game, null, names, 150 * min))
    }

    @Test
    fun eventChannelsWithAPlaceholderGo() {
        assertTrue(SportsGames.eventStays(null, listOf("PPV 1: A v B")))
        assertTrue(SportsGames.eventStays(show(1, "A v B"), listOf("PPV 1: A v B")))
        assertFalse(SportsGames.eventStays(show(1, "Event Ended"), listOf("PPV 1")))
        assertFalse(SportsGames.eventStays(show(1, "Signing Off"), listOf("PPV 1")))
    }

    @Test
    fun onlyAScoreboardsIdCountsAsAGame() {
        assertEquals("401873139", SportsGames.espnId("s:20~l:28~e:401873139"))
        assertEquals(null, SportsGames.espnId("s:espn_plus~l:espn_plus~e:6f1c2a9e-1b2c-4d5e-8f90-123456789abc"))
        assertEquals(null, SportsGames.espnId(null))
        // An ESPN+ studio show with a "LIVE:" title and a uuid is not a live game.
        assertEquals(SportsGames.LIVE_EVENT, SportsGames.tier(show(1, "LIVE: ESPN FC Daily", live = true, uid = "s:espn_plus~l:espn_plus~e:abc-1"), noLiveFlags = false))
        assertEquals(SportsGames.LIVE_GAME, SportsGames.tier(show(1, "LIVE: NFL", live = true, uid = "s:20~l:28~e:401873139"), noLiveFlags = false))
    }

    /** A club channel's replay of a game is not the live game: its own card, and that card is not a live game. */
    @Test
    fun aReplayDoesNotJoinTheLiveGame() {
        val games = SportsGames.merge(
            listOf(
                show(1, "The Match\nPremier League: Liverpool v Tottenham Hotspur", start = 0) to listOf("a"),
                show(2, "Premier League\nLiverpool v Tottenham Hotspur", start = 0, live = true) to listOf("b"),
                show(3, "Liverpool v Tottenham Hotspur", start = 10, live = true) to listOf("c"),
                show(4, "Replay\nLiverpool v Tottenham", start = 0, uid = "e:1") to listOf("d"),
                show(5, "LIVE: EPL\nLiverpool v Tottenham", start = 0, uid = "e:1", live = true) to listOf("e"),
            ),
            byName, { it }, noLiveFlags = false,
        )
        // The replay with the live game's id stays with it; the club channel's replay is a card of its own.
        assertEquals(listOf(listOf("a"), listOf("b", "c", "d", "e")), games.map { it.channels })
        assertEquals(listOf(SportsGames.GAME, SportsGames.LIVE_GAME), games.map { it.tier })
        assertEquals("Premier League: Liverpool v Tottenham Hotspur", Matchup.oneLine("The Match\nPremier League: Liverpool v Tottenham Hotspur"))
        assertEquals("Golf · Day 2", Matchup.oneLine("Golf\nDay 2"))
    }
}
