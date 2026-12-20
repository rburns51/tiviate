package app.tiviate.ui.welcome

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import app.tiviate.ui.minimalTouchTarget
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Router
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.APP_NAME
import app.tiviate.R
import app.tiviate.data.db.PlaylistType
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.t
import app.tiviate.ui.ts
import app.tiviate.ui.theme.Tokens

/** The first screen: pick how the provider's playlist comes in, or restore a backup (design 1, "Expressive split"). */
@Composable
fun WelcomeScreen() {
    val nav = LocalNavigator.current
    val first = remember { FocusRequester() }
    val graph = app.tiviate.ui.LocalGraph.current
    val context = LocalContext.current
    var note by remember { mutableStateOf<String?>(null) }
    // Back from a reinstall or a new TV: a backup brings the playlists and settings back (GitHub discussion #15).
    val latest by produceState<app.tiviate.data.backup.BackupFile?>(null) {
        value = runCatching { app.tiviate.data.backup.BackupFiles.list(context).firstOrNull() }.getOrNull()
    }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) graph.restoreRequest.value = uri // the restore dialog asks before anything is replaced
    }
    val restore: @Composable () -> Unit = {
        latest?.let { f ->
            ActionButton(t("Restore") + ": " + f.name.removePrefix("tiviate-backup-").removeSuffix(".json"), { graph.restoreRequest.value = f.uri }, tag = "welcome_restore_latest", icon = Icons.Rounded.Restore, modifier = Modifier.minimalTouchTarget())
        }
        ActionButton(t("Restore a backup"), {
            runCatching { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }.onFailure { note = ts("This device can't pick a file.", "welcome") }
        }, tag = "welcome_restore", icon = Icons.Rounded.Restore, modifier = Modifier.minimalTouchTarget())
    }
    // Sedate TV: signing in with an account comes first; the playlist cards below are "Add a playlist".
    val signInFocus = remember { FocusRequester() }
    val signIn: @Composable () -> Unit = {
        if (app.tiviate.BuildConfig.SEDATE) {
            val who = graph.account.info.collectAsStateWithLifecycle().value
            if (who == null) {
                ActionButton(t("Sign in"), { nav.push(Screen.SignIn) }, Modifier.minimalTouchTarget().focusRequester(signInFocus), primary = true, tag = "welcome_sign_in")
            } else {
                // Signed in, but no playlist here yet: the account had none, or the first setup could not finish.
                ActionButton(t("Get my playlists"), { nav.push(Screen.SignIn) }, Modifier.minimalTouchTarget().focusRequester(signInFocus), primary = true, tag = "welcome_sign_in")
                ActionButton(t("Sign out"), {
                    graph.appScope.launch {
                        graph.account.token()?.let { graph.accountClient.signOut(who.serverUrl, it) }
                        graph.account.forget(wipe = false)
                    }
                }, Modifier.minimalTouchTarget(), tag = "welcome_sign_out")
            }
        }
    }
    val signedInAs = if (app.tiviate.BuildConfig.SEDATE) graph.account.info.collectAsStateWithLifecycle().value?.email else null
    val caption = note ?: signedInAs?.let { app.tiviate.ui.tf("Signed in as %s. No playlist has arrived on this TV yet.", it) } ?: t("New device or a reinstall? Your playlists and settings come back.")
    val sources: @Composable (Dp, Boolean) -> Unit = { height, phone ->
        val gap = if (Tokens.minimal) (if (phone) 8.dp else 10.dp) else if (phone) 12.dp else 16.dp
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            // Both cards of a row grow together when a title wraps (narrow tablets, phones held sideways).
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                SourceCard(Icons.Rounded.Link, t("M3U link"), t("Paste a playlist web address"), Modifier.weight(1f).focusRequester(first), height, phone, primary = true) { nav.push(Screen.AddPlaylist(PlaylistType.M3U_URL)) }
                SourceCard(Icons.Rounded.Key, t("Xtream Codes"), t("Server, username and password"), Modifier.weight(1f), height, phone) { nav.push(Screen.AddPlaylist(PlaylistType.XTREAM)) }
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                SourceCard(Icons.Rounded.Router, t("Stalker portal"), t("Portal address and MAC"), Modifier.weight(1f).testTag("welcome_stalker"), height, phone) { nav.push(Screen.AddPlaylist(PlaylistType.STALKER)) }
                SourceCard(Icons.Rounded.Description, t("Local file"), ts("An .m3u file on this device", "welcome"), Modifier.weight(1f), height, phone) { nav.push(Screen.AddPlaylist(PlaylistType.M3U_FILE)) }
            }
        }
    }
    // Scrolls when the screen is short (a phone held sideways); otherwise fills it.
    BoxWithConstraints(Modifier.fillMaxHeight().fillMaxWidth().testTag("welcome_screen")) {
        val minHeight = maxHeight
        if (LocalConfiguration.current.screenWidthDp < 720) {
            // Phones: one column, Restore at the bottom.
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = minHeight).padding(horizontal = 24.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Logo(64.dp)
                    Headline(40.sp, Modifier.padding(top = 12.dp))
                    Text(t("Add the playlist from your TV provider to start watching. Tiviate is a player only and includes no channels."), Modifier.padding(top = 14.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = 14.5.sp, lineHeight = 21.sp))
                    Text(t("Add your playlist"), Modifier.padding(top = 28.dp, bottom = 10.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium))
                    sources(if (Tokens.minimal) 104.dp else 136.dp, true)
                }
                Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    signIn()
                    restore()
                    Text(caption, style = TextStyle(color = Tokens.TextSecondary, fontSize = 12.5.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center))
                }
            }
        } else {
            // TV and tablets: the welcome on the left, the four sources on the right.
            val sedateWho = if (app.tiviate.BuildConfig.SEDATE) graph.account.info.collectAsStateWithLifecycle().value else null
            Row(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = minHeight).padding(horizontal = 56.dp, vertical = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Logo(76.dp)
                    Headline(46.sp, Modifier.padding(top = 14.dp))
                    Text(t("Add the playlist from your TV provider to start watching. Tiviate is a player only and includes no channels."), Modifier.padding(top = 16.dp).widthIn(max = 330.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize, lineHeight = 22.sp))
                    if (!app.tiviate.BuildConfig.SEDATE) {
                        Row(Modifier.padding(top = 28.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) { restore() }
                        Text(caption, Modifier.padding(top = 10.dp, start = 4.dp).widthIn(max = 320.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = 12.5.sp, lineHeight = 18.sp))
                    }
                }
                if (app.tiviate.BuildConfig.SEDATE) Box(Modifier.weight(1f)) {
                    // Sedate TV: three choices; "Add a playlist" opens the four kinds in place.
                    SedateWelcome(
                        signedInEmail = sedateWho?.email,
                        signInFocus = signInFocus,
                        latestBackup = latest?.name?.removePrefix("tiviate-backup-")?.removeSuffix(".json"),
                        caption = caption,
                        onSignIn = { nav.push(Screen.SignIn) },
                        onSignOut = {
                            val who = sedateWho
                            graph.appScope.launch {
                                if (who != null) graph.account.token()?.let { graph.accountClient.signOut(who.serverUrl, it) }
                                graph.account.forget(wipe = false)
                            }
                        },
                        onRestoreLatest = { latest?.let { graph.restoreRequest.value = it.uri } },
                        onRestoreFile = { runCatching { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }.onFailure { note = ts("This device can't pick a file.", "welcome") } },
                    )
                } else Box(Modifier.weight(1.3f)) { sources(if (Tokens.minimal) 120.dp else 160.dp, false) }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { (if (app.tiviate.BuildConfig.SEDATE) signInFocus else first).requestFocus() } }
}

