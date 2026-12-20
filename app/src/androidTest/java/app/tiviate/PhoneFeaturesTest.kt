package app.tiviate

import android.app.UiAutomation
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.SportsEndpoints
import app.tiviate.data.SyncProgress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The 0.4 features with touch on a phone: reminders from the guide's programme card, and Movies & Series
 * from the bottom bar. Runs on a phone emulator when asked (-Pandroid.testInstrumentationRunnerArguments.phone=true).
 */
@RunWith(AndroidJUnit4::class)
class PhoneFeaturesTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private var scenario: ActivityScenario<MainActivity>? = null
    private val context get() = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val graph get() = context.graph
    private val espn = SportsEndpoints.espn
    private val cricket = SportsEndpoints.cricket

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        fixtures = FixtureServer().start()
        // The empty Search may ask for scores: the fixture's, never the real ESPN.
        SportsEndpoints.espn = fixtures.url("/espn")
        SportsEndpoints.cricket = fixtures.url("/espn/cricket/scorepanel")
    }

    @After
    fun tearDown() {
        WorkManager.getInstance(context).cancelAllWork()
        runBlocking { graph.settings.update { it.copy(reminders = emptySet(), startFullscreen = false, pipOnHome = false) } }
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        SportsEndpoints.espn = espn
        SportsEndpoints.cricket = cricket
        scenario?.close()
        if (::fixtures.isInitialized) fixtures.shutdown()
    }

    private fun start(xtream: Boolean, awaitHome: Boolean = true, configure: (app.tiviate.data.AppSettings) -> app.tiviate.data.AppSettings = { it }) {
        runBlocking {
            graph.playlists.playlists.first().forEach { graph.playlists.delete(it.id) }
            val id = if (xtream) {
                graph.playlists.addXtream("Fixture Xtream", XtreamCredentials(fixtures.url("/").trimEnd('/'), "u", "p"), preferHls = true)
            } else {
                graph.playlists.addM3uUrl("My IPTV", fixtures.url("/list.m3u"), null, null)
            }
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { configure(it.copy(activePlaylistId = id, reminders = emptySet())) }
            if (xtream) {
                while (graph.library.count(id).first() < 2) kotlinx.coroutines.delay(200)
            }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        if (awaitHome) rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_home") }
    }

    private fun playFirstChannel() {
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("phone_channel_0") }
        rule.onNodeWithTag("phone_channel_0").performClick()
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Aurora News" && graph.player.engine.state.value.isPlaying }
    }

    /**
     * Reddit report (Android phone, two playlists, "tapping does nothing"); GitHub #70 (0.8.6): the row of groups starts
     * with the playlist's name, and a tap lists the playlists to switch to.
     */
    @Test
    fun theOtherPlaylistsChipSwitchesToIt() {
        start(xtream = false)
        val other = runBlocking {
            graph.playlists.addM3uUrl("Second", fixtures.url("/flussonic.m3u"), null, null).also { id ->
                graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            }
        }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_playlist_chip") }
        org.junit.Assert.assertTrue("the old chips at the end are gone", rule.onAllNodes(hasText("Playlist: Second")).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("phone_playlist_chip").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("choice_Second") }
        rule.onNodeWithTag("choice_Second").performClick()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().activePlaylistId } == other }
        rule.waitUntil(15_000) { graph.player.current.value?.playlistId == other }
    }

    /** 0.8.7: Record in a programme's sheet starts the recording (closing the sheet cancelled it), and then offers Cancel recording. */
    @Test
    fun recordInTheProgrammeSheetRecordsAndThenOffersCancel() {
        start(xtream = false)
        playFirstChannel()
        rule.onNodeWithTag("phone_view_programmes").performClick()
        val now = System.currentTimeMillis()
        val ref = graph.player.current.value!!.epgRef!!
        val title = runBlocking { graph.db.epg().programmesFor(listOf(ref), now - 3_600_000L, now + 60_000L) }.first { it.startMs <= now && now < it.stopMs }.title
        val onNow = hasText(title) and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("guide_channel_programmes"))
        rule.waitUntil(10_000) { rule.onAllNodes(onNow).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodes(onNow)[0].performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_record") }
        rule.onNodeWithTag("phone_record").performClick()
        rule.waitUntil(10_000) { runBlocking { graph.db.recordings().observeActive().first() }.any { it.title == title } }
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("phone_programme_sheet") }
        rule.onAllNodes(onNow)[0].performClick()
        // The test stream is short: on a fast device the recording can already be done, and then Record is right again.
        rule.waitUntil(5_000) {
            rule.onAllNodes(androidx.compose.ui.test.hasTestTag("phone_record") and hasText("Cancel recording")).fetchSemanticsNodes().isNotEmpty() ||
                runBlocking { graph.db.recordings().observeActive().first() }.none { it.title == title }
        }
    }

    /** Discussion #69: turning the phone sideways in Settings keeps the section that was open, not General. */
    @Test
    fun turningSidewaysKeepsTheOpenSettingsSection() {
        start(xtream = false)
        rule.onNodeWithTag("tab_settings").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("section_player") }
        rule.onNodeWithTag("section_player").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("setting_follow_tilt") }
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists(settingsTile("section_general", "section_playlists")) && rule.onAllNodesWithTagExists("section_about") }
        rule.waitForIdle()
        assertTrue("Playback stays open", rule.onAllNodesWithTagExists("setting_follow_tilt"))
    }

    /** GitHub #89 (trmdi): showing less time in the phone guide makes each programme's tile wider. */
    @Test
    fun lessTimeInThePhoneGuideMakesTheTilesWider() {
        // From 2 hours down to 1 (1 hour became the default, so starting there changed nothing).
        start(xtream = false) { it.copy(phoneGuideMinutes = 120) }
        playFirstChannel()
        rule.onNodeWithTag("tab_guide").performClick()
        val titles = hasText("Aurora News Show", substring = true) and hasAnyAncestor(hasTestTag("phone_guide_row_0"))
        // From one programme's title to the next one's: a 30-minute tile.
        fun tile() = rule.onAllNodes(titles, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.left }.sorted().let { it[1] - it[0] }
        rule.waitUntil(10_000) { rule.onAllNodes(titles, useUnmergedTree = true).fetchSemanticsNodes().size >= 2 }
        val usual = tile()
        runBlocking { graph.settings.update { it.copy(phoneGuideMinutes = 60) } }
        rule.waitUntil(5_000) { runCatching { tile() > usual * 1.4f }.getOrDefault(false) }
    }

    /** GitHub #89: dragged sideways, the guide follows the finger pixel by pixel instead of jumping 2 minutes at a time. */
    @Test
    fun theGuideFollowsTheFingerSideways() {
        start(xtream = false)
        playFirstChannel()
        rule.onNodeWithTag("tab_guide").performClick()
        val titles = hasText("Aurora News Show", substring = true) and hasAnyAncestor(hasTestTag("phone_guide_row_0"))
        fun titleX() = rule.onAllNodes(titles, useUnmergedTree = true).fetchSemanticsNodes().maxOf { it.boundsInRoot.left }
        rule.waitUntil(10_000) { rule.onAllNodes(titles, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val row = rule.onNodeWithTag("phone_guide_row_0")
        row.performTouchInput { down(center); moveBy(Offset(-60f, 0f)) } // past the touch slop: the drag has begun
        val before = titleX()
        row.performTouchInput { moveBy(Offset(-6f, 0f)) } // well short of a 2-minute step
        val after = titleX()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-phone/guide_slide.png").close()
        Thread.sleep(800)
        row.performTouchInput { up() }
        assertEquals(before - 6f, after, 1f)
    }

    /** GitHub #123 (trmdi): once a drag goes sideways, the finger drifting up or down doesn't turn it into scrolling. */
    @Test
    fun aSidewaysDragStaysSidewaysWhenTheFingerDrifts() {
        start(xtream = false)
        playFirstChannel()
        rule.onNodeWithTag("tab_guide").performClick()
        val titles = hasText("Aurora News Show", substring = true) and hasAnyAncestor(hasTestTag("phone_guide_row_0"))
        rule.waitUntil(10_000) { rule.onAllNodes(titles, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        fun rowTop() = rule.onAllNodes(hasTestTag("phone_guide_row_0")).fetchSemanticsNodes().firstOrNull()?.boundsInRoot?.top ?: Float.NaN
        val top = rowTop()
        val row = rule.onNodeWithTag("phone_guide_row_0")
        row.performTouchInput { down(center); moveBy(Offset(-60f, 0f)) } // sideways first
        row.performTouchInput { moveBy(Offset(-10f, -150f)); moveBy(Offset(-10f, -150f)) } // then the finger drifts up a lot
        rule.waitForIdle()
        val during = rowTop()
        row.performTouchInput { up() }
        assertEquals("the list didn't scroll", top, during, 1f)
    }

    /** GitHub issue #5: the guide opens below the video, which keeps playing; a logo plays that channel there. */
    @Test
    fun theGuideOpensBelowThePlayingVideo() {
        start(xtream = false)
        playFirstChannel()
        rule.onNodeWithTag("tab_guide").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("phone_guide_row_1") }
        assertTrue("the video stays", rule.onAllNodesWithTagExists("phone_video"))
        rule.onNodeWithTag("phone_guide_row_1").performTouchInput { click(Offset(20f, height / 2f)) }
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Beacon Sports" }
        assertTrue("still in the guide", rule.onAllNodesWithTagExists("phone_guide"))
    }

    /** GitHub issue #5: the playing channel's programmes below the video; one that aired plays from the archive. */
    @Test
    fun thisChannelListsItsProgrammesAndPlaysOneThatAiredFromTheArchive() {
        start(xtream = false)
        playFirstChannel()
        rule.onNodeWithTag("phone_view_programmes").performClick()
        rule.waitUntil(10_000) { rule.textExists("Aurora News Show 2") }
        rule.onNode(hasText("Aurora News Show 2")).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_programme_sheet") }
        rule.onNodeWithTag("phone_watch").performClick()
        rule.waitUntil(10_000) { graph.player.catchup.value != null }
        assertTrue("the video stays", rule.onAllNodesWithTagExists("phone_video"))
    }

    /** Sofiane (report #184): from the archive, the progress bar's Live button plays the channel live again. */
    @Test
    fun theLiveButtonOnTheProgressBarLeavesTheArchive() {
        start(xtream = false)
        playFirstChannel()
        rule.onNodeWithTag("phone_view_programmes").performClick()
        rule.waitUntil(10_000) { rule.textExists("Aurora News Show 2") }
        rule.onNode(hasText("Aurora News Show 2")).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_programme_sheet") }
        rule.onNodeWithTag("phone_watch").performClick()
        rule.waitUntil(10_000) { graph.player.catchup.value != null && graph.player.engine.state.value.isPlaying }
        rule.onNodeWithTag("phone_video").performClick() // the controls
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("seek_go_live") }
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-phone/go_live.png").close()
        Thread.sleep(800)
        rule.onNodeWithTag("seek_go_live").performClick()
        rule.waitUntil(10_000) { graph.player.catchup.value == null && graph.player.current.value?.name == "Aurora News" }
    }

    /** GitHub #72: in "This channel", a tap on the programme on air of the channel playing shows its details. */
    @Test
    fun theProgrammeOnAirOfThePlayingChannelShowsItsDetails() {
        start(xtream = false)
        playFirstChannel()
        rule.onNodeWithTag("phone_view_programmes").performClick()
        // The strip above also names what's on now: the one in the list is meant.
        val onNow = hasText("Aurora News Show 3") and hasAnyAncestor(hasTestTag("guide_channel_programmes"))
        rule.waitUntil(10_000) { rule.onAllNodes(onNow).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(onNow).performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_programme_sheet") }
        assertTrue("its description", rule.textExists("Episode 3 of Aurora News."))
        assertTrue("still live, no catch-up", graph.player.catchup.value == null)
    }

    /** Reports #137 #139 #143: sideways, a swipe up on the right side changes the volume and shows the level. */
    @Test
    fun aSwipeOnTheRightSideShowsTheVolumeLevel() {
        start(xtream = false)
        playFirstChannel()
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("player_screen") }
        rule.waitForIdle()
        rule.onNodeWithTag("player_screen").performTouchInput {
            swipe(Offset(width * 0.92f, height * 0.75f), Offset(width * 0.92f, height * 0.35f), durationMillis = 500)
        }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("side_level") }
        rule.waitUntil(4_000) { !rule.onAllNodesWithTagExists("side_level") } // it hides by itself
    }

    /** GitHub issue #5: watching while searching; a result plays in the video and the search stays. */
    @Test
    fun searchKeepsTheVideoAndPlaysAResultThere() {
        start(xtream = false)
        playFirstChannel()
        rule.onNodeWithTag("tab_search").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_video") }
        rule.onNodeWithTag("search_field_input").performTextInput("beacon")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("search_channel_0") }
        rule.onNodeWithTag("search_channel_0").performClick()
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Beacon Sports" }
        assertTrue("still searching", rule.onAllNodesWithTagExists("search_screen"))
    }

    /** Phones reach Sports from the Search tab: with nothing typed it lists the game on now, and a tap plays it. */
    @Test
    fun theEmptySearchListsTheGameOnNow() {
        start(xtream = false)
        playFirstChannel()
        rule.onNodeWithTag("tab_search").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_now_0") && rule.textExists("Beacon Sports Show") }
        rule.onNodeWithTag("sports_now_0").performClick()
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Beacon Sports" }
    }

    /** With scores on, the empty Search shows the live game above the guide's rows; a tap and a channel play it. */
    @Test
    fun withScoresTheEmptySearchListsTheLiveGame() {
        start(xtream = false) { it.copy(sportsScores = true, sportsLeagues = setOf("soccer/eng.1")) }
        playFirstChannel()
        rule.onNodeWithTag("tab_search").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("sports_game_9001") && rule.textExists("Showing it") }
        rule.onNodeWithTag("sports_game_9001").performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("sports_channels") }
        rule.onNodeWithTag("choice_SHOWING IT · Beacon Sports").performClick()
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Beacon Sports" }
    }

    /** GitHub issue #8 and a Reddit report: "Open last channel fullscreen on start" plays it fullscreen (landscape) on phones too. */
    @Test
    fun theLastChannelPlaysFullscreenOnStartWhenTheSettingIsOn() {
        start(xtream = false, awaitHome = false) { it.copy(startFullscreen = true) }
        rule.waitUntil(15_000) { graph.player.current.value != null && graph.player.engine.state.value.isPlaying }
        var orientation = -1
        scenario!!.onActivity { orientation = it.requestedOrientation }
        assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, orientation)
        // Owner, 3 Dec: the seek bar sits with the channel info at the bottom, not across the middle (a picture to look at).
        if (runCatching { rule.waitUntil(8_000) { rule.onAllNodesWithTagExists("zap_banner") && rule.onAllNodesWithTagExists("seek_bar") } }.isSuccess) {
            // The bar lies inside the banner, just above the channel info, in the screen's lower half.
            val bar = rule.onNodeWithTag("seek_bar", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val banner = rule.onNodeWithTag("zap_banner", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("seek bar inside the banner: $bar in $banner", bar.top >= banner.top && bar.bottom <= banner.bottom)
            Thread.sleep(500)
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-phone-banner.png").close()
            Thread.sleep(800)
        }
    }

    /** Reddit report: with "Show the TV guide" off, the Live screen starts on the channels, not on the guide it showed last time. */
    @Test
    fun withTheGuideOffTheLiveScreenStartsOnTheChannels() {
        app.tiviate.ui.phone.PhoneHomeView.current = app.tiviate.ui.phone.PhoneView.GUIDE // as the last visit left it
        start(xtream = false) { it.copy(guideScreen = false) }
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("phone_channel_0") }
        assertTrue("no guide below the video", !rule.onAllNodesWithTagExists("phone_guide"))
        // GitHub discussion #42: the setting works on phones, so no TV guide tab or chip either.
        assertTrue("no guide tab", !rule.onAllNodesWithTagExists("tab_guide"))
        assertTrue("no guide chip", !rule.onAllNodesWithTagExists("phone_view_guide"))
    }

    /** GitHub discussion #42: "Play the last channel when Tiviate opens" resumes it upright, below the list, without turning the screen. */
    @Test
    fun theLastChannelResumesUprightWhenTheSettingIsOn() {
        start(xtream = false) { it.copy(resumeOnPhone = true) }
        rule.waitUntil(15_000) { graph.player.current.value != null && graph.player.engine.state.value.isPlaying }
        var orientation = -1
        scenario!!.onActivity { orientation = it.requestedOrientation }
        assertTrue("stays upright", orientation != android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
        assertTrue("on the Live screen", rule.onAllNodesWithTagExists("phone_home"))
    }

    /** Reddit report: phones have no Up/Down keys, so the picked row of a reorder list gets ▲ / ▼ to tap. */
    @Test
    fun aPickedRowMovesWithTheArrowsOnATouchScreen() {
        start(xtream = false)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("phone_channel_0") }
        rule.onNodeWithTag("phone_channel_0").performTouchInput { longClick() }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("sheet_reorder") }
        rule.onNodeWithTag("sheet_reorder").performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("reorder_0") and hasText("Aurora News", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("reorder_0").performClick() // pick it
        rule.onNodeWithTag("reorder_down").performClick()
        rule.waitUntil(3_000) { rule.onAllNodes(hasTestTag("reorder_1") and hasText("Aurora News", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Juan Carlos (email): Global favorites arranged in one order across playlists, from the long-press menu. */
    @Test
    fun globalFavoritesAreArrangedAcrossPlaylists() {
        var a = 0L
        var b = 0L
        start(xtream = false, configure = { it }) // one playlist; a second one below
        runBlocking {
            a = graph.playlists.playlists.first().single().id
            b = graph.playlists.addM3uUrl("Second", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(b).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.channels.toggleFavorite(a, graph.channels.list(a, app.tiviate.data.Category.All)[0].stableKey)
            graph.channels.toggleFavorite(b, graph.channels.list(b, app.tiviate.data.Category.All)[1].stableKey)
            graph.settings.update { it.copy(lastGroup = app.tiviate.data.Category.remember(app.tiviate.data.Category.AllFavorites)) }
        }
        scenario?.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag("phone_channel_1") and hasText("Beacon Sports", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("phone_channel_0").performTouchInput { longClick() }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("sheet_reorder") }
        rule.onNodeWithTag("sheet_reorder").performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("reorder_0") and hasText("Aurora News", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("reorder_0").performClick() // pick it
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("reorder_down") }
        rule.onNodeWithTag("reorder_down").performClick()
        rule.waitUntil(3_000) { rule.onAllNodes(hasTestTag("reorder_1") and hasText("Aurora News", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        // Put it down with a tap on its name: the row's centre is the picked row's "Move to the top" button on a phone.
        rule.onNode(hasText("Aurora News", substring = true) and hasAnyAncestor(hasTestTag("reorder_1")), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) {
            runBlocking { graph.channels.list(a, app.tiviate.data.Category.AllFavorites).map { it.name } } == listOf("Beacon Sports", "Aurora News")
        }
    }

    /** Reddit request: with "Keep playing in the background", Home leaves the sound playing (media notification); coming back ends it. */
    @Test
    fun homeKeepsTheSoundPlayingWithBackgroundPlaybackOn() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        start(xtream = false) { it.copy(backgroundPlayback = true) }
        playFirstChannel()
        val device = androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressHome()
        rule.waitUntil(10_000) { app.tiviate.player.BackgroundPlayback.running }
        val notifications = context.getSystemService(android.app.NotificationManager::class.java)
        rule.waitUntil(5_000) { notifications.activeNotifications.any { it.notification.channelId == "background_playback" } }
        Thread.sleep(3_000) // out of sight for a while
        assertTrue("still playing in the background", graph.player.engine.state.value.isPlaying)
        // Back to Tiviate as a launcher would: the shell may bring an app forward (the app itself may not), reordering the same activity to the front.
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("am start -n ${context.packageName}/app.tiviate.TiviateActivity -f 0x20000").close()
        rule.waitUntil(10_000) { !app.tiviate.player.BackgroundPlayback.running }
        assertTrue("the same channel plays on", graph.player.current.value?.name == "Aurora News" && graph.player.engine.state.value.isPlaying)
        // The shell's start leaves ActivityScenario unable to close it; end it here (each test runs in a cleared process).
        scenario = null
        graph.player.onAppHidden()
    }

    /** GitHub #115 (yufeilai666): with "Keep playing in the background", Back at the first screen leaves Tiviate as Home does, not closing it. */
    @Test
    fun backAtTheFirstScreenKeepsTheSoundPlayingWithBackgroundPlaybackOn() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        start(xtream = false) { it.copy(backgroundPlayback = true) }
        playFirstChannel()
        val device = androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        // Back steps out of fullscreen and any panel first; the last one used to close Tiviate.
        repeat(6) { if (!app.tiviate.player.BackgroundPlayback.running) { device.pressBack(); Thread.sleep(1_000) } }
        rule.waitUntil(10_000) { app.tiviate.player.BackgroundPlayback.running }
        Thread.sleep(2_000)
        assertTrue("not closed", scenario?.state != androidx.lifecycle.Lifecycle.State.DESTROYED)
        assertTrue("still playing in the background", graph.player.engine.state.value.isPlaying)
        scenario = null
        graph.player.onAppHidden()
    }

    /** Without the setting, Home still stops playback (the provider connection is freed). */
    @Test
    fun homeStopsPlaybackWithBackgroundPlaybackOff() {
        start(xtream = false)
        playFirstChannel()
        androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressHome()
        rule.waitUntil(10_000) { graph.player.current.value == null }
        assertTrue("no background service", !app.tiviate.player.BackgroundPlayback.running)
    }

    /** GitHub issue #8: Home switches to picture-in-picture from the Live screen too. */
    @Test
    fun homeSwitchesToPictureInPictureFromTheLiveScreen() {
        start(xtream = false) { it.copy(pipOnHome = true) }
        playFirstChannel()
        androidx.test.uiautomator.UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressHome()
        rule.waitUntil(10_000) { graph.player.inPip.value }
    }

    /** GitHub issue #6: a channel's logo shows its programmes without switching; a tap on what's on now plays it. */
    @Test
    fun aChannelsLogoShowsItsProgrammesAndTheProgrammeOnNowPlaysIt() {
        start(xtream = false)
        playFirstChannel()
        rule.onNode(hasTestTag("phone_channel_logo") and hasAnyAncestor(hasTestTag("phone_channel_1")), useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("guide_channel_programmes") && rule.textExists("Beacon Sports Show 2") }
        assertEquals("still watching", "Aurora News", graph.player.current.value?.name)
        rule.onNode(hasText("Beacon Sports Show 3")).performClick()
        rule.waitUntil(15_000) { graph.player.current.value?.name == "Beacon Sports" }
    }

    /** GitHub issue #6: the long-press menu opens a channel's programmes too. */
    @Test
    fun theLongPressMenuOpensAChannelsProgrammes() {
        start(xtream = false)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("phone_channel_2") }
        rule.onNodeWithTag("phone_channel_2").performTouchInput { longClick() }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("sheet_programmes") }
        rule.onNodeWithTag("sheet_programmes").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("guide_channel_programmes") && rule.textExists("Cobalt Movies Show 2") }
    }

    @Test
    fun aLaterProgrammeGetsAReminderFromItsCard() {
        start(xtream = false)
        rule.onNodeWithTag("tab_guide").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("phone_guide_row_0") }
        rule.waitForIdle()
        // Far right of the first row: a programme still to come.
        rule.onNodeWithTag("phone_guide_row_0").performTouchInput { click(Offset(width * 0.95f, height / 2f)) }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_programme_sheet") }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("phone_record") && rule.onAllNodesWithTagExists("phone_remind") }
        rule.onNodeWithTag("phone_remind").performClick()
        rule.waitUntil(5_000) { runBlocking { graph.settings.settings.first().reminders.size } == 1 }
    }

    @Test
    fun aLongPressOpensABottomSheetThatBackClosesWithoutLeavingTheApp() {
        start(xtream = false)
        rule.waitUntil(10_000) { rule.onAllNodesWithTagExists("phone_channel_1") }
        rule.onNodeWithTag("phone_channel_1").performTouchInput { longClick() }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_sheet_handle") }
        rule.waitForIdle()
        // A bottom sheet: it starts well below the top of the screen.
        val screen = rule.onNodeWithTag("channel_sheet").fetchSemanticsNode().boundsInRoot
        val handle = rule.onNodeWithTag("channel_sheet_handle").fetchSemanticsNode().boundsInRoot
        assertTrue("sheet top ${handle.top} on a screen of ${screen.height}", handle.top > screen.height * 0.1f)
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/tiviate-phone/12-sheet.png").close()
        Thread.sleep(600)

        Remote.back() // closes the sheet, not the app
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("channel_sheet") }
        assertTrue(rule.onAllNodesWithTagExists("phone_home"))
        assertEquals(androidx.lifecycle.Lifecycle.State.RESUMED, scenario!!.state)

        // A tap above the sheet closes it too.
        rule.onNodeWithTag("phone_channel_1").performTouchInput { longClick() }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_sheet_handle") }
        rule.onNodeWithTag("channel_sheet").performTouchInput { click(Offset(width / 2f, 20f)) }
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("channel_sheet") }
    }

    @Test
    fun moviesAndSeriesFromTheBottomBar() {
        start(xtream = true)
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("tab_library") }
        rule.onNodeWithTag("tab_library").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_screen") && rule.onAllNodesWithTagExists("library_rows") }
        rule.onNodeWithTag("library_rows").performScrollToKey("c:Films")
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("library_row_Films_item_0") }
        rule.onNodeWithTag("library_row_Films_item_0").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("movie_play") }
        rule.onNodeWithTag("movie_play").performClick()
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("vod_player") && graph.player.engine.state.value.isPlaying }
    }

    /** Report #151: Groups (before Favorites) lists every group one under the other, with a search; picking one opens it. */
    @Test
    fun theGroupsButtonListsThemOneUnderTheOther() {
        start(xtream = false) { it.copy(groupCounts = false) }
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_groups_list") }
        rule.onNodeWithTag("phone_groups_list").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("phone_groups_dialog") && rule.onAllNodesWithTagExists("choice_Entertainment") }
        // The search keeps only the groups whose name has what was typed.
        rule.onNodeWithTag("phone_groups_search").performClick()
        rule.onNode(androidx.compose.ui.test.hasSetTextAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("phone_groups_search")) or
            (androidx.compose.ui.test.hasSetTextAction() and androidx.compose.ui.test.hasTestTag("phone_groups_search"))).performTextInput("enter")
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("choice_News & Sports") && rule.onAllNodesWithTagExists("choice_Entertainment") }
        rule.onNodeWithTag("choice_Entertainment").performClick()
        rule.waitUntil(5_000) { !rule.onAllNodesWithTagExists("phone_groups_dialog") }
        rule.waitUntil(5_000) { rule.textExists("Cobalt Movies") && !rule.textExists("Aurora News") }
    }

    /** sofiane (11 Dec): films have the brightness and volume swipes too. */
    @Test
    fun aSwipeOnTheRightSideOfAFilmShowsTheVolumeLevel() {
        moviesAndSeriesFromTheBottomBar()
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90)
        rule.waitForIdle()
        rule.onNodeWithTag("vod_player").performTouchInput {
            swipe(Offset(width * 0.92f, height * 0.75f), Offset(width * 0.92f, height * 0.35f), durationMillis = 500)
        }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("vod_side_level") }
    }
}
