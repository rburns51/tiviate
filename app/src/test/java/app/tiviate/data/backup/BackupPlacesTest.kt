package app.tiviate.data.backup

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Sedate reddit-fixes (B3): the in-app backup chooser's folders, files and checks. */
@RunWith(AndroidJUnit4::class)
class BackupPlacesTest {
    private val root: File = Files.createTempDirectory("places").toFile()

    private fun file(path: String, text: String = HEADER, modified: Long = 1_000_000L): File =
        File(root, path).apply { parentFile!!.mkdirs(); writeText(text); setLastModified(modified) }

    @Test
    fun backupNames() {
        assertTrue(BackupPlaces.isBackupName("tiviate-backup-2026-12-19-2130.json"))
        assertTrue(BackupPlaces.isBackupName("Tiviate-backup.json")) // the phone page's download
        assertTrue(BackupPlaces.isBackupName("tvphile-backup (1).json"))
        assertFalse(BackupPlaces.isBackupName("tiviate-backup-2026.json.txt"))
        assertFalse(BackupPlaces.isBackupName("playlist.json"))
    }

    @Test
    fun aFolderListsFoldersThenBackupsNewestFirstAndNothingElse() {
        file("d/sub/x.json")
        file("d/.hidden/x.json")
        file("d/tiviate-backup-old.json", modified = 1_000_000)
        file("d/tiviate-backup-new.json", modified = 3_000_000)
        file("d/other.json", modified = 9_000_000)
        file("d/movie.mkv")
        file("d/.secret.json")
        val names = BackupPlaces.entries(File(root, "d")).map { it.file.name }
        assertEquals(listOf("sub", "tiviate-backup-new.json", "tiviate-backup-old.json", "other.json"), names)
    }

    @Test
    fun foundAcrossPlacesOnceEachNewestFirst() {
        file("a/tiviate-backup-1.json", modified = 1_000_000)
        file("b/tiviate-backup-2.json", modified = 2_000_000)
        file("b/notes.json", modified = 5_000_000)
        val a = File(root, "a")
        val found = BackupPlaces.found(listOf(a, File(root, "b"), a, File(root, "missing")))
        assertEquals(listOf("tiviate-backup-2.json", "tiviate-backup-1.json"), found.map { it.file.name })
    }

    @Test
    fun mergeKeepsOneOfTheSameBackupListedTwice() {
        val f = file("a/tiviate-backup-1.json", modified = 2_000_000)
        val listed = listOf(BackupFile("tiviate-backup-1.json", Uri.parse("content://media/external/downloads/7"), 2_000_400))
        val merged = BackupPlaces.merge(BackupPlaces.found(listOf(f.parentFile!!)), listed)
        assertEquals(1, merged.size)
        assertEquals("content", merged.single().uri.scheme)
    }

    @Test
    fun peekSaysWhatAFileIs() {
        assertEquals(BackupPlaces.Kind.BACKUP, BackupPlaces.peek(file("ok.json"), "1.0.0").kind)
        val newer = BackupPlaces.peek(file("new.json", HEADER.replace("\"1.0.0\"", "\"2.1.0\"")), "1.9.9")
        assertEquals(BackupPlaces.Kind.NEWER, newer.kind)
        assertEquals("2.1.0", newer.version)
        assertEquals(BackupPlaces.Kind.NOT_BACKUP, BackupPlaces.peek(file("p.json", "{\"playlists\": []}"), "1.0.0").kind)
        assertEquals(BackupPlaces.Kind.NOT_BACKUP, BackupPlaces.peek(file("m.json", "#EXTM3U\n"), "1.0.0").kind)
        assertEquals(BackupPlaces.Kind.NOT_BACKUP, BackupPlaces.peek(file("x.json", "{\"app\":\"Other\"}"), "1.0.0").kind)
        assertEquals(BackupPlaces.Kind.EMPTY, BackupPlaces.peek(file("e.json", ""), "1.0.0").kind)
        assertEquals(BackupPlaces.Kind.UNREADABLE, BackupPlaces.peek(File(root, "gone.json"), "1.0.0").kind)
        // Cut short (a half-copied file): the header still reads; the full check at restore says it cannot be read.
        assertEquals(BackupPlaces.Kind.BACKUP, BackupPlaces.peek(file("cut.json", HEADER.take(80)), "1.0.0").kind)
        assertEquals(1_766_000_000_000L, BackupPlaces.peekText("﻿ " + HEADER, "1.0.0").createdAtMs)
    }

    @Test
    fun versionsCompareByNumber() {
        assertTrue(BackupPlaces.compareVersions("1.10.0", "1.9.3") > 0)
        assertEquals(0, BackupPlaces.compareVersions("1.4", "1.4.0"))
        assertEquals(0, BackupPlaces.compareVersions("1.4.0-sedate", "1.4.0"))
        assertTrue(BackupPlaces.compareVersions("0.9.1", "1.0.0") < 0)
    }

    @Test
    fun longNamesKeepTheirStartAndEnd() {
        val long = "tiviate-backup-" + "x".repeat(80) + "-2026-12-19-2130.json"
        val short = BackupPlaces.shortName(long, 40)
        assertEquals(40, short.length)
        assertTrue(short.startsWith("tiviate-backup-"))
        assertTrue(short.endsWith("2130.json"))
        assertEquals("short.json", BackupPlaces.shortName("short.json", 40))
    }

    @Test
    fun drivesLeaveOutTheDevicesOwnStorage() {
        val storage = File(root, "storage")
        File(storage, "emulated/0").mkdirs()
        File(storage, "self").mkdirs()
        File(storage, "1A2B-3C4D").mkdirs()
        assertEquals(listOf("1A2B-3C4D"), BackupPlaces.drives(listOf(storage, File(root, "none"))).map { it.name })
    }

    private companion object {
        const val HEADER = "{\"app\":\"Tiviate\",\"format\":1,\"version\":\"1.0.0\",\"createdAt\":1766000000000,\"tables\":{\"playlist\":[]}}"
    }
}
