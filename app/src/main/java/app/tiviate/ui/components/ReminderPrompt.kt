package app.tiviate.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.data.Reminder
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay

/** A programme with a reminder is about to start: watch it now, or not. Goes away by itself after a minute. */
@Composable
fun ReminderPrompt(reminder: Reminder, onWatch: () -> Unit, onDismiss: () -> Unit, autoSwitch: Boolean = false) {
    val watch = remember { FocusRequester() }
    BackHandler(onBack = onDismiss)
    LaunchedEffect(reminder) { focusSoon(watch) }
    LaunchedEffect(reminder, autoSwitch) {
        val (wait, switch) = reminderEnd(autoSwitch, reminder.startMs - System.currentTimeMillis())
        delay(wait)
        if (switch) onWatch() else onDismiss()
    }
    if (usesBottomSheets()) {
        BottomSheet(onDismiss, "reminder_prompt") { ReminderBody(reminder, watch, onWatch, onDismiss, autoSwitch) }
        return
    }
    Box(
        Modifier.fillMaxSize().padding(Tokens.SafeMargin).testTag("reminder_prompt")
            .focusProperties { onExit = { cancelFocusChange() } }.focusGroup(),
        contentAlignment = Alignment.BottomEnd,
    ) {
        Column(Modifier.widthIn(max = 460.dp).background(Tokens.Surface, Tokens.Shape).padding(if (Tokens.minimal) 16.dp else 20.dp)) { ReminderBody(reminder, watch, onWatch, onDismiss, autoSwitch) }
    }
}

@Composable
private fun ReminderBody(reminder: Reminder, watch: FocusRequester, onWatch: () -> Unit, onDismiss: () -> Unit, autoSwitch: Boolean) {
        Column(verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 8.dp)) {
            Text(t("Reminder"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
            Text(reminder.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            Text(tf("Starts at %1\$s on %2\$s", formatTime(reminder.startMs), reminder.channelName), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            // Counts down to the start (reminders can come up to 15 minutes early).
            val now by produceState(System.currentTimeMillis()) { while (true) { value = System.currentTimeMillis(); delay(1_000) } }
            reminderCountdown(reminder.startMs - now)?.let {
                Text(if (autoSwitch) tf("Switching in %s", it) else tf("Starts in %s", it), modifier = Modifier.testTag("reminder_countdown"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
                ActionButton(t("Watch"), onWatch, Modifier.focusRequester(watch), primary = true, tag = "reminder_watch")
                ActionButton(t("Dismiss"), onDismiss, tag = "reminder_dismiss")
            }
        }
}

/**
 * How the prompt ends: (wait, then switch?). With [autoSwitch] it stays until the start and then plays the channel
 * (Dismiss cancels that); otherwise it goes away after a minute, as before.
 */
internal fun reminderEnd(autoSwitch: Boolean, leftMs: Long): Pair<Long, Boolean> =
    if (autoSwitch) leftMs.coerceAtLeast(0) to true else 60_000L to false

/** "m:ss" until the start, counting a part-second as a whole one; null once it has started. */
internal fun reminderCountdown(leftMs: Long): String? {
    if (leftMs <= 0) return null
    val s = (leftMs + 999) / 1000
    return String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60)
}
