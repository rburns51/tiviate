package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.Parental
import app.tiviate.data.SyncProgress
import app.tiviate.data.WatchedProgramme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The 0.7.0 features on the TV: each one end to end through the screens. */
@RunWith(AndroidJUnit4::class)
class FeatureSprintTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
    }

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun addM3u(name: String = "Fixture"): Long = runBlocking {
        val id = graph.playlists.addM3uUrl(name, fixtures.url("/list.m3u"), null, null)
        graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
        id
    }

    private fun launch(id: Long, configure: (app.tiviate.data.AppSettings) -> app.tiviate.data.AppSettings = { it }) {
        runBlocking { graph.settings.update { configure(it.copy(activePlaylistId = id, startFullscreen = true)) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    private fun openSettings() {
        rule.openCategories()
        Remote.down(8) // Settings is the last entry; extra presses stop there
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") || rule.onAllNodesWithTagExists("pin_dialog") }
        rule.waitForIdle()
    }

    private fun openSearch() {
        rule.openCategories() // on "All channels"
        Remote.up(2) // "Sports", then "Search" (the fixture has a guide)
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_screen") }
        rule.waitForIdle()
    }

    @Test
    fun aPlaylistTurnedOffAndMovedUpInSettings() {
        val first = addM3u("First")
        val second = addM3u("Second")
        launch(first)
        openSettings()
        rule.onNodeWithTag("section_playlists").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("playlist_enabled_1") }
        rule.onNodeWithTag("playlist_enabled_1").activate()
        rule.waitUntil(5_000) { runBlocking { graph.db.playlists().get(second)!!.enabled } == false }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("playlist_off_1") }
        assertFalse("no Use button on a playlist that is off", rule.onAllNodesWithTagExists("playlist_use_1"))
        rule.onNodeWithTag("playlist_up_1").activate()
        rule.waitUntil(5_000) { runBlocking { graph.db.playlists().all().map { it.id } } == listOf(second, first) }
    }

    @Test
    fun favoritesOnlyLeavesFavoritesAloneInTheGroups() {
        val id = addM3u()
        runBlocking { graph.channels.toggleFavorite(id, graph.db.channels().allInPlaylist(id).first { it.name == "Cobalt Movies" }.stableKey) }
        launch(id) { it.copy(favoritesOnly = true) }
        rule.openCategories()
        rule.waitForIdle()
        assertTrue(rule.textExists("Favorites"))
        assertFalse("no All channels", rule.textExists("All channels"))
        assertFalse("no provider groups", rule.textExists("Entertainment"))
    }

    @Test
    fun invertInManageGroupsSwapsShownAndHiddenGroups() {
        val id = addM3u()
        launch(id)
        openSettings()
        rule.onNodeWithTag(settingsTile("section_appearance", "section_channels")).activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_manage_groups") }
        rule.onNodeWithTag("setting_manage_groups").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("groups_invert") }
        rule.onNodeWithTag("groups_invert").activate()
        rule.waitUntil(5_000) { runBlocking { graph.db.organise().hiddenGroupNames(id).toSet() } == setOf("News & Sports", "Entertainment") }
        rule.onNodeWithTag("groups_invert").activate()
        rule.waitUntil(5_000) { runBlocking { graph.db.organise().hiddenGroupNames(id) }.isEmpty() }
    }

    /** Reddit (dberthia): Manage groups has a filter, and "Hide all" then hides only the groups it shows. */
    @Test
    fun theGroupFilterNarrowsTheListAndHideAllHidesOnlyThose() {
        val id = addM3u()
        launch(id)
        openSettings()
        rule.onNodeWithTag(settingsTile("section_appearance", "section_channels")).activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_manage_groups") }
        rule.onNodeWithTag("setting_manage_groups").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("groups_filter") }
        rule.onNodeWithTag("groups_filter").activate()
        rule.onNodeWithTag("groups_filter_input").performTextInput("enter")
        rule.waitUntil(5_000) { rule.textExists("Entertainment") && !rule.onAllNodesWithTagExists("group_row_1") }
        rule.waitForIdle()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-tv/group_filter.png").close()
        Thread.sleep(800)
        rule.onNodeWithTag("groups_hide_all").activate()
        rule.waitUntil(5_000) { runBlocking { graph.db.organise().hiddenGroupNames(id).toSet() } == setOf("Entertainment") }
    }

    @Test
    fun fiveWrongPinsPauseThePinPad() {
        val id = addM3u()
        launch(id) { it.copy(pinHash = Parental.hash("1234"), lockSettings = true) }
        openSettings()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("pin_dialog") }
        repeat(5 * 4) { rule.onNodeWithTag("pin_0").activate(); rule.waitForIdle() }
        rule.waitUntil(3_000) { rule.textExists("Too many wrong PINs") }
        "1234".forEach { rule.onNodeWithTag("pin_$it").activate() }
        rule.waitForIdle()
        // Settings sits under the PIN pad all along: what counts is that the pad stays and nothing unlocked.
        assertFalse("the right PIN waits too", graph.player.unlocked.value)
        assertTrue(rule.onAllNodesWithTagExists("pin_dialog"))
    }

    /** GitHub #16: the player options' Archive card opens the playing channel's programmes on what aired last. */
    @Test
    fun theArchiveCardOpensThisChannelsPastProgrammes() {
        val id = addM3u()
        launch(id)
        rule.waitUntil(5_000) { graph.player.current.value?.name == "Aurora News" } // the fixture's channel with an archive
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.onNodeWithTag("option_archive").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_channel_programmes") && rule.onAllNodesWithTagExists("guide_programme_selected") }
        rule.onNodeWithTag("guide_programme_selected", useUnmergedTree = true).assert(hasAnyDescendant(hasText("Aurora News Show 2", substring = true))) // the row's texts are its children (a clickable row merges them)
    }

    /** Reddit: the PIN screen closes by itself after the chosen time without a key, back where it came from. */
    @Test
    fun theLockedSettingsPinScreenClosesByItself() {
        val id = addM3u()
        launch(id) { it.copy(pinHash = Parental.hash("1234"), lockSettings = true, pinTimeoutSec = 30) }
        openSettings()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("pin_dialog") }
        rule.mainClock.advanceTimeBy(20_000) // screen code runs on the test's clock: move it on instead of waiting
        assertTrue("still open before the 30 s", rule.onAllNodesWithTagExists("pin_dialog"))
        rule.mainClock.advanceTimeBy(11_000)
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("pin_dialog") && !rule.onAllNodesWithTagExists("settings_screen") }
        assertFalse("nothing unlocked", graph.player.unlocked.value)
    }

    /** "Stay unlocked: Ask every time" (Reddit): Settings asks for the PIN again after going back to the channel. */
    @Test
    fun askEveryTimeLocksSettingsAgainAfterLeavingThem() {
        val id = addM3u()
        launch(id) { it.copy(pinHash = Parental.hash("1234"), lockSettings = true, unlockMinutes = app.tiviate.data.UNLOCK_EVERY_TIME) }
        openSettings()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("pin_dialog") }
        "1234".forEach { rule.onNodeWithTag("pin_$it").activate() }
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("pin_dialog") }
        Remote.back()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitUntil(5_000) { !graph.player.unlocked.value }
        openSettings()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("pin_dialog") }
    }

    /** "Keep the channel playing in Settings" (Reddit): the channel goes on in a small picture beside the sections. */
    @Test
    fun theChannelKeepsPlayingInSettings() {
        val id = addM3u()
        launch(id) { it.copy(playInSettings = true) }
        openSettings()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_video") }
        Thread.sleep(1_500) // past the moment an opaque screen would have stopped it
        assertTrue("still playing", graph.player.engine.state.value.isPlaying)
    }

    @Test
    fun theRedButtonCanOpenTheGuide() {
        val id = addM3u()
        launch(id) { it.copy(buttonActions = mapOf(KeyEvent.KEYCODE_PROG_RED to "option_guide")) }
        Remote.press(KeyEvent.KEYCODE_PROG_RED)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
    }

    /** Reddit (Polish viewer): a button that closes Tiviate. */
    @Test
    fun aRemoteButtonCanCloseTiviate() {
        val id = addM3u()
        launch(id) { it.copy(buttonActions = mapOf(KeyEvent.KEYCODE_PROG_BLUE to "exit")) }
        Remote.press(KeyEvent.KEYCODE_PROG_BLUE)
        rule.waitUntil(5_000) { scenario!!.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
        scenario = null
    }

    /** GitHub discussion #15: the first screen offers to restore a backup. */
    @Test
    fun theFirstScreenOffersToRestoreABackup() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_screen") }
        assertTrue(rule.onAllNodesWithTagExists("welcome_restore"))
    }

    @Test
    fun guideToolsListUnmatchedChannelsAndClearTheGuide() {
        val id = addM3u()
        launch(id)
        openSettings()
        rule.onNodeWithTag(settingsTile("section_guide", "section_channels")).activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("epg_unguided") }
        rule.onNodeWithTag("epg_unguided").activate()
        rule.waitUntil(5_000) { rule.textExists("Every channel has a guide.") || rule.textExists("have no guide") }
        val ref = runBlocking { graph.db.channels().allInPlaylist(id).first { it.name == "Aurora News" }.epgRef!! }
        rule.onNodeWithTag("epg_clear").activate()
        rule.waitUntil(20_000) { runBlocking { graph.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE) }.isNotEmpty() && !rule.textExists("Updating…") }
    }

    @Test
    fun searchShowsRecentSearchesAndWatchedProgrammes() {
        val id = addM3u()
        val cobalt = runBlocking { graph.db.channels().allInPlaylist(id).first { it.name == "Cobalt Movies" } }
        val now = System.currentTimeMillis()
        val watched = WatchedProgramme(now - 600_000, now + 600_000, id, cobalt.stableKey, cobalt.name, "Film Night")
        launch(id) { it.copy(recentSearches = listOf("delta"), programmeHistory = listOf(watched.encode())) }
        openSearch()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("recent_search_0") && rule.onAllNodesWithTagExists("watched_programme_0") }
        rule.onNodeWithTag("watched_programme_0").activate()
        rule.waitUntil(5_000) { graph.player.current.value?.name == "Cobalt Movies" }
        rule.onNodeWithTag("recent_search_0").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_channel_0") }
    }

    /** GitHub #124 (trmdi): a channel found says what's on now. */
    @Test
    fun searchShowsWhatIsOnNowOnTheChannelsFound() {
        val id = addM3u()
        launch(id) { it.copy(recentSearches = listOf("delta")) }
        openSearch()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("recent_search_0") }
        rule.onNodeWithTag("recent_search_0").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("search_channel_now") }
    }

    @Test
    fun searchFindsFilmsAndSeries() {
        val id = runBlocking {
            val id = graph.playlists.addXtream("Fixture Xtream", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            id
        }
        rule.waitUntil(20_000) { runBlocking { graph.library.count(id).first() } == FixtureServer.LIBRARY_COUNT }
        launch(id)
        openSearch()
        rule.onNodeWithTag("search_field").activate()
        rule.onNodeWithTag("search_field_input").performTextInput("sintel")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_title_0") }
        rule.onNodeWithTag("search_title_0").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_details") }
        // Reddit (n8th8n): Back from the film comes back to the results, not to an empty search.
        Remote.back()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_title_0") }
        // ...with the focus on the film opened, ready for the next one (Reddit, n8th8n), not in the search box.
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("search_title_0").assertIsFocused() }.isSuccess }
    }

    /** A backup of this TV opened as a file manager would open it: the restore question comes up. */
    private fun openBackupFile(): Long {
        val id = addM3u()
        runBlocking { graph.settings.update { it.copy(activePlaylistId = id) } }
        val context = ApplicationProvider.getApplicationContext<TiviateApp>()
        val file = java.io.File(context.cacheDir, "logs").apply { mkdirs() }.resolve("tiviate-backup-test.json")
        file.writeText(runBlocking { app.tiviate.data.backup.Backup(graph.db, graph.settings, BuildConfig.VERSION_NAME).toJson() })
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val open = android.content.Intent(context, MainActivity::class.java).setAction(android.content.Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/json").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        scenario = ActivityScenario.launch(open)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("restore_backup_dialog") }
        return id
    }

    /** GitHub #45: on a TV, Back closes the restore question (it had no way out). */
    @Test
    fun backClosesTheRestoreQuestion() {
        openBackupFile()
        rule.waitForIdle()
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("restore_backup_dialog") }
    }

    /** GitHub #45: a restore ends with the channels back, without waiting for the guides. */
    @Test
    fun aRestoreBringsTheChannelsBack() {
        val id = openBackupFile()
        rule.onNodeWithTag("restore_backup_confirm").activate()
        rule.waitUntil(20_000) { !rule.onAllNodesWithTagExists("restore_backup_dialog") }
        rule.waitUntil(10_000) { runBlocking { graph.db.channels().allInPlaylist(id).isNotEmpty() && graph.db.playlists().get(id)?.lastSyncAt != null } }
    }

    @Test
    fun aBackupOpenedFromAFileManagerOffersRestore() {
        openBackupFile()
        rule.onNodeWithTag("restore_backup_cancel").activate()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("restore_backup_dialog") }
        assertEquals(null, graph.restoreRequest.value)
    }
}
