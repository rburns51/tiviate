package app.tiviate.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey

/** STALKER: a Stalker (Ministra) portal, as MAG set-top boxes use; its address is [PlaylistEntity.url], its MAC [PlaylistEntity.xtreamUser]. */
enum class PlaylistType { M3U_URL, M3U_FILE, XTREAM, STALKER }

enum class EpgOrigin { AUTO, MANUAL }

@Entity(tableName = "playlist")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val type: PlaylistType,
    /** M3U link, the content/file URI of a local playlist, or a Stalker portal's address. */
    val url: String? = null,
    val xtreamServer: String? = null,
    /** Xtream: the username. Stalker portal: the MAC address (no new column: no database migration). */
    val xtreamUser: String? = null,
    val xtreamPass: String? = null,
    val preferHls: Boolean = false,
    val userAgent: String? = null,
    /** EPG URL typed by the user when adding the playlist. */
    val epgUrl: String? = null,
    /** EPG URL found in the playlist header or derived from Xtream. */
    val detectedEpgUrl: String? = null,
    val lastSyncAt: Long? = null,
    val lastError: String? = null,
    val enabled: Boolean = true,
    /** What to load (an imd-tv idea, 0.7.4): a live-only account skips its films and series, a films-only one its channels. */
    @ColumnInfo(defaultValue = "1") val loadLive: Boolean = true,
    @ColumnInfo(defaultValue = "1") val loadMovies: Boolean = true,
    @ColumnInfo(defaultValue = "1") val loadSeries: Boolean = true,
    val sortIndex: Int = 0,
    /** Names editor: comma-separated prefixes / suffixes removed from channel names (e.g. "UK:", "| FHD"). */
    val namePrefixes: String? = null,
    val nameSuffixes: String? = null,
    /** Xtream: the server's time zone (its catch-up links use local time); null = UTC. */
    val serverTimezone: String? = null,
    /** Xtream: the provider's other addresses ("b.tv:8080, c.tv"), tried when the server doesn't answer. */
    val xtreamBackupServers: String? = null,
    /** The same on every TV of an account (the account sync's key); local [id]s differ from TV to TV. */
    @ColumnInfo(defaultValue = "") val uuid: String = newUuid(),
)

/** A new random id for [PlaylistEntity.uuid], [CustomGroupEntity.uuid] and [ProfileEntity.uuid]. */
fun newUuid(): String = java.util.UUID.randomUUID().toString()

/** Playlists with the same Xtream login share one provider account (one connection limit). */
val PlaylistEntity.accountKey: String
    get() = if (type == PlaylistType.XTREAM && xtreamServer != null && xtreamUser != null) "${xtreamServer.lowercase()}|$xtreamUser" else "playlist:$id"

@Entity(
    tableName = "channel",
    indices = [
        Index(value = ["playlistId", "stableKey"], unique = true),
        Index(value = ["playlistId", "groupName", "sortIndex"]),
        Index(value = ["playlistId", "sortIndex"]),
        Index(value = ["playlistId", "number"]),
    ],
)
data class ChannelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val stableKey: String,
    val number: Int,
    val name: String,
    val groupName: String?,
    val logoUrl: String?,
    val streamUrl: String,
    val tvgId: String?,
    val tvgName: String?,
    val userAgent: String?,
    val referrer: String?,
    /** "sourceId:xmltvId" of the matched EPG channel, or null. */
    val epgRef: String?,
    /** Logo from the EPG `<channel><icon>`, used when [logoUrl] is missing or fails. */
    val logoFallback: String?,
    val catchupDays: Int?,
    val sortIndex: Int,
    val syncStamp: Long,
    /** The name exactly as the playlist has it ([name] may be cleaned by the names editor or renamed). */
    val originalName: String? = null,
    @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
    /** Position chosen by the viewer ("Reorder channels"); null = playlist order. */
    val customSort: Int? = null,
    /** First time this channel appeared in the playlist (for "newest first"). */
    @ColumnInfo(defaultValue = "0") val addedAt: Long = 0,
    /** Guide link chosen by hand ("Assign guide"); wins over automatic matching. */
    val epgOverride: String? = null,
    /** True when the viewer renamed the channel; syncs then keep [name]. */
    @ColumnInfo(defaultValue = "0") val renamed: Boolean = false,
    /** Catch-up: the playlist's `catchup` type ("xc" for Xtream archives) and `catchup-source` template. */
    val catchupType: String? = null,
    val catchupSource: String? = null,
    /** DRM from the playlist's `#KODIPROP` lines (see [app.tiviate.core.drm.Drm]) and its stated stream type. */
    val drmScheme: String? = null,
    val drmLicense: String? = null,
    val manifestType: String? = null,
    /** The viewer's own number for it (0.7.4, an imd-tv idea); syncs then keep [number]. */
    val ownNumber: Int? = null,
    /** Other request headers from the playlist (`#EXTHTTP`, `link|Cookie=…`), see [app.tiviate.core.m3u.StoredHeaders]. */
    val headers: String? = null,
) {
    /** What every request for this channel's stream sends, besides its User-Agent. */
    fun requestHeaders(): Map<String, String> =
        app.tiviate.core.m3u.StoredHeaders.decode(headers) + listOfNotNull(referrer?.let { "Referer" to it })

    /**
     * The same channel as [other]: same key in the same playlist. Two playlists from one provider (or one M3U added
     * twice) share keys, and Global favorites or Recent list both copies; each is its own channel to tune.
     */
    fun sameAs(other: ChannelEntity?): Boolean = other != null && stableKey == other.stableKey && playlistId == other.playlistId
}

