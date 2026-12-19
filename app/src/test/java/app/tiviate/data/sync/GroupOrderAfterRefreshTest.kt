package app.tiviate.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.sqlite.db.SimpleSQLiteQuery
import app.tiviate.data.ChannelQuery
import app.tiviate.data.ChannelRepository
import app.tiviate.data.PhoneOrganiser
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.ui.organise.groupReorderRows
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * After "Reorder groups" every group then present has a saved position. A group without one (new from a refresh, or
 * hidden while reordering and shown again) must sit right after the group before it in the provider's list, not at the
 * end of a long list where it looks missing (r/Tiviate, 18 Dec 2026). Names and links are made up.
 */
@RunWith(AndroidJUnit4::class)
class GroupOrderAfterRefreshTest {

    private val h = SyncHarness()
    private val channels = ChannelRepository(h.db)

    @After
    fun tearDown() = h.close()

    /** A playlist with [perGroup] channels per group, in [groups] order (the provider's order). */
    private fun serve(vararg groups: String, perGroup: Int = 1) {
        val body = buildString {
            append("#EXTM3U\n")
            groups.forEach { g -> repeat(perGroup) { n -> append("#EXTINF:-1 group-title=\"$g\",Ch $g $n\nhttp://h/${g.hashCode()}/$n\n") } }
        }
        h.routes["/list.m3u"] = { text(body) }
    }

