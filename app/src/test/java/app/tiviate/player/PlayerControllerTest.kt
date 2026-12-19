package app.tiviate.player

import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.ChannelRepository
import app.tiviate.data.Parental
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PlayerControllerTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries().build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = SettingsStore.forFile(File(context.filesDir, "controller-${System.nanoTime()}.preferences_pb"))
    private val controller = PlayerController(context, OkHttpClient(), store, ChannelRepository(db), scope)

    @After
    fun tearDown() {
        controller.release()
        scope.cancel()
        db.close()
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test
    fun playingChannelPicksUpItsResyncedRow() {
        val channel = runBlocking {
            val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
            db.channels().insertAll(
                listOf(
                    ChannelEntity(
                        playlistId = pid, stableKey = "k", number = 1, name = "A", groupName = null, logoUrl = null,
                        streamUrl = "http://127.0.0.1:9/a.ts?token=old", tvgId = null, tvgName = null, userAgent = null,
                        referrer = null, epgRef = null, logoFallback = null, catchupDays = null, sortIndex = 1, syncStamp = 1,
                    ),
                ),
            )
            db.channels().byKey(pid, "k")!!
        }
        controller.tune(channel, null)

        // A resync rotates the stream token, then the guide links the channel.
        db.channels().upsertBlocking(channel.playlistId, listOf(channel.copy(id = 0, streamUrl = "http://127.0.0.1:9/a.ts?token=new", syncStamp = 2)))
        runBlocking { db.channels().setEpg(channel.id, "1:a", null) }

        waitFor { controller.current.value?.epgRef == "1:a" && controller.engine.currentUrl?.endsWith("token=new") == true }
        assertEquals("banner needs the fresh guide link", "1:a", controller.current.value?.epgRef)
        assertEquals("reconnects must use the fresh token", "http://127.0.0.1:9/a.ts?token=new", controller.engine.currentUrl)
    }

    private val base = "http://127.0.0.1:9"

    private fun playlist(name: String) = runBlocking { db.playlists().insert(PlaylistEntity(name = name, type = PlaylistType.M3U_URL, url = "u")) }

    /** Links without an extension: the engine's .ts/.m3u8 fallback never changes them. */
    private fun row(pid: Long, key: String, name: String, tvgId: String?, path: String): ChannelEntity = runBlocking {
        val n = db.channels().count(pid)
        db.channels().insertAll(
            listOf(
                ChannelEntity(
                    playlistId = pid, stableKey = key, number = n + 1, name = name, groupName = null, logoUrl = null, streamUrl = base + path,
                    tvgId = tvgId, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                    catchupDays = null, sortIndex = n, syncStamp = 1,
                ),
            ),
        )
        db.channels().byKey(pid, key)!!
    }

    /** Mine: News One (its link fails) and another channel. Backup: News One again, under the same stable key. */
    private fun lineup(): Triple<ChannelEntity, ChannelEntity, ChannelEntity> {
        val mine = playlist("Mine")
        return Triple(
            row(mine, "k", "News One", "news.uk", "/own"),
            row(mine, "k2", "Other", null, "/other"),
            row(playlist("Backup"), "k", "UK: News One HD", "NEWS.UK", "/copy"),
        )
    }

    private fun giveUp() = controller.engine.gaveUp(PlaybackIssue.CHANNEL_UNAVAILABLE, "HTTP 404")

    /**
     * Saves a settings change and lets the controller pick it up. Not with runBlocking on the main thread: DataStore
     * runs each update in its caller's context, so a tune's queued lastChannelKey save needs the main looper first.
     */
    private fun change(transform: (AppSettings) -> AppSettings) {
        var saved = false
        scope.launch { store.update(transform); saved = true }
        waitFor { saved }
        repeat(5) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
    }

    /** GitHub #86: leaving the app while a channel loaded, then coming back, left "Tap a channel" and no channel. */
    @Test
    fun theChannelLeftForAnotherAppPlaysAgainOnReturn() {
        val (own, _, _) = lineup()
        controller.tune(own, null)
        controller.onAppHidden()
        assertNull("the connection is freed while away", controller.current.value)
        controller.foreground = true
        assertTrue(controller.resumeAfterHidden())
        assertEquals(own.id, controller.current.value?.id)
        assertEquals("$base/own", controller.engine.currentUrl)
        assertFalse("only once", controller.resumeAfterHidden())
    }

    @Test
    fun aChannelThatGivesUpPlaysFromAnotherPlaylistAndKeepsItsPlace() {
        val (own, _, copy) = lineup()
        controller.tune(own, null)
        giveUp()
        controller.engine.state.value.let {
            assertNull("no error card while the other playlists are searched", it.issue)
            assertTrue("the spinner stays", it.isBuffering)
        }
        waitFor { controller.engine.currentUrl == "$base/copy" }
        assertEquals("$base/copy", controller.engine.currentUrl)
        assertEquals("the viewer's channel stays the channel", own.id, controller.current.value?.id)
        assertEquals("Backup", controller.playingFrom.value?.playlist?.name)
        assertEquals("${copy.playlistId}:k", controller.engine.state.value.channelKey)
        waitFor { runBlocking { store.settings.first() }.lastChannelKey != null }
        assertEquals("k", runBlocking { store.settings.first() }.lastChannelKey)

        // A resync of the viewer's row must not put its dead link into the copy's request.
        db.channels().upsertBlocking(own.playlistId, listOf(own.copy(id = 0, streamUrl = "$base/own?token=new", syncStamp = 2)))
        waitFor { controller.current.value?.streamUrl == "$base/own?token=new" }
        assertEquals("$base/own?token=new", controller.current.value?.streamUrl)
        assertEquals("$base/copy", controller.engine.currentUrl)

        val starts = controller.engine.startCount
        controller.tune(own, null)
        assertEquals("re-tuning the channel while a copy plays doesn't reconnect", starts, controller.engine.startCount)
    }

    @Test
    fun aRememberedCopyPlaysAtOnceAndTryAgainStartsFromTheOwnLink() {
        val (own, other, copy) = lineup()
        controller.tune(own, null)
        giveUp()
        waitFor { controller.engine.currentUrl == "$base/copy" }
        controller.tune(other, null)
        assertEquals("$base/other", controller.engine.currentUrl)
        assertNull(controller.playingFrom.value)

        controller.tune(own, null)
        assertEquals("no second wait for the dead link", "$base/copy", controller.engine.currentUrl)
        assertEquals("Backup", controller.playingFrom.value?.playlist?.name)

        // The copy's token rotated: the fresh row from a new lookup plays.
        db.channels().upsertBlocking(copy.playlistId, listOf(copy.copy(id = 0, streamUrl = "$base/copy?token=new", syncStamp = 2)))
        giveUp()
        waitFor { controller.engine.currentUrl == "$base/copy?token=new" }
        assertEquals("$base/copy?token=new", controller.engine.currentUrl)

        giveUp()
        waitFor { controller.engine.currentUrl == "$base/own" }
        assertEquals("the own link once more, last", "$base/own", controller.engine.currentUrl)
        assertNull(controller.playingFrom.value)

        giveUp()
        waitFor { controller.engine.state.value.issue != null }
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, controller.engine.state.value.issue)
        assertTrue(controller.engine.state.value.issueDetail.orEmpty(), controller.engine.state.value.issueDetail.orEmpty().contains("Backup: HTTP 404"))

        controller.retry()
        assertEquals("Try again starts from the own link", "$base/own", controller.engine.currentUrl)
        assertNull(controller.engine.state.value.issue)
        giveUp()
        waitFor { controller.engine.currentUrl == "$base/copy?token=new" }
        assertEquals("$base/copy?token=new", controller.engine.currentUrl)
    }

    @Test
    fun withNothingUsableLeftTheErrorCardSaysWhatWasTried() {
        val mine = playlist("Mine")
        val own = row(mine, "k", "News One", "news.uk", "/own")
        val other = row(mine, "k2", "Other", null, "/other")
        controller.tune(own, null)
        giveUp()
        waitFor { controller.engine.state.value.issue != null }
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, controller.engine.state.value.issue)
        assertEquals("HTTP 404", controller.engine.state.value.issueDetail)
        assertNull(controller.playingFrom.value)

        // A copy the viewer locked never plays, and never asks for the PIN.
        val backup = playlist("Backup")
        row(backup, "k", "News One", "news.uk", "/copy")
        change { it.copy(pinHash = Parental.hash("1234"), lockedChannels = setOf("$backup:k")) }
        controller.tune(other, null)
        controller.tune(own, null)
        giveUp()
        waitFor { controller.engine.state.value.issue != null }
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, controller.engine.state.value.issue)
        assertEquals("$base/own", controller.engine.currentUrl)
        assertNull(controller.pinRequest.value)

        change { it.copy(failoverToOtherPlaylists = false) }
        assertFalse("setting off: the error card as before", controller.engine.onGiveUp!!(PlaybackIssue.CHANNEL_UNAVAILABLE, null))
        change { it.copy(failoverToOtherPlaylists = true) }
        controller.playVod("$base/film", "f", 0, null)
        assertFalse("films don't fail over", controller.engine.onGiveUp!!(PlaybackIssue.CHANNEL_UNAVAILABLE, null))
    }

    /**
     * Two playlists from one provider give a channel the same stable key. Picking the other playlist's copy is a
     * real switch: it plays that copy, and "last channel" goes back to the first one.
     */
    @Test
    fun theSameKeyFromAnotherPlaylistIsAnotherChannel() {
        val (mine, _, backup) = lineup()
        controller.tune(mine, null)
        controller.tune(backup, null)

        assertEquals("the other playlist's copy is playing", backup.id, controller.current.value?.id)
        assertEquals("$base/copy", controller.engine.currentUrl)
        assertEquals("last channel goes back to the first playlist's copy", mine.id, controller.previous.value?.id)
    }

    /**
     * "Can't reach the stream" says Tiviate keeps trying automatically. The engine's own schedule ends at the card (it
     * stops the player, freeing the provider's connection): ten minutes later nothing has been tried again by itself.
     */
    @Test
    fun afterTheNoConnectionCardTheEngineNeverReconnectsByItself() {
        change { it.copy(failoverToOtherPlaylists = false) }
        val own = row(playlist("Mine"), "k", "News One", "news.uk", "/own")
        controller.tune(own, null)
        controller.engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(PlaybackIssue.NO_CONNECTION, controller.engine.state.value.issue)
        val starts = controller.engine.startCount
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(10))
        assertEquals("the card stays", PlaybackIssue.NO_CONNECTION, controller.engine.state.value.issue)
        assertEquals("only the card's Try again starts a connection", starts, controller.engine.startCount)
    }

    /** The card's automatic Try again: the same path as the button, one connection at a time, slower each time. */
    @Test
    fun theNoConnectionCardTriesAgainByItselfSlowerEachTime() {
        change { it.copy(failoverToOtherPlaylists = false) }
        val mine = playlist("Mine")
        val own = row(mine, "k", "News One", "news.uk", "/own")
        val other = row(mine, "k2", "Other", null, "/other")
        controller.tune(own, null)
        assertNull("nothing to wait for while it plays or loads", controller.keepTryingPauseMs())
        assertFalse(controller.retryAutomatically())

        controller.engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(15_000L, controller.keepTryingPauseMs())
        val starts = controller.engine.startCount
        assertTrue(controller.retryAutomatically())
        assertEquals("one new connection, as from Try again", starts + 1, controller.engine.startCount)
        assertNull("the card goes while it connects", controller.engine.state.value.issue)
        assertFalse("never a second connection while one is being tried", controller.retryAutomatically())
        assertEquals(starts + 1, controller.engine.startCount)

        controller.engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        assertEquals("the card came back: the next pause is longer, not 15 s again", 30_000L, controller.keepTryingPauseMs())
        controller.retry() // the viewer's own Try again doesn't count as a step
        controller.engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(30_000L, controller.keepTryingPauseMs())

        controller.engine.onPlaying?.invoke()
        assertEquals("it played: starts over", 15_000L, controller.keepTryingPauseMs())
        controller.retryAutomatically()
        controller.engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        controller.tune(other, null)
        controller.engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        assertEquals("another channel starts over", 15_000L, controller.keepTryingPauseMs())

        // Only "Can't reach the stream" promises it; and never behind the TV's home screen.
        controller.engine.showIssue(PlaybackIssue.ACCOUNT_BUSY, null)
        assertNull(controller.keepTryingPauseMs())
        assertFalse(controller.retryAutomatically())
        controller.engine.showIssue(PlaybackIssue.NO_CONNECTION, null)
        controller.foreground = false
        val before = controller.engine.startCount
        assertFalse(controller.retryAutomatically())
        assertEquals(before, controller.engine.startCount)
    }

    /** A locked channel whose unlock ran out is not reconnected behind the viewer's back (nor does it ask for the PIN). */
    @Test
    fun theCardNeverReconnectsALockedChannelOnceTheUnlockEnded() {
        change { it.copy(failoverToOtherPlaylists = false) }
        val mine = playlist("Mine")
        val own = row(mine, "k", "News One", "news.uk", "/own")
        change { it.copy(pinHash = Parental.hash("1234"), lockedChannels = setOf("$mine:k")) }
        controller.unlock()
        controller.tune(own, null)
        assertEquals("$base/own", controller.engine.currentUrl)
        controller.engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        controller.unlocked.value = false // "Stay unlocked" ran out while the card showed
        val starts = controller.engine.startCount
        assertFalse(controller.retryAutomatically())
        assertEquals(starts, controller.engine.startCount)
        assertNull(controller.pinRequest.value)
        controller.unlock()
        assertTrue("unlocked again: it tries", controller.retryAutomatically())
    }

    @Test
    fun aTimedUnlockOutlivesLeavingTheScreen() {
        controller.unlock()
        controller.onAppHidden()
        org.junit.Assert.assertFalse("by default the PIN is asked again", controller.unlocked.value)
        kotlinx.coroutines.runBlocking { store.update { it.copy(unlockMinutes = 30) } }
        waitFor { controller.unlock(); controller.unlockedUntil > 0 }
        controller.onAppHidden()
        org.junit.Assert.assertTrue(controller.unlocked.value)
    }

    /** Moves the clock on [seconds] a second at a time, letting each history write (on Room's thread) come back. */
    private fun advance(seconds: Int) = repeat(seconds) {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        Thread.sleep(20)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun watchedSec(channel: ChannelEntity): Int =
        runBlocking { db.history().entry(channel.playlistId, channel.stableKey) }?.totalWatchSec ?: 0

    /**
     * Watching a past programme from the archive kept adding a minute of watch time every minute to the live channel
     * watched before it (and put that channel's live programmes into "Programmes you watched"), for as long as the
     * archive played. Live history starts again once the archive ends and the channel plays live.
     */
    @Test
    fun anArchivedProgrammeAddsNoWatchTimeToTheLiveChannelLeftBehind() {
        val mine = playlist("Mine")
        val live = row(mine, "y", "Live One", null, "/live")
        val archive = row(mine, "x", "Archive One", null, "/archive").let { x ->
            x.copy(catchupType = "shift", catchupDays = 7).also { db.channels().updateAllBlocking(listOf(it)) }
        }
        change { it.copy(recentDelaySec = 1) }

        controller.tune(live, null)
        advance(3)
        waitFor { watchedSec(live) > 0 }
        val before = watchedSec(live)
        assertEquals("the live channel is in Recent after the delay", 1, before)

        val now = System.currentTimeMillis()
        val pl = runBlocking { db.playlists().get(mine) }
        assertTrue(controller.playCatchup(archive, pl, "Yesterday's news", now - 2 * 3_600_000L, now - 3_600_000L))
        advance(65)
        assertEquals("no watch time for the live channel while the archive plays", before, watchedSec(live))

        // The archive ends: the channel carries on live, and its watch time counts from then on.
        assertTrue(controller.engine.onEnded!!())
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(controller.catchup.value)
        advance(65)
        waitFor { watchedSec(archive) >= 61 }
        assertEquals("live history resumes after the archive", 61, watchedSec(archive))
        assertEquals(before, watchedSec(live))
    }
}
