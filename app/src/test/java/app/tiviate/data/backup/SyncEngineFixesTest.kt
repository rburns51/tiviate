package app.tiviate.data.backup

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SettingsStore
import app.tiviate.data.db.TiviateDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The device sync's fixes: version-checked writes, no empty overwrite, newer setups read, sets merged row by row. */
@RunWith(AndroidJUnit4::class)
class SyncEngineFixesTest {

    private fun fav(vararg keys: String) = JSONArray(keys.map { JSONObject().put("playlistId", 1).put("stableKey", it).put("addedAt", 1) })

    private fun setup(favorites: JSONArray, zoom: String = "100", history: String = "h", playlists: Int = 1) =
        JSONObject().put("app", "Tiviate").put("format", 1).put("createdAt", 1).put("version", "x")
            .put("tables", JSONObject().put("favorite", favorites).put("history", history)
                .put("playlist", JSONArray((1..playlists).map { JSONObject().put("id", it) })))
            .put("settings", JSONObject().put("zoom", zoom)).toString()

    private fun keys(json: String?) = JSONObject(json!!).getJSONObject("tables").getJSONArray("favorite").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("stableKey") }.toSet() }

    private class Device(var json: String, var empty: Boolean = false) : SyncSide {
        override suspend fun snapshot() = json
        override suspend fun apply(json: String) { this.json = json; empty = false }
        override suspend fun isEmpty() = empty
    }

    /** A store with versions; [interloper] writes once between a device's read and its write. */
    private class VersionedStore(var json: String? = null) : SyncStore {
        override val id = "v"
        var version = 0
        var interloper: ((String?) -> String)? = null
        override suspend fun read() = json
        override suspend fun write(json: String) { this.json = json; version++ }
        override suspend fun readTagged() = TaggedSetup(json, if (json == null) null else "v$version")
        override suspend fun writeIf(json: String, tag: String?) {
            interloper?.let { interloper = null; this.json = it(this.json); version++ }
            if (tag != (if (this.json == null) null else "v$version")) throw StoreChanged()
            write(json)
        }
    }

    private class PlainStore(var json: String?) : SyncStore {
        override val id = "plain"
        var reads = 0
        var onRead: (Int) -> Unit = {}
        override suspend fun read(): String? { reads++; onRead(reads); return json }
        override suspend fun write(json: String) { this.json = json }
    }

    private class Bases : SyncBases {
        val map = HashMap<String, Pair<String?, String?>>()
        override suspend fun get(storeId: String) = map[storeId] ?: (null to null)
        override suspend fun set(storeId: String, local: String?, remote: String?) { map[storeId] = local to remote }
    }

    // R4: another device writes between this one's read and write: the write is refused, read again, merged, sent.
    @Test
    fun aStoreChangedUnderneathIsReadAgainAndNothingIsLost() = runBlocking {
        val store = VersionedStore()
        val tv = Device(setup(fav("x")))
        val bases = Bases()
        SyncEngine(tv, bases).sync(store)
        tv.json = setup(fav("x"), zoom = "120")
        store.interloper = { JSONObject(it!!).also { o -> o.getJSONObject("tables").put("history", "phone watched") }.toString() }
        val result = SyncEngine(tv, bases).sync(store)
        assertEquals(SyncResult.MERGED, result)
        val o = JSONObject(store.json!!)
        assertEquals("120", o.getJSONObject("settings").getString("zoom"))
        assertEquals("phone watched", o.getJSONObject("tables").getString("history"))
        assertEquals("phone watched", JSONObject(tv.json).getJSONObject("tables").getString("history"))
    }

    // The default check for stores without versions: read again and compare just before writing.
    @Test
    fun aStoreWithoutVersionsComparesBeforeWriting() = runBlocking {
        val store = PlainStore(setup(fav("x")))
        val tv = Device(setup(fav("x")))
        val bases = Bases()
        SyncEngine(tv, bases).sync(store)
        tv.json = setup(fav("x", "t"))
        store.reads = 0
        store.onRead = { n -> if (n == 2) store.json = setup(fav("x", "p")) } // the check just before writing sees another device's write
        SyncEngine(tv, bases).sync(store)
        val json = store.json
        assertEquals(setOf("x", "p", "t"), keys(json))
    }

    // An empty device (no playlist) never overwrites a set-up store, even with bases from an earlier sync.
    @Test
    fun anEmptyDeviceTakesInsteadOfSending() = runBlocking {
        val store = VersionedStore()
        val bases = Bases()
        val tv = Device(setup(fav("x")))
        SyncEngine(tv, bases).sync(store)
        tv.json = setup(JSONArray(), playlists = 0); tv.empty = true
        assertEquals(SyncResult.RECEIVED, SyncEngine(tv, bases).sync(store))
        assertEquals(setOf("x"), keys(store.json))
        assertEquals(setOf("x"), keys(tv.json))
    }

    // A setup from a newer app: synced, and what this version doesn't read is written back untouched.
    @Test
    fun aNewerSetupIsReadAndItsUnknownPartsKept() = runBlocking {
        val store = VersionedStore()
        val bases = Bases()
        val tv = Device(setup(fav("x")))
        SyncEngine(tv, bases).sync(store)
        store.json = JSONObject(store.json!!).put("format", 7).put("gizmo", JSONObject().put("a", 1))
            .also { it.getJSONObject("tables").put("future_table", JSONArray().put(1)) }.toString()
        tv.json = setup(fav("x"), zoom = "130")
        val result = SyncEngine(tv, bases).sync(store)
        assertTrue(result != SyncResult.FAILED)
        val o = JSONObject(store.json!!)
        assertEquals(7, o.getInt("format"))
        assertEquals(1, o.getJSONObject("gizmo").getInt("a"))
        assertEquals(1, o.getJSONObject("tables").getJSONArray("future_table").length())
        assertEquals("130", o.getJSONObject("settings").getString("zoom"))
    }

    // R1 and R2 on the device sync: both changed the favourites; every addition stays and removals are honoured.
    @Test
    fun favouritesChangedOnBothSidesMergeRowByRow() = runBlocking {
        val store = VersionedStore()
        val phone = Device(setup(fav("x", "y")))
        val tv = Device(setup(fav("x", "y")))
        val phoneBases = Bases(); val tvBases = Bases()
        SyncEngine(phone, phoneBases).sync(store)
        SyncEngine(tv, tvBases).sync(store)
        phone.json = setup(fav("y", "a")) // removed x, added a
        tv.json = setup(fav("x", "y", "b")) // added b
        SyncEngine(phone, phoneBases).sync(store)
        assertEquals(SyncResult.MERGED, SyncEngine(tv, tvBases).sync(store))
        SyncEngine(phone, phoneBases).sync(store)
        assertEquals(setOf("y", "a", "b"), keys(store.json))
        assertEquals(setOf("y", "a", "b"), keys(tv.json))
        assertEquals(setOf("y", "a", "b"), keys(phone.json))
    }

    // WebDAV: If-None-Match for the first write, If-Match with the ETag after; a 412 is a changed store.
    @Test
    fun webDavWritesOnlyOverTheVersionItRead() = runBlocking {
        var body: String? = null
        var etag = 0
        val seen = ArrayList<String>()
        val server = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = synchronized(this) {
                    when (request.method) {
                        "GET" -> body?.let { MockResponse().setBody(it).setHeader("ETag", "\"$etag\"") } ?: MockResponse().setResponseCode(404)
                        else -> {
                            val match = request.getHeader("If-Match"); val none = request.getHeader("If-None-Match")
                            seen += "match=$match none=$none"
                            if ((none == "*" && body != null) || (match != null && match != "\"$etag\"")) MockResponse().setResponseCode(412)
                            else { body = request.body.readUtf8(); etag++; MockResponse().setResponseCode(201) }
                        }
                    }
                }
            }
            start()
        }
        val store = WebDavStore(OkHttpClient(), server.url("/dav").toString(), null, null)
        val first = store.readTagged()
        store.writeIf("one", first.tag)
        val second = store.readTagged()
        body = "someone else"; etag++
        val refused = runCatching { store.writeIf("two", second.tag) }.exceptionOrNull()
        assertTrue(refused is StoreChanged)
        assertEquals("someone else", body)
        assertEquals(listOf("match=null none=*", "match=\"1\" none=null"), seen)
        server.shutdown()
    }

    // A backup file from a newer version restores what this version reads.
    @Test
    fun aNewerBackupRestores() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries().build()
        val settings = SettingsStore.forFile(File(context.filesDir, "newer-${System.nanoTime()}.preferences_pb"))
        val json = JSONObject().put("app", "Tiviate").put("format", 9).put("version", "9.9")
            .put("tables", JSONObject().put("playlist", JSONArray().put(JSONObject().put("id", 1).put("name", "P").put("type", "M3U_URL").put("url", "http://p").put("sortIndex", 0).put("preferHls", 0).put("enabled", 1)
                .put("loadLive", 1).put("loadMovies", 1).put("loadSeries", 1).put("newColumn", "x")))
                .put("hologram", JSONArray()))
            .put("settings", JSONObject()).toString()
        Backup(db, settings, "1").restore(json) {}
        assertEquals("P", db.playlists().all().single().name)
        db.close()
    }
}
