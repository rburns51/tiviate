package app.tiviate.data.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException

/** The synced setup's file name in every store (Tiviate and TVphile share it: the same setup). */
const val SYNC_FILE = "tiviate-sync.json"

private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

private suspend fun OkHttpClient.call(request: Request): Response = withContext(Dispatchers.IO) { newCall(request).execute() }

/** A text answer, or an IOException naming the status (a refused login isn't "nothing there"). */
private fun Response.text(): String = use { r ->
    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
    r.body?.string().orEmpty()
}

/** A WebDAV folder (Nextcloud, a NAS, many routers) with the viewer's own login. */
class WebDavStore(private val http: OkHttpClient, folder: String, private val user: String?, private val password: String?) : SyncStore {
    private val url = folder.trim().trimEnd('/') + "/" + SYNC_FILE
    override val id = "webdav:$url"

    private fun request() = Request.Builder().url(url).apply {
        if (!user.isNullOrEmpty()) header("Authorization", Credentials.basic(user, password.orEmpty()))
    }

    override suspend fun read(): String? {
        val r = http.call(request().get().build())
        if (r.code == 404) { r.close(); return null }
        return r.text()
    }

    override suspend fun write(json: String) {
        http.call(request().put(json.toRequestBody(JSON_TYPE)).build()).text()
    }

    /** The file and its ETag; a server without ETags falls back to comparing the content. */
    override suspend fun readTagged(): TaggedSetup {
        val r = http.call(request().get().build())
        if (r.code == 404) { r.close(); return TaggedSetup(null, null) }
        val etag = r.header("ETag")
        val json = r.text()
        return TaggedSetup(json, etag?.let { "etag:$it" } ?: contentTag(json))
    }

    /** PUT with If-Match (or If-None-Match: * for the first write): the server refuses (412) when another device wrote. */
    override suspend fun writeIf(json: String, tag: String?) {
        if (tag != null && !tag.startsWith("etag:")) return super.writeIf(json, tag)
        val b = request().put(json.toRequestBody(JSON_TYPE))
        if (tag == null) b.header("If-None-Match", "*") else b.header("If-Match", tag.removePrefix("etag:"))
        val r = http.call(b.build())
        if (r.code == 412) { r.close(); throw StoreChanged() }
        r.text()
    }
}

/** A device code the viewer enters at [url] (on a phone or computer) to let the app into their Drive. */
data class DriveCode(
    val deviceCode: String, val userCode: String, val url: String, val intervalSec: Int, val expiresAtMs: Long,
    /** What a QR code opens: the address with the code filled in when Google gives one (verification_url_complete), else [url]. */
    val qrUrl: String = url,
)

/** Google said no to a sign-in for good: [error] is its reason ("invalid_grant": the viewer took the access back, or it ran out). */
class DriveAuthRefused(val error: String, code: Int) : IOException("HTTP $code") // the same message Sync showed before

/**
 * Google sign-in for TVs (the device flow), with the viewer's own OAuth client (Settings → Sync; docs/API_KEYS.md):
 * only the app's own hidden Drive folder (drive.appdata), or for recordings only the files the app made ([FILE_SCOPE]).
 */
class DriveAuth(
    private val http: OkHttpClient, private val clientId: String, private val clientSecret: String,
    private val oauthBase: String = "https://oauth2.googleapis.com",
    private val scope: String = SCOPE,
) {
    suspend fun start(nowMs: Long = System.currentTimeMillis()): DriveCode {
        val body = FormBody.Builder().add("client_id", clientId).add("scope", scope).build()
        val o = JSONObject(http.call(Request.Builder().url("$oauthBase/device/code").post(body).build()).text())
        val url = o.optString("verification_url", o.optString("verification_uri"))
        return DriveCode(
            o.getString("device_code"), o.getString("user_code"), url,
            o.optInt("interval", 5), nowMs + o.optLong("expires_in", 1800) * 1000,
            o.optString("verification_url_complete", o.optString("verification_uri_complete")).ifEmpty { url },
        )
    }

    /** The refresh token once the viewer agreed; null while they haven't yet. Throws when they refused or the code expired. */
    suspend fun poll(code: DriveCode): String? {
        val body = FormBody.Builder().add("client_id", clientId).add("client_secret", clientSecret)
            .add("device_code", code.deviceCode).add("grant_type", "urn:ietf:params:oauth:grant-type:device_code").build()
        val r = http.call(Request.Builder().url("$oauthBase/token").post(body).build())
        val o = r.use { JSONObject(it.body?.string().orEmpty().ifEmpty { "{}" }) }
        o.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { return it }
        return when (o.optString("error")) {
            "authorization_pending", "slow_down" -> null
            else -> throw IOException(o.optString("error", "HTTP ${r.code}"))
        }
    }

    suspend fun accessToken(refreshToken: String): Pair<String, Long> {
        val body = FormBody.Builder().add("client_id", clientId).add("client_secret", clientSecret)
            .add("refresh_token", refreshToken).add("grant_type", "refresh_token").build()
        val r = http.call(Request.Builder().url("$oauthBase/token").post(body).build())
        // 400 or 401 with an error: Google refuses this sign-in for good (withdrawn, expired, wrong key), not a passing fault.
        if (r.code == 400 || r.code == 401) {
            val error = r.use { runCatching { JSONObject(it.body?.string().orEmpty()).optString("error") }.getOrNull() }
            throw DriveAuthRefused(error?.takeIf { it.isNotEmpty() } ?: "HTTP ${r.code}", r.code)
        }
        val o = JSONObject(r.text())
        return o.getString("access_token") to System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000
    }

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        /** Recordings: only files and folders this app made itself (the device flow allows no wider Drive scope). */
        const val FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    }
}

