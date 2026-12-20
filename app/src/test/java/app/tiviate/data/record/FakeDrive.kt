package app.tiviate.data.record

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject

/**
 * (From the overnight branch feat/recordings-google-drive.) A small stand-in for Google's sign-in and Drive, for tests, in memory: the device flow and token refresh, folder
 * and file listing, resumable uploads in pieces, media with Range, and the bin. Like Drive with drive.file, files the
 * app did not make ([FakeFile.byApp] false) are hidden from it. Switches make it misbehave the way Google and networks do.
 * Every token here is made up for the test.
 */
class FakeDrive(private val refresh: String = "refresh-test-only") {
    val server = MockWebServer()

    class FakeFile(
        val id: String, val name: String, val parents: List<String>, val mime: String, val appProperties: Map<String, String>,
        @Volatile var bytes: ByteArray = ByteArray(0), @Volatile var trashed: Boolean = false, val byApp: Boolean = true, val created: Long = System.nanoTime(),
    )

    private class Session(val meta: JSONObject, val total: Long?) {
        val received = Buffer()
        @Volatile var done: FakeFile? = null
    }

    val files = ConcurrentHashMap<String, FakeFile>()
    private val sessions = ConcurrentHashMap<String, Session>()
    private val ids = AtomicInteger()
    private val tokensGiven = AtomicInteger()

    /** Access tokens Google accepts now. */
    val valid: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Every request as "METHOD /path?query" (session ids left in), in order. */
    val log = CopyOnWriteArrayList<String>()
    /** The Authorization header of every Drive request (not the sign-in's). */
    val bearers = CopyOnWriteArrayList<String?>()
    /** The Range header of every media GET. */
    val ranges = CopyOnWriteArrayList<String?>()
    /** Where each piece of an upload started, in order. */
    val pieceStarts = CopyOnWriteArrayList<Long>()
    /** How often an upload asked how much Google has (a Content-Range of "bytes *" and the total). */
    val statusAsks = AtomicInteger()
    /** The scope the device sign-in asked for. */
    @Volatile var scopeAsked: String? = null

    /** How long a new token lasts, in seconds. */
    @Volatile var tokenLife = 3600
    /** The viewer took the app's access back: refreshing answers invalid_grant. */
    @Volatile var revoked = false
    /** The Drive is full: uploads answer 403 storageQuotaExceeded. */
    @Volatile var full = false
    /** The Drive API is off for the viewer's key: every Drive call answers 403 accessNotConfigured. */
    @Volatile var apiOff = false
    /** The next this many piece uploads lose their connection after half the piece arrived (Google keeps what it got, in 256 KiB steps). */
    val dropPieces = AtomicInteger()
    /** The next this many requests of any kind answer 503 (busy). */
    val busy = AtomicInteger()
    /** Files per page of a listing. */
    @Volatile var pageSize = 100
    /** Sedate TV (dvr-storage): the next this many requests answer 429 with Retry-After: [retryAfter] seconds. */
    val throttle = AtomicInteger()
    @Volatile var retryAfter = 7
    /** The next this many requests get a hotel-style sign-in page instead (a 302 to it). */
    val captive = AtomicInteger()
    /** The next this many piece uploads take the piece and then never answer. */
    val stall = AtomicInteger()
    /** Called with each request before it is answered (on the server's thread). */
    @Volatile var onRequest: ((RecordedRequest) -> Unit)? = null
    /** The device sign-in also answers with the address that has the code in it (verification_url_complete). */
    @Volatile var completeUrl = false
    /** Polls of the device sign-in before the viewer agrees. */
    @Volatile var pollsBeforeYes = 1
    private val polls = AtomicInteger()

    fun start(): FakeDrive {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
        return this
    }

    fun shutdown() = server.shutdown()

    /** Google forgot every upload session (a week went by): asking about one answers 404. */
    fun loseSessions() = sessions.clear()

    /** Upload sessions Google holds now. */
    val openSessions: Int get() = sessions.size

    val api: String get() = server.url("/").toString().trimEnd('/')

    /** Every token given so far stops working (an hour went by). */
    fun expireAll() = valid.clear()

    /** A file Drive has that this app did not make (another app's, or the viewer's own). */
    fun foreign(name: String, parent: String = "root"): FakeFile =
        FakeFile("foreign${ids.incrementAndGet()}", name, listOf(parent), "video/mp2t", emptyMap(), ByteArray(10), byApp = false).also { files[it.id] = it }

    fun folder(): FakeFile? = files.values.firstOrNull { it.mime == FOLDER && it.appProperties["tiviate"] == "recordings" && !it.trashed }

    /** The recordings in the app's folder, not in the bin. */
    fun recordings(): List<FakeFile> = folder()?.let { f -> files.values.filter { f.id in it.parents && !it.trashed } }.orEmpty()

    private fun json(code: Int, o: Any) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(o.toString())

