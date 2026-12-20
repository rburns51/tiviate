package app.tiviate.ui.guide

/*
 * Sedate TV (ui-fix): how the TV guide's list follows quick presses, and which rows' logos are warmed ahead. Pure Kotlin,
 * unit-tested in GuidePressScrollTest. Measured on a Google TV Streamer (12/19): 48 presses of Down in 3.4 s (14 a second)
 * left the focus box off screen for about a second at a time and logos filling in after the rows had arrived.
 */
internal object PressScroll {
    /**
     * A press this soon after the one before comes before that press's glide (GuideMotion.ROW_MS, 160 ms) could end. 220 ms
     * is a little more than the glide, so presses at a normal pace (3 or 4 a second) still glide, and a quick run jumps.
     */
    const val RAPID_MS = 220L

    /** How long the list glides for a press: none when presses come quickly or the focus is already outside the list. */
    fun glideMs(sinceLastPressMs: Long, rowMs: Int, focusInView: Boolean): Int =
        if (!focusInView || sinceLastPressMs in 0 until RAPID_MS) 0 else rowMs

    /** Quick presses keep one row between the focus and the edge, so the next channel is already on screen. */
    fun margin(sinceLastPressMs: Long): Int = if (sinceLastPressMs in 0 until RAPID_MS) 1 else 0
}

/**
 * The rows whose logos are warmed around [row], nearest first: a page ahead in the way the focus moves ([direction] +1
 * down, -1 up) twice over, and a page behind it, within the [count] rows of the list.
 */
internal fun warmRows(row: Int, direction: Int, page: Int, count: Int): List<Int> {
    if (count <= 0 || row !in 0 until count) return emptyList()
    val p = page.coerceAtLeast(1)
    val ahead = if (direction < 0) -1 else 1
    val out = ArrayList<Int>(3 * p + 1)
    out += row
    for (k in 1..2 * p) {
        (row + ahead * k).takeIf { it in 0 until count }?.let { out += it }
        if (k <= p) (row - ahead * k).takeIf { it in 0 until count }?.let { out += it }
    }
    return out
}
