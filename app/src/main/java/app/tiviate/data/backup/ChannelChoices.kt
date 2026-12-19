package app.tiviate.data.backup

import app.tiviate.data.db.TiviateDatabase
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * A backup's hidden, sorted, renamed channels, their guide links and own numbers. A backup has no channels, so the
 * choices go onto the channels a playlist loads. A playlist that didn't load at restore time (a new TV with no network
 * yet, the provider down) has none, and its choices were lost for good; they now wait in [waiting] and are applied
 * once, right after that playlist's channels first load. A small file, not a table: no database migration.
 */
class ChannelChoices(private val db: TiviateDatabase, private val waiting: File?) {

    /** Applies [root]'s choices to the channels there now; those of a playlist with no channels yet wait for it. */
    suspend fun apply(root: JSONObject) {
        val channels = root.optJSONArray("channels") ?: JSONArray()
        val notLoaded = HashSet<Long>()
        val later = JSONArray()
        for (i in 0 until channels.length()) {
            val pid = channels.getJSONObject(i).getLong("playlistId")
            if (pid in notLoaded || db.channels().count(pid) == 0) { notLoaded += pid; later.put(channels.getJSONObject(i)) }
        }
        update(channels, root.optJSONArray("autoSources"))
        // A restore or synced setup replaces everything: what waited from an earlier one goes.
        lock.withLock { save(later, root.optJSONArray("autoSources")) }
    }

    /** After [playlistId]'s channels loaded: the choices waiting for it, then they're gone (later changes stay). */
    suspend fun applyWaiting(playlistId: Long) = lock.withLock {
        val file = waiting?.takeIf { it.exists() } ?: return@withLock
        val saved = withContext(Dispatchers.IO) { runCatching { JSONObject(file.readText()) }.getOrNull() }
        if (saved == null) { file.delete(); return@withLock }
        val all = saved.optJSONArray("channels") ?: JSONArray()
        val mine = JSONArray()
        val rest = JSONArray()
        for (i in 0 until all.length()) all.getJSONObject(i).let { if (it.getLong("playlistId") == playlistId) mine.put(it) else rest.put(it) }
        if (mine.length() == 0) return@withLock
        update(mine, saved.optJSONArray("autoSources"))
        save(rest, saved.optJSONArray("autoSources"))
    }

    /** Before a restore reloads its playlists: an earlier restore's waiting choices must not land on them. */
    suspend fun forget() = lock.withLock { save(JSONArray(), null) }

    private suspend fun save(channels: JSONArray, autoSources: JSONArray?) = withContext(Dispatchers.IO) {
        val file = waiting ?: return@withContext
        if (channels.length() == 0) file.delete()
        else file.writeText(JSONObject().put("channels", channels).put("autoSources", autoSources ?: JSONArray()).toString())
    }

    private suspend fun update(channels: JSONArray, autoSources: JSONArray?) {
        val oldAutoSource = HashMap<Long, Long>() // old guide source id -> its playlist
        autoSources?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { oldAutoSource[it.getLong("id")] = it.getLong("playlistId") } }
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
        /** A restore and a playlist load can write the file at the same time. */
        private val lock = Mutex()

        /** Where choices wait for their playlist (the app's own files, not in backups). */
        fun file(filesDir: File) = File(filesDir, "waiting_channel_choices.json")
    }
}
