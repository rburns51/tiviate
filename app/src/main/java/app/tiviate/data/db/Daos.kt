package app.tiviate.data.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.room.Transaction
import androidx.room.Update
import app.tiviate.data.ChannelQuery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Dao
interface PlaylistDao {
    @Insert suspend fun insert(p: PlaylistEntity): Long
    @Update suspend fun update(p: PlaylistEntity)

    /** An Xtream account's backup address answered while the server didn't: it becomes the server. */
    @Query("UPDATE playlist SET xtreamServer = :server, xtreamBackupServers = :backups WHERE id = :id")
    fun moveServerBlocking(id: Long, server: String, backups: String)
    @Query("DELETE FROM playlist WHERE id = :id") suspend fun delete(id: Long)
    @Query("SELECT * FROM playlist WHERE id = :id") suspend fun get(id: Long): PlaylistEntity?

    /** Marks a finished sync without rewriting the rest of the row (the viewer may have edited it meanwhile). */
    @Query("UPDATE playlist SET lastSyncAt = :stamp, lastError = NULL, detectedEpgUrl = COALESCE(:epgUrl, detectedEpgUrl) WHERE id = :id")
    suspend fun markSynced(id: Long, stamp: Long, epgUrl: String?)

    @Query("UPDATE playlist SET serverTimezone = :zone WHERE id = :id")
    suspend fun setServerTimezone(id: Long, zone: String)

    @Query("UPDATE playlist SET lastError = :error WHERE id = :id")
    suspend fun setError(id: Long, error: String?)

    @Query("UPDATE playlist SET enabled = :on WHERE id = :id") suspend fun setEnabled(id: Long, on: Boolean)
    @Query("UPDATE playlist SET sortIndex = :index WHERE id = :id") suspend fun setSortIndex(id: Long, index: Int)
    @Query("SELECT * FROM playlist ORDER BY sortIndex, id") fun observeAll(): Flow<List<PlaylistEntity>>
    @Query("SELECT * FROM playlist ORDER BY sortIndex, id") suspend fun all(): List<PlaylistEntity>
}

@Dao
interface ChannelDao {
    /** Upsert by (playlistId, stableKey); the old row id is replaced. */
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertAll(rows: List<ChannelEntity>)

    /** Whole rows: a batch compares each channel with what is stored to skip rewriting unchanged rows. */
    @Query("SELECT * FROM channel WHERE playlistId = :playlistId AND stableKey IN (:keys)")
    fun storedBlocking(playlistId: Long, keys: List<String>): List<ChannelEntity>

    @Update fun updateAllBlocking(rows: List<ChannelEntity>)

    @Insert fun insertNewBlocking(rows: List<ChannelEntity>)

    @Query("UPDATE channel SET syncStamp = :stamp WHERE id IN (:ids)")
    fun stampBlocking(ids: List<Long>, stamp: Long)

    /**
     * Writes one sync batch (≤ 900 rows, the SQLite variable limit). Channels already stored are
     * updated in place: they keep their id (stable list keys) and guide link until the guide relinks,
     * and the search index stays in step (REPLACE's implicit delete skips the FTS trigger).
     * A channel stored exactly as it would be written only gets this sync's stamp: a full UPDATE sets every
     * column, so SQLite rewrites all four of the row's index entries, and on a resync most rows are unchanged.
     */
    @Transaction
    fun upsertBlocking(playlistId: Long, rows: List<ChannelEntity>) {
        val stored = storedBlocking(playlistId, rows.map { it.stableKey }).associateBy { it.stableKey }
        val (known, fresh) = rows.partition { it.stableKey in stored }
        val changed = ArrayList<ChannelEntity>(known.size)
        val unchanged = HashMap<Long, MutableList<Long>>() // stamp to ids
        for (r in known) {
            val s = stored.getValue(r.stableKey)
            val row = r.copy(
                id = s.id, epgRef = s.epgRef, logoFallback = s.logoFallback,
                name = if (s.renamed) s.name else r.name, renamed = s.renamed,
                hidden = s.hidden, customSort = s.customSort, addedAt = s.addedAt.takeIf { it > 0 } ?: r.addedAt,
                epgOverride = s.epgOverride, number = s.ownNumber ?: r.number, ownNumber = s.ownNumber,
            )
            if (row == s.copy(syncStamp = row.syncStamp)) unchanged.getOrPut(row.syncStamp) { ArrayList() } += s.id else changed += row
        }
        unchanged.forEach { (stamp, ids) -> stampBlocking(ids, stamp) }
        updateAllBlocking(changed)
        insertNewBlocking(fresh)
    }

    /** How many days back this playlist's archives reach (0: no channel has one; a week when it doesn't say). */
    @Query(
        """SELECT COALESCE(MAX(CASE WHEN catchupType IS NULL AND catchupSource IS NULL THEN 0
           WHEN COALESCE(catchupDays, 0) <= 0 THEN 7 ELSE catchupDays END), 0) FROM channel WHERE playlistId = :playlistId""",
    )
    fun archiveDays(playlistId: Long): Flow<Int>

