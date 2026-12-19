package app.tiviate.ui.player

import androidx.compose.ui.unit.IntRect

/**
 * Sedate TV multi-view layouts as data. A layout is a list of tile rectangles in fractions of the screen (sixtieths,
 * so neighbouring tiles share an exact edge at any screen size) and the tile that has the sound by default. Placing
 * tiles, the D-pad and the picker's little drawings all come from the same data. Never more than [MAX_TILES] tiles.
 */
internal const val MAX_TILES = 4

/** A tile's rectangle in sixtieths of the screen: left, top, right, bottom (0..60). */
internal data class TileArea(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init {
        require(left in 0..GRID && right in 0..GRID && top in 0..GRID && bottom in 0..GRID) { "outside the screen: $this" }
        require(left < right && top < bottom) { "empty: $this" }
    }

    val x: Float get() = left / GRID.toFloat()
    val y: Float get() = top / GRID.toFloat()
    val width: Float get() = (right - left) / GRID.toFloat()
    val height: Float get() = (bottom - top) / GRID.toFloat()
    val area: Int get() = (right - left) * (bottom - top)

    fun overlaps(o: TileArea): Boolean = left < o.right && o.left < right && top < o.bottom && o.top < bottom
    fun contains(o: TileArea): Boolean = left <= o.left && top <= o.top && right >= o.right && bottom >= o.bottom

    /** In pixels on a [w] × [h] screen; each edge is rounded the same way for every tile, so shared edges stay shared. */
    fun toPixels(w: Int, h: Int): IntRect = IntRect(w * left / GRID, h * top / GRID, w * right / GRID, h * bottom / GRID)

    companion object { const val GRID = 60 }
}

/**
 * One multi-view layout. [pip]: the first tile fills the screen and the others sit over it, the only kind that
 * overlaps. [audio]: the tile that has the sound when multi-view opens in this layout.
 */
internal data class MultiViewLayout(val id: String, val label: String, val tiles: List<TileArea>, val audio: Int = 0, val pip: Boolean = false) {
    init {
        require(tiles.size in 2..MAX_TILES) { "$id: 2 to $MAX_TILES tiles" }
        require(audio in tiles.indices) { "$id: sound on a tile that isn't there" }
    }

    val count: Int get() = tiles.size

    /** The first tile is bigger than every other one, so "Make main picture" means something. */
    val hasMain: Boolean get() = tiles.drop(1).all { it.area < tiles[0].area }

    fun place(position: Int, width: Int, height: Int): IntRect = tiles[position].toPixels(width, height)

    /** The tile the D-pad goes to from [from]; the same tile when there is none that way. */
    fun move(from: Int, move: TileMove): Int = multiViewNeighbour(tiles, from, move)
}

/**
 * The tile in direction [move] from tile [from], worked out from the rectangles alone:
 * - a candidate's centre lies beyond [from]'s centre that way, and it lines up with [from] (their sides overlap
 *   across the move), so the D-pad never jumps diagonally;
 * - a tile that covers [from] (the full picture under a corner one) is taken only when nothing else is that way;
 * - then the nearest edge, then reading order (top first, then left), so "one big and three small" goes Right to the
 *   top small picture.
 */
internal fun multiViewNeighbour(tiles: List<TileArea>, from: Int, move: TileMove): Int {
    val a = tiles[from]
    // Doubled centres keep everything in whole numbers.
    fun cx(t: TileArea) = t.left + t.right
    fun cy(t: TileArea) = t.top + t.bottom
    val horizontal = move == TileMove.LEFT || move == TileMove.RIGHT
    fun inLine(b: TileArea) = if (horizontal) b.top < a.bottom && a.top < b.bottom else b.left < a.right && a.left < b.right
    val that = tiles.indices.filter { it != from }.filter { i ->
        val b = tiles[i]
        inLine(b) && when (move) {
            TileMove.LEFT -> cx(b) < cx(a)
            TileMove.RIGHT -> cx(b) > cx(a)
            TileMove.UP -> cy(b) < cy(a)
            TileMove.DOWN -> cy(b) > cy(a)
        }
    }
    val pool = that.filter { !tiles[it].contains(a) }.ifEmpty { that }
    if (pool.isEmpty()) return from
    fun gap(b: TileArea) = when (move) {
        TileMove.LEFT -> a.left - b.right
        TileMove.RIGHT -> b.left - a.right
        TileMove.UP -> a.top - b.bottom
        TileMove.DOWN -> b.top - a.bottom
    }.coerceAtLeast(0)
    return pool.minWith(compareBy<Int> { gap(tiles[it]) }.thenBy { tiles[it].top }.thenBy { tiles[it].left })
}