    private suspend fun newPlaylist(): Long =
        h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))

    private suspend fun refresh(id: Long) {
        h.now += 60_000
        h.playlistSyncer().sync(id)
    }

    /** The guide's group list (GuideViewModel.groups, PlayerViewModel.groups): names in the order shown. */
    private suspend fun shownGroups(id: Long) = channels.groups(id).first().map { it.name }

    /** Manage groups (and the phone organiser): every group, hidden ones too. */
    private suspend fun managedGroups(id: Long) = channels.allGroups(id).first().map { it.name }

    @Test
    fun newGroupAfterReorderKeepsItsPlaylistPlace() = runBlocking {
        serve("Alpha", "Bravo", "Charlie")
        val id = newPlaylist()
        refresh(id)
        channels.reorderGroups(id, listOf("Charlie", "Alpha", "Bravo"))

        serve("Alpha", "Newgroup", "Bravo", "Charlie")
        refresh(id)

        assertEquals(listOf("Charlie", "Alpha", "Newgroup", "Bravo"), shownGroups(id))
    }

    @Test
    fun newGroupAfterReorderKeepsItsPlaceInManageGroups() = runBlocking {
        serve("Alpha", "Bravo", "Charlie")
        val id = newPlaylist()
        refresh(id)
        channels.reorderGroups(id, listOf("Charlie", "Alpha", "Bravo"))

        serve("Alpha", "Newgroup", "Bravo", "Charlie")
        refresh(id)

        assertEquals(listOf("Charlie", "Alpha", "Newgroup", "Bravo"), managedGroups(id))
    }

    /** Reorder saves positions of the shown groups only (Managers.groupReorderRows), so Bravo has none. */
    @Test
    fun groupShownAgainAfterReorderKeepsItsPlaylistPlace() = runBlocking {
        serve("Alpha", "Bravo", "Charlie", "Delta")
        val id = newPlaylist()
        refresh(id)
        channels.setGroupHidden(id, "Bravo", true)
        channels.reorderGroups(id, listOf("Delta", "Alpha", "Charlie"))
        channels.setGroupHidden(id, "Bravo", false)

        assertEquals(listOf("Delta", "Alpha", "Bravo", "Charlie"), shownGroups(id))
    }

    // ---------------------------------------------------------------- edge cases

    /** Not loaded yet, then a playlist whose channels have no group at all. */
    @Test
    fun noChannelsOrNoGroupsGiveEmptyLists() = runBlocking {
        val id = newPlaylist()
        channels.reorderGroups(id, emptyList())
        assertEquals(emptyList<String>(), shownGroups(id))
        assertEquals(emptyList<String>(), managedGroups(id))

        h.routes["/list.m3u"] = { text("#EXTM3U\n#EXTINF:-1,Ch 1\nhttp://h/1\n#EXTINF:-1,Ch 2\nhttp://h/2\n") }
        refresh(id)
        assertEquals(emptyList<String>(), shownGroups(id))
        assertEquals(emptyList<String>(), managedGroups(id))
        assertEquals(listOf(null), h.db.channels().categories(id).first().map { it.name }) // "no group" as before
    }

    /**
     * With no saved order both lists are exactly what the old SQL ordering gave: groups whose channels interleave, a
     * hidden first channel (the guide orders by the first channel the viewer sees), channels without a group, a hidden
     * group and one that wasn't loaded.
     */
    @Test
    fun withNoSavedOrderBothListsMatchThePlaylistOrderAsBefore() = runBlocking {
        val body = buildString {
            append("#EXTM3U\n")
            listOf("Alpha" to 0, "Bravo" to 0, "" to 0, "Alpha" to 1, "Charlie" to 0, "Bravo" to 1, "Delta" to 0, "Charlie" to 1)
                .forEach { (g, n) -> append("#EXTINF:-1${if (g.isEmpty()) "" else " group-title=\"$g\""},Ch $g $n\nhttp://h/x$g/$n\n") }
        }
        h.routes["/list.m3u"] = { text(body) }
        val id = newPlaylist()
        refresh(id)
        val firstAlpha = h.db.channels().allInPlaylist(id).first { it.groupName == "Alpha" && it.name.endsWith(" 0") }
        channels.setHidden(id, listOf(firstAlpha.stableKey), true)
        channels.setGroupHidden(id, "Delta", true)
        channels.setGroupHidden(id, "Echo", true) // a hidden group whose channels weren't loaded

        val oldGuide = names(
            """SELECT c.groupName AS name FROM channel c
               LEFT JOIN group_pref gp ON gp.playlistId = c.playlistId AND gp.name = c.groupName
               WHERE c.playlistId = ? AND c.hidden = 0 AND COALESCE(gp.hidden, 0) = 0 AND ${ChannelQuery.KIDS_OK}
               GROUP BY c.groupName ORDER BY COALESCE(MIN(gp.position), 1000000 + MIN(c.sortIndex))""",
            id,
        )
        val oldManage = names(
            """SELECT name FROM (
                 SELECT c.groupName AS name, COALESCE(MIN(gp.position), 1000000 + MIN(c.sortIndex)) AS ord FROM channel c
                 LEFT JOIN group_pref gp ON gp.playlistId = c.playlistId AND gp.name = c.groupName
                 WHERE c.playlistId = ? AND c.groupName IS NOT NULL GROUP BY c.groupName
                 UNION ALL
                 SELECT gp.name AS name, COALESCE(gp.position, 2000000) AS ord FROM group_pref gp
                 WHERE gp.playlistId = ? AND gp.hidden = 1
                   AND NOT EXISTS (SELECT 1 FROM channel c WHERE c.playlistId = gp.playlistId AND c.groupName = gp.name))
               ORDER BY ord""",
            id, id,
        )
        assertEquals(listOf("Bravo", null, "Alpha", "Charlie"), oldGuide) // Alpha's first shown channel is after Bravo's
        assertEquals(oldGuide, h.db.channels().categories(id).first().map { it.name })
        assertEquals(listOf("Alpha", "Bravo", "Charlie", "Delta", "Echo"), oldManage)
        assertEquals(oldManage, managedGroups(id))
    }

    private fun names(sql: String, vararg args: Any): List<String?> =
        h.db.openHelper.readableDatabase.query(SimpleSQLiteQuery(sql, args)).use { c ->
            buildList { while (c.moveToNext()) add(if (c.isNull(0)) null else c.getString(0)) }
        }

    @Test
    fun severalNewGroupsInARowStayTogetherInPlaylistOrder() = runBlocking {
        serve("Alpha", "Bravo")
        val id = newPlaylist()
        refresh(id)
        channels.reorderGroups(id, listOf("Bravo", "Alpha"))

        serve("Alpha", "New1", "New2", "New3", "Bravo", "New4")
        refresh(id)

        assertEquals(listOf("Bravo", "New4", "Alpha", "New1", "New2", "New3"), shownGroups(id))
        assertEquals(shownGroups(id), managedGroups(id))
    }

    @Test
    fun aNewGroupFirstInThePlaylistGoesFirst() = runBlocking {
        serve("Alpha", "Bravo")
        val id = newPlaylist()
        refresh(id)
        channels.reorderGroups(id, listOf("Bravo", "Alpha"))

        serve("Newgroup", "Alpha", "Bravo")
        refresh(id)

        assertEquals(listOf("Newgroup", "Bravo", "Alpha"), shownGroups(id))
    }

    /** A new group after a group the viewer hid sits where that group is in Manage groups; the guide agrees. */
    @Test
    fun aNewGroupAfterAHiddenGroupAgreesBetweenGuideAndManageGroups() = runBlocking {
        serve("Alpha", "Bravo", "Charlie", "Delta")
        val id = newPlaylist()
        refresh(id)
        channels.reorderGroups(id, listOf("Delta", "Bravo", "Charlie", "Alpha"))
        channels.setGroupHidden(id, "Bravo", true)

        serve("Alpha", "Bravo", "Newgroup", "Charlie", "Delta")
        refresh(id)

        assertEquals(listOf("Delta", "Bravo", "Newgroup", "Charlie", "Alpha"), managedGroups(id))
        assertEquals(listOf("Delta", "Newgroup", "Charlie", "Alpha"), shownGroups(id))
        // What Manage groups' reorder list offers is the guide's order.
        assertEquals(shownGroups(id), groupReorderRows(channels.allGroups(id).first()).map { it.first })
    }

    /** Reordering in Manage groups after a new group came saves the order shown, and the guide follows it. */
    @Test
    fun reorderingAfterANewGroupKeepsGuideAndManageGroupsTogether() = runBlocking {
        serve("Alpha", "Bravo", "Charlie")
        val id = newPlaylist()
        refresh(id)
        channels.reorderGroups(id, listOf("Charlie", "Alpha", "Bravo"))
        serve("Alpha", "Newgroup", "Bravo", "Charlie")
        refresh(id)

        val rows = groupReorderRows(channels.allGroups(id).first()).map { it.first }.toMutableList()
        rows.add(0, rows.removeAt(rows.indexOf("Bravo"))) // the viewer moves Bravo to the top and drops it
        channels.reorderGroups(id, rows)

        assertEquals(listOf("Bravo", "Charlie", "Alpha", "Newgroup"), shownGroups(id))
        assertEquals(shownGroups(id), managedGroups(id))
    }

    /** The phone's Up/Down move the group the phone shows, from the order the TV shows. */
    @Test
    fun phoneOrganiserMovesANewGroupFromWhereTheGuideShowsIt() = runBlocking {
        serve("Alpha", "Bravo", "Charlie")
        val id = newPlaylist()
        refresh(id)
        channels.reorderGroups(id, listOf("Charlie", "Alpha", "Bravo"))
        serve("Alpha", "Newgroup", "Bravo", "Charlie")
        refresh(id)
        val phone = PhoneOrganiser(channels, id, backup = { "" }, restore = {})

        phone.answer(mapOf("action" to "moveGroup", "name" to "Newgroup", "by" to "-1"))

        assertEquals(listOf("Charlie", "Newgroup", "Alpha", "Bravo"), shownGroups(id))
        assertEquals(shownGroups(id), managedGroups(id))
    }

    @Test
    fun resetOrderGivesThePlaylistOrderAgain() = runBlocking {
        serve("Alpha", "Bravo", "Charlie")
        val id = newPlaylist()
        refresh(id)
        channels.reorderGroups(id, listOf("Charlie", "Alpha", "Bravo"))
        serve("Alpha", "Newgroup", "Bravo", "Charlie")
        refresh(id)

        channels.resetGroupOrder(id)

        assertEquals(listOf("Alpha", "Newgroup", "Bravo", "Charlie"), shownGroups(id))
        assertEquals(shownGroups(id), managedGroups(id))
    }

    /** 500 groups (10,000 channels), reordered, then 50 new ones: right order, and the lists still load quickly. */
    @Test
    fun fiveHundredGroups() = runBlocking {
        val old = (0 until 500).map { "G%03d".format(it) }
        serve(*old.toTypedArray(), perGroup = 20)
        val id = newPlaylist()
        refresh(id)
        channels.reorderGroups(id, old.reversed())
        val withNew = old.flatMap { if (it.endsWith("0")) listOf(it, "$it new") else listOf(it) }
        serve(*withNew.toTypedArray(), perGroup = 20)
        refresh(id)

        val expected = old.reversed().flatMap { if (it.endsWith("0")) listOf(it, "$it new") else listOf(it) }
        repeat(3) { shownGroups(id); managedGroups(id) } // warm up
        val start = System.nanoTime()
        repeat(10) {
            assertEquals(expected, shownGroups(id))
            assertEquals(expected, managedGroups(id))
        }
        val perRead = (System.nanoTime() - start) / 20 / 1_000_000
        println("fiveHundredGroups: $perRead ms per group list read")
        assertTrue("a group list read took $perRead ms", perRead < 500)
    }
}
