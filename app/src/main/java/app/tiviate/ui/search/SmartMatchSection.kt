package app.tiviate.ui.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.tiviate.core.smart.Confidence
import app.tiviate.data.NowNext
import app.tiviate.data.ProgrammeHit
import app.tiviate.data.SmartChannelHit
import app.tiviate.data.SmartFound
import app.tiviate.data.SmartHit
import app.tiviate.data.db.ChannelEntity
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.FocusRoom
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ProgressLine
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.minutesLeft
import app.tiviate.ui.components.progressOf
import app.tiviate.ui.components.roomForFocus
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens

/** Where Smart Match is for the typed words: not asked, waiting for the model, or answered. */
sealed interface SmartState {
    data object Off : SmartState
    data object Asking : SmartState
    data class Answered(val found: SmartFound) : SmartState
}

/** A programme on now or starting within this long sits under "On Now & Next"; a later one under "Later This Week", where OK sets a reminder. */
private const val SOON_MS = 3 * 3_600_000L

/**
 * Sedate TV: what the AI model picked for the typed words, above the plain results. While the model works the header
 * pulses over placeholder cards; an answer's cards rise in one after another; no answer and the section folds away.
 * A sure pick has the accent's outline, a fair one is plain, and a doubtful one shows only when there is nothing
 * better, under "Possibly Related".
 */
@Composable
internal fun SmartMatchSection(state: SmartState, playing: ChannelEntity?, onPlay: (ChannelEntity) -> Unit, onRemind: (ProgrammeHit) -> Unit) {
    val shown = state is SmartState.Asking || (state is SmartState.Answered && !state.found.isEmpty)
    val motion = ThemeState.animations
    AnimatedVisibility(
        shown,
        enter = if (motion) fadeIn(tween(220)) + expandVertically(tween(260, easing = FastOutSlowInEasing)) else fadeIn(tween(0)),
        exit = if (motion) fadeOut(tween(180)) + shrinkVertically(tween(220)) else fadeOut(tween(0)),
    ) {
        Column(Modifier.fillMaxWidth().testTag("smart_match"), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
            val found = (state as? SmartState.Answered)?.found
            val low = found?.onlyLow == true
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (low) t("Possibly Related") else t("Smart Match"), modifier = Modifier.testTag("smart_match_title"),
                    style = TextStyle(color = if (low) Tokens.Text else Tokens.Cyan, fontSize = if (Tokens.minimal) 16.sp else 18.sp, fontWeight = FontWeight.Bold),
                )
                if (found == null) Dots()
                Text(
                    when {
                        found == null -> t("Looking through your guide")
                        low -> t("Nothing in your guide matches that closely")
                        else -> counted(found)
                    },
                    style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                )
            }
            if (found == null) {
                Row(Modifier.testTag("smart_match_waiting"), horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp)) { repeat(4) { Placeholder() } }
            } else {
                val now = System.currentTimeMillis()
                val soon = found.programmes.filter { it.hit.programme.startMs < now + SOON_MS }
                val later = found.programmes.filter { it.hit.programme.startMs >= now + SOON_MS }
                // Whichever kind the model is surer of goes first.
                val channelsFirst = found.channels.isNotEmpty() && (found.programmes.isEmpty() || found.channels.first().confidence < found.programmes.first().confidence)
                if (channelsFirst) SmartChannels(found.channels, playing, onPlay)
                SmartProgrammes(t("On Now & Next"), soon, "smart_programme", withDay = false, bell = false, now = now) { onPlay(it.channel) }
                SmartProgrammes(t("Later This Week"), later, "smart_later", withDay = true, bell = true, now = now, onClick = onRemind)
                if (!channelsFirst) SmartChannels(found.channels, playing, onPlay)
            }
        }
    }
}

@Composable
private fun counted(found: SmartFound): String {
    val p = found.programmes.size
    val c = found.channels.size
    return when {
        p > 0 && c > 0 -> tf("%1\$d programmes and %2\$d channels", p, c)
        p > 0 -> tf("%d programmes", p)
        else -> tf("%d channels", c)
    }
}

@Composable
private fun Label(text: String) = Text(text, style = TextStyle(color = Tokens.TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))

/** How sure the model is, as the card's frame: the accent for a sure pick, nothing for a fair one, a thin grey line for a doubtful one. */
@Composable
private fun Modifier.sure(confidence: Confidence, shape: androidx.compose.ui.graphics.Shape): Modifier = when (confidence) {
    Confidence.HIGH -> border(1.dp, Tokens.Cyan.copy(alpha = 0.6f), shape)
    Confidence.MEDIUM -> this
    Confidence.LOW -> border(1.dp, Tokens.TextSecondary.copy(alpha = 0.25f), shape)
}

@Composable
private fun container(confidence: Confidence): Color = when (confidence) {
    Confidence.HIGH -> Tokens.Cyan.copy(alpha = 0.08f)
    Confidence.MEDIUM -> Tokens.Surface
    Confidence.LOW -> Color.Transparent
}

