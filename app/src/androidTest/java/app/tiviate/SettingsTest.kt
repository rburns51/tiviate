package app.tiviate

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.BufferPreset
import app.tiviate.data.SyncProgress
import app.tiviate.data.UpDownMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsTest {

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

    private fun launchWith(xtream: Boolean) {
        runBlocking {
            val id = if (xtream) {
                graph.playlists.addXtream("Fixture Xtream", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
            } else {
                graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            }
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true) } // these flows start from fullscreen
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        // Left opens the rail on "All channels"; Settings is the last entry (after 2 groups).
        rule.openCategories()
        rule.downUntilFocused("Settings")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitForIdle()
    }

    /** Settings → API keys: each key is checked; a key the service doesn't know is reported (Review Focus 2). */
    @Test
    fun apiKeysAreCheckedAndAnInvalidOneIsReported() {
        app.tiviate.data.MetaEndpoints.tmdb = fixtures.url("/tmdb/3").trimEnd('/')
        app.tiviate.data.MetaEndpoints.omdb = fixtures.url("/omdb").trimEnd('/')
        app.tiviate.data.MetaEndpoints.openSubtitles = fixtures.url("/os/api/v1").trimEnd('/')
        launchWith(xtream = false)
        rule.openApiKeys()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("apikeys_tmdb_input") }
        rule.onNodeWithTag("apikeys_tmdb_input").performTextInput("good-key")
        rule.onNodeWithTag("apikeys_omdb_input").performTextInput("wrong-key")
        rule.onNodeWithTag("apikeys_check").activate()
        rule.waitUntil(10_000) { rule.textExists(app.tiviate.ui.t("Key works")) && rule.textExists(app.tiviate.ui.t("Key not accepted")) && rule.textExists(app.tiviate.ui.t("No key")) }
        org.junit.Assert.assertTrue(runBlocking { graph.settings.settings.first() }.let { it.tmdbKey == "good-key" && it.omdbKey == "wrong-key" && it.openSubtitlesKey == null })
        rule.onNodeWithTag("apikeys_guide").activate()
        rule.waitUntil(3_000) { rule.textExists("themoviedb.org") && rule.textExists("omdbapi.com") && rule.textExists("opensubtitles.com") }
    }

    /** Keys pasted on a phone ("Easier with your phone") are saved and checked. */
    @Test
    fun apiKeysCanComeFromThePhone() {
        app.tiviate.data.MetaEndpoints.tmdb = fixtures.url("/tmdb/3").trimEnd('/')
        app.tiviate.data.MetaEndpoints.omdb = fixtures.url("/omdb").trimEnd('/')
        app.tiviate.data.MetaEndpoints.openSubtitles = fixtures.url("/os/api/v1").trimEnd('/')
        launchWith(xtream = false)
        rule.openApiKeys()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_code") }
        org.junit.Assert.assertTrue(rule.sendFromPhone("tmdb" to "good-key", "omdb" to "", "opensubtitles" to "") == 200)
        rule.waitUntil(10_000) { runBlocking { graph.settings.settings.first() }.tmdbKey == "good-key" && rule.textExists(app.tiviate.ui.t("Key works")) }
    }

    /** On a short screen (a TV, a phone turned sideways) the list scrolls to the last section, "About", instead of hiding its name. */
    /** Settings → About: on the TV, QR codes for the maker's PayPal page and UPI ID (Fire TV has no browser); phones get buttons. */
    @Test
    fun aboutOffersPayPalAndUpiAsQrCodesOnTheTv() {
        launchWith(xtream = false)
        rule.onNodeWithTag("section_about").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("support_paypal") && rule.onAllNodesWithTagExists("support_upi") }
        rule.onNodeWithTag("support_paypal").assertContentDescriptionEquals("https://paypal.me/amitoo7")
        rule.onNodeWithTag("support_upi").assertContentDescriptionEquals("upi://pay?pa=amitk2108@ptyes&pn=Amit%20Kumar&cu=INR")
    }

    /** Owner (4 Dec 2026): Settings → About → Send a report to the developer, with a note; the relay's number is shown. */
    @Test
    fun aReportGoesToTheDeveloperWithTheViewersNote() {
        app.tiviate.data.Reports.relay = fixtures.url("/").trimEnd('/')
        try {
            launchWith(xtream = false)
            rule.onNodeWithTag("section_about").activate()
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("about_send_report") }
            rule.onNodeWithTag("about_send_report").activate()
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("report_dialog") }
            rule.onNodeWithTag("report_note").activate()
            rule.onNodeWithTag("report_note_input").performTextInput("Archive stays live")
            rule.onNodeWithTag("report_send").activate()
            rule.waitUntil(10_000) { fixtures.reports.isNotEmpty() && rule.onAllNodes(androidx.compose.ui.test.hasText("report number 7", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            val sent = org.json.JSONObject(fixtures.reports.single())
            assertEquals("report", sent.getString("kind"))
            assertEquals("Archive stays live", sent.getString("note"))
            assertTrue("Tiviate's own events go with it", sent.getString("log").contains("${app.tiviate.APP_NAME} events:"))
        } finally {
            app.tiviate.data.Reports.relay = app.tiviate.data.Reports.RELAY
        }
    }

    /** The owner (7 Dec 2026): reports came in anonymous and couldn't be answered; a viewer can add how to reach them. */
    @Test
    fun aReportCanSayHowToReachTheViewer() {
        app.tiviate.data.Reports.relay = fixtures.url("/").trimEnd('/')
        try {
            launchWith(xtream = false)
            rule.onNodeWithTag("section_about").activate()
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("about_send_report") }
            rule.onNodeWithTag("about_send_report").activate()
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("report_contact") }
            rule.onNodeWithTag("report_note").activate()
            rule.onNodeWithTag("report_note_input").performTextInput("No sound on HD")
            rule.onNodeWithTag("report_contact").activate()
            rule.onNodeWithTag("report_contact_input").performTextInput("u/viewer")
            rule.onNodeWithTag("report_send").activate()
            rule.waitUntil(10_000) { fixtures.reports.isNotEmpty() }
            assertEquals("No sound on HD\n\nContact: u/viewer", org.json.JSONObject(fixtures.reports.single()).getString("note"))
        } finally {
            app.tiviate.data.Reports.relay = app.tiviate.data.Reports.RELAY
        }
    }

    /** Reddit (Cool_Preference4053, 7 Dec 2026): Left from a section's settings landed on the section beside them, not the one open. */
    @Test
    fun leftFromASectionsSettingsReturnsToThatSection() {
        launchWith(xtream = false)
        rule.downUntilFocused("Playback")
        Remote.ok()
        rule.waitForIdle()
        Remote.right()
        Remote.down(8) // well down the Playback settings, level with a section further down the list
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { runCatching { rule.onNodeWithTag("section_player").assertIsFocused() }.isSuccess }
    }

    /** Sedate TV (ui-fix): Right from the section list lands on the section's first row, not the row level with the section. */
    @Test
    fun rightFromTheSectionListLandsOnTheSectionsFirstRow() {
        launchWith(xtream = false)
        rule.downUntilFocused("Recording") // well down the list: its first row is far above it
        Remote.ok()
        rule.waitForIdle()
        Remote.right()
        rule.waitForIdle()
        val listRight = rule.onNodeWithTag("section_recording").fetchSemanticsNode().boundsInRoot.right
        val rows = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Focused))
            .fetchSemanticsNodes().filter { it.boundsInRoot.left >= listRight && it.boundsInRoot.height > 0f }
        val focused = rows.single { androidx.compose.ui.semantics.SemanticsProperties.Focused in it.config && it.config[androidx.compose.ui.semantics.SemanticsProperties.Focused] }
        assertEquals("the first row of the section has the focus", rows.minOf { it.boundsInRoot.top }, focused.boundsInRoot.top)
    }

    /** Reddit (Tokyotree, 5 Dec 2026): on a TV "Organise from your phone" opened below the screen, and Down didn't reach its code. */
    @Test
    fun organiseFromYourPhoneShowsItsCodeOnScreen() {
        // A few playlists, as viewers have: their cards put the button near the bottom of the screen.
        runBlocking { repeat(2) { n -> graph.playlists.addM3uUrl("Other $n", fixtures.url("/list.m3u"), null, null) } }
        launchWith(xtream = false)
        rule.downUntilFocused("Playlists")
        Remote.ok()
        rule.waitForIdle()
        Remote.right()
        rule.downUntilFocused(app.tiviate.ui.t("Organise from your phone"), tries = 40) // Sedate TV: more rows on a playlist card
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_code") }
        val screen = rule.onRoot().fetchSemanticsNode().size.height
        // Its laid-out place, not its clipped bounds: a node scrolled out of view has empty bounds at the edge.
        fun bottom() = rule.onNodeWithTag("phone_code").fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
        val onScreen = runCatching { rule.waitUntil(3_000) { bottom() <= screen } }.isSuccess
        assertTrue("the code is on screen (its bottom ${bottom()} of $screen)", onScreen)
    }

    @Test
    fun theLastSectionComesIntoViewOnAShortScreen() {
        val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
        try {
            launchWith(xtream = false)
            rule.waitUntil(5_000) { rule.onAllNodesWithTagExists(settingsTile("section_general", "section_playlists")) }
            repeat(12) { Remote.down(); rule.waitForIdle() } // to the last section
            val about = rule.onNodeWithTag("section_about").fetchSemanticsNode()
            val screen = rule.onRoot().fetchSemanticsNode().size.height
            // Squeezed by the sections above, it was 0 px tall: a blank row that still opened "About".
            org.junit.Assert.assertTrue("About has room for its name (${about.size})", about.size.height > 0)
            org.junit.Assert.assertTrue(
                "About is on screen (bottom ${about.positionInRoot.y + about.size.height} of $screen)",
                about.positionInRoot.y + about.size.height <= screen,
            )
        } finally {
            automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0) // unfreezing left a TV emulator turned 90° for the tests after it
        }
    }

    /** Asked by a viewer coming from TiviMate: hiding groups (categories) opens from Settings too. */
    @Test
    fun manageGroupsOpensFromSettings() {
        launchWith(xtream = false)
        rule.onNodeWithTag(settingsTile("section_appearance", "section_channels")).activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_manage_groups") }
        rule.onNodeWithTag("setting_manage_groups").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("manage_groups") }
        // Sam: hide or show every group at once.
        val pid = runBlocking { graph.settings.settings.first().activePlaylistId!! }
        rule.onNodeWithTag("groups_hide_all").activate()
        rule.waitUntil(5_000) { runBlocking { graph.db.channels().allGroups(pid).first() }.all { it.hidden } }
        rule.onNodeWithTag("groups_show_all").activate()
        rule.waitUntil(5_000) { runBlocking { graph.db.channels().allGroups(pid).first() }.none { it.hidden } }
    }

    /** Asked by a viewer with 50,000 channels: with "Don't load hidden groups" on, a hidden group's channels are left out. */
    @Test
    fun hiddenGroupsCanBeLeftOutOfThePlaylist() {
        launchWith(xtream = false)
        val pid = runBlocking { graph.settings.settings.first().activePlaylistId!! }
        runBlocking { graph.channels.setGroupHidden(pid, "Entertainment", true) }
        rule.onNodeWithTag("section_playlists").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_skip_hidden") }
        rule.onNodeWithTag("setting_skip_hidden").activate()
        try {
            rule.waitUntil(30_000) { runBlocking { graph.db.channels().count(pid) } == 2 } // News & Sports only
        } finally {
            runBlocking { graph.settings.update { it.copy(skipHiddenGroups = false) } }
        }
    }

    @Test
    fun changeBufferPresetPersists() {
        launchWith(xtream = false)
        rule.onNodeWithTag("section_player").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_buffer") }
        rule.onNodeWithTag("setting_buffer").activate() // Normal → Stable
        rule.waitUntil(3_000) { runBlocking { graph.settings.settings.first().bufferPreset == BufferPreset.LARGE } }
    }

    @Test
    fun addManualEpgSourceAndRefresh() {
        launchWith(xtream = false)
        rule.onNodeWithTag(settingsTile("section_guide", "section_channels")).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("epg_url") }
        rule.onNodeWithTag("epg_url").activate()
        rule.onNodeWithTag("epg_url_input").performTextInput(fixtures.url("/epg.xml?manual=1"))
        rule.onNodeWithTag("epg_add").activate()
        rule.waitUntil(5_000) { runBlocking { graph.db.epg().observeSources().first().size == 2 } }
        rule.waitUntil(5_000) { rule.textExists("manual=1") }
        rule.onNodeWithTag("epg_refresh").activate()
        rule.waitUntil(10_000) { runBlocking { graph.db.epg().observeSources().first().all { it.lastSyncAt != null } } }
    }

    /** GitHub #106: a link typed and then "Update guide now" (without Add) is kept and loaded. */
    @Test
    fun aTypedGuideLinkIsAddedByUpdateGuideNow() {
        launchWith(xtream = false)
        rule.onNodeWithTag(settingsTile("section_guide", "section_channels")).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("epg_url") }
        rule.onNodeWithTag("epg_url").activate()
        rule.onNodeWithTag("epg_url_input").performTextInput(" " + fixtures.url("/epg.xml?manual=1") + " ")
        rule.onNodeWithTag("epg_refresh").activate()
        rule.waitUntil(5_000) { runBlocking { graph.db.epg().observeSources().first().size == 2 } }
        rule.waitUntil(10_000) { runBlocking { graph.db.epg().observeSources().first().all { it.lastSyncAt != null } } }
    }

    /** Reddit wish: a choice of app icons (TV and player styles); the launcher changes once Tiviate leaves the screen. */
    @Test
    fun anAppIconCanBePicked() {
        org.junit.Assume.assumeFalse("Sedate TV has one icon: no picker", BuildConfig.SEDATE)
        launchWith(xtream = false)
        rule.onNodeWithTag(settingsTile("section_appearance", "section_about")).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_app_icon_group") }
        rule.onNodeWithTag("setting_app_icon_group").activate() // folded away (discussion #83)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("app_icon_retro") }
        rule.onNodeWithTag("app_icon_retro").activate()
        rule.waitUntil(3_000) { rule.textExists("The new icon appears after you leave Tiviate.") }
        val context = ApplicationProvider.getApplicationContext<TiviateApp>()
        assertEquals("retro", AppIcons.pending(context)?.key)
        try {
            AppIcons.applyPending(context)
            assertEquals("retro", AppIcons.current(context).key)
        } finally {
            AppIcons.choose(context, AppIcons.all.first())
            AppIcons.applyPending(context)
        }
        assertEquals("classic", AppIcons.current(context).key)
    }

    /** Reddit report: with two playlists there was no way to switch in Settings (tapping a playlist did nothing). */
    @Test
    fun anotherPlaylistCanBeMadeActiveFromSettings() {
        launchWith(xtream = false)
        // Added once Settings is open (a second playlist adds an entry to the categories the setup walks through).
        val other = runBlocking {
            graph.playlists.addM3uUrl("Second", fixtures.url("/flussonic.m3u"), null, null).also { id ->
                graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            }
        }
        rule.onNodeWithTag("section_playlists").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("playlist_use_0") || rule.onAllNodesWithTagExists("playlist_use_1") }
        val use = if (rule.onAllNodesWithTagExists("playlist_use_0")) "playlist_use_0" else "playlist_use_1"
        rule.onNodeWithTag(use).activate()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().activePlaylistId } == other }
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitUntil(10_000) { graph.player.current.value?.playlistId == other }
    }

    @Test
    fun deletePlaylistReturnsToWelcomeWhenNoneLeft() {
        launchWith(xtream = false)
        rule.onNodeWithTag("section_playlists").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("playlist_delete_0") }
        rule.onNodeWithTag("playlist_delete_0").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("confirm_delete") }
        rule.onNodeWithTag("confirm_delete").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("welcome_screen") }
        assertEquals(0, runBlocking { graph.db.playlists().all().size })
    }

    @Test
    fun editPlaylistSavesNewDetailsAndReloads() {
        launchWith(xtream = true)
        rule.onNodeWithTag("section_playlists").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("playlist_edit_0") }
        rule.onNodeWithTag("playlist_edit_0").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("add_playlist_screen") }
        rule.waitUntil(3_000) { rule.textExists("Fixture Xtream") } // the saved details are filled in
        rule.onNodeWithTag("field_name").activate()
        rule.onNodeWithTag("field_name_input").performTextClearance()
        rule.onNodeWithTag("field_name_input").performTextInput("Home IPTV")
        rule.onNodeWithTag("save_playlist").activate()
        rule.waitUntil(10_000) { runBlocking { graph.db.playlists().all().single().name == "Home IPTV" } }
        val p = runBlocking { graph.db.playlists().all().single() }
        assertEquals("login is kept unless changed", "p", p.xtreamPass)
        rule.waitUntil(15_000) { runBlocking { graph.db.playlists().all().single().lastSyncAt != null } }
    }

    @Test
    fun remoteControlModeSwitchesUpDown() {
        launchWith(xtream = false)
        rule.onNodeWithTag("section_remote").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_updown") }
        rule.onNodeWithTag("setting_updown").activate()
        rule.waitUntil(3_000) { runBlocking { graph.settings.settings.first().upDownMode == UpDownMode.ZAP } }
        rule.waitUntil(3_000) { rule.textExists("Up and Down: change channel") }
    }

    /** Settings → Sports: nothing is asked of ESPN until the viewer turns scores on; then the leagues can be picked. */
    @Test
    fun sportsScoresAreOffUntilTurnedOnAndThenListTheLeagues() {
        launchWith(xtream = false)
        rule.onNodeWithTag(settingsTile("section_sports", "section_channels")).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_sports_scores") }
        org.junit.Assert.assertFalse(rule.onAllNodesWithTagExists("setting_league_soccer/eng.1"))
        rule.onNodeWithTag("setting_sports_scores").activate()
        rule.waitUntil(3_000) { runBlocking { graph.settings.settings.first().sportsScores } }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_league_soccer/eng.1") }
        rule.onNodeWithTag("setting_league_racing/f1").activate()
        rule.waitUntil(3_000) { runBlocking { graph.settings.settings.first().sportsLeagues?.contains("racing/f1") == false } }
    }

    /** Show Sports off: the other Sports settings fold away until it's back on. */
    @Test
    fun showSportsOffFoldsAwayTheOtherSportsSettings() {
        launchWith(xtream = false)
        rule.onNodeWithTag(settingsTile("section_sports", "section_channels")).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_show_sports") && rule.onAllNodesWithTagExists("setting_sports_scores") }
        rule.onNodeWithTag("setting_show_sports").activate()
        rule.waitUntil(3_000) { runBlocking { !graph.settings.settings.first().showSports } }
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("setting_sports_scores") }
        rule.onNodeWithTag("setting_show_sports").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_sports_scores") }
    }

    @Test
    fun confirmExitCanBeTurnedOff() {
        launchWith(xtream = false)
        rule.onNodeWithTag(settingsTile("section_general", "section_remote")).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_confirm_exit") }
        rule.onNodeWithTag("setting_confirm_exit").activate()
        rule.waitUntil(3_000) { runBlocking { !graph.settings.settings.first().confirmExit } }
    }

    @Test
    fun guideKeepsTheChosenNumberOfPastDays() {
        launchWith(xtream = false)
        rule.onNodeWithTag(settingsTile("section_guide", "section_channels")).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_epg_past_days") }
        rule.onNodeWithTag("setting_epg_past_days").activate() // 1 → 2 days
        rule.waitUntil(3_000) { runBlocking { graph.settings.settings.first().epgPastDays == 2 } }
    }

    @Test
    fun xtreamAccountStatusShown() {
        launchWith(xtream = true)
        rule.onNodeWithTag("section_playlists").activate()
        rule.waitUntil(8_000) { rule.textExists("Active") && rule.textExists("Expires") }
    }

    @Test
    fun appearanceAndRecentChoicesPersist() {
        launchWith(xtream = false)
        rule.onNodeWithTag(settingsTile("section_appearance", "section_channels")).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_panel_timeout") }
        rule.onNodeWithTag("setting_panel_timeout").activate() // 10 s → 20 s
        rule.onNodeWithTag("setting_guide_highlight").activate() // On-air → Progress only
        rule.onNodeWithTag("setting_list_programme").activate()
        rule.waitUntil(3_000) {
            runBlocking { graph.settings.settings.first().let { it.panelTimeoutSec == 20 && it.guideHighlight == app.tiviate.data.GuideHighlight.PROGRESS && !it.listShowProgramme } }
        }
        rule.onNodeWithTag(settingsTile("section_other", "section_channels")).activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("setting_recent_count") }
        rule.onNodeWithTag("setting_recent_count").activate() // 50 → 100
        rule.waitUntil(3_000) { runBlocking { graph.settings.settings.first().recentCount == 100 } }
    }

    /** 0.7.4 (Tevium idea): how early recordings start and how late they end, instead of a fixed 1 and 2 minutes. */
    @Test
    fun recordingPaddingIsChosenInSettings() {
        launchWith(xtream = false)
        rule.onNodeWithTag("section_recording").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_record_early") }
        rule.onNodeWithTag("setting_record_early").activate()
        rule.onNodeWithTag("setting_record_late").activate()
        rule.waitUntil(3_000) { runBlocking { graph.settings.settings.first() }.let { it.recordEarlyMin == 2 && it.recordLateMin == 5 } }
        rule.waitUntil(3_000) { rule.textExists("5 min") }
    }

    /** 0.7.4 (Tevium idea): Organise from your phone serves the TV's groups to a phone that has the code shown. */
    @Test
    fun organiseFromYourPhoneAnswersWithTheCode() {
        launchWith(xtream = false)
        rule.onNodeWithTag("section_playlists").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_organise_phone") }
        rule.onNodeWithTag("setting_organise_phone").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_code") }
        fun text(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].first().text
        val answer = okhttp3.OkHttpClient().newCall(
            okhttp3.Request.Builder().url(text("phone_address") + "/api")
                .post(okhttp3.FormBody.Builder().add("code", text("phone_code")).add("action", "groups").build()).build(),
        ).execute().use { it.body.string() }
        org.junit.Assert.assertTrue(answer, "News & Sports" in answer && "Entertainment" in answer)
    }
}
