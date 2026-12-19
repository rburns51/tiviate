package app.tiviate.data.sync

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.EventLog
import app.tiviate.data.PlaylistRepository
import app.tiviate.data.PlaylistUpdate
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Viewers pressed "Update now" several times and could not tell whether anything happened (r/Tiviate, 18 Dec 2026):
 * each update now says what it changed, and the card knows an update is running even after Settings was left.
 */
@RunWith(AndroidJUnit4::class)
class UpdateReportTest {

    private val h = SyncHarness()

    @After
    fun tearDown() = h.close()

    /** A playlist of (group, channel name) pairs; the name is also the tvg-id, so a channel keeps its identity. */
    private fun m3u(vararg rows: Pair<String, String>) = buildString {
        appendLine("#EXTM3U")
        for ((group, name) in rows) {
            appendLine("""#EXTINF:-1 tvg-id="$name" group-title="$group",$name""")
            appendLine("http://h/live/$name.m3u8")
        }
    }

    private var list = ""

    private suspend fun addPlaylist(): Long {
        h.routes["/list.m3u"] = { text(list) }
        return h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
    }

    private val first = arrayOf("News" to "News One", "Sports" to "Sport Two", "Sports" to "Sport Three")

    @Test
    fun theFirstUpdateIsReportedAsAFirstLoad() = runBlocking {
        list = m3u(*first)
        val id = addPlaylist()
        val report = h.playlistSyncer().sync(id).report!!
        assertEquals(
            UpdateReport(at = h.now, firstLoad = true, channels = 3, groups = 2, added = 3, removed = 0, changed = true),
            report,
        )
    }

    @Test
    fun aSecondUpdateSaysWhichGroupsAndHowManyChannelsCameAndWent() = runBlocking {
        list = m3u(*first)
        val id = addPlaylist()
        h.playlistSyncer().sync(id)
        // The provider turned on a new group (two channels) and dropped one sports channel.
        h.now += 60_000
        list = m3u("News" to "News One", "Sports" to "Sport Two", "Kids" to "Kid A", "Kids" to "Kid B")
        val report = h.playlistSyncer().sync(id).report
        assertEquals(
            UpdateReport(
                at = h.now, firstLoad = false, channels = 4, groups = 3, added = 2, removed = 1,
                newGroups = listOf("Kids"), newGroupCount = 1, changed = true,
            ),
            report,
        )
        // And then the whole News group went.
        h.now += 1_000 // a second later: the card tells the two apart by the seconds
        list = m3u("Sports" to "Sport Two", "Kids" to "Kid A", "Kids" to "Kid B")
        assertEquals(
            UpdateReport(
                at = h.now, firstLoad = false, channels = 3, groups = 2, added = 0, removed = 1,
                removedGroups = listOf("News"), removedGroupCount = 1, changed = true,
            ),
            h.playlistSyncer().sync(id).report,
        )
        // What the viewer sees in the guide matches the report.
        assertEquals(listOf("Kids", "Sports"), h.db.channels().categories(id).first().mapNotNull { it.name }.sorted())
    }

    @Test
    fun anUpdateWithNoChangeAtTheProviderSaysSo() = runBlocking {
        list = m3u(*first)
        val id = addPlaylist()
        h.playlistSyncer().sync(id)
        h.now += 60_000
        assertEquals(
            UpdateReport(at = h.now, firstLoad = false, channels = 3, groups = 2, added = 0, removed = 0, changed = false),
            h.playlistSyncer().sync(id).report,
        )
    }

    /** Live TV turned off in "What to load": every channel goes, and the report says they were removed, none added. */
    @Test
    fun turningLiveTvOffReportsEveryChannelRemoved() = runBlocking {
        list = m3u(*first)
        val id = addPlaylist()
        h.playlistSyncer().sync(id)
        h.now += 60_000
        h.db.playlists().update(h.db.playlists().get(id)!!.copy(loadLive = false))
        val report = h.playlistSyncer().sync(id).report!!
        assertEquals(0, report.channels)
        assertEquals(0, report.added)
        assertEquals(3, report.removed)
        assertTrue(report.changed)
    }

    @Test
    fun aChannelThatMovedToAnotherGroupIsAChange() = runBlocking {
        list = m3u(*first)
        val id = addPlaylist()
        h.playlistSyncer().sync(id)
        h.now += 60_000
        list = m3u("News" to "News One", "News" to "Sport Two", "Sports" to "Sport Three")
        val report = h.playlistSyncer().sync(id).report!!
        assertEquals(0, report.added)
        assertEquals(0, report.removed)
        assertTrue("a move between groups is not \"nothing changed\"", report.changed)
    }

