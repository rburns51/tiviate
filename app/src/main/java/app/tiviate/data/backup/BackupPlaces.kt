package app.tiviate.data.backup

import android.content.Context
import android.net.Uri
import android.os.Environment
import java.io.File

/**
 * Sedate TV (reddit-fixes, report B3): where a backup file may be on a TV without a system file picker (Fire TV), for
 * the in-app chooser. Lists only folders and backup files, newest first, and says what each file is before it is
 * restored: a backup, a newer app's backup, not a backup, or unreadable.
 *
 * Android 11 and newer (Fire OS 8) show an app only the files it saved itself in Download and Documents, and those a
 * file manager or a computer put in its own folder (Android/data/<app>/files, also on a USB drive). A file left by an
 * earlier install, or copied into Download by another app, is not visible here: the system file picker or the phone
 * route opens it. No broad storage permission is asked for.
 */
object BackupPlaces {
    /** A place to look in, with the words the chooser shows for it. */
    data class Place(val label: String, val dir: File)

    /** A file in a place: [backupName] when its name is one Tiviate gives backups. */
    data class Entry(val file: File, val isFolder: Boolean, val modifiedMs: Long, val sizeBytes: Long, val backupName: Boolean)

    enum class Kind { BACKUP, NEWER, NOT_BACKUP, EMPTY, UNREADABLE }

    /** What a file is: [version] and [createdAtMs] from its header when it is a backup. */
    data class Peek(val kind: Kind, val version: String? = null, val createdAtMs: Long? = null)

    private val FOLDERS = (listOf(app.tiviate.DATA_NAME) + app.tiviate.APP_NAMES).distinct()
    private val PREFIXES = FOLDERS.map { it.lowercase() + "-backup-" }

