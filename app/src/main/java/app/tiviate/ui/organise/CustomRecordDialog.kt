package app.tiviate.ui.organise

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.record.CustomRecording
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.formatTime
import app.tiviate.ui.components.hoursMinutes
import app.tiviate.ui.components.rememberNow
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.delay

/**
 * "Record at a time" (the channel menu): a day, a start and a length for [channel], with or without a guide.
 * [onBook] gets the start and stop exactly as chosen (a start already past is now).
 */
@Composable
fun CustomRecordDialog(channel: ChannelEntity, onDismiss: () -> Unit, onBook: (startMs: Long, stopMs: Long) -> Unit) {
    val context = LocalContext.current
    val zone = remember { TimeZone.getDefault() }
    // Ticks so the button's times stay true while the dialog is open (a start that becomes past turns into "now").
    val now = rememberNow(15_000)
    // The day the days count from: kept while the dialog is open, so midnight doesn't move the chosen date.
    var opened by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var start by remember { mutableStateOf(CustomRecording.defaultStart(opened, zone)) }
    var length by remember { mutableIntStateOf(CustomRecording.DEFAULT_LENGTH) }
    var booked by remember { mutableStateOf(false) }
    val slot = CustomRecording.slot(now, start, length, zone, opened)
    val is24 = remember(context) { android.text.format.DateFormat.is24HourFormat(context) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }
    // A slow TV's screen behind can take the focus after the dialog asked for it (as in ChoiceDialog): take it back.
    var holdsFocus by remember { mutableStateOf(false) }
    val sheet = app.tiviate.ui.components.usesBottomSheets()
    LaunchedEffect(Unit) { if (!sheet) repeat(12) { delay(250); if (!holdsFocus) runCatching { first.requestFocus() } } }
    androidx.activity.compose.BackHandler(onBack = onDismiss)

    DialogFrame(t("Record at a time"), "custom_record_dialog", onDismiss = onDismiss) {
        Column(
            Modifier.fillMaxWidth().onFocusChanged { holdsFocus = it.hasFocus }
                // The arrows stay in the dialog: at its edges they would reach the menu or the player behind it.
                .focusProperties {
                    onExit = {
                        if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right ||
                            requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down
                        ) cancelFocusChange()
                    }
                }
                .focusGroup(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(channel.name, maxLines = 1, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            val today = t("Today")
            val tomorrow = t("Tomorrow")
            StepRow(t("Day"), CustomRecording.dayLabel(start.day, now, zone, Locale.getDefault(), today, tomorrow, opened), "custom_record_day", Modifier.focusRequester(first)) {
                start = start.copy(day = CustomRecording.stepDay(start.day, it))
            }
            StepRow(t("Hour"), hourLabel(start.hour, is24), "custom_record_hour") { start = start.copy(hour = CustomRecording.stepHour(start.hour, it)) }
            StepRow(t("Minute"), ":" + String.format(Locale.getDefault(), "%02d", start.minute), "custom_record_minute") {
                start = start.copy(minute = CustomRecording.stepMinute(start.minute, it))
            }
            StepRow(t("Length"), hoursMinutes(length), "custom_record_length") { length = CustomRecording.stepLength(length, it) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val label = if (CustomRecording.startsNow(slot, now)) tf("Record now until %s", formatTime(slot.stopMs))
                else tf("Record %s – %s", formatTime(slot.startMs), formatTime(slot.stopMs))
                // The times are worked out again on OK: the dialog may have been open a while. A second OK while the
                // booking is saved would book it twice.
                ActionButton(label, {
                    if (booked) return@ActionButton
                    booked = true
                    val at = System.currentTimeMillis()
                    CustomRecording.slot(at, start, length, zone, opened).let { onBook(it.startMs, it.stopMs) }
                }, primary = true, tag = "custom_record_book")
                ActionButton(t("Now"), {
                    opened = System.currentTimeMillis()
                    start = CustomRecording.nowStart(opened, zone)
                }, tag = "custom_record_now")
                ActionButton(t("Cancel"), onDismiss, tag = "custom_record_cancel")
            }
        }
    }
}

/** A name, then ‹ value › (one step back or on); the value's width is fixed so the buttons stay put. */
@Composable
private fun StepRow(label: String, value: String, tag: String, firstModifier: Modifier = Modifier, onStep: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, Modifier.width(96.dp), maxLines = 1, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
        ActionButton("‹", { onStep(-1) }, tag = "${tag}_previous")
        Text(
            value, Modifier.weight(1f).testTag("${tag}_value"), maxLines = 1, textAlign = TextAlign.Center,
            style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold),
        )
        ActionButton("›", { onStep(1) }, firstModifier, tag = "${tag}_next")
    }
}

/** 20 on a 24 hour TV, 8 PM on a 12 hour one. */
private fun hourLabel(hour: Int, is24: Boolean): String {
    if (is24) return String.format(Locale.getDefault(), "%02d", hour)
    // In UTC on a fixed day: today's 2 AM may not exist where the clocks jump.
    val utc = TimeZone.getTimeZone("UTC")
    val c = Calendar.getInstance(utc, Locale.ROOT).apply { clear(); set(2000, Calendar.JANUARY, 15, hour, 0) }
    return java.text.SimpleDateFormat("h a", Locale.getDefault()).apply { timeZone = utc }.format(c.time)
}