/** The twelve layouts, two to four channels each. Labels are English; the screen passes them through t(). */
internal object MultiViewLayouts {
    private fun a(l: Int, t: Int, r: Int, b: Int) = TileArea(l, t, r, b)

    // Two channels
    val TWO = MultiViewLayout("two", "Two pictures side by side", listOf(a(0, 0, 30, 60), a(30, 0, 60, 60)))
    val BIG_SMALL = MultiViewLayout("big_small", "One big picture and one small", listOf(a(0, 0, 42, 60), a(42, 21, 60, 39)))
    val PIP_ONE = MultiViewLayout("pip_one", "Full screen with a corner picture", listOf(a(0, 0, 60, 60), a(43, 43, 58, 58)), pip = true)
    val STACKED = MultiViewLayout("stacked", "Two pictures, one above the other", listOf(a(0, 0, 60, 30), a(0, 30, 60, 60)))

    // Three channels
    val BIG_TWO_RIGHT = MultiViewLayout("big_two_right", "One big picture and two on the right", listOf(a(0, 0, 40, 60), a(40, 0, 60, 30), a(40, 30, 60, 60)))
    val BIG_TWO_BELOW = MultiViewLayout("big_two_below", "One big picture and two below", listOf(a(0, 0, 60, 40), a(0, 40, 30, 60), a(30, 40, 60, 60)))
    val THREE_ROW = MultiViewLayout("three_row", "Three pictures in a row", listOf(a(0, 20, 20, 40), a(20, 20, 40, 40), a(40, 20, 60, 40)))
    val PIP_TWO = MultiViewLayout("pip_two", "Full screen with two corner pictures", listOf(a(0, 0, 60, 60), a(2, 43, 17, 58), a(43, 43, 58, 58)), pip = true)

    // Four channels
    val GRID = MultiViewLayout("grid", "Four equal pictures", listOf(a(0, 0, 30, 30), a(30, 0, 60, 30), a(0, 30, 30, 60), a(30, 30, 60, 60)))
    val BIG_THREE_RIGHT = MultiViewLayout("big3", "One big picture and three small", listOf(a(0, 0, 45, 60), a(45, 0, 60, 20), a(45, 20, 60, 40), a(45, 40, 60, 60)))
    val BIG_THREE_BELOW = MultiViewLayout("big_three_below", "One big picture and three below", listOf(a(0, 0, 60, 40), a(0, 40, 20, 60), a(20, 40, 40, 60), a(40, 40, 60, 60)))
    val PIP_THREE = MultiViewLayout("pip_three", "Full screen with three small pictures", listOf(a(0, 0, 60, 60), a(4, 44, 18, 58), a(23, 44, 37, 58), a(42, 44, 56, 58)), pip = true)

    /** In the picker's order: a row each for two, three and four channels. */
    val ALL: List<MultiViewLayout> = listOf(
        TWO, BIG_SMALL, PIP_ONE, STACKED,
        BIG_TWO_RIGHT, BIG_TWO_BELOW, THREE_ROW, PIP_TWO,
        GRID, BIG_THREE_RIGHT, BIG_THREE_BELOW, PIP_THREE,
    )

    fun byId(id: String?): MultiViewLayout? = ALL.firstOrNull { it.id == id }

    /** The chosen layout; before one was chosen in the picker, the older switches (2 × 2, one big, two) decide. */
    fun chosen(id: String?, big: Boolean, two: Boolean): MultiViewLayout = byId(id) ?: when {
        two -> TWO
        big -> BIG_THREE_RIGHT
        else -> GRID
    }

    /** The layout in [s]. */
    fun of(s: app.tiviate.data.AppSettings): MultiViewLayout = chosen(s.multiViewLayout, s.multiViewBig, s.multiViewTwo)

    /** [s] with [layout] picked; the older switches follow, for code and builds that only read them. */
    fun choose(s: app.tiviate.data.AppSettings, layout: MultiViewLayout): app.tiviate.data.AppSettings =
        s.copy(multiViewLayout = layout.id, multiViewBig = layout == BIG_THREE_RIGHT, multiViewTwo = layout == TWO)

    /** The next layout in the list, for Settings' row (it steps through them). */
    fun after(current: MultiViewLayout): MultiViewLayout = ALL[(ALL.indexOf(current) + 1) % ALL.size]
}
