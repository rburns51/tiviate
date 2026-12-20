package app.tiviate.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.tv.material3.Text
import app.tiviate.BuildConfig
import app.tiviate.data.backup.BackupFile
import app.tiviate.data.backup.BackupPlaces
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.components.ListFocusRoom
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sedate TV (reddit-fixes, report B3): "Restore a backup" on a TV without a system file picker (Fire TV). Backups found
 * on this device first (newest first), then the places to look in (Download, Documents, the app's own folders, USB
 * drives), then the system file picker as a second option and sending the file from a phone. Back goes up one folder,
 * then to the start, then out. Picking a backup opens the usual "Restore this backup?" dialog.
 */
@Composable
fun RestoreChooserScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Android 12L and older: reading shared storage needs the permission the app already declares for playlist files.
    var granted by remember {
        mutableStateOf(Build.VERSION.SDK_INT > Build.VERSION_CODES.S_V2 || ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) runCatching { permission.launch(Manifest.permission.READ_EXTERNAL_STORAGE) } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) graph.restoreRequest.value = uri }

    var places by remember { mutableStateOf(emptyList<BackupPlaces.Place>()) }
    var found by remember { mutableStateOf<List<BackupFile>?>(null) }
    var peeks by remember { mutableStateOf(emptyMap<Uri, BackupPlaces.Peek>()) }
    /** Where the viewer is: null at the start; else the place opened and the folder in it. */
    var at by remember { mutableStateOf<Pair<BackupPlaces.Place, File>?>(null) }
    var phone by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val restoring by graph.restoreRequest.collectAsState()

    LaunchedEffect(granted) {
        val (p, f, k) = withContext(Dispatchers.IO) {
            val p = BackupPlaces.places(context) { d -> if (d == null) tf("%s's own folder", app.tiviate.APP_NAME) else tf("%s's folder on %s", app.tiviate.APP_NAME, d) }
            val files = BackupPlaces.found(p.map { it.dir })
            val f = BackupPlaces.merge(files, runCatching { app.tiviate.data.backup.BackupFiles.list(context) }.getOrDefault(emptyList()))
            val k = f.filter { it.uri.scheme == "file" }.associate { it.uri to BackupPlaces.peek(File(it.uri.path!!), BuildConfig.VERSION_NAME) }
            Triple(p, f, k)
        }
        places = p; found = f; peeks = k
    }

    fun choose(uri: Uri) {
        val path = uri.path
        if (uri.scheme != "file" || path == null) { graph.restoreRequest.value = uri; return }
        scope.launch {
            val peek = withContext(Dispatchers.IO) { BackupPlaces.peek(File(path), BuildConfig.VERSION_NAME) }
            when (peek.kind) {
                BackupPlaces.Kind.BACKUP, BackupPlaces.Kind.NEWER -> { status = null; graph.restoreRequest.value = uri }
                else -> status = peekText(peek)
            }
        }
    }

    // Back: out of the phone panel, up one folder, to the start, then out of the screen. Not while the dialog is open.
    BackHandler(enabled = restoring == null) {
        val now = at
        when {
            phone -> phone = false
            now != null && now.second.canonicalPath != now.first.dir.canonicalPath -> at = now.first to (now.second.parentFile ?: now.first.dir)
            now != null -> at = null
            else -> nav.back()
        }
        status = null
    }

    val first = remember { FocusRequester() }
    val listState = rememberLazyListState()
    LaunchedEffect(at, phone, found != null) { listState.scrollToItem(0); focusSoon(first) }

    Column(Modifier.fillMaxSize().padding(Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
        Text(t("Restore a backup"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold))
        at?.let { (place, dir) ->
            val inside = dir.absolutePath.removePrefix(place.dir.absolutePath).trimStart('/')
            Text(BackupPlaces.shortName(if (inside.isEmpty()) place.label else place.label + "/" + inside, 72), maxLines = 1, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        }
        status?.let { Text(it, style = TextStyle(color = Tokens.Danger, fontSize = Tokens.BodySize)) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 6.dp), contentPadding = ListFocusRoom) {
            val now = at
            when {
                phone -> item(key = "phone") { PhoneRestore(Modifier.focusRequester(first)) }
                now != null -> {
                    val entries = BackupPlaces.entries(now.second)
                    if (entries.isEmpty()) item(key = "empty") {
                        NavRow(t("Back"), { at = if (now.second.canonicalPath == now.first.dir.canonicalPath) null else now.first to (now.second.parentFile ?: now.first.dir) },
                            tag = "restore_folder_empty", caption = t("This folder has no backup files or folders that can be read here."), inlineCaption = true, modifier = Modifier.focusRequester(first))
                    }
                    items(entries, key = { it.file.absolutePath }) { e ->
                        val mod = if (e == entries.first()) Modifier.focusRequester(first) else Modifier
                        if (e.isFolder) NavRow(BackupPlaces.shortName(e.file.name), { at = now.first to e.file }, tag = "restore_folder_${e.file.name}", modifier = mod)
                        else NavRow(BackupPlaces.shortName(e.file.name), { choose(Uri.fromFile(e.file)) }, tag = "restore_file_${e.file.name}",
                            caption = whenText(e.modifiedMs) + if (e.backupName) "" else "  ·  " + t("Not named like a backup. It is checked before anything is replaced."), inlineCaption = true, modifier = mod)
                    }
                }
                else -> {
                    val list = found
                    item(key = "h_found") { Heading(t("Backups found on this device")) }
                    if (list == null) item(key = "loading") { Caption(t("Looking for backups…")) }
                    else if (list.isEmpty()) item(key = "none") {
                        Caption(tf("No backups were found. Put the backup file in Download/%s on this device, or in %s on a USB drive, then open this again. Or send it from your phone below.", app.tiviate.DATA_NAME, "Android/data/${context.packageName}/files"))
                    }
                    else items(list, key = { "found:" + it.uri }) { f ->
                        val peek = peeks[f.uri]
                        NavRow(BackupPlaces.shortName(f.name), { choose(f.uri) }, tag = "restore_found_${f.name}",
                            caption = listOfNotNull(whenText(f.modifiedMs), peek?.let { peekText(it) }).joinToString("  ·  "), inlineCaption = true,
                            modifier = if (f == list.first()) Modifier.focusRequester(first) else Modifier)
                    }
                    item(key = "h_places") { Heading(t("Look in a folder")) }
                    items(places, key = { "place:" + it.dir.absolutePath }) { p ->
                        NavRow(p.label, { at = p to p.dir }, tag = "restore_place_${p.label}",
                            modifier = if (list != null && list.isEmpty() && p == places.first()) Modifier.focusRequester(first) else Modifier)
                    }
                    if (!granted) item(key = "allow") {
                        NavRow(t("Allow access to files"), { runCatching { permission.launch(Manifest.permission.READ_EXTERNAL_STORAGE) } }, tag = "restore_allow",
                            caption = t("Without it only this app's own folders can be read."), inlineCaption = true)
                    }
                    item(key = "h_other") { Heading(t("Other ways")) }
                    item(key = "phone_row") {
                        NavRow(t("Send it from your phone"), { phone = true }, tag = "restore_phone",
                            caption = t("A phone on the same Wi-Fi opens a page and sends the backup file to this TV."), inlineCaption = true)
                    }
                    item(key = "system") {
                        NavRow(t("Choose with the system file picker"), {
                            runCatching { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }.onFailure { status = t("This device has no system file picker. Use a folder above or send the file from your phone.") }
                        }, tag = "restore_system_picker", caption = t("Android's own file picker, if this device has one. It also opens files this app cannot list."), inlineCaption = true)
                    }
                }
            }
        }
    }
}