/** A card rising into place, each a moment after the one before it. */
@Composable
private fun Modifier.riseIn(order: Int, key: Any?): Modifier {
    if (!ThemeState.animations) return this
    val shown = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        kotlinx.coroutines.delay(60L * order.coerceAtMost(8))
        shown.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
    }
    return graphicsLayer { alpha = shown.value; translationY = (1f - shown.value) * 12.dp.toPx() }
}

@Composable
private fun SmartProgrammes(title: String, hits: List<SmartHit>, tag: String, withDay: Boolean, bell: Boolean, now: Long, onClick: (ProgrammeHit) -> Unit) {
    if (hits.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 10.dp)) {
        Label(title)
        LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp)) {
            itemsIndexed(hits, key = { _, h -> h.hit.programme.title }) { i, smart ->
                val p = smart.hit.programme
                val live = p.startMs <= now && now < p.stopMs
                val time = "${formatTime(p.startMs)} – ${formatTime(p.stopMs)}"
                val whenText = when {
                    live -> app.tiviate.ui.guide.timeLeft(minutesLeft(p.stopMs, now))
                    withDay || !android.text.format.DateUtils.isToday(p.startMs) -> app.tiviate.ui.guide.dayLabel(p.startMs, now) + " · " + time
                    else -> time
                }
                val shape = if (Tokens.minimal) Tokens.Shape else androidx.compose.foundation.shape.RoundedCornerShape(18.dp)
                val doubtful = smart.confidence == Confidence.LOW
                FocusSurface(
                    onClick = { onClick(smart.hit) }, shape = shape, container = container(smart.confidence),
                    modifier = Modifier.riseIn(i, p.title).width(290.dp).sure(smart.confidence, shape).testTag("${tag}_$i"),
                ) {
                    Column(Modifier.padding(horizontal = if (Tokens.minimal) 10.dp else 15.dp, vertical = if (Tokens.minimal) 8.dp else 13.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 3.dp else 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            ChannelLogo(smart.hit.channel, 30.dp)
                            Text(smart.hit.channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                        }
                        Text(p.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Bold))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (bell && !live) androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Notifications, contentDescription = t("Remind me"), tint = if (doubtful) Tokens.TextSecondary else Tokens.Cyan, modifier = Modifier.size(15.dp))
                            Text(whenText, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (doubtful) Tokens.TextSecondary else Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                        }
                        if (live) ProgressLine(progressOf(p.startMs, p.stopMs, now), Modifier.padding(top = 4.dp), height = 2.dp)
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartChannels(hits: List<SmartChannelHit>, playing: ChannelEntity?, onPlay: (ChannelEntity) -> Unit) {
    if (hits.isEmpty()) return
    val graph = LocalGraph.current
    val nowOn by produceState(emptyMap<String, NowNext>(), hits) { value = graph.channels.nowNext(hits.mapNotNull { it.channel.epgRef }) }
    Column(verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 10.dp)) {
        Label(t("Channels"))
        LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp)) {
            itemsIndexed(hits, key = { _, h -> h.channel.id }) { i, smart ->
                val c = smart.channel
                FocusSurface(
                    onClick = { onPlay(c) }, shape = Tokens.RowShape, container = container(smart.confidence),
                    modifier = Modifier.riseIn(i, c.id).width(260.dp).sure(smart.confidence, Tokens.RowShape).testTag("smart_channel_$i"),
                ) {
                    Row(Modifier.padding(horizontal = if (Tokens.minimal) 10.dp else 12.dp, vertical = if (Tokens.minimal) Tokens.RowPadV else 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 10.dp else 12.dp)) {
                        ChannelLogo(c, 40.dp)
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(c.name, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                                if (c.stableKey == playing?.stableKey && c.playlistId == playing.playlistId) app.tiviate.ui.guide.PlayingBars("smart_channel_playing")
                            }
                            c.epgRef?.let { nowOn[it]?.now }?.let { p ->
                                Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (smart.confidence == Confidence.LOW) Tokens.TextSecondary else Tokens.Cyan, fontSize = Tokens.CaptionSize))
                                ProgressLine(progressOf(p.startMs, p.stopMs, System.currentTimeMillis()), Modifier.padding(top = 3.dp), height = 2.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Three dots pulsing one after another while the model works. */
@Composable
private fun Dots() {
    if (!ThemeState.animations) return
    val pulse = rememberInfiniteTransition(label = "smart")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            val a by pulse.animateFloat(0.25f, 1f, infiniteRepeatable(tween(600, delayMillis = i * 200), RepeatMode.Reverse), label = "dot$i")
            Box(Modifier.size(5.dp).graphicsLayer { alpha = a }.background(Tokens.Cyan, CircleShape))
        }
    }
}

/** A card's place while the model works. */
@Composable
private fun Placeholder() {
    val a = if (ThemeState.animations) {
        val pulse = rememberInfiniteTransition(label = "smart_wait")
        pulse.animateFloat(0.45f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "wait").value
    } else 1f
    Box(Modifier.width(290.dp).height(84.dp).graphicsLayer { alpha = a }.background(Tokens.Surface, if (Tokens.minimal) Tokens.Shape else androidx.compose.foundation.shape.RoundedCornerShape(18.dp)))
}
