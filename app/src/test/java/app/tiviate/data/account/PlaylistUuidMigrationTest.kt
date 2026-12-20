package app.tiviate.data.account

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.Migrations
import app.tiviate.data.db.TiviateDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** v11 -> v12: every playlist, own group and profile gets its own account-wide id; Room accepts the result. */
@RunWith(AndroidJUnit4::class)
class PlaylistUuidMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun existingRowsGetDistinctUuidsAndTheSchemaMatches() = runBlocking {
        val name = "migration-${System.nanoTime()}.db"
        val schema = JSONObject(File("schemas/app.tiviate.data.db.TiviateDatabase/11.json").readText()).getJSONObject("database")
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(object : SupportSQLiteOpenHelper.Callback(11) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    val entities = schema.getJSONArray("entities")
                    for (i in 0 until entities.length()) {
                        val e = entities.getJSONObject(i)
                        db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", e.getString("tableName")))
                        val indices = e.optJSONArray("indices") ?: org.json.JSONArray()
                        for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", e.getString("tableName")))
                        val triggers = e.optJSONArray("contentSyncTriggers") ?: org.json.JSONArray()
                        for (j in 0 until triggers.length()) db.execSQL(triggers.getString(j))
                    }
                    val setup = schema.getJSONArray("setupQueries")
                    for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                    db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '${schema.getString("identityHash")}')")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            }).build(),
        )
        helper.writableDatabase.apply {
            execSQL("INSERT INTO playlist (name, type, preferHls, enabled, loadLive, loadMovies, loadSeries, sortIndex) VALUES ('One', 'M3U_URL', 0, 1, 1, 1, 1, 0)")
            execSQL("INSERT INTO playlist (name, type, preferHls, enabled, loadLive, loadMovies, loadSeries, sortIndex) VALUES ('Two', 'M3U_URL', 0, 1, 1, 1, 1, 1)")
            execSQL("INSERT INTO custom_group (playlistId, name, position) VALUES (1, 'Mine', 0)")
            execSQL("INSERT INTO profile (name, kids, allowed, teams, position) VALUES ('Dad', 0, '', '', 0)")
        }
        helper.close()

        val db = Room.databaseBuilder(context, TiviateDatabase::class.java, name).addMigrations(*Migrations.ALL).allowMainThreadQueries().build()
        val playlists = db.playlists().all()
        assertEquals(2, playlists.size)
        assertTrue(playlists.all { Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(it.uuid) })
        assertEquals(2, playlists.map { it.uuid }.toSet().size)
        assertTrue(db.profiles().all().single().uuid.isNotEmpty())
        assertTrue(db.openHelper.readableDatabase.query("SELECT uuid FROM custom_group").use { it.moveToFirst(); it.getString(0).isNotEmpty() })
        assertTrue(db.account().all().isEmpty())
        db.close()
        context.deleteDatabase(name)
        Unit
    }
}
