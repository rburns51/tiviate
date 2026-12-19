package app.tiviate.data.db

/**
 * One provider group as read for the group lists ([ChannelDao.categories], [ChannelDao.allGroups]): every group,
 * hidden ones too, so both lists put them in the same order. [count] counts all its channels, [shown] those the viewer
 * sees (not hidden, allowed for a kids profile). [firstIndex] and [shownFirstIndex] are the smallest sortIndex of those, its place
 * in the playlist; null for a hidden group whose channels weren't loaded ("Don't load hidden groups").
 */
data class GroupOrderRow(
    val name: String?,
    val label: String?,
    val count: Int,
    val shown: Int,
    val hidden: Boolean,
    val position: Int?,
    val firstIndex: Int?,
    val shownFirstIndex: Int?,
)

/**
 * The viewer's group order: groups with a saved position in that order, and each group without one (new from a
 * refresh, or hidden while the viewer reordered) right after the group before it in the playlist, so it shows up next to
 * its neighbour instead of at the end of a long list. With no positions at all this is the playlist's order. Groups
 * with no place in the playlist and no position go last.
 *
 * Computed here rather than written at sync time, so nothing has to be stored for a new group and "Reset order"
 * (positions cleared) gives the playlist's order again.
 */
internal fun <T> inViewerOrder(rows: List<T>, position: (T) -> Int?, place: (T) -> Int?): List<T> {
    val n = rows.size
    // Rank of each positioned group; equal positions (left over from an older reorder) keep the playlist's order.
    val rank = IntArray(n) { -1 }
    (0 until n).filter { position(rows[it]) != null }
        .sortedWith(compareBy({ position(rows[it]) }, { place(rows[it]) ?: Int.MAX_VALUE }))
        .forEachIndexed { r, i -> rank[i] = r }
    // Walking the playlist, a group without a position follows the last positioned group before it (-1: none, first).
    val after = IntArray(n) { Int.MAX_VALUE }
    var last = -1
    (0 until n).filter { place(rows[it]) != null }.sortedBy { place(rows[it]) }.forEach { i ->
        if (rank[i] >= 0) last = rank[i] else after[i] = last
    }
    return (0 until n).sortedWith(
        compareBy<Int>({ if (rank[it] >= 0) rank[it] else after[it] }, { if (rank[it] >= 0) 0 else 1 }, { place(rows[it]) ?: Int.MAX_VALUE }),
    ).map { rows[it] }
}
