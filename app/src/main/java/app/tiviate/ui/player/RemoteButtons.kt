package app.tiviate.ui.player

import android.view.KeyEvent
import app.tiviate.ui.organise.OPTION_CARD_TITLES

/**
 * Settings → Remote buttons: the remote's buttons, each given its own action in fullscreen for a press, a double
 * press and a hold. OK, the arrows and CH± join only in advanced mode, behind a warning; Back and the digits never
 * do, and holding Back brings the normal keys back ([restoreNormalKeys]). A button without a choice does what it
 * always did.
 */
object RemoteButtons {
    /** Key code and its English label (translated where shown). */
    val KEYS: List<Pair<Int, String>> = listOf(
        KeyEvent.KEYCODE_PROG_RED to "Red button",
        KeyEvent.KEYCODE_PROG_GREEN to "Green button",
        KeyEvent.KEYCODE_PROG_YELLOW to "Yellow button",
        KeyEvent.KEYCODE_PROG_BLUE to "Blue button",
        KeyEvent.KEYCODE_MENU to "Menu",
        KeyEvent.KEYCODE_INFO to "Info",
        KeyEvent.KEYCODE_GUIDE to "Guide",
        KeyEvent.KEYCODE_LAST_CHANNEL to "Last channel",
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to "Play / Pause",
        KeyEvent.KEYCODE_MEDIA_STOP to "Stop",
        KeyEvent.KEYCODE_MEDIA_RECORD to "Record",
        KeyEvent.KEYCODE_SEARCH to "Search",
        KeyEvent.KEYCODE_BOOKMARK to "Bookmark",
        KeyEvent.KEYCODE_CAPTIONS to "Subtitles",
        KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK to "Audio",
        KeyEvent.KEYCODE_SETTINGS to "Settings",
        // Seek in catch-up and paused live TV unless given another action here.
        KeyEvent.KEYCODE_MEDIA_REWIND to "Rewind",
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to "Fast forward",
    )

    /** Advanced mode only: the keys that move around Tiviate. */
    val ADVANCED_KEYS: List<Pair<Int, String>> = listOf(
        KeyEvent.KEYCODE_DPAD_CENTER to "OK",
        KeyEvent.KEYCODE_DPAD_UP to "Up",
        KeyEvent.KEYCODE_DPAD_DOWN to "Down",
        KeyEvent.KEYCODE_DPAD_LEFT to "Left",
        KeyEvent.KEYCODE_DPAD_RIGHT to "Right",
        KeyEvent.KEYCODE_CHANNEL_UP to "Channel +",
        KeyEvent.KEYCODE_CHANNEL_DOWN to "Channel −",
    )

    /** How long Back is held to bring the normal keys back. */
    const val FAILSAFE_MS = 5_000L

    /** How long a press waits for a second one, on buttons that have a double-press action. */
    const val DOUBLE_PRESS_MS = 300L

    const val NOTHING = "nothing"
    const val OPTIONS = "options"
    const val INFO = "info"
    const val GROUPS = "groups"
    const val EXIT = "exit"
    const val LIBRARY = "library"
    const val CHANNEL_UP = "channel_up"
    const val CHANNEL_DOWN = "channel_down"
    const val NEXT_PLAYLIST = "next_playlist"
    const val PREVIOUS_PLAYLIST = "previous_playlist"
    /** Sedate rewind-channels: turns Rewind live TV on or off, with a short message on screen. */
    const val LIVE_REWIND = "live_rewind"

    /** The actions: a few of the player's own, then its option cards (by tag), which run exactly as the card does. */
    val ACTIONS: List<Pair<String, String>> = listOf(
        NOTHING to "Nothing", OPTIONS to "Player options", INFO to "Info bar", GROUPS to "Groups", LIBRARY to "Movies & Series", EXIT to "Exit Tiviate",
        CHANNEL_UP to "Next channel", CHANNEL_DOWN to "Previous channel in the list", NEXT_PLAYLIST to "Next playlist", PREVIOUS_PLAYLIST to "Previous playlist",
        LIVE_REWIND to "Rewind live TV on or off", // Sedate rewind-channels
    ) +
        listOf(
            "option_channels", "option_guide", "option_archive", "option_previous", "option_playpause", "option_audio", "option_subtitles", "option_audio_sync",
            "option_display", "option_zoom", "option_quality", "option_stats", "option_sleep", "option_screen_off", "option_multiview", "option_record",
            "option_favorite", "option_pip", "option_external", "option_channel", "option_search", "option_settings", "option_reload",
        ).map { it to (OPTION_CARD_TITLES[it] ?: it) }

