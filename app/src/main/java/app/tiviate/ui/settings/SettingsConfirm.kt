package app.tiviate.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens

/**
 * Sedate TV (round 6): the question before a destructive row acts (a sign-out, a delete, a clear). The focus starts on
 * Cancel, which comes first, so one stray OK never does it; Back is Cancel too.
 */
@Composable
internal fun ConfirmQuestion(title: String, text: String?, confirmLabel: String, tag: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val cancel = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(cancel) }
    androidx.activity.compose.BackHandler { onCancel() }
    val minimal = Tokens.minimal
    Column(
        Modifier.fillMaxWidth().background(Tokens.Surface, Tokens.Shape).padding(if (minimal) 16.dp else 24.dp).testTag(tag),
        verticalArrangement = Arrangement.spacedBy(if (minimal) Tokens.Gap else 12.dp),
    ) {
        Text(title, style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
        text?.let { Text(it, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp)) }
        Row(horizontalArrangement = Arrangement.spacedBy(if (minimal) 8.dp else 12.dp)) {
            ActionButton(t("Cancel"), onCancel, Modifier.focusRequester(cancel), tag = "${tag}_cancel")
            ActionButton(confirmLabel, onConfirm, danger = true, tag = "${tag}_yes")
        }
    }
}

/** Sedate TV (round 6): marks a destructive row, so Settings never leaves the focus on it after Right from the list. */
@Composable
internal fun Modifier.destructiveRow(): Modifier {
    val mark = LocalDestructiveFocus.current ?: return this
    return this.onFocusChanged { mark.focused = it.hasFocus }
}
