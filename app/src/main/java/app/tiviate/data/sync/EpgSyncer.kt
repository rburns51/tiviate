package app.tiviate.data.sync

import app.tiviate.core.io.Decompress
import app.tiviate.core.match.EpgMatcher
import app.tiviate.core.match.NameNormalizer
import app.tiviate.core.xmltv.XmltvChannel
import app.tiviate.core.xmltv.XmltvHandler
import app.tiviate.core.xmltv.XmltvParser
import app.tiviate.core.xmltv.XmltvProgramme
import app.tiviate.data.db.EpgChannelEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.xmlpull.v1.XmlPullParser

data class EpgSyncResult(val programmes: Int, val okSources: Int, val failedSources: Int)

/**
 * Refreshes every guide source that applies to a playlist. New programmes are written under the
 * next generation and only become visible when the source's generation is swapped, so the guide
 * never goes empty while a refresh runs (or if it fails half way).
 */
class EpgSyncer(
    private val db: TiviateDatabase,
    private val http: OkHttpClient,
    private val newPullParser: () -> XmlPullParser,
    private val clock: () -> Long = System::currentTimeMillis,
    private val futureMs: Long = 7 * DAY,
    /** "Days of past programmes to keep" (setting): how far back the guide reaches. */
    private val pastDays: suspend () -> Int = { 1 },
    /** "Programme descriptions" (setting): off saves storage on large guides by keeping only titles. */
    private val descriptions: suspend () -> Boolean = { true },
    /** "Match guides more loosely" (Settings, off by default). */
    private val looseMatch: suspend () -> Boolean = { false },
    /** "Match guides by channel id only" (Settings, off by default). */
    private val idOnlyMatch: suspend () -> Boolean = { false },
    /** Hold OK on a channel → Guide time (an imd-tv idea, 0.7.4): minutes by guide channel ("sourceId:xmltvId"). */
    private val channelOffsets: suspend () -> Map<String, Int> = { emptyMap() },
) {

    /** A guide being read: how far into the file (when the server gives its size) and the programmes so far. */
    data class GuideProgress(val percent: Int?, val programmes: Int)

    /** The guide update running now, null when none: Settings shows it, also after leaving and coming back (GitHub #44). */
    val progress = MutableStateFlow<GuideProgress?>(null)

    suspend fun syncForPlaylist(playlistId: Long, onProgress: (Int) -> Unit = {}): EpgSyncResult =
        syncPlaylists(listOf(playlistId), onProgress)

    /**
     * Refreshes every source the playlists use, each source once. A playlist's own (AUTO) source keeps
     * the channels that playlist uses; a shared (MANUAL) source keeps the channels of every enabled
     * playlist, so refreshing one playlist never drops another playlist's guide.
     */
    suspend fun syncPlaylists(playlistIds: List<Long>, onProgress: (Int) -> Unit = {}): EpgSyncResult = withContext(Dispatchers.IO) {
        progress.value = GuideProgress(null, 0)
        try { syncAll(playlistIds, onProgress) } finally { progress.value = null }
    }

    private suspend fun syncAll(playlistIds: List<Long>, onProgress: (Int) -> Unit): EpgSyncResult {
        val playlists = playlistIds.distinct().mapNotNull { db.playlists().get(it) }
        if (playlists.isEmpty()) return EpgSyncResult(0, 0, 0)
        val pastMs = pastDays().coerceIn(1, 14) * DAY
        playlists.forEach { ensureAutoSource(it) }
        val sources = playlists.flatMap { db.epg().sourcesFor(it.id) }.distinctBy { it.id }
        // A clock not set yet (GitHub #51: a TV said March 2007) would keep no programmes: the guide stays as it is.
        if (clock() < CLOCK_SET) {
            app.tiviate.data.EventLog.note("Guide", "not updated: the device's clock says ${java.util.Date(clock())}")
            sources.forEach { db.epg().updateSource(it.copy(lastError = CLOCK_WRONG)) }
            return EpgSyncResult(0, 0, sources.size)
        }
        val everyPlaylist = (db.playlists().all().filter { it.enabled }.map { it.id } + playlists.map { it.id }).distinct()
        // Channels with an archive keep their programmes for as long as the archive reaches (catch-up).
        val archiveMs = maxOf(pastMs, (everyPlaylist.maxOfOrNull { db.channels().archiveDays(it).first() } ?: 0).coerceAtMost(14) * DAY)
        var shared: WantedChannels? = null

        var total = 0
        var ok = 0
        var failed = 0
        for (source in sources) {
            val owner = playlists.firstOrNull { source.origin == EpgOrigin.AUTO && it.id == source.playlistId }
            val wanted = if (owner != null) wantedFor(listOf(owner.id)) else shared ?: wantedFor(everyPlaylist).also { shared = it }
            try {
                val base = total
                total += syncSource(source, owner?.userAgent, wanted, pastMs, archiveMs) { n ->
                    onProgress(base + n)
                    progress.update { it?.copy(programmes = base + n) }
                }
                ok++
                app.tiviate.data.EventLog.note("Guide", "source ${source.id} (${source.origin}): ${total - base} programmes")
            } catch (e: CancellationException) {
                withContext(NonCancellable) { discardNextGeneration(source.id) }
                throw e
            } catch (e: Exception) {
                failed++
                app.tiviate.data.EventLog.note("Guide", "source ${source.id} (${source.origin}) failed: ${e.message ?: e.javaClass.simpleName}")
                discardNextGeneration(source.id)
                db.epg().source(source.id)?.let { db.epg().updateSource(it.copy(lastError = e.message ?: e.javaClass.simpleName)) }
            }
        }
        val relinked = if (shared != null) everyPlaylist else playlists.map { it.id }
        val loose = looseMatch()
        val idOnly = idOnlyMatch()
        relinked.forEach { EpgLinker(db, clock, loose, idOnly).relink(it) }
        db.epg().deleteEndedBefore(clock() - pastMs, clock() - archiveMs)
        // Discussion #50: a refresh writes the whole guide again; the database's write-ahead log stays that big unless cut back.
        runCatching { db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").close() }
        return EpgSyncResult(total, ok, failed)
    }

    private suspend fun wantedFor(playlistIds: List<Long>) =
        WantedChannels.from(playlistIds.flatMap { db.channels().matchRows(it) }.map { Triple(it.tvgId, it.tvgName, it.name) })

    /** Drops a half-written refresh; re-reads the source so a generation swapped meanwhile is never touched. */
    private suspend fun discardNextGeneration(sourceId: Long) {
        db.epg().source(sourceId)?.let { db.epg().deleteGeneration(it.id, it.activeGeneration + 1) }
    }

    private suspend fun ensureAutoSource(playlist: PlaylistEntity) {
        val url = playlist.epgUrl?.takeIf { it.isNotBlank() } ?: playlist.detectedEpgUrl ?: return
        val existing = db.epg().autoSource(playlist.id)
        if (existing == null) {
            db.epg().insertSource(EpgSourceEntity(url = url, name = playlist.name.let { if (it.endsWith("guide", ignoreCase = true)) it else "$it guide" }, origin = EpgOrigin.AUTO, playlistId = playlist.id))
        } else if (existing.url != url) {
            db.epg().updateSource(existing.copy(url = url))
        }
    }

    /** Counts what is read of a guide file of [size] bytes (the packed size for .gz), for [progress]; unknown size: no percent. */
    private fun counted(input: java.io.InputStream, size: Long): java.io.InputStream = if (size <= 0) input else object : java.io.FilterInputStream(input) {
        private var read = 0L
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { n ->
            if (n > 0) {
                read += n
                val percent = (read * 100 / size).toInt().coerceAtMost(100)
                if (progress.value?.percent != percent) progress.update { it?.copy(percent = percent) }
            }
        }
    }

    private suspend fun syncSource(source: EpgSourceEntity, userAgent: String?, wanted: WantedChannels, pastMs: Long, archiveMs: Long, onProgress: (Int) -> Unit): Int {
        val generation = source.activeGeneration + 1
        db.epg().deleteGeneration(source.id, generation)
        val now = clock()
        // Channels assigned to this guide by hand are always wanted, even when no name or tvg-id matches.
        val assigned = db.channels().overridesForSource(source.id).map { it.substringAfter(':') }.toSet()
        val handler = Writer(source, generation, wanted, onProgress, assigned, descriptions(), channelOffsets())
        // A playlist may list several guide links (comma-separated): each is read, one that fails doesn't stop the rest.
        val links = source.url.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        var failure: Exception? = null
        // One of several links that sent channels but no programmes is kept like a failed one: its channels keep their programmes.
        var emptyLink = false
        // GitHub #130 (TCL, Android 9): a 580,000-programme guide read at the screen's own priority made garbage faster than
        // the collector freed it, and the UI thread waited on it: the remote stopped answering until the guide was in.
        val tid = android.os.Process.myTid()
        val priority = android.os.Process.getThreadPriority(tid)
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        try { for (link in links) {
            try {
                val listedBefore = handler.listed
                http.getOrThrow(link, userAgent, "Guide").use { response ->
                    XmltvParser(newPullParser, windowStartMs = now - archiveMs, windowEndMs = now + futureMs)
                        .parse(Decompress.wrap(counted(response.body.byteStream(), response.body.contentLength())), handler)
                }
                handler.linkDone()
                if (links.size > 1 && handler.listed == listedBefore) emptyLink = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (links.size == 1) throw e
                failure = e
            }
        } } finally {
            android.os.Process.setThreadPriority(tid, priority)
        }
        handler.flush()
        // Its playlist was deleted while the guide loaded (GitHub #90): what was written goes too.
        if (db.epg().source(source.id) == null) {
            db.epg().deleteProgrammes(source.id)
            db.epg().deleteChannels(source.id)
            return 0
        }
        if (handler.channels.isEmpty()) throw failure ?: SyncException("Guide has no channels — is this an XMLTV file?")
        // An Xtream panel's xmltv.php lists its channels but no programmes while its own guide grab runs or after it failed:
        // swapping that in would empty every channel until the next good refresh, so the guide already here stays. A first
        // guide, or one that has all aired, has nothing to keep and is taken as before.
        if (handler.listed == 0 && db.epg().hasProgrammesAfter(source.id, now)) throw failure ?: SyncException(NO_PROGRAMMES)

        // A link that failed this time keeps its guide channels (so channels stay linked) and their programmes.
        if (failure == null) db.epg().replaceChannels(source.id, handler.channels) else handler.channels.chunked(500).forEach { db.epg().insertChannels(it) }
        db.epg().swapGeneration(source.id, generation, now, now - pastMs, now - archiveMs, keepMissing = failure != null || emptyLink)
        db.epg().source(source.id)?.let { db.epg().updateSource(it.copy(lastSyncAt = now, lastError = null)) }
        return handler.count
    }

    private inner class Writer(
        private val source: EpgSourceEntity,
        private val generation: Int,
        private val wanted: WantedChannels,
        private val onProgress: (Int) -> Unit,
        assigned: Set<String> = emptySet(),
        private val keepDescriptions: Boolean = true,
        private val channelOffsets: Map<String, Int> = emptyMap(),
    ) : XmltvHandler {
        val channels = ArrayList<EpgChannelEntity>()
        private val channelIds = HashSet<String>()
        private val wantedIds = HashSet<String>(assigned)
        /** Channels an earlier link of the same source already filled: later links don't add them twice. */
        private val filled = HashSet<String>()
        private val filling = HashSet<String>()
        /** One spelling per guide id, the first seen: merged guides write "fox.news.hd" for "Fox.News.HD" (discussion #19). */
        private val spelling = HashMap<String, String>()
        private fun canon(id: String) = spelling.getOrPut(id.lowercase()) { id }
        private val buffer = ArrayList<ProgrammeEntity>(BATCH)
        private val offsetMs = source.timeOffsetMin * 60_000L
        var count = 0
            private set
        /** Every <programme> in the file, wanted or not: 0 means the guide sent none at all. */
        var listed = 0
            private set

        override fun onChannel(c: XmltvChannel) {
            val id = canon(c.id)
            if (channelIds.add(id)) channels += EpgChannelEntity(source.id, id, c.displayNames.joinToString(EpgChannelEntity.NAME_SEPARATOR), c.iconUrl)
            if (wanted.matches(c)) wantedIds += id
        }

        // Programmes listed before their <channel> element can still match directly by tvg-id.
        override fun wantsChannel(channelId: String): Boolean {
            listed++ // the parser asks once per programme (one with a channel and a start)
            return canon(channelId).let { it !in filled && (it in wantedIds || wanted.hasTvgId(it)) }
        }

        override fun onProgramme(p: XmltvProgramme) {
            val id = canon(p.channelId)
            filling += id
            val ref = "${source.id}:$id"
            val shift = offsetMs + (channelOffsets[ref] ?: 0) * 60_000L
            buffer += ProgrammeEntity(
                sourceId = source.id,
                epgRef = ref,
                startMs = p.startMs + shift,
                stopMs = p.stopMs + shift,
                title = p.title,
                subtitle = p.subtitle,
                description = p.description.takeIf { keepDescriptions },
                category = p.category,
                iconUrl = p.iconUrl,
                episode = p.episode,
                generation = generation,
                isNew = p.isNew,
                isLive = p.isLive,
                eventUid = p.eventUid,
            )
            count++
            if (buffer.size >= BATCH) flush()
        }

        fun linkDone() {
            filled += filling
            filling.clear()
        }

        fun flush() {
            if (buffer.isEmpty()) return
            db.epg().insertProgrammesBlocking(buffer)
            buffer.clear()
            onProgress(count)
            Thread.sleep(BATCH_PAUSE_MS) // the collector catches up between batches (#130): ~12 s over 580,000 programmes
        }
    }

    /** O(1) "does any playlist channel correspond to this guide channel?" checks. */
    private class WantedChannels(private val tvgIds: Set<String>, private val names: Set<String>) {
        fun hasTvgId(id: String) = id.lowercase().let { it in tvgIds || (EpgMatcher.feedless(it) ?: it) in tvgIds }
        fun matches(c: XmltvChannel) = hasTvgId(c.id) || c.displayNames.any { NameNormalizer.guideKey(it) in names }

        companion object {
            fun from(rows: List<Triple<String?, String?, String>>): WantedChannels {
                val ids = HashSet<String>()
                val names = HashSet<String>()
                for ((tvgId, tvgName, name) in rows) {
                    // GitHub #114: "arte.de@SD" also wants the guide's "ARTE.de".
                    tvgId?.takeIf { it.isNotBlank() }?.trim()?.lowercase()?.let { ids += it; EpgMatcher.feedless(it)?.let(ids::add) }
                    tvgName?.let { NameNormalizer.guideKey(it).takeIf(String::isNotEmpty)?.let(names::add) }
                    NameNormalizer.guideKey(name).takeIf(String::isNotEmpty)?.let(names::add)
                }
                return WantedChannels(ids, names)
            }
        }
    }

    companion object {
        const val DAY = 86_400_000L
        private const val BATCH = 500
        private const val BATCH_PAUSE_MS = 10L
        /** The guide's error while the device's clock isn't set (Settings shows it translated). */
        const val CLOCK_WRONG = "This device's date is wrong, so the guide wasn't updated. Set the date and time in the device's settings."
        /** The guide's error when the guide link sent channels but no programmes (Settings shows it translated). */
        const val NO_PROGRAMMES = "The guide link sent no programmes, so the previous guide was kept."
        // shortcut: a fixed date before this release; a clock earlier than it is unset. Move it on in a later release if needed.
        private const val CLOCK_SET = 1_767_225_600_000L // 2026-01-01
    }
}

/**
 * Re-applies EPG matches (and EPG logos) to a playlist's channels from the stored guide channel lists. [loose]
 * ("Match guides more loosely"): also "&" as "and", names one letter apart, and a channel with no guide takes its
 * other copy's ("BBC One FHD" the guide of "UK: BBC One HD"). A channel set to "No guide" ([NO_GUIDE]) gets none.
 */
class EpgLinker(
    private val db: TiviateDatabase, private val clock: () -> Long = System::currentTimeMillis, private val loose: Boolean = false,
    /** "Match guides by channel id only" (GitHub discussion #19): no names, no copies' guides. */
    private val idOnly: Boolean = false,
) {

    suspend fun relink(playlistId: Long) {
        val sources = db.epg().sourcesFor(playlistId)
        if (sources.isEmpty()) return
        // A guide with programmes for a channel wins over one that only names it (GitHub issue #9: a playlist's
        // own guides come first, and one of them knowing the name took channels from the guide the viewer added).
        val listed = db.epg().refsWithProgrammesAfter(clock()).toHashSet()
        val matcher = EpgMatcher(loose, idOnly)
        val icons = HashMap<String, String?>()
        sources.forEachIndexed { priority, source ->
            for (row in db.epg().channels(source.id)) {
                val names = row.displayNames.split(EpgChannelEntity.NAME_SEPARATOR).filter { it.isNotEmpty() }
                val rank = if ("${source.id}:${row.xmltvId}" in listed) priority else priority + sources.size
                matcher.add(source.id, rank, XmltvChannel(row.xmltvId, names, row.iconUrl))
                icons["${source.id}:${row.xmltvId}"] = row.iconUrl
            }
        }
        val rows = db.channels().matchRows(playlistId)
        val refs = rows.associate { row ->
            row.id to when (val o = row.epgOverride) {
                null -> matcher.match(row.tvgId, listOfNotNull(row.tvgName, row.name))?.encode()
                NO_GUIDE -> null
                else -> o
            }
        }
        // Loose: a channel left without a guide takes the one its other copy found (same name without country and quality).
        val copies = if (!loose || idOnly) emptyMap() else rows.filter { refs[it.id] != null }.groupBy { NameNormalizer.normalize(it.name) }.mapValues { refs[it.value.first().id] }
        val updates = rows.mapNotNull { row ->
            val ref = refs[row.id] ?: copies[NameNormalizer.normalize(row.name)].takeIf { row.epgOverride == null }
            val icon = ref?.let(icons::get)
            if (ref == row.epgRef && icon == row.logoFallback) null else Triple(row.id, ref, icon)
        }
        if (updates.isEmpty()) return
        // Off the main thread: Settings relinks from it, and this transaction blocks (a crash, GitHub discussion #50).
        withContext(Dispatchers.IO) { db.runInTransaction { for ((id, ref, icon) in updates) db.channels().setEpgBlocking(id, ref, icon) } }
    }

    companion object {
        /** A channel's guide set by hand to none ("No guide" in Assign guide). */
        const val NO_GUIDE = "none"
    }
}
