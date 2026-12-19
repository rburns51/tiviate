package app.tiviate.ui.search

import app.tiviate.ui.components.ListFocusRoom
import app.tiviate.ui.components.roomForFocus
import app.tiviate.ui.components.FocusRoom
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Star
import androidx.tv.material3.Icon
import androidx.compose.ui.unit.sp
import app.tiviate.ui.components.ChannelLogo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.core.match.Seen
import app.tiviate.core.sports.Game
import app.tiviate.core.sports.GameState
import app.tiviate.core.sports.Side
import app.tiviate.data.BoardGame
import app.tiviate.data.GameChannel
import app.tiviate.data.ScoreSpoilers
import app.tiviate.data.SportsBoard
import app.tiviate.data.SportsDay
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.guide.dayLabel
import app.tiviate.ui.minimalTouchTarget
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens

/**
 * Scores and fixtures above the guide's own rows: My teams (yesterday to tomorrow), the day tabs, then a row per league
 * ([board] null: still loading). [first] goes on the first card and [todayTab] on the Today tab; OK on a card calls
 * [onOk], a held OK (a long press on phones) [onHold].
 */
@Composable
internal fun SportsBoardRows(
    board: SportsBoard?, day: SportsDay, onDay: (SportsDay) -> Unit, first: FocusRequester?, todayTab: FocusRequester,
    onOk: (BoardGame) -> Unit, onHold: (BoardGame) -> Unit,
    /** The card that has the focus, to give it back when a dialog it opened closes. */
    onCardFocused: (FocusRequester) -> Unit = {},
    /** Spoiler-free: the cards whose score stays hidden. */
    hidden: (BoardGame) -> Boolean = { false },
    /** The game whose card has the focus (Preview on focus). */
    onGameFocused: (BoardGame) -> Unit = {},
) {
    val secondary = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize)
    if (board != null && board.mine.isNotEmpty()) {
        Section(t("My teams")) { GameRow(board.mine, "sports_mine", mine = true, first, onOk, onHold, onCardFocused, hidden, onGameFocused) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 10.dp)) {
        SportsDay.entries.forEach { d -> DayTab(d, d == day, if (d == SportsDay.TODAY) Modifier.focusRequester(todayTab) else Modifier) { onDay(d) } }
    }
    when {
        board == null -> app.tiviate.ui.components.SkeletonSection()
        board.leagues.isEmpty() -> Text(t("No games in your leagues on this day."), modifier = Modifier.testTag("sports_day_empty"), style = secondary)
    }
    if (board?.failed == true) {
        Text(t("Scores couldn't be updated. Showing the last ones."), modifier = Modifier.testTag("sports_scores_error"), style = TextStyle(color = Tokens.Danger, fontSize = Tokens.CaptionSize))
    }
    board?.leagues?.forEachIndexed { i, (league, games) ->
        // A row keeps its cards, and the focus, when its league goes live and moves up.
        key(league.id) {
            Section(t(league.name)) { GameRow(games, "sports_game", mine = false, first.takeIf { i == 0 && board.mine.isEmpty() }, onOk, onHold, onCardFocused, hidden, onGameFocused) }
        }
    }
}

/** The sides as cards show them: home first for football and cricket, away first otherwise (US sports, fight cards). */
internal fun sides(g: BoardGame): List<Side> = listOfNotNull(g.game.home, g.game.away).let { if (g.league.homeFirst) it else it.reversed() }

/** "Etihad Airways Abu Dhabi Grand Prix · Race", with the session in the viewer's language. */
internal fun eventName(game: Game): String =
    if (" · " in game.title) game.title.substringBeforeLast(" · ") + " · " + t(game.title.substringAfterLast(" · ")) else game.title

/** "Arsenal v Chelsea" (home first), "Saints at Bengals" (away at home), or an event's own name: reminders and the hold menu. */
internal fun gameName(g: BoardGame): String {
    val home = g.game.home
    val away = g.game.away
    return when {
        g.league.event || home == null || away == null -> eventName(g.game)
        g.league.homeFirst -> tf("%s v %s", home.name, away.name)
        else -> tf("%s at %s", away.name, home.name)
    }
}

