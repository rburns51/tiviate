package app.tiviate.data.record

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.yield

/**
 * Sedate TV (dvr-storage): an in-memory Google Drive for [LiveUploader] tests, on a virtual clock. It keeps what each
 * upload session received and makes the file when told the total, like Google; hooks make it drop, stall, throttle,
 * refuse, lie about offsets, forget sessions and corrupt files. Nothing here talks to Google.
 */
class ScriptedDrive(val clock: VClock, val account: String = "A") : LiveDrive {
    class F(val id: String, val name: String, val folder: String, val token: String, val bytes: ByteArray, var trashed: Boolean = false, var md5: String? = md5(bytes))
    class S(val id: String, val folder: String, val name: String, val token: String, val total: Long?) {
        val received = ByteArrayOutputStream()
        var done: String? = null
    }

    /** What a hook may make of a piece. */
    sealed interface Fault {
        data class Fail(val e: DriveException) : Fault
        /** The connection goes after [keep] bytes arrived (Google keeps them); the sender sees a network error. */
        data class Drop(val keep: Long) : Fault
        /** Takes the piece but says it has only [next] bytes. */
        data class ShortRange(val next: Long) : Fault
        /** Takes the piece but answers 308 with no Range (Google has nothing). */
        data object NoRange : Fault
        /** Takes the piece and claims [extra] bytes more than it was sent. */
        data class Beyond(val extra: Long) : Fault
        /** Applies the piece (even the last), then the answer is lost. */
        data object LoseAnswer : Fault
        /** The app dies mid-piece, after [keep] bytes arrived. */
        data class Kill(val keep: Long) : Fault
    }

    class Killed : RuntimeException("killed")

    data class SendCall(val n: Int, val session: String, val offset: Long, val length: Long, val total: Long?)

    val files = LinkedHashMap<String, F>()
    val sessions = LinkedHashMap<String, S>()
    val folders = LinkedHashMap<String, Boolean>() // id -> trashed
    private var ids = 0
    private var cachedFolder: String? = null

    /** Every call that reached "Google", with the virtual time it was made. */
    val calls = ArrayList<Pair<Long, String>>()
    val sends = ArrayList<SendCall>()
    /** Pieces as they were read from the box: the largest one read at once. */
    var largestRead = 0
    var inFlight = 0
    var mostInFlight = 0
    val cancelled = ArrayList<String>()

    /** Bytes per second Google takes (0 = instant): sending advances the clock. */
    var uplink = 0L
    var full = false
    var revoked = false
    /** Every call fails with this while set (a dead network, Google down). */
    var down: DriveException? = null
    /** Pieces whose total is "*" are refused (400). */
    var refuseUnknownTotal = false
    /** Files made from now on get a wrong MD5 (this many times). */
    var corrupt = 0
    /** Drive reports every file this many bytes bigger than it is. */
    var sizeOff = 0L
    /** The MD5 shows up only after this many looks. */
    var md5Late = 0
    var onSend: ((SendCall) -> Fault?)? = null
    var onAsk: ((Int) -> Fault?)? = null
    private var asks = 0

    private fun hit(what: String) {
        calls += clock.t to what
        down?.let { throw it }
        if (revoked) throw DriveException(DriveProblem.REVOKED, "invalid_grant")
    }

    fun live(): List<F> = files.values.filter { !it.trashed && folders[it.folder] == false }
    fun attemptsBetween(from: Long, to: Long) = calls.count { it.first in from until to }

    override suspend fun folderId(): String {
        hit("folder")
        cachedFolder?.takeIf { folders[it] == false }?.let { return it }
        val found = folders.entries.firstOrNull { !it.value }?.key ?: "folder${++ids}".also { folders[it] = false }
        cachedFolder = found
        return found
    }

    override fun forgetFolder() { cachedFolder = null }

    override suspend fun start(folder: String, name: String, token: String, total: Long?): String {
        hit("start")
        if (folders[folder] != false) throw DriveException(DriveProblem.NOT_FOUND, "HTTP 404")
        if (full) throw DriveException(DriveProblem.FULL, "HTTP 403 storageQuotaExceeded")
        val s = S("s${++ids}", folder, name, token, total)
        sessions[s.id] = s
        return s.id
    }

    override suspend fun send(session: String, slice: FileSlice, total: Long?): LiveAnswer {
        hit("send")
        val call = SendCall(sends.size + 1, session, slice.offset, slice.length, total)
        sends += call
        inFlight++
        mostInFlight = maxOf(mostInFlight, inFlight)
        try {
            yield() // another upload may try to send meanwhile
            val s = sessions[session] ?: return LiveAnswer.Gone
            s.done?.let { return LiveAnswer.Done(it) }
            if (full) throw DriveException(DriveProblem.FULL, "HTTP 403 storageQuotaExceeded")
            if (total == null && refuseUnknownTotal) throw DriveException(DriveProblem.REFUSED, "HTTP 400")
            require(slice.length % LiveUploader.STEP == 0L || total != null) { "a piece of unknown total is a multiple of 256 KiB" }
            if (total != null) require(slice.offset + slice.length == total || slice.length % LiveUploader.STEP == 0L) { "only the last piece may be short" }
            val bytes = ByteArrayOutputStream()
            slice.copyTo { b, n -> largestRead = maxOf(largestRead, n); bytes.write(b, 0, n) }
            val data = bytes.toByteArray()
            if (uplink > 0) clock.t += data.size * 1000L / uplink
            // Sent from somewhere other than where Google is: it says where it is.
            if (slice.offset != s.received.size().toLong()) return LiveAnswer.Has(s.received.size().toLong())
            when (val f = onSend?.invoke(call)) {
                is Fault.Fail -> throw f.e
                is Fault.Drop -> { s.received.write(data, 0, f.keep.toInt()); throw DriveException(DriveProblem.NETWORK, "connection reset") }
                is Fault.Kill -> { s.received.write(data, 0, f.keep.toInt()); throw Killed() }
                is Fault.ShortRange -> { s.received.write(data, 0, (f.next - slice.offset).toInt()); return LiveAnswer.Has(f.next) }
                Fault.NoRange -> { s.received.reset(); return LiveAnswer.Has(0) }
                is Fault.Beyond -> { s.received.write(data); return LiveAnswer.Has(s.received.size() + f.extra) }
                Fault.LoseAnswer -> { s.received.write(data); finishIfWhole(s, total); throw DriveException(DriveProblem.NETWORK, "answer lost") }
                null -> {}
            }
            s.received.write(data)
            return finishIfWhole(s, total) ?: LiveAnswer.Has(s.received.size().toLong())
        } finally {
            inFlight--
        }
    }

