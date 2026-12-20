package app.tiviate.data.record

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * How one recording's upload to Google Drive stands. [state] is one of the constants below; [reason] says why it waits
 * or failed (in the viewer's words); [url] is the Drive file once it is there. [fileKey] and [session] belong to the
 * upload under way ([UploadMemory]); [sent] of [total] bytes are confirmed by Google.
 */
data class DriveUpload(
    val state: String,
    val reason: String? = null,
    val url: String? = null,
    val fileKey: String? = null,
    val session: String? = null,
    val sent: Long = 0,
    val total: Long = 0,
    // Sedate TV (dvr-storage): the upload while recording ([LiveUploader]). Every field survives a kill, a reboot, a power cut.
    /** The sign-in this upload belongs to ([DriveRecordings.accountOf]): a session is never carried to another account. */
    val account: String? = null,
    /** A random mark put on the Drive file (an app property), so a file from a lost answer is found again, never doubled. */
    val token: String? = null,
    /** The Drive folder it goes to, and the Drive file once Google has all of it. */
    val folder: String? = null,
    val fileId: String? = null,
    /** The box file's final size, once the recording ended (null while it records). */
    val finalTotal: Long? = null,
    /** Google refused a piece of unknown total: this one uploads after the recording ends instead. */
    val knownLengthOnly: Boolean = false,
    /** Why it is on this box only ([DriveProblem] name), when [state] is [FAILED]. */
    val problem: String? = null,
    /** The MD5 that both copies were seen to have: set once Drive's copy is confirmed. */
    val md5: String? = null,
    /** Times Drive's copy did not match and was thrown away (once is retried, twice is reported). */
    val mismatches: Int = 0,
    /** Failed tries in a row that may pass (network, busy): each run tries fewer times as it grows. */
    val failures: Int = 0,
    /** When it last tried (wall clock), for the daily retry. */
    val lastTryMs: Long = 0,
) {
    companion object {
        /** Queued, or waiting to try again (no network, Google busy): [reason] says why when it is known. */
        const val WAITING = "waiting"
        const val UPLOADING = "uploading"
        /** In Drive, and the device's own file kept ("Keep a copy on this device"). */
        const val UPLOADED = "uploaded"
        /** In Drive only: the device's file was removed once Google confirmed the whole file. It plays from Drive. */
        const val MOVED = "moved"
        /** Stopped for a reason trying again won't fix (Drive full, signed out): [reason] says it; "Try again" restarts it. */
        const val FAILED = "failed"
        /** Sedate TV (dvr-storage): Google has the whole file; its size and MD5 are being compared with the box's. */
        const val VERIFYING = "verifying"
        /** A deleted recording's Drive leftovers (a session or a half-checked file) still to clean up; kept under -id. */
        const val DISCARD = "discard"
    }
}

/**
 * Every recording's upload state, kept in a small file in the app's no-backup folder, so an upload carries on where it
 * was after the app closes, the box restarts or the network comes back. Upload sessions are written here only while
 * they are in use; no token is ever written here.
 */
class DriveUploadBook(private val file: File) {
    private val _all = MutableStateFlow(load())
    val all: StateFlow<Map<Long, DriveUpload>> = _all

    fun get(id: Long): DriveUpload? = _all.value[id]

    /** Changes [id]'s entry ([change] gets null when there is none; returning null removes it). [save]: also to the file. */
    @Synchronized
    fun update(id: Long, save: Boolean = true, change: (DriveUpload?) -> DriveUpload?) {
        val now = _all.value
        val next = change(now[id])
        if (next == now[id]) return
        val all = if (next == null) now - id else now + (id to next)
        _all.value = all
        if (save) write(all)
    }

    fun remove(id: Long) = update(id) { null }

    /** [id]'s session and result for [UploadMemory]: a kept one counts only for the same file ([DriveUpload.fileKey]). */
    fun memory(id: Long): UploadMemory = object : UploadMemory {
        override fun session(key: String) = get(id)?.takeIf { it.fileKey == key }?.session
        override fun keepSession(key: String, session: String?) =
            update(id) { it?.copy(fileKey = key, session = session) ?: DriveUpload(DriveUpload.UPLOADING, fileKey = key, session = session) }
        override fun finished(key: String) = get(id)?.takeIf { it.fileKey == key }?.url
        override fun keepFinished(key: String, url: String) = update(id) { (it ?: DriveUpload(DriveUpload.UPLOADING)).copy(fileKey = key, url = url, session = null) }
        override fun confirmed(sent: Long, total: Long) = update(id) { it?.copy(sent = sent, total = total) }
    }

    private fun load(): Map<Long, DriveUpload> = runCatching {
        if (!file.isFile) return emptyMap()
        val o = JSONObject(file.readText())
        o.keys().asSequence().mapNotNull { k ->
            val id = k.toLongOrNull() ?: return@mapNotNull null
            val e = o.optJSONObject(k) ?: return@mapNotNull null
            id to DriveUpload(
                e.optString("state", DriveUpload.WAITING), e.str("reason"), e.str("url"), e.str("fileKey"), e.str("session"),
                e.optLong("sent"), e.optLong("total"),
                e.str("account"), e.str("token"), e.str("folder"), e.str("fileId"),
                if (e.has("finalTotal")) e.optLong("finalTotal") else null, e.optBoolean("knownLengthOnly"),
                e.str("problem"), e.str("md5"), e.optInt("mismatches"), e.optInt("failures"), e.optLong("lastTryMs"),
            )
        }.toMap()
    }.getOrDefault(emptyMap()) // a file cut off by a kill mid-write: the uploads start again from their recordings' rows

    private fun JSONObject.str(key: String): String? = optString(key, "").ifEmpty { null }

    private fun write(all: Map<Long, DriveUpload>) {
        val o = JSONObject()
        all.forEach { (id, u) ->
            o.put(
                id.toString(),
                JSONObject().put("state", u.state).put("reason", u.reason).put("url", u.url).put("fileKey", u.fileKey)
                    .put("session", u.session).put("sent", u.sent).put("total", u.total)
                    .put("account", u.account).put("token", u.token).put("folder", u.folder).put("fileId", u.fileId)
                    .apply { u.finalTotal?.let { put("finalTotal", it) } }.put("knownLengthOnly", u.knownLengthOnly)
                    .put("problem", u.problem).put("md5", u.md5).put("mismatches", u.mismatches).put("failures", u.failures)
                    .put("lastTryMs", u.lastTryMs),
            )
        }
        runCatching {
            file.parentFile?.mkdirs()
            // Written beside it, then put in its place: a kill mid-write leaves the last whole state.
            val next = File(file.path + ".new")
            // Sedate TV (dvr-storage): on the disk itself before the rename, so a power cut keeps a whole file.
            java.io.FileOutputStream(next).use { out -> out.write(o.toString().toByteArray()); out.fd.sync() }
            if (!next.renameTo(file)) { file.delete(); next.renameTo(file) }
        }
    }
}
