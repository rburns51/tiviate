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
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/** Sedate reddit-fixes (B2): the controller with "Always open channels in another player" on. */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class ExternalHandOffTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = SettingsStore.forFile(File(context.filesDir, "handoff-${System.nanoTime()}.preferences_pb"))
    private val controller = PlayerController(context, OkHttpClient(), store, ChannelRepository(db), scope)

    @After
    fun tearDown() {
        controller.release()
        scope.cancel()
        db.close()
    }

    private fun settle(condition: () -> Boolean = { true }) {
        val deadline = System.currentTimeMillis() + 5_000
        do {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        } while (!condition() && System.currentTimeMillis() < deadline)
    }

    private fun channel(key: String): ChannelEntity = runBlocking {
        val pid = db.playlists().insert(PlaylistEntity(name = "P$key", type = PlaylistType.M3U_URL, url = "u"))
        db.channels().insertAll(
            listOf(
                ChannelEntity(
                    playlistId = pid, stableKey = key, number = 1, name = "Channel $key", groupName = null, logoUrl = null,
                    streamUrl = "http://127.0.0.1:9/$key.ts", tvgId = null, tvgName = null, userAgent = null,
                    referrer = null, epgRef = null, logoFallback = null, catchupDays = null, sortIndex = 1, syncStamp = 1,
                ),
            ),
        )
        db.channels().byKey(pid, key)!!
    }

    private fun alwaysExternal() {
        runBlocking { store.update { it.copy(alwaysExternalPlayer = true) } }
        settle { controller.alwaysExternal }
    }

    @Test
    fun aPickGoesToTheOtherPlayerAndNothingPlaysHere() {
        alwaysExternal()
        val a = channel("a")
        controller.tune(a, null, TuneOrigin.VIEWER)
        settle()
        assertEquals("a", controller.current.value?.stableKey)
        assertNull("Tiviate's own player is not playing it", controller.engine.state.value.channelKey)
        assertEquals(0, controller.engine.startCount)
        val opened = shadowOf(context as android.app.Application).nextStartedActivity
        assertTrue("an intent went to another app", opened != null)
    }

    @Test
    fun comingBackFromTheOtherPlayerDoesNotStartTheChannelHere() {
        alwaysExternal()
        val a = channel("a")
        controller.tune(a, null, TuneOrigin.VIEWER)
        settle()
        controller.handedOut = a // the picker or the other app took it (Robolectric resolves no app)
        controller.onAppHidden()
        controller.foreground = true
        assertTrue(controller.resumeAfterHidden())
        settle()
        assertEquals(Outside.Why.RETURNED, controller.outside.value?.why)
        assertEquals(0, controller.engine.startCount)
        // "Watch here" plays it in Tiviate's own player, and the card goes.
        controller.tune(a, null, TuneOrigin.WATCH_HERE)
        settle { controller.engine.startCount > 0 }
        assertNull(controller.outside.value)
        assertEquals("a", controller.engine.state.value.channelKey)
    }

    @Test
    fun theAppsOwnStartWaitsForTheViewer() {
        alwaysExternal()
        controller.tune(channel("b"), null, TuneOrigin.START)
        settle()
        assertEquals(Outside.Why.START, controller.outside.value?.why)
        assertEquals(0, controller.engine.startCount)
    }

    @Test
    fun withTheSettingOffEveryOriginPlaysHere() {
        val c = channel("c")
        controller.tune(c, null, TuneOrigin.START)
        settle { controller.engine.startCount > 0 }
        assertNull(controller.outside.value)
        assertEquals("c", controller.engine.state.value.channelKey)
    }
}
