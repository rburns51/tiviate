package app.tiviate.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens

/**
 * A loading placeholder (the owner, 15 Dec 2026: a skeleton with a shimmer, not the word "Loading…"): [shape] in grey, a
 * soft light sweeping across it. The sweep is read while drawing, so the screen isn't recomposed on every frame.
 */
@Composable
fun SkeletonBlock(modifier: Modifier, shape: Shape = Tokens.PillShape) {
    val sweep = rememberInfiniteTransition(label = "skeleton").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart), label = "sweep",
    )
    val base = Tokens.Raised
    val light = Tokens.Outline
    Box(
        modifier.clip(shape).drawBehind {
            drawRect(base)
            val band = size.width.coerceAtLeast(120f) * 0.7f
            val x = -band + (size.width + 2 * band) * sweep.value
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, light, Color.Transparent), startX = x, endX = x + band))
        },
    )
}

/** A row of loading cards, each the size of the card that will come: a short top line, two lines with a round badge, a bottom line. */
@Composable
fun SkeletonCardRow(count: Int = 3, width: Dp = 290.dp, height: Dp = 132.dp) {
    val loading = t("Loading…")
    Row(Modifier.testTag("skeleton_cards").semantics { contentDescription = loading }, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp)) {
        repeat(count) {
            Column(
                Modifier.width(width).height(height).background(Tokens.Surface, if (Tokens.minimal) Tokens.Shape else RoundedCornerShape(18.dp)).padding(if (Tokens.minimal) 12.dp else 15.dp),
                verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp),
            ) {
                SkeletonBlock(Modifier.width(width * 0.35f).height(11.dp))
                repeat(2) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SkeletonBlock(Modifier.size(26.dp), CircleShape)
                        SkeletonBlock(Modifier.width(width * 0.55f).height(13.dp))
                    }
                }
                SkeletonBlock(Modifier.width(width * 0.5f).height(10.dp))
            }
        }
    }
}

/** A section still loading: a placeholder for its title, then a row of loading cards. */
@Composable
fun SkeletonSection(count: Int = 3, width: Dp = 290.dp, height: Dp = 132.dp) {
    Column(verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 12.dp)) {
        SkeletonBlock(Modifier.padding(top = 4.dp).width(130.dp).height(16.dp))
        SkeletonCardRow(count, width, height)
    }
}
