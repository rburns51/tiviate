package app.tiviate.ui.guide

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens

/** What the flying label shows: the channel's number, its name, and its group (when the guide shows more than one). */
internal data class FlyingInfo(val number: String, val name: String, val group: String?)

/**
 * Sedate TV (guide polish): while a held Up or Down flies through the channels, a large channel number over the grid
 * says where the viewer is. It stays a moment after landing, then fades. [read] is called in this label's own scope,
 * so following the focus redraws only the label.
 */
@Composable
internal fun GuideFlyingLabel(flying: Boolean, modifier: Modifier = Modifier, read: () -> FlyingInfo?) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(flying) {
        if (flying) shown = true
        else { kotlinx.coroutines.delay(LINGER_MS); shown = false }
    }
    val animate = ThemeState.animations
    AnimatedVisibility(
        shown,
        modifier = modifier,
        enter = if (animate) fadeIn(tween(140)) + scaleIn(tween(140), initialScale = 0.94f) else fadeIn(tween(0)),
        exit = if (animate) fadeOut(tween(260)) + scaleOut(tween(260), targetScale = 0.97f) else fadeOut(tween(0)),
    ) {
        val info = read() ?: return@AnimatedVisibility
        Column(
            Modifier
                .widthIn(min = 150.dp, max = 320.dp)
                .background(Tokens.Surface.copy(alpha = 0.94f), Tokens.Shape)
                .border(1.dp, Tokens.Outline, Tokens.Shape)
                .padding(horizontal = 26.dp, vertical = 12.dp)
                .testTag("guide_flying_label"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(info.number, maxLines = 1, style = TextStyle(color = Tokens.Text, fontSize = 44.sp, fontWeight = FontWeight.Bold))
            Text(info.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
            // Sedate TV (ui-fix): in All channels the group is the landmark while flying, so it reads at body size.
            info.group?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("guide_flying_group"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold)) }
        }
    }
}

private const val LINGER_MS = 600L
