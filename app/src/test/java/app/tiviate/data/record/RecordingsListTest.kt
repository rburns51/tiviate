package app.tiviate.data.record

import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Recordings screen's order and its select mode. */
class RecordingsListTest {
    private fun rec(id: Long, title: String, start: Long, bytes: Long = 0, status: String = RecordingStatus.DONE) =
        RecordingEntity(id = id, playlistId = 1, stableKey = "k", channelName = "Ch", title = title, startMs = start, stopMs = start + 10, status = status, bytes = bytes)

    private val list = listOf(
        rec(1, "banana", 100, bytes = 5),
        rec(2, "Apple", 300, bytes = 50),
        rec(3, "cherry", 200, bytes = 20),
        rec(4, "Later show", 900, status = RecordingStatus.SCHEDULED),
        rec(5, "On now", 500, status = RecordingStatus.RECORDING),
        rec(6, "apple", 400, bytes = 50, status = RecordingStatus.FAILED),
    )

    private fun ids(sort: RecordingsList.Sort) = RecordingsList.sorted(list, sort).map { it.id }

    @Test
    fun runningAndComingRecordingsStayOnTopSoonestFirst() {
        for (sort in RecordingsList.Sort.entries) assertEquals(sort.name, listOf(5L, 4L), ids(sort).take(2))
    }

    @Test
    fun theRestFollowTheChosenOrder() {
        assertEquals(listOf(6L, 2L, 3L, 1L), ids(RecordingsList.Sort.NEWEST).drop(2))
        assertEquals(listOf(1L, 3L, 2L, 6L), ids(RecordingsList.Sort.OLDEST).drop(2))
        assertEquals("by name whatever the case; the same name newest first", listOf(6L, 2L, 1L, 3L), ids(RecordingsList.Sort.NAME).drop(2))
        assertEquals("biggest first; the same size newest first", listOf(6L, 2L, 3L, 1L), ids(RecordingsList.Sort.SIZE).drop(2))
    }

    @Test
    fun theOrderIsStoredByNameAndAnythingElseIsNewest() {
        assertEquals(RecordingsList.Sort.SIZE, RecordingsList.Sort.parse("SIZE"))
        assertEquals(RecordingsList.Sort.NEWEST, RecordingsList.Sort.parse(null))
        assertEquals(RecordingsList.Sort.NEWEST, RecordingsList.Sort.parse("bogus"))
        assertEquals(RecordingsList.Sort.OLDEST, RecordingsList.Sort.NEWEST.next())
        assertEquals(RecordingsList.Sort.NEWEST, RecordingsList.Sort.SIZE.next())
    }

    @Test
    fun aRecordingStillBeingMadeCannotBeTicked() {
        assertFalse(RecordingsList.selectable(list[4]))
        assertTrue(RecordingsList.selectable(list[3]))
        assertTrue(RecordingsList.selectable(list[0]))
        assertEquals(setOf(1L), RecordingsList.toggle(emptySet(), list[0]))
        assertEquals(emptySet<Long>(), RecordingsList.toggle(setOf(1L), list[0]))
        assertEquals("ticking a running one does nothing", emptySet<Long>(), RecordingsList.toggle(emptySet(), list[4]))
    }

    @Test
    fun selectAllTicksEveryOneThatCanGoAndAgainClears() {
        assertEquals(setOf(1L, 2L, 3L, 4L, 6L), RecordingsList.toggleAll(emptySet(), list))
        assertEquals(emptySet<Long>(), RecordingsList.toggleAll(setOf(1L, 2L, 3L, 4L, 6L), list))
        assertEquals(setOf(1L, 2L, 3L, 4L, 6L), RecordingsList.toggleAll(setOf(1L), list))
    }

    @Test
    fun aTickedRecordingThatIsGoneOrStartedRecordingDropsOut() {
        val now = list.filter { it.id != 3L }.map { if (it.id == 4L) it.copy(status = RecordingStatus.RECORDING) else it }
        assertEquals(setOf(1L), RecordingsList.stillSelected(setOf(1L, 3L, 4L), now))
    }
}
