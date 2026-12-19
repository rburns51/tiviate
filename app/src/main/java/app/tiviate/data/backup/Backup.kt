package app.tiviate.data.backup

import android.content.ContentValues
import android.database.Cursor
import app.tiviate.data.SettingsStore
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * One file with everything a viewer set up: playlists (with their logins), favourites, recent channels,
 * own groups, group choices, hidden / renamed / reordered channels and manual guide links, extra guide
 * sources, where films and episodes were stopped, watched marks, each title's audio and subtitle choice,
 * and all settings: what a move to the renamed app on Google Play carries (owner, 8 Dec 2026). Channels,
 * programmes and the film lists are not saved, they load again from the provider; recordings stay behind.
 */
class Backup(private val db: TiviateDatabase, private val settings: SettingsStore, private val appVersion: String) {

    /** Tables copied row by row. */
    private val tables = listOf(
        "playlist", "favorite", "history", "group_pref", "custom_group", "custom_group_member", "profile", "kids_group",
        "watch_progress", "vod_mark", "title_pref",
    )

    suspend fun toJson(nowMs: Long = System.currentTimeMillis()): String = withContext(Dispatchers.IO) {
        val sql = db.openHelper.readableDatabase
        val out = JSONObject()
            .put("app", app.tiviate.APP_NAME)
            .put("format", FORMAT)
            .put("version", appVersion)
            .put("createdAt", nowMs)
        val t = JSONObject()
        for (table in tables) t.put(table, rows(sql.query("SELECT * FROM `$table`")))
        // Only the guide links the viewer added: the playlists' own guides come back with the playlists.
        t.put("epg_source", rows(sql.query("SELECT * FROM epg_source WHERE origin = 'MANUAL'")))
        out.put("tables", t)
        // The playlists' own guide sources are recreated (with new ids) when they reload; hand-assigned guide
        // channels point at them by id, so keep which old id belonged to which playlist.
        out.put("autoSources", rows(sql.query("SELECT id, playlistId FROM epg_source WHERE origin = 'AUTO' AND playlistId IS NOT NULL")))
        out.put(
            "channels",
            rows(
                sql.query(
                    "SELECT playlistId, stableKey, hidden, customSort, name, renamed, epgOverride, ownNumber FROM channel " +
                        "WHERE hidden = 1 OR customSort IS NOT NULL OR renamed = 1 OR epgOverride IS NOT NULL OR ownNumber IS NOT NULL",
                ),
            ),
        )
        // This device's own sync setup (and its passwords) stays here.
        out.put("settings", encodeSettings(settings.exportRaw().filterKeys { !app.tiviate.data.SettingsStore.deviceOnly(it) }))
        out.toString(1)
    }

    /** This device's setup for sync: the backup without what changes by itself (refresh times, errors). */
    suspend fun snapshot(): String {
        val o = JSONObject(toJson())
        val t = o.getJSONObject("tables")
        fun strip(table: String, vararg columns: String) {
            val rows = t.optJSONArray(table) ?: return
            for (i in 0 until rows.length()) columns.forEach { rows.getJSONObject(i).remove(it) }
        }
        strip("playlist", "lastSyncAt", "lastError", "detectedEpgUrl", "serverTimezone")
        strip("epg_source", "lastSyncAt", "lastError", "activeGeneration")
        o.optJSONObject("settings")?.let { st -> st.keys().asSequence().toList().filter(app.tiviate.data.SettingsStore::syncLocal).forEach(st::remove) }
        return o.toString()
    }

