package app.tiviate.data.record

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import app.tiviate.TiviateApp
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The runner on a real database and settings: it deletes only rules Settings has shown, and says why. */
@RunWith(AndroidJUnit4::class)
class AutoDeleteRunnerTest {
    private val app = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val dao get() = app.graph.db.recordings()
    private val day = 86_400_000L

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        RecordingsLibraryStore.clearNotices(app)
        AutoDeleteRunner.playing.clear()
    }

    @After
    fun tearDown() {
        AutoDeleteRunner.playing.clear()
    }

    private fun made(title: String, ageDays: Long): Pair<Long, File> = runBlocking {
        val folder = Recordings.folder(app, null)
        val start = System.currentTimeMillis() - ageDays * day
        val id = dao.insert(RecordingEntity(playlistId = 1, stableKey = "k", channelName = "Ch", title = title, startMs = start, stopMs = start + 60_000, status = RecordingStatus.DONE))
        val file = File(folder, "$id.ts").apply { writeBytes(ByteArray(188)) }
        dao.setFile(id, file.path, file.length())
        id to file
    }

    private fun ids() = runBlocking { dao.observeAll().first().map { it.id }.toSet() }

    @Test
    fun rulesNotShownInSettingsDeleteNothing() = runBlocking {
        val (old, file) = made("Old", 40)
        app.graph.settings.update { it.copy(autoDeleteAfterDays = 30) } // as a restored backup would
        assertTrue(AutoDeleteRunner.run(app).isEmpty())
        assertTrue(old in ids())
        assertTrue(file.exists())
    }

    @Test
    fun shownRulesDeleteAndLeaveANotice() = runBlocking {
        val (old, oldFile) = made("Old", 40)
        val (keep, keepFile) = made("Treasure", 50)
        val (playing, _) = made("On screen", 60)
        val (fresh, _) = made("Fresh", 2)
        RecordingsLibraryStore.setKept(app, keep, true)
        AutoDeleteRunner.playing += playing
        app.graph.settings.update { it.copy(autoDeleteAfterDays = 30) }
        RecordingsLibraryStore.agree(app, AutoDeleteRunner.rulesOf(app.graph.settings.settings.first()))

        val done = AutoDeleteRunner.run(app)

        assertEquals(listOf(old), done.map { it.recording.id })
        assertFalse(old in ids())
        assertFalse("its file goes too", oldFile.exists())
        assertTrue(keep in ids() && keepFile.exists())
        assertTrue(playing in ids() && fresh in ids())
        val notice = RecordingsLibraryStore.notices(app).first()
        assertEquals("Old", notice.title)
        assertEquals(AutoDelete.Reason.OlderThan(30), notice.reason)
    }

    @Test
    fun aKeepMarkIsForgottenWhenItsRecordingIsGone() = runBlocking {
        val (id, _) = made("Gone soon", 1)
        RecordingsLibraryStore.setKept(app, id, true)
        assertTrue(id in RecordingsLibraryStore.kept(app))
        dao.delete(id)
        RecordingsLibraryStore.forgetKept(app, ids())
        assertFalse(id in RecordingsLibraryStore.kept(app))
    }
}
