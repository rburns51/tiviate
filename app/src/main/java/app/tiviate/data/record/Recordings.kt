package app.tiviate.data.record

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.tiviate.data.AppSettings
import app.tiviate.R
import app.tiviate.TiviateApp
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.sync.HttpClients
import app.tiviate.ui.t
import app.tiviate.ui.tf
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Recording live channels to the device or a USB drive, now or at a programme's time. */
object Recordings {
    /** A scheduled recording starts this early (Settings → Recording), so the programme's start is in the file… */
    fun earlyMs(s: AppSettings): Long = s.recordEarlyMin * 60_000L
    /** …and runs this much longer than the guide says. */
    fun lateMs(s: AppSettings): Long = s.recordLateMin * 60_000L

    /** Where recordings can go: the device first, then any USB drive or card (no permission needed for these). */
    fun folders(context: Context): List<File> =
        context.getExternalFilesDirs(Environment.DIRECTORY_MOVIES).filterNotNull().ifEmpty { listOf(File(context.filesDir, "recordings")) }

    fun freeBytes(dir: File): Long = runCatching { dir.mkdirs(); StatFs(dir.path).availableBytes }.getOrDefault(0)

    fun folder(context: Context, chosen: String?): File =
        (folders(context).firstOrNull { it.path == chosen } ?: folders(context).first()).also { it.mkdirs() }

    /**
     * Records [channel] from [startMs] (now, or later) to [stopMs]. [early]: start the early minutes (Settings →
     * Recording) before [startMs], for a guide's programme; a time the viewer typed is kept exactly ([CustomRecording]).
     */
    suspend fun schedule(context: Context, channel: ChannelEntity, title: String, startMs: Long, stopMs: Long, early: Boolean = true): Long {
        val graph = (context.applicationContext as TiviateApp).graph
        val id = graph.db.recordings().insert(
            RecordingEntity(
                playlistId = channel.playlistId, stableKey = channel.stableKey, channelName = channel.name, title = title,
                startMs = startMs, stopMs = stopMs, status = RecordingStatus.SCHEDULED,
            ),
        )
        val delay = startDelayMs(startMs, System.currentTimeMillis(), if (early) earlyMs(graph.settings.settings.first()) else 0)
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName(id), ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<RecordingWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(RecordingWorker.KEY_ID to id)).addTag(RecordingWorker.TAG).build(),
        )
        return id
    }

    /** How long a booking waits: until [earlyMs] before [startMs], or not at all when that is already here. */
    internal fun startDelayMs(startMs: Long, nowMs: Long, earlyMs: Long): Long = (startMs - earlyMs - nowMs).coerceAtLeast(0)

    /** Downloads a film or an episode now (Settings → Recording → Downloads); it lists and plays with the recordings. */
    suspend fun download(context: Context, play: app.tiviate.data.VodPlay): Long {
        val graph = (context.applicationContext as TiviateApp).graph
        val now = System.currentTimeMillis()
        val id = graph.db.recordings().insert(
            RecordingEntity(
                playlistId = play.playlistId, stableKey = play.itemKey, channelName = play.seriesName ?: t("Film"), title = play.title,
                startMs = now, stopMs = now, status = RecordingStatus.SCHEDULED, url = play.url,
            ),
        )
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName(id), ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<RecordingWorker>().setInputData(workDataOf(RecordingWorker.KEY_ID to id)).addTag(RecordingWorker.TAG).build(),
        )
        return id
    }

    /** Downloads in [DOWNLOAD_QUEUE] stopped by the viewer: each one ends at its next progress, and the queue goes on. */
    internal val stopping: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Queued downloads run one after another: providers often allow a single connection at a time. */
    private const val DOWNLOAD_QUEUE = "downloads"

    /**
     * "Download season": every one of [plays], one at a time, from [atMs] on (Tonight at 2:00), or now.
     * Each shows in Recordings at once, as waiting.
     */
    suspend fun downloadAll(context: Context, plays: List<app.tiviate.data.VodPlay>, atMs: Long? = null): Int {
        if (plays.isEmpty()) return 0
        val graph = (context.applicationContext as TiviateApp).graph
        val now = System.currentTimeMillis()
        val start = atMs ?: now
        val requests = plays.mapIndexed { i, play ->
            val id = graph.db.recordings().insert(
                RecordingEntity(
                    playlistId = play.playlistId, stableKey = play.itemKey, channelName = play.seriesName ?: t("Film"), title = play.title,
                    startMs = start, stopMs = start, status = RecordingStatus.SCHEDULED, url = play.url,
                ),
            )
            OneTimeWorkRequestBuilder<RecordingWorker>().setInputData(workDataOf(RecordingWorker.KEY_ID to id))
                .addTag(RecordingWorker.TAG).addTag(workName(id))
                .apply { if (i == 0 && start > now) setInitialDelay(start - now, TimeUnit.MILLISECONDS) }
                .build()
        }
        var chain = WorkManager.getInstance(context).beginUniqueWork(DOWNLOAD_QUEUE, ExistingWorkPolicy.APPEND_OR_REPLACE, requests.first())
        requests.drop(1).forEach { chain = chain.then(it) }
        chain.enqueue()
        return plays.size
    }

    /** The next 2:00 at night ("Tonight at 2:00"): today's while it's still to come. */
    fun tonightAt2(nowMs: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Long {
        val c = java.util.Calendar.getInstance(zone).apply {
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, 2); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= nowMs) c.add(java.util.Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    /** Stops a recording that is running (the file is kept) or calls off one still to come. */
    suspend fun stop(context: Context, id: Long) {
        val graph = (context.applicationContext as TiviateApp).graph
        val r = graph.db.recordings().get(id) ?: return
        if (r.status == RecordingStatus.SCHEDULED) graph.db.recordings().setStatus(id, RecordingStatus.CANCELLED)
        stopping += id // a queued download ends at its next progress (cancelling its work would cancel the rest of the queue)
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
    }

    /** Removes a recording and its file. */
    suspend fun delete(context: Context, id: Long) {
        val graph = (context.applicationContext as TiviateApp).graph
        val r = graph.db.recordings().get(id) ?: return
        stopping += id
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        r.path?.let { runCatching { File(it).delete() } }
        graph.db.recordings().delete(id)
    }

    fun workName(id: Long) = "record:$id"

    /** "News at Ten 2026-11-20 21-00" → a file name that every file system accepts. */
    internal fun fileName(r: RecordingEntity): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.ROOT).format(Date(r.startMs))
        return "${r.channelName} - ${r.title} - $date".replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_").take(120).trim()
    }
}

