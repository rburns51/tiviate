package app.tiviate

import android.content.Context
import android.net.Uri
import android.util.Xml
import app.tiviate.data.ChannelRepository
import app.tiviate.data.PlaylistRepository
import app.tiviate.data.SettingsStore
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.sync.EpgSyncer
import app.tiviate.data.sync.HttpClients
import app.tiviate.data.sync.PlaylistSyncer
import app.tiviate.player.PlayerController
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

/** Hand-wired app-wide dependencies. Created once by [TiviateApp]; everything is lazy so startup stays cheap. */
class AppGraph(context: Context) {
    val appContext: Context = context.applicationContext

    val db: TiviateDatabase by lazy { TiviateDatabase.create(appContext) }
    val http: OkHttpClient by lazy { HttpClients.create() }
    /** Sync between devices (Settings → Sync). */
    val deviceSync: app.tiviate.data.backup.DeviceSyncManager by lazy { app.tiviate.data.backup.DeviceSyncManager(this, appContext) }
    /** Sedate TV: this TV's account sign-in (its own file in the no-backup folder, token encrypted by the Keystore). */
    val account: app.tiviate.data.account.AccountStore by lazy {
        app.tiviate.data.account.AccountStore(File(appContext.noBackupFilesDir, "sedate-account.json"), app.tiviate.data.account.KeystoreCipher())
    }
    val accountClient: app.tiviate.data.account.AccountClient by lazy { app.tiviate.data.account.AccountClient(http) }
    val settings: SettingsStore by lazy { SettingsStore.create(appContext) }

    /** The sign-in screens run the first account sync with it (set by [attachAccountSync]). */
    @Volatile var accountFirstSync: app.tiviate.data.account.AccountFirstSync? = null
    /** "Sync now" for the account (set by [attachAccountSync]). */
    @Volatile var accountSyncNow: (suspend () -> Unit)? = null
    /** The account sync, once [attachAccountSync] ran; its status is for the Settings screen. */
    @Volatile var accountSync: app.tiviate.data.account.AccountSync? = null

