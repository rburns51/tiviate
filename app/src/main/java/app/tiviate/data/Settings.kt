package app.tiviate.data

import app.tiviate.BuildConfig
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/** Enum names shown on screen, in the viewer's language. */
interface Labelled {
    val english: String
    val label: String get() = app.tiviate.ui.t(english)
}

/** Buffer size: minimum/maximum buffer and how much must be buffered to start / restart after a stall. */
enum class BufferPreset(override val english: String, val minMs: Int, val maxMs: Int, val startMs: Int, val restartMs: Int) : Labelled {
    SMALL("Small (fastest start)", 5_000, 20_000, 750, 2_000),
    MEDIUM("Medium", 15_000, 40_000, 1_500, 3_000),
    LARGE("Large", 30_000, 90_000, 2_500, 5_000),
    VERY_LARGE("Very large (weak connections)", 60_000, 180_000, 4_000, 8_000),
    ;

    companion object {
        /** Reads a stored name, including the names older versions saved. */
        fun fromStored(name: String?): BufferPreset = when (name) {
            null -> MEDIUM
            "FAST" -> SMALL
            "NORMAL" -> MEDIUM
            "STABLE" -> LARGE
            else -> runCatching { valueOf(name) }.getOrDefault(MEDIUM)
        }
    }
}

/** Order of channels inside a group. */
enum class ChannelSort(override val english: String) : Labelled {
    PLAYLIST("Playlist order"), NAME("Name"), NUMBER("Number"), NEWEST("Newest first"), MOST_WATCHED("Most watched"), MANUAL("My order"),
}

/** What a playlist opens on when you switch to it. */
enum class OpenOn(override val english: String) : Labelled { ALL("All channels"), FAVORITES("Favorites") }

enum class AccentColor(override val english: String, val argb: Long) : Labelled {
    CYAN("Cyan", 0xFF2EC5E8), BLUE("Blue", 0xFF3B8BFF), INDIGO("Indigo", 0xFF6C7BFF), PURPLE("Purple", 0xFFB06CFF),
    PINK("Pink", 0xFFFF5FA2), RED("Red", 0xFFFF5A5A), ORANGE("Orange", 0xFFFF9A3C), AMBER("Amber", 0xFFFFC23D),
    YELLOW("Yellow", 0xFFE8E04A), LIME("Lime", 0xFFA6E04A), GREEN("Green", 0xFF45D483), TEAL("Teal", 0xFF2BC2A8),
}

enum class BackgroundTheme(override val english: String) : Labelled { DARK("Dark"), BLACK("Black"), BLUE_GREY("Blue grey") }
/** The look of the whole app: Classic (rounded cards, icon badges) or Minimalist (compact rows, plain values, square corners). */
enum class UiStyle(override val english: String) : Labelled { CLASSIC("Classic"), MINIMALIST("Minimalist") }

enum class FontSize(override val english: String, val scale: Float) : Labelled { SMALL("Small", 0.9f), MEDIUM("Medium", 1.0f), LARGE("Large", 1.15f), XLARGE("Extra large", 1.3f), LARGEST("Largest", 1.6f) }

enum class ClockSize(override val english: String) : Labelled { SMALL("Small"), MEDIUM("Medium"), LARGE("Large") }

/** A clock shown over the video in fullscreen. */
enum class ClockCorner(override val english: String) : Labelled { OFF("Off"), TOP_LEFT("Top left"), TOP_RIGHT("Top right"), BOTTOM_LEFT("Bottom left"), BOTTOM_RIGHT("Bottom right") }

enum class LogoStyle(override val english: String) : Labelled { ROUNDED("Rounded"), SQUARE("Square"), CIRCLE("Circle") }

/** The fullscreen options cards, in their default order. */
val DEFAULT_OPTION_CARDS = listOf(
    "option_channels", "option_guide", "option_exit", "option_library", "option_recordings", "option_archive", "option_playpause", "option_reload", "option_previous", "option_audio", "option_speed", "option_subtitles", "option_display", "option_zoom",
    "option_quality", "option_audio_sync", "option_stats", "option_test_channel", "option_sleep", "option_screen_off", "option_record", "option_multiview", "option_favorite", "option_channel", "option_pip",
    "option_external", "option_search", "option_settings",
)

/**
 * Sedate TV's fullscreen bar (TV): every button in order. The ones in [SEDATE_BAR_ADVANCED] show when "Advanced" is opened,
 * the ones in [SEDATE_BAR_HIDDEN] not at all. Robert's order of 19 Dec 2026.
 */
val SEDATE_BAR_CARDS = listOf(
    "option_guide", "option_playpause", "option_record", "option_previous", "option_recent", "option_favorite", "option_multiview", "option_subtitles", "option_sleep",
    "option_advanced", "option_test_channel", "option_reload", "option_display", "option_screen_off", "option_pip", "option_audio", "option_audio_sync", "option_quality", "option_stats", "option_channel",
    "option_external", "option_speed", "option_sources", "option_archive",
    "option_exit", "option_zoom", "option_channels", "option_search", "option_recordings", "option_library", "option_settings",
)
val SEDATE_BAR_ADVANCED = setOf(
    "option_test_channel", "option_reload", "option_display", "option_screen_off", "option_pip", "option_audio", "option_audio_sync", "option_quality", "option_stats", "option_channel",
    "option_external", "option_speed", "option_sources", "option_archive",
)
val SEDATE_BAR_HIDDEN = setOf("option_exit", "option_zoom", "option_channels", "option_search", "option_recordings", "option_library", "option_settings")

/** How the TV guide marks programmes on air. */
enum class GuideHighlight(override val english: String) : Labelled { ON_AIR("On-air programmes"), PROGRESS("Progress only"), NONE("None") }

/** Sports, spoiler-free: whose scores the board hides until the viewer asks (Settings → Sports). */
enum class ScoreSpoilers(override val english: String) : Labelled { OFF("Off"), ALL("All games"), FOLLOWED("Teams you follow") }

/** What D-pad Up/Down do while a channel plays fullscreen. */
enum class UpDownMode { UP_NEXT_DOWN_OPTIONS, ZAP }

/** When playlists (channels and groups) update; "Update now" always works. The guide has its own interval. */
enum class PlaylistUpdate(override val english: String, val days: Int) : Labelled {
    ON_START("When Tiviate starts", 0),
    DAILY("Every day", 1),
    WEEKLY("Every week", 7),
    MONTHLY("Every month", 30),
}

