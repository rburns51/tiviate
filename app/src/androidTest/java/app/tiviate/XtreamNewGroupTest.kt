package app.tiviate

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Reddit (r/Tiviate, December 2026): a viewer turned on a new group at the provider, and it never showed in Tiviate
 * "even after refreshing the playlist multiple times". The panel puts the new group's channel in two groups
 * (category_ids); "Update now" on the playlist must bring the group, with its channel, to the guide's group list.
 */
@RunWith(AndroidJUnit4::class)
class XtreamNewGroupTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var xtream = 0L

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            xtream = graph.playlists.addXtream("Fixture Xtream", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
            graph.playlists.sync(xtream).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = xtream, startFullscreen = true) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    /** Is [name] a group in the guide's group column on screen? */
    private fun groupShown(name: String) =
        rule.onAllNodes(hasText(name) and hasAnyAncestor(hasTestTag("guide_groups")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** In the groups column: Up, then Down, until [name] has the focus (the column opens on the group shown). */
    private fun focusGroup(name: String) {
        val focused = isFocused() and (hasText(name, substring = true) or hasAnyDescendant(hasText(name, substring = true)))
        repeat(8) {
            if (rule.onAllNodes(focused, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) return
            Remote.up()
            rule.waitForIdle()
        }
        rule.downUntilFocused(name)
    }

    /** From fullscreen or the guide: the guide, then Left for its groups. */
    private fun openGuideGroups() {
        if (!rule.onAllNodesWithTagExists("guide_screen")) {
            Remote.right()
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
            rule.waitForIdle()
        }
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
    }

    @Test
    fun aNewGroupWhoseChannelIsInAnotherGroupTooShowsAfterUpdateNow() {
        openGuideGroups()
        rule.waitUntil(3_000) { groupShown("Entertainment") }
        assertTrue(groupShown("News & Sports"))
        assertFalse("not turned on at the provider yet", groupShown("Late Additions"))

        // Left again: the side menu, then Settings, the playlist's card, "Update now".
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") }
        rule.waitForIdle()
        rule.downToRailSettings()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.onNodeWithTag("section_playlists").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("playlist_refresh_0") }

        // The viewer turns the group on at the provider.
        fixtures.extraLiveGroup = true
        val before = runBlocking { graph.db.playlists().get(xtream)!!.lastSyncAt }
        rule.onNodeWithTag("playlist_refresh_0").activate()
        rule.waitUntil(20_000) { runBlocking { graph.db.playlists().get(xtream)!!.let { it.lastSyncAt != before || it.lastError != null } } }
        assertNull(runBlocking { graph.db.playlists().get(xtream)!!.lastError })
        rule.waitForIdle()

        // Back to the guide (Back leaves Settings), and its groups.
        repeat(4) {
            if (rule.onAllNodesWithTagExists("guide_screen") && !rule.onAllNodesWithTagExists("settings_screen")) return@repeat
            Remote.back()
            rule.waitForIdle()
            Thread.sleep(500)
        }
        openGuideGroups()
        rule.waitUntil(5_000) { groupShown("Late Additions") }
        rule.downUntilFocused("Late Additions")
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-xtream-new-group.png").close()
        Remote.ok()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_groups") && rule.textExists("Cobalt Movies") && !rule.textExists("Beacon Sports") }
        Thread.sleep(500)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-xtream-new-group-filtered.png").close()

        // Cobalt Movies is still in Entertainment too.
        openGuideGroups()
        focusGroup("Entertainment")
        Remote.ok()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_groups") && rule.textExists("Cobalt Movies") && rule.textExists("Delta Kids") }
    }
}
