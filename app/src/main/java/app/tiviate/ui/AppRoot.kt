package app.tiviate.ui

import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.Alignment
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.tiviate.data.sync.SyncScheduler
import app.tiviate.ui.guide.GuideScreen
import app.tiviate.ui.player.PlayerScreen
import app.tiviate.ui.search.SearchScreen
import app.tiviate.ui.settings.SettingsScreen
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.welcome.AddPlaylistScreen
import app.tiviate.ui.welcome.SyncingScreen
import app.tiviate.ui.welcome.WelcomeScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The screens a kids profile reaches without the PIN. */
private val KIDS_SCREENS = setOf(Screen.Loading, Screen.Player, Screen.Guide, Screen.Search, Screen.Sports)

@Composable
fun AppRoot() {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val nav = remember { Navigator(Screen.Loading) }
    // Which layouts to use: TV, or the touch layouts on phones and upright tablets.
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val formFactor = forcedFormFactor ?: remember(config.smallestScreenWidthDp) { formFactorOf(isTvDevice(context), config.smallestScreenWidthDp) }
    val portrait = config.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
    val phoneLayout = usesPhoneLayout(formFactor, portrait)
    // Fullscreen video on a phone or tablet (the Live screen held sideways): no system bars.
    val immersive = formFactor != FormFactor.TV &&
        ((nav.current == Screen.Player && !(phoneLayout && portrait)) || nav.current is Screen.VodPlayer || nav.current == Screen.MultiView)
    LaunchedEffect(immersive, formFactor) {
        if (formFactor == FormFactor.TV) return@LaunchedEffect
        val window = (context as? android.app.Activity)?.window ?: return@LaunchedEffect
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            val bars = androidx.core.view.WindowInsetsCompat.Type.systemBars()
            if (immersive) hide(bars) else show(bars)
        }
    }

    // Sedate TV: when this TV leaves its account and nothing is left to watch (it was removed from the account, or the
    // person signed out and removed the data), stop playing and go back to Welcome.
    LaunchedEffect(Unit) {
        if (!app.tiviate.BuildConfig.SEDATE) return@LaunchedEffect
        var was = graph.account.info.value != null
        graph.account.info.collect { now ->
            if (was && now == null) {
                // The wipe runs right after the account is forgotten: give it a moment, then look.
                repeat(10) { if (graph.db.playlists().all().isNotEmpty()) kotlinx.coroutines.delay(300) }
                if (graph.db.playlists().all().isEmpty() && nav.current !is Screen.Welcome && nav.current !is Screen.SignIn) {
                    runCatching { graph.player.stop() }
                    nav.replaceAll(Screen.Welcome)
                }
            }
            was = now != null
        }
    }

    LaunchedEffect(Unit) {
        val opening = graph.openChannel.value != null // started from a channel on the TV home screen
        app.tiviate.data.update.AutoUpdater.atStart(context, opening) // Sedate: a waiting update goes in before anything plays
        val playlists = graph.db.playlists().all()
        if (playlists.isEmpty()) {
            nav.replaceAll(Screen.Welcome)
            return@LaunchedEffect
        }
        val settings = graph.settings.settings.first()
        val active = playlists.firstOrNull { it.id == settings.activePlaylistId } ?: playlists.first()
        if (settings.activePlaylistId != active.id) graph.settings.update { it.copy(activePlaylistId = active.id) }
        // Sedate TV (splash-ready): what the start animation waits for before it fades.
        SedateStartHold.plan = SedateSplashPolicy.plan(opening || graph.openTitle.value != null, phoneLayout, portrait, settings.startFullscreen, settings.guideScreen, settings.resumeOnPhone)
        nav.replaceAll(Screen.Player)
        // TV: start on the guide (Back goes fullscreen). Phones open on their Live screen (video and list).
        if (!opening && !settings.startFullscreen && settings.guideScreen && !phoneLayout) nav.push(Screen.Guide)
        // Phones and tablets: "Show the TV guide" off starts the Live screen on the channels (not the guide
        // it remembered), and "Open last channel fullscreen on start" really turns to fullscreen.
        if (!opening && phoneLayout) {
            if (!settings.guideScreen) app.tiviate.ui.phone.PhoneHomeView.current = app.tiviate.ui.phone.PhoneView.CHANNELS
            if (settings.startFullscreen) (context as? android.app.Activity)?.let { app.tiviate.ui.phone.Rotation.fullscreen(it, on = true) }
        }
        if (graph.playlists.needsStartSync(settings.playlistUpdate, settings.updateOnStart)) {
            // A playlist that never loaded goes now; a routine refresh waits until the viewer has settled in.
            SyncScheduler.syncNow(context, atStart = true, delaySec = if (playlists.any { it.lastSyncAt == null }) 0 else 45)
        }
    }

    // Once a day: is there a newer Tiviate on GitHub Releases?
    LaunchedEffect(Unit) {
        val s = graph.settings.settings.first()
        val now = System.currentTimeMillis()
        if (app.tiviate.BuildConfig.SELF_UPDATE && app.tiviate.data.update.UpdateChecker.dueForCheck(s.checkUpdates, s.lastUpdateCheck, now)) {
            graph.settings.update { it.copy(lastUpdateCheck = now) }
            val latest = app.tiviate.data.update.UpdateChecker.latest(graph.http, s.testBuilds)
            if (latest != null && app.tiviate.data.update.UpdateChecker.shouldOffer(latest.version, app.tiviate.BuildConfig.VERSION_NAME, s.skippedUpdate, s.testBuilds) &&
                !app.tiviate.data.update.AutoUpdater.handlesUpdates(context, s) // Sedate: installed quietly instead
            ) {
                app.tiviate.ui.components.UpdatePrompt.release = latest
            }
        }
    }

    // A film or episode picked in the home screen's Watch Next row: its page (Resume is there).
    LaunchedEffect(Unit) {
        graph.openTitle.collect { pick ->
            val (playlistId, key) = pick ?: return@collect
            graph.openTitle.value = null
            val screen = when {
                key.startsWith("movie:") -> key.removePrefix("movie:").toLongOrNull()?.let { Screen.MovieDetails(playlistId, it) }
                else -> graph.library.progress(playlistId, key)?.seriesId?.let { Screen.SeriesDetails(playlistId, it) }
            } ?: return@collect
            if (graph.settings.settings.first().activePlaylistId != playlistId) graph.settings.update { it.copy(activePlaylistId = playlistId) }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) { nav.push(screen) }
        }
    }

    // A channel picked on the TV home screen: play it fullscreen.
    LaunchedEffect(Unit) {
        graph.openChannel.collect { pick ->
            val (playlistId, key) = pick ?: return@collect
            graph.openChannel.value = null
            val channel = graph.db.channels().byKey(playlistId, key) ?: return@collect
            val playlist = graph.playlists.get(playlistId) ?: return@collect
            if (graph.settings.settings.first().activePlaylistId != playlistId) graph.settings.update { it.copy(activePlaylistId = playlistId) }
            // The player lives on the main thread; the lookups above may have resumed elsewhere.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                graph.player.tune(channel, playlist.userAgent, app.tiviate.player.TuneOrigin.VIEWER) // Sedate reddit-fixes (B2)
                nav.replaceAll(Screen.Player)
            }
        }
    }

    BackHandler(enabled = nav.canGoBack) { nav.back() }
    LaunchedEffect(Unit) {
        graph.longBack.collect { if (nav.current != Screen.Player && nav.current !is Screen.Welcome && nav.current !is Screen.AddPlaylist) nav.replaceAll(Screen.Player) }
    }

    val videoLayout = remember { app.tiviate.ui.player.VideoLayout() }
    // Each screen fades in quickly; the video under it never moves layers, so this stays cheap.
    val fade = remember { androidx.compose.animation.core.Animatable(1f) }
    // No fade into Settings with the channel playing: the half-drawn screen let the picture show through where the
    // previous screen had it, until Settings moved it into its corner (Reddit, Cool_Preference4053).
    // The screen as drawn: read again inside the effect, the list could be empty by then (a restore), and that closed Tiviate.
    val shown = nav.current
    LaunchedEffect(shown) {
        fadeInScreen(fade, app.tiviate.ui.theme.ThemeState.animations && !(shown == Screen.Settings && graph.settings.latest.playInSettings))
    }
    CompositionLocalProvider(LocalNavigator provides nav, app.tiviate.ui.player.LocalVideoLayout provides videoLayout, LocalFormFactor provides formFactor) {
        Box(Modifier.fillMaxSize().background(Tokens.Background)) {
            app.tiviate.ui.player.VideoHost(graph.player.engine)
            val playing by graph.player.engine.state.collectAsState()
            app.tiviate.ui.player.KeepScreenOn((playing.channelKey != null && !playing.isPaused) || nav.current == Screen.MultiView)
            // "Keep the channel playing in Settings": Settings then draws its own background around a small picture.
            val playInSettings by remember { graph.settings.screenSettings.map { it.playInSettings } }.collectAsState(false)
            // Only the player, the guide, search and sports let the video show through; every other screen is opaque.
            // Sedate TV (ui-fix): multi-view too, which paints its own black around the main picture.
            val opaque = nav.current != Screen.Player && nav.current != Screen.Guide && nav.current != Screen.Search && nav.current != Screen.Sports && nav.current != Screen.Radar &&
                nav.current !is Screen.VodPlayer && nav.current != Screen.MultiView && !(nav.current == Screen.Settings && playInSettings)
            // Live TV stops on screens without the video (Settings, Movies & Series…) and plays again on the way back.
            // Films and multi-view play video of their own.
            LaunchedEffect(nav.current) {
                val screen = nav.current
                when {
                    screen is Screen.VodPlayer || screen == Screen.MultiView -> Unit
                    // "Keep the channel playing in Settings" holds for its own screens too (Remote buttons, Option cards…; Reddit).
                    playInSettings && screen.isPartOfSettings() -> Unit
                    opaque -> graph.player.pauseForScreen()
                    else -> graph.player.resumeAfterScreen()
                }
            }
            // Parental control: a locked channel waits for the PIN; locked Settings open only with it.
            val appSettings by graph.settings.settings.collectAsState(initial = app.tiviate.data.AppSettings())
            // "Media buttons change channel" (Settings → Remote control, GitHub #76).
            if (appSettings.mediaButtons) {
                val playerVm: app.tiviate.ui.player.PlayerViewModel = androidx.lifecycle.viewmodel.compose.viewModel(factory = app.tiviate.ui.player.PlayerViewModel.factory(graph))
                val mediaChannel by graph.player.current.collectAsState()
                app.tiviate.ui.player.MediaButtonsSession(channelName = mediaChannel?.name, onNext = { playerVm.zap(forward = true) }, onPrevious = { playerVm.zap(forward = false) }, onPlayPause = { playerVm.togglePause() })
            }
            val pinRequest by graph.player.pinRequest.collectAsState()
            val unlocked by graph.player.unlocked.collectAsState()
            // "Stay unlocked: Ask every time": back on the live screens, the PIN is needed again (Settings' own screens keep it).
            LaunchedEffect(nav.current) {
                if (appSettings.unlockMinutes == app.tiviate.data.UNLOCK_EVERY_TIME && (nav.current == Screen.Player || nav.current == Screen.Guide)) graph.player.unlocked.value = false
            }
            // "Stay unlocked" for N minutes: locked again when the time is up.
            LaunchedEffect(unlocked) {
                val until = graph.player.unlockedUntil
                if (unlocked && until > 0) { kotlinx.coroutines.delay((until - System.currentTimeMillis()).coerceAtLeast(0)); graph.player.unlocked.value = false }
            }
            // A kids profile (Settings → Profiles): only live TV, the guide, Search and Sports without the PIN.
            val kids by graph.profiles.kidsOn.collectAsState(initial = false)
            // With no PIN (forgotten and recovered) nothing could open it: the kids profile then asks nothing.
            val grownUpsOnly = kids && !unlocked && appSettings.pinHash != null && nav.current !in KIDS_SCREENS
            val settingsLocked = grownUpsOnly || (nav.current == Screen.Settings && appSettings.lockSettings && appSettings.pinHash != null && !unlocked)
            val reminderDue by graph.reminderDue.collectAsState()
            val restoreUri by graph.restoreRequest.collectAsState()
            // Profiles: "Who's watching?" once when the player first shows (with two or more), and from the side menu.
            val askProfile by graph.askProfile.collectAsState()
            var askedAtStart by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(appSettings.profiles, nav.current) {
                if (!askedAtStart && appSettings.profiles && nav.current == Screen.Player) {
                    askedAtStart = true
                    if (graph.db.profiles().all().size > 1) graph.askProfile.value = true
                }
            }
            // Tiviate closed with a crash last time: offer to send the report, once (an imd-tv idea, 0.7.4).
            val appContext = androidx.compose.ui.platform.LocalContext.current
            var crashOffer by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(app.tiviate.data.Logs.lastCrash(appContext.filesDir) != null) }
            // "Send crash and problem reports automatically" (Settings → About): no question, the report goes by itself.
            LaunchedEffect(Unit) {
                if (crashOffer && app.tiviate.data.Reports.available && graph.settings.settings.first().autoCrashReports) {
                    crashOffer = false
                    graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.tiviate.data.Reports.send(appContext, graph.http, "crash", "") } }
                }
            }
            val otherDialog = app.tiviate.ui.components.UpdatePrompt.release != null || pinRequest != null || settingsLocked || reminderDue != null || askProfile || crashOffer || restoreUri != null
            // "Ask if you are still watching" (Settings → Playback, off by default): only while a live channel is in view.
            val idleStopped by graph.player.idleStopped.collectAsState()
            val stillWatchingHours = appSettings.stillWatchingLiveHours
            val stillWatching = app.tiviate.ui.player.rememberStillWatchingLive(
                graph.player, stillWatchingHours,
                if (stillWatchingHours > 0) app.tiviate.ui.player.stillWatchingLiveCounts(graph.player, multiView = nav.current == Screen.MultiView, otherDialog = otherDialog) else false,
            )
            val dialogOpen = otherDialog || stillWatching.secondsLeft != null || idleStopped
            // The dialog kept the focus away from the screen; when it closes, hand the focus back
            // (otherwise nothing is focused and the first key press is lost).
            val screensFocus = remember { androidx.compose.ui.focus.FocusRequester() }
            var wasOpen by remember { mutableStateOf(false) }
            LaunchedEffect(dialogOpen) {
                if (wasOpen && !dialogOpen) {
                    for (i in 0 until 10) {
                        if (runCatching { screensFocus.requestFocus() }.isSuccess) break
                        kotlinx.coroutines.delay(16)
                    }
                }
                wasOpen = dialogOpen
            }
            Box(
                Modifier.fillMaxSize().then(if (opaque) Modifier.background(Tokens.Background) else Modifier).graphicsLayer { alpha = fade.value }
                    // While the update dialog is open the screen behind it gets no focus and no keys.
                    .onPreviewKeyEvent { dialogOpen || stillWatching.swallow(it.nativeKeyEvent) || SedateStartHold.takeKey(it.nativeKeyEvent) /* Sedate TV */ }
                    .focusProperties { onEnter = { if (dialogOpen) cancelFocusChange() } }
                    .focusRequester(screensFocus)
                    .focusGroup()
                    // Phones and tablets: keep clear of the status bar, navigation bar and camera cut-out. TVs and fullscreen
                    // video: of system bars that can't hide (GitHub #120: a car screen's bar at the top covered the video
                    // and the menu); where bars hide, as on TVs and phones in fullscreen, this is no room at all.
                    .then(
                        if (formFactor != FormFactor.TV && !immersive) Modifier.safeDrawingPadding()
                        else Modifier.windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.systemBars),
                    ),
            ) {
            // The restore question takes Back over the screens behind it (GitHub #45): theirs give way while it is up.
            androidx.compose.runtime.CompositionLocalProvider(LocalScreenActive provides (restoreUri == null)) {
            // Movies & Series come back from a film as they were, sort and place in the grid included (Reddit, dberthia);
            // opened again later they start fresh.
            val libraryStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            val keptStates = remember { mutableSetOf<String>() }
            val openKeys = nav.entries.map { it.toString() }
            LaunchedEffect(openKeys) { keptStates.filter { it !in openKeys }.forEach { libraryStates.removeState(it); keptStates.remove(it) } }
            @Composable
            fun Kept(screen: Screen, content: @Composable () -> Unit) {
                val key = screen.toString()
                keptStates += key
                libraryStates.SaveableStateProvider(key, content)
            }
            when (val screen = nav.current) {
                Screen.Loading -> Unit // Sedate TV draws its start animation over the screens, just below
                Screen.Welcome -> WelcomeScreen()
                Screen.SignIn -> app.tiviate.ui.account.SignInScreen()
                is Screen.AddPlaylist -> AddPlaylistScreen(screen.type, screen.editId)
                is Screen.Syncing -> SyncingScreen(screen.playlistId, screen.isEdit)
                Screen.Player -> if (phoneLayout && portrait) app.tiviate.ui.phone.PhoneHome() else PlayerScreen()
                Screen.Guide -> if (phoneLayout) app.tiviate.ui.phone.PhoneGuide() else GuideScreen()
                Screen.Search -> SearchScreen()
                Screen.Sports -> SearchScreen(sports = true)
                Screen.Radar -> SearchScreen(radar = true)
                is Screen.ManageChannels -> app.tiviate.ui.organise.ManageChannelsScreen(screen.playlistId, screen.category, screen.reorder)
                is Screen.ManageGroups -> app.tiviate.ui.organise.ManageGroupsScreen(screen.playlistId)
                is Screen.ManageLibraryGroups -> app.tiviate.ui.organise.ManageLibraryGroupsScreen(screen.playlistId, screen.series)
                Screen.OptionCards -> app.tiviate.ui.organise.OptionCardsScreen()
                Screen.RemoteButtonSettings -> app.tiviate.ui.organise.RemoteButtonsScreen()
                Screen.Settings -> SettingsScreen(playInSettings)
                Screen.Library -> Kept(screen) { app.tiviate.ui.library.LibraryScreen() }
                is Screen.Person -> app.tiviate.ui.library.PersonScreen(screen.playlistId, screen.personId)
                is Screen.LibraryAll -> Kept(screen) { app.tiviate.ui.library.LibraryAllScreen(screen.series, screen.category, screen.all, screen.newest) }
                is Screen.MovieDetails -> app.tiviate.ui.library.MovieDetailsScreen(screen.playlistId, screen.streamId)
                is Screen.SeriesDetails -> app.tiviate.ui.library.SeriesDetailsScreen(screen.playlistId, screen.seriesId)
                is Screen.VodPlayer -> app.tiviate.ui.library.VodPlayerScreen(screen.item)
                Screen.Recordings -> app.tiviate.ui.library.RecordingsScreen()
                Screen.DriveRecordings -> app.tiviate.ui.library.DriveRecordingsScreen()
                Screen.MultiView -> app.tiviate.ui.player.MultiViewScreen()
                Screen.PlaybackProblems -> app.tiviate.ui.diag.PlaybackProblemsScreen() // Sedate playback-diag
                is Screen.ChannelTest -> app.tiviate.ui.diag.ChannelTestScreen(screen.playlistId, screen.stableKey) // Sedate playback-diag
                Screen.RestoreBackup -> app.tiviate.ui.settings.RestoreChooserScreen() // Sedate reddit-fixes (B3)
            }
            SedateSplashOver(nav.current, dialogOpen) // Sedate TV
            }
            }
            // The channel couldn't play and another playlist's copy took over: said once, when it starts playing
            // (fullscreen, the guide preview and the phone's Live screen alike).
            val from by graph.player.playingFrom.collectAsState()
            var told by remember { mutableStateOf<Long?>(null) }
            var toast by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(from?.channel?.id, playing.isPlaying) {
                val copy = from
                if (copy == null) told = null
                else if (playing.isPlaying && told != copy.channel.id) { told = copy.channel.id; toast = tf("Playing from %s", copy.playlist.name) }
            }
            LaunchedEffect(toast) { if (toast != null) { kotlinx.coroutines.delay(3_000); toast = null } }
            toast?.let { app.tiviate.ui.player.Toast(it) }
            // Record series: what the next two days bring is booked when Tiviate opens and every hour while it is open
            // (and by each background update, SyncWorker, while it is closed).
            androidx.lifecycle.compose.LifecycleStartEffect(Unit) {
                val job = graph.appScope.launch {
                    while (true) {
                        runCatching { app.tiviate.data.record.SeriesRecordings.bookDue(context) }
                        kotlinx.coroutines.delay(3_600_000L)
                    }
                }
                onStopOrDispose { job.cancel() }
            }
            // Goal alerts: while Tiviate is open, a minute's look at the followed teams' live games.
            var goal by remember { mutableStateOf<String?>(null) }
            androidx.lifecycle.compose.LifecycleStartEffect(Unit) {
                val job = graph.appScope.launch {
                    var lines: Map<String, String>? = null
                    while (true) {
                        val s = graph.settings.latest
                        if (s.sportsScores && s.goalAlerts && s.sportsTeams.isNotEmpty()) {
                            val mine = runCatching { graph.scores.board(null, app.tiviate.data.SportsDay.TODAY)?.mine?.map { it.game } }.getOrNull()
                            if (mine != null) {
                                lines?.let { before -> app.tiviate.core.sports.GoalAlerts.scored(before, mine).firstOrNull()?.let { goal = tf("Goal: %s", app.tiviate.core.sports.GoalAlerts.text(it)) } }
                                lines = app.tiviate.core.sports.GoalAlerts.lines(mine)
                            }
                        } else lines = null
                        kotlinx.coroutines.delay(60_000)
                    }
                }
                onStopOrDispose { job.cancel() }
            }
            LaunchedEffect(goal) { if (goal != null) { kotlinx.coroutines.delay(8_000); goal = null } }
            goal?.let { app.tiviate.ui.player.Toast(it) }
            app.tiviate.ui.components.UpdatePrompt.release?.let { r -> app.tiviate.ui.components.UpdateDialog(r) { app.tiviate.ui.components.UpdatePrompt.release = null } }
            fun unlock(pin: String): Boolean {
                if (!app.tiviate.data.Parental.matches(appSettings, pin)) return false
                graph.player.unlock()
                return true
            }
            when {
                pinRequest != null -> app.tiviate.ui.components.PinDialog(
                    t("This channel is locked. Enter the PIN"),
                    onPin = { pin -> unlock(pin).also { ok -> if (ok) { val retry = pinRequest; graph.player.pinRequest.value = null; retry?.invoke() } } },
                    onCancel = { graph.player.pinRequest.value = null },
                )
                askProfile -> app.tiviate.ui.profiles.ProfilePicker(onDone = { graph.askProfile.value = false })
                crashOffer -> {
                // Back on TV is the owner's: here it is "Not now" (it went to the screen behind, the dialog stayed).
                BackHandler { crashOffer = false; app.tiviate.data.Logs.forgetCrash(appContext.filesDir) }
                app.tiviate.ui.player.ChoiceDialog(
                    t("Tiviate closed unexpectedly last time"),
                    listOfNotNull(
                        // With the relay running: straight to the developer, now or every time (owner, 4 Dec 2026).
                        if (app.tiviate.data.Reports.available) app.tiviate.ui.player.Choice(t("Send to the developer"), false) {
                            crashOffer = false
                            graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.tiviate.data.Reports.send(appContext, graph.http, "crash", "") } }
                        } else null,
                        if (app.tiviate.data.Reports.available) app.tiviate.ui.player.Choice(t("Always send crash and problem reports"), false) {
                            crashOffer = false
                            graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                graph.settings.update { it.copy(autoCrashReports = true) }
                                runCatching { app.tiviate.data.Reports.send(appContext, graph.http, "crash", "") }
                            }
                        } else null,
                        app.tiviate.ui.player.Choice(if (app.tiviate.data.Reports.available) t("Share the log") else t("Send a report"), false) {
                            crashOffer = false
                            graph.appScope.launch(kotlinx.coroutines.Dispatchers.Main) { app.tiviate.data.Logs.share(appContext) }
                        },
                        app.tiviate.ui.player.Choice(t("Not now"), false) { crashOffer = false; app.tiviate.data.Logs.forgetCrash(appContext.filesDir) },
                    ),
                    message = t("A report helps fix it. Logins are taken out of it, and you choose where it goes."),
                    tag = "crash_offer", onDismiss = { crashOffer = false; app.tiviate.data.Logs.forgetCrash(appContext.filesDir) },
                )
                }
                grownUpsOnly -> app.tiviate.ui.components.PinDialog(t("This is for grown-ups. Enter the PIN"), onPin = ::unlock, onCancel = { nav.back() })
                settingsLocked -> app.tiviate.ui.components.PinDialog(ts("Enter the PIN to open Settings", "settings_lock"), onPin = ::unlock, onCancel = { nav.back() })
                // A restore replaces the settings: with Settings locked, the PIN comes first.
                restoreUri != null && appSettings.lockSettings && appSettings.pinHash != null && !unlocked ->
                    app.tiviate.ui.components.PinDialog(t("Enter the PIN to open Settings"), onPin = ::unlock, onCancel = { graph.restoreRequest.value = null })
                restoreUri != null -> restoreUri?.let { uri -> app.tiviate.ui.settings.RestoreBackupDialog(uri) { graph.restoreRequest.value = null } }
                reminderDue != null -> reminderDue?.let { r ->
                    app.tiviate.ui.components.ReminderPrompt(r, onWatch = {
                        graph.reminderDue.value = null
                        graph.openChannel.value = r.playlistId to r.stableKey // plays it fullscreen (locked channels ask for the PIN)
                    }, onDismiss = { graph.reminderDue.value = null }, autoSwitch = appSettings.reminderAutoSwitch)
                }
                stillWatching.secondsLeft != null || idleStopped ->
                    app.tiviate.ui.player.StillWatchingLivePrompt(stillWatching, idleStopped) { graph.player.resumeAfterIdle() }
            }
        }
    }
}

/** Each new screen fades in from 60 % (or appears at once with Animations off). */
internal suspend fun fadeInScreen(fade: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>, animate: Boolean) {
    if (animate) {
        fade.snapTo(0.6f)
        fade.animateTo(1f, androidx.compose.animation.core.tween(160, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    } else {
        // A fade cut short by the previous screen change must not leave everything dimmed.
        fade.snapTo(1f)
    }
}
