package app.tiviate.data.backup

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SettingsStore
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.TiviateDatabase
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The device sync's data-loss risks from round2-sync-review.md (R3, R5 to R12), one test per risk. */
@RunWith(AndroidJUnit4::class)
class SyncEngineRisksTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    // ---------------------------------------------------------------------------------------------------------------
    // Engine fakes

    private class Device(var json: String, var empty: Boolean = false) : SyncSide {
        override suspend fun snapshot() = json
        override suspend fun apply(json: String) { this.json = json; empty = false }
        override suspend fun isEmpty() = empty
    }

    /** A store without versions; [onRead] runs at each read (1 = the sync's own read). */
    private class Store(var json: String? = null) : SyncStore {
        override val id = "store"
        var reads = 0
        var onRead: (Int) -> Unit = {}
        override suspend fun read(): String? { reads++; onRead(reads); return json }
        override suspend fun write(json: String) { this.json = json }
    }

    private class Bases : SyncBases {
        val map = HashMap<String, Pair<String?, String?>>()
        var failNext = false
        override suspend fun get(storeId: String) = map[storeId] ?: (null to null)
        override suspend fun set(storeId: String, local: String?, remote: String?) {
            if (failNext) { failNext = false; throw java.io.IOException("disk full") }
            map[storeId] = local to remote
        }
    }

    private fun fav(key: String, position: Int = 0) = JSONObject().put("playlistId", 1).put("stableKey", key).put("addedAt", 1).put("position", position)
    private fun hist(key: String, at: Long, sec: Long) = JSONObject().put("playlistId", 1).put("stableKey", key).put("lastWatchedAt", at).put("totalWatchSec", sec)

    private fun setup(
        favorites: List<JSONObject> = emptyList(), history: List<JSONObject> = emptyList(), zoom: String = "100",
        playlists: List<String> = listOf("http://p/1"), profiles: List<String> = emptyList(),
    ) = JSONObject().put("app", "Tiviate").put("format", 1).put("createdAt", 1).put("version", "x")
        .put("tables", JSONObject().put("favorite", JSONArray(favorites)).put("history", JSONArray(history))
            .put("playlist", JSONArray(playlists.mapIndexed { i, u -> JSONObject().put("id", i + 1).put("url", u) }))
            .put("profile", JSONArray(profiles.mapIndexed { i, n -> JSONObject().put("id", i + 1).put("name", n) })))
        .put("settings", JSONObject().put("zoom", zoom)).toString()

    private fun table(json: String?, t: String) = JSONObject(json!!).getJSONObject("tables").getJSONArray(t).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun keys(json: String?) = table(json, "favorite").map { it.getString("stableKey") }.toSet()
    private fun zoom(json: String?) = JSONObject(json!!).getJSONObject("settings").getString("zoom")

    /** A store and two devices that synced the same [start]. */
    private suspend fun household(start: String): Triple<Store, Pair<Device, Bases>, Pair<Device, Bases>> {
        val store = Store()
        val phone = Device(start) to Bases(); val tv = Device(start) to Bases()
        SyncEngine(phone.first, phone.second).sync(store)
        SyncEngine(tv.first, tv.second).sync(store)
        return Triple(store, phone, tv)
    }

    private suspend fun Pair<Device, Bases>.sync(store: SyncStore) = SyncEngine(first, second).sync(store)

    // ---------------------------------------------------------------------------------------------------------------

    // R3: both devices watched the same channel: the recent channel keeps the latest time and the longest watch.
    @Test
    fun r3RecentChannelsChangedOnBothKeepTheLatestWatch() = runBlocking {
        val (store, phone, tv) = household(setup(history = listOf(hist("x", 100, 5))))
        phone.first.json = setup(history = listOf(hist("x", 300, 10)))
        phone.sync(store)
        tv.first.json = setup(history = listOf(hist("x", 200, 50)))
        assertEquals(SyncResult.MERGED, tv.sync(store))
        phone.sync(store)
        for (json in listOf(store.json, phone.first.json, tv.first.json)) {
            val h = table(json, "history").single()
            assertEquals(300L, h.getLong("lastWatchedAt"))
            assertEquals(50L, h.getLong("totalWatchSec"))
        }
    }

    // R5: a favourite added here while the store answers is not undone by taking the other device's change.
    @Test
    fun r5AnEditMadeDuringTheSyncIsKept() = runBlocking {
        val (store, _, tv) = household(setup(listOf(fav("x"))))
        store.json = setup(listOf(fav("x"), fav("p"))) // the phone added p
        store.reads = 0
        store.onRead = { n -> if (n == 1) tv.first.json = setup(listOf(fav("x"), fav("n"))) } // added on the TV meanwhile
        tv.sync(store)
        assertEquals(setOf("x", "n", "p"), keys(tv.first.json))
        assertEquals(setOf("x", "n", "p"), keys(store.json))
    }

    // R6: a device back after weeks changes one favourite: everything the others did meanwhile survives.
    @Test
    fun r6AStaleDeviceOnlyWinsWhereItChangedSomething() = runBlocking {
        val (store, phone, tv) = household(setup(listOf(fav("x", 1), fav("y", 2))))
        phone.first.json = setup(listOf(fav("x", 5), fav("y", 2))); phone.sync(store)
        phone.first.json = setup(listOf(fav("x", 5), fav("y", 2)), zoom = "130"); phone.sync(store)
        phone.first.json = setup(listOf(fav("x", 5), fav("y", 2), fav("z", 3)), zoom = "130"); phone.sync(store)
        tv.first.json = setup(listOf(fav("x", 1), fav("y", 9)))
        tv.sync(store)
        for (json in listOf(store.json, tv.first.json)) {
            val rows = table(json, "favorite").associate { it.getString("stableKey") to it.getInt("position") }
            assertEquals(mapOf("x" to 5, "y" to 9, "z" to 3), rows)
            assertEquals("130", zoom(json))
        }
    }

    // R7: with profiles, each device's favourites belong to whoever watches there: they are never swapped, and the
    // rest still syncs, with one line saying so.
    @Test
    fun r7ProfilesKeepTheirOwnFavouritesOnEachDevice() = runBlocking {
        val profiles = listOf("Dad", "Kid")
        val (store, phone, tv) = household(setup(listOf(fav("x")), profiles = profiles))
        phone.first.json = setup(listOf(fav("k")), profiles = listOf("Dad", "Kid (watching)")) // the phone switched to Kid
        val engine = SyncEngine(phone.first, phone.second)
        engine.sync(store)
        assertNotNull(engine.note)
        tv.first.json = setup(listOf(fav("x"), fav("y")), zoom = "140", profiles = profiles) // Dad adds y on the TV
        tv.sync(store); phone.sync(store); tv.sync(store)
        assertEquals(setOf("k"), keys(phone.first.json))
        assertEquals(setOf("x", "y"), keys(tv.first.json))
        assertEquals("Kid (watching)", table(phone.first.json, "profile")[1].getString("name"))
        assertEquals("140", zoom(phone.first.json))
    }

    // R9: the sync's memory could not be saved (full disk); the store then changes the same setting again: the newer
    // value is taken, the old one never goes back.
    @Test
    fun r9AFailedBaseSaveNeverSendsAnOlderValueBack() = runBlocking {
        val (store, _, tv) = household(setup(zoom = "100"))
        store.json = setup(zoom = "120")
        tv.second.failNext = true
        assertEquals(SyncResult.FAILED, tv.sync(store))
        assertEquals("120", zoom(tv.first.json))
        store.json = setup(zoom = "130")
        tv.sync(store)
        assertEquals("130", zoom(tv.first.json))
        assertEquals("130", zoom(store.json))
    }

    // R11: each device added a playlist since the last sync: nothing is replaced on either side; the viewer chooses.
    @Test
    fun r11PlaylistsAddedOnBothAreNeverReplaced() = runBlocking {
        val (store, phone, tv) = household(setup())
        phone.first.json = setup(playlists = listOf("http://p/1", "http://phone")); phone.sync(store)
        tv.first.json = setup(playlists = listOf("http://p/1", "http://tv"))
        val engine = SyncEngine(tv.first, tv.second)
        assertEquals(SyncResult.CHOOSE, engine.sync(store))
        assertNotNull(engine.note)
        assertEquals(listOf("http://p/1", "http://tv"), table(tv.first.json, "playlist").map { it.getString("url") })
        assertEquals(listOf("http://p/1", "http://phone"), table(store.json, "playlist").map { it.getString("url") })
    }

    // ---------------------------------------------------------------------------------------------------------------
    // R8: the app stops after the first transaction of applying a setup (or during a restore's reloads).

    private fun newDb() = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries().build()
    private fun newSettings() = SettingsStore.forFile(File(context.filesDir, "risks-${System.nanoTime()}.preferences_pb"))

    private fun channel(pid: Long, key: String) = ChannelEntity(
        playlistId = pid, stableKey = key, number = 1, name = "Channel $key", groupName = "News", logoUrl = null,
        streamUrl = "http://h/$key.ts", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null,
        logoFallback = null, catchupDays = null, sortIndex = 0, syncStamp = 1, originalName = "Channel $key",
    )

    private fun hidden(json: String) = JSONObject(json).getJSONArray("channels").let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optInt("hidden") == 1 }.map { it.getString("stableKey") }.toSet()
    }

    @Test
    fun r8AStopAfterApplyingKeepsTheHiddenChannels() = runBlocking {
        val db = newDb(); val settings = newSettings()
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "http://p"))
        db.channels().insertAll(listOf("A", "B", "C").map { channel(pid, it) })
        db.channels().setHidden(pid, listOf("A", "B"), true)
        // The other device still hides A, no longer B.
        val root = JSONObject(Backup(db, settings, "1").snapshot())
        val channels = root.getJSONArray("channels")
        root.put("channels", JSONArray((0 until channels.length()).map { channels.getJSONObject(it) }.filter { it.getString("stableKey") == "A" }))
        val stopped = ChannelChoices(db, null) { throw IllegalStateException("the app stopped") }
        assertTrue(runCatching { Backup(db, settings, "1", stopped).applySync(root.toString()) {} }.isFailure)
        assertEquals(setOf("A"), hidden(Backup(db, settings, "1").snapshot()))
        db.close()
    }

    @Test
    fun r8AStopDuringARestoresReloadKeepsTheChoices() = runBlocking {
        val db = newDb(); val settings = newSettings()
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "http://p"))
        db.channels().insertAll(listOf("A", "B").map { channel(pid, it) })
        db.channels().setHidden(pid, listOf("A"), true)
        val json = Backup(db, settings, "1").toJson()
        val waiting = File(context.filesDir, "risks-waiting-${System.nanoTime()}.json")
        var calls = 0
        // The second time choices are applied (after the reloads) the app is gone; the reload itself never loaded.
        val choices = ChannelChoices(db, waiting) { block -> if (++calls == 2) throw IllegalStateException("the app stopped"); block() }
        assertTrue(runCatching { Backup(db, settings, "1", choices).restore(json) {} }.isFailure)
        assertEquals(setOf("A"), hidden(Backup(db, settings, "1", ChannelChoices(db, waiting)).snapshot()))
        // Once the playlist loads, the waiting choice lands on it.
        db.channels().insertAll(listOf("A", "B").map { channel(pid, it) })
        ChannelChoices(db, waiting).applyWaiting(pid)
        assertTrue(db.channels().byKey(pid, "A")!!.hidden)
        waiting.delete()
        db.close()
    }

    // ---------------------------------------------------------------------------------------------------------------
    // R10: Wi-Fi sync.

    // A setup sent by another device waits while this device's own sync holds the lock.
    @Test
    fun r10ASetupSentOverWifiIsAppliedUnderTheSyncLock() = runBlocking {
        val side = Device(setup())
        val lock = Mutex()
        val answers = LanAnswers(side, lock) { "id-1" }
        lock.lock()
        val put = async(kotlinx.coroutines.Dispatchers.Default) { answers.answer(mapOf("action" to "sync_put", "data" to setup(zoom = "150"))) }
        delay(200)
        assertEquals("100", zoom(side.json))
        lock.unlock()
        assertEquals("""{"ok":true}""", put.await())
        assertEquals("150", zoom(side.json))
        assertEquals("id-1", JSONObject(answers.answer(mapOf("action" to "sync_id"))).getString("id"))
    }

    /** A device on the Wi-Fi answering /api as LanHost does (PhoneLink), with its own install id ([id] null: an older version). */
    private fun host(id: String?, setup: String?): MockWebServer = MockWebServer().apply {
        var held = setup
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val form = request.body.readUtf8().split('&').associate { p ->
                    java.net.URLDecoder.decode(p.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(p.substringAfter('='), "UTF-8")
                }
                val body = when (form["action"]) {
                    "sync_id" -> id?.let { JSONObject().put("id", it).toString() } ?: "{}"
                    "sync_get" -> held ?: "{}"
                    "sync_put" -> { held = form["data"]; """{"ok":true}""" }
                    else -> "{}"
                }
                return MockResponse().setBody(body)
            }
        }
        start()
    }

    // Two devices of the same model are two peers: the second never reuses the first one's sync memory.
    @Test
    fun r10TwoDevicesOfOneModelKeepSeparateBases() = runBlocking {
        val one = host("install-1", null)
        val two = host("install-2", setup(listOf(fav("other"))))
        val tv = Device(setup(listOf(fav("x"))))
        val bases = Bases()
        val storeOne = LanStore(OkHttpClient(), one.url("/").toString().trimEnd('/'), "1234", "onn 4K")
        val storeTwo = LanStore(OkHttpClient(), two.url("/").toString().trimEnd('/'), "1234", "onn 4K")
        assertEquals(SyncResult.SENT, SyncEngine(tv, bases).sync(storeOne))
        assertEquals(SyncResult.CHOOSE, SyncEngine(tv, bases).sync(storeTwo))
        assertNotEquals(storeOne.id, storeTwo.id)
        assertEquals(setOf("x"), keys(tv.json))
        // An older version that has no install id: the name alone, as before.
        val old = host(null, null)
        val storeOld = LanStore(OkHttpClient(), old.url("/").toString().trimEnd('/'), "1234", "onn 4K")
        storeOld.read()
        assertEquals("lan:onn 4K", storeOld.id)
        one.shutdown(); two.shutdown(); old.shutdown()
    }

    // ---------------------------------------------------------------------------------------------------------------

    // R12: two first writers made two files on Drive: every device reads the oldest, whatever order Drive lists them in.
    @Test
    fun r12DriveAlwaysReadsTheOldestOfTwoFiles() = runBlocking {
        var listings = 0
        val asked = ArrayList<String>()
        val files = listOf(Triple("new", "2026-12-02T00:00:00Z", "newer setup"), Triple("old", "2026-12-01T00:00:00Z", "older setup"))
        val drive = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    return when {
                        url.encodedPath == "/token" -> MockResponse().setBody(JSONObject().put("access_token", "t").put("expires_in", 3600).toString())
                        url.encodedPath == "/drive/v3/files" -> {
                            listings++
                            asked += url.queryParameter("orderBy").orEmpty()
                            // Without an order Drive may list them either way: alternate.
                            val list = if (url.queryParameter("orderBy") == "createdTime") files.sortedBy { it.second }
                            else if (listings % 2 == 0) files else files.reversed()
                            MockResponse().setBody(JSONObject().put("files", JSONArray(list.map { JSONObject().put("id", it.first) })).toString())
                        }
                        url.encodedPath.startsWith("/drive/v3/files/") -> MockResponse().setBody(files.first { it.first == url.pathSegments.last() }.third)
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            start()
        }
        val base = drive.url("/").toString().trimEnd('/')
        val store = DriveStore(OkHttpClient(), DriveAuth(OkHttpClient(), "client", "secret", oauthBase = base), "refresh", driveBase = base)
        repeat(4) { assertEquals("older setup", store.read()) }
        assertTrue(asked.all { it == "createdTime" })
        drive.shutdown()
    }

    // The note is cleared by a sync that has nothing to say.
    @Test
    fun aQuietSyncHasNoNote() = runBlocking {
        val (store, _, tv) = household(setup(listOf(fav("x"))))
        val engine = SyncEngine(tv.first, tv.second)
        assertEquals(SyncResult.IN_SYNC, engine.sync(store))
        assertNull(engine.note)
        assertFalse(store.json.isNullOrEmpty())
    }
}