    @Query("SELECT id, tvgId, tvgName, COALESCE(originalName, name) AS name, epgRef, logoFallback, epgOverride FROM channel WHERE playlistId = :playlistId")
    suspend fun matchRows(playlistId: Long): List<ChannelMatchRow>

    @Query("UPDATE channel SET epgRef = :epgRef, logoFallback = :logoFallback WHERE id = :id")
    fun setEpgBlocking(id: Long, epgRef: String?, logoFallback: String?)

    @Query("DELETE FROM channel WHERE playlistId = :playlistId AND syncStamp != :keepStamp")
    suspend fun deleteStale(playlistId: Long, keepStamp: Long): Int

    /** Channels per group (null: no group), for an update's report. Read from the (playlistId, groupName, sortIndex) index alone. */
    @Query("SELECT groupName AS name, COUNT(*) AS channels FROM channel WHERE playlistId = :playlistId GROUP BY groupName")
    fun groupSizesBlocking(playlistId: Long): List<GroupSize>

    /**
     * Channels per group, split into the rows update [stamp] wrote (fresh) and the older ones it is about to delete.
     * One pass over the playlist's rows by its index: the same rows [deleteStale] goes through right after.
     */
    @Query(
        """SELECT groupName AS name, syncStamp = :stamp AS fresh, COUNT(*) AS channels FROM channel
           WHERE playlistId = :playlistId GROUP BY groupName, syncStamp = :stamp""",
    )
    fun groupTalliesBlocking(playlistId: Long, stamp: Long): List<GroupTally>

