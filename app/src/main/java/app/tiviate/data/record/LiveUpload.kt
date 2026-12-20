package app.tiviate.data.record

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// Sedate TV (dvr-storage): a recording uploads to Google Drive WHILE it records, a little behind the live edge, so that
// when the programme ends only the tail is left. Pure Kotlin (no Android), so every case below is a plain JVM test.

/** Google's answer to a piece, or to "how much do you have". */
sealed interface LiveAnswer {
    /** Google holds the first [next] bytes (its Range header; none means none, so 0). */
    data class Has(val next: Long) : LiveAnswer
    /** The upload is complete: Google made the file [fileId]. */
    data class Done(val fileId: String) : LiveAnswer
    /** The session is unknown or expired (404, 410): a new one is started from the box file. */
    data object Gone : LiveAnswer
}

/** A Drive file as the upload checks it: [md5] is Google's md5Checksum (null until Google has worked it out). */
data class DriveFileMeta(val id: String, val size: Long?, val md5: String?, val trashed: Boolean)

/**
 * [length] bytes of [file] from [offset], read through one small buffer as they are sent: memory stays at [BUFFER]
 * however large a piece is.
 */
class FileSlice(val file: File, val offset: Long, val length: Long) {
    fun copyTo(sink: (ByteArray, Int) -> Unit) {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val buffer = ByteArray(BUFFER)
            var left = length
            while (left > 0) {
                val n = raf.read(buffer, 0, minOf(BUFFER.toLong(), left).toInt())
                if (n < 0) throw LocalFileGone()
                sink(buffer, n)
                left -= n
            }
        }
    }

    companion object {
        const val BUFFER = 64 * 1024
    }
}

/** What the upload needs from Google Drive ([DriveFolder] in the app, a scripted fake in tests). Failures are [DriveException]s. */
interface LiveDrive {
    /** The recordings folder's id: found by its app property (a renamed folder still counts), or made. */
    suspend fun folderId(): String
    /** The folder may be gone (deleted in Drive): found or made again next time. */
    fun forgetFolder()
    /** A new resumable session for a file named [name] marked with [token]; [total] when the size is known already. */
    suspend fun start(folder: String, name: String, token: String, total: Long?): String
    /** Sends [slice]; [total] null means "not known yet" (Content-Range "bytes a-b/" then a star). */
    suspend fun send(session: String, slice: FileSlice, total: Long?): LiveAnswer
    /** Asks how much Google has (an empty PUT whose Content-Range is "bytes", a star, then the total or a second star). */
    suspend fun ask(session: String, total: Long?): LiveAnswer
    /** The file's size and MD5 as Drive has them; null when it is not there. */
    suspend fun meta(fileId: String): DriveFileMeta?
    /** Every file this app made with [token] (not in the bin). */
    suspend fun byToken(token: String): List<DriveFileMeta>
    /** To the Drive bin. */
    suspend fun remove(fileId: String)
    /** Ends a half-made upload (Google then keeps nothing of it). */
    suspend fun cancel(session: String)
    /** What the player opens for [fileId]. */
    fun urlOf(fileId: String): String
}

/** What the upload needs from the box: the recording, the setting, the sign-in and the player. */
interface LiveHost {
    enum class Rec {
        /** Still recording (or about to): the file grows. */
        RECORDING,
        /** Finished with something saved (done, stopped, or failed part-way: what was saved is a recording). */
        ENDED,
        /** Finished with nothing saved. */
        EMPTY,
        /** The recording was deleted. */
        GONE,
    }

    suspend fun recording(): Rec
    /** The recording's file on the box (null before the first bytes are saved). */
    suspend fun file(): File?
    /** "Where recordings are kept" is Google Drive. */
    suspend fun wanted(): Boolean
    /** The sign-in now as [DriveRecordings.accountOf]; null when signed out. */
    suspend fun account(): String?
    /** It is being played from the box now. */
    fun playing(): Boolean
    /** Points the recording at [url] and removes the box file, only if that file is still exactly [bytes] long and not playing. */
    suspend fun moveToDrive(url: String, bytes: Long): Boolean
    /** The system wants the work to stop now (it carries on later from the saved state). */
    fun stopped(): Boolean = false
    fun progress(sent: Long, of: Long) {}
    /** Called while it waits for more of the recording: the box's free space check goes here. */
    suspend fun idle() {}
}

