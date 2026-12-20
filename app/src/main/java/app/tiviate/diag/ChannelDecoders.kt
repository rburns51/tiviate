package app.tiviate.diag

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Sedate TV (playback-diag): the video decoder chosen for one channel with "Use the Best Decoder for This Channel" (after
 * "Test This Channel"). Kept on this box only, in a small file next to the playback records (not in the database, not
 * synced, not in backups). Shown, and removable, in the channel's options and on the Recent Playback Problems screen.
 *
 * Normal playback asks [softwareFirst] once per start (one line in Media3Engine). The order of what wins:
 * 1. the automatic switch to the software decoder after a real freeze of the picture (that start only);
 * 2. the choice made here for the channel (it beats "Prefer software video decoder", which is for all channels);
 * 3. "Prefer software video decoder";
 * 4. the hardware decoder.
 * Only a new choice here (or removing it) changes a choice made here.
 */
object ChannelDecoders {
    enum class Choice { HARDWARE, SOFTWARE }

    data class Entry(val playlistId: Long, val stableKey: String, val name: String, val choice: Choice, val atMs: Long)

    private val map = ConcurrentHashMap<String, Entry>()
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    /** Every channel with a choice, by name. */
    val entries: StateFlow<List<Entry>> = _entries

    @Volatile private var file: File? = null
    @Volatile private var io: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "channel-decoders").apply { isDaemon = true } }

    /** Reads the file (small: one line per channel) at once; called at app start, before anything plays. */
    fun init(dir: File, executor: Executor? = null) {
        executor?.let { io = it }
        val f = File(dir, FILE)
        file = f
        map.clear()
        runCatching {
            if (f.exists() && f.length() < MAX_FILE_BYTES) f.readLines().forEach { line -> decode(line)?.let { map[id(it.playlistId, it.stableKey)] = it } }
        }
        publish()
    }

    /** The choice for the channel an engine key names (see [stableKeyOf]); null when none. */
    fun choice(playlistId: Long?, engineKey: String?): Choice? {
        if (playlistId == null || map.isEmpty()) return null
        val key = stableKeyOf(playlistId, engineKey) ?: return null
        return map[id(playlistId, key)]?.choice
    }

    fun entry(playlistId: Long, stableKey: String): Entry? = map[id(playlistId, stableKey)]

    /** Whether the player tries the software video decoder first (see the order above). */
    fun softwareFirst(playlistId: Long?, engineKey: String?, preferSoftware: Boolean, fallback: Boolean): Boolean =
        fallback || choice(playlistId, engineKey)?.let { it == Choice.SOFTWARE } ?: preferSoftware

    /** Why: for the playback records. */
    fun reason(playlistId: Long?, engineKey: String?, preferSoftware: Boolean, fallback: Boolean): DecoderReason = when {
        fallback -> DecoderReason.FALLBACK
        choice(playlistId, engineKey) != null -> DecoderReason.REMEMBERED
        preferSoftware -> DecoderReason.PREFERENCE
        else -> DecoderReason.DEFAULT
    }

    fun set(playlistId: Long, stableKey: String, name: String, choice: Choice, nowMs: Long = System.currentTimeMillis()) {
        map[id(playlistId, stableKey)] = Entry(playlistId, stableKey, name, choice, nowMs)
        // A cap, so the file stays small: the oldest choices go first.
        if (map.size > MAX_ENTRIES) map.values.sortedBy { it.atMs }.take(map.size - MAX_ENTRIES).forEach { map.remove(id(it.playlistId, it.stableKey)) }
        changed()
    }

    fun forget(playlistId: Long, stableKey: String) {
        if (map.remove(id(playlistId, stableKey)) != null) changed()
    }

    /**
     * The channel's key from the key the engine plays it under: the channel's own key; "<playlist>:<key>" for a copy from
     * another playlist; "<key>@<start>" for a programme from its archive. Films and recordings ("vod:") have none.
     */
    fun stableKeyOf(playlistId: Long, engineKey: String?): String? {
        if (engineKey == null || engineKey.startsWith("vod:")) return null
        val own = engineKey.removePrefix("$playlistId:")
        val archive = Regex("""^(.*)@\d+$""").find(own)?.groupValues?.get(1)
        return when {
            map.containsKey(id(playlistId, own)) -> own
            archive != null -> archive
            else -> own
        }
    }

    private fun id(playlistId: Long, stableKey: String) = "$playlistId\u0000$stableKey"

    private fun publish() { _entries.value = map.values.sortedBy { it.name.lowercase() } }

    private fun changed() {
        publish()
        val f = file ?: return
        val snapshot = map.values.toList()
        io.execute {
            runCatching {
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, "$FILE.tmp")
                tmp.writeText(snapshot.joinToString("") { encode(it) + "\n" })
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            }
        }
    }

    private fun encode(e: Entry): String = buildString {
        append("{\"pl\":").append(e.playlistId).append(",\"key\":").append(quote(e.stableKey)).append(",\"ch\":").append(quote(e.name))
        append(",\"dec\":\"").append(e.choice.name).append("\",\"at\":").append(e.atMs).append('}')
    }

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""

    private fun decode(line: String): Entry? {
        val m = FlatJson.parse(line) ?: return null
        val choice = (m["dec"] as? String)?.let { d -> Choice.entries.firstOrNull { it.name == d } } ?: return null
        return Entry(
            (m["pl"] as? Number)?.toLong() ?: return null, m["key"] as? String ?: return null, m["ch"] as? String ?: "", choice,
            (m["at"] as? Number)?.toLong() ?: 0L,
        )
    }

    const val FILE = "channel-decoders.jsonl"
    private const val MAX_ENTRIES = 500
    private const val MAX_FILE_BYTES = 256_000L
}
