package app.tiviate.data.record

import app.tiviate.APP_NAME
import app.tiviate.data.backup.DriveAuth
import app.tiviate.data.backup.DriveAuthRefused
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject

// Sedate TV: recordings in the viewer's own Google Drive. Started from the overnight branch feat/recordings-google-drive
// (the same project, not copied from elsewhere); the upload session now outlives the app (UploadMemory).

/** Where Google's sign-in and Drive live (tests point them at a local server). */
object DriveEndpoints {
    @Volatile var oauth = "https://oauth2.googleapis.com"
    @Volatile var api = "https://www.googleapis.com"
}

/** Why Google Drive said no, so the screen can say it in the viewer's language. */
enum class DriveProblem {
    /** Not signed in for recordings (Settings → Recording → Google Drive). */
    SIGNED_OUT,
    /** Google no longer accepts the sign-in: the viewer removed the app's access, or it ran out. */
    REVOKED,
    /** Google refused the OAuth client (the build's, or the viewer's own from Settings → Sync). */
    KEY,
    /** The Google Drive API is not turned on for that client's project. */
    API_OFF,
    FULL,
    NOT_FOUND,
    /** A file this app did not put there: it is left alone. */
    NOT_OURS,
    /** Too many requests: a little later works. */
    LIMIT,
    /** The day's upload or request limit: tried again much later (the work's own waits). */
    DAILY_LIMIT,
    /** Google refused the request itself (a Workspace rule, a bad request): trying again will not help. */
    REFUSED,
    SERVER,
    NETWORK,
    /** Sedate TV (dvr-storage): Drive's copy did not match the box's (size or MD5) twice; the box keeps the recording. */
    MISMATCH,
}

class DriveException(
    val problem: DriveProblem,
    detail: String,
    cause: Throwable? = null,
    /** Google's Retry-After, when it sent one (429, 503). */
    val retryAfterMs: Long? = null,
) : IOException(detail, cause) {
    /** Worth trying again later, from the upload work. */
    val retry: Boolean get() = soon || problem == DriveProblem.DAILY_LIMIT
    /** Worth trying again within the same upload, after a few seconds. */
    val soon: Boolean get() = problem == DriveProblem.NETWORK || problem == DriveProblem.SERVER || problem == DriveProblem.LIMIT
}

/**
 * The upload was stopped. [byViewer]: the recording was deleted, uploads were turned off or the viewer signed out, so it
 * is not tried again; otherwise the system stopped the work (no network, out of time) and it carries on later.
 */
class UploadStopped(val byViewer: Boolean = false) : IOException("stopped")

/** The recording's file on the device went away mid-upload. */
class LocalFileGone : IOException("the file is gone")

/**
 * Where an upload stands between tries, kept by the caller ([DriveUploadBook] keeps it in a file, so it outlives the
 * app, a reboot and a lost network). [key] names the very file being sent (its path, size and time, and the folder):
 * a kept session or result is used only for that same file.
 */
interface UploadMemory {
    fun session(key: String): String?
    fun keepSession(key: String, session: String?)
    fun finished(key: String): String?
    fun keepFinished(key: String, url: String)
    /** The bytes Google confirmed so far ([total] the file's size), for the progress shown while nothing is sending. */
    fun confirmed(sent: Long, total: Long) {}

    /** In memory only: for tests and for a one-off upload. */
    class InMemory : UploadMemory {
        private val sessions = ConcurrentHashMap<String, String>()
        private val done = ConcurrentHashMap<String, String>()
        override fun session(key: String) = sessions[key]
        override fun keepSession(key: String, session: String?) { if (session == null) sessions.remove(key) else sessions[key] = session }
        override fun finished(key: String) = done[key]
        override fun keepFinished(key: String, url: String) { done[key] = url }
    }
}

/**
 * Access tokens for one recordings sign-in, kept in memory only (never saved, never logged). A token lasts about an
 * hour; a recording plays longer, so the player asks again per request ([DriveFolder.playbackAuth]).
 */
class DriveTokens(private val auth: DriveAuth?, private val refreshToken: String?, private val now: () -> Long = System::currentTimeMillis) {