@Composable
internal fun Logo(size: Dp) {
    // The logo layer of the adaptive icon has empty space around it: shift it so the mark lines up with the text.
    Image(painterResource(R.mipmap.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(size).offset(x = -size * 0.16f))
}

@Composable
internal fun Headline(fontSize: TextUnit, modifier: Modifier) {
    val (text, nameAt) = brandTitle(t("Welcome to Tiviate"), APP_NAME)
    val styled = buildAnnotatedString {
        append(text)
        if (nameAt >= 0) addStyle(SpanStyle(color = Tokens.Cyan), nameAt, nameAt + APP_NAME.length)
    }
    if (Tokens.minimal) {
        // Minimalist: smaller (40/46 -> 32/36.8 sp, the two sizes in proportion), Bold, no tightened letters.
        val size = fontSize * 0.8f
        Text(styled, modifier, style = TextStyle(color = Tokens.Text, fontSize = size, lineHeight = size * 1.1f, fontWeight = FontWeight.Bold))
        return
    }
    Text(styled, modifier, style = TextStyle(color = Tokens.Text, fontSize = fontSize, lineHeight = fontSize * 1.04f, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.025).em))
}

/**
 * "Welcome to Tiviate" → "Welcome to\nTiviate", and where the app's name starts (-1: not found), for the accent colour.
 * The name goes on its own line only when the sentence ends with it; languages that put it first keep one line.
 */
