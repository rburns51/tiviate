package app.tiviate.core.smart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class SmartMatchTest {
    private val zone = TimeZone.getTimeZone("America/New_York")
    /** Saturday 2026-12-19 8:15pm in New York. */
    private val now = Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, 19, 20, 15) }.timeInMillis
    private val hour = 3_600_000L

    private fun <T> run(block: suspend () -> T): T {
        var out: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { out = result }
        })
        return out!!.getOrThrow()
    }

    private val index = SmartIndex.build(
        listOf(
            GuideRow("fox4", now + 20 * hour, now + 23 * hour, "NFL Football\nDallas Cowboys at Los Angeles Rams ᴸᶦᵛᵉ", "The Cowboys visit the Rams.", "Sports, Football"),
            GuideRow("fox5", now + 20 * hour, now + 23 * hour, "NFL Football\nDallas Cowboys at Los Angeles Rams", null, "Sports"),
            GuideRow("nba1", now - hour, now + hour, "NBA Basketball: Chicago Bulls at Dallas Mavericks", null, "Sports/Basketball"),
            GuideRow("food", now + 24 * hour, now + 25 * hour, "Kitchen Nightmares", "Gordon Ramsay visits a failing diner.", "Reality"),
            GuideRow("nick", now - hour, now + hour, "PAW Patrol", null, "Children, Animated"),
            GuideRow("nick", now + 10 * hour, now + 11 * hour, "Bluey", null, "Children, Animated"),
            GuideRow("west", now + 11 * hour, now + 13 * hour, "Gunslinger", null, "Movie, Western"),
            GuideRow("nfl9", now, now + 24 * hour, "No Event Today", null, "Sports"),
            GuideRow("gone", now, now + hour, "A Channel Nobody Has", null, null),
        ),
        listOf("FOX 4 DALLAS" to "News", "FOX 5 ATLANTA" to "News", "NBA Dallas Mavericks" to "Sports", "NBA Dallas Mavericks (BK 2)" to "Sports", "FOOD" to "Lifestyle", "NICK" to "Kids", "WESTERNS" to "Movies", "ESPN 2" to "Sports"),
        mapOf("fox4" to listOf("FOX 4 DALLAS"), "fox5" to listOf("FOX 5 ATLANTA"), "nba1" to listOf("NBA Dallas Mavericks", "NBA Dallas Mavericks (BK 2)"), "food" to listOf("FOOD"), "nick" to listOf("NICK"), "west" to listOf("WESTERNS"), "nfl9" to listOf("NFL 9")),
        now,
    )

    private fun titleOf(row: ShortRow) = index.titles[row.index].title

    @Test
    fun theGuideIsFoldedToOneRowATitle() {
        // The same game on two channels is one row; filler and channels nobody has are left out; backups fold.
        assertEquals(listOf("NFL Football - Dallas Cowboys at Los Angeles Rams", "NBA Basketball: Chicago Bulls at Dallas Mavericks", "Kitchen Nightmares", "PAW Patrol", "Bluey", "Gunslinger"), index.titles.map { it.title })
        assertEquals(2, index.titles[0].airings.size)
        assertEquals(7, index.channels.size)
        assertEquals("ESPN", baseName("ESPN (BACKUP)"))
        assertEquals("911nashville", squash("9-1-1: Nashville"))
    }

    @Test
    fun wordsFindTitlesDescriptionsAndChannels() {
        val games = index.shortlist(Lookup(words = listOf("dallas cowboys", "cowboys", "dallas")), now, zone)
        assertEquals("NFL Football - Dallas Cowboys at Los Angeles Rams", titleOf(games.rows.first()))
        assertEquals(listOf("fox4", "fox5"), games.rows.first().refs)
        assertTrue(games.rows.any { titleOf(it).startsWith("NBA") })
        assertTrue(games.text.contains(" | FOX 4 DALLAS, FOX 5 ATLANTA | tomorrow 4:15pm | football, sports"))
        assertTrue(games.channels.map { index.channels[it].name }.contains("NBA Dallas Mavericks"))
        // A person is found through the description.
        assertEquals(listOf("Kitchen Nightmares"), index.shortlist(Lookup(words = listOf("gordon ramsay")), now, zone).rows.map(::titleOf))
        // A channel that was named brings what is on it.
        assertEquals(listOf(6), index.shortlist(Lookup(channels = listOf("ESPN2")), now, zone).channels)
        assertTrue(index.shortlist(Lookup(words = listOf("zzzz")), now, zone).rows.isEmpty())
    }

    @Test
    fun aKindAloneNeedsEveryKindAsked() {
        assertEquals(listOf("PAW Patrol", "Bluey"), index.shortlist(Lookup(categories = listOf("children", "animated")), now, zone).rows.map(::titleOf))
        assertEquals(listOf("Gunslinger"), index.shortlist(Lookup(categories = listOf("movie")), now, zone).rows.map(::titleOf))
    }

    @Test
    fun aTimeIsOnlyUsedWhenAsked() {
        assertNull(window(Lookup(words = listOf("lakers")), now, zone))
        assertEquals(now to now + 60_000L, window(Lookup(now = true), now, zone))
        // "Tonight after 9": from 21:00 today to midnight.
        assertEquals(now + 45 * 60_000L to now + 225 * 60_000L, window(Lookup(day = "today", fromMin = 21 * 60), now, zone))
        // "Tomorrow morning".
        val morning = window(Lookup(day = "tomorrow", fromMin = 5 * 60, toMin = 12 * 60), now, zone)!!
        assertEquals(7 * hour, morning.second - morning.first)
        assertEquals("tomorrow 5:00am", whenLabel(morning.first, now, zone))
        // What is on in the asked time comes first; the rest is still offered.
        val kids = index.shortlist(Lookup(categories = listOf("children"), now = true), now, zone)
        assertEquals(listOf("PAW Patrol", "Bluey"), kids.rows.map(::titleOf))
        assertTrue(kids.text.contains("PAW Patrol | NICK | on now"))
        assertEquals("Saturday 2026-12-19 8:15pm, America/New_York", tvTime(now, zone))
    }

    @Test
    fun theWideListAddsWhatIsOnNow() {
        val narrow = index.shortlist(Lookup(words = listOf("gunslinger")), now, zone)
        val wide = index.shortlist(Lookup(words = listOf("gunslinger")), now, zone, WIDE)
        assertEquals(listOf("Gunslinger"), narrow.rows.map(::titleOf))
        assertEquals(listOf("Gunslinger", "NBA Basketball: Chicago Bulls at Dallas Mavericks", "PAW Patrol"), wide.rows.map(::titleOf))
    }

    @Test
    fun answersAreReadLeniently() {
        val l = SmartJson.lookup("""{"words":["Dallas Cowboys","cowboys"],"channels":["FOX"],"cats":["football"],"now":false,"day":"any","from":"","to":"","extra":[1,{"a":2}]}""")
        assertEquals(Lookup(words = listOf("Dallas Cowboys", "cowboys"), channels = listOf("FOX"), categories = listOf("football")), l)
        val t = SmartJson.lookup("""{"words":[],"cats":["basketball"],"now":"no","day":"Today","from":"21:00","to":"25:99"}""")
        assertEquals(Lookup(categories = listOf("basketball"), day = "today", fromMin = 1260), t)
        assertEquals(Lookup(), SmartJson.lookup("sorry, no"))
        val p = SmartJson.picks("""{"p":[[0,"high"],[3,"Medium"],[4,"sure"],["x","low"],[5]],"c":[[2,"low"]]}""")
        assertEquals(listOf(0 to Confidence.HIGH, 3 to Confidence.MEDIUM), p.programmes)
        assertEquals(listOf(2 to Confidence.LOW), p.channels)
        assertTrue(SmartJson.picks("[]").programmes.isEmpty())
        assertEquals("hi \"there\"", SmartJson.content("""{"id":"x","choices":[{"message":{"role":"assistant","content":"hi \"there\""}}],"usage":{}}"""))
        assertNull(SmartJson.content("""{"error":{"message":"no"}}"""))
        assertTrue(SmartJson.request("m", "a\nb", "say \"x\"", 5).contains(""""content":"a\nb"},{"role":"user","content":"say \"x\""}"""))
    }

    @Test
    fun onlyOfferedRowsCountAndLowHidesBehindBetter() {
        val list = index.shortlist(Lookup(words = listOf("dallas")), now, zone)
        val r = index.result(list, Picks(listOf(1 to Confidence.MEDIUM, 0 to Confidence.HIGH, 3 to Confidence.HIGH, 99 to Confidence.HIGH), listOf(2 to Confidence.LOW, 6 to Confidence.HIGH)))
        // The surest first; PAW Patrol (3) and channel 6 were never offered; the low channel hides behind the better picks.
        assertEquals(listOf("NFL Football - Dallas Cowboys at Los Angeles Rams", "NBA Basketball: Chicago Bulls at Dallas Mavericks"), r.programmes.map { it.title })
        assertEquals(listOf(Confidence.HIGH, Confidence.MEDIUM), r.programmes.map { it.confidence })
        assertTrue(r.channels.isEmpty())
        val low = index.result(list, Picks(emptyList(), listOf(2 to Confidence.LOW)))
        assertEquals(listOf("NBA Dallas Mavericks"), low.channels.map { it.name })
        assertTrue(low.onlyLow)
        assertFalse(r.onlyLow)
    }

    @Test
    fun theWideListIsAskedOnlyWhenTheShortOneGaveNothingSure() {
        val asks = ArrayList<String>()
        fun matcher(vararg answers: String?) = SmartMatcher { system, user, _ -> asks += system.take(40) + "|" + user; answers[asks.size - 1] }
        val lookup = """{"words":["dallas"],"cats":[]}"""
        // A sure pick: two asks.
        val sure = run { matcher(lookup, """{"p":[[0,"high"]],"c":[]}""").match("dallas game", index, now, zone) }!!
        assertEquals(2, asks.size)
        assertEquals(1, sure.programmes.size)
        assertTrue(asks[0].contains("TV date and time: Saturday 2026-12-19 8:15pm, America/New_York\nTyped words: \"dallas game\""))
        // Only a low pick: the wide list is asked, and its sure pick wins.
        asks.clear()
        val retried = run { matcher(lookup, """{"p":[[1,"low"]],"c":[]}""", """{"p":[[3,"medium"]],"c":[]}""").match("dallas game", index, now, zone) }!!
        assertEquals(3, asks.size)
        assertEquals(listOf("PAW Patrol"), retried.programmes.map { it.title })
        // The wide list found nothing either: the low pick stays.
        asks.clear()
        val kept = run { matcher(lookup, """{"p":[[1,"low"]],"c":[]}""", """{"p":[],"c":[]}""").match("dallas game", index, now, zone) }!!
        assertTrue(kept.onlyLow)
        // The service could not be asked.
        asks.clear()
        assertNull(run { matcher(null).match("dallas game", index, now, zone) })
        // Nothing in the guide fits: no second ask at all for the short list, one for the wide.
        asks.clear()
        val none = run { matcher("""{"words":["zzzz"]}""", """{"p":[],"c":[]}""").match("zzzz", index, now, zone) }!!
        assertTrue(none.isEmpty)
    }
}
