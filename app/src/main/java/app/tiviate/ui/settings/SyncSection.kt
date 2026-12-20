package app.tiviate.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.tiviate.data.backup.DriveAuth
import app.tiviate.data.backup.DriveCode
import app.tiviate.data.backup.LanStore
import app.tiviate.data.backup.SyncDirection
import app.tiviate.data.backup.SyncProblem
import app.tiviate.data.backup.SyncResult
import app.tiviate.data.backup.SyncStore
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.RowText
import app.tiviate.ui.components.ToggleRow
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.t
import app.tiviate.ui.ts
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val MODES = listOf("off", "wifi", "drive", "webdav", "folder")

private fun modeLabel(mode: String) = when (mode) {
    "wifi" -> t("Same Wi-Fi")
    "drive" -> t("Your Google Drive")
    "webdav" -> t("WebDAV (Nextcloud, a NAS)")
    "folder" -> t("A folder (Syncthing, Dropbox, USB…)")
    else -> t("Off")
}

/** What went wrong, when the last sync failed (GitHub #92): the code, the network, or the error itself. */
private fun problemLabel(p: Pair<SyncProblem, String>) = when (p.first) {
    SyncProblem.WRONG_CODE -> t("Sync failed: wrong code. Type the code the other device shows.")
    SyncProblem.UNREACHABLE -> t("Sync failed: the other device didn't answer. Open Settings → Sync on it, on the same Wi-Fi.")
    SyncProblem.OTHER -> tf("Sync failed: %s", p.second)
}

private fun resultLabel(r: String?) = when (r) {
    SyncResult.IN_SYNC.name -> t("In sync")
    SyncResult.SENT.name -> t("This device's setup was sent")
    SyncResult.RECEIVED.name -> t("The other setup was taken")
    SyncResult.MERGED.name -> t("Changes from both devices were kept")
    SyncResult.CHOOSE.name -> t("Both devices have a setup: choose which to keep")
    SyncResult.FAILED.name -> t("Sync failed: check the connection and the login")
    else -> null
}

/**
 * Settings → Sync: one setup on all the viewer's devices, without a server of ours: the same Wi-Fi, the viewer's
 * own Google Drive, WebDAV or a folder another app keeps in step.
 */
@Composable
internal fun SyncSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val running by graph.deviceSync.running.collectAsStateWithLifecycle()
    val problem by graph.deviceSync.lastProblem.collectAsStateWithLifecycle()
    val note by graph.deviceSync.lastNote.collectAsStateWithLifecycle()
    // A sync that asked which setup to keep: the store to answer for (Wi-Fi: the device picked).
    var choosing by remember { mutableStateOf<SyncStore?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    fun run(store: SyncStore?, direction: SyncDirection = SyncDirection.AUTO) {
        scope.launch {
            val result = graph.deviceSync.syncNow(direction, store)
            choosing = if (result == SyncResult.CHOOSE) store ?: graph.deviceSync.store(graph.settings.settings.first()) else null
            message = graph.deviceSync.lastProblem.value?.takeIf { result == SyncResult.FAILED }?.let(::problemLabel) ?: resultLabel(result.name)
        }
    }
    // Signed in to an account: it is the one way this TV syncs, so no second method is offered on top.
    val account by graph.account.info.collectAsStateWithLifecycle()
    account?.let { a ->
        SectionColumn {
            Heading(t("Sync between devices"))
            Caption(tf("Your account (%s) keeps this TV in sync with your other TVs. Nothing to set up here.", a.email))
        }
        return
    }
    SectionColumn {
        Heading(t("Sync between devices"))
        Caption(t("Keeps your playlists, favourites, groups, watch progress and settings the same on your devices, without an account with us. Lists such as favourites are merged, and a setting changed on both devices keeps the value that was synced first. If playlists were changed on both devices, the app asks which to keep."))
        // Sedate TV: how a sync settles differences is this row's help (its short overview stays above).
        ValueRow(t("Way to sync"), modeLabel(settings.syncMode), "setting_sync_mode", caption = if (app.tiviate.BuildConfig.SEDATE) t(SedateCopy.SYNC_DETAIL) else null) {
            graph.appScope.launch {
                graph.settings.update { it.copy(syncMode = MODES[(MODES.indexOf(it.syncMode) + 1) % MODES.size]) }
            }
            choosing = null
            message = null
        }
        when (settings.syncMode) {
            "wifi" -> WifiSync(onSync = { run(it) })
            "drive" -> DriveSync()
            "webdav" -> WebDavSync()
            "folder" -> FolderSync()
        }
        if (settings.syncMode in setOf("drive", "webdav", "folder") && graph.deviceSync.store(settings) != null) {
            ToggleRow(t("Sync by itself"), settings.syncAuto, { graph.appScope.launch { graph.settings.update { it.copy(syncAuto = !it.syncAuto) } } }, tag = "setting_sync_auto", caption = t("When the app opens and when you leave it."))
            NavRow(if (running) t("Syncing…") else t("Sync now"), { if (!running) run(null) }, tag = "setting_sync_now")
        }
        val choice = choosing
        if (choice != null) {
            Caption(t("Both devices have their own playlists that have not been synced together. Choose which setup both devices keep."))
            NavRow(t("Keep this device's setup"), { run(choice, SyncDirection.SEND) }, tag = "setting_sync_send")
            NavRow(t("Use the other setup"), { run(choice, SyncDirection.TAKE) }, tag = "setting_sync_take")
        }
        val last = problem?.takeIf { settings.syncLastResult == SyncResult.FAILED.name }?.let(::problemLabel) ?: resultLabel(settings.syncLastResult)
        (message ?: last?.takeIf { settings.syncLastAt > 0 }?.let {
            it + " · " + android.text.format.DateUtils.getRelativeTimeSpanString(settings.syncLastAt)
        })?.let { Text(it, modifier = Modifier.testTag("setting_sync_status"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold)) }
        note?.let { Caption(it) }
    }
}