/** The phone route: the "Organise from your phone" page, whose Restore a backup button sends the file here. */
@Composable
private fun PhoneRestore(modifier: Modifier) {
    val graph = LocalGraph.current
    val activity = LocalContext.current as? android.app.Activity
    val active by graph.settings.settings.collectAsState(initial = null)
    val organiser = remember {
        app.tiviate.data.PhoneOrganiser(
            graph.channels, active?.activePlaylistId ?: 0L,
            backup = { app.tiviate.data.backup.Backup(graph.db, graph.settings, BuildConfig.VERSION_NAME).toJson() },
            restore = { json ->
                require(org.json.JSONObject(json).optString("app") in app.tiviate.APP_NAMES) { "Not a ${app.tiviate.APP_NAME} backup" }
                graph.appScope.launch {
                    restoreJson(graph, json)
                    withContext(Dispatchers.Main) { activity?.recreate() }
                }
            },
            addGuide = { url -> graph.playlists.addEpgSource(url) },
        )
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Caption(t("Open the page on your phone, then use Restore a backup at the bottom of it and pick the backup file. Everything on this TV is replaced by the backup."))
        app.tiviate.ui.components.PhonePanel(
            app.tiviate.data.PhoneLink.Form.ORGANISE, onReceive = {}, Modifier.fillMaxWidth(), onAsk = organiser::answer,
            // Sedate TV (round 6): its own words, not the edit channels page's.
            purpose = if (BuildConfig.SEDATE) t(SedateCopy.PHONE_RESTORE) else null,
            lastStep = if (BuildConfig.SEDATE) t("Select Restore a Backup at the bottom of the page and choose the backup file.") else null,
        )
    }
}

private fun whenText(ms: Long): String =
    if (ms <= 0) "" else java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(ms))

/** What a file is, in the viewer's words. */
internal fun peekText(p: BackupPlaces.Peek): String? = when (p.kind) {
    BackupPlaces.Kind.BACKUP -> null
    BackupPlaces.Kind.NEWER -> tf("Made by a newer version (%s). What this version does not know is skipped.", p.version ?: "")
    BackupPlaces.Kind.NOT_BACKUP -> tf("This file is not a %s backup.", app.tiviate.APP_NAME)
    BackupPlaces.Kind.EMPTY -> t("This file is empty.")
    BackupPlaces.Kind.UNREADABLE -> t("This file cannot be read here. Try the system file picker or send it from your phone.")
}