    private fun error(code: Int, reason: String) =
        json(code, JSONObject().put("error", JSONObject().put("code", code).put("errors", JSONArray().put(JSONObject().put("reason", reason)))))

    private fun form(body: String): Map<String, String> = body.split('&').filter { it.contains('=') }
        .associate { java.net.URLDecoder.decode(it.substringBefore('='), "UTF-8") to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    private fun answer(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        log += "${request.method} ${url.encodedPath}" + (url.encodedQuery?.let { "?$it" } ?: "")
        val path = url.encodedPath
        onRequest?.invoke(request)
        if (path == "/device/code") {
            scopeAsked = form(request.body.readUtf8())["scope"]
            return json(200, JSONObject().put("device_code", "device-test-only").put("user_code", "TEST-CODE").put("verification_url", server.url("/device").toString())
                .put("interval", 1).put("expires_in", 600).apply { if (completeUrl) put("verification_url_complete", server.url("/device?user_code=TEST-CODE").toString()) })
        }
        if (path == "/token") return token(form(request.body.readUtf8()))
        if (busy.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) return error(503, "backendError")
        if (throttle.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) return error(429, "rateLimitExceeded").setHeader("Retry-After", retryAfter.toString())
        if (captive.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) return MockResponse().setResponseCode(302).setHeader("Location", "http://portal.invalid/login").setBody("<html>Sign in</html>")
        if (!path.startsWith("/upload/drive/v3/files") || request.method == "POST") {
            bearers += request.getHeader("Authorization")
            val token = request.getHeader("Authorization")?.removePrefix("Bearer ")
            if (token == null || token !in valid) return error(401, "authError")
            if (apiOff) return error(403, "accessNotConfigured")
        }
        return when {
            path == "/upload/drive/v3/files" && request.method == "POST" -> startUpload(request)
            path == "/upload/drive/v3/files" && request.method == "PUT" -> piece(request)
            path == "/upload/drive/v3/files" && request.method == "DELETE" -> { sessions.remove(url.queryParameter("upload_id")); MockResponse().setResponseCode(499) }
            path == "/drive/v3/files" && request.method == "GET" -> list(url.queryParameter("q").orEmpty(), url.queryParameter("pageToken"))
            path == "/drive/v3/files" && request.method == "POST" -> create(JSONObject(request.body.readUtf8()))
            path.startsWith("/drive/v3/files/") -> one(path.removePrefix("/drive/v3/files/"), request)
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun token(f: Map<String, String>): MockResponse = when (f["grant_type"]) {
        "refresh_token" -> if (revoked || f["refresh_token"] != refresh) json(400, JSONObject().put("error", "invalid_grant"))
            else {
                val t = "access-${tokensGiven.incrementAndGet()}"
                valid += t
                json(200, JSONObject().put("access_token", t).put("expires_in", tokenLife).put("token_type", "Bearer"))
            }
        "urn:ietf:params:oauth:grant-type:device_code" ->
            if (polls.incrementAndGet() <= pollsBeforeYes) json(428, JSONObject().put("error", "authorization_pending"))
            else json(200, JSONObject().put("refresh_token", refresh).put("access_token", "access-device").put("expires_in", tokenLife))
        else -> json(400, JSONObject().put("error", "unsupported_grant_type"))
    }

    private fun visible(id: String): FakeFile? = files[id]?.takeIf { it.byApp }

    private fun meta(f: FakeFile) = JSONObject().put("id", f.id).put("name", f.name).put("mimeType", f.mime).put("trashed", f.trashed)
        .put("modifiedTime", "2026-11-${10 + (f.created % 10)}T08:00:00.000Z").put("appProperties", JSONObject(f.appProperties))
        .apply { if (f.mime != FOLDER) { put("size", f.bytes.size.toString()); put("md5Checksum", ScriptedDrive.md5(f.bytes)) } }

    private fun list(q: String, page: String?): MockResponse {
        val all = files.values.filter { it.byApp && !it.trashed }.filter { f ->
            (!q.contains("' in parents") || q.substringAfter("'").substringBefore("'") in f.parents) &&
                (!q.contains("name='") || f.name == q.substringAfter("name='").substringBefore("'")) &&
                (!q.contains("mimeType='") || f.mime == q.substringAfter("mimeType='").substringBefore("'")) &&
                Regex("""appProperties has \{ key='([^']*)' and value='([^']*)' \}""").findAll(q).all { m -> f.appProperties[m.groupValues[1]] == m.groupValues[2] }
        }.sortedBy { it.created }
        val from = page?.toIntOrNull() ?: 0
        val slice = all.drop(from).take(pageSize)
        return json(200, JSONObject().put("files", JSONArray(slice.map { meta(it) }))
            .apply { if (from + pageSize < all.size) put("nextPageToken", (from + pageSize).toString()) })
    }

    private fun create(o: JSONObject): MockResponse {
        val f = FakeFile("folder${ids.incrementAndGet()}", o.getString("name"), listOf("root"), o.optString("mimeType"), props(o))
        files[f.id] = f
        return json(200, JSONObject().put("id", f.id))
    }

    private fun props(o: JSONObject): Map<String, String> = o.optJSONObject("appProperties")?.let { p -> p.keys().asSequence().associateWith { p.getString(it) } }.orEmpty()

    private fun one(id: String, request: RecordedRequest): MockResponse {
        val f = visible(id) ?: return error(404, "notFound")
        return when (request.method) {
            "GET" -> if (request.requestUrl!!.queryParameter("alt") == "media") media(f, request) else json(200, meta(f))
            "PATCH" -> {
                if (JSONObject(request.body.readUtf8()).optBoolean("trashed")) {
                    f.trashed = true
                    // A folder in the bin takes its files with it.
                    if (f.mime == FOLDER) files.values.filter { f.id in it.parents }.forEach { it.trashed = true }
                }
                json(200, JSONObject().put("id", f.id))
            }
            "DELETE" -> { files.remove(id); MockResponse().setResponseCode(204) }
            else -> MockResponse().setResponseCode(405)
        }
    }

    private fun media(f: FakeFile, request: RecordedRequest): MockResponse {
        val bytes = f.bytes
        val range = request.getHeader("Range")
        ranges += range
        val m = range?.let { Regex("""bytes=(\d+)-(\d*)""").find(it) } ?: return MockResponse().setHeader("Accept-Ranges", "bytes").setBody(Buffer().write(bytes))
        val from = m.groupValues[1].toInt()
        if (from >= bytes.size) return MockResponse().setResponseCode(416)
        val to = m.groupValues[2].toIntOrNull()?.coerceAtMost(bytes.size - 1) ?: (bytes.size - 1)
        return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $from-$to/${bytes.size}").setBody(Buffer().write(bytes, from, to - from + 1))
    }

    private fun startUpload(request: RecordedRequest): MockResponse {
        if (full) return error(403, "storageQuotaExceeded")
        val meta = JSONObject(request.body.readUtf8())
        // No length: a size not known yet (an upload while recording).
        val total = request.getHeader("X-Upload-Content-Length")?.toLongOrNull()
        val id = "s${ids.incrementAndGet()}"
        sessions[id] = Session(meta, total)
        return MockResponse().setResponseCode(200).setHeader("Location", server.url("/upload/drive/v3/files?uploadType=resumable&upload_id=$id"))
    }

    /** How much of a session Google has, as a 308's Range header (none when nothing yet). */
    private fun incomplete(s: Session) =
        MockResponse().setResponseCode(308).apply { if (s.received.size > 0) setHeader("Range", "bytes=0-${s.received.size - 1}") }

    private fun piece(request: RecordedRequest): MockResponse {
        val s = sessions[request.requestUrl!!.queryParameter("upload_id")] ?: return error(404, "notFound")
        s.done?.let { return json(200, JSONObject().put("id", it.id).put("size", it.bytes.size.toString())) }
        val range = request.getHeader("Content-Range").orEmpty()
        val body = request.body.readByteArray()
        if (range.startsWith("bytes */")) {
            statusAsks.incrementAndGet()
            // A total named only now, with every byte already there, completes the file.
            range.removePrefix("bytes */").toLongOrNull()?.let { t -> if (s.received.size == t) return complete(s) }
            return incomplete(s)
        }
        if (full) return error(403, "storageQuotaExceeded")
        val m = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""").find(range) ?: return error(400, "badContentRange")
        val from = m.groupValues[1].toLong()
        val named = m.groupValues[3].toLongOrNull()
        // Google's rule: every piece but the last is a whole number of 256 KiB.
        if ((named == null || from + body.size < named) && body.size % STEP != 0) return error(400, "badContentRange")
        pieceStarts += from
        // Sent from somewhere other than where Google is: it says where it is.
        if (from != s.received.size) return incomplete(s)
        if (dropPieces.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
            // Half arrived before the connection went: Google keeps what it got, in whole 256 KiB steps.
            val kept = (body.size / 2) / STEP * STEP
            s.received.write(body, 0, kept)
            return MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
        }
        if (stall.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) { s.received.write(body); return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        s.received.write(body)
        val total = named ?: s.total
        if (total == null || s.received.size < total) return incomplete(s)
        return complete(s)
    }

    private fun complete(s: Session): MockResponse {
        val f = FakeFile("file${ids.incrementAndGet()}", s.meta.getString("name"), JSONArray(s.meta.optJSONArray("parents")?.toString() ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } },
            s.meta.optString("mimeType"), props(s.meta), s.received.readByteArray())
        files[f.id] = f
        s.done = f
        return json(200, JSONObject().put("id", f.id).put("size", f.bytes.size.toString()).put("md5Checksum", ScriptedDrive.md5(f.bytes)))
    }

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        const val STEP = 256 * 1024
    }
}
