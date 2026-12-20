package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.smart.Confidence
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.ui.search.headingCase
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Sedate TV's Smart Match against a local server standing in for OpenRouter. */
@RunWith(AndroidJUnit4::class)
class SmartSearchTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java).allowMainThreadQueries().build()
    private val store = SettingsStore.forFile(
        File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "settings-smart-${System.nanoTime()}.preferences_pb"),
    )
    private val server = MockWebServer()
    private val asked = CopyOnWriteArrayList<RecordedRequest>()
    private val bodies = CopyOnWriteArrayList<String>()
    /** The model's answers in turn: the words to look up, then the picks. */
    private val answers = ArrayDeque<String>()
    private var keyAnswer = 200
    private var now = 1_797_729_300_000L
    private val smart = SmartSearch(db, OkHttpClient(), store, clock = { now })
    private val real = SmartEndpoints.openRouter
    private val hour = 3_600_000L

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request
                if (request.path == "/v1/key") return MockResponse().setResponseCode(keyAnswer).setBody("{}")
                bodies += request.body.readUtf8()
                val text = answers.removeFirstOrNull() ?: return MockResponse().setResponseCode(500)
                return MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":${app.tiviate.core.smart.SmartJson.quote(text)}}}]}""")
            }
        }
        server.start()
        SmartEndpoints.openRouter = server.url("/v1").toString()
    }

    @After
    fun tearDown() {
        SmartEndpoints.openRouter = real
        server.shutdown()
        db.close()
    }

    private suspend fun seed(): Long {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        db.channels().insertAll(
            listOf("FOX 4 DALLAS" to "$src:fox4", "NFL Dallas Cowboys" to "$src:nfl", "NFL Dallas Cowboys (BK 1)" to "$src:nfl", "NICK" to "$src:nick").mapIndexed { i, (name, ref) ->
                ChannelEntity(
                    playlistId = pid, stableKey = name, number = i + 1, name = name, groupName = "G", logoUrl = null, streamUrl = "s$i",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = ref, logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        fun programme(ref: String, title: String, start: Long, category: String? = null) =
            ProgrammeEntity(sourceId = src, epgRef = "$src:$ref", startMs = start, stopMs = start + 2 * hour, title = title, category = category, generation = 0)
        db.epg().insertProgrammes(
            listOf(
                programme("fox4", "NFL Football\nDallas Cowboys at Los Angeles Rams", now + 20 * hour, "Sports"),
                programme("nfl", "No Event Today", now - hour),
                programme("nick", "PAW Patrol", now - hour, "Children"),
                programme("nick", "Bluey", now + 30 * hour, "Children"),
                programme("else", "On A Channel Nobody Has", now),
            ),
        )
        return pid
    }

    @Test
    fun noKeyNoSmartMatchAndNothingIsSent() = runBlocking {
        val pid = seed()
        assertFalse(smart.available.first())
        assertNull(smart.match("dallas game", listOf(pid)))
        smart.warm(listOf(pid))
        assertEquals(MetaRepository.KeyCheck.Missing, smart.check())
        assertEquals(0, asked.size)
    }

    @Test
    fun theModelPicksFromTheViewersOwnGuide() = runBlocking {
        assumeTrue("Smart Match is Sedate TV's (-Psedate)", app.tiviate.BuildConfig.SEDATE)
        val pid = seed()
        store.update { it.copy(openRouterKey = " sk-test ") }
        assertTrue(smart.available.first())
        answers += """{"words":["dallas cowboys","cowboys","dallas"],"cats":[],"now":false,"day":"any"}"""
        answers += """{"p":[[1,"high"],[0,"low"],[7,"high"]],"c":[[1,"medium"]]}"""
        val found = smart.match("Dallas game", listOf(pid))!!
        // The title on one line, on the viewer's channel, with the showing's times; a row that was not offered (0) is dropped.
        val hit = found.programmes.single()
        assertEquals("NFL Football - Dallas Cowboys at Los Angeles Rams", hit.hit.programme.title)
        assertEquals("FOX 4 DALLAS", hit.hit.channel.name)
        assertEquals(now + 20 * hour, hit.hit.programme.startMs)
        assertEquals(Confidence.HIGH, hit.confidence)
        // The backup folds into its channel, and the channel found is the one in the list.
        assertEquals(listOf("NFL Dallas Cowboys" to Confidence.MEDIUM), found.channels.map { it.channel.name to it.confidence })
        // Two asks, each with the key, the default model, and the TV's date, time and time zone.
        assertEquals(2, bodies.size)
        assertEquals("Bearer sk-test", asked.first().getHeader("Authorization"))
        assertTrue(bodies.all { it.contains(""""model":"openai/gpt-6-luna"""") && it.contains("TV date and time: ") && it.contains(java.util.TimeZone.getDefault().id) })
        assertTrue(bodies[0].contains("""Typed words: \"Dallas game\""""))
        // The short list: the game and the channels, not the whole guide, the filler row or a channel nobody has.
        assertTrue(bodies[1].contains("1 | NFL Football - Dallas Cowboys at Los Angeles Rams | FOX 4 DALLAS | "))
        assertTrue(bodies[1].contains("1 | NFL Dallas Cowboys | G"))
        assertFalse(bodies[1].contains("PAW Patrol") || bodies[1].contains("No Event Today") || bodies[1].contains("Nobody Has") || bodies[1].contains("(BK 1)"))
        // The same words again within ten minutes: the same answer, nothing asked.
        assertEquals(found, smart.match("  dallas GAME ", listOf(pid)))
        assertEquals(2, bodies.size)
        // Later they are asked again; the service failing is no answer, not an empty one.
        now += SmartSearch.ANSWER_MS + 1
        assertNull(smart.match("dallas game", listOf(pid)))
    }

    @Test
    fun theModelNamedInSettingsIsAsked() = runBlocking {
        assumeTrue(app.tiviate.BuildConfig.SEDATE)
        val pid = seed()
        store.update { it.copy(openRouterKey = "k", smartModel = "google/gemini-3.7-flash") }
        answers += """{"words":["zzzz"]}"""
        assertTrue(smart.match("zzzz", listOf(pid))!!.isEmpty)
        // Nothing on the short list: the wide list is tried once (the local server has no answer for it).
        assertEquals(2, bodies.size)
        assertTrue(bodies.all { it.contains(""""model":"google/gemini-3.7-flash"""") })
    }

    @Test
    fun theKeyIsCheckedWithARequestThatCostsNothing() = runBlocking {
        store.update { it.copy(openRouterKey = "k") }
        assertEquals(MetaRepository.KeyCheck.Works, smart.check())
        keyAnswer = 401
        assertEquals(MetaRepository.KeyCheck.Rejected, smart.check())
        assertEquals(listOf("/v1/key", "/v1/key"), asked.map { it.path })
    }

    @Test
    fun headingsAreTitleCaseInSedateEnglishOnly() {
        assertEquals("On Now & Next", headingCase("On now & next", english = true))
        assertEquals("Later This Week", headingCase("Later this week", english = true))
        assertEquals("Catch-Up", headingCase("Catch-up", english = true))
        assertEquals("Programmes You Watched", headingCase("Programmes you watched", english = true))
        assertEquals("Best of the Week", headingCase("Best of the week", english = true))
        assertEquals("The Voice", headingCase("the voice", english = true))
        assertEquals("NFL", headingCase("NFL", english = true))
        assertEquals("Later this week", headingCase("Later this week", english = false))
    }
}
