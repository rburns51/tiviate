package app.tiviate.data.record

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.tiviate.BuildConfig
import app.tiviate.TiviateApp
import app.tiviate.data.EventLog
import app.tiviate.data.AppSettings
import app.tiviate.data.backup.DriveAuth
import app.tiviate.data.db.RecordingStatus
import app.tiviate.ui.t
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/**
 * The Google OAuth client a recordings sign-in uses. [builtIn]: the build's own (Sedate TV ships one, so viewers only
 * scan a QR code); otherwise the viewer's own key from Settings → Sync, as upstream Tiviate does for Sync.
 */
data class DriveClient(val id: String, val secret: String, val builtIn: Boolean)

/**
 * Recordings in the viewer's own Google Drive (Settings → Recording → Google Drive, off until the viewer signs in).
 * A recording is made on the box first; when it ends it is uploaded, and once Google confirms the whole file the box's
 * own copy is removed (unless "Keep a copy on this device" is on), so a small box holds only what is still uploading.
 * Recordings in Drive play from there, from any box signed in to the same Google account.
 */
object DriveRecordings {

    /** The build's own client, when it has one ([BuildConfig.GOOGLE_TV_CLIENT_ID], set outside the repository). */
    fun builtInClient(): DriveClient? =
        BuildConfig.GOOGLE_TV_CLIENT_ID.takeIf { it.isNotBlank() }?.let { DriveClient(it, BuildConfig.GOOGLE_TV_CLIENT_SECRET, true) }

    /** The client to sign in with now: the build's own first, else the viewer's own Sync key; null when there is neither. */
    fun clientForSignIn(s: AppSettings, builtIn: DriveClient? = builtInClient()): DriveClient? = builtIn ?: viewersOwn(s)

    /** The client the saved sign-in was given to (a token works only with its own client); null when that is gone. */
    fun clientOfSignIn(s: AppSettings, builtIn: DriveClient? = builtInClient()): DriveClient? {
        val id = s.recDriveClient ?: return null
        return builtIn?.takeIf { it.id == id } ?: viewersOwn(s)?.takeIf { it.id == id }
    }

    private fun viewersOwn(s: AppSettings): DriveClient? {
        val id = s.syncDriveClientId?.takeIf { it.isNotBlank() } ?: return null
        val secret = s.syncDriveClientSecret?.takeIf { it.isNotBlank() } ?: return null
        return DriveClient(id, secret, false)
    }

    fun auth(http: OkHttpClient, client: DriveClient) = DriveAuth(http, client.id, client.secret, DriveEndpoints.oauth, DriveAuth.FILE_SCOPE)

    fun signedIn(s: AppSettings): Boolean = !s.recDriveRefresh.isNullOrBlank()

    // --- Sedate TV (dvr-storage): "Where recordings are kept" ---

    /** The setting says Google Drive ([AppSettings.recDrive]; signing in turns it on, "This box only" turns it off). */
    fun chosen(s: AppSettings): Boolean = s.recDrive

