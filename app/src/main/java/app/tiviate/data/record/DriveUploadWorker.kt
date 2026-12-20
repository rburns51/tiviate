package app.tiviate.data.record

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import app.tiviate.R
import app.tiviate.TiviateApp
import app.tiviate.data.EventLog
import app.tiviate.data.db.RecordingStatus
import app.tiviate.ui.t
import app.tiviate.ui.tf
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Uploads one recording to the viewer's Google Drive, while it records and after (Sedate TV, dvr-storage: the
 * [LiveUploader] state machine does the work; this runs it). In the foreground (a notification shows meanwhile);
 * WorkManager keeps the work through a closed app and a restart and runs it only with a network; every state is in
 * [DriveUploadBook], so each new run carries on where Google says it is.
 */
class DriveUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val graph get() = (applicationContext as TiviateApp).graph

    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_ID, -1)
        val dao = graph.db.recordings()
        val book = DriveRecordings.book(applicationContext)
        val r = dao.get(id)
        if (r == null) {
            // Deleted: only leftovers in Drive may be left to clean.
            val left = book.get(id) ?: return Result.success()
            if (left.state != DriveUpload.DISCARD) { book.remove(id); return Result.success() }
            return try {
                LiveUploader.discard(DriveRecordings.folder(graph.http, graph.settings.settings.first()), left)
                book.remove(id)
                Result.success()
            } catch (e: DriveException) {
                Result.retry()
            }
        }
        // A download (a film) stays on the box.
        if (r.url != null) return Result.success()
        runCatching { setForeground(foregroundInfo(id, r.title)) } // without it the system may stop a long upload
        val store = object : LiveStore {
            override fun load() = book.get(id)
            override fun save(u: DriveUpload?) = if (u == null) book.remove(id) else book.update(id) { u }
        }
        val clock = object : LiveClock {
            override fun now() = System.currentTimeMillis()
            override suspend fun sleep(ms: Long) = DriveRecordings.testing?.second?.invoke(ms) ?: delay(ms)
        }
        val (chunk, lag) = DriveRecordings.pieces()
        try {
            while (true) {
                val drive = DriveRecordings.folder(graph.http, graph.settings.settings.first())
                val out = try {
                    LiveUploader(drive, Host(id), store, clock, chunk = chunk, lag = lag).run()
                } catch (e: LiveStopped) {
                    return Result.retry() // the system stopped it: everything is saved
                }
                when (out) {
                    LiveOutcome.AccountChanged -> continue
                    is LiveOutcome.Moved -> { EventLog.note("Recording", "in Google Drive; the box copy was removed"); return Result.success() }
                    is LiveOutcome.Confirmed -> return Result.success()
                    LiveOutcome.Dropped -> return Result.success()
                    is LiveOutcome.BoxOnly -> {
                        // Only the kind of problem: never an address, a name or a token.
                        EventLog.note("Recording", "on this box only: ${out.problem}")
                        book.update(id) { it?.copy(reason = DriveRecordings.text(DriveException(out.problem, ""))) }
                        return Result.failure()
                    }
                    is LiveOutcome.Later -> {
                        EventLog.note("Recording", "upload to Google Drive waits: ${out.problem}")
                        book.update(id) { it?.copy(state = DriveUpload.WAITING, reason = DriveRecordings.text(DriveException(out.problem, ""))) }
                        // Still recording: it waits here, so it stays close behind the live edge once Google is back.
                        if (dao.get(id)?.status == RecordingStatus.RECORDING) {
                            delay(LiveUploader.nextRunDelayMs(book.get(id) ?: DriveUpload(DriveUpload.WAITING)))
                            continue
                        }
                        return Result.retry()
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("the loop ends only by returning")
        } catch (e: CancellationException) {
            throw e
        } finally {
            withContext(NonCancellable) { DriveRecordings.progress(id, null) }
        }
    }

    /** The box side of [LiveUploader]: the recording's row and file, the setting, the sign-in and the player. */
    private inner class Host(private val id: Long) : LiveHost {
        private var lastSpaceCheck = 0L

        override suspend fun recording(): LiveHost.Rec {
            val r = graph.db.recordings().get(id) ?: return LiveHost.Rec.GONE
            return when (r.status) {
                RecordingStatus.SCHEDULED, RecordingStatus.RECORDING -> LiveHost.Rec.RECORDING
                // Done, stopped, or failed part-way: what was saved is the recording, and it goes up whole.
                else -> if ((file()?.length() ?: 0L) > 0) LiveHost.Rec.ENDED else LiveHost.Rec.EMPTY
            }
        }

        override suspend fun file(): File? = graph.db.recordings().get(id)?.path?.takeUnless { DriveRecordings.remote(it) }?.let(::File)

        override suspend fun wanted() = DriveRecordings.chosen(graph.settings.settings.first())

        override suspend fun account() = DriveRecordings.accountOf(graph.settings.settings.first())

        override fun playing() = id in AutoDeleteRunner.playing

        /** The recording points at Drive before the box file goes, so a stop in between never leaves it pointing at nothing. */
        override suspend fun moveToDrive(url: String, bytes: Long): Boolean = withContext(NonCancellable) {
            val dao = graph.db.recordings()
            val r = dao.get(id) ?: return@withContext false
            val file = r.path?.let(::File) ?: return@withContext false
            if (playing() || !file.isFile || file.length() != bytes) return@withContext false
            dao.setFile(id, url, r.bytes)
            if (!runCatching { file.delete() }.getOrDefault(false)) { dao.setFile(id, file.path, r.bytes); return@withContext false }
            true
        }

        override fun stopped() = isStopped

        override fun progress(sent: Long, of: Long) {
            DriveRecordings.progress(id, if (of > 0) (sent * 100 / of).toInt().coerceIn(0, 99) else 0)
        }

        /** While it waits for more of the recording: every few minutes, the box's free space ([BoxSpace]). */
        override suspend fun idle() {
            val now = System.currentTimeMillis()
            if (now - lastSpaceCheck < BoxSpace.EVERY_MS && lastSpaceCheck <= now) return
            lastSpaceCheck = now
            runCatching { BoxSpace.check(applicationContext) }
        }
    }

    private fun foregroundInfo(id: Long, title: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) manager?.createNotificationChannel(NotificationChannel(CHANNEL, t("Recordings"), NotificationManager.IMPORTANCE_LOW))
        val note = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher_foreground)
            .setContentTitle(tf("Uploading %s", title))
            .setContentText(t("To Google Drive"))
            .setOngoing(true)
            .build()
        val notificationId = 50_000 + (id % 10_000).toInt()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(notificationId, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(notificationId, note)
    }

    companion object {
        const val KEY_ID = "recording_id"
        const val TAG = "tiviate-drive-upload"
        private const val CHANNEL = "recordings"
    }
}

