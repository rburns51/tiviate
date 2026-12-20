package app.tiviate.data.record

import android.content.Context
import android.content.SharedPreferences
import app.tiviate.TiviateApp
import app.tiviate.data.AppSettings
import app.tiviate.data.EventLog
import app.tiviate.data.db.RecordingStatus
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Sedate TV: what the Recordings library keeps on this device only (never in backups or synced setups, since recording
 * ids are this device's own): the recordings marked Keep, the notices of what the rules deleted, and the rules the
 * viewer was shown in Settings ([AutoDelete.mayRun]).
 */
object RecordingsLibraryStore {
    // Android keeps one copy of each preferences file in memory, so this is a lookup, not a disk read, after the first.
    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("sedate_recordings", Context.MODE_PRIVATE)

    private val _version = MutableStateFlow(0)
    /** Goes up on every change, so screens read again. */
    val version: StateFlow<Int> = _version

    fun kept(context: Context): Set<Long> = prefs(context).getStringSet(KEPT, null).orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() }

    @Synchronized
    fun setKept(context: Context, id: Long, keep: Boolean) {
        val next = kept(context).let { if (keep) it + id else it - id }
        prefs(context).edit().putStringSet(KEPT, next.mapTo(HashSet()) { it.toString() }).apply()
        _version.value++
    }

    /** Forgets Keep marks of recordings no longer listed. */
    @Synchronized
    fun forgetKept(context: Context, listed: Set<Long>) {
        val now = kept(context)
        if (listed.containsAll(now)) return
        prefs(context).edit().putStringSet(KEPT, now.filter { it in listed }.mapTo(HashSet()) { it.toString() }).apply()
        _version.value++
    }

    fun notices(context: Context): List<AutoDelete.Notice> = AutoDelete.decodeNotices(prefs(context).getString(NOTICES, null))

    @Synchronized
    fun addNotices(context: Context, added: List<AutoDelete.Notice>, now: Long) {
        if (added.isEmpty()) return
        prefs(context).edit().putString(NOTICES, AutoDelete.encodeNotices(notices(context) + added, now)).apply()
        _version.value++
    }

    fun clearNotices(context: Context) {
        prefs(context).edit().remove(NOTICES).apply()
        _version.value++
    }

    fun agreed(context: Context): String? = prefs(context).getString(AGREED, null)

    /** Settings showed these rules in a sentence (and, where they delete something now, the viewer said yes). */
    fun agree(context: Context, rules: AutoDelete.Rules) {
        prefs(context).edit().putString(AGREED, rules.fingerprint).apply()
        _version.value++
    }

    private const val KEPT = "kept"
    private const val NOTICES = "auto_delete_notices"
    private const val AGREED = "auto_delete_agreed"
}

/** Runs [AutoDelete] once at app start and after each recording finishes, off the main thread, one run at a time. */
object AutoDeleteRunner {
    /** Recordings being played now ([app.tiviate.ui.library.HoldWhilePlaying]): never deleted. */
    val playing: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    private val once = Mutex()
    private const val START_DELAY_MS = 15_000L

    fun rulesOf(s: AppSettings) = AutoDelete.Rules(
        keepLast = s.autoDeleteKeepLast,
        perSeries = AutoDelete.decodePerSeries(s.autoDeleteKeepLastPerSeries),
        olderThanDays = s.autoDeleteAfterDays,
        minFreeBytes = s.autoDeleteBelowFreeGb * GB,
    )

    const val GB = 1_000_000_000L

    /** Called once from [TiviateApp.onCreate]. */
    fun start(app: TiviateApp) {
        val graph = app.graph
        graph.appScope.launch(Dispatchers.IO) {
            delay(START_DELAY_MS) // after the app has started playing, not in its way
            runCatching { run(app) }.onFailure { EventLog.note("AutoDelete", "start run: ${it.message}") }
            // A recording that becomes Recorded (finished) runs the rules again.
            var seen: Set<Long>? = null
            graph.db.recordings().observeAll()
                .map { list -> list.filter { it.status == RecordingStatus.DONE }.mapTo(HashSet()) { it.id } }
                .collect { done ->
                    val before = seen
                    seen = done
                    if (before != null && (done - before).isNotEmpty()) {
                        runCatching { run(app) }.onFailure { EventLog.note("AutoDelete", "run: ${it.message}") }
                    }
                }
        }
    }

    /** What [rules] would delete now on this device (Settings' sentence and question). Nothing is deleted. */
    suspend fun preview(context: Context, rules: AutoDelete.Rules): List<AutoDelete.Removal> = withContext(Dispatchers.IO) {
        val graph = (context.applicationContext as TiviateApp).graph
        plan(context, graph.settings.settings.first(), rules)
    }

    private suspend fun plan(context: Context, s: AppSettings, rules: AutoDelete.Rules): List<AutoDelete.Removal> {
        val graph = (context.applicationContext as TiviateApp).graph
        val recordings = graph.db.recordings().observeAll().first()
        val folder = Recordings.folder(context, s.recordingFolder)
        return AutoDelete.plan(
            recordings = recordings,
            rules = rules,
            series = AutoDelete.seriesOf(s.seriesRecordings),
            kept = RecordingsLibraryStore.kept(context),
            inUse = playing + Recordings.running,
            storage = AutoDelete.Storage(folder.path, Recordings.freeBytes(folder)),
            nowMs = System.currentTimeMillis(),
        )
    }

    /** One pass: deletes what the rules say, if Settings has shown these rules, and keeps a notice of each. */
    suspend fun run(context: Context): List<AutoDelete.Removal> = withContext(Dispatchers.IO) {
        once.withLock {
            val graph = (context.applicationContext as TiviateApp).graph
            val s = graph.settings.settings.first()
            val rules = rulesOf(s)
            if (!AutoDelete.mayRun(rules, RecordingsLibraryStore.agreed(context))) return@withLock emptyList()
            val removals = plan(context, s, rules)
            val now = System.currentTimeMillis()
            val done = removals.filter { r ->
                // Checked again just before: playing may have started since the plan.
                if (r.recording.id in playing) return@filter false
                // Sedate TV (dvr-storage): wherever the recording lives, its Drive copy goes too (kept when Drive can't be reached).
                runCatching { DriveRecordings.deleteRecording(context, r.recording.id) == null }.getOrDefault(false)
            }
            RecordingsLibraryStore.addNotices(context, done.map { AutoDelete.Notice(now, it.recording.title, it.reason) }, now)
            RecordingsLibraryStore.forgetKept(context, graph.db.recordings().observeAll().first().mapTo(HashSet()) { it.id })
            if (done.isNotEmpty()) EventLog.note("AutoDelete", "deleted ${done.size} recording(s)")
            done
        }
    }
}