    /** Guide channels the viewer assigned by hand ("<sourceId>:<xmltvId>") for one guide source. */
    @Query("SELECT DISTINCT epgOverride FROM channel WHERE epgOverride LIKE :sourceId || ':%'")
    suspend fun overridesForSource(sourceId: Long): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM channel WHERE playlistId = :playlistId AND groupName IS NOT NULL)")
    fun hasGroupsBlocking(playlistId: Long): Boolean

    @Query("DELETE FROM channel WHERE playlistId = :playlistId") suspend fun deleteAll(playlistId: Long)

    @Query("SELECT COUNT(*) FROM channel WHERE playlistId = :playlistId") suspend fun count(playlistId: Long): Int

    /** Shown channels the guide could not be matched to ("Channels without a guide"). */
    @Query("SELECT * FROM channel WHERE playlistId = :playlistId AND epgRef IS NULL AND hidden = 0 ORDER BY sortIndex")
    suspend fun withoutGuide(playlistId: Long): List<ChannelEntity>

    /**
     * Every group of the playlist with what both group lists need, in no order; also hidden groups whose channels weren't
     * loaded ("Don't load hidden groups"), so they can be shown again. The lists below put them in order with [inViewerOrder].
     */
    @Query(
        """SELECT c.groupName AS name, MAX(gp.displayName) AS label, COUNT(*) AS count,
             SUM(CASE WHEN c.hidden = 0 AND ${ChannelQuery.KIDS_OK} THEN 1 ELSE 0 END) AS shown,
             COALESCE(MAX(gp.hidden), 0) AS hidden, MIN(gp.position) AS position, MIN(c.sortIndex) AS firstIndex,
             MIN(CASE WHEN c.hidden = 0 AND ${ChannelQuery.KIDS_OK} THEN c.sortIndex END) AS shownFirstIndex
           FROM channel c LEFT JOIN group_pref gp ON gp.playlistId = c.playlistId AND gp.name = c.groupName
           WHERE c.playlistId = :playlistId
           GROUP BY c.groupName
           UNION ALL
           SELECT gp.name, gp.displayName, 0, 0, 1, gp.position, NULL, NULL FROM group_pref gp
           WHERE gp.playlistId = :playlistId AND gp.hidden = 1
             AND NOT EXISTS (SELECT 1 FROM channel c WHERE c.playlistId = gp.playlistId AND c.groupName = gp.name)""",
    )
    fun groupOrderRows(playlistId: Long): Flow<List<GroupOrderRow>>

    /**
     * Groups shown in the lists: not hidden, with channels the viewer sees, in the viewer's order, with own names.
     * Ordered over every group, hidden ones too, so a new group next to a hidden one sits where Manage groups shows it.
     */
    fun categories(playlistId: Long): Flow<List<CategoryRow>> = groupOrderRows(playlistId).map { rows ->
        inViewerOrder(rows, { it.position }, { it.shownFirstIndex ?: it.firstIndex })
            .filter { !it.hidden && it.shown > 0 }
            .map { CategoryRow(it.name, it.shown, it.label) }
    }

    /** Every provider group, hidden ones too, for "Manage groups", in the same order as [categories]. */
    fun allGroups(playlistId: Long): Flow<List<GroupRow>> = groupOrderRows(playlistId).map { rows ->
        inViewerOrder(rows.filter { it.name != null }, { it.position }, { it.firstIndex })
            .map { GroupRow(it.name!!, it.label, it.count, it.hidden, it.position) }
    }

    @RawQuery(observedEntities = [ChannelEntity::class, FavoriteEntity::class, HistoryEntity::class, GroupPrefEntity::class, CustomGroupMemberEntity::class])
    fun pageRaw(query: SupportSQLiteQuery): PagingSource<Int, ChannelEntity>

    /**
     * For lists that only read the channel and group tables (All channels and the provider's groups in any
     * order but "most watched"): saving watch history or a favourite doesn't reload them.
     */
    @RawQuery(observedEntities = [ChannelEntity::class, GroupPrefEntity::class])
    fun pageChannelsRaw(query: SupportSQLiteQuery): PagingSource<Int, ChannelEntity>

    @RawQuery suspend fun idsRaw(query: SupportSQLiteQuery): List<Long>

    // One transaction: a long list is read in several cursor windows, and a guide update rewriting channel links in
    // between made the windows disagree ("Row too big to fit into CursorWindow", crash report on 9,365 channels).
    @Transaction @RawQuery suspend fun listRaw(query: SupportSQLiteQuery): List<ChannelEntity>

    @Query("SELECT * FROM channel WHERE id = :id") suspend fun byId(id: Long): ChannelEntity?

    @Query("UPDATE channel SET hidden = :hidden WHERE playlistId = :playlistId AND stableKey IN (:keys)")
    suspend fun setHidden(playlistId: Long, keys: List<String>, hidden: Boolean)

    @Query("UPDATE channel SET hidden = 0 WHERE playlistId = :playlistId")
    suspend fun showAll(playlistId: Long)

    @Query("UPDATE channel SET customSort = :customSort WHERE id = :id") suspend fun setCustomSort(id: Long, customSort: Int?)

    /** "Reset order": the playlist's own order again, for one group or (null) all channels. */
    @Query("UPDATE channel SET customSort = NULL WHERE playlistId = :playlistId AND (:group IS NULL OR groupName = :group)")
    suspend fun clearCustomSort(playlistId: Long, group: String?)

    @Query("UPDATE channel SET name = :name, renamed = :renamed WHERE id = :id") suspend fun setName(id: Long, name: String, renamed: Boolean)
    @Query("UPDATE channel SET number = :number, ownNumber = :number WHERE id = :id") suspend fun setOwnNumber(id: Long, number: Int)
    @Query("UPDATE channel SET hidden = :hidden WHERE playlistId = :playlistId AND id IN (:ids)") suspend fun setSeparatorsHidden(playlistId: Long, hidden: Boolean, ids: List<Long>)
    /** Any channel of the playlist with this number, shown or not (a number is given once per playlist). */
    @Query("SELECT * FROM channel WHERE playlistId = :playlistId AND number = :number LIMIT 1") suspend fun anyByNumber(playlistId: Long, number: Int): ChannelEntity?

    @Query("UPDATE channel SET epgOverride = :ref, epgRef = :ref, logoFallback = :logo WHERE id = :id")
    suspend fun setEpgOverride(id: Long, ref: String?, logo: String?)

    /** "No guide": never matched again ([app.tiviate.data.sync.EpgLinker.NO_GUIDE]). */
    @Query("UPDATE channel SET epgOverride = 'none', epgRef = NULL, logoFallback = NULL WHERE id = :id")
    suspend fun setNoGuide(id: Long)

    @Query("SELECT id, originalName, name, renamed FROM channel WHERE playlistId = :playlistId")
    suspend fun nameRows(playlistId: Long): List<NameRow>

    @Query(
        """SELECT * FROM channel WHERE playlistId = :playlistId AND (:group IS NULL OR groupName = :group)
           ORDER BY sortIndex""",
    )
    fun pageInGroup(playlistId: Long, group: String?): PagingSource<Int, ChannelEntity>

    @Query(
        """SELECT * FROM channel WHERE playlistId = :playlistId AND (:group IS NULL OR groupName = :group)
           AND sortIndex > :sortIndex ORDER BY sortIndex LIMIT 1""",
    )
    suspend fun next(playlistId: Long, group: String?, sortIndex: Int): ChannelEntity?

    @Query(
        """SELECT * FROM channel WHERE playlistId = :playlistId AND (:group IS NULL OR groupName = :group)
           AND sortIndex < :sortIndex ORDER BY sortIndex DESC LIMIT 1""",
    )
    suspend fun previous(playlistId: Long, group: String?, sortIndex: Int): ChannelEntity?

    @Query("SELECT * FROM channel WHERE playlistId = :playlistId AND (:group IS NULL OR groupName = :group) ORDER BY sortIndex LIMIT 1")
    suspend fun first(playlistId: Long, group: String?): ChannelEntity?

    @Query("SELECT * FROM channel WHERE playlistId = :playlistId AND (:group IS NULL OR groupName = :group) ORDER BY sortIndex DESC LIMIT 1")
    suspend fun last(playlistId: Long, group: String?): ChannelEntity?

    @Query(
        """SELECT COUNT(*) FROM channel WHERE playlistId = :playlistId AND (:group IS NULL OR groupName = :group)
           AND sortIndex < :sortIndex""",
    )
    suspend fun positionOf(playlistId: Long, group: String?, sortIndex: Int): Int

    @Query("SELECT * FROM channel WHERE playlistId = :playlistId AND stableKey = :stableKey")
    suspend fun byKey(playlistId: Long, stableKey: String): ChannelEntity?

    @Query("SELECT * FROM channel WHERE playlistId = :playlistId AND stableKey = :stableKey")
    fun observeByKey(playlistId: Long, stableKey: String): Flow<ChannelEntity?>

    @Query("SELECT c.* FROM channel c WHERE c.playlistId = :playlistId AND c.number = :number AND c.hidden = 0 AND ${ChannelQuery.KIDS_OK} ORDER BY c.sortIndex LIMIT 1")
    suspend fun byNumber(playlistId: Long, number: Int): ChannelEntity?

    @Query(
        """SELECT c.* FROM channel c JOIN channel_fts ON c.id = channel_fts.rowid
           WHERE channel_fts MATCH :ftsQuery AND c.playlistId = :playlistId AND ${ChannelQuery.VISIBLE}
           ORDER BY c.sortIndex LIMIT :limit""",
    )
    suspend fun search(playlistId: Long, ftsQuery: String, limit: Int = 50): List<ChannelEntity>

    /** The names of a playlist's visible channels: search checks its index against them (GitHub #52). */
    @Query("SELECT c.name FROM channel c WHERE c.playlistId = :playlistId AND ${ChannelQuery.VISIBLE}")
    suspend fun visibleNames(playlistId: Long): List<String>

    /** Sedate TV's Smart Match: a playlist's visible channels, as much of each as its index needs. */
    @Query("SELECT c.name AS name, c.groupName AS groupName, c.epgRef AS epgRef FROM channel c WHERE c.playlistId = :playlistId AND ${ChannelQuery.VISIBLE} ORDER BY c.sortIndex")
    suspend fun visibleBrief(playlistId: Long): List<ChannelBrief>

    /** The visible channels with one of these names, in list order. */
    @Query("SELECT c.* FROM channel c WHERE c.playlistId = :playlistId AND c.name IN (:names) AND ${ChannelQuery.VISIBLE} ORDER BY c.sortIndex")
    suspend fun byNames(playlistId: Long, names: List<String>): List<ChannelEntity>

    /** [search] with the shortest names first, so a network's own channels ("FOX 5") aren't cut off by its many others in a big list. */
    @Query(
        """SELECT c.* FROM channel c JOIN channel_fts ON c.id = channel_fts.rowid
           WHERE channel_fts MATCH :ftsQuery AND c.playlistId = :playlistId AND ${ChannelQuery.VISIBLE}
           ORDER BY length(c.name), c.sortIndex LIMIT :limit""",
    )
    suspend fun searchShortest(playlistId: Long, ftsQuery: String, limit: Int = 200): List<ChannelEntity>

    @Query("SELECT * FROM channel WHERE playlistId = :playlistId ORDER BY sortIndex")
    suspend fun allInPlaylist(playlistId: Long): List<ChannelEntity>

    @Query("UPDATE channel SET epgRef = :epgRef, logoFallback = :logoFallback WHERE id = :id")
    suspend fun setEpg(id: Long, epgRef: String?, logoFallback: String?)

    /** The visible channels ([ChannelQuery.VISIBLE]) on these guide channels. */
    @Query("SELECT c.* FROM channel c WHERE c.playlistId = :playlistId AND c.epgRef IN (:refs) AND ${ChannelQuery.VISIBLE} ORDER BY c.sortIndex")
    suspend fun byEpgRefs(playlistId: Long, refs: List<String>): List<ChannelEntity>

    /** Visible channels in groups that may be the provider's events ("LIVE EVENTS", "PPV"…); EventChannels decides. */
    @Query(
        """SELECT c.* FROM channel c WHERE c.playlistId = :playlistId AND ${ChannelQuery.VISIBLE}
           AND (c.groupName LIKE '%event%' OR c.groupName LIKE '%ppv%' OR c.groupName LIKE '%pay per view%' OR c.groupName LIKE '%nement%')
           ORDER BY c.sortIndex LIMIT 3000""",
    )
    suspend fun eventCandidates(playlistId: Long): List<ChannelEntity>

    @Query("SELECT DISTINCT epgRef FROM channel WHERE playlistId = :playlistId AND epgRef IS NOT NULL")
    suspend fun epgRefs(playlistId: Long): List<String>

    /** True once a channel of the playlist has a guide (Sports is offered then). */
    @Query("SELECT EXISTS(SELECT 1 FROM channel WHERE playlistId = :playlistId AND epgRef IS NOT NULL)")
    fun hasGuide(playlistId: Long): Flow<Boolean>

    /** True when a channel has an archive: only then is the Catch-up group offered (an empty one trapped the remote). */
    @Query("SELECT EXISTS(SELECT 1 FROM channel WHERE playlistId = :playlistId AND (catchupType IS NOT NULL OR catchupSource IS NOT NULL OR COALESCE(catchupDays, 0) > 0))")
    fun hasCatchup(playlistId: Long): Flow<Boolean>

    /**
     * Rows of [playlistIds] that may be the same channel: tvg-id or guide id in [ids] (lower case), or the
     * provider's name fits [namePattern]; id hits first, then short names. Leaves out what the viewer hid.
     * shortcut: scans the other playlists' rows (no tvgId/name index); add a matchName column + indexes in a
     * 5->6 migration if big lists make the lookup slow. LIKE folds ASCII case only, so accent/Cyrillic case
     * variants miss the name stage.
     */
    @Query(
        """SELECT c.* FROM channel c LEFT JOIN group_pref gp ON gp.playlistId = c.playlistId AND gp.name = c.groupName
           WHERE c.playlistId IN (:playlistIds) AND c.hidden = 0 AND COALESCE(gp.hidden, 0) = 0 AND ${ChannelQuery.KIDS_OK}
             AND (lower(trim(c.tvgId)) IN (:ids) OR lower(substr(c.epgRef, instr(c.epgRef, ':') + 1)) IN (:ids)
                  OR COALESCE(c.originalName, c.name) LIKE :namePattern)
           ORDER BY CASE WHEN lower(trim(c.tvgId)) IN (:ids) OR lower(substr(c.epgRef, instr(c.epgRef, ':') + 1)) IN (:ids) THEN 0 ELSE 1 END,
             length(COALESCE(c.originalName, c.name))
           LIMIT 200""",
    )
    suspend fun sameChannelCandidates(playlistIds: List<Long>, ids: List<String>, namePattern: String?): List<ChannelEntity>

    /** The same channel's other rows inside its own playlist (multi-source lists): visible ones only, list order. */
    @Query(
        """SELECT c.* FROM channel c LEFT JOIN group_pref gp ON gp.playlistId = c.playlistId AND gp.name = c.groupName
           WHERE c.playlistId = :playlistId AND c.id != :excludeId AND c.hidden = 0 AND COALESCE(gp.hidden, 0) = 0 AND ${ChannelQuery.KIDS_OK}
             AND (lower(trim(c.tvgId)) IN (:ids) OR lower(substr(c.epgRef, instr(c.epgRef, ':') + 1)) IN (:ids)
                  OR COALESCE(c.originalName, c.name) LIKE :namePattern)
           ORDER BY c.sortIndex
           LIMIT 50""",
    )
    suspend fun siblingCandidates(playlistId: Long, excludeId: Long, ids: List<String>, namePattern: String?): List<ChannelEntity>
}

