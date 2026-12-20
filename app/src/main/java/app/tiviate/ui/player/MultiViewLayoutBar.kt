package app.tiviate.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.ui.t
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens

/** How long the layout bar stays without a key press. */
internal const val LAYOUT_BAR_MS = 8_000L

/**
 * The layout bar's state, apart from drawing it. It shows when multi-view opens ([peek]: on screen, the D-pad still
 * moves between the pictures). Down from a picture with nothing under it gives it the D-pad ([open]); Left and Right
 * then step through the layouts, OK takes the one under the focus, Up or Back hides it. [touch] counts key presses, so
 * the bar's clock starts again on each one.
 */
internal data class LayoutBarState(val shown: Boolean = false, val focus: MultiViewLayout? = null, val touch: Int = 0) {
    val hasKeys: Boolean get() = shown && focus != null

    fun peek(): LayoutBarState = LayoutBarState(shown = true, focus = null, touch = touch + 1)
    fun open(current: MultiViewLayout): LayoutBarState = LayoutBarState(shown = true, focus = current, touch = touch + 1)
    fun hide(): LayoutBarState = LayoutBarState(shown = false, focus = null, touch = touch)

    /** Left ([by] -1) or Right (+1) along the twelve; the ends stop. */
    fun step(by: Int, all: List<MultiViewLayout> = MultiViewLayouts.ALL): LayoutBarState {
        val at = all.indexOf(focus ?: return this)
        return copy(focus = all[(at + by).coerceIn(0, all.lastIndex)], touch = touch + 1)
    }
}

/**
 * Sedate TV: the multi-view layouts in a bar along the bottom, each a small drawing of itself, in three groups (two,
 * three and four channels). It rises when multi-view opens and fades after [LAYOUT_BAR_MS]; a thin line along its
 * foot runs down that time. The layout in use is drawn in the accent colour with a tick; the one under the focus has
 * the accent border and its name is written on top. A tap picks one on a touch screen.
 */
@Composable
internal fun MultiViewLayoutBar(state: LayoutBarState, current: MultiViewLayout, modifier: Modifier = Modifier, onPick: (MultiViewLayout) -> Unit) {
    val animate = ThemeState.animations
    AnimatedVisibility(
        visible = state.shown,
        modifier = modifier,
        enter = if (animate) slideInVertically(tween(260)) { it / 2 } + fadeIn(tween(260)) else fadeIn(tween(0)),
        exit = fadeOut(tween(if (animate) 500 else 0)),
    ) {
        val named = state.focus ?: current
        Column(
            Modifier.width(IntrinsicSize.Max).clip(Tokens.Shape).background(Tokens.Surface.copy(alpha = 0.94f)).testTag("multiview_layout_bar"),
        ) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(t("Layout"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                    Text(
                        t(named.label), modifier = Modifier.weight(1f).testTag("multiview_layout_name"), maxLines = 1,
                        style = TextStyle(color = if (named == current) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        if (state.focus == null) t("Down: change the layout") else t("OK: use this layout"),
                        modifier = Modifier.testTag("multiview_layout_hint"), maxLines = 1,
                        style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Bottom) {
                    listOf(t("Two channels") to 2, t("Three channels") to 3, t("Four channels") to 4).forEachIndexed { g, (label, count) ->
                        if (g > 0) Box(Modifier.width(1.dp).height(46.dp).background(Tokens.Outline))
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(label, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                MultiViewLayouts.ALL.filter { it.count == count }.forEach { l ->
                                    BarThumbnail(l, inUse = l == current, focused = l == state.focus) { onPick(l) }
                                }
                            }
                        }
                    }
                }
            }
            BarClock(state, animate)
        }
    }
}

@Composable
private fun BarThumbnail(layout: MultiViewLayout, inUse: Boolean, focused: Boolean, onClick: () -> Unit) {
    val name = t(layout.label)
    val shape = Tokens.SmallShape
    Box(
        Modifier.size(width = 60.dp, height = 40.dp).clip(shape)
            .background(if (focused) Tokens.Focused else if (Tokens.minimal) Color.Transparent else Tokens.Raised)
            .then(if (focused) Modifier.border(Tokens.FocusBorder, Tokens.Cyan, shape) else Modifier)
            .clickable(onClickLabel = name, onClick = onClick)
            .testTag("layout_${layout.id}")
            .semantics { contentDescription = name; selected = inUse },
    ) {
        val tile = if (inUse) Tokens.Cyan else if (focused) Tokens.Text else Tokens.TextSecondary
        val frame = Tokens.Outline
        val gap = Tokens.Surface
        Canvas(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 7.dp)) { drawLayout(layout, tile, frame, gap) }
        if (inUse) {
            Text(
                "✓", modifier = Modifier.align(Alignment.TopEnd).padding(horizontal = 3.dp),
                style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold),
            )
        }
    }
}

/** The line along the bar's foot: full at each key press, empty when the bar goes. Off with Settings → Animations. */
@Composable
private fun BarClock(state: LayoutBarState, animate: Boolean) {
    val left = remember { Animatable(1f) }
    LaunchedEffect(state.touch, state.shown, animate) {
        left.snapTo(1f)
        if (state.shown && animate) left.animateTo(0f, tween(LAYOUT_BAR_MS.toInt(), easing = LinearEasing))
    }
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        if (animate) Box(
            Modifier.fillMaxSize().graphicsLayer { scaleX = left.value; transformOrigin = TransformOrigin(0f, 0.5f) }
                .background(Tokens.Cyan.copy(alpha = 0.6f)),
        )
    }
}
