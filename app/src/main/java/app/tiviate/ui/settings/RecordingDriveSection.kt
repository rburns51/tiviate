package app.tiviate.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.tiviate.data.backup.DriveCode
import app.tiviate.data.record.DriveClient
import app.tiviate.data.record.DriveFolder
import app.tiviate.data.record.DriveRecordings
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Sedate TV, Settings → Recording, "Save recordings to" and below: the viewer's own Google Drive as the place for
 * recordings. Sign-in is Google's sign-in for TVs, as Settings → Sync uses: a QR code and a short code to enter on a
 * phone or computer, so the box needs no Google account of its own.
 */
@Composable
internal fun RecordingDriveSection() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val signedIn = DriveRecordings.signedIn(settings)
    val client = DriveRecordings.clientForSignIn(settings)
    var code by remember { mutableStateOf<DriveCode?>(null) }
    var signingWith by remember { mutableStateOf<DriveClient?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmOut by remember { mutableStateOf(false) } // Sedate TV (round 6): Sign out asks first
    // The account row stays where it is through sign-in and sign-out, and the remote's focus comes back to it.
    val accountRow = remember { FocusRequester() }
    var refocus by remember { mutableStateOf(false) }
    LaunchedEffect(refocus) { if (refocus) { focusSoon(accountRow); refocus = false } }

    fun startSignIn(c: DriveClient) {
        error = null
        message = null
        graph.appScope.launch {
            code = runCatching { DriveRecordings.auth(graph.http, c).start() }
                .onFailure { error = t("Google refused the sign-in. Try again later.") }.getOrNull()
            signingWith = c.takeIf { code != null }
        }
    }

    // Sedate TV (dvr-storage): Google Drive or this box; Google Drive while signed out leads to sign-in. Sedate TV (ui-fix):
    // one row for both, "Save recordings to": this device, a USB drive (when one is in) or Google Drive.
    val chosen = DriveRecordings.chosen(settings)
    val folders = remember { app.tiviate.data.record.Recordings.folders(context) }
    val folder = app.tiviate.data.record.Recordings.folder(context, settings.recordingFolder)
    val index = folders.indexOfFirst { it.path == folder.path }.coerceAtLeast(0)
    val free = android.text.format.Formatter.formatShortFileSize(context, app.tiviate.data.record.Recordings.freeBytes(folder))
    ValueRow(
        t("Save recordings to"),
        if (chosen) t("Google Drive") else (if (index == 0) t("This device") else t("USB drive or memory card")) + "  ·  " + tf("%s free", free),
        "setting_recording_folder",
        caption = when {
            !chosen -> t("Recordings stay on this box.") + if (folders.size == 1) " " + t("Plug in a USB drive to record onto it.") else ""
            signedIn -> t("Recordings upload to your Google Drive while they record. Once Google Drive has all of a recording, the copy on this box is removed.")
            else -> t("Sign in to Google Drive below. Until then, recordings stay on this box.")
        },
    ) {
        when (val next = saveToNext(chosen, index, folders.size)) {
            is SaveTo.Folder -> graph.appScope.launch { graph.settings.update { it.copy(recDrive = false, recordingFolder = folders[next.index].path) } }
            SaveTo.Drive -> if (signedIn) graph.appScope.launch {
                graph.settings.update { it.copy(recDrive = true) }
                runCatching { DriveRecordings.chooseDrive(context) }
            } else {
                graph.appScope.launch { graph.settings.update { it.copy(recDrive = true) } }
                if (code == null) client?.let { startSignIn(it) }
            }
        }
    }

    NavRow(
        t("Google Drive"),
        {
            when {
                signedIn -> nav.push(Screen.DriveRecordings)
                code != null -> { code = null; signingWith = null }
                client != null -> startSignIn(client)
            }
        },
        tag = "setting_rec_drive_account",
        caption = when {
            signedIn -> t("Signed in. Press OK to see the recordings in your Google Drive.")
            code != null -> t("Scan the code below. Press OK to stop signing in.")
            client == null -> t("This build has no Google key. Add your own Google key in Settings → Sync first, then sign in here.")
            else -> t("Keep recordings in your own Google Drive. Press OK to sign in with your phone.")
        },
        inlineCaption = true,
        icon = Icons.Rounded.Cloud,
        modifier = Modifier.focusRequester(accountRow),
    )

    code?.let { c -> SignInPanel(c) }

    code?.let { c ->
        LaunchedEffect(c) {
            val using = signingWith ?: return@LaunchedEffect
            val auth = DriveRecordings.auth(graph.http, using)
            while (System.currentTimeMillis() < c.expiresAtMs) {
                delay(c.intervalSec * 1000L)
                val refresh = runCatching { auth.poll(c) }.getOrElse {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    // Google's own word for it: a refused key is this build's fault, not something the viewer did too slowly.
                    error = when (it.message) {
                        "invalid_client", "unauthorized_client", "deleted_client" -> t("Google refused this app's key. Update Sedate TV and try again.")
                        "access_denied" -> t("Sign-in was cancelled.")
                        "expired_token" -> t("The code ran out. Press OK for a new one.")
                        else -> t("Google could not be reached. Check the connection and try again.")
                    }
                    null }
                if (refresh != null) {
                    graph.settings.update { it.copy(recDriveRefresh = refresh, recDriveClient = using.id, recDrive = true) }
                    // The folder is made now, so a problem (the Drive API off for the key) shows here, not at the first recording.
                    // Before the code is cleared: clearing it ends this effect, and a cancelled check read as "The upload failed."
                    val s = graph.settings.settings.first()
                    message = runCatching { DriveRecordings.folder(graph.http, s).check() }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                        .fold({ tf("Signed in. Recordings go to the folder \"%s\" in your Google Drive.", DriveFolder.FOLDER_NAME) }, { DriveRecordings.text(it) })
                    // Sedate TV (dvr-storage): signing in chooses Google Drive; recordings on this box and stopped uploads go up.
                    runCatching { DriveRecordings.chooseDrive(context) }
                    code = null
                    signingWith = null
                    refocus = true
                    return@LaunchedEffect
                }
                if (error != null) { code = null; signingWith = null; return@LaunchedEffect }
            }
            code = null
            signingWith = null
            error = t("Sign-in was cancelled or took too long.")
        }
    }

    if (signedIn) {
        NavRow(t("Recordings in Google Drive"), { nav.push(Screen.DriveRecordings) }, tag = "setting_rec_drive_open", icon = Icons.Rounded.VideoLibrary)
        NavRow(
            t("Sign out of Google Drive"),
            { confirmOut = true; message = null },
            tag = "setting_rec_drive_sign_out", icon = Icons.AutoMirrored.Rounded.Logout,
            caption = t("Recordings already in Google Drive stay there."), destructive = true,
        )
        // Sedate TV (round 6): one OK on this row used to sign out. Now a question, with the focus on Cancel.
        if (confirmOut) ConfirmQuestion(
            t("Sign Out of Google Drive?"),
            t("Recordings already in Google Drive stay there. New recordings stay on this device until you sign in again."),
            t("Sign Out"), "rec_drive_sign_out_question",
            onConfirm = {
                confirmOut = false
                // Sedate TV (dvr-storage): the choice stays Google Drive; recordings stay on this box until the next sign-in.
                graph.appScope.launch { graph.settings.update { it.copy(recDriveRefresh = null, recDriveClient = null) } }
                message = t("Signed out. Recordings already in Google Drive stay there; sign in again to play them.")
                refocus = true
            },
            onCancel = { confirmOut = false; refocus = true },
        )
    }
    (error ?: message)?.let {
        Text(it, Modifier.padding(horizontal = Tokens.RowPadH).testTag("setting_rec_drive_status"), style = TextStyle(color = if (error != null) Tokens.Danger else Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
    }
}

/** The code and a QR code of the sign-in address, as Settings → Sync shows them, in the panel look of "Easier with your phone". */
@Composable
private fun SignInPanel(c: DriveCode) {
    val minimal = Tokens.minimal
    Column(
        Modifier.rowInset().fillMaxWidth()
            .background(Tokens.Surface, if (minimal) Tokens.Shape else RoundedCornerShape(24.dp))
            .padding(if (minimal) 14.dp else 18.dp).testTag("rec_drive_sign_in"),
        verticalArrangement = Arrangement.spacedBy(if (minimal) 8.dp else 10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            app.tiviate.ui.components.QrImage(c.qrUrl, 120.dp, Modifier.clip(if (minimal) Tokens.SmallShape else RoundedCornerShape(14.dp)).testTag("rec_drive_qr"))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tf("On your phone or computer, open %s and enter:", c.url), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                Text(
                    c.userCode,
                    modifier = (if (minimal) Modifier else Modifier.background(Tokens.Selected, Tokens.PillShape).padding(horizontal = 14.dp, vertical = 2.dp)).testTag("rec_drive_code"),
                    style = TextStyle(color = Tokens.Cyan, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp),
                )
                Text(
                    t("Scanning the code opens the page. Choose your Google account and allow access to the files this app makes in your Drive."),
                    style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                )
            }
        }
    }
}
