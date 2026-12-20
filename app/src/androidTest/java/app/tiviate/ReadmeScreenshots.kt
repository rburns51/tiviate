package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The README screenshots, taken on the emulator with the test playlist (made-up channels and the
 * project's own test video and guide — no real broadcaster content). Runs only when asked:
 *   -Pandroid.testInstrumentationRunnerArguments.screenshots=true
 * Pictures land in /sdcard/tiviate-shots/ (pull them with adb).
 */
@RunWith(AndroidJUnit4::class)
class ReadmeScreenshots {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private val ui get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    @After
    fun tearDown() {
        scenario?.close()
        fixtures.shutdown()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(1_200)
        ui.executeShellCommand("mkdir -p /sdcard/tiviate-shots").close()
        ui.executeShellCommand("screencap -p /sdcard/tiviate-shots/$name.png").close()
        Thread.sleep(800)
    }

    @Test
    fun takeReadmeScreenshots() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("screenshots") == "true")

        // Welcome (no playlist yet).
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("welcome_screen") }
        shot("01-welcome")
        scenario?.close()

        runBlocking {
            val id = graph.playlists.addM3uUrl("My IPTV", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = false) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitUntil(10_000) { rule.textExists("Aurora News") }
        Remote.ok() // play the first channel in the preview
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        Thread.sleep(2_000)
        shot("02-tv-guide")

        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        shot("03-groups")
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_rail") }
        shot("04-menu")
        repeat(3) { if (rule.onAllNodesWithTagExists("guide_rail") || rule.onAllNodesWithTagExists("guide_groups")) Remote.back() }
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()

        Remote.ok() // the playing channel: fullscreen
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("guide_screen") }
        Remote.press(KeyEvent.KEYCODE_INFO)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("zap_banner") }
        shot("05-fullscreen-info")

        Remote.back()
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        shot("06-player-options")

        repeat(6) { Remote.left() }
        Remote.ok() // "Channels"
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_panel") }
        shot("07-channel-list")

        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("categories_rail") }
        repeat(14) { Remote.down() } // past Search, Sports and the groups
        Remote.ok() // Settings (last entry)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        shot("08-settings-general")
        rule.onNodeWithTag("section_playlists").activate()
        shot("09-settings-playlists")
        rule.onNodeWithTag(settingsTile("section_appearance", "section_about")).activate()
        shot("10-settings-appearance")
        rule.onNodeWithTag("section_player").activate()
        shot("11-settings-playback")
        rule.onNodeWithTag("section_about").activate()
        shot("12-about")
    }

    /**
     * Movies & Series, Sports and the newer settings, on the Xtream test library: the Blender Foundation's open
     * films (CC-BY) with drawn posters, and the made-up channels. Run alone, after `pm clear`.
     */
    @Test
    fun takeNewFeatureScreenshots() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("screenshots") == "true")
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") != "true")
        xtreamLibrary()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()

        // Fullscreen → guide → its side menu → Movies & Series.
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_library") }
        rule.waitForIdle()
        rule.downToRail("rail_library")
        Remote.ok()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("library_resume_0") && rule.onAllNodesWithTagExists("library_hero_image") }
        Thread.sleep(6_000) // posters and the backdrop load (an http picture is tried over https first)
        shot("13-movies-series")
        Remote.down() // the posters of Recently added; the hero shows the highlighted film
        rule.waitForIdle()
        Thread.sleep(4_000)
        shot("14-movies-posters")
        Remote.up()

        // A film's page: backdrop, ratings, cast.
        rule.onNodeWithTag("library_search_input").performTextInput("Sintel")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_item_0") }
        rule.onNodeWithTag("library_item_0").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("details_backdrop") && rule.textExists("Halina Reijn") }
        Thread.sleep(1_500)
        shot("15-film-page")
        Remote.back()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_screen") }

        // A series' page: seasons and episodes with their pictures.
        rule.onNodeWithTag("library_search_input").performTextClearance()
        rule.onNodeWithTag("library_tab_series").activate()
        rule.onNodeWithTag("library_search_input").performTextInput("Agent 327")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_item_0") }
        rule.onNodeWithTag("library_item_0").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("series_episode_0") }
        Thread.sleep(1_500)
        shot("16-series-page")
        Remote.back()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_screen") }
        rule.onNodeWithTag("library_search_input").performTextClearance()
        rule.onNodeWithTag("library_tab_movies").activate()
        rule.waitForIdle()

        // Hide the groups you don't want (Left from the rows opens them; Manage groups is the first entry).
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("library_resume_0") }
        rule.onNodeWithTag("library_resume_0").requestFocusOnNode()
        Remote.left()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_drawer_manage") }
        rule.onNodeWithTag("library_drawer_manage").activate()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("library_screen") }
        shot("17-library-groups")
        repeat(3) { if (!rule.onAllNodesWithTagExists("guide_screen")) { Remote.back(); rule.waitForIdle() } }

        // Sports from the guide's side menu, with scores on (the test server's made-up scoreboard) and a team followed.
        runBlocking { graph.settings.update { it.copy(sportsScores = true, sportsLeagues = setOf("soccer/eng.1")) } }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_sports") }
        rule.onNodeWithTag("rail_sports").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_game_9001") && rule.textExists("Showing it") }
        rule.waitForIdle()
        rule.onNodeWithTag("sports_game_9001").requestFocusOnNode()
        Remote.longOk()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sports_game_menu") }
        rule.waitForIdle()
        Remote.ok() // Follow Arsenal
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_mine_9001") }
        rule.onNodeWithTag("sports_mine_9001").requestFocusOnNode()
        Thread.sleep(1_500)
        shot("18-sports")
        Remote.back()

        // Settings → Appearance → App icon.
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_settings") }
        rule.onNodeWithTag("rail_settings").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.onNodeWithTag(settingsTile("section_appearance", "section_about")).activate()
        rule.waitForIdle()
        rule.onNodeWithTag("setting_app_icon_group").activate() // folded away
        rule.waitForIdle()
        rule.onNodeWithTag("app_icon_dark").performScrollTo() // the whole picker in view
        rule.onNodeWithTag("app_icon_retro").requestFocusOnNode()
        shot("19-app-icon")
        rule.onNodeWithTag(settingsTile("section_sports", "section_channels")).activate()
        rule.waitForIdle()
        shot("20-settings-sports")
    }

    /** Phones: Movies & Series and Sports. Run with -e phone true -e screenshots true, alone, after `pm clear`. */
    @Test
    fun takePhoneScreenshots() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("screenshots") == "true" && args.getString("phone") == "true")
        xtreamLibrary()
        runBlocking { graph.settings.update { it.copy(sportsScores = true, sportsLeagues = setOf("soccer/eng.1")) } }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_home") }
        rule.onNodeWithTag("tab_library").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("library_resume_0") }
        Thread.sleep(6_000)
        shot("phone-library")
        rule.onNodeWithTag("tab_search").activate()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_game_9001") && rule.textExists("Showing it") }
        androidx.test.espresso.Espresso.closeSoftKeyboard() // Search puts the cursor in its field
        Thread.sleep(2_000)
        shot("phone-sports")
    }

    /**
     * The Xtream test library (the Blender Foundation's open films, CC-BY, with drawn posters), the online extras and
     * the scores pointed at the test server, and two films half watched.
     */
    private fun xtreamLibrary() {
        fixtures.pretty = true
        app.tiviate.data.MetaEndpoints.tmdb = fixtures.url("/tmdb/3").trimEnd('/')
        app.tiviate.data.MetaEndpoints.tmdbImages = fixtures.url("/img").trimEnd('/')
        app.tiviate.data.MetaEndpoints.omdb = fixtures.url("/omdb").trimEnd('/')
        app.tiviate.data.SportsEndpoints.espn = fixtures.url("/espn")
        app.tiviate.data.SportsEndpoints.cricket = fixtures.url("/espn/cricket/scorepanel")
        val pid = runBlocking {
            val id = graph.playlists.addXtream("My IPTV", app.tiviate.core.xtream.XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, tmdbKey = "good-key", omdbKey = "good-key") }
            id
        }
        rule.waitUntil(20_000) { runBlocking { graph.library.count(pid).first() } == FixtureServer.LIBRARY_COUNT }
        runBlocking { // Continue watching: half of Sintel, the start of Tears of Steel
            fun film(id: Int, name: String) = app.tiviate.data.VodPlay(pid, "movie:$id", name, fixtures.url("/img/poster_$id.png"), fixtures.url("/movie/u/p/$id.m3u8"))
            graph.library.saveProgress(film(513, "Tears of Steel"), 140_000, 734_000, now = System.currentTimeMillis() - 3_600_000)
            graph.library.saveProgress(film(512, "Sintel"), 520_000, 888_000)
        }
    }
}

/** Gives [this] node the focus, as the remote would. */
private fun androidx.compose.ui.test.SemanticsNodeInteraction.requestFocusOnNode() =
    performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
