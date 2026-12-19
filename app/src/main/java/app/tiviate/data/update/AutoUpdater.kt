package app.tiviate.data.update

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.tiviate.BuildConfig
import app.tiviate.TiviateApp
import app.tiviate.data.EventLog
import app.tiviate.data.db.RecordingStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * "Install updates automatically" (Sedate TV; Settings → About → Updates). The decisions are [AutoUpdatePolicy]'s; this
 * object reads the device and carries them out:
 *
 * - A WorkManager job, twice a day and only on an unmetered network, asks GitHub for the newest release (the same
 *   request as [UpdateChecker]) and downloads its APK into the app's own files.
 * - The APK is checked before it is kept: the same package, signed by exactly the same certificates as the installed
 *   app, a higher version code, and the version the release's tag says ([ApkCheck]).
 * - It is installed through a PackageInstaller session. Android 12+ completes it without asking (the app updating itself,
 *   with UPDATE_PACKAGES_WITHOUT_USER_ACTION), a few minutes after the app leaves the screen, never while sound plays in
 *   the background or a recording runs or starts soon. Android 7 to 11 always ask; the question can be shown only while
 *   the app is on screen, so it comes when the app starts, before a channel plays.
 * - Everything fails quietly: a failure is logged, and the job is tried again after 30 minutes, then twice as long each
 *   time, up to a day.
 */
object AutoUpdater {
    private const val PERIODIC = "sedate-auto-update"
    private const val RETRY = "sedate-auto-update-retry"
    private const val IDLE_INSTALL = "sedate-auto-update-install"
    /** The app has to stay out of sight this long before a background install (a quick look at another app is not idle). */
    private const val IDLE_DELAY_MIN = 5L
    private const val REOPEN_WITHIN_MS = 10 * 60_000L

    private val visible = AtomicInteger(0)
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Int>>()