    /**
     * Which sign-in an upload belongs to: a short hash of the sign-in and its client (never the token itself). A new
     * sign-in is a new value even for the same Google account, so an upload session is never carried across sign-ins.
     */
    fun accountOf(s: AppSettings): String? {
        val refresh = s.recDriveRefresh?.takeIf { it.isNotBlank() } ?: return null
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("${s.recDriveClient}|$refresh".toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    /** The viewer's Drive with the saved sign-in (calls fail with SIGNED_OUT or KEY when there is none). */
    /** Sedate TV (dvr-storage): the piece size and lag for uploads while recording (smaller in tests). */
    fun pieces(): Pair<Long, Long> = testing?.let { it.first.toLong() to 64L * 1024 } ?: (LiveUploader.CHUNK to LiveUploader.LAG)

    fun folder(http: OkHttpClient, s: AppSettings): DriveFolder {
        val client = clientOfSignIn(s)
        val tokens = DriveTokens(client?.let { auth(http, it) }, s.recDriveRefresh?.takeIf { it.isNotBlank() })
        val forTests = testing
        return if (forTests == null) DriveFolder(http, tokens) else DriveFolder(http, tokens, chunkBytes = forTests.first, sleep = forTests.second)
    }

    /** Tests only: smaller pieces and no real waits between tries. */
    @Volatile internal var testing: Pair<Int, suspend (Long) -> Unit>? = null

    /** A recording whose file is in Drive, not on the box (its row's path is a Drive address). */
    fun remote(path: String?): Boolean = path != null && (path.startsWith("http://") || path.startsWith("https://"))

    /** An address of a file in Google Drive. */
    fun inDrive(url: String?): Boolean =
        url?.toHttpUrlOrNull()?.host?.let { it == DriveEndpoints.api.toHttpUrlOrNull()?.host } == true

    /** What the player sends for [url]: a marker for a recording in the viewer's Drive, and nothing for any other address. */
    fun headersFor(http: OkHttpClient, s: AppSettings, url: String): Map<String, String> {
        if (!remote(url) || !signedIn(s)) return emptyMap()
        val folder = folder(http, s)
        return if (folder.owns(url)) folder.authHeaders() else emptyMap()
    }

    /**
     * For the player's own client: a fresh Google token on marked requests for a recording in the viewer's Drive (a
     * token lasts an hour, a recording may not), and nothing on any other request.
     */
    fun playbackAuth(context: Context): okhttp3.Interceptor = okhttp3.Interceptor { chain ->
        // Only the player's requests for a recording in Drive carry the marker: live TV and any Drive link in a playlist pass untouched.
        if (chain.request().header(DriveFolder.MARKER) == null) return@Interceptor chain.proceed(chain.request())
        val g = graph(context)
        val s = runBlocking { g.settings.settings.first() }
        folder(g.http, s).playbackAuth().intercept(chain)
    }

    // --- Upload state ---

    @Volatile private var bookHeld: DriveUploadBook? = null

    /** Every recording's upload state (a file in the no-backup folder). */
    fun book(context: Context): DriveUploadBook = bookHeld ?: synchronized(this) {
        bookHeld ?: DriveUploadBook(File(context.applicationContext.noBackupFilesDir, "drive-uploads.json")).also { bookHeld = it }
    }

    internal fun forgetBookForTests() { bookHeld = null }

    private val _progress = MutableStateFlow<Map<Long, Int>>(emptyMap())
    /** Uploads sending now: the recording's id and how far it is, in percent. */
    val progress: StateFlow<Map<Long, Int>> = _progress
    internal fun progress(id: Long, percent: Int?) = _progress.update { if (percent == null) it - id else if (it[id] == percent) it else it + (id to percent) }


    fun workName(id: Long) = "drive-upload:$id"

    /**
     * Sedate TV (dvr-storage): a recording just started ([RecordingWorker]). With Google Drive chosen it uploads while it
     * records; signed out, it is marked "On this box only" and goes up after the next sign-in. Downloads stay on the box.
     */
    suspend fun onStarted(context: Context, id: Long) {
        val g = graph(context)
        val s = g.settings.settings.first()
        if (!chosen(s)) return
        val r = g.db.recordings().get(id) ?: return
        if (r.url != null) return
        if (!signedIn(s)) { boxOnlySignedOut(context, id); return }
        if (book(context).get(id) == null) enqueue(context, id, replace = false)
    }

    /** A recording just ended ([RecordingWorker]): its upload (already under way, or not yet) carries on to the end. */
    suspend fun onFinished(context: Context, id: Long) {
        val g = graph(context)
        val s = g.settings.settings.first()
        if (!chosen(s)) return
        val r = g.db.recordings().get(id) ?: return
        if (r.status != RecordingStatus.DONE || r.url != null || r.path == null || remote(r.path)) return
        if (!signedIn(s)) { boxOnlySignedOut(context, id); return }
        val u = book(context).get(id)
        if (u == null) enqueue(context, id, replace = false)
        else if (u.state != DriveUpload.FAILED && u.state != DriveUpload.MOVED) {
            WorkManager.getInstance(context).enqueueUniqueWork(workName(id), ExistingWorkPolicy.KEEP, request(id))
        }
    }

    private fun boxOnlySignedOut(context: Context, id: Long) = book(context).update(id) {
        (it ?: DriveUpload(DriveUpload.FAILED)).copy(state = DriveUpload.FAILED, problem = DriveProblem.SIGNED_OUT.name, reason = text(DriveException(DriveProblem.SIGNED_OUT, "")))
    }

    /**
     * The viewer chose Google Drive (or signed in): every finished recording still only on this box goes up too, one
     * piece at a time, and the ones that stopped for the sign-in are tried again.
     */
    suspend fun chooseDrive(context: Context) {
        val g = graph(context)
        val book = book(context)
        g.db.recordings().observeAll().first()
            .filter { it.status == RecordingStatus.DONE && it.url == null && it.path != null && !remote(it.path) && it.bytes > 0 }
            .filter { book.get(it.id).let { u -> u == null || u.state == DriveUpload.FAILED && u.problem != DriveProblem.MISMATCH.name } }
            .forEach { enqueue(context, it.id, replace = false) }
        retry(context, RecordingStorage.Trigger.SIGNED_IN)
    }

    /** Uploads due again on [trigger] ([RecordingStorage.due]) are queued (a running one is left running). */
    suspend fun retry(context: Context, trigger: RecordingStorage.Trigger) {
        val g = graph(context)
        val s = g.settings.settings.first()
        val book = book(context)
        for (id in RecordingStorage.due(book.all.value, trigger, System.currentTimeMillis())) {
            val u = book.get(id) ?: continue
            if (u.state != DriveUpload.DISCARD && (!chosen(s) || !signedIn(s))) continue
            if (u.state == DriveUpload.FAILED) book.update(id) { it?.copy(state = DriveUpload.WAITING, reason = null) }
            WorkManager.getInstance(context).enqueueUniqueWork(workName(id), ExistingWorkPolicy.KEEP, request(id))
        }
    }

    /** Playback of [id] ended: a box copy kept only because it was being watched goes now. */
    fun playbackEnded(context: Context, id: Long) {
        if (book(context).get(id)?.md5 != null) releaseBoxCopy(context, id)
    }

    /** The box copy of [id], confirmed in Drive, goes: the upload work checks Drive's copy once more first. */
    fun releaseBoxCopy(context: Context, id: Long) {
        if (book(context).get(id)?.state != DriveUpload.UPLOADED) return
        runCatching { WorkManager.getInstance(context).enqueueUniqueWork(workName(id), ExistingWorkPolicy.KEEP, request(id)) }
    }

    /**
     * At app start (after a kill or a reboot): uploads under way carry on, leftovers are cleaned; once a day the ones
     * that stopped are tried again; a new sign-in tries the ones that stopped for it. Waits a little, out of playback's way.
     */
    fun start(app: TiviateApp) {
        val g = app.graph
        g.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(20_000)
            runCatching {
                retry(app, RecordingStorage.Trigger.APP_START)
                WorkManager.getInstance(app).enqueueUniquePeriodicWork(
                    DriveRetryWorker.NAME, androidx.work.ExistingPeriodicWorkPolicy.KEEP,
                    androidx.work.PeriodicWorkRequestBuilder<DriveRetryWorker>(1, TimeUnit.DAYS)
                        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build(),
                )
            }.onFailure { EventLog.note("Recording", "storage start: ${it.javaClass.simpleName}") }
            var seen: String? = accountOf(g.settings.settings.first())
            g.settings.settings.map { accountOf(it) }.distinctUntilChanged().collect { account ->
                if (account != null && account != seen) runCatching { retry(app, RecordingStorage.Trigger.SIGNED_IN) }
                seen = account
            }
        }
    }

    /**
     * Uploads recording [id] as soon as there is a network: after the app closes or the box restarts too, as WorkManager
     * keeps the work. A dropped network waits for the network to come back, then carries on where Google says it is.
     */
    fun enqueue(context: Context, id: Long, replace: Boolean = true) {
        book(context).update(id) { (it ?: DriveUpload(DriveUpload.WAITING)).copy(state = if (it?.state == DriveUpload.FAILED || it == null) DriveUpload.WAITING else it.state, reason = null) }
        WorkManager.getInstance(context).enqueueUniqueWork(workName(id), if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request(id))
    }

    private fun request(id: Long) = OneTimeWorkRequestBuilder<DriveUploadWorker>()
        .setInputData(workDataOf(DriveUploadWorker.KEY_ID to id))
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
        .addTag(DriveUploadWorker.TAG).build()

    /**
     * The recording is being deleted ([Recordings.delete]): its upload stops and what is known about it goes. A copy
     * confirmed in Drive stays (the viewer's Delete bins it first, [deleteRecording]); a half-made one is ended and binned
     * (Sedate TV, dvr-storage), now if Google can be reached, else at the next app start or daily check.
     */
    fun forget(context: Context, id: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        val book = book(context)
        val left = book.get(id)
        book.remove(id)
        progress(id, null)
        if (left == null || left.state == DriveUpload.MOVED || left.state == DriveUpload.UPLOADED) return
        if (left.session == null && left.fileId == null && left.token == null) return
        val g = graph(context)
        g.appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = runCatching { LiveUploader.discard(folder(g.http, g.settings.settings.first()), left) }.isSuccess
            if (!ok) book.update(id) { left.copy(state = DriveUpload.DISCARD) }
        }
    }

