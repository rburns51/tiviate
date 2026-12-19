package app.tiviate.data.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Sync between devices: which way the setup goes, by what changed since the last sync. */
@RunWith(AndroidJUnit4::class)
class SyncEngineTest {

    private fun setup(favorites: String, createdAt: Long = 1, history: String = "h", lastGroup: String? = null) =
        JSONObject().put("app", "Tiviate").put("format", 1).put("createdAt", createdAt).put("version", "x")
            .put("tables", JSONObject().put("favorite", favorites).put("history", history))
            .put("settings", JSONObject().put("zoom", "100").apply { lastGroup?.let { put("group", it) } }).toString()

    private fun JSONObject.at(path: String): Any? = path.split('.').let { (a, b) -> getJSONObject(a).opt(b) }

    /** [roundTrip] changes what was applied, as a device that keeps some things its own way would. */
    private class Device(var json: String, var empty: Boolean = false, val roundTrip: (String) -> String = { it }) : SyncSide {
        var applied = 0
        override suspend fun snapshot() = json
        override suspend fun apply(json: String) { applied++; this.json = roundTrip(json); empty = false }
        override suspend fun isEmpty() = empty
    }

    private class Store(var json: String? = null) : SyncStore {
        override val id = "test"
        var writes = 0
        override suspend fun read() = json
        override suspend fun write(json: String) { writes++; this.json = json }
    }

    private class Bases : SyncBases {
        val map = HashMap<String, Pair<String?, String?>>()
        override suspend fun get(storeId: String) = map[storeId] ?: (null to null)
        override suspend fun set(storeId: String, local: String?, remote: String?) { map[storeId] = local to remote }
    }

    @Test
    fun theFirstDeviceSendsItsSetupAndTheSecondTakesIt() = runBlocking {
        val store = Store()
        val tv = Device(setup("a"))
        assertEquals(SyncResult.SENT, SyncEngine(tv, Bases()).sync(store))
        val phone = Device(setup("nothing yet"), empty = true)
        assertEquals("a new device takes the setup", SyncResult.RECEIVED, SyncEngine(phone, Bases()).sync(store))
        assertEquals(setup("a"), phone.json)
    }

    @Test
    fun onlyTheSideThatChangedGoesTheOtherWay() = runBlocking {
        val store = Store()
        val bases = Bases()
        val tv = Device(setup("a"))
        val engine = SyncEngine(tv, bases)
        engine.sync(store)
        assertEquals("nothing changed", SyncResult.IN_SYNC, engine.sync(store))
        assertEquals("the time it was made doesn't count", SyncResult.IN_SYNC, SyncEngine(Device(setup("a", createdAt = 99)), bases).sync(store))

        tv.json = setup("a,b")
        assertEquals(SyncResult.SENT, engine.sync(store))
        assertEquals(setup("a,b"), store.json)

        store.json = setup("a,b,c") // another device sent its change
        assertEquals(SyncResult.RECEIVED, engine.sync(store))
        assertEquals(setup("a,b,c"), tv.json)
        assertEquals(1, tv.applied)
    }

    @Test
    fun whenBothChangedTheDeviceYouSyncFromWins() = runBlocking {
        val store = Store()
        val tv = Device(setup("a"))
        val engine = SyncEngine(tv, Bases())
        engine.sync(store)
        tv.json = setup("tv's change")
        store.json = setup("phone's change")
        assertEquals(SyncResult.SENT, engine.sync(store))
        assertEquals(setup("tv's change"), store.json)
    }

    /** A favourite added on the phone isn't lost because the TV changed something else (its history) meanwhile. */
    @Test
    fun changesToDifferentPartsOnEachDeviceAreBothKept() = runBlocking {
        val store = Store()
        val tv = Device(setup("a"))
        val engine = SyncEngine(tv, Bases())
        engine.sync(store)
        tv.json = setup("a", history = "tv watched")
        store.json = setup("a,phone's favourite", lastGroup = "Sports")
        assertEquals(SyncResult.MERGED, engine.sync(store))
        for (json in listOf(tv.json, store.json!!)) {
            val o = JSONObject(json)
            assertEquals("a,phone's favourite", o.at("tables.favorite"))
            assertEquals("tv watched", o.at("tables.history"))
            assertEquals("Sports", o.at("settings.group"))
        }
        assertEquals(SyncResult.IN_SYNC, engine.sync(store))
    }

    /** A setting removed on the other device is removed here too. */
    @Test
    fun aPartRemovedOnTheOtherDeviceIsRemovedHere() = runBlocking {
        val store = Store()
        val tv = Device(setup("a", lastGroup = "News"))
        val engine = SyncEngine(tv, Bases())
        engine.sync(store)
        store.json = setup("a")
        assertEquals(SyncResult.RECEIVED, engine.sync(store))
        assertNull(JSONObject(tv.json).at("settings.group"))
    }

