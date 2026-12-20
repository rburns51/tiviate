package app.tiviate.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.staticCompositionLocalOf
import app.tiviate.AppGraph
import app.tiviate.data.db.PlaylistType

sealed interface Screen {
    data object Loading : Screen
    data object Welcome : Screen
    /** Sedate TV: sign in with an account (the code on the TV, approved on the phone), then the first setup. */
    data object SignIn : Screen
    /** Adds a playlist, or edits the one with [editId]. */
    data class AddPlaylist(val type: PlaylistType, val editId: Long? = null) : Screen
    /** [isEdit]: reloading a playlist the viewer edited (it must never be deleted from here). */
    data class Syncing(val playlistId: Long, val isEdit: Boolean = false) : Screen
    data object Player : Screen
    data object Guide : Screen
    data object Search : Screen
    /** Sport on now and later today in the guide (Search's sports mode). */
    data object Sports : Screen
    /** GitHub #77: what just started and what starts soon. */
    data object Radar : Screen
    data object Settings : Screen
    data class ManageChannels(val playlistId: Long, val category: app.tiviate.data.Category, val reorder: Boolean) : Screen
    data class ManageGroups(val playlistId: Long) : Screen
    /** Show or hide the groups of Movies ([series] false) or Series. */
    data class ManageLibraryGroups(val playlistId: Long, val series: Boolean) : Screen
    data object OptionCards : Screen
    /** Settings → Remote buttons. */
    data object RemoteButtonSettings : Screen
    /** Movies & Series (Xtream accounts). */
    data object Library : Screen
    /** A Movies & Series row in full: a group ([category]), every title ([all]) or the newest films first ([newest]). */
    /** Someone from a title's cast (TMDB). */
    data class Person(val playlistId: Long, val personId: Long) : Screen
    data class LibraryAll(val series: Boolean, val category: String?, val all: Boolean, val newest: Boolean = false) : Screen
    data class MovieDetails(val playlistId: Long, val streamId: Long) : Screen
    data class SeriesDetails(val playlistId: Long, val seriesId: Long) : Screen
    data class VodPlayer(val item: app.tiviate.data.VodPlay) : Screen
    data object Recordings : Screen
    /** Sedate TV: the recordings in the viewer's Google Drive, from every box signed in to it. */
    data object DriveRecordings : Screen
    /** Up to four channels at once. */
    data object MultiView : Screen
    /** Sedate playback-diag: Recent Playback Problems, and Test This Channel (app.tiviate.ui.diag). */
    data object PlaybackProblems : Screen
    data class ChannelTest(val playlistId: Long, val stableKey: String) : Screen
    /** Sedate reddit-fixes (B3): the in-app backup chooser (Fire TV has no file picker). */
    data object RestoreBackup : Screen
}

/** A tiny back stack; screens are cheap to recreate and state that must survive lives in view models/DB. */
class Navigator(initial: Screen) {
    private val stack = mutableStateListOf(initial)

    val current: Screen get() = stack.last()
    /** Every open screen, oldest first. */
    val entries: List<Screen> get() = stack
    val canGoBack: Boolean get() = stack.size > 1
    /** The screen under the current one, if any. */
    val previous: Screen? get() = stack.getOrNull(stack.lastIndex - 1)

    fun push(screen: Screen) {
        if (stack.last() != screen) stack.add(screen)
    }

    fun replaceAll(screen: Screen) {
        // One change: read from another thread in between (a restore), the stack was empty and `current` closed Tiviate.
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
            stack.clear()
            stack.add(screen)
        }
    }

    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }
}

val LocalGraph = staticCompositionLocalOf<AppGraph> { error("AppGraph not provided") }
val LocalNavigator = staticCompositionLocalOf<Navigator> { error("Navigator not provided") }

/** False for a screen drawn underneath another (Settings over the guide): it must not take Back or focus. */
val LocalScreenActive = androidx.compose.runtime.compositionLocalOf { true }

/** Settings and the screens it opens (Remote buttons, Option cards, the group and channel managers). */
fun Screen.isPartOfSettings(): Boolean = this == Screen.Settings || this == Screen.RemoteButtonSettings || this == Screen.OptionCards ||
    this is Screen.ManageGroups || this is Screen.ManageChannels || this is Screen.ManageLibraryGroups
