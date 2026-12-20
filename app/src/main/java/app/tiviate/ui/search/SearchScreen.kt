package app.tiviate.ui.search

import app.tiviate.ui.player.tryFocus
import androidx.compose.foundation.layout.isImeVisible
import app.tiviate.ui.components.roomForFocus
import app.tiviate.ui.components.FocusRoom
import androidx.compose.ui.layout.layout
import app.tiviate.ui.components.verticalEdgeFade
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tiviate.ui.player.VideoSlot
import app.tiviate.ui.player.backgroundWithHole
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.tv.material3.Text
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import app.tiviate.core.sports.GameState
import app.tiviate.data.BoardGame
import app.tiviate.data.ProgrammeHit
import app.tiviate.data.SearchResult
import app.tiviate.data.SportsBoard
import app.tiviate.data.SportsDay
import app.tiviate.data.SportsGame
import app.tiviate.data.SportsNow
import app.tiviate.data.db.ChannelEntity
import app.tiviate.ui.player.Choice
import app.tiviate.ui.player.ChoiceDialog
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.Screen
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.components.ChannelLogo
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.theme.Tokens
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import app.tiviate.ui.t
import app.tiviate.ui.ts
import app.tiviate.ui.tf

/** The last search, kept while the app runs: Back from a result returns to it. */
private var lastSearch = ""
/** The result opened from it ("search_title_3"): Back puts the focus on it again, not on the search box (Reddit, n8th8n). */
private var lastOpened: String? = null

/**
 * Channels by name and what's on now/next by title. Results update as the viewer types. With nothing typed, and on
 * the Sports screen ([sports]), the sport in the viewer's own guide: OK plays a game on now, or reminds of a later one.
 * With scores on (Settings → Sports), the Sports screen and a phone's empty Search show the scores board above it.
 */
