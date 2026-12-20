package app.tiviate.data.backup

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.Category
import app.tiviate.data.ChannelQuery
import app.tiviate.data.ChannelSort
import app.tiviate.data.Profiles
import app.tiviate.data.SettingsStore
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.CustomGroupEntity
import app.tiviate.data.db.CustomGroupMemberEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class BackupTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun newDb() = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries().build()
    private fun newSettings() = SettingsStore.forFile(File(context.filesDir, "backup-test-${System.nanoTime()}.preferences_pb"))
    private val source = newDb()
    private val target = newDb()

    @After
    fun tearDown() {
        source.close()
        target.close()
    }

    /** What the provider's playlist holds: the same two channels on every load. */
    private fun channels(pid: Long) = listOf("A", "B").mapIndexed { i, k ->
        ChannelEntity(
            playlistId = pid, stableKey = k, number = i + 1, name = "Channel $k", groupName = "News", logoUrl = null,
            streamUrl = "http://h/$k.ts", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null,
            logoFallback = null, catchupDays = null, sortIndex = i, syncStamp = 1, originalName = "Channel $k",
        )
    }

    @Test
    fun everythingTheViewerSetUpComesBackOnAnEmptyTv() = runBlocking {
        // A TV with a playlist (and its login), favourites, an own group, a hidden and a renamed channel,
        // a manual guide link and some settings.
        val pid = source.playlists().insert(
            PlaylistEntity(name = "My IPTV", type = PlaylistType.XTREAM, url = null, xtreamServer = "http://s", xtreamUser = "u", xtreamPass = "p"),
        )
        source.channels().insertAll(channels(pid))
        val b = source.channels().byKey(pid, "B")!!
        source.channels().setHidden(pid, listOf("A"), true)
        source.channels().setName(b.id, "My B", renamed = true)
        source.channels().setEpgOverride(b.id, "9:b.in", null)
        source.favorites().toggle(pid, "B", nowMs = 5)
        val gid = source.organise().insertCustomGroup(CustomGroupEntity(playlistId = pid, name = "Kids", position = 0))
        source.organise().addMembers(listOf(CustomGroupMemberEntity(gid, "A", 0)))
        source.epg().insertSource(EpgSourceEntity(url = "http://g/guide.xml", name = "Extra guide", origin = EpgOrigin.MANUAL, priority = 0))
        val settings = newSettings()
        settings.update { it.copy(activePlaylistId = pid, channelSort = ChannelSort.NAME, zoomPercent = 120, hiddenOptionCards = setOf("option_stats")) }

        val json = Backup(source, settings, "0.1.0").toJson(nowMs = 42)
        assertEquals("Tiviate", JSONObject(json).getString("app"))

        val restored = newSettings()
        var reloaded = emptyList<Long>()
        Backup(target, restored, "0.1.0").restore(json) { id ->
            reloaded = reloaded + id
            target.channels().insertAll(channels(id)) // what the real sync does: channels come back from the provider
        }

        assertEquals(listOf(pid), reloaded)
        val p = target.playlists().get(pid)!!
        assertEquals("My IPTV" to "p", p.name to p.xtreamPass)
        assertTrue("hidden channel stays hidden", target.channels().byKey(pid, "A")!!.hidden)
        val rb = target.channels().byKey(pid, "B")!!
        assertEquals("My B", rb.name)
        assertEquals("9:b.in", rb.epgOverride)
        assertEquals(setOf("B"), target.favorites().observeKeys(pid).first().toSet())
        assertEquals("Kids", target.organise().customGroups(pid).first().single().name)
        assertEquals(listOf("A"), target.organise().memberKeys(gid))
        assertEquals(listOf("Extra guide"), target.epg().observeSources().first().map { it.name })
        val s = restored.settings.first()
        assertEquals(pid, s.activePlaylistId)
        assertEquals(ChannelSort.NAME, s.channelSort)
        assertEquals(120, s.zoomPercent)
        assertEquals(setOf("option_stats"), s.hiddenOptionCards)
    }

    /** Moving to the renamed app on Google Play (owner, 8 Dec 2026): films' progress, watched marks and each title's choices come too. */
    /** Sync between devices: a device's own sync setup (and its password) never leaves it, in backups or synced setups. */
    @Test
    fun backupsAndSyncedSetupsLeaveOutThisDevicesSyncSettings() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "http://x/list.m3u", lastSyncAt = 77))
        val settings = newSettings()
        settings.update { it.copy(activePlaylistId = pid, syncMode = "webdav", syncWebdavPass = "secret", zoomPercent = 110) }
        val backup = Backup(source, settings, "1").toJson()
        val snapshot = Backup(source, settings, "1").snapshot()
        for (json in listOf(backup, snapshot)) {
            assertTrue(json, !json.contains("sync_webdav_pass") && !json.contains("secret") && !json.contains("sync_mode"))
            assertTrue("the viewer's own settings go", json.contains("zoom"))
        }
        assertTrue("a refresh time isn't a change", !JSONObject(snapshot).getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).has("lastSyncAt"))
    }

    /** Sync with the same playlists on both devices: the viewer's choices change, nothing reloads, this device's sync setup stays. */
    @Test
    fun aSyncedSetupWithTheSamePlaylistsChangesOnlyTheViewersChoices() = runBlocking {
        for (db in listOf(source, target)) {
            db.playlists().insert(PlaylistEntity(id = 1, name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
            db.channels().insertAll(channels(1))
        }
        target.channels().setHidden(1, listOf("B"), true) // hidden here, shown on the other device
        source.channels().setHidden(1, listOf("A"), true)
        source.favorites().toggle(1, "B", nowMs = 5)
        val theirs = newSettings().also { it.update { s -> s.copy(activePlaylistId = 1, bannerTimeoutMs = 6_000) } }
        val mine = newSettings().also { it.update { s -> s.copy(activePlaylistId = 1, syncMode = "webdav", syncWebdavUrl = "https://dav/x") } }

        var reloaded = 0
        Backup(target, mine, "1").applySync(Backup(source, theirs, "1").snapshot()) { reloaded++ }

        assertEquals("the same playlists don't reload", 0, reloaded)
        assertEquals(setOf("B"), target.favorites().observeKeys(1).first().toSet())
        assertTrue(target.channels().byKey(1, "A")!!.hidden)
        assertTrue("shown again, as on the other device", !target.channels().byKey(1, "B")!!.hidden)
        val s = mine.settings.first()
        assertEquals("a shared setting arrives (zoom stays on each device now)", 6_000, s.bannerTimeoutMs)
        assertEquals("webdav" to "https://dav/x", s.syncMode to s.syncWebdavUrl)
    }

    /** Where each device is (its last channel and group, its profile, its own folders) isn't synced: it would count as a change all the time. */
    @Test
    fun aSyncedSetupLeavesOutWhereThisDeviceIs() = runBlocking {
        for (db in listOf(source, target)) db.playlists().insert(PlaylistEntity(id = 1, name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        val theirs = newSettings().also { it.update { s -> s.copy(activePlaylistId = 1, lastGroup = "Sports", lastChannelKey = "A", activeProfileId = 2, bannerTimeoutMs = 6_000) } }
        val mine = newSettings().also { it.update { s -> s.copy(activePlaylistId = 1, lastGroup = "News", lastChannelKey = "B", activeProfileId = 1) } }
        val snapshot = Backup(source, theirs, "1").snapshot()
        assertTrue(snapshot, !snapshot.contains("last_group") && !snapshot.contains("last_channel_key") && !snapshot.contains("active_profile"))
        assertTrue("a backup still keeps them", Backup(source, theirs, "1").toJson().contains("last_group"))
        Backup(target, mine, "1").applySync(snapshot) {}
        val s = mine.settings.first()
        assertEquals(6_000, s.bannerTimeoutMs)
        assertEquals(Triple("News", "B", 1L), Triple(s.lastGroup, s.lastChannelKey, s.activeProfileId))
    }

    /** The whole way round with the real setup: this device sends, the other device adds a favourite, it arrives here. */
    @Test
    fun aFavouriteAddedOnTheOtherDeviceArrivesThroughSync() = runBlocking {
        source.playlists().insert(PlaylistEntity(id = 1, name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        source.channels().insertAll(channels(1))
        val settings = newSettings().also { it.update { s -> s.copy(activePlaylistId = 1) } }
        val side = object : SyncSide {
            val b = Backup(source, settings, "1")
            override suspend fun snapshot() = b.snapshot()
            override suspend fun apply(json: String) = b.applySync(json) {}
            override suspend fun isEmpty() = false
        }
        val store = object : SyncStore {
            override val id = "mem"
            var json: String? = null
            override suspend fun read() = json
            override suspend fun write(json: String) { this.json = json }
        }
        val bases = object : SyncBases {
            val m = HashMap<String, Pair<String?, String?>>()
            override suspend fun get(storeId: String) = m[storeId] ?: (null to null)
            override suspend fun set(storeId: String, local: String?, remote: String?) { m[storeId] = local to remote }
        }
        val engine = SyncEngine(side, bases)
        assertEquals(SyncResult.SENT, engine.sync(store))
        assertEquals(SyncResult.IN_SYNC, engine.sync(store))
        val other = JSONObject(store.json!!)
        other.getJSONObject("tables").getJSONArray("favorite").put(JSONObject().put("playlistId", 1).put("stableKey", "B").put("addedAt", 5).put("position", 0))
        store.json = other.toString()
        assertEquals(SyncResult.RECEIVED, engine.sync(store))
        assertEquals(setOf("B"), source.favorites().observeKeys(1).first().toSet())
        assertEquals(SyncResult.IN_SYNC, engine.sync(store))
    }

    /** Two news channels and a cartoon channel in "Kids". */
    private fun householdChannels(pid: Long) =
        channels(pid) + channels(pid)[0].copy(stableKey = "C", number = 3, name = "Toons", groupName = "Kids", streamUrl = "http://h/C.ts", sortIndex = 2)

    /** Both devices with one playlist of [householdChannels]. */
    private suspend fun householdTv(db: TiviateDatabase) {
        db.playlists().insert(PlaylistEntity(id = 1, name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        db.channels().insertAll(householdChannels(1))
    }

    /** Profiles "Me" (1) and "Kid" (2, Kids group only), as sync brings them to both devices. */
    private suspend fun meAndKid(profiles: Profiles) {
        profiles.enable("Me")
        profiles.add("Kid", kids = true, allowed = setOf(Profiles.groupKey(1, "Kids")))
    }

    private suspend fun visible(db: TiviateDatabase) = db.channels().listRaw(ChannelQuery.select(1, Category.All, ChannelSort.PLAYLIST)).map { it.stableKey }

    /** The kids profile's groups (kids_group) belong to the profile watching on each device, not to the synced setup. */
    @Test
    fun aSyncNeverChangesWhatThisDevicesProfileMaySee() = runBlocking {
        householdTv(source); householdTv(target)
        val theirs = newSettings(); val mine = newSettings()
        meAndKid(Profiles(source, theirs)); meAndKid(Profiles(target, mine))
        Profiles(target, mine).switchTo(2) // the TV is on the kids profile, the phone stays on "Me"
        assertEquals(listOf("C"), visible(target))

        Backup(target, mine, "1").applySync(Backup(source, theirs, "1").snapshot()) {}
        assertEquals("the kid still sees only the Kids group", listOf("C"), visible(target))

        Backup(source, theirs, "1").applySync(Backup(target, mine, "1").snapshot()) {}
        assertEquals("the grown-up phone doesn't take the TV's kids limits", listOf("A", "B", "C"), visible(source))

        // The parent lets the kid see News too, on the phone: that does reach the TV.
        Profiles(source, theirs).setAllowed(2, setOf(Profiles.groupKey(1, "Kids"), Profiles.groupKey(1, "News")))
        Backup(target, mine, "1").applySync(Backup(source, theirs, "1").snapshot()) {}
        assertEquals(listOf("A", "B", "C"), visible(target))
        assertEquals(2L, mine.settings.first().activeProfileId)
    }

    /** Profiles turned off on the phone reach the TV: its kid on "Kid" no longer has kids limits, so none stay behind. */
    @Test
    fun aSyncThatTurnsProfilesOffLeavesNoKidsLimits() = runBlocking {
        householdTv(source); householdTv(target)
        val theirs = newSettings(); val mine = newSettings()
        meAndKid(Profiles(source, theirs)); meAndKid(Profiles(target, mine))
        Profiles(target, mine).switchTo(2)
        assertEquals(listOf("C"), visible(target))

        Profiles(source, theirs).disable()
        Backup(target, mine, "1").applySync(Backup(source, theirs, "1").snapshot()) {}
        assertEquals(false, mine.settings.first().profiles)
        assertEquals(false, Profiles(target, mine).kidsOn.first())
        assertEquals("no kids limits with profiles off", listOf("A", "B", "C"), visible(target))
    }

    /** Other playlists on the other device (the sync restores them): the kids profile watching here still keeps its limits. */
    @Test
    fun aSyncThatRestoresKeepsThisDevicesKidsLimits() = runBlocking {
        householdTv(source); householdTv(target)
        source.playlists().update(source.playlists().get(1)!!.copy(name = "Renamed on the phone"))
        val theirs = newSettings(); val mine = newSettings()
        meAndKid(Profiles(source, theirs)); meAndKid(Profiles(target, mine))
        Profiles(target, mine).switchTo(2)

        Backup(target, mine, "1").applySync(Backup(source, theirs, "1").snapshot()) { target.channels().insertAll(householdChannels(1)) }
        assertEquals(listOf("C"), visible(target))
    }

    /** A backup file replaces the profile watching too: the limits are the restored profile's. */
    @Test
    fun aRestoredBackupLimitsChannelsByTheProfileItRestores() = runBlocking {
        householdTv(source)
        val theirs = newSettings()
        meAndKid(Profiles(source, theirs))
        val grownUp = Backup(source, theirs, "1").toJson()
        Profiles(source, theirs).switchTo(2)
        val kids = Backup(source, theirs, "1").toJson()
        val reload: suspend (Long) -> Unit = { id -> target.channels().insertAll(householdChannels(id)) }

        val mine = newSettings()
        Backup(target, mine, "1").restore(kids, reloadPlaylist = reload)
        assertEquals(2L, mine.settings.first().activeProfileId)
        assertEquals(listOf("C"), visible(target))

        Backup(target, mine, "1").restore(grownUp, reloadPlaylist = reload)
        assertEquals(1L, mine.settings.first().activeProfileId)
        assertEquals(listOf("A", "B", "C"), visible(target))
    }

    /** Other playlists on the other device: they come over and load, as in a restore. */
    @Test
    fun aSyncedSetupWithOtherPlaylistsLoadsThem() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "Theirs", type = PlaylistType.M3U_URL, url = "http://x/theirs.m3u"))
        target.playlists().insert(PlaylistEntity(name = "Mine", type = PlaylistType.M3U_URL, url = "http://x/mine.m3u"))
        val reloaded = ArrayList<Long>()
        Backup(target, newSettings(), "1").applySync(Backup(source, newSettings(), "1").snapshot()) { reloaded += it }
        assertEquals(listOf(pid), reloaded)
        assertEquals(listOf("Theirs"), target.playlists().all().map { it.name })
    }

    /** One app under three names (Tiviate on GitHub, TVphile on Google Play, Couchwave TV before): each one's backup restores in the other. */
    @Test
    fun aBackupFromTheAppsOtherNamesRestores() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "From Play", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        for (name in listOf("TVphile", "Couchwave", "Tiviate")) {
            val json = JSONObject(Backup(source, newSettings(), "1.0.0").toJson()).put("app", name).toString()
            val into = newDb()
            Backup(into, newSettings(), "0.8.6").restore(json) {}
            assertEquals(name, "From Play", into.playlists().get(pid)!!.name)
            into.close()
        }
        assertTrue("another app's backup is refused", runCatching {
            Backup(newDb(), newSettings(), "0.8.6").restore(JSONObject(Backup(source, newSettings(), "1.0.0").toJson()).put("app", "Other").toString()) {}
        }.isFailure)
    }

    @Test
    fun filmProgressWatchedMarksAndTitleChoicesComeBack() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "VOD", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        source.openHelper.writableDatabase.run {
            execSQL("INSERT INTO watch_progress (playlistId, itemKey, title, poster, positionMs, durationMs, updatedAt, finished) VALUES ($pid, 'movie:7', 'Film', NULL, 600000, 5400000, 1, 0)")
            execSQL("INSERT INTO vod_mark (playlistId, itemKey, kind, addedAt) VALUES ($pid, 'movie:7', 1, 2)")
            execSQL("INSERT INTO title_pref (playlistId, titleKey, audioLang, textLang) VALUES ($pid, 'movie:7', 'tr', 'en')")
        }
        val json = Backup(source, newSettings(), "0.8.4").toJson(nowMs = 42)
        Backup(target, newSettings(), "0.8.4").restore(json) {}

        fun count(sql: String) = target.openHelper.readableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }
        assertEquals("where the film was stopped", 1, count("SELECT COUNT(*) FROM watch_progress WHERE itemKey = 'movie:7' AND positionMs = 600000"))
        assertEquals("its mark", 1, count("SELECT COUNT(*) FROM vod_mark WHERE itemKey = 'movie:7'"))
        assertEquals("its audio and subtitle choice", 1, count("SELECT COUNT(*) FROM title_pref WHERE titleKey = 'movie:7' AND audioLang = 'tr' AND textLang = 'en'"))
    }

    /** GitHub #45: a restore cut short (the app closed, the provider slow) leaves its playlists to load at the next start. */
    @Test
    fun aRestoredPlaylistLoadsAgainWhenItsReloadDidNotFinish() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/l.m3u", lastSyncAt = 1_000))
        val json = Backup(source, newSettings(), "0.1.0").toJson(nowMs = 42)
        Backup(target, newSettings(), "0.1.0").restore(json) { throw java.io.IOException("provider unreachable") }
        assertEquals("not loaded yet, so the next start loads it", null, target.playlists().get(pid)!!.lastSyncAt)
    }

    @Test
    fun aBackupThatCantBeWrittenLeavesEverythingAsItWas() = runBlocking {
        val pid = target.playlists().insert(PlaylistEntity(name = "Mine", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        target.favorites().toggle(pid, "A", nowMs = 1)
        // A playlist row without its name (NOT NULL): the insert fails half-way through the restore.
        val broken = """{"app":"Tiviate","format":1,"tables":{"playlist":[{"id":7,"type":"M3U_URL"}]},"settings":{}}"""
        assertTrue(runCatching { Backup(target, newSettings(), "0.2.3").restore(broken) {} }.isFailure)
        assertEquals(listOf("Mine"), target.playlists().all().map { it.name })
        assertEquals(setOf("A"), target.favorites().observeKeys(pid).first().toSet())
    }

    /** A file that is wrong further on (a setting, a table that isn't a list) is refused before anything is replaced. */
    @Test
    fun aBackupWithABadPartLeavesEverythingAsItWas() = runBlocking {
        val theirs = source.playlists().insert(PlaylistEntity(name = "Theirs", type = PlaylistType.M3U_URL, url = "http://x/theirs.m3u"))
        source.favorites().toggle(theirs, "B", nowMs = 2)
        val good = JSONObject(Backup(source, newSettings(), "0.2.3").toJson())
        val pid = target.playlists().insert(PlaylistEntity(name = "Mine", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        target.favorites().toggle(pid, "A", nowMs = 1)
        val mine = newSettings().also { it.update { s -> s.copy(zoomPercent = 110) } }

        val broken = listOf(
            "a setting not in its typed form" to JSONObject(good.toString()).apply { getJSONObject("settings").put("zoom_percent", 5) },
            "a setting of the wrong kind" to JSONObject(good.toString()).apply { getJSONObject("settings").put("zoom_percent", JSONObject().put("t", "i").put("v", "x")) },
            "a table that isn't a list" to JSONObject(good.toString()).apply { getJSONObject("tables").put("favorite", "none") },
        )
        for ((what, json) in broken) {
            var reloaded = false
            assertTrue(what, runCatching { Backup(target, mine, "0.2.3").restore(json.toString()) { reloaded = true } }.isFailure)
            assertEquals(what, listOf("Mine"), target.playlists().all().map { it.name })
            assertEquals(what, setOf("A"), target.favorites().observeKeys(pid).first().toSet())
            assertEquals(what, 110, mine.settings.first().zoomPercent)
            assertTrue(what, !reloaded)
        }
        // A backup from an older version, without the parts added since, still restores.
        val older = JSONObject(good.toString()).apply { remove("channels"); remove("autoSources"); getJSONObject("tables").apply { remove("watch_progress"); remove("vod_mark") } }
        Backup(target, mine, "0.2.3").restore(older.toString()) {}
        assertEquals(listOf("Theirs"), target.playlists().all().map { it.name })
        assertEquals(setOf("B"), target.favorites().observeKeys(theirs).first().toSet())
        // A part written as null is missing, as before: no favourites and default settings, not a refused backup.
        val nulls = JSONObject(good.toString()).apply { put("settings", JSONObject.NULL); getJSONObject("tables").put("favorite", JSONObject.NULL) }
        Backup(target, mine, "0.2.3").restore(nulls.toString()) {}
        assertEquals(listOf("Theirs"), target.playlists().all().map { it.name })
        assertEquals(emptySet<String>(), target.favorites().observeKeys(theirs).first().toSet())
        assertEquals(100, mine.settings.first().zoomPercent)
    }

    @Test
    fun aBackupFromANewerVersionWithExtraColumnsStillRestores() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "My IPTV", type = PlaylistType.M3U_URL, url = "http://x/list.m3u"))
        val json = JSONObject(Backup(source, newSettings(), "0.2.3").toJson())
        json.getJSONObject("tables").getJSONArray("playlist").getJSONObject(0).put("someFutureColumn", 5)
        Backup(target, newSettings(), "0.2.3").restore(json.toString()) {}
        assertEquals("My IPTV", target.playlists().get(pid)!!.name)
    }

    /**
     * A new TV with no network yet (or the provider down) at restore time: the playlist doesn't load, so its channels
     * aren't there for the hidden, renamed and numbered channels in the backup. They wait and come with its first load.
     */
    @Test
    fun channelChoicesWaitForAPlaylistThatDidNotLoadAtRestore() = runBlocking {
        val m3u = File(context.filesDir, "restore-test-${System.nanoTime()}.m3u")
        m3u.writeText(
            "#EXTM3U\n" + listOf("A", "B", "C").joinToString("") { k ->
                "#EXTINF:-1 tvg-id=\"$k.tv\" group-title=\"News\",Channel $k\nhttp://h/$k.ts\n"
            },
        )
        val waiting = ChannelChoices(target, File(context.filesDir, "waiting-${System.nanoTime()}.json"))
        // As the app wires it: a load applies the choices waiting for that playlist.
        fun syncer(db: TiviateDatabase) =
            app.tiviate.data.sync.PlaylistSyncer(db, okhttp3.OkHttpClient(), openLocal = { File(it).inputStream() }, onLoaded = { waiting.applyWaiting(it) })
        val pid = source.playlists().insert(PlaylistEntity(name = "Local", type = PlaylistType.M3U_FILE, url = m3u.path))
        // The channel with this guide id (its stable key comes from the playlist).
        fun TiviateDatabase.ch(tvgId: String) = openHelper.readableDatabase
            .query("SELECT stableKey FROM channel WHERE playlistId = ? AND tvgId = ?", arrayOf<Any>(pid, tvgId))
            .use { c -> if (c.moveToFirst()) runBlocking { channels().byKey(pid, c.getString(0)) } else null }
        syncer(source).sync(pid)
        source.channels().setHidden(pid, listOf(source.ch("A.tv")!!.stableKey), true)
        source.ch("B.tv")!!.let { source.channels().setName(it.id, "My B", renamed = true); source.channels().setOwnNumber(it.id, 42) }
        val json = Backup(source, newSettings(), "0.1.0").toJson()

        Backup(target, newSettings(), "0.1.0", waiting).restore(json) { throw java.io.IOException("No network") }
        assertEquals("nothing loaded yet", 0, target.channels().count(pid))

        syncer(target).sync(pid) // the network is back: the next update loads the playlist
        assertTrue("hidden channel stays hidden", target.ch("A.tv")!!.hidden)
        val b = target.ch("B.tv")!!
        assertEquals("My B" to 42, b.name to b.number)
        assertTrue("untouched channel stays as the provider sends it", !target.ch("C.tv")!!.hidden)

        // Applied once: what the viewer changes afterwards isn't undone by the next update.
        target.channels().setHidden(pid, listOf(target.ch("A.tv")!!.stableKey), false)
        syncer(target).sync(pid)
        m3u.delete()
        assertTrue(!target.ch("A.tv")!!.hidden)
    }

    /** Channels "k0".."k(n-1)" of a playlist. */
    private fun numbered(pid: Long, n: Int) = (0 until n).map { i ->
        ChannelEntity(
            playlistId = pid, stableKey = "k$i", number = i + 1, name = "Channel $i", groupName = "News", logoUrl = null,
            streamUrl = "http://h/$i.ts", tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null,
            logoFallback = null, catchupDays = null, sortIndex = i, syncStamp = 1, originalName = "Channel $i",
        )
    }

    /** A setup synced before the playlist loaded carries no channel choices: the ones waiting for it must stay. */
    @Test
    fun waitingChannelChoicesSurviveASyncWithTheSamePlaylists() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "http://x/p.m3u"))
        source.channels().insertAll(numbered(pid, 3))
        source.channels().setHidden(pid, listOf("k0"), true)
        val json = Backup(source, newSettings(), "0.1.0").toJson()
        val choices = ChannelChoices(target, File(context.filesDir, "waiting-${System.nanoTime()}.json"))
        val settings = newSettings()
        Backup(target, settings, "0.1.0", choices).restore(json) { throw java.io.IOException("No network") }

        // This device's own setup comes back through sync (same playlists, no channels in it).
        Backup(target, settings, "0.1.0", choices).applySync(Backup(target, settings, "0.1.0", choices).snapshot()) {}
        target.channels().insertAll(numbered(pid, 3))
        choices.applyWaiting(pid)
        assertTrue("still hidden once the playlist loads", target.channels().byKey(pid, "k0")!!.hidden)
    }

    /** Many hidden channels (whole countries): whether a playlist has channels is asked once, not per channel. */
    @Test
    fun manyChannelChoicesApplyInOnePass() = runBlocking {
        val counts = java.util.concurrent.atomic.AtomicInteger()
        val counted = Room.inMemoryDatabaseBuilder(context, TiviateDatabase::class.java).allowMainThreadQueries()
            .setQueryCallback({ sql, _ -> if (sql.contains("COUNT(*) FROM channel")) counts.incrementAndGet() }, { it.run() })
            .build()
        try {
            val n = 2_000
            val pid = source.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "http://x/p.m3u"))
            source.channels().insertAll(numbered(pid, n))
            source.channels().setHidden(pid, (0 until n).map { "k$it" }, true)
            val json = Backup(source, newSettings(), "0.1.0").toJson()
            counted.playlists().insert(PlaylistEntity(id = pid, name = "P", type = PlaylistType.M3U_URL, url = "http://x/p.m3u"))
            counted.channels().insertAll(numbered(pid, n))
            counts.set(0)
            ChannelChoices(counted, null).apply(JSONObject(json))
            assertEquals("one look per playlist", 1, counts.get())
            assertEquals(n, (0 until n).count { counted.channels().byKey(pid, "k$it")!!.hidden })
        } finally {
            counted.close()
        }
    }

    /** A playlist load running when the restore applies its choices: they wait for the load, then go straight onto it. */
    @Test
    fun channelChoicesWaitForALoadThatIsRunning() = runBlocking {
        val pid = source.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "http://x/p.m3u"))
        source.channels().insertAll(numbered(pid, 3))
        source.channels().setHidden(pid, listOf("k0"), true)
        val root = JSONObject(Backup(source, newSettings(), "0.1.0").toJson())
        target.playlists().insert(PlaylistEntity(id = pid, name = "P", type = PlaylistType.M3U_URL, url = "http://x/p.m3u"))
        val loading = kotlinx.coroutines.sync.Mutex(locked = true) // a load has started, nothing written yet
        val file = File(context.filesDir, "waiting-${System.nanoTime()}.json")
        val choices = ChannelChoices(target, file, whileNoLoad = { block -> loading.withLock { block() } })

        val applying = launch(kotlinx.coroutines.Dispatchers.IO) { choices.apply(root) }
        kotlinx.coroutines.delay(200)
        assertTrue("waits for the load", applying.isActive)
        target.channels().insertAll(numbered(pid, 3)) // the load writes its channels and ends
        loading.unlock()
        applying.join()
        assertTrue(target.channels().byKey(pid, "k0")!!.hidden)
        assertTrue("nothing left waiting", !file.exists())
    }

    @Test
    fun otherFilesAreRefused() = runBlocking {
        val r = runCatching { Backup(target, newSettings(), "0.1.0").restore("""{"app":"Other"}""") {} }
        assertTrue(r.isFailure)
    }
}