internal fun brandTitle(text: String, name: String): Pair<String, Int> {
    val at = text.lastIndexOf(name)
    if (at <= 0 || text.substring(at + name.length).any { it.isLetter() }) return text to at
    val head = text.substring(0, at).trimEnd()
    return "$head\n${text.substring(at)}" to head.length + 1
}

/** A source card: on a TV the focused one lights up (filled badge, arrow); on a touch screen M3U link stays lit. */
@Composable
private fun SourceCard(icon: ImageVector, title: String, subtitle: String, modifier: Modifier, height: Dp, phone: Boolean, primary: Boolean = false, onClick: () -> Unit) {
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    var focused by remember { mutableStateOf(false) }
    val lit = if (touch && !app.tiviate.BuildConfig.SEDATE) primary else focused // Sedate TV: no card stays lit
    val badge = if (phone) 44.dp else 52.dp
    val minimal = Tokens.minimal
    FocusSurface(
        onClick = onClick,
        modifier = modifier.heightIn(min = height).fillMaxHeight().onFocusChanged { focused = it.isFocused },
        shape = if (minimal) Tokens.Shape else RoundedCornerShape(if (phone) 20.dp else 22.dp),
        container = if (lit) Tokens.Focused else Tokens.Surface,
        scale = if (Tokens.FocusScale > 1f) 1.04f else 1f,
    ) {
        Column(Modifier.fillMaxHeight().fillMaxWidth().padding(if (minimal) 14.dp else if (phone) 16.dp else 20.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                // Minimalist: the source's icon alone, in the accent, without a badge.
                if (minimal) Icon(icon, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(24.dp))
                else Box(
                    Modifier.size(badge).background(
                        if (lit) Tokens.Cyan else Tokens.Cyan.copy(alpha = 0.16f).compositeOver(Tokens.Surface),
                        if (lit) CircleShape else RoundedCornerShape(if (phone) 14.dp else 16.dp),
                    ),
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, contentDescription = null, tint = if (lit) Tokens.Background else Tokens.Cyan, modifier = Modifier.size(badge / 2)) }
                if (lit && !phone) Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(22.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(if (phone) 3.dp else 4.dp)) {
                Text(title, maxLines = 2, style = TextStyle(color = Tokens.Text, fontSize = if (phone) 17.sp else 20.sp, fontWeight = FontWeight.Bold))
                Text(subtitle, maxLines = 2, style = TextStyle(color = if (lit) Tokens.Text.copy(alpha = 0.85f) else Tokens.TextSecondary, fontSize = if (phone) 12.5.sp else 13.sp, lineHeight = if (phone) 17.sp else 18.sp))
            }
        }
    }
}
