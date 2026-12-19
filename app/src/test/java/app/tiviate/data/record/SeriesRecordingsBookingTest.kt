package app.tiviate.data.record

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.tiviate.TiviateApp
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Record series is booked by the background update too, and two booking passes at once book an airing once. */
@RunWith(AndroidJUnit4::class)
class SeriesRecordingsBookingTest {

    private val app = ApplicationProvider.getApplicationContext<TiviateApp>()
    private val db get() = app.graph.db
    private val h = 3_600_000L
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

    /** A channel with "Bluey" in one and in three hours, and a rule to record every Bluey on it. The playlist is off: the update fetches nothing. */
    private suspend fun seed(rule: Boolean = true): SeriesRecordings.Rule {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u", enabled = false))
        val sid = db.epg().insertSource(EpgSourceEntity(url = "g", name = "G", origin = EpgOrigin.MANUAL))
        val ref = "$sid:kids"
        db.channels().insertAll(
            listOf(
                ChannelEntity(
                    playlistId = pid, stableKey = "k", number = 1, name = "Kids", groupName = null, logoUrl = null, streamUrl = "s",
                    tvgId = "kids", tvgName = null, userAgent = null, referrer = null, epgRef = ref, logoFallback = null,
                    catchupDays = null, sortIndex = 0, syncStamp = 0,
                ),
            ),
        )
        db.epg().insertProgrammes(
            listOf(h, 3 * h).map { ProgrammeEntity(sourceId = sid, epgRef = ref, startMs = now + it, stopMs = now + it + h / 2, title = "Bluey", generation = 0) },
        )
        val r = SeriesRecordings.Rule(pid, "k", "Bluey", skipRepeats = false)
        if (rule) app.graph.settings.update { it.copy(seriesRecordings = setOf(r.stored)) }
        return r
    }

    private suspend fun booked(rule: SeriesRecordings.Rule) =
        db.recordings().forChannel(rule.playlistId, rule.stableKey).filter { it.status == RecordingStatus.SCHEDULED }.map { it.startMs - now }.sorted()

    @Test
    fun theBackgroundUpdateBooksTheComingAirings() = runBlocking {
        val rule = seed()
        val result = TestListenableWorkerBuilder<SyncWorker>(app).build().doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(listOf(h, 3 * h), booked(rule))
    }

    @Test
    fun twoBookingPassesAtOnceBookAnAiringOnce() = runBlocking {
        val rule = seed()
        List(8) { async(Dispatchers.IO) { SeriesRecordings.bookDue(app, now) } }.awaitAll()
        assertEquals(listOf(h, 3 * h), booked(rule))
    }

    @Test
    fun noRuleOrRecordingTurnedOffBooksNothing() = runBlocking {
        val rule = seed(rule = false)
        TestListenableWorkerBuilder<SyncWorker>(app).build().doWork()
        assertEquals("no rule", emptyList<Long>(), booked(rule))

        app.graph.settings.update { it.copy(seriesRecordings = setOf(rule.stored), recordingAllowed = false) }
        TestListenableWorkerBuilder<SyncWorker>(app).build().doWork()
        assertEquals("recording turned off", emptyList<Long>(), booked(rule))
    }

    @Test
    fun aRuleWhoseChannelLeftThePlaylistIsSkipped() = runBlocking {
        val rule = seed()
        val gone = SeriesRecordings.Rule(rule.playlistId, "gone", "Bluey", skipRepeats = false)
        app.graph.settings.update { it.copy(seriesRecordings = setOf(gone.stored, rule.stored)) }
        assertEquals(ListenableWorker.Result.success(), TestListenableWorkerBuilder<SyncWorker>(app).build().doWork())
        assertEquals(listOf(h, 3 * h), booked(rule))
    }
}
