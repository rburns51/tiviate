package app.tiviate.ui.welcome

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.tiviate.data.db.PlaylistType
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.touchRowHeight
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.ts
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens

private enum class WelcomeStep { Choices, Playlist }

/**
 * Sedate TV's Welcome on a TV or tablet: the brand on the left, three choices on the right (Sign in, Add a playlist,
 * Restore a backup). "Add a playlist" opens the four kinds in place; Back returns with focus on "Add a playlist".
 * A found backup file is a fourth row right under "Restore a backup".
 */
@Composable
internal fun SedateWelcome(
    signedInEmail: String?,
    signInFocus: FocusRequester,
    latestBackup: String?,
    caption: String,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onRestoreLatest: () -> Unit,
    onRestoreFile: () -> Unit,
) {
    val nav = LocalNavigator.current
    var step by remember { mutableStateOf(WelcomeStep.Choices) }
    var moved by remember { mutableStateOf(false) }
    val addFocus = remember { FocusRequester() }
    val firstKind = remember { FocusRequester() }
    BackHandler(enabled = step == WelcomeStep.Playlist) { step = WelcomeStep.Choices; moved = true }
    // Focus follows the step: the first kind going in, "Add a playlist" coming back.
    LaunchedEffect(step) {
        if (moved) focusSoon(if (step == WelcomeStep.Playlist) firstKind else addFocus)
    }
    val forward = step == WelcomeStep.Playlist
    Column(Modifier.widthIn(max = 420.dp).fillMaxWidth().testTag("welcome_choices")) {
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                if (!ThemeState.animations) ContentTransform(fadeIn(snap()), fadeOut(snap()))
                else {
                    val dir = if (targetState == WelcomeStep.Playlist) 1 else -1
                    (fadeIn(tween(180)) + slideInHorizontally(tween(180)) { dir * it / 10 }) togetherWith
                        (fadeOut(tween(100)) + slideOutHorizontally(tween(100)) { -dir * it / 12 })
                }
            },
            label = "welcome-step",
        ) { s ->
            if (s == WelcomeStep.Choices) {
                Column(verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                    if (signedInEmail == null) ChoiceRow(t("Sign in"), Modifier.focusRequester(signInFocus), primary = true, tag = "welcome_sign_in", onClick = onSignIn)
                    else ChoiceRow(t("Get my playlists"), Modifier.focusRequester(signInFocus), primary = true, tag = "welcome_sign_in", onClick = onSignIn)
                    ChoiceRow(t("Add a playlist"), Modifier.focusRequester(addFocus), tag = "welcome_add_playlist") { step = WelcomeStep.Playlist; moved = true }
                    ChoiceRow(t("Restore a backup"), tag = "welcome_restore", onClick = onRestoreFile)
                    latestBackup?.let { ChoiceRow(t("Restore") + ": " + it, tag = "welcome_restore_latest", indent = true, onClick = onRestoreLatest) }
                    if (signedInEmail != null) ChoiceRow(t("Sign out"), tag = "welcome_sign_out", onClick = onSignOut)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
                    Text(t("Add a playlist"), Modifier.padding(bottom = 4.dp).testTag("welcome_playlist_title"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
                    ChoiceRow(t("Xtream Codes"), Modifier.focusRequester(firstKind), subtitle = t("Server, username and password"), tag = "welcome_xtream") { nav.push(Screen.AddPlaylist(PlaylistType.XTREAM)) }
                    ChoiceRow(t("M3U link"), subtitle = t("Paste a playlist web address"), tag = "welcome_m3u") { nav.push(Screen.AddPlaylist(PlaylistType.M3U_URL)) }
                    ChoiceRow(t("Stalker portal"), subtitle = t("Portal address and MAC"), tag = "welcome_stalker") { nav.push(Screen.AddPlaylist(PlaylistType.STALKER)) }
                    ChoiceRow(t("Local file"), subtitle = ts("An .m3u file on this device", "welcome"), tag = "welcome_local_file") { nav.push(Screen.AddPlaylist(PlaylistType.M3U_FILE)) }
                    ChoiceRow(t("Back"), tag = "welcome_playlist_back") { step = WelcomeStep.Choices; moved = true }
                }
            }
        }
        if (!forward) {
            Text(caption, Modifier.padding(top = 14.dp, start = 2.dp).testTag("welcome_caption"), style = TextStyle(color = Tokens.TextSecondary, fontSize = 12.5.sp, lineHeight = 18.sp))
        }
    }
}

/** One plain row of the Welcome: a label (and a one-line description), no icon; the first one in amber. */
@Composable
private fun ChoiceRow(
    title: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    subtitle: String? = null,
    tag: String? = null,
    indent: Boolean = false,
    onClick: () -> Unit,
) {
    val fg = if (primary) Tokens.Background else Tokens.Text
    FocusSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = touchRowHeight()).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        shape = Tokens.RowShape,
        container = if (primary) Tokens.Cyan else Tokens.Raised,
        focusedContainer = if (primary) Tokens.Text else Tokens.Focused,
    ) {
        Column(
            Modifier.align(Alignment.CenterStart).fillMaxWidth().padding(start = Tokens.RowPadH + if (indent) 12.dp else 0.dp, end = Tokens.RowPadH, top = Tokens.RowPadV, bottom = Tokens.RowPadV),
        ) {
            Text(title, maxLines = 1, style = TextStyle(color = fg, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
            if (subtitle != null) Text(subtitle, maxLines = 1, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        }
    }
}
