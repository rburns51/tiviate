package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Tiviate 0.8.7 on a TV remote: the archive clock in the channel list (report #149) and sync between devices. */
@RunWith(AndroidJUnit4::class)
class Release087Test {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var playlistId = 0L

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun start(configure: (AppSettings) -> AppSettings = { it }) {
        runBlocking {
            playlistId = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(playlistId).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { configure(it.copy(activePlaylistId = playlistId, startFullscreen = true)) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    private fun shows(tag: String, text: String) =
        rule.onAllNodes(hasTestTag(tag) and (hasText(text, substring = true) or hasAnyDescendant(hasText(text, substring = true))), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()

    private fun openChannelList() {
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        repeat(30) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("channel_panel") }
    }

    /** Report #149: a channel with an archive has a clock after its name; the others don't. */
    @Test
    fun aChannelWithAnArchiveShowsAClockInTheChannelList() {
        start()
        openChannelList()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("channel_archive"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("only Aurora News has an archive", 1, rule.onAllNodes(hasTestTag("channel_archive"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /** GitHub #79: a car screen gets the TV layout but has no remote; tapping the group's name opens the groups. */
    @Test
    fun tappingTheGroupNameAboveTheChannelsOpensTheGroups() {
        start()
        openChannelList()
        rule.onNodeWithTag("channel_panel_title").performClick()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("categories_rail") }
    }

    /** Reddit (flchamp89): the channel counts beside the groups can be turned off (Settings → Appearance). */
    @Test
    fun groupCountsCanBeTurnedOff() {
        start { it.copy(groupCounts = false) }
        openChannelList()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("categories_rail") }
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodes(hasTestTag("group_count"), useUnmergedTree = true).fetchSemanticsNodes().size)
        repeat(4) { if (!rule.onAllNodesWithTagExists("guide_screen")) { Remote.back(); rule.waitForIdle() } }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        Remote.left(); rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodes(hasTestTag("group_count"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /** Settings → Sync → WebDAV: Sync now sends this TV's setup; another device's change then comes back here. */
    @Test
    fun syncSendsTheSetupAndTakesAnotherDevicesChange() {
        start { it.copy(syncMode = "webdav", syncWebdavUrl = fixtures.url("/dav").toString()) }
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        Remote.left(); rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        Remote.left(); rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") }
        rule.downToRailSettings()
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists(settingsTile("section_sync", "section_account_sync")) }
        rule.onNodeWithTag(settingsTile("section_sync", "section_account_sync")).activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_sync_now") }
        // The app's own sync at start may have written the file already: wait for this one to finish.
        val before = runBlocking { graph.settings.settings.first().syncLastAt }
        rule.onNodeWithTag("setting_sync_now").activate()
        rule.waitUntil(15_000) { fixtures.davFile != null && runBlocking { graph.settings.settings.first().syncLastAt } != before && !graph.deviceSync.running.value }
        assertEquals("Tiviate", JSONObject(fixtures.davFile!!).getString("app"))

        // Another device added a favourite and synced.
        val beacon = runBlocking { graph.db.channels().allInPlaylist(playlistId).first { it.name == "Beacon Sports" }.stableKey }
        val other = JSONObject(fixtures.davFile!!)
        other.getJSONObject("tables").getJSONArray("favorite").put(JSONObject().put("playlistId", playlistId).put("stableKey", beacon).put("addedAt", 5).put("position", 0))
        fixtures.davFile = other.toString()
        val before2 = runBlocking { graph.settings.settings.first().syncLastAt }
        rule.onNodeWithTag("setting_sync_now").activate()
        rule.waitUntil(15_000) { runBlocking { graph.settings.settings.first().syncLastAt } != before2 && !graph.deviceSync.running.value }
        val result = runBlocking { graph.settings.settings.first().syncLastResult }
        assertTrue("sync gave $result", runBlocking { graph.db.favorites().observeKeys(playlistId).first() }.contains(beacon))
        rule.waitUntil(5_000) { shows("setting_sync_status", app.tiviate.ui.t("The other setup was taken")) }
    }
}
