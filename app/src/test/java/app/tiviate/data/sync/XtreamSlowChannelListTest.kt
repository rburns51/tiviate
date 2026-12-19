package app.tiviate.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A big panel builds its whole channel list before it sends the first byte, and a group turned on at the provider makes the
 * list bigger. The shared client gives up after 20 s without data, so such a panel's channels (and the new group) never loaded.
 * Here the shared client waits 1 s and the panel 3 s: the channel list must still load.
 */
@RunWith(AndroidJUnit4::class)
class XtreamSlowChannelListTest {

    private val h = SyncHarness()

    @After
    fun tearDown() = h.close()

    @Test
    fun aPanelSlowToStartItsChannelListStillLoads() = runBlocking {
        h.routes["/player_api.php?username=u&password=p"] = { text("""{"user_info":{"auth":1,"allowed_output_formats":["ts"]}}""") }
        h.routes["/player_api.php?username=u&password=p&action=get_live_categories"] = {
            text("""[{"category_id":"1","category_name":"News"},{"category_id":"7","category_name":"Extra"}]""")
        }
        h.routes["/player_api.php?username=u&password=p&action=get_live_streams"] = {
            text("""[{"stream_id":1,"name":"One","category_id":"1"},{"stream_id":2,"name":"Two","category_id":"7"}]""")
                .setHeadersDelay(3, TimeUnit.SECONDS)
        }
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"),
        )
        val impatient = OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build()
        PlaylistSyncer(h.db, impatient, openLocal = { File(it).inputStream() }, clock = { h.now }).sync(id)

        assertEquals(listOf("News", "Extra"), h.db.channels().categories(id).first().mapNotNull { it.name })
        assertEquals(null, h.db.playlists().get(id)?.lastError)
    }
}
