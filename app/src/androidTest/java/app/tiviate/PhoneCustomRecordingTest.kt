package app.tiviate

import android.app.UiAutomation
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.SyncProgress
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.record.Recordings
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

/** "Record at a time" on a phone (-e phone true): from a channel's long-press sheet, by touch, upright. */
@RunWith(AndroidJUnit4::class)
class PhoneCustomRecordingTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private var fixtures: FixtureServer? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private val context get() = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val graph get() = context.graph
    private val ui get() = InstrumentationRegistry.getInstrumentation().uiAutomation
    private fun recordings() = runBlocking { graph.db.recordings().observeAll().first() }

    @Before
    fun setUp() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phone") == "true")
        ui.setRotation(UiAutomation.ROTATION_FREEZE_0)
        val server = FixtureServer().start().also { fixtures = it }
        runBlocking {
            recordings().forEach { Recordings.delete(context, it.id) }
            val id = graph.playlists.addM3uUrl("Fixture", server.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = false, recordingAllowed = true, language = null) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { rule.onAllNodesWithTagExists("phone_channel_0") }
    }

    @After
    fun tearDown() {
        if (fixtures == null) return
        runBlocking { recordings().forEach { Recordings.delete(context, it.id) } }
        ui.setRotation(UiAutomation.ROTATION_UNFREEZE)
        scenario?.close()
        fixtures?.shutdown()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(1_200)
        ui.executeShellCommand("mkdir -p /sdcard/tiviate-phone").close()
        ui.executeShellCommand("screencap -p /sdcard/tiviate-phone/$name.png").close()
        Thread.sleep(600)
    }

    /** [tag] lies inside the screen on both sides. */
    private fun assertFits(tag: String) {
        val screen = rule.onRoot().getUnclippedBoundsInRoot()
        val b = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        assertTrue("$tag spans ${b.left}..${b.right}, the screen ${screen.left}..${screen.right}", b.left >= screen.left && b.right <= screen.right)
        // And its words are whole: a button squeezed at the edge can show "D" for "Delete" while its box still fits.
        rule.onAllNodes(hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.config.contains(SemanticsActions.GetTextLayoutResult) }
            .forEach { n ->
                val layouts = mutableListOf<TextLayoutResult>()
                n.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                val r = layouts.first()
                assertTrue("$tag shows its words cut: ${r.layoutInput.text}", !r.hasVisualOverflow)
            }
    }

    @Test
    fun recordAtATimeFromTheLongPressSheetByTouch() {
        rule.onNodeWithTag("phone_channel_0").performTouchInput { longClick() }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("sheet_record_time") }
        rule.onNodeWithTag("sheet_record_time").performScrollTo()
        shot("custom-record-sheet")
        rule.onNodeWithTag("sheet_record_time").performClick()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("custom_record_dialog") }
        for (row in listOf("custom_record_day", "custom_record_hour", "custom_record_minute", "custom_record_length")) {
            assertFits("${row}_previous")
            assertFits("${row}_next")
        }
        listOf("custom_record_book", "custom_record_now", "custom_record_cancel").forEach { assertFits(it) }
        shot("custom-record-dialog")

        rule.onNodeWithTag("custom_record_day_next").performClick()
        rule.waitUntil(3_000) { rule.textOf("custom_record_day_value") == "Tomorrow" }
        rule.onNodeWithTag("custom_record_length_next").performClick()
        rule.waitUntil(3_000) { rule.textOf("custom_record_length_value") == "1 h 30 min" }
        rule.onNodeWithTag("custom_record_book").performClick()

        rule.waitUntil(5_000) { recordings().singleOrNull()?.status == RecordingStatus.SCHEDULED }
        val r = recordings().single()
        assertEquals("Aurora News", r.channelName)
        assertEquals(90 * 60_000L, r.stopMs - r.startMs)
        assertTrue(r.startMs > System.currentTimeMillis() + 23 * 3_600_000L)
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("custom_record_dialog") }
    }

    @Test
    fun cancelBooksNothing() {
        rule.onNodeWithTag("phone_channel_0").performTouchInput { longClick() }
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("sheet_record_time") }
        rule.onNodeWithTag("sheet_record_time").performScrollTo().performClick()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("custom_record_dialog") }
        rule.onNodeWithTag("custom_record_cancel").performClick()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("custom_record_dialog") }
        assertTrue(recordings().isEmpty())
    }
}
