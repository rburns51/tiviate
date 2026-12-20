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
                playlistId = channel.playlistId, stableKey = channel.stableKey, channelName = channel.name, title = GuideTitle.plain(title), // Sedate box-fixes (P4)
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

    /** Recordings whose worker is running in this process now. A "recording" row not in it was cut short. */
    internal val running: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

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

    /** Sedate TV: recordings the viewer made longer while they ran: id to the new end. The recorder asks at each check. */
    internal val later: MutableMap<Long, Long> = java.util.concurrent.ConcurrentHashMap()

    /** The end of recording [id]: [stopMs] as it started with, or the later end the viewer has since asked for. */
    internal fun endOf(id: Long, stopMs: Long): Long = maxOf(stopMs, later[id] ?: stopMs)

    /** Sedate TV: a recording that is running (or still to come) goes on until [stopMs]; an earlier time changes nothing. */
    suspend fun extend(context: Context, id: Long, stopMs: Long) {
        val dao = (context.applicationContext as TiviateApp).graph.db.recordings()
        val r = dao.get(id) ?: return
        if (stopMs <= r.stopMs) return
        later[id] = stopMs
        dao.setStop(id, stopMs)
    }

    /** Stops a recording that is running (the file is kept) or calls off one still to come. */
    suspend fun stop(context: Context, id: Long) {
        val graph = (context.applicationContext as TiviateApp).graph
        val r = graph.db.recordings().get(id) ?: return
        if (r.status == RecordingStatus.SCHEDULED) graph.db.recordings().setStatus(id, RecordingStatus.CANCELLED)
        // A run cut short (the app was closed) has no worker to end the row: without this it would say Recording for ever.
        val cutShort = r.status == RecordingStatus.RECORDING && id !in running
        if (!cutShort) stopping += id // a queued download ends at its next progress (cancelling its work would cancel the rest of the queue)
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        if (cutShort) endCutShort(graph.db.recordings(), r, r.path?.let(::File), RecordingStatus.CANCELLED)
    }

    /**
     * Ends a recording whose run was cut short (the system closed the app, an update, a restart): it keeps what
     * [file] holds; with nothing saved (or a download only partly saved) it ends as [empty], failed for [why].
     */
    internal suspend fun endCutShort(dao: app.tiviate.data.db.RecordingDao, r: RecordingEntity, file: File?, empty: String, why: String? = null) {
        val bytes = file?.takeIf { it.isFile }?.length() ?: 0L
        dao.setFile(r.id, file?.takeIf { it.isFile }?.path ?: r.path, bytes)
        if (bytes > 0 && r.url == null) {
            dao.setStatus(r.id, RecordingStatus.DONE)
            // Sedate box-fixes (P4): its real length ends where its file was last written.
            file?.lastModified()?.takeIf { it > r.startMs }?.let { dao.endedEarly(r.id, it) }
        } else dao.setStatus(r.id, empty, if (empty == RecordingStatus.FAILED) why ?: t("Recording failed") else null)
    }

    /**
     * Readies the MPEG-TS file of a recording cut short to go on: the last write may have stopped inside a 188-byte
     * packet, so the file is cut back to a multiple of 188 bytes, which drops that partial packet. Returns the bytes it keeps.
     */
    internal fun trimToPackets(file: File): Long {
        val keep = file.length() / TS_PACKET * TS_PACKET
        java.io.RandomAccessFile(file, "rw").use { it.setLength(keep) }
        return keep
    }

    private const val TS_PACKET = 188L

    /** Removes a recording and its file. */
    suspend fun delete(context: Context, id: Long) {
        val graph = (context.applicationContext as TiviateApp).graph
        val r = graph.db.recordings().get(id) ?: return
        stopping += id
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        // Sedate TV: its upload to Google Drive stops; a file already in Drive stays (DriveRecordings.deleteRecording removes it).
        DriveRecordings.forget(context, id)
        r.path?.takeUnless { DriveRecordings.remote(it) }?.let { runCatching { File(it).delete() } }
        graph.db.recordings().delete(id)
    }

    fun workName(id: Long) = "record:$id"

    /** Sedate TV (watch while recording): where the growing lists of recordings in progress are kept. */
    fun listRoot(context: Context): File = File(context.noBackupFilesDir, "recording-lists")

    /**
     * "News - News at Ten - 2026-11-20 21-00 (42)" → a file name that every file system accepts. The row's id makes it
     * the recording's own (two recordings in one minute, or a season's episodes all starting at once, would share one
     * file); a long channel and title are cut, by UTF-8 bytes as file systems count them, to leave the date and id whole.
     * The channel (a series' name for an episode) is cut first, so the title or episode still shows.
     */
    internal fun fileName(r: RecordingEntity): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.ROOT).format(Date(r.startMs))
        val end = " - $date (${r.id})"
        val head = "${cutToBytes(GuideTitle.plain(r.channelName), CHANNEL_BYTES).trim()} - ${GuideTitle.plain(r.title)}".replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_")
        return cutToBytes(head, NAME_BYTES - end.toByteArray(Charsets.UTF_8).size).trim() + end
    }

    /** The longest name, leaving room for the extension within the 255 bytes file systems allow. */
    private const val NAME_BYTES = 240
    private const val CHANNEL_BYTES = 80

    /** The start of [text] that fits in [max] UTF-8 bytes, never cutting a character (or a surrogate pair) in two. */
    private fun cutToBytes(text: String, max: Int): String {
        var bytes = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            bytes += when { cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }
            if (bytes > max) break
            i += Character.charCount(cp)
        }
        return text.substring(0, i)
    }
}

