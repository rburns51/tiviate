package app.tiviate.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntRect
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens

/** Where the tiles are: a layout and the tile at each of its positions. */
internal data class TilePlacement(val layout: MultiViewLayout, val order: List<Int>)

/**
 * Sedate TV: where tile [tile] is drawn at [progress] (0 to 1) of the move from [from] to [to], on a [w] × [h] screen.
 * A tile that had no place before (a position the old layout didn't have) starts at its new place; at 1 it is exactly
 * where [to] puts it, so the finished layout has no gaps or overlaps.
 */
internal fun tileRectBetween(from: TilePlacement, to: TilePlacement, tile: Int, w: Int, h: Int, progress: Float): IntRect {
    val target = to.layout.place(to.order.indexOf(tile), w, h)
    if (progress >= 1f) return target
    val before = from.order.indexOf(tile).takeIf { it in 0 until from.layout.count }?.let { from.layout.place(it, w, h) } ?: return target
    fun lerp(a: Int, b: Int) = a + Math.round((b - a) * progress.coerceIn(0f, 1f))
    return IntRect(lerp(before.left, target.left), lerp(before.top, target.top), lerp(before.right, target.right), lerp(before.bottom, target.bottom))
}

/** The tiles' move from one placement to the next, read during layout (so only the layout runs again each frame). */
internal class TileMotion(private val from: () -> TilePlacement, private val to: TilePlacement, private val progress: () -> Float) {
    fun place(tile: Int, position: Int, w: Int, h: Int): IntRect =
        if (to.order.indexOf(tile) != position) to.layout.place(position, w, h) else tileRectBetween(from(), to, tile, w, h, progress())
}

/**
 * A short move (Tokens.MotionMs) whenever the layout or the order of the tiles changes; none with Animations off.
 * The players never change: only the places their pictures are drawn at.
 */
@Composable
internal fun rememberTileMotion(layout: MultiViewLayout, order: List<Int>): TileMotion {
    val target = TilePlacement(layout, order)
    var past by remember { mutableStateOf(target) }
    // 0 while a move waits to start, so the first frame after a change still shows the old places.
    val progress = remember { Animatable(0f) }
    LaunchedEffect(target) {
        if (past == target) return@LaunchedEffect
        if (ThemeState.animations) {
            progress.snapTo(0f)
            progress.animateTo(1f, Tokens.motion())
        }
        past = target
        progress.snapTo(0f)
    }
    return TileMotion({ past }, target) { if (past == target) 1f else progress.value }
}
