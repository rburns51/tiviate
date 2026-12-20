package app.tiviate.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema upgrades. Each one keeps the viewer's playlists, favourites and history: an app update
 * must never wipe them. Exported schemas live in app/schemas.
 */
object Migrations {

    /** v2: channel organising (hide, reorder, rename, custom groups, names editor, manual guide link). */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `playlist` ADD COLUMN `namePrefixes` TEXT")
            db.execSQL("ALTER TABLE `playlist` ADD COLUMN `nameSuffixes` TEXT")

            db.execSQL("ALTER TABLE `channel` ADD COLUMN `originalName` TEXT")
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `hidden` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `customSort` INTEGER")
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `addedAt` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `epgOverride` TEXT")
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `renamed` INTEGER NOT NULL DEFAULT 0")
            // Existing channels: the playlist name is the original, and they count as added at their last sync.
            db.execSQL("UPDATE `channel` SET `originalName` = `name`, `addedAt` = `syncStamp`")

            db.execSQL("ALTER TABLE `favorite` ADD COLUMN `position` INTEGER NOT NULL DEFAULT 0")

            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `group_pref` (`playlistId` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
                    "`hidden` INTEGER NOT NULL DEFAULT 0, `position` INTEGER, `displayName` TEXT, PRIMARY KEY(`playlistId`, `name`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `custom_group` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`playlistId` INTEGER NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL DEFAULT 0)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_custom_group_playlistId` ON `custom_group` (`playlistId`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `custom_group_member` (`groupId` INTEGER NOT NULL, `stableKey` TEXT NOT NULL, " +
                    "`position` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`groupId`, `stableKey`))",
            )
        }
    }

    /** v3: catch-up (archive) links per channel, the Xtream server's time zone, Movies & Series, and recordings. */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `catchupType` TEXT")
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `catchupSource` TEXT")
            db.execSQL("ALTER TABLE `playlist` ADD COLUMN `serverTimezone` TEXT")
            // Movies & Series (Xtream) and where the viewer stopped in them.
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `movie` (`playlistId` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
                    "`category` TEXT, `poster` TEXT, `rating` TEXT, `extension` TEXT NOT NULL, `addedAt` INTEGER, `sortIndex` INTEGER NOT NULL, " +
                    "`syncStamp` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `streamId`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_movie_playlistId_category` ON `movie` (`playlistId`, `category`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `series` (`playlistId` INTEGER NOT NULL, `seriesId` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
                    "`category` TEXT, `cover` TEXT, `plot` TEXT, `rating` TEXT, `genre` TEXT, `year` TEXT, `sortIndex` INTEGER NOT NULL, " +
                    "`syncStamp` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `seriesId`))",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_series_playlistId_category` ON `series` (`playlistId`, `category`)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `watch_progress` (`playlistId` INTEGER NOT NULL, `itemKey` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                    "`poster` TEXT, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `seriesId` INTEGER, " +
                    "`finished` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`playlistId`, `itemKey`))",
            )
            // Recordings, scheduled and made.
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `recording` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `playlistId` INTEGER NOT NULL, " +
                    "`stableKey` TEXT NOT NULL, `channelName` TEXT NOT NULL, `title` TEXT NOT NULL, `startMs` INTEGER NOT NULL, `stopMs` INTEGER NOT NULL, " +
                    "`status` TEXT NOT NULL, `path` TEXT, `bytes` INTEGER NOT NULL, `error` TEXT)",
            )
        }
    }

    /** v4: DRM (Widevine, ClearKey, PlayReady) and the stated stream type, per channel. */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `drmScheme` TEXT")
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `drmLicense` TEXT")
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `manifestType` TEXT")
        }
    }

    /** v5: Movies & Series extras (backdrop, trailer, new episodes), My list / favorites, per-title memory, online answers. */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `series` ADD COLUMN `backdrop` TEXT")
            db.execSQL("ALTER TABLE `series` ADD COLUMN `trailer` TEXT")
            db.execSQL("ALTER TABLE `series` ADD COLUMN `lastModified` INTEGER")
            db.execSQL("ALTER TABLE `series` ADD COLUMN `castNames` TEXT")
            db.execSQL("ALTER TABLE `series` ADD COLUMN `director` TEXT")
            db.execSQL("CREATE TABLE IF NOT EXISTS `vod_mark` (`playlistId` INTEGER NOT NULL, `itemKey` TEXT NOT NULL, `kind` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`playlistId`, `itemKey`, `kind`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `title_pref` (`playlistId` INTEGER NOT NULL, `titleKey` TEXT NOT NULL, `audioLang` TEXT, `textLang` TEXT, `introEndMs` INTEGER, `seenAt` INTEGER, `subtitlePath` TEXT, PRIMARY KEY(`playlistId`, `titleKey`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `meta_cache` (`kind` TEXT NOT NULL, `query` TEXT NOT NULL, `json` TEXT NOT NULL, `fetchedAt` INTEGER NOT NULL, PRIMARY KEY(`kind`, `query`))")
        }
    }

    /** v6: channel search folds case beyond ASCII (GitHub #32): the search index is rebuilt with the unicode61 tokenizer. */
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DROP TABLE IF EXISTS `channel_fts`")
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS `channel_fts` USING FTS4(`name` TEXT NOT NULL, tokenize=unicode61, content=`channel`)")
            db.execSQL("INSERT INTO `channel_fts`(`channel_fts`) VALUES('rebuild')")
        }
    }

    /** v7 (0.7.4): a download is a recording with the film's or episode's own link. */
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `recording` ADD COLUMN `url` TEXT")
        }
    }

    /** v8 (0.7.4): household profiles, and a kids profile's groups while it is on; the viewer's own channel numbers. */
    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `ownNumber` INTEGER")
            for (c in listOf("loadLive", "loadMovies", "loadSeries")) db.execSQL("ALTER TABLE `playlist` ADD COLUMN `$c` INTEGER NOT NULL DEFAULT 1")
            db.execSQL("CREATE TABLE IF NOT EXISTS `profile` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `kids` INTEGER NOT NULL, `allowed` TEXT NOT NULL, `data` TEXT, `teams` TEXT NOT NULL, `position` INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `kids_group` (`playlistId` INTEGER NOT NULL, `name` TEXT NOT NULL, PRIMARY KEY(`playlistId`, `name`))")
        }
    }

    /** v9 (0.8.9): an Xtream account's backup addresses, and the guide's "New" (first showing) mark. */
    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `playlist` ADD COLUMN `xtreamBackupServers` TEXT")
            db.execSQL("ALTER TABLE `programme` ADD COLUMN `isNew` INTEGER NOT NULL DEFAULT 0")
        }
    }

    /** v10 (0.9.1): Global favorites in the viewer's own order across playlists. */
    val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `favorite` ADD COLUMN `globalPosition` INTEGER")
        }
    }

    /** v11 (0.9.5): a channel's request headers from the playlist (#EXTHTTP, link|Cookie=…). */
    val MIGRATION_10_11 = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `channel` ADD COLUMN `headers` TEXT")
        }
    }

    /**
     * v12: an id that is the same on every TV for playlists, own groups and profiles (the account sync keys its
     * documents with it, never with local row ids), and the account sync's record of what it last synced.
     */
    val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (table in listOf("playlist", "custom_group", "profile")) {
                db.execSQL("ALTER TABLE `$table` ADD COLUMN `uuid` TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE `$table` SET uuid = $RANDOM_UUID WHERE uuid = ''")
            }
            db.execSQL("CREATE TABLE IF NOT EXISTS `account_doc` (`collection` TEXT NOT NULL, `key` TEXT NOT NULL, `version` INTEGER NOT NULL, `hash` TEXT NOT NULL, `raw` TEXT, `deleted` INTEGER NOT NULL, `pending` INTEGER NOT NULL, PRIMARY KEY(`collection`, `key`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS `account_meta` (`name` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`name`))")
        }
    }

    /** v13: the guide's "live" mark and a game's id, filled at the next guide refresh. */
    val MIGRATION_12_13 = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `programme` ADD COLUMN `isLive` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `programme` ADD COLUMN `eventUid` TEXT")
        }
    }

    /** A random version 4 style UUID in SQL, one per row. */
    const val RANDOM_UUID =
        "(lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4' || substr(lower(hex(randomblob(2))), 2) || '-' || " +
            "substr('89ab', 1 + (abs(random()) % 4), 1) || substr(lower(hex(randomblob(2))), 2) || '-' || lower(hex(randomblob(6))))"

    val ALL = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13)
}