/** This device's code for the others, and the devices on the Wi-Fi to sync with (each needs the code it shows). */
@Composable
private fun WifiSync(onSync: (SyncStore) -> Unit) {
    val graph = LocalGraph.current
    val host = remember { graph.deviceSync.host() }
    var hosting by remember { mutableStateOf(false) }
    DisposableEffect(host) {
        hosting = host.start()
        onDispose { host.stop() }
    }
    val code by host.code.collectAsStateWithLifecycle()
    val peers by remember { graph.deviceSync.peers(host.name) }.collectAsStateWithLifecycle(emptyList())
    var picked by remember { mutableStateOf<app.tiviate.data.backup.DeviceSyncManager.Peer?>(null) }
    var theirCode by remember { mutableStateOf("") }
    // Design A: this device's code, the search and the devices found sit in the panel under "Way to sync".
    if (hosting) {
        InfoRow(tf("This device (%s), code:", host.name), caption = ts("Open Settings → Sync on the other device too, on the same Wi-Fi.", "sync_code")) {
            Text(code, modifier = Modifier.testTag("sync_wifi_code"), style = TextStyle(color = Tokens.Cyan, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp))
        }
    } else {
        Caption(t("Open Settings → Sync on the other device too, on the same Wi-Fi."))
    }
    if (peers.isEmpty()) InfoRow(t("Looking for other devices…"), color = Tokens.TextSecondary)
    peers.forEachIndexed { i, p ->
        NavRow(tf("Sync with %s", p.name), { picked = p; theirCode = "" }, tag = "sync_peer_$i")
    }
    picked?.let { p ->
        Column(Modifier.fillMaxWidth().rowInset(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TvTextField(tf("The code %s shows", p.name), theirCode, { theirCode = it.filter(Char::isDigit).take(4) }, tag = "sync_peer_code",
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
            ActionButton(t("Sync"), {
                if (theirCode.length == 4) onSync(LanStore(graph.http, p.address, theirCode, p.name))
            }, tag = "sync_peer_go", primary = true)
        }
    }
}

/** The viewer's own Google key (docs/API_KEYS.md), then sign-in with a code on another device. */
@Composable
private fun DriveSync() {
    val graph = LocalGraph.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var clientId by remember(settings.syncDriveClientId) { mutableStateOf(settings.syncDriveClientId.orEmpty()) }
    var secret by remember(settings.syncDriveClientSecret) { mutableStateOf(settings.syncDriveClientSecret.orEmpty()) }
    var code by remember { mutableStateOf<DriveCode?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    Caption(t("Your setup goes to a hidden folder in your own Google Drive that only this app can see. It needs a free key from your own Google account: see \"Sync with Google Drive\" in docs/API_KEYS.md on the project page."))
    RowInset { TvTextField(t("Client ID"), clientId, { clientId = it.trim() }, tag = "sync_drive_client_id") }
    RowInset { TvTextField(t("Client secret"), secret, { secret = it.trim() }, tag = "sync_drive_secret", password = true) }
    if (settings.syncDriveRefresh == null) {
        RowInset {
            ActionButton(t("Sign in with Google"), {
                graph.appScope.launch {
                    graph.settings.update { it.copy(syncDriveClientId = clientId.ifEmpty { null }, syncDriveClientSecret = secret.ifEmpty { null }) }
                    error = null
                    code = runCatching { DriveAuth(graph.http, clientId, secret).start() }.onFailure { error = t("Google refused the key. Check the client ID and secret.") }.getOrNull()
                }
            }, tag = "sync_drive_sign_in", primary = true)
        }
    } else {
        // Sedate TV (round 6): Sign out asks first, with the focus on Cancel.
        var confirmOut by remember { mutableStateOf(false) }
        NavRow(t("Sign out"), { confirmOut = true }, tag = "sync_drive_sign_out", caption = t("Signed in to Google Drive."), inlineCaption = true, destructive = true)
        if (confirmOut) ConfirmQuestion(
            t("Sign Out of Google Drive?"), t("Your setup stays in your Google Drive. Sync with Google Drive stops until you sign in again."), t("Sign Out"), "sync_drive_sign_out_question",
            onConfirm = { confirmOut = false; graph.appScope.launch { graph.settings.update { it.copy(syncDriveRefresh = null) } } },
            onCancel = { confirmOut = false },
        )
    }
    code?.let { c ->
        Text(tf("On your phone or computer, open %s and enter:", c.url), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
        Text(c.userCode, modifier = Modifier.testTag("sync_drive_code"), style = TextStyle(color = Tokens.Cyan, fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp))
        app.tiviate.ui.components.QrImage(c.url, 120.dp)
        LaunchedEffect(c) {
            val auth = DriveAuth(graph.http, clientId, secret)
            while (System.currentTimeMillis() < c.expiresAtMs) {
                delay(c.intervalSec * 1000L)
                val refresh = runCatching { auth.poll(c) }.getOrElse { error = t("Sign-in was cancelled or took too long."); null }
                if (refresh != null) {
                    graph.settings.update { it.copy(syncDriveRefresh = refresh) }
                    code = null
                    return@LaunchedEffect
                }
                if (error != null) { code = null; return@LaunchedEffect }
            }
            code = null
        }
    }
    error?.let { Caption(it) }
}

@Composable
private fun WebDavSync() {
    val graph = LocalGraph.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var url by remember(settings.syncWebdavUrl) { mutableStateOf(settings.syncWebdavUrl.orEmpty()) }
    var user by remember(settings.syncWebdavUser) { mutableStateOf(settings.syncWebdavUser.orEmpty()) }
    var pass by remember(settings.syncWebdavPass) { mutableStateOf(settings.syncWebdavPass.orEmpty()) }
    Caption(t("A WebDAV folder you have: Nextcloud, ownCloud, a NAS or a router."))
    RowInset { TvTextField(t("Folder address"), url, { url = it.trim() }, tag = "sync_webdav_url", hint = "https://cloud.example.com/remote.php/dav/files/you/Tiviate") }
    RowInset { TvTextField(t("Username"), user, { user = it.trim() }, tag = "sync_webdav_user", keyboardType = androidx.compose.ui.text.input.KeyboardType.Text) }
    RowInset { TvTextField(t("Password"), pass, { pass = it }, tag = "sync_webdav_pass", password = true) }
    RowInset {
        ActionButton(t("Save"), {
            graph.appScope.launch { graph.settings.update { it.copy(syncWebdavUrl = url.ifEmpty { null }, syncWebdavUser = user.ifEmpty { null }, syncWebdavPass = pass.ifEmpty { null }) } }
        }, tag = "sync_webdav_save", primary = true)
    }
}

/** A folder from Android's picker; another app (Syncthing, Dropbox, OneDrive…) or a USB drive carries it to the other devices. */
@Composable
private fun FolderSync() {
    val graph = LocalGraph.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var note by remember { mutableStateOf<String?>(null) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            graph.appScope.launch { graph.settings.update { it.copy(syncFolder = uri.toString()) } }
        }
    }
    Caption(t("A folder another app keeps the same on your devices (Syncthing, Dropbox, OneDrive), or a USB drive you move."))
    NavRow(
        t("Choose a folder"), { runCatching { picker.launch(null) }.onFailure { note = ts("This device can't pick a folder.", "sync_folder") } }, tag = "sync_folder_pick",
        caption = note ?: settings.syncFolder?.let { android.net.Uri.parse(it).lastPathSegment.orEmpty() },
        // The folder in use (or why none could be picked) is information: it stays under the name in Minimalist too.
        inlineCaption = true,
    )
}
