package app.tiviate.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.data.record.AutoDelete
import app.tiviate.data.record.AutoDeleteRunner
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens

/*
 * Sedate TV: the Recordings screen's library parts (order, select mode, Keep, what the rules deleted). Kept apart
 * from RecordingsScreen.kt so upstream changes there merge easily.
 */

/** While a recording plays ("recording:<id>"), automatic deletion leaves it alone. */
@Composable
fun HoldWhilePlaying(itemKey: String) {
    val id = itemKey.removePrefix("recording:").takeIf { itemKey.startsWith("recording:") }?.toLongOrNull() ?: return
    val context = androidx.compose.ui.platform.LocalContext.current
    DisposableEffect(id) {
        AutoDeleteRunner.playing += id
        onDispose {
            AutoDeleteRunner.playing -= id
            // Sedate TV (dvr-storage): a box copy kept only while it was watched goes now that Drive has it.
            app.tiviate.data.record.DriveRecordings.playbackEnded(context, id)
        }
    }
}

/** [ActionButton] that also takes a long press (OK held on a remote, a long touch): it starts select mode. */
@Composable
internal fun RecordingButton(
    text: String, onClick: () -> Unit, onLongClick: (() -> Unit)?, modifier: Modifier = Modifier,
    primary: Boolean = false, tag: String? = null, danger: Boolean = false,
) {
    if (onLongClick == null) return ActionButton(text, onClick, modifier, primary = primary, tag = tag, danger = danger)
    val fg = when {
        primary -> Tokens.Background
        danger -> Tokens.Danger
        else -> Tokens.Text
    }
    val touchMin = Tokens.minimal && app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV
    FocusSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.then(if (touchMin) Modifier.heightIn(min = 48.dp) else Modifier).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        shape = Tokens.PillShape,
        container = if (primary) Tokens.Cyan else Tokens.Raised,
        focusedContainer = when {
            primary -> Tokens.Text
            danger -> Tokens.Danger.copy(alpha = 0.3f).compositeOver(Tokens.Raised)
            else -> Tokens.Focused
        },
    ) {
        Text(
            text, Modifier.align(Alignment.Center).padding(horizontal = 20.dp, vertical = if (Tokens.minimal) 7.dp else 9.dp), maxLines = 1,
            style = TextStyle(color = fg, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold),
        )
    }
}

/** The tick box of a row in select mode. */
@Composable
internal fun Tick(checked: Boolean) {
    val shape = RoundedCornerShape(if (Tokens.minimal) 4.dp else 6.dp)
    Box(
        Modifier.size(22.dp)
            .background(if (checked) Tokens.Cyan else Tokens.Raised, shape)
            .border(1.5.dp, if (checked) Tokens.Cyan else Tokens.TextSecondary, shape)
            .semantics { stateDescription = if (checked) t("Selected") else t("Not selected") },
        contentAlignment = Alignment.Center,
    ) {
        if (checked) Icon(Icons.Rounded.Check, contentDescription = null, tint = Tokens.Background, modifier = Modifier.size(16.dp))
    }
}

/** The buttons beside the title: the order and Select; in select mode, the count, Select all, Delete and Cancel. */
@Composable
internal fun RecordingsBar(
    sortLabel: String, onSort: () -> Unit,
    selecting: Boolean, selectedCount: Int, onSelect: () -> Unit, onSelectAll: () -> Unit, onDelete: () -> Unit, onCancel: () -> Unit,
    deleteFocus: FocusRequester, selectFocus: FocusRequester,
) {
    // Its buttons go straight into the caller's row (a FlowRow beside the title), so they can wrap one by one.
    run {
        if (!selecting) {
            ActionButton(tf("Order: %s", sortLabel), onSort, tag = "recordings_sort")
            ActionButton(t("Select"), onSelect, Modifier.focusRequester(selectFocus), tag = "recordings_select")
        } else {
            Text(
                if (selectedCount == 1) t("1 selected") else tf("%d selected", selectedCount),
                Modifier.padding(end = 4.dp).testTag("recordings_selected_count"),
                style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium),
            )
            ActionButton(t("Select all"), onSelectAll, tag = "recordings_select_all")
            // Nothing ticked: Delete does nothing, and says so by its count.
            ActionButton(tf("Delete (%d)", selectedCount), { if (selectedCount > 0) onDelete() }, Modifier.focusRequester(deleteFocus), tag = "recordings_delete_selected", danger = true)
            ActionButton(t("Cancel"), onCancel, tag = "recordings_select_cancel")
        }
    }
}

/** One question before several recordings go, with their count. */
@Composable
internal fun BulkDeleteConfirm(count: Int, onDelete: () -> Unit, onCancel: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }
    androidx.activity.compose.BackHandler { onCancel() }
    val minimal = Tokens.minimal
    Column(
        Modifier.fillMaxWidth().background(Tokens.Surface, Tokens.Shape).padding(if (minimal) 16.dp else 24.dp).testTag("recordings_confirm"),
        verticalArrangement = Arrangement.spacedBy(if (minimal) Tokens.Gap else 12.dp),
    ) {
        Text(
            if (count == 1) t("Delete 1 recording?") else tf("Delete %d recordings?", count),
            style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold),
        )
        Text(
            t("The recordings and their files are removed. This can't be undone."),
            style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(if (minimal) 8.dp else 12.dp)) {
            ActionButton(t("Delete"), onDelete, Modifier.focusRequester(first), primary = !minimal, danger = minimal, tag = "recordings_confirm_delete")
            ActionButton(t("Cancel"), onCancel, tag = "recordings_confirm_cancel")
        }
    }
}

/** Why a rule deleted a recording, in one sentence. */
@Composable
internal fun noticeText(n: AutoDelete.Notice, context: android.content.Context): String = when (val r = n.reason) {
    is AutoDelete.Reason.KeepLast -> tf("%1\$s was deleted because %2\$s keeps only its last %3\$d episodes.", n.title, r.title, r.n)
    is AutoDelete.Reason.OlderThan -> tf("%1\$s was deleted because it was older than %2\$d days.", n.title, r.days)
    is AutoDelete.Reason.LowSpace -> tf("%1\$s was deleted because less than %2\$s was free.", n.title, android.text.format.Formatter.formatShortFileSize(context, r.minFreeBytes))
}

/** The quiet lines at the top of Recordings: what the rules deleted in the last week, newest first, three at most. */
@Composable
internal fun AutoDeletedLines(notices: List<AutoDelete.Notice>, now: Long, context: android.content.Context) {
    val recent = notices.filter { now - it.atMs <= SHOW_DAYS * AutoDelete.DAY_MS }
    if (recent.isEmpty()) return
    val style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp)
    Column(Modifier.fillMaxWidth().testTag("recordings_auto_deleted"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(t("Deleted automatically"), style = style.copy(color = Tokens.Text, fontWeight = FontWeight.Medium))
        recent.take(3).forEach { Text(noticeText(it, context), maxLines = 2, style = style) }
        if (recent.size > 3) Text(tf("And %d more. The rules are in Settings, Recording.", recent.size - 3), style = style)
    }
}

private const val SHOW_DAYS = 7L