    private fun finishIfWhole(s: S, total: Long?): LiveAnswer? {
        val end = total ?: s.total ?: return null
        if (s.received.size().toLong() != end) return null
        val bytes = s.received.toByteArray()
        val f = F("file${++ids}", s.name, s.folder, s.token, bytes)
        if (corrupt > 0) { corrupt--; f.md5 = "0".repeat(32) }
        files[f.id] = f
        s.done = f.id
        return LiveAnswer.Done(f.id)
    }

    override suspend fun ask(session: String, total: Long?): LiveAnswer {
        hit("ask")
        when (val f = onAsk?.invoke(++asks)) { is Fault.Fail -> throw f.e; else -> {} }
        val s = sessions[session] ?: return LiveAnswer.Gone
        s.done?.let { return LiveAnswer.Done(it) }
        return finishIfWhole(s, total) ?: LiveAnswer.Has(s.received.size().toLong())
    }

    override suspend fun meta(fileId: String): DriveFileMeta? {
        hit("meta")
        val f = files[fileId] ?: return null
        val md5 = if (md5Late > 0) { md5Late--; null } else f.md5
        return DriveFileMeta(f.id, f.bytes.size.toLong() + sizeOff, md5, f.trashed || folders[f.folder] != false)
    }

    override suspend fun byToken(token: String): List<DriveFileMeta> {
        hit("byToken")
        return files.values.filter { it.token == token && !it.trashed && folders[it.folder] == false }.map { DriveFileMeta(it.id, it.bytes.size.toLong(), it.md5, false) }
    }

    override suspend fun remove(fileId: String) {
        hit("remove")
        files[fileId]?.trashed = true
    }

    override suspend fun cancel(session: String) {
        hit("cancel")
        cancelled += session
        sessions.remove(session)
    }

    override fun urlOf(fileId: String) = "https://drive.test/$account/$fileId"

    /** The viewer deletes the recordings folder in Drive (its files go with it). */
    fun trashFolder() { folders.keys.toList().forEach { folders[it] = true } }

    /** Google forgets every session (a week went by). */
    fun loseSessions() = sessions.clear()

    companion object {
        fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }
    }
}

/** A virtual clock: sleeping moves time on at once. [wall] may be moved by hand (the box's clock changed). */
class VClock : LiveClock {
    var t = 0L
    var wallShift = 0L
    val sleeps = ArrayList<Long>()
    override fun now() = 1_766_000_000_000L + t + wallShift
    override suspend fun sleep(ms: Long) { sleeps += ms; t += ms; yield() }
    override fun random() = 0.5
}

/** A recording being made at [rate] bytes per second until [endMs] (virtual time), into [file]. */
class GrowingRecording(val file: File, private val clock: VClock, val rate: Long, var endMs: Long) {
    var state = LiveHost.Rec.RECORDING
    /** Bytes the recorder wrote so far, by position, so any copy can be checked. */
    fun byteAt(i: Long) = ((i * 31 + i / 7) % 251).toByte()

    fun grow() {
        if (state != LiveHost.Rec.RECORDING) return
        val upTo = rate * minOf(clock.t, endMs) / 1000
        val have = file.length()
        if (upTo > have) file.appendBytes(ByteArray((upTo - have).toInt()) { byteAt(have + it) })
        if (clock.t >= endMs) state = if (file.length() > 0) LiveHost.Rec.ENDED else LiveHost.Rec.EMPTY
    }
}

/** The box for [LiveUploader] tests. */
class FakeHost(val rec: GrowingRecording) : LiveHost {
    var wanted = true
    var account: String? = "A"
    var playing = false
    var gone = false
    var movedTo: String? = null
    /** The box file as it was just before it was removed. */
    var finalBytes: ByteArray? = null
    var stopAt: Long = Long.MAX_VALUE
    var idles = 0
    var onIdle: (() -> Unit)? = null
    override suspend fun recording(): LiveHost.Rec { rec.grow(); return if (gone) LiveHost.Rec.GONE else rec.state }
    override suspend fun file(): File? = rec.file.takeIf { it.exists() }
    override suspend fun wanted() = wanted
    override suspend fun account() = account
    override fun playing() = playing
    override suspend fun moveToDrive(url: String, bytes: Long): Boolean {
        if (playing || rec.file.length() != bytes) return false
        movedTo = url
        finalBytes = rec.file.readBytes()
        return rec.file.delete()
    }
    override fun stopped() = false
    override suspend fun idle() { idles++; onIdle?.invoke() }
}

/** The saved state, as the book keeps it (a copy each time, as if read back from the file). */
class MemoryStore : LiveStore {
    var saved: DriveUpload? = null
    var writes = 0
    override fun load() = saved
    override fun save(u: DriveUpload?) { saved = u; writes++ }
}
