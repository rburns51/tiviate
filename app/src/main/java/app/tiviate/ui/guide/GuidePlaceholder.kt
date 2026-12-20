package app.tiviate.ui.guide

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens

/*
 * Sedate TV (guide polish): what a guide row shows while its programmes are on their way, and the guide's motion timings.
 */

object GuideMotion {
    /** One row's scroll after a press. */
    const val ROW_MS = 160

    /** A row's programmes settling in when they arrive. */
    const val APPEAR_MS = 160

    /** How far (dp) arriving programmes slide while they fade in. */
    const val APPEAR_SLIDE_DP = 6f

    /** A logo fading in once fetched. */
    const val LOGO_MS = 180

    /** One breath of the loading placeholders: slow, so a guide still loading looks calm. */
    const val PULSE_MS = 1_600L
}

/** The loading placeholders' brightness at frame time [ms], 0 to 1: every row breathes together, whenever it appeared. */
fun pulseAt(ms: Long): Float = (0.5 - 0.5 * kotlin.math.cos(2 * Math.PI * Math.floorMod(ms, GuideMotion.PULSE_MS) / GuideMotion.PULSE_MS)).toFloat()

/** The loading placeholders' brightness, moving only while one is on screen and only with Settings → Animations on. */
@Composable
internal fun rememberPulse(): State<Float> {
    val animate = ThemeState.animations
    return produceState(0.5f, animate) {
        if (!animate) { value = 0.5f; return@produceState }
        // An infinite animation as Compose counts them: UI tests and battery savers can pause it.
        while (true) androidx.compose.animation.core.withInfiniteAnimationFrameMillis { value = pulseAt(it) }
    }
}

/**
 * A loading row's strip: soft blocks in the shape of a row of programmes ([placeholderBlocks], fixed per channel), each
 * with a faint line where a title will be. Drawn only (no layout), and [alpha] is read while drawing, so neither the
 * breathing nor the fade out recomposes anything.
 */
@Composable
internal fun StripPlaceholder(seed: Long, alpha: () -> Float, modifier: Modifier = Modifier) {
    val blocks = remember(seed) { placeholderBlocks(seed) }
    val pulse = rememberPulse()
    val fill = Tokens.Surface
    val line = Tokens.Raised
    Spacer(
        modifier.fillMaxSize().drawBehind {
            val a = alpha().coerceIn(0f, 1f)
            if (a <= 0f) return@drawBehind
            val gap = (if (Tokens.minimal) 2.dp else 3.dp).toPx()
            val r = CornerRadius((if (Tokens.minimal) 4.dp else 10.dp).toPx())
            val breath = 0.55f + 0.3f * pulse.value
            val pad = 10.dp.toPx()
            val lineH = 6.dp.toPx()
            for ((start, width) in blocks) {
                val x = start * size.width
                val w = width * size.width - gap
                if (w <= 0f) continue
                drawRoundRect(fill, topLeft = Offset(x, 0f), size = Size(w, size.height), cornerRadius = r, alpha = a * breath)
                val lw = (w - 2 * pad) * 0.55f
                if (lw > 8.dp.toPx()) {
                    drawRoundRect(line, topLeft = Offset(x + pad, size.height / 2 - lineH / 2), size = Size(lw, lineH), cornerRadius = CornerRadius(lineH / 2), alpha = a * breath)
                }
            }
        },
    )
}

/** A channel cell whose channel is still being read: a logo tile and a name line, breathing like the strip. */
@Composable
internal fun ChannelCellPlaceholder(logo: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    val pulse = rememberPulse()
    val line = Tokens.Raised
    Box(
        modifier.fillMaxSize().drawBehind {
            val breath = 0.55f + 0.3f * pulse.value
            val l = logo.toPx()
            val top = (size.height - l) / 2
            drawRoundRect(line, topLeft = Offset(44.dp.toPx(), top), size = Size(l, l), cornerRadius = CornerRadius(6.dp.toPx()), alpha = breath)
            val h = 8.dp.toPx()
            val x = 44.dp.toPx() + l + 10.dp.toPx()
            drawRoundRect(line, topLeft = Offset(x, size.height / 2 - h / 2), size = Size((size.width - x - 16.dp.toPx()).coerceAtLeast(0f) * 0.6f, h), cornerRadius = CornerRadius(h / 2), alpha = breath)
        },
    )
}