    /**
     * Takes another device's synced setup. With the same playlists, only the viewer's choices (favourites, groups,
     * progress, channel choices) and settings change, without reloading; other playlists are restored and load.
     */
    suspend fun applySync(json: String, reloadPlaylist: suspend (Long) -> Unit) {
        val root = JSONObject(json)
        val mine = JSONObject(snapshot()).getJSONObject("tables")
        val t = root.getJSONObject("tables")
        val samePlaylists = listOf("playlist", "epg_source").all { SyncEngine.canonical(mine.optJSONArray(it)) == SyncEngine.canonical(t.optJSONArray(it)) }
        if (!samePlaylists) return restore(json, app.tiviate.data.SettingsStore::syncLocal, reloadPlaylist)
        checkHeader(root)
        val restored = checkContent(root)
        val watching = activeProfileAfter(root, app.tiviate.data.SettingsStore::syncLocal)
        withContext(Dispatchers.IO) {
            val sql = db.openHelper.writableDatabase
            sql.beginTransaction()
            try {
                for (table in CLEAR_ORDER) if (table in tables && table != "playlist") sql.execSQL("DELETE FROM `$table`")
                for (table in tables) if (table != "playlist") insertAll(sql, table, t.optJSONArray(table))
                app.tiviate.data.Profiles.applyKids(sql, watching)
                // Choices undone on the other device are undone here too (shortcut: own numbers and guide links stay as they were).
                sql.execSQL("UPDATE channel SET hidden = 0, customSort = NULL")
                sql.execSQL("UPDATE channel SET name = COALESCE(originalName, name), renamed = 0 WHERE renamed = 1")
                sql.setTransactionSuccessful()
            } finally {
                sql.endTransaction()
            }
        }
        importSettings(restored, app.tiviate.data.SettingsStore::syncLocal)
        applyChannelChoices(root)
    }

    private fun checkHeader(root: JSONObject) {
        // Renaming the app: keep accepting the other names, or their backups (and the Move button) won't restore.
        require(root.optString("app") in app.tiviate.APP_NAMES) { "Not a ${app.tiviate.APP_NAME} backup" }
        require(root.optInt("format") in 1..FORMAT) { "This backup was made by a newer ${app.tiviate.APP_NAME}" }
    }

    /**
     * Reads every part of [root] the way the restore will, before anything is replaced: a bad setting or a table that
     * isn't a list found half-way would leave the playlists restored and the settings not. Returns the settings.
     */
    private fun checkContent(root: JSONObject): Map<String, Any> {
        val t = root.getJSONObject("tables")
        for (table in tables + "epg_source") objects(t, table)
        objects(t, "playlist").forEach { it.getLong("id") }
        objects(root, "autoSources").forEach { it.getLong("id"); it.getLong("playlistId") }
        objects(root, "channels").forEach { c ->
            c.getLong("playlistId"); c.getString("stableKey")
            if (!c.isNull("customSort")) c.getInt("customSort")
        }
        val s = root.opt("settings").takeUnless { it == JSONObject.NULL }
        require(s == null || s is JSONObject) { "The backup's settings can't be read" }
        return decodeSettings(s as? JSONObject ?: JSONObject())
    }

    /** [key]'s rows: none when the backup has no such part (an older version) or it is null, an error when it isn't a list of rows. */
    private fun objects(o: JSONObject, key: String): List<JSONObject> {
        if (o.isNull(key)) return emptyList()
        val v = o.opt(key)
        require(v is JSONArray) { "\"$key\" in the backup is not a list" }
        return (0 until v.length()).map { v.getJSONObject(it) }
    }

    /**
     * The profile watching once [root] is taken: this device's own when [own] keeps it (a sync), else the backup's;
     * none while profiles are off then (the backup's choice, as [own] never keeps it). Its kids groups are written
     * with the tables, so a kid never sees another device's (often empty) limits and nobody keeps limits by mistake.
     */
    private suspend fun activeProfileAfter(root: JSONObject, own: (String) -> Boolean): Long? {
        val s = settings.settings.first()
        val theirs = decodeSettings(root.optJSONObject("settings") ?: JSONObject())
        val profilesOn = if (own(PROFILES)) s.profiles else theirs[PROFILES] as? Boolean ?: false
        if (!profilesOn) return null
        return if (own(ACTIVE_PROFILE)) s.activeProfileId else (theirs[ACTIVE_PROFILE] as? Number)?.toLong()
    }

