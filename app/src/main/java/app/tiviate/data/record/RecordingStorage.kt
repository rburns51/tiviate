package app.tiviate.data.record

import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus

/**
 * Sedate TV (dvr-storage): "Where recordings are kept" (Google Drive or This box only), as pure rules: the one status a
 * recording shows, when an upload that stopped is tried again, which box copies may go when space runs low, and
 * whether a booked recording will fit on the box.
 */
object RecordingStorage {

    // --- The status line ---

    enum class Kind { UPLOADING, IN_DRIVE, BOX_ONLY, THIS_BOX, NONE }

    /** [percent] for UPLOADING when known; [problem] says why for BOX_ONLY. */
    data class Status(val kind: Kind, val percent: Int? = null, val problem: DriveProblem? = null)

    /**
     * The one status of [r]: Uploading, In Google Drive, On this box only (with why), This box, or nothing (booked,
     * failed, cancelled, downloads). [chosenDrive]: the setting says Google Drive; [sending]: percent of a piece on its way.
     */
    fun status(r: RecordingEntity, u: DriveUpload?, sending: Int?, chosenDrive: Boolean, signedIn: Boolean): Status {
        if (r.url != null) return Status(Kind.NONE)
        if (DriveRecordings.remote(r.path)) return Status(Kind.IN_DRIVE)
        if (r.status != RecordingStatus.DONE && r.status != RecordingStatus.RECORDING) return Status(Kind.NONE)
        return when (u?.state) {
            DriveUpload.MOVED, DriveUpload.UPLOADED -> Status(Kind.IN_DRIVE)
            DriveUpload.FAILED -> if (!chosenDrive) Status(Kind.THIS_BOX) else Status(Kind.BOX_ONLY, problem = u.problem?.let { p -> DriveProblem.entries.firstOrNull { it.name == p } } ?: DriveProblem.SERVER)
            DriveUpload.WAITING, DriveUpload.UPLOADING, DriveUpload.VERIFYING -> when {
                !chosenDrive -> Status(Kind.THIS_BOX)
                !signedIn -> Status(Kind.BOX_ONLY, problem = DriveProblem.SIGNED_OUT)
                u.state == DriveUpload.VERIFYING -> Status(Kind.UPLOADING, 100)
                else -> {
                    // Sedate TV (playback-fix): the saved progress, which changes the moment Google confirms a piece; the
                    // piece on its way only when it is further (it was shown stale after the last piece, for seconds).
                    val of = u.finalTotal ?: r.bytes
                    val saved = if (of > 0) (u.sent * 100 / of).toInt().coerceIn(0, 99) else null
                    Status(Kind.UPLOADING, listOfNotNull(saved, sending?.takeIf { u.state == DriveUpload.UPLOADING }).maxOrNull())
                }
            }
            else -> when {
                chosenDrive && r.status == RecordingStatus.RECORDING && signedIn -> Status(Kind.UPLOADING, null)
                chosenDrive && r.status == RecordingStatus.RECORDING -> Status(Kind.BOX_ONLY, problem = DriveProblem.SIGNED_OUT)
                else -> Status(Kind.THIS_BOX)
            }
        }
    }

    // --- Trying again ---

    enum class Trigger {
        /** Something was deleted from Drive (room may have come back). */
        DRIVE_FREED,
        /** The sign-in changed (signed in, or to another account). */
        SIGNED_IN,
        /** Once a day. */
        DAILY,
        /** The app started (after a kill or a reboot): uploads under way carry on. */
        APP_START,
    }

    /** The recordings whose upload runs again on [trigger]. A mismatch is not retried by itself (only by Try again). */
    fun due(entries: Map<Long, DriveUpload>, trigger: Trigger, nowMs: Long): Set<Long> = entries.filter { (_, u) ->
        when (u.state) {
            DriveUpload.WAITING, DriveUpload.UPLOADING, DriveUpload.VERIFYING, DriveUpload.DISCARD ->
                trigger == Trigger.APP_START || trigger == Trigger.DAILY
            // A box copy kept while it was watched goes later; an older version's "keep a copy" stays until space runs low.
            DriveUpload.UPLOADED -> u.md5 != null && (trigger == Trigger.APP_START || trigger == Trigger.DAILY)
            DriveUpload.FAILED -> {
                val daily = trigger == Trigger.DAILY && dayPassed(u.lastTryMs, nowMs)
                when (u.problem) {
                    DriveProblem.FULL.name -> trigger == Trigger.DRIVE_FREED || trigger == Trigger.SIGNED_IN || daily
                    DriveProblem.SIGNED_OUT.name, DriveProblem.REVOKED.name, DriveProblem.KEY.name, DriveProblem.API_OFF.name ->
                        trigger == Trigger.SIGNED_IN || daily
                    DriveProblem.NOT_FOUND.name -> trigger == Trigger.APP_START || daily
                    DriveProblem.MISMATCH.name -> false
                    else -> daily
                }
            }
            else -> false
        }
    }.keys

