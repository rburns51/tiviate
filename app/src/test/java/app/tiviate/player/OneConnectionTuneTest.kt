package app.tiviate.player

import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.ChannelRepository
import app.tiviate.data.SettingsStore
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.record.RecordingConnections
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/** Sedate TV (dvr-connection): a recording holds the account's only connection; changing channel says so instead of cutting it. */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class OneConnectionTuneTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = SettingsStore.forFile(File(context.filesDir, "one-connection-${System.nanoTime()}.preferences_pb"))
    private val controller = PlayerController(context, OkHttpClient(), store, ChannelRepository(db), scope)

    @After
    fun tearDown() {
        RecordingConnections.release(99)
        controller.release()
        scope.cancel()
        db.close()
    }

    private fun channels(): Pair<ChannelEntity, ChannelEntity> = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        fun row(key: String, n: Int) = ChannelEntity(
            playlistId = pid, stableKey = key, number = n, name = key, groupName = null, logoUrl = null,
            streamUrl = "http://127.0.0.1:9/$key.ts", tvgId = null, tvgName = null, userAgent = null,
            referrer = null, epgRef = null, logoFallback = null, catchupDays = null, sortIndex = n, syncStamp = 1,
        )
        db.channels().insertAll(listOf(row("news", 1), row("sport", 2)))
        db.channels().byKey(pid, "news")!! to db.channels().byKey(pid, "sport")!!
    }

    @Test
    fun anotherChannelIsNotOpenedAndTheViewerIsToldWhy() {
        val (news, sport) = channels()
        controller.tune(news, null)
        RecordingConnections.hold(99, news.playlistId, news.streamUrl, limit = 1)
        val started = controller.engine.startCount
        val told = scope.async { withTimeoutOrNull(5_000) { controller.notices.first() } }
        shadowOf(Looper.getMainLooper()).idle()
        controller.tune(sport, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the recorded channel stays", "news", controller.current.value?.stableKey)
        assertEquals("no new connection", started, controller.engine.startCount)
        while (!told.isCompleted) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertEquals("Your provider allows one connection, and a recording is using it.", runBlocking { told.await() })

        // Once the recording ends, the channel opens as usual.
        RecordingConnections.release(99)
        controller.tune(sport, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("sport", controller.current.value?.stableKey)
    }
}
