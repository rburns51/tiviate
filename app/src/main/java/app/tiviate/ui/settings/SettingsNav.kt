package app.tiviate.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.compositionLocalOf

/**
 * Sedate TV (round 6): how the TV's two-pane Settings moves, as rules a test can check.
 *
 * - Focus on a category shows its page at once (the page follows the focus; OK is not needed).
 * - A page always opens at its top, and Right from the category list lands on the page's first row that is not
 *   destructive (a sign-out, delete, clear or reset row is never where the focus lands by itself).
 * - Back goes up one level at a time: a sub-page (Playback > Advanced > API Keys) to its page, a page to the category
 *   list, and only the category list leaves Settings.
 */
internal object SettingsNav {
    enum class Level { LIST, PAGE, SUB_PAGE }

    /** The folds open in this run (by tag): one leading to a sub-page is open again when Back returns from it. */
    val openFolds: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    /** Where Back goes from [level]; null: Back leaves Settings. */
    fun back(level: Level): Level? = when (level) {
        Level.SUB_PAGE -> Level.PAGE
        Level.PAGE -> Level.LIST
        Level.LIST -> null
    }

    /** The level the focus is at: in a page (or one of its sub-pages) or on the category list. */
    fun level(focusInPage: Boolean, subPageOpen: Boolean): Level = when {
        !focusInPage -> Level.LIST
        subPageOpen -> Level.SUB_PAGE
        else -> Level.PAGE
    }

    /** The category the page should show when the focus is on [focused] while [shown] is shown: the focused one. */
    fun pageFor(focused: Section?, shown: Section): Section = focused ?: shown

    /**
     * The row Right from the category list lands on: the first of the page's rows, top to bottom, that is not destructive
     * ([destructive] says it for each row); null when the page has no such row (the focus then stays on the list).
     */
    fun entryRow(destructive: List<Boolean>): Int? = destructive.indexOfFirst { !it }.takeIf { it >= 0 }

    /** Moves Down from the row the focus landed on until it is a safe one: how many presses, or null if there is none below. */
    fun stepsToSafe(destructive: List<Boolean>, landed: Int): Int? {
        if (landed !in destructive.indices) return null
        val safe = (landed until destructive.size).firstOrNull { !destructive[it] } ?: return null
        return safe - landed
    }
}

/** Sedate TV (round 6): the open page's scroll, one per page and sub-page, so each opens at its top. */
internal val LocalPageScroll = compositionLocalOf<ScrollState?> { null }

/**
 * Sedate TV (round 6): the page tells Settings when the focus is on a destructive row ([destructiveRow]), so the focus
 * that Right put there moves on to a safe row.
 */
internal class DestructiveFocus { @Volatile var focused: Boolean = false }

internal val LocalDestructiveFocus = compositionLocalOf<DestructiveFocus?> { null }

/** Sedate TV (round 6): Right from the list, the page at its top: its first row, then past any destructive one. */
internal suspend fun enterPage(content: androidx.compose.ui.focus.FocusRequester, destructive: DestructiveFocus, focus: androidx.compose.ui.focus.FocusManager) {
    firstRowOf(content)
    androidx.compose.runtime.withFrameNanos { }
    skipDestructive(destructive, focus)
}

/** Sedate TV (round 6): the focus Right put on a destructive row moves Down to the next safe row. */
internal suspend fun skipDestructive(destructive: DestructiveFocus, focus: androidx.compose.ui.focus.FocusManager) {
    repeat(MAX_SKIPS) {
        if (!destructive.focused) return
        focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Down)
        androidx.compose.runtime.withFrameNanos { }
    }
}

private const val MAX_SKIPS = 6
