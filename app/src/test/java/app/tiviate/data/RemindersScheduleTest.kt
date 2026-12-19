package app.tiviate.data

import android.app.NotificationManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import app.tiviate.TiviateApp
import app.tiviate.data.backup.Backup
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.ui.settings.restoreJson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.File

/** Reminders that arrive through a restore or a sync are scheduled; ones removed elsewhere don't fire. */
@RunWith(AndroidJUnit4::class)
class RemindersScheduleTest {

    private val app = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val source = Room.inMemoryDatabaseBuilder(app, TiviateDatabase::class.java).allowMainThreadQueries().build()
    private val hour = 3_600_000L
    private val future = Reminder(System.currentTimeMillis() + 2 * hour, 1, "news", "Evening news", "News 24")
    private val past = Reminder(System.currentTimeMillis() - 10 * 60_000L, 1, "news", "Morning news", "News 24")

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).build())
    }

    @After
    fun tearDown() = source.close()

    private fun work(key: String): List<WorkInfo> = WorkManager.getInstance(app).getWorkInfosForUniqueWork(key).get()

    private fun pending(key: String) = work(key).any { it.state == WorkInfo.State.ENQUEUED }

    /** Another device's (or an older backup's) setup holding [reminders]. */
    private fun setupWith(vararg reminders: Reminder): String = runBlocking {
        val settings = SettingsStore.forFile(File(app.filesDir, "reminders-source-${System.nanoTime()}.preferences_pb"))
        settings.update { it.copy(reminders = reminders.mapTo(HashSet(), Reminders::encode)) }
        Backup(source, settings, "0.1.0").snapshot()
    }

    @Test
    fun aRestoredReminderIsScheduled() = runBlocking {
        restoreJson(app.graph, setupWith(future, past))

        assertEquals(setOf(future.key, past.key), Reminders.keys(app.graph.settings.settings.first()))
        assertTrue("the coming programme's reminder is scheduled", pending(future.key))
        assertTrue("a programme that already started is not", work(past.key).isEmpty())
    }

    @Test
    fun aSyncedReminderIsScheduled() = runBlocking {
        app.graph.deviceSync.side.apply(setupWith(future))

        assertEquals(setOf(future.key), Reminders.keys(app.graph.settings.settings.first()))
        assertTrue("the synced reminder is scheduled", pending(future.key))
    }

    @Test
    fun aReminderRemovedOnTheOtherDeviceIsCancelledHere() = runBlocking {
        val channel = ChannelEntity(
            playlistId = future.playlistId, stableKey = future.stableKey, number = 1, name = future.channelName, groupName = "News", logoUrl = null,
            streamUrl = "http://h/news.ts", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null,
            logoFallback = null, catchupDays = null, sortIndex = 0, syncStamp = 1, originalName = future.channelName,
        )
        assertTrue(Reminders.toggle(app, app.graph.settings, channel, future.title, future.startMs))
        assertTrue(pending(future.key))

        app.graph.deviceSync.side.apply(setupWith())

        assertTrue(Reminders.keys(app.graph.settings.settings.first()).isEmpty())
        assertTrue("no longer scheduled", work(future.key).none { it.state == WorkInfo.State.ENQUEUED })
    }

    @Test
    fun aDueReminderThatIsNoLongerStoredShowsNothing() = runBlocking {
        val manager = app.getSystemService(NotificationManager::class.java)
        worker(future).doWork()
        assertNull(app.graph.reminderDue.value)
        assertTrue("removed elsewhere: no notification", shadowOf(manager).allNotifications.isEmpty())

        // Still stored: it shows (so the check above is not empty by accident).
        app.graph.settings.update { it.copy(reminders = setOf(Reminders.encode(future))) }
        worker(future).doWork()
        assertTrue(app.graph.reminderDue.value == future || shadowOf(manager).allNotifications.size == 1)
        assertTrue(Reminders.keys(app.graph.settings.settings.first()).isEmpty())
    }

    @Test
    fun aReminderSetDuringASyncKeepsItsWork() = runBlocking {
        val channel = ChannelEntity(
            playlistId = future.playlistId, stableKey = future.stableKey, number = 1, name = future.channelName, groupName = "News", logoUrl = null,
            streamUrl = "http://h/news.ts", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null,
            logoFallback = null, catchupDays = null, sortIndex = 0, syncStamp = 1, originalName = future.channelName,
        )
        // The sync read the settings, then the viewer pressed Remind me before it rescheduled.
        val seenBySync = app.graph.settings.settings.first()
        assertTrue(Reminders.toggle(app, app.graph.settings, channel, future.title, future.startMs))
        Reminders.reschedule(app, seenBySync)

        assertTrue(future.key in Reminders.keys(app.graph.settings.settings.first()))
        assertTrue("the new reminder is still scheduled", pending(future.key))
    }

    @Test
    fun aReminderThatAlreadyShowedDoesNotShowAgainAfterASync() = runBlocking {
        // Inside its lead time: it already showed here, but the other device's setup still lists it.
        val soon = Reminder(System.currentTimeMillis() + 30_000L, 1, "news", "Evening news", "News 24")
        app.graph.settings.update { it.copy(reminders = setOf(Reminders.encode(soon))) }
        worker(soon).doWork()
        app.graph.reminderDue.value = null

        app.graph.deviceSync.side.apply(setupWith(soon))

        assertTrue("not scheduled again", work(soon.key).isEmpty())
        assertNull(app.graph.reminderDue.value)
    }

    private fun worker(r: Reminder) =
        TestListenableWorkerBuilder<ReminderWorker>(app).setInputData(workDataOf(ReminderWorker.KEY to Reminders.encode(r))).build()
}
