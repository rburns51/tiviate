package app.tiviate.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import kotlinx.coroutines.flow.first
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.sync.SyncHarness
import app.tiviate.data.sync.text
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaylistRepositoryTest {

    private val h = SyncHarness()
    private val inFlight = AtomicInteger()
    private val maxInFlight = AtomicInteger()
    private val guidesInFlight = AtomicInteger()
    private val maxGuidesInFlight = AtomicInteger()

    @After
    fun tearDown() = h.close()

    /** Holds each download open long enough that two overlapping syncs would both be inside it. */
    private fun slow(count: AtomicInteger = inFlight, max: AtomicInteger = maxInFlight, response: () -> MockResponse): () -> MockResponse = {
        max.accumulateAndGet(count.incrementAndGet(), ::maxOf)
        try {
            Thread.sleep(300)
            response()
        } finally {
            count.decrementAndGet()
        }
    }

    @Test
    fun overlappingSyncsAndGuideRefreshesRunOneAtATime() = runBlocking {
        h.routes["/list.m3u"] = slow {
            text(
                """#EXTM3U url-tvg="${h.url("/epg.xml")}"
                |#EXTINF:-1 tvg-id="a",A
                |http://h/a.m3u8
                |#EXTINF:-1 tvg-id="b",B
                |http://h/b.m3u8
                |""".trimMargin(),
            )
        }
        h.routes["/epg.xml"] = slow(guidesInFlight, maxGuidesInFlight) {
            text(
                """<tv><channel id="a"><display-name>A</display-name></channel>
                  |<programme start="20261023093000 +0000" stop="20261023113000 +0000" channel="a"><title>Now</title></programme></tv>
                """.trimMargin(),
            )
        }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        val repo = PlaylistRepository(h.db, h.http, h.playlistSyncer(), h.epgSyncer(), clock = { h.now })

        coroutineScope {
            launch(Dispatchers.IO) { repo.syncAll() } // the overdue periodic job…
            launch(Dispatchers.IO) { repo.sync(id).collect {} } // …racing the start-up sync
            launch(Dispatchers.IO) { repo.refreshGuide(id) } // …and "Update guide now"
        }

        // A playlist and a guide may load side by side (GitHub #90); two of the same kind never do.
        assertEquals("playlist downloads must never overlap", 1, maxInFlight.get())
        assertEquals("guide downloads must never overlap", 1, maxGuidesInFlight.get())
        assertEquals(2, h.db.channels().count(id))
        val ref = h.db.channels().allInPlaylist(id).first { it.name == "A" }.epgRef!!
        assertEquals(listOf("Now"), h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title })
    }

    @Test
    fun scheduledUpdateReloadsOnlyThePlaylistsThatAreDue() = runBlocking {
        val playlistHits = AtomicInteger()
        val guideHits = AtomicInteger()
        h.routes["/list.m3u"] = {
            playlistHits.incrementAndGet()
            text("#EXTM3U url-tvg=\"${h.url("/epg.xml")}\"\n#EXTINF:-1 tvg-id=\"a\",A\nhttp://h/a.m3u8\n")
        }
        h.routes["/epg.xml"] = { guideHits.incrementAndGet(); text("<tv><channel id=\"a\"><display-name>A</display-name></channel></tv>") }
        val day = 24 * 3_600_000L
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u"), epgUrl = h.url("/epg.xml"), lastSyncAt = h.now - 2 * day),
        )
        val repo = repo()

        repo.scheduledUpdate(PlaylistUpdate.WEEKLY, atStart = false, guideOnStart = true)
        assertEquals("a weekly playlist updated 2 days ago stays", 0, playlistHits.get())
        assertEquals("the guide still updates on its own interval", 1, guideHits.get())
        assertEquals(h.now - 2 * day, h.db.playlists().get(id)!!.lastSyncAt)

        repo.scheduledUpdate(PlaylistUpdate.DAILY, atStart = false, guideOnStart = true)
        assertEquals(1, playlistHits.get())
        assertEquals(1, h.db.channels().count(id))

        assertFalse("updated just now: nothing to do at start", repo.needsStartSync(PlaylistUpdate.ON_START, guideOnStart = true))
    }

    @Test
    fun guideThatIsAboutToRunOutIsFetchedAgain() = runBlocking {
        val guideHits = AtomicInteger()
        val hour = 3_600_000L
        h.routes["/list.m3u"] = { text("#EXTM3U url-tvg=\"${h.url("/epg.xml")}\"\n#EXTINF:-1 tvg-id=\"a\",A\nhttp://h/a.m3u8\n") }
        // The provider's guide ends one hour from now (10:00Z + 1 h).
        h.routes["/epg.xml"] = {
            guideHits.incrementAndGet()
            text("<tv><channel id=\"a\"><display-name>A</display-name></channel><programme start=\"20261023100000 +0000\" stop=\"20261023110000 +0000\" channel=\"a\"><title>Last</title></programme></tv>")
        }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        val repo = repo()
        repo.sync(id).collect {}
        assertEquals(1, guideHits.get())

        assertFalse("just updated: wait at least an hour", repo.refreshGuideIfRunningOut(id))
        h.now += 2 * hour
        assertTrue(repo.refreshGuideIfRunningOut(id))
        assertEquals(2, guideHits.get())
    }

    private fun repo(deleteWaitMs: Long = 10_000) =
        PlaylistRepository(h.db, h.http, h.playlistSyncer(), h.epgSyncer(), clock = { h.now }, deleteWaitMs = deleteWaitMs)

    /** A download that hangs until the test lets it go (at most 15 s). */
    private fun held(gate: java.util.concurrent.CountDownLatch, response: () -> MockResponse): () -> MockResponse = {
        gate.await(15, java.util.concurrent.TimeUnit.SECONDS)
        response()
    }

    private val oneChannel = "#EXTM3U\n#EXTINF:-1 tvg-id=\"a\",A\nhttp://h/a.m3u8\n"

    /** GitHub #90: a big guide still downloading held up Delete (and every other playlist) until it ended. */
    @Test
    fun deletingAPlaylistDoesNotWaitForAGuideDownload() = runBlocking {
        val gate = java.util.concurrent.CountDownLatch(1)
        h.routes["/list.m3u"] = { text("#EXTM3U url-tvg=\"${h.url("/epg.xml")}\"\n#EXTINF:-1 tvg-id=\"a\",A\nhttp://h/a.m3u8\n") }
        h.routes["/epg.xml"] = held(gate) { text("<tv><channel id=\"a\"><display-name>A</display-name></channel></tv>") }
        val repo = repo()
        val id = repo.addM3uUrl("P", h.url("/list.m3u"), null, null)
        val sync = launch(Dispatchers.IO) { repo.sync(id).collect {} }
        while (h.db.channels().count(id) == 0) kotlinx.coroutines.delay(20) // the channels are in; the guide hangs
        try {
            kotlinx.coroutines.withTimeout(3_000) { repo.delete(id) }
            assertEquals(null, h.db.playlists().get(id))
        } finally {
            gate.countDown()
            sync.join()
        }
    }

    /** GitHub #90: a new playlist waited on "Connecting to your provider" while another one's guide downloaded. */
    @Test
    fun aNewPlaylistLoadsWhileAnotherOnesGuideDownloads() = runBlocking {
        val gate = java.util.concurrent.CountDownLatch(1)
        h.routes["/first.m3u"] = { text("#EXTM3U url-tvg=\"${h.url("/epg.xml")}\"\n#EXTINF:-1 tvg-id=\"a\",A\nhttp://h/a.m3u8\n") }
        h.routes["/epg.xml"] = held(gate) { text("<tv><channel id=\"a\"><display-name>A</display-name></channel></tv>") }
        h.routes["/second.m3u"] = { text(oneChannel) }
        val repo = repo()
        val first = repo.addM3uUrl("First", h.url("/first.m3u"), null, null)
        val second = repo.addM3uUrl("Second", h.url("/second.m3u"), null, null)
        val sync = launch(Dispatchers.IO) { repo.sync(first).collect {} }
        while (h.db.channels().count(first) == 0) kotlinx.coroutines.delay(20)
        try {
            kotlinx.coroutines.withTimeout(3_000) { repo.syncChannels(second) }
            assertEquals(1, h.db.channels().count(second))
        } finally {
            gate.countDown()
            sync.join()
        }
    }

    /** GitHub #90: a playlist that never finishes loading (a stuck link, a JPG picked as the file) can still be deleted. */
    @Test
    fun aPlaylistThatNeverFinishesLoadingCanStillBeDeleted() = runBlocking {
        val gate = java.util.concurrent.CountDownLatch(1)
        h.routes["/stuck.m3u"] = held(gate) { text(oneChannel) }
        val repo = repo(deleteWaitMs = 300)
        val id = repo.addM3uUrl("Stuck", h.url("/stuck.m3u"), null, null)
        val sync = launch(Dispatchers.IO) { runCatching { repo.syncChannels(id) } }
        kotlinx.coroutines.delay(200) // the download is hanging now
        try {
            kotlinx.coroutines.withTimeout(3_000) { repo.delete(id) }
            assertEquals(null, h.db.playlists().get(id))
        } finally {
            gate.countDown()
            sync.join()
        }
        // The load that ended after the delete left nothing behind.
        assertEquals(0, h.db.channels().count(id))
    }

    @Test
    fun editingAPlaylistKeepsItsFavoritesAndUsesTheNewDetails() = runBlocking {
        h.routes["/old.m3u"] = { text("#EXTM3U\n#EXTINF:-1 tvg-id=\"a\",A\nhttp://h/a.m3u8?t=old\n") }
        h.routes["/new.m3u"] = { text("#EXTM3U\n#EXTINF:-1 tvg-id=\"a\",A\nhttp://h/a.m3u8?t=new\n") }
        val repo = repo()
        val id = repo.addM3uUrl("Old", h.url("/old.m3u"), null, null)
        repo.sync(id).collect {}
        h.db.favorites().toggle(id, h.db.channels().allInPlaylist(id).single().stableKey, 1)

        repo.updateM3uUrl(id, "New name", h.url("/new.m3u"), epgUrl = null, userAgent = "UA/2")
        h.now += 1_000
        repo.sync(id).collect {}

        val p = h.db.playlists().get(id)!!
        assertEquals("New name", p.name)
        assertEquals(h.url("/new.m3u"), p.url)
        assertEquals("UA/2", p.userAgent)
        assertTrue(h.db.channels().allInPlaylist(id).single().streamUrl.endsWith("t=new"))
        assertEquals("favorites survive the edit", 1, h.db.favorites().observeKeys(id).first().size)
    }

    /** A get.php link's films can only play with its login: a link edited to something else takes them away. */
    @Test
    fun editingAPanelLinkToAnotherLinkDropsItsFilmsAndSeries() = runBlocking {
        val repo = repo()
        val id = repo.addM3uUrl("Panel", "http://panel.example/get.php?username=u&password=p&type=m3u", null, null)
        h.db.vod().upsertMoviesBlocking(listOf(app.tiviate.data.db.MovieEntity(id, 1, "Film", null, null, null, "mp4", null, 0, 1)))
        h.db.vod().upsertSeriesBlocking(listOf(app.tiviate.data.db.SeriesEntity(id, 9, "Show", null, null, null, null, null, null, 0, 1)))

        repo.updateM3uUrl(id, "Panel", "http://panel2.example/get.php?username=u&password=q", epgUrl = null, userAgent = null)
        assertTrue("another panel link keeps them until its next update", h.db.vod().movie(id, 1) != null)

        repo.updateM3uUrl(id, "Panel", "http://other.example/list.m3u", epgUrl = null, userAgent = null)
        assertEquals(null, h.db.vod().movie(id, 1))
        assertEquals(null, h.db.vod().seriesItem(id, 9))
    }

    @Test
    fun editingAnXtreamLoginStoresTheNewServerAndPassword() = runBlocking {
        val repo = repo()
        val id = repo.addXtream("X", XtreamCredentials("old.host", "u", "p1"), preferHls = false)
        repo.updateXtream(id, "Home", XtreamCredentials("http://new.host:8080/", " u2 ", "p2"))
        val p = h.db.playlists().get(id)!!
        assertEquals("Home", p.name)
        assertEquals("http://new.host:8080", p.xtreamServer)
        assertEquals("u2", p.xtreamUser)
        assertEquals("p2", p.xtreamPass)
    }

    @Test
    fun xtreamUserAgentAndStreamFormatAreSavedAndEditable() = runBlocking {
        val repo = repo()
        val id = repo.addXtream("X", XtreamCredentials("h", "u", "p"), preferHls = false, userAgent = "Box/1")
        assertEquals("Box/1", h.db.playlists().get(id)!!.userAgent)
        repo.updateXtream(id, "X", XtreamCredentials("h", "u", "p"), preferHls = true, userAgent = " ")
        val p = h.db.playlists().get(id)!!
        assertTrue(p.preferHls)
        assertEquals("blank clears it", null, p.userAgent)
    }

    @Test
    fun guideSourcesCanBeRenamed() = runBlocking {
        val repo = repo()
        val src = repo.addEpgSource("http://epg.example/guide.xml")
        assertEquals("epg.example", h.db.epg().source(src)!!.name)
        repo.renameEpgSource(src, "  My guide ")
        assertEquals("My guide", h.db.epg().source(src)!!.name)
        repo.renameEpgSource(src, "   ")
        assertEquals("an empty name is ignored", "My guide", h.db.epg().source(src)!!.name)
    }

    @Test
    fun movingPlaylistsKeepsNewOnesLastAndTurningOneOffIsSaved() = runBlocking {
        val repo = repo()
        suspend fun add(name: String) = h.db.playlists().insert(PlaylistEntity(name = name, type = PlaylistType.M3U_URL, url = name))
        suspend fun order() = h.db.playlists().all().map { it.name }
        val a = add("A"); add("B"); val c = add("C")
        repo.move(c, up = true)
        assertEquals(listOf("A", "C", "B"), order())
        repo.move(a, up = true) // already first
        assertEquals(listOf("A", "C", "B"), order())
        add("D")
        assertEquals(listOf("A", "C", "B", "D"), order())

        repo.setEnabled(c, on = false)
        assertFalse(h.db.playlists().get(c)!!.enabled)
        repo.setEnabled(c, on = true)
        assertTrue(h.db.playlists().get(c)!!.enabled)
    }

    @Test
    fun clearingTheGuideLoadsItAgainAndUnmatchedChannelsAreListed() = runBlocking {
        val guideHits = AtomicInteger()
        h.routes["/list.m3u"] = { text("#EXTM3U url-tvg=\"${h.url("/epg.xml")}\"\n#EXTINF:-1 tvg-id=\"a\",A\nhttp://h/a.m3u8\n#EXTINF:-1,Nothing Matches\nhttp://h/b.m3u8\n") }
        h.routes["/epg.xml"] = {
            guideHits.incrementAndGet()
            text("<tv><channel id=\"a\"><display-name>A</display-name></channel><programme start=\"20261023100000 +0000\" stop=\"20261023110000 +0000\" channel=\"a\"><title>Show</title></programme></tv>")
        }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        val repo = repo()
        repo.sync(id).collect {}
        assertEquals(listOf("Nothing Matches"), h.db.channels().withoutGuide(id).map { it.name })

        repo.clearGuide(id)
        assertEquals(2, guideHits.get())
        val ref = h.db.channels().allInPlaylist(id).first { it.name == "A" }.epgRef!!
        assertEquals(listOf("Show"), h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title })
    }

    /**
     * "Tidier channel names" hides every separator row in one UPDATE ... IN (ids): with more ids than SQLite takes as
     * variables it threw and closed Tiviate (999 on Android 11 and older; 33,000 is past even the newer 32,766).
     */
    @Test
    fun tidierNamesHidesAPlaylistWithVeryManySeparators() = runBlocking {
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "http://h/p.m3u"))
        fun row(i: Int, name: String) = app.tiviate.data.db.ChannelEntity(
            playlistId = id, stableKey = "k$i", number = i, name = name, groupName = "G", logoUrl = null, streamUrl = "http://h/$i",
            tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
            catchupDays = null, sortIndex = i, syncStamp = 1,
        )
        val separators = 33_000
        h.db.channels().insertAll((1..separators).map { row(it, "##### UK $it #####") } + row(separators + 1, "BBC One"))
        fun hidden() = h.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM channel WHERE hidden = 1").use { it.moveToFirst(); it.getInt(0) }

        repo().applyPlainNames(true)
        assertEquals(separators, hidden())
        repo().applyPlainNames(false)
        assertEquals("shown again", 0, hidden())
    }

    @Test
    fun addedGuideLinksCanBeMovedUpAndDown() = runBlocking {
        val repo = repo()
        val one = repo.addEpgSource("http://one/guide.xml")
        repo.addEpgSource("http://two/guide.xml")
        val three = repo.addEpgSource("http://three/guide.xml")
        suspend fun order() = repo.epgSources.first().map { it.id }
        repo.moveEpgSource(three, up = true)
        assertEquals(listOf(one, three, one + 1), order())
        repo.moveEpgSource(one, up = true) // already first
        assertEquals(listOf(one, three, one + 1), order())
    }
}
