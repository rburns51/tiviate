package app.tiviate.data.db

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** v12 -> v13: programmes keep theirs and start not live and without a game id; Room accepts the result. */
@RunWith(AndroidJUnit4::class)
class ProgrammeLiveMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun programmesStayAndStartWithoutTheNewMarks() = runBlocking {
        val name = "migration-${System.nanoTime()}.db"
        val schema = JSONObject(File("schemas/app.tiviate.data.db.TiviateDatabase/12.json").readText()).getJSONObject("database")
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(object : SupportSQLiteOpenHelper.Callback(12) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    val entities = schema.getJSONArray("entities")
                    for (i in 0 until entities.length()) {
                        val e = entities.getJSONObject(i)
                        db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", e.getString("tableName")))
                        val indices = e.optJSONArray("indices") ?: JSONArray()
                        for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", e.getString("tableName")))
                        val triggers = e.optJSONArray("contentSyncTriggers") ?: JSONArray()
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
            execSQL("INSERT INTO epg_source (id, url, name, origin, priority, enabled, timeOffsetMin, activeGeneration) VALUES (1, 'e', 'E', 'MANUAL', 0, 1, 0, 0)")
            execSQL("INSERT INTO programme (sourceId, epgRef, startMs, stopMs, title, generation, isNew) VALUES (1, '1:a', 10, 20, 'Arsenal v Chelsea', 0, 1)")
        }
        helper.close()

        val db = Room.databaseBuilder(context, TiviateDatabase::class.java, name).addMigrations(*Migrations.ALL).allowMainThreadQueries().build()
        val p = db.epg().programmesRaw(androidx.sqlite.db.SimpleSQLiteQuery("SELECT * FROM programme")).single()
        assertEquals("Arsenal v Chelsea", p.title)
        assertFalse(p.isLive)
        assertNull(p.eventUid)
        db.close()
        context.deleteDatabase(name)
        Unit
    }
}