@Dao
interface OrganiseDao {
    @Query("SELECT * FROM group_pref WHERE playlistId = :playlistId AND name = :name")
    suspend fun groupPref(playlistId: Long, name: String): GroupPrefEntity?

    @Query("SELECT * FROM group_pref WHERE playlistId = :playlistId")
    suspend fun groupPrefs(playlistId: Long): List<GroupPrefEntity>

    @Query("SELECT name FROM group_pref WHERE playlistId = :playlistId AND hidden = 1")
    suspend fun hiddenGroupNames(playlistId: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putGroupPref(p: GroupPrefEntity)

    @Query("SELECT * FROM custom_group WHERE playlistId = :playlistId ORDER BY position, id")
    fun customGroups(playlistId: Long): Flow<List<CustomGroupEntity>>

    @Insert suspend fun insertCustomGroup(g: CustomGroupEntity): Long
    @Update suspend fun updateCustomGroup(g: CustomGroupEntity)
    @Query("SELECT * FROM custom_group WHERE id = :id") suspend fun customGroup(id: Long): CustomGroupEntity?

    @Query("DELETE FROM custom_group WHERE id = :id") suspend fun deleteCustomGroup(id: Long)
    @Query("DELETE FROM custom_group_member WHERE groupId = :groupId") suspend fun clearMembers(groupId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addMembers(members: List<CustomGroupMemberEntity>)

    @Query("DELETE FROM custom_group_member WHERE groupId = :groupId AND stableKey IN (:keys)")
    suspend fun removeMembers(groupId: Long, keys: List<String>)

    @Query("SELECT COALESCE(MAX(position), -1) FROM custom_group_member WHERE groupId = :groupId")
    suspend fun lastMemberPosition(groupId: Long): Int

    @Query("UPDATE custom_group_member SET position = :position WHERE groupId = :groupId AND stableKey = :key")
    suspend fun setMemberPosition(groupId: Long, key: String, position: Int)

    @Query("SELECT stableKey FROM custom_group_member WHERE groupId = :groupId")
    suspend fun memberKeys(groupId: Long): List<String>

    @Query("DELETE FROM custom_group_member WHERE groupId IN (SELECT id FROM custom_group WHERE playlistId = :playlistId)")
    suspend fun clearMembersOfPlaylist(playlistId: Long)
    @Query("DELETE FROM custom_group WHERE playlistId = :playlistId") suspend fun clearCustomGroups(playlistId: Long)
    @Query("DELETE FROM group_pref WHERE playlistId = :playlistId") suspend fun clearGroupPrefs(playlistId: Long)
}

@Dao
interface FavoriteDao {
    @Query("SELECT EXISTS(SELECT 1 FROM favorite WHERE playlistId = :playlistId AND stableKey = :key)")
    suspend fun isFavorite(playlistId: Long, key: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(f: FavoriteEntity)

    @Query("DELETE FROM favorite WHERE playlistId = :playlistId AND stableKey = :key")
    suspend fun delete(playlistId: Long, key: String)

    /** Adds or removes; returns true when the channel is now a favorite. */
    @Transaction
    suspend fun toggle(playlistId: Long, key: String, nowMs: Long): Boolean =
        if (isFavorite(playlistId, key)) { delete(playlistId, key); false } else { insert(FavoriteEntity(playlistId, key, nowMs)); true }

    @Query("DELETE FROM favorite WHERE playlistId = :playlistId") suspend fun clear(playlistId: Long)

    @Query("SELECT stableKey FROM favorite WHERE playlistId = :playlistId")
    fun observeKeys(playlistId: Long): Flow<List<String>>

    @Query(
        """SELECT channel.* FROM favorite JOIN channel ON channel.playlistId = favorite.playlistId
           AND channel.stableKey = favorite.stableKey WHERE favorite.playlistId = :playlistId ORDER BY favorite.position, favorite.addedAt""",
    )
    fun favoriteChannels(playlistId: Long): Flow<List<ChannelEntity>>

    @Query("UPDATE favorite SET position = :position WHERE playlistId = :playlistId AND stableKey = :key")
    suspend fun setPosition(playlistId: Long, key: String, position: Int)

    @Query("UPDATE favorite SET globalPosition = :position WHERE playlistId = :playlistId AND stableKey = :key")
    suspend fun setGlobalPosition(playlistId: Long, key: String, position: Int)

    @Query("UPDATE favorite SET globalPosition = NULL")
    suspend fun clearGlobalPositions()
}

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history WHERE playlistId = :playlistId AND stableKey = :key")
    suspend fun entry(playlistId: Long, key: String): HistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(h: HistoryEntity)

    @Query(
        """DELETE FROM history WHERE playlistId = :playlistId AND stableKey NOT IN
           (SELECT stableKey FROM history WHERE playlistId = :playlistId ORDER BY lastWatchedAt DESC LIMIT :keep)""",
    )
    suspend fun trim(playlistId: Long, keep: Int)

    @Transaction
    suspend fun record(playlistId: Long, key: String, nowMs: Long, watchedSec: Int, keep: Int = 50) {
        val existing = entry(playlistId, key)
        put(HistoryEntity(playlistId, key, nowMs, (existing?.totalWatchSec ?: 0) + watchedSec))
        trim(playlistId, keep)
    }

    @Query(
        """SELECT channel.* FROM history JOIN channel ON channel.playlistId = history.playlistId
           AND channel.stableKey = history.stableKey WHERE history.playlistId = :playlistId
           ORDER BY history.lastWatchedAt DESC LIMIT :limit""",
    )
    fun recent(playlistId: Long, limit: Int = 500): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM history WHERE playlistId = :playlistId ORDER BY lastWatchedAt DESC LIMIT 1")
    suspend fun lastWatched(playlistId: Long): HistoryEntity?

    @Query("DELETE FROM history WHERE playlistId = :playlistId") suspend fun clear(playlistId: Long)

    /** One channel out of Recent (and its watch time). */
    @Query("DELETE FROM history WHERE playlistId = :playlistId AND stableKey = :key") suspend fun remove(playlistId: Long, key: String)
}

@Dao
interface EpgDao {
    /** When the last stored programme ends (null with no guide data). */
    @Query("SELECT MAX(stopMs) FROM programme") suspend fun latestStop(): Long?

    @Insert suspend fun insertSource(s: EpgSourceEntity): Long
    @Update suspend fun updateSource(s: EpgSourceEntity)
    @Query("DELETE FROM epg_source WHERE id = :id") suspend fun deleteSource(id: Long)
    @Query("UPDATE epg_source SET priority = :priority WHERE id = :id") suspend fun setSourcePriority(id: Long, priority: Int)
    @Query("SELECT * FROM epg_source WHERE id = :id") suspend fun source(id: Long): EpgSourceEntity?
    @Query("SELECT * FROM epg_source ORDER BY origin, priority, id") fun observeSources(): Flow<List<EpgSourceEntity>>

    /** The playlist's AUTO source plus every MANUAL source, in priority order. */
    @Query(
        """SELECT * FROM epg_source WHERE enabled = 1 AND ((origin = 'AUTO' AND playlistId = :playlistId) OR origin = 'MANUAL')
           ORDER BY CASE origin WHEN 'AUTO' THEN 0 ELSE 1 END, priority, id""",
    )
    suspend fun sourcesFor(playlistId: Long): List<EpgSourceEntity>

    /** Guide channels ("sourceId:xmltvId") with programmes that end after [afterMs]. */
    @Query("SELECT DISTINCT epgRef FROM programme WHERE stopMs > :afterMs")
    suspend fun refsWithProgrammesAfter(afterMs: Long): List<String>

    @Query("SELECT * FROM epg_source WHERE origin = 'AUTO' AND playlistId = :playlistId LIMIT 1")
    suspend fun autoSource(playlistId: Long): EpgSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertChannels(rows: List<EpgChannelEntity>)
    @Query("DELETE FROM epg_channel WHERE sourceId = :sourceId") suspend fun deleteChannels(sourceId: Long)
    @Query("DELETE FROM programme WHERE sourceId = :sourceId") suspend fun deleteProgrammes(sourceId: Long)
    @Query("SELECT * FROM epg_channel WHERE sourceId = :sourceId") suspend fun channels(sourceId: Long): List<EpgChannelEntity>

    @Insert suspend fun insertProgrammes(rows: List<ProgrammeEntity>)

    /** Blocking variant for the streaming XMLTV parser callbacks. */
    @Insert fun insertProgrammesBlocking(rows: List<ProgrammeEntity>)

    @Transaction
    suspend fun replaceChannels(sourceId: Long, rows: List<EpgChannelEntity>) {
        deleteChannels(sourceId)
        rows.chunked(500).forEach { insertChannels(it) }
    }

    @Query(
        """SELECT p.* FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
           WHERE p.epgRef IN (:refs) AND p.stopMs > :fromMs AND p.startMs < :toMs ORDER BY p.epgRef, p.startMs""",
    )
    suspend fun programmesFor(refs: List<String>, fromMs: Long, toMs: Long): List<ProgrammeEntity>

    /** Titles with [text] between [fromMs] and [toMs], the nearest to [nowMs] first: one pass over the guide (GitHub #52). */
    @Query(
        """SELECT p.* FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
           WHERE p.title LIKE '%' || :text || '%' AND p.stopMs > :fromMs AND p.startMs < :toMs ORDER BY ABS(p.startMs - :nowMs) LIMIT :limit""",
    )
    suspend fun searchProgrammes(text: String, fromMs: Long, toMs: Long, nowMs: Long, limit: Int): List<ProgrammeEntity>

    /** Sedate TV's Smart Match: what starts between [fromMs] and [toMs] (and with [onNow], what is on at [fromMs]), as much of each as its index needs. */
    @Query(
        """SELECT p.epgRef AS epgRef, p.startMs AS startMs, p.stopMs AS stopMs, p.title AS title, substr(p.description, 1, 240) AS description, p.category AS category
           FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
           WHERE p.startMs < :toMs AND ((:onNow AND p.stopMs > :fromMs AND p.startMs < :fromMs) OR p.startMs >= :fromMs) ORDER BY p.startMs""",
    )
    suspend fun brief(fromMs: Long, toMs: Long, onNow: Boolean): List<ProgrammeBrief>

    /** Sports, step 1: the categories of what starts in [fromMs, toMs) on the playlist's visible channels and runs past [nowMs]. */
    @Query(
        """SELECT DISTINCT p.category FROM programme p JOIN epg_source s ON s.id = p.sourceId AND p.generation = s.activeGeneration
           WHERE p.category IS NOT NULL AND p.startMs >= :fromMs AND p.startMs < :toMs AND p.stopMs > :nowMs
             AND p.epgRef IN (SELECT c.epgRef FROM channel c WHERE c.playlistId = :playlistId AND ${ChannelQuery.VISIBLE})""",
    )
    suspend fun categoriesBetween(playlistId: Long, fromMs: Long, toMs: Long, nowMs: Long): List<String>

    /** Sports, step 2 (built in SportsFinder: Room's compile-time check of its many LIKEs never finishes). */
    @RawQuery suspend fun programmesRaw(query: SupportSQLiteQuery): List<ProgrammeEntity>

    @Query("SELECT COUNT(*) FROM programme WHERE sourceId = :sourceId") suspend fun countProgrammes(sourceId: Long): Int

    @Query("SELECT EXISTS(SELECT 1 FROM programme WHERE sourceId = :sourceId AND stopMs > :afterMs)")
    suspend fun hasProgrammesAfter(sourceId: Long, afterMs: Long): Boolean

    @Query("UPDATE programme SET startMs = startMs + :deltaMs, stopMs = stopMs + :deltaMs WHERE epgRef = :epgRef")
    suspend fun shiftProgrammesOf(epgRef: String, deltaMs: Long)

    @Query("UPDATE programme SET startMs = startMs + :deltaMs, stopMs = stopMs + :deltaMs WHERE sourceId = :sourceId")
    suspend fun shiftProgrammes(sourceId: Long, deltaMs: Long)

    @Query("UPDATE epg_source SET activeGeneration = :generation WHERE id = :sourceId")
    suspend fun setActiveGeneration(sourceId: Long, generation: Int)

    @Query("DELETE FROM programme WHERE sourceId = :sourceId AND generation != :keep")
    suspend fun deleteOtherGenerations(sourceId: Long, keep: Int)

    @Query("DELETE FROM programme WHERE sourceId = :sourceId AND generation = :generation")
    suspend fun deleteGeneration(sourceId: Long, generation: Int)

    /**
     * Moves programmes that aired into [newGeneration] where it doesn't list that time any more: most
     * providers' guides start at "now". Kept since [keepFromMs], or [archiveFromMs] for channels with an archive.
     */
    @Query(
        """UPDATE programme SET generation = :newGeneration
           WHERE sourceId = :sourceId AND generation = (SELECT activeGeneration FROM epg_source WHERE id = :sourceId) AND startMs < :nowMs
             AND (stopMs > :keepFromMs OR (stopMs > :archiveFromMs AND epgRef IN (
               SELECT epgRef FROM channel WHERE epgRef IS NOT NULL AND (catchupType IS NOT NULL OR catchupSource IS NOT NULL))))
             AND stopMs <= COALESCE((SELECT MIN(n.startMs) FROM programme n WHERE n.epgRef = programme.epgRef AND n.generation = :newGeneration), :nowMs)""",
    )
    suspend fun carryOverPast(sourceId: Long, newGeneration: Int, nowMs: Long, keepFromMs: Long, archiveFromMs: Long)

    /**
     * Programmes a guide lists twice for a channel (GitHub #7, #29: once more with a "." added, at the same start or a few
     * seconds later): the first stays. A copy has the same title bar a trailing "." and overlaps it; back-to-back episodes don't.
     */
    @Query(
        """DELETE FROM programme WHERE sourceId = :sourceId AND generation = :generation AND (id NOT IN (
             SELECT MIN(id) FROM programme WHERE sourceId = :sourceId AND generation = :generation GROUP BY epgRef, startMs)
           OR EXISTS (SELECT 1 FROM programme o WHERE o.epgRef = programme.epgRef AND o.sourceId = programme.sourceId
             AND o.generation = programme.generation AND o.startMs BETWEEN programme.startMs - 300000 AND programme.startMs + 300000
             AND o.id < programme.id AND o.stopMs > programme.startMs AND o.startMs < programme.stopMs
             AND rtrim(o.title, '. ') = rtrim(programme.title, '. ')))""",
    )
    suspend fun deleteRepeats(sourceId: Long, generation: Int)

    /** Guide links that failed this refresh: their channels keep the programmes they had. */
    @Query(
        """UPDATE programme SET generation = :newGeneration WHERE sourceId = :sourceId
           AND generation = (SELECT activeGeneration FROM epg_source WHERE id = :sourceId)
           AND epgRef NOT IN (SELECT DISTINCT epgRef FROM programme WHERE sourceId = :sourceId AND generation = :newGeneration)""",
    )
    suspend fun carryOverMissing(sourceId: Long, newGeneration: Int)

    /**
     * Makes [newGeneration] visible (with what already aired) and drops every other generation of the source atomically.
     * [keepMissing]: some of the source's links failed, so channels the new generation lacks keep what they had.
     */
    @Transaction
    suspend fun swapGeneration(sourceId: Long, newGeneration: Int, nowMs: Long = 0, keepFromMs: Long = 0, archiveFromMs: Long = 0, keepMissing: Boolean = false) {
        deleteRepeats(sourceId, newGeneration)
        if (keepMissing) carryOverMissing(sourceId, newGeneration)
        carryOverPast(sourceId, newGeneration, nowMs, keepFromMs, archiveFromMs)
        setActiveGeneration(sourceId, newGeneration)
        deleteOtherGenerations(sourceId, newGeneration)
    }

    /** Drops what ended before [beforeMs]; for channels with an archive only what ended before [archiveBeforeMs]. */
    @Query(
        """DELETE FROM programme WHERE stopMs < :archiveBeforeMs OR (stopMs < :beforeMs AND epgRef NOT IN (
             SELECT epgRef FROM channel WHERE epgRef IS NOT NULL AND (catchupType IS NOT NULL OR catchupSource IS NOT NULL)))""",
    )
    suspend fun deleteEndedBefore(beforeMs: Long, archiveBeforeMs: Long): Int
}

/** [ChannelDao.groupSizesBlocking]. */
data class GroupSize(val name: String?, val channels: Int)

/** [ChannelDao.groupTalliesBlocking]. */
data class GroupTally(val name: String?, val fresh: Boolean, val channels: Int)