/** Spoiler-free: a started game's score stays hidden, for every game or the followed teams', until [revealed] has it. */
internal fun scoreHidden(g: BoardGame, mode: ScoreSpoilers, revealed: Set<String>): Boolean =
    g.game.state != GameState.PRE && g.game.id !in revealed && when (mode) {
        ScoreSpoilers.OFF -> false
        ScoreSpoilers.ALL -> true
        ScoreSpoilers.FOLLOWED -> g.followed.isNotEmpty()
    }

/** "SHOWING IT · Beacon Sports" or "MAYBE · Aurora News". */
internal fun channelLabel(c: GameChannel): String = (if (c.seen == Seen.SURE) t("SHOWING IT") else t("MAYBE")) + " · " + c.channel.name

@Composable
private fun GameRow(
    games: List<BoardGame>, tag: String, mine: Boolean, first: FocusRequester?, onOk: (BoardGame) -> Unit, onHold: (BoardGame) -> Unit,
    onCardFocused: (FocusRequester) -> Unit,
    hidden: (BoardGame) -> Boolean,
    onGameFocused: (BoardGame) -> Unit,
) {
    LazyRow(Modifier.roomForFocus(), contentPadding = FocusRoom, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp)) {
        itemsIndexed(games, key = { _, g -> g.game.id }) { i, g ->
            val self = remember { FocusRequester() }
            GameCard(
                g, mine, hidden(g),
                (if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier).focusRequester(self)
                    .onFocusChanged { if (it.isFocused) { onCardFocused(self); onGameFocused(g) } }.testTag("${tag}_${g.game.id}"),
                { onOk(g) }, { onHold(g) },
            )
        }
    }
}