/** How the picture fills the screen; applies to all channels. */
enum class DisplayMode(override val english: String) : Labelled {
    FIT("Fit"),
    FILL("Stretch"),
    ZOOM("Fill screen"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3"),
}

/** How many recent searches Search keeps. */
const val MAX_RECENT_SEARCHES = 8
/** Sedate TV: the OpenRouter model Smart Match asks unless Settings names another. */
const val SMART_MODEL = "openai/gpt-6-luna"

/** "Stay unlocked": the PIN is asked every time (Settings, a locked channel). */
const val UNLOCK_EVERY_TIME = -1

/** [query] first in the recent searches (once, whatever its case); the oldest past [MAX_RECENT_SEARCHES] go. */
fun rememberSearch(recent: List<String>, query: String): List<String> {
    val q = query.trim()
    if (q.isEmpty()) return recent
    return (listOf(q) + recent.filterNot { it.equals(q, ignoreCase = true) }).take(MAX_RECENT_SEARCHES)
}

data class AppSettings(
    val activePlaylistId: Long? = null,
    val bufferPreset: BufferPreset = BufferPreset.MEDIUM,
    val preferSoftwareDecoder: Boolean = false,
    val tunneling: Boolean = false,
    /** Always play the best quality the TV supports; off = automatic (adapts to the connection). */
    val highestQuality: Boolean = true,
    val matchRefreshRate: Boolean = false,
    val defaultUserAgent: String? = null,
    val showChannelNumbers: Boolean = true,
    val showClock: Boolean = true,
    val bannerTimeoutMs: Int = 4_000,
    val lastChannelKey: String? = null,
    /** The playlist the last channel came from: a favourite from another playlist resumes too (GitHub #70); null = the active one. */
    val lastChannelPlaylistId: Long? = null,
    /** Last opened category (group, Favorites, Recent or a custom group), see [Category.remember]. */
    val lastGroup: String? = null,
    /** Open straight into the last channel fullscreen; off = start on the TV guide with the preview. */
    val startFullscreen: Boolean = false,
    /** Settings → Playlists → Sort favorites: My order (as added or moved), Name or Number (Reddit, r/Tiviate). */
    val favoritesSort: ChannelSort = ChannelSort.MANUAL,
    /** Favorites counted 1, 2, 3… in their list, and the number keys pick from them there (Reddit, r/Tiviate). */
    val numberFavorites: Boolean = false,
    /** Every group counts its channels from 1, and a number picks that place in the group (GitHub discussion #56). */
    val numberEachGroup: Boolean = false,
    /** Phones upright: the last channel plays on start below the list, without going fullscreen (GitHub discussion #42). */
    val resumeOnPhone: Boolean = false,
    /** Back on the guide asks for a second press before leaving. */
    val confirmExit: Boolean = true,
    /** Back in the TV guide goes to the playing channel instead of leaving Tiviate (GitHub #63, trmdi). */
    val guideBackToVideo: Boolean = false,
    val upDownMode: UpDownMode = UpDownMode.UP_NEXT_DOWN_OPTIONS,
    /** Left/Right in fullscreen switch to the previous/next channel (instead of groups / TV guide). */
    val leftRightZap: Boolean = false,
    /** Up / CH+ go to the previous channel and Down / CH- to the next (as some remotes and players have it). */
    val invertChannelKeys: Boolean = false,
    /** OK while watching opens the channel list instead of the options (GitHub issue #10); long OK and Menu still open them. */
    val okOpensChannelList: Boolean = false,
    /** OK while watching shows the info bar, which hides by itself (a viewer's email); off: the options (or the list, above). */
    val okShowsInfo: Boolean = false,
    /** A single press past the last channel, programme row or option card goes round to the first and back (Reddit, email). */
    val wrapLists: Boolean = true,
    /** Headphone, Bluetooth and car steering-wheel Next/Previous change channel (GitHub #76): Tiviate offers a media session. */
    val mediaButtons: Boolean = false,
    /** Phones held upright: the status bar (clock, battery) stays visible (GitHub #73). Fullscreen still hides it. */
    val statusBarUpright: Boolean = true,
    /** Channels of hidden groups aren't loaded at all (no guide either): for very big playlists. */
    val skipHiddenGroups: Boolean = false,
    /** A channel listed several times (multi-source) keeps one number when the list has no tvg-chno. */
    val oneNumberForRepeats: Boolean = false,
    /** Movies & Series: when an episode ends, the next one plays. */
    val autoNextEpisode: Boolean = true,
    /** The viewer's own keys for online extras (Settings → API keys); null = not used. */
    val tmdbKey: String? = null,
    val omdbKey: String? = null,
    val openSubtitlesKey: String? = null,
    /** Sedate TV: the viewer's own OpenRouter key; with one, Search shows Smart Match. */
    val openRouterKey: String? = null,
    /** The OpenRouter model Smart Match asks; null is [SMART_MODEL]. */
    val smartModel: String? = null,
    /** TV guide, channels with an archive: Left on what's on now goes back to what aired; a long Left opens the groups. */
    val leftToArchive: Boolean = false,
    /** Off: no TV guide screen; Tiviate opens fullscreen and Back leaves the app. */
    val guideScreen: Boolean = true,
    /** Audio language picked "for all channels" (ISO 639 code from the stream). */
    val preferredAudioLanguage: String? = null,
    val subtitlesForAll: Boolean = false,
    val preferredTextLanguage: String? = null,
    val displayMode: DisplayMode = DisplayMode.FIT,
    val zoomPercent: Int = 100,
    val autoStartOnBoot: Boolean = false,
    val epgPastDays: Int = 1,
    val updateOnStart: Boolean = true,
    val updateIntervalHours: Int = 12,
    /** How many channels the Recent list keeps, and how long a channel must play to be added. */
    val recentCount: Int = 50,
    val recentDelaySec: Int = 5,
    /** Channel list: the programme on now under each name; the description in the details card. */
    val listShowProgramme: Boolean = true,
    val listShowDescription: Boolean = true,
    /** TV: the focused channel's programmes beside the channel list, Right goes into them (GitHub #83, #84). */
    val programmesBesideList: Boolean = true,
    val guideHighlight: GuideHighlight = GuideHighlight.ON_AIR,
    /** Channel list and options close after this many idle seconds; 0 = stay until closed (10 by default: owner, discussion #42). */
    val panelTimeoutSec: Int = PanelTimeout.default(BuildConfig.SEDATE),
    /** Display mode chosen for single channels ("<playlistId>:<stableKey>"), overriding [displayMode]. */
    val channelDisplayModes: Map<String, DisplayMode> = emptyMap(),
    // --- B2: organising
    val channelSort: ChannelSort = ChannelSort.PLAYLIST,
    val playlistUpdate: PlaylistUpdate = PlaylistUpdate.DAILY,
    val openPlaylistOn: OpenOn = OpenOn.ALL,
    // --- B2: screens
    /** TV guide drawn over the full-screen video (instead of the preview window). */
    val guideOverlay: Boolean = false,
    /** A smaller video preview at the top of the TV guide, so more of the guide fits (Reddit, 5 Dec 2026). */
    val guideSmallPreview: Boolean = false,
    /** Channel list with the video in a small window (instead of over the full-screen video). */
    val listPreview: Boolean = false,
    val stayOnList: Boolean = false,
    /** Tune the focused channel after this many seconds of browsing the list; 0 = off. */
    val autoplayDelaySec: Int = 0,
    // --- B2: player
    val optionCards: List<String> = DEFAULT_OPTION_CARDS,
    val hiddenOptionCards: Set<String> = emptySet(),
    /** Sedate TV's fullscreen bar on a TV: its own order, the buttons kept inside "Advanced", and the ones not shown. */
    val barCards: List<String> = SEDATE_BAR_CARDS,
    val barAdvanced: Set<String> = SEDATE_BAR_ADVANCED,
    val barHidden: Set<String> = SEDATE_BAR_HIDDEN,
    /** Subtitles on by default when the channel's sound is English (Hindi and other channels stay off). */
    val englishSubtitles: Boolean = true,
    /** Look for a new Tiviate on GitHub Releases once a day. */
    val checkUpdates: Boolean = true,
    /** "Test builds": pre-releases with the newest fixes are offered too (a report's fix early). */
    val testBuilds: Boolean = false,
    /** Sedate: "Install updates automatically" (data/update/AutoUpdater): downloaded on an unmetered network, installed while idle. */
    val autoInstallUpdates: Boolean = defaultAutoInstallUpdates(BuildConfig.SEDATE),
    // --- Parental control
    /** Hash of the parental PIN (see [Parental]); null = no PIN. */
    val pinHash: String? = null,
    /** A word that opens the parental lock when the PIN is forgotten (an imd-tv idea, 0.7.4); stored hashed, like the PIN. */
    val pinRecoveryHash: String? = null,
    /** Locked channels as "playlistId:stableKey" and groups as "playlistId|group": they need the PIN to play. */
    val lockedChannels: Set<String> = emptySet(),
    val lockedGroups: Set<String> = emptySet(),
    /** Grown-up profiles (ids) that ask for the PIN before someone switches to them. */
    val lockedProfiles: Set<String> = emptySet(),
    /** Record series rules ([app.tiviate.data.record.SeriesRecordings.Rule.stored]). */
    val seriesRecordings: Set<String> = emptySet(),
    /** Probe catch-up on channels whose playlist says nothing about it (many servers keep one anyway). */
    val catchupGuess: Boolean = false,
    /** Settings open only with the PIN. */
    val lockSettings: Boolean = false,
    /** Programme reminders, as [Reminders.encode] writes them. */
    val reminders: Set<String> = emptySet(),
    /** Where recordings go (a folder from [app.tiviate.data.record.Recordings.folders]); null = the device. */
    val recordingFolder: String? = null,
    val lastUpdateCheck: Long = 0,
    // Sync between devices (Settings → Sync). Kept on this device only: never in backups or synced setups ("sync_" keys).
    /** off, wifi, drive, webdav or folder. */
    val syncMode: String = "off",
    val syncAuto: Boolean = true,
    val syncWebdavUrl: String? = null,
    val syncWebdavUser: String? = null,
    val syncWebdavPass: String? = null,
    /** The viewer's own Google Cloud OAuth client ("TVs and Limited Input devices"), and the sign-in it gave. */
    val syncDriveClientId: String? = null,
    val syncDriveClientSecret: String? = null,
    val syncDriveRefresh: String? = null,
    /** A folder the viewer picked (a content:// tree): Syncthing, Dropbox, OneDrive, a USB drive… */
    val syncFolder: String? = null,
    /** Per store: the fingerprints of this device's setup and the store's after the last sync (JSON). */
    val syncBases: String? = null,
    val syncLastAt: Long = 0,
    val syncLastResult: String? = null,
    /** The version the viewer said "Later" to (not offered again; a newer one is). */
    val skippedUpdate: String? = null,
    val preferSurround: Boolean = false,
    /** Audio delay against the picture, ms (+ = sound later). */
    val audioOffsetMs: Int = 0,
    val pipOnHome: Boolean = false,
    /** Phones and tablets: leaving Tiviate or turning the screen off keeps the sound playing (notification controls). */
    val backgroundPlayback: Boolean = false,
    /** Settings → Remote buttons: key code → its own action in fullscreen (see RemoteButtons); absent = as always. */
    val buttonActions: Map<Int, String> = emptyMap(),
    /** The same for a double press and for a hold (unset: the button does what it always did). */
    val buttonDoubleActions: Map<Int, String> = emptyMap(),
    val buttonLongActions: Map<Int, String> = emptyMap(),
    /** Remote buttons' advanced mode: OK, the arrows and CH± can be given actions too (holding Back turns it off). */
    val remoteAdvanced: Boolean = false,
    /** The spinning wheel while a channel opens or changes (a Reddit request to turn it off). */
    val loadingSpinner: Boolean = true,
    /** Off: Record disappears everywhere, so nobody fills the storage by mistake (a Reddit request). */
    val recordingAllowed: Boolean = true,
    /** A scheduled recording starts this many minutes before the programme… */
    val recordEarlyMin: Int = 1,
    /** …and runs this many minutes past the guide's end. */
    val recordLateMin: Int = 2,
    // Sedate TV: automatic deletion of finished recordings ([app.tiviate.data.record.AutoDelete]), every rule off by default.
    /** A series recording keeps only its last this many episodes; 0 = all. */
    val autoDeleteKeepLast: Int = 0,
    /** A series rule's own number, "N␞key" ([app.tiviate.data.record.AutoDelete.encodePerSeries]); 0 = all. */
    val autoDeleteKeepLastPerSeries: Set<String> = emptySet(),
    /** Finished recordings go after this many days; 0 = never. */
    val autoDeleteAfterDays: Int = 0,
    /** The oldest go while less than this many GB is free where recordings are saved; 0 = never. */
    val autoDeleteBelowFreeGb: Int = 0,
    /** Recordings' order ([app.tiviate.data.record.RecordingsList.Sort]). */
    val recordingsSort: String = "NEWEST",
    /** Films and episodes get a Speed button, 0.5× to 2×. */
    val filmSpeed: Boolean = true,
    /** Multi-view: one big tile and three small ones, instead of 2 × 2 (off by default). */
    val multiViewBig: Boolean = false,
    /** Multi-view with two pictures side by side (Reddit, dberthia); over [multiViewBig]. */
    val multiViewTwo: Boolean = false,
    /** Sedate TV: the multi-view layout picked in the layout picker (an id from MultiViewLayouts); null: the two switches above decide. */
    val multiViewLayout: String? = null,
    /** Films and episodes get a Download button; downloads list with the recordings. */
    val downloads: Boolean = true,
    /** Rewind live TV (off by default): live channels play from Tiviate's own buffer on the device, this many minutes long. */
    val liveRewind: Boolean = false,
    val liveRewindMinutes: Int = 30,
    /** Sedate rewind-channels: recent channels left behind that keep their rewind buffer (0 = off, the default; at most 3). */
    val rewindChannels: Int = 0,
    /** Sedate rewind-channels: how long, in seconds, a channel left behind keeps it (30 s to 15 min). */
    val rewindKeepSec: Int = app.tiviate.player.RewindKeepPolicy.DEFAULT_KEEP_FOR_SECONDS,
    /** How far Left/Right (and the remote's rewind and fast-forward keys) skip in the archive, in seconds (GitHub #53). */
    val archiveSkipSec: Int = 10,
    /** "Ask if you are still watching" on live TV after this many hours without a key press (0 = off, the default). */
    val stillWatchingLiveHours: Int = defaultStillWatchingLiveHours(BuildConfig.SEDATE),
    /** A crash is sent to the developer by itself at the next start (Settings → About; off until the viewer turns it on). */
    val autoCrashReports: Boolean = false,
    /** Household profiles (Settings → Profiles, off by default) and the one watching now. */
    val profiles: Boolean = false,
    val activeProfileId: Long? = null,
    /** How many minutes before a programme starts its reminder comes. */
    val reminderLeadMinutes: Int = 1,
    /** GitHub #94: a reminder left unanswered switches to its channel when the programme starts. */
    val reminderAutoSwitch: Boolean = false,
    /** Reddit (dberthia): the TV guide's own text size; null follows [fontSize]. */
    val guideFontSize: FontSize? = null,
    /** GitHub #89: the minutes across the phone guide (twice that on wide screens); fewer make the tiles wider. */
    val phoneGuideMinutes: Int = 60,
    /** Search: favourite channels above the others. */
    val searchFavoritesFirst: Boolean = true,
    /** Search: the last searches show under the empty field. */
    val searchHistoryOn: Boolean = true,
    /** Newest first, at most [MAX_RECENT_SEARCHES]. */
    val recentSearches: List<String> = emptyList(),
    /** The app's own (FFmpeg) audio decoder first, the device's only as a fallback. */
    val preferSoftwareAudio: Boolean = false,
    /** Off: the guide keeps titles and times only (saves space on small devices). */
    val guideDescriptions: Boolean = true,
    /** Reload a playlist when switching to it (Settings → Playlists). */
    val updateOnSwitch: Boolean = false,
    /** "Show Favorites only": the groups list offers Favorites alone and every playlist opens on it. */
    val favoritesOnly: Boolean = false,
    /** Search also lists films and series whose name matches. */
    val searchLibrary: Boolean = true,
    /** After the PIN: 0 = locked again when Tiviate leaves the screen, [UNLOCK_EVERY_TIME] = asked each time, else unlocked for this many minutes. */
    val unlockMinutes: Int = 0,
    /** Five wrong PINs in a row pause the PIN pad for a minute. */
    val pinLockout: Boolean = true,
    /** udpxy-style proxy for udp:// and rtp:// channels ("192.168.1.1:4022"); null = play them directly. */
    val udpProxy: String? = null,
    /** Dolby / DTS go to the TV or receiver as they are when it can take them; off = Tiviate decodes them. */
    val audioPassthrough: Boolean = true,
    /** Channel logos: the guide's icon before the playlist's logo. */
    val guideLogosFirst: Boolean = false,
    /** "Logos folder": a picked folder (document tree link) whose pictures replace channel logos. */
    val logoFolder: String? = null,
    /** Programmes watched for a minute or more ([WatchedProgramme] entries), newest first. */
    val programmeHistory: List<String> = emptyList(),
    val programmeHistoryOn: Boolean = true,
    /** Live TV keeps playing while Settings is open (a small picture on TVs and tablets). */
    val playInSettings: Boolean = false,
    /** Channel logos a fifth bigger, for reading from the sofa (GitHub discussion #20). */
    val bigLogos: Boolean = false,
    /** The PIN screen closes by itself after this many seconds without a key (0 = never; at least 30 when on). */
    val pinTimeoutSec: Int = 0,
    val alwaysExternalPlayer: Boolean = false,
    val blackOnSwitch: Boolean = false,
    /** Phones/tablets: vertical swipes in the screen's outer quarters change brightness (left) / volume (right); the middle still zaps. */
    val touchSideGestures: Boolean = true,
    /** Phones/tablets: the screen turns with the device even with auto-rotate off (discussion #69). */
    val followTilt: Boolean = false,
    /** A channel that can't play is played from the same channel in another playlist (another provider account). */
    val failoverToOtherPlaylists: Boolean = true,
    /** The video renders through a TextureView instead of a SurfaceView: switching keeps the last picture, at the cost of HDR/overlay on some TVs. */
    val videoTextureView: Boolean = false,
    /** A channel that can't play first tries the same channel's other streams inside its own playlist (multi-source lists). */
    val failoverWithinPlaylist: Boolean = true,
    /** A channel listed several times (multi-source lists) plays as one row, with its repeats as its sources. */
    val repeatsAsSources: Boolean = false,
    // --- Sports
    /** Scores and fixtures from ESPN (Settings → Sports); off = nothing is asked of it. */
    val sportsScores: Boolean = false,
    /** Sports in the menus and the empty Search (Settings → Sports); off hides it for viewers who don't watch any. */
    val showSports: Boolean = true,
    /** The number of channels beside each group (Reddit, flchamp89: some want them gone). */
    val groupCounts: Boolean = true,
    /** Several playlists: "All playlists" and each playlist as a section in the groups (owner 11 Dec, LAUNCHdano); off = one list. */
    val playlistSections: Boolean = true,
    /** The leagues picked (ids from [app.tiviate.core.sports.Leagues]); null = the device country's, empty = none. */
    val sportsLeagues: Set<String>? = null,
    /** Followed teams, each "league␟teamId␟name" (␟ = \u001F). */
    val sportsTeams: Set<String> = emptySet(),
    /** A game's channels list 4K first, then FHD, HD, the untagged and SD, as their names say. */
    val sportsBestQuality: Boolean = true,
    /** Spoiler-free: scores hidden until asked. */
    val sportsHideScores: ScoreSpoilers = ScoreSpoilers.OFF,
    /** Resting on a live game's card plays its channel beside the board (an imd-tv idea, off by default). */
    val sportsPreview: Boolean = false,
    /** Sports → "Live events only" (Reddit, flchamp89): what is on now and the provider's event channels, not what starts later. */
    val sportsLiveOnly: Boolean = false,
    /** Radar → "Favorites only" (Discussion 151): only the shows on the playlist's favourite channels. */
    val radarFavoritesOnly: Boolean = false,
    /** A goal of a followed team (football, hockey) pops up over any screen while Tiviate is open. */
    val goalAlerts: Boolean = true,
    // --- B2: appearance
    val accent: AccentColor = defaultAccent(BuildConfig.SEDATE),
    val backgroundTheme: BackgroundTheme = BackgroundTheme.DARK,
    val uiStyle: UiStyle = defaultUiStyle(BuildConfig.SEDATE),
    val fontSize: FontSize = FontSize.MEDIUM,
    /** Panel transparency, 0 (solid) to 60 %. */
    val panelTransparency: Int = 0,
    val clockSize: ClockSize = ClockSize.MEDIUM,
    val clockShowDate: Boolean = false,
    /** The resolution, frame rate and sound format beside the channel's name in the info bar (Reddit, Fickle_Orange_1787). */
    val showStreamBadges: Boolean = true,
    /** The info bar on solid black instead of a fade over the picture (Reddit, Academic-Chance4660). */
    val solidInfoBar: Boolean = false,
    val clockCorner: ClockCorner = ClockCorner.OFF,
    val logoStyle: LogoStyle = LogoStyle.ROUNDED,
    val twoLineNames: Boolean = false,
    val twoLineTitles: Boolean = false,
    /** TV guide: a coloured edge on each show by genre (movies, sport, news…). */
    val genreColours: Boolean = false,
    val showPlaylistAndGroup: Boolean = false,
    val showAllChannels: Boolean = true,
    val showFavoritesGroup: Boolean = true,
    val showRecentGroup: Boolean = true,
    /** A Catch-up group with every channel that has an archive (an imd-tv idea). */
    val showCatchupGroup: Boolean = true,
    /** Tidier channel names (an imd-tv idea): plain letters for styled ones, separator rows hidden. */
    val plainChannelNames: Boolean = true,
    /** Guide matching that finds more (an imd-tv idea): "&" = "and", one letter apart, a copy's guide. */
    val looseGuideMatch: Boolean = true,
    /** Guides only by `tvg-id`, never by name (GitHub discussion #19). */
    val guideIdOnly: Boolean = false,
    /** Films and episodes not finished in the Android TV home screen's Watch Next row (an imd-tv idea). */
    val homeWatchNext: Boolean = true,
    /** Guide time per guide channel (an imd-tv idea): "sourceId:xmltvId␟minutes" (␟ = ). */
    val guideOffsets: Set<String> = emptySet(),
    val animations: Boolean = true,
    /** UI language tag, null = the TV's language. */
    val language: String? = null,
    val stereoUpmix: Boolean = false,
    /** Sedate TV: the minutes across the TV guide (90, 120, 180 or 240; two hours as before). */
    val tvGuideMinutes: Int = 120,
    // Sedate TV: recordings in the viewer's own Google Drive (Settings → Recording). On this device only ("sync_" keys):
    // never in a backup or a synced setup.
    /** Upload finished recordings to Google Drive. Signing in turns it on. */
    val recDrive: Boolean = false,
    /** The Google sign-in for recordings (scope drive.file), and the OAuth client it was given to. */
    val recDriveRefresh: String? = null,
    val recDriveClient: String? = null,
    /** Keep the device's own file after the upload is confirmed (off: the box keeps only what is still uploading). */
    val recDriveKeepLocal: Boolean = false,
    /** Sedate TV (live-speed): "Match TV refresh rate to video", Off, Only when seamless or Always (per box; off by default). */
    val refreshRateMatch: RefreshRateMatch = RefreshRateMatch.OFF,
    /** Sedate TV (reddit-fixes): "Reconnect a stalled channel after", Automatic (the rules before it), 5 to 30 s, or Off (per box). */
    val stallReconnect: StallReconnectWait = StallReconnectWait.AUTOMATIC,
) {
    fun displayModeFor(channelKey: String?): DisplayMode = channelKey?.let { channelDisplayModes[it] } ?: displayMode
}

class SettingsStore private constructor(private val store: DataStore<Preferences>) {

