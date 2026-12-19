package app.tiviate

import android.app.UiAutomation
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.AppSettings
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Discussion 151: Radar's "Favorites only", on a TV remote (and on a phone with -e phone true). */
@RunWith(AndroidJUnit4::class)
class RadarFavoritesOnlyTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val phone = InstrumentationRegistry.getArguments().getString("phone") == "true"
    private var playlistId = 0L

    @After
    fun tearDown() {
        if (phone) InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        scenario?.close()
        fixtures.shutdown()
    }

    /** The fixture playlist; [favorites]: channel names made favourites before the app opens. */
    private fun launch(favorites: List<String>, configure: (AppSettings) -> AppSettings) {
        runBlocking {
            playlistId = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(playlistId).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            val rows = graph.db.channels().allInPlaylist(playlistId)
            favorites.forEach { name -> graph.channels.toggleFavorite(playlistId, rows.first { it.name == name }.stableKey) }
            graph.settings.update { configure(it.copy(activePlaylistId = playlistId, startFullscreen = !phone)) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    /** Fullscreen → the guide → its groups → the side menu → Radar. */
    private fun openRadarWithTheRemote() {
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") && focused("rail_tv") }
        rule.downToRail("rail_radar")
        Remote.ok()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("radar_screen") }
    }

    private fun focused(tag: String) = runCatching { rule.onNodeWithTag(tag).assertIsFocused() }.isSuccess

    private fun shows(tag: String, text: String) =
        rule.onAllNodes(hasTestTag(tag) and (hasText(text, substring = true) or hasAnyDescendant(hasText(text, substring = true))), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()

    /** The timeline's rows on screen (the fixture's are few: all of them are laid out). */
    private fun rows(): List<String> = (0 until 30).flatMap { listOf("radar_started_$it", "radar_soon_$it") }.filter { rule.onAllNodesWithTagExists(it) }

    private fun favoritesOnly() = runBlocking { graph.settings.settings.first().radarFavoritesOnly }

    private fun upTo(tag: String) {
        repeat(10) { if (!focused(tag)) { Remote.up(); rule.waitForIdle() } }
        rule.waitUntil(3_000) { focused(tag) }
    }

    @Test
    fun favoritesOnlyKeepsTheFavouriteChannelsShows() {
        assumeTrue(!phone)
        launch(listOf("Cobalt Movies")) { it.copy(radarFavoritesOnly = false) }
        openRadarWithTheRemote()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("radar_soon_0") && focused("radar_started_0") }
        val everything = rows().size
        assertTrue("every channel's shows at first: $everything", everything > 5)
        // From the list to the kinds, then Up past "All" to the switch.
        Remote.left()
        upTo("radar_favorites_only")
        Remote.ok()
        rule.waitUntil(5_000) { favoritesOnly() }
        // Only Cobalt Movies' shows: the one on now and those of the next two hours.
        rule.waitUntil(5_000) { rows().isNotEmpty() && rows().all { shows(it, "Cobalt Movies") } }
        assertTrue(rule.onAllNodesWithTagExists("radar_started_0") && rule.onAllNodesWithTagExists("radar_soon_0"))
        // The kinds' counts follow: All counts Cobalt Movies' shows only.
        assertTrue(shows("radar_kind_0", "${rows().size}"))
        // Down to the kinds and back: the switch stays where it was, still on.
        Remote.down()
        rule.waitUntil(3_000) { focused("radar_kind_0") }
        Remote.up()
        rule.waitUntil(3_000) { focused("radar_favorites_only") }
        Remote.ok()
        rule.waitUntil(5_000) { !favoritesOnly() && rows().any { !shows(it, "Cobalt Movies") } }
    }

    /** No favourites: Radar says how to add one, and the remote can still reach the switch to turn it off. */
    @Test
    fun withNoFavouritesRadarSaysSoAndTheSwitchStaysReachable() {
        assumeTrue(!phone)
        launch(emptyList()) { it.copy(radarFavoritesOnly = true) }
        openRadarWithTheRemote()
        rule.waitUntil(10_000) { shows("radar_empty", "You have no favorite channels yet.") }
        assertTrue(rows().isEmpty())
        rule.waitUntil(5_000) { focused("radar_kind_0") }
        upTo("radar_favorites_only")
        Remote.ok()
        rule.waitUntil(5_000) { !favoritesOnly() }
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("radar_started_0") && !rule.onAllNodesWithTagExists("radar_empty") }
    }

    /** A phone: the switch is the first chip, in view with "All"; a tap narrows the list and the list still has room. */
    @Test
    fun onAPhoneTheSwitchFitsBesideTheKinds() {
        assumeTrue(phone)
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        launch(listOf("Cobalt Movies")) { it.copy(radarFavoritesOnly = false) }
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("tab_search") }
        rule.onNodeWithTag("tab_search").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_radar") }
        rule.onNodeWithTag("search_radar").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("radar_started_0") }
        rule.onNodeWithTag("radar_favorites_only").assertIsDisplayed()
        rule.onNodeWithTag("radar_kind_0").assertIsDisplayed()
        val width = rule.onRoot().getUnclippedBoundsInRoot().right
        assertTrue(rule.onNodeWithTag("radar_favorites_only").getUnclippedBoundsInRoot().right <= width)
        rule.onNodeWithTag("radar_favorites_only").performClick()
        rule.waitUntil(5_000) { favoritesOnly() }
        rule.waitUntil(5_000) { rows().isNotEmpty() && rows().all { shows(it, "Cobalt Movies") } }
        assertEquals(true, shows("radar_favorites_only", "Favorites only"))
        rule.waitForIdle()
        Thread.sleep(600)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-phone/radar_favorites_only.png").close()
        Thread.sleep(600)
    }
}