@Composable
internal fun DayTab(day: SportsDay, selected: Boolean, modifier: Modifier, compact: Boolean = false, onClick: () -> Unit) {
    // Minimalist: a thin-outlined square tab (accent outline on the chosen day).
    val min = Tokens.minimal
    FocusSurface(
        onClick = onClick,
        modifier = modifier.testTag("sports_day_${day.name.lowercase()}").then(if (min) Modifier.border(1.dp, if (selected) Tokens.Cyan else Tokens.Outline, Tokens.SmallShape) else Modifier).minimalTouchTarget(),
        shape = if (min) Tokens.SmallShape else Tokens.PillShape,
        container = if (min) androidx.compose.ui.graphics.Color.Transparent else if (selected) Tokens.Selected else Tokens.Surface, scale = 1.05f,
    ) {
        Text(
            day.label, modifier = (if (min) Modifier.align(Alignment.Center) else Modifier).padding(horizontal = if (compact) (if (min) 9.dp else 11.dp) else (if (min) 12.dp else 18.dp), vertical = if (min) 5.dp else 8.dp),
            style = TextStyle(color = if (selected) Tokens.Cyan else Tokens.Text, fontSize = if (compact) 13.sp else Tokens.BodySize, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
        )
    }
}

/** What a card or the big game says of its state: kick-off (or day and time), the clock, or the result. */
@Composable
internal fun statusText(g: BoardGame, mine: Boolean, hideScore: Boolean): String? {
    val game = g.game
    val time = if (game.timeValid) formatTime(game.startMs) else game.status.orEmpty()
    return when (game.state) {
        // Spoiler-free: the feed's own text can tell the score ("Ind won by 5 wkts", "need 30 runs").
        GameState.LIVE -> if (hideScore) t("Live") else game.status ?: t("Live")
        GameState.POST -> if (hideScore) t("Score hidden") else game.status
        // Kick-off in local time; with its day in My teams (three days) and for a tournament (all day).
        GameState.PRE -> when {
            game.allDay -> dayLabel(g.dayMs, System.currentTimeMillis())
            mine -> dayLabel(g.dayMs, System.currentTimeMillis()) + " " + time
            else -> time
        }
    }
}

/** The state in a small pill: on air green with a dot, to come in the accent, over in grey. */
@Composable
internal fun StatusPill(state: GameState, text: String) {
    val (fg, bg) = when (state) {
        GameState.LIVE -> Tokens.Live to Tokens.Live.copy(alpha = 0.16f)
        GameState.PRE -> Tokens.Cyan to Tokens.Cyan.copy(alpha = 0.14f)
        GameState.POST -> Tokens.TextSecondary to Tokens.Outline
    }
    // Minimalist: plain coloured text (the live dot stays), not a filled pill.
    Row(if (Tokens.minimal) Modifier else Modifier.background(bg, Tokens.PillShape).padding(horizontal = 10.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (state == GameState.LIVE) Box(Modifier.size(7.dp).background(Tokens.Live, CircleShape))
        Text(text, maxLines = 1, style = TextStyle(color = fg, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
    }
}

/** A side's badge: its short name ("ARS") in a round badge (the feed gives no logos). */
@Composable
private fun SideBadge(side: Side, size: androidx.compose.ui.unit.Dp) {
    Box(Modifier.size(size).background(Tokens.Raised, CircleShape), contentAlignment = Alignment.Center) {
        Text(side.short.filter { it.isLetterOrDigit() }.take(3).uppercase(), maxLines = 1, style = TextStyle(color = Tokens.Text, fontSize = (size.value * 0.3f).sp, fontWeight = if (Tokens.minimal) FontWeight.SemiBold else FontWeight.ExtraBold))
    }
}

/** Where it's on: the best channel's logo and name, ticked when the guide shows the game there for sure. */
@Composable
private fun WhereLine(g: BoardGame) {
    val game = g.game
    if (game.state == GameState.POST || !game.timeValid) return
    val best = g.channels.firstOrNull()
    if (best == null) {
        Text(t("Not on your channels"), maxLines = 1, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        return
    }
    val sure = best.seen == Seen.SURE
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChannelLogo(best.channel, 24.dp)
        Text(best.channel.name + if (g.channels.size > 1) " +${g.channels.size - 1}" else "", modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
        if (sure) Icon(Icons.Rounded.Check, contentDescription = null, tint = Tokens.Live, modifier = Modifier.size(14.dp))
        Text(if (sure) t("Showing it") else t("Maybe"), maxLines = 1, style = TextStyle(color = if (sure) Tokens.Live else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
    }
}

/** A game: league (a star for a followed team) and its state, the two sides with their badges and scores (or the event's name), where it's on. */
@Composable
private fun GameCard(g: BoardGame, mine: Boolean, hideScore: Boolean, modifier: Modifier, onOk: () -> Unit, onHold: () -> Unit) {
    val game = g.game
    FocusSurface(onClick = onOk, onLongClick = onHold, modifier = modifier.width(290.dp), shape = if (Tokens.minimal) Tokens.Shape else RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(horizontal = if (Tokens.minimal) 10.dp else 15.dp, vertical = if (Tokens.minimal) 8.dp else 13.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 4.dp else 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (g.followed.isNotEmpty()) Icon(Icons.Rounded.Star, contentDescription = null, tint = Tokens.Selector, modifier = Modifier.size(15.dp))
                Text(t(g.league.name), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
                statusText(g, mine, hideScore)?.let { StatusPill(game.state, it) }
            }
            val sides = sides(g)
            if (sides.size == 2) {
                sides.forEach { SideLine(it, withScore = game.state != GameState.PRE && !hideScore) }
            } else {
                Text(eventName(game), maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Bold))
            }
            WhereLine(g)
        }
    }
}

@Composable
private fun SideLine(side: Side, withScore: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 10.dp)) {
        SideBadge(side, if (Tokens.minimal) 22.dp else 26.dp)
        Text(
            side.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = if (side.winner && withScore) (if (Tokens.minimal) FontWeight.SemiBold else FontWeight.ExtraBold) else FontWeight.Medium),
        )
        if (withScore) side.score?.let { Text(it, maxLines = 1, style = TextStyle(color = if (side.winner) Tokens.Text else Tokens.TextSecondary, fontSize = 17.sp, fontWeight = if (Tokens.minimal) FontWeight.Bold else FontWeight.ExtraBold)) }
    }
}

/** The left column's "My teams" entry (the other entries are league ids). */
internal const val MY_TEAMS = "\u0000my-teams"

/** The games the left column's choice shows: the day's games of every league (followed teams first), My teams, or one league. */
internal fun boardGames(board: SportsBoard, league: String?): List<BoardGame> = when (league) {
    null -> board.leagues.flatMap { it.second }.sortedByDescending { it.followed.isNotEmpty() }
    MY_TEAMS -> board.mine
    else -> board.leagues.firstOrNull { it.first.id == league }?.second.orEmpty()
}

/**
 * TVs: the board as the left column picks it ([league] null: all), in three rows, Live now, Coming up and Results.
 * Loading, an empty day and a failed update say so, as on phones.
 */
@Composable
internal fun SportsBoardByState(
    board: SportsBoard?, league: String?, first: FocusRequester?, onOk: (BoardGame) -> Unit, onHold: (BoardGame) -> Unit,
    onCardFocused: (FocusRequester) -> Unit, hidden: (BoardGame) -> Boolean, onGameFocused: (BoardGame) -> Unit,
) {
    val secondary = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize)
    when {
        // Loading: two rows of placeholder cards with a shimmer, where the games will be.
        board == null -> { app.tiviate.ui.components.SkeletonSection(); app.tiviate.ui.components.SkeletonSection() }
        board.leagues.isEmpty() && (league != MY_TEAMS || board.mine.isEmpty()) -> Text(t("No games in your leagues on this day."), modifier = Modifier.testTag("sports_day_empty"), style = secondary)
    }
    if (board?.failed == true) {
        Text(t("Scores couldn't be updated. Showing the last ones."), modifier = Modifier.testTag("sports_scores_error"), style = TextStyle(color = Tokens.Danger, fontSize = Tokens.CaptionSize))
    }
    board ?: return
    val games = boardGames(board, league)
    val mine = league == MY_TEAMS
    val rows = listOf(
        GameState.LIVE to t("Live now"), GameState.PRE to t("Coming up"), GameState.POST to t("Results"),
    ).map { (state, title) -> title to games.filter { it.game.state == state } }.filter { it.second.isNotEmpty() }
    rows.forEachIndexed { i, (title, list) ->
        // A row keeps its cards, and the focus, as games go live and move up.
        key(title) {
            Section(title, list.size) { GameRow(list, if (mine) "sports_mine" else "sports_game", mine, first.takeIf { i == 0 }, onOk, onHold, onCardFocused, hidden, onGameFocused) }
        }
    }
}

/** An entry of the left column: a league (or All, My teams) with how many games it has that day (Radar: a kind, with its shows). */
@Composable
internal fun LeagueRow(
    name: String, count: Int?, selected: Boolean, tag: String, badge: androidx.compose.ui.graphics.vector.ImageVector? = null,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    FocusSurface(
        onClick = onClick, modifier = modifier.fillMaxWidth().testTag(tag).minimalTouchTarget(), shape = Tokens.PillShape,
        container = if (selected) Tokens.Selected else androidx.compose.ui.graphics.Color.Transparent, scale = 1.02f,
    ) {
        Row(Modifier.then(if (Tokens.minimal) Modifier.align(Alignment.CenterStart) else Modifier).padding(start = if (Tokens.minimal) 10.dp else 6.dp, end = if (Tokens.minimal) 10.dp else 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            // Minimalist: no tonal badge in front of the name.
            if (Tokens.RowIcons) Box(Modifier.size(28.dp).background(if (selected) Tokens.Cyan else Tokens.Cyan.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
                if (badge != null) Icon(badge, contentDescription = null, tint = if (selected) Tokens.Background else Tokens.Cyan, modifier = Modifier.size(16.dp))
                else Text(name.take(2).uppercase(), maxLines = 1, style = TextStyle(color = if (selected) Tokens.Background else Tokens.Cyan, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold))
            }
            Text(name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (selected) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
            count?.let { Text("$it", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold)) }
        }
    }
}

/** The day tabs in the TV's left column: they wrap where a language's day names are long. */
@Composable
internal fun DayTabs(day: SportsDay, todayTab: FocusRequester, onDay: (SportsDay) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SportsDay.entries.forEach { d -> DayTab(d, d == day, if (d == SportsDay.TODAY) Modifier.focusRequester(todayTab) else Modifier, compact = true) { onDay(d) } }
    }
}

/**
 * The big game at the top of the TV's Sports screen: the game with the focus, else a followed team's game on now, else any on
 * now. Its league and state, the two sides large with the score between, and where it's on. Not focusable: OK is on the cards.
 */
@Composable
internal fun BigGame(g: BoardGame, hideScore: Boolean, modifier: Modifier) {
    val game = g.game
    Column(modifier.background(Tokens.Surface, if (Tokens.minimal) Tokens.Shape else RoundedCornerShape(22.dp)).padding(horizontal = if (Tokens.minimal) 14.dp else 20.dp, vertical = if (Tokens.minimal) 10.dp else 14.dp).testTag("sports_big_game"), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (g.followed.isNotEmpty()) Icon(Icons.Rounded.Star, contentDescription = null, tint = Tokens.Selector, modifier = Modifier.size(16.dp))
            Text(t(g.league.name), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
            statusText(g, g.followed.isNotEmpty(), hideScore)?.let { StatusPill(game.state, it) }
        }
        val sides = sides(g)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (sides.size == 2) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    BigSide(sides[0])
                    val score = if (game.state == GameState.PRE || hideScore || sides.any { it.score == null }) "vs" else "${sides[0].score} – ${sides[1].score}"
                    Text(score, maxLines = 1, style = TextStyle(color = if (score == "vs") Tokens.Cyan else Tokens.Text, fontSize = if (score == "vs") 22.sp else if (Tokens.minimal) 30.sp else 38.sp, fontWeight = if (Tokens.minimal) FontWeight.Bold else FontWeight.Black))
                    BigSide(sides[1])
                }
            } else {
                Text(eventName(game), maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = 22.sp, fontWeight = if (Tokens.minimal) FontWeight.Bold else FontWeight.ExtraBold))
            }
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { WhereLine(g) }
    }
}