    val settings: Flow<AppSettings> = store.data.map(::read).onEach { latest = it }

    /**
     * The settings as last read (AppRoot reads them all the time): a screen's first frame starts from these, not from
     * the defaults, so switches don't flip as it opens (Reddit, Cool_Preference4053, 7 Dec 2026).
     */
    @Volatile var latest: AppSettings = AppSettings()
        private set

    /**
     * What screens draw from. The "where the viewer was" fields (saved on every tune and group change)
     * are left out, so saving them doesn't redraw every screen.
     */
    val screenSettings: Flow<AppSettings> = settings
        .map { it.copy(lastChannelKey = null, lastChannelPlaylistId = null, lastGroup = null, lastUpdateCheck = 0L) }
        .distinctUntilChanged()

    /** Every stored setting, by key name (for backups). */
    suspend fun exportRaw(): Map<String, Any> = store.data.first().asMap().mapKeys { it.key.name }

    /**
     * Sets the keys in [values] and removes those mapped to null, leaving every other setting as it is (a change that
     * came from the account sync). Returns false when it could not be saved.
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun putRaw(values: Map<String, Any?>): Boolean = try {
        store.edit { p ->
            for ((k, v) in values) {
                // A key of another type with the same name would be a second entry: drop whatever is there first.
                p.asMap().keys.filter { it.name == k }.forEach { p.remove(it) }
                when (v) {
                    null -> Unit
                    is Boolean -> p[androidx.datastore.preferences.core.booleanPreferencesKey(k)] = v
                    is Int -> p[androidx.datastore.preferences.core.intPreferencesKey(k)] = v
                    is Long -> p[androidx.datastore.preferences.core.longPreferencesKey(k)] = v
                    is Float -> p[androidx.datastore.preferences.core.floatPreferencesKey(k)] = v
                    is Double -> p[androidx.datastore.preferences.core.doublePreferencesKey(k)] = v
                    is String -> p[androidx.datastore.preferences.core.stringPreferencesKey(k)] = v
                    is Set<*> -> p[androidx.datastore.preferences.core.stringSetPreferencesKey(k)] = v as Set<String>
                }
            }
        }
        true
    } catch (e: java.io.IOException) {
        EventLog.note("Settings", "couldn't save: ${e.message}")
        false
    }

    /** Replaces all settings with [values] (a restored backup). */
    @Suppress("UNCHECKED_CAST")
    suspend fun importRaw(values: Map<String, Any>) {
        store.edit { p ->
            p.clear()
            for ((k, v) in values) {
                when (v) {
                    is Boolean -> p[androidx.datastore.preferences.core.booleanPreferencesKey(k)] = v
                    is Int -> p[androidx.datastore.preferences.core.intPreferencesKey(k)] = v
                    is Long -> p[androidx.datastore.preferences.core.longPreferencesKey(k)] = v
                    is Float -> p[androidx.datastore.preferences.core.floatPreferencesKey(k)] = v
                    is Double -> p[androidx.datastore.preferences.core.doublePreferencesKey(k)] = v
                    is String -> p[androidx.datastore.preferences.core.stringPreferencesKey(k)] = v
                    is Set<*> -> p[androidx.datastore.preferences.core.stringSetPreferencesKey(k)] = v as Set<String>
                }
            }
        }
    }