/** Where the state is kept: [DriveUploadBook] (a small file) in the app; memory in tests. */
interface LiveStore {
    fun load(): DriveUpload?
    fun save(u: DriveUpload?)
}

interface LiveClock {
    /** Wall clock, only for the daily retry: it may jump. */
    fun now(): Long
    suspend fun sleep(ms: Long)
    /** 0 to 1, for jitter. */
    fun random(): Double = Math.random()
}

/** How a run ended. */
sealed interface LiveOutcome {
    /** Confirmed in Drive and the box copy removed: the recording plays from [url]. */
    data class Moved(val url: String) : LiveOutcome
    /** Confirmed in Drive; the box copy stays for now (it is being played), and goes when playback ends. */
    data class Confirmed(val url: String) : LiveOutcome
    /** On this box only, for [problem]; tried again after a deletion in Drive, a sign-in, or a day. */
    data class BoxOnly(val problem: DriveProblem) : LiveOutcome
    /** Not uploading (deleted, empty, or This box only chosen): nothing of it is left in Drive. */
    data object Dropped : LiveOutcome
    /** Google or the network keeps failing: try again later ([retryDelayMs]); everything is kept. */
    data class Later(val problem: DriveProblem) : LiveOutcome
    /** The sign-in changed: start again with the new one (the old session is never used again). */
    data object AccountChanged : LiveOutcome
}

/** The system stopped the work; the state is saved and it carries on later. */
class LiveStopped : Exception("stopped")

/**
 * One recording's upload, as an explicit state machine whose every state is saved ([DriveUpload.state]):
 *
 * - WAITING / UPLOADING: sending. While it records, only whole [chunk]s that are at least [lag] behind the file's end
 *   (an unknown total in Content-Range); once it ended, the rest with the real total. A drop, a restart or any doubt first asks
 *   Google how much it has and goes on from there. A session Google forgot starts again from the box file.
 * - VERIFYING: Google made the file; its size and md5Checksum are compared with the box file's.
 * - UPLOADED: both match. The box copy goes now, or when playback of it ends.
 * - MOVED: the box copy is gone; it plays from Drive.
 * - FAILED: on this box only, with [DriveUpload.problem].
 *
 * Invariants: the box copy is removed only after size and MD5 matched (checked again just before removal); a recording's
 * bytes on the box are never touched by an upload problem; every Drive file carries [DriveUpload.token], so before any
 * new session the ones from earlier tries are found and either used or binned (never two files for one recording);
 * one [FileSlice] buffer at a time; retries back off with jitter and a run gives up after a few ([Later]).
 */
