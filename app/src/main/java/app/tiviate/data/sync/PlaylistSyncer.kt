package app.tiviate.data.sync

import app.tiviate.core.m3u.M3uParser
import app.tiviate.core.match.NameEditor
import app.tiviate.core.match.StableKeyAssigner
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.core.xtream.XtreamJson
import app.tiviate.core.xtream.XtreamUrls
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.TiviateDatabase
import java.io.InputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okio.buffer
import okio.source

data class PlaylistSyncResult(
    val channels: Int,
    val skipped: Int,
    val detectedEpgUrl: String?,
    val serverTimezone: String? = null,
    /** What this update changed (set by [PlaylistSyncer.sync] once the whole playlist was read). */
    val report: UpdateReport? = null,
)

/**
 * What one playlist update changed, so "Update now" can show that it ran and what it brought (viewers pressed it
 * several times and could not tell, r/Tiviate 18 Dec 2026). Kept in memory only: a stored column would travel with
 * device sync.
 */
data class UpdateReport(
    /** The update's time (its sync stamp). */
    val at: Long,
    /** Nothing was stored before: every channel is new, which says nothing about the provider's changes. */
    val firstLoad: Boolean,
    val channels: Int,
    /** Named groups now in the playlist. */
    val groups: Int,
    val added: Int,
    val removed: Int,
    /** The first [MAX_NAMES] groups this update brought, of [newGroupCount]. */
    val newGroups: List<String> = emptyList(),
    val newGroupCount: Int = 0,
    val removedGroups: List<String> = emptyList(),
    val removedGroupCount: Int = 0,
    /** False only when no channel came, went or moved to another group. */
    val changed: Boolean,
) {
    companion object {
        const val MAX_NAMES = 5

        /**
         * [before]: the playlist's channels per group before the update; [after]: per group, split into this
         * update's rows (fresh) and the rows it did not send again (about to be deleted).
         */
        fun of(at: Long, before: List<app.tiviate.data.db.GroupSize>, after: List<app.tiviate.data.db.GroupTally>): UpdateReport {
            val oldTotal = before.sumOf { it.channels }
            val fresh = after.filter { it.fresh }
            val total = fresh.sumOf { it.channels }
            val removed = after.filter { !it.fresh }.sumOf { it.channels }
            // A row that was kept replaced its old self (same stable key), so the old rows left are the removed ones.
            val added = total - (oldTotal - removed)
            val oldGroups = before.mapNotNull { it.name }.toSet()
            val newGroups = fresh.mapNotNull { it.name }.toSet()
            val came = newGroups.filter { it !in oldGroups }
            val went = oldGroups.filter { it !in newGroups }
            val sizesBefore = before.associate { it.name to it.channels }
            val sizesAfter = fresh.associate { it.name to it.channels }
            return UpdateReport(
                at = at,
                firstLoad = oldTotal == 0,
                channels = total,
                groups = newGroups.size,
                added = added,
                removed = removed,
                newGroups = if (oldTotal == 0) emptyList() else came.take(MAX_NAMES),
                newGroupCount = if (oldTotal == 0) 0 else came.size,
                removedGroups = went.take(MAX_NAMES),
                removedGroupCount = went.size,
                changed = added != 0 || removed != 0 || sizesBefore != sizesAfter,
            )
        }
    }
}

/**
 * Downloads and parses a playlist straight into the database in batches. Rows are stamped with
 * this sync's time; rows from earlier syncs are deleted only after the whole playlist was read,
 * so a failed sync never empties the channel list.
 */