    /**
     * Owner (0.7.7): useful features most viewers never find in Settings are on by default. An earlier install saved them
     * as off with every other setting, so they are turned on there once; one the viewer turns off again stays off.
     */
    suspend fun turnOnNewDefaults() {
        store.edit { p ->
            if ((p[DEFAULTS_VERSION] ?: 0) >= 1) return@edit
            for (key in listOf(SEARCH_FAVORITES_FIRST, SHOW_CATCHUP, PLAIN_NAMES, LOOSE_GUIDE, SPORTS_BEST_QUALITY, HOME_WATCH_NEXT, FILM_SPEED, DOWNLOADS)) p[key] = true
            p[DEFAULTS_VERSION] = 1
        }
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        // A full device can't save (ENOSPC, crash report on an H96 box): the change is lost, not the app.
        try { edit(transform) } catch (e: java.io.IOException) { EventLog.note("Settings", "couldn't save: ${e.message}") }
    }

    private suspend fun edit(transform: (AppSettings) -> AppSettings) {
        store.edit { p -> write(p, transform(read(p))) }
    }

    private fun read(p: Preferences) = AppSettings(
        activePlaylistId = p[ACTIVE_PLAYLIST],
        bufferPreset = BufferPreset.fromStored(p[BUFFER]),
        preferSoftwareDecoder = p[SOFTWARE_DECODER] ?: false,
        tunneling = p[TUNNELING] ?: false,
        highestQuality = p[HIGHEST_QUALITY] ?: true,
        matchRefreshRate = p[MATCH_REFRESH] ?: false,
        defaultUserAgent = p[USER_AGENT],
        showChannelNumbers = p[SHOW_NUMBERS] ?: true,
        showClock = p[SHOW_CLOCK] ?: true,
        bannerTimeoutMs = p[BANNER_TIMEOUT] ?: 4_000,
        lastChannelKey = p[LAST_CHANNEL],
        lastChannelPlaylistId = p[LAST_CHANNEL_PLAYLIST],
        lastGroup = p[LAST_GROUP],
        startFullscreen = p[START_FULLSCREEN] ?: false,
        favoritesSort = p[FAVORITES_SORT]?.let { s -> ChannelSort.entries.firstOrNull { it.name == s } } ?: ChannelSort.MANUAL,
        numberFavorites = p[NUMBER_FAVORITES] ?: false,
        numberEachGroup = p[NUMBER_EACH_GROUP] ?: false,
        resumeOnPhone = p[RESUME_ON_PHONE] ?: false,
        confirmExit = p[CONFIRM_EXIT] ?: true,
        guideBackToVideo = p[GUIDE_BACK_TO_VIDEO] ?: false,
        upDownMode = p[UP_DOWN]?.let { runCatching { UpDownMode.valueOf(it) }.getOrNull() } ?: UpDownMode.UP_NEXT_DOWN_OPTIONS,
        leftRightZap = p[LEFT_RIGHT_ZAP] ?: false,
        invertChannelKeys = p[INVERT_CHANNEL_KEYS] ?: false,
        okOpensChannelList = p[OK_OPENS_LIST] ?: false,
        okShowsInfo = p[OK_SHOWS_INFO] ?: false,
        wrapLists = p[WRAP_LISTS] ?: true,
        mediaButtons = p[MEDIA_BUTTONS] ?: false,
        statusBarUpright = p[STATUS_BAR_UPRIGHT] ?: true,
        skipHiddenGroups = p[SKIP_HIDDEN_GROUPS] ?: false,
        oneNumberForRepeats = p[ONE_NUMBER_REPEATS] ?: false,
        autoNextEpisode = p[AUTO_NEXT_EPISODE] ?: true,
        tmdbKey = p[TMDB_KEY],
        omdbKey = p[OMDB_KEY],
        openSubtitlesKey = p[OPENSUBTITLES_KEY],
        openRouterKey = p[OPENROUTER_KEY],
        smartModel = p[SMART_MODEL_KEY],
        leftToArchive = p[LEFT_TO_ARCHIVE] ?: false,
        guideScreen = p[GUIDE_SCREEN] ?: true,
        preferredAudioLanguage = p[AUDIO_LANG],
        subtitlesForAll = p[SUBS_FOR_ALL] ?: false,
        preferredTextLanguage = p[TEXT_LANG],
        displayMode = p[DISPLAY_MODE]?.let { runCatching { DisplayMode.valueOf(it) }.getOrNull() } ?: DisplayMode.FIT,
        zoomPercent = p[ZOOM] ?: 100,
        autoStartOnBoot = p[AUTO_START] ?: false,
        epgPastDays = p[EPG_PAST_DAYS] ?: 1,
        updateOnStart = p[UPDATE_ON_START] ?: true,
        updateIntervalHours = p[UPDATE_INTERVAL] ?: 12,
        recentCount = p[RECENT_COUNT] ?: 50,
        recentDelaySec = p[RECENT_DELAY] ?: 5,
        listShowProgramme = p[LIST_SHOW_PROGRAMME] ?: true,
        listShowDescription = p[LIST_SHOW_DESCRIPTION] ?: true,
        programmesBesideList = p[PROGRAMMES_BESIDE_LIST] ?: true,
        guideHighlight = p[GUIDE_HIGHLIGHT]?.let { runCatching { GuideHighlight.valueOf(it) }.getOrNull() } ?: GuideHighlight.ON_AIR,
        panelTimeoutSec = p[PANEL_TIMEOUT]?.let { PanelTimeout.shown(it, BuildConfig.SEDATE) } ?: PanelTimeout.default(BuildConfig.SEDATE),
        channelDisplayModes = p[CHANNEL_DISPLAY].orEmpty().mapNotNull { entry ->
            val mode = runCatching { DisplayMode.valueOf(entry.substringBefore('=')) }.getOrNull() ?: return@mapNotNull null
            entry.substringAfter('=') to mode
        }.toMap(),
        channelSort = enumOr(p[CHANNEL_SORT], ChannelSort.PLAYLIST),
        playlistUpdate = enumOr(p[PLAYLIST_UPDATE], PlaylistUpdate.DAILY),
        openPlaylistOn = enumOr(p[OPEN_ON], OpenOn.ALL),
        guideOverlay = p[GUIDE_OVERLAY] ?: false,
        guideSmallPreview = p[GUIDE_SMALL_PREVIEW] ?: false,
        listPreview = p[LIST_PREVIEW] ?: false,
        stayOnList = p[STAY_ON_LIST] ?: false,
        autoplayDelaySec = p[AUTOPLAY] ?: 0,
        optionCards = p[OPTION_CARDS]?.split(',')?.filter { it.isNotBlank() }?.let { saved ->
            mergeCardOrder(saved, DEFAULT_OPTION_CARDS) // new cards appear where they sit by default
        } ?: DEFAULT_OPTION_CARDS,
        hiddenOptionCards = p[HIDDEN_CARDS] ?: emptySet(),
        barCards = p[BAR_CARDS]?.split(',')?.filter { it.isNotBlank() }?.let { mergeCardOrder(it, SEDATE_BAR_CARDS) } ?: SEDATE_BAR_CARDS,
        barAdvanced = p[BAR_ADVANCED] ?: SEDATE_BAR_ADVANCED,
        barHidden = p[BAR_HIDDEN] ?: SEDATE_BAR_HIDDEN,
        preferSurround = p[PREFER_SURROUND] ?: false,
        englishSubtitles = p[ENGLISH_SUBTITLES] ?: true,
        checkUpdates = p[CHECK_UPDATES] ?: true,
        testBuilds = p[TEST_BUILDS] ?: false,
        autoInstallUpdates = p[AUTO_INSTALL_UPDATES] ?: defaultAutoInstallUpdates(BuildConfig.SEDATE),
        pinHash = p[PIN_HASH],
        pinRecoveryHash = p[PIN_RECOVERY],
        lockedChannels = p[LOCKED_CHANNELS] ?: emptySet(),
        lockedGroups = p[LOCKED_GROUPS] ?: emptySet(),
        lockedProfiles = p[LOCKED_PROFILES] ?: emptySet(),
        seriesRecordings = p[SERIES_RECORDINGS] ?: emptySet(),
        catchupGuess = p[CATCHUP_GUESS] ?: false,
        lockSettings = p[LOCK_SETTINGS] ?: false,
        reminders = p[REMINDERS] ?: emptySet(),
        recordingFolder = p[RECORDING_FOLDER],
        lastUpdateCheck = p[LAST_UPDATE_CHECK] ?: 0L,
        syncMode = p[SYNC_MODE] ?: "off",
        syncAuto = p[SYNC_AUTO] ?: true,
        syncWebdavUrl = p[SYNC_WEBDAV_URL],
        syncWebdavUser = p[SYNC_WEBDAV_USER],
        syncWebdavPass = p[SYNC_WEBDAV_PASS],
        syncDriveClientId = p[SYNC_DRIVE_CLIENT_ID],
        syncDriveClientSecret = p[SYNC_DRIVE_CLIENT_SECRET],
        syncDriveRefresh = p[SYNC_DRIVE_REFRESH],
        syncFolder = p[SYNC_FOLDER],
        syncBases = p[SYNC_BASES],
        syncLastAt = p[SYNC_LAST_AT] ?: 0L,
        syncLastResult = p[SYNC_LAST_RESULT],
        skippedUpdate = p[SKIPPED_UPDATE],
        audioOffsetMs = p[AUDIO_OFFSET] ?: 0,
        pipOnHome = p[PIP_ON_HOME] ?: false,
        backgroundPlayback = p[BACKGROUND_PLAYBACK] ?: false,
        buttonActions = app.tiviate.ui.player.RemoteButtons.decode(p[BUTTON_ACTIONS].orEmpty()),
        buttonDoubleActions = app.tiviate.ui.player.RemoteButtons.decode(p[BUTTON_DOUBLE_ACTIONS].orEmpty()),
        buttonLongActions = app.tiviate.ui.player.RemoteButtons.decode(p[BUTTON_LONG_ACTIONS].orEmpty()),
        remoteAdvanced = p[REMOTE_ADVANCED] ?: false,
        loadingSpinner = p[LOADING_SPINNER] ?: true,
        recordingAllowed = p[RECORDING_ALLOWED] ?: true,
        recordEarlyMin = p[RECORD_EARLY] ?: 1,
        recordLateMin = p[RECORD_LATE] ?: 2,
        autoDeleteKeepLast = p[AUTO_DELETE_KEEP_LAST] ?: 0,
        autoDeleteKeepLastPerSeries = p[AUTO_DELETE_PER_SERIES] ?: emptySet(),
        autoDeleteAfterDays = p[AUTO_DELETE_DAYS] ?: 0,
        autoDeleteBelowFreeGb = p[AUTO_DELETE_FREE_GB] ?: 0,
        recordingsSort = p[RECORDINGS_SORT] ?: "NEWEST",
        filmSpeed = p[FILM_SPEED] ?: true,
        multiViewBig = p[MULTIVIEW_BIG] ?: false,
        multiViewTwo = p[MULTIVIEW_TWO] ?: false,
        multiViewLayout = p[MULTIVIEW_LAYOUT],
        downloads = p[DOWNLOADS] ?: true,
        liveRewind = p[LIVE_REWIND] ?: false,
        liveRewindMinutes = p[LIVE_REWIND_MIN] ?: 30,
        rewindChannels = (p[REWIND_CHANNELS] ?: 0).coerceIn(0, 3), // Sedate rewind-channels
        rewindKeepSec = p[REWIND_KEEP_SEC] ?: app.tiviate.player.RewindKeepPolicy.DEFAULT_KEEP_FOR_SECONDS,
        archiveSkipSec = p[ARCHIVE_SKIP] ?: 10,
        stillWatchingLiveHours = p[STILL_WATCHING_LIVE] ?: defaultStillWatchingLiveHours(BuildConfig.SEDATE),
        autoCrashReports = p[AUTO_CRASH_REPORTS] ?: false,
        profiles = p[PROFILES] ?: false,
        activeProfileId = p[ACTIVE_PROFILE],
        reminderLeadMinutes = p[REMINDER_LEAD] ?: 1,
        reminderAutoSwitch = p[REMINDER_AUTO_SWITCH] ?: false,
        guideFontSize = p[GUIDE_FONT_SIZE]?.let { n -> FontSize.entries.firstOrNull { it.name == n } },
        phoneGuideMinutes = p[PHONE_GUIDE_MINUTES] ?: 60,
        searchFavoritesFirst = p[SEARCH_FAVORITES_FIRST] ?: true,
        searchHistoryOn = p[SEARCH_HISTORY_ON] ?: true,
        recentSearches = p[RECENT_SEARCHES]?.split('')?.filter { it.isNotBlank() }.orEmpty(),
        preferSoftwareAudio = p[PREFER_SOFTWARE_AUDIO] ?: false,
        guideDescriptions = p[GUIDE_DESCRIPTIONS] ?: true,
        updateOnSwitch = p[UPDATE_ON_SWITCH] ?: false,
        favoritesOnly = p[FAVORITES_ONLY] ?: false,
        searchLibrary = p[SEARCH_LIBRARY] ?: true,
        unlockMinutes = p[UNLOCK_MINUTES] ?: 0,
        pinLockout = p[PIN_LOCKOUT] ?: true,
        udpProxy = p[UDP_PROXY],
        audioPassthrough = p[AUDIO_PASSTHROUGH] ?: true,
        stereoUpmix = p[STEREO_UPMIX] ?: false,
        guideLogosFirst = p[GUIDE_LOGOS_FIRST] ?: false,
        logoFolder = p[LOGO_FOLDER],
        programmeHistory = p[PROGRAMME_HISTORY]?.split('')?.filter { it.isNotBlank() }.orEmpty(),
        programmeHistoryOn = p[PROGRAMME_HISTORY_ON] ?: true,
        playInSettings = p[PLAY_IN_SETTINGS] ?: false,
        bigLogos = p[BIG_LOGOS] ?: false,
        pinTimeoutSec = p[PIN_TIMEOUT]?.let { if (it in 1 until 30) 30 else it } ?: 0,
        alwaysExternalPlayer = p[ALWAYS_EXTERNAL] ?: false,
        blackOnSwitch = p[BLACK_ON_SWITCH] ?: false,
        touchSideGestures = p[TOUCH_SIDE_GESTURES] ?: true, // on by default since 0.8.5 (reports #137 #139 #143)
        followTilt = p[FOLLOW_TILT] ?: false,
        videoTextureView = p[VIDEO_TEXTURE] ?: false,
        failoverToOtherPlaylists = p[FAILOVER] ?: true,
        failoverWithinPlaylist = p[FAILOVER_SIBLINGS] ?: true,
        repeatsAsSources = p[REPEATS_AS_SOURCES] ?: false,
        sportsScores = p[SPORTS_SCORES] ?: false,
        showSports = p[SHOW_SPORTS] ?: true,
        groupCounts = p[GROUP_COUNTS] ?: true,
        playlistSections = p[PLAYLIST_SECTIONS] ?: true,
        sportsLeagues = p[SPORTS_LEAGUES],
        sportsTeams = p[SPORTS_TEAMS] ?: emptySet(),
        sportsBestQuality = p[SPORTS_BEST_QUALITY] ?: true,
        sportsHideScores = enumOr(p[SPORTS_HIDE_SCORES], ScoreSpoilers.OFF),
        sportsPreview = p[SPORTS_PREVIEW] ?: false,
        sportsLiveOnly = p[SPORTS_LIVE_ONLY] ?: false,
        radarFavoritesOnly = p[RADAR_FAVORITES_ONLY] ?: false,
        goalAlerts = p[GOAL_ALERTS] ?: true,
        accent = enumOr(p[ACCENT], defaultAccent(BuildConfig.SEDATE)),
        backgroundTheme = enumOr(p[BACKGROUND], BackgroundTheme.DARK),
        uiStyle = enumOr(p[UI_STYLE], defaultUiStyle(BuildConfig.SEDATE)),
        fontSize = enumOr(p[FONT_SIZE], FontSize.MEDIUM),
        panelTransparency = p[TRANSPARENCY] ?: 0,
        clockSize = enumOr(p[CLOCK_SIZE], ClockSize.MEDIUM),
        clockShowDate = p[CLOCK_DATE] ?: false,
        showStreamBadges = p[STREAM_BADGES] ?: true,
        solidInfoBar = p[SOLID_INFO_BAR] ?: false,
        clockCorner = enumOr(p[CLOCK_CORNER], ClockCorner.OFF),
        logoStyle = enumOr(p[LOGO_STYLE], LogoStyle.ROUNDED),
        twoLineNames = p[TWO_LINE_NAMES] ?: false,
        twoLineTitles = p[TWO_LINE_TITLES] ?: false,
        genreColours = p[GENRE_COLOURS] ?: false,
        showPlaylistAndGroup = p[SHOW_PLAYLIST_GROUP] ?: false,
        showAllChannels = p[SHOW_ALL] ?: true,
        showFavoritesGroup = p[SHOW_FAVORITES] ?: true,
        showRecentGroup = p[SHOW_RECENT] ?: true,
        showCatchupGroup = p[SHOW_CATCHUP] ?: true,
        plainChannelNames = p[PLAIN_NAMES] ?: true,
        looseGuideMatch = p[LOOSE_GUIDE] ?: true,
        guideIdOnly = p[GUIDE_ID_ONLY] ?: false,
        homeWatchNext = p[HOME_WATCH_NEXT] ?: true,
        guideOffsets = p[GUIDE_OFFSETS] ?: emptySet(),
        animations = p[ANIMATIONS] ?: true,
        language = p[LANGUAGE],
        tvGuideMinutes = p[TV_GUIDE_MINUTES] ?: 120,
        recDrive = p[SYNC_REC_DRIVE] ?: false,
        recDriveRefresh = p[SYNC_REC_DRIVE_REFRESH],
        recDriveClient = p[SYNC_REC_DRIVE_CLIENT],
        recDriveKeepLocal = p[SYNC_REC_DRIVE_KEEP_LOCAL] ?: false,
        refreshRateMatch = RefreshRateMatch.fromStored(p[REFRESH_RATE_MATCH], p[MATCH_REFRESH]), // Sedate live-speed
        stallReconnect = StallReconnectWait.fromStored(p[STALL_RECONNECT]), // Sedate reddit-fixes
    )

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

