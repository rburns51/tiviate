package app.tiviate.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Sedate TV (round 6): Settings > Recording's Right landed on "Sign out of Google Drive"; Back inside a page left Settings. */
class SettingsNavTest {
    @Test
    fun backGoesUpOneLevelAtATime() {
        assertEquals(SettingsNav.Level.PAGE, SettingsNav.back(SettingsNav.Level.SUB_PAGE))
        assertEquals(SettingsNav.Level.LIST, SettingsNav.back(SettingsNav.Level.PAGE))
        assertNull("only the category list leaves Settings", SettingsNav.back(SettingsNav.Level.LIST))
    }

    @Test
    fun theLevelFollowsWhereTheFocusIs() {
        assertEquals(SettingsNav.Level.LIST, SettingsNav.level(focusInPage = false, subPageOpen = false))
        assertEquals(SettingsNav.Level.LIST, SettingsNav.level(focusInPage = false, subPageOpen = true))
        assertEquals(SettingsNav.Level.PAGE, SettingsNav.level(focusInPage = true, subPageOpen = false))
        assertEquals(SettingsNav.Level.SUB_PAGE, SettingsNav.level(focusInPage = true, subPageOpen = true))
        // Playback > Advanced > API Keys: three Backs to leave Settings.
        var level: SettingsNav.Level? = SettingsNav.Level.SUB_PAGE
        var presses = 0
        while (level != null) { level = SettingsNav.back(level); presses++ }
        assertEquals(3, presses)
    }

    @Test
    fun thePageFollowsTheFocusedCategory() {
        assertEquals(Section.values().last(), SettingsNav.pageFor(Section.values().last(), Section.values().first()))
        assertEquals(Section.values().first(), SettingsNav.pageFor(null, Section.values().first()))
    }

    @Test
    fun rightNeverLandsOnADestructiveRow() {
        assertEquals(0, SettingsNav.entryRow(listOf(false, true, false)))
        assertEquals("a page that starts with Sign out lands on the row after it", 1, SettingsNav.entryRow(listOf(true, false)))
        assertEquals(2, SettingsNav.entryRow(listOf(true, true, false)))
        assertNull("only destructive rows: the focus stays on the list", SettingsNav.entryRow(listOf(true)))
    }

    @Test
    fun aLandingOnADestructiveRowMovesDownToTheNextSafeOne() {
        // Recording, round 6: the topmost visible row was "Sign out of Google Drive", then "Recordings in Google Drive".
        assertEquals(1, SettingsNav.stepsToSafe(listOf(false, true, false), landed = 1))
        assertEquals(0, SettingsNav.stepsToSafe(listOf(false, true, false), landed = 0))
        assertNull(SettingsNav.stepsToSafe(listOf(false, true), landed = 1))
    }
}
