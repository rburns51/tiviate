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
                    .put("session", u.session).put("sent", u.sent).put("total", u.total),
            )
        }
        runCatching {
            file.parentFile?.mkdirs()
            // Written beside it, then put in its place: a kill mid-write leaves the last whole state.
            val next = File(file.path + ".new")
            next.writeText(o.toString())
            if (!next.renameTo(file)) { file.delete(); next.renameTo(file) }
        }
    }
}
