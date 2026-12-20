package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.Category
import app.tiviate.data.SyncProgress
import app.tiviate.data.UiStyle
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings → Appearance → Style: Classic (the default) or Minimalist, the same screens drawn flatter. */
@RunWith(AndroidJUnit4::class)
class StyleTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun launch(style: UiStyle, group: Category? = null) {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update {
                it.copy(activePlaylistId = id, startFullscreen = false, uiStyle = style, lastGroup = group?.let(Category::remember) ?: it.lastGroup)
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
    }

    /** OK on Style changes the look at once, keeps the focus on the row, and the choice is saved. */
    @Test
    fun okOnStyleSwitchesTheLookAndKeepsTheFocus() {
        org.junit.Assume.assumeTrue("the run forces one style", app.tiviate.ui.theme.forcedUiStyle == null)
        launch(UiStyle.CLASSIC)
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") }
        rule.waitForIdle()
        rule.downToRailSettings()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.onNodeWithTag(settingsTile("section_appearance", "section_about")).activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_ui_style") }
        rule.onNodeWithTag("setting_ui_style").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        rule.waitForIdle()
        val before = Tokens.minimal
        Remote.ok()
        rule.waitUntil(5_000) { Tokens.minimal != before }
        assertEquals("saved", if (before) UiStyle.CLASSIC else UiStyle.MINIMALIST, runBlocking { graph.settings.settings.first().uiStyle })
        rule.waitForIdle()
        rule.onNodeWithTag("setting_ui_style").assertIsFocused() // the rows are redrawn, the focus stays
        Remote.ok()
        rule.waitUntil(5_000) { Tokens.minimal == before }
        rule.waitForIdle()
        rule.onNodeWithTag("setting_ui_style").assertIsFocused()
        assertTrue("still in Settings", rule.onAllNodesWithTagExists("settings_screen"))
    }

    /** The 0.8.0 crash case in the other look: held Up and Down in a group with no channels. */
    @Test
    fun holdingDownOrUpInAnEmptyGroupKeepsTheMinimalistGuideOpen() {
        launch(UiStyle.MINIMALIST, Category.Favorites)
        Remote.hold(KeyEvent.KEYCODE_DPAD_DOWN)
        Remote.hold(KeyEvent.KEYCODE_DPAD_UP)
        rule.waitForIdle()
        assertTrue("still on the guide", rule.onAllNodesWithTagExists("guide_screen"))
    }
}