class PlaylistSyncer(
    private val db: TiviateDatabase,
    private val http: OkHttpClient,
    private val openLocal: (String) -> InputStream,
    private val clock: () -> Long = System::currentTimeMillis,
    /** "Don't load hidden groups" (Settings): their channels aren't stored, so they get no guide either. */
    private val skipHiddenGroups: suspend () -> Boolean = { false },
    /** "Give a channel's repeats one number" (Settings): off by default, so learned numbers never move. */
    private val oneNumberForRepeats: suspend () -> Boolean = { false },
    /** "Tidier channel names" (Settings, off by default): plain letters, and separator rows hidden as they arrive. */
    private val plainNames: suspend () -> Boolean = { false },
    /** "Match guides more loosely" (Settings, off by default). */
    private val looseGuideMatch: suspend () -> Boolean = { false },
    private val guideIdOnly: suspend () -> Boolean = { false },
    private val stalker: app.tiviate.data.stalker.StalkerPortal = app.tiviate.data.stalker.StalkerPortal(http),
    /** After the channels loaded: a restore's channel choices that waited for them ([app.tiviate.data.backup.ChannelChoices]). */
    private val onLoaded: suspend (playlistId: Long) -> Unit = {},
) {

    /**
     * Big panels build the whole channel list before sending its first byte, and a group turned on at the provider makes
     * it bigger: the shared client's 20 s without data failed every refresh there. Same patience as films and series.
     */
    private val slow by lazy { http.newBuilder().readTimeout(90, java.util.concurrent.TimeUnit.SECONDS).build() }

    suspend fun sync(playlistId: Long, onProgress: (Int) -> Unit = {}): PlaylistSyncResult = withContext(Dispatchers.IO) {
        val playlist = db.playlists().get(playlistId) ?: throw SyncException("Playlist not found")
        val stamp = clock()
        // What to load: Live TV off (a films-only account) keeps no channels and asks for none.
        if (!playlist.loadLive) {
            val before = db.channels().groupSizesBlocking(playlist.id)
            db.channels().deleteAll(playlist.id)
            db.playlists().markSynced(playlist.id, stamp, null)
            // Every channel there was is gone and none came: all of them count as removed.
            return@withContext PlaylistSyncResult(0, 0, null, report = UpdateReport.of(stamp, before, before.map { app.tiviate.data.db.GroupTally(it.name, fresh = false, channels = it.channels) }))
        }
        try {
            // The groups and their sizes before this update, to tell what it changed (a scan of the
            // (playlistId, groupName, sortIndex) index only: cheap even with 100,000 channels).
            val before = db.channels().groupSizesBlocking(playlist.id)
            val writer = ChannelWriter(playlist.id, stamp, onProgress)
            val keepOneNumber = oneNumberForRepeats()
            val prefixes = NameEditor.parse(playlist.namePrefixes)
            val suffixes = NameEditor.parse(playlist.nameSuffixes)
            val plain = plainNames()
            writer.cleanName = { NameEditor.clean(it, prefixes, suffixes, plain) }
            writer.hideSeparators = plain
            if (skipHiddenGroups()) writer.skipGroups = db.organise().hiddenGroupNames(playlist.id).toHashSet()
            val result = when (playlist.type) {
                PlaylistType.M3U_URL -> http.getOrThrow(requireNotNull(playlist.url), playlist.userAgent, "Playlist").use {
                    syncM3u(it.body.byteStream(), writer, keepOneNumber)
                }
                PlaylistType.M3U_FILE -> openLocal(requireNotNull(playlist.url)).use { syncM3u(it, writer, keepOneNumber) }
                PlaylistType.XTREAM -> syncXtream(playlist, writer)
                PlaylistType.STALKER -> syncStalker(playlist, writer)
            }
            writer.flush()
            // Deleted while it loaded (GitHub #90: Delete no longer waits for a load that hangs): leave nothing behind.
            if (db.playlists().get(playlist.id) == null) {
                db.channels().deleteAll(playlist.id)
                throw SyncException("Playlist not found")
            }
            // An empty answer (expired account page, provider hiccup) must not wipe the viewer's channels
            // and everything set up on them: keep what is stored and report it.
            if (writer.count == 0) throw SyncException("The provider sent no channels. Your channels were kept; try again later.")
            // Before the old rows go: this update's rows against the ones it did not send again.
            val report = UpdateReport.of(stamp, before, db.channels().groupTalliesBlocking(playlist.id, stamp))
            db.channels().deleteStale(playlist.id, keepStamp = stamp)
            db.playlists().markSynced(playlist.id, stamp, result.detectedEpgUrl)
            result.serverTimezone?.let { db.playlists().setServerTimezone(playlist.id, it) }
            EpgLinker(db, clock, looseGuideMatch(), guideIdOnly()).relink(playlist.id)
            // The channels are loaded either way: a choice that can't be applied doesn't make the load fail.
            try { onLoaded(playlist.id) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            result.copy(report = report)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = e as? SyncException ?: SyncException(e.message ?: e.javaClass.simpleName, e)
            db.playlists().setError(playlist.id, error.message)
            throw error
        }
    }

    private fun syncM3u(input: InputStream, writer: ChannelWriter, keepOneNumber: Boolean): PlaylistSyncResult {
        val keys = StableKeyAssigner()
        var epgUrl: String? = null
        // With the setting on, a channel listed several times (multi-source) keeps one number — its
        // repeats are its extra links, not extra channels. Off by default: learned numbers stay put.
        var autoNumber = 0
        val numbers = HashMap<String, Int>()
        val stats = M3uParser.parse(
            // .m3u.gz files and links that answer with gzip bytes but no Content-Encoding (as guide links do) read as text.
            app.tiviate.core.io.Decompress.wrap(input).source().buffer(),
            onHeader = { header -> if (epgUrl == null) epgUrl = header.epgUrls.joinToString(",").ifEmpty { null } },
        ) { e ->
            val position = writer.count + 1
            val key = keys.keyFor(null, e.tvgId, e.name, e.groupTitle)
            writer.add(
                ChannelEntity(
                    playlistId = writer.playlistId,
                    stableKey = key,
                    number = e.tvgChno ?: (if (keepOneNumber) numbers.getOrPut(key.replace(REPEAT_SUFFIX, "")) { ++autoNumber } else position),
                    name = e.name,
                    groupName = e.groupTitle,
                    logoUrl = e.tvgLogo,
                    streamUrl = e.url,
                    tvgId = e.tvgId,
                    tvgName = e.tvgName,
                    userAgent = e.userAgent,
                    referrer = e.referrer,
                    headers = app.tiviate.core.m3u.StoredHeaders.encode(e.headers),
                    epgRef = null,
                    logoFallback = null,
                    catchupDays = e.catchupDays,
                    catchupType = e.catchup,
                    catchupSource = e.catchupSource,
                    drmScheme = e.drmScheme,
                    drmLicense = e.drmLicense,
                    manifestType = e.manifestType,
                    sortIndex = position,
                    syncStamp = writer.stamp,
                ),
            )
        }
        return PlaylistSyncResult(stats.entries, stats.skipped, epgUrl)
    }

    private fun syncXtream(p: PlaylistEntity, writer: ChannelWriter): PlaylistSyncResult {
        val main = XtreamUrls.normalizeServer(requireNotNull(p.xtreamServer))
        var creds = XtreamCredentials(main, requireNotNull(p.xtreamUser), requireNotNull(p.xtreamPass))
        fun account(c: XtreamCredentials) = http.getOrThrow(XtreamUrls.api(c), p.userAgent, "Account").use { XtreamJson.account(it.body.source()) }
        val account = try {
            account(creds)
        } catch (e: SyncException) {
            // The server doesn't answer: the provider's other addresses. The one that answers becomes the
            // server, so live TV, films and the guide all use it; the old one waits as a backup for next time.
            val backups = app.tiviate.core.xtream.XtreamServers.parse(p.xtreamBackupServers).filter { it != main }
            val (alt, found) = backups.firstNotNullOfOrNull { b -> runCatching { b to account(creds.copy(server = b)) }.getOrNull() } ?: throw e
            creds = creds.copy(server = alt)
            db.playlists().moveServerBlocking(p.id, alt, (listOf(main) + backups.filter { it != alt }).joinToString(", "))
            app.tiviate.data.EventLog.problem("Sync", "${p.name}: the server didn't answer (${e.message}); ${java.net.URI(alt).host} did, and is the server now")
            found
        }
        if (!account.authorized) throw SyncException("Xtream login failed — check the server, username and password")
        val ext = XtreamUrls.preferredExtension(account.allowedFormats, p.preferHls)

        val categoryList = http.getOrThrow(XtreamUrls.api(creds, "get_live_categories"), p.userAgent, "Categories")
            .use { XtreamJson.categories(it.body.source()) }
        // No groups this time although the playlist had them: a provider error page, not a real change.
        // Going on would strip every channel of its group (and bring back channels of hidden groups).
        if (categoryList.isEmpty() && db.channels().hasGroupsBlocking(p.id)) {
            throw SyncException("The provider didn't send its groups. Your channels were kept; try again later.")
        }
        val categories = categoryList.associate { it.id to it.name }
        // A stream's id written another way finds its category by the one spelling, but only when no category has
        // the id exactly as written: "07" and "7" can be two different categories, and then each keeps its own.
        val byForm = HashMap<String, String>().apply { categoryList.forEach { putIfAbsent(categoryKey(it.id), it.id) } }
        fun categoryOf(id: String) = if (id in categories) id else byForm[categoryKey(id)]
        // Groups show in the provider's category order (not where their first channel happens to be):
        // each category gets a band of sort positions, and channels keep the provider's order inside it.
        val rank = HashMap<String, Int>().apply { categoryList.forEach { putIfAbsent(it.id, size) } }
        val band = Int.MAX_VALUE.toLong() / (categoryList.size + 2)

        val keys = StableKeyAssigner()
        // Where each stream already shows, as one number per stream and group (lists run to 100,000 streams).
        val groupNumber = HashMap<String, Long>().apply { categories.values.forEach { putIfAbsent(it, size.toLong()) } }
        fun place(streamId: Long, group: String) = streamId * 1_048_576 + groupNumber.getValue(group)
        val placed = HashSet<Long>()
        val placedByIds = HashSet<Long>()
        var loaded = 0
        val count = slow.getOrThrow(XtreamUrls.api(creds, "get_live_streams"), p.userAgent, "Channels").use { response ->
            XtreamJson.liveStreams(response.body.source()) { s ->
                // provider "num" values often repeat; list order keeps number entry unambiguous. A channel listed in
                // several groups has one number: its rows are one channel, and later channels keep their numbers.
                val position = loaded + 1
                val before = writer.count
                fun row(key: String, categoryId: String?, group: String?) = ChannelEntity(
                    playlistId = writer.playlistId,
                    stableKey = key,
                    number = position,
                    name = s.name,
                    groupName = group,
                    logoUrl = s.icon,
                    streamUrl = XtreamUrls.live(creds, s.streamId, ext),
                    tvgId = s.epgChannelId,
                    tvgName = null,
                    userAgent = null,
                    referrer = null,
                    epgRef = null,
                    logoFallback = null,
                    catchupDays = if (s.tvArchive) s.tvArchiveDays else null,
                    catchupType = if (s.tvArchive) "xc" else null,
                    sortIndex = ((categoryId?.let(rank::get) ?: categoryList.size) * band + position)
                        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    syncStamp = writer.stamp,
                )
                // Newer panels put a stream in several groups (category_ids). Its first known group keeps the key it
                // always had ("x:<id>"), so favourites and history stay attached; each other group gets a row of its own
                // ("x:<id>@<category>", not a "#k" repeat, so "Play a channel's repeats as its sources" keeps it in that group).
                val ids = (listOfNotNull(s.categoryId) + s.otherCategoryIds).map { categoryOf(it) ?: it }
                val primary = ids.firstOrNull { it in categories } ?: s.categoryId
                val group = primary?.let(categories::get)
                // Some panels also list the stream once per group as separate items: a group category_ids already
                // gave it is not added again, but a plain repeat in the same group still is (it gets "#k" as before).
                val primarySlot = group?.let { place(s.streamId, it) }
                if (primarySlot == null || primarySlot !in placedByIds) {
                    writer.add(row(keys.keyFor(s.streamId, s.epgChannelId, s.name, group), primary, group))
                    primarySlot?.let(placed::add)
                }
                for (id in ids) {
                    val other = categories[id] ?: continue
                    val slot = place(s.streamId, other)
                    if (!placed.add(slot)) continue
                    placedByIds += slot
                    writer.add(row("x:${s.streamId}@$id", id, other))
                }
                if (writer.count > before) loaded++
            }
        }
        return PlaylistSyncResult(count, 0, XtreamUrls.xmltv(creds), account.timezone)
    }

    /** Panels write one category id as 7, "7", 7.0, "07" or " 7 " in their two lists: one spelling so they match. */
    private fun categoryKey(id: String): String {
        val t = id.trim()
        return t.toLongOrNull()?.toString() ?: t.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 && kotlin.math.abs(it) < 1e15 }?.toLong()?.toString() ?: t
    }

    /** A Stalker portal's channels, in its genres; each link is made when played (portal links expire). */
    private fun syncStalker(p: PlaylistEntity, writer: ChannelWriter): PlaylistSyncResult {
        val portal = requireNotNull(p.url)
        val lineup = stalker.lineup(portal, requireNotNull(p.xtreamUser), p.userAgent, p.xtreamPass)
        val root = portal.trim().substringBefore("://", "http") + "://" + portal.trim().substringAfter("://").substringBefore('/')
        for (c in lineup.channels) {
            val position = writer.count + 1
            writer.add(
                ChannelEntity(
                    playlistId = writer.playlistId,
                    stableKey = "k:${c.id}",
                    number = c.number ?: position,
                    name = c.name,
                    groupName = c.genreId?.let(lineup.groups::get),
                    // Some portals give their logos as paths on the portal itself.
                    logoUrl = c.logo?.let { if (it.startsWith("/")) root + it else it },
                    streamUrl = app.tiviate.data.stalker.StalkerLinks.of(p.id, c.cmd, c.id),
                    tvgId = c.xmltvId,
                    tvgName = null,
                    userAgent = null,
                    referrer = null,
                    epgRef = null,
                    logoFallback = null,
                    // GitHub #111: the portal's archive, played through its own guide (Catchup.STALKER).
                    catchupDays = c.archiveDays,
                    catchupType = c.archiveDays?.let { app.tiviate.core.catchup.Catchup.STALKER },
                    sortIndex = position,
                    syncStamp = writer.stamp,
                ),
            )
        }
        // shortcut: no guide from the portal itself (its get_epg_info); channels match an XMLTV link by their xmltv_id. Read the portal's guide if viewers ask.
        return PlaylistSyncResult(writer.count, 0, null)
    }

    /** Buffers rows and writes them in transactions of [BATCH] to keep memory flat on large playlists. */
    private inner class ChannelWriter(val playlistId: Long, val stamp: Long, private val onProgress: (Int) -> Unit) {
        private val buffer = ArrayList<ChannelEntity>(BATCH)
        var cleanName: (String) -> String = { it }
        var skipGroups: Set<String> = emptySet()
        var hideSeparators = false
        var count = 0
            private set

        /** Keeps the playlist's own name, shows the cleaned one, and dates new channels. */
        fun add(row: ChannelEntity) {
            if (row.groupName != null && row.groupName in skipGroups) return
            buffer += row.copy(originalName = row.name, name = cleanName(row.name), addedAt = stamp, hidden = row.hidden || (hideSeparators && NameEditor.isSeparator(row.name)))
            count++
            if (buffer.size >= BATCH) flush()
        }

        fun flush() {
            if (buffer.isEmpty()) return
            db.channels().upsertBlocking(playlistId, ArrayList(buffer))
            buffer.clear()
            onProgress(count)
        }
    }

    private companion object {
        const val BATCH = 500
        /** The "#k" StableKeyAssigner gives the k-th row of the same channel (compiled once: lists run to 100,000 rows). */
        val REPEAT_SUFFIX = Regex("""#\d+$""")
    }
}
