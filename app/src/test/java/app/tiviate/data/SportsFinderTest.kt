package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.match.SportsGames
import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.Leagues
import app.tiviate.core.sports.Side
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Sports on now from the guide: one card per game, live games first, no placeholders. */
@RunWith(AndroidJUnit4::class)
class SportsFinderTest {

    private val min = 60_000L
    private val at = 10 * 86_400_000L

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()

    @After
    fun tearDown() = db.close()

    private var src = 0L
    private var pid = 0L
    private var sort = 0

    private suspend fun setUp() {
        pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
    }

    private suspend fun channel(name: String, group: String = "Sports") = ChannelEntity(
        playlistId = pid, stableKey = name, number = ++sort, name = name, groupName = group, logoUrl = null, streamUrl = "s$name",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = "$src:$name", logoFallback = null,
        catchupDays = null, sortIndex = sort, syncStamp = 1,
    ).also { db.channels().insertAll(listOf(it)) }

    private suspend fun on(
        channel: String, title: String, start: Long, minutes: Long, category: String = "Sports", live: Boolean = false, uid: String? = null,
        description: String? = "About it.",
    ) = db.epg().insertProgrammes(
        listOf(
            ProgrammeEntity(
                sourceId = src, epgRef = "$src:$channel", startMs = at + start * min, stopMs = at + (start + minutes) * min, title = title,
                description = description, category = category, generation = 0, isLive = live, eventUid = uid,
            ),
        ),
    )

    private fun find(now: Long = at, teams: List<String> = emptyList(), board: List<BoardGame> = emptyList()) =
        runBlocking { SportsFinder(db, clock = { now }, guideVersion = { 1L }).find(pid, teams, board) }

    private fun side(id: String, vararg names: String) = Side(id, names.first(), names.last(), names.toList(), "0", false)

    /** A game as the scores board has it (scores on). */
    private fun espn(id: String, home: Side, away: Side, state: GameState, start: Long, league: String = "football/college-football", followed: Set<String> = emptySet()) =
        Leagues.byId(league)!!.let { l ->
            BoardGame(Game(id, league, at + start * min, null, false, state, null, "${away.name} at ${home.name}", home, away, emptyList()), l, emptyList(), followed, at)
        }

    @Test
    fun oneCardPerGameLiveGamesFirstAndNoPlaceholders() = runBlocking {
        setUp()
        for (c in listOf("Team 1", "Local 1", "Local 2", "Local 3", "Desk", "Golf", "Idle")) channel(c)
        on("Team 1", "LIVE: NFL\u1D3A\u1D49\u02B7\nPatriots at Chiefs", -10, 180, live = true, uid = "e:1")
        for (c in listOf("Local 1", "Local 2", "Local 3")) on(c, "NFL Football\nNew England Patriots at Kansas City Chiefs", -10, 180, "Sports\u001FFootball\u001FSeries", live = true)
        on("Desk", "Sports Desk", -10, 60, "Sports\u001FNews", live = true)
        on("Golf", "PGA Tour Golf", -10, 120, live = true)
        on("Idle", "Event Ended", -10, 60, description = "Event Ended")
        val found = find()
        assertEquals(listOf("Patriots at Chiefs", "PGA Tour Golf", "Sports Desk"), found.onNow.map { it.title })
        assertEquals(4, found.onNow.first().channels.size)
        assertEquals(listOf(SportsGames.LIVE_GAME, SportsGames.LIVE_EVENT, SportsGames.STUDIO), found.onNow.map { it.tier })
    }

    @Test
    fun aFollowedTeamsGameComesFirstInItsTier() = runBlocking {
        setUp()
        channel("A"); channel("B"); channel("C")
        on("A", "LIVE: NFL\nPatriots at Chiefs", -10, 180, live = true)
        on("B", "LIVE: NFL\nPatriots at Chiefs", -10, 180, live = true)
        on("C", "LIVE: NFL\nRavens at Steelers", -10, 180, live = true)
        assertEquals("Patriots at Chiefs", find().onNow.first().title)
        assertEquals("Ravens at Steelers", find(teams = listOf("Pittsburgh Steelers")).onNow.first().title)
    }

    @Test
    fun aLiveGameRunningOverStaysWhileItsChannelShowsAPlaceholder() = runBlocking {
        setUp()
        channel("A"); channel("B")
        on("A", "LIVE: NFL\nPatriots at Chiefs", -200, 190, live = true)
        on("A", "Event Ended", -10, 60)
        on("B", "LIVE: NHL\nSabres at Penguins", -200, 190, live = true)
        on("B", "NHL Tonight", -10, 60, "Sports\u001FTalk")
        assertEquals(listOf("Patriots at Chiefs", "NHL Tonight"), find().onNow.map { it.title })
        assertEquals(listOf("NHL Tonight"), find(at + 25 * min).onNow.map { it.title })
    }