@Composable
fun SearchScreen(sports: Boolean = false, radar: Boolean = false) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    // Reddit (n8th8n): Back from a film or series opened from the results came to an empty search.
    var text by remember { mutableStateOf(if (sports || radar) "" else lastSearch) }
    LaunchedEffect(text) { if (!sports && !radar) { if (text != lastSearch) lastOpened = null; lastSearch = text } }
    var result by remember { mutableStateOf(SearchResult(emptyList(), emptyList())) }
    var searching by remember { mutableStateOf(false) }
    var userAgent by remember { mutableStateOf<String?>(null) }
    // Every enabled playlist is searched, the one in use first (Reddit, n8th8n): what others' results need to show and play.
    var activePid by remember { mutableStateOf<Long?>(null) }
    var playlistsById by remember { mutableStateOf<Map<Long, app.tiviate.data.db.PlaylistEntity>>(emptyMap()) }
    val field = remember { FocusRequester() }
    val context = androidx.compose.ui.platform.LocalContext.current
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toast) { if (toast != null) { delay(2_500); toast = null } }
    var games by remember { mutableStateOf<SportsNow?>(null) }
    // Radar (GitHub #77): what just started and what starts soon, every kind; the screen shows one (null: all).
    var radarKind by remember { mutableStateOf<app.tiviate.core.match.ProgrammeKind?>(null) }
    var radarNow by remember { mutableStateOf<app.tiviate.data.RadarNow?>(null) }
    // Discussion 151: "Favorites only" (kept in the settings) narrows every kind to the favourite channels.
    val radarFavoritesOnly by remember { graph.settings.screenSettings.map { it.radarFavoritesOnly } }.collectAsStateWithLifecycle(graph.settings.latest.radarFavoritesOnly)
    val radarShown = remember(radarNow, radarKind, radarFavoritesOnly) { radarNow?.of(radarKind, radarFavoritesOnly) }
    val radarFirst = remember { FocusRequester() }
    val radarRow = remember { FocusRequester() } // the newest show that started: the list opens there
    val radarBody = remember { FocusRequester() }
    val radarList = androidx.compose.foundation.lazy.rememberLazyListState()
    // OK on a show still to come: the guide's choices (remind, record, watch the channel now).
    var upcoming by remember { mutableStateOf<app.tiviate.data.ProgrammeHit?>(null) }
    val liveOnlyChip = remember { FocusRequester() }
    // "Choose a channel": each row's label and channel, for a game in the guide or on the board alike.
    var choosing by remember { mutableStateOf<List<Pair<String, ChannelEntity>>?>(null) }
    var menu by remember { mutableStateOf<BoardGame?>(null) }
    // Spoiler-free: the games whose score the viewer asked to see (this visit only).
    var revealed by remember { mutableStateOf(emptySet<String>()) }
    // A game's page (hold OK → Game details).
    var detailsFor by remember { mutableStateOf<BoardGame?>(null) }
    // Preview on focus (Settings → Sports, an imd-tv idea): resting on a live game plays its channel beside the board.
    var focusedGame by remember { mutableStateOf<BoardGame?>(null) }
    var focusedHit by remember { mutableStateOf<app.tiviate.data.ProgrammeHit?>(null) }
    val firstGame = remember { FocusRequester() }
    val firstCard = remember { FocusRequester() }
    val todayTab = remember { FocusRequester() }
    val body = remember { FocusRequester() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val phone = app.tiviate.ui.components.usesBottomSheets()
    val scoresOn by remember { graph.settings.screenSettings.map<app.tiviate.data.AppSettings, Boolean?> { it.sportsScores } }.collectAsStateWithLifecycle(null)
    // Settings → Sports → Show Sports off: the empty Search leaves the games out too.
    val sportsShown by remember { graph.settings.screenSettings.map { it.showSports } }.collectAsStateWithLifecycle(graph.settings.latest.showSports)
    // A TV's Search never shows (or asks for) scores.
    val showBoard = !radar && (sports || (phone && text.isBlank() && sportsShown))
    var day by remember { mutableStateOf(SportsDay.TODAY) }
    // TVs: the league the left column picks (null: all of them, MY_TEAMS: the followed teams').
    var leagueFilter by remember { mutableStateOf<String?>(null) }
    var board by remember { mutableStateOf<SportsBoard?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    // Where the focus starts is decided once: a refresh never takes it back, nor does a board that arrives after a key press.
    var placed by remember { mutableStateOf(false) }
    val focusedCard = remember { arrayOfNulls<FocusRequester>(1) } // the board card with the focus
    val opener = remember { arrayOfNulls<FocusRequester>(1) } // the board card whose dialog is open
    var moved by remember { mutableStateOf(false) }

    val speech = remember {
        android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    }
    val canSpeak = remember { context.packageManager.resolveActivity(speech, 0) != null }
    val listen = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { text = it }
    }
    val reopen = remember { FocusRequester() }
    val returning = remember { !sports && !radar && lastOpened != null && lastSearch.isNotBlank() }
    LaunchedEffect(Unit) { if (radar) focusSoon(radarFirst) else if (!sports && !returning) focusSoon(field) }
    // Radar opens on the Now line: the newest show that started just above it. A kind's list does too; the focus moves
    // to the list the first time only, unless a key was pressed meanwhile.
    LaunchedEffect(radarKind, radarFavoritesOnly, radarShown != null) {
        val shown = radarShown ?: return@LaunchedEffect
        if (shown.started.isEmpty() && shown.soon.isEmpty()) return@LaunchedEffect
        radarList.scrollToItem((shown.started.size - 3).coerceAtLeast(0))
        if (!placed) { placed = true; if (!moved) focusSoon(radarRow) }
    }
    LaunchedEffect(Unit) {
        val pid = graph.settings.settings.first().activePlaylistId
        userAgent = pid?.let { graph.playlists.get(it)?.userAgent }
    }
    // While on screen (not behind the TV's home screen): the guide's games and the board, again every 30 seconds.
    LifecycleStartEffect(day, showBoard, reload, sportsShown) {
        val job = scope.launch {
            while (true) {
                val pid = graph.settings.settings.first().activePlaylistId
                if (radar) radarNow = pid?.let { graph.channels.radar(it) } ?: app.tiviate.data.RadarNow(emptyList(), emptyList())
                val teams = app.tiviate.data.SportsScores.followed(graph.settings.latest).map { t -> t.name }
                // The guide's games at once; with the board (scores on) again, joined with ESPN's games of the day.
                if (!radar && (sports || sportsShown)) games = pid?.let { graph.channels.sports(it, teams, board?.takeIf { day == SportsDay.TODAY }) } ?: SportsNow(emptyList(), emptyList())
                if (showBoard) {
                    board = graph.scores.board(pid, day)
                    if (!radar && (sports || sportsShown) && day == SportsDay.TODAY && pid != null) games = graph.channels.sports(pid, teams, board)
                }
                delay(30_000)
            }
        }
        onStopOrDispose { job.cancel() }
    }
    // Scores off: the first game in the guide. On: the Today tab at once, then the first card if the viewer is still there.
    LaunchedEffect(scoresOn) { if (sports && scoresOn == true && !placed) focusSoon(todayTab) }
    // Keyed on the games and the board so it runs once their cards are laid out (a request before that is ignored).
    LaunchedEffect(games, scoresOn) {
        val found = games ?: return@LaunchedEffect
        if (!sports || scoresOn != false || placed) return@LaunchedEffect
        placed = true
        val liveOnly = graph.settings.latest.sportsLiveOnly
        if (found.onNow.isNotEmpty() || found.events.isNotEmpty() || (!liveOnly && found.later.isNotEmpty())) focusSoon(firstGame) else focusSoon(liveOnlyChip)
    }
    LaunchedEffect(board) {
        val b = board ?: return@LaunchedEffect
        if (!sports || placed) return@LaunchedEffect
        placed = true
        if (!moved) focusSoon(if (b.mine.isNotEmpty() || b.leagues.isNotEmpty()) firstCard else todayTab)
    }
    // Watching while searching (GitHub issue #5): the playing channel stays in view, above (phones) or beside the title.
    val current by graph.player.current.collectAsStateWithLifecycle()
    var videoRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    val searchSettings by graph.settings.screenSettings.collectAsStateWithLifecycle(app.tiviate.data.AppSettings())
    // Films and series whose name matches (Settings can leave them out): label, kind, where OK goes.
    var titles by remember { mutableStateOf<List<Triple<String, String, Screen>>>(emptyList()) }
    // A kids profile (Settings → Profiles): channels of its groups only, no films or series.
    val kids by graph.profiles.kidsOn.collectAsStateWithLifecycle(false)
    LaunchedEffect(text, searchSettings.searchFavoritesFirst, searchSettings.searchLibrary, kids) {
        searching = text.isNotBlank()
        delay(300) // debounce typing
        val pid = graph.settings.settings.first().activePlaylistId ?: run { searching = false; return@LaunchedEffect }
        userAgent = graph.playlists.get(pid)?.userAgent
        val enabled = graph.playlists.playlists.first().filter { it.enabled }
        activePid = pid
        playlistsById = enabled.associateBy { it.id }
        val others = enabled.map { it.id }.filter { it != pid }
        // Channels at once, the guide's programmes after: on a TV with big guides those took 15 s, and the channels
        // waited with them under "Nothing found" (GitHub #52).
        result = if (text.isBlank()) SearchResult(emptyList(), emptyList()) else
            SearchResult((listOf(pid) + others).flatMap { graph.channels.searchChannels(it, text, searchSettings.searchFavoritesFirst) }, emptyList())
        val q = text.trim()
        titles = if (q.length < 2 || !searchSettings.searchLibrary || kids) emptyList() else (listOf(pid) + others).flatMap { id ->
            // Another playlist's titles say whose they are.
            val from = playlistsById[id]?.name?.takeIf { id != pid }?.let { "  ·  $it" }.orEmpty()
            graph.db.vod().findMovies(id, q).map { Triple(it.name, t("Movies") + from, Screen.MovieDetails(id, it.streamId) as Screen) } +
                graph.db.vod().findSeries(id, q).map { Triple(it.name, t("Series") + from, Screen.SeriesDetails(id, it.seriesId)) }
        }
        if (text.isNotBlank()) result = graph.channels.search(pid, text, searchSettings.searchFavoritesFirst, result.channels, others)
        searching = false
    }

    // Sedate TV, with the viewer's OpenRouter key saved: Smart Match above the plain results. The model is asked once the
    // viewer has stopped typing for a moment; typing on cancels the ask. The plain search above is not touched.
    val smartOn by remember { graph.smart.available }.collectAsStateWithLifecycle(false)
    var smart by remember { mutableStateOf<SmartState>(SmartState.Off) }
    LaunchedEffect(text, smartOn, kids) {
        val q = text.trim()
        if (!smartOn || sports || radar || q.length < app.tiviate.data.SmartSearch.MIN_LENGTH) { smart = SmartState.Off; return@LaunchedEffect }
        smart = SmartState.Asking
        delay(app.tiviate.data.SmartSearch.TYPING_MS)
        val pid = graph.settings.settings.first().activePlaylistId ?: run { smart = SmartState.Off; return@LaunchedEffect }
        val all = listOf(pid) + graph.playlists.playlists.first().filter { it.enabled && it.id != pid }.map { it.id }
        smart = graph.smart.match(q, all)?.let { SmartState.Answered(it) } ?: SmartState.Off
    }
    // The folded guide is built as Search opens, so the first ask does not wait for it.
    LaunchedEffect(smartOn) {
        if (!smartOn || sports || radar) return@LaunchedEffect
        val pid = graph.settings.settings.first().activePlaylistId ?: return@LaunchedEffect
        graph.smart.warm(listOf(pid) + graph.playlists.playlists.first().filter { it.enabled && it.id != pid }.map { it.id })
    }

    // Fullscreen is the player at the root: Sports often sits over the guide, where Back led to the guide (owner, on his TV).
    fun fullscreen() = nav.replaceAll(app.tiviate.ui.Screen.Player)

    // A result plays in view and the search stays; the channel already playing goes fullscreen.
    fun play(channel: ChannelEntity) {
        // The search led somewhere: it goes into the recent searches (Settings can turn them off).
        if (searchSettings.searchHistoryOn && text.isNotBlank()) {
            val q = text
            graph.appScope.launch { graph.settings.update { it.copy(recentSearches = app.tiviate.data.rememberSearch(it.recentSearches, q)) } }
        }
        if (channel.stableKey == current?.stableKey && channel.playlistId == current?.playlistId) fullscreen()
        else graph.player.tune(channel, if (channel.playlistId == activePid) userAgent else playlistsById[channel.playlistId]?.userAgent)
    }

    // Preview on focus: after a moment on a live game's card, its best channel plays beside the board.
    // Back from a result: the focus goes to it once the results are in again (Reddit, n8th8n); the search box if it never comes.
    var reopened by remember { mutableStateOf(!returning) }
    LaunchedEffect(result, titles) {
        if (reopened) return@LaunchedEffect
        repeat(30) {
            if (reopen.tryFocus()) { reopened = true; return@LaunchedEffect }
            delay(16)
        }
    }
    LaunchedEffect(Unit) {
        if (reopened) return@LaunchedEffect
        delay(2_500)
        if (!reopened) { reopened = true; focusSoon(field) }
    }
    LaunchedEffect(focusedGame?.game?.id, searchSettings.sportsPreview) {
        val g = focusedGame ?: return@LaunchedEffect
        if (!searchSettings.sportsPreview || g.game.state != GameState.LIVE) return@LaunchedEffect
        kotlinx.coroutines.delay(1_500)
        val best = g.channels.firstOrNull()?.channel ?: return@LaunchedEffect
        if (best.stableKey != current?.stableKey || best.playlistId != current?.playlistId) graph.player.tune(best, userAgent)
    }

    // A game on several channels asks which one first.
    fun choose(rows: List<Pair<String, ChannelEntity>>) {
        if (rows.size > 1) choosing = rows else play(rows.first().second)
    }

    fun watch(game: SportsGame) { opener[0] = null; choose(game.channels.map { it.name to it }) }

    // The dialog's rows had the focus: it goes back to the card that opened it (a board card by its own requester:
    // the body's focusRestorer lost cards inside the board's rows and fell back to the day tabs).
    fun closeChoice() {
        choosing = null
        val card = opener[0]
        scope.launch { focusSoon(card ?: body) }
    }

    fun closeMenu() {
        menu = null
        val card = opener[0]
        scope.launch { focusSoon(card ?: body) }
    }

    // Later programmes and games: a press sets (or cancels) a reminder instead of switching now.
    fun remindOf(channel: ChannelEntity, title: String, startMs: Long) {
        graph.appScope.launch {
            val set = app.tiviate.data.Reminders.toggle(context, graph.settings, channel, title, startMs)
            toast = if (set) tf("Reminder set for %s", app.tiviate.ui.guide.dayLabel(startMs, System.currentTimeMillis()) + " " + android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(startMs))) else t("Reminder cancelled")
        }
    }

    fun remind(hit: ProgrammeHit) = remindOf(hit.channel, hit.programme.title, hit.programme.startMs)

    fun hidden(g: BoardGame) = scoreHidden(g, searchSettings.sportsHideScores, revealed)

    // OK on a card: a game on now (or starting within 10 minutes) plays, a later one gets a reminder, a finished one
    // shows its hidden score (spoiler-free), else nothing.
    fun openGame(g: BoardGame) {
        opener[0] = focusedCard[0]
        val game = g.game
        if (game.state == GameState.POST) {
            if (hidden(g)) revealed = revealed + game.id
            return
        }
        val best = g.channels.firstOrNull()
        when {
            best == null -> toast = t("None of your channels lists this game yet")
            // A tournament's start is only a date: no reminder at midnight in New York, its channels play.
            game.state == GameState.LIVE || game.allDay || game.startMs - System.currentTimeMillis() <= 10 * 60_000L ->
                choose(g.channels.map { channelLabel(it) to it.channel })
            else -> remindOf(best.channel, gameName(g), game.startMs)
        }
    }

    // Hold OK: show a hidden score, the game's page, follow or unfollow its teams (races, tournaments and fight cards have none).
    fun holdGame(g: BoardGame) {
        opener[0] = focusedCard[0]
        menu = g
    }

    // A game's card says who plays on one line, not the guide's two ("LIVE: NFL" over "Patriots at Chiefs").
    fun hits(list: List<SportsGame>) = list.map { ProgrammeHit(it.programme.copy(title = it.title), it.channels.first()) }

    fun playArchive(hit: app.tiviate.data.ProgrammeHit) {
        val p = hit.programme
        graph.appScope.launch {
            val playlist = graph.playlists.get(hit.channel.playlistId)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (graph.player.playCatchup(hit.channel, playlist, p.title, p.startMs, p.stopMs)) nav.back() else play(hit.channel)
            }
        }
    }

    // The preview names its channel, and OK on it goes fullscreen (owner: there was no way to make it bigger).
    @Composable
    fun Preview(width: androidx.compose.ui.unit.Dp) {
        var previewFocused by remember { mutableStateOf(false) }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FocusSurface(
                onClick = ::fullscreen,
                modifier = Modifier.width(width).aspectRatio(16f / 9f).testTag("search_video_full").onFocusChanged { previewFocused = it.isFocused },
                container = androidx.compose.ui.graphics.Color.Transparent, focusedContainer = androidx.compose.ui.graphics.Color.Transparent, scale = 1f,
            ) {
                VideoSlot(app.tiviate.data.DisplayMode.FIT, 100, Modifier.fillMaxSize().testTag("search_video"), onBounds = { videoRect = it })
            }
            Text(
                current?.name.orEmpty() + if (previewFocused) " · " + t("Fullscreen") else "",
                modifier = Modifier.width(width).testTag("search_video_channel"), maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = TextStyle(color = if (previewFocused) Tokens.Cyan else Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold),
            )
        }
    }

    // A TV's Sports (the owner's mix of three designs): a left column with the day, Live events only and the leagues; the
    // big game beside the preview on top; the cards below.
    val tvSports = sports && !phone
    // A TV's Radar: the kinds on the left, the timeline in the middle, the show with the focus (and the preview) on the right.
    val tvRadar = radar && !phone

    @Composable
    fun SportsSide() {
        val withBoard = showBoard && scoresOn == true
        Column(
            Modifier.width(290.dp).fillMaxHeight().verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(start = Tokens.SafeMargin, top = Tokens.SafeMargin, bottom = Tokens.SafeMargin),
            verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp),
        ) {
            Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // Minimalist: no tonal icon badge in front of the title.
                if (Tokens.RowIcons) Box(Modifier.size(44.dp).background(Tokens.Cyan.copy(alpha = 0.16f), androidx.compose.foundation.shape.RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                    androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.Rounded.SportsSoccer, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(24.dp))
                }
                Text(t("Sports"), style = if (Tokens.minimal) TextStyle(color = Tokens.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold) else TextStyle(color = Tokens.Text, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.3).sp))
            }
            if (withBoard) DayTabs(day, todayTab) { if (it != day) { day = it; board = null; leagueFilter = null } }
            // Reddit (flchamp89): "Live events only" leaves out what starts later; the choice is kept.
            app.tiviate.ui.components.ToggleRow(
                t("Live events only"), searchSettings.sportsLiveOnly, { graph.appScope.launch { graph.settings.update { it.copy(sportsLiveOnly = !it.sportsLiveOnly) } } },
                Modifier.focusRequester(liveOnlyChip), tag = "sports_live_only", icon = androidx.compose.material.icons.Icons.Rounded.LiveTv,
            )
            val b = board
            if (withBoard && b != null && (b.leagues.isNotEmpty() || b.mine.isNotEmpty())) {
                Text(t("Leagues"), modifier = Modifier.padding(start = 8.dp, top = 6.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
                LeagueRow(t("All"), b.leagues.sumOf { it.second.size }, leagueFilter == null, "sports_league_all", androidx.compose.material.icons.Icons.Rounded.SportsSoccer) { leagueFilter = null }
                if (b.mine.isNotEmpty()) LeagueRow(ts("My teams", "league_list"), b.mine.size, leagueFilter == MY_TEAMS, "sports_league_mine", androidx.compose.material.icons.Icons.Rounded.Star) { leagueFilter = MY_TEAMS }
                b.leagues.forEach { (league, games) -> LeagueRow(t(league.name), games.size, leagueFilter == league.id, "sports_league_${league.id}") { leagueFilter = league.id } }
            }
        }
    }

    @Composable
    fun SportsTop() {
        val b = board
        // The game with the focus, else a followed team's on now, any on now, the next of a followed team, the next of any, the
        // first result. Nothing to show and nothing playing: no top at all, the cards start at the top.
        val big = focusedGame ?: b?.let { bb ->
            val all = boardGames(bb, leagueFilter)
            (bb.mine + all).firstOrNull { it.game.state == GameState.LIVE && it.followed.isNotEmpty() } ?: all.firstOrNull { it.game.state == GameState.LIVE }
                ?: bb.mine.firstOrNull { it.game.state == GameState.PRE } ?: all.firstOrNull { it.game.state == GameState.PRE } ?: all.firstOrNull()
        }
        // No game from the scores (still loading, none that day): the guide's first sport on now, so the top is never empty.
        val hit = focusedHit ?: if (big == null) games?.onNow?.firstOrNull()?.let { ProgrammeHit(it.programme.copy(title = it.title), it.channels.first()) } else null
        if (big == null && hit == null && current == null) return
        Row(Modifier.fillMaxWidth().padding(start = Tokens.SafeMargin, end = Tokens.SafeMargin, top = Tokens.SafeMargin).height(166.dp), horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 10.dp else 16.dp)) {
            when {
                // Reddit (flchamp89): a programme from the guide's rows has its details here.
                hit != null -> Column(
                    Modifier.weight(1f).fillMaxHeight().background(Tokens.Surface, if (Tokens.minimal) Tokens.Shape else androidx.compose.foundation.shape.RoundedCornerShape(22.dp)).padding(horizontal = if (Tokens.minimal) 14.dp else 20.dp, vertical = if (Tokens.minimal) 10.dp else 14.dp).testTag("sports_details"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(hit.channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                    Text(hit.programme.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.Bold))
                    Text("${formatTime(hit.programme.startMs)} – ${formatTime(hit.programme.stopMs)}", style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                    hit.programme.description?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize)) }
                }
                big != null -> BigGame(big, hidden(big), Modifier.weight(1f).fillMaxHeight())
                // Still loading (or nothing at all): a panel in its place, not a gap beside the preview.
                else -> Box(Modifier.weight(1f).fillMaxHeight().background(Tokens.Surface, if (Tokens.minimal) Tokens.Shape else androidx.compose.foundation.shape.RoundedCornerShape(22.dp)), contentAlignment = Alignment.Center) {
                    // A big game's skeleton: two round badges with the score between, a line for where it's on.
                    if (b == null || games == null) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                            app.tiviate.ui.components.SkeletonBlock(Modifier.size(46.dp), androidx.compose.foundation.shape.CircleShape)
                            app.tiviate.ui.components.SkeletonBlock(Modifier.width(96.dp).height(38.dp), if (Tokens.minimal) Tokens.SmallShape else androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            app.tiviate.ui.components.SkeletonBlock(Modifier.size(46.dp), androidx.compose.foundation.shape.CircleShape)
                        }
                        app.tiviate.ui.components.SkeletonBlock(Modifier.width(180.dp).height(12.dp))
                    }
                }
            }
            if (current != null) Preview(250.dp)
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().backgroundWithHole(Tokens.Background, { videoRect.takeIf { current != null } }).imePadding().testTag(if (sports) "sports_screen" else if (radar) "radar_screen" else "search_screen")
            .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) moved = true; false }
            // While a dialog is open, the cards behind it can't take the focus.
            .focusProperties { onEnter = { if (choosing != null || menu != null || upcoming != null) cancelFocusChange() } }.focusGroup(),
    ) {
    if (phone && current != null) {
        VideoSlot(app.tiviate.data.DisplayMode.FIT, 100, Modifier.fillMaxWidth().heightIn(max = 280.dp).aspectRatio(16f / 9f).testTag("search_video"), onBounds = { videoRect = it })
    }
    // The title and the field stay put while the results scroll beneath them: after a search scrolled
    // down, typing again needed scrolling all the way back up to reach the field.
    if (!tvSports && !tvRadar) Column(Modifier.fillMaxWidth().padding(Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 10.dp else 16.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    // Minimalist: no tonal icon badge in front of the title.
                    if (Tokens.RowIcons) Box(Modifier.size(46.dp).background(Tokens.Cyan.copy(alpha = 0.16f), androidx.compose.foundation.shape.RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                        androidx.tv.material3.Icon(
                            if (sports) androidx.compose.material.icons.Icons.Rounded.SportsSoccer else if (radar) androidx.compose.material.icons.Icons.Rounded.Radar else androidx.compose.material.icons.Icons.Rounded.Search,
                            contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(24.dp),
                        )
                    }
                    Text(if (sports) t("Sports") else if (radar) t("Radar") else t("Search"), style = if (Tokens.minimal) TextStyle(color = Tokens.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold) else TextStyle(color = Tokens.Text, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.3).sp))
                }
            }
            if (!phone && current != null) Preview(320.dp)
        }
        if (!sports && !radar) {
            // One rounded bar, the microphone inside its end (a button of its own beside the field, so Right reaches it).
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                // Minimalist on TV: while typing, the focus is on the text inside the bar, not the bar, so the bar lost its
                // accent border; it keeps it while anything in it has the focus.
                var fieldFocus by remember { mutableStateOf(false) }
                val ringField = Tokens.minimal && fieldFocus && app.tiviate.ui.LocalFormFactor.current == app.tiviate.ui.FormFactor.TV
                TvTextField(
                    "", text, { text = it }, Modifier.fillMaxWidth().focusRequester(field)
                        .then(if (Tokens.minimal) Modifier.onFocusChanged { fieldFocus = it.hasFocus } else Modifier)
                        .then(if (ringField) Modifier.border(Tokens.FocusBorder, Tokens.Cyan, Tokens.PillShape) else Modifier),
                    tag = "search_field", hint = t("Channel or programme"), keyboardType = KeyboardType.Text,
                    onSearch = { }, clearable = true, pill = true, leadingIcon = androidx.compose.material.icons.Icons.Rounded.Search,
                    endRoom = if (canSpeak) 56.dp else 0.dp,
                )
                // Voice search, where the device has a speech recognizer (many Fire TVs don't: the button stays away there).
                if (canSpeak) {
                    val voice = t("Voice search")
                    FocusSurface(
                        onClick = { runCatching { listen.launch(speech) } },
                        modifier = Modifier.padding(end = 7.dp).size(44.dp).testTag("search_voice").semantics { contentDescription = voice },
                        shape = androidx.compose.foundation.shape.CircleShape, container = Tokens.Raised, scale = 1.08f,
                    ) {
                        androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Mic, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.align(Alignment.Center).size(22.dp))
                    }
                }
            }
        }
    }
    val bodyColumn: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = { val bodyScroll = androidx.compose.foundation.rememberScrollState(); Column(
        // Room on top: the scrolling page cut off the top of a focused chip in its first row (Radar's kinds).
        // Minimalist: rows cut by the page's edges fade out instead of ending mid-letter.
        Modifier.weight(1f).fillMaxWidth().then(if (Tokens.minimal) Modifier.verticalEdgeFade(bodyScroll) else Modifier).verticalScroll(bodyScroll).padding(horizontal = Tokens.SafeMargin).padding(top = 6.dp, bottom = Tokens.SafeMargin)
            .focusRequester(body).focusRestorer().focusGroup(),
        verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 14.dp else 24.dp),
    ) {
        // Recent searches under the empty field: OK fills it in.
        // Phones reach Radar from here (a TV from its side menu).
        if (phone && !sports && !radar && text.isBlank()) {
            app.tiviate.ui.components.ActionButton(t("Radar: just started and starting soon"), { nav.push(Screen.Radar) }, tag = "search_radar", icon = androidx.compose.material.icons.Icons.Rounded.Radar)
        }
        if (!sports && !radar && text.isBlank() && searchSettings.searchHistoryOn && searchSettings.recentSearches.isNotEmpty()) {
            Section(t("Recent searches")) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 10.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 10.dp)) {
                    searchSettings.recentSearches.forEachIndexed { i, q -> app.tiviate.ui.components.ActionButton(q, { text = q }, tag = "recent_search_$i", icon = androidx.compose.material.icons.Icons.Rounded.History) }
                    app.tiviate.ui.components.ActionButton(t("Clear searches"), {
                        graph.appScope.launch { graph.settings.update { it.copy(recentSearches = emptyList()) } }
                    }, tag = "recent_search_clear", icon = androidx.compose.material.icons.Icons.Rounded.Close)
                }
            }
        }
        // Programmes watched lately: OK replays one from catch-up when it is over and the channel has it, else plays the channel.
        val watched = if (!sports && !radar && text.isBlank() && searchSettings.programmeHistoryOn) searchSettings.programmeHistory.mapNotNull(app.tiviate.data.WatchedProgramme::decode).take(10) else emptyList()
        if (watched.isNotEmpty()) {
            Section(t("Programmes you watched"), watched.size) {
                val tallest = rememberRowHeight(watched)
                LazyRow(Modifier.resultRow(), contentPadding = resultRowPadding(), horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp)) {
                    val nowMs = System.currentTimeMillis()
                    itemsIndexed(watched) { i, w ->
                        // The channel for its logo (the list keeps only its key).
                        val channel by androidx.compose.runtime.produceState<app.tiviate.data.db.ChannelEntity?>(null, w) { value = graph.channels.byKey(w.playlistId, w.key) }
                        ProgrammeCard(
                            channel, w.channel, w.title, app.tiviate.ui.guide.dayLabel(w.startMs, nowMs) + " · " + formatTime(w.startMs), "watched_programme_$i", tallest = tallest,
                        ) {
                            graph.appScope.launch {
                                val c = graph.channels.byKey(w.playlistId, w.key) ?: return@launch
                                val playlist = graph.playlists.get(w.playlistId)
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    if (w.stopMs < System.currentTimeMillis() && graph.player.playCatchup(c, playlist, w.title, w.startMs, w.stopMs)) nav.back() else play(c)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (!radar && (sports || (text.isBlank() && sportsShown))) {
            val found = games
            val liveOnly = searchSettings.sportsLiveOnly
            // Reddit (flchamp89): "Live events only" leaves out what starts later; the choice is kept.
            if (sports && !tvSports) app.tiviate.ui.library.Chip(
                t("Live events only") + ": " + (if (liveOnly) t("On") else t("Off")), liveOnly, "sports_live_only", Modifier.focusRequester(liveOnlyChip),
            ) { graph.appScope.launch { graph.settings.update { it.copy(sportsLiveOnly = !it.sportsLiveOnly) } } }
            val secondary = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize)
            val withBoard = showBoard && scoresOn == true
            if (withBoard) {
                if (tvSports) SportsBoardByState(board, leagueFilter, firstCard, ::openGame, ::holdGame, { focusedCard[0] = it }, ::hidden) { focusedGame = it; focusedHit = null }
                else SportsBoardRows(board, day, { if (it != day) { day = it; board = null } }, firstCard, todayTab, ::openGame, ::holdGame, { focusedCard[0] = it }, ::hidden) { focusedGame = it }
            }
            // The guide's own rows are today's; under the board they leave out what it shows as SHOWING IT.
            if (!withBoard || day == SportsDay.TODAY) {
                val seen = if (withBoard) board?.seenProgrammes.orEmpty() else emptySet()
                when {
                    found == null -> if (sports && !withBoard) app.tiviate.ui.components.SkeletonSection()
                    sports && !withBoard && found.onNow.isEmpty() && found.events.isEmpty() && (found.later.isEmpty() || liveOnly) ->
                        Text(t("No sports in your TV guide right now. Games show here when the guide lists them."), style = secondary)
                    else -> {
                        // A card stands for the game on all its channels: gone when the board shows any of them.
                        val onNow = found.onNow.filter { g -> g.programmeIds.none(seen::contains) }
                        val later = if (liveOnly) emptyList() else found.later.filter { g -> g.programmeIds.none(seen::contains) }
                        ProgrammeSection(t("Sports on now"), hits(onNow), "sports_now", withDay = false, first = firstGame, onFocus = { focusedHit = it; focusedGame = null }) { hit ->
                            watch(onNow.first { it.programme.id == hit.programme.id })
                        }
                        // The provider's event channels: the game is in the channel's name, mostly without a guide.
                        if (found.events.isNotEmpty()) Section(t("Events")) {
                            androidx.compose.foundation.lazy.LazyRow(Modifier.resultRow(), contentPadding = resultRowPadding(), horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp)) {
                                itemsIndexed(found.events, key = { _, c -> c.id }) { i, c ->
                                    FocusSurface(
                                        onClick = { play(c) },
                                        modifier = (if (i == 0 && onNow.isEmpty()) Modifier.focusRequester(firstGame) else Modifier).width(300.dp).testTag("sports_event_$i"),
                                    ) {
                                        Row(Modifier.padding(if (Tokens.minimal) 10.dp else 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            ChannelLogo(c, 32.dp)
                                            Text(c.name, maxLines = 3, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                                        }
                                    }
                                }
                            }
                        }
                        ProgrammeSection(
                            t("Sports later today"), hits(later), "sports_later", withDay = false, dayAfterMidnight = true,
                            first = firstGame.takeIf { onNow.isEmpty() && found.events.isEmpty() }, onFocus = { focusedHit = it; focusedGame = null }, reminds = true,
                        ) { hit ->
                            val game = later.first { it.programme.id == hit.programme.id }
                            // Started since the list was made: it plays (a reminder now would go off at once).
                            if (game.programme.startMs <= System.currentTimeMillis()) watch(game) else remind(hit)
                        }
                    }
                }
            }
            if (showBoard && scoresOn == false) {
                Text(t("For scores and every game of your leagues, turn on Settings → Sports."), modifier = Modifier.testTag("sports_scores_hint"), style = secondary)
            }
        }

        if (!sports && !radar) SmartMatchSection(smart, current, onPlay = { play(it) }, onRemind = { remind(it) })
        if (text.isNotBlank() && result.channels.isEmpty() && result.programmes.isEmpty() && result.later.isEmpty() && result.archive.isEmpty() && titles.isEmpty() && smart == SmartState.Off) {
            Text(if (searching) t("Searching…") else tf("Nothing found for “%s”", text), modifier = Modifier.testTag("search_status"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
        }
        // GitHub #124 (trmdi): what is on now on each channel found.
        val channelsNow by androidx.compose.runtime.produceState(emptyMap<String, app.tiviate.data.NowNext>(), result.channels) {
            value = graph.channels.nowNext(result.channels.mapNotNull { it.epgRef })
        }
        if (result.channels.isNotEmpty()) {
            Section(t("Channels"), result.channels.size) {
                // Columns of three, not one long row (GitHub #46); at most 50 are found, so no lazy list is needed.
                Row(
                    Modifier.resultRow().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(resultRowPadding()),
                    horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp),
                ) {
                    // GitHub #52: Down from a column's last channel goes on to the next column's first, so Down reaches them all.
                    val stops = List(result.channels.size) { FocusRequester() }
                    result.channels.withIndex().chunked(3).forEach { column ->
                        Column(verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp)) {
                            column.forEach { (i, c) ->
                                val step = Modifier.focusRequester(stops[i]).focusProperties {
                                    if (i % 3 == 2 && i + 1 < stops.size) down = stops[i + 1]
                                    if (i % 3 == 0 && i > 0) up = stops[i - 1]
                                }
                                FocusSurface(onClick = { lastOpened = "search_channel_$i"; play(c) }, modifier = Modifier.width(240.dp).then(step).reopenAt("search_channel_$i", reopen).testTag("search_channel_$i"), shape = Tokens.RowShape) {
                                    Row(Modifier.padding(horizontal = if (Tokens.minimal) 10.dp else 12.dp, vertical = if (Tokens.minimal) Tokens.RowPadV else 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 10.dp else 12.dp)) {
                                        ChannelLogo(c, 40.dp)
                                        Column {
                                            // GitHub #124 (trmdi): the channel playing gets the guide's green bars, and what's on now its progress.
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(c.name, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                                                if (c.stableKey == current?.stableKey && c.playlistId == current?.playlistId) app.tiviate.ui.guide.PlayingBars("search_channel_playing")
                                            }
                                            c.epgRef?.let { channelsNow[it]?.now }?.let { p ->
                                                Text(p.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("search_channel_now"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize))
                                                app.tiviate.ui.components.ProgressLine(app.tiviate.ui.components.progressOf(p.startMs, p.stopMs, System.currentTimeMillis()), Modifier.padding(top = 3.dp), height = 2.dp)
                                            }
                                            // Another playlist's channel says whose it is.
                                            if (c.playlistId != activePid) playlistsById[c.playlistId]?.let {
                                                Text(it.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("search_channel_playlist"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        // The channel query stops at 50 matches; say so instead of silently cutting the rest off.
        if (result.channels.size >= 50) Text(
            tf("Showing the first %d channel matches — type more of the name to narrow them", result.channels.size),
            style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
        )
        ProgrammeSection(t("On now & next"), result.programmes, "search_programme", withDay = false, reopen = reopen) { play(it.channel) }
        ProgrammeSection(t("Later this week"), result.later, "search_later", withDay = true, reminds = true, reopen = reopen, onClick = ::remind)
        ProgrammeSection(t("Catch-up"), result.archive, "search_archive", withDay = true, reopen = reopen, onClick = ::playArchive)
        if (titles.isNotEmpty()) {
            Section(t("Movies & Series"), titles.size) {
                val tallest = rememberRowHeight(titles)
                LazyRow(Modifier.resultRow(), state = rowAtOpened("search_title_"), contentPadding = resultRowPadding(), horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp)) {
                    itemsIndexed(titles, key = { i, _ -> i }) { i, (name, kind, screen) ->
                        FocusSurface(onClick = {
                            lastOpened = "search_title_$i"
                            if (searchSettings.searchHistoryOn) { val q = text; graph.appScope.launch { graph.settings.update { it.copy(recentSearches = app.tiviate.data.rememberSearch(it.recentSearches, q)) } } }
                            nav.push(screen)
                        }, modifier = Modifier.width(220.dp).reopenAt("search_title_$i", reopen).testTag("search_title_$i"), shape = if (Tokens.minimal) Tokens.Shape else androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) {
                            Column(Modifier.shareHeight(tallest).padding(if (Tokens.minimal) 8.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 4.dp)) {
                                Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
                                Text(kind, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                            }
                        }
                    }
                }
            }
        }
    } }
    val nowMs = System.currentTimeMillis()
    val reminders = remember(searchSettings) { app.tiviate.data.Reminders.keys(searchSettings) }
    fun toggleRadarFavorites() { graph.appScope.launch { graph.settings.update { it.copy(radarFavoritesOnly = !it.radarFavoritesOnly) } } }
    fun radarOk(hit: app.tiviate.data.ProgrammeHit) {
        // Started since the list was made: it plays.
        if (hit.programme.startMs <= System.currentTimeMillis()) play(hit.channel) else upcoming = hit
    }
    val timeline: @Composable (Modifier) -> Unit = { m ->
        // Back to the row it left; after another kind, whose list hasn't that row, to the newest show that started.
        val enterAt = if (radarShown?.started?.isNotEmpty() == true) radarRow else FocusRequester.Default
        val empty = radarEmptyText(radarFavoritesOnly, radarNow?.hasFavorites == true)
        RadarTimeline(radarShown, nowMs, radarList, radarRow, reminders, empty, m.focusRequester(radarBody).focusRestorer(enterAt), { focusedHit = it }, ::radarOk)
    }
    when {
        tvSports -> Row(Modifier.weight(1f).fillMaxWidth()) {
            SportsSide()
            Column(Modifier.weight(1f).fillMaxHeight()) {
                SportsTop()
                bodyColumn()
            }
        }
        tvRadar -> Row(Modifier.weight(1f).fillMaxWidth()) {
            RadarSide(radarKind, radarNow, radarFavoritesOnly, radarFirst, { radarKind = it }, ::toggleRadarFavorites)
            timeline(Modifier.padding(start = 20.dp, top = Tokens.SafeMargin - 8.dp).width(380.dp).fillMaxHeight())
            Column(
                Modifier.weight(1f).fillMaxHeight().padding(start = if (Tokens.minimal) 16.dp else 24.dp, top = Tokens.SafeMargin, end = Tokens.SafeMargin, bottom = Tokens.SafeMargin),
                verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp),
            ) {
                if (current != null) androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) { Preview(maxWidth) }
                // The show with the focus; before the list has it, the one it will open on.
                val shown = radarShown
                val hit = focusedHit?.takeIf { h -> shown != null && (shown.started + shown.soon).any { it.programme.id == h.programme.id } }
                    ?: shown?.started?.firstOrNull() ?: shown?.soon?.firstOrNull()
                if (shown == null || hit != null) RadarDetails(
                    hit, nowMs, hit != null && hit.channel.stableKey == current?.stableKey && hit.channel.playlistId == current?.playlistId,
                    hit != null && app.tiviate.data.Reminders.key(hit.channel.playlistId, hit.channel.stableKey, hit.programme.startMs) in reminders,
                    searchSettings.recordingAllowed && !kids, Modifier.fillMaxWidth().weight(1f),
                )
            }
        }
        radar -> Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 10.dp)) {
            RadarKindChips(radarKind, radarNow, radarFavoritesOnly, radarFirst, { radarKind = it }, ::toggleRadarFavorites)
            timeline(Modifier.weight(1f).fillMaxWidth())
        }
        else -> bodyColumn()
    }
    // Phones: the tabs stay at the foot of Search (owner, 15 Dec), out of the way while typing.
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    if (phone && !sports && !radar && !androidx.compose.foundation.layout.WindowInsets.isImeVisible) app.tiviate.ui.phone.PhoneBottomBar(app.tiviate.ui.phone.PhoneTab.SEARCH)
    }
    // Over the screen, so it shows however far down the rows go.
    toast?.let {
        Text(
            it, modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp).background(Tokens.Raised, Tokens.PillShape)
                .padding(horizontal = 20.dp, vertical = 10.dp).testTag("search_toast"),
            style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium),
        )
    }
    choosing?.let { rows ->
        ChoiceDialog(
            t("Choose a channel"), rows.map { (label, c) -> Choice(label, c.sameAs(current)) { closeChoice(); play(c) } },
            tag = "sports_channels", onDismiss = ::closeChoice,
        )
        BackHandler { closeChoice() }
    }
    menu?.let { g ->
        ChoiceDialog(
            gameName(g),
            (if (hidden(g)) listOf(Choice(t("Show score"), false) { closeMenu(); revealed = revealed + g.game.id }) else emptyList()) +
            sides(g).filter { it.id != null }.map { side ->
                Choice(if (side.id in g.followed) tf("Unfollow %s", side.name) else tf("Follow %s", side.name), false) {
                    closeMenu()
                    graph.appScope.launch {
                        toast = if (graph.scores.toggleFollow(g.game, side)) tf("Following %s", side.name) else tf("No longer following %s", side.name)
                        reload++
                    }
                }
            } + Choice(t("Game details"), false) { menu = null; detailsFor = g } +
                // An imd-tv idea: the game beside what's playing, in multi-view.
                (g.channels.firstOrNull()?.takeIf { g.game.state != GameState.POST }?.let { best ->
                    listOf(Choice(t("Watch in multi-view"), false) { closeMenu(); graph.multiViewExtra.value = best.channel; nav.push(app.tiviate.ui.Screen.MultiView) })
                } ?: emptyList()),
            tag = "sports_game_menu", onDismiss = ::closeMenu,
        )
        BackHandler { closeMenu() }
    }
    upcoming?.let { hit ->
        fun close() { upcoming = null; scope.launch { focusSoon(radarBody) } }
        app.tiviate.ui.guide.UpcomingChoices(hit.channel, hit.programme, onClose = ::close, onMessage = { toast = it }) { close(); play(hit.channel) }
        BackHandler { close() }
    }
    detailsFor?.let { g ->
        GameDetailsDialog(g, hidden(g)) { detailsFor = null; closeMenu() }
        BackHandler { detailsFor = null; closeMenu() }
    }
    }
}

/**
 * A row of programme cards: channel, title and time (with the day for other days, or with [dayAfterMidnight] once
 * past midnight). [first] goes on the first card. [reminds]: OK sets a reminder, so a bell shows by the time.
 */
@Composable
private fun ProgrammeSection(
    title: String, hits: List<app.tiviate.data.ProgrammeHit>, tag: String, withDay: Boolean, dayAfterMidnight: Boolean = false,
    first: FocusRequester? = null,
    reminds: Boolean = false,
    /** Goes on the card opened last ([lastOpened]), for the focus when Back comes to the results again. */
    reopen: FocusRequester? = null,
    /** The card the focus rests on (Sports shows its details beside the preview). */
    onFocus: (app.tiviate.data.ProgrammeHit) -> Unit = {},
    onClick: (app.tiviate.data.ProgrammeHit) -> Unit,
) {
    if (hits.isEmpty()) return
    val now = System.currentTimeMillis()
    Section(title, hits.size) {
        val tallest = rememberRowHeight(hits)
        LazyRow(Modifier.resultRow(), state = rowAtOpened("${tag}_"), contentPadding = resultRowPadding(), horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 14.dp)) {
            itemsIndexed(hits, key = { _, h -> h.programme.id }) { i, hit ->
                val p = hit.programme
                val live = p.startMs <= now && now < p.stopMs
                val time = "${formatTime(p.startMs)} – ${formatTime(p.stopMs)}"
                val whenText = when {
                    // On now: how long is left and how far it is, as in the TV guide.
                    live -> app.tiviate.ui.guide.timeLeft(app.tiviate.ui.components.minutesLeft(p.stopMs, now))
                    withDay || (dayAfterMidnight && !android.text.format.DateUtils.isToday(p.startMs)) -> app.tiviate.ui.guide.dayLabel(p.startMs, now) + " · " + time
                    else -> time
                }
                ProgrammeCard(
                    hit.channel, hit.channel.name, p.title, whenText, "${tag}_$i",
                    modifier = (if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier).reopenAt("${tag}_$i", reopen).onFocusChanged { if (it.isFocused) onFocus(hit) },
                    played = if (live) ((now - p.startMs).toFloat() / (p.stopMs - p.startMs).coerceAtLeast(1)).coerceIn(0f, 1f) else null,
                    bell = reminds && p.startMs > now, tallest = tallest,
                ) { lastOpened = "${tag}_$i"; onClick(hit) }
            }
        }
    }
}

/**
 * Minimalist on phones: a row of results runs to the screen's edges, its side margin scrolling with it, instead of
 * being cut off short of the edge. Elsewhere (and in Classic) the usual room for the focus ring. Pair with [resultRowPadding].
 */
@Composable
private fun Modifier.resultRow(): Modifier =
    if (!edgeToEdgeRows()) roomForFocus()
    else layout { measurable, constraints ->
        val extra = Tokens.SafeMargin.roundToPx()
        val wide = if (constraints.hasBoundedWidth) constraints.copy(minWidth = constraints.minWidth + 2 * extra, maxWidth = constraints.maxWidth + 2 * extra) else constraints
        val p = measurable.measure(wide)
        layout((p.width - 2 * extra).coerceAtLeast(0), p.height) { p.place(-extra, 0) }
    }

/** A row of results' padding inside its scrolling: the screen's margin with [resultRow] on phones, else [FocusRoom]. */
@Composable
private fun resultRowPadding(): androidx.compose.foundation.layout.PaddingValues =
    if (edgeToEdgeRows()) androidx.compose.foundation.layout.PaddingValues(horizontal = Tokens.SafeMargin) else FocusRoom

@Composable
private fun edgeToEdgeRows(): Boolean = Tokens.minimal && app.tiviate.ui.components.usesBottomSheets()

/**
 * Minimalist on phones and tablets: the height of a row's tallest card, shared by all its cards (a one-line title
 * left its card shorter than its neighbours). Null on a TV and in Classic: each card keeps its own height.
 */
@Composable
private fun rememberRowHeight(key: Any?): androidx.compose.runtime.MutableIntState? {
    val tallest = remember(key) { mutableIntStateOf(0) }
    return tallest.takeIf { Tokens.minimal && app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV }
}

/** A card's content at least as tall as the row's [tallest] card (it notes its own height there); nothing when null. */
private fun Modifier.shareHeight(tallest: androidx.compose.runtime.MutableIntState?): Modifier =
    if (tallest == null) this
    else layout { measurable, constraints ->
        val p = measurable.measure(constraints)
        if (p.height > tallest.intValue) tallest.intValue = p.height
        layout(p.width, maxOf(p.height, tallest.intValue).coerceAtMost(constraints.maxHeight)) { p.place(0, 0) }
    }

/** [reopen] on the result [tag] when it is the one opened last. */
private fun Modifier.reopenAt(tag: String, reopen: FocusRequester?): Modifier =
    if (reopen != null && lastOpened == tag) focusRequester(reopen) else this

/** A row of results that opens scrolled to the one opened last, so it is there for the focus when Back returns. */
@Composable
private fun rowAtOpened(prefix: String) = androidx.compose.foundation.lazy.rememberLazyListState(
    initialFirstVisibleItemIndex = lastOpened?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.toIntOrNull()?.minus(1)?.coerceAtLeast(0) ?: 0,
)

/** A programme card: logo and channel, the title in bold, when it is on (with a bell where OK sets a reminder), and on air a progress bar. */
@Composable
private fun ProgrammeCard(
    channel: app.tiviate.data.db.ChannelEntity?, channelName: String, title: String, whenText: String, tag: String,
    modifier: Modifier = Modifier, played: Float? = null, bell: Boolean = false,
    /** The row's tallest card ([rememberRowHeight]): every card in it takes that height. */
    tallest: androidx.compose.runtime.MutableIntState? = null,
    onClick: () -> Unit,
) {
    FocusSurface(onClick = onClick, modifier = modifier.width(290.dp).testTag(tag), shape = if (Tokens.minimal) Tokens.Shape else androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) {
        Column(Modifier.shareHeight(tallest).padding(horizontal = if (Tokens.minimal) 10.dp else 15.dp, vertical = if (Tokens.minimal) 8.dp else 13.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 3.dp else 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                channel?.let { ChannelLogo(it, 30.dp) }
                Text(channelName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            }
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Bold))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (bell) androidx.tv.material3.Icon(androidx.compose.material.icons.Icons.Rounded.Notifications, contentDescription = t("Remind me"), tint = Tokens.Cyan, modifier = Modifier.size(15.dp))
                Text(whenText, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
            }
            played?.let { f ->
                // A progress bar stays round in both styles.
                Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(if (Tokens.minimal) 2.dp else 4.dp).background(Tokens.Outline, Tokens.RoundShape)) {
                    Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Tokens.Cyan, Tokens.RoundShape))
                }
            }
        }
    }
}

private val SMALL_WORDS = setOf("a", "an", "the", "and", "or", "of", "to", "in", "for", "with")

/**
 * Sedate TV in English: a section's heading in title case ("On Now & Next", "Catch-Up"), to match "Smart Match".
 * Every other build and language keeps the heading as written.
 */
internal fun headingCase(title: String, english: Boolean = app.tiviate.BuildConfig.SEDATE && app.tiviate.ui.I18n.current.startsWith("en")): String {
    if (!english) return title
    var first = true
    return title.split(' ').joinToString(" ") { word ->
        val small = !first && word.lowercase() in SMALL_WORDS
        first = false
        if (small) word else word.split('-').joinToString("-") { part -> part.replaceFirstChar { it.uppercaseChar() } }
    }
}

/** A section: its title in bold, as in Settings, with [count] in a small pill (results found). */
@Composable
internal fun Section(title: String, count: Int? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(headingCase(title), style = if (Tokens.minimal) TextStyle(color = Tokens.TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) else TextStyle(color = Tokens.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold))
            count?.let {
                // Minimalist: the count as plain secondary text, not a badge.
                Text("$it", modifier = if (Tokens.minimal) Modifier else Modifier.background(Tokens.Outline, Tokens.PillShape).padding(horizontal = 9.dp, vertical = 1.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
            }
        }
        content()
        if (!Tokens.minimal) androidx.compose.foundation.layout.Spacer(Modifier.height(4.dp))
    }
}
