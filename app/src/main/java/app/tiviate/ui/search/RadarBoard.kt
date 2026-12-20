package app.tiviate.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import app.tiviate.ui.components.verticalEdgeFade
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChildCare
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Newspaper
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.core.match.ProgrammeKind
import app.tiviate.data.ProgrammeHit
import app.tiviate.data.RadarNow
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.FocusRoom
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.SkeletonBlock
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.minutesLeft
import app.tiviate.ui.components.roomForFocus
import app.tiviate.ui.guide.timeLeft
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens

/** The kinds Radar shows (null: all), with their names and icons. */
@Composable
internal fun radarKinds(): List<Triple<ProgrammeKind?, String, ImageVector>> = listOf(
    Triple(null, t("All"), Icons.Rounded.Radar),
    Triple(ProgrammeKind.SPORTS, t("Sports"), Icons.Rounded.SportsSoccer),
    Triple(ProgrammeKind.MOVIES, t("Movies"), Icons.Rounded.Movie),
    Triple(ProgrammeKind.SERIES, t("Series"), Icons.Rounded.Tv),
    Triple(ProgrammeKind.NEWS, t("News"), Icons.Rounded.Newspaper),
    Triple(ProgrammeKind.KIDS, t("Kids"), Icons.Rounded.ChildCare),
    Triple(ProgrammeKind.DOCUMENTARIES, t("Documentaries"), Icons.Rounded.Explore),
)

/**
 * What an empty Radar says. With "Favorites only" on (Discussion 151): how to add favourites when there are none, else
 * that none of them has anything now, and how to see every channel again.
 */
internal fun radarEmptyText(favoritesOnly: Boolean, hasFavorites: Boolean): String = when {
    !favoritesOnly -> t("Nothing in your TV guide starts around now. Radar lists what the guide shows starting in the last half hour and the next two hours.")
    !hasFavorites -> t("You have no favorite channels yet.") + " " + t("Hold OK on a channel and choose Add to Favorites.")
    else -> t("Nothing on your favorite channels starts around now. Turn off Favorites only to see every channel.")
}

/**
 * A TV's left column: the title, what Radar lists, "Favorites only" (Discussion 151; above the kinds, as Sports' "Live
 * events only", and never hidden, so the remote can always turn it off) and the kinds with how many shows each has.
 */
@Composable
internal fun RadarSide(
    kind: ProgrammeKind?, found: RadarNow?, favoritesOnly: Boolean, first: FocusRequester, onKind: (ProgrammeKind?) -> Unit, onFavoritesOnly: () -> Unit,
) {
    Column(
        Modifier.width(270.dp).fillMaxHeight().verticalScroll(rememberScrollState())
            .padding(start = Tokens.SafeMargin, top = Tokens.SafeMargin, bottom = Tokens.SafeMargin),
        verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // Minimalist: no tonal icon badge in front of the title.
            if (Tokens.RowIcons) Box(Modifier.size(44.dp).background(Tokens.Cyan.copy(alpha = 0.16f), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Radar, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(24.dp))
            }
            Text(t("Radar"), style = if (Tokens.minimal) TextStyle(color = Tokens.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold) else TextStyle(color = Tokens.Text, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.3).sp))
        }
        Text(
            t("What started in the last half hour and what starts in the next two hours, from your TV guide."),
            modifier = Modifier.padding(start = 2.dp, bottom = 8.dp),
            style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
        )
        app.tiviate.ui.components.ToggleRow(t("Favorites only"), favoritesOnly, onFavoritesOnly, tag = "radar_favorites_only", icon = Icons.Rounded.Star)
        radarKinds().forEachIndexed { i, (k, label, icon) ->
            LeagueRow(label, found?.count(k, favoritesOnly), k == kind, "radar_kind_$i", icon, if (i == 0) Modifier.focusRequester(first) else Modifier) { onKind(k) }
        }
    }
}

/** A phone's kinds: a row of chips above the list, "Favorites only" first (said On or Off, as Sports' "Live events only"). */
@Composable
internal fun RadarKindChips(
    kind: ProgrammeKind?, found: RadarNow?, favoritesOnly: Boolean, first: FocusRequester, onKind: (ProgrammeKind?) -> Unit, onFavoritesOnly: () -> Unit,
) {
    val kinds = radarKinds()
    // Minimalist: the chips are drawn (and hit) over the list under them. A row of the list scrolled half out of view
    // reached up over the chips' lower part, and Movies and Series were left 30 dp to tap instead of 48.
    LazyRow(Modifier.roomForFocus().then(if (Tokens.minimal) Modifier.zIndex(1f) else Modifier), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 10.dp)) {
        item(key = "favorites") {
            app.tiviate.ui.library.Chip(t("Favorites only") + ": " + (if (favoritesOnly) t("On") else t("Off")), favoritesOnly, "radar_favorites_only", onClick = onFavoritesOnly)
        }
        itemsIndexed(kinds) { i, (k, label, _) ->
            val count = found?.count(k, favoritesOnly)?.let { "  $it" }.orEmpty()
            app.tiviate.ui.library.Chip(label + count, k == kind, "radar_kind_$i", if (i == 0) Modifier.focusRequester(first) else Modifier) { onKind(k) }
        }
    }
}

