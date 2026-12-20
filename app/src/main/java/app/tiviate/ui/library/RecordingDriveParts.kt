package app.tiviate.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import app.tiviate.data.record.DriveException
import app.tiviate.data.record.DriveProblem
import app.tiviate.data.record.RecordingStorage
import app.tiviate.data.record.Recordings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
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

/**
 * Sedate TV (dvr-storage): where a recording is, in one calm line: Uploading (with how far), In Google Drive, On this
 * box only (why shows while the recording has focus), or This box. Nothing for booked, failed or downloaded ones.
 */
@Composable
internal fun DriveUploadLine(r: RecordingEntity, index: Int, focused: Boolean = false) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val book by DriveRecordings.book(context).all.collectAsStateWithLifecycle()
    val sending by DriveRecordings.progress.collectAsStateWithLifecycle()
    val st = RecordingStorage.status(r, book[r.id], sending[r.id], DriveRecordings.chosen(settings), DriveRecordings.signedIn(settings))
    val label = when (st.kind) {
        RecordingStorage.Kind.UPLOADING -> st.percent?.let { tf("Uploading %d%%", it) } ?: t("Uploading")
        RecordingStorage.Kind.IN_DRIVE -> t("In Google Drive")
        RecordingStorage.Kind.BOX_ONLY -> t("On this box only")
        RecordingStorage.Kind.THIS_BOX -> t("This box")
        RecordingStorage.Kind.NONE -> return
    }
    val animate = app.tiviate.ui.theme.ThemeState.animations
    Column(Modifier.testTag("recording_drive_$index"), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        if (st.kind == RecordingStorage.Kind.UPLOADING && st.percent != null) {
            val target = st.percent / 100f
            val shown = if (animate) animateFloatAsState(target, tween(600), label = "upload").value else target
            app.tiviate.ui.components.ProgressLine(shown, Modifier.widthIn(max = 220.dp))
        }
        val why = st.problem?.let { boxOnlyReason(it) }
        if (why != null) {
            AnimatedVisibility(
                visible = focused,
                enter = if (animate) fadeIn(tween(200)) + expandVertically(tween(200)) else EnterTransition.None,
                exit = if (animate) fadeOut(tween(150)) + shrinkVertically(tween(150)) else ExitTransition.None,
            ) {
                Text(why, Modifier.testTag("recording_drive_why_$index"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            }
        }
    }
}

/** Why a recording is on this box only, in one plain sentence. */
internal fun boxOnlyReason(p: DriveProblem): String = when (p) {
    DriveProblem.FULL -> t("Your Google Drive is full. It uploads again when there is room.")
    DriveProblem.NOT_FOUND -> t("This box can't read the recording's file now. It uploads when the file is back.")
    DriveProblem.SIGNED_OUT, DriveProblem.REVOKED, DriveProblem.KEY, DriveProblem.API_OFF, DriveProblem.MISMATCH ->
        DriveRecordings.text(DriveException(p, ""))
    else -> t("Google Drive did not take it. It tries again once a day.")
}

/** The booked recordings that may not fit on the box ([RecordingStorage.wontFit]), and the free space now. */
@Composable
internal fun rememberWontFit(recordings: List<RecordingEntity>): Pair<Map<Long, Long>, Long> {
    val graph = LocalGraph.current
    val context = LocalContext.current
    var found by remember { mutableStateOf(emptyMap<Long, Long>() to 0L) }
    LaunchedEffect(recordings) {
        if (recordings.none { it.status == RecordingStatus.SCHEDULED }) { found = emptyMap<Long, Long>() to 0L; return@LaunchedEffect }
        found = withContext(Dispatchers.IO) {
            runCatching {
                val s = graph.settings.settings.first()
                val free = Recordings.freeBytes(Recordings.folder(context, s.recordingFolder))
                val book = DriveRecordings.book(context).all.value
                val reclaim = recordings.filter { book[it.id]?.state == DriveUpload.UPLOADED && !DriveRecordings.remote(it.path) }.sumOf { it.bytes }
                val drive = DriveRecordings.chosen(s) && DriveRecordings.signedIn(s)
                RecordingStorage.wontFit(recordings, free, reclaim, drive, Recordings.earlyMs(s), System.currentTimeMillis()) to free
            }.getOrDefault(emptyMap<Long, Long>() to 0L)
        }
    }
    return found
}

/** Under a booked recording that may not fit: a plain warning, beforehand. */
@Composable
internal fun WontFitLine(r: RecordingEntity, index: Int, fit: Pair<Map<Long, Long>, Long>) {
    val need = fit.first[r.id] ?: return
    val context = LocalContext.current
    Text(
        tf(
            "This recording may not fit on this box. It needs about %1\$s and %2\$s is free.",
            android.text.format.Formatter.formatShortFileSize(context, need), android.text.format.Formatter.formatShortFileSize(context, fit.second),
        ),
        Modifier.testTag("recording_wont_fit_$index"),
        style = TextStyle(color = Tokens.Danger, fontSize = Tokens.CaptionSize),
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
