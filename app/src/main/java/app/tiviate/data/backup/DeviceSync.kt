package app.tiviate.data.backup

import app.tiviate.ui.t
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Where a synced setup is kept: a folder, WebDAV, the user's own Google Drive, or another device on the Wi-Fi. */
interface SyncStore {
    /** Tells stores apart in [SyncBases]: which setup was last seen there. */
    val id: String
    /** The setup kept there, or null when there is none yet. Throws when it can't be reached. */
    suspend fun read(): String?
    suspend fun write(json: String)

    /** The setup and a tag for the version read ([writeIf] checks it). Default: the content's own fingerprint. */
    suspend fun readTagged(): TaggedSetup = read().let { TaggedSetup(it, contentTag(it)) }

    /**
     * Writes [json] only when the store still holds what was read as [tag] (null: nothing there yet), else throws
     * [StoreChanged]. Default: read again just before writing and compare; stores with versions (WebDAV) do better.
     */
    suspend fun writeIf(json: String, tag: String?) {
        if (contentTag(read()) != tag) throw StoreChanged()
        write(json)
    }
}

/** What a store held, and a tag for that version of it. */
data class TaggedSetup(val json: String?, val tag: String?)

/** Another device wrote the store between this sync's read and its write. */
class StoreChanged : java.io.IOException("The synced setup changed during the sync")

/** This device's setup changed between this sync's read of it and taking the other one (an edit meanwhile). */
class LocalChanged : java.io.IOException("This device's setup changed during the sync")

/** A tag made from the content itself, for stores without versions. */
fun contentTag(json: String?): String? = json?.let {
    "sha:" + MessageDigest.getInstance("SHA-256").digest(it.toByteArray(Charsets.UTF_8)).joinToString("") { b -> "%02x".format(b) }
}

/** This device: its setup as a backup-format snapshot, and taking another one. */
interface SyncSide {
    suspend fun snapshot(): String
    suspend fun apply(json: String)
    /** No playlist yet: a new device takes the setup without asking. */
    suspend fun isEmpty(): Boolean
}

/** What this device's setup and the store's were, part by part ([SyncEngine.parts]), after the last sync with each store. */
interface SyncBases {
    suspend fun get(storeId: String): Pair<String?, String?>
    suspend fun set(storeId: String, local: String?, remote: String?)
}

enum class SyncResult { IN_SYNC, SENT, RECEIVED, MERGED, CHOOSE, FAILED }

/** Why a sync failed, in words a viewer can act on (GitHub #92: "check the connection and the login" said nothing). */
enum class SyncProblem { WRONG_CODE, UNREACHABLE, OTHER }

fun syncProblem(e: Throwable): SyncProblem = when {
    // 429: the other device refuses every code for a while after too many wrong ones (PhoneLink).
    e.message?.contains("HTTP 403") == true || e.message?.contains("HTTP 401") == true ||
        e.message?.contains("HTTP 429") == true -> SyncProblem.WRONG_CODE
    e is java.net.ConnectException || e is java.net.SocketTimeoutException || e is java.net.NoRouteToHostException ||
        e is java.net.UnknownHostException -> SyncProblem.UNREACHABLE
    else -> SyncProblem.OTHER
}

/** AUTO: by what changed; SEND / TAKE: the viewer's answer to [SyncResult.CHOOSE] (or a forced direction). */
enum class SyncDirection { AUTO, SEND, TAKE }

/**
 * Keeps one setup on several devices. Each part (a table, a setting) is compared with what it was at the last sync: a
 * part only one side changed goes the other way, so a favourite added on the phone survives the TV's history changing;
 * a part both changed keeps the version of the device you sync from. Never synced and both set up → [SyncResult.CHOOSE].
 */
class SyncEngine(private val side: SyncSide, private val bases: SyncBases) {

    /** One line about the last sync a viewer should know (what was left out, or why it asks), or null. */
    var note: String? = null
        private set