/** A queued download the viewer stopped ([Recordings.stop]). */
internal class StoppedByViewer : Exception()

/** Runs one recording in the foreground (a notification shows while it records). */
class RecordingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val graph = (applicationContext as TiviateApp).graph
        val dao = graph.db.recordings()
        val id = inputData.getLong(KEY_ID, -1)
        val r = dao.get(id) ?: return Result.success()
        if (r.status != RecordingStatus.SCHEDULED) return Result.success()
        // A download (a film's or an episode's own link) has no channel and no end time.
        val download = r.url
        val channel = if (download != null) null else {
            if (System.currentTimeMillis() >= r.stopMs) { dao.setStatus(id, RecordingStatus.FAILED, t("The programme was over before the recording could start")); return Result.success() }
            val c = graph.db.channels().byKey(r.playlistId, r.stableKey)
                ?: run { dao.setStatus(id, RecordingStatus.FAILED, t("The channel is no longer in the playlist")); return Result.success() }
            if (app.tiviate.player.DrmSupport.unrecordable(c)) {
                dao.setStatus(id, RecordingStatus.FAILED, t("Protected (DRM) and DASH channels can't be recorded"))
                return Result.success()
            }
            c
        }
        val playlist = graph.playlists.get(r.playlistId)
        val settings = graph.settings.settings.first()
        runCatching { setForeground(foregroundInfo(r)) } // without it the system may stop long recordings
        dao.setStatus(id, RecordingStatus.RECORDING)
        val dir = Recordings.folder(applicationContext, settings.recordingFolder)
        var file: File? = null
        var bytes = 0L
        var lastSaved = 0L
        try {
            val open = { ext: String -> File(dir, "${Recordings.fileName(r)}.$ext").also { file = it }.outputStream().buffered(256 * 1024) }
            val onProgress = { total: Long ->
                if (id in Recordings.stopping) throw StoppedByViewer()
                bytes = total
                val now = System.currentTimeMillis()
                if (now - lastSaved > 5_000) { lastSaved = now; kotlinx.coroutines.runBlocking { dao.setFile(id, file?.path, total) } }
            }
            bytes = if (download != null) {
                StreamRecorder(graph.http).download(download, playlist?.userAgent ?: settings.defaultUserAgent ?: HttpClients.defaultUserAgent, emptyMap(), open, onProgress)
            } else {
                StreamRecorder(graph.http).record(
                    url = channel!!.streamUrl,
                    userAgent = channel.userAgent ?: playlist?.userAgent ?: app.tiviate.data.stalker.StalkerLinks.userAgent(channel.streamUrl) ?: settings.defaultUserAgent ?: HttpClients.defaultUserAgent,
                    headers = channel.requestHeaders(),
                    untilMs = r.stopMs,
                    open = open,
                    onProgress = onProgress,
                )
            }
            dao.setFile(id, file?.path, bytes)
            dao.setStatus(id, if (bytes > 0) RecordingStatus.DONE else RecordingStatus.FAILED, if (bytes > 0) null else t("Nothing was received from the channel"))
        } catch (e: StoppedByViewer) {
            // Stopped: it ends here (a queued download's queue goes on); a recording keeps what it has.
            Recordings.stopping -= id
            dao.setFile(id, file?.path, bytes)
            dao.setStatus(id, if (bytes > 0 && download == null) RecordingStatus.DONE else RecordingStatus.CANCELLED)
        } catch (e: CancellationException) {
            // Stopped by the viewer: what was recorded stays (a download stopped halfway isn't done).
            withContext(NonCancellable) {
                dao.setFile(id, file?.path, bytes)
                dao.setStatus(id, if (bytes > 0 && download == null) RecordingStatus.DONE else RecordingStatus.CANCELLED)
            }
            throw e
        } catch (e: Exception) {
            dao.setFile(id, file?.path, bytes)
            dao.setStatus(id, if (bytes > 0 && download == null) RecordingStatus.DONE else RecordingStatus.FAILED, e.message ?: t("Recording failed"))
        }
        return Result.success()
    }

    private fun foregroundInfo(r: RecordingEntity): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) manager?.createNotificationChannel(NotificationChannel(CHANNEL, t("Recordings"), NotificationManager.IMPORTANCE_LOW))
        val note = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher_foreground)
            .setContentTitle(if (r.url != null) tf("Downloading %s", r.title) else tf("Recording %s", r.title))
            .setContentText(r.channelName)
            .setOngoing(true)
            .build()
        val notificationId = 40_000 + (r.id % 10_000).toInt()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(notificationId, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(notificationId, note)
    }

    companion object {
        const val KEY_ID = "recording_id"
        const val TAG = "tiviate-recording"
        private const val CHANNEL = "recordings"
    }
}
