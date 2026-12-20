package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.semantics.getOrNull
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.Category
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Previous channel, peek from the info bar, long-OK channel menu, long Back and the menu language. */
@RunWith(AndroidJUnit4::class)
class PlayerExtrasTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val fixtures = FixtureServer().start()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val graph get() = ApplicationProvider.getApplicationContext<TiviateApp>().graph
    private var playlistId = 0L

    private fun launch(language: String? = null) {
        runBlocking {
            playlistId = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(playlistId).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = playlistId, startFullscreen = true, language = language) }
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

    private fun current() = graph.player.current.value?.name

    /** A Back held for [holdMs], with the repeats a real remote sends. */
    private fun holdBack(holdMs: Long = 900) = Remote.hold(KeyEvent.KEYCODE_BACK, holdMs)

    private fun focusedTag(): String? = rule.onAllNodes(androidx.compose.ui.test.isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        .firstNotNullOfOrNull { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag) }

    /** Owner (on his TV) and GitHub discussion #42: the options menu hides by itself after 10 s without a key, by default. */
    @Test
    fun theOptionsMenuHidesAfterTenQuietSeconds() {
        launch()
        Remote.ok() // options
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        // Effect delays run on the test clock, which only moves with frames: move it past the 10 s.
        rule.mainClock.advanceTimeBy(8_000)
        assertTrue("still open before its time", rule.onAllNodesWithTagExists("options_panel"))
        rule.mainClock.advanceTimeBy(3_000)
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("options_panel") }
    }

    /** PR #34 (yuxi1989): the channel menu over the video takes the arrows; CH± and the number keys don't zap behind it. */
    @Test
    fun theChannelMenuOverTheVideoKeepsTheChannel() {
        launch()
        Remote.ok() // options
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(30) { if (runCatching { rule.onNodeWithTag("option_channel").assertIsFocused() }.isFailure) { Remote.right(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_sheet") }
        rule.waitForIdle()
        Thread.sleep(500) // the first row takes focus
        Remote.press(KeyEvent.KEYCODE_CHANNEL_UP)
        Remote.press(KeyEvent.KEYCODE_2)
        Thread.sleep(3_500) // a typed number tunes after a short pause
        assertEquals("nothing zaps behind the menu", "Aurora News", current())
        val before = focusedTag()
        Remote.down()
        rule.waitForIdle()
        assertTrue("the menu stays open", rule.onAllNodesWithTagExists("channel_sheet"))
        assertTrue("Down moves in the menu (was $before)", before != null && focusedTag() != before)
        assertEquals("Aurora News", current())
    }

    @Test
    fun lastChannelKeySwapsBetweenTheLastTwoChannels() {
        launch()
        assertEquals("Aurora News", current())
        Remote.up()
        rule.waitUntil(5_000) { current() == "Beacon Sports" }
        Thread.sleep(400) // the stream follows 250 ms after the last zap
        Remote.press(KeyEvent.KEYCODE_LAST_CHANNEL)
        rule.waitUntil(5_000) { current() == "Aurora News" }
        Remote.press(KeyEvent.KEYCODE_LAST_CHANNEL)
        rule.waitUntil(5_000) { current() == "Beacon Sports" }
    }

    /** Reddit (Fickle_Orange_1787): Settings → "Show video and sound details" off hides the resolution and sound badges. */
    @Test
    fun theInfoBarsStreamDetailsCanBeHidden() {
        launch()
        Remote.press(KeyEvent.KEYCODE_INFO)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("zap_banner") && rule.onAllNodesWithTagExists("stream_badges") }
        runBlocking { graph.settings.update { it.copy(showStreamBadges = false) } }
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("stream_badges") }
        assertTrue("the info bar stays", rule.onAllNodesWithTagExists("zap_banner"))
    }

    /** Reddit (Academic-Chance4660): the info bar on solid black instead of a fade over the picture. */
    @Test
    fun theInfoBarCanBeSolidBlack() {
        launch()
        runBlocking { graph.settings.update { it.copy(solidInfoBar = true) } }
        rule.waitUntil(3_000) { app.tiviate.ui.theme.ThemeState.solidInfoBar }
        Remote.press(KeyEvent.KEYCODE_INFO)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("zap_banner") }
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-solid-infobar.png").close()
        Thread.sleep(800)
    }

    /** Reddit (Tokyotree, 17 Dec): the default info bar is dark behind all its text; the guide's times and past shows readable. Screenshots to look at. */
    @Test
    fun theDefaultInfoBarAndGuideAreReadable() {
        launch()
        Remote.press(KeyEvent.KEYCODE_INFO)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("zap_banner") }
        rule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-infobar.png").close()
        Thread.sleep(800)
        Remote.back()
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        Thread.sleep(1_500)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-guide-colours.png").close()
        Thread.sleep(800)
    }

    @Test
    fun peekFromTheInfoBarOnlySwitchesOnOk() {
        launch()
        Remote.press(KeyEvent.KEYCODE_INFO)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("zap_banner") }
        Remote.right()
        rule.waitUntil(3_000) { rule.textExists("Beacon Sports") }
        Thread.sleep(600)
        assertEquals("peeking must not switch the channel", "Aurora News", current())
        Remote.ok()
        rule.waitUntil(5_000) { current() == "Beacon Sports" }
    }

    @Test
    fun longOkOnAListRowOpensTheChannelMenuAndHideWorks() {
        launch()
        Remote.ok() // options; "Channels" is the first tile
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_panel") }
        rule.waitForIdle()
        Remote.longOk()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_sheet") }
        rule.onNodeWithTag("sheet_hide", useUnmergedTree = true).activate()
        rule.waitUntil(5_000) {
            runBlocking { graph.channels.list(playlistId, Category.All).none { it.name == "Aurora News" } }
        }
        assertEquals("hiding keeps the channel playing", "Aurora News", current())
    }

    /** Reddit report: a real remote's held OK opened the menu, and letting go picked its first item (Add to favourites). */
    @Test
    fun holdingOkOnAListRowKeepsTheMenuOpenAndChangesNothing() {
        launch()
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        repeat(20) { if (runCatching { rule.onNodeWithTag("option_channels").assertIsFocused() }.isFailure) { Remote.left(); rule.waitForIdle() } }
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_panel") }
        rule.waitForIdle()
        Remote.hold(KeyEvent.KEYCODE_DPAD_CENTER, 1_200)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_sheet") }
        Thread.sleep(800)
        rule.waitForIdle()
        assertTrue("the menu stays open after OK is let go", rule.onAllNodesWithTagExists("channel_sheet"))
        assertTrue("letting go adds no favourite", runBlocking { graph.channels.favoriteKeys(playlistId).first() }.isEmpty())
        // The row that was held still answers a short OK afterwards.
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("channel_sheet") }
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("channel_panel") }
    }

    @Test
    fun longBackFromSettingsGoesStraightBackToThePlayer() {
        launch()
        rule.openCategories()
        rule.downUntilFocused("Settings")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        rule.onNodeWithTag(settingsTile("section_appearance", "section_about")).activate()
        rule.waitForIdle()
        holdBack()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("settings_screen") }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("player_screen") }
        assertFalse(rule.onAllNodesWithTagExists("guide_screen"))
    }

    @Test
    fun chosenLanguageTranslatesTheMenus() {
        launch(language = "de")
        rule.openCategories()
        rule.waitUntil(3_000) { rule.textExists("Alle Sender") }
        rule.downUntilFocused("Einstellungen")
        Remote.ok()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("settings_screen") }
        // Sedate TV has no General or Appearance tile; its Playback tile and the title are translated.
        if (BuildConfig.SEDATE) rule.waitUntil(3_000) { rule.textExists("Wiedergabe") && rule.textExists("Einstellungen") }
        else rule.waitUntil(3_000) { rule.textExists("Allgemein") && rule.textExists("Darstellung") }
    }

    @Test
    fun aChannelOnlyServedAsHlsStillPlaysFromItsTsLink() {
        launch()
        val engine = graph.player.engine
        val starts = engine.startCount
        // The test server has no master.ts (404): the player must try master.m3u8 by itself.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            engine.play(fixtures.url("/hls/master.ts"), emptyMap(), "Tiviate-test", "fallback-test")
        }
        rule.waitUntil(15_000) { engine.state.value.isPlaying && engine.startCount >= starts + 2 }
        assertEquals("the other format plays, no error shown", null, engine.state.value.issue)
    }
}