    /** A name Tiviate gives backups ("tiviate-backup-2026-12-19-2130.json"), or one the phone page downloads ("tiviate-backup.json", "tiviate-backup (1).json"). */
    fun isBackupName(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".json") && FOLDERS.any { n.startsWith(it.lowercase() + "-backup") }
    }

    /** Every place worth a look on this device, the ones backups are saved in first; only folders that exist and can be read. */
    fun places(
        context: Context,
        /** The words for the app's own folder: null for the one on the device, else the drive's name. */
        ownLabel: (drive: String?) -> String = { d -> if (d == null) "${app.tiviate.APP_NAME}'s own folder" else "${app.tiviate.APP_NAME}'s folder on $d" },
    ): List<Place> {
        val out = ArrayList<Place>()
        @Suppress("DEPRECATION")
        val shared = Environment.getExternalStorageDirectory()
        val download = File(shared, Environment.DIRECTORY_DOWNLOADS)
        val documents = File(shared, Environment.DIRECTORY_DOCUMENTS)
        for (name in FOLDERS) out += Place("Download/$name", File(download, name))
        for (name in FOLDERS) out += Place("Documents/$name", File(documents, name))
        out += Place("Download", download)
        // Tiviate's own folders: on the TV, and on each USB drive or card (a computer can copy a backup there).
        context.getExternalFilesDirs(null).filterNotNull().forEachIndexed { i, dir ->
            val label = ownLabel(if (i == 0) null else driveName(dir))
            out += Place(label, dir)
            for (name in FOLDERS) out += Place("$label/$name", File(dir, name))
        }
        // USB drives and cards, where the box lets apps read them (Android 10 and older, or a box that allows it).
        for (drive in drives()) out += Place(drive.name, drive)
        return out.distinctBy { runCatching { it.dir.canonicalPath }.getOrDefault(it.dir.absolutePath) }.filter { readable(it.dir) }
    }

    /** USB drives and memory cards mounted where Android boxes put them (not the device's own storage). */
    fun drives(bases: List<File> = listOf(File("/storage"), File("/mnt/usb"), File("/mnt/media_rw"))): List<File> =
        bases.flatMap { base -> base.listFiles().orEmpty().filter { it.isDirectory && it.name != "emulated" && it.name != "self" && it.canRead() } }
            .sortedBy { it.name.lowercase() }

    private fun driveName(appDir: File): String =
        generateSequence(appDir) { it.parentFile }.firstOrNull { it.parentFile?.absolutePath == "/storage" }?.name ?: "a drive"

    private fun readable(dir: File) = runCatching { dir.isDirectory && dir.listFiles() != null }.getOrDefault(false)

    /** A folder's subfolders (by name) and its .json files (backups first, then newest first). Hidden ones are left out. */
    fun entries(dir: File): List<Entry> {
        val files = runCatching { dir.listFiles() }.getOrNull().orEmpty().filter { !it.name.startsWith(".") }
        val folders = files.filter { it.isDirectory }.sortedBy { it.name.lowercase() }.map { Entry(it, true, it.lastModified(), 0, false) }
        val json = files.filter { it.isFile && it.name.lowercase().endsWith(".json") }
            .map { Entry(it, false, it.lastModified(), it.length(), isBackupName(it.name)) }
            .sortedWith(compareByDescending<Entry> { it.backupName }.thenByDescending { it.modifiedMs })
        return folders + json
    }

    /** The backups in [places] (and one folder down, for "Download/Tiviate"), newest first, each file once. */
    fun found(places: List<File>): List<Entry> =
        places.flatMap { dir ->
            entries(dir).filter { !it.isFolder && it.backupName }
        }.distinctBy { runCatching { it.file.canonicalPath }.getOrDefault(it.file.absolutePath) }
            .sortedByDescending { it.modifiedMs }

    /**
     * The backups Android lists for this install in Download and Documents ([BackupFiles.list], content links on Android
     * 10 and newer) next to the ones [found] reads as files: each once, newest first.
     */
    fun merge(files: List<Entry>, listed: List<BackupFile>): List<BackupFile> {
        val asFiles = files.map { BackupFile(it.file.name, Uri.fromFile(it.file), it.modifiedMs) }
        val seen = HashSet<String>()
        return (listed + asFiles).sortedByDescending { it.modifiedMs }.filter { seen.add(it.name + "/" + it.modifiedMs / 1000) }
    }

    /** What [file] is, from its first part (the header comes first in every backup). */
    fun peek(file: File, currentVersion: String): Peek = runCatching {
        if (!file.canRead()) return Peek(Kind.UNREADABLE)
        if (file.length() == 0L) return Peek(Kind.EMPTY)
        val head = file.inputStream().use { s -> ByteArray(HEAD_BYTES).let { b -> String(b, 0, maxOf(0, s.read(b))) } }
        peekText(head, currentVersion)
    }.getOrDefault(Peek(Kind.UNREADABLE))

    /** [head]: the first part of a file. */
    fun peekText(head: String, currentVersion: String): Peek {
        val text = head.trimStart('﻿', ' ', '\n', '\r', '\t')
        if (text.isEmpty()) return Peek(Kind.EMPTY)
        if (!text.startsWith("{")) return Peek(Kind.NOT_BACKUP)
        val appName = Regex("\"app\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1)
        if (appName == null || appName !in app.tiviate.APP_NAMES) return Peek(Kind.NOT_BACKUP)
        val version = Regex("\"version\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1)
        val created = Regex("\"createdAt\"\\s*:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull()
        val kind = if (version != null && compareVersions(version, currentVersion) > 0) Kind.NEWER else Kind.BACKUP
        return Peek(kind, version, created)
    }

    /** Compares "1.4.2" style versions by their numbers ("1.10" is after "1.9"); text after the numbers is ignored. */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = Regex("\\d+").findAll(v.substringBefore('-').substringBefore('+')).map { it.value.toLongOrNull() ?: 0 }.toList()
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    /** A long name shortened in the middle, so its start and its date both show. */
    fun shortName(name: String, max: Int = 48): String {
        if (name.length <= max || max < 5) return name
        val keep = max - 1
        return name.take(keep - keep / 2) + "…" + name.takeLast(keep / 2)
    }

    private const val HEAD_BYTES = 4_096
}
