package app.tiviate

import android.view.KeyEvent
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SyncProgress
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.record.Recordings
import app.tiviate.data.record.RecordingsLibraryStore
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Sedate TV: Recordings' order, Keep, and deleting several at once with the remote. */
@RunWith(AndroidJUnit4::class)
class RecordingsLibraryTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var fixtures: FixtureServer
    private lateinit var scenario: ActivityScenario<MainActivity>
    private val context get() = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val graph get() = context.graph
    private fun recordings() = runBlocking { graph.db.recordings().observeAll().first() }
    private val day = 86_400_000L

    /** A finished recording [ageDays] old, with a small file. */
    private fun made(title: String, ageDays: Long, bytes: Int): Long = runBlocking {
        val start = System.currentTimeMillis() - ageDays * day
        val id = graph.db.recordings().insert(RecordingEntity(playlistId = 1, stableKey = "k", channelName = "Aurora News", title = title, startMs = start, stopMs = start + 1_800_000, status = RecordingStatus.DONE))
        val file = File(Recordings.folder(context, null), "library-$id.ts").apply { writeBytes(ByteArray(bytes)) }
        graph.db.recordings().setFile(id, file.path, file.length())
        id
    }

    @Before
    fun setUp() {
        fixtures = FixtureServer().start()
        runBlocking {
            recordings().forEach { Recordings.delete(context, it.id) }
            val id = graph.playlists.addM3uUrl("Fixture", fixtures.url("/list.m3u"), null, null)
            graph.playlists.sync(id).first { it is SyncProgress.Done || it is SyncProgress.Failed }
            graph.settings.update { it.copy(activePlaylistId = id, startFullscreen = true, recordingsSort = "NEWEST") }
        }
        made("Middle show", 2, 188 * 10)
        made("Newest show", 1, 188 * 5)
        made("Oldest show", 3, 188 * 20)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitUntil(15_000) { graph.player.engine.state.value.isPlaying }
        rule.waitForIdle()
        openRecordings()
    }

    @After
    fun tearDown() {
        runBlocking { recordings().forEach { Recordings.delete(context, it.id) } }
        scenario.close()
        fixtures.shutdown()
    }

    private fun openRecordings() {
        Remote.right()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("guide_screen") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("guide_groups") }
        rule.waitForIdle()
        Remote.left()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("rail_recordings") }
        rule.waitForIdle()
        rule.onNodeWithTag("rail_recordings").activate()
        rule.waitUntil(5_000) { rule.onAllNodesWithTagExists("recordings_screen") }
        rule.waitForIdle()
    }

    @Test
    fun holdingOkTicksARecordingAndOneQuestionDeletesTheTicked() {
        // The newest is first and focused: hold OK on its Play.
        Remote.hold(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("recordings_selected_count") }
        assertTrue(rule.textExists("1 selected"))
        Remote.down() // the middle one
        rule.waitForIdle()
        Remote.ok()
        rule.waitUntil(3_000) { rule.textExists("2 selected") }

        rule.onNodeWithTag("recordings_delete_selected").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("recordings_confirm") }
        assertTrue(rule.textExists("Delete 2 recordings?"))
        rule.onNodeWithTag("recordings_confirm_delete").activate()
        rule.waitUntil(5_000) { recordings().size == 1 }
        assertEquals("Oldest show", recordings().single().title)
    }

    @Test
    fun backLeavesSelectModeWithoutDeleting() {
        rule.onNodeWithTag("recordings_select").activate()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("recordings_selected_count") }
        rule.onNodeWithTag("recordings_select_all").activate()
        rule.waitUntil(3_000) { rule.textExists("3 selected") }
        Remote.back()
        rule.waitUntil(3_000) { rule.onAllNodesWithTagExists("recordings_select") }
        assertEquals(3, recordings().size)
    }

    @Test
    fun theOrderChangesAndIsRemembered() {
        rule.onNodeWithTag("recording_0").assert(hasAnyDescendant(hasText("Newest show")))
        rule.onNodeWithTag("recordings_sort").activate() // Newest → Oldest
        rule.waitUntil(3_000) { runBlocking { graph.settings.settings.first().recordingsSort } == "OLDEST" }
        rule.waitForIdle()
        rule.onNodeWithTag("recording_0").assert(hasAnyDescendant(hasText("Oldest show")))
        rule.onNodeWithTag("recordings_sort").activate() // → Name
        rule.onNodeWithTag("recordings_sort").activate() // → Size
        rule.waitUntil(3_000) { runBlocking { graph.settings.settings.first().recordingsSort } == "SIZE" }
        rule.waitForIdle()
        rule.onNodeWithTag("recording_0").assert(hasAnyDescendant(hasText("Oldest show"))) // the biggest file
    }

    @Test
    fun keepMarksARecording() {
        val newest = recordings().first { it.title == "Newest show" }.id
        rule.onNodeWithTag("recording_keep_0").activate()
        rule.waitUntil(3_000) { newest in RecordingsLibraryStore.kept(context) }
        rule.waitUntil(3_000) { rule.textExists("Kept") }
    }
}
