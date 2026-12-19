package app.tiviate.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.LibraryRepository
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibrarySyncerTest {
    private val h = SyncHarness()
    private val api = "/player_api.php?username=u&password=p&action="

    @After
    fun tearDown() = h.close()

    private fun account(): Long = runBlocking {
        h.db.playlists().insert(PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"))
    }

    private fun serve(movies: String) {
        h.routes[api + "get_vod_categories"] = { text("""[{"category_id":"2","category_name":"Drama"},{"category_id":"1","category_name":"Action"}]""") }
        h.routes[api + "get_vod_streams"] = { text(movies) }
        h.routes[api + "get_series_categories"] = { text("""[{"category_id":"5","category_name":"Crime"}]""") }
        h.routes[api + "get_series"] = { text("""[{"series_id":9,"name":"Dark","category_id":"5"}]""") }
    }

    @Test
    fun loadsMoviesAndSeriesInTheProvidersOrderAndDropsRemovedOnes() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1","container_extension":"mp4"},{"stream_id":2,"name":"Sad","category_id":"2"}]""")
        assertEquals(3, LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id))
        assertEquals("groups in the provider's order", listOf("Drama", "Action"), h.db.vod().movieCategories(id).first().map { it.name })
        assertEquals(listOf("Crime"), h.db.vod().seriesCategories(id).first().map { it.name })
        assertEquals("Dark", h.db.vod().seriesItem(id, 9)?.name)

        serve("""[{"stream_id":2,"name":"Sad (2024)","category_id":"2"}]""")
        LibrarySyncer(h.db, h.http, clock = { 200 }).sync(id)
        assertEquals(listOf("Drama"), h.db.vod().movieCategories(id).first().map { it.name })
        assertEquals("updated in place", "Sad (2024)", h.db.vod().movie(id, 2)?.name)
    }

    @Test
    fun aFailedLoadKeepsTheLists() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""")
        LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id)
        h.routes[api + "get_vod_streams"] = { text("busy", code = 503) }
        assertTrue(runCatching { LibrarySyncer(h.db, h.http, clock = { 200 }).sync(id) }.isFailure)
        assertEquals("Fast", h.db.vod().movie(id, 1)?.name)
    }

    @Test
    fun m3uPlaylistsHaveNoLibrary() = runBlocking {
        val id = h.db.playlists().insert(PlaylistEntity(name = "M", type = PlaylistType.M3U_URL, url = "http://x"))
        assertEquals(0, LibrarySyncer(h.db, h.http).sync(id))
    }

    /** An Xtream panel's M3U link (…/get.php?username=…&password=…) stays M3U, with the account's films and series. */
    @Test
    fun anXtreamPanelsM3uLinkLoadsMoviesAndSeries() = runBlocking {
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "M", type = PlaylistType.M3U_URL, url = h.url("/get.php?username=u&password=p&type=m3u_plus&output=ts")),
        )
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1","container_extension":"mp4"}]""")
        assertEquals(2, LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id))
        assertEquals("Dark", h.db.vod().seriesItem(id, 9)?.name)
        val film = h.db.vod().movie(id, 1)!!
        val p = h.db.playlists().get(id)!!
        assertEquals("films play from the panel", h.url("/movie/u/p/1.mp4"), LibraryRepository(h.db, h.http).moviePlay(p, film, 0).url)
    }

    /** The link was changed to one that isn't a panel's: its films and series can't be played any more, so they go. */
    @Test
    fun aLinkThatIsNoLongerAPanelsDropsItsTitles() = runBlocking {
        val id = h.db.playlists().insert(PlaylistEntity(name = "M", type = PlaylistType.M3U_URL, url = h.url("/get.php?username=u&password=p")))
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""")
        LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id)
        h.db.playlists().update(h.db.playlists().get(id)!!.copy(url = h.url("/list.m3u")))
        assertEquals(0, LibrarySyncer(h.db, h.http, clock = { 200 }).sync(id))
        assertEquals(0, h.db.vod().libraryCount(id).first())
    }

    /** Sam: films loaded but Series stayed empty, with nothing to say why. Each list loads on its own, and the reason is kept. */
    @Test
    fun oneListFailingStillLoadsTheOtherAndSaysWhy() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""")
        h.routes[api + "get_vod_streams"] = { text("busy", code = 503) }
        val syncer = LibrarySyncer(h.db, h.http, clock = { 100 })
        assertTrue(runCatching { syncer.sync(id) }.isFailure)
        assertEquals("series still load", "Dark", h.db.vod().seriesItem(id, 9)?.name)
        assertEquals("Movies download failed: HTTP 503", syncer.problems.value[id])

        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""")
        syncer.sync(id)
        assertEquals(null, syncer.problems.value[id])
    }

    /** An expired account answers with its status instead of the list: the titles stay, and the reason is shown. */
    @Test
    fun aRefusedLoginKeepsTheTitlesAndSaysWhy() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""")
        val syncer = LibrarySyncer(h.db, h.http, clock = { 100 })
        syncer.sync(id)
        h.routes[api + "get_vod_streams"] = { text("""{"user_info":{"auth":0,"status":"Expired"}}""") }
        h.routes[api + "get_series"] = { text("""{"user_info":{"auth":0,"status":"Expired"}}""") }
        val again = LibrarySyncer(h.db, h.http, clock = { 200 })
        assertTrue(runCatching { again.sync(id) }.isFailure)
        assertEquals("Fast", h.db.vod().movie(id, 1)?.name)
        assertEquals("Dark", h.db.vod().seriesItem(id, 9)?.name)
        assertTrue("the reason is kept", again.problems.value[id].orEmpty().contains("subscription"))
    }

    /** imd-tv idea (0.7.4): What to load. Movies off: the films go, and are not asked for; series still load. */
    @Test
    fun moviesTurnedOffAreNotLoaded() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""")
        LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id)
        h.db.playlists().update(h.db.playlists().get(id)!!.copy(loadMovies = false))
        h.routes.remove(api + "get_vod_streams") // asking for films would now fail
        assertEquals(1, LibrarySyncer(h.db, h.http, clock = { 200 }).sync(id))
        assertEquals(emptyList<String>(), h.db.vod().movieCategories(id).first().map { it.name })
        assertEquals("Dark", h.db.vod().seriesItem(id, 9)?.name)
    }

    /**
     * A panel under maintenance answers a web page, or an empty film list while it still lists its film groups: the
     * stored titles stay (as the live channels do), and the reason is kept.
     */
    @Test
    fun anEmptyAnswerKeepsTheTitlesAndSaysWhy() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""")
        LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id)
        h.routes[api + "get_vod_streams"] = { text("[]") }
        h.routes[api + "get_series"] = { text("<html><body>Down for maintenance</body></html>") }
        val again = LibrarySyncer(h.db, h.http, clock = { 200 })
        assertTrue(runCatching { again.sync(id) }.isFailure)
        assertEquals("Fast", h.db.vod().movie(id, 1)?.name)
        assertEquals("Dark", h.db.vod().seriesItem(id, 9)?.name)
        assertTrue("the reason is kept", again.problems.value[id].orEmpty().contains("were kept"))
    }

    /** A provider that really removed all its films answers a real empty list for both the films and their groups: they go. */
    @Test
    fun aRealEmptyListWithNoGroupsRemovesTheTitles() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""")
        LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id)
        h.routes[api + "get_vod_categories"] = { text("[]") }
        h.routes[api + "get_vod_streams"] = { text(" [ ]\n") }
        val again = LibrarySyncer(h.db, h.http, clock = { 200 })
        assertEquals(1, again.sync(id))
        assertEquals(null, h.db.vod().movie(id, 1))
        assertEquals("Dark", h.db.vod().seriesItem(id, 9)?.name)
        assertEquals(null, again.problems.value[id])
    }

    /** A web page for the groups too is not a real empty list: the films stay. */
    @Test
    fun anEmptyListWithUnreadableGroupsKeepsTheTitles() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""")
        LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id)
        h.routes[api + "get_vod_categories"] = { text("<html><body>Down for maintenance</body></html>") }
        h.routes[api + "get_vod_streams"] = { text("[]") }
        assertTrue(runCatching { LibrarySyncer(h.db, h.http, clock = { 200 }).sync(id) }.isFailure)
        assertEquals("Fast", h.db.vod().movie(id, 1)?.name)
    }

    /** A provider with no films at all (nothing stored yet) still loads: its series come, and nothing is reported. */
    @Test
    fun aProviderWithNoFilmsStillLoads() = runBlocking {
        val id = account()
        serve("[]")
        val syncer = LibrarySyncer(h.db, h.http, clock = { 100 })
        assertEquals(1, syncer.sync(id))
        assertEquals("Dark", h.db.vod().seriesItem(id, 9)?.name)
        assertEquals(null, syncer.problems.value[id])
    }

    @Test
    fun filmGroupsFailingToLoadKeepEveryTitlesGroup() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"},{"stream_id":2,"name":"Sad","category_id":"2"}]""")
        LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id)
        // The viewer hid the "Action" films.
        h.db.vod().addMark(app.tiviate.data.db.VodMarkEntity(id, "mcat:Action", 2, 1))
        assertEquals(listOf("Drama"), h.db.vod().movieCategories(id).first().map { it.name })

        // The panel answers its film groups with an error object or an empty list once; the films come as usual, with a new one.
        for (answer in listOf("""{"user_info":{"auth":0}}""", """{"error":"busy"}""", "[]")) {
            h.routes[api + "get_vod_categories"] = { text(answer) }
            h.routes[api + "get_vod_streams"] = {
                text("""[{"stream_id":1,"name":"Fast","category_id":"1"},{"stream_id":2,"name":"Sad","category_id":"2"},{"stream_id":3,"name":"Faster","category_id":"1"}]""")
            }
            LibrarySyncer(h.db, h.http, clock = { 200 }).sync(id)
            assertEquals("groups kept for '$answer'", "Action", h.db.vod().movie(id, 1)?.category)
            assertEquals("Drama", h.db.vod().movie(id, 2)?.category)
            assertEquals("a new film of a known group joins it", "Action", h.db.vod().movie(id, 3)?.category)
            assertEquals("the hidden group stays hidden", listOf("Drama"), h.db.vod().movieCategories(id).first().map { it.name })
        }

        // Next time the groups come again: the provider's names and order apply as before.
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"},{"stream_id":2,"name":"Sad","category_id":"2"}]""")
        LibrarySyncer(h.db, h.http, clock = { 300 }).sync(id)
        assertEquals(listOf("Drama"), h.db.vod().movieCategories(id).first().map { it.name })
        assertEquals(listOf("Drama", "Action"), h.db.vod().movieGroups(id).first().map { it.name })
    }

    @Test
    fun seriesGroupsFailingToLoadKeepEverySeriesGroup() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""")
        LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id)
        h.routes[api + "get_series_categories"] = { text("""{"error":"busy"}""") }
        LibrarySyncer(h.db, h.http, clock = { 200 }).sync(id)
        assertEquals("Crime", h.db.vod().seriesItem(id, 9)?.category)
        assertEquals(listOf("Crime"), h.db.vod().seriesCategories(id).first().map { it.name })
    }

    @Test
    fun aProviderThatNeverHadGroupsStillLoads() = runBlocking {
        val id = account()
        h.routes[api + "get_vod_categories"] = { text("[]") }
        h.routes[api + "get_vod_streams"] = { text("""[{"stream_id":1,"name":"Fast","category_id":"1"}]""") }
        h.routes[api + "get_series_categories"] = { text("[]") }
        h.routes[api + "get_series"] = { text("[]") }
        val reports = ArrayList<String>()
        app.tiviate.data.EventLog.onProblem = { reports += it }
        try {
            assertEquals(1, LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id))
            assertEquals(1, LibrarySyncer(h.db, h.http, clock = { 200 }).sync(id))
        } finally {
            app.tiviate.data.EventLog.onProblem = null
        }
        assertEquals(null, h.db.vod().movie(id, 1)?.category)
        assertEquals("nothing to report", emptyList<String>(), reports)
    }

    @Test
    fun filmsWithoutAGroupStayAfterTheKeptGroups() = runBlocking {
        val id = account()
        serve("""[{"stream_id":1,"name":"Fast","category_id":"1"},{"stream_id":2,"name":"Sad","category_id":"2"},{"stream_id":3,"name":"Odd"}]""")
        LibrarySyncer(h.db, h.http, clock = { 100 }).sync(id)
        val before = h.db.vod().movieGroups(id).first().map { it.name }
        h.routes[api + "get_vod_categories"] = { text("""{"error":"busy"}""") }
        LibrarySyncer(h.db, h.http, clock = { 200 }).sync(id)
        assertEquals(listOf("Drama", "Action", null), before)
        assertEquals(before, h.db.vod().movieGroups(id).first().map { it.name })
    }
}
