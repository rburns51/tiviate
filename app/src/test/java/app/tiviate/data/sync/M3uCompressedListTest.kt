package app.tiviate.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.ChannelRepository
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import java.io.File
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A playlist served or saved gzip-compressed (an .m3u.gz, or a link answering with gzip bytes and no Content-Encoding,
 * as guide links often do) read as no channels at all: every refresh failed with "try again later" and a group the
 * provider added never came in.
 */
@RunWith(AndroidJUnit4::class)
class M3uCompressedListTest {

    private val h = SyncHarness()
    private val channels = ChannelRepository(h.db, clock = { 1_000L })

    @After
    fun tearDown() = h.close()

    private val list = "#EXTM3U\n#EXTINF:-1 group-title=\"Group A\",One\nhttp://h/s/1.ts\n"
    private val withNewGroup = list + "#EXTINF:-1 group-title=\"Group New\",Two\nhttp://h/s/2.ts\n"

    private suspend fun groups(id: Long) = channels.groups(id).first().map { it.name }

    @Test
    fun aLinkThatTurnsToGzipBringsTheNewGroup() = runBlocking {
        h.routes["/list.m3u"] = { text(list) }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.playlistSyncer().sync(id)

        h.routes["/list.m3u"] = { gzipOctet(withNewGroup) }
        h.now += 1_000
        h.playlistSyncer().sync(id)
        assertNull(h.db.playlists().get(id)!!.lastError)
        assertEquals(listOf("Group A", "Group New"), groups(id))
    }

    @Test
    fun aGzipFileLoads() = runBlocking {
        val file = File.createTempFile("list", ".m3u.gz").apply { deleteOnExit() }
        GZIPOutputStream(file.outputStream()).use { it.write(withNewGroup.toByteArray()) }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_FILE, url = file.path))
        h.playlistSyncer().sync(id)
        assertEquals(listOf("Group A", "Group New"), groups(id))
    }
}
