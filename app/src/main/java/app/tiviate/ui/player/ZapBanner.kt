package app.tiviate.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.data.NowNext
import app.tiviate.data.db.ChannelEntity
import app.tiviate.player.PlaybackState
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.Clock
import app.tiviate.ui.components.ProgressLine
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.progressOf
import app.tiviate.ui.components.minutesLeft
import app.tiviate.ui.components.rememberNow
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.t
import app.tiviate.ui.tf

/** Bottom info bar shown while zapping: channel, now/next, progress and stream badges. */
@Composable
fun ZapBanner(
    channel: ChannelEntity,
    info: NowNext?,
    playback: PlaybackState,
    showNumber: Boolean,
    requestInfo: (String) -> Unit,
    modifier: Modifier = Modifier,
    source: String? = null,
    catchup: app.tiviate.player.PlayerController.CatchupPlay? = null,
    /** The channel's place in a group that counts from 1 (discussion #56); null shows its own number. */
    number: Int? = null,
    /** The seek bar, drawn right above the channel info inside the fade: above the whole banner it floated over the
     *  fade's empty top, mid-screen on a phone held sideways (owner, 3 Dec). */
    above: @Composable () -> Unit = {},
) {
    LaunchedEffect(channel.epgRef) { channel.epgRef?.let(requestInfo) }
    val now = rememberNow()
    val minimal = Tokens.minimal
    Box(
        if (minimal) {
            // Minimalist: one flat bar with square-ish corners, no fade; compact padding.
            modifier
                .fillMaxWidth()
                .padding(start = Tokens.SafeMargin, end = Tokens.SafeMargin, top = 16.dp, bottom = Tokens.SafeMargin)
                .background(if (app.tiviate.ui.theme.ThemeState.solidInfoBar) Color.Black else Tokens.Scrim, Tokens.Shape)
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .testTag("zap_banner")
        } else modifier
            .fillMaxWidth()
            .background(if (app.tiviate.ui.theme.ThemeState.solidInfoBar) Brush.verticalGradient(listOf(Color.Black, Color.Black)) else Brush.verticalGradient(0f to Color.Transparent, 0.3f to Tokens.Scrim, 1f to Tokens.Scrim))
            // ↑ Dark behind all the words, fading only above them: the even fade left the channel name on its faintest part (Reddit, Tokyotree).
            .padding(start = Tokens.SafeMargin, end = Tokens.SafeMargin, top = 64.dp, bottom = 36.dp)
            .testTag("zap_banner"),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(if (minimal) 8.dp else 12.dp)) {
            above()
            ChannelInfo(channel, info, playback, showNumber, now, source, catchup, number)
        }
    }
}

/** Logo, number and name, stream badges, programme on now with progress, next programme and the clock. */
@Composable
fun ChannelInfo(channel: ChannelEntity, info: NowNext?, playback: PlaybackState, showNumber: Boolean, now: Long, source: String? = null, catchup: app.tiviate.player.PlayerController.CatchupPlay? = null, number: Int? = null) {
    val minimal = Tokens.minimal
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (minimal) 14.dp else 20.dp)) {
        ChannelLogo(channel, if (minimal) 64.dp else 88.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (minimal) 2.dp else 4.dp)) {
            // "Show playlist and group name"
            source?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize)) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (showNumber) Text("${number ?: channel.number}", style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Bold))
                Text(channel.name, style = TextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (app.tiviate.ui.theme.ThemeState.showStreamBadges) Badges(playback)
            }
            val current = info?.now
            if (catchup != null) {
                // GitHub #229: from the archive, the programme being watched, not the one on air now (nor what's next).
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${formatTime(catchup.startMs)} – ${formatTime(catchup.stopMs)}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                    Text(catchup.title ?: t("Catch-up"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else if (current != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${formatTime(current.startMs)} – ${formatTime(current.stopMs)}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
                    Text(current.title, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (minimal) ProgressLine(progressOf(current.startMs, current.stopMs, now), Modifier.width(520.dp), height = 2.dp)
                    else ProgressLine(progressOf(current.startMs, current.stopMs, now), Modifier.width(520.dp))
                    Text(tf("%d min left", minutesLeft(current.stopMs, now)), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                }
                info.next?.let { next ->
                    Text(tf("Next: %s  %s", formatTime(next.startMs), next.title), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(t("No programme information"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            }
        }
        Clock(TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Medium))
    }
}

@Composable
private fun Badges(p: PlaybackState) {
    val labels = buildList {
        if (p.videoHeight > 0) add(resolutionLabel(p.videoHeight))
        p.frameRate?.let { add("${"%.0f".format(it)} fps") }
        p.audioLabel?.let { add(it) }
    }
    val minimal = Tokens.minimal
    Row(Modifier.testTag("stream_badges"), horizontalArrangement = Arrangement.spacedBy(if (minimal) 10.dp else 6.dp)) {
        labels.forEach {
            Text(
                it,
                style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium),
                // Minimalist: plain secondary text, no filled badge.
                modifier = if (minimal) Modifier else Modifier.background(Tokens.Raised, Tokens.SmallShape).padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

fun resolutionLabel(height: Int) = when {
    height >= 2000 -> "4K"
    height >= 1000 -> "1080p"
    height >= 700 -> "720p"
    height >= 540 -> "576p"
    else -> "${height}p"
}
