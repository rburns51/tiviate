package app.tiviate.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.Category
import app.tiviate.data.ChannelRepository
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A provider answers the playlist link with a page (account expired, log in) that has a link alone on a line.
 * That link must not become the playlist's only channel: the refresh fails, says so, and keeps the channels.
 */
@RunWith(AndroidJUnit4::class)
class M3uPageInsteadOfListTest {

    private val h = SyncHarness()
    private val channels = ChannelRepository(h.db, clock = { 1_000L })

    @After
    fun tearDown() = h.close()

    private val list = "#EXTM3U\n" +
        "#EXTINF:-1 tvg-id=\"one.tv\" group-title=\"Group A\",One\nhttp://h/s/1.ts\n" +
        "#EXTINF:-1 group-title=\"Group A\",Two\nhttp://h/s/2.ts\n"

    private suspend fun groups(id: Long) = channels.groups(id).first().map { it.name }

    private fun pageCase(page: String) = runBlocking {
        h.routes["/list.m3u"] = { text(list) }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.playlistSyncer().sync(id)
        val one = h.db.channels().allInPlaylist(id).first { it.name == "One" }
        channels.setHidden(id, listOf(one.stableKey), true)

        h.routes["/list.m3u"] = { text(page) }
        h.now += 1_000
        assertTrue("the refresh fails", runCatching { h.playlistSyncer().sync(id) }.isFailure)
        assertNotNull("and says so", h.db.playlists().get(id)!!.lastError)
        assertEquals(listOf("Group A"), groups(id))
        assertEquals(listOf("Two"), channels.list(id, Category.Group("Group A")).map { it.name })
        assertEquals(2, h.db.channels().count(id))

        // The provider is back, with a new group: it shows, and the viewer's set-up is still there.
        h.routes["/list.m3u"] = { text(list + "#EXTINF:-1 group-title=\"Group New\",Three\nhttp://h/s/3.ts\n") }
        h.now += 1_000
        h.playlistSyncer().sync(id)
        assertNull(h.db.playlists().get(id)!!.lastError)
        assertEquals(listOf("Group A", "Group New"), groups(id))
        assertTrue(h.db.channels().byKey(id, one.stableKey)!!.hidden)
    }

    @Test
    fun aTextPageWithALinkKeepsTheChannels() =
        pageCase("Your subscription has expired.\nRenew it here:\nhttps://provider.example/renew\n")

    @Test
    fun anHtmlPageWithALinkOnItsOwnLineKeepsTheChannels() =
        pageCase("<!DOCTYPE html>\n<html><body>\n<p>Please log in again</p>\nhttps://provider.example/login\n</body></html>\n")
}
