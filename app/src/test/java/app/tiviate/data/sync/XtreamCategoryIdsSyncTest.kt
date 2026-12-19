package app.tiviate.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.Category
import app.tiviate.data.ChannelRepository
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Reddit (r/Tiviate, December 2026): a viewer turned on a new group on the provider's site and it never showed after a refresh.
 * Newer panels list a stream's groups in `category_ids` (an array), so a stream can be in several groups, and some leave
 * `category_id` empty when `category_ids` is filled.
 */
@RunWith(AndroidJUnit4::class)
class XtreamCategoryIdsSyncTest {

    private val h = SyncHarness()

    @After
    fun tearDown() = h.close()

    private fun serve(categories: String, streams: String) {
        h.routes["/player_api.php?username=u&password=p"] = { text("""{"user_info":{"auth":1,"allowed_output_formats":["ts"]}}""") }
        h.routes["/player_api.php?username=u&password=p&action=get_live_categories"] = { text(categories) }
        h.routes["/player_api.php?username=u&password=p&action=get_live_streams"] = { text(streams) }
    }

    private suspend fun addXtream(): Long = h.db.playlists().insert(
        PlaylistEntity(name = "X", type = PlaylistType.XTREAM, xtreamServer = h.url("/").trimEnd('/'), xtreamUser = "u", xtreamPass = "p"),
    )

    private suspend fun groups(id: Long) = h.db.channels().categories(id).first().mapNotNull { it.name }

    @Test
    fun aNewGroupTurnedOnShowsWithItsChannelsAndOldChannelsKeepTheirSetUp() = runBlocking {
        serve(
            """[{"category_id":"1","category_name":"News"}]""",
            """[{"stream_id":1,"name":"One","category_id":"1","category_ids":[1]},{"stream_id":2,"name":"Two","category_id":"1","category_ids":[1]}]""",
        )
        val id = addXtream()
        h.playlistSyncer().sync(id)
        h.db.favorites().toggle(id, "x:1", h.now)
        h.db.history().record(id, "x:1", h.now, watchedSec = 600)
        assertEquals(listOf("News"), groups(id))

        // The viewer turns on "Extra" on the provider's site: channel One is in it too now, and Three is only in it
        // (with an empty category_id, as some panels send it).
        serve(
            """[{"category_id":"1","category_name":"News"},{"category_id":"7","category_name":"Extra"}]""",
            """[{"stream_id":1,"name":"One","category_id":"1","category_ids":[1,7]},{"stream_id":2,"name":"Two","category_id":"1","category_ids":[1]},
               {"stream_id":3,"name":"Three","category_id":null,"category_ids":[7]},{"stream_id":4,"name":"Four","category_id":"","category_ids":["7"]}]""",
        )
        h.now += 1_000
        h.playlistSyncer().sync(id)

        assertEquals("the new group is in the group list, in the provider's order", listOf("News", "Extra"), groups(id))
        val repo = ChannelRepository(h.db, clock = { h.now })
        assertEquals(listOf("One", "Two"), repo.list(id, Category.Group("News")).map { it.name })
        assertEquals(listOf("One", "Three", "Four"), repo.list(id, Category.Group("Extra")).map { it.name })

        // One keeps its key in its first group, so its favourite and history stay attached.
        val one = h.db.channels().byKey(id, "x:1")
        assertNotNull(one)
        assertEquals("News", one!!.groupName)
        assertEquals(listOf("x:1"), repo.list(id, Category.Favorites).map { it.stableKey })
        assertEquals(listOf("x:1"), repo.list(id, Category.Recent).map { it.stableKey })
        assertTrue("the extra row plays the same stream", repo.list(id, Category.Group("Extra")).first().streamUrl == one.streamUrl)
        // One channel, one number: its row in Extra has One's number, and the channels after it keep theirs.
        assertEquals(listOf(1, 2, 3, 4), listOf("x:1@7", "x:2", "x:3", "x:4").map { h.db.channels().byKey(id, it)!!.number })
    }

    /** "Play a channel's repeats as its sources" folds repeated rows; a channel's place in a second group is not a repeat. */
    @Test
    fun aChannelInTwoGroupsIsListedInBothWithRepeatsFolded() = runBlocking {
        serve(
            """[{"category_id":"1","category_name":"News"},{"category_id":"7","category_name":"Extra"}]""",
            """[{"stream_id":1,"name":"One","category_id":"1","category_ids":[1,7]},{"stream_id":2,"name":"Two","category_id":"7"}]""",
        )
        val id = addXtream()
        h.playlistSyncer().sync(id)
        val folding = ChannelRepository(h.db, clock = { h.now }, repeatsAsSources = flowOf(true))
        assertEquals("One", folding.first(id, Category.Group("Extra"))?.name)
        assertEquals("One", folding.first(id, Category.Group("News"))?.name)
        assertTrue(folding.contains(id, Category.Group("Extra"), h.db.channels().byKey(id, "x:1")!!).not())
    }