    /** A day since [lastMs]; a clock that went back (last try "in the future") counts as a day too. */
    fun dayPassed(lastMs: Long, nowMs: Long): Boolean = lastMs <= 0 || lastMs > nowMs || nowMs - lastMs >= RETRY_AFTER_MS

    const val RETRY_AFTER_MS = 20 * 60 * 60_000L

    // --- Low space on the box ---

    /**
     * The box copies to remove to get [needBytes] free: only copies already confirmed in Drive (size and MD5) and not
     * being played, oldest first. Never the only copy of a recording; what is left is for the auto-delete rules.
     */
    fun freeUp(recordings: List<RecordingEntity>, book: Map<Long, DriveUpload>, playing: Set<Long>, freeBytes: Long, needBytes: Long): List<Long> {
        if (freeBytes >= needBytes) return emptyList()
        var free = freeBytes
        val out = ArrayList<Long>()
        for (r in recordings.sortedBy { it.startMs }) {
            if (free >= needBytes) break
            val u = book[r.id] ?: continue
            // Confirmed in Drive (an older version's copies too: each is checked again, size and MD5, before it goes).
            if (u.state != DriveUpload.UPLOADED || u.url == null) continue
            if (r.path == null || DriveRecordings.remote(r.path) || r.id in playing || r.status != RecordingStatus.DONE) continue
            out += r.id
            free += r.bytes.coerceAtLeast(0)
        }
        return out
    }

    /** What the box should keep free now: the "keep N GB free" rule, or what the running recordings still need plus a margin. */
    fun needBytes(minFreeBytes: Long, runningRemaining: Long): Long = maxOf(minFreeBytes, runningRemaining + RESERVE)

    const val RESERVE = 500_000_000L

    // --- Will it fit ---

    /** 8 Mbit/s: more than most live HD channels, so an estimate errs on the side of a warning. */
    const val DEFAULT_RATE = 1_000_000L

    /**
     * The channel's own rate in bytes per second, from its finished recordings of two minutes or more (the highest of
     * the last five, plus a tenth); null when there are none.
     */
    fun measuredRate(all: List<RecordingEntity>, playlistId: Long, stableKey: String): Long? =
        all.asSequence()
            .filter { it.playlistId == playlistId && it.stableKey == stableKey && it.url == null && it.status == RecordingStatus.DONE && it.bytes > 0 && it.stopMs - it.startMs >= 120_000 }
            .sortedByDescending { it.startMs }.take(5)
            .map { it.bytes * 1000 / (it.stopMs - it.startMs) }
            .maxOrNull()?.let { it + it / 10 }

    fun rateOf(all: List<RecordingEntity>, r: RecordingEntity): Long = measuredRate(all, r.playlistId, r.stableKey) ?: DEFAULT_RATE

    /**
     * The booked recordings that may not fit on the box, with the bytes each needs. On This box only, each booked one
     * also needs room for the ones before it and the ones recording now (they all stay). In Google Drive, only the ones
     * recording at the same time count (each leaves the box once it is in Drive). [reclaimable]: box copies already in Drive.
     */
    fun wontFit(all: List<RecordingEntity>, freeBytes: Long, reclaimable: Long, drive: Boolean, earlyMs: Long, nowMs: Long): Map<Long, Long> {
        val running = all.filter { it.url == null && it.status == RecordingStatus.RECORDING }
        val booked = all.filter { it.url == null && it.status == RecordingStatus.SCHEDULED && it.stopMs > nowMs }.sortedBy { it.startMs }
        fun start(r: RecordingEntity) = maxOf(nowMs, r.startMs - earlyMs)
        fun size(r: RecordingEntity) = (r.stopMs - start(r)).coerceAtLeast(0) / 1000 * rateOf(all, r)
        fun left(r: RecordingEntity) = (r.stopMs - nowMs).coerceAtLeast(0) / 1000 * rateOf(all, r)
        val room = freeBytes + reclaimable
        val out = LinkedHashMap<Long, Long>()
        var before = 0L
        for ((i, b) in booked.withIndex()) {
            val mine = size(b)
            val alongside = if (drive) {
                running.filter { it.stopMs > start(b) }.sumOf { left(it) } +
                    booked.take(i).filter { start(it) < b.stopMs && it.stopMs > start(b) }.sumOf { size(it) }
            } else {
                running.sumOf { left(it) } + before
            }
            if (mine + alongside > room) out[b.id] = mine + alongside
            before += mine
        }
        return out
    }
}