    /**
     * Starts the account sync for [session] (call once at app start, with the sign-in's AccountSession): it syncs now,
     * every 15 minutes and after local changes, and [accountFirstSync] / [accountSyncNow] become usable.
     */
    fun attachAccountSync(session: app.tiviate.data.account.AccountSession) {
        if (accountSync != null) return
        val sync = app.tiviate.data.account.AccountSync(
            db, settings, session, app.tiviate.data.account.HttpAccountApi(http, session),
            object : app.tiviate.data.account.AccountLocal {
                override suspend fun reloadPlaylist(id: Long) { playlists.syncChannels(id) }
                override suspend fun loadGuides() = playlists.loadGuidesAndLibraries()
                override suspend fun remindersChanged() = app.tiviate.data.Reminders.reschedule(appContext, settings.settings.first())
            },
            box = app.tiviate.data.account.BoxIdentity.of(appContext),
        )
        accountSync = sync
        accountFirstSync = sync
        accountSyncNow = { sync.syncNow() }
        sync.start(appScope)
    }
    /** A restore's channel choices for playlists that couldn't load yet. */
    val channelChoices: app.tiviate.data.backup.ChannelChoices by lazy {
        app.tiviate.data.backup.ChannelChoices(db, app.tiviate.data.backup.ChannelChoices.file(appContext.filesDir), whileNoLoad = { playlists.whileNoLoad(it) })
    }
    val appScope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            // e.g. storage full while saving watch history: log it, keep playing.
            kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("Tiviate", "Background task failed", e) },
    )
    val channels: ChannelRepository by lazy { ChannelRepository(db, sortSetting = settings.settings.map { it.channelSort }, favoritesSort = settings.settings.map { it.favoritesSort }, repeatsAsSources = settings.settings.map { it.repeatsAsSources }, plainNames = settings.settings.map { it.plainChannelNames }) }
    /** Long press of Back: return to fullscreen from anywhere (TiviMate's "Long Back"). */
    /** A channel picked on the TV home screen (playlist id, channel key), until the app opens it. */
    val openChannel = kotlinx.coroutines.flow.MutableStateFlow<Pair<Long, String>?>(null)
    /** A film or episode picked in the home screen's Watch Next row (playlist id, item key): its page opens. */
    val openTitle = kotlinx.coroutines.flow.MutableStateFlow<Pair<Long, String>?>(null)
    /** A programme reminder that is due while the app is on screen. */
    val reminderDue = kotlinx.coroutines.flow.MutableStateFlow<app.tiviate.data.Reminder?>(null)
    /** A backup file opened from a file manager: Tiviate asks whether to restore it. */
    val restoreRequest = kotlinx.coroutines.flow.MutableStateFlow<android.net.Uri?>(null)
    /** "Who's watching?" is open (Settings → Profiles: at start and from the side menu). */
    val askProfile = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** Sports → Watch in multi-view: the game's channel for the tile beside the one on screen (taken once). */
    val multiViewExtra = kotlinx.coroutines.flow.MutableStateFlow<app.tiviate.data.db.ChannelEntity?>(null)
    val longBack = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Movies & Series (Xtream). */
    val library: app.tiviate.data.LibraryRepository by lazy { app.tiviate.data.LibraryRepository(db, http, stalker) }
    val profiles: app.tiviate.data.Profiles by lazy { app.tiviate.data.Profiles(db, settings) }
    val meta: app.tiviate.data.MetaRepository by lazy {
        val version = runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName }.getOrNull() ?: "1"
        app.tiviate.data.MetaRepository(db, http, settings, "$DATA_NAME v$version")
    }

    /** Sedate TV: Smart Match in Search, with the viewer's own OpenRouter key. */
    val smart: app.tiviate.data.SmartSearch by lazy { app.tiviate.data.SmartSearch(db, http, settings) }

    /** Scores and fixtures from ESPN, only once the viewer turns them on (Settings → Sports). */
    val scores: app.tiviate.data.SportsScores by lazy { app.tiviate.data.SportsScores(db, http, settings, guideVersion = { channels.guideVersion().first() }) }

    /** Stalker portals; their channels' links are made at play time, on the player's loading thread. */
    val stalker: app.tiviate.data.stalker.StalkerPortal by lazy { app.tiviate.data.stalker.StalkerPortal(http) }

    val player: PlayerController by lazy {
        app.tiviate.data.stalker.StalkerLinks.resolve = { link ->
            app.tiviate.data.stalker.StalkerLinks.link(link)?.let { l ->
                val p = kotlinx.coroutines.runBlocking { db.playlists().get(l.playlistId) }
                if (p?.url == null || p.xtreamUser == null) null
                else when (l.kind) {
                    // GitHub #108 (films and episodes) and #111 (the archive).
                    "vod" -> stalker.vodLink(p.url, p.xtreamUser, l.cmd, l.episode, p.userAgent, p.xtreamPass)
                    "archive" -> l.channelId?.let { ch -> l.startSec?.let { start -> stalker.archiveLink(p.url, p.xtreamUser, ch, start, p.userAgent, p.xtreamPass) } }
                    else -> stalker.link(p.url, p.xtreamUser, l.cmd, p.userAgent, p.xtreamPass)
                }
            }
        }
        app.tiviate.data.stalker.StalkerLinks.headers = { link ->
            app.tiviate.data.stalker.StalkerLinks.parse(link)?.let { (playlistId, _) ->
                val p = kotlinx.coroutines.runBlocking { db.playlists().get(playlistId) }
                if (p?.url == null || p.xtreamUser == null) null else app.tiviate.data.stalker.StalkerLinks.boxHeaders(p.url, p.xtreamUser)
            }.orEmpty()
        }
        PlayerController(appContext, http, settings, channels, appScope).also { p ->
            // Sedate rewind-channels: connection limits and recordings, for channels kept for rewind.
            p.rewindLines = app.tiviate.player.RewindLines(db, { id -> playlists.xtreamAccount(id)?.maxConnections }, appScope)::line
            app.tiviate.diag.PlaybackDiag.install(appContext, { p.current.value }, { p.foreground }) // Sedate playback-diag: records stay on this box
        }
    }

    val playlists: PlaylistRepository by lazy {
        PlaylistRepository(
            db = db,
            http = http,
            playlistSyncer = PlaylistSyncer(db, http, openLocal = ::openLocal, skipHiddenGroups = { settings.settings.first().skipHiddenGroups }, oneNumberForRepeats = { settings.settings.first().oneNumberForRepeats }, plainNames = { settings.settings.first().plainChannelNames }, looseGuideMatch = { settings.settings.first().looseGuideMatch }, guideIdOnly = { settings.settings.first().guideIdOnly }, stalker = stalker, onLoaded = { channelChoices.applyWaiting(it) }),
            epgSyncer = EpgSyncer(db, http, newPullParser = { Xml.newPullParser() }, pastDays = { settings.settings.first().epgPastDays }, descriptions = { settings.settings.first().guideDescriptions }, looseMatch = { settings.settings.first().looseGuideMatch }, idOnlyMatch = { settings.settings.first().guideIdOnly }, channelOffsets = { app.tiviate.data.GuideOffsets.decode(settings.settings.first().guideOffsets) }),
            librarySyncer = app.tiviate.data.sync.LibrarySyncer(db, http, stalker = stalker),
            scope = appScope,
            appUpdatedAt = { appContext.packageManager.getPackageInfo(appContext.packageName, 0).lastUpdateTime },
            plainNames = { settings.settings.first().plainChannelNames },
        )
    }

    private fun openLocal(uri: String): InputStream =
        if (uri.startsWith("content://")) {
            requireNotNull(appContext.contentResolver.openInputStream(Uri.parse(uri))) { "Cannot open $uri" }
        } else {
            File(uri.removePrefix("file://")).inputStream()
        }
}