private val TIME_COLUMN = 74.dp

/**
 * The timeline: what started (oldest first, so the newest sits just above the Now line), the Now line, then what starts
 * soon. A run of shows starting together shows its time once, in the column on the left. [target] goes on the newest
 * show that started (else the first to come): the list opens there. Tags count [RadarNow.started] newest first.
 * [empty]: what it says when there is nothing to show.
 */
@Composable
internal fun RadarTimeline(
    found: RadarNow?, now: Long, state: LazyListState, target: FocusRequester, reminders: Set<String>, empty: String, modifier: Modifier,
    onFocus: (ProgrammeHit) -> Unit, onOk: (ProgrammeHit) -> Unit,
) {
    when {
        // Loading: rows of placeholders with a shimmer, where the shows will be.
        found == null -> Column(modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 4.dp else 10.dp)) {
            repeat(6) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(TIME_COLUMN)) { if (it % 3 == 0) SkeletonBlock(Modifier.width(52.dp).height(14.dp)) }
                    SkeletonBlock(Modifier.fillMaxWidth().height(if (Tokens.minimal) 46.dp else 58.dp), if (Tokens.minimal) Tokens.Shape else RoundedCornerShape(16.dp))
                }
            }
        }
        found.started.isEmpty() && found.soon.isEmpty() -> Text(
            empty,
            modifier = modifier.padding(top = 8.dp).testTag("radar_empty"),
            style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize),
        )
        else -> {
            val started = remember(found) { found.started.asReversed() }
            // Minimalist: rows cut by the list's edges fade out instead of ending mid-letter.
            LazyColumn(modifier.then(if (Tokens.minimal) Modifier.verticalEdgeFade(state) else Modifier), state = state, contentPadding = PaddingValues(top = 8.dp, bottom = Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 4.dp else 8.dp)) {
                itemsIndexed(started, key = { _, h -> h.programme.id }) { i, hit ->
                    val newest = started.size - 1 - i
                    RadarRow(
                        hit, i == 0 || started[i - 1].programme.startMs != hit.programme.startMs, now, "radar_started_$newest", false,
                        if (newest == 0) Modifier.focusRequester(target) else Modifier, onFocus, onOk,
                    )
                }
                item(key = "now") { NowMarker(now) }
                itemsIndexed(found.soon, key = { _, h -> h.programme.id }) { i, hit ->
                    val p = hit.programme
                    RadarRow(
                        hit, i == 0 || found.soon[i - 1].programme.startMs != p.startMs, now, "radar_soon_$i",
                        app.tiviate.data.Reminders.key(hit.channel.playlistId, hit.channel.stableKey, p.startMs) in reminders,
                        if (i == 0 && started.isEmpty()) Modifier.focusRequester(target) else Modifier, onFocus, onOk,
                    )
                }
            }
        }
    }
}

/** The line between what started and what is to come, with the time now. */
@Composable
private fun NowMarker(now: Long) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("radar_now"), verticalAlignment = Alignment.CenterVertically) {
        Text(
            t("Now") + " · " + formatTime(now), maxLines = 1,
            // Minimalist: plain accent text before the line, not a filled pill.
            modifier = if (Tokens.minimal) Modifier.padding(end = 8.dp) else Modifier.background(Tokens.Cyan, Tokens.PillShape).padding(horizontal = 12.dp, vertical = 4.dp),
            style = TextStyle(color = if (Tokens.minimal) Tokens.Cyan else Tokens.Background, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold),
        )
        Box(Modifier.weight(1f).height(2.dp).background(Tokens.Cyan))
    }
}