    companion object {
        /** Every key declared below with the type it is stored as (Backup's codes), in order: the settings catalog reads it. */
        private val declared = LinkedHashMap<String, String>()
        private fun bool(name: String) = booleanPreferencesKey(name).also { declared[name] = "b" }
        private fun int(name: String) = intPreferencesKey(name).also { declared[name] = "i" }
        private fun long(name: String) = longPreferencesKey(name).also { declared[name] = "l" }
        private fun string(name: String) = stringPreferencesKey(name).also { declared[name] = "s" }
        private fun stringSet(name: String) = stringSetPreferencesKey(name).also { declared[name] = "ss" }

        /** Each setting key this app stores, by name, with its stored type ("b", "i", "l", "s", "ss"), in declaration order. */
        val keyTypes: Map<String, String> get() = declared

        /** Every setting as an untouched install stores it (AppSettings()), by key name; a setting with no value is absent. */
        fun defaultsRaw(): Map<String, Any> =
            androidx.datastore.preferences.core.mutablePreferencesOf().also { write(it, AppSettings()) }.asMap().mapKeys { it.key.name }

        /** Shared on the account (the household's), as opposed to kept per TV. */
        fun shared(key: String) = key in SHARED

        private fun <T> androidx.datastore.preferences.core.MutablePreferences.setOrRemoveKey(key: Preferences.Key<T>, value: T?) {
            if (value == null) remove(key) else this[key] = value
        }

        private fun write(p: androidx.datastore.preferences.core.MutablePreferences, next: AppSettings) {
            p.setOrRemoveKey(ACTIVE_PLAYLIST, next.activePlaylistId)
            p[BUFFER] = next.bufferPreset.name
            p[SOFTWARE_DECODER] = next.preferSoftwareDecoder
            p[TUNNELING] = next.tunneling
            p[HIGHEST_QUALITY] = next.highestQuality
            p[MATCH_REFRESH] = next.matchRefreshRate
            p.setOrRemoveKey(USER_AGENT, next.defaultUserAgent)
            p[SHOW_NUMBERS] = next.showChannelNumbers
            p[SHOW_CLOCK] = next.showClock
            p[BANNER_TIMEOUT] = next.bannerTimeoutMs
            p.setOrRemoveKey(LAST_CHANNEL, next.lastChannelKey)
            p.setOrRemoveKey(LAST_CHANNEL_PLAYLIST, next.lastChannelPlaylistId)
            p.setOrRemoveKey(LAST_GROUP, next.lastGroup)
            p[START_FULLSCREEN] = next.startFullscreen
            p[FAVORITES_SORT] = next.favoritesSort.name
            p[NUMBER_FAVORITES] = next.numberFavorites
            p[NUMBER_EACH_GROUP] = next.numberEachGroup
            p[RESUME_ON_PHONE] = next.resumeOnPhone
            p[CONFIRM_EXIT] = next.confirmExit
            p[GUIDE_BACK_TO_VIDEO] = next.guideBackToVideo
            p[UP_DOWN] = next.upDownMode.name
            p[LEFT_RIGHT_ZAP] = next.leftRightZap
            p[INVERT_CHANNEL_KEYS] = next.invertChannelKeys
            p[OK_OPENS_LIST] = next.okOpensChannelList
            p[OK_SHOWS_INFO] = next.okShowsInfo
            p[WRAP_LISTS] = next.wrapLists
            p[MEDIA_BUTTONS] = next.mediaButtons
            p[STATUS_BAR_UPRIGHT] = next.statusBarUpright
            p[SKIP_HIDDEN_GROUPS] = next.skipHiddenGroups
            p[ONE_NUMBER_REPEATS] = next.oneNumberForRepeats
            p[AUTO_NEXT_EPISODE] = next.autoNextEpisode
            p.setOrRemoveKey(TMDB_KEY, next.tmdbKey)
            p.setOrRemoveKey(OMDB_KEY, next.omdbKey)
            p.setOrRemoveKey(OPENSUBTITLES_KEY, next.openSubtitlesKey)
            p.setOrRemoveKey(OPENROUTER_KEY, next.openRouterKey)
            p.setOrRemoveKey(SMART_MODEL_KEY, next.smartModel)
            p[LEFT_TO_ARCHIVE] = next.leftToArchive
            p[GUIDE_SCREEN] = next.guideScreen
            p.setOrRemoveKey(AUDIO_LANG, next.preferredAudioLanguage)
            p[SUBS_FOR_ALL] = next.subtitlesForAll
            p.setOrRemoveKey(TEXT_LANG, next.preferredTextLanguage)
            p[DISPLAY_MODE] = next.displayMode.name
            p[ZOOM] = next.zoomPercent
            p[AUTO_START] = next.autoStartOnBoot
            p[EPG_PAST_DAYS] = next.epgPastDays
            p[UPDATE_ON_START] = next.updateOnStart
            p[UPDATE_INTERVAL] = next.updateIntervalHours
            p[RECENT_COUNT] = next.recentCount
            p[RECENT_DELAY] = next.recentDelaySec
            p[LIST_SHOW_PROGRAMME] = next.listShowProgramme
            p[LIST_SHOW_DESCRIPTION] = next.listShowDescription
            p[PROGRAMMES_BESIDE_LIST] = next.programmesBesideList
            p[GUIDE_HIGHLIGHT] = next.guideHighlight.name
            p[PANEL_TIMEOUT] = next.panelTimeoutSec
            p[CHANNEL_DISPLAY] = next.channelDisplayModes.map { (k, v) -> "${v.name}=$k" }.toSet()
            p[CHANNEL_SORT] = next.channelSort.name
            p[PLAYLIST_UPDATE] = next.playlistUpdate.name
            p[OPEN_ON] = next.openPlaylistOn.name
            p[GUIDE_OVERLAY] = next.guideOverlay
            p[GUIDE_SMALL_PREVIEW] = next.guideSmallPreview
            p[LIST_PREVIEW] = next.listPreview
            p[STAY_ON_LIST] = next.stayOnList
            p[AUTOPLAY] = next.autoplayDelaySec
            p[OPTION_CARDS] = next.optionCards.joinToString(",")
            p[HIDDEN_CARDS] = next.hiddenOptionCards
            p[BAR_CARDS] = next.barCards.joinToString(",")
            p[BAR_ADVANCED] = next.barAdvanced
            p[BAR_HIDDEN] = next.barHidden
            p[PREFER_SURROUND] = next.preferSurround
            p[ENGLISH_SUBTITLES] = next.englishSubtitles
            p[CHECK_UPDATES] = next.checkUpdates
            p[TEST_BUILDS] = next.testBuilds
            p[AUTO_INSTALL_UPDATES] = next.autoInstallUpdates
            p.setOrRemoveKey(PIN_HASH, next.pinHash)
            p.setOrRemoveKey(PIN_RECOVERY, next.pinRecoveryHash)
            p[LOCKED_CHANNELS] = next.lockedChannels
            p[LOCKED_GROUPS] = next.lockedGroups
            p[LOCKED_PROFILES] = next.lockedProfiles
            p[SERIES_RECORDINGS] = next.seriesRecordings
            p[CATCHUP_GUESS] = next.catchupGuess
            p[LOCK_SETTINGS] = next.lockSettings
            p[REMINDERS] = next.reminders
            p.setOrRemoveKey(RECORDING_FOLDER, next.recordingFolder)
            p[LAST_UPDATE_CHECK] = next.lastUpdateCheck
            p[SYNC_MODE] = next.syncMode
            p[SYNC_AUTO] = next.syncAuto
            p.setOrRemoveKey(SYNC_WEBDAV_URL, next.syncWebdavUrl)
            p.setOrRemoveKey(SYNC_WEBDAV_USER, next.syncWebdavUser)
            p.setOrRemoveKey(SYNC_WEBDAV_PASS, next.syncWebdavPass)
            p.setOrRemoveKey(SYNC_DRIVE_CLIENT_ID, next.syncDriveClientId)
            p.setOrRemoveKey(SYNC_DRIVE_CLIENT_SECRET, next.syncDriveClientSecret)
            p.setOrRemoveKey(SYNC_DRIVE_REFRESH, next.syncDriveRefresh)
            p.setOrRemoveKey(SYNC_FOLDER, next.syncFolder)
            p.setOrRemoveKey(SYNC_BASES, next.syncBases)
            p[SYNC_LAST_AT] = next.syncLastAt
            p.setOrRemoveKey(SYNC_LAST_RESULT, next.syncLastResult)
            p.setOrRemoveKey(SKIPPED_UPDATE, next.skippedUpdate)
            p[AUDIO_OFFSET] = next.audioOffsetMs
            p[PIP_ON_HOME] = next.pipOnHome
            p[BACKGROUND_PLAYBACK] = next.backgroundPlayback
            p[BUTTON_ACTIONS] = app.tiviate.ui.player.RemoteButtons.encode(next.buttonActions)
            p[BUTTON_DOUBLE_ACTIONS] = app.tiviate.ui.player.RemoteButtons.encode(next.buttonDoubleActions)
            p[BUTTON_LONG_ACTIONS] = app.tiviate.ui.player.RemoteButtons.encode(next.buttonLongActions)
            p[REMOTE_ADVANCED] = next.remoteAdvanced
            p[LOADING_SPINNER] = next.loadingSpinner
            p[RECORDING_ALLOWED] = next.recordingAllowed
            p[RECORD_EARLY] = next.recordEarlyMin
            p[RECORD_LATE] = next.recordLateMin
            p[AUTO_DELETE_KEEP_LAST] = next.autoDeleteKeepLast
            p[AUTO_DELETE_PER_SERIES] = next.autoDeleteKeepLastPerSeries
            p[AUTO_DELETE_DAYS] = next.autoDeleteAfterDays
            p[AUTO_DELETE_FREE_GB] = next.autoDeleteBelowFreeGb
            p[RECORDINGS_SORT] = next.recordingsSort
            p[FILM_SPEED] = next.filmSpeed
            p[MULTIVIEW_BIG] = next.multiViewBig
            p[MULTIVIEW_TWO] = next.multiViewTwo
            p.setOrRemoveKey(MULTIVIEW_LAYOUT, next.multiViewLayout)
            p[DOWNLOADS] = next.downloads
            p[LIVE_REWIND] = next.liveRewind
            p[LIVE_REWIND_MIN] = next.liveRewindMinutes
            p[REWIND_CHANNELS] = next.rewindChannels // Sedate rewind-channels
            p[REWIND_KEEP_SEC] = next.rewindKeepSec
            p[ARCHIVE_SKIP] = next.archiveSkipSec
            p[STILL_WATCHING_LIVE] = next.stillWatchingLiveHours
            p[AUTO_CRASH_REPORTS] = next.autoCrashReports
            p[PROFILES] = next.profiles
            p.setOrRemoveKey(ACTIVE_PROFILE, next.activeProfileId)
            p[REMINDER_LEAD] = next.reminderLeadMinutes
            p[REMINDER_AUTO_SWITCH] = next.reminderAutoSwitch
            p.setOrRemoveKey(GUIDE_FONT_SIZE, next.guideFontSize?.name)
            p[PHONE_GUIDE_MINUTES] = next.phoneGuideMinutes
            p[SEARCH_FAVORITES_FIRST] = next.searchFavoritesFirst
            p[SEARCH_HISTORY_ON] = next.searchHistoryOn
            p[RECENT_SEARCHES] = next.recentSearches.joinToString("")
            p[PREFER_SOFTWARE_AUDIO] = next.preferSoftwareAudio
            p[GUIDE_DESCRIPTIONS] = next.guideDescriptions
            p[UPDATE_ON_SWITCH] = next.updateOnSwitch
            p[FAVORITES_ONLY] = next.favoritesOnly
            p[SEARCH_LIBRARY] = next.searchLibrary
            p[UNLOCK_MINUTES] = next.unlockMinutes
            p[PIN_LOCKOUT] = next.pinLockout
            p.setOrRemoveKey(UDP_PROXY, next.udpProxy)
            p[AUDIO_PASSTHROUGH] = next.audioPassthrough
            p[STEREO_UPMIX] = next.stereoUpmix
            p[GUIDE_LOGOS_FIRST] = next.guideLogosFirst
            p.setOrRemoveKey(LOGO_FOLDER, next.logoFolder)
            p[PROGRAMME_HISTORY] = next.programmeHistory.joinToString("")
            p[PROGRAMME_HISTORY_ON] = next.programmeHistoryOn
            p[PLAY_IN_SETTINGS] = next.playInSettings
            p[BIG_LOGOS] = next.bigLogos
            p[PIN_TIMEOUT] = next.pinTimeoutSec
            p[ALWAYS_EXTERNAL] = next.alwaysExternalPlayer
            p[BLACK_ON_SWITCH] = next.blackOnSwitch
            p[TOUCH_SIDE_GESTURES] = next.touchSideGestures
            p[FOLLOW_TILT] = next.followTilt
            p[VIDEO_TEXTURE] = next.videoTextureView
            p[REPEATS_AS_SOURCES] = next.repeatsAsSources
            p[FAILOVER] = next.failoverToOtherPlaylists
            p[FAILOVER_SIBLINGS] = next.failoverWithinPlaylist
            p[SPORTS_SCORES] = next.sportsScores
            p[SHOW_SPORTS] = next.showSports
            p[GROUP_COUNTS] = next.groupCounts
            p[PLAYLIST_SECTIONS] = next.playlistSections
            p.setOrRemoveKey(SPORTS_LEAGUES, next.sportsLeagues)
            p[SPORTS_TEAMS] = next.sportsTeams
            p[SPORTS_BEST_QUALITY] = next.sportsBestQuality
            p[SPORTS_HIDE_SCORES] = next.sportsHideScores.name
            p[SPORTS_PREVIEW] = next.sportsPreview
            p[SPORTS_LIVE_ONLY] = next.sportsLiveOnly
            p[RADAR_FAVORITES_ONLY] = next.radarFavoritesOnly
            p[GOAL_ALERTS] = next.goalAlerts
            p[ACCENT] = next.accent.name
            p[BACKGROUND] = next.backgroundTheme.name
            p[UI_STYLE] = next.uiStyle.name
            p[FONT_SIZE] = next.fontSize.name
            p[TRANSPARENCY] = next.panelTransparency
            p[CLOCK_SIZE] = next.clockSize.name
            p[CLOCK_DATE] = next.clockShowDate
            p[STREAM_BADGES] = next.showStreamBadges
            p[SOLID_INFO_BAR] = next.solidInfoBar
            p[CLOCK_CORNER] = next.clockCorner.name
            p[LOGO_STYLE] = next.logoStyle.name
            p[TWO_LINE_NAMES] = next.twoLineNames
            p[TWO_LINE_TITLES] = next.twoLineTitles
            p[GENRE_COLOURS] = next.genreColours
            p[SHOW_PLAYLIST_GROUP] = next.showPlaylistAndGroup
            p[SHOW_ALL] = next.showAllChannels
            p[SHOW_FAVORITES] = next.showFavoritesGroup
            p[SHOW_RECENT] = next.showRecentGroup
            p[SHOW_CATCHUP] = next.showCatchupGroup
            p[PLAIN_NAMES] = next.plainChannelNames
            p[LOOSE_GUIDE] = next.looseGuideMatch
            p[GUIDE_ID_ONLY] = next.guideIdOnly
            p[HOME_WATCH_NEXT] = next.homeWatchNext
            p[GUIDE_OFFSETS] = next.guideOffsets
            p[ANIMATIONS] = next.animations
            p.setOrRemoveKey(LANGUAGE, next.language)
            p[TV_GUIDE_MINUTES] = next.tvGuideMinutes
            p[SYNC_REC_DRIVE] = next.recDrive
            p.setOrRemoveKey(SYNC_REC_DRIVE_REFRESH, next.recDriveRefresh)
            p.setOrRemoveKey(SYNC_REC_DRIVE_CLIENT, next.recDriveClient)
            p[SYNC_REC_DRIVE_KEEP_LOCAL] = next.recDriveKeepLocal
            p[REFRESH_RATE_MATCH] = next.refreshRateMatch.name // Sedate live-speed
            p[STALL_RECONNECT] = next.stallReconnect.name // Sedate reddit-fixes
        }

        private val ACTIVE_PLAYLIST =long("active_playlist")
        private val BUFFER = string("buffer_preset")
        private val SOFTWARE_DECODER = bool("prefer_software_decoder")
        private val TUNNELING = bool("tunneling")
        private val HIGHEST_QUALITY = bool("highest_quality")
        private val MATCH_REFRESH = bool("match_refresh_rate")
        private val USER_AGENT = string("default_user_agent")
        private val SHOW_NUMBERS = bool("show_channel_numbers")
        private val SHOW_CLOCK = bool("show_clock")
        private val BANNER_TIMEOUT = int("banner_timeout_ms")
        private val LAST_CHANNEL = string("last_channel_key")
        private val LAST_CHANNEL_PLAYLIST = long("last_channel_playlist")
        private val LAST_GROUP = string("last_group")
        private val START_FULLSCREEN = bool("start_fullscreen")
        private val FAVORITES_SORT = string("favorites_sort")
        private val NUMBER_FAVORITES = bool("number_favorites")
        private val NUMBER_EACH_GROUP = bool("number_each_group")
        private val RESUME_ON_PHONE = bool("resume_on_phone")
        private val CONFIRM_EXIT = bool("confirm_exit")
        private val GUIDE_BACK_TO_VIDEO = bool("guide_back_to_video")
        private val UP_DOWN = string("up_down_mode")
        private val LEFT_RIGHT_ZAP = bool("left_right_zap")
        private val INVERT_CHANNEL_KEYS = bool("invert_channel_keys")
        private val OK_OPENS_LIST = bool("ok_opens_channel_list")
        private val OK_SHOWS_INFO = bool("ok_shows_info")
        private val WRAP_LISTS = bool("wrap_lists")
        private val MEDIA_BUTTONS = bool("media_buttons")
        private val STATUS_BAR_UPRIGHT = bool("status_bar_upright")
        private val SKIP_HIDDEN_GROUPS = bool("skip_hidden_groups")
        private val ONE_NUMBER_REPEATS = bool("one_number_for_repeats")
        private val AUTO_NEXT_EPISODE = bool("auto_next_episode")
        private val TMDB_KEY = string("tmdb_key")
        private val OMDB_KEY = string("omdb_key")
        private val OPENSUBTITLES_KEY = string("opensubtitles_key")
        private val OPENROUTER_KEY = string("openrouter_key")
        private val SMART_MODEL_KEY = string("smart_model")
        private val LEFT_TO_ARCHIVE = bool("left_to_archive")
        private val GUIDE_SCREEN = bool("guide_screen")
        private val AUDIO_LANG = string("preferred_audio_language")
        private val SUBS_FOR_ALL = bool("subtitles_for_all")
        private val TEXT_LANG = string("preferred_text_language")
        private val DISPLAY_MODE = string("display_mode")
        private val ZOOM = int("zoom_percent")
        private val AUTO_START = bool("auto_start_on_boot")
        private val EPG_PAST_DAYS = int("epg_past_days")
        private val UPDATE_ON_START = bool("update_on_start")
        private val UPDATE_INTERVAL = int("update_interval_hours")
        private val RECENT_COUNT = int("recent_count")
        private val RECENT_DELAY = int("recent_delay_sec")
        private val LIST_SHOW_PROGRAMME = bool("list_show_programme")
        private val LIST_SHOW_DESCRIPTION = bool("list_show_description")
        private val PROGRAMMES_BESIDE_LIST = bool("programmes_beside_list")
        private val GUIDE_HIGHLIGHT = string("guide_highlight")
        private val PANEL_TIMEOUT = int("panel_timeout_sec")
        private val CHANNEL_DISPLAY = stringSet("channel_display_modes")
        private val CHANNEL_SORT = string("channel_sort")
        private val PLAYLIST_UPDATE = string("playlist_update")
        private val OPEN_ON = string("open_playlist_on")
        private val GUIDE_OVERLAY = bool("guide_overlay")
        private val GUIDE_SMALL_PREVIEW = bool("guide_small_preview")
        private val LIST_PREVIEW = bool("list_preview")
        private val STAY_ON_LIST = bool("stay_on_list")
        private val AUTOPLAY = int("autoplay_delay_sec")
        private val OPTION_CARDS = string("option_cards")
        private val HIDDEN_CARDS = stringSet("hidden_option_cards")
        private val BAR_CARDS = string("bar_cards")
        private val BAR_ADVANCED = stringSet("bar_advanced")
        private val BAR_HIDDEN = stringSet("bar_hidden")
        private val PREFER_SURROUND = bool("prefer_surround")
        private val ENGLISH_SUBTITLES = bool("english_subtitles")
        private val CHECK_UPDATES = bool("check_updates")
        private val TEST_BUILDS = bool("test_builds")
        private val PIN_HASH = string("parental_pin_hash")
        private val PIN_RECOVERY = string("parental_recovery_hash")
        private val LOCKED_CHANNELS = stringSet("locked_channels")
        private val LOCKED_GROUPS = stringSet("locked_groups")
        private val LOCKED_PROFILES = stringSet("locked_profiles")
        private val SERIES_RECORDINGS = stringSet("series_recordings")
        private val CATCHUP_GUESS = bool("catchup_guess")
        private val LOCK_SETTINGS = bool("lock_settings")
        private val REMINDERS = stringSet("reminders")
        private val RECORDING_FOLDER = string("recording_folder")
        private val LAST_UPDATE_CHECK = long("last_update_check")
        private val SYNC_MODE = string("sync_mode")
        private val SYNC_AUTO = bool("sync_auto")
        private val SYNC_WEBDAV_URL = string("sync_webdav_url")
        private val SYNC_WEBDAV_USER = string("sync_webdav_user")
        private val SYNC_WEBDAV_PASS = string("sync_webdav_pass")
        private val SYNC_DRIVE_CLIENT_ID = string("sync_drive_client_id")
        private val SYNC_DRIVE_CLIENT_SECRET = string("sync_drive_client_secret")
        private val SYNC_DRIVE_REFRESH = string("sync_drive_refresh")
        private val SYNC_FOLDER = string("sync_folder")
        private val SYNC_BASES = string("sync_bases")
        private val SYNC_LAST_AT = long("sync_last_at")
        private val SYNC_LAST_RESULT = string("sync_last_result")
        /** Settings this device keeps to itself: never in a backup or a synced setup. */
        fun deviceOnly(key: String) = key.startsWith("sync_") || key == "last_update_check"
        /**
         * Also left out of a synced setup and of the account (a backup keeps them). An allow-list: only the settings in
         * [SHARED] travel, so a setting added later stays on each TV until someone decides it should be shared.
         */
        fun syncLocal(key: String) = deviceOnly(key) || key !in SHARED

        /** Settings the TVs of a household share: how lists, the guide and the player behave, the look, the parental lock. */
        private val SHARED = setOf(
            "default_user_agent", "show_channel_numbers", "show_clock", "banner_timeout_ms", "start_fullscreen",
            "favorites_sort", "number_favorites", "number_each_group", "confirm_exit", "guide_back_to_video",
            "wrap_lists", "skip_hidden_groups", "one_number_for_repeats", "auto_next_episode", "tmdb_key", "omdb_key",
            "opensubtitles_key", "openrouter_key", "smart_model", "left_to_archive", "guide_screen", "preferred_audio_language", "subtitles_for_all",
            "preferred_text_language", "update_on_start", "update_interval_hours", "recent_count", "recent_delay_sec",
            "list_show_programme", "list_show_description", "programmes_beside_list", "guide_highlight",
            "panel_timeout_sec", "channel_display_modes", "channel_sort", "playlist_update", "open_playlist_on",
            "guide_overlay", "guide_small_preview", "list_preview", "stay_on_list", "autoplay_delay_sec",
            "option_cards", "hidden_option_cards", "bar_cards", "bar_advanced", "bar_hidden", "english_subtitles", "parental_pin_hash", "parental_recovery_hash",
            "locked_channels", "locked_groups", "locked_profiles", "catchup_guess", "lock_settings", "reminders",
            "archive_skip_sec", "still_watching_live_hours", "profiles", "reminder_lead_minutes",
            "reminder_auto_switch", "search_favorites_first", "search_history_on", "guide_descriptions",
            "update_on_switch", "favorites_only", "search_library", "unlock_minutes", "pin_lockout",
            "guide_logos_first", "programme_history_on", "play_in_settings", "pin_timeout_sec", "show_sports",
            "group_counts", "playlist_sections", "failover_to_other_playlists", "failover_within_playlist",
            "repeats_as_sources", "sports_scores", "sports_leagues", "sports_teams", "sports_best_quality",
            "sports_hide_scores", "sports_preview", "sports_live_only", "radar_favorites_only", "goal_alerts",
            "accent", "background_theme", "ui_style", "panel_transparency", "clock_show_date", "show_stream_badges",
            "solid_info_bar", "clock_corner", "logo_style", "two_line_names", "two_line_titles", "genre_colours",
            "show_playlist_and_group", "show_all_channels", "show_favorites_group", "show_recent_group",
            "show_catchup_group", "plain_channel_names", "loose_guide_match", "guide_id_only", "home_watch_next",
            "language",
            // Moved from per-TV (Sedate TV, December 2026): how the remote's keys behave, sizes and motion are preferences.
            "up_down_mode", "left_right_zap", "ok_opens_channel_list", "ok_shows_info", "invert_channel_keys", "font_size",
            "guide_font_size", "clock_size", "big_logos", "animations", "loading_spinner", "live_rewind", "live_rewind_minutes",
            "epg_past_days", "tv_guide_minutes", "auto_start_on_boot",
        )

        /**
         * Settings each TV keeps to itself, and why (not used by [syncLocal], which goes by [SHARED]; kept so a review
         * sees every setting on one side or the other). When it was not clear whether a setting depends on the box, it
         * is here: a shared setting copied onto the wrong hardware is worse than one set twice. On a Sedate TV account
         * these still go to the account, in this box's own document (data/account/BoxSettings.kt), except the ones
         * BoxSettings never stores.
         */
        @Suppress("unused")
        private val SYNC_LOCAL = setOf(
            // Where this TV is: its last channel, group and playlist, the profile watching here, the recent searches.
            "last_channel_key", "last_channel_playlist", "last_group", "active_playlist", "active_profile",
            "recent_searches", "programme_history",
            // Folders on this TV's own storage.
            "recording_folder", "logo_folder",
            // This install's upgrade and update state, and whether it sends its own crash reports.
            "defaults_version", "skipped_update", "check_updates", "test_builds", "auto_crash_reports",
            // Picture and decoding: they depend on the box's chip, its HDMI link and the screen it drives.
            "buffer_preset", "prefer_software_decoder", "tunneling", "highest_quality", "match_refresh_rate", "refresh_rate_match", "display_mode",
            "zoom_percent", "video_texture_view", "film_speed", "black_on_switch", "multiview_big",
            "multiview_two", "multiview_layout", "rewind_channels", "rewind_keep_sec", "stall_reconnect",
            // Sound: the amplifier or soundbar on this TV and its delay.
            "audio_offset_ms", "prefer_surround", "audio_passthrough", "stereo_upmix", "prefer_software_audio",
            // The remote in this room: button maps and how the keys behave.
            "button_actions", "button_actions_double", "button_actions_long", "remote_advanced", "media_buttons",
            // A phone or tablet is held, not watched across a room.
            "resume_on_phone", "status_bar_upright", "touch_side_gestures", "follow_tilt", "phone_guide_minutes",
            // What this system allows: picture in picture, playing in the background, starting with the box, other players.
            "pip_on_home", "background_playback", "always_external_player",
            // This install's own updates.
            "auto_install_updates",
            // Recording stays on the TV that records: two TVs must never record the same series from a shared rule.
            "recording_allowed", "record_early_min", "record_late_min", "series_recordings", "downloads",
            // What this TV's recordings storage keeps, and how its Recordings list is ordered.
            "auto_delete_keep_last", "auto_delete_keep_last_per_series", "auto_delete_after_days", "auto_delete_below_free_gb",
            "recordings_sort",
            // A proxy on this TV's network, and guide time offsets that name this TV's own guide source numbers.
            "udp_proxy", "guide_channel_offsets",
        )
        private val SKIPPED_UPDATE = string("skipped_update")
        private val AUDIO_OFFSET = int("audio_offset_ms")
        private val PIP_ON_HOME = bool("pip_on_home")
        private val BACKGROUND_PLAYBACK = bool("background_playback")
        private val BUTTON_ACTIONS = stringSet("button_actions")
        private val BUTTON_DOUBLE_ACTIONS = stringSet("button_actions_double")
        private val BUTTON_LONG_ACTIONS = stringSet("button_actions_long")
        private val REMOTE_ADVANCED = bool("remote_advanced")
        private val LOADING_SPINNER = bool("loading_spinner")
        private val RECORDING_ALLOWED = bool("recording_allowed")
        private val RECORD_EARLY = int("record_early_min")
        private val RECORD_LATE = int("record_late_min")
        private val FILM_SPEED = bool("film_speed")
        private val MULTIVIEW_BIG = bool("multiview_big")
        private val MULTIVIEW_TWO = bool("multiview_two")
        private val DOWNLOADS = bool("downloads")
        private val DEFAULTS_VERSION = int("defaults_version")
        private val LIVE_REWIND = bool("live_rewind")
        private val LIVE_REWIND_MIN = int("live_rewind_minutes")
        private val ARCHIVE_SKIP = int("archive_skip_sec")
        private val STILL_WATCHING_LIVE = int("still_watching_live_hours")
        private val AUTO_CRASH_REPORTS = bool("auto_crash_reports")
        private val PROFILES = bool("profiles")
        private val ACTIVE_PROFILE = long("active_profile")
        private val REMINDER_LEAD = int("reminder_lead_minutes")
        private val REMINDER_AUTO_SWITCH = bool("reminder_auto_switch")
        private val GUIDE_FONT_SIZE = string("guide_font_size")
        private val PHONE_GUIDE_MINUTES = int("phone_guide_minutes")
        private val SEARCH_FAVORITES_FIRST = bool("search_favorites_first")
        private val SEARCH_HISTORY_ON = bool("search_history_on")
        private val RECENT_SEARCHES = string("recent_searches")
        private val PREFER_SOFTWARE_AUDIO = bool("prefer_software_audio")
        private val GUIDE_DESCRIPTIONS = bool("guide_descriptions")
        private val UPDATE_ON_SWITCH = bool("update_on_switch")
        private val FAVORITES_ONLY = bool("favorites_only")
        private val SEARCH_LIBRARY = bool("search_library")
        private val UNLOCK_MINUTES = int("unlock_minutes")
        private val PIN_LOCKOUT = bool("pin_lockout")
        private val UDP_PROXY = string("udp_proxy")
        private val AUDIO_PASSTHROUGH = bool("audio_passthrough")
        private val STEREO_UPMIX = bool("stereo_upmix")
        private val GUIDE_LOGOS_FIRST = bool("guide_logos_first")
        private val LOGO_FOLDER = string("logo_folder")
        private val PROGRAMME_HISTORY = string("programme_history")
        private val PROGRAMME_HISTORY_ON = bool("programme_history_on")
        private val PLAY_IN_SETTINGS = bool("play_in_settings")
        private val BIG_LOGOS = bool("big_logos")
        private val PIN_TIMEOUT = int("pin_timeout_sec")
        private val ALWAYS_EXTERNAL = bool("always_external_player")
        private val BLACK_ON_SWITCH = bool("black_on_switch")
        private val TOUCH_SIDE_GESTURES = bool("touch_side_gestures")
        private val FOLLOW_TILT = bool("follow_tilt")
        private val SHOW_SPORTS = bool("show_sports")
        private val GROUP_COUNTS = bool("group_counts")
        private val PLAYLIST_SECTIONS = bool("playlist_sections")
        private val VIDEO_TEXTURE = bool("video_texture_view")
        private val FAILOVER = bool("failover_to_other_playlists")
        private val FAILOVER_SIBLINGS = bool("failover_within_playlist")
        private val REPEATS_AS_SOURCES = bool("repeats_as_sources")
        private val SPORTS_SCORES = bool("sports_scores")
        private val SPORTS_LEAGUES = stringSet("sports_leagues")
        private val SPORTS_TEAMS = stringSet("sports_teams")
        private val SPORTS_BEST_QUALITY = bool("sports_best_quality")
        private val SPORTS_HIDE_SCORES = string("sports_hide_scores")
        private val SPORTS_PREVIEW = bool("sports_preview")
        private val SPORTS_LIVE_ONLY = bool("sports_live_only")
        private val RADAR_FAVORITES_ONLY = bool("radar_favorites_only")
        private val GOAL_ALERTS = bool("goal_alerts")
        private val ACCENT = string("accent")
        private val BACKGROUND = string("background_theme")
        private val UI_STYLE = string("ui_style")
        private val FONT_SIZE = string("font_size")
        private val TRANSPARENCY = int("panel_transparency")
        private val CLOCK_SIZE = string("clock_size")
        private val CLOCK_DATE = bool("clock_show_date")
        private val STREAM_BADGES = bool("show_stream_badges")
        private val SOLID_INFO_BAR = bool("solid_info_bar")
        private val CLOCK_CORNER = string("clock_corner")
        private val LOGO_STYLE = string("logo_style")
        private val TWO_LINE_NAMES = bool("two_line_names")
        private val TWO_LINE_TITLES = bool("two_line_titles")
        private val GENRE_COLOURS = bool("genre_colours")
        private val SHOW_PLAYLIST_GROUP = bool("show_playlist_and_group")
        private val SHOW_ALL = bool("show_all_channels")
        private val SHOW_FAVORITES = bool("show_favorites_group")
        private val SHOW_RECENT = bool("show_recent_group")
        private val SHOW_CATCHUP = bool("show_catchup_group")
        private val PLAIN_NAMES = bool("plain_channel_names")
        private val LOOSE_GUIDE = bool("loose_guide_match")
        private val GUIDE_ID_ONLY = bool("guide_id_only")
        private val HOME_WATCH_NEXT = bool("home_watch_next")
        private val GUIDE_OFFSETS = stringSet("guide_channel_offsets")
        private val ANIMATIONS = bool("animations")
        private val LANGUAGE = string("language")
        private val TV_GUIDE_MINUTES = int("tv_guide_minutes")
        private val MULTIVIEW_LAYOUT = string("multiview_layout")
        // Sedate TV: automatic deletion and the Recordings order.
        private val AUTO_DELETE_KEEP_LAST = int("auto_delete_keep_last")
        private val AUTO_DELETE_PER_SERIES = stringSet("auto_delete_keep_last_per_series")
        private val AUTO_DELETE_DAYS = int("auto_delete_after_days")
        private val AUTO_DELETE_FREE_GB = int("auto_delete_below_free_gb")
        private val RECORDINGS_SORT = string("recordings_sort")
        private val AUTO_INSTALL_UPDATES = bool("auto_install_updates")
        private val REWIND_CHANNELS = int("rewind_channels") // Sedate rewind-channels
        private val REWIND_KEEP_SEC = int("rewind_keep_sec")
        // Google Drive recordings: "sync_" keys stay on this device (never in a backup or a synced setup).
        private val SYNC_REC_DRIVE = bool("sync_rec_drive")
        private val SYNC_REC_DRIVE_REFRESH = string("sync_rec_drive_refresh")
        private val SYNC_REC_DRIVE_CLIENT = string("sync_rec_drive_client")
        private val SYNC_REC_DRIVE_KEEP_LOCAL = bool("sync_rec_drive_keep_local")
        // Sedate live-speed: kept on each box (not in SHARED): the screen and its HDMI link decide it.
        private val REFRESH_RATE_MATCH = string("refresh_rate_match")
        // Sedate reddit-fixes: kept on each box (not in SHARED), like the buffer size: it follows this box's network and line.
        private val STALL_RECONNECT = string("stall_reconnect")

        fun create(context: Context): SettingsStore = forFile(context.preferencesDataStoreFile("settings"))

        fun forFile(file: File): SettingsStore = SettingsStore(PreferenceDataStoreFactory.create(corruptionHandler = startFresh, produceFile = { file }))

        /**
         * A settings file cut off by a kill mid-write or a flash error can't be read: without this every read threw and
         * Tiviate closed on every start until its data was cleared. The settings start again from the defaults (they were
         * lost either way); playlists, favourites and the rest live in the database and stay.
         */
        private val startFresh = ReplaceFileCorruptionHandler<Preferences> {
            EventLog.note("Settings", "the settings file was damaged: starting from the defaults")
            emptyPreferences()
        }
    }
}

/** The viewer's card order, with cards added in an update slotted in at their default position. */
fun mergeCardOrder(saved: List<String>, defaults: List<String>): List<String> {
    val out = saved.filter { it in defaults }.toMutableList()
    defaults.forEachIndexed { i, card -> if (card !in out) out.add(i.coerceAtMost(out.size), card) }
    return out
}

/** Sedate TV (-Psedate) starts in the Minimalist look with the amber accent; every other build keeps Classic and Cyan. */
internal fun defaultUiStyle(sedate: Boolean): UiStyle = if (sedate) UiStyle.MINIMALIST else UiStyle.CLASSIC
internal fun defaultAccent(sedate: Boolean): AccentColor = if (sedate) AccentColor.AMBER else AccentColor.CYAN

/** Sedate TV (-Psedate) asks "Still watching?" after four hours of live TV by default; every other build keeps it off. */
internal fun defaultStillWatchingLiveHours(sedate: Boolean): Int = if (sedate) 4 else 0

/** Sedate TV installs its own releases quietly by default (Robert publishes them); Tiviate keeps asking first. */
internal fun defaultAutoInstallUpdates(sedate: Boolean): Boolean = sedate
