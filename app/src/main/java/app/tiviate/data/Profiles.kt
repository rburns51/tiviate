package app.tiviate.data

import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import app.tiviate.data.backup.Backup
import app.tiviate.data.db.ProfileEntity
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/**
 * Household profiles (Settings → Profiles, off by default; a Tevium idea). The one watching has their favourites,
 * recent channels, Continue watching and My list in the usual tables, so everything reads them as before; switching
 * keeps them with their profile and brings the other's in. A kids profile limits every channel list to its groups
 * (kids_group, read by [ChannelQuery.KIDS_OK]); leaving it needs the parental PIN (the screens ask).
 */
class Profiles(private val db: TiviateDatabase, private val settings: SettingsStore) {

    fun observe(): Flow<List<ProfileEntity>> = db.profiles().observeAll()

    /** A kids profile is watching: the screens for grown-ups ask for the PIN. */
    val kidsOn: Flow<Boolean> = combine(settings.settings, db.profiles().observeAll()) { s, list ->
        s.profiles && list.firstOrNull { it.id == s.activeProfileId }?.kids == true
    }.distinctUntilChanged()

    suspend fun active(): ProfileEntity? = settings.settings.first().activeProfileId?.let { db.profiles().get(it) }

    /** Turns profiles on; the first time, what the viewer has becomes the first profile's, named [firstName]. Returns the active one. */
    suspend fun enable(firstName: String): Long {
        val s = settings.settings.first()
        val id = s.activeProfileId?.takeIf { db.profiles().get(it) != null } ?: db.profiles().insert(ProfileEntity(name = firstName))
        settings.update { it.copy(profiles = true, activeProfileId = id) }
        return id
    }

    /** Turns profiles off, back on the first grown-up profile (whose favourites etc. stay in place). */
    suspend fun disable() {
        db.profiles().all().firstOrNull { !it.kids }?.let { switchTo(it.id) }
        settings.update { it.copy(profiles = false) }
    }

    /** A new profile with nothing of its own yet ([allowed]: a kids profile's groups, from [groupKey]). */
    suspend fun add(name: String, kids: Boolean, allowed: Set<String>): Long =
        db.profiles().insert(ProfileEntity(name = name, kids = kids, allowed = encode(allowed), data = "{}", position = db.profiles().all().size))

    suspend fun rename(id: Long, name: String) = db.profiles().rename(id, name)

    /** A kids profile's groups; when it's the one on, the lists change at once. */
    suspend fun setAllowed(id: Long, allowed: Set<String>) {
        db.profiles().setAllowed(id, encode(allowed))
        if (settings.settings.first().activeProfileId == id) db.withTransaction { applyKids(db.profiles().get(id)) }
    }

    /** Any profile but the one watching. */
    suspend fun delete(id: Long) {
        if (settings.settings.first().activeProfileId != id) db.profiles().delete(id)
    }

    /** [id] watches from now on: the one before keeps their rows and teams, [id]'s come back. */
    suspend fun switchTo(id: Long) {
        val s = settings.settings.first()
        if (s.activeProfileId == id) return
        val target = db.profiles().get(id) ?: return
        val sql = db.openHelper.writableDatabase
        db.withTransaction {
            s.activeProfileId?.let { from ->
                val own = JSONObject()
                for (table in OWN) own.put(table, Backup.rows(sql.query("SELECT * FROM `$table`")))
                sql.execSQL("UPDATE profile SET data = ?, teams = ? WHERE id = ?", arrayOf<Any>(own.toString(), s.sportsTeams.joinToString(RS), from))
            }
            for (table in OWN) sql.execSQL("DELETE FROM `$table`")
            val theirs = target.data?.let(::JSONObject) ?: JSONObject()
            for (table in OWN) Backup.insertAll(sql, table, theirs.optJSONArray(table))
            sql.execSQL("UPDATE profile SET data = NULL WHERE id = ?", arrayOf<Any>(id))
            applyKids(target)
        }
        settings.update { it.copy(activeProfileId = id, sportsTeams = target.teams.split(RS).filter { t -> t.isNotEmpty() }.toSet()) }
    }

    /**
     * At start: with profiles off nobody is on a kids profile, so its groups no longer limit the channels. Settings lost
     * to a damaged file come back with profiles off while the database still held a kid's limits, so the guide showed
     * only the kids' channels with no profile to switch from. Profiles on: the watching profile's limits stay as they are.
     */
    suspend fun dropKidsLimitsWhenOff() {
        if (settings.settings.first().profiles) return
        db.withTransaction { db.openHelper.writableDatabase.execSQL("DELETE FROM kids_group") }
    }

    private fun applyKids(p: ProfileEntity?) = writeKids(db.openHelper.writableDatabase, p?.kids == true, p?.allowed.orEmpty())

    companion object {
        /** The tables that belong to whoever watches. */
        internal val OWN = listOf("favorite", "history", "watch_progress", "vod_mark")
        private const val US = "\u001F"
        private const val RS = "\u001E"

        /**
         * kids_group as the profile [activeId] needs it, read from the profile table [sql] holds now: a backup or a
         * synced setup brings the profiles, but which one watches (and so which groups are allowed) is this device's.
         */
        internal fun applyKids(sql: SupportSQLiteDatabase, activeId: Long?) {
            val p = activeId?.let { id ->
                sql.query("SELECT kids, allowed FROM profile WHERE id = ?", arrayOf<Any>(id)).use { c -> if (c.moveToFirst()) (c.getInt(0) == 1) to c.getString(1) else null }
            }
            writeKids(sql, p?.first == true, p?.second.orEmpty())
        }

        /** kids_group: the [allowed] groups and a (0, "") row while a kids profile watches, else nothing. */
        private fun writeKids(sql: SupportSQLiteDatabase, kids: Boolean, allowed: String) {
            sql.execSQL("DELETE FROM kids_group")
            if (!kids) return
            sql.execSQL("INSERT INTO kids_group (playlistId, name) VALUES (0, '')")
            for (key in decode(allowed)) {
                val playlistId = key.substringBefore(US).toLongOrNull() ?: continue
                sql.execSQL("INSERT OR IGNORE INTO kids_group (playlistId, name) VALUES (?, ?)", arrayOf<Any>(playlistId, key.substringAfter(US)))
            }
        }

        /**
         * Switching from [active] to [target] needs the PIN: leaving a kids profile, or a grown-up one that asks for it.
         * Only while a PIN is set: with none ("Forgot PIN?" removed it) no PIN pad could open, and the family would be
         * shut in the kids profile.
         */
        fun needsPin(s: AppSettings, active: ProfileEntity?, target: ProfileEntity): Boolean =
            target.id != active?.id && s.pinHash != null && (active?.kids == true || target.id.toString() in s.lockedProfiles)

        /** A group of a playlist, as a kids profile keeps it. */
        fun groupKey(playlistId: Long, group: String) = "$playlistId$US$group"

        fun decode(allowed: String): Set<String> = allowed.split(RS).filter { it.isNotEmpty() }.toSet()

        private fun encode(allowed: Set<String>) = allowed.joinToString(RS)
    }
}
