package app.tiviate.data.record

import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV (dvr-storage): the status line, retry triggers, low-space order and the will-not-fit estimate. Pure JVM. */
class RecordingStorageTest {
    private val now = 1_766_000_000_000L
    private val min = 60_000L

    private fun rec(id: Long, status: String = RecordingStatus.DONE, path: String? = "/box/$id.ts", bytes: Long = 1_000_000_000, start: Long = now - 3 * 3_600_000 + id, stop: Long = start + 3_600_000, key: String = "ch", url: String? = null) =
        RecordingEntity(id = id, playlistId = 1, stableKey = key, channelName = "C", title = "T$id", startMs = start, stopMs = stop, status = status, path = path, bytes = bytes, url = url)

    private fun status(r: RecordingEntity, u: DriveUpload?, sending: Int? = null, drive: Boolean = true, signedIn: Boolean = true) =
        RecordingStorage.status(r, u, sending, drive, signedIn)

    @Test
    fun eachRecordingShowsOneCalmStatus() {
        val k = RecordingStorage.Kind::class
        assertEquals(RecordingStorage.Kind.THIS_BOX, status(rec(1), null, drive = false).kind)
        assertEquals(RecordingStorage.Kind.THIS_BOX, status(rec(1), null).kind) // made before Drive was chosen
        assertEquals(RecordingStorage.Kind.IN_DRIVE, status(rec(1, path = "https://www.googleapis.com/drive/v3/files/x?alt=media"), null).kind)
        assertEquals(RecordingStorage.Kind.IN_DRIVE, status(rec(1), DriveUpload(DriveUpload.UPLOADED, md5 = "a")).kind)
        assertEquals(RecordingStorage.Kind.IN_DRIVE, status(rec(1), DriveUpload(DriveUpload.MOVED)).kind)
        assertEquals(RecordingStorage.Status(RecordingStorage.Kind.UPLOADING, 40), status(rec(1), DriveUpload(DriveUpload.UPLOADING, sent = 400, finalTotal = 1000)))
        assertEquals(RecordingStorage.Status(RecordingStorage.Kind.UPLOADING, 12), status(rec(1), DriveUpload(DriveUpload.UPLOADING), sending = 12))
        assertEquals(RecordingStorage.Status(RecordingStorage.Kind.UPLOADING, null), status(rec(1, RecordingStatus.RECORDING), null))
        assertEquals(RecordingStorage.Status(RecordingStorage.Kind.BOX_ONLY, problem = DriveProblem.FULL), status(rec(1), DriveUpload(DriveUpload.FAILED, problem = "FULL")))
        assertEquals(RecordingStorage.Status(RecordingStorage.Kind.BOX_ONLY, problem = DriveProblem.SIGNED_OUT), status(rec(1), DriveUpload(DriveUpload.WAITING), signedIn = false))
        assertEquals(RecordingStorage.Status(RecordingStorage.Kind.BOX_ONLY, problem = DriveProblem.SIGNED_OUT), status(rec(1, RecordingStatus.RECORDING), null, signedIn = false))
        assertEquals(RecordingStorage.Kind.NONE, status(rec(1, RecordingStatus.SCHEDULED), null).kind)
        assertEquals(RecordingStorage.Kind.NONE, status(rec(1, url = "http://p/film.mp4"), null).kind)
        assertTrue(k.simpleName != null)
    }

    /** Sedate TV (playback-fix): the label follows the saved progress at once; a stale in-memory figure never holds it back. */
    @Test
    fun theUploadLabelFollowsTheSavedProgressPromptly() {
        val sent = DriveUpload(DriveUpload.UPLOADING, sent = 900, finalTotal = 1000)
        assertEquals("Google confirmed 90%: shown, though the last piece's figure said 74", 90, status(rec(1), sent, sending = 74).percent)
        assertEquals("a piece further along than the saved state shows its own figure", 95, status(rec(1), DriveUpload(DriveUpload.UPLOADING, sent = 900, finalTotal = 1000), sending = 95).percent)
        assertEquals("checking the copy: 100", 100, status(rec(1), DriveUpload(DriveUpload.VERIFYING, sent = 1000, finalTotal = 1000), sending = 74).percent)
        assertEquals("waiting to try again: the saved figure, not the old piece's", 30, status(rec(1), DriveUpload(DriveUpload.WAITING, sent = 300, finalTotal = 1000), sending = 74).percent)
        assertEquals(RecordingStorage.Kind.IN_DRIVE, status(rec(1), DriveUpload(DriveUpload.MOVED), sending = 74).kind)
    }

    @Test
    fun aFullDriveIsTriedAgainAfterADeletionASignInOrADay() {
        val full = mapOf(1L to DriveUpload(DriveUpload.FAILED, problem = "FULL", lastTryMs = now - 3_600_000))
        assertEquals(setOf(1L), RecordingStorage.due(full, RecordingStorage.Trigger.DRIVE_FREED, now))
        assertEquals(setOf(1L), RecordingStorage.due(full, RecordingStorage.Trigger.SIGNED_IN, now))
        assertEquals("not yet a day", emptySet<Long>(), RecordingStorage.due(full, RecordingStorage.Trigger.DAILY, now))
        assertEquals(setOf(1L), RecordingStorage.due(full, RecordingStorage.Trigger.DAILY, now + 86_400_000))
        val out = mapOf(2L to DriveUpload(DriveUpload.FAILED, problem = "REVOKED"))
        assertEquals(emptySet<Long>(), RecordingStorage.due(out, RecordingStorage.Trigger.DRIVE_FREED, now))
        assertEquals(setOf(2L), RecordingStorage.due(out, RecordingStorage.Trigger.SIGNED_IN, now))
        val bad = mapOf(3L to DriveUpload(DriveUpload.FAILED, problem = "MISMATCH"))
        RecordingStorage.Trigger.entries.forEach { assertEquals("a mismatch waits for Try again", emptySet<Long>(), RecordingStorage.due(bad, it, now + 9 * 86_400_000)) }
        val going = mapOf(4L to DriveUpload(DriveUpload.UPLOADING), 5L to DriveUpload(DriveUpload.MOVED), 6L to DriveUpload(DriveUpload.UPLOADED, md5 = "a"))
        assertEquals(setOf(4L, 6L), RecordingStorage.due(going, RecordingStorage.Trigger.APP_START, now))
    }

