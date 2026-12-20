package app.tiviate.ui.settings

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester

/**
 * Sedate TV (ui-fix): moves the focus to the first row of the group [group] is attached to (Compose enters a group at its
 * first child, as for Tab). Settings uses it when Right comes from the section list.
 */
internal fun firstRowOf(group: FocusRequester) {
    runCatching { group.requestFocus(FocusDirection.Enter) }
}

/** Sedate TV (ui-fix): the translation key of the Settings section "Recording" (the plain "Recording" is a status). */
internal const val RECORDING_SECTION_KEY = "Settings section: Recording"

/** A section's name from its own [key], or [english] (and its translation) where that key has none. */
internal fun sectionLabel(key: String, english: String): String = app.tiviate.ui.t(key).takeIf { it != key } ?: app.tiviate.ui.t(english)
