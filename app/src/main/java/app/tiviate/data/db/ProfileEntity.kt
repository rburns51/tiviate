package app.tiviate.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * A household profile (Settings → Profiles, 0.7.4). The active one's favourites, recent channels, Continue watching
 * and My list are in their own tables; another profile's are kept in [data] (JSON, as backups write rows) until
 * it is picked. [allowed]: a kids profile's groups, "playlistId␟group" (␟ = \u001F) joined by \u001E; [teams]
 * its followed teams, as [app.tiviate.data.AppSettings.sportsTeams] keeps them, joined by \u001E.
 */
@Entity(tableName = "profile")
data class ProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val kids: Boolean = false,
    val allowed: String = "",
    val data: String? = null,
    val teams: String = "",
    val position: Int = 0,
    /** The same on every TV of an account (the account sync's key). */
    @androidx.room.ColumnInfo(defaultValue = "") val uuid: String = newUuid(),
)

/** While a kids profile is on: its groups, plus a row (0, "") saying so. Empty otherwise. */
@Entity(tableName = "kids_group", primaryKeys = ["playlistId", "name"])
data class KidsGroupEntity(val playlistId: Long, val name: String)

@Dao
interface ProfileDao {
    @Insert suspend fun insert(p: ProfileEntity): Long
    @Query("SELECT * FROM profile WHERE id = :id") suspend fun get(id: Long): ProfileEntity?
    @Query("SELECT * FROM profile ORDER BY position, id") fun observeAll(): Flow<List<ProfileEntity>>
    @Query("SELECT * FROM profile ORDER BY position, id") suspend fun all(): List<ProfileEntity>
    @Query("UPDATE profile SET name = :name WHERE id = :id") suspend fun rename(id: Long, name: String)
    @Query("UPDATE profile SET allowed = :allowed WHERE id = :id") suspend fun setAllowed(id: Long, allowed: String)
    @Query("DELETE FROM profile WHERE id = :id") suspend fun delete(id: Long)
    /** Every group of a playlist, in list order, whatever a kids profile allows (for choosing a kids profile's). */
    @Query("SELECT groupName FROM channel WHERE playlistId = :playlistId AND groupName IS NOT NULL GROUP BY groupName ORDER BY MIN(sortIndex)")
    suspend fun groups(playlistId: Long): List<String>
}
