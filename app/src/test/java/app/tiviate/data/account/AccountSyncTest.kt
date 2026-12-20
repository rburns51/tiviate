package app.tiviate.data.account

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.Profiles
import app.tiviate.data.SettingsStore
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.FavoriteEntity
import app.tiviate.data.db.HistoryEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.TiviateDatabase
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The account sync between TVs through a server that follows the contract (FakeSedateServer). */
@RunWith(AndroidJUnit4::class)
class AccountSyncTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val server = FakeSedateServer()
    private val tvs = ArrayList<Tv>()


    @After
    fun tearDown() {
        tvs.forEach { it.db.close() }
        server.shutdown()
    }

    private class FakeSession(url: String, var tok: String?, deviceId: String) : AccountSession {
        val state = MutableStateFlow<AccountInfo?>(AccountInfo(url, "acct-1", "a@b.c", "Home", deviceId))
        override val info: StateFlow<AccountInfo?> = state
        var rejectedWith: Boolean? = null
        private var wipe: (suspend () -> Unit)? = null
        override suspend fun token() = tok
        override suspend fun rejected(wipe: Boolean) {
            rejectedWith = wipe
            tok = null; state.value = null
            if (wipe) this.wipe?.invoke()
        }
        override fun onWipe(wipe: suspend () -> Unit) { this.wipe = wipe }
    }

    /** One TV: its own database and settings, signed in to the account; its provider lists channels A, B and C. */
    private inner class Tv(name: String, private val clock: () -> Long = System::currentTimeMillis) {
        val db: TiviateDatabase = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries().build()
        /** The settings live alone in this folder, so a test can make it read-only (a full disk). */
        val settingsDir = File(context.filesDir, "account-$name-${System.nanoTime()}").also { it.mkdirs() }
        val settings = SettingsStore.forFile(File(settingsDir, "settings.preferences_pb"))
        val session = FakeSession(server.url, server.signIn(name), name)
        val reloads = ArrayList<Long>()
        var guideLoads = 0
        var providerUp = true
        /** Runs while a playlist loads (in the middle of a pass). */
        var duringReload: suspend () -> Unit = {}
        private val local = object : AccountLocal {
            override suspend fun reloadPlaylist(id: Long) { reloads += id; if (providerUp) db.channels().insertAll(channels(id)); duringReload() }
            override suspend fun loadGuides() { guideLoads++ }
            override suspend fun remindersChanged() {}
        }
        var sync = AccountSync(db, settings, session, HttpAccountApi(OkHttpClient(), session), local, clock)

        /** The app was stopped and started again: a new sync with nothing in memory. */
        fun restart() { sync = AccountSync(db, settings, session, HttpAccountApi(OkHttpClient(), session), local, clock) }

        init { tvs += this }

        suspend fun addPlaylist(url: String = "http://p/list.m3u", name: String = "My IPTV"): Long {
            val id = db.playlists().insert(PlaylistEntity(name = name, type = PlaylistType.M3U_URL, url = url))
            db.channels().insertAll(channels(id))
            return id
        }
        suspend fun pid(url: String = "http://p/list.m3u") = db.playlists().all().first { it.url == url }.id
        suspend fun favs(url: String = "http://p/list.m3u") = db.favorites().observeKeys(pid(url)).first().toSet()
        suspend fun sync() = assertTrue("sync finished", sync.syncNow())
    }

    private fun channels(pid: Long) = listOf("A", "B", "C").mapIndexed { i, k ->
        ChannelEntity(
            playlistId = pid, stableKey = k, number = i + 1, name = "Channel $k", groupName = "News", logoUrl = null,
            streamUrl = "http://h/$k.ts", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null,
            logoFallback = null, catchupDays = null, sortIndex = i, syncStamp = 1, originalName = "Channel $k",
        )
    }

    /** Two TVs with the same playlist, in step. */
    private suspend fun twoTvs(): Pair<Tv, Tv> {
        val a = Tv("a"); a.addPlaylist(); a.sync()
        val b = Tv("b"); b.sync()
        assertEquals(1, b.db.playlists().all().size)
        return a to b
    }

    // R1: two TVs each add a different favourite: both keep both.
    @Test
    fun eachTvAddsAFavouriteAndBothEndWithBoth() = runBlocking {
        val (a, b) = twoTvs()
        a.db.favorites().toggle(a.pid(), "A", 1)
        b.db.favorites().toggle(b.pid(), "B", 2)
        a.sync(); b.sync(); a.sync()
        assertEquals(setOf("A", "B"), a.favs())
        assertEquals(setOf("A", "B"), b.favs())
    }

    // R2: removed on one TV, untouched on the other: removed on both, and it doesn't come back with another edit.
    @Test
    fun aFavouriteRemovedOnOneTvIsRemovedOnBoth() = runBlocking {
        val (a, b) = twoTvs()
        a.db.favorites().toggle(a.pid(), "A", 1); a.sync(); b.sync()
        assertEquals(setOf("A"), b.favs())
        a.db.favorites().toggle(a.pid(), "A", 3) // off
        b.db.favorites().toggle(b.pid(), "B", 4) // another edit on B meanwhile
        a.sync(); b.sync(); a.sync()
        assertEquals(setOf("B"), a.favs())
        assertEquals(setOf("B"), b.favs())
    }

    // R4 and concurrent settings: both change one setting; the server's order wins and both converge.
    @Test
    fun concurrentSettingEditsConvergeOnTheServersOrder() = runBlocking {
        val (a, b) = twoTvs()
        a.settings.update { it.copy(bannerTimeoutMs = 3_000) }
        b.settings.update { it.copy(bannerTimeoutMs = 7_000) }
        a.sync(); b.sync(); a.sync()
        assertEquals(3_000, a.settings.settings.first().bannerTimeoutMs)
        assertEquals(3_000, b.settings.settings.first().bannerTimeoutMs)
    }

    // Only the playlist whose address changed loads again; a new name alone loads nothing.
    @Test
    fun aPlaylistEditReloadsOnlyThatPlaylist() = runBlocking {
        val a = Tv("a"); a.addPlaylist("http://p/one.m3u", "One"); a.addPlaylist("http://p/two.m3u", "Two"); a.sync()
        val b = Tv("b"); b.sync()
        b.reloads.clear()
        val one = a.db.playlists().get(a.pid("http://p/one.m3u"))!!
        val two = a.db.playlists().get(a.pid("http://p/two.m3u"))!!
        a.db.playlists().update(one.copy(name = "One renamed"))
        a.db.playlists().update(two.copy(url = "http://p/two-new.m3u"))
        a.sync(); b.sync()
        assertEquals(listOf(b.pid("http://p/two-new.m3u")), b.reloads)
        assertEquals("One renamed", b.db.playlists().get(b.pid("http://p/one.m3u"))!!.name)
    }

    // Forward compatibility: a collection this version doesn't know and a field it doesn't know survive.
    @Test
    fun unknownCollectionsAndFieldsSurviveARoundTrip() = runBlocking {
        val a = Tv("a"); a.addPlaylist(); a.sync()
        val pu = a.db.playlists().all().first().uuid
        val favKey = AccountDocs.key(AccountDocs.NO_PROFILE, pu, "A")
        server.put(DocId("future_things", "x"), JSONObject().put("n", 1))
        server.put(DocId(AccountDocs.FAVORITES, favKey), JSONObject().put("addedAt", 1).put("position", 0).put("globalPosition", JSONObject.NULL).put("colour", "red"))
        val futureVersion = server.docs[DocId("future_things", "x")]!!.version
        a.sync()
        assertEquals(setOf("A"), a.favs())
        a.db.openHelper.writableDatabase.execSQL("UPDATE favorite SET position = 5")
        a.sync()
        val fav = server.docs[DocId(AccountDocs.FAVORITES, favKey)]!!.value as JSONObject
        assertEquals(5, fav.getInt("position"))
        assertEquals("red", fav.getString("colour"))
        assertEquals(futureVersion, server.docs[DocId("future_things", "x")]!!.version)
        assertFalse(server.received.any { it.getString("collection") == "future_things" })
    }

    // A new TV only takes; a playlist that failed to load never turns into removed channel choices.
    @Test
    fun aFreshTvNeverSendsAndAnUnloadedPlaylistRemovesNothing() = runBlocking {
        val a = Tv("a"); val pid = a.addPlaylist()
        a.db.channels().setHidden(pid, listOf("B"), true)
        a.db.favorites().toggle(pid, "A", 1)
        a.sync()
        val sent = server.received.size
        val b = Tv("b"); b.providerUp = false
        b.sync(); b.sync()
        assertEquals("nothing sent by the new TV", sent, server.received.size)
        assertEquals(setOf("A"), b.favs())
        // B now has a playlist (it came from the account) but no channels: still no removal goes out.
        b.db.favorites().toggle(b.pid(), "C", 5); b.sync()
        assertFalse(server.received.drop(sent).any { it.optBoolean("deleted") })
        assertEquals(1, server.live(AccountDocs.CHANNEL_CHOICES).size)
        // Once it loads (the provider is back and the playlist loads again), the hidden channel is hidden there too.
        b.providerUp = true
        a.db.playlists().update(a.db.playlists().all().first().copy(url = "http://p/list.m3u?x")); a.sync()
        b.sync()
        assertTrue(b.db.channels().byKey(b.pid("http://p/list.m3u?x"), "B")!!.hidden)
    }

    // Mass delete refused: the documents stay on the account and come back here, with one status line.
    @Test
    fun aRefusedMassDeleteKeepsTheFavourites() = runBlocking {
        val a = Tv("a"); val pid = a.addPlaylist()
        a.db.channels().insertAll((0 until 30).map { channels(pid)[0].copy(stableKey = "K$it", streamUrl = "http://h/K$it.ts", sortIndex = 10 + it) })
        repeat(30) { a.db.favorites().toggle(pid, "K$it", it.toLong()) }
        a.sync()
        a.db.openHelper.writableDatabase.execSQL("DELETE FROM favorite")
        a.sync()
        assertEquals(30, server.live(AccountDocs.FAVORITES).size)
        assertEquals(30, a.favs().size)
        assertNotNull(a.sync.status.value.problem)
    }

    // Resync (the server's cursor is behind this TV's, e.g. restored from an older backup): local items are sent again.
    @Test
    fun aResyncSendsWhatTheServerLostAndRemovesNothingHere() = runBlocking {
        val (a, _) = twoTvs()
        a.db.favorites().toggle(a.pid(), "A", 1); a.sync(); a.sync()
        // The server goes back to before the favourite.
        server.docs.keys.filter { it.collection == AccountDocs.FAVORITES }.forEach { server.docs.remove(it) }
        server.version = server.docs.values.maxOf { it.version }
        a.sync()
        assertEquals(setOf("A"), a.favs())
        assertEquals(1, server.live(AccountDocs.FAVORITES).size)
    }

    // Revoked: the wipe runs; recordings and per-device settings stay.
    @Test
    fun aRevokedTvIsWipedAndKeepsItsRecordings() = runBlocking {
        val (a, _) = twoTvs()
        a.db.favorites().toggle(a.pid(), "A", 1)
        a.db.recordings().insert(RecordingEntity(playlistId = a.pid(), stableKey = "A", channelName = "A", title = "Show", startMs = 1, stopMs = 2, status = "DONE"))
        a.settings.update { it.copy(zoomPercent = 120, bannerTimeoutMs = 5_000) }
        a.sync()
        val token = a.session.tok!!
        server.tokens.remove(token); server.revoked[token] = true
        assertFalse(a.sync.syncNow())
        assertEquals(true, a.session.rejectedWith)
        assertTrue(a.db.playlists().all().isEmpty())
        assertEquals(0, a.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM favorite").use { it.moveToFirst(); it.getInt(0) })
        assertEquals(1, a.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM recording").use { it.moveToFirst(); it.getInt(0) })
        assertEquals(120, a.settings.settings.first().zoomPercent)
        assertTrue(a.db.account().all().isEmpty())
        // The account is untouched.
        assertEquals(1, server.live(AccountDocs.PLAYLISTS).size)
    }

    // signed_out: no wipe.
    @Test
    fun aSignedOutTokenStopsWithoutAWipe() = runBlocking {
        val (a, _) = twoTvs()
        val token = a.session.tok!!
        server.tokens.remove(token); server.revoked[token] = false
        assertFalse(a.sync.syncNow())
        assertEquals(false, a.session.rejectedWith)
        assertEquals(1, a.db.playlists().all().size)
    }

    // R14: per-device keys never leave the TV, series recording rules included.
    @Test
    fun perDeviceSettingsAreNeverSent() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.settings.update { it.copy(zoomPercent = 120, audioOffsetMs = 80, seriesRecordings = setOf("x"), bannerTimeoutMs = 5_000) }
        a.sync()
        val keys = server.received.filter { it.getString("collection") == AccountDocs.SETTINGS }.map { it.getString("key") }.toSet()
        assertTrue("banner_timeout_ms" in keys)
        for (k in keys) assertFalse(k, SettingsStore.syncLocal(k))
        for (k in listOf("zoom_percent", "audio_offset_ms", "series_recordings", "buffer_preset", "sync_mode")) assertFalse(k, k in keys)
        // Settings this version doesn't list (added later, or by another build) stay on each TV.
        for (k in listOf("sync_rec_drive_refresh", "auto_delete_after_days", "a_setting_from_the_future")) assertTrue(k, SettingsStore.syncLocal(k))
        assertFalse(SettingsStore.syncLocal("banner_timeout_ms"))
    }

    // First sign-in, TV empty and account set up: it takes everything and sends nothing.
    @Test
    fun firstSignInOnAnEmptyTvTakesTheAccount() = runBlocking {
        val a = Tv("a"); a.addPlaylist(); a.db.favorites().toggle(a.pid(), "B", 1); a.settings.update { it.copy(bannerTimeoutMs = 6_000) }; a.sync()
        val sent = server.received.size
        val b = Tv("b")
        val steps = ArrayList<Int>()
        b.sync.run { steps += it }
        assertEquals(listOf(0, 1, 2), steps)
        assertEquals(sent, server.received.size)
        assertEquals(setOf("B"), b.favs())
        assertEquals(6_000, b.settings.settings.first().bannerTimeoutMs)
    }

    // First sign-in, account empty: this TV's setup goes up.
    @Test
    fun firstSignInWithAnEmptyAccountSendsThisTv() = runBlocking {
        val a = Tv("a"); a.addPlaylist(); a.db.favorites().toggle(a.pid(), "A", 1); a.sync()
        assertEquals(1, server.live(AccountDocs.PLAYLISTS).size)
        assertEquals(1, server.live(AccountDocs.FAVORITES).size)
    }

    // First sign-in, both set up (R11 too): the same line once, both favourites, the account's settings; another line on each is kept.
    @Test
    fun firstSignInWithBothSetUpMerges() = runBlocking {
        val a = Tv("a"); a.addPlaylist(); a.addPlaylist("http://p/only-a.m3u", "Only A")
        a.db.favorites().toggle(a.pid(), "A", 1); a.settings.update { it.copy(bannerTimeoutMs = 3_000) }; a.sync()
        val b = Tv("b"); b.addPlaylist(); b.addPlaylist("http://p/only-b.m3u", "Only B")
        b.db.favorites().toggle(b.pid(), "B", 2); b.settings.update { it.copy(bannerTimeoutMs = 9_000) }
        b.sync(); a.sync()
        for (tv in listOf(a, b)) {
            assertEquals(setOf("http://p/list.m3u", "http://p/only-a.m3u", "http://p/only-b.m3u"), tv.db.playlists().all().map { it.url }.toSet())
            assertEquals(setOf("A", "B"), tv.favs())
            assertEquals(3_000, tv.settings.settings.first().bannerTimeoutMs)
        }
        assertEquals(3, server.live(AccountDocs.PLAYLISTS).size)
    }

    // R3: both TVs watch the same channel: recent channels keep the latest time, nothing flips.
    @Test
    fun recentChannelsMergeByTheLatestWatch() = runBlocking {
        val (a, b) = twoTvs()
        a.db.history().put(HistoryEntity(a.pid(), "A", lastWatchedAt = 100, totalWatchSec = 10)); a.sync(); b.sync()
        a.db.history().put(HistoryEntity(a.pid(), "A", lastWatchedAt = 300, totalWatchSec = 30))
        b.db.history().put(HistoryEntity(b.pid(), "A", lastWatchedAt = 200, totalWatchSec = 50))
        a.sync(); b.sync(); a.sync()
        for (tv in listOf(a, b)) {
            val h = tv.db.openHelper.readableDatabase.query("SELECT lastWatchedAt, totalWatchSec FROM history").use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }
            assertEquals(300L to 50L, h)
        }
    }

    // R6: a TV offline for a long time changes one favourite; everything else the others did survives.
    @Test
    fun aTvBackAfterALongTimeOnlyWinsWhereItChangedSomething() = runBlocking {
        val (a, b) = twoTvs()
        for (k in listOf("A", "B")) a.db.favorites().toggle(a.pid(), k, 1)
        a.sync(); b.sync()
        // B goes away; A changes a lot.
        a.db.favorites().toggle(a.pid(), "A", 2) // off
        a.db.favorites().toggle(a.pid(), "C", 3)
        a.settings.update { it.copy(bannerTimeoutMs = 2_000) }
        a.sync()
        b.db.openHelper.writableDatabase.execSQL("UPDATE favorite SET position = 9 WHERE stableKey = 'B'")
        b.sync(); a.sync()
        for (tv in listOf(a, b)) assertEquals(setOf("B", "C"), tv.favs())
        assertEquals(2_000, b.settings.settings.first().bannerTimeoutMs)
        assertEquals(9, a.db.openHelper.readableDatabase.query("SELECT position FROM favorite WHERE stableKey = 'B'").use { it.moveToFirst(); it.getInt(0) })
    }

    // R5 and R8: taking a change touches only its rows; a local edit made meanwhile and other channel choices stay.
    @Test
    fun applyingAChangeLeavesOtherRowsAlone() = runBlocking {
        val (a, b) = twoTvs()
        b.db.channels().setHidden(b.pid(), listOf("C"), true)
        b.db.favorites().toggle(b.pid(), "B", 1)
        a.db.channels().setHidden(a.pid(), listOf("A"), true)
        a.sync(); b.sync()
        assertTrue(b.db.channels().byKey(b.pid(), "A")!!.hidden)
        assertTrue(b.db.channels().byKey(b.pid(), "C")!!.hidden)
        assertEquals(setOf("B"), b.favs())
        a.sync()
        assertTrue(a.db.channels().byKey(a.pid(), "C")!!.hidden)
    }

    // R7: profiles by a stable id; each profile keeps its own favourites whoever watches on each TV.
    @Test
    fun eachProfileKeepsItsOwnFavouritesOnEveryTv() = runBlocking {
        val a = Tv("a"); val pid = a.addPlaylist()
        val pa = Profiles(a.db, a.settings)
        val dad = pa.enable("Dad"); a.db.favorites().toggle(pid, "A", 1)
        val kid = pa.add("Kid", kids = false, allowed = emptySet())
        pa.switchTo(kid); a.db.favorites().toggle(pid, "B", 2); pa.switchTo(dad)
        a.sync()
        val b = Tv("b"); b.sync()
        val pb = Profiles(b.db, b.settings)
        assertEquals("B watches as the first grown-up profile", setOf("A"), b.favs())
        val kidOnB = b.db.profiles().all().first { it.name == "Kid" }.id
        pb.switchTo(kidOnB)
        assertEquals(setOf("B"), b.favs())
        b.db.favorites().toggle(b.pid(), "C", 3) // Kid, on B
        b.sync(); a.sync()
        assertEquals("Dad's on A, unchanged", setOf("A"), a.favs())
        pa.switchTo(kid)
        assertEquals(setOf("B", "C"), a.favs())
        // Both TVs created a profile before syncing: two profiles, never merged by row id.
        assertEquals(2, server.live(AccountDocs.PROFILES).size)
    }

    // R15: a pass with nothing new sends nothing.
    @Test
    fun aQuietPassSendsNothing() = runBlocking {
        val (a, _) = twoTvs()
        a.db.favorites().toggle(a.pid(), "A", 1); a.sync()
        val sent = server.received.size
        a.sync(); a.sync()
        assertEquals(sent, server.received.size)
    }

    // A conflict whose document is gone from the server (no item): sent again with base 0.
    @Test
    fun aConflictWithNoDocumentIsSentAgainFromZero() = runBlocking {
        val (a, _) = twoTvs()
        a.db.favorites().toggle(a.pid(), "A", 1); a.sync()
        val id = server.docs.keys.first { it.collection == AccountDocs.FAVORITES }
        server.docs.remove(id) // cleaned up on the server without this TV seeing it
        a.db.openHelper.writableDatabase.execSQL("UPDATE favorite SET position = 4")
        a.sync()
        assertEquals(4, (server.docs[id]!!.value as JSONObject).getInt("position"))
    }

    // Paging: more than one page arrives whole.
    @Test
    fun manyChangesArriveOverSeveralPages() = runBlocking {
        server.pageSize = 2
        val a = Tv("a"); val pid = a.addPlaylist()
        for (k in listOf("A", "B", "C")) a.db.favorites().toggle(pid, k, 1)
        a.sync()
        val b = Tv("b"); b.sync()
        assertEquals(setOf("A", "B", "C"), b.favs())
        assertNull(b.sync.status.value.problem)
    }

    private fun Tv.count(query: String) = db.openHelper.readableDatabase.query(query).use { it.moveToFirst(); it.getInt(0) }
    private fun Tv.position(key: String) = db.openHelper.readableDatabase.query("SELECT position FROM favorite WHERE stableKey = '$key'").use { it.moveToFirst(); it.getInt(0) }
    private suspend fun Tv.banner() = settings.settings.first().bannerTimeoutMs

    /** What this TV's sync has recorded (documents and cursor), to put back as if a later commit never happened. */
    private suspend fun Tv.record() = db.account().all() to listOf("account", "cursor").associateWith { db.account().meta(it) }
    private suspend fun Tv.putRecord(r: Pair<List<AccountDocEntity>, Map<String, String?>>) {
        db.account().clear(); db.account().clearMeta(); db.account().put(r.first)
        for ((k, v) in r.second) if (v != null) db.account().putMeta(AccountMetaEntity(k, v))
    }

    // R5: edits made on this TV while a pass reads and while it sends are kept, and reach the other TV.
    @Test
    fun r5EditsMadeDuringAPassAreKeptAndSent() = runBlocking {
        val (a, b) = twoTvs()
        b.db.favorites().toggle(b.pid(), "A", 1); b.sync()
        var step = 0
        server.beforeAnswer = { method ->
            if (method == "GET" && step == 0) { step = 1; runBlocking { a.db.favorites().toggle(a.pid(), "B", 2); a.settings.update { it.copy(bannerTimeoutMs = 4_000) } } }
            else if (method == "POST" && step == 1) { step = 2; runBlocking { a.db.favorites().toggle(a.pid(), "C", 3) } }
        }
        a.sync()
        server.beforeAnswer = null
        assertEquals(2, step)
        assertEquals(setOf("A", "B", "C"), a.favs())
        a.sync(); b.sync()
        assertEquals(setOf("A", "B", "C"), b.favs())
        assertEquals(4_000, b.banner())
        assertEquals(3, server.live(AccountDocs.FAVORITES).size)
    }

    // R5: while a pass loads a playlist, the viewer edits a favourite the other TV removed: the edit keeps it.
    @Test
    fun r5AnEditMadeWhileAPlaylistLoadsIsNotUndone() = runBlocking {
        val (a, b) = twoTvs()
        a.db.favorites().toggle(a.pid(), "A", 1); a.sync(); b.sync()
        assertEquals(setOf("A"), b.favs())
        a.db.favorites().toggle(a.pid(), "A", 2) // off on A
        a.addPlaylist("http://p/two.m3u", "Two"); a.sync()
        b.duringReload = { b.duringReload = {}; b.db.openHelper.writableDatabase.execSQL("UPDATE favorite SET position = 9 WHERE stableKey = 'A'") }
        b.sync()
        assertEquals(setOf("A"), b.favs())
        assertEquals(9, b.position("A"))
        a.sync()
        assertEquals(setOf("A"), a.favs())
        assertEquals(1, server.live(AccountDocs.FAVORITES).size)
    }

    // R8: the TV stops after applying what it took but before recording it: the pass runs again from the old record,
    // ends the same, and sends nothing back.
    @Test
    fun r8AStopBeforeTheRecordIsSavedWhileTakingChangesNothing() = runBlocking {
        val (a, b) = twoTvs()
        a.db.favorites().toggle(a.pid(), "A", 1); a.sync(); b.sync()
        a.db.favorites().toggle(a.pid(), "A", 2) // off
        a.db.favorites().toggle(a.pid(), "B", 3)
        a.settings.update { it.copy(bannerTimeoutMs = 6_000) }
        a.addPlaylist("http://p/two.m3u", "Two")
        a.sync()
        val old = b.record()
        b.sync()
        b.putRecord(old); b.restart()
        val sent = server.received.size
        b.sync(); b.sync()
        assertEquals(sent, server.received.size)
        assertEquals(setOf("B"), b.favs())
        assertEquals(6_000, b.banner())
        assertEquals(2, b.db.playlists().all().size)
        assertNull(b.sync.status.value.problem)
    }

    // R8: the TV stops after the server accepted its changes but before recording them: running again keeps them.
    @Test
    fun r8AStopBeforeTheRecordIsSavedWhileSendingLosesNothing() = runBlocking {
        val (a, b) = twoTvs()
        a.db.favorites().toggle(a.pid(), "A", 1); a.sync(); b.sync()
        val old = a.record()
        a.db.favorites().toggle(a.pid(), "A", 2) // off
        a.db.favorites().toggle(a.pid(), "C", 3)
        a.settings.update { it.copy(bannerTimeoutMs = 8_000) }
        a.sync()
        a.putRecord(old); a.restart()
        a.sync(); a.sync()
        assertEquals(setOf("C"), a.favs())
        assertEquals(8_000, a.banner())
        assertEquals(setOf("C"), server.live(AccountDocs.FAVORITES).keys.map { it.key.substringAfterLast(AccountDocs.US) }.toSet())
        b.sync()
        assertEquals(setOf("C"), b.favs())
        assertEquals(8_000, b.banner())
    }

    // R9: the settings could not be saved (full disk): the pass stops, takes them again later and never sends the
    // old value back over the account's.
    @Test
    fun r9SettingsThatCouldNotBeSavedAreTakenAgainNotSentBack() = runBlocking {
        val (a, b) = twoTvs()
        a.settings.update { it.copy(bannerTimeoutMs = 3_000) }; a.sync()
        b.settingsDir.setWritable(false)
        try {
            assertFalse(b.sync.syncNow())
        } finally {
            b.settingsDir.setWritable(true)
        }
        b.sync(); b.sync()
        assertEquals(3_000, b.banner())
        a.sync()
        assertEquals(3_000, a.banner())
        assertEquals(3_000, (server.docs[DocId(AccountDocs.SETTINGS, "banner_timeout_ms")]!!.value as JSONObject).getInt("v"))
    }

    // R13: two TVs edit the same document; the server's order decides, whatever the TVs' clocks say (B's is in 2100).
    @Test
    fun r13TheServersOrderDecidesWhateverTheClocks() = runBlocking {
        val a = Tv("a", clock = { 0L }); a.addPlaylist(); a.db.favorites().toggle(a.pid(), "A", 1); a.sync()
        val b = Tv("b", clock = { 4_102_444_800_000L }); b.sync()
        a.db.openHelper.writableDatabase.execSQL("UPDATE favorite SET position = 5")
        b.db.openHelper.writableDatabase.execSQL("UPDATE favorite SET position = 9")
        a.sync(); b.sync(); a.sync()
        assertEquals(5, a.position("A"))
        assertEquals(5, b.position("A"))
        // Another TV writes between B's pull and B's push: B's write is a conflict and the server's copy wins.
        val id = server.docs.keys.first { it.collection == AccountDocs.FAVORITES }
        b.db.openHelper.writableDatabase.execSQL("UPDATE favorite SET position = 2")
        server.beforeAnswer = { m -> if (m == "POST") { server.beforeAnswer = null; server.put(id, JSONObject(server.docs[id]!!.value.toString()).put("position", 7), "c") } }
        b.sync()
        assertEquals(7, b.position("A"))
        assertEquals(7, (server.docs[id]!!.value as JSONObject).getInt("position"))
        a.sync()
        assertEquals(7, a.position("A"))
    }

    // Leftover (a): a TV with 25 favourites turns profiles on. The rows move to the profile on the account and the old
    // "-" documents go without the mass-delete guard tripping or ever being confirmed; another TV keeps them all.
    @Test
    fun turningProfilesOnMovesManyFavouritesWithoutAMassDelete() = runBlocking {
        val a = Tv("a"); val pid = a.addPlaylist()
        a.db.channels().insertAll((0 until 25).map { channels(pid)[0].copy(stableKey = "K$it", streamUrl = "http://h/K$it.ts", sortIndex = 10 + it) })
        repeat(25) { a.db.favorites().toggle(pid, "K$it", it.toLong()) }
        a.db.history().put(HistoryEntity(pid, "K1", lastWatchedAt = 100, totalWatchSec = 10))
        a.sync()
        val b = Tv("b"); b.sync()
        assertEquals(25, b.count("SELECT COUNT(*) FROM favorite"))
        val dad = a.db.profiles().get(Profiles(a.db, a.settings).enable("Dad"))!!.uuid
        a.sync()
        val owners = server.live(AccountDocs.FAVORITES).keys.map { it.key.substringBefore(AccountDocs.US) }
        assertEquals(List(25) { dad }, owners)
        assertTrue(server.live(AccountDocs.HISTORY).keys.all { it.key.startsWith(dad) })
        assertNull(a.sync.status.value.problem)
        b.sync()
        assertEquals(25, b.count("SELECT COUNT(*) FROM favorite"))
        assertEquals(dad, b.db.profiles().get(b.settings.settings.first().activeProfileId!!)!!.uuid)
        assertNull(b.sync.status.value.problem)
        assertEquals(25, server.live(AccountDocs.FAVORITES).size)
        assertFalse(server.confirms.any { it })
        val sent = server.received.size
        a.sync(); b.sync()
        assertEquals(sent, server.received.size)
    }

    // Leftover (b): a playlist with 30 favourites is removed. Its own removal is the signal: the other TV drops its
    // rows, and the account's item documents go in batches of at most half a collection per pass, never confirmed.
    @Test
    fun removingAPlaylistWithManyFavouritesCleansUpInSmallBatches() = runBlocking {
        val a = Tv("a"); val p = a.addPlaylist("http://p/p.m3u", "P"); val q = a.addPlaylist("http://p/q.m3u", "Q")
        for ((pid, n) in listOf(p to 30, q to 10)) {
            a.db.channels().insertAll((0 until n).map { channels(pid)[0].copy(stableKey = "K$it", streamUrl = "http://h/$pid/K$it.ts", sortIndex = 10 + it) })
            repeat(n) { a.db.favorites().toggle(pid, "K$it", it.toLong()) }
        }
        a.sync()
        val b = Tv("b"); b.sync()
        assertEquals(40, server.live(AccountDocs.FAVORITES).size)
        assertEquals(40, b.count("SELECT COUNT(*) FROM favorite"))
        val qUuid = a.db.playlists().get(q)!!.uuid
        // Removed on A as the app does it: the playlist with its rows.
        a.db.openHelper.writableDatabase.apply {
            for (t in listOf("favorite", "channel")) execSQL("DELETE FROM `$t` WHERE playlistId = $p")
            execSQL("DELETE FROM playlist WHERE id = $p")
        }
        a.sync()
        assertEquals(1, server.live(AccountDocs.PLAYLISTS).size)
        assertEquals("at most half of the 40 in one pass", 20, server.live(AccountDocs.FAVORITES).size)
        assertNull(a.sync.status.value.problem)
        b.sync()
        assertEquals(1, b.db.playlists().all().size)
        assertEquals(10, b.count("SELECT COUNT(*) FROM favorite"))
        assertNull(b.sync.status.value.problem)
        a.sync(); b.sync()
        assertEquals(10, server.live(AccountDocs.FAVORITES).size)
        assertTrue(server.live(AccountDocs.FAVORITES).keys.all { it.key.split(AccountDocs.US)[1] == qUuid })
        assertEquals(10, a.count("SELECT COUNT(*) FROM favorite"))
        assertFalse(server.confirms.any { it })
        val sent = server.received.size
        a.sync(); b.sync()
        assertEquals(sent, server.received.size)
    }
}
