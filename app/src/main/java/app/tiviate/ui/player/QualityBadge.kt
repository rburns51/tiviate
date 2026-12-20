package app.tiviate.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.player.PlaybackState
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay

/** How long the full-screen quality box stays before it fades. */
const val QUALITY_FLASH_MS = 4_000L

/** "30 fps" (59.94 reads "60 fps", as the info bar writes it); null until the rate is known. */
fun frameRateLabel(frameRate: Float?): String? = frameRate?.takeIf { it > 0 }?.let { "${"%.0f".format(it)} fps" }

/** Whether a picture's quality can be shown: it has a size and nothing is wrong with it. */
fun PlaybackState.hasQuality(): Boolean = videoHeight > 0 && issue == null && error == null

/**
 * Sedate TV: the picture quality in one small dark box, "720p · 30 fps". The guide's preview keeps it in its corner;
 * full screen flashes the same box (see [QualityFlash]). The frame rate joins a moment after the picture, once it is
 * measured, and slides in beside the resolution.
 */
@Composable
fun QualityBox(playback: PlaybackState, modifier: Modifier = Modifier, tag: String = "quality_box") {
    val style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold)
    val fps = frameRateLabel(playback.frameRate)
    // The last rate stays in the text while the box closes, so it does not empty before it is gone.
    var lastFps by remember { mutableStateOf(fps) }
    if (fps != null) lastFps = fps
    Row(
        modifier.background(Tokens.Scrim, Tokens.SmallShape).padding(horizontal = 8.dp, vertical = 2.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(resolutionLabel(playback.videoHeight), style = style)
        AnimatedVisibility(
            visible = fps != null,
            enter = if (ThemeState.animations) expandHorizontally(tween(220)) + fadeIn(tween(220)) else expandHorizontally(tween(0)),
            exit = fadeOut(tween(0)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("  ·  ", style = style.copy(color = Tokens.TextSecondary))
                Text(lastFps.orEmpty(), style = style, modifier = Modifier.testTag("${tag}_fps"))
            }
        }
    }
}

/**
 * Full screen: [QualityBox] for a few seconds, then it fades. It comes up when this screen opens (the guide's small
 * picture going full screen), on each channel, when the stream's resolution changes, and when the frame rate
 * becomes known. No setting: it is short and out of the way.
 */
@Composable
fun QualityFlash(playback: PlaybackState, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(false) }
    val ready = playback.hasQuality()
    LaunchedEffect(playback.channelKey, playback.videoHeight, playback.frameRate != null, ready) {
        if (!ready) { shown = false; return@LaunchedEffect }
        shown = true
        delay(QUALITY_FLASH_MS)
        shown = false
    }
    // The box keeps the last picture's numbers while it fades (the state may already be the next channel's zeros).
    var last by remember { mutableStateOf(playback) }
    if (ready) last = playback
    val animate = ThemeState.animations
    AnimatedVisibility(
        visible = shown && ready,
        modifier = modifier,
        enter = fadeIn(tween(if (animate) 180 else 0)),
        exit = fadeOut(tween(if (animate) 600 else 0)),
    ) {
        QualityBox(last, tag = "quality_flash")
    }
}
