package app.tiviate.ui.player

import app.tiviate.data.Category
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV: the layout bar's keys and the channel picker's steps, apart from drawing them. */
class MultiViewBarTest {
    private val all = MultiViewLayouts.ALL

    @Test
    fun theBarShowsFirstAndTakesKeysOnlyOnceOpened() {
        val peek = LayoutBarState().peek()
        assertTrue(peek.shown)
        assertFalse("the D-pad still moves between the pictures", peek.hasKeys)
        val open = peek.open(MultiViewLayouts.GRID)
        assertTrue(open.hasKeys)
        assertEquals(MultiViewLayouts.GRID, open.focus)
        assertFalse(open.hide().shown)
        assertFalse(LayoutBarState().hasKeys)
    }

    @Test
    fun leftAndRightStepThroughTheLayoutsAndStopAtTheEnds() {
        val first = LayoutBarState().open(all.first())
        assertEquals(all.first(), first.step(-1).focus)
        assertEquals(all[1], first.step(1).focus)
        assertEquals(all.last(), LayoutBarState().open(all.last()).step(1).focus)
        // A bar that only shows has nothing to step.
        assertNull(LayoutBarState().peek().step(1).focus)
    }

    @Test
    fun everyKeyStartsTheEightSecondsAgain() {
        val open = LayoutBarState().peek().open(all.first())
        assertTrue(open.step(1).touch > open.touch)
        assertTrue(open.peek().touch > open.touch)
        assertEquals(8_000L, LAYOUT_BAR_MS)
    }

    private val playlist = PlaylistEntity(id = 7, name = "P", type = PlaylistType.M3U_URL, url = "u")
    private fun channel(group: String?, pid: Long = 7) = ChannelEntity(
        playlistId = pid, stableKey = "k", number = 1, name = "ESPN", groupName = group, logoUrl = null, streamUrl = "s",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
        catchupDays = null, sortIndex = 1, syncStamp = 1,
    )

    @Test
    fun thePickerOpensOnTheGroupOfThePicturesChannel() {
        assertEquals(PickerAt.Channels(playlist, Category.Group("Sports"), "Sports"), pickerStart(playlist, channel("Sports")))
        // No channel, no group, or a channel of another playlist: the playlist's groups.
        assertEquals(PickerAt.Groups(playlist), pickerStart(playlist, null))
        assertEquals(PickerAt.Groups(playlist), pickerStart(playlist, channel(null)))
        assertEquals(PickerAt.Groups(playlist), pickerStart(playlist, channel("Sports", pid = 8)))
    }

    @Test
    fun backGoesToTheGroupsThenThePlaylistsThenCloses() {
        val channels = PickerAt.Channels(playlist, Category.All, "All channels")
        assertEquals(PickerAt.Groups(playlist), pickerUp(channels, playlists = 1))
        assertNull("one playlist: the groups are the top", pickerUp(PickerAt.Groups(playlist), playlists = 1))
        assertEquals(PickerAt.Playlists, pickerUp(PickerAt.Groups(playlist), playlists = 2))
        assertNull(pickerUp(PickerAt.Playlists, playlists = 2))
        assertNull(pickerUp(null, playlists = 2))
    }
}
