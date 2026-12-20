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
import kotlinx.coroutines.sync.Mutex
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

    /** The viewer's Drive with the saved sign-in (calls fail with SIGNED_OUT or KEY when there is none). */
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

    /** One upload at a time: a box has one uplink, and a recording may be several gigabytes. */
    internal val oneAtATime = Mutex()

    fun workName(id: Long) = "drive-upload:$id"

    /** A recording just ended ([RecordingWorker]): it goes to Drive when uploads are on. Downloads (films) stay on the box. */
    suspend fun onFinished(context: Context, id: Long) {
        val g = graph(context)
        val s = g.settings.settings.first()
        if (!s.recDrive || !signedIn(s)) return
        val r = g.db.recordings().get(id) ?: return
        if (r.status == RecordingStatus.DONE && r.url == null && r.path != null && !remote(r.path) && book(context).get(id) == null) enqueue(context, id)
    }

    /**
     * Uploads recording [id] as soon as there is a network: after the app closes or the box restarts too, as WorkManager
     * keeps the work. A dropped network waits for the network to come back, then carries on where Google says it is.
     */
    fun enqueue(context: Context, id: Long) {
        book(context).update(id) { (it ?: DriveUpload(DriveUpload.WAITING)).copy(state = DriveUpload.WAITING, reason = null) }
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName(id), ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<DriveUploadWorker>()
                .setInputData(workDataOf(DriveUploadWorker.KEY_ID to id))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .addTag(DriveUploadWorker.TAG).build(),
        )
    }

    /** The recording is being deleted ([Recordings.delete]): its upload stops and what is known about it goes. A file in Drive stays. */
    fun forget(context: Context, id: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(id))
        book(context).remove(id)
        progress(id, null)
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
        return null
    }

    /** A file in the Drive screen: to the Drive bin, and a recording on this box that played from it goes too. */
    suspend fun deleteFile(context: Context, url: String): Throwable? {
        val g = graph(context)
        try { folder(g.http, g.settings.settings.first()).delete(url) } catch (e: IOException) { return e }
        val book = book(context)
        val rows = g.db.recordings().observeAll().first().filter { r -> r.path == url || book.get(r.id)?.url == url }
        rows.forEach { r -> if (remote(r.path)) Recordings.delete(context, r.id) else book.remove(r.id) }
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
