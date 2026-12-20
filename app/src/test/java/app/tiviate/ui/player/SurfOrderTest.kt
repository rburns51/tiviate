package app.tiviate.ui.player

import app.tiviate.data.Category
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate box-fixes (P4): Channel Up and Down in Recent follow the list as it was when surfing started. */
class SurfOrderTest {
    @Test
    fun recentKeepsItsOrderWhileSurfing() = runBlocking {
        var now = listOf(1629L, 1628L, 215L, 5L)
        val surf = SurfOrder()
        val load: suspend () -> List<Long> = { now }
        var at = 1629L
        val seen = mutableListOf<Long>()
        repeat(3) {
            val ids = surf.ids(Category.Recent, at) { load() }
            at = SurfOrder.step(ids, at, forward = true)!!
            surf.landedOn(at)
            seen += at
            now = listOf(at) + now.filter { it != at } // playing it moves it to the top, as Recent does
        }
        assertEquals(listOf(1628L, 215L, 5L), seen)
    }

    @Test
    fun aChannelPickedAnotherWayStartsANewSurf() = runBlocking {
        val surf = SurfOrder()
        surf.ids(Category.Recent, 1L) { listOf(1L, 2L, 3L) }
        surf.landedOn(2L)
        // The viewer picked 3 from the list; Recent is now 3, 2, 1.
        assertEquals(listOf(3L, 2L, 1L), surf.ids(Category.Recent, 3L) { listOf(3L, 2L, 1L) })
    }

    @Test
    fun otherListsAreReadAsTheyAreNow() = runBlocking {
        val surf = SurfOrder()
        surf.ids(Category.All, 1L) { listOf(1L, 2L) }
        surf.landedOn(2L)
        assertEquals(listOf(2L, 1L), surf.ids(Category.All, 2L) { listOf(2L, 1L) })
    }
}