class LiveUploader(
    private val drive: LiveDrive,
    private val host: LiveHost,
    private val store: LiveStore,
    private val clock: LiveClock,
    private val gate: Semaphore = uplink,
    private val chunk: Long = CHUNK,
    private val lag: Long = LAG,
    private val pollMs: Long = POLL_MS,
) {
    private var s: DriveUpload = DriveUpload(DriveUpload.WAITING)
    /** Ask Google where it is before the next piece (after a start of the run, a drop, any doubt). */
    private var mustAsk = true
    /** Tries that failed in a way that may pass, in this run. */
    private var tries = 0
    /** Sessions started again in this run (a session Google keeps forgetting is a failure, not a loop). */
    private var restarts = 0
    private var md5Cache: Triple<Long, Long, String>? = null

    init {
        require(chunk > 0 && chunk % STEP == 0L) { "pieces are a multiple of 256 KiB" }
        require(lag >= MIN_LAG) { "stays far enough behind the end of a growing file" }
    }

    private fun save(next: DriveUpload) { s = next; store.save(next) }

    suspend fun run(): LiveOutcome {
        s = store.load() ?: DriveUpload(DriveUpload.WAITING)
        if (s.token == null) save(s.copy(token = UUID.randomUUID().toString()))
        // Asked to try again (a retry trigger, or Try again): from where it was.
        if (s.state == DriveUpload.FAILED) save(s.copy(state = DriveUpload.WAITING, problem = null))
        // Leftovers of an upload that was called off and could not be cleaned then: cleaned first, then a fresh start.
        if (s.state == DriveUpload.DISCARD) {
            try { discard(drive, s) } catch (e: DriveException) { return LiveOutcome.Later(e.problem) }
            save(DriveUpload(DriveUpload.WAITING, token = UUID.randomUUID().toString()))
        }
        // Confirmed by an older version (size only, no MD5 kept): checked properly before its box copy may go.
        if (s.state == DriveUpload.UPLOADED && s.md5 == null && s.fileId != null) save(s.copy(state = DriveUpload.VERIFYING))
        mustAsk = s.session != null
        while (true) {
            if (host.stopped()) throw LiveStopped()
            val rec = host.recording()
            if (rec == LiveHost.Rec.GONE) return drop()
            // Already in Drive: deciding to keep recordings here does not throw the Drive copy away.
            val confirmed = s.state == DriveUpload.UPLOADED || s.state == DriveUpload.MOVED
            if (!host.wanted()) return if (confirmed) LiveOutcome.Confirmed(s.url.orEmpty()) else drop()
            val account = host.account()
            // Confirmed copies stay where they are whatever happens to the sign-in (the box copy too, until it is back).
            if (confirmed && (account == null || s.account != account)) return LiveOutcome.Confirmed(s.url.orEmpty())
            if (account == null) {
                // Signed out: the session belongs to the old sign-in, which never comes back as the same one. Ended now.
                s.session?.let { runCatching { drive.cancel(it) } }
                return boxOnly(DriveProblem.SIGNED_OUT, clearSession = true)
            }
            if (s.account != account) {
                if (s.account != null) {
                    // Another sign-in (perhaps another Google account): the old session is ended and never written to again.
                    s.session?.let { runCatching { drive.cancel(it) } }
                    save(s.copy(account = account, folder = null, session = null, sent = 0, fileId = null, url = null, md5 = null, state = DriveUpload.WAITING, mismatches = 0))
                    return LiveOutcome.AccountChanged
                }
                save(s.copy(account = account))
            }
            if (s.state == DriveUpload.MOVED) return LiveOutcome.Moved(s.url.orEmpty())
            if (rec == LiveHost.Rec.EMPTY) return drop()
            try {
                val out = when (s.state) {
                    DriveUpload.UPLOADED -> settle(checkAgain = true)
                    DriveUpload.VERIFYING -> verify()
                    else -> step(rec)
                }
                if (out != null) return out
            } catch (e: DriveException) {
                handle(e)?.let { return it }
            } catch (e: LocalFileGone) {
                // The box file went mid-read: what the row says decides next time round.
                clock.sleep(pollMs)
            }
        }
    }

    /** One piece, one question, or one wait. Null: go round again. */
    private suspend fun step(rec: LiveHost.Rec): LiveOutcome? {
        val file = host.file()?.takeIf { it.isFile }
        if (file == null) {
            if (rec == LiveHost.Rec.RECORDING) { idle(); return null }
            // Ended, but its file can't be read now (a USB drive unplugged): nothing in Drive is thrown away for it.
            return boxOnly(DriveProblem.NOT_FOUND, clearSession = false)
        }
        val length = file.length()
        val total = if (rec == LiveHost.Rec.ENDED) length else null
        if (total != null && s.finalTotal != total) save(s.copy(finalTotal = total, total = total))
        // Google refused a piece of unknown total once: this one waits for the end.
        if (total == null && s.knownLengthOnly) { idle(); return null }
        val folder = s.folder ?: drive.folderId().also { save(s.copy(folder = it)) }
        var session = s.session
        if (session == null) {
            // Before a new session: a file from an earlier try (its answer lost) is used if it is this recording whole,
            // and binned otherwise. Never two files for one recording.
            for (f in drive.byToken(s.token!!)) {
                if (total != null && !f.trashed && f.size == total) {
                    save(s.copy(state = DriveUpload.VERIFYING, fileId = f.id, url = drive.urlOf(f.id), sent = total))
                    return null
                }
                drive.remove(f.id)
            }
            if (++restarts > MAX_RESTARTS) throw DriveException(DriveProblem.SERVER, "upload session lost")
            session = drive.start(folder, file.name, s.token!!, total)
            save(s.copy(session = session, sent = 0, state = DriveUpload.UPLOADING, lastTryMs = clock.now()))
            mustAsk = false
        }
        if (length < s.sent) {
            // The box file is shorter than what Google holds: those bytes are no longer the recording's. From scratch.
            return scratch(session)
        }
        if (mustAsk) {
            mustAsk = false
            return apply(session, drive.ask(session, total), sentUpTo = null, total = total, file = file)
        }
        val piece = if (total == null) {
            if (length - lag - s.sent < chunk) { idle(); return null }
            chunk
        } else {
            minOf(chunk, total - s.sent)
        }
        if (piece <= 0) return apply(session, drive.ask(session, total), sentUpTo = null, total = total, file = file)
        val answer = gate.withPermit {
            if (host.stopped()) throw LiveStopped()
            save(s.copy(state = DriveUpload.UPLOADING, lastTryMs = clock.now()))
            drive.send(session, FileSlice(file, s.sent, piece), total)
        }
        return apply(session, answer, sentUpTo = s.sent + piece, total = total, file = file)
    }

    /** What Google answered. [sentUpTo]: the end of the piece just sent (null for a question). */
    private suspend fun apply(session: String, a: LiveAnswer, sentUpTo: Long?, total: Long?, file: File): LiveOutcome? {
        when (a) {
            is LiveAnswer.Has -> {
                val most = sentUpTo ?: file.length()
                if (a.next > most) {
                    // Google claims bytes it was never sent: the session is not trusted.
                    return scratch(session)
                }
                val before = s.sent
                save(s.copy(sent = a.next, failures = if (a.next > before) 0 else s.failures))
                host.progress(a.next, file.length())
                if (a.next > before) tries = 0
                else if (sentUpTo != null) throw DriveException(DriveProblem.SERVER, "no progress")
            }
            is LiveAnswer.Done -> {
                if (total == null) {
                    // Google closed a file whose end it was never told: not this recording. Binned, from scratch.
                    runCatching { drive.remove(a.fileId) }
                    return scratch(session)
                }
                save(s.copy(state = DriveUpload.VERIFYING, fileId = a.fileId, url = drive.urlOf(a.fileId), session = null, sent = total, failures = 0))
            }
            LiveAnswer.Gone -> {
                // Expired (a week) or forgotten: a new session, from the box file's first byte.
                save(s.copy(session = null, sent = 0))
            }
        }
        return null
    }

    /** Google has the file: it counts only if its size and MD5 are the box file's. */
    private suspend fun verify(): LiveOutcome? {
        val id = s.fileId ?: run { save(s.copy(state = DriveUpload.WAITING)); return null }
        // The box file can't be read now (a USB drive unplugged): Drive's copy is kept and checked when it is back.
        val file = host.file()?.takeIf { it.isFile } ?: return boxOnly(DriveProblem.NOT_FOUND, clearSession = false)
        val meta = drive.meta(id)
        if (meta == null || meta.trashed) {
            // The file (or its folder) was deleted in Drive meanwhile: the folder is found or made again, and it goes up again.
            drive.forgetFolder()
            save(s.copy(state = DriveUpload.WAITING, folder = null, fileId = null, url = null, session = null, sent = 0))
            restarts++
            return null
        }
        val length = file.length()
        if (meta.size == length && meta.md5 == null) throw DriveException(DriveProblem.SERVER, "no checksum yet")
        val local = md5(file)
        if (meta.size == length && meta.md5.equals(local, ignoreCase = true)) {
            for (other in drive.byToken(s.token!!)) if (other.id != id && !other.trashed) drive.remove(other.id)
            save(s.copy(state = DriveUpload.UPLOADED, md5 = local, sent = length, total = length, finalTotal = length, failures = 0))
            return settle(checkAgain = false)
        }
        // Not the same bytes: Drive's copy goes, the box copy stays. Once more from scratch, then it says so.
        drive.remove(id)
        val m = s.mismatches + 1
        if (m >= MAX_MISMATCHES) {
            save(s.copy(fileId = null, url = null, session = null, sent = 0, mismatches = m))
            return boxOnly(DriveProblem.MISMATCH, clearSession = true)
        }
        save(s.copy(state = DriveUpload.WAITING, fileId = null, url = null, session = null, sent = 0, mismatches = m))
        return null
    }

    /** Confirmed: the box copy goes, unless it is being played (then when playback ends). */
    private suspend fun settle(checkAgain: Boolean): LiveOutcome? {
        val url = s.url ?: drive.urlOf(s.fileId!!)
        if (host.playing()) return LiveOutcome.Confirmed(url)
        if (checkAgain) {
            // Some time has passed: Drive's copy must still be there, whole, before the box's goes.
            val meta = drive.meta(s.fileId!!)
            if (meta == null || meta.trashed || meta.size != s.sent || !meta.md5.equals(s.md5, ignoreCase = true)) {
                drive.forgetFolder()
                save(s.copy(state = DriveUpload.WAITING, folder = null, fileId = null, url = null, md5 = null, session = null, sent = 0))
                return null
            }
        }
        if (!host.moveToDrive(url, s.sent)) return LiveOutcome.Confirmed(url)
        save(s.copy(state = DriveUpload.MOVED, url = url))
        return LiveOutcome.Moved(url)
    }

    private suspend fun handle(e: DriveException): LiveOutcome? = when (e.problem) {
        DriveProblem.NETWORK, DriveProblem.SERVER, DriveProblem.LIMIT, DriveProblem.DAILY_LIMIT -> backoff(e)
        DriveProblem.FULL, DriveProblem.REVOKED, DriveProblem.SIGNED_OUT, DriveProblem.KEY, DriveProblem.API_OFF ->
            boxOnly(e.problem, clearSession = false)
        DriveProblem.NOT_FOUND -> {
            // The folder went (deleted in Drive) under a new session: found or made again.
            drive.forgetFolder()
            save(s.copy(folder = null, session = null, sent = 0))
            backoff(e)
        }
        DriveProblem.REFUSED, DriveProblem.NOT_OURS ->
            if (!s.knownLengthOnly && s.finalTotal == null && e.problem == DriveProblem.REFUSED) {
                // Google would not take a piece of unknown total: this recording uploads after it ends instead.
                s.session?.let { runCatching { drive.cancel(it) } }
                save(s.copy(knownLengthOnly = true, session = null, sent = 0))
                null
            } else {
                boxOnly(DriveProblem.REFUSED, clearSession = false)
            }
        DriveProblem.MISMATCH -> boxOnly(DriveProblem.MISMATCH, clearSession = true)
    }

    /**
     * A failure that may pass: wait 2, 4, 8… s with jitter (or Google's Retry-After), then ask Google where it is. A run
     * gives up after [triesThisRun] such tries, fewer the longer it has been failing; the work is then tried again later
     * ([retryDelayMs]). Nothing is lost: the recording keeps going to the box.
     */
    private suspend fun backoff(e: DriveException): LiveOutcome? {
        tries++
        val failures = s.failures + 1
        save(s.copy(failures = failures, lastTryMs = clock.now()))
        mustAsk = s.session != null
        if (tries >= triesThisRun(failures - tries)) return LiveOutcome.Later(e.problem)
        clock.sleep(delayMs(tries, e.retryAfterMs, clock.random()))
        return null
    }

    private suspend fun scratch(session: String): LiveOutcome? {
        runCatching { drive.cancel(session) }
        save(s.copy(state = DriveUpload.WAITING, session = null, sent = 0, fileId = null, url = null))
        return null
    }

    private suspend fun idle() {
        host.idle()
        clock.sleep(pollMs)
    }

    private fun boxOnly(problem: DriveProblem, clearSession: Boolean): LiveOutcome {
        save(
            s.copy(state = DriveUpload.FAILED, problem = problem.name, lastTryMs = clock.now())
                .let { if (clearSession) it.copy(session = null, sent = 0) else it },
        )
        return LiveOutcome.BoxOnly(problem)
    }

    /** Not uploading after all: what was started in Drive is ended or binned; the box copy is untouched. */
    private suspend fun drop(): LiveOutcome {
        try {
            discard(drive, s)
            store.save(null)
        } catch (e: DriveException) {
            // No way to Google now: remembered, and cleaned on the next run or at the next app start.
            save(s.copy(state = DriveUpload.DISCARD))
        }
        return LiveOutcome.Dropped
    }

    /** The box file's MD5, read through a small buffer; kept while the file is unchanged. */
    private fun md5(file: File): String {
        md5Cache?.let { (len, mod, sum) -> if (len == file.length() && mod == file.lastModified()) return sum }
        val sum = md5Of(file)
        md5Cache = Triple(file.length(), file.lastModified(), sum)
        return sum
    }

    companion object {
        /** 8 MiB pieces: a multiple of 256 KiB, as Google asks; a drop repeats little. */
        const val CHUNK = 8L * 1024 * 1024
        const val STEP = 256L * 1024
        /** How far behind the file's end it stays while recording: never the bytes a resumed recording may trim (under 188). */
        const val LAG = 2L * 1024 * 1024
        const val MIN_LAG = 4L * 1024
        /** How often it looks for more of a growing file. */
        const val POLL_MS = 5_000L
        const val MAX_RESTARTS = 4
        const val MAX_MISMATCHES = 2
        private const val BASE_MS = 2_000L
        private const val CAP_MS = 10 * 60_000L

        /** One piece on the way at a time, for all recordings together: the box has one uplink. */
        val uplink = Semaphore(1)

        /** The n-th wait: 2, 4, 8… s up to 10 min, half of it random (so boxes don't retry in step); never under Retry-After. */
        fun delayMs(n: Int, retryAfterMs: Long?, random: Double): Long {
            val d = (BASE_MS shl (n - 1).coerceIn(0, 20)).coerceAtMost(CAP_MS)
            val jittered = d / 2 + (d / 2 * random.coerceIn(0.0, 1.0)).toLong()
            return maxOf(jittered, retryAfterMs ?: 0L).coerceAtMost(60 * 60_000L)
        }

        /** Tries in one run: 4 while it is new, then 1, so a long outage costs one try per run. */
        fun triesThisRun(failedBefore: Int): Int = if (failedBefore < 4) 4 else 1

        /** The wait before the next run after [LiveOutcome.Later]: as WorkManager's exponential backoff from 1 min, at most 5 h. */
        /**
         * The wait before the next run after [LiveOutcome.Later], from the failures since the last progress (saved, so a
         * restart keeps it): 1, 2, 4… min, at most an hour. Progress starts it again from the shortest.
         */
        fun nextRunDelayMs(u: DriveUpload): Long = (60_000L shl (u.failures - 4).coerceIn(0, 20)).coerceAtMost(60 * 60_000L)

        fun retryDelayMs(runAttempt: Int): Long = (60_000L shl runAttempt.coerceIn(0, 20)).coerceAtMost(5 * 60 * 60_000L)

        fun md5Of(file: File): String {
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(FileSlice.BUFFER)
            file.inputStream().use { input -> while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * A recording's Drive leftovers go: its half-made session is ended, and any file from it not yet confirmed goes
         * to the bin. A confirmed copy (UPLOADED or MOVED) is left for the viewer's own Delete, which bins it.
         */
        suspend fun discard(drive: LiveDrive, u: DriveUpload) {
            u.session?.let { runCatching { drive.cancel(it) } }
            if (u.state == DriveUpload.UPLOADED || u.state == DriveUpload.MOVED) return
            u.fileId?.let { drive.remove(it) }
            u.token?.let { t -> drive.byToken(t).filter { !it.trashed }.forEach { drive.remove(it.id) } }
        }
    }
}
