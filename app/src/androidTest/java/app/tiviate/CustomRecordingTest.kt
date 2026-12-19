package app.tiviate

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.tiviate.data.SyncProgress
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.record.CustomRecording
import app.tiviate.data.record.Recordings
import java.util.TimeZone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** "Record at a time" from the channel menu, with the remote (booked by the clock, shown in Recordings, called off), and Record in the player without a guide. */
@RunWith(AndroidJUnit4::class)
class CustomRecordingTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val context get() = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val graph get() = context.graph
    private val zone = TimeZone.getDefault()
    private fun recordings() = runBlocking { graph.db.recordings().observeAll().first() }

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking { recordings().forEach { Recordings.delete(context, it.id) } }
    }

    /** Starts Tiviate on [list] (the fixture list with its guide, or one without a guide). */
    private fun launch(list: String = "/list.m3u") {
        runBlocking {
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url(list), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, recordingAllowed = true, language = null) }
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
    }

    @After
    fun tearDown() {
        runBlocking { recordings().forEach { Recordings.delete(context, it.id) } }
        if (::scenario.isInitialized) scenario.close()
        fixtures.shutdown()
    }

    private fun focused(tag: String) = runCatching { rule.onNodeWithTag(tag).assertIsFocused() }.isSuccess

    /** A button's words (merged from its text inside). */
    private fun buttonText(tag: String): String =
        rule.onNodeWithTag(tag).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("")

    /** Presses [key] until [tag] has the focus. */
    private fun press(key: () -> Unit, tag: String, tries: Int = 8) {
        repeat(tries) { if (!focused(tag)) { key(); rule.waitForIdle() } }
        rule.onNodeWithTag(tag).assertIsFocused()
    }

    /** Options → Channels, hold OK on the channel playing (Aurora News) → Record at a time. */
    private fun openDialog() {
        launch()
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        press({ Remote.left() }, "option_channels", 20)
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("channel_panel") }
        rule.waitForIdle()
        Remote.longOk()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("sheet_record_time") }
        rule.waitForIdle()
        press({ Remote.down() }, "sheet_record_time")
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("custom_record_dialog") }
        rule.waitUntil(3_000) { focused("custom_record_day_next") }
    }

    /** From a row's › down to the buttons under the rows, then along them to [tag]. */
    private fun toButton(tag: String) {
        press({ Remote.down() }, "custom_record_length_next")
        Remote.down()
        rule.waitForIdle()
        repeat(4) { if (!focused(tag)) { Remote.left(); rule.waitForIdle() } }
        repeat(4) { if (!focused(tag)) { Remote.right(); rule.waitForIdle() } }
        rule.onNodeWithTag(tag).assertIsFocused()
    }

    @Test
    fun tomorrowAtTheSameTimeForAnHourAndAHalfShowsInRecordingsAndCanBeCalledOff() {
        val opened = System.currentTimeMillis()
        openDialog()
        val ready = System.currentTimeMillis()
        Remote.ok() // Day ›: Tomorrow
        rule.waitUntil(3_000) { rule.textOf("custom_record_day_value") == "Tomorrow" }
        press({ Remote.down() }, "custom_record_length_next")
        Remote.ok() // 1 h → 1 h 30 min
        rule.waitUntil(3_000) { rule.textOf("custom_record_length_value") == "1 h 30 min" }
        toButton("custom_record_book")
        Remote.ok()

        rule.waitUntil(5_000) { recordings().singleOrNull()?.status == RecordingStatus.SCHEDULED }
        val r = recordings().single()
        assertEquals("Aurora News", r.channelName)
        assertEquals("Aurora News", r.title)
        assertEquals(90 * 60_000L, r.stopMs - r.startMs)
        // The default start (the next 5 minute mark when the dialog opened), a day later, with no early minutes.
        val expected = listOf(opened, ready).map { at ->
            val d = CustomRecording.defaultStart(at, zone)
            CustomRecording.slot(at, d.copy(day = d.day + 1), 90, zone).startMs
        }
        assertTrue("start ${r.startMs} is one of $expected", r.startMs in expected)
        assertTrue(r.startMs > System.currentTimeMillis() + 23 * 3_600_000L)
        rule.waitUntil(5_000) {
            WorkManager.getInstance(context).getWorkInfosForUniqueWork(Recordings.workName(r.id)).get().singleOrNull()?.state == WorkInfo.State.ENQUEUED
        }

        // Recordings lists it as a guide booking would be, and Cancel calls it off.
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("channel_sheet") }
        repeat(3) { if (rule.onAllNodesWithTagExists("channel_panel") || rule.onAllNodesWithTagExists("options_panel")) { Remote.back(); rule.waitForIdle() } }
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_recordings") }
        rule.onNodeWithTag("rail_recordings").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("recording_cancel_0") }
        assertTrue(rule.textExists("Scheduled"))
        rule.onNodeWithTag("recording_cancel_0").activate()
        rule.waitUntil(5_000) { recordings().single().status == RecordingStatus.CANCELLED }
        rule.waitUntil(5_000) {
            WorkManager.getInstance(context).getWorkInfosForUniqueWork(Recordings.workName(r.id)).get().singleOrNull()?.state == WorkInfo.State.CANCELLED
        }
    }

    @Test
    fun nowRecordsAtOnceForTheLengthChosen() {
        openDialog()
        press({ Remote.down() }, "custom_record_length_next")
        press({ Remote.left() }, "custom_record_length_previous")
        Remote.ok(); Remote.ok(); Remote.ok() // 1 h → 45 → 30 → 15 min
        rule.waitUntil(3_000) { rule.textOf("custom_record_length_value") == "15 min" }
        // From ‹ the buttons are straight below: back to the row's › first, where toButton starts.
        press({ Remote.right() }, "custom_record_length_next")
        toButton("custom_record_now")
        Remote.ok()
        rule.waitUntil(3_000) { buttonText("custom_record_book").startsWith("Record now until") }
        val before = System.currentTimeMillis()
        press({ Remote.left() }, "custom_record_book")
        Remote.ok()
        rule.waitUntil(5_000) { recordings().isNotEmpty() }
        val after = System.currentTimeMillis()
        val r = recordings().single()
        assertTrue("starts now: ${r.startMs} in $before..$after", r.startMs in before..after)
        assertEquals(15 * 60_000L, r.stopMs - r.startMs)
    }

    @Test
    fun backClosesTheDialogWithoutBooking() {
        openDialog()
        Remote.ok() // Tomorrow
        rule.waitForIdle()
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("custom_record_dialog") }
        assertTrue("back in the channel menu", rule.onAllNodesWithTagExists("channel_sheet"))
        Thread.sleep(500)
        assertTrue(recordings().isEmpty())
        Remote.back()
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("channel_sheet") }
        assertTrue(recordings().isEmpty())
    }

    /** The player's Record on a channel with no guide asks how long (it was always an hour). */
    @Test
    fun recordInThePlayerWithoutAGuideAsksHowLong() {
        launch("/ts.m3u")
        Remote.down()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("options_panel") }
        rule.waitForIdle()
        press({ Remote.right() }, "option_record", 20)
        Remote.ok()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("record_length_dialog") }
        rule.waitUntil(3_000) { focused("choice_1 h") }
        assertTrue("nothing is booked before a length is picked", recordings().isEmpty())
        press({ Remote.up() }, "choice_15 min")
        val before = System.currentTimeMillis()
        Remote.ok()
        rule.waitUntil(5_000) { recordings().isNotEmpty() }
        val r = recordings().single()
        assertEquals("TS Channel", r.title)
        assertTrue(r.startMs >= before)
        assertEquals(15 * 60_000L, r.stopMs - r.startMs)
        rule.waitUntil(3_000) { !rule.onAllNodesWithTagExists("record_length_dialog") }
    }
}
