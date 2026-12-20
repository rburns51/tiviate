package app.tiviate.ui.guide

import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sedate TV (ui-fix): the header above the guide (its details), the programme the focus holds and the channel OK plays
 * always describe the focused row, whatever the list does under it. The model below does what GuideScreen does: the list
 * shown is a list of channels with a number per playlist and group; the focus is a row in it; after every change the
 * guide runs [FocusAnchor.check] and [applyFocusFix], and the header settles on the focused row's channel and programme.
 */
class GuideFocusSyncTest {

    private val now = 1_700_000_000_000L
    private val hour = 3_600_000L

    private fun channel(name: String, pid: Long = 1) = ChannelEntity(
        id = name.hashCode().toLong(), playlistId = pid, stableKey = name, number = 1, name = name, groupName = null, logoUrl = null,
        streamUrl = "http://x/$name", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = "ref:$name",
        logoFallback = null, catchupDays = null, sortIndex = 0, syncStamp = 0,
    )

    /** Each channel shows its own programme now: "<name> show". */
    private fun programmes(c: ChannelEntity?, generation: Int = 1): List<ProgrammeEntity> = c?.let {
        listOf(ProgrammeEntity(id = it.name.hashCode().toLong() * 10 + generation, sourceId = 1, epgRef = it.epgRef!!, startMs = now - hour, stopMs = now + hour, title = "${it.name} show", generation = generation))
    }.orEmpty()

    /** The guide as GuideScreen drives it. */
    private inner class Guide(first: List<ChannelEntity>) {
        var gen = 1
        var rows: List<ChannelEntity?> = first
        val state = GuideState(now, tzOffsetMs = 0)
        val anchor = FocusAnchor()
        /** The details above the grid (what the header shows): channel and programme, as last settled. */
        var header: Pair<ChannelEntity?, FocusBlock?> = null to null

        fun channelAt(row: Int) = rows.getOrNull(row)

        fun sync() {
            val fix = anchor.check(gen, state.row, { channelAt(it)?.let(::guideChannelKey) }) { k ->
                rows.indexOfFirst { it != null && guideChannelKey(it) == k }.takeIf { it >= 0 }
            }
            applyFocusFix(fix, state) { programmes(channelAt(it)) }
            // The snap when the row's programmes are there (GuideScreen's snap effect).
            val list = programmes(channelAt(state.row))
            if (list.isNotEmpty() && focusNeedsRepick(state.focused, list)) state.focusRow(state.row, list)
            header = channelAt(state.row) to state.focused
        }

        fun open(row: Int) { anchor.forget(); state.focusRow(row, programmes(channelAt(row))); sync() }
        fun down() { state.moveRow(1, rows.size, programmes(channelAt(state.row + 1))); sync() }

        /** What OK plays: the channel on the focused row. */
        fun okTarget() = channelAt(state.row)

        fun assertConsistent(what: String) {
            val (c, block) = header
            assertEquals("$what: the header's channel is the focused row's", okTarget()?.name, c?.name)
            assertEquals("$what: the header's programme is the focused row's", programmes(okTarget()).firstOrNull()?.title, block?.programme?.title)
        }
    }

    private val nfl = channel("NFL Network")
    private val kctv = channel("KCTV")
    private val abc = channel("ABC Atlanta")
    private val cbs = channel("CBS 2 Billings")
    private val fox = channel("FOX 4")

    @Test
    fun aGroupSwitchSettlesOnTheNewGroupsFirstRowOnceItArrives() {
        val g = Guide(listOf(nfl, kctv, abc))
        g.open(0)
        g.assertConsistent("opened")
        // The viewer picks another group: the guide puts the focus on row 0, while the old list is still shown.
        g.state.focusRow(0, emptyList())
        g.sync()
        g.assertConsistent("old list still shown")
        // The new group's rows arrive (a new list number).
        g.gen = 2
        g.rows = listOf(cbs, fox)
        g.sync()
        g.assertConsistent("new group")
        assertEquals("CBS 2 Billings", g.header.first?.name)
        assertEquals("CBS 2 Billings show", g.header.second?.programme?.title)
    }