    /**
     * The viewer's Delete in Recordings: its file in Drive (if it has one) goes to the Drive bin first, then the recording
     * and its file on the box. When Drive can't be reached the recording stays, so its file in Drive isn't left behind
     * unseen; returns why. Deleting without the viewer (automatic deletion) uses [Recordings.delete], which never
     * touches Drive.
     */
    suspend fun deleteRecording(context: Context, id: Long): Throwable? {
        val g = graph(context)
        val r = g.db.recordings().get(id) ?: return null
        val inDrive = r.path?.takeIf { remote(it) } ?: book(context).get(id)?.takeIf { it.state == DriveUpload.UPLOADED || it.state == DriveUpload.MOVED }?.url
        if (inDrive != null) {
            val s = g.settings.settings.first()
            if (!signedIn(s)) return DriveException(DriveProblem.SIGNED_OUT, "not signed in")
            try { folder(g.http, s).delete(inDrive) } catch (e: DriveException) { if (e.problem != DriveProblem.NOT_FOUND) return e }
        }
        Recordings.delete(context, id)
        // Sedate TV (dvr-storage): room in Drive again: uploads that stopped because it was full try again.
        if (inDrive != null) runCatching { retry(context, RecordingStorage.Trigger.DRIVE_FREED) }
        return null
    }