    /** The backup's [restored] settings, but this device keeps its own sync setup. */
    private suspend fun importSettings(restored: Map<String, Any>, own: (String) -> Boolean = app.tiviate.data.SettingsStore::deviceOnly) {
        val keep = settings.exportRaw().filterKeys(own)
        settings.importRaw(restored.filterKeys { !own(it) } + keep)
    }

    /**
     * Replaces everything with [json]. [reloadPlaylist] fetches a playlist's channels and guide again
     * (the real sync); the channel choices are applied once the channels are back.
     */
    suspend fun restore(json: String, own: (String) -> Boolean = app.tiviate.data.SettingsStore::deviceOnly, reloadPlaylist: suspend (Long) -> Unit) {
        val root = JSONObject(json)
        checkHeader(root)
        val restored = checkContent(root)
        val t = root.getJSONObject("tables")
        val watching = activeProfileAfter(root, own)
        withContext(Dispatchers.IO) {
            val sql = db.openHelper.writableDatabase
            // One transaction for clearing and filling: if any row can't be written, nothing is lost.
            sql.beginTransaction()
            try {
                for (table in CLEAR_ORDER) sql.execSQL("DELETE FROM `$table`")
                // A restored playlist counts as not loaded until its reload finishes: a restore cut short (GitHub #45)
                // then loads it at the next start, instead of it looking loaded with no channels.
                for (table in tables) insertAll(sql, table, t.optJSONArray(table)) { if (table == "playlist") it.putNull("lastSyncAt") }
                insertAll(sql, "epg_source", t.optJSONArray("epg_source")) { it.put("activeGeneration", 0); it.putNull("lastSyncAt") }
                app.tiviate.data.Profiles.applyKids(sql, watching)
                sql.setTransactionSuccessful()
            } finally {
                sql.endTransaction()
            }
        }
        importSettings(restored, own)

        val playlistIds = (0 until (t.optJSONArray("playlist")?.length() ?: 0)).map { t.getJSONArray("playlist").getJSONObject(it).getLong("id") }
        for (id in playlistIds) runCatching { reloadPlaylist(id) }
        applyChannelChoices(root)
    }