    /** The English label of [action] (the caller translates it). */
    fun label(action: String?): String = ACTIONS.firstOrNull { it.first == action }?.second ?: "Default"

    /** The playlist after (or before) [current] among [ids], round the end; null when there is no other. */
    fun stepPlaylist(ids: List<Long>, current: Long?, forward: Boolean): Long? {
        if (ids.size < 2 && ids.firstOrNull() == current) return null
        val i = ids.indexOf(current)
        if (i < 0) return ids.firstOrNull()
        return ids[(i + if (forward) 1 else -1).mod(ids.size)]
    }

    /** The failsafe (Back held [FAILSAFE_MS]): OK, the arrows and CH± do what they always did; the extra buttons keep their choices. */
    fun restoreNormalKeys(s: app.tiviate.data.AppSettings): app.tiviate.data.AppSettings {
        val advanced = ADVANCED_KEYS.map { it.first }.toSet()
        return s.copy(
            remoteAdvanced = false,
            buttonActions = s.buttonActions - advanced,
            buttonDoubleActions = s.buttonDoubleActions - advanced,
            buttonLongActions = s.buttonLongActions - advanced,
        )
    }

    /** Sedate rewind-channels: [LIVE_REWIND] pressed: Rewind live TV the other way round. */
    fun toggleLiveRewind(s: app.tiviate.data.AppSettings): app.tiviate.data.AppSettings = s.copy(liveRewind = !s.liveRewind)

    /** Stored as "keyCode=action" strings. */
    fun encode(map: Map<Int, String>): Set<String> = map.map { (code, action) -> "$code=$action" }.toSet()

    fun decode(entries: Set<String>): Map<Int, String> = entries.mapNotNull { e ->
        val code = e.substringBefore('=').toIntOrNull() ?: return@mapNotNull null
        val action = e.substringAfter('=', "").takeIf { a -> ACTIONS.any { it.first == a } } ?: return@mapNotNull null
        code to action
    }.toMap()
}

/**
 * Tells a press, a double press and a hold apart for one button that has a double-press or hold action (a button
 * without one acts at once, as before). The caller calls [expire] [doubleMs] after a release that left a press
 * [waiting], and before handing it the next event.
 */
class RemotePress(private val holdMs: Long = 500, private val doubleMs: Long = RemoteButtons.DOUBLE_PRESS_MS) {
    enum class Kind { SINGLE, DOUBLE, LONG }

    private var downAt = -1L
    private var held = false
    private var firstUpAt = -1L
    private var second = false

    /** A first press is waiting to see whether a second follows. */
    val waiting: Boolean get() = firstUpAt >= 0

    /** The press this event completes, if any. */
    fun onKey(down: Boolean, repeatCount: Int, timeMs: Long, hasDouble: Boolean, hasLong: Boolean): Kind? {
        if (down) {
            if (repeatCount == 0) {
                downAt = timeMs
                held = false
                second = waiting
                return null
            }
            if (hasLong && !held && downAt >= 0 && timeMs - downAt >= holdMs) {
                held = true
                firstUpAt = -1L // a hold on the second press wins over the double press
                return Kind.LONG
            }
            return null
        }
        if (downAt < 0) return null // a release whose press came before this screen
        downAt = -1L
        if (held) return null
        if (second) {
            second = false
            firstUpAt = -1L
            return Kind.DOUBLE
        }
        if (!hasDouble) return Kind.SINGLE
        firstUpAt = timeMs
        return null
    }

    /** The waiting press, once [doubleMs] passed with no second one: a single press. */
    fun expire(timeMs: Long): Kind? {
        if (!waiting || second || timeMs - firstUpAt < doubleMs) return null
        firstUpAt = -1L
        return Kind.SINGLE
    }
}