/** The viewer's own Google Drive: one file in the app's hidden folder, which only this app sees. */
class DriveStore(
    private val http: OkHttpClient, private val auth: DriveAuth, private val refreshToken: String,
    private val driveBase: String = "https://www.googleapis.com",
) : SyncStore {
    override val id = "drive"
    private var token: Pair<String, Long>? = null

    private suspend fun bearer(): String {
        val t = token?.takeIf { it.second > System.currentTimeMillis() + 60_000 } ?: auth.accessToken(refreshToken).also { token = it }
        return "Bearer ${t.first}"
    }

    /** The oldest file of that name: two devices writing first at once made two, and every device must pick the same one. */
    private suspend fun fileId(): String? {
        val q = "name='$SYNC_FILE'"
        val url = "$driveBase/drive/v3/files?spaces=appDataFolder&orderBy=createdTime&fields=files(id)&q=" + java.net.URLEncoder.encode(q, "UTF-8")
        val files = JSONObject(http.call(Request.Builder().url(url).header("Authorization", bearer()).build()).text()).optJSONArray("files")
        return files?.takeIf { it.length() > 0 }?.getJSONObject(0)?.getString("id")
    }

    override suspend fun read(): String? {
        val id = fileId() ?: return null
        return http.call(Request.Builder().url("$driveBase/drive/v3/files/$id?alt=media").header("Authorization", bearer()).build()).text()
    }

    override suspend fun write(json: String) {
        val id = fileId()
        val request = if (id == null) {
            val meta = JSONObject().put("name", SYNC_FILE).put("parents", org.json.JSONArray().put("appDataFolder")).toString()
            val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
                .addPart(meta.toRequestBody(JSON_TYPE)).addPart(json.toRequestBody(JSON_TYPE)).build()
            Request.Builder().url("$driveBase/upload/drive/v3/files?uploadType=multipart").post(body)
        } else {
            Request.Builder().url("$driveBase/upload/drive/v3/files/$id?uploadType=media").patch(json.toRequestBody(JSON_TYPE))
        }
        http.call(request.header("Authorization", bearer()).build()).text()
    }
}

/** A folder the viewer picked (Android's file picker): Syncthing, Dropbox, OneDrive or Drive apps keep it in step. */
class FolderStore(private val context: Context, private val tree: Uri) : SyncStore {
    override val id = "folder:$tree"

    private fun find(): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(
            children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null,
        )?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == SYNC_FILE) return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        return null
    }

    override suspend fun read(): String? = withContext(Dispatchers.IO) {
        val doc = find() ?: return@withContext null
        context.contentResolver.openInputStream(doc)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: throw IOException("Can't read $SYNC_FILE")
    }

    override suspend fun write(json: String): Unit = withContext(Dispatchers.IO) {
        val doc = find() ?: DocumentsContract.createDocument(
            context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), "application/json", SYNC_FILE,
        ) ?: throw IOException("Can't create $SYNC_FILE")
        context.contentResolver.openOutputStream(doc, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) } ?: throw IOException("Can't write $SYNC_FILE")
    }
}

/** Another device on the same Wi-Fi, showing Settings → Sync, with the 4-digit code it shows. */
class LanStore(private val http: OkHttpClient, private val address: String, private val code: String, private val peer: String) : SyncStore {
    /** "lan:" + the peer's name, and its install id once read (R10: two TVs of one model are two peers). */
    override var id = "lan:$peer"
        private set

    private suspend fun ask(fields: Map<String, String>): String {
        val body = FormBody.Builder().add("code", code).apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        return http.call(Request.Builder().url("$address/api").post(body).build()).text()
    }

    private var idAsked = false

    override suspend fun read(): String? {
        val setup = ask(mapOf("action" to "sync_get")).takeIf { it.isNotBlank() && it != "{}" }
        // Once the code worked (a wrong one must not count twice): an older version doesn't know "sync_id" and answers
        // "{}", then the name alone, as before.
        if (!idAsked) {
            idAsked = true
            runCatching { JSONObject(ask(mapOf("action" to "sync_id"))).optString("id") }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { id = "lan:$peer:$it" }
        }
        return setup
    }

    override suspend fun write(json: String) {
        val answer = JSONObject(ask(mapOf("action" to "sync_put", "data" to json)))
        if (!answer.optBoolean("ok")) throw IOException(answer.optString("error", "refused"))
    }
}