    /** What a device keeps its own way after taking a setup doesn't count as its change, or it would send back every time. */
    @Test
    fun whatADeviceKeepsItsOwnWayIsNotSentBackEveryTime() = runBlocking {
        val store = Store(setup("phone"))
        val tv = Device(setup("tv"), empty = true) { JSONObject(it).put("tables", JSONObject(it).getJSONObject("tables").put("history", "kept here")).toString() }
        val engine = SyncEngine(tv, Bases())
        assertEquals(SyncResult.RECEIVED, engine.sync(store))
        assertEquals(SyncResult.IN_SYNC, engine.sync(store))
        assertEquals(0, store.writes)
    }

    /** GitHub #92: "Sync failed: check the connection and the login" said nothing of what went wrong. */
    @Test
    fun aFailedSyncSaysWhy() = runBlocking {
        val refusing = object : SyncStore {
            override val id = "lan:box"
            override suspend fun read(): String? { throw java.io.IOException("HTTP 403") }
            override suspend fun write(json: String) {}
        }
        var why: Throwable? = null
        assertEquals(SyncResult.FAILED, SyncEngine(Device(setup("tv")), Bases()).sync(refusing, onFailure = { why = it }))
        assertEquals(SyncProblem.WRONG_CODE, syncProblem(why!!))
        assertEquals(SyncProblem.UNREACHABLE, syncProblem(java.net.ConnectException("failed to connect to /192.168.1.5 (port 8723)")))
        assertEquals(SyncProblem.UNREACHABLE, syncProblem(java.net.SocketTimeoutException("timeout")))
        assertEquals(SyncProblem.OTHER, syncProblem(org.json.JSONException("bad")))
    }

    /** The other device refuses every code for a while after too many wrong ones: still a code problem, not "HTTP 429". */
    @Test
    fun aLockedDeviceIsAWrongCode() {
        assertEquals(SyncProblem.WRONG_CODE, syncProblem(java.io.IOException("HTTP 429")))
    }

    /** GitHub #104, Reddit (Jack2102, n8th8n): "Sync failed: NetworkOnMainThreadException": the other device's answer was read on the screen's thread. */
    @Test
    fun aSyncTalksToTheOtherDeviceOffTheMainThread() = runBlocking {
        var onMain: Boolean? = null
        val store = object : SyncStore {
            override val id = "lan:box"
            override suspend fun read(): String? { onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper(); return null }
            override suspend fun write(json: String) {}
        }
        SyncEngine(Device(setup("tv")), Bases()).sync(store)
        assertEquals(false, onMain)
    }

    /** GitHub #92: an IPv6 address made "http://fe80::1%wlan0:8723", which no request can use. */
    @Test
    fun theOtherDevicesAddressIsOneARequestCanUse() {
        val v4 = java.net.InetAddress.getByName("192.168.1.5")
        val v6 = java.net.InetAddress.getByName("fd00::5")
        assertEquals("http://192.168.1.5:8723", DeviceSyncManager.peerUrl(listOf(v6, v4), 8723))
        assertEquals("http://[fd00:0:0:0:0:0:0:5]:8723", DeviceSyncManager.peerUrl(listOf(v6), 8723))
        assertEquals(null, DeviceSyncManager.peerUrl(emptyList(), 8723))
    }

    @Test
    fun twoSetUpDevicesSyncingForTheFirstTimeAskWhichSetupToKeep() = runBlocking {
        val store = Store(setup("phone"))
        val tv = Device(setup("tv"))
        val engine = SyncEngine(tv, Bases())
        assertEquals(SyncResult.CHOOSE, engine.sync(store))
        assertEquals("nothing was overwritten", setup("phone"), store.json)
        assertEquals(SyncResult.RECEIVED, engine.sync(store, SyncDirection.TAKE))
        assertEquals(setup("phone"), tv.json)
        tv.json = setup("tv again")
        assertEquals(SyncResult.SENT, engine.sync(store, SyncDirection.SEND))
        assertEquals(setup("tv again"), store.json)
    }

    @Test
    fun aStoreThatFailsLeavesBothSidesAsTheyWere() = runBlocking {
        val broken = object : SyncStore {
            override val id = "broken"
            override suspend fun read(): String? = throw java.io.IOException("offline")
            override suspend fun write(json: String) = throw java.io.IOException("offline")
        }
        val tv = Device(setup("a"))
        val bases = Bases()
        assertEquals(SyncResult.FAILED, SyncEngine(tv, bases).sync(broken))
        assertEquals(setup("a"), tv.json)
        assertNull(bases.map["broken"])
    }
}
