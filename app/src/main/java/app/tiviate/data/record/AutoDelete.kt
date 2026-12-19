package app.tiviate.data.record

import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus

/**
 * Sedate TV: automatic deletion of finished recordings (Settings, Recording). Three rules, each off by default:
 * a series keeps only its last N episodes, recordings go after X days, and the oldest go while the recordings' storage
 * has less free space than asked. [plan] is pure: it takes everything it decides on and says what goes and why.
 *
 * Never deleted: a recording marked Keep, one being played, one still being made or to come, a failed or cancelled
 * one, a download (a film or an episode the viewer fetched on purpose), and a row without a file.
 */
object AutoDelete {

    /** The rules. 0 = off. [perSeries]: a series rule's own number by [Series.key] (0 = keep every episode). */
    data class Rules(
        val keepLast: Int = 0,
        val perSeries: Map<String, Int> = emptyMap(),
        val olderThanDays: Int = 0,
        val minFreeBytes: Long = 0,
    ) {
        val anyOn: Boolean get() = keepLast > 0 || perSeries.values.any { it > 0 } || olderThanDays > 0 || minFreeBytes > 0

        /** What the viewer was shown in Settings is stored as this; rules changed anywhere else don't run until shown. */
        val fingerprint: String get() =
            "k$keepLast;d$olderThanDays;f$minFreeBytes;" + perSeries.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${it.value}" }
    }

    /** A series recording rule as the deletion sees it: its channel and the show's title. */
    data class Series(val playlistId: Long, val stableKey: String, val title: String) {
        val key: String get() = listOf(playlistId.toString(), stableKey, title).joinToString(US)

        /** Its episodes are recorded as "Title" or "Title · Episode" ([SeriesRecordings.named]). */
        fun owns(r: RecordingEntity): Boolean =
            r.playlistId == playlistId && r.stableKey == stableKey &&
                (r.title.equals(title, ignoreCase = true) || r.title.startsWith("$title · ", ignoreCase = true))
    }

    /** The folder recordings are saved to and its free space now. */
    data class Storage(val path: String, val freeBytes: Long)

    sealed interface Reason {
        /** The series [title] keeps only its last [n] episodes. */
        data class KeepLast(val n: Int, val title: String) : Reason
        /** Older than [days] days. */
        data class OlderThan(val days: Int) : Reason
        /** Less than [minFreeBytes] was free. */
        data class LowSpace(val minFreeBytes: Long) : Reason
    }

    data class Removal(val recording: RecordingEntity, val reason: Reason)

    /** Whether to run [rules] at all: something is on, and Settings said in a sentence what these very rules do. */
    fun mayRun(rules: Rules, agreed: String?): Boolean = rules.anyOn && agreed == rules.fingerprint

    /**
     * The recordings to delete now, each once with the first rule that removes it: keep last N, then older than,
     * then low space (which counts the space the first two already free).
     */
    fun plan(
        recordings: List<RecordingEntity>,
        rules: Rules,
        series: List<Series>,
        kept: Set<Long>,
        inUse: Set<Long>,
        storage: Storage?,
        nowMs: Long,
    ): List<Removal> {
        if (!rules.anyOn) return emptyList()
        val out = LinkedHashMap<Long, Removal>()
        fun finished(r: RecordingEntity) = r.status == RecordingStatus.DONE && r.url == null && r.id !in kept
        fun mayGo(r: RecordingEntity) = finished(r) && r.path != null && r.id !in inUse && r.id !in out

        for (s in series) {
            val n = rules.perSeries[s.key] ?: rules.keepLast
            if (n <= 0) continue
            // Kept episodes stand outside the count; one being played counts, and goes on a later run.
            recordings.filter { finished(it) && s.owns(it) }.sortedByDescending { it.startMs }.drop(n)
                .filter(::mayGo).forEach { out[it.id] = Removal(it, Reason.KeepLast(n, s.title)) }
        }
        if (rules.olderThanDays > 0) {
            val limit = rules.olderThanDays * DAY_MS
            recordings.filter { mayGo(it) && nowMs - it.stopMs > limit }.forEach { out[it.id] = Removal(it, Reason.OlderThan(rules.olderThanDays)) }
        }
        if (rules.minFreeBytes > 0 && storage != null) {
            val prefix = storage.path.trimEnd('/') + "/"
            fun onStorage(r: RecordingEntity) = r.path?.startsWith(prefix) == true
            var free = storage.freeBytes + out.values.filter { onStorage(it.recording) }.sumOf { it.recording.bytes.coerceAtLeast(0) }
            for (r in recordings.filter { mayGo(it) && onStorage(it) }.sortedBy { it.startMs }) {
                if (free >= rules.minFreeBytes) break
                out[r.id] = Removal(r, Reason.LowSpace(rules.minFreeBytes))
                free += r.bytes.coerceAtLeast(0)
            }
        }
        return out.values.toList()
    }

    /** The series rules ([SeriesRecordings.Rule.stored]) as [Series]. */
    fun seriesOf(stored: Set<String>): List<Series> =
        stored.mapNotNull(SeriesRecordings.Rule::parse).map { Series(it.playlistId, it.stableKey, it.title) }.distinct()

    /** Per-series numbers as stored in the settings: "N␞key". */
    fun encodePerSeries(map: Map<String, Int>): Set<String> = map.mapTo(HashSet()) { (k, n) -> "$n$RS$k" }

    fun decodePerSeries(stored: Set<String>): Map<String, Int> = stored.mapNotNull { s ->
        val at = s.indexOf(RS)
        if (at <= 0 || at == s.length - 1) return@mapNotNull null
        s.substring(0, at).toIntOrNull()?.let { s.substring(at + 1) to it }
    }.toMap()

    /** A recording deleted by a rule, for the line in Recordings and Settings. */
    data class Notice(val atMs: Long, val title: String, val reason: Reason)

    /** Notices kept: the newest [MAX_NOTICES], none older than [NOTICE_DAYS] days. One per line, fields by ␟. */
    fun encodeNotices(notices: List<Notice>, now: Long): String = notices
        .filter { now - it.atMs <= NOTICE_DAYS * DAY_MS }
        .sortedByDescending { it.atMs }.take(MAX_NOTICES)
        .joinToString("\n") { n ->
            val (code, value, extra) = when (val r = n.reason) {
                is Reason.KeepLast -> Triple("keep", r.n.toString(), r.title)
                is Reason.OlderThan -> Triple("age", r.days.toString(), "")
                is Reason.LowSpace -> Triple("space", r.minFreeBytes.toString(), "")
            }
            listOf(n.atMs.toString(), clean(n.title), code, value, clean(extra)).joinToString(US)
        }

    fun decodeNotices(text: String?): List<Notice> = text.orEmpty().lines().mapNotNull { line ->
        val f = line.split(US)
        if (f.size != 5) return@mapNotNull null
        val at = f[0].toLongOrNull() ?: return@mapNotNull null
        val reason = when (f[2]) {
            "keep" -> f[3].toIntOrNull()?.let { Reason.KeepLast(it, f[4]) }
            "age" -> f[3].toIntOrNull()?.let { Reason.OlderThan(it) }
            "space" -> f[3].toLongOrNull()?.let { Reason.LowSpace(it) }
            else -> null
        } ?: return@mapNotNull null
        Notice(at, f[1], reason)
    }.sortedByDescending { it.atMs }

    private fun clean(s: String) = s.replace('\n', ' ').replace(US, " ")

    const val DAY_MS = 86_400_000L
    const val MAX_NOTICES = 20
    const val NOTICE_DAYS = 30L
    private const val US = "\u001F"
    private const val RS = "\u001E"
}