    @Test
    fun aClockThatWentBackStillLetsTheDailyRetryRun() {
        assertTrue(RecordingStorage.dayPassed(now + 5 * 86_400_000, now))
        assertTrue(RecordingStorage.dayPassed(0, now))
        assertTrue(!RecordingStorage.dayPassed(now - 60_000, now))
    }

    @Test
    fun lowSpaceRemovesOnlyConfirmedBoxCopiesOldestFirstAndNeverTheOnlyCopy() {
        val rs = listOf(rec(1, start = now - 9_000), rec(2, start = now - 8_000), rec(3, start = now - 7_000), rec(4, start = now - 6_000), rec(5, start = now - 5_000))
        val book = mapOf(
            2L to DriveUpload(DriveUpload.UPLOADED, md5 = "a", url = "u2"),
            3L to DriveUpload(DriveUpload.UPLOADING), // still uploading: the box copy is the only whole copy
            4L to DriveUpload(DriveUpload.UPLOADED, md5 = "b", url = "u4"),
            5L to DriveUpload(DriveUpload.UPLOADED, md5 = "c", url = "u5"),
        )
        assertEquals(listOf(2L), RecordingStorage.freeUp(rs, book, playing = emptySet(), freeBytes = 500_000_000, needBytes = 1_200_000_000))
        assertEquals("the one being played stays", listOf(4L, 5L), RecordingStorage.freeUp(rs, book, playing = setOf(2L), freeBytes = 0, needBytes = 2_000_000_000))
        assertEquals("all confirmed ones at most; the rest is for the auto-delete rules", listOf(2L, 4L, 5L), RecordingStorage.freeUp(rs, book, emptySet(), 0, 99_000_000_000))
        assertEquals(emptyList<Long>(), RecordingStorage.freeUp(rs, book, emptySet(), 5_000_000_000, 1_000_000_000))
        assertEquals(2_500_000_000L, RecordingStorage.needBytes(2_500_000_000, 0))
        assertEquals(3_500_000_000L, RecordingStorage.needBytes(1_000_000_000, 3_000_000_000))
    }

    @Test
    fun aBookingThatWillNotFitIsFoundBeforehand() {
        // Two hours at the default 8 Mbit/s is 7.2 GB.
        val two = rec(10, RecordingStatus.SCHEDULED, path = null, bytes = 0, start = now + 3_600_000, stop = now + 3 * 3_600_000)
        assertEquals(mapOf(10L to 7_200_000_000L), RecordingStorage.wontFit(listOf(two), 5_000_000_000, 0, drive = false, earlyMs = 0, nowMs = now))
        assertEquals(emptyMap<Long, Long>(), RecordingStorage.wontFit(listOf(two), 8_000_000_000, 0, drive = false, earlyMs = 0, nowMs = now))
        // Box copies already in Drive count as room.
        assertEquals(emptyMap<Long, Long>(), RecordingStorage.wontFit(listOf(two), 5_000_000_000, 3_000_000_000, drive = true, earlyMs = 0, nowMs = now))
        // The channel's own rate, when it has been recorded before: 2 Mbit/s (+10%).
        val past = rec(1, bytes = 900_000_000, start = now - 10 * 3_600_000, stop = now - 9 * 3_600_000)
        assertEquals(275_000L, RecordingStorage.measuredRate(listOf(past), 1, "ch"))
        assertEquals(emptyMap<Long, Long>(), RecordingStorage.wontFit(listOf(past, two), 5_000_000_000, 0, drive = false, earlyMs = 0, nowMs = now))
        // On this box only, each booking needs room for the ones before it too; in Drive only those at the same time.
        val later = rec(11, RecordingStatus.SCHEDULED, path = null, bytes = 0, start = now + 5 * 3_600_000, stop = now + 6 * 3_600_000)
        assertEquals(setOf(11L), RecordingStorage.wontFit(listOf(two, later), 9_000_000_000, 0, drive = false, earlyMs = 0, nowMs = now).keys)
        assertEquals(emptySet<Long>(), RecordingStorage.wontFit(listOf(two, later), 9_000_000_000, 0, drive = true, earlyMs = 0, nowMs = now).keys)
        val same = rec(12, RecordingStatus.SCHEDULED, path = null, bytes = 0, start = now + 3_600_000, stop = now + 3 * 3_600_000)
        assertEquals(setOf(12L), RecordingStorage.wontFit(listOf(two, same), 9_000_000_000, 0, drive = true, earlyMs = 0, nowMs = now).keys)
        // Starting early counts.
        assertEquals(7_200_000_000L + 5 * min / 1000 * 1_000_000, RecordingStorage.wontFit(listOf(two), 0, 0, drive = false, earlyMs = 5 * min, nowMs = now)[10L])
    }
}
