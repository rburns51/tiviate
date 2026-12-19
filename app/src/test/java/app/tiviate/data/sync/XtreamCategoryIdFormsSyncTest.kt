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
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Panels write the same category id in different ways in their two lists (7, "7", 7.0, "07", " 7 "). Matched as text, a
 * stream's group was not found, so a new group (and, after a panel update, every group) was missing from the group list.
 */
@RunWith(AndroidJUnit4::class)
class XtreamCategoryIdFormsSyncTest {

    private val h = SyncHarness()

    @After
    fun tearDown() = h.close()

    private fun serve(categories: String, streams: String) {
        h.routes["/player_api.php?username=u&password=p"] = { text("""{"user_info":{"auth":1,"allowed_output_formats":["ts"]}}""") }
        h.routes["/player_api.php?username=u&password=p&action=get_live_categories"] = { text(categories) }
        h.routes["/player_api.php?username=u&password=p&action=get_live_streams"] = { text(streams) }
    }

    @Test
    fun aCategoryIdWrittenAnotherWayStillFindsItsGroup() = runBlocking {
        serve("""[{"category_id":"1","category_name":"News"}]""", """[{"stream_id":1,"name":"One","category_id":"1"}]""")
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"),
        )
        h.playlistSyncer().sync(id)

        // A new group, and the panel now writes its ids as numbers in one list and as other text in the other.
        serve(
            """[{"category_id":1,"category_name":"News"},{"category_id":7,"category_name":"Extra"}]""",
            """[{"stream_id":1,"name":"One","category_id":1.0},{"stream_id":2,"name":"Two","category_id":"07"},
               {"stream_id":3,"name":"Three","category_id":" 7 "},{"stream_id":4,"name":"Four","category_id":7}]""",
        )
        h.now += 1_000
        h.playlistSyncer().sync(id)

        assertEquals(listOf("News", "Extra"), h.db.channels().categories(id).first().mapNotNull { it.name })
        val repo = ChannelRepository(h.db, clock = { h.now })
        assertEquals(listOf("One"), repo.list(id, Category.Group("News")).map { it.name })
        assertEquals(listOf("Two", "Three", "Four"), repo.list(id, Category.Group("Extra")).map { it.name })
    }

    /** Two different categories whose ids only differ in how they are written ("07" and "7", "a" and " a") stay two groups. */
    @Test
    fun categoriesWhoseIdsOnlyLookAlikeStaySeparate() = runBlocking {
        serve(
            """[{"category_id":"07","category_name":"Zero Seven"},{"category_id":"7","category_name":"Seven"},{"category_id":"a","category_name":"Letter"},{"category_id":" a","category_name":"Spaced"}]""",
            """[{"stream_id":1,"name":"One","category_id":"07"},{"stream_id":2,"name":"Two","category_id":"7"},
               {"stream_id":3,"name":"Three","category_id":"a"},{"stream_id":4,"name":"Four","category_id":" a"}]""",
        )
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"),
        )
        h.playlistSyncer().sync(id)
        assertEquals(listOf("Zero Seven", "Seven", "Letter", "Spaced"), h.db.channels().categories(id).first().mapNotNull { it.name })
        val repo = ChannelRepository(h.db, clock = { h.now })
        assertEquals(listOf("One"), repo.list(id, Category.Group("Zero Seven")).map { it.name })
        assertEquals(listOf("Two"), repo.list(id, Category.Group("Seven")).map { it.name })
        assertEquals(listOf("Four"), repo.list(id, Category.Group("Spaced")).map { it.name })
    }

    /** category_ids written another way than the categories list ("07", 7.0) still finds each group, with one key per group. */
    @Test
    fun categoryIdsWrittenAnotherWayFindTheirGroups() = runBlocking {
        serve(
            """[{"category_id":"1","category_name":"News"},{"category_id":"7","category_name":"Extra"}]""",
            """[{"stream_id":1,"name":"One","category_ids":["01",7.0]},{"stream_id":2,"name":"Two","category_id":" 7 ","category_ids":["07"]}]""",
        )
        val id = h.db.playlists().insert(
            PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"),
        )
        h.playlistSyncer().sync(id)
        val repo = ChannelRepository(h.db, clock = { h.now })
        assertEquals(listOf("One"), repo.list(id, Category.Group("News")).map { it.name })
        assertEquals(listOf("One", "Two"), repo.list(id, Category.Group("Extra")).map { it.name })
        assertEquals(listOf("x:1", "x:1@7", "x:2"), h.db.channels().allInPlaylist(id).map { it.stableKey }.sorted())
    }
}