/** Sedate TV (dvr-storage): once a day, uploads that stopped are tried again and the box's free space is checked. */
class DriveRetryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { DriveRecordings.retry(applicationContext, RecordingStorage.Trigger.DAILY) }
        runCatching { BoxSpace.check(applicationContext) }
        return Result.success()
    }

    companion object {
        const val NAME = "sedate-drive-daily"
    }
}

/**
 * Sedate TV (dvr-storage): the box running low before or during a recording. First the box copies already confirmed
 * in Drive go ([RecordingStorage.freeUp]; each is checked with Drive again just before), then the viewer's own
 * automatic deletion rules act. The only copy of a recording is never removed to make room for an upload.
 */
object BoxSpace {
    const val EVERY_MS = 5 * 60_000L

    suspend fun check(context: Context) {
        val graph = (context.applicationContext as TiviateApp).graph
        val s = graph.settings.settings.first()
        val folder = Recordings.folder(context, s.recordingFolder)
        val free = Recordings.freeBytes(folder)
        val all = graph.db.recordings().observeAll().first()
        val now = System.currentTimeMillis()
        val remaining = all.filter { it.url == null && it.status == RecordingStatus.RECORDING }
            .sumOf { (it.stopMs - now).coerceAtLeast(0) / 1000 * RecordingStorage.rateOf(all, it) }
        val need = RecordingStorage.needBytes(AutoDeleteRunner.rulesOf(s).minFreeBytes, remaining)
        if (free >= need) return
        val book = DriveRecordings.book(context)
        RecordingStorage.freeUp(all, book.all.value, AutoDeleteRunner.playing, free, need).forEach { id ->
            DriveRecordings.releaseBoxCopy(context, id) // checked with Drive once more, then the box copy goes
        }
        AutoDeleteRunner.run(context)
    }
}