    /** Hidden, sorted, renamed channels, their guide links and own numbers: once the channels are there. */
    private suspend fun applyChannelChoices(root: JSONObject) {
        val channels = root.optJSONArray("channels") ?: JSONArray()
        val oldAutoSource = HashMap<Long, Long>() // old guide source id -> its playlist
        root.optJSONArray("autoSources")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { oldAutoSource[it.getLong("id")] = it.getLong("playlistId") } }
        withContext(Dispatchers.IO) {
            val sql = db.openHelper.writableDatabase
            for (i in 0 until channels.length()) {
                val c = channels.getJSONObject(i)
                val override = c.optString("epgOverride").takeIf { !c.isNull("epgOverride") && it.isNotEmpty() }
                    ?.let { remapGuideRef(it, oldAutoSource) }
                sql.execSQL(
                    "UPDATE channel SET hidden = ?, customSort = ?, renamed = ?, " +
                        "name = CASE WHEN ? = 1 THEN ? ELSE name END, epgOverride = ?, " +
                        "epgRef = CASE WHEN ? = 'none' THEN NULL ELSE COALESCE(?, epgRef) END, " +
                        "ownNumber = ?, number = COALESCE(?, number) WHERE playlistId = ? AND stableKey = ?",
                    arrayOf<Any?>(
                        c.optInt("hidden"), if (c.isNull("customSort")) null else c.getInt("customSort"), c.optInt("renamed"),
                        c.optInt("renamed"), c.optString("name"), override, override, override,
                        c.optInt("ownNumber").takeIf { c.has("ownNumber") && !c.isNull("ownNumber") },
                        c.optInt("ownNumber").takeIf { c.has("ownNumber") && !c.isNull("ownNumber") },
                        c.getLong("playlistId"), c.getString("stableKey"),
                    ),
                )
            }
        }
    }


    /** "oldSourceId:xmltvId" pointing at a playlist's own guide → the same channel in that guide's new source. */
    private suspend fun remapGuideRef(ref: String, oldAutoSource: Map<Long, Long>): String {
        val sourceId = ref.substringBefore(':').toLongOrNull() ?: return ref
        val playlistId = oldAutoSource[sourceId] ?: return ref
        val newId = db.epg().autoSource(playlistId)?.id ?: return ref
        return "$newId:${ref.substringAfter(':')}"
    }


    companion object {
        /** A table's rows as JSON (also how [app.tiviate.data.Profiles] keeps a profile's own rows). */
        internal fun rows(cursor: Cursor): JSONArray = cursor.use { c ->
            val arr = JSONArray()
            while (c.moveToNext()) {
                val o = JSONObject()
                for (i in 0 until c.columnCount) {
                    val name = c.getColumnName(i)
                    when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> o.put(name, JSONObject.NULL)
                        Cursor.FIELD_TYPE_INTEGER -> o.put(name, c.getLong(i))
                        Cursor.FIELD_TYPE_FLOAT -> o.put(name, c.getDouble(i))
                        Cursor.FIELD_TYPE_STRING -> o.put(name, c.getString(i))
                        else -> Unit // no blobs in these tables
                    }
                }
                arr.put(o)
            }
            arr
        }

        internal fun insertAll(sql: androidx.sqlite.db.SupportSQLiteDatabase, table: String, arr: JSONArray?, adjust: (ContentValues) -> Unit = {}) {
            if (arr == null) return
            // Columns this version has: a backup from a newer Tiviate may carry extra ones.
            val columns = sql.query("PRAGMA table_info(`$table`)").use { c -> buildSet { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) } }
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val cv = ContentValues()
                for (k in o.keys()) {
                    if (k !in columns) continue
                    when (val v = o.get(k)) {
                        JSONObject.NULL -> cv.putNull(k)
                        is Int -> cv.put(k, v.toLong())
                        is Long -> cv.put(k, v)
                        is Double -> cv.put(k, v)
                        is Boolean -> cv.put(k, if (v) 1L else 0L)
                        else -> cv.put(k, v.toString())
                    }
                }
                adjust(cv)
                sql.insert(table, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE, cv)
            }
        }

        const val FORMAT = 1

        /** The setting with the profile watching on this device ([app.tiviate.data.AppSettings.activeProfileId]). */
        private const val ACTIVE_PROFILE = "active_profile"

        /** The setting that turns profiles on ([app.tiviate.data.AppSettings.profiles]); a missing one is off. */
        private const val PROFILES = "profiles"

        /** Every table, children before parents, cleared before a restore. */
        private val CLEAR_ORDER = listOf(
            "title_pref", "vod_mark", "watch_progress",
            "kids_group", "profile", "custom_group_member", "custom_group", "group_pref", "history", "favorite",
            "programme", "epg_channel", "epg_source", "channel", "playlist",
        )

        /** Settings with their types, so numbers come back as the same kind (Int vs Long). */
        fun encodeSettings(values: Map<String, Any>): JSONObject {
            val o = JSONObject()
            for ((k, v) in values) {
                val (type, value) = when (v) {
                    is Boolean -> "b" to v
                    is Int -> "i" to v
                    is Long -> "l" to v
                    is Float -> "f" to v.toDouble()
                    is Double -> "d" to v
                    is String -> "s" to v
                    is Set<*> -> "ss" to JSONArray(v.map { it.toString() })
                    else -> continue
                }
                o.put(k, JSONObject().put("t", type).put("v", value))
            }
            return o
        }

        fun decodeSettings(o: JSONObject): Map<String, Any> = buildMap {
            for (k in o.keys()) {
                val e = o.getJSONObject(k)
                val value: Any = when (e.getString("t")) {
                    "b" -> e.getBoolean("v")
                    "i" -> e.getInt("v")
                    "l" -> e.getLong("v")
                    "f" -> e.getDouble("v").toFloat()
                    "d" -> e.getDouble("v")
                    "s" -> e.getString("v")
                    "ss" -> e.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                    else -> continue
                }
                put(k, value)
            }
        }
    }
}