    /** Some panels send the list as text: "[1,7]" or "1,7". */
    @Test
    fun categoryIdsGivenAsTextAreRead() = runBlocking {
        serve(
            """[{"category_id":"1","category_name":"News"},{"category_id":"7","category_name":"Extra"},{"category_id":"8","category_name":"More"}]""",
            """[{"stream_id":1,"name":"One","category_id":"","category_ids":"[1,7]"},{"stream_id":2,"name":"Two","category_ids":"7, 8"}]""",
        )
        val id = addXtream()
        h.playlistSyncer().sync(id)
        assertEquals(listOf("News", "Extra", "More"), groups(id))
        val repo = ChannelRepository(h.db, clock = { h.now })
        assertEquals(listOf("One", "Two"), repo.list(id, Category.Group("Extra")).map { it.name })
        assertEquals(listOf("Two"), repo.list(id, Category.Group("More")).map { it.name })
    }

    /** A group the provider repeats in category_ids, or one it doesn't list, adds no rows. */
    @Test
    fun repeatedOrUnknownIdsAddNoRows() = runBlocking {
        serve(
            """[{"category_id":"1","category_name":"News"}]""",
            """[{"stream_id":1,"name":"One","category_id":"1","category_ids":[1,"1",99]}]""",
        )
        val id = addXtream()
        h.playlistSyncer().sync(id)
        assertEquals(listOf("x:1"), h.db.channels().allInPlaylist(id).map { it.stableKey })
    }

    /**
     * Some panels list a stream once per group as separate items and still fill category_ids. Each item used to add the
     * stream to every group again, so the channel showed twice in each of its groups.
     */
    @Test
    fun aStreamListedOncePerGroupWithCategoryIdsShowsOnceInEachGroup() = runBlocking {
        serve(
            """[{"category_id":"1","category_name":"News"},{"category_id":"7","category_name":"Extra"}]""",
            """[{"stream_id":1,"name":"One","category_id":"1","category_ids":[1,7]},{"stream_id":2,"name":"Two","category_id":"1","category_ids":[1]},
               {"stream_id":1,"name":"One","category_id":"7","category_ids":[1,7]}]""",
        )
        val id = addXtream()
        h.playlistSyncer().sync(id)
        val repo = ChannelRepository(h.db, clock = { h.now })
        assertEquals(listOf("One", "Two"), repo.list(id, Category.Group("News")).map { it.name })
        assertEquals(listOf("One"), repo.list(id, Category.Group("Extra")).map { it.name })
        assertEquals("the repeat item takes no number of its own", listOf(1, 2), listOf("x:1", "x:2").map { h.db.channels().byKey(id, it)!!.number })
    }

    /** The same, with the item without category_ids first: the later item's list doesn't add the group again. */
    @Test
    fun aStreamListedWithoutThenWithCategoryIdsShowsOnceInEachGroup() = runBlocking {
        serve(
            """[{"category_id":"1","category_name":"News"},{"category_id":"7","category_name":"Extra"}]""",
            """[{"stream_id":3,"name":"Three","category_id":"7"},{"stream_id":3,"name":"Three","category_id":"1","category_ids":[1,7]}]""",
        )
        val id = addXtream()
        h.playlistSyncer().sync(id)
        val repo = ChannelRepository(h.db, clock = { h.now })
        assertEquals(listOf("Three"), repo.list(id, Category.Group("News")).map { it.name })
        assertEquals(listOf("Three"), repo.list(id, Category.Group("Extra")).map { it.name })
        assertEquals("the first item keeps the plain key", "Extra", h.db.channels().byKey(id, "x:3")!!.groupName)
    }

    /** The same answer twice: the same rows, keys and numbers, and a favourite set on a channel's second group stays. */
    @Test
    fun theSameAnswerTwiceKeepsTheRowsAndAFavouriteInTheSecondGroup() = runBlocking {
        serve(
            """[{"category_id":"1","category_name":"News"},{"category_id":"7","category_name":"Extra"}]""",
            """[{"stream_id":1,"name":"One","category_id":"1","category_ids":[1,7]},{"stream_id":2,"name":"Two","category_ids":[7,1]}]""",
        )
        val id = addXtream()
        h.playlistSyncer().sync(id)
        val first = h.db.channels().allInPlaylist(id).map { Triple(it.stableKey, it.groupName, it.number) }.sortedBy { it.first }
        h.db.favorites().toggle(id, "x:1@7", h.now)
        h.now += 1_000
        h.playlistSyncer().sync(id)
        val second = h.db.channels().allInPlaylist(id).map { Triple(it.stableKey, it.groupName, it.number) }.sortedBy { it.first }
        assertEquals(first, second)
        assertEquals(4, second.size)
        val repo = ChannelRepository(h.db, clock = { h.now })
        assertEquals(listOf("x:1@7"), repo.list(id, Category.Favorites).map { it.stableKey })
    }
}