    @Test
    fun longListsOfGroupNamesAreCut() = runBlocking {
        list = m3u(*first)
        val id = addPlaylist()
        h.playlistSyncer().sync(id)
        h.now += 60_000
        list = m3u(*first, *Array(7) { "Group $it" to "Channel $it" })
        val report = h.playlistSyncer().sync(id).report!!
        assertEquals(5, report.newGroups.size)
        assertEquals(7, report.newGroupCount)
        assertEquals(7, report.added)
    }

    private fun held(gate: CountDownLatch, response: () -> MockResponse): () -> MockResponse = {
        gate.await(15, TimeUnit.SECONDS)
        response()
    }

    @Test
    fun theRepositoryKeepsTheLastReportAndAFailedUpdateLeavesIt() = runBlocking {
        EventLog.init(ApplicationProvider.getApplicationContext())
        list = m3u(*first)
        val id = addPlaylist()
        val repo = h.repo()
        repo.sync(id).collect {}
        val good = repo.lastUpdates.value[id]!!
        assertTrue(good.firstLoad)
        assertTrue(EventLog.text().lines().any { it.contains("$id updated") && it.contains("3 channels") })
        assertFalse("no channel or group names in the shared log", EventLog.text().contains("Sport Three") || EventLog.text().contains("Sports,"))

        h.now += 60_000
        h.routes["/list.m3u"] = { text("down", code = 500) }
        repo.sync(id).collect {}
        assertEquals("a failed update keeps the last good report", good, repo.lastUpdates.value[id])
        assertTrue(repo.updating.value.isEmpty())

        // An empty answer is a failure too: no "updated" for it.
        h.routes["/list.m3u"] = { text("#EXTM3U\n") }
        repo.sync(id).collect {}
        assertEquals(good, repo.lastUpdates.value[id])
        assertEquals(3, h.db.channels().count(id))
    }

    @Test
    fun anEmptyNewPlaylistHasNoReport() = runBlocking {
        list = "#EXTM3U\n"
        val id = addPlaylist()
        val repo = h.repo()
        repo.sync(id).collect {}
        assertNull(repo.lastUpdates.value[id])
        assertTrue(repo.updating.value.isEmpty())
    }

    @Test
    fun theRunningSetHoldsAPlaylistWhileItUpdatesAndAfterwardsIsEmpty() = runBlocking {
        list = m3u(*first)
        val id = addPlaylist()
        val repo = h.repo()

        suspend fun whileHeld(response: () -> MockResponse, start: (PlaylistRepository) -> kotlinx.coroutines.Job) {
            val gate = CountDownLatch(1)
            h.routes["/list.m3u"] = held(gate, response)
            val job = start(repo)
            withTimeout(3_000) { while (id !in repo.updating.value) delay(10) }
            gate.countDown()
            job.join()
            assertTrue(repo.updating.value.isEmpty())
        }

        // Success, failure, each way an update starts.
        whileHeld({ text(list) }) { r -> launch(Dispatchers.IO) { r.sync(id).collect {} } }
        whileHeld({ text("down", code = 500) }) { r -> launch(Dispatchers.IO) { r.sync(id).collect {} } }
        whileHeld({ text(list) }) { r -> launch(Dispatchers.IO) { r.syncChannels(id) } }
        whileHeld({ text("down", code = 500) }) { r -> launch(Dispatchers.IO) { runCatching { r.syncChannels(id) } } }
        whileHeld({ text(list) }) { r -> launch(Dispatchers.IO) { r.syncAll() } }
        h.now += 7 * 86_400_000L
        whileHeld({ text(list) }) { r -> launch(Dispatchers.IO) { r.scheduledUpdate(PlaylistUpdate.DAILY, atStart = false, guideOnStart = false) } }

        // Cancelled (Settings closed with the app): the playlist does not stay "Updating…".
        val gate = CountDownLatch(1)
        h.routes["/list.m3u"] = held(gate) { text(list) }
        val job = launch(Dispatchers.IO) { repo.sync(id).collect {} }
        withTimeout(3_000) { while (id !in repo.updating.value) delay(10) }
        job.cancel()
        gate.countDown()
        job.join()
        assertTrue(repo.updating.value.isEmpty())
    }
}