    /**
     * "Bearer …", fresh for at least a minute. [refused]: Google just refused that one (it ran out early, or the hour
     * passed mid-playback), so a new one is asked for, unless another request already got one meanwhile.
     */
    suspend fun bearer(refused: String? = null): String {
        val refresh = refreshToken ?: throw DriveException(DriveProblem.SIGNED_OUT, "not signed in")
        val a = auth ?: throw DriveException(DriveProblem.KEY, "no client")
        locks.getOrPut(refresh) { Mutex() }.withLock {
            val held = cache[refresh]
            if (held != null && held.second > now() + 60_000 && "Bearer ${held.first}" != refused) return "Bearer ${held.first}"
            val fresh = try {
                withContext(Dispatchers.IO) { a.accessToken(refresh) }
            } catch (e: DriveAuthRefused) {
                cache.remove(refresh)
                throw DriveException(if (e.error in setOf("invalid_client", "unauthorized_client", "deleted_client")) DriveProblem.KEY else DriveProblem.REVOKED, e.error)
            } catch (e: IOException) {
                throw DriveException(DriveProblem.NETWORK, e.message ?: e.javaClass.simpleName, e)
            } catch (e: org.json.JSONException) {
                throw DriveException(DriveProblem.SERVER, "no token in the answer")
            }
            cache[refresh] = fresh
            return "Bearer ${fresh.first}"
        }
    }

    companion object {
        /** By refresh token: the access token and when it runs out. Memory only, never saved or logged. */
        private val cache = ConcurrentHashMap<String, Pair<String, Long>>()
        /** One token request at a time per sign-in, across every DriveTokens (the player makes one per request). */
        private val locks = ConcurrentHashMap<String, Mutex>()
        internal fun forget() = cache.clear()
    }
}

/**
 * The viewer's own Google Drive as the place for recordings, with a sign-in that may see only what this app made
 * (drive.file). Recordings go to one folder, [FOLDER_NAME], which the app makes; it lists, plays and deletes only files
 * it put there itself (each is marked with an app property, and Google hides the rest from this sign-in anyway).
 * Uploads are resumable, in [chunkBytes] pieces: a dropped connection carries on from what Google confirms it has, and
 * the session is kept in an [UploadMemory], so a restart or a reboot carries on too (Google keeps a session a week).
 */
