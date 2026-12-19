package app.tiviate.ui.guide

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.core.catchup.Catchup
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens

private const val DAY = 86_400_000L
private val ON_AIR = Color(0xFF0F1A2E)

/**
 * [channel]'s programmes, from as far back as its archive (or [pastDays] of guide) reaches to two days ahead.
 * Reloaded every five minutes of [now].
 */
@Composable
fun rememberChannelProgrammes(channel: ChannelEntity?, pastDays: Int, now: Long, guessCatchup: Boolean = false): List<ProgrammeEntity> {
    val graph = LocalGraph.current
    val ref = channel?.epgRef
    val archive = channel != null && Catchup.supported(Catchup.effectiveType(channel.catchupType, channel.catchupSource, guessCatchup), channel.catchupSource)
    val back = maxOf(pastDays, if (archive) channel?.catchupDays?.takeIf { it > 0 } ?: Catchup.DEFAULT_DAYS else 0)
    val list by produceState(emptyList<ProgrammeEntity>(), ref, back, now / 300_000) {
        value = if (ref == null) emptyList() else graph.db.epg().programmesFor(listOf(ref), now - back * DAY, now + 2 * DAY)
    }
    return list
}

/** Where a channel's list starts: the programme on air, else the next one, else the last. */
fun onAirIndex(programmes: List<ProgrammeEntity>, now: Long): Int =
    programmes.indexOfFirst { it.stopMs > now }.let { if (it < 0) programmes.lastIndex else it }

/**
 * One channel's programmes as a list (GitHub issue #5): day, time, title, and ↺ on what can be watched again
 * from the archive. [selected]: the remote's place in it (TV); [onClick]: a tap (touch screens).
 */
@Composable
fun ChannelProgrammes(
    channel: ChannelEntity?,
    programmes: List<ProgrammeEntity>,
    now: Long,
    selected: Int?,
    state: LazyListState,
    modifier: Modifier = Modifier,
    /** Settings → Playback → Try catch-up even when the playlist says nothing about it (PR #39). */
    guessCatchup: Boolean = false,
    onClick: ((ProgrammeEntity) -> Unit)? = null,
) {
    Box(modifier.testTag("guide_channel_programmes")) {
        if (channel == null || programmes.isEmpty()) {
            Text(t("No programme information"), modifier = Modifier.align(Alignment.Center), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            return@Box
        }
        LazyColumn(state = state, modifier = Modifier.fillMaxSize(), userScrollEnabled = onClick != null, contentPadding = PaddingValues(vertical = 4.dp)) {
            itemsIndexed(programmes, key = { _, p -> p.id }) { i, p ->
                Column {
                    val day = dayLabel(p.startMs, now)
                    if (i == 0 || dayLabel(programmes[i - 1].startMs, now) != day) {
                        Text(day, modifier = Modifier.padding(start = 12.dp, top = if (Tokens.minimal) 6.dp else 8.dp, bottom = if (Tokens.minimal) 2.dp else 4.dp), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                    }
                    // Never focusable: on a TV the guide takes the remote's keys in one place.
                    ProgrammeLine(channel, p, now, i == selected, guessCatchup, if (onClick == null) Modifier else Modifier.focusProperties { canFocus = false }.clickable { onClick(p) })
                }
            }
        }
    }
}

@Composable
private fun ProgrammeLine(channel: ChannelEntity, p: ProgrammeEntity, now: Long, selected: Boolean, guessCatchup: Boolean, modifier: Modifier) {
    val live = p.startMs <= now && now < p.stopMs
    val replay = Catchup.available(Catchup.effectiveType(channel.catchupType, channel.catchupSource, guessCatchup), channel.catchupSource, channel.catchupDays, p.startMs, p.stopMs, now)
    Row(
        modifier.fillMaxWidth()
            // Minimalist on a touch screen: at least 48 dp to tap (the compact rows were 32 dp), the text in the middle.
            .then(if (Tokens.minimal && app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV) Modifier.heightIn(min = 48.dp) else Modifier)
            .padding(horizontal = 4.dp, vertical = if (Tokens.minimal) 1.dp else 2.dp)
            .then(
                if (Tokens.minimal) {
                    // Minimalist: the remote's place takes the standard focus look; the one on air only a thin accent bar at the left.
                    Modifier.background(if (selected) Tokens.Focused else Color.Transparent, Tokens.SmallShape)
                        .then(if (live) Modifier.drawBehind { drawRect(Tokens.Cyan, size = size.copy(width = 2.dp.toPx())) } else Modifier)
                } else Modifier.background(if (selected) Tokens.Raised else if (live) ON_AIR else Color.Transparent, Tokens.SmallShape),
            )
            .then(if (selected) Modifier.border(if (Tokens.minimal) Tokens.FocusBorder else 1.dp, if (Tokens.minimal) Tokens.Selector else Tokens.Selector.copy(alpha = 0.45f), Tokens.SmallShape).testTag("guide_programme_selected") else Modifier)
            // Minimalist: compact rows (the corners already follow Tokens.SmallShape).
            .padding(horizontal = if (Tokens.minimal) 10.dp else 12.dp, vertical = if (Tokens.minimal) 6.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 10.dp else 12.dp),
    ) {
        Text(
            formatTime(p.startMs), modifier = Modifier.width(56.dp),
            style = TextStyle(color = if (live) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
        )
        if (replay) Icon(Icons.Rounded.History, contentDescription = t("Catch-up"), tint = Tokens.Cyan, modifier = Modifier.size(14.dp))
        Text(
            // GitHub #33: a long title wraps (up to three lines) instead of being cut.
            p.title, modifier = Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = if (p.stopMs <= now && !selected) Tokens.TextSecondary else Tokens.Text,
                fontSize = Tokens.BodySize, fontWeight = if (live || selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
        )
    }
}

/** "TV guide · This channel" above the TV guide: Up from the top row reaches them, Left and Right switch, a click picks one. */
@Composable
internal fun GuideTabs(listView: Boolean, focused: Boolean, onPick: (list: Boolean) -> Unit) {
    Row(
        Modifier.padding(start = if (Tokens.minimal) 8.dp else 4.dp, bottom = if (Tokens.minimal) 4.dp else 6.dp).then(if (focused) Modifier.testTag("guide_tabs_focused") else Modifier),
        horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 16.dp else 8.dp),
    ) {
        for ((label, list) in listOf(t("TV guide") to false, t("Channel schedule") to true)) {
            val on = list == listView
            if (Tokens.minimal) {
                // Minimalist: plain text tabs; the selected one in the accent with a line under it (yellow while the tabs have the remote).
                val mark = if (focused) Tokens.Selector else Tokens.Cyan
                Text(
                    label,
                    modifier = Modifier
                        .focusProperties { canFocus = false }
                        .clickable { onPick(list) }
                        .then(if (on) Modifier.drawBehind { val h = 2.dp.toPx(); drawRect(mark, topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - h), size = size.copy(height = h)) } else Modifier)
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    style = TextStyle(
                        color = if (on) mark else Tokens.TextSecondary,
                        fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold,
                    ),
                )
                continue
            }
            Text(
                label,
                modifier = Modifier
                    .focusProperties { canFocus = false }
                    .clickable { onPick(list) }
                    .background(if (on && focused) Tokens.Selector else if (on) Tokens.Raised else Color.Transparent, Tokens.PillShape)
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                style = TextStyle(
                    color = if (on && focused) Tokens.Background else if (on) Tokens.Text else Tokens.TextSecondary,
                    fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold,
                ),
            )
        }
    }
}