@Composable
private fun BigSide(side: Side) {
    Column(Modifier.width(130.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SideBadge(side, 46.dp)
        Text(side.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = if (Tokens.minimal) FontWeight.SemiBold else FontWeight.ExtraBold))
    }
}

/**
 * A game's page (hold OK → Game details, an imd-tv idea): its moments, line-ups, form and the league table, loaded now.
 * With its score hidden (spoiler-free) the moments and the table, which tell it, are left out.
 */
@Composable
internal fun GameDetailsDialog(g: BoardGame, scoreHidden: Boolean, onClose: () -> Unit) {
    val graph = app.tiviate.ui.LocalGraph.current
    val details by androidx.compose.runtime.produceState<app.tiviate.data.GameDetails?>(null, g.game.id) { value = graph.scores.details(g.game) ?: app.tiviate.data.GameDetails() }
    val lines = details?.let { d ->
        buildList {
            if (!scoreHidden && d.moments.isNotEmpty()) {
                add(true to t("Moments"))
                d.moments.forEach { add(false to listOf(it.clock, t(it.kind), it.text).filter(String::isNotEmpty).joinToString("  ·  ")) }
            }
            if (d.lineUps.isNotEmpty()) {
                add(true to t("Line-ups"))
                d.lineUps.forEach { (team, players) -> add(false to "$team: ${players.joinToString(", ")}") }
            }
            if (d.form.isNotEmpty()) {
                add(true to t("Recent form"))
                d.form.forEach { (team, results) -> add(false to "$team: $results") }
            }
            if (!scoreHidden && d.table.isNotEmpty()) {
                add(true to t("Table"))
                d.table.forEach { add(false to tf("%d. %s · %d played · %d pts", it.position, it.team, it.played, it.points)) }
            }
        }
    }
    app.tiviate.ui.organise.DialogFrame(gameName(g), "game_details", width = 760, onDismiss = onClose) {
        when {
            lines == null -> Text(t("Loading…"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            lines.isEmpty() -> Text(t("No details for this game yet."), modifier = Modifier.testTag("game_details_empty"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            else -> {
                if (scoreHidden) Text(t("Score hidden: the moments and the table are left out."), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(2.dp), contentPadding = ListFocusRoom) {
                    items(lines.size) { i ->
                        val (heading, text) = lines[i]
                        // Rows take the focus so the remote scrolls the page.
                        FocusSurface(onClick = {}, modifier = Modifier.fillMaxWidth().testTag("game_details_$i"), shape = Tokens.SmallShape, scale = 1.0f) {
                            Text(
                                text, modifier = Modifier.padding(horizontal = 12.dp, vertical = if (heading) (if (Tokens.minimal) 6.dp else 10.dp) else (if (Tokens.minimal) 3.dp else 6.dp)),
                                style = TextStyle(color = if (heading) Tokens.Cyan else Tokens.Text, fontSize = if (heading) Tokens.BodySize else Tokens.CaptionSize, fontWeight = if (heading) FontWeight.SemiBold else FontWeight.Normal),
                            )
                        }
                    }
                }
            }
        }
    }
}