    /** Called once from [TiviateApp.onCreate]. */
    fun init(app: TiviateApp) {
        if (!BuildConfig.SELF_UPDATE) return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { visible.incrementAndGet() }
            override fun onActivityStopped(activity: Activity) {
                if (visible.decrementAndGet() <= 0 && !activity.isChangingConfigurations) {
                    visible.set(0)
                    if (Store(app).readyVersion != null) scheduleIdleInstall(app)
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        // The setting turns the twice-daily job on and off.
        app.graph.appScope.launch(Dispatchers.IO) {
            app.graph.settings.settings.map { it.checkUpdates && it.autoInstallUpdates }.distinctUntilChanged().collect { on ->
                runCatching { if (on) schedule(app) else cancel(app) }
            }
        }
    }

    private val unmetered = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()

    private fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<AutoUpdateWorker>(AutoUpdatePolicy.CHECK_EVERY_MS, TimeUnit.MILLISECONDS)
            .setConstraints(unmetered)
            .setInitialDelay(10, TimeUnit.MINUTES) // not in the first minutes after a start, when the app loads its guide
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun cancel(context: Context) {
        WorkManager.getInstance(context).apply { cancelUniqueWork(PERIODIC); cancelUniqueWork(RETRY); cancelUniqueWork(IDLE_INSTALL) }
    }

    private fun scheduleRetry(context: Context, delayMs: Long) {
        val request = OneTimeWorkRequestBuilder<AutoUpdateWorker>().setConstraints(unmetered)
            .setInitialDelay(delayMs.coerceAtLeast(60_000L), TimeUnit.MILLISECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork(RETRY, ExistingWorkPolicy.REPLACE, request)
    }

    private fun scheduleIdleInstall(context: Context) {
        if (Build.VERSION.SDK_INT < AutoUpdatePolicy.QUIET_MIN_SDK) return
        val request = OneTimeWorkRequestBuilder<AutoUpdateWorker>()
            .setInputData(workDataOf(AutoUpdateWorker.KEY_INSTALL_ONLY to true))
            .setInitialDelay(IDLE_DELAY_MIN, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniqueWork(IDLE_INSTALL, ExistingWorkPolicy.REPLACE, request)
    }

    /** "Install unknown apps" for this app (Android 8+); before that the system asks at each install. */
    fun mayInstallApps(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** Opens the page where the viewer allows this app to install apps (Fire OS keeps it in Developer options). */
    fun askInstallPermission(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val pages = listOf(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        )
        for (page in pages) if (runCatching { context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) break
    }

    /** The quiet updater looks after updates here, so the "Version X is available" dialog is not needed. */
    fun handlesUpdates(context: Context, s: app.tiviate.data.AppSettings): Boolean =
        BuildConfig.SELF_UPDATE && s.checkUpdates && s.autoInstallUpdates && mayInstallApps(context)

    private fun canReopen(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(context)

    private fun unmeteredNow(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.activeNetwork != null && !cm.isActiveNetworkMetered
    }.getOrDefault(false)

    internal suspend fun state(context: Context): AutoUpdateState {
        val graph = (context.applicationContext as TiviateApp).graph
        val s = graph.settings.settings.first()
        val store = Store(context)
        val now = System.currentTimeMillis()
        val active = runCatching { graph.db.recordings().observeActive().first() }.getOrDefault(emptyList())
        val early = app.tiviate.data.record.Recordings.earlyMs(s)
        return AutoUpdateState(
            enabled = BuildConfig.SELF_UPDATE && s.checkUpdates && s.autoInstallUpdates,
            sdk = Build.VERSION.SDK_INT,
            mayInstallApps = mayInstallApps(context),
            nowMs = now,
            lastCheckAt = store.lastCheckAt,
            failures = store.failures,
            lastFailureAt = store.lastFailureAt,
            readyVersion = store.readyVersion?.takeIf { store.readyFile(context)?.exists() == true },
            readySince = store.readySince,
            currentVersion = BuildConfig.VERSION_NAME,
            skipped = s.skippedUpdate,
            declinedAt = store.declinedAt,
            quietRefused = store.quietRefused,
            appVisible = visible.get() > 0,
            backgroundPlaying = app.tiviate.player.BackgroundPlayback.running,
            // A worker recording now, or a "recording" row still inside its time (one cut short is started again).
            recordingRunning = app.tiviate.data.record.Recordings.running.isNotEmpty() ||
                active.any { it.status == RecordingStatus.RECORDING && it.stopMs > now },
            nextRecordingAt = active.filter { it.status == RecordingStatus.SCHEDULED && it.stopMs > now }.minOfOrNull { it.startMs - early },
            unmetered = unmeteredNow(context),
            canReopen = canReopen(context),
        )
    }

    /** The job: check and download when due, then install if the app is out of sight (Android 12+). */
    internal suspend fun run(context: Context, installOnly: Boolean) {
        val store = Store(context)
        store.dropIfStale(context)
        if (!installOnly) {
            val s = state(context)
            if (AutoUpdatePolicy.shouldCheck(s)) {
                try {
                    val downloaded = checkAndDownload(context, store)
                    // An install that keeps failing keeps its backoff: only a fresh download or "nothing new" resets it.
                    if (downloaded || store.readyVersion == null) store.succeeded()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed(context, store, "update check or download failed: ${e.message}")
                    return
                }
            }
        }
        val s = state(context)
        if (AutoUpdatePolicy.whenIdle(s) == InstallWay.QUIET) {
            val apk = store.readyFile(context) ?: return
            if (!verified(context, apk, s.readyVersion ?: return)) { store.reject(context); return }
            EventLog.note("Update", "installing ${s.readyVersion} in the background")
            runCatching { commit(context, apk, InstallWay.QUIET) }.onFailure { failed(context, store, "install failed: ${it.message}") }
        } else if (AutoUpdatePolicy.busy(s) && s.readyVersion != null && s.enabled && !s.appVisible && Build.VERSION.SDK_INT >= AutoUpdatePolicy.QUIET_MIN_SDK) {
            // Busy (a recording, sound in the background): look again later, without counting it as a failure.
            scheduleIdleInstall(context)
        }
    }

    /** True when a new update was downloaded and kept. */
    private suspend fun checkAndDownload(context: Context, store: Store): Boolean {
        val graph = (context.applicationContext as TiviateApp).graph
        val s = graph.settings.settings.first()
        store.lastCheckAt = System.currentTimeMillis()
        val release = UpdateChecker.latest(graph.http, s.testBuilds) ?: error("no answer from GitHub")
        if (!AutoUpdatePolicy.shouldDownload(release.version, BuildConfig.VERSION_NAME, s.skippedUpdate, s.testBuilds, store.readyVersion, store.rejectedVersion)) return false
        if (!unmeteredNow(context)) error("not on an unmetered network")
        val dir = File(context.filesDir, "auto-update").apply { mkdirs() }
        val needed = if (release.apkSize > 0) release.apkSize * 2 else 200L * 1024 * 1024
        check(StatFs(dir.path).availableBytes > needed) { "not enough space" }
        val part = File(dir, "download.part")
        graph.http.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            resp.body.byteStream().use { input -> part.outputStream().use { input.copyTo(it, 64 * 1024) } }
        }
        if (release.apkSize > 0) check(part.length() == release.apkSize) { "incomplete download" }
        val apk = File(dir, "update-" + release.version.replace(Regex("[^0-9A-Za-z._-]"), "_") + ".apk")
        dir.listFiles()?.filter { it != part }?.forEach { it.delete() }
        check(part.renameTo(apk)) { "couldn't keep the download" }
        val verdict = verdict(context, apk, release.version)
        if (verdict != ApkVerdict.OK) {
            apk.delete()
            store.rejectedVersion = release.version
            EventLog.note("Update", "${release.version} not kept: $verdict")
            return false
        }
        store.ready(release.version, apk.path)
        EventLog.note("Update", "${release.version} downloaded and checked")
        return true
    }

    private fun failed(context: Context, store: Store, why: String) {
        store.failed()
        EventLog.note("Update", why)
        scheduleRetry(context, AutoUpdatePolicy.retryDelay(store.failures))
    }

    private fun verified(context: Context, apk: File, version: String): Boolean = verdict(context, apk, version) == ApkVerdict.OK

    internal fun verdict(context: Context, apk: File, version: String): ApkVerdict = runCatching {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val installed = facts(pm.getPackageInfo(context.packageName, flags))
        ApkCheck.verdict(installed ?: return@runCatching ApkVerdict.UNREADABLE, facts(pm.getPackageArchiveInfo(apk.path, flags)), version)
    }.getOrDefault(ApkVerdict.UNREADABLE)

    private fun facts(info: PackageInfo?): ApkFacts? {
        info ?: return null
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.signingInfo?.apkContentsSigners
            else @Suppress("DEPRECATION") info.signatures
        val sha = MessageDigest.getInstance("SHA-256")
        val signers = signatures.orEmpty().map { sig -> sha.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
        return ApkFacts(info.packageName, PackageInfoCompat.getLongVersionCode(info), info.versionName, signers)
    }

    /**
     * As the app starts (AppRoot, before a channel plays): installs a waiting update when [AutoUpdatePolicy.atStart]
     * says so, and waits for Android's answer. Returns when there is nothing to do, or the install failed or was
     * cancelled; when it works, Android closes the app and the new version opens again where it can.
     */
    suspend fun atStart(context: Context, openingChannel: Boolean) {
        if (!BuildConfig.SELF_UPDATE) return
        runCatching {
            val app = context.applicationContext
            val s = withContext(Dispatchers.IO) { state(app) }
            val way = AutoUpdatePolicy.atStart(s, openingChannel)
            if (way == InstallWay.NONE) return
            val store = Store(app)
            val apk = store.readyFile(app) ?: return
            if (!withContext(Dispatchers.IO) { verified(app, apk, s.readyVersion ?: return@withContext false) }) { store.reject(app); return }
            if (s.canReopen) store.reopenRequestedAt = System.currentTimeMillis()
            EventLog.note("Update", "installing ${s.readyVersion} at start ($way)")
            val answer = CompletableDeferred<Int>()
            val id = withContext(Dispatchers.IO) { commit(app, apk, way, answer) }
            // The quiet install closes the app within seconds; a confirmation waits for the viewer.
            withTimeoutOrNull(if (way == InstallWay.QUIET) 90_000L else 10 * 60_000L) { answer.await() }
            waiting.remove(id)
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; EventLog.note("Update", "install at start failed: ${it.message}") }
    }

    private fun commit(context: Context, apk: File, way: InstallWay, answer: CompletableDeferred<Int>? = null): Int {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            // Sessions default to internal storage, which fails for an app moved to adopted storage.
            setInstallLocation(PackageInfo.INSTALL_LOCATION_AUTO)
            if (way == InstallWay.QUIET && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        answer?.let { waiting[id] = it }
        try {
            installer.openSession(id).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { out -> input.copyTo(out); session.fsync(out) }
                }
                val intent = Intent(context, AutoUpdateResultReceiver::class.java).putExtra(AutoUpdateResultReceiver.EXTRA_WAY, way.name)
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            waiting.remove(id)
            throw e
        }
        return id
    }

    /** Android's answer to a session ([AutoUpdateResultReceiver]). */
    internal fun answered(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val way = runCatching { InstallWay.valueOf(intent.getStringExtra(AutoUpdateResultReceiver.EXTRA_WAY).orEmpty()) }.getOrDefault(InstallWay.QUIET)
        val store = Store(context)
        val done = { waiting.remove(id)?.complete(status) }
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> done()
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (way == InstallWay.QUIET || confirm == null ||
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure
                ) {
                    // This TV wants the viewer's OK even for a quiet install: drop it, and ask at the next start instead.
                    runCatching { context.packageManager.packageInstaller.abandonSession(id) }
                    if (way == InstallWay.QUIET) store.quietRefused = true
                    store.reopenRequestedAt = 0
                    EventLog.note("Update", "Android asked for confirmation ($way)")
                    done()
                }
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                store.declinedAt = System.currentTimeMillis()
                store.reopenRequestedAt = 0
                done()
            }
            else -> {
                store.reopenRequestedAt = 0
                // The APK itself is the problem (another key, damaged, a conflict): drop it and wait for the next release.
                if (status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE || status == PackageInstaller.STATUS_FAILURE_INVALID ||
                    status == PackageInstaller.STATUS_FAILURE_CONFLICT
                ) store.reject(context)
                failed(context, store, "install failed: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}")
                done()
            }
        }
    }

    /** The new version is in place ([AutoUpdateReplacedReceiver]): tidy up, and open again if the install began at start. */
    internal fun replaced(context: Context) {
        val store = Store(context)
        val asked = store.reopenRequestedAt
        store.installed(context)
        if (asked <= 0 || System.currentTimeMillis() - asked !in 0..REOPEN_WITHIN_MS) return
        val pm = context.packageManager
        val launch = pm.getLeanbackLaunchIntentForPackage(context.packageName) ?: pm.getLaunchIntentForPackage(context.packageName) ?: return
        runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** The updater's own notes, kept apart from the settings (they belong to this device, not to backups). */
    internal class Store(context: Context) {
        private val p: SharedPreferences = context.applicationContext.getSharedPreferences("sedate_auto_update", Context.MODE_PRIVATE)

        var lastCheckAt: Long by long("last_check_at")
        var failures: Int
            get() = p.getInt("failures", 0)
            set(v) { p.edit().putInt("failures", v).apply() }
        var lastFailureAt: Long by long("last_failure_at")
        var readySince: Long by long("ready_since")
        var declinedAt: Long by long("declined_at")
        var reopenRequestedAt: Long
            get() = p.getLong("reopen_at", 0)
            set(v) { p.edit().putLong("reopen_at", v).commit() } // written before Android closes the app
        var quietRefused: Boolean
            get() = p.getBoolean("quiet_refused", false)
            set(v) { p.edit().putBoolean("quiet_refused", v).apply() }
        val readyVersion: String? get() = p.getString("ready_version", null)
        var rejectedVersion: String?
            get() = p.getString("rejected_version", null)
            set(v) { p.edit().putString("rejected_version", v).apply() }

        fun readyFile(context: Context): File? = p.getString("ready_path", null)?.let(::File)?.takeIf {
            it.exists() && it.parentFile == File(context.filesDir, "auto-update")
        }

        fun ready(version: String, path: String) {
            p.edit().putString("ready_version", version).putString("ready_path", path).putLong("ready_since", System.currentTimeMillis()).apply()
        }

        fun succeeded() { p.edit().putInt("failures", 0).putLong("last_failure_at", 0).apply() }

        fun failed() { p.edit().putInt("failures", failures + 1).putLong("last_failure_at", System.currentTimeMillis()).apply() }

        fun reject(context: Context) {
            rejectedVersion = readyVersion
            clearReady(context)
        }

        /** An update older than (or equal to) the running version is left over from an install made another way. */
        fun dropIfStale(context: Context) {
            val v = readyVersion ?: return
            if (!UpdateChecker.isNewer(v, BuildConfig.VERSION_NAME, testBuilds = true) || readyFile(context) == null) clearReady(context)
        }

        fun installed(context: Context) {
            dropIfStale(context)
            // The next update tries the quiet way again (Android itself may have been updated meanwhile).
            p.edit().putInt("failures", 0).putLong("last_failure_at", 0).putLong("reopen_at", 0).putLong("declined_at", 0)
                .putBoolean("quiet_refused", false).commit()
        }

        private fun clearReady(context: Context) {
            File(context.filesDir, "auto-update").listFiles()?.forEach { it.delete() }
            p.edit().remove("ready_version").remove("ready_path").remove("ready_since").apply()
        }

        private fun long(key: String) = object : kotlin.properties.ReadWriteProperty<Any?, Long> {
            override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): Long = p.getLong(key, 0)
            override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Long) { p.edit().putLong(key, value).apply() }
        }
    }
}

class AutoUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { AutoUpdater.run(applicationContext, inputData.getBoolean(KEY_INSTALL_ONLY, false)) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; EventLog.note("Update", "job failed: ${it.message}") }
        return Result.success() // retries are AutoUpdater's own (with its backoff), not WorkManager's
    }

    companion object { const val KEY_INSTALL_ONLY = "install_only" }
}

/** PackageInstaller's answer to an update session. */
class AutoUpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { AutoUpdater.answered(context, intent) }

    companion object { const val EXTRA_WAY = "app.tiviate.update.WAY" }
}

/** MY_PACKAGE_REPLACED: this app was just updated (by the updater or any other way). */
class AutoUpdateReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED && BuildConfig.SELF_UPDATE) AutoUpdater.replaced(context)
    }
}