    @Test
    fun aGroupSwitchWhoseRowsArriveLaterStillSettles() {
        val g = Guide(listOf(nfl, kctv))
        g.open(0)
        g.state.focusRow(0, emptyList())
        g.gen = 2
        g.rows = listOf(null, null) // paging: the rows are known but not loaded yet
        g.sync()
        g.rows = listOf(cbs, fox)
        g.sync()
        g.assertConsistent("loaded late")
        assertEquals("CBS 2 Billings", g.okTarget()?.name)
    }

    @Test
    fun recentReorderingAfterOkKeepsTheFocusAndOkOnTheSameChannel() {
        // Recent: KCTV, NFL Network, ABC. OK on NFL (row 1) plays it, and Recent puts it first.
        val g = Guide(listOf(kctv, nfl, abc))
        g.open(0)
        g.down()
        assertEquals("NFL Network", g.okTarget()?.name)
        g.rows = listOf(nfl, kctv, abc) // the same list, reordered
        g.sync()
        g.assertConsistent("reordered")
        assertEquals("a second OK must go to NFL Network, not KCTV", "NFL Network", g.okTarget()?.name)
        assertEquals(0, g.state.row)
    }

    @Test
    fun aPlaylistReloadFollowsTheChannelEvenWithNewRowIds() {
        val g = Guide(listOf(nfl, kctv, abc, cbs))
        g.open(2) // ABC
        // The reload put a new channel first; ABC's row id changed but its playlist and key did not.
        g.rows = listOf(fox, nfl, kctv, abc.copy(id = 999), cbs)
        g.sync()
        g.assertConsistent("reloaded")
        assertEquals("ABC Atlanta", g.okTarget()?.name)
        assertEquals(3, g.state.row)
    }

    @Test
    fun aChannelGoneInAReloadLeavesTheFocusOnTheRowsNewChannel() {
        val g = Guide(listOf(nfl, kctv, abc))
        g.open(1) // KCTV
        g.rows = listOf(nfl, abc)
        g.sync()
        g.assertConsistent("gone")
        assertEquals("ABC Atlanta", g.okTarget()?.name)
    }

    @Test
    fun backFromFullScreenTheHeaderMatchesTheRowTheGuideOpensOn() {
        val g = Guide(listOf(nfl, kctv, abc))
        g.open(0)
        g.down()
        // Full screen and back: the guide opens again on the playing channel's row, its list reloaded meanwhile.
        g.rows = listOf(abc, nfl, kctv)
        g.open(0)
        g.assertConsistent("returned")
        assertEquals("ABC Atlanta", g.header.first?.name)
    }

    @Test
    fun aProgrammeFromAnotherChannelIsNeverKept() {
        val g = Guide(listOf(nfl, cbs))
        g.open(0)
        // The focus was picked while row 1 still showed NFL's programme (the old list): the snap replaces it.
        g.state.focusRow(1, programmes(nfl))
        assertTrue(focusNeedsRepick(g.state.focused, programmes(cbs)))
        g.sync()
        g.assertConsistent("snapped")
    }

    @Test
    fun movingTheFocusIsNeverUndone() {
        val g = Guide(listOf(nfl, kctv, abc))
        g.open(0)
        g.down()
        g.down()
        assertEquals("ABC Atlanta", g.okTarget()?.name)
        g.assertConsistent("moved")
    }

    @Test
    fun aGuideRefreshKeepsTheFocusOnTheSameShow() {
        val g = Guide(listOf(nfl, kctv))
        g.open(0)
        // New programme rows (a new generation) for the same show: the focus takes the new one.
        assertTrue(focusNeedsRepick(g.state.focused, programmes(nfl, generation = 2)))
        g.state.focusRow(0, programmes(nfl, generation = 2))
        g.sync()
        g.assertConsistent("refreshed")
    }
}
