package app.tiviate.data.account

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import app.tiviate.data.Profiles
import app.tiviate.data.SettingsStore
import app.tiviate.data.backup.Backup
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.data.db.newUuid
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/*
 * This TV's shareable data as account documents, (collection, key) -> value. Keys are built from ids that are the
 * same on every TV (playlist, profile and own group uuids), joined by U+001F (shown as | below); local row ids never
 * appear in a key. "owner" is the uuid of the profile the row belongs to, or "-" on a TV without profiles.
 *
 * | collection           | key                          | value                                         | from                         |
 * |----------------------|------------------------------|-----------------------------------------------|------------------------------|
 * | playlists            | playlist uuid                | the playlist row as Backup exports it, without | playlist                     |
 * |                      |                              | id, uuid and what changes by itself            |                              |
 * | guide_sources        | guide address                | a guide added by hand (not tied to a playlist) | epg_source (MANUAL)          |
 * | settings             | setting name                 | {"t","v"} as Backup encodes it                 | settings, shared keys only   |
 * | favorites            | owner|playlist|stableKey     | addedAt, position, globalPosition              | favorite, profile.data       |
 * | history              | owner|playlist|stableKey     | lastWatchedAt, totalWatchSec                   | history, profile.data        |
 * | watch_progress       | owner|playlist|itemKey       | the row without its key                        | watch_progress, profile.data |
 * | vod_marks            | owner|playlist|kind|itemKey  | addedAt                                        | vod_mark, profile.data       |
 * | title_prefs          | playlist|titleKey            | sound, subtitles, intro, seen (no file path)   | title_pref                   |
 * | group_prefs          | playlist|group               | hidden, position, displayName                  | group_pref                   |
 * | custom_groups        | group uuid                   | playlist uuid, name, position                  | custom_group                 |
 * | custom_group_members | group uuid|stableKey         | position                                       | custom_group_member          |
 * | channel_choices      | playlist|stableKey           | hidden, customSort, renamed name, guide link,  | channel (Backup "channels")  |
 * |                      |                              | own number                                     |                              |
 * | profiles             | profile uuid                 | name, kids, allowed groups, teams, position    | profile (kids_group follows) |
 * | locked_profiles      | profile uuid                 | true                                           | settings locked_profiles     |
 * | locked_channels      | playlist + ":" + stableKey   | true                                           | settings locked_channels     |
 * | locked_groups        | playlist + "|" or "#" + name | true                                           | settings locked_groups       |
 * | reminders            | playlist|stableKey|startMs    | channelName, title                             | settings reminders           |
 *
 * Not synced: recordings and series recording rules (two TVs must never record the same series), files and folders
 * on this TV (subtitle files, recording and logo folders), channels, programmes and film lists (they load from the
 * provider), per-device settings (SettingsStore.syncLocal: those go to this box's own document, see BoxSettings), and
 * the old device sync's own setup.
 */

/** One account document's address. */
data class DocId(val collection: String, val key: String)

/**
 * This TV's documents now. [unreadable]: a document the TV cannot see at the moment (its playlist has no channels, a
 * profile's rows can't be read, a setting this TV keeps to itself); its absence never counts as removed here.
 */
class LocalDocs(
    val docs: Map<DocId, Any>,
    val unreadable: (DocId) -> Boolean,
    val hasPlaylists: Boolean,
    /** Whose rows the usual tables hold: the watching profile's uuid, or [AccountDocs.NO_PROFILE]. */
    val watching: String = AccountDocs.NO_PROFILE,
)

/** What to do on this TV after a batch of documents was applied. */
class AppliedBatch(val reload: Set<Long>, val guides: Boolean, val remindersChanged: Boolean)

/**
 * Reads and writes this TV's data document by document (insert, update or delete only the rows concerned). Not thread
 * safe: the account sync runs one pass at a time.
 */