/** A queued download the viewer stopped ([Recordings.stop]). */
internal class StoppedByViewer : Exception()

/** Runs one recording in the foreground (a notification shows while it records). */
class RecordingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_ID, -1)
        // Its worker is still running here (stopped by the system but not yet out of a blocking read): it is left to it.
        if (!Recordings.running.add(id)) return Result.success()
        try {
            return record(id)
        } finally {
            Recordings.running -= id
            Recordings.later -= id
            // Sedate TV: a finished recording goes to Google Drive when uploads are on.
            withContext(NonCancellable) { runCatching { DriveRecordings.onFinished(applicationContext, id) } }
        }
    }

    private suspend fun record(id: Long): Result {
        val graph = (applicationContext as TiviateApp).graph
        val dao = graph.db.recordings()
        val r = dao.get(id) ?: return Result.success()
        // Still "recording": the run was cut short (the system closed the app, an update, a restart) and WorkManager runs it again.
        // A recording goes on in the same file; a download starts over (a partly saved film is of no use).
        val resuming = r.status == RecordingStatus.RECORDING && r.url == null
        if (r.status != RecordingStatus.SCHEDULED && r.status != RecordingStatus.RECORDING) return Result.success()
        val earlier = if (resuming) earlierFile(r, graph.settings.settings.first().recordingFolder) else null
        // Over by now, or an .mp4 (fMP4 can't simply be added to): it ends with what was saved.
        if (resuming && (System.currentTimeMillis() >= r.stopMs || (earlier != null && earlier.extension != "ts"))) {
            Recordings.endCutShort(dao, r, earlier, RecordingStatus.FAILED)
            return Result.success()
        }
        // What the run cut short saved stays; the rest is added after it. A file that can't be written to now
        // (a read-only or remounted drive) ends the recording with what was saved.
        val before = if (earlier == null) 0L else runCatching { Recordings.trimToPackets(earlier) }.getOrElse {
            Recordings.endCutShort(dao, r, earlier, RecordingStatus.FAILED)
            return Result.success()
        }
        // A download (a film's or an episode's own link) has no channel and no end time.
        val download = r.url
        // It can't go on: a recording cut short still keeps what it saved.
        val fail: suspend (String) -> Unit = { why -> if (resuming) Recordings.endCutShort(dao, r, earlier, RecordingStatus.FAILED, why) else dao.setStatus(id, RecordingStatus.FAILED, why) }
        val channel = if (download != null) null else {
            if (System.currentTimeMillis() >= r.stopMs) { fail(t("The programme was over before the recording could start")); return Result.success() }
            val c = graph.db.channels().byKey(r.playlistId, r.stableKey)
                ?: run { fail(t("The channel is no longer in the playlist")); return Result.success() }
            if (app.tiviate.player.DrmSupport.unrecordable(c)) {
                fail(t("Protected (DRM) and DASH channels can't be recorded"))
                return Result.success()
            }
            c
        }
        val playlist = graph.playlists.get(r.playlistId)
        val settings = graph.settings.settings.first()
        runCatching { setForeground(foregroundInfo(r)) } // without it the system may stop long recordings
        dao.setStatus(id, RecordingStatus.RECORDING)
        // Sedate TV (dvr-storage): room on the box first, then (Google Drive chosen) the upload while it records.
        if (download == null) runCatching { BoxSpace.check(applicationContext); DriveRecordings.onStarted(applicationContext, id) }
        val dir = Recordings.folder(applicationContext, settings.recordingFolder)
        // Sedate TV (watch while recording): a growing list beside the file, so Recordings can play it while it records.
        val lists = Recordings.listRoot(applicationContext)
        runCatching { RecordingList.cleanUp(lists, Recordings.running, System.currentTimeMillis()) }
        val list = if (download == null) RecordingList(RecordingList.dir(lists, id)) else null
        // Sedate TV (dvr-connection): the connection it holds, and the account's limit, so the player can say so.
        if (channel != null) {
            val limit = runCatching { kotlinx.coroutines.withTimeoutOrNull(5_000) { graph.playlists.xtreamAccount(r.playlistId)?.maxConnections } }.getOrNull()
            RecordingConnections.hold(id, r.playlistId, channel.streamUrl, limit)
        }
        var file: File? = earlier
        var bytes = before
        var endedHere = false // Sedate box-fixes (P4): the recording ended in this run (see endedEarly below)
        var lastSaved = 0L
        // Sedate TV: what earlier passes saved (RecordingResume: the stream went away and came back), and whether the row says it waits.
        var base = before
        var waiting = false
        // Sedate TV (playback-fix): the finished file gets its cut index (RecordingIndex) before its row says it ended, so an
        // upload sends file and index together, and the size saved is the file's.
        val seal = {
            if (list != null) {
                runCatching { list.seal() }.onFailure { app.tiviate.data.EventLog.note("Recording", "index not written: ${it.javaClass.simpleName}") }
                file?.takeIf { it.isFile }?.let { bytes = it.length() }
            }
        }
        try {
            val open = { ext: String ->
                // A file to go on in: the one a run cut short saved to, or this run's own before the stream went away.
                val going = earlier ?: file?.takeIf { it.isFile && it.length() > 0 }
                if (going != null) {
                    if (ext != "ts") throw java.io.IOException(t("Recording failed")) // the channel changed format: what was saved stays
                    java.io.FileOutputStream(going, true).buffered(256 * 1024).also { list?.start(going.toURI().toString(), going.length()) }
                } else {
                    File(dir, "${Recordings.fileName(r)}.$ext").also { file = it }.let { f -> f.outputStream().buffered(256 * 1024).also { list?.start(f.toURI().toString()) } }
                }
            }
            val onProgress = { total: Long ->
                bytes = base + total // first: what was just written counts when the viewer stops it
                if (waiting) { waiting = false; kotlinx.coroutines.runBlocking { dao.setStatus(id, RecordingStatus.RECORDING) } }
                if (id in Recordings.stopping) throw StoppedByViewer()
                val now = System.currentTimeMillis()
                if (now - lastSaved > 5_000) { lastSaved = now; kotlinx.coroutines.runBlocking { dao.setFile(id, file?.path, bytes) } }
            }
            bytes = before + if (download != null) {
                StreamRecorder(graph.http).download(download, playlist?.userAgent ?: settings.defaultUserAgent ?: HttpClients.defaultUserAgent, emptyMap(), open, onProgress)
            } else {
                // Sedate TV: the stream lost for longer than the recorder's own retries is waited for until the end (RecordingResume).
                RecordingResume.untilTheEnd(
                    r.stopMs, later = { Recordings.endOf(id, it) }, online = { RecordingResume.online(applicationContext) }, pause = { kotlinx.coroutines.delay(it) },
                    onDrop = {
                        base = file?.takeIf { f -> f.isFile && f.extension == "ts" }?.let { f -> runCatching { Recordings.trimToPackets(f) }.getOrNull() } ?: bytes
                        bytes = base
                        waiting = true
                        dao.setFile(id, file?.path, bytes)
                        dao.setStatus(id, RecordingStatus.RECORDING, t("Waiting for the stream to come back"))
                    },
                ) {
                    StreamRecorder(graph.http, later = { Recordings.endOf(id, it) }).record(
                        url = channel!!.streamUrl,
                        userAgent = channel.userAgent ?: playlist?.userAgent ?: app.tiviate.data.stalker.StalkerLinks.userAgent(channel.streamUrl) ?: settings.defaultUserAgent ?: HttpClients.defaultUserAgent,
                        headers = channel.requestHeaders(),
                        untilMs = r.stopMs,
                        open = open,
                        onProgress = onProgress,
                        list = list,
                    ) + base - before
                }
            }
            seal()
            dao.setFile(id, file?.path, bytes)
            dao.setStatus(id, if (bytes > 0) RecordingStatus.DONE else RecordingStatus.FAILED, if (bytes > 0) null else t("Nothing was received from the channel"))
            endedHere = true
        } catch (e: StoppedByViewer) {
            endedHere = true
            // Stopped: it ends here (a queued download's queue goes on); a recording keeps what it has.
            Recordings.stopping -= id
            seal()
            dao.setFile(id, file?.path, bytes)
            dao.setStatus(id, if (bytes > 0 && download == null) RecordingStatus.DONE else RecordingStatus.CANCELLED)
        } catch (e: CancellationException) {
            // Stopped by the viewer: what was recorded stays (a download stopped halfway isn't done).
            endedHere = id in Recordings.stopping
            withContext(NonCancellable) {
                seal()
                dao.setFile(id, file?.path, bytes)
                dao.setStatus(id, if (bytes > 0 && download == null) RecordingStatus.DONE else RecordingStatus.CANCELLED)
            }
            throw e
        } catch (e: Exception) {
            seal()
            dao.setFile(id, file?.path, bytes)
            dao.setStatus(id, if (bytes > 0 && download == null) RecordingStatus.DONE else RecordingStatus.FAILED, e.message ?: t("Recording failed"))
        } finally {
            // Sedate TV: a player on the growing list plays to its end; the connection is no longer this recording's.
            runCatching { list?.finish() }
            RecordingConnections.release(id)
            // Sedate box-fixes (P4): stopped early ("Stop recording", the stream gone): the list showed the planned length
            // (54:25 for a 2 minute recording).
            // Only when it ended here for good (done, or stopped by the viewer): a run the system cut short goes on later.
            if (endedHere && download == null && bytes > 0) withContext(NonCancellable) { runCatching { dao.endedEarly(id, System.currentTimeMillis()) } }
        }
        return Result.success()
    }

    /** The file a recording cut short was saving to: its stored path, or (cut short before that was saved) its usual name. */
    private fun earlierFile(r: RecordingEntity, folder: String?): File? {
        r.path?.let { return File(it).takeIf { f -> f.isFile } }
        val dir = Recordings.folder(applicationContext, folder)
        return listOf("ts", "mp4").map { File(dir, "${Recordings.fileName(r)}.$it") }.firstOrNull { it.isFile }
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
