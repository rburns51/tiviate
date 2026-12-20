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
class ChannelChoices(
    private val db: TiviateDatabase,
    private val waiting: File?,
    /**
     * Runs its block while no playlist is loading (the app's playlist load lock). Without it, a load running at the
     * same time (after a restore every playlist counts as not loaded) could be half written when the choices are
     * applied, or finish just after they were put aside for it, and they would wait for the next load.
     */
    private val whileNoLoad: suspend (suspend () -> Unit) -> Unit = { it() },
) {

    /**
     * Applies [root]'s choices to the channels there now; those of a playlist with no channels yet wait for it.
     * [replace]: a restore replaces what waited before. A synced setup with the same playlists keeps what still waits
     * for a playlist it has no choices for (a setup taken before that playlist loaded has none).
     */
    suspend fun apply(root: JSONObject, replace: Boolean = true) = whileNoLoad {
        val channels = root.optJSONArray("channels") ?: JSONArray()
        val playlists = (0 until channels.length()).mapTo(HashSet()) { channels.getJSONObject(it).getLong("playlistId") }
        // Once per playlist, not per channel: a backup can hold tens of thousands of hidden channels.
        val notLoaded = playlists.filterTo(HashSet()) { db.channels().count(it) == 0 }
        val now = JSONArray()
        val later = JSONArray()
        for (i in 0 until channels.length()) channels.getJSONObject(i).let { if (it.getLong("playlistId") in notLoaded) later.put(it) else now.put(it) }
        update(now, root.optJSONArray("autoSources"))
        lock.withLock {
            val autoSources = JSONArray()
            if (!replace) read()?.let { old ->
                val kept = old.optJSONArray("channels") ?: JSONArray()
                val stillEmpty = HashMap<Long, Boolean>()
                for (i in 0 until kept.length()) kept.getJSONObject(i).let { c ->
                    val pid = c.getLong("playlistId")
                    if (pid !in playlists && stillEmpty.getOrPut(pid) { db.channels().count(pid) == 0 }) later.put(c)
                }
                old.optJSONArray("autoSources")?.let { a -> for (i in 0 until a.length()) autoSources.put(a.get(i)) }
            }
            // The setup's own guide sources last: they win over an earlier one's with the same id.
            root.optJSONArray("autoSources")?.let { a -> for (i in 0 until a.length()) autoSources.put(a.get(i)) }
            save(later, autoSources)
        }
    }

    /** After [playlistId]'s channels loaded: the choices waiting for it, then they're gone (later changes stay). */
    suspend fun applyWaiting(playlistId: Long) = lock.withLock {
        val saved = read() ?: return@withLock
        val all = saved.optJSONArray("channels") ?: JSONArray()
        val mine = JSONArray()
        val rest = JSONArray()
        for (i in 0 until all.length()) all.getJSONObject(i).let { if (it.getLong("playlistId") == playlistId) mine.put(it) else rest.put(it) }
        if (mine.length() == 0) return@withLock
        update(mine, saved.optJSONArray("autoSources"))
        save(rest, saved.optJSONArray("autoSources"))
    }

    /** The choices waiting for a playlist that still has no channels. */
    suspend fun waiting(): JSONArray {
        val out = JSONArray()
        val saved = read()?.optJSONArray("channels") ?: return out
        val empty = HashMap<Long, Boolean>()
        for (i in 0 until saved.length()) saved.getJSONObject(i).let { c ->
            if (empty.getOrPut(c.getLong("playlistId")) { db.channels().count(c.getLong("playlistId")) == 0 }) out.put(c)
        }
        return out
    }

    /** Before a restore reloads its playlists: an earlier restore's waiting choices must not land on them. */
    suspend fun forget() = lock.withLock { save(JSONArray(), null) }

    /** What waits, or null (a damaged file is dropped). */
    private suspend fun read(): JSONObject? = withContext(Dispatchers.IO) {
        val file = waiting?.takeIf { it.exists() } ?: return@withContext null
        runCatching { JSONObject(file.readText()) }.getOrElse { file.delete(); null }
    }

    private suspend fun save(channels: JSONArray, autoSources: JSONArray?) = withContext(Dispatchers.IO) {
        val file = waiting ?: return@withContext
        if (channels.length() == 0) { file.delete(); return@withContext }
        // Written aside, then renamed: an app stopped mid-write leaves the old file, not half of one.
        val part = File(file.path + ".part")
        part.writeText(JSONObject().put("channels", channels).put("autoSources", autoSources ?: JSONArray()).toString())
        if (!part.renameTo(file)) part.delete()
    }

    private suspend fun update(channels: JSONArray, autoSources: JSONArray?) {
        val oldAutoSource = HashMap<Long, Long>() // old guide source id -> its playlist
        autoSources?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { oldAutoSource[it.getLong("id")] = it.getLong("playlistId") } }
        if (channels.length() == 0) return
        // Guide links first: they ask the database, which a transaction on this connection would hold up.
        val overrides = (0 until channels.length()).map { i ->
            channels.getJSONObject(i).let { c -> c.optString("epgOverride").takeIf { !c.isNull("epgOverride") && it.isNotEmpty() } }
                ?.let { remapGuideRef(it, oldAutoSource) }
        }
        withContext(Dispatchers.IO) {
            val sql = db.openHelper.writableDatabase
            // One transaction: thousands of single updates each wrote to storage on their own.
            sql.beginTransaction()
            try {
                for (i in 0 until channels.length()) {
                    val c = channels.getJSONObject(i)
                    val override = overrides[i]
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
                sql.setTransactionSuccessful()
            } finally {
                sql.endTransaction()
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
