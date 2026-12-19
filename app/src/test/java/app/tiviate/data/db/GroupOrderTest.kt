package app.tiviate.data.db

import org.junit.Assert.assertEquals
import org.junit.Test

/** [inViewerOrder] on its own: name to (saved position, place in the playlist). */
class GroupOrderTest {

    private fun order(vararg groups: Triple<String, Int?, Int?>) =
        inViewerOrder(groups.toList(), { it.second }, { it.third }).map { it.first }

    @Test
    fun emptyStaysEmpty() = assertEquals(emptyList<String>(), order())

    @Test
    fun noPositionsIsThePlaylistOrder() =
        assertEquals(listOf("A", "B", "C"), order(Triple("C", null, 30), Triple("A", null, 10), Triple("B", null, 20)))

    @Test
    fun allPositionedIsTheViewersOrder() =
        assertEquals(listOf("C", "A", "B"), order(Triple("A", 1, 10), Triple("B", 2, 20), Triple("C", 0, 30)))

    @Test
    fun anUnpositionedGroupFollowsItsPlaylistNeighbour() =
        assertEquals(
            listOf("C", "A", "N1", "N2", "B"),
            order(Triple("A", 1, 10), Triple("N1", null, 11), Triple("N2", null, 12), Triple("B", 2, 20), Triple("C", 0, 30)),
        )

    @Test
    fun anUnpositionedGroupFirstInThePlaylistGoesFirst() =
        assertEquals(listOf("N", "B", "A"), order(Triple("N", null, 5), Triple("A", 1, 10), Triple("B", 0, 20)))

    /** Positions left over from an older reorder can repeat: those groups keep the playlist's order among themselves. */
    @Test
    fun equalPositionsKeepThePlaylistOrder() =
        assertEquals(listOf("A", "N", "B", "C"), order(Triple("B", 1, 20), Triple("A", 1, 10), Triple("C", 2, 30), Triple("N", null, 15)))

    /** A hidden group whose channels weren't loaded has no place: by its position if it has one, else last. */
    @Test
    fun groupsWithoutAPlaceGoByPositionOrLast() =
        assertEquals(
            listOf("X", "A", "B", "Y"),
            order(Triple("Y", null, null), Triple("A", 1, 10), Triple("X", 0, null), Triple("B", null, 20)),
        )
}
