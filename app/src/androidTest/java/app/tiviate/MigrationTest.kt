package app.tiviate

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.tiviate.data.db.Migrations
import app.tiviate.data.db.TiviateDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** An app update must keep the viewer's playlists, channels and favourites. */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val name = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), TiviateDatabase::class.java)

    /** v13: programmes stay, not live and without a game id until the next guide refresh. */
    @Test
    fun programmesGainTheLiveMarkAndGameId() {
        val v12 = "migration-v12-test.db"
        helper.createDatabase(v12, 12).apply {
            execSQL("INSERT INTO programme (sourceId, epgRef, startMs, stopMs, title, generation, isNew) VALUES (1, '1:a', 10, 20, 'Show', 0, 1)")
            close()
        }
        val db = helper.runMigrationsAndValidate(v12, 13, true, Migrations.MIGRATION_12_13)
        db.query("SELECT title, isLive, eventUid FROM programme").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Show", c.getString(0))
            assertEquals(0, c.getInt(1))
            assertTrue(c.isNull(2))
        }
    }

    /** v11 (0.9.5): channels gain request headers from the playlist, empty until the next sync. */
    @Test
    fun channelsGainRequestHeaders() {
        val v10 = "migration-v10-test.db"
        helper.createDatabase(v10, 10).close()
        helper.runMigrationsAndValidate(v10, 11, true, Migrations.MIGRATION_10_11).close()
    }

    /** v10 (0.9.1): favourites stay, and start without a place in the Global favorites order. */
    @Test
    fun favoritesSurviveTheGlobalOrderUpgrade() {
        val v9 = "migration-v9-test.db"
        helper.createDatabase(v9, 9).apply {
            execSQL("INSERT INTO favorite (playlistId, stableKey, addedAt, position) VALUES (1, 'k7', 99, 3)")
            close()
        }
        val db = helper.runMigrationsAndValidate(v9, 10, true, Migrations.MIGRATION_9_10)
        db.query("SELECT position, globalPosition FROM favorite WHERE stableKey = 'k7'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(3, c.getInt(0))
            assertTrue(c.isNull(1))
        }
    }

    /** v9 (0.8.9): playlists keep their login; backup addresses and the guide's "New" start empty. */
    @Test
    fun playlistsKeepTheirLoginWhenBackupAddressesArrive() {
        val v8 = "migration-v8-test.db"
        helper.createDatabase(v8, 8).apply {
            execSQL("INSERT INTO playlist (id, name, type, xtreamServer, xtreamUser, xtreamPass, preferHls, enabled, sortIndex, loadLive, loadMovies, loadSeries) VALUES (1, 'X', 'XTREAM', 'http://a.tv', 'u', 'p', 0, 1, 0, 1, 1, 1)")
            close()
        }
        val db = helper.runMigrationsAndValidate(v8, 9, true, Migrations.MIGRATION_8_9)
        db.query("SELECT xtreamServer, xtreamBackupServers FROM playlist WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("http://a.tv", c.getString(0))
            assertTrue(c.isNull(1))
        }
    }

    /** v5: series keep their data and the new extras start empty. */
    @Test
    fun seriesSurviveTheMoviesAndSeriesUpgrade() {
        val v4 = "migration-v4-test.db"
        helper.createDatabase(v4, 4).apply {
            execSQL(
                "INSERT INTO series (playlistId, seriesId, name, category, cover, plot, rating, genre, year, sortIndex, syncStamp) " +
                    "VALUES (1, 21, 'Agent 327', 'Animation', NULL, NULL, '8', NULL, '2017', 0, 5)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(v4, 5, true, Migrations.MIGRATION_4_5)
        db.query("SELECT name, backdrop, trailer, lastModified, castNames, director FROM series WHERE seriesId = 21").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Agent 327", c.getString(0))
            assertTrue((1..5).all { c.isNull(it) })
        }
    }

    /** v6 (GitHub #32): channels already in the search index are found again, and by Cyrillic names whatever the case. */
    @Test
    fun searchIndexIsRebuiltForNamesOutsideAscii() {
        val v5 = "migration-v5-test.db"
        helper.createDatabase(v5, 5).apply {
            execSQL("INSERT INTO playlist (id, name, type, preferHls, enabled, sortIndex) VALUES (1, 'Home', 'M3U_URL', 0, 1, 0)")
            execSQL(
                "INSERT INTO channel (id, playlistId, stableKey, number, name, groupName, streamUrl, sortIndex, syncStamp, hidden, addedAt, renamed) " +
                    "VALUES (7, 1, 'k7', 1, 'Первый канал', 'G', 'http://x/7', 1, 1, 0, 1, 0)",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(v5, 6, true, Migrations.MIGRATION_5_6)
        db.query("SELECT docid FROM channel_fts WHERE channel_fts MATCH 'перв*'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(7L, c.getLong(0))
        }
    }

    /** v7 (0.7.4): recordings keep theirs, and a download can keep its own link. */
    @Test
    fun recordingsGetADownloadLink() {
        val v6 = "migration-v6-test.db"
        helper.createDatabase(v6, 6).apply {
            execSQL("INSERT INTO recording (id, playlistId, stableKey, channelName, title, startMs, stopMs, status, bytes) VALUES (3, 1, 'k', 'News', 'Late news', 1, 2, 'done', 10)")
            close()
        }
        val db = helper.runMigrationsAndValidate(v6, 7, true, Migrations.MIGRATION_6_7)
        db.query("SELECT title, url FROM recording WHERE id = 3").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Late news", c.getString(0))
            assertTrue("a recording has no link of its own", c.isNull(1))
        }
    }

    /** v8 (0.7.4): household profiles; nobody has one until Settings → Profiles is turned on. */
    @Test
    fun profilesTablesStartEmpty() {
        val v7 = "migration-v7-test.db"
        helper.createDatabase(v7, 7).apply { close() }
        val db = helper.runMigrationsAndValidate(v7, 8, true, Migrations.MIGRATION_7_8)
        db.query("SELECT (SELECT COUNT(*) FROM profile) + (SELECT COUNT(*) FROM kids_group)").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
    }

    @Test
    fun version1DataSurvivesEveryUpgrade() {
        helper.createDatabase(name, 1).apply {
            execSQL(
                "INSERT INTO playlist (id, name, type, preferHls, enabled, sortIndex) VALUES (1, 'Home', 'M3U', 0, 1, 0)",
            )
            execSQL(
                "INSERT INTO channel (id, playlistId, stableKey, number, name, groupName, streamUrl, sortIndex, syncStamp) " +
                    "VALUES (7, 1, 'k7', 3, 'UK: BBC One', 'News', 'http://x/7', 2, 1234)",
            )
            execSQL("INSERT INTO favorite (playlistId, stableKey, addedAt) VALUES (1, 'k7', 99)")
            close()
        }

        val db = helper.runMigrationsAndValidate(name, 6, true, *Migrations.ALL)

        db.query("SELECT name, originalName, hidden, customSort, addedAt, epgOverride, renamed FROM channel WHERE id = 7").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("UK: BBC One", c.getString(0))
            assertEquals("UK: BBC One", c.getString(1))
            assertEquals(0, c.getInt(2))
            assertTrue(c.isNull(3))
            assertEquals(1234L, c.getLong(4))
            assertTrue(c.isNull(5))
            assertEquals(0, c.getInt(6))
        }
        db.query("SELECT addedAt, position FROM favorite WHERE stableKey = 'k7'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(99L, c.getLong(0))
            assertEquals(0, c.getInt(1))
        }
        db.query("SELECT name, namePrefixes, nameSuffixes FROM playlist WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("Home", c.getString(0))
            assertTrue(c.isNull(1) && c.isNull(2))
        }
        // The new organising tables are there and usable.
        db.execSQL("INSERT INTO group_pref (playlistId, name, hidden) VALUES (1, 'News', 1)")
        db.execSQL("INSERT INTO custom_group (playlistId, name) VALUES (1, 'Mine')")
        db.execSQL("INSERT INTO custom_group_member (groupId, stableKey) VALUES (1, 'k7')")
        db.query("SELECT COUNT(*) FROM custom_group_member").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
        // v3: catch-up columns start empty.
        db.query("SELECT catchupType, catchupSource FROM channel WHERE id = 7").use { c -> assertTrue(c.moveToFirst() && c.isNull(0) && c.isNull(1)) }
        db.query("SELECT serverTimezone FROM playlist WHERE id = 1").use { c -> assertTrue(c.moveToFirst() && c.isNull(0)) }
        // v4: no DRM on existing channels.
        db.query("SELECT drmScheme, drmLicense, manifestType FROM channel WHERE id = 7").use { c -> assertTrue(c.moveToFirst() && c.isNull(0) && c.isNull(1) && c.isNull(2)) }
        // v5: lists, per-title memory and the cache are usable.
        db.execSQL("INSERT INTO vod_mark (playlistId, itemKey, kind, addedAt) VALUES (1, 'series:21', 0, 1)")
        db.execSQL("INSERT INTO title_pref (playlistId, titleKey, audioLang) VALUES (1, 'series:21', 'de')")
        db.execSQL("INSERT INTO meta_cache (kind, query, json, fetchedAt) VALUES ('tmdb_title', 'q', '{}', 1)")
        db.query("SELECT (SELECT COUNT(*) FROM vod_mark) + (SELECT COUNT(*) FROM title_pref) + (SELECT COUNT(*) FROM meta_cache)").use { c ->
            c.moveToFirst(); assertEquals(3, c.getInt(0))
        }
    }
}
