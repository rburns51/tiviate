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
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.SdStorage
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
import app.tiviate.ui.components.ToggleRow
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Sedate TV, Settings → Recording, under "Save recordings to": the viewer's own Google Drive as the place for
 * recordings. Sign-in is Google's sign-in for TVs, as Settings → Sync uses: a QR code and a short code to enter on a
 * phone or computer, so the box needs no Google account of its own.
 */
@Composable
internal fun RecordingDriveSection() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val signedIn = DriveRecordings.signedIn(settings)
    val client = DriveRecordings.clientForSignIn(settings)
    var code by remember { mutableStateOf<DriveCode?>(null) }
    var signingWith by remember { mutableStateOf<DriveClient?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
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
        ToggleRow(
            t("Upload recordings to Google Drive"), settings.recDrive,
            { graph.appScope.launch { graph.settings.update { it.copy(recDrive = !it.recDrive) } } },
            tag = "setting_rec_drive_upload", icon = Icons.Rounded.CloudUpload,
            caption = t("Each recording is uploaded when it ends, and plays from Google Drive on every box signed in to it. An upload stopped by a restart or a lost network carries on by itself."),
        )
        ToggleRow(
            t("Keep a copy on this device"), settings.recDriveKeepLocal,
            { graph.appScope.launch { graph.settings.update { it.copy(recDriveKeepLocal = !it.recDriveKeepLocal) } } },
            tag = "setting_rec_drive_keep", icon = Icons.Rounded.SdStorage,
            caption = t("Off: once Google Drive has the whole recording, it is removed from this device to save space."),
        )
        NavRow(t("Recordings in Google Drive"), { nav.push(Screen.DriveRecordings) }, tag = "setting_rec_drive_open", icon = Icons.Rounded.VideoLibrary)
        NavRow(
            t("Sign out of Google Drive"),
            {
                graph.appScope.launch { graph.settings.update { it.copy(recDriveRefresh = null, recDriveClient = null, recDrive = false) } }
                message = t("Signed out. Recordings already in Google Drive stay there; sign in again to play them.")
                refocus = true
            },
            tag = "setting_rec_drive_sign_out", icon = Icons.AutoMirrored.Rounded.Logout,
            caption = t("Recordings already in Google Drive stay there."),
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