/** A show: its start in the time column ([showTime]: the first of a run), then logo, title and channel; a bar while on air, a bell when a reminder is set. */
@Composable
private fun RadarRow(
    hit: ProgrammeHit, showTime: Boolean, now: Long, tag: String, reminded: Boolean, modifier: Modifier,
    onFocus: (ProgrammeHit) -> Unit, onOk: (ProgrammeHit) -> Unit,
) {
    val p = hit.programme
    var focused by remember { mutableStateOf(false) }
    // The focused row draws over its neighbours: a later row would cover the bottom of its focus ring.
    Row(Modifier.fillMaxWidth().zIndex(if (focused) 1f else 0f).padding(top = if (showTime) 4.dp else 0.dp)) {
        Box(Modifier.width(TIME_COLUMN).padding(top = if (Tokens.minimal) 8.dp else 12.dp)) {
            if (showTime) Text(formatTime(p.startMs), maxLines = 1, style = TextStyle(color = Tokens.Text, fontSize = 14.sp, fontWeight = FontWeight.Bold))
        }
        FocusSurface(
            onClick = { onOk(hit) },
            modifier = modifier.weight(1f).testTag(tag).onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus(hit) },
            shape = if (Tokens.minimal) Tokens.Shape else RoundedCornerShape(16.dp), scale = 1.02f,
        ) {
            Column {
                Row(Modifier.padding(horizontal = if (Tokens.minimal) 10.dp else 12.dp, vertical = if (Tokens.minimal) Tokens.RowPadV else 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 10.dp else 12.dp)) {
                    ChannelLogo(hit.channel, if (Tokens.minimal) 30.dp else 36.dp)
                    Column(Modifier.weight(1f)) {
                        Text(app.tiviate.core.match.Matchup.oneLine(p.title, p.subtitle), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold))
                        Text(hit.channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    }
                    if (reminded) Icon(Icons.Rounded.Notifications, contentDescription = t("Reminder set"), tint = Tokens.Cyan, modifier = Modifier.size(18.dp))
                }
                if (p.startMs <= now) Progress(p.startMs, p.stopMs, now, Modifier.padding(start = if (Tokens.minimal) 10.dp else 12.dp, end = if (Tokens.minimal) 10.dp else 12.dp, bottom = if (Tokens.minimal) 6.dp else 8.dp))
            }
        }
    }
}

@Composable
private fun Progress(startMs: Long, stopMs: Long, now: Long, modifier: Modifier) {
    val f = ((now - startMs).toFloat() / (stopMs - startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
    // A progress bar stays round in both styles.
    Box(modifier.fillMaxWidth().height(if (Tokens.minimal) 2.dp else 3.dp).background(Tokens.Outline, Tokens.RoundShape)) {
        Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Tokens.Cyan, Tokens.RoundShape))
    }
}

/**
 * The show with the focus, beside the list: channel, title, times, how long ago it started (and what is left) or how soon
 * it starts, its story, and what OK does. [canRecord]: OK on a show to come offers recording too.
 */
@Composable
internal fun RadarDetails(hit: ProgrammeHit?, now: Long, playing: Boolean, reminded: Boolean, canRecord: Boolean, modifier: Modifier) {
    Column(
        modifier.background(Tokens.Surface, if (Tokens.minimal) Tokens.Shape else RoundedCornerShape(22.dp)).padding(if (Tokens.minimal) 12.dp else 18.dp).testTag("radar_details"),
        verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 8.dp),
    ) {
        if (hit == null) {
            SkeletonBlock(Modifier.width(120.dp).height(14.dp))
            SkeletonBlock(Modifier.fillMaxWidth().height(22.dp))
            SkeletonBlock(Modifier.width(140.dp).height(14.dp))
            return@Column
        }
        val p = hit.programme
        val started = p.startMs <= now
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ChannelLogo(hit.channel, 30.dp)
            Text(hit.channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
        }
        Text(app.tiviate.core.match.Matchup.oneLine(p.title, p.subtitle), maxLines = 3, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = 20.sp, fontWeight = FontWeight.Bold, lineHeight = 25.sp))
        Text(
            formatTime(p.startMs) + " – " + formatTime(p.stopMs) + p.episode?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
        )
        val ago = ((now - p.startMs) / 60_000).toInt()
        Text(
            if (started) (if (ago < 1) t("Just started") else tf("Started %s ago", tf("%d min", ago))) + " · " + timeLeft(minutesLeft(p.stopMs, now))
            else tf("Starts in %s", app.tiviate.ui.components.hoursMinutes(minutesLeft(p.startMs, now))),
            maxLines = 2, modifier = Modifier.testTag("radar_details_when"),
            style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
        )
        if (started) Progress(p.startMs, p.stopMs, now, Modifier)
        p.description?.takeIf { it.isNotBlank() }?.let {
            Text(it, modifier = Modifier.weight(1f, fill = false).padding(top = 4.dp), overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, lineHeight = 19.sp))
        }
        Spacer(Modifier.weight(1f))
        // What OK does here: a show on air plays (fullscreen when it already does); one to come offers the guide's choices.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "OK", maxLines = 1, modifier = Modifier.border(1.dp, Tokens.Outline, if (Tokens.minimal) Tokens.SmallShape else RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                style = TextStyle(color = Tokens.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.Bold),
            )
            Text(
                when {
                    started && playing -> t("Fullscreen")
                    started -> t("Watch now")
                    else -> listOfNotNull(if (reminded) t("Cancel reminder") else t("Remind me"), t("Record").takeIf { canRecord }, t("Watch now")).joinToString(" · ")
                },
                maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
            )
        }
    }
}