    // Off the main thread: the stores read the other device's answer as it arrives, and Android refuses network
    // reads on the main thread ("Sync failed: NetworkOnMainThreadException", GitHub #104).
    suspend fun sync(store: SyncStore, direction: SyncDirection = SyncDirection.AUTO, onFailure: (Throwable) -> Unit = {}): SyncResult =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                // Another device wrote between this read and this write, or this one changed meanwhile: read again and
                // redo the merge, once.
                try { syncHere(store, direction) } catch (e: java.io.IOException) {
                    if (e !is StoreChanged && e !is LocalChanged) throw e
                    syncHere(store, direction)
                }
            }.getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; onFailure(it); SyncResult.FAILED }
        }

    private suspend fun syncHere(store: SyncStore, direction: SyncDirection): SyncResult {
        note = null
        val local = side.snapshot()
        val read = store.readTagged()
        val remote = read.json
        suspend fun done(newLocal: String, newRemote: String, result: SyncResult): SyncResult {
            bases.set(store.id, baseOf(newLocal), baseOf(newRemote))
            return result
        }
        suspend fun send(json: String = local): SyncResult { store.writeIf(json, read.tag); return done(json, json, SyncResult.SENT) }
        suspend fun take(json: String): String {
            // R5: an edit made here since the snapshot (a favourite added while the store answered) must not be undone
            // by applying a merge made without it: start again from a new snapshot instead.
            if (fingerprint(side.snapshot()) != fingerprint(local)) throw LocalChanged()
            side.apply(json)
            return side.snapshot()
        }
        return when {
            direction == SyncDirection.SEND -> { store.write(local); done(local, local, SyncResult.SENT) }
            direction == SyncDirection.TAKE -> if (remote == null) SyncResult.FAILED else done(take(remote), remote, SyncResult.RECEIVED)
            remote == null -> send()
            fingerprint(local) == fingerprint(remote) -> done(local, remote, SyncResult.IN_SYNC)
            // A device with no playlist (new, cleared, or its data lost) never sends its emptiness over a set-up store.
            side.isEmpty() && hasPlaylists(remote) -> done(take(remote), remote, SyncResult.RECEIVED)
            else -> {
                val (bl, br) = bases.get(store.id)
                if (bl == null || br == null) return if (side.isEmpty()) done(take(remote), remote, SyncResult.RECEIVED) else SyncResult.CHOOSE
                // R11: playlists added or changed on both devices can't be merged here (their ids are this device's own):
                // nothing is changed on either side and the viewer chooses.
                val plL = playlistsHash(local); val plR = playlistsHash(remote)
                val basePlL = baseValue(bl, PL); val basePlR = baseValue(br, PL)
                if (basePlL != null && basePlR != null && plL != basePlL && plR != basePlR && plL != plR) {
                    note = t("Playlists were added or changed on this device and on the other one since the last sync. Nothing was changed. Choose which setup to keep.")
                    return SyncResult.CHOOSE
                }
                // R7: the favourites, recent channels and progress tables hold the rows of whoever watches on each
                // device, so with profiles they are never taken or sent this way (each device keeps its own).
                val frozen = if (hasRows(local, "profile") || hasRows(remote, "profile")) PER_PROFILE else emptySet()
                if (frozen.isNotEmpty()) note = t("Profiles are on, so each profile's favourites, recent channels and watch progress are not synced this way. They stay as they are on each device.")
                val l = parts(local); val r = parts(remote); val baseL = hashes(bl); val baseR = hashes(br)
                val all = (l.keys + r.keys) - frozen
                val both = all.filter { l[it] != baseL[it] && r[it] != baseR[it] && l[it] != r[it] }
                // Both changed a set (favourites, recent channels, hidden channels...): row by row, removals honoured.
                val rowsL = baseRows(bl); val rowsR = baseRows(br)
                val hashesL = baseRowHashes(bl); val hashesR = baseRowHashes(br)
                val sl = slots(local); val sr = slots(remote)
                val merged = both.filter { it in ROW_KEYS && it in rowsL && it in rowsR && sl[it] is JSONArray && sr[it] is JSONArray }
                    .associateWith { mergeRows(it, sl[it], sr[it], rowsL.getValue(it), rowsR.getValue(it), hashesL[it].orEmpty(), hashesR[it].orEmpty()) }
                // R6, R9: a setting changed on both keeps the store's, the one synced first (as the account sync does):
                // a device back after weeks, or one whose last sync was cut short, never puts an older value back.
                val storeWins = both.filter { it.startsWith("settings.") }.toSet()
                // A part that differs only because a device keeps it its own way (neither side changed it) stays as it is.
                val take = all.filter { (l[it] == baseL[it] && r[it] != baseR[it] && l[it] != r[it]) || it in storeWins }.toSet()
                val send = all.any { l[it] != baseL[it] && l[it] != r[it] && it !in storeWins }
                val mergedJson = if (take.isEmpty() && merged.isEmpty()) local else withSlots(merge(local, remote, take), merged)
                val newLocal = if (fingerprint(mergedJson) == fingerprint(local)) local else take(mergedJson)
                val result = when {
                    newLocal == local && !send -> SyncResult.IN_SYNC
                    newLocal == local -> SyncResult.SENT
                    !send -> SyncResult.RECEIVED
                    else -> SyncResult.MERGED
                }
                if (send) {
                    // What a newer version wrote and this one doesn't read goes back as it was.
                    val out = withTheirs(keepUnknown(newLocal, remote), remote, frozen)
                    store.writeIf(out, read.tag); done(newLocal, out, result)
                } else done(newLocal, remote, result)
            }
        }
    }

    companion object {
        private val HEADER = listOf("app", "format", "version", "createdAt")
        /** Tables that only make sense together (ids pointing at each other) are one part. */
        private val TOGETHER = mapOf(
            "tables.epg_source" to "playlists", "tables.playlist" to "playlists", "autoSources" to "playlists",
            "tables.custom_group_member" to "tables.custom_group", "tables.kids_group" to "tables.profile",
        )

        /** Sets kept row by row when both devices changed them, and the columns that say which row is which. */
        private val ROW_KEYS = mapOf(
            "tables.favorite" to listOf("playlistId", "stableKey"), "tables.history" to listOf("playlistId", "stableKey"),
            "tables.group_pref" to listOf("playlistId", "name"), "tables.watch_progress" to listOf("playlistId", "itemKey"),
            "tables.vod_mark" to listOf("playlistId", "itemKey", "kind"), "tables.title_pref" to listOf("playlistId", "titleKey"),
            "channels" to listOf("playlistId", "stableKey"),
        )

        /** Parts of a setup this version reads; anything else came from a newer version and is kept as it is. */
        private val KNOWN_TOP = setOf("tables", "settings", "autoSources", "channels")
        private val KNOWN_TABLES = setOf(
            "playlist", "favorite", "history", "group_pref", "custom_group", "custom_group_member", "profile", "kids_group",
            "watch_progress", "vod_mark", "title_pref", "epg_source",
        )

        /** Parts each device keeps its own way while profiles are on (with the profiles themselves). */
        private val PER_PROFILE = setOf("tables.favorite", "tables.history", "tables.watch_progress", "tables.vod_mark", "tables.profile")

        private fun hasRows(json: String, table: String): Boolean =
            runCatching { (JSONObject(json).optJSONObject("tables")?.optJSONArray(table)?.length() ?: 0) > 0 }.getOrDefault(false)

        /** The playlists and hand-added guides alone (without the guide source ids that change at every load). */
        private fun playlistsHash(json: String): String = JSONObject(json).optJSONObject("tables").let { t ->
            sha256(canonical(t?.opt("playlist")) + "|" + canonical(t?.opt("epg_source"))).take(16)
        }

        /** [json] with [remote]'s version of the [parts] (by part name) that remote has. */
        private fun withTheirs(json: String, remote: String, parts: Set<String>): String {
            if (parts.isEmpty()) return json
            val theirs = slots(remote).filterKeys { (TOGETHER[it] ?: it) in parts }
            return withSlots(json, theirs)
        }

        private fun hasPlaylists(json: String): Boolean =
            runCatching { (JSONObject(json).optJSONObject("tables")?.optJSONArray("playlist")?.length() ?: 0) > 0 }.getOrDefault(false)

        /** [json] with the parts of [remote] this version doesn't know, and the newer format number. */
        private fun keepUnknown(json: String, remote: String): String {
            val out = JSONObject(json)
            val theirs = JSONObject(remote)
            for (k in theirs.keys()) if (k !in KNOWN_TOP && k !in HEADER && !out.has(k)) out.put(k, theirs.get(k))
            theirs.optJSONObject("tables")?.let { t ->
                val mine = out.optJSONObject("tables") ?: JSONObject().also { out.put("tables", it) }
                for (k in t.keys()) if (k !in KNOWN_TABLES && !mine.has(k)) mine.put(k, t.get(k))
            }
            if (theirs.optInt("format") > out.optInt("format")) out.put("format", theirs.optInt("format"))
            return out.toString()
        }

        private fun rowId(part: String, row: JSONObject) = ROW_KEYS.getValue(part).joinToString("\u001F") { row.opt(it)?.toString() ?: "" }

        private fun rowsOf(part: String, v: Any?): List<JSONObject> =
            (v as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

        /**
         * What a sync remembers: each part's fingerprint, which rows each set had ("~rows") and a fingerprint of each
         * row ("~rowh"), and the playlists' own fingerprint ("~pl").
         */
        private fun baseOf(json: String): String {
            val o = JSONObject(parts(json) as Map<*, *>)
            val rows = JSONObject()
            val rowHashes = JSONObject()
            for ((name, v) in slots(json)) if (name in ROW_KEYS) {
                val list = rowsOf(name, v)
                rows.put(name, JSONArray(list.map { rowId(name, it) }))
                rowHashes.put(name, JSONObject().also { h -> list.forEach { h.put(rowId(name, it), rowHash(it)) } })
            }
            return o.put(ROWS, rows).put(ROW_HASHES, rowHashes).put(PL, playlistsHash(json)).toString()
        }

        private fun rowHash(row: JSONObject) = sha256(canonical(row)).take(12)

        private fun baseValue(base: String, key: String): String? = runCatching { JSONObject(base).optString(key).ifEmpty { null } }.getOrNull()

        /** Each set's row fingerprints in [base]; none in a base written before they were kept. */
        private fun baseRowHashes(base: String): Map<String, Map<String, String>> = runCatching {
            val all = JSONObject(base).optJSONObject(ROW_HASHES) ?: return emptyMap()
            all.keys().asSequence().associateWith { k -> all.getJSONObject(k).let { h -> h.keys().asSequence().associateWith { h.getString(it) } } }
        }.getOrDefault(emptyMap())

        private fun baseRows(base: String): Map<String, Set<String>> = runCatching {
            val rows = JSONObject(base).optJSONObject(ROWS) ?: return emptyMap()
            rows.keys().asSequence().associateWith { k -> rows.getJSONArray(k).let { a -> (0 until a.length()).mapTo(HashSet()) { a.getString(it) } } }
        }.getOrDefault(emptyMap())

        /**
         * Both devices changed the set [part]: every row either added is kept, a row either removed since the last
         * sync goes, and a row both have is decided by [bothHave].
         */
        private fun mergeRows(
            part: String, local: Any?, remote: Any?, baseL: Set<String>, baseR: Set<String>, hashL: Map<String, String>, hashR: Map<String, String>,
        ): JSONArray {
            val mine = rowsOf(part, local).associateBy { rowId(part, it) }
            val theirs = rowsOf(part, remote).associateBy { rowId(part, it) }
            val out = JSONArray()
            for ((id, row) in mine) {
                val other = theirs[id]
                if (other != null) out.put(bothHave(part, row, other, hashL[id], hashR[id])) else if (id !in baseR) out.put(row)
            }
            for ((id, row) in theirs) if (id !in mine && id !in baseL) out.put(row)
            return out
        }

        /**
         * A row both devices have. R3: a recent channel keeps the latest time and the longest watch. R6: a row only one
         * side changed since the last sync keeps that change (a device back after weeks doesn't put its old rows back);
         * changed on both, film progress keeps the later update and anything else the store's. With a base from before
         * rows were fingerprinted ([baseL] or [baseR] null), this device's, as before.
         */
        private fun bothHave(part: String, mine: JSONObject, theirs: JSONObject, baseL: String?, baseR: String?): JSONObject {
            val hm = rowHash(mine); val ht = rowHash(theirs)
            if (hm == ht) return mine
            if (part == "tables.history") return JSONObject(theirs.toString())
                .put("lastWatchedAt", maxOf(mine.optLong("lastWatchedAt"), theirs.optLong("lastWatchedAt")))
                .put("totalWatchSec", maxOf(mine.optLong("totalWatchSec"), theirs.optLong("totalWatchSec")))
            if (baseL == null || baseR == null) return mine
            val mineChanged = hm != baseL; val theirsChanged = ht != baseR
            return when {
                theirsChanged && !mineChanged -> theirs
                mineChanged && !theirsChanged -> mine
                part == "tables.watch_progress" -> if (mine.optLong("updatedAt") > theirs.optLong("updatedAt")) mine else theirs
                else -> theirs
            }
        }

        private fun withSlots(json: String, values: Map<String, Any?>): String {
            if (values.isEmpty()) return json
            val out = JSONObject(json)
            for ((name, v) in values) {
                val dot = name.indexOf('.')
                if (dot > 0) (out.optJSONObject(name.substring(0, dot)) ?: JSONObject().also { out.put(name.substring(0, dot), it) }).put(name.substring(dot + 1), v)
                else out.put(name, v)
            }
            return out.toString()
        }

        private const val ROWS = "~rows"
        private const val ROW_HASHES = "~rowh"
        private const val PL = "~pl"

        /** Each table, each setting and each other section of a setup, by name ("tables.favorite", "settings.zoom"). */
        private fun slots(json: String): Map<String, Any?> {
            val o = JSONObject(json)
            val out = sortedMapOf<String, Any?>()
            for (k in o.keys()) {
                if (k in HEADER) continue
                val v = o.opt(k)
                if ((k == "tables" || k == "settings") && v is JSONObject) v.keys().forEach { out["$k.$it"] = v.opt(it) } else out[k] = v
            }
            return out
        }

        /** The setup's parts and a short fingerprint of each. */
        fun parts(json: String): Map<String, String> =
            slots(json).entries.groupBy({ TOGETHER[it.key] ?: it.key }, { it.key + "=" + canonical(it.value) })
                .mapValues { (_, v) -> sha256(v.joinToString("\n")).take(16) }

        private fun hashes(json: String): Map<String, String> =
            JSONObject(json).let { o -> o.keys().asSequence().filter { !it.startsWith("~") }.associateWith { o.getString(it) } }

        /** [local] with the [taken] parts as [remote] has them (or without them, where the other device removed them). */
        private fun merge(local: String, remote: String, taken: Set<String>): String {
            val out = JSONObject(local)
            val theirs = slots(remote)
            val names = (slots(local).keys + theirs.keys).filter { (TOGETHER[it] ?: it) in taken }
            for (name in names) {
                val dot = name.indexOf('.')
                val (holder, key) = if (dot > 0 && name.substring(0, dot) in listOf("tables", "settings"))
                    (out.optJSONObject(name.substring(0, dot)) ?: JSONObject().also { out.put(name.substring(0, dot), it) }) to name.substring(dot + 1)
                else out to name
                if (name in theirs) holder.put(key, theirs[name]) else holder.remove(key)
            }
            return out.toString()
        }

        private fun sha256(text: String) =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        /** The setup's fingerprint: the content with its keys in order, without when and by which version it was made. */
        fun fingerprint(json: String): String {
            val o = JSONObject(json)
            for (k in HEADER) o.remove(k)
            return sha256(canonical(o))
        }

        internal fun canonical(v: Any?): String = when (v) {
            is JSONObject -> v.keys().asSequence().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonical(v.opt(it)) }
            is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { canonical(v.opt(it)) }
            is String -> JSONObject.quote(v)
            null, JSONObject.NULL -> "null"
            else -> v.toString()
        }
    }
}
