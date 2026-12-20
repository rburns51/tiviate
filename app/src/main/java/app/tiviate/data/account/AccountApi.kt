package app.tiviate.data.account

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** One document as the server holds it (value null for a tombstone). */
data class RemoteDoc(val id: DocId, val value: Any?, val deleted: Boolean, val version: Long)

class PullPage(val cursor: Long, val more: Boolean, val resync: Boolean, val items: List<RemoteDoc>)

/** The POST answer's cursor is never stored: only GET /v1/sync moves the cursor (API.md section 7). */
/** A change sent to the server: accepted only when the document is still at [base] (0: never seen). */
class Change(val id: DocId, val value: Any?, val deleted: Boolean, val base: Long)

sealed interface PushResult {
    data class Ok(val version: Long) : PushResult
    /** [item] null: the document is not on the server (never written, or its tombstone was cleaned up): send again with base 0. */
    data class Conflict(val item: RemoteDoc?) : PushResult
    data class Refused(val reason: String) : PushResult
}

/** HTTP 401: the token no longer works ([wipe]: the TV was removed from the account). */
class AccountRejected(val error: String, val wipe: Boolean) : Exception("account: $error")

/** The sync part of the server contract (docs/API.md section 4). */
interface AccountApi {
    suspend fun pull(since: Long, limit: Int = 500): PullPage
    suspend fun push(changes: List<Change>): List<PushResult>
}

/** [AccountApi] over HTTPS with this TV's device token. Never logs a token or a document's value. */
class HttpAccountApi(private val http: OkHttpClient, private val session: AccountSession) : AccountApi {
    private val json = "application/json; charset=utf-8".toMediaType()

    private suspend fun call(build: Request.Builder.() -> Unit, path: String): JSONObject {
        val base = session.info.value?.serverUrl?.trimEnd('/') ?: throw java.io.IOException("not signed in")
        val token = session.token() ?: throw java.io.IOException("not signed in")
        val request = Request.Builder().url(base + path).header("Authorization", "Bearer $token").apply(build).build()
        return withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { r ->
                val body = r.body.string()
                if (r.code == 401) {
                    val o = runCatching { JSONObject(body) }.getOrNull() ?: JSONObject()
                    throw AccountRejected(o.optString("error", "invalid"), o.optBoolean("wipe"))
                }
                if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                JSONObject(body)
            }
        }
    }

    override suspend fun pull(since: Long, limit: Int): PullPage {
        val o = call({ get() }, "/v1/sync?since=$since&limit=$limit")
        val items = o.optJSONArray("items") ?: JSONArray()
        return PullPage(o.optLong("cursor", since), o.optBoolean("more"), o.optBoolean("resync"), (0 until items.length()).map { doc(items.getJSONObject(it)) })
    }

    override suspend fun push(changes: List<Change>): List<PushResult> {
        val body = JSONObject().put("confirm_mass_delete", false).put("changes", JSONArray().also { a ->
            for (c in changes) a.put(
                JSONObject().put("collection", c.id.collection).put("key", c.id.key).put("value", if (c.deleted) JSONObject.NULL else c.value ?: JSONObject.NULL)
                    .put("deleted", c.deleted).put("base", c.base),
            )
        })
        val o = call({ post(body.toString().toRequestBody(json)) }, "/v1/sync")
        val results = o.optJSONArray("results") ?: JSONArray()
        return (0 until results.length()).map { i ->
            val r = results.getJSONObject(i)
            when (r.optString("status")) {
                "ok" -> PushResult.Ok(r.getLong("version"))
                "conflict" -> PushResult.Conflict(r.optJSONObject("item")?.let(::doc))
                else -> PushResult.Refused(r.optString("reason", "refused"))
            }
        }
    }

    companion object {
        fun doc(o: JSONObject): RemoteDoc {
            val deleted = o.optBoolean("deleted")
            val v = o.opt("value").takeUnless { it == null || it == JSONObject.NULL || deleted }
            return RemoteDoc(DocId(o.getString("collection"), o.getString("key")), v, deleted, o.getLong("version"))
        }
    }
}
