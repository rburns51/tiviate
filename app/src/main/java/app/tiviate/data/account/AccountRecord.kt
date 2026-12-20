package app.tiviate.data.account

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * What the account sync last saw of one document: the server's [version], a [hash] of the value as the server holds it,
 * that value itself ([raw], JSON; null for a tombstone), so fields a newer app added survive when this TV writes the
 * document back. [pending]: the value could not be put in this TV's data yet (its playlist has not loaded, its
 * profile is not here); it is tried again on every pass and never counts as removed on this TV.
 */
@Entity(tableName = "account_doc", primaryKeys = ["collection", "key"])
data class AccountDocEntity(
    val collection: String,
    val key: String,
    val version: Long,
    val hash: String,
    val raw: String?,
    val deleted: Boolean,
    val pending: Boolean,
)

/**
 * Small values of the account sync: the cursor, the account the record belongs to, and the base of this box's settings
 * document (the `settings` map it last wrote or applied).
 */
@Entity(tableName = "account_meta")
data class AccountMetaEntity(@androidx.room.PrimaryKey val name: String, val value: String)

@Dao
interface AccountDao {
    @Query("SELECT * FROM account_doc") suspend fun all(): List<AccountDocEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(rows: List<AccountDocEntity>)
    @Query("DELETE FROM account_doc WHERE collection = :collection AND `key` = :key") suspend fun remove(collection: String, key: String)
    @Query("DELETE FROM account_doc") suspend fun clear()
    @Query("SELECT value FROM account_meta WHERE name = :name") suspend fun meta(name: String): String?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putMeta(row: AccountMetaEntity)
    @Query("DELETE FROM account_meta WHERE name = :name") suspend fun removeMeta(name: String)
    @Query("DELETE FROM account_meta") suspend fun clearMeta()
}
