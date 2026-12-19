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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Uploads one finished recording to the viewer's Google Drive, in the foreground (a notification shows meanwhile).
 * WorkManager keeps the work through a closed app and a restart, and runs it only with a network; the upload session
 * is kept in [DriveUploadBook], so each new try carries on where Google says it is.
 */
class DriveUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val graph = (applicationContext as TiviateApp).graph
        val id = inputData.getLong(KEY_ID, -1)
        val book = DriveRecordings.book(applicationContext)
        val r = graph.db.recordings().get(id)
        val settings = graph.settings.settings.first()
        val path = r?.path
        // Deleted meanwhile: nothing to upload, and nothing to remember.
        if (r == null) { book.remove(id); return Result.success() }
        // Already in Drive, or not a finished recording on this box: nothing to do.
        if (r.status != RecordingStatus.DONE || path == null || DriveRecordings.remote(path)) return Result.success()
        // Uploads turned off, or signed out: it stops here, and the row offers the upload again later.
        if (!settings.recDrive || !DriveRecordings.signedIn(settings)) { book.remove(id); return Result.success() }
        val account = settings.recDriveRefresh
        val folder = DriveRecordings.folder(graph.http, settings)
        return DriveRecordings.oneAtATime.withLock {
            runCatching { setForeground(foregroundInfo(id, r.title)) } // without it the system may stop a long upload
            val file = File(path)
            book.update(id) { (it ?: DriveUpload(DriveUpload.WAITING)).copy(state = DriveUpload.UPLOADING, reason = null, total = file.length()) }
            try {
                val size = file.length().coerceAtLeast(1)
                var lookedAt = 0L
                val url = folder.upload(file, file.name, book.memory(id)) { sent ->
                    if (isStopped) throw UploadStopped()
                    // About once a second, not on every 64 KB: still wanted?
                    val now = System.nanoTime()
                    if (lookedAt == 0L || now - lookedAt >= 1_000_000_000L) {
                        lookedAt = now
                        if (!runBlocking { wanted(id, path, account) }) throw UploadStopped(byViewer = true)
                    }
                    DriveRecordings.progress(id, (sent * 100 / size).toInt().coerceIn(0, 100))
                }
                // Google's own count of the bytes must match the file's: only then may the box's copy go.
                val there = folder.size(url)
                if (there != file.length()) {
                    runCatching { folder.delete(url) }
                    book.update(id) { it?.copy(url = null, fileKey = null, session = null, sent = 0) }
                    throw DriveException(DriveProblem.SERVER, "$there of ${file.length()} bytes arrived")
                }
                withContext(NonCancellable) { finish(id, file, r.bytes, url, account) }
                EventLog.note("Recording", "uploaded to Google Drive")
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: UploadStopped) {
                if (e.byViewer || !wanted(id, path, account)) { if (graph.db.recordings().get(id) != null) book.remove(id); Result.success() }
                else waiting(id, e)
            } catch (e: Exception) {
                // Only the kind of failure: never an address, a name or a token.
                val why = (e as? DriveException)?.problem ?: e.javaClass.simpleName
                val drive = e as? DriveException
                // No network keeps waiting for it however long it takes; Google's other passing troubles, a while.
                val again = drive?.retry == true && (drive.problem == DriveProblem.NETWORK || runAttemptCount < MAX_TRIES - 1)
                EventLog.note("Recording", "upload to Google Drive failed: $why" + if (again) " (will retry)" else "")
                if (again) waiting(id, e) else failed(id, e)
            } finally {
                withContext(NonCancellable) { DriveRecordings.progress(id, null) }
            }
        }
    }

    /** It still counts: uploads on, the same Google sign-in, and the recording still there with the same file. */
    private suspend fun wanted(id: Long, path: String, account: String?): Boolean {
        val graph = (applicationContext as TiviateApp).graph
        val s = graph.settings.settings.first()
        return s.recDrive && s.recDriveRefresh == account && graph.db.recordings().get(id)?.path == path
    }

    /**
     * The upload is in Drive. Without "Keep a copy on this device" the recording points at Drive before the box's file
     * goes, so a stop in between never leaves it pointing at nothing; a file that won't delete keeps both.
     */
    private suspend fun finish(id: Long, file: File, bytes: Long, url: String, account: String?) {
        val graph = (applicationContext as TiviateApp).graph
        val dao = graph.db.recordings()
        val book = DriveRecordings.book(applicationContext)
        val keep = graph.settings.settings.first().recDriveKeepLocal
        val uploaded = { s: String -> book.update(id) { (it ?: DriveUpload(s)).copy(state = s, url = url, reason = null, session = null, sent = file.length(), total = file.length()) } }
        // Deleted or signed out in the last moment: the box's file stays.
        if (keep || !wanted(id, file.path, account)) { if (dao.get(id) != null) uploaded(DriveUpload.UPLOADED); return }
        dao.setFile(id, url, bytes)
        uploaded(DriveUpload.MOVED)
        if (!runCatching { file.delete() }.getOrDefault(false)) {
            dao.setFile(id, file.path, bytes)
            uploaded(DriveUpload.UPLOADED)
        }
    }

    /** Tried again later (WorkManager waits for a network, then 1, 2, 4… minutes); the row says why it waits. */
    private suspend fun waiting(id: Long, e: Exception): Result {
        if ((applicationContext as TiviateApp).graph.db.recordings().get(id) != null) {
            DriveRecordings.book(applicationContext).update(id) { it?.copy(state = DriveUpload.WAITING, reason = DriveRecordings.text(e)) }
        }
        return Result.retry()
    }

    /** It stops, saying why, while the recording is still there; "Try again" starts it again. The box's file stays. */
    private suspend fun failed(id: Long, e: Exception): Result {
        if ((applicationContext as TiviateApp).graph.db.recordings().get(id) != null) {
            DriveRecordings.book(applicationContext).update(id) { (it ?: DriveUpload(DriveUpload.FAILED)).copy(state = DriveUpload.FAILED, reason = DriveRecordings.text(e)) }
        }
        return Result.failure()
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
        /** Google busy or refusing for a while: tried again after 1, 2, 4… minutes, about four hours in all, then it says so. */
        const val MAX_TRIES = 9
        private const val CHANNEL = "recordings"
    }
}