class AccountDocs(
    private val db: TiviateDatabase,
    private val settings: SettingsStore,
    /** Whether the account sync has ever seen (collection, key): a playlist it has synced is never taken over by another. */
    private val known: (DocId) -> Boolean = { false },
) {
    private val sql: SupportSQLiteDatabase get() = db.openHelper.writableDatabase

    /** Ids on this TV and their account-wide uuids; refreshed whenever playlists, profiles or own groups change. */
    private inner class Ids {
        val playlistUuid = HashMap<Long, String>()
        val playlistId = HashMap<String, Long>()
        val profileUuid = HashMap<Long, String>()
        val profileId = HashMap<String, Long>()
        val groupUuid = HashMap<Long, String>()
        val groupId = HashMap<String, Long>()
        var watchingId: Long? = null

        suspend fun load() {
            playlistUuid.clear(); playlistId.clear(); profileUuid.clear(); profileId.clear(); groupUuid.clear(); groupId.clear()
            q("SELECT id, uuid FROM playlist").forEach { playlistUuid[it.getLong("id")] = it.getString("uuid"); playlistId[it.getString("uuid")] = it.getLong("id") }
            q("SELECT id, uuid FROM profile").forEach { profileUuid[it.getLong("id")] = it.getString("uuid"); profileId[it.getString("uuid")] = it.getLong("id") }
            q("SELECT id, uuid FROM custom_group").forEach { groupUuid[it.getLong("id")] = it.getString("uuid"); groupId[it.getString("uuid")] = it.getLong("id") }
            watchingId = settings.settings.first().activeProfileId?.takeIf { it in profileUuid }
        }

        /** Where the usual tables' rows belong: the profile watching, or "-" with none. */
        val watching: String get() = watchingId?.let { profileUuid[it] } ?: NO_PROFILE
    }

    private var batch: Batch? = null

    private class Batch {
        val reload = HashSet<Long>()
        var guides = false
        var reminders = false
        val settings = HashMap<String, Any?>()
        var adoptProfile = false
    }

    private fun q(query: String, vararg args: Any?): List<JSONObject> =
        Backup.rows(sql.query(query, args)).let { a -> (0 until a.length()).map(a::getJSONObject) }

    /** Rows of older versions and of backups have no uuid yet; profiles' kids groups name playlists that arrived later. */
    suspend fun ensureUuids() {
        for (table in listOf("playlist", "custom_group", "profile")) {
            q("SELECT id FROM `$table` WHERE uuid = ''").forEach { sql.execSQL("UPDATE `$table` SET uuid = ? WHERE id = ?", arrayOf<Any>(newUuid(), it.getLong("id"))) }
        }
        val byUuid = q("SELECT id, uuid FROM playlist").associate { it.getString("uuid") to it.getLong("id") }
        for (p in q("SELECT id, allowed FROM profile")) {
            val allowed = Profiles.decode(p.getString("allowed"))
            val fixed = allowed.map { e -> val head = e.substringBefore(US); if (head.toLongOrNull() == null && head in byUuid) "${byUuid[head]}$US${e.substringAfter(US)}" else e }.toSet()
            if (fixed != allowed) sql.execSQL("UPDATE profile SET allowed = ? WHERE id = ?", arrayOf<Any>(fixed.joinToString(RS), p.getLong("id")))
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Reading

    suspend fun export(): LocalDocs {
        ensureUuids()
        val ids = Ids().also { it.load() }
        val out = HashMap<DocId, Any>()
        val unreadablePrefix = HashSet<Pair<String, String>>()
        val s = settings.settings.first()

        for (p in q("SELECT * FROM playlist")) out[DocId(PLAYLISTS, p.getString("uuid"))] = without(p, PLAYLIST_LOCAL)
        for (g in q("SELECT * FROM epg_source WHERE origin = 'MANUAL'")) out[DocId(GUIDE_SOURCES, g.getString("url"))] = without(g, GUIDE_LOCAL)

        // Settings: the shared ones; the teams belong to the profile watching while there is one.
        val raw = settings.exportRaw()
        for ((k, v) in raw) {
            if (!sharedSetting(k) || (k == TEAMS && ids.watchingId != null)) continue
            Backup.encodeSettings(mapOf(k to v)).optJSONObject(k)?.let { out[DocId(SETTINGS, k)] = it }
        }
        if (ids.watchingId != null) unreadablePrefix += SETTINGS to TEAMS

        fun pu(pid: Long) = ids.playlistUuid[pid]
        // Each profile's own rows: the watching one's are in the tables, every other one's in its row.
        val own = HashMap<String, JSONObject>()
        own[ids.watching] = JSONObject().also { o -> for (t in Profiles.OWN) o.put(t, Backup.rows(sql.query("SELECT * FROM `$t`"))) }
        for (p in q("SELECT id, uuid, data FROM profile")) {
            val uuid = p.getString("uuid")
            if (p.getLong("id") == ids.watchingId) continue
            val data = if (p.isNull("data")) null else runCatching { JSONObject(p.getString("data")) }.getOrNull()
            if (data == null) { for (c in PER_PROFILE) unreadablePrefix += c to uuid + US; continue }
            own[uuid] = data
        }
        for ((owner, data) in own) {
            fun each(table: String, f: (JSONObject) -> Unit) = data.optJSONArray(table)?.let { a -> for (i in 0 until a.length()) f(a.getJSONObject(i)) }
            each("favorite") { r -> pu(r.getLong("playlistId"))?.let { out[DocId(FAVORITES, key(owner, it, r.getString("stableKey")))] = pick(r, "addedAt", "position", "globalPosition") } }
            each("history") { r -> pu(r.getLong("playlistId"))?.let { out[DocId(HISTORY, key(owner, it, r.getString("stableKey")))] = pick(r, "lastWatchedAt", "totalWatchSec") } }
            each("watch_progress") { r -> pu(r.getLong("playlistId"))?.let { out[DocId(WATCH_PROGRESS, key(owner, it, r.getString("itemKey")))] = without(r, setOf("playlistId", "itemKey", PROFILE_MARK)) } }
            each("vod_mark") { r -> pu(r.getLong("playlistId"))?.let { out[DocId(VOD_MARKS, key(owner, it, r.getLong("kind").toString(), r.getString("itemKey")))] = pick(r, "addedAt") } }
        }
        for (r in q("SELECT * FROM title_pref")) pu(r.getLong("playlistId"))?.let { out[DocId(TITLE_PREFS, key(it, r.getString("titleKey")))] = without(r, setOf("playlistId", "titleKey", "subtitlePath")) }
        for (r in q("SELECT * FROM group_pref")) pu(r.getLong("playlistId"))?.let { out[DocId(GROUP_PREFS, key(it, r.getString("name")))] = without(r, setOf("playlistId", "name")) }
        for (r in q("SELECT * FROM custom_group")) pu(r.getLong("playlistId"))?.let {
            out[DocId(CUSTOM_GROUPS, r.getString("uuid"))] = JSONObject().put("playlist", it).put("name", r.getString("name")).put("position", r.getLong("position"))
        }
        for (r in q("SELECT * FROM custom_group_member")) ids.groupUuid[r.getLong("groupId")]?.let { out[DocId(CUSTOM_GROUP_MEMBERS, key(it, r.getString("stableKey")))] = pick(r, "position") }

        val sources = guideSources()
        for (c in q(CHOICES_QUERY)) pu(c.getLong("playlistId"))?.let { out[DocId(CHANNEL_CHOICES, key(it, c.getString("stableKey")))] = choiceValue(c, sources, ids) }
        val noChannels = ids.playlistId.filterValues { pid -> count("SELECT COUNT(*) FROM channel WHERE playlistId = ?", pid) == 0 }.keys
        for (u in noChannels) unreadablePrefix += CHANNEL_CHOICES to u + US

        for (p in q("SELECT * FROM profile")) {
            val watching = p.getLong("id") == ids.watchingId
            val teams = if (watching) s.sportsTeams else Profiles.decode(p.getString("teams"))
            out[DocId(PROFILES, p.getString("uuid"))] = JSONObject().put("name", p.getString("name")).put("kids", p.getLong("kids"))
                .put("allowed", JSONArray(Profiles.decode(p.getString("allowed")).map { e -> playlistPrefix(e, US, ids) }.sorted()))
                .put("teams", JSONArray(teams.sorted())).put("position", p.getLong("position"))
        }
        for (id in s.lockedProfiles) id.toLongOrNull()?.let { ids.profileUuid[it] }?.let { out[DocId(LOCKED_PROFILES, it)] = true }
        for (k in s.lockedChannels) toAccountKey(k, ids)?.let { out[DocId(LOCKED_CHANNELS, it)] = true }
        for (k in s.lockedGroups) toAccountKey(k, ids)?.let { out[DocId(LOCKED_GROUPS, it)] = true }
        for (r in app.tiviate.data.Reminders.all(s)) pu(r.playlistId)?.let {
            out[DocId(REMINDERS, key(it, r.stableKey, r.startMs.toString()))] = JSONObject().put("channelName", r.channelName).put("title", r.title)
        }

        // A choice for a channel this TV's playlist doesn't list (yet) is not a choice it removed.
        val channelKeys = HashMap<Long, Set<String>>()
        fun channelMissing(d: DocId): Boolean {
            val pid = ids.playlistId[d.key.substringBefore(US)] ?: return true
            val keys = channelKeys.getOrPut(pid) { q("SELECT stableKey FROM channel WHERE playlistId = ?", pid).mapTo(HashSet()) { it.getString("stableKey") } }
            return d.key.substringAfter(US) !in keys
        }
        val unreadable = { d: DocId ->
            (d.collection == SETTINGS && !sharedSetting(d.key)) ||
                unreadablePrefix.any { (c, prefix) -> c == d.collection && (d.key == prefix || d.key.startsWith(prefix)) } ||
                (d.collection == CHANNEL_CHOICES && channelMissing(d))
        }
        return LocalDocs(out, unreadable, ids.playlistUuid.isNotEmpty(), ids.watching)
    }

    private fun count(query: String, vararg args: Any?): Int = sql.query(query, args).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /** id -> (origin, playlist id, address) of every guide source here. */
    private fun guideSources(): Map<Long, Triple<String, Long?, String>> =
        q("SELECT id, origin, playlistId, url FROM epg_source").associate { it.getLong("id") to Triple(it.getString("origin"), if (it.isNull("playlistId")) null else it.getLong("playlistId"), it.getString("url")) }

    private fun choiceValue(c: JSONObject, sources: Map<Long, Triple<String, Long?, String>>, ids: Ids): JSONObject {
        val renamed = c.getLong("renamed") == 1L
        val override = if (c.isNull("epgOverride")) null else c.getString("epgOverride")
        return JSONObject().put("hidden", c.getLong("hidden")).put("customSort", c.opt("customSort")).put("renamed", if (renamed) 1 else 0)
            .put("name", if (renamed) c.getString("name") else JSONObject.NULL)
            .put("epgOverride", override?.let { guideRefOut(it, sources, ids) } ?: JSONObject.NULL)
            .put("ownNumber", c.opt("ownNumber"))
    }

    /** "sourceId:xmltvId" names a guide source by this TV's id: the account says which playlist's guide or which address. */
    private fun guideRefOut(ref: String, sources: Map<Long, Triple<String, Long?, String>>, ids: Ids): String {
        val src = ref.substringBefore(':').toLongOrNull()?.let { sources[it] } ?: return ref
        val xmltv = ref.substringAfter(':')
        return if (src.first == "AUTO") src.second?.let { ids.playlistUuid[it] }?.let { "auto$US$it$US$xmltv" } ?: ref else "manual$US${src.third}$US$xmltv"
    }

    /** The other way; null when the guide source it names is not on this TV yet. */
    private fun guideRefIn(ref: String, ids: Ids): String? {
        val parts = ref.split(US, limit = 3)
        if (parts.size != 3) return ref
        val (kind, which, xmltv) = parts
        val id = when (kind) {
            "auto" -> ids.playlistId[which]?.let { pid -> q("SELECT id FROM epg_source WHERE origin = 'AUTO' AND playlistId = ?", pid).firstOrNull()?.getLong("id") }
            "manual" -> q("SELECT id FROM epg_source WHERE origin = 'MANUAL' AND url = ?", which).firstOrNull()?.getLong("id")
            else -> return ref
        }
        return id?.let { "$it:$xmltv" }
    }

    /** "pid" + separator + rest (locks, kids groups) with the playlist's uuid; a uuid already there stays. */
    private fun playlistPrefix(local: String, sep: String, ids: Ids): String {
        val head = local.substringBefore(sep)
        return head.toLongOrNull()?.let { ids.playlistUuid[it] }?.let { it + sep + local.substringAfter(sep) } ?: local
    }

    /** A lock's key ("12:key", "12|group", "12#group") with the playlist's uuid, or null for a playlist not here. */
    private fun toAccountKey(local: String, ids: Ids): String? {
        val digits = local.takeWhile { it.isDigit() }
        if (digits.isEmpty()) return null
        return ids.playlistUuid[digits.toLong()]?.let { it + local.substring(digits.length) }
    }

    private fun toLocalKey(account: String, ids: Ids): String? {
        val sep = account.indexOfFirst { it == ':' || it == '|' || it == '#' }.takeIf { it > 0 } ?: return null
        return ids.playlistId[account.substring(0, sep)]?.let { it.toString() + account.substring(sep) }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Writing

    enum class Applied { DONE, HELD }

    private val ids = Ids()

    /** Apply documents between [begin] and [end]: rows change at once, settings and reloads at [end]. */
    suspend fun begin() { batch = Batch(); ensureUuids(); ids.load() }

    /** Applies one document ([value] null: removed on the account). */
    suspend fun apply(d: DocId, value: Any?): Applied {
        val b = batch ?: error("begin() first")
        val o = value as? JSONObject
        return db.withTransaction {
            when (d.collection) {
                PLAYLISTS -> applyPlaylist(d.key, o, b)
                GUIDE_SOURCES -> applyGuide(d.key, o, b)
                SETTINGS -> { if (sharedSetting(d.key) && d.key != TEAMS || (d.key == TEAMS && ids.watchingId == null)) b.settings[d.key] = o?.let { decodeSetting(d.key, it) }; Applied.DONE }
                FAVORITES, HISTORY, WATCH_PROGRESS, VOD_MARKS -> applyOwn(d, o)
                TITLE_PREFS -> withPlaylist(d.key) { pid, rest ->
                    if (o == null) sql.execSQL("DELETE FROM title_pref WHERE playlistId = ? AND titleKey = ?", arrayOf<Any>(pid, rest))
                    else {
                        sql.execSQL("INSERT OR IGNORE INTO title_pref (playlistId, titleKey) VALUES (?, ?)", arrayOf<Any>(pid, rest))
                        update("title_pref", o, "playlistId = ? AND titleKey = ?", arrayOf(pid, rest), setOf("playlistId", "titleKey", "subtitlePath"))
                    }
                }
                GROUP_PREFS -> withPlaylist(d.key) { pid, rest ->
                    sql.execSQL("DELETE FROM group_pref WHERE playlistId = ? AND name = ?", arrayOf<Any>(pid, rest))
                    if (o != null) insert("group_pref", o, mapOf("playlistId" to pid, "name" to rest))
                }
                CUSTOM_GROUPS -> applyCustomGroup(d.key, o)
                CUSTOM_GROUP_MEMBERS -> {
                    val gid = ids.groupId[d.key.substringBefore(US)] ?: return@withTransaction Applied.HELD
                    val stable = d.key.substringAfter(US)
                    sql.execSQL("DELETE FROM custom_group_member WHERE groupId = ? AND stableKey = ?", arrayOf<Any>(gid, stable))
                    if (o != null) insert("custom_group_member", o, mapOf("groupId" to gid, "stableKey" to stable))
                    Applied.DONE
                }
                CHANNEL_CHOICES -> applyChoice(d.key, o)
                PROFILES -> applyProfile(d.key, o, b)
                LOCKED_PROFILES -> {
                    val id = ids.profileId[d.key] ?: return@withTransaction Applied.HELD
                    setMember(b, "locked_profiles", id.toString(), value != null); Applied.DONE
                }
                LOCKED_CHANNELS, LOCKED_GROUPS -> {
                    val local = toLocalKey(d.key, ids) ?: return@withTransaction Applied.HELD
                    setMember(b, if (d.collection == LOCKED_CHANNELS) "locked_channels" else "locked_groups", local, value != null); Applied.DONE
                }
                REMINDERS -> {
                    val (pu, stable, start) = d.key.split(US, limit = 3).takeIf { it.size == 3 } ?: return@withTransaction Applied.DONE
                    val pid = ids.playlistId[pu] ?: return@withTransaction Applied.HELD
                    val startMs = start.toLongOrNull() ?: return@withTransaction Applied.DONE
                    val current = currentSet(b, "reminders").filterNot { app.tiviate.data.Reminders.decode(it)?.let { r -> r.playlistId == pid && r.stableKey == stable && r.startMs == startMs } == true }.toMutableSet()
                    if (o != null) current += app.tiviate.data.Reminders.encode(app.tiviate.data.Reminder(startMs, pid, stable, o.optString("title"), o.optString("channelName")))
                    b.settings["reminders"] = current
                    b.reminders = true
                    Applied.DONE
                }
                else -> Applied.DONE
            }
        }
    }

    /**
     * Ends a batch: the settings in one edit, and what to reload. Throws when the settings could not be saved (a full
     * disk): the pass then stops before it records them as taken, so they are taken again and never sent back stale.
     */
    suspend fun end(): AppliedBatch {
        val b = batch ?: return AppliedBatch(emptySet(), false, false)
        batch = null
        if (b.adoptProfile) adoptProfile(b)
        if (b.settings.isNotEmpty() && !settings.putRaw(b.settings)) throw java.io.IOException("settings not saved")
        return AppliedBatch(b.reload, b.guides, b.reminders)
    }

    private inline fun withPlaylist(key: String, block: (Long, String) -> Unit): Applied {
        val pid = ids.playlistId[key.substringBefore(US)] ?: return Applied.HELD
        block(pid, key.substringAfter(US))
        return Applied.DONE
    }

    private suspend fun currentSet(b: Batch, name: String): Set<String> {
        @Suppress("UNCHECKED_CAST")
        (b.settings[name] as? Set<String>)?.let { return it }
        @Suppress("UNCHECKED_CAST")
        return (settings.exportRaw()[name] as? Set<String>).orEmpty()
    }

    private suspend fun setMember(b: Batch, name: String, member: String, on: Boolean) {
        val now = currentSet(b, name)
        b.settings[name] = if (on) now + member else now - member
    }

    private fun columns(table: String): Set<String> =
        sql.query("PRAGMA table_info(`$table`)").use { c -> buildSet { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) } }

    private fun values(table: String, o: JSONObject, skip: Set<String>): ContentValues {
        val cols = columns(table)
        val cv = ContentValues()
        for (k in o.keys()) {
            if (k !in cols || k in skip) continue
            when (val v = o.get(k)) {
                JSONObject.NULL -> cv.putNull(k)
                is Int -> cv.put(k, v.toLong())
                is Long -> cv.put(k, v)
                is Double -> cv.put(k, v)
                is Boolean -> cv.put(k, if (v) 1L else 0L)
                else -> cv.put(k, v.toString())
            }
        }
        return cv
    }

    private fun insert(table: String, o: JSONObject, keys: Map<String, Any>): Long {
        val cv = values(table, o, keys.keys)
        for ((k, v) in keys) when (v) { is Long -> cv.put(k, v); else -> cv.put(k, v.toString()) }
        return sql.insert(table, SQLiteDatabase.CONFLICT_REPLACE, cv)
    }

    private fun update(table: String, o: JSONObject, where: String, args: Array<Any>, skip: Set<String>) {
        val cv = values(table, o, skip)
        if (cv.size() > 0) sql.update(table, SQLiteDatabase.CONFLICT_REPLACE, cv, where, args)
    }

    private fun identity(o: JSONObject): String {
        val type = o.optString("type")
        return if (type == "XTREAM") "x|${o.optString("xtreamServer").trim().trimEnd('/').lowercase()}|${o.optString("xtreamUser")}"
        else "${type.lowercase()}|${o.optString("url").trim()}|${if (o.isNull("xtreamUser")) "" else o.optString("xtreamUser")}"
    }

    private fun applyPlaylist(uuid: String, o: JSONObject?, b: Batch): Applied {
        var pid = ids.playlistId[uuid]
        if (o == null) {
            if (pid != null) { deleteRows(pid); ids.playlistId.remove(uuid); ids.playlistUuid.remove(pid); b.guides = true; b.reload.remove(pid) }
            return Applied.DONE
        }
        if (pid == null) {
            // The same provider line already here and never synced (first sign-in, or added on both TVs): one playlist.
            val same = q("SELECT * FROM playlist").firstOrNull { !known(DocId(PLAYLISTS, it.getString("uuid"))) && identity(it) == identity(o) }
            if (same != null) {
                pid = same.getLong("id")
                ids.playlistUuid[pid]?.let { ids.playlistId.remove(it) }
                sql.execSQL("UPDATE playlist SET uuid = ? WHERE id = ?", arrayOf<Any>(uuid, pid))
                ids.playlistId[uuid] = pid; ids.playlistUuid[pid] = uuid
            }
        }
        if (pid == null) {
            val cv = values("playlist", o, PLAYLIST_LOCAL)
            cv.put("uuid", uuid)
            cv.putNull("lastSyncAt")
            val id = sql.insert("playlist", SQLiteDatabase.CONFLICT_ABORT, cv)
            ids.playlistId[uuid] = id; ids.playlistUuid[id] = uuid
            b.reload += id; b.guides = true
            return Applied.DONE
        }
        val before = q("SELECT * FROM playlist WHERE id = ?", pid).first()
        update("playlist", o, "id = ?", arrayOf(pid), PLAYLIST_LOCAL)
        val after = q("SELECT * FROM playlist WHERE id = ?", pid).first()
        if (RELOAD_FIELDS.any { before.opt(it).toString() != after.opt(it).toString() }) { b.reload += pid; b.guides = true }
        if (before.opt("epgUrl").toString() != after.opt("epgUrl").toString()) b.guides = true
        return Applied.DONE
    }

    /** As PlaylistRepository.delete: the playlist, its channels, guide, films and the viewer's rows for it. */
    private fun deleteRows(pid: Long) {
        q("SELECT id FROM epg_source WHERE origin = 'AUTO' AND playlistId = ?", pid).forEach { deleteSource(it.getLong("id")) }
        sql.execSQL("DELETE FROM custom_group_member WHERE groupId IN (SELECT id FROM custom_group WHERE playlistId = ?)", arrayOf<Any>(pid))
        for (t in listOf("channel", "movie", "series", "watch_progress", "vod_mark", "title_pref", "custom_group", "group_pref", "favorite", "history")) {
            sql.execSQL("DELETE FROM `$t` WHERE playlistId = ?", arrayOf<Any>(pid))
        }
        sql.execSQL("DELETE FROM playlist WHERE id = ?", arrayOf<Any>(pid))
    }

    private fun deleteSource(id: Long) {
        sql.execSQL("DELETE FROM programme WHERE sourceId = ?", arrayOf<Any>(id))
        sql.execSQL("DELETE FROM epg_channel WHERE sourceId = ?", arrayOf<Any>(id))
        sql.execSQL("DELETE FROM epg_source WHERE id = ?", arrayOf<Any>(id))
    }

    private fun applyGuide(url: String, o: JSONObject?, b: Batch): Applied {
        val id = q("SELECT id FROM epg_source WHERE origin = 'MANUAL' AND url = ?", url).firstOrNull()?.getLong("id")
        if (o == null) { id?.let(::deleteSource); return Applied.DONE }
        if (id == null) {
            val cv = values("epg_source", o, GUIDE_LOCAL)
            cv.put("url", url); cv.put("origin", "MANUAL"); cv.put("activeGeneration", 0L)
            if (!cv.containsKey("name")) cv.put("name", url)
            sql.insert("epg_source", SQLiteDatabase.CONFLICT_ABORT, cv)
            b.guides = true
        } else update("epg_source", o, "id = ?", arrayOf(id), GUIDE_LOCAL + "url")
        return Applied.DONE
    }

    private fun ownerTable(collection: String) = when (collection) {
        FAVORITES -> "favorite"; HISTORY -> "history"; WATCH_PROGRESS -> "watch_progress"; else -> "vod_mark"
    }

    /** A profile's own row: in the tables for the profile watching, in its profile row for another one. */
    private fun applyOwn(d: DocId, o: JSONObject?): Applied {
        val parts = d.key.split(US, limit = if (d.collection == VOD_MARKS) 4 else 3)
        if (parts.size < 3) return Applied.DONE
        val owner = parts[0]
        val pid = ids.playlistId[parts[1]] ?: return Applied.HELD
        val table = ownerTable(d.collection)
        val keyCols: Map<String, Any> = when (d.collection) {
            VOD_MARKS -> if (parts.size < 4) return Applied.DONE else mapOf("playlistId" to pid, "kind" to (parts[2].toLongOrNull() ?: return Applied.DONE), "itemKey" to parts[3])
            WATCH_PROGRESS -> mapOf("playlistId" to pid, "itemKey" to parts[2])
            else -> mapOf("playlistId" to pid, "stableKey" to parts[2])
        }
        if (owner == ids.watching) {
            val where = keyCols.keys.joinToString(" AND ") { "`$it` = ?" }
            sql.execSQL("DELETE FROM `$table` WHERE $where", keyCols.values.toTypedArray())
            if (o != null) insert(table, o, keyCols)
            return Applied.DONE
        }
        val profileId = ids.profileId[owner] ?: return Applied.HELD
        if (profileId == ids.watchingId) return Applied.HELD
        val row = q("SELECT data FROM profile WHERE id = ?", profileId).firstOrNull() ?: return Applied.HELD
        val data = if (row.isNull("data")) JSONObject() else runCatching { JSONObject(row.getString("data")) }.getOrNull() ?: return Applied.HELD
        val old = data.optJSONArray(table) ?: JSONArray()
        val next = JSONArray()
        for (i in 0 until old.length()) {
            val r = old.getJSONObject(i)
            if (keyCols.all { (k, v) -> r.opt(k)?.toString() == v.toString() }) continue
            next.put(r)
        }
        if (o != null) next.put(JSONObject(o.toString()).also { r -> keyCols.forEach { (k, v) -> r.put(k, v) } })
        data.put(table, next)
        sql.execSQL("UPDATE profile SET data = ? WHERE id = ?", arrayOf<Any>(data.toString(), profileId))
        return Applied.DONE
    }

    private fun applyCustomGroup(uuid: String, o: JSONObject?): Applied {
        val gid = ids.groupId[uuid]
        if (o == null) {
            if (gid != null) {
                sql.execSQL("DELETE FROM custom_group_member WHERE groupId = ?", arrayOf<Any>(gid))
                sql.execSQL("DELETE FROM custom_group WHERE id = ?", arrayOf<Any>(gid))
                ids.groupId.remove(uuid); ids.groupUuid.remove(gid)
            }
            return Applied.DONE
        }
        val pid = ids.playlistId[o.optString("playlist")] ?: return Applied.HELD
        if (gid == null) {
            val cv = ContentValues().apply { put("playlistId", pid); put("name", o.optString("name")); put("position", o.optLong("position")); put("uuid", uuid) }
            val id = sql.insert("custom_group", SQLiteDatabase.CONFLICT_ABORT, cv)
            ids.groupId[uuid] = id; ids.groupUuid[id] = uuid
        } else {
            sql.execSQL("UPDATE custom_group SET playlistId = ?, name = ?, position = ? WHERE id = ?", arrayOf<Any>(pid, o.optString("name"), o.optLong("position"), gid))
        }
        return Applied.DONE
    }

    private fun applyChoice(key: String, o: JSONObject?): Applied {
        val pid = ids.playlistId[key.substringBefore(US)] ?: return Applied.HELD
        val stable = key.substringAfter(US)
        // Not loaded yet, or a channel this playlist doesn't list now: tried again once it does.
        if (count("SELECT COUNT(*) FROM channel WHERE playlistId = ? AND stableKey = ?", pid, stable) == 0) return Applied.HELD
        if (o == null) {
            sql.execSQL(
                "UPDATE channel SET hidden = 0, customSort = NULL, epgOverride = NULL, ownNumber = NULL, " +
                    "name = CASE WHEN renamed = 1 THEN COALESCE(originalName, name) ELSE name END, renamed = 0 WHERE playlistId = ? AND stableKey = ?",
                arrayOf<Any>(pid, stable),
            )
            return Applied.DONE
        }
        val overrideRaw = if (o.isNull("epgOverride")) null else o.optString("epgOverride")
        val override = overrideRaw?.let { guideRefIn(it, ids) ?: return Applied.HELD }
        val renamed = o.optLong("renamed") == 1L
        val own = if (o.isNull("ownNumber")) null else o.optLong("ownNumber")
        sql.execSQL(
            "UPDATE channel SET hidden = ?, customSort = ?, renamed = ?, " +
                "name = CASE WHEN ? = 1 THEN ? WHEN renamed = 1 THEN COALESCE(originalName, name) ELSE name END, epgOverride = ?, " +
                "epgRef = CASE WHEN ? = 'none' THEN NULL ELSE COALESCE(?, epgRef) END, ownNumber = ?, number = COALESCE(?, number) " +
                "WHERE playlistId = ? AND stableKey = ?",
            arrayOf<Any?>(
                o.optLong("hidden"), if (o.isNull("customSort")) null else o.optLong("customSort"), if (renamed) 1 else 0,
                if (renamed) 1 else 0, o.optString("name"), override, override, override, own, own, pid, stable,
            ),
        )
        return Applied.DONE
    }

    private suspend fun applyProfile(uuid: String, o: JSONObject?, b: Batch): Applied {
        val id = ids.profileId[uuid]
        if (o == null) {
            if (id == null) return Applied.DONE
            if (id == ids.watchingId) {
                // Removed on another TV while it watches here: watch as another grown-up profile, or with none.
                val other = q("SELECT id, kids FROM profile WHERE id != ? ORDER BY kids, position, id", id).firstOrNull()?.getLong("id")
                if (other != null) Profiles(db, settings).switchTo(other)
                else settings.update { it.copy(activeProfileId = null, profiles = false) }
            }
            sql.execSQL("DELETE FROM profile WHERE id = ?", arrayOf<Any>(id))
            ids.load()
            return Applied.DONE
        }
        val allowed = (o.optJSONArray("allowed") ?: JSONArray()).let { a -> (0 until a.length()).map { a.getString(it) } }
            .map { e -> val head = e.substringBefore(US); ids.playlistId[head]?.let { "$it$US${e.substringAfter(US)}" } ?: e }.toSet().joinToString(RS)
        val teams = (o.optJSONArray("teams") ?: JSONArray()).let { a -> (0 until a.length()).map { a.getString(it) } }.toSet()
        if (id == null) {
            val cv = ContentValues().apply {
                put("name", o.optString("name")); put("kids", o.optLong("kids")); put("allowed", allowed); put("data", "{}")
                put("teams", teams.joinToString(RS)); put("position", o.optLong("position")); put("uuid", uuid)
            }
            val newId = sql.insert("profile", SQLiteDatabase.CONFLICT_ABORT, cv)
            ids.profileId[uuid] = newId; ids.profileUuid[newId] = uuid
            if (ids.watchingId == null) b.adoptProfile = true
            return Applied.DONE
        }
        sql.execSQL("UPDATE profile SET name = ?, kids = ?, allowed = ?, position = ? WHERE id = ?", arrayOf<Any>(o.optString("name"), o.optLong("kids"), allowed, o.optLong("position"), id))
        if (id == ids.watchingId) {
            b.settings[TEAMS] = teams
            Profiles.applyKids(sql, id)
        } else sql.execSQL("UPDATE profile SET teams = ? WHERE id = ?", arrayOf<Any>(teams.joinToString(RS), id))
        return Applied.DONE
    }

    /**
     * Profiles came from the account to a TV watching with none: it watches as the first grown-up one, which keeps
     * what this TV had in its tables (that becomes theirs, and is sent as theirs).
     */
    private suspend fun adoptProfile(b: Batch) {
        val first = q("SELECT id, teams FROM profile ORDER BY kids, position, id").firstOrNull() ?: return
        val id = first.getLong("id")
        db.withTransaction {
            sql.execSQL("UPDATE profile SET data = NULL WHERE id = ?", arrayOf<Any>(id))
            Profiles.applyKids(sql, id)
        }
        settings.update { it.copy(activeProfileId = id) }
        b.settings[TEAMS] = Profiles.decode(first.getString("teams"))
        ids.load()
    }

    private fun decodeSetting(key: String, o: JSONObject): Any? = Backup.decodeSettings(JSONObject().put(key, o))[key]

    // ---------------------------------------------------------------------------------------------------------------
    // Removed from the account

    /**
     * The TV was removed from the account: its playlists (and with them the provider logins), guide data and the
     * viewer's synced rows go; recordings, their rules and the per-device settings stay.
     */
    suspend fun wipe() {
        db.withTransaction {
            for (t in listOf("programme", "epg_channel", "epg_source", "channel", "movie", "series", "favorite", "history", "group_pref",
                "custom_group_member", "custom_group", "watch_progress", "vod_mark", "title_pref", "kids_group", "profile", "playlist")) {
                sql.execSQL("DELETE FROM `$t`")
            }
            db.account().clear()
            db.account().clearMeta()
        }
        val shared = settings.exportRaw().keys.filter { it in WIPED_SETTINGS }
        settings.putRaw(shared.associateWith { null } + mapOf("active_profile" to null, "active_playlist" to null, "last_channel_key" to null, "last_channel_playlist" to null, "last_group" to null))
    }

    companion object {
        const val US = "\u001F"
        private const val RS = "\u001E"
        const val NO_PROFILE = "-"
        private const val PROFILE_MARK = "profileId"
        private const val TEAMS = "sports_teams"

        const val PLAYLISTS = "playlists"
        const val GUIDE_SOURCES = "guide_sources"
        const val SETTINGS = "settings"
        const val FAVORITES = "favorites"
        const val HISTORY = "history"
        const val WATCH_PROGRESS = "watch_progress"
        const val VOD_MARKS = "vod_marks"
        const val TITLE_PREFS = "title_prefs"
        const val GROUP_PREFS = "group_prefs"
        const val CUSTOM_GROUPS = "custom_groups"
        const val CUSTOM_GROUP_MEMBERS = "custom_group_members"
        const val CHANNEL_CHOICES = "channel_choices"
        const val PROFILES = "profiles"
        const val LOCKED_PROFILES = "locked_profiles"
        const val LOCKED_CHANNELS = "locked_channels"
        const val LOCKED_GROUPS = "locked_groups"
        const val REMINDERS = "reminders"

        /** Applied in this order: what other documents point at comes first. */
        val COLLECTIONS = listOf(
            PLAYLISTS, GUIDE_SOURCES, PROFILES, CUSTOM_GROUPS, SETTINGS, FAVORITES, HISTORY, WATCH_PROGRESS, VOD_MARKS, TITLE_PREFS,
            GROUP_PREFS, CUSTOM_GROUP_MEMBERS, CHANNEL_CHOICES, LOCKED_PROFILES, LOCKED_CHANNELS, LOCKED_GROUPS, REMINDERS,
        )

        /** Each profile's own rows (keys start with the owner). */
        val PER_PROFILE = listOf(FAVORITES, HISTORY, WATCH_PROGRESS, VOD_MARKS)

        /** Sets: removed on one TV and changed on another keeps the document. Settings and playlists follow the server. */
        val SETS = COLLECTIONS.toSet() - setOf(SETTINGS, PLAYLISTS, GUIDE_SOURCES)

        /** Settings kept as their own documents (they name playlists or profiles), not as settings. */
        private val AS_DOCUMENTS = setOf("reminders", "locked_channels", "locked_groups", "locked_profiles")

        /** Shared settings removed with the account (they name its playlists). */
        private val WIPED_SETTINGS = AS_DOCUMENTS

        fun sharedSetting(key: String) = !SettingsStore.syncLocal(key) && key !in AS_DOCUMENTS

        private val PLAYLIST_LOCAL = setOf("id", "uuid", "lastSyncAt", "lastError", "detectedEpgUrl", "serverTimezone")
        private val GUIDE_LOCAL = setOf("id", "lastSyncAt", "lastError", "activeGeneration", "playlistId", "origin", "url")

        /** A change to one of these loads the playlist's channels again; its name or place in the list does not. */
        private val RELOAD_FIELDS = listOf(
            "type", "url", "xtreamServer", "xtreamUser", "xtreamPass", "preferHls", "userAgent", "enabled", "loadLive", "loadMovies",
            "loadSeries", "namePrefixes", "nameSuffixes", "xtreamBackupServers",
        )

        private const val CHOICES_QUERY = "SELECT playlistId, stableKey, hidden, customSort, name, renamed, epgOverride, ownNumber FROM channel " +
            "WHERE hidden = 1 OR customSort IS NOT NULL OR renamed = 1 OR epgOverride IS NOT NULL OR ownNumber IS NOT NULL"

        fun key(vararg parts: String) = parts.joinToString(US)

        private fun without(o: JSONObject, drop: Set<String>): JSONObject = JSONObject().also { out -> for (k in o.keys()) if (k !in drop) out.put(k, o.opt(k)) }

        private fun pick(o: JSONObject, vararg keep: String): JSONObject = JSONObject().also { out -> for (k in keep) out.put(k, if (o.has(k)) o.opt(k) else JSONObject.NULL) }
    }
}
