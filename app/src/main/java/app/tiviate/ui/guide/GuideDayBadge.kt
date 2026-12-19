package app.tiviate.ui.guide

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens

/**
 * Sedate TV: the day the guide jumped to ("Tomorrow", "Monday 21 December"), or why it didn't, shown briefly over the
 * top of the grid. Fades and drops in a little where animations are on; simply appears where they are off.
 */
@Composable
internal fun GuideDayBadge(text: String?, modifier: Modifier = Modifier) {
    // The last text stays drawn while the badge fades out.
    var shown by remember { mutableStateOf("") }
    if (text != null) shown = text
    val animate = ThemeState.animations
    AnimatedVisibility(
        visible = text != null,
        modifier = modifier,
        enter = if (animate) fadeIn(tween(160)) + slideInVertically(tween(200)) { -it / 3 } else EnterTransition.None,
        exit = if (animate) fadeOut(tween(220)) else ExitTransition.None,
    ) {
        Text(
            shown,
            maxLines = 1,
            modifier = Modifier.background(Tokens.Raised, if (Tokens.minimal) Tokens.PillShape else Tokens.Shape)
                .padding(horizontal = if (Tokens.minimal) 16.dp else 20.dp, vertical = if (Tokens.minimal) 7.dp else 10.dp)
                .testTag("guide_day_label"),
            style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold),
        )
    }
}
