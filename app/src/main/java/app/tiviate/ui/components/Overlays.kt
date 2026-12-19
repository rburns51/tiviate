package app.tiviate.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import app.tiviate.ui.theme.Tokens

/**
 * An overlay (a dialog's scrim) drawn over the whole window, also when it is composed inside a smaller area (Settings'
 * right-hand pane): the content is laid out at the window's size and moved to the window's corner. The overlay still
 * takes only its own area in its parent's layout. Where the parent gives no bounded size (inside a scroll) it changes
 * nothing. Draw order still follows the parent: siblings composed after the area's parent draw over it.
 */
@Composable
fun Modifier.coverWindow(): Modifier {
    var spot by remember { mutableStateOf<Pair<IntOffset, IntSize>?>(null) }
    return onPlaced { c ->
        val root = c.findRootCoordinates()
        val next = root.localPositionOf(c, Offset.Zero).round() to root.size
        if (next != spot) spot = next
    }.layout { m, c ->
        val s = spot
        if (s == null || !c.hasBoundedWidth || !c.hasBoundedHeight || s.second.width <= 0 || s.second.height <= 0) {
            val p = m.measure(c)
            layout(p.width, p.height) { p.place(0, 0) }
        } else {
            val p = m.measure(Constraints.fixed(s.second.width, s.second.height))
            layout(c.maxWidth, c.maxHeight) { p.place(-s.first.x, -s.first.y) }
        }
    }
}

/**
 * A short fade at the top and bottom of a scrolling list's viewport, in [color] (the screen's background), shown only on
 * a side where there is more to scroll to: rows cut by the edge melt away instead of ending mid-letter.
 */
fun Modifier.verticalEdgeFade(canUp: () -> Boolean, canDown: () -> Boolean, color: () -> Color = { Tokens.Background }, height: Dp = 12.dp): Modifier =
    drawWithContent {
        drawContent()
        val h = height.toPx().coerceAtMost(size.height / 2)
        val c = color()
        if (canUp()) drawRect(Brush.verticalGradient(listOf(c, Color.Transparent), startY = 0f, endY = h), size = Size(size.width, h))
        if (canDown()) drawRect(Brush.verticalGradient(listOf(Color.Transparent, c), startY = size.height - h, endY = size.height), topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
    }

fun Modifier.verticalEdgeFade(state: ScrollState): Modifier = verticalEdgeFade({ state.value > 0 }, { state.value < state.maxValue })

fun Modifier.verticalEdgeFade(state: LazyListState): Modifier = verticalEdgeFade({ state.canScrollBackward }, { state.canScrollForward })
