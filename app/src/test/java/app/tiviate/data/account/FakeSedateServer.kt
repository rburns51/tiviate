package app.tiviate.data.account

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject

/**
 * The sync part of the Sedate TV server contract (sedate-server docs/API.md sections 3, 4 and 7), in memory, behind
 * a MockWebServer: versions per account, version-checked writes, conflicts (with a null item for a document that
 * isn't there), tombstones, paging with `more`, `resync`, the mass-delete guard and the 401 bodies.
 */
class FakeSedateServer {
    class Doc(val value: Any?, val deleted: Boolean, val version: Long, val deviceId: String)

    val docs = LinkedHashMap<DocId, Doc>()
    var version = 0L
    /** Tombstones up to this version were cleaned up: a cursor below it must read again from 0. */
    var cleanedUpTo = 0L
    /** token -> device id; a token missing here answers [revoked] or invalid. */
    val tokens = HashMap<String, String>()
    val revoked = HashMap<String, Boolean>()
    /** Every change any device sent, in order. */
    val received = ArrayList<JSONObject>()
    /** The confirm_mass_delete flag of every POST, in order. */
    val confirms = ArrayList<Boolean>()
    var pulls = 0
    var pageSize = 500
    /** Runs before a request is answered ("GET" or "POST"): another TV's write, or an edit on the TV meanwhile. */
    var beforeAnswer: ((String) -> Unit)? = null

    private val web = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(this@FakeSedateServer) { answer(request) }
        }
        start()
    }
    val url: String get() = web.url("/").toString().trimEnd('/')

    fun shutdown() = web.shutdown()

    fun signIn(deviceId: String): String = "tok-$deviceId-${tokens.size}".also { tokens[it] = deviceId }

    fun live(collection: String) = docs.filter { it.key.collection == collection && !it.value.deleted }

    fun put(id: DocId, value: Any?, deviceId: String = "server") { docs[id] = Doc(value, value == null, ++version, deviceId) }

    private fun json(code: Int, o: JSONObject) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(o.toString())

    private fun item(id: DocId, d: Doc) = JSONObject().put("collection", id.collection).put("key", id.key).put("value", d.value ?: JSONObject.NULL)
        .put("deleted", d.deleted).put("version", d.version).put("updated_at", 0).put("device_id", d.deviceId)

    private fun answer(r: RecordedRequest): MockResponse {
        val token = r.getHeader("Authorization")?.removePrefix("Bearer ")
        val device = tokens[token]
        if (device == null) {
            return when (val wipe = revoked[token]) {
                null -> json(401, JSONObject().put("error", "invalid"))
                true -> json(401, JSONObject().put("error", "revoked").put("wipe", true))
                false -> json(401, JSONObject().put("error", "signed_out"))
            }
        }
        val path = r.requestUrl!!
        beforeAnswer?.invoke(r.method.orEmpty())
        if (path.encodedPath != "/v1/sync") return json(404, JSONObject().put("error", "not_found"))
        return if (r.method == "GET") pull(path.queryParameter("since")?.toLong() ?: 0, path.queryParameter("limit")?.toInt() ?: pageSize)
        else push(JSONObject(r.body.readUtf8()), device)
    }

    private fun pull(since: Long, limit: Int): MockResponse {
        pulls++
        if ((since in 1 until cleanedUpTo) || since > version) {
            return json(200, JSONObject().put("cursor", since).put("more", false).put("resync", true).put("items", JSONArray()))
        }
        val all = docs.entries.filter { it.value.version > since }.sortedBy { it.value.version }
        val page = all.take(minOf(limit, pageSize))
        val items = JSONArray().also { a -> page.forEach { a.put(item(it.key, it.value)) } }
        return json(200, JSONObject().put("cursor", page.lastOrNull()?.value?.version ?: since).put("more", all.size > page.size).put("resync", false).put("items", items))
    }

    private fun push(body: JSONObject, device: String): MockResponse {
        val changes = body.getJSONArray("changes")
        val confirm = body.optBoolean("confirm_mass_delete")
        confirms += confirm
        val list = (0 until changes.length()).map { changes.getJSONObject(it) }
        received += list
        // Mass delete guard: more than half of a collection with 20 or more live documents.
        val refuse = HashSet<String>()
        if (!confirm) for ((collection, dels) in list.filter { it.optBoolean("deleted") }.groupBy { it.getString("collection") }) {
            val liveCount = live(collection).size
            val deleting = dels.count { c -> docs[DocId(collection, c.getString("key"))]?.deleted == false }
            if (liveCount >= 20 && deleting * 2 > liveCount) refuse += collection
        }
        val results = JSONArray()
        for (c in list) {
            val id = DocId(c.getString("collection"), c.getString("key"))
            val base = c.getLong("base")
            val deleted = c.optBoolean("deleted")
            val res = JSONObject().put("collection", id.collection).put("key", id.key)
            val cur = docs[id]
            when {
                deleted && id.collection in refuse -> res.put("status", "refused").put("reason", "mass_delete")
                (cur == null && base == 0L) || (cur != null && cur.version == base) -> {
                    val v = if (deleted) null else c.opt("value").takeUnless { it == JSONObject.NULL }
                    docs[id] = Doc(v, deleted, ++version, device)
                    res.put("status", "ok").put("version", version)
                }
                else -> res.put("status", "conflict").put("item", cur?.let { item(id, it) } ?: JSONObject.NULL)
            }
            results.put(res)
        }
        return json(200, JSONObject().put("cursor", version).put("results", results))
    }
}