    /** A file in the Drive screen: to the Drive bin, and a recording on this box that played from it goes too. */
    suspend fun deleteFile(context: Context, url: String): Throwable? {
        val g = graph(context)
        try { folder(g.http, g.settings.settings.first()).delete(url) } catch (e: IOException) { return e }
        val book = book(context)
        val rows = g.db.recordings().observeAll().first().filter { r -> r.path == url || book.get(r.id)?.url == url }
        rows.forEach { r -> if (remote(r.path)) Recordings.delete(context, r.id) else book.remove(r.id) }
        runCatching { retry(context, RecordingStorage.Trigger.DRIVE_FREED) }
        return null
    }

    /** A failure in the viewer's words. */
    fun text(e: Throwable): String = when (e) {
        is DriveException -> when (e.problem) {
            DriveProblem.SIGNED_OUT -> t("Sign in to Google Drive in Settings → Recording.")
            DriveProblem.REVOKED -> t("Google Drive no longer accepts the sign-in. Sign in again in Settings → Recording.")
            DriveProblem.KEY -> t("Google refused this app's key. Sign in again in Settings → Recording.")
            DriveProblem.API_OFF -> t("The Google Drive API is turned off for this app's key.")
            DriveProblem.FULL -> t("Your Google Drive is full.")
            DriveProblem.NOT_FOUND -> t("The file is no longer in Google Drive.")
            DriveProblem.NOT_OURS -> t("This file was not made by this app, so it is left alone.")
            DriveProblem.LIMIT, DriveProblem.DAILY_LIMIT -> t("Google Drive asked to wait. The upload tries again later.")
            DriveProblem.SERVER, DriveProblem.REFUSED -> t("Google Drive had a problem. Try again later.")
            DriveProblem.NETWORK -> t("Google Drive could not be reached.")
            DriveProblem.MISMATCH -> t("The copy in Google Drive did not match the one on this box.")
        }
        is LocalFileGone -> t("The file is no longer on this device.")
        is UploadStopped -> t("Google Drive could not be reached.")
        else -> t("The upload failed.")
    }

    private fun graph(context: Context) = (context.applicationContext as TiviateApp).graph
}