/** unicode61: Cyrillic, Greek and accented names match whatever the case typed (GitHub #32). */
@Fts4(contentEntity = ChannelEntity::class, tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "channel_fts")
data class ChannelFts(val name: String)

@Entity(tableName = "favorite", primaryKeys = ["playlistId", "stableKey"])
data class FavoriteEntity(
    val playlistId: Long,
    val stableKey: String,
    val addedAt: Long,
    @ColumnInfo(defaultValue = "0") val position: Int = 0,
    /** Its place in Global favorites, arranged across playlists (Juan Carlos); null until the viewer arranges them. */
    val globalPosition: Int? = null,
)

/** Viewer choices for a provider group: hidden, position in the groups list, own name. */
@Entity(tableName = "group_pref", primaryKeys = ["playlistId", "name"])
data class GroupPrefEntity(
    val playlistId: Long,
    val name: String,
    @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
    val position: Int? = null,
    val displayName: String? = null,
)

/** A group the viewer made ("Create group"); channels are added by stable key. */
@Entity(tableName = "custom_group", indices = [Index(value = ["playlistId"])])
data class CustomGroupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val name: String,
    @ColumnInfo(defaultValue = "0") val position: Int = 0,
    @ColumnInfo(defaultValue = "") val uuid: String = newUuid(),
)

@Entity(tableName = "custom_group_member", primaryKeys = ["groupId", "stableKey"])
data class CustomGroupMemberEntity(val groupId: Long, val stableKey: String, @ColumnInfo(defaultValue = "0") val position: Int = 0)

@Entity(tableName = "history", primaryKeys = ["playlistId", "stableKey"])
data class HistoryEntity(val playlistId: Long, val stableKey: String, val lastWatchedAt: Long, val totalWatchSec: Int)

@Entity(tableName = "epg_source")
data class EpgSourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val name: String,
    val origin: EpgOrigin,
    /** Set for AUTO sources: the playlist the URL was detected from. */
    val playlistId: Long? = null,
    val priority: Int = 0,
    val enabled: Boolean = true,
    val timeOffsetMin: Int = 0,
    val lastSyncAt: Long? = null,
    val lastError: String? = null,
    /** Programmes are visible only for this generation; a refresh writes generation+1 then swaps. */
    val activeGeneration: Int = 0,
)

@Entity(tableName = "epg_channel", primaryKeys = ["sourceId", "xmltvId"])
data class EpgChannelEntity(
    val sourceId: Long,
    val xmltvId: String,
    /** Display names joined with [NAME_SEPARATOR]. */
    val displayNames: String,
    val iconUrl: String?,
) {
    companion object { const val NAME_SEPARATOR = "\u001F" }
}

@Entity(
    tableName = "programme",
    indices = [
        Index(value = ["epgRef", "startMs"]),
        Index(value = ["epgRef", "stopMs"]),
        Index(value = ["sourceId", "generation"]),
    ],
)
data class ProgrammeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: Long,
    val epgRef: String,
    val startMs: Long,
    val stopMs: Long,
    val title: String,
    val subtitle: String? = null,
    val description: String? = null,
    val category: String? = null,
    val iconUrl: String? = null,
    val episode: String? = null,
    val generation: Int,
    /** The guide's `<new/>`: a first showing, marked "New". */
    @ColumnInfo(defaultValue = "0") val isNew: Boolean = false,
    /** The guide's `<live/>`: shown as it happens (a game, but also a live studio show or newscast). */
    @ColumnInfo(defaultValue = "0") val isLive: Boolean = false,
    /** The guide's id for a game (`<episode-num system="event_uid">`): the same game on two channels has the same one. */
    val eventUid: String? = null,
)

/** A channel as Smart Match's index reads it. */
data class ChannelBrief(val name: String, val groupName: String?, val epgRef: String?)

/** A programme as Smart Match's index reads it. */
data class ProgrammeBrief(val epgRef: String, val startMs: Long, val stopMs: Long, val title: String, val description: String?, val category: String?)

data class CategoryRow(
    @ColumnInfo(name = "name") val name: String?,
    @ColumnInfo(name = "count") val count: Int,
    /** The viewer's own name for the group, if renamed. */
    @ColumnInfo(name = "label") val label: String? = null,
) {
    val shownName: String? get() = label ?: name
}

/** Name state of a channel, for the names editor and "Restore name". */
data class NameRow(val id: Long, val originalName: String?, val name: String, val renamed: Boolean)

/** A provider group with the viewer's choices, for the group managers. */
data class GroupRow(val name: String, val label: String?, val count: Int, val hidden: Boolean, val position: Int?)

/** Lightweight projection used for EPG matching so large playlists don't load full rows. */
data class ChannelMatchRow(
    val id: Long,
    val tvgId: String?,
    val tvgName: String?,
    val name: String,
    val epgRef: String?,
    val logoFallback: String?,
    val epgOverride: String? = null,
)
