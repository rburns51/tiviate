package app.tiviate.ui.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.record.DriveRecordings
import app.tiviate.data.record.DriveUpload
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import java.io.File

// Sedate TV: the Google Drive parts of the Recordings screen, kept here so RecordingsScreen.kt changes by a few lines.

/** What the player opens for a recording: its file on the box, or its file in Google Drive. */
internal fun recordingUrl(path: String): String = if (DriveRecordings.remote(path)) path else File(path).toURI().toString()

/** "Google Drive" at the top of Recordings, once signed in: the recordings there from every box. */
@Composable
internal fun DriveRecordingsButton(modifier: Modifier = Modifier) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    if (DriveRecordings.signedIn(settings)) ActionButton(t("Google Drive"), { nav.push(Screen.DriveRecordings) }, modifier, tag = "recordings_drive")
}

/** The line under a recording about its upload to Google Drive; nothing when there is nothing to say. */
@Composable
internal fun DriveUploadLine(r: RecordingEntity, index: Int) {
    val context = LocalContext.current
    val book by DriveRecordings.book(context).all.collectAsStateWithLifecycle()
    val sending by DriveRecordings.progress.collectAsStateWithLifecycle()
    val u = book[r.id]
    val text = when {
        u == null -> if (DriveRecordings.remote(r.path)) t("In Google Drive") else null
        u.state == DriveUpload.MOVED -> t("In Google Drive")
        u.state == DriveUpload.UPLOADED -> t("In Google Drive and on this device")
        u.state == DriveUpload.FAILED -> tf("Upload to Google Drive failed: %s", u.reason ?: t("The upload failed."))
        sending[r.id] != null -> tf("Uploading to Google Drive: %d%%", sending[r.id]!!)
        else -> {
            val done = if (u.total > 0 && u.sent > 0) " " + tf("%d%% is already there.", (u.sent * 100 / u.total).toInt()) else ""
            (u.reason?.let { tf("Waiting to upload to Google Drive. %s", it) } ?: t("Waiting to upload to Google Drive.")) + done
        }
    } ?: return
    Text(
        text, Modifier.testTag("recording_drive_$index"),
        style = TextStyle(color = if (u?.state == DriveUpload.FAILED) Tokens.Danger else Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
    )
}

/** "Upload to Google Drive" (a recording made before signing in) or "Try again" (a failed upload), when that applies. */
@Composable
internal fun DriveUploadButton(r: RecordingEntity, index: Int) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val book by DriveRecordings.book(context).all.collectAsStateWithLifecycle()
    val u = book[r.id]
    if (!settings.recDrive || !DriveRecordings.signedIn(settings) || r.status != RecordingStatus.DONE || r.url != null || r.path == null || DriveRecordings.remote(r.path)) return
    if (u != null && u.state != DriveUpload.FAILED) return
    ActionButton(if (u != null) t("Try again") else t("Upload to Google Drive"), { DriveRecordings.enqueue(context, r.id) }, tag = "recording_drive_upload_$index")
}

/** A recording's status line, with the wait for a lost stream ([app.tiviate.data.record.RecordingResume]) when there is one. */
internal fun recordingWaiting(r: RecordingEntity, label: String): String =
    if (r.status == RecordingStatus.RECORDING && r.url == null && r.error != null) "$label. ${r.error}" else label