    @Test
    fun eventChannelsThatSayTheEventIsOverGo() = runBlocking {
        setUp()
        channel("PPV 1: Arsenal v Chelsea", "PPV")
        channel("PPV 2: Leeds v Hull", "PPV")
        channel("PPV 3: Bills v Jets", "PPV")
        on("PPV 1: Arsenal v Chelsea", "Event Ended", -10, 60, description = "Event Ended")
        on("PPV 2: Leeds v Hull", "Leeds v Hull", 60, 60)
        val events = find().events.map { it.name }
        assertEquals(listOf("PPV 2: Leeds v Hull", "PPV 3: Bills v Jets"), events)
        assertTrue(find().onNow.isEmpty())
    }

    private val tennessee = side("2633", "Tennessee Volunteers", "Volunteers", "Tennessee")
    private val iowa = side("2294", "Iowa Hawkeyes", "Hawkeyes", "Iowa")

    /** With scores on, the guide's names for one ESPN game ("Iowa at Tennessee", "Hawkeyes at Volunteers") are one card. */
    @Test
    fun oneCardPerEspnGameHoweverTheGuideNamesIt() = runBlocking {
        setUp()
        channel("ESPN+ 1"); channel("ABC 1"); channel("ABC 2"); channel("ESPN+ 2")
        on("ESPN+ 1", "LIVE: NCAA Football\nHawkeyes at Volunteers", -10, 210, live = true, uid = "s:20~l:23~e:401000001")
        on("ESPN+ 2", "LIVE: NCAA Football\nHawkeyes at Volunteers", -10, 210, live = true, uid = "s:20~l:23~e:401000001")
        for (c in listOf("ABC 1", "ABC 2")) on(c, "CFP First Round\nIowa at Tennessee", -10, 210, "Sports\u001FFootball\u001FSeries", live = true)
        assertEquals("without scores, two cards", 2, find().onNow.size)
        val board = listOf(espn("401000001", tennessee, iowa, GameState.LIVE, -10))
        val card = find(board = board).onNow.single()
        assertEquals(listOf("ESPN+ 1", "ABC 1", "ABC 2", "ESPN+ 2"), card.channels.map { it.name })
        assertEquals(4, card.programmeIds.size)
    }

    /** ESPN's "live" keeps a game on past its slot; its "final" ends it once the slot is over. */
    @Test
    fun overtimeFollowsEspn() = runBlocking {
        setUp()
        channel("A")
        on("A", "LIVE: NCAA Football\nHawkeyes at Volunteers", -200, 155, live = true, uid = "s:20~l:23~e:401000001")
        on("A", "SportsCenter", -45, 60, "Sports\u001FTalk")
        assertEquals(listOf("SportsCenter"), find().onNow.map { it.title })
        val live = listOf(espn("401000001", tennessee, iowa, GameState.LIVE, -200))
        assertEquals(listOf("Hawkeyes at Volunteers", "SportsCenter"), find(board = live).onNow.map { it.title })
        val over = listOf(espn("401000001", tennessee, iowa, GameState.POST, -200))
        assertEquals(listOf("SportsCenter"), find(board = over).onNow.map { it.title })
    }

    /** A followed team by ESPN's own team id, not by its name in the guide. */
    @Test
    fun aFollowedTeamByEspnsId() = runBlocking {
        setUp()
        channel("A"); channel("B"); channel("C")
        on("A", "LIVE: NCAA Football\nBulldogs at Tigers", -10, 180, live = true, uid = "s:20~l:23~e:1")
        on("B", "LIVE: NCAA Football\nBulldogs at Tigers", -10, 180, live = true, uid = "s:20~l:23~e:1")
        on("C", "LIVE: NCAA Football\nBulldogs at Wildcats", -10, 180, live = true, uid = "s:20~l:23~e:2")
        val board = listOf(
            espn("1", side("10", "Auburn Tigers", "Tigers"), side("11", "Georgia Bulldogs", "Bulldogs"), GameState.LIVE, -10),
            espn("2", side("12", "Kentucky Wildcats", "Wildcats"), side("13", "Mississippi State Bulldogs", "Bulldogs"), GameState.LIVE, -10, followed = setOf("13")),
        )
        // A name guess would pick both "Bulldogs" games; ESPN's id says which.
        assertEquals("Bulldogs at Wildcats", find(teams = listOf("Bulldogs"), board = board).onNow.first().title)
        assertEquals("Bulldogs at Tigers", find(board = board.map { it.copy(followed = emptySet()) }).onNow.first().title)
    }
}
