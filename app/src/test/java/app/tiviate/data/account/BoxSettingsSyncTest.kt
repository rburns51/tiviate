package app.tiviate.data.account

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.BufferPreset
import app.tiviate.data.SettingsStore
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Each box's own settings on the account (the server repo's docs/BOX_SETTINGS.md), through FakeSedateServer. */
@RunWith(AndroidJUnit4::class)
class BoxSettingsSyncTest {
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
        private var wipe: (suspend () -> Unit)? = null
        override suspend fun token() = tok
        override suspend fun rejected(wipe: Boolean) {
            tok = null; state.value = null
            if (wipe) this.wipe?.invoke()
        }
        override fun onWipe(wipe: suspend () -> Unit) { this.wipe = wipe }
    }

    /** One TV: its own database and settings; [androidId] makes its box id, [device] its sign-in. */
    private inner class Tv(device: String, androidId: String = device, versionCode: Int = 97) {
        val db: TiviateDatabase = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries().build()
        val settings = SettingsStore.forFile(File(File(context.filesDir, "box-$device-${System.nanoTime()}").also { it.mkdirs() }, "settings.preferences_pb"))
        val session = FakeSession(server.url, server.signIn(device), device)
        val box = BoxIdentity(BoxIdentity.idFor(androidId), "Living room", "onn 4K Pro", "0.9.7", versionCode)
        val boxDoc = DocId(BoxSettings.BOX_SETTINGS, box.id)
        private val local = object : AccountLocal {
            override suspend fun reloadPlaylist(id: Long) { db.channels().insertAll(channels(id)) }
            override suspend fun loadGuides() {}
            override suspend fun remindersChanged() {}
        }
        var sync = newSync()
        private fun newSync() = AccountSync(db, settings, session, HttpAccountApi(OkHttpClient(), session), local, box = box)
        /** The app starts again: a new sync over the same database and settings (nothing kept in memory). */
        fun restart() { sync = newSync() }

        init { tvs += this }

        suspend fun addPlaylist() {
            val id = db.playlists().insert(PlaylistEntity(name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://p/list.m3u"))
            db.channels().insertAll(channels(id))
        }
        suspend fun sync() = assertTrue("sync finished", sync.syncNow())
        suspend fun now() = settings.settings.first()
        /** This box's document as the account holds it. */
        fun onAccount(): JSONObject = server.docs[boxDoc]!!.value as JSONObject
        fun accountSetting(key: String): Any? = onAccount().getJSONObject("settings").optJSONObject(key)?.opt("v")
    }

    private fun channels(pid: Long) = listOf("A", "B").mapIndexed { i, k ->
        ChannelEntity(
            playlistId = pid, stableKey = k, number = i + 1, name = "Channel $k", groupName = "News", logoUrl = null,
            streamUrl = "http://h/$k.ts", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null,
            logoFallback = null, catchupDays = null, sortIndex = i, syncStamp = 1, originalName = "Channel $k",
        )
    }

    private fun sent(id: DocId) = server.received.filter { it.getString("collection") == id.collection && it.getString("key") == id.key }

    /** The manager (device "admin") edits a box's document: [edit] changes a copy of the account's value. */
    private fun adminEdit(id: DocId, edit: (JSONObject) -> Unit) {
        val v = JSONObject(server.docs[id]!!.value.toString())
        edit(v)
        server.put(id, v, deviceId = "admin")
    }

    private fun enc(t: String, v: Any) = JSONObject().put("t", t).put("v", v)

    /** No pushed document ever carries a never-stored setting. */
    private fun assertNothingNeverStoredSent() {
        assertTrue(server.received.isNotEmpty())
        for (c in server.received) {
            val collection = c.getString("collection")
            if (collection == AccountDocs.SETTINGS) assertFalse(c.getString("key"), BoxSettings.neverStored(c.getString("key")))
            if (collection == BoxSettings.BOX_SETTINGS) {
                val keys = c.getJSONObject("value").getJSONObject("settings").keys().asSequence().toList()
                for (k in keys) assertFalse(k, BoxSettings.neverStored(k))
            }
        }
    }

    @Test
    fun theBoxDocumentGoesOutOnAChangeAndNotOnAQuietPass() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.settings.update { it.copy(bufferPreset = BufferPreset.LARGE) }
        a.sync()
        assertEquals(1, sent(a.boxDoc).size)
        assertEquals("LARGE", a.accountSetting("buffer_preset"))
        val doc = a.onAccount()
        assertEquals("onn 4K Pro", doc.getJSONObject("box").getString("model"))
        assertEquals(97, doc.getJSONObject("box").getInt("version_code"))
        assertEquals("a", doc.getJSONObject("box").getString("device_id"))
        // Shared settings stay out of the box document.
        assertFalse(doc.getJSONObject("settings").has("show_clock"))
        // Optional: CATALOG_DUMP=/some/folder writes the document there to look at.
        System.getenv("CATALOG_DUMP")?.let { File(it, "box_settings.json").writeText(doc.toString(2)) }

        a.sync(); a.sync()
        assertEquals("quiet passes write nothing", 1, sent(a.boxDoc).size)

        a.settings.update { it.copy(zoomPercent = 120) }
        a.sync()
        assertEquals(2, sent(a.boxDoc).size)
        assertEquals(120, a.accountSetting("zoom_percent"))
        a.sync()
        assertEquals(2, sent(a.boxDoc).size)
    }

    @Test
    fun anAdminEditIsAppliedHereAndNotEchoedBack() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.settings.update { it.copy(bufferPreset = BufferPreset.SMALL) }
        a.sync()
        val before = sent(a.boxDoc).size
        adminEdit(a.boxDoc) { v -> v.getJSONObject("settings").put("buffer_preset", enc("s", "VERY_LARGE")).put("audio_offset_ms", enc("i", 120)) }
        val version = server.docs[a.boxDoc]!!.version
        a.sync()
        assertEquals(BufferPreset.VERY_LARGE, a.now().bufferPreset)
        assertEquals(120, a.now().audioOffsetMs)
        a.sync(); a.sync()
        assertEquals("not echoed", before, sent(a.boxDoc).size)
        assertEquals(version, server.docs[a.boxDoc]!!.version)
        assertEquals("admin", server.docs[a.boxDoc]!!.deviceId)
    }

    @Test
    fun anotherBoxsDocumentIsIgnoredAndSurvives() = runBlocking {
        val other = DocId(BoxSettings.BOX_SETTINGS, BoxIdentity.idFor("someone-else"))
        val otherValue = JSONObject().put("box", JSONObject().put("name", "Kitchen")).put("settings", JSONObject().put("buffer_preset", enc("s", "VERY_LARGE")))
        server.put(other, otherValue, deviceId = "kitchen")
        val version = server.docs[other]!!.version
        val a = Tv("a"); a.addPlaylist()
        a.settings.update { it.copy(bufferPreset = BufferPreset.SMALL) }
        a.sync(); a.sync()
        assertEquals(BufferPreset.SMALL, a.now().bufferPreset)
        assertTrue(sent(other).isEmpty())
        assertEquals(version, server.docs[other]!!.version)
        assertEquals(otherValue.toString(), server.docs[other]!!.value.toString())
    }

    @Test
    fun unknownKeysSurviveARewrite() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.sync()
        adminEdit(a.boxDoc) { v ->
            v.getJSONObject("settings").put("future_setting", enc("b", true))
            v.getJSONObject("box").put("note", "Grandma's TV")
            v.put("presets_applied", 2)
        }
        a.sync()
        a.settings.update { it.copy(zoomPercent = 110) }
        a.sync()
        val doc = a.onAccount()
        assertEquals("a", server.docs[a.boxDoc]!!.deviceId)
        assertEquals(110, a.accountSetting("zoom_percent"))
        assertEquals(true, a.accountSetting("future_setting"))
        assertEquals("Grandma's TV", doc.getJSONObject("box").getString("note"))
        assertEquals(2, doc.getInt("presets_applied"))
    }

    @Test
    fun neverStoredKeysNeverAppearInAnyPushedDocument() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.settings.update {
            it.copy(
                lastChannelKey = "A", lastChannelPlaylistId = 1L, lastGroup = "News", recentSearches = listOf("news"),
                programmeHistory = listOf("x"), skippedUpdate = "1.0", syncMode = "webdav", syncWebdavPass = "secret",
                recDrive = true, recDriveRefresh = "token", zoomPercent = 130,
            )
        }
        val activePlaylist = a.settings.exportRaw()["active_playlist"]
        a.settings.putRaw(mapOf("defaults_version" to 1, "last_update_check" to 777L))
        a.sync()
        // Someone puts a never-stored key into the document: this box drops it at its next write.
        adminEdit(a.boxDoc) { v ->
            v.getJSONObject("settings").put("sync_webdav_pass", enc("s", "planted")).put("last_group", enc("s", "Kids"))
                .put("active_playlist", enc("l", 999L)).put("active_profile", enc("l", 998L)).put("last_update_check", enc("l", 12345L))
        }
        a.sync()
        assertEquals("News", a.now().lastGroup)
        assertEquals("secret", a.now().syncWebdavPass)
        val raw = a.settings.exportRaw()
        assertEquals(activePlaylist, raw["active_playlist"])
        assertEquals(null, raw["active_profile"])
        assertEquals(777L, raw["last_update_check"])
        a.settings.update { it.copy(zoomPercent = 140) }
        a.sync()
        assertNothingNeverStoredSent()
        for (k in listOf("sync_webdav_pass", "active_playlist", "active_profile", "last_update_check")) assertFalse(k, a.onAccount().getJSONObject("settings").has(k))
        assertEquals(140, a.accountSetting("zoom_percent"))
    }

    @Test
    fun aReinstalledBoxTakesTheAccountsValues() = runBlocking {
        val first = Tv("a-first", androidId = "android-1"); first.addPlaylist()
        first.settings.update { it.copy(bufferPreset = BufferPreset.VERY_LARGE, zoomPercent = 125, audioOffsetMs = -40) }
        first.sync()
        // The same box after a reinstall: nothing local, a new sign-in (new device id), the same ANDROID_ID.
        val again = Tv("a-again", androidId = "android-1")
        assertEquals(first.boxDoc, again.boxDoc)
        again.sync()
        assertEquals(BufferPreset.VERY_LARGE, again.now().bufferPreset)
        assertEquals(125, again.now().zoomPercent)
        assertEquals(-40, again.now().audioOffsetMs)
        assertEquals("a-again", again.onAccount().getJSONObject("box").getString("device_id"))
        assertEquals("VERY_LARGE", again.accountSetting("buffer_preset"))
        assertEquals(1, server.live(BoxSettings.BOX_SETTINGS).size)
    }

    @Test
    fun aFirstSignInWithNoDocumentPushesThisBoxsSettings() = runBlocking {
        val a = Tv("a") // no playlist yet: it still writes its own document
        a.settings.update { it.copy(zoomPercent = 105) }
        a.sync()
        assertEquals(105, a.accountSetting("zoom_percent"))
    }

    @Test
    fun onAConflictEachSideKeepsWhatOnlyItChangedAndTheAccountWinsTheRest() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.settings.update { it.copy(bufferPreset = BufferPreset.SMALL, zoomPercent = 100) }
        a.sync()
        // The manager changes the buffer and removes the audio offset key; meanwhile this box changes the buffer and zoom.
        adminEdit(a.boxDoc) { v -> v.getJSONObject("settings").put("buffer_preset", enc("s", "LARGE")).put("zoom_percent", enc("i", 100)).remove("audio_offset_ms") }
        a.settings.update { it.copy(bufferPreset = BufferPreset.MEDIUM, zoomPercent = 115, audioOffsetMs = 60) }
        a.sync()
        // Both changed the buffer: the account's value won.
        assertEquals(BufferPreset.LARGE, a.now().bufferPreset)
        assertEquals("LARGE", a.accountSetting("buffer_preset"))
        // Only this box changed the zoom: its value stayed and went out.
        assertEquals(115, a.now().zoomPercent)
        assertEquals(115, a.accountSetting("zoom_percent"))
        // The key the account's copy lacked keeps this box's value and goes out.
        assertEquals(60, a.now().audioOffsetMs)
        assertEquals(60, a.accountSetting("audio_offset_ms"))
        // A change made after that goes out as usual.
        a.settings.update { it.copy(zoomPercent = 125) }
        a.sync()
        assertEquals(125, a.accountSetting("zoom_percent"))
        assertEquals("LARGE", a.accountSetting("buffer_preset"))
    }

    @Test
    fun aPushThatMeetsAnAdminEditMergesPerKey() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.settings.update { it.copy(bufferPreset = BufferPreset.MEDIUM, zoomPercent = 105) }
        a.sync()
        a.settings.update { it.copy(bufferPreset = BufferPreset.SMALL, zoomPercent = 120) }
        // The manager writes between this TV's pull and its push.
        var once = true
        server.beforeAnswer = { method ->
            if (method == "POST" && once) {
                once = false
                adminEdit(a.boxDoc) { v -> v.getJSONObject("settings").put("buffer_preset", enc("s", "VERY_LARGE")) }
            }
        }
        a.sync()
        server.beforeAnswer = null
        // Both changed the buffer: the account's value; only this box changed the zoom: its value, on both sides.
        assertEquals(BufferPreset.VERY_LARGE, a.now().bufferPreset)
        assertEquals("VERY_LARGE", a.accountSetting("buffer_preset"))
        assertEquals(120, a.now().zoomPercent)
        assertEquals(120, a.accountSetting("zoom_percent"))
    }

    @Test
    fun theManagerChangesOneKeyAndTheBoxAnotherAndBothSurvive() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.settings.update { it.copy(bufferPreset = BufferPreset.SMALL, zoomPercent = 105) }
        a.sync()
        adminEdit(a.boxDoc) { v -> v.getJSONObject("settings").put("buffer_preset", enc("s", "LARGE")) }
        a.settings.update { it.copy(zoomPercent = 130) }
        a.sync()
        assertEquals(BufferPreset.LARGE, a.now().bufferPreset)
        assertEquals(130, a.now().zoomPercent)
        assertEquals("LARGE", a.accountSetting("buffer_preset"))
        assertEquals(130, a.accountSetting("zoom_percent"))
        a.sync()
        assertEquals(BufferPreset.LARGE, a.now().bufferPreset)
        assertEquals(130, a.now().zoomPercent)
    }

    @Test
    fun whenBothChangeTheSameKeyTheAccountsValueWins() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.settings.update { it.copy(zoomPercent = 105) }
        a.sync()
        adminEdit(a.boxDoc) { v -> v.getJSONObject("settings").put("zoom_percent", enc("i", 90)) }
        a.settings.update { it.copy(zoomPercent = 140) }
        a.sync()
        assertEquals(90, a.now().zoomPercent)
        assertEquals(90, a.accountSetting("zoom_percent"))
        a.sync()
        assertEquals(90, a.now().zoomPercent)
        assertEquals("admin", server.docs[a.boxDoc]!!.deviceId)
    }

    @Test
    fun theBaseSurvivesARestart() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.settings.update { it.copy(bufferPreset = BufferPreset.SMALL, zoomPercent = 105) }
        a.sync()
        a.restart()
        // After the restart: the manager changes the buffer, this box the zoom. With the base forgotten, the
        // account's zoom would win; with it kept, each side's own change survives.
        adminEdit(a.boxDoc) { v -> v.getJSONObject("settings").put("buffer_preset", enc("s", "VERY_LARGE")) }
        a.settings.update { it.copy(zoomPercent = 135) }
        a.sync()
        assertEquals(BufferPreset.VERY_LARGE, a.now().bufferPreset)
        assertEquals(135, a.now().zoomPercent)
        assertEquals("VERY_LARGE", a.accountSetting("buffer_preset"))
        assertEquals(135, a.accountSetting("zoom_percent"))
    }

    @Test
    fun theCatalogIsWrittenOncePerVersion() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        val b = Tv("b", versionCode = 97)
        a.sync(); b.sync(); a.sync(); b.sync()
        val v97 = DocId(BoxSettings.SETTINGS_CATALOG, "v97")
        assertEquals(1, sent(v97).size)
        val cat = server.docs[v97]!!.value as JSONObject
        assertEquals(97, cat.getInt("version_code"))
        assertEquals(SettingsCatalog.keys().size, cat.getJSONArray("settings").length())
        val c = Tv("c", versionCode = 98)
        c.sync(); c.sync()
        assertEquals(1, sent(DocId(BoxSettings.SETTINGS_CATALOG, "v98")).size)
        assertEquals(1, sent(v97).size)
    }

    @Test
    fun twoTvsKeepTheirOwnBoxDocumentsWhileSharedSettingsConverge() = runBlocking {
        val a = Tv("a"); a.addPlaylist(); a.sync()
        val b = Tv("b"); b.sync()
        a.settings.update { it.copy(bufferPreset = BufferPreset.SMALL, showClock = false, fontSize = app.tiviate.data.FontSize.LARGE) }
        b.settings.update { it.copy(bufferPreset = BufferPreset.VERY_LARGE, zoomPercent = 90) }
        a.sync(); b.sync(); a.sync(); b.sync()
        assertEquals(2, server.live(BoxSettings.BOX_SETTINGS).size)
        assertEquals("SMALL", a.accountSetting("buffer_preset"))
        assertEquals("VERY_LARGE", b.accountSetting("buffer_preset"))
        assertEquals(BufferPreset.SMALL, a.now().bufferPreset)
        assertEquals(BufferPreset.VERY_LARGE, b.now().bufferPreset)
        assertEquals(100, a.now().zoomPercent)
        // Shared: the same on both, and in the settings collection, not in a box document.
        assertFalse(b.now().showClock)
        assertEquals(app.tiviate.data.FontSize.LARGE, b.now().fontSize)
        assertNotNull(server.docs[DocId(AccountDocs.SETTINGS, "font_size")])
        assertFalse(a.onAccount().getJSONObject("settings").has("font_size"))
        assertNothingNeverStoredSent()
    }

    @Test
    fun aRevokedTvKeepsItsBoxDocumentOnTheAccountAndItsSettingsHere() = runBlocking {
        val a = Tv("a"); a.addPlaylist()
        a.settings.update { it.copy(bufferPreset = BufferPreset.LARGE, zoomPercent = 120) }
        a.sync()
        val version = server.docs[a.boxDoc]!!.version
        val token = a.session.tok!!
        server.tokens.remove(token); server.revoked[token] = true
        assertFalse(a.sync.syncNow())
        assertEquals(BufferPreset.LARGE, a.now().bufferPreset)
        assertEquals(120, a.now().zoomPercent)
        assertEquals(version, server.docs[a.boxDoc]!!.version)
        assertFalse(server.docs[a.boxDoc]!!.deleted)
    }
}