class DriveFolder(
    http: OkHttpClient,
    private val tokens: DriveTokens,
    api: String = DriveEndpoints.api,
    private val chunkBytes: Int = CHUNK,
    /** Sedate TV (dvr-storage): a socket that stops moving for this long counts as dropped (reads and writes). */
    private val stallMs: Long = 120_000,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) : LiveDrive {
    /** A file in the folder: [url] is what the player asks for; [bytes] and [modifiedMs] are null when Google doesn't say. */
    data class Entry(val name: String, val url: String, val bytes: Long?, val modifiedMs: Long?)

    private val base: HttpUrl = api.trimEnd('/').toHttpUrl()

    // Google may take a while to answer the last piece of a large file. No redirects: the token stays with Google's own address.
    private val http by lazy {
        http.newBuilder().readTimeout(stallMs, TimeUnit.MILLISECONDS).writeTimeout(minOf(stallMs, 60_000), TimeUnit.MILLISECONDS)
            .connectTimeout(minOf(stallMs, 30_000), TimeUnit.MILLISECONDS).followRedirects(false).followSslRedirects(false).build()
    }

    // The pieces of an upload: never sent again silently by OkHttp after a drop, so the next piece always starts
    // where Google says it is (see [upload]).
    private val pieces by lazy { this.http.newBuilder().retryOnConnectionFailure(false).build() }

    @Volatile private var folderId: String? = null

    init {
        require(chunkBytes > 0 && chunkBytes % (256 * 1024) == 0) { "chunks are a multiple of 256 KiB" }
    }

    private fun api(vararg path: String) = base.newBuilder().apply { path.forEach { addPathSegments(it) } }

    /** The player's address of file [id]: its bytes, with Range. */
    fun mediaUrl(id: String): String = api("drive/v3/files").addPathSegment(id).addQueryParameter("alt", "media").build().toString()

    /** The file id in one of this Drive's file addresses ([mediaUrl]), or null for any other address. */
    internal fun idOf(url: String): String? {
        val u = url.toHttpUrlOrNull() ?: return null
        if (u.scheme != base.scheme || u.host != base.host || u.port != base.port) return null
        val p = u.pathSegments
        val prefix = base.pathSegments.filter { it.isNotEmpty() }
        if (p.size != prefix.size + 4 || p.subList(0, prefix.size) != prefix) return null
        val (d, v, f, id) = p.subList(prefix.size, p.size)
        return id.takeIf { d == "drive" && v == "v3" && f == "files" && it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }
    }

    /** True for an address of a file in this Drive: the only addresses the token is ever sent to. */
    fun owns(url: String): Boolean = idOf(url) != null

    /**
     * Only a marker: the token itself is added per request by [playbackAuth] (it runs out within the hour), and only
     * to requests that carry this marker, so a Drive link in a playlist is never given the viewer's token.
     */
    fun authHeaders(): Map<String, String> = mapOf(MARKER to "1")

    /** Runs [request] with the token, once more with a new one when Google refused it. Network trouble is a [DriveException]. */
    private suspend fun call(request: Request.Builder, client: OkHttpClient = http): Response = withContext(Dispatchers.IO) {
        try {
            val token = tokens.bearer()
            val first = client.newCall(request.header("Authorization", token).build()).execute()
            if (first.code != 401) return@withContext first
            first.close()
            val again = client.newCall(request.header("Authorization", tokens.bearer(refused = token)).build()).execute()
            if (again.code == 401) { again.close(); throw DriveException(DriveProblem.REVOKED, "HTTP 401") }
            again
        } catch (e: DriveException) {
            throw e
        } catch (e: UploadStopped) {
            throw e
        } catch (e: LocalFileGone) {
            throw e
        } catch (e: IOException) {
            throw DriveException(DriveProblem.NETWORK, e.message ?: e.javaClass.simpleName, e)
        }
    }

    /** A JSON answer, or the [DriveException] its status means. [missing]: what a 404 returns instead of failing. */
    private suspend fun json(request: Request.Builder, missing: JSONObject? = null): JSONObject? = call(request).use { r ->
        if (r.code == 404 && missing != null) return missing
        if (!r.isSuccessful) throw failure(r)
        // Sedate TV (dvr-storage): a page that is not Google's (a hotel or café sign-in page) is a network that isn't there yet.
        try { JSONObject(small(r).ifEmpty { "{}" }) } catch (e: org.json.JSONException) { throw DriveException(DriveProblem.NETWORK, "not a Drive answer") }
    }

    /** The folder the recordings go to: found (the app made it before, perhaps on another box) or made now. */
    private suspend fun folder(): String {
        folderId?.let { return it }
        // Sedate TV (dvr-storage): found by its app property alone, so a folder the viewer renamed in Drive is still the one.
        val q = "mimeType='$FOLDER_TYPE' and trashed=false and appProperties has { key='$MARK' and value='$MARK_FOLDER' }"
        val found = json(
            Request.Builder().url(api("drive/v3/files").addQueryParameter("q", q).addQueryParameter("spaces", "drive")
                .addQueryParameter("orderBy", "createdTime").addQueryParameter("fields", "files(id)").addQueryParameter("pageSize", "10").build()),
        )!!.optJSONArray("files")?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotEmpty() }
        val id = found ?: json(
            Request.Builder().url(api("drive/v3/files").addQueryParameter("fields", "id").build()).post(
                JSONObject().put("name", FOLDER_NAME).put("mimeType", FOLDER_TYPE).put("appProperties", JSONObject().put(MARK, MARK_FOLDER)).toString().toRequestBody(JSON),
            ),
        )!!.optString("id").takeIf { it.isNotEmpty() } ?: throw DriveException(DriveProblem.SERVER, "no folder id")
        folderId = id
        return id
    }

    // Every call below runs on the IO threads, also reading the answer (a body read on the main thread is refused by Android).

    /** The folder is there and the sign-in works (made when it isn't there yet); throws a [DriveException] otherwise. */
    suspend fun check(): Unit = withContext(Dispatchers.IO) { folder(); Unit }

    /** The recordings in the folder, from every box signed in to this Drive, newest first. */
    suspend fun list(): List<Entry> = withContext(Dispatchers.IO) {
        val parent = folder()
        val out = ArrayList<Entry>()
        var page: String? = null
        for (round in 0 until MAX_PAGES) {
            val url = api("drive/v3/files").addQueryParameter("q", "'${parent.replace("'", "")}' in parents and trashed=false")
                .addQueryParameter("spaces", "drive").addQueryParameter("pageSize", "200")
                .addQueryParameter("fields", "nextPageToken,files(id,name,mimeType,size,modifiedTime)")
                .apply { page?.let { addQueryParameter("pageToken", it) } }.build()
            val o = json(Request.Builder().url(url))!!
            val files = o.optJSONArray("files") ?: JSONArray()
            for (i in 0 until files.length()) {
                val f = files.optJSONObject(i) ?: continue
                val id = f.optString("id").takeIf { it.isNotEmpty() } ?: continue
                if (f.optString("mimeType") == FOLDER_TYPE) continue
                out += Entry(f.optString("name", id), mediaUrl(id), f.optString("size").toLongOrNull(), rfc3339(f.optString("modifiedTime")))
            }
            page = o.optString("nextPageToken").takeIf { it.isNotEmpty() } ?: break
        }
        out.sortedWith(compareByDescending<Entry> { it.modifiedMs ?: 0 }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    /** The size Drive has for the file at [url]; null when it isn't there (or is in the bin). */
    suspend fun size(url: String): Long? = withContext(Dispatchers.IO) {
        val id = idOf(url) ?: return@withContext null
        val o = json(Request.Builder().url(api("drive/v3/files").addPathSegment(id).addQueryParameter("fields", "size,trashed").build()), missing = JSONObject())!!
        if (o.optBoolean("trashed")) return@withContext null
        o.optString("size").toLongOrNull()
    }

    /**
     * Moves the file at [url] to the Drive bin (Google empties it after 30 days, so a mistaken delete can be undone
     * there), but only a file this app put there: anything else is refused. One already gone counts as removed.
     */
    suspend fun delete(url: String): Unit = withContext(Dispatchers.IO) {
        val id = idOf(url) ?: throw DriveException(DriveProblem.NOT_FOUND, "not a Drive file")
        val meta = json(Request.Builder().url(api("drive/v3/files").addPathSegment(id).addQueryParameter("fields", "appProperties,trashed").build()), missing = JSONObject().put("gone", true))!!
        if (meta.optBoolean("gone") || meta.optBoolean("trashed")) return@withContext
        if (meta.optJSONObject("appProperties")?.optString(MARK) != MARK_FILE) throw DriveException(DriveProblem.NOT_OURS, "not made by this app")
        val r = call(Request.Builder().url(api("drive/v3/files").addPathSegment(id).addQueryParameter("fields", "id").build()).patch("""{"trashed":true}""".toRequestBody(JSON)))
        r.use { if (!it.isSuccessful && it.code != 404) throw failure(it.code, small(it)) }
    }

    /**
     * Copies [file] into the folder as a new Drive file named [name]: Drive never replaces a file on upload, so nothing
     * already there is touched. A resumable upload, [chunkBytes] at a time; a dropped connection or a busy server is
     * asked how much it has and the upload carries on from there, waiting longer each time (1, 2, 4… seconds). The
     * session is kept in [memory] as soon as Google gives it, so a later try (after a restart) asks Google how far it
     * got instead of starting again. [onProgress] gets the bytes sent so far and may throw [UploadStopped].
     * Returns the new file's address.
     */
    suspend fun upload(file: File, name: String, memory: UploadMemory = UploadMemory.InMemory(), onProgress: (Long) -> Unit = {}): String = withContext(Dispatchers.IO) {
        val total = file.length()
        if (!file.isFile || total <= 0) throw LocalFileGone()
        val parent = withRetry { folder() }
        val key = uploadKey(file, parent)
        // Already all there from an earlier try whose check afterwards failed: that file, not a second one.
        memory.finished(key)?.let { url -> if (runCatching { size(url) }.getOrNull() == total) return@withContext url }
        var session = memory.session(key).orEmpty()
        var failures = 0
        var restarts = 0
        // The most Google has confirmed: any step past it starts the waits again from 1 s.
        var best = -1L
        // A session kept from a try that was stopped (or from before a restart): first ask how far it got.
        var step: Step = if (session.isEmpty()) Step.Gone else Step.Ask
        try {
            while (true) {
                step = when (val s = step) {
                    is Step.Done -> {
                        memory.keepFinished(key, s.url)
                        memory.keepSession(key, null)
                        return@withContext s.url
                    }
                    Step.Gone -> {
                        // No session yet, or it ran out (a week) or Google lost it: a new one, from the first byte.
                        if (++restarts > 3) throw DriveException(DriveProblem.SERVER, "upload session lost")
                        session = withRetry { start(parent, name, total) }.also { memory.keepSession(key, it) }
                        Step.At(0)
                    }
                    Step.Ask -> try {
                        status(session, total).also { next ->
                            // Google says it has every byte but names no file: not normal; a failed try, so it can't spin.
                            if (next is Step.At && next.offset >= total) retryOrThrow(DriveException(DriveProblem.SERVER, "complete but no file"), ++failures)
                        }
                    } catch (e: DriveException) {
                        retryOrThrow(e, ++failures); Step.Ask
                    }
                    is Step.At -> if (s.offset >= total) Step.Ask else try {
                        put(session, file, s.offset, total, onProgress).also { next ->
                            // Google confirmed nothing new: that counts as a failed try, so it can't go round for ever.
                            if (next is Step.At && next.offset <= s.offset) retryOrThrow(DriveException(DriveProblem.SERVER, "no progress"), ++failures)
                        }
                    } catch (e: DriveException) {
                        retryOrThrow(e, ++failures); Step.Ask
                    }
                }
                (step as? Step.At)?.let {
                    if (it.offset > best) { best = it.offset; failures = 0; memory.confirmed(it.offset, total) }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("the loop ends only by returning or throwing")
        } catch (e: UploadStopped) {
            // Stopped by the viewer: the half-made upload is cancelled. Stopped by the system: kept for the next try.
            if (e.byViewer) { memory.keepSession(key, null); if (session.isNotEmpty()) cancelSession(session) }
            throw e
        }
    }

    /** [block], tried again the way [retryOrThrow] says while it fails in a way that may pass. */
    private suspend fun <T> withRetry(block: suspend () -> T): T {
        var failures = 0
        while (true) {
            try { return block() } catch (e: DriveException) { retryOrThrow(e, ++failures) }
        }
    }

    /** A failure that may pass waits 1, 2, 4… seconds (at most a minute) before the next try; any other ends the upload. */
    private suspend fun retryOrThrow(e: DriveException, failures: Int) {
        if (!e.soon || failures > MAX_FAILURES) throw e
        sleep((BACKOFF_MS shl (failures - 1).coerceAtMost(10)).coerceAtMost(MAX_BACKOFF_MS))
    }

    /** Where an upload stands: send from [At.offset], ask Google how much it has, finished, or start over. */
    private sealed interface Step {
        data class At(val offset: Long) : Step
        data class Done(val url: String) : Step
        data object Ask : Step
        data object Gone : Step
    }

    /** A new upload session: its address, which then takes the pieces. */
    private suspend fun start(parent: String, name: String, total: Long): String {
        val meta = JSONObject().put("name", name).put("parents", JSONArray().put(parent)).put("mimeType", mime(name))
            .put("appProperties", JSONObject().put(MARK, MARK_FILE))
        val r = call(
            Request.Builder().url(api("upload/drive/v3/files").addQueryParameter("uploadType", "resumable").addQueryParameter("fields", "id,size").build())
                .header("X-Upload-Content-Type", mime(name)).header("X-Upload-Content-Length", total.toString())
                .post(meta.toString().toRequestBody(JSON)),
        )
        r.use {
            if (!it.isSuccessful) throw failure(it.code, small(it))
            val location = it.header("Location")?.toHttpUrlOrNull()
            // The pieces go only to Google's own address: an answer pointing anywhere else is not followed.
            if (location == null || location.host != base.host || location.scheme != base.scheme || location.port != base.port) {
                throw DriveException(DriveProblem.SERVER, "no upload address")
            }
            return location.toString()
        }
    }

    /**
     * Sends the piece of [file] from [offset]: then the offset Google confirms, the new file once all of it is there,
     * or [Step.Gone] when the session no longer exists.
     */
    private suspend fun put(session: String, file: File, offset: Long, total: Long, onProgress: (Long) -> Unit): Step {
        val end = minOf(offset + chunkBytes, total) - 1
        val length = end - offset + 1
        val body = object : RequestBody() {
            override fun contentType(): MediaType = BINARY
            override fun contentLength(): Long = length
            override fun writeTo(sink: BufferedSink) {
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(offset)
                    val buffer = ByteArray(64 * 1024)
                    var sent = 0L
                    while (sent < length) {
                        val n = raf.read(buffer, 0, minOf(buffer.size.toLong(), length - sent).toInt())
                        if (n < 0) throw LocalFileGone()
                        sink.write(buffer, 0, n)
                        sent += n
                        onProgress(offset + sent)
                    }
                }
            }
        }
        if (!file.isFile) throw LocalFileGone()
        return answer(call(Request.Builder().url(session).header("Content-Range", "bytes $offset-$end/$total").put(body), pieces))
    }

    /** How much of the upload Google has. */
    private suspend fun status(session: String, total: Long): Step =
        answer(call(Request.Builder().url(session).header("Content-Range", "bytes */$total").put(ByteArray(0).toRequestBody(null))))

    private fun answer(r: Response): Step = r.use {
        when (it.code) {
            200, 201 -> {
                val o = try { JSONObject(small(it)) } catch (e: org.json.JSONException) { throw DriveException(DriveProblem.SERVER, "not a Drive answer") }
                Step.Done(mediaUrl(o.optString("id").takeIf { id -> id.isNotEmpty() } ?: throw DriveException(DriveProblem.SERVER, "no file id")))
            }
            // "Resume incomplete": Range says what Google has ("bytes=0-1048575"); none means nothing yet.
            308 -> Step.At(it.header("Range")?.substringAfterLast('-')?.trim()?.toLongOrNull()?.plus(1) ?: 0L)
            404, 410 -> Step.Gone
            else -> throw failure(it.code, small(it))
        }
    }

    private suspend fun cancelSession(session: String) = withContext(NonCancellable) {
        runCatching { call(Request.Builder().url(session).delete()).close() }; Unit
    }

    /** At most 64 KB of an answer: errors and listings are small; a broken server must not fill a box's memory. */
    private fun small(r: Response): String = r.peekBody(64 * 1024).string()

    /** [failure] with Google's Retry-After (seconds), when it sent one. */
    private fun failure(r: Response): DriveException {
        val e = failure(r.code, small(r))
        val after = r.header("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it in 0..86_400 } ?: return e
        return DriveException(e.problem, e.message.orEmpty(), retryAfterMs = after * 1000)
    }

    /** What Google's error answer means. */
    internal fun failure(code: Int, body: String): DriveException {
        val error = runCatching { JSONObject(body).optJSONObject("error") }.getOrNull()
        val reason = error?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason").orEmpty()
            .ifEmpty { error?.optJSONArray("details")?.optJSONObject(0)?.optString("reason").orEmpty() }
        val problem = when {
            reason == "storageQuotaExceeded" || reason == "quotaExceeded" && code == 403 && body.contains("storage", ignoreCase = true) -> DriveProblem.FULL
            reason == "accessNotConfigured" || reason == "SERVICE_DISABLED" -> DriveProblem.API_OFF
            reason in setOf("userRateLimitExceeded", "rateLimitExceeded", "sharingRateLimitExceeded") -> DriveProblem.LIMIT
            reason in setOf("dailyLimitExceeded", "uploadLimitExceeded", "dailyLimitExceededUnreg") -> DriveProblem.DAILY_LIMIT
            code == 429 -> DriveProblem.LIMIT
            code == 401 -> DriveProblem.REVOKED
            reason == "appNotAuthorizedToFile" || reason == "insufficientFilePermissions" -> DriveProblem.NOT_OURS
            reason == "insufficientPermissions" || reason == "authError" -> DriveProblem.REVOKED
            code == 404 -> DriveProblem.NOT_FOUND
            code == 413 -> DriveProblem.FULL
            code >= 500 || code == 408 -> DriveProblem.SERVER
            // Sedate TV (dvr-storage): a redirect is never Google's answer here (a sign-in page of a hotel or café network).
            code in 300..399 -> DriveProblem.NETWORK
            else -> DriveProblem.REFUSED
        }
        // Only the status and Google's reason word: never the answer itself, which could carry a name.
        return DriveException(problem, "HTTP $code" + if (reason.isNotEmpty()) " $reason" else "")
    }

    // --- Sedate TV (dvr-storage): the upload while recording ([LiveUploader]) ---

    override suspend fun folderId(): String = withContext(Dispatchers.IO) { folder() }

    override fun forgetFolder() { folderId = null }

    override suspend fun start(folder: String, name: String, token: String, total: Long?): String = withContext(Dispatchers.IO) {
        val meta = JSONObject().put("name", name).put("parents", JSONArray().put(folder)).put("mimeType", mime(name))
            .put("appProperties", JSONObject().put(MARK, MARK_FILE).put(UPLOAD_MARK, token))
        val r = call(
            Request.Builder().url(api("upload/drive/v3/files").addQueryParameter("uploadType", "resumable").addQueryParameter("fields", "id,size,md5Checksum").build())
                .header("X-Upload-Content-Type", mime(name))
                .apply { if (total != null) header("X-Upload-Content-Length", total.toString()) }
                .post(meta.toString().toRequestBody(JSON)),
        )
        r.use {
            if (!it.isSuccessful) throw failure(it)
            val location = it.header("Location")?.toHttpUrlOrNull()
            if (location == null || location.host != base.host || location.scheme != base.scheme || location.port != base.port) {
                throw DriveException(DriveProblem.SERVER, "no upload address")
            }
            location.toString()
        }
    }

    override suspend fun send(session: String, slice: FileSlice, total: Long?): LiveAnswer = withContext(Dispatchers.IO) {
        val end = slice.offset + slice.length - 1
        val body = object : RequestBody() {
            override fun contentType(): MediaType = BINARY
            override fun contentLength(): Long = slice.length
            override fun writeTo(sink: BufferedSink) = slice.copyTo { b, n -> sink.write(b, 0, n) }
        }
        if (!slice.file.isFile) throw LocalFileGone()
        liveAnswer(call(Request.Builder().url(session).header("Content-Range", "bytes ${slice.offset}-$end/${total ?: "*"}").put(body), pieces))
    }

    override suspend fun ask(session: String, total: Long?): LiveAnswer = withContext(Dispatchers.IO) {
        liveAnswer(call(Request.Builder().url(session).header("Content-Range", "bytes */${total ?: "*"}").put(ByteArray(0).toRequestBody(null))))
    }

    private fun liveAnswer(r: Response): LiveAnswer = r.use {
        when (it.code) {
            200, 201 -> {
                val o = try { JSONObject(small(it)) } catch (e: org.json.JSONException) { throw DriveException(DriveProblem.NETWORK, "not a Drive answer") }
                LiveAnswer.Done(o.optString("id").takeIf { id -> id.isNotEmpty() } ?: throw DriveException(DriveProblem.NETWORK, "no file id"))
            }
            // "Resume incomplete": Range says what Google has ("bytes=0-1048575"); none means nothing yet.
            308 -> LiveAnswer.Has(it.header("Range")?.substringAfterLast('-')?.trim()?.toLongOrNull()?.plus(1) ?: 0L)
            404, 410 -> LiveAnswer.Gone
            else -> throw failure(it)
        }
    }

    override suspend fun meta(fileId: String): DriveFileMeta? = withContext(Dispatchers.IO) {
        val o = json(Request.Builder().url(api("drive/v3/files").addPathSegment(fileId).addQueryParameter("fields", "id,size,md5Checksum,trashed").build()), missing = JSONObject().put("gone", true))!!
        if (o.optBoolean("gone")) null
        else DriveFileMeta(fileId, o.optString("size").toLongOrNull(), o.optString("md5Checksum").ifEmpty { null }, o.optBoolean("trashed"))
    }

    override suspend fun byToken(token: String): List<DriveFileMeta> = withContext(Dispatchers.IO) {
        val clean = token.filter { it.isLetterOrDigit() || it == '-' }
        val o = json(
            Request.Builder().url(
                api("drive/v3/files").addQueryParameter("q", "trashed=false and appProperties has { key='$UPLOAD_MARK' and value='$clean' }")
                    .addQueryParameter("spaces", "drive").addQueryParameter("pageSize", "20").addQueryParameter("fields", "files(id,size,md5Checksum,trashed)").build(),
            ),
        )!!
        val files = o.optJSONArray("files") ?: JSONArray()
        (0 until files.length()).mapNotNull { i -> files.optJSONObject(i) }.mapNotNull { f ->
            val id = f.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            DriveFileMeta(id, f.optString("size").toLongOrNull(), f.optString("md5Checksum").ifEmpty { null }, f.optBoolean("trashed"))
        }
    }

    override suspend fun remove(fileId: String) = delete(mediaUrl(fileId))

    override suspend fun cancel(session: String) = cancelSession(session)

    override fun urlOf(fileId: String): String = mediaUrl(fileId)

    /** For the player: adds a fresh token to marked requests for this Drive's files, and asks once more with a new one on 401. */
    fun playbackAuth(): Interceptor = Interceptor { chain ->
        val marked = chain.request()
        if (marked.header(MARKER) == null) return@Interceptor chain.proceed(marked)
        val request = marked.newBuilder().removeHeader(MARKER).build()
        if (!owns(request.url.toString())) return@Interceptor chain.proceed(request)
        val token = runBlocking { tokens.bearer() }
        val first = chain.proceed(request.newBuilder().header("Authorization", token).build())
        if (first.code != 401) return@Interceptor first
        first.close()
        chain.proceed(request.newBuilder().header("Authorization", runBlocking { tokens.bearer(refused = token) }).build())
    }

    companion object {
        /** 8 MiB pieces: a multiple of 256 KiB, as Google asks; small enough that a drop repeats little. */
        const val CHUNK = 8 * 1024 * 1024
        /** The header that marks the player's requests for a recording in Drive ([authHeaders]); never sent on. */
        const val MARKER = "X-Tiviate-Drive-Recording"
        /** The folder's name in the viewer's Drive ("Sedate TV recordings"; the app's own name in other builds). Never translated. */
        val FOLDER_NAME: String get() = "$APP_NAME recordings"
        private const val FOLDER_TYPE = "application/vnd.google-apps.folder"
        /** The app property on every folder and file this app makes: what delete looks for. */
        private const val MARK = "tiviate"
        private const val MARK_FOLDER = "recordings"
        private const val MARK_FILE = "recording"
        /** Sedate TV (dvr-storage): the app property holding an upload's own mark ([DriveUpload.token]). */
        private const val UPLOAD_MARK = "tiviate_upload"
        private const val MAX_PAGES = 20
        private const val MAX_FAILURES = 6
        private const val BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 60_000L
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val BINARY = "application/octet-stream".toMediaType()

        /** The very file being sent, and where to: a kept session or result belongs to this, and only this. */
        internal fun uploadKey(file: File, parent: String) = "${file.absolutePath}|${file.length()}|${file.lastModified()}|$parent"

        fun mime(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "ts", "m2ts" -> "video/mp2t"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            else -> "application/octet-stream"
        }

        /** "2026-11-10T08:00:00.000Z" as a time; null when it isn't one. */
        internal fun rfc3339(text: String): Long? = runCatching {
            if (text.isEmpty()) return null
            val clean = text.replace(Regex("""\.\d+"""), "").replace("Z", "+0000").replace(Regex("""([+-]\d\d):(\d\d)$"""), "$1$2")
            java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).parse(clean)?.time
        }.getOrNull()
    }
}
